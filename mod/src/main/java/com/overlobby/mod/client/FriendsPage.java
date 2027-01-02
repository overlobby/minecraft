package com.overlobby.mod.client;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.People;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.mod.WorldSaving;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.Door.Missed;
import com.overlobby.shared.Door.Waiting;
import com.overlobby.shared.Friends;
import com.overlobby.shared.Friends.Friend;
import com.overlobby.shared.FriendsLayout;
import com.overlobby.shared.FriendsLayout.Box;
import com.overlobby.shared.FriendsLayout.Crowd;
import com.overlobby.shared.Invite;
import com.overlobby.shared.Person;
import com.overlobby.shared.SaveLines;
import com.overlobby.shared.Tries;
import com.overlobby.shared.Words;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

/**
 * Pause menu, Friends: who is here, and the invite to send. The logo beside the world's name says that friends
 * can join; words come under it only when there is more to say. Who can open the world without this computer
 * has a key.
 */
final class FriendsPage extends Page {
    static final URI DISCORD = URI.create("https://overlobby.com/chat");
    private static final int POINTED = 0x40FFFFFF;
    /** Over the head of somebody who is not here. */
    private static final int AWAY = 0x80101018;
    /** The logo while friends can't join. */
    private static final int OFF = 0xFF8A8A8A;
    private static final int HEAD_SPOT = 50;

    /** How long "Copied" stays after going online, in ticks: longer, as nobody pressed for it. */
    private static final int ONLINE_TICKS = 60;

    private int copiedTicks;
    /** "Go online" was pressed on this page, which copies the address once there is one. */
    private boolean copyOnceOpen;
    /** It was the invite, not the address. */
    private boolean copiedInvite;
    /** Why letting a friend open the world did not work. */
    private String problem = "";
    /** Let in after their try was over: they have to try again. Empty: nobody. */
    private String comesBack = "";
    /** The last try that failed when they were let in: a newer one is worth more than "can join now". */
    private Tries.Try failedBefore;
    /** Who has Let in and Block, from the top, and since when; null: not shown yet. */
    private List<UUID> rows;
    private long rowsSince;

    FriendsPage(WorldSide world, Screen back) {
        super(world, back, worldName(world));
        // Sharing needs them counted. They are only read here.
        if (WorldSaving.canStandStill()) Local.mods();
    }

    private static String worldName(WorldSide world) {
        return Words.clean(world.server().getWorldData().getLevelName(), 64);
    }

    @Override
    void say(String problem) {
        this.problem = problem;
    }

    /** Who plays here now, then who can open the world and is away. */
    private List<Friend> friends() {
        People p = ShareSwitch.on(world) ? Hosts.people() : null;
        Friends all = Hosts.friends(world, p);
        return Stream.concat(all.join().stream(), all.share().stream().filter(f -> !f.me())).toList();
    }

    /** Shared, but who can open it is not read yet. */
    private boolean loading() {
        return SharedScreens.hosted() != null && ShareSwitch.on(world) && Hosts.people() == null;
    }

    private void copy(int ticks) {
        copied(address(), ticks, false);
    }

    private void copied(String text, int ticks, boolean invite) {
        Ui.copy(text);
        copiedTicks = ticks;
        copiedInvite = invite;
    }

    @Override
    Object contents() {
        SharedScreens.Line state = state();
        return Arrays.asList(friends(), waiting(), loading(), world.sharing().isShared(), open(), address(), invite(), copiedInvite, guestLine(),
                ended(), copiedTicks > 0, asked(), world.tries().last(), missed(), comesBack, state.wrong() ? state.text() : state.text().isEmpty(),
                ShareSwitch.waitsForEmail(), nearlyFull(), CleanUpPage.can(SharedScreens.hosted()));
    }

    private List<Person> waiting() {
        return world.sharing().door().waiting().stream().map(Waiting::person).toList();
    }

    private List<Missed> missed() {
        return world.sharing().door().missed();
    }

