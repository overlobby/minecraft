package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.Friends.Friend;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/** One friend, from their head on the Friends screen: what the person hosting can do about them. */
final class PlayerPage extends Page {
    private static final int W = 200;

    private final Friend friend;
    private String problem = "";
    private int titleY;

    PlayerPage(WorldSide world, Friend friend, Screen back) {
        super(world, back, Words.clean(friend.name(), 32));
        this.friend = friend;
    }

    /** Whether there is anything to do about them: not about oneself, nor for a guest host about who is away. */
    static boolean has(Friend friend) {
        return !friend.me() && (friend.here() && friend.id() != null || Hosts.owns() && !friend.member().isEmpty());
    }

    /** Null once they left the world. */
    private Guest here() {
        for (Guest g : world.guests()) if (g.person().id().equals(friend.id())) return g;
        return null;
    }

    /** Null while they can't open the world. */
    private Member member() {
        Member m = friend.member().isEmpty() ? null : Hosts.member(friend.member());
        return m != null ? m : Hosts.memberOf(friend.id());
    }

    /** The owner makes them a co-host, or takes that back. */
    private boolean offerShare() {
        return member() != null || Hosts.canHost(friend.id()) != Hosts.CanHost.OFF ? Hosts.owns() : ShareSwitch.mayShare(world);
    }

    @Override
    Object contents() {
        Guest here = here();
        return Arrays.asList(here != null, here != null && here.commands(), world.canGiveCommands(), offerShare(),
                String.valueOf(member()), Hosts.canHost(friend.id()), problem);
    }

    @Override
    public void tick() {
        Hosts.people();
        // Gone from the world, and can't open it: nothing is left to do about them.
        if (here() == null && !(Hosts.owns() && member() != null) && Ui.shown() == this) {
            onClose();
            return;
        }
        super.tick();
    }

    @Override
    void say(String problem) {
        this.problem = problem;
    }

    @Override
    int titleY() {
        return titleY;
    }

    @Override
    void build(int left) {
        String name = title.getString();
        Guest here = here();
        Member member = member();
        boolean share = offerShare();
        boolean commands = here != null && world.canGiveCommands();
        boolean owner = member != null && Hosts.owns() && member.role() != Role.OWNER;
        int x = width / 2 - W / 2;
        int rows = 1 + (share ? 1 : 0) + (owner ? 1 : 0) + (commands ? 1 : 0) + (here != null ? 1 : 0);
        int y = Math.max(34, (height - rows * ROW) / 2);
        titleY = y - 26;
        draw(draw -> {
            Guest now = here();
            String line = now == null ? "" : now.pingMs() > 0 ? Words.get("player.playing.ping", now.pingMs()) : Words.get("share.playing");
            draw.centered(line, width / 2, titleY + 12, Ui.GREY);
        });
        if (share) {
            // ON only once they accepted: until then the invite waits for them, and OFF takes it back.
            Hosts.CanHost now = member != null ? Hosts.CanHost.ON : Hosts.canHost(friend.id());
            String state = Words.get(now == Hosts.CanHost.ON ? "on" : now == Hosts.CanHost.ASKED ? "player.asked" : "off");
            button(x, y, W, fit(Words.get("player.share", state), W - 10), () -> {
                problem = "";
                if (now == Hosts.CanHost.ON) remove(member, name);
                else if (now == Hosts.CanHost.ASKED) Hosts.letHost(friend.id(), false, said -> problem = said);
                else add(name);
            });
            y += ROW;
        }
        if (owner) {
            button(x, y, W, Words.get("shared.make_owner"), () -> makeOwner(member, name));
            y += ROW;
        }
        if (commands) {
            boolean on = here.commands();
            button(x, y, W, Words.get("friends.commands", Words.get(on ? "on" : "off")), Words.get("friends.commands.hint"),
                    () -> world.allowCommands(friend.id(), !on));
            y += ROW;
        }
        if (here != null) {
            Person person = here.person();
            int half = W / 2 - 4;
            button(x, y, half, Words.get("friends.remove"), () -> {
                world.remove(person);
                onClose();
            });
            button(x + W - half, y, half, Words.get("friends.block"), () -> {
                world.block(person);
                onClose();
            });
            y += ROW;
        }
        if (!problem.isEmpty()) y = wrong(y, problem, W) + 2;
        button(x, y, W, Words.get("friends.done"), this::onClose);
    }

    /** Asks first, with what a co-host can do; the page with the link for who lacks the mod says it itself. */
    private void add(String name) {
        Person person = new Person(friend.id(), friend.name());
        if (!ShareSwitch.on(world)) {
            // Turning sharing on shows on the Friends screen.
            ShareSwitch.press(world, person, back());
        } else if (Hosts.mayLetHost(friend.id())) {
            Ui.show(new AskPage(Words.get("turn_on.title"), Words.get("player.share.line", name), Words.get("share.make"), () -> {
                Ui.show(this);
                ShareSwitch.press(world, person, this);
            }, this));
        } else {
            ShareSwitch.press(world, person, this);
        }
    }

    private void remove(Member m, String name) {
        Ui.show(new AskPage(Words.get("shared.remove.title"), Words.get("shared.remove.ask", name), Words.get("shared.remove"), () -> {
            Ui.show(this);
            Hosts.remove(m, said -> problem = said);
        }, this));
    }

    private void makeOwner(Member m, String name) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        Ui.show(new AskPage(Words.get("shared.make_owner"), Words.get("shared.make_owner.ask", name), Words.get("shared.make_owner"), () -> {
            Ui.show(this);
            Local.worlds().passOwnership(w.id(), m.member(), a -> Ui.game().execute(() -> {
                problem = a.ok() ? "" : Words.get("failed");
                Local.worlds().refresh(SharedScreens.me());
                Hosts.peopleChanged();
            }));
        }, this));
    }
}
