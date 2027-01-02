package com.overlobby.mod.client;

import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.FriendsLayout;
import com.overlobby.shared.SaveLines;
import com.overlobby.shared.Words;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** Friends, Settings: what is set once or needed seldom. */
final class SettingsPage extends Page {
    private static final URI TERMS = URI.create("https://overlobby.com/terms");
    private static final URI DOWNLOAD = URI.create("https://overlobby.com/minecraft/?utm_source=minecraft-mod");

    private static final URI WEBSITE = URI.create("https://overlobby.com/?utm_source=minecraft-mod");
    /** Above the first button: the title. */
    private static final int TOP = 20;

    private record Entry(String text, boolean active, Runnable action) {}

    private String problem = "";
    private int titleY;

    SettingsPage(WorldSide world, Screen back) {
        super(world, back, Words.get("settings.title"));
    }

    @Override
    Object contents() {
        return Arrays.asList(entries().stream().map(e -> e.text() + e.active()).toList(), problem, sizeShown(), sizeShown() && SaveLines.nearlyFull(save()));
    }

    @Override
    int titleY() {
        return titleY;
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

    private List<Entry> entries() {
        List<Entry> all = new ArrayList<>();
        boolean asks = world.sharing().door().asks();
        all.add(new Entry(Words.get("lan.ask", Words.get(asks ? "on" : "off")), true, () -> world.sharing().ask(!asks)));
        if (world.sharing().isShared()) {
            all.add(new Entry(Words.get("location.button", location()), true, () -> Ui.show(new LocationPage(world, this))));
        }
        if (world.sharing().isShared() && !world.pages().discord().isEmpty()) {
            all.add(new Entry(Words.get("settings.discord"), true, this::discord));
        }
        boolean on = ShareSwitch.on(world);
        World w = on ? SharedScreens.hosted() : null;
        if (w == null || w.role() == Role.OWNER) {
            // The only place that names it to a host without one: nothing asks for it.
            String why = ShareSwitch.whyNot(world);
            all.add(new Entry(Words.get("share.add"), !why.isEmpty() || ShareSwitch.mayShare(world), () -> {
                problem = "";
                if (why.isEmpty()) ShareSwitch.press(world, null, on ? this : back());
                else Ui.show(new NoticePage(why, this));
            }));
        }
        if (w != null && w.role() == Role.OWNER) {
            all.add(new Entry(Words.get("shared.off"), true, () -> stopSharing(w)));
        } else if (w != null) {
            // Leaving needs this account's place in the world, known once the people are read.
            People p = Hosts.people();
            all.add(new Entry(Words.get("shared.leave"), p != null && !p.me().isEmpty(), () -> leave(w)));
        }
        if (!on && world.sharing().gameOnline()) {
            // With co-hosts, the game is the world's: "Remove co-hosts" is the way back.
            all.add(new Entry(Words.get("friends.stop"), true, () -> Hosting.goOffline(world)));
        }
        if (w != null) all.add(new Entry(Words.get("rewind.button"), true, () -> Ui.show(new RewindPage(w.id(), w.name(), this))));
        int blocked = world.sharing().door().blocked().size();
        if (blocked > 0) all.add(new Entry(Words.get("friends.blocked", blocked), true, () -> Ui.show(new BlockedPage(world, this))));
        String newer = world.state().newerVersion();
        if (!newer.isEmpty()) all.add(new Entry(Words.get("friends.update", Words.clean(newer, 20)), true, () -> Ui.browse(DOWNLOAD)));
        return all;
    }

    @Override
    void build(int left) {
        List<Entry> all = entries();
        int rows = (all.size() + 1) / 2 * ROW;
        int size = sizeShown() ? FriendsLayout.SIZE + 8 : 0;
        int wrong = problem.isEmpty() ? 0 : wrongLines(problem, WIDTH) * LINE + 2;
        titleY = Math.max(6, (height - TOP - rows - size - wrong - 8 - ROW - 14) / 2);
        int top = titleY + TOP;
        for (int i = 0; i < all.size(); i++) {
            Entry e = all.get(i);
            // One alone in the last row stands in the middle.
            boolean alone = i == all.size() - 1 && i % 2 == 0;
            int x = alone ? width / 2 - HALF / 2 : left + i % 2 * (HALF + 10);
            button(x, top + i / 2 * ROW, HALF, fit(e.text(), HALF - 8), e.action()).active = e.active();
        }
        int y = top + rows + 4;
        if (size > 0) size(left, y + 2, WIDTH);
        y += size;
        if (!problem.isEmpty()) wrong(y, problem, WIDTH);
        y += wrong + 4;
        centred(y, Words.get("friends.done"), this::onClose);
        String website = Words.get("friends.website");
        String terms = Words.get("friends.terms");
        int x = (width - font.width(website) - 14 - font.width(terms)) / 2;
        link(x, y + 28, website, () -> Ui.browse(WEBSITE));
        link(x + font.width(website) + 14, y + 28, terms, () -> Ui.browse(TERMS));
    }

    /** On the website: Discord's own screen asks where to post. It needs an account, so a guest signs in first. */
    private void discord() {
        if (ShareSwitch.on(world) || !world.state().account().isEmpty()) {
            Ui.browse(URI.create(world.pages().discord()));
            return;
        }
        Ui.show(new AskPage(Words.get("settings.discord.title"), Words.get("settings.discord.line"), Words.get("sign_in"), () -> {
            Ui.show(this);
            Hosts.signIn(true);
        }, this));
    }

    private void stopSharing(World w) {
        Ui.show(new AskPage(Words.get("turn_off.title"), Words.get("turn_off.line", Words.clean(w.name(), 64)), Words.get("shared.off"), () -> {
            problem = "";
            Ui.show(this);
            ShareSwitch.turnOff(w.id(), ok -> problem = ok ? "" : Words.get("failed"));
        }, this));
    }

    private void leave(World w) {
        Ui.show(new AskPage(Words.get("leave_world.title"), Words.get("leave_world.line", Words.clean(w.name(), 64)), Words.get("shared.leave"),
                () -> ShareSwitch.leave(w.id()), this));
    }
}