    private List<Person> asked() {
        return world.guests().stream().map(Guest::person).filter(p -> Hosts.canHost(p.id()) == Hosts.CanHost.ASKED).toList();
    }

    @Override
    public void tick() {
        if (copiedTicks > 0) copiedTicks--;
        if (!comesBack.isEmpty() && (world.guests().stream().anyMatch(g -> g.person().name().equals(comesBack))
                || !Objects.equals(world.tries().last(), failedBefore) && world.tries().last() != null)) comesBack = "";
        if (copyOnceOpen && open() && !address().isEmpty()) {
            copyOnceOpen = false;
            copy(ONLINE_TICKS);
        }
        super.tick();
    }

    /** Another page, or none: the address is not copied over what the person does then. */
    @Override
    public void removed() {
        super.removed();
        copyOnceOpen = false;
    }

    /** Drawn with the logo. */
    @Override
    int titleY() {
        return -1;
    }

    /** How long a guest's address lasts; empty when it has no end, as a shared world's. */
    private String guestLine() {
        if (!world.sharing().gameOnline() || ShareSwitch.on(world)) return "";
        return Words.daysLeft(world.state(), System.currentTimeMillis() / 1000);
    }

    /** A guest's address is over, and signing in brings it back. */
    private boolean ended() {
        return world.sharing().gameOnline() && !ShareSwitch.on(world) && world.state().phase() == Phase.SIGN_IN;
    }

    /**
     * The address friends join with. While the world is shared, the world's, which works whoever hosts:
     * the same one the game had when sharing was turned on here.
     */
    private String address() {
        return ShareSwitch.on(world) ? ShareSwitch.address() : world.state().address();
    }

    /** What "Copy invite" copies; empty until there is a page to send. */
    private String invite() {
        return Invite.message(world.pages().invite(), address(), Mod.gameVersion());
    }

    private boolean open() {
        if (!world.refusal().isEmpty()) return false;
        if (!ShareSwitch.on(world)) return world.state().phase() == Phase.OPEN;
        return SharedScreens.hosted() != null && SharedScreens.status().phase() == Worlds.Phase.HOSTING;
    }

    private boolean voiceFails() {
        State state = world.state();
        return open() && world.sharing().has(Overlobby.VOICE)
                && state.extra(Overlobby.VOICE).filter(one -> !one.working()).isPresent();
    }

    private boolean nearlyFull() {
        return sizeShown() && SaveLines.nearlyFull(save());
    }

    /** What is said under the world's name: the worst thing there is to say; empty when the logo says it all. */
    private SharedScreens.Line state() {
        if (!world.refusal().isEmpty()) return new SharedScreens.Line(world.refusal(), true);
        if (!problem.isEmpty()) return new SharedScreens.Line(problem, true);
        boolean on = ShareSwitch.on(world);
        SharedScreens.Line saved = SharedScreens.saveLine();
        if (on && SaveLines.full(save())) return new SharedScreens.Line(Words.get("save.full"), true);
        if ((on || ShareSwitch.failedToTurnOn()) && saved.wrong()) return saved;
        if (nearlyFull()) return new SharedScreens.Line(Words.get("save.almost_full"), true);
        if (voiceFails()) return new SharedScreens.Line(Words.get("friends.voice"), true);
        if (!comesBack.isEmpty() && open()) return new SharedScreens.Line(Words.get("friends.come_back", comesBack), false);
        if (on) return open() ? saved : new SharedScreens.Line(Words.get("status.closed") + " · " + saved.text(), false);
        Phase phase = world.state().phase();
        // "Go online" says it.
        if (phase == Phase.OPEN || phase == Phase.CLOSED && !world.sharing().isShared()) return new SharedScreens.Line("", false);
        return new SharedScreens.Line(Words.status(world.state()), phase == Phase.PROBLEM || phase == Phase.SIGN_IN);
    }

    private record Text(String text, int color) {}

