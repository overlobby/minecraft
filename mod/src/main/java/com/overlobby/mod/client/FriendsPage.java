package com.overlobby.mod.client;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Worlds;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.BrowserLink;
import com.overlobby.shared.Door.Waiting;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

/**
 * Pause menu, Friends: the address, who is on, who waits, and what is wrong; and "Shared world", the one
 * way to the world's copy with us.
 */
final class FriendsPage extends Page {
    private static final URI TERMS = URI.create("https://overlobby.com/terms");
    private static final URI DOWNLOAD = URI.create("https://overlobby.com/minecraft");

    private int copiedTicks;
    /** The sign-in link, if no browser came for it. */
    private volatile URI unopened;

    FriendsPage(WorldSide world, Screen back) {
        super(world, back, Words.get("friends.title"));
    }

    /** One line of the list: someone who waits, or someone who plays. */
    private record Row(Person person, boolean waits) {}

    private List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        for (Waiting one : world.sharing().door().waiting()) rows.add(new Row(one.person(), true));
        for (Guest one : world.guests()) rows.add(new Row(one.person(), false));
        return rows;
    }

    @Override
    Object contents() {
        State state = world.state();
        return List.of(rows(), world.sharing().isShared(), world.refusal(), state.phase(), state.problem(),
                address(), guestLine(), state.newerVersion(), location(), world.sharing().door().blocked().size(),
                voiceFails(), copiedTicks > 0, world.sharing().door().asks(), unopened != null,
                ShareSwitch.on(world), SharedScreens.saveLine(), world.sharing().gameOnline(), ShareSwitch.gettingReady());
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

    /**
     * The address friends join with. While the world is shared, the world's, which works whoever hosts:
     * the same one the game had when it was turned on here.
     */
    private String address() {
        if (ShareSwitch.on(world)) return ShareSwitch.address();
        return world.state().address();
    }

    /** What the line under the address says, and whether all is well. */
    private String status() {
        if (!world.refusal().isEmpty()) return world.refusal();
        if (ShareSwitch.on(world)) return Words.get(sharedOpen() ? "status.open" : "status.closed");
        return Words.status(world.state());
    }

    private boolean good() {
        if (!world.refusal().isEmpty()) return false;
        if (ShareSwitch.on(world)) return sharedOpen();
        return world.state().phase() == Phase.OPEN;
    }

    private static boolean sharedOpen() {
        return SharedScreens.hosted() != null && SharedScreens.status().phase() == Worlds.Phase.HOSTING;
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
        String address = address();

        if (shared && !address.isEmpty()) {
            String shown = fit(Words.clean(address, 253), WIDTH - 110);
            draw(draw -> draw.text(shown, left, 34, ended ? Ui.GREY : Ui.LIME));
            button(right - 100, top, 100, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy"), () -> {
                Ui.copy(address);
                copiedTicks = COPIED_TICKS;
            });
            top += ROW;
        }

        String status = fit(status(), WIDTH - 14);
        boolean good = good();
        int statusY = top + 4;
        draw(draw -> {
            draw.box(left, statusY, 7, 7, good ? Ui.LIME : shared ? Ui.AMBER : Ui.GREY);
            draw.text(status, left + 12, statusY, Ui.WHITE);
        });
        top += 18;

        // From the bottom up, so the list gets what is left.
        int bottom = height - 28;
        if (!shared) {
            pair(left, bottom, Words.get("friends.start"), this::goOnline, Words.get("friends.done"), this::onClose);
            return;
        }
        int blocked = world.sharing().door().blocked().size();
        if (blocked > 0) {
            pair(left, bottom, Words.get("friends.blocked", blocked), () -> Ui.show(new BlockedPage(world, this)),
                    Words.get("friends.done"), this::onClose);
        } else {
            centred(bottom, Words.get("friends.done"), this::onClose);
        }
        // Two rows above Done, and the line of the shared world between.
        int second = bottom - ROW - 16;
        boolean on = ShareSwitch.on(world);
        Button sharedButton = button(left, second, HALF, Words.get("shared.button", Words.get(on ? "on" : "off")),
                on ? "" : Words.get("turn_on.line"), () -> {
            if (on) Ui.show(new SharedWorldPage(world, this));
            else ShareSwitch.turnOn(world, this);
        });
        // Its page has nothing to show until the world is shared.
        // Turning it on needs the host in the world.
        sharedButton.active = !ShareSwitch.gettingReady() && !world.isAway();
        // Shared, the game is the world's: "Turn off" in its page is the way back.
        if (world.sharing().gameOnline() && !on) button(left + HALF + 10, second, HALF, Words.get("friends.stop"), world::unshare);
        SharedScreens.Line line = SharedScreens.saveLine();
        if (on || ShareSwitch.failedToTurnOn()) {
            String text = fit(line.text(), WIDTH);
            int lineY = second + ROW;
            int center = text.equals(line.text()) && font.width(text) <= HALF ? left + HALF / 2 : width / 2;
            draw(draw -> draw.centered(text, center, lineY, line.wrong() ? Ui.AMBER : Ui.GREY));
        }
        int first = second - ROW;
        boolean asks = world.sharing().door().asks();
        button(left, first, HALF, fit(Words.get("lan.ask", Words.get(asks ? "on" : "off")), HALF - 10), () -> {
            world.sharing().ask(!asks);
            rebuild();
        });
        button(left + HALF + 10, first, HALF, fit(Words.get("location.button", location()), HALF - 10),
                () -> Ui.show(new LocationPage(world, this)));
        int above = first;
        if (!state.newerVersion().isEmpty()) {
            above -= ROW;
            String update = Words.get("friends.update", Words.clean(state.newerVersion(), 20));
            button(left, above, WIDTH, update, () -> Ui.browse(DOWNLOAD));
        }
        if (!state.account().isEmpty()) unopened = null;
        URI link = unopened;
        String guest = link == null ? guestLine() : Words.get("friends.no_browser");
        if (world.sharing().gameOnline() && !on && (ended || !guest.isEmpty())) {
            above -= ROW;
            int y = above + 6;
            draw(draw -> draw.text(guest, left, y, Ui.WHITE));
            if (link != null) {
                button(right - 110, above, 110, Words.get("friends.copy_link"), () -> {
                    Ui.copy(link.toString());
                    // It doesn't work for long. Pressing "Sign in" again gives a new one.
                    unopened = null;
                });
            } else {
                button(right - 110, above, 110, Words.get(ended ? "sign_in" : "friends.keep"), this::signIn);
            }
            button(right - 155, above, 42, Words.get("friends.terms"), () -> Ui.browse(TERMS));
        }
        if (voiceFails()) {
            above -= 12;
            int y = above;
            draw(draw -> draw.text(Words.get("friends.voice"), left, y, Ui.AMBER));
        }
        list(left, top, above - 4);
    }

    private void list(int left, int top, int bottom) {
        List<Row> rows = rows();
        if (rows.isEmpty()) {
            if (good()) draw(draw -> draw.text(Words.get("friends.nobody"), left, top + 6, Ui.GREY));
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
        if (pages) pager(left, y, WIDTH, last);
    }

    private void row(Row row, int left, int y) {
        int right = left + WIDTH;
        Person person = row.person();
        String name = Words.clean(person.name(), 32);
        if (row.waits()) {
            String text = fit(name + " " + Words.get("friends.waiting"), WIDTH - 100);
            draw(draw -> {
                draw.face(name, left, y + 5);
                draw.text(text, left + 14, y + 6, Ui.WHITE);
            });
            button(right - 92, y, 50, Words.get("friends.let_in"), () -> world.sharing().door().letIn(person));
            button(right - 38, y, 38, Words.get("friends.block"), () -> world.block(person));
            return;
        }
        String shown = fit(name, WIDTH - 70);
        draw(draw -> {
            draw.face(name, left, y + 5);
            // Nothing until the game has measured it.
            world.guests().stream()
                    .filter(guest -> guest.person().id().equals(person.id()) && guest.pingMs() > 0)
                    .findFirst()
                    .ifPresent(guest -> {
                        String ping = Words.get("friends.ping", guest.pingMs());
                        draw.text(ping, right - draw.font().width(ping), y + 6, Ui.GREY);
                    });
        });
        // The name opens what can be done about this player.
        name(left + 14, y + 6, WIDTH - 70, shown, () -> Ui.show(new PlayerPage(world, person, this)));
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
