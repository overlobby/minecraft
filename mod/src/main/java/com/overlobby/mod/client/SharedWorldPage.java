package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

/**
 * "Shared world: ON": how saving goes, who can host, and what there is to do. The owner invites, rewinds,
 * passes the world on, removes and turns it off; anyone else who hosts it sees the list, rewinds and leaves.
 */
final class SharedWorldPage extends Page {
    /** Where the chosen member's "Make owner" starts, from the right. */
    private static final int MAKE_OWNER_FROM = 154;

    private String chosen = "";
    private String problem = "";

    SharedWorldPage(WorldSide world, Screen back) {
        super(world, back, Words.get("shared.title"));
    }

    @Override
    Object contents() {
        World w = SharedScreens.hosted();
        People p = Hosts.people();
        return Arrays.asList(String.valueOf(w), p, SharedScreens.saveLine(), chosen, problem);
    }

    @Override
    public void tick() {
        // Turned off, or no longer hosted here: the Friends screen says how it is.
        if (!ShareSwitch.on(world) && Ui.shown() == this) {
            onClose();
            return;
        }
        super.tick();
    }

    @Override
    void build(int left) {
        World w = SharedScreens.hosted();
        int bottom = height - 28;
        if (w == null) {
            centred(bottom, Words.get("friends.done"), this::onClose);
            return;
        }
        boolean owner = w.role() == Role.OWNER;
        SharedScreens.Line line = SharedScreens.saveLine();
        String saved = fit(line.text(), WIDTH);
        draw(draw -> draw.centered(saved, width / 2, 24, line.wrong() ? Ui.AMBER : Ui.GREY));

        People p = Hosts.people();
        // The buttons first, from the bottom: the list gets what is left.
        if (owner) {
            pair(left, bottom, Words.get("shared.off"), this::turnOff, Words.get("friends.done"), this::onClose);
        } else {
            Button leave = button(left, bottom, HALF, Words.get("shared.leave"), this::leave);
            // Leaving needs this account's place in the world, known once the people are read.
            leave.active = p != null && !p.me().isEmpty();
            button(left + HALF + 10, bottom, HALF, Words.get("friends.done"), this::onClose);
        }
        int actions = bottom - ROW - 8;
        Runnable rewind = () -> Ui.show(new RewindPage(w.id(), w.name(), this));
        if (owner) {
            pair(left, actions, Words.get("invite.button"), () -> Ui.show(new InvitePage(w.id(), this)), Words.get("rewind.button"), rewind);
        } else {
            centred(actions, Words.get("rewind.button"), rewind);
        }
        int y = 44;
        if (!problem.isEmpty()) {
            String said = fit(problem, WIDTH);
            int at = actions - 14;
            draw(draw -> draw.centered(said, width / 2, at, Ui.AMBER));
        }
        // Until the people are read, nobody would look like nobody.
        if (p == null) {
            draw(draw -> draw.text(Words.get("shared.loading"), left, y, Ui.GREY));
            return;
        }
        draw(draw -> draw.text(Words.get("shared.can_host"), left, y, Ui.GREY));
        List<Member> members = new ArrayList<>(p.members());
        members.sort(Comparator.comparingInt(Member::order));
        int rowY = y + 14;
        int fits = Math.max(1, (actions - 16 - rowY) / 22);
        // More than fit: pages, turned by a button in the last row.
        boolean pages = members.size() > fits;
        if (pages) fits = Math.max(1, fits - 1);
        int last = (members.size() - 1) / fits;
        page = Math.min(page, last);
        for (Member m : members.subList(page * fits, Math.min(members.size(), (page + 1) * fits))) {
            row(left, rowY, m, owner, p.me());
            rowY += 22;
        }
        if (pages) pager(width / 2 - 30, y + 14 + fits * 22, 60, last);
    }

    @Override
    void turned() {
        chosen = "";
    }

    private void row(int left, int y, Member m, boolean owner, String me) {
        String name = Hosts.nameOf(m);
        boolean isOwner = m.role() == Role.OWNER;
        boolean picked = chosen.equals(m.member());
        String tag = Words.get("shared.owner");
        // Left of the buttons of the chosen one, or of the owner's tag.
        int room = picked ? WIDTH - MAKE_OWNER_FROM - 14 - 4 : WIDTH - 14 - (isOwner ? font.width(tag) + 12 : 0);
        String shown = fit(name, room);
        int nameWidth = font.width(shown);
        draw(draw -> {
            draw.face(name, left, y + 5);
            if (isOwner) draw.tag(tag, left + 14 + nameWidth + 6, y + 6);
        });
        // The owner picks another member: make them the owner, or remove them.
        if (owner && !isOwner && !m.member().equals(me)) {
            name(left + 14, y + 6, room, shown, () -> {
                chosen = chosen.equals(m.member()) ? "" : m.member();
                problem = "";
                rebuild();
            });
            if (picked) {
                button(left + WIDTH - MAKE_OWNER_FROM, y, 80, Words.get("shared.make_owner"), () -> makeOwner(m, name));
                button(left + WIDTH - 70, y, 70, Words.get("shared.remove"), () -> remove(m, name));
            }
        } else {
            draw(draw -> draw.text(shown, left + 14, y + 6, Ui.WHITE));
        }
    }

    private void makeOwner(Member m, String name) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        Ui.show(new AskPage(Words.get("shared.make_owner"), Words.get("shared.make_owner.ask", name),
                Words.get("shared.make_owner"), () -> {
                    // No buttons for them until the answer: a second press would ask twice.
                    chosen = "";
                    Ui.show(this);
                    Local.worlds().passOwnership(w.id(), m.member(), a -> Ui.game().execute(() -> {
                        problem = a.ok() ? "" : Words.get("failed");
                        Local.worlds().refresh(SharedScreens.me());
                        Hosts.peopleChanged();
                    }));
                }, this));
    }

    private void remove(Member m, String name) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        Ui.show(new AskPage(Words.get("shared.remove"), Words.get("shared.remove.ask", name), Words.get("shared.remove"), () -> {
            chosen = "";
            Ui.show(this);
            Local.worlds().remove(w.id(), m.member(), a -> Ui.game().execute(() -> {
                problem = a.ok() ? "" : Words.get("failed");
                Hosts.peopleChanged();
            }));
        }, this));
    }

    private void turnOff() {
        World w = SharedScreens.hosted();
        if (w == null) return;
        String name = Words.clean(w.name(), 64);
        Ui.show(new AskPage(Words.get("turn_off.title"), Words.get("turn_off.line", name), Words.get("shared.off"), () -> {
            Ui.show(this);
            // Off, the Friends screen is what is left to see: the world stays open here, as any world.
            // Not over the game, if the player went back to it meanwhile.
            ShareSwitch.turnOff(w.id(), ok -> {
                if (!ok) problem = Words.get("failed");
                else if (Ui.shown() == this) Ui.show(back());
            });
        }, this));
    }

    private void leave() {
        World w = SharedScreens.hosted();
        People p = Hosts.people();
        if (w == null || p == null || p.me().isEmpty()) return;
        String name = Words.clean(w.name(), 64);
        Ui.show(new AskPage(Words.get("leave_world.title"), Words.get("leave_world.line", name), Words.get("shared.leave"),
                () -> ShareSwitch.leave(w.id()), this));
    }
}