    /** What is said under the state: what sharing still needs, or what to do while nobody is here. */
    private List<Text> notes(boolean nobody, int room) {
        List<Text> all = new ArrayList<>();
        if (ShareSwitch.waitsForEmail()) {
            // It goes on by itself, and friends can join meanwhile.
            note(all, Words.get("share.email.title"), Ui.WHITE, room);
            note(all, Words.get("share.email.line"), Ui.GREY, room);
        } else if (nobody && loading()) {
            note(all, Words.get("shared.loading"), Ui.GREY, room);
        } else if (nobody && open() && comesBack.isEmpty()) {
            Tries.Try failed = world.tries().last();
            if (failed != null) {
                note(all, Words.get("tried.both", failed.title(), failed.line(Mod.gameVersion())), Ui.AMBER, room);
            } else if (invite().isEmpty()) {
                // The invite says how to join; an address alone doesn't.
                note(all, Words.get("friends.send") + " " + Words.get("friends.send.how", Mod.gameVersion()), Ui.GREY, room);
            }
        }
        return all;
    }

    private void note(List<Text> to, String text, int color, int room) {
        for (String line : Ui.wrap(font, text, room)) to.add(new Text(line, color));
    }

    @Override
    void build(int left) {
        int room = Math.min(WIDTH, width - 24);
        List<Friend> playing = friends();
        List<Person> waiting = waiting();
        List<Missed> missed = missed();
        boolean nobody = playing.isEmpty() && waiting.isEmpty() && missed.isEmpty();
        SharedScreens.Line state = state();
        int stateLines = state.text().isEmpty() ? 0 : state.wrong() ? wrongLines(state.text(), room) : Ui.wrap(font, state.text(), room).size();
        List<Text> notes = notes(nobody, room);
        boolean email = ShareSwitch.waitsForEmail();
        String address = world.sharing().isShared() ? Words.clean(address(), 253) : "";
        List<String> read = lines(address, room);
        String guest = guestLine();
        String keep = Words.get("friends.keep");
        boolean oneRow = font.width(guest) + font.width("  ") + font.width(keep) <= width - 24;
        FriendsLayout at = FriendsLayout.of(width, height, stateLines + notes.size() + (email ? 1 : 0),
                FriendsLayout.wanted(waiting.size() + Math.min(missed.size(), playing.isEmpty() ? missed.size() : 2), playing.size()),
                nearlyFull(), read.size(), guest.isEmpty() ? 0 : oneRow ? 1 : 2);

        name(at.title());
        int y = state(at.lines(), state, stateLines, room);
        for (Text one : notes) {
            int lineY = y;
            draw(draw -> draw.centered(one.text(), width / 2, lineY, one.color()));
            y += LINE;
        }
        if (email) link(width / 2 - font.width(Words.get("cancel")) / 2, y, Words.get("cancel"), ShareSwitch::stopWaiting);
        people(at.people(), playing, waiting, missed);
        int x = width / 2 - FriendsLayout.WIDTH / 2;
        if (nearlyFull()) size(x, at.size(), FriendsLayout.WIDTH);
        mainButton(x, at.button(), address);
        address(at.address(), address, read);
        if (!guest.isEmpty()) guest(at.guest(), guest, keep, oneRow);
        int half = FriendsLayout.WIDTH / 2 - 2;
        button(x, at.bottom(), half, fit(Words.get("friends.settings"), half - 8), () -> Ui.show(new SettingsPage(world, this)));
        button(x + half + 4, at.bottom(), half, fit(Words.get("friends.done"), half - 8), this::onClose);
        corner();
    }

    /** The world's name, and the logo in the colour of how it is doing. */
    private void name(int y) {
        int logo = Draw.LOGO + 5;
        String name = fit(title.getString(), width - 20 - logo);
        int x = (width - font.width(name) - logo) / 2;
        // Only for its words: nothing is pressed here.
        Spot spot = addRenderableWidget(new Spot(x, y - 2, logo + font.width(name), Draw.LOGO, Words.get(open() ? "status.open" : "status.closed"), font, () -> {}));
        spot.hint();
        spot.active = false;
        draw(draw -> {
            draw.logo(x, y - 2, state().wrong() ? Ui.AMBER : open() ? Ui.LIME : OFF);
            draw.text(name, x + logo, y, Ui.WHITE);
        });
    }

