package com.overlobby.mod.client;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.BrowserLink;
import com.overlobby.shared.Door.Waiting;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** Pause menu, Friends: the address, who is on, who waits, and what is wrong. */
final class FriendsPage extends Page {
    private static final URI TERMS = URI.create("https://overlobby.com/terms");
    private static final URI DOWNLOAD = URI.create("https://overlobby.com/minecraft");

    private int page;
    private int copiedTicks;
    /** The sign-in link, if no browser came for it. */
    private volatile URI unopened;

    FriendsPage(WorldSide world, Screen back) {
        super(world, back, Words.get("friends.title"));
    }

    /** One line of the list: someone who waits, or someone who plays. */
    private record Row(Person person, boolean waits, boolean commands) {}

    private List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        for (Waiting one : world.sharing().door().waiting()) rows.add(new Row(one.person(), true, false));
        for (Guest one : world.guests()) rows.add(new Row(one.person(), false, one.commands()));
        return rows;
    }

    @Override
    Object contents() {
        State state = world.state();
        return List.of(rows(), world.sharing().isShared(), world.refusal(), state.phase(), state.problem(),
                state.address(), guestLine(), state.newerVersion(), location(), world.canGiveCommands(),
                world.sharing().people().blocked().size(), voiceFails(), copiedTicks > 0, world.sharing().door().asks(), unopened != null);
    }

    @Override
    public void tick() {
        if (copiedTicks > 0) copiedTicks--;
        super.tick();
    }

    private String guestLine() {
        return Words.daysLeft(world.state(), System.currentTimeMillis() / 1000);
    }

    private String location() {
        State state = world.state();
        if (state.chosenSite().isEmpty()) return Words.get("location.automatic");
        return state.locations().stream()
                .filter(one -> one.site().equals(state.chosenSite()))
                .map(one -> Words.clean(one.name(), 40))
                .findFirst()
                .orElse(Words.clean(state.chosenSite(), 40));
    }

    private boolean voiceFails() {
        State state = world.state();
        return state.phase() == Phase.OPEN && world.sharing().has(Overlobby.VOICE)
                && state.extra(Overlobby.VOICE).filter(one -> !one.working()).isPresent();
    }

    @Override
    void build(int left) {
        State state = world.state();
        boolean shared = world.sharing().isShared();
        boolean ended = state.phase() == Phase.SIGN_IN;
        int right = left + WIDTH;
        int top = 28;

        if (shared && !state.address().isEmpty()) {
            String address = fit(Words.clean(state.address(), 253), WIDTH - 110);
            draw(draw -> draw.text(address, left, 34, ended ? Ui.GREY : Ui.LIME));
            button(right - 100, top, 100, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy"), () -> {
                Ui.copy(state.address());
                copiedTicks = 30;
            });
            top += ROW;
        }

        String status = fit(world.refusal().isEmpty() ? Words.status(state) : world.refusal(), WIDTH - 14);
        boolean good = world.refusal().isEmpty() && state.phase() == Phase.OPEN;
        int statusY = top + 4;
        draw(draw -> {
            draw.box(left, statusY, 7, 7, good ? Ui.LIME : shared ? Ui.AMBER : Ui.GREY);
            draw.text(status, left + 12, statusY, Ui.WHITE);
        });
        top += 18;

        // From the bottom up, so the list gets what is left.
        int bottom = height - 28;
        button(width / 2 + 5, bottom, 150, Words.get("friends.done"), this::onClose);
        if (shared) {
            button(width / 2 - 155, bottom, 150, Words.get("friends.stop"), world::unshare);
        } else {
            button(width / 2 - 155, bottom, 150, Words.get("friends.start"), this::goOnline);
        }
        if (shared) {
            bottom -= ROW;
            int blocked = world.sharing().people().blocked().size();
            button(left, bottom, 150, fit(Words.get("location.button", location()), 140),
                    () -> Ui.show(new LocationPage(world, this)));
            if (blocked > 0) {
                button(left + 160, bottom, 150, Words.get("friends.blocked", blocked),
                        () -> Ui.show(new BlockedPage(world, this)));
            }
            bottom -= ROW;
            boolean asks = world.sharing().door().asks();
            button(left, bottom, WIDTH, Words.get("lan.ask", Words.get(asks ? "on" : "off")), () -> {
                world.sharing().ask(!asks);
                rebuild();
            });
        }
        if (!state.newerVersion().isEmpty()) {
            bottom -= ROW;
            String update = Words.get("friends.update", Words.clean(state.newerVersion(), 20));
            button(left, bottom, WIDTH, update, () -> Ui.browse(DOWNLOAD));
        }
        if (!state.account().isEmpty()) unopened = null;
        URI link = unopened;
        String guest = link == null ? guestLine() : Words.get("friends.no_browser");
        if (shared && (ended || !guest.isEmpty())) {
            bottom -= ROW;
            int y = bottom + 6;
            draw(draw -> draw.text(guest, left, y, Ui.WHITE));
            if (link != null) {
                button(right - 110, bottom, 110, Words.get("friends.copy_link"), () -> {
                    Ui.copy(link.toString());
                    // It doesn't work for long. Pressing "Sign in" again gives a new one.
                    unopened = null;
                });
            } else {
                button(right - 110, bottom, 110, Words.get(ended ? "friends.sign_in" : "friends.keep"), this::signIn);
            }
            button(right - 155, bottom, 42, Words.get("friends.terms"), () -> Ui.browse(TERMS));
        }
        if (voiceFails()) {
            bottom -= 12;
            int y = bottom;
            draw(draw -> draw.text(Words.get("friends.voice"), left, y, Ui.AMBER));
        }
        if (shared) list(left, top, bottom);
    }

    private void list(int left, int top, int bottom) {
        List<Row> rows = rows();
        if (rows.isEmpty()) {
            if (world.state().phase() == Phase.OPEN) {
                draw(draw -> draw.text(Words.get("friends.nobody"), left, top + 6, Ui.GREY));
            }
            return;
        }
        int fits = Math.max(1, (bottom - top) / ROW);
        boolean pages = rows.size() > fits;
        if (pages) fits = Math.max(1, fits - 1);
        int last = (rows.size() - 1) / fits;
        page = Math.min(page, last);
        int y = top;
        for (Row row : rows.subList(page * fits, Math.min(rows.size(), (page + 1) * fits))) {
            row(row, left, y);
            y += ROW;
        }
        if (pages) {
            button(left, y, WIDTH, (page + 1) + " / " + (last + 1), () -> {
                page = page == last ? 0 : page + 1;
                rebuild();
            });
        }
    }

    private void row(Row row, int left, int y) {
        int right = left + WIDTH;
        Person person = row.person();
        if (row.waits()) {
            String text = fit(person.name() + " " + Words.get("friends.waiting"), WIDTH - 88);
            draw(draw -> draw.text(text, left, y + 6, Ui.WHITE));
            button(right - 83, y, 44, Words.get("friends.let_in"), () -> world.sharing().door().letIn(person));
            button(right - 36, y, 36, Words.get("friends.block"), () -> world.block(person));
            return;
        }
        boolean commands = world.canGiveCommands();
        // Room for 16 of the widest letters, the longest name there is, and for the ping.
        int buttons = commands ? 171 : 83;
        String name = fit(person.name(), WIDTH - buttons - 42);
        draw(draw -> {
            draw.text(name, left, y + 6, Ui.WHITE);
            // Nothing until the game has measured it.
            world.guests().stream()
                    .filter(guest -> guest.person().id().equals(person.id()) && guest.pingMs() > 0)
                    .findFirst()
                    .ifPresent(guest -> draw.text(Words.get("friends.ping", guest.pingMs()),
                            right - buttons - 40, y + 6, Ui.GREY));
        });
        if (commands) {
            button(right - 171, y, 85,
                    Words.get("friends.commands", Words.get(row.commands() ? "on" : "off")),
                    Words.get("friends.commands.hint"),
                    () -> world.allowCommands(person.id(), !row.commands()));
        }
        button(right - 83, y, 44, Words.get("friends.remove"), () -> world.remove(person.id()));
        button(right - 36, y, 36, Words.get("friends.block"), () -> world.block(person));
    }

    private void goOnline() {
        if (world.isPublished()) {
            world.share();
        } else {
            LanButtons.openLanScreen(world);
        }
    }

    private void signIn() {
        world.sharing().signIn(link -> BrowserLink.open(link,
                page -> Ui.game().execute(() -> Ui.browse(page)), () -> unopened = link));
    }
}