    /** Returns the y below it. */
    private int state(int y, SharedScreens.Line state, int lines, int room) {
        if (lines == 0) return y;
        if (state.wrong()) {
            wrong(y, state.text(), room);
        } else if (lines > 1) {
            lines(y, state.text(), Ui.GREY, room);
        } else {
            // Read anew each time: "Saved 20 seconds ago" goes on without new buttons.
            draw(draw -> draw.centered(fit(state().text(), width - 24), width / 2, y, Ui.GREY));
        }
        return y + lines * LINE;
    }

    /** Where to find us, and where to report a bug: their names show when pointed at. */
    private void corner() {
        int y = height - Draw.BUG - 7;
        Spot chat = addRenderableWidget(new Spot(6, y - 2, Draw.BUG + 3, Draw.BUG + 4, Words.get("friends.discord.hint"), font, () -> Ui.browse(DISCORD)));
        chat.hint();
        int x = 6 + Draw.BUG + 7;
        Spot bug = addRenderableWidget(new Spot(x - 2, y - 2, Draw.BUG + 4, Draw.BUG + 4, Words.get("report.title"), font,
                () -> Ui.show(new ReportPage(this, "FriendsPage", false, null))));
        bug.hint();
        draw(draw -> {
            draw.chat(6, y, chat.pointed() ? Ui.WHITE : Ui.GREY);
            draw.bug(x, y, bug.pointed() ? Ui.WHITE : Ui.GREY);
        });
    }

    private void people(Box people, List<Friend> playing, List<Person> waiting, List<Missed> missed) {
        int shown = FriendsLayout.waitingShown(people, waiting.size());
        for (int i = 0; i < shown; i++) waits(waiting.get(i), people.y() + i * FriendsLayout.ROW);
        int more = FriendsLayout.missedShown(people, shown, missed.size(), playing.size());
        List<UUID> now = Stream.concat(waiting.stream().limit(shown), missed.stream().limit(more).map(Missed::person)).map(Person::id).toList();
        if (rows != null && !rows.isEmpty() && !now.equals(rows)) rowsSince = System.currentTimeMillis();
        rows = now;
        for (int i = 0; i < more; i++) missed(missed.get(i), people.y() + (shown + i) * FriendsLayout.ROW);
        crowd(people.below((shown + more) * FriendsLayout.ROW), playing);
    }

    /** The one thing to do next: go online, get the address back, or send friends the invite. */
    private void mainButton(int x, int y, String address) {
        int w = FriendsLayout.WIDTH;
        if (!world.sharing().isShared()) {
            button(x, y, w, Words.get("friends.start"), this::goOnline);
        } else if (ended()) {
            button(x, y, w, Words.get("sign_in"), this::signIn);
        } else if (address.isEmpty() || invite().isEmpty()) {
            button(x, y, w, copyText("friends.copy", false), () -> copy(COPIED_TICKS)).active = !address.isEmpty();
        } else {
            String invite = invite();
            button(x, y, w, copyText("friends.invite", true), () -> copied(invite, COPIED_TICKS, true));
        }
    }

    /** To read out to somebody, or to copy with a click. */
    private void address(int y, String address, List<String> read) {
        if (read.isEmpty()) return;
        // The button says it where that copies the address.
        boolean copied = copiedTicks > 0 && !copiedInvite && !invite().isEmpty();
        List<String> text = copied ? List.of(Words.get("friends.copied")) : read;
        int wide = read.stream().mapToInt(font::width).max().orElse(0);
        Spot spot = addRenderableWidget(new Spot((width - wide) / 2, y - 1, wide, read.size() * LINE, Words.get(copied ? "friends.copied" : "friends.copy"), font,
                () -> copy(COPIED_TICKS)));
        draw(draw -> {
            int color = spot.pointed() ? Ui.LIME : Ui.WHITE;
            for (int i = 0; i < text.size(); i++) {
                String line = text.get(i);
                int x = (width - font.width(line)) / 2;
                if (copied) draw.text(line, x, y + i * LINE, Ui.WHITE);
                else link(draw, line, x, y + i * LINE, color);
            }
        });
    }

    /** "Copied" stays a moment on what was pressed. */
    private String copyText(String key, boolean invite) {
        return Words.get(copiedTicks > 0 && copiedInvite == invite ? "friends.copied" : key);
    }

    /** An address in one line, or in two from its first dot; none when there is none. */
    private List<String> lines(String address, int room) {
        if (address.isEmpty()) return List.of();
        int dot = address.indexOf('.');
        if (dot <= 0 || font.width(address) <= room) return List.of(fit(address, room));
        return List.of(fit(address.substring(0, dot), room), fit(address.substring(dot), room));
    }

    /** A guest's address: how long it lasts, and the way to keep it. */
    private void guest(int y, String text, String keep, boolean oneRow) {
        int gap = font.width("  ");
        int x = oneRow ? (width - font.width(text) - gap - font.width(keep)) / 2 : (width - font.width(text)) / 2;
        draw(draw -> draw.text(text, x, y, Ui.GREY));
        if (oneRow) link(x + font.width(text) + gap, y, keep, this::signIn);
        else link((width - font.width(keep)) / 2, y + LINE, keep, this::signIn);
    }

    private void signIn() {
        problem = "";
        Hosts.signIn();
    }

    private void goOnline() {
        copyOnceOpen = Hosting.goOnline(world);
        problem = copyOnceOpen ? "" : Words.get("failed");
    }

    /** Somebody at the door. */
    private void waits(Person person, int y) {
        row(person, () -> Words.get("friends.asks"), () -> Words.get("friends.asks"), y, () -> world.sharing().door().letIn(person));
    }

    /** Somebody who was at the door, and got no answer. */
    private void missed(Missed one, int y) {
        // Counts on without new buttons.
        row(one.person(), () -> tried(one, ""), () -> tried(one, ".short"), y, () -> {
            failedBefore = world.tries().last();
            world.sharing().door().letIn(one.person());
            comesBack = one.person().name();
        });
    }

    private String tried(Missed one, String length) {
        long minutes = world.sharing().door().minutesSince(one);
        return minutes < 1 ? Words.get("friends.tried.now" + length) : Words.get("friends.tried" + length, minutes);
    }

    /** {@code shorter}: for {@code now} where that would run into the buttons. */
    private void row(Person person, Supplier<String> now, Supplier<String> shorter, int y, Runnable letIn) {
        int x = (width - FriendsLayout.ROW_WIDTH) / 2;
        String block = Words.get("friends.block");
        String let = Words.get("friends.let_in");
        int no = Math.max(36, font.width(block) + 8);
        int yes = Math.max(42, font.width(let) + 8);
        int room = FriendsLayout.ROW_WIDTH - 24 - no - yes - 6;
        String name = fit(person.name(), room);
        draw(draw -> {
            draw.head(person.id(), x, y + 1, FriendsLayout.SMALL_HEAD);
            draw.text(name, x + 24, y + 2, Ui.WHITE);
            String text = now.get();
            draw.text(font.width(text) <= room ? text : fit(shorter.get(), room), x + 24, y + 12, Ui.GREY);
        });
        int right = x + FriendsLayout.ROW_WIDTH;
        Button letButton = button(right - no - yes - 2, y + 1, yes, let, letIn);
        Button blockButton = button(right - no, y + 1, no, block, () -> world.block(person));
        // Somebody else may have come under the mouse right before the click.
        behind(draw -> {
            letButton.active = System.currentTimeMillis() - rowsSince >= AskToast.SETTLE_MS;
            blockButton.active = letButton.active;
        });
    }

    /** People as heads, or as lines when there are many. */
    private void crowd(Box in, List<Friend> all) {
        if (all.isEmpty()) return;
        Crowd crowd = Crowd.of(in, all.size());
        int pages = crowd.pages();
        // Those who wait take all the room for a moment.
        if (pages == 0) return;
        List<Friend> shown = shown(all, crowd.perPage());
        for (int i = 0; i < shown.size(); i++) {
            if (crowd.heads()) head(crowd.cell(i), shown.get(i));
            else line(crowd.cell(i), shown.get(i));
        }
        if (pages == 1) return;
        int middle = in.x() + in.width() / 2;
        String of = Words.get("page.of", page + 1, pages);
        draw(draw -> draw.centered(of, middle, crowd.pager() + 3, Ui.GREY));
        if (page > 0) addRenderableWidget(Ui.turn(middle - 23 - 23, crowd.pager(), false, () -> turn(page - 1)));
        if (page < pages - 1) addRenderableWidget(Ui.turn(middle + 23, crowd.pager(), true, () -> turn(page + 1)));
    }

    private void turn(int to) {
        page = to;
        rebuild();
    }

    /** They were asked to be a co-host, and have not said yes; else empty. */
    private static String now(Friend friend) {
        return !coHost(friend) && Hosts.canHost(friend.id()) == Hosts.CanHost.ASKED ? Words.get("player.asked") : "";
    }

    /** Can open the world without this computer. */
    private static boolean coHost(Friend friend) {
        return !friend.member().isEmpty();
    }

    /** Opens what can be done about them, and says what the key means. */
    private Spot spot(Friend friend, int x, int y, int width, int height) {
        Spot spot = addRenderableWidget(new Spot(x, y, width, height, friend.name(), font, () -> Ui.show(new PlayerPage(world, friend, this))));
        spot.active = PlayerPage.has(friend);
        if (coHost(friend)) spot.hint(Words.get("friends.cohost"));
        return spot;
    }

    private void head(Box cell, Friend friend) {
        int size = FriendsLayout.HEAD;
        int middle = cell.x() + cell.width() / 2;
        int x = middle - size / 2;
        int y = cell.y() + 1;
        String name = fit(friend.name(), cell.width() - 2);
        String now = now(friend);
        Spot spot = spot(friend, middle - Math.min(HEAD_SPOT, cell.width()) / 2, y, Math.min(HEAD_SPOT, cell.width()), cell.height() - 2);
        draw(draw -> {
            head(draw, friend, x, y, size);
            if (spot.active && spot.pointed()) draw.frame(x - 1, y - 1, size + 2, size + 2, Ui.WHITE);
            if (coHost(friend)) draw.picture(Draw.KEY, x + size - 9, y + size - 11, 16);
            draw.centered(name, middle, y + size + 2, friend.here() ? Ui.WHITE : Ui.GREY);
            if (!now.isEmpty()) draw.centered(now, middle, y + size + 11, Ui.GREY);
        });
    }

    private void line(Box cell, Friend friend) {
        int size = FriendsLayout.SMALL_HEAD;
        String now = now(friend);
        String name = fit(friend.name(), cell.width() - size - 8);
        Spot spot = spot(friend, cell.x(), cell.y(), cell.width(), cell.height());
        behind(draw -> {
            if (spot.active && spot.pointed()) draw.box(cell.x(), cell.y(), cell.width(), cell.height(), POINTED);
        });
        draw(draw -> {
            head(draw, friend, cell.x() + 1, cell.y() + 1, size);
            if (coHost(friend)) draw.picture(Draw.KEY, cell.x() + size - 9, cell.y() + size - 11, 12);
            draw.text(name, cell.x() + size + 7, cell.y() + (now.isEmpty() ? 7 : 2), friend.here() ? Ui.WHITE : Ui.GREY);
            if (!now.isEmpty()) draw.text(now, cell.x() + size + 7, cell.y() + 12, Ui.GREY);
        });
    }

    private static void head(Draw draw, Friend friend, int x, int y, int size) {
        draw.head(friend.id() != null ? friend.id() : Ui.unknown(friend.name()), x, y, size);
        if (!friend.here()) draw.box(x, y, size, size, AWAY);
    }
}
