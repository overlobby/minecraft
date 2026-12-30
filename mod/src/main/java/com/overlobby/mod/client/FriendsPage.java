package com.overlobby.mod.client;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Save;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSaving;
import com.overlobby.mod.Mod;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.Door.Missed;
import com.overlobby.shared.Door.Waiting;
import com.overlobby.shared.Friends;
import com.overlobby.shared.Friends.Friend;
import com.overlobby.shared.FriendsLayout;
import com.overlobby.shared.FriendsLayout.Box;
import com.overlobby.shared.FriendsLayout.Crowd;
import com.overlobby.shared.Person;
import com.overlobby.shared.SaveLines;
import com.overlobby.shared.Tries;
import com.overlobby.shared.Words;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;

/**
 * Pause menu, Friends: who joins, and the address to send them. Once the world has co-hosts, they are on the
 * right, with the link that makes one. Until then a friend who has played for long is offered as one: a new
 * host has one thing to send, not two. Above it all whether friends can join, and what is wrong.
 */
final class FriendsPage extends Page {
    private static final URI WEBSITE = URI.create("https://overlobby.com/?utm_source=minecraft-mod");
    private static final URI DISCORD = URI.create("https://overlobby.com/chat");
    private static final int INSIDE = 0xA0101018;
    private static final int JOIN_FRAME = 0xFF808080;
    private static final int POINTED = 0x40FFFFFF;
    private static final int DIM = 0xFF6E6E78;
    private static final int SHARE_BUTTON = 50;
    private static final int TRACK = 0xFF33333D;
    /** Lines of a box that the world's size takes. */
    private static final int SIZE_LINES = 3;

    /** How long "Address copied" stays after going online, in ticks: longer, as nobody pressed for it. */
    private static final int ONLINE_TICKS = 100;

    private int copiedTicks;
    /** "Go online" was pressed on this page, which copies the address once there is one. */
    private boolean copyOnceOpen;
    /** That is what was copied last. */
    private boolean copiedAsOpened;
    /** Why letting a friend open the world did not work. */
    private String problem = "";
    /** Let in after their try was over: they have to try again. Empty: nobody. */
    private String comesBack = "";
    /** The last try that failed when they were let in: a newer one is worth more than "can join now". */
    private Tries.Try failedBefore;
    /** Who has Let in and Block, from the top, and since when; null: not shown yet. */
    private List<UUID> rows;
    private long rowsSince;
    private int joinPage;
    private int sharePage;
    private int titleY;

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

    private Friends friends() {
        People p = ShareSwitch.on(world) ? Hosts.people() : null;
        return Hosts.friends(world, p);
    }

    /** Shared, but who can open it is not read yet: some of the players may be among them. */
    private boolean loading() {
        return SharedScreens.hosted() != null && ShareSwitch.on(world) && Hosts.people() == null;
    }

    /** The world has co-hosts, or is about to: they get their own box. */
    private boolean coHosts() {
        return ShareSwitch.on(world) || ShareSwitch.waitsForEmail();
    }

    /** Who is offered as the first co-host; null: nobody. */
    private Person offer() {
        return coHosts() || !waiting().isEmpty() ? null : ShareToast.offer(world);
    }

    private boolean mayShare() {
        return !loading() && ShareSwitch.mayShare(world);
    }

    @Override
    Object contents() {
        return Arrays.asList(friends(), waiting(), loading(), mayShare(), coHosts(), offer(), onlyOwner(),
                world.sharing().isShared(), open(), address(), guestRow(), guestLine(), copiedTicks > 0, asked(), world.tries().last(),
                missed(), comesBack, ShareSwitch.waitsForEmail(), sizeShown(), SaveLines.nearlyFull(save()), CleanUpPage.can(SharedScreens.hosted()));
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
            copiedAsOpened = true;
        }
        super.tick();
    }

    /** Another page, or none: the address is not copied over what the person does then. */
    @Override
    public void removed() {
        super.removed();
        copyOnceOpen = false;
    }

    private void copy(int ticks) {
        Ui.copy(address());
        copiedTicks = ticks;
        copiedAsOpened = false;
    }

    @Override
    int titleY() {
        return titleY;
    }

    private String guestLine() {
        return Words.daysLeft(world.state(), System.currentTimeMillis() / 1000);
    }

    private boolean ended() {
        return world.state().phase() == Phase.SIGN_IN;
    }

    /** A guest's address ends, and signing in keeps it; a shared world's never ends. */
    private boolean guestRow() {
        return world.sharing().gameOnline() && !ShareSwitch.on(world) && (ended() || !guestLine().isEmpty());
    }

    /**
     * The address friends join with. While the world is shared, the world's, which works whoever hosts:
     * the same one the game had when sharing was turned on here.
     */
    private String address() {
        return ShareSwitch.on(world) ? ShareSwitch.address() : world.state().address();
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

    /** The one line above the boxes: the worst thing there is to say, else that friends can join. */
    private SharedScreens.Line state() {
        if (!world.refusal().isEmpty()) return new SharedScreens.Line(world.refusal(), true);
        if (!problem.isEmpty()) return new SharedScreens.Line(problem, true);
        boolean on = ShareSwitch.on(world);
        SharedScreens.Line saved = SharedScreens.saveLine();
        if (on && SaveLines.full(save())) return new SharedScreens.Line(Words.get("save.full"), true);
        if ((on || ShareSwitch.failedToTurnOn()) && saved.wrong()) return saved;
        if (sizeShown() && SaveLines.nearlyFull(save())) return new SharedScreens.Line(Words.get("save.almost_full"), true);
        String text = on ? Words.get(open() ? "status.open" : "status.closed")
                : open() && copiedAsOpened && copiedTicks > 0 ? Words.get("status.open.copied") : Words.status(world.state());
        boolean voice = voiceFails();
        // With others in the box there is no room for it there.
        if (!voice && !comesBack.isEmpty() && open() && !(friends().join().isEmpty() && waiting().isEmpty() && missed().isEmpty())) {
            return new SharedScreens.Line(Words.get("friends.come_back", comesBack), false);
        }
        if (voice) text += " · " + Words.get("friends.voice");
        else if (on) text += " · " + saved.text();
        return new SharedScreens.Line(text, voice || !on && (world.state().phase() == Phase.PROBLEM || ended()));
    }

    /** Whose world it is, for somebody else who hosts it: only they share it. Empty for the owner. */
    private static String onlyOwner() {
        World w = SharedScreens.hosted();
        return w == null || w.role() == Role.OWNER ? "" : Words.get("share.only_owner", Words.clean(w.owner(), 32));
    }

    @Override
    void build(int left) {
        Person offered = offer();
        FriendsLayout at = FriendsLayout.of(width, height, guestRow(), coHosts(), offered != null);
        titleY = at.join().y() - 24;
        int stateY = titleY + 12;
        // Drawn anew each time: "Saved 20 seconds ago" goes on without new buttons.
        draw(draw -> {
            SharedScreens.Line line = state();
            String text = fit(line.text(), width - 24);
            int x = (width - font.width(text) - 11) / 2;
            draw.box(x, stateY, 7, 7, line.wrong() ? Ui.AMBER : open() ? Ui.LIME : Ui.GREY);
            draw.text(text, x + 11, stateY, line.wrong() ? Ui.AMBER : Ui.GREY);
        });
        Friends friends = friends();
        List<Person> waiting = waiting();
        join(at.join(), friends.join(), waiting, missed());
        if (at.share() != null) share(at.share(), friends.share().stream().filter(f -> !f.me()).toList());
        if (at.offer() != null) offer(at, offered);
        if (guestRow()) guest(at.row());
        corner(width / 2 - 101);
        int half = 98;
        button(width / 2 - half - 3, at.bottom(), half, Words.get("friends.settings"), () -> Ui.show(new SettingsPage(world, this)));
        button(width / 2 + 3, at.bottom(), half, Words.get("friends.done"), this::onClose);
    }

    /** Whose screen this is, and where to find us. {@code end}: where the buttons beside it start. */
    private void corner(int end) {
        String website = Words.get("friends.website");
        String discord = Words.get("friends.discord");
        int y = height - Draw.LOGO - 6;
        int first = 6 + Draw.LOGO + 5;
        int line = first + font.width(website) + 4;
        int second = line + 5;
        int right = second + font.width(discord);
        // The game's own window, 427 wide, has just enough room. On a smaller one the logo is the link.
        boolean room = right + 3 <= end;
        Spot site = addRenderableWidget(new Spot(6, y, (room ? line - 4 : 6 + Draw.LOGO) - 6, Draw.LOGO,
                Words.get("friends.website.hint"), font, () -> Ui.browse(WEBSITE)));
        site.hint();
        draw(draw -> {
            draw.logo(6, y);
            if (!room) return;
            link(draw, website, first, y + 2, site);
            draw.box(line, y + 2, 1, 8, DIM);
        });
        if (!room) return;
        Spot chat = addRenderableWidget(new Spot(second, y, right - second, Draw.LOGO, Words.get("friends.discord.hint"), font, () -> Ui.browse(DISCORD)));
        chat.hint();
        draw(draw -> link(draw, discord, second, y + 2, chat));
    }

    private void link(Draw draw, String text, int x, int y, Spot spot) {
        int color = spot.pointed() ? Ui.WHITE : Ui.GREY;
        draw.text(text, x, y, color);
        draw.box(x, y + 9, font.width(text) - 1, 1, color);
    }

    /** The longer line where there is room. */
    private String longest(String line, int room) {
        String text = Words.get(line);
        return font.width(text) <= room ? text : fit(Words.get(line + ".short"), room);
    }

    private void header(Box box, String picture, String title, int count, String line, int color, int frame) {
        String text = count == 0 ? Words.get(title) : Words.get(title + ".count", count);
        int x = box.x() + (box.narrow() ? 38 : 48);
        String under = longest(line, box.right() - 4 - x);
        behind(draw -> {
            draw.box(box.x(), box.y(), box.width(), box.height(), INSIDE);
            draw.frame(box.x(), box.y(), box.width(), box.height(), frame);
        });
        draw(draw -> {
            draw.picture(picture, box.x() + (box.narrow() ? 4 : 10), box.y() + 3, 32);
            draw.text(text, x, box.y() + 9, color);
            draw.text(under, x, box.y() + 21, Ui.GREY);
        });
    }

    private void join(Box box, List<Friend> playing, List<Person> waiting, List<Missed> missed) {
        int all = playing.size() + waiting.size() + missed.size();
        header(box, Draw.DOOR, "join.title", all, ShareSwitch.on(world) ? "join.line.shared" : "join.line", Ui.WHITE, JOIN_FRAME);
        String address = world.sharing().isShared() ? Words.clean(address(), 253) : "";
        List<String> read = lines(address, box.width() - 8);
        Box people = box.people(read.size());
        int height = FriendsLayout.waitingHeight(people);
        int shown = FriendsLayout.waitingShown(people, waiting.size());
        for (int i = 0; i < shown; i++) waits(waiting.get(i), people.x(), people.y() + i * height, people);
        int more = FriendsLayout.missedShown(people, shown, missed.size(), playing.size());
        List<UUID> now = Stream.concat(waiting.stream().limit(shown), missed.stream().limit(more).map(Missed::person)).map(Person::id).toList();
        if (rows != null && !rows.isEmpty() && !now.equals(rows)) rowsSince = System.currentTimeMillis();
        rows = now;
        for (int i = 0; i < more; i++) missed(missed.get(i), people.x(), people.y() + (shown + i) * height, people);
        crowd(people.below((shown + more) * height), playing, true);
        if (all == 0 && open() && !comesBack.isEmpty()) {
            middle(box, people, Ui.wrap(font, Words.get("friends.come_back", comesBack), people.width()), Ui.WHITE);
        } else if (all == 0 && open()) {
            Tries.Try failed = world.tries().last();
            String send = failed == null ? Words.get("friends.send") : failed.line(Mod.gameVersion());
            String full = failed == null ? send + " " + Words.get("friends.send.how", Mod.gameVersion()) : failed.title() + ". " + send;
            int color = failed == null ? Ui.GREY : Ui.AMBER;
            List<String> text = Ui.wrap(font, full, people.width());
            // On a small screen only what to do.
            if (text.size() * LINE > people.height()) text = Ui.wrap(font, send, people.width());
            middle(box, people, text, color);
        }
        // To read out to somebody.
        draw(draw -> {
            for (int i = 0; i < read.size(); i++) {
                draw.centered(read.get(i), box.x() + box.width() / 2, box.button() - 2 - (read.size() - i) * FriendsLayout.ADDRESS_LINE, Ui.WHITE);
            }
        });
        int x = box.x() + 10;
        int y = box.button();
        int w = box.width() - 20;
        if (!world.sharing().isShared()) {
            button(x, y, w, Words.get("friends.start"), this::goOnline);
            return;
        }
        button(x, y, w, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy"), address, () -> copy(COPIED_TICKS)).active = !address.isEmpty();
    }

    /** Lines in the middle of a box's place for people. */
    private void middle(Box box, Box people, List<String> text, int color) {
        int y = people.y() + (people.height() - text.size() * LINE) / 2 + 1;
        for (String line : text) {
            int at = y;
            draw(draw -> draw.centered(line, box.x() + box.width() / 2, at, color));
            y += LINE;
        }
    }

    /** An address in one line, or in two from its first dot; none when there is none. */
    private List<String> lines(String address, int room) {
        if (address.isEmpty()) return List.of();
        int dot = address.indexOf('.');
        if (dot <= 0 || font.width(address) <= room) return List.of(fit(address, room));
        return List.of(fit(address.substring(0, dot), room), fit(address.substring(dot), room));
    }

    /** "Let Ben open it when you're away?", until it is answered. */
    private void offer(FriendsLayout at, Person friend) {
        Box box = at.offer();
        int x = box.x() + 26;
        int room = box.right() - 6 - x;
        String name = friend.name();
        String whole = Words.get("offer.title", name);
        String ask = font.width(whole) <= room ? whole : fit(Words.get("suggest.share", name), room);
        behind(draw -> {
            draw.box(box.x(), box.y(), box.width(), box.height(), INSIDE);
            draw.frame(box.x(), box.y(), box.width(), box.height(), Ui.LIME);
        });
        draw(draw -> {
            draw.picture(Draw.KEY, box.x() + 6, box.y() + (at.roomyOffer() ? 8 : 3), 16);
            draw.text(ask, x, box.y() + 7, Ui.LIME);
            if (at.roomyOffer()) draw.text(fit(Words.get("offer.line"), room), x, box.y() + 19, Ui.GREY);
        });
        int half = (box.width() - 24) / 2;
        button(box.x() + 10, box.button(), half, Words.get("share.make"), () -> {
            problem = "";
            ShareSwitch.press(world, friend, this);
        });
        button(box.right() - 10 - half, box.button(), half, Words.get("not_now"), () -> {
            ShareToast.notNow(world);
            rebuild();
        });
    }

    private void share(Box box, List<Friend> can) {
        header(box, Draw.KEY, "share.title", can.size(), "share.line", Ui.LIME, Ui.LIME);
        Box people = box.people(sizeShown() ? SIZE_LINES : 0);
        int middle = box.x() + box.width() / 2;
        if (ShareSwitch.waitsForEmail()) {
            email(box, people);
            return;
        }
        if (loading()) draw(draw -> draw.centered(Words.get("shared.loading"), middle, people.y() + people.height() / 2 - 4, Ui.GREY));
        else if (can.isEmpty()) middle(box, people, Ui.wrap(font, Words.get("share.nobody"), people.width()), Ui.GREY);
        else crowd(people, can, false);
        if (sizeShown()) size(box);
        String only = onlyOwner();
        if (!only.isEmpty()) {
            String text = fit(only, box.width() - 8);
            draw(draw -> draw.centered(text, middle, box.button() + 6, Ui.GREY));
            return;
        }
        button(box.x() + 10, box.button(), box.width() - 20, Words.get("share.copy"), () -> {
            problem = "";
            ShareSwitch.press(world, null, this);
        }).active = mayShare();
    }

    private static Save save() {
        return SharedScreens.status().save();
    }

    /** The world is shared and hosted here, and its size was measured. */
    private boolean sizeShown() {
        return ShareSwitch.on(world) && SharedScreens.hosted() != null && save().size() > 0 && save().limit() > 0;
    }

    /** How full the world is, over the box's button; under that what makes room. */
    private void size(Box box) {
        int x = box.x() + 10;
        int room = box.width() - 20;
        int y = box.button() - 31;
        String title = Words.get("world_size");
        draw(draw -> {
            Save save = save();
            boolean nearly = SaveLines.nearlyFull(save);
            String of = Words.get("world_size.of", Words.size(save.size()), Words.size(save.limit()));
            draw.text(title, x, y, Ui.GREY);
            draw.text(of, x + room - font.width(of), y, nearly ? Ui.AMBER : Ui.WHITE);
            draw.box(x, y + 11, room, 4, TRACK);
            draw.box(x, y + 11, (int) (room * Math.min(save.size(), save.limit()) / Math.max(1, save.limit())), 4, nearly ? Ui.AMBER : Ui.LIME);
        });
        World w = SharedScreens.hosted();
        if (w == null) return;
        int under = y + 18;
        int left = room;
        if (SaveLines.nearlyFull(save()) && CleanUpPage.can(w)) {
            String clean = Words.get("cleanup.title");
            addRenderableWidget(Ui.link(x, under, clean, Ui.GREY, font, () -> Ui.show(new CleanUpPage(world, w, this))));
            left -= font.width(clean) + 8;
        }
        if (save().limit() >= Ultra.world()) return;
        String more = Words.size(Ultra.world());
        if (w.role() == Role.OWNER) {
            String text = longest(left, Words.get("ultra", more), Words.get("ultra.short", more), Words.get("ultra.shortest"));
            addRenderableWidget(Ui.link(x + room - font.width(text), under, text, Ui.LIME, font, () -> Ui.browse(Ultra.PAGE)));
        } else if (SaveLines.nearlyFull(save())) {
            // Only the owner's plan counts.
            String owner = Words.clean(w.owner(), 32);
            String text = fit(longest(room, Words.get("ultra.owner", owner, more), Words.get("ultra.owner.short", owner)), room);
            draw(draw -> draw.text(text, x + room - font.width(text), under, Ui.GREY));
        }
    }

    /** The first that has room, else the last. */
    private String longest(int room, String... texts) {
        for (String text : texts) if (font.width(text) <= room) return text;
        return texts[texts.length - 1];
    }

    /** What sharing still needs. It goes on by itself, and friends can join meanwhile. */
    private void email(Box box, Box people) {
        int middle = box.x() + box.width() / 2;
        List<String> how = Ui.wrap(font, Words.get("share.email.line"), people.width() - 8);
        int y = people.y() + Math.max(0, (people.height() - (how.size() + 2) * LINE - 12) / 2);
        String title = fit(Words.get("share.email.title"), people.width());
        draw(draw -> {
            draw.centered(title, middle, y, Ui.WHITE);
            for (int i = 0; i < how.size(); i++) draw.centered(how.get(i), middle, y + 15 + i * LINE, Ui.GREY);
            String waiting = Words.get("share.email.waiting");
            int at = y + 24 + how.size() * LINE;
            int x = middle - (font.width(waiting) + 16) / 2;
            // Three dots that light up in turn: something is being waited for.
            int lit = (int) (System.currentTimeMillis() / 400 % 3);
            for (int i = 0; i < 3; i++) draw.box(x + i * 4, at + 3, 2, 2, i == lit ? Ui.LIME : DIM);
            draw.text(waiting, x + 16, at, Ui.GREY);
        });
        button(box.x() + 10, box.button(), box.width() - 20, Words.get("cancel"), ShareSwitch::stopWaiting);
    }

    /** Somebody at the door. */
    private void waits(Person person, int x, int y, Box in) {
        row(person, () -> Words.get("friends.asks"), () -> Words.get("friends.asks"), x, y, in, () -> world.sharing().door().letIn(person));
    }

    /** Somebody who was at the door, and got no answer. */
    private void missed(Missed one, int x, int y, Box in) {
        // Counts on without new buttons.
        row(one.person(), () -> tried(one, ""), () -> tried(one, ".short"), x, y, in, () -> {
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
    private void row(Person person, Supplier<String> now, Supplier<String> shorter, int x, int y, Box in, Runnable letIn) {
        boolean narrow = in.narrow();
        int no = 36;
        int yes = 42;
        int room = in.width() - 24 - (narrow ? 0 : no + yes + 6);
        String name = fit(person.name(), room);
        draw(draw -> {
            draw.head(person.id(), x, y + 1, FriendsLayout.SMALL_HEAD);
            draw.text(name, x + 24, y + 2, Ui.WHITE);
            String text = now.get();
            draw.text(font.width(text) <= room ? text : fit(shorter.get(), room), x + 24, y + 12, Ui.GREY);
        });
        int buttons = narrow ? y + 22 : y + 1;
        int right = x + in.width();
        if (narrow) {
            no = in.width() / 2 - 1;
            yes = no;
        }
        Button let = button(right - no - yes - 2, buttons, yes, Words.get("friends.let_in"), letIn);
        Button block = button(right - no, buttons, no, Words.get("friends.block"), () -> world.block(person));
        // Somebody else may have come under the mouse right before the click.
        behind(draw -> {
            let.active = System.currentTimeMillis() - rowsSince >= AskToast.SETTLE_MS;
            block.active = let.active;
        });
    }

    /** People as heads, or as lines when there are many. */
    private void crowd(Box in, List<Friend> all, boolean join) {
        if (all.isEmpty()) return;
        Crowd crowd = Crowd.of(in, all.size());
        int pages = crowd.pages();
        // Those who wait take all the room for a moment.
        if (pages == 0) return;
        int page = Math.min(join ? joinPage : sharePage, pages - 1);
        int from = page * crowd.perPage();
        for (int i = from; i < Math.min(all.size(), from + crowd.perPage()); i++) {
            Friend friend = all.get(i);
            if (crowd.heads()) head(crowd.cell(i - from), friend, join);
            else line(crowd.cell(i - from), friend, join);
        }
        if (pages == 1) return;
        int middle = in.x() + in.width() / 2;
        String of = Words.get("page.of", page + 1, pages);
        draw(draw -> draw.centered(of, middle, crowd.pager() + 3, Ui.GREY));
        if (page > 0) addRenderableWidget(Ui.turn(middle - 23 - 23, crowd.pager(), false, () -> turn(join, page - 1)));
        if (page < pages - 1) addRenderableWidget(Ui.turn(middle + 23, crowd.pager(), true, () -> turn(join, page + 1)));
    }

    private void turn(boolean join, int page) {
        if (join) joinPage = page;
        else sharePage = page;
        rebuild();
    }

    /** What they do now, in a word; empty when there is nothing to say. */
    private static String now(Friend friend, boolean join) {
        if (join) return Hosts.canHost(friend.id()) == Hosts.CanHost.ASKED ? Words.get("player.asked") : "";
        return friend.here() ? Words.get("share.playing") : "";
    }

    /** Whether "Co-host" is offered at this player: once asked, their page has the way back. */
    private boolean offers(Friend friend, boolean join) {
        return join && mayShare() && Hosts.canHost(friend.id()) == Hosts.CanHost.OFF;
    }

    private void give(Friend friend) {
        problem = "";
        ShareSwitch.press(world, new Person(friend.id(), friend.name()), this);
    }

    private void head(Box cell, Friend friend, boolean join) {
        int size = FriendsLayout.HEAD;
        int middle = cell.x() + cell.width() / 2;
        int x = middle - size / 2;
        int y = cell.y() + 1;
        String name = fit(friend.name(), cell.width() - 2);
        String now = now(friend, join);
        Spot spot = PlayerPage.has(friend) ? addRenderableWidget(new Spot(middle - SHARE_BUTTON / 2, y, SHARE_BUTTON, cell.height() - 2, friend.name(), font,
                () -> Ui.show(new PlayerPage(world, friend, this)))) : null;
        // After the head, for the Tab key; it stands where the name was, so the head gives way.
        Button share = spot == null || !offers(friend, join) ? null
                : button(middle - SHARE_BUTTON / 2, y + size - 1, SHARE_BUTTON, Words.get("share.button"), () -> give(friend));
        if (share != null) Ui.visible(share, false);
        behind(draw -> {
            if (share == null) return;
            boolean on = spot.pointed() || Ui.pointed(share);
            Ui.visible(share, on);
            spot.size(SHARE_BUTTON, on ? size - 1 : cell.height() - 2);
        });
        draw(draw -> {
            boolean pointed = spot != null && spot.pointed() || share != null && Ui.pointed(share);
            draw.head(id(friend), x, y, size);
            if (pointed) draw.frame(x - 1, y - 1, size + 2, size + 2, Ui.WHITE);
            if (share != null && Ui.isVisible(share)) return;
            draw.centered(name, middle, y + size + 2, Ui.WHITE);
            if (!now.isEmpty()) draw.centered(now, middle, y + size + 11, Ui.GREY);
        });
    }

    private void line(Box cell, Friend friend, boolean join) {
        int size = FriendsLayout.SMALL_HEAD;
        String now = now(friend, join);
        boolean offers = offers(friend, join);
        String name = fit(friend.name(), cell.width() - size - 6);
        String shorter = fit(friend.name(), cell.width() - size - 6 - 18);
        Spot spot = PlayerPage.has(friend) ? addRenderableWidget(new Spot(cell.x(), cell.y(), cell.width(), cell.height(), friend.name(), font,
                () -> Ui.show(new PlayerPage(world, friend, this)))) : null;
        Spot key = spot == null || !offers ? null : addRenderableWidget(new Spot(cell.right() - 20, cell.y(), 20, cell.height(),
                Words.get("share.button"), font, () -> give(friend)));
        if (key != null) Ui.visible(key, false);
        behind(draw -> {
            boolean on = spot != null && spot.pointed() || key != null && key.pointed();
            if (key != null) {
                Ui.visible(key, on);
                spot.size(cell.width() - (on ? 20 : 0), cell.height());
            }
            if (on) draw.box(cell.x(), cell.y(), cell.width(), cell.height(), POINTED);
        });
        draw(draw -> {
            draw.head(id(friend), cell.x() + 1, cell.y() + 1, size);
            boolean on = key != null && Ui.isVisible(key);
            draw.text(on ? shorter : name, cell.x() + size + 5, cell.y() + (now.isEmpty() ? 7 : 2), Ui.WHITE);
            if (!now.isEmpty()) draw.text(now, cell.x() + size + 5, cell.y() + 12, Ui.GREY);
            if (!on) return;
            if (key.pointed()) draw.frame(cell.right() - 20, cell.y() + 1, 19, 20, Ui.WHITE);
            draw.picture(Draw.KEY, cell.right() - 18, cell.y() + 3, 16);
        });
    }

    private static UUID id(Friend friend) {
        return friend.id() != null ? friend.id() : Ui.unknown(friend.name());
    }

    /** A guest's address: how long it lasts, and the way to keep it. */
    private void guest(int y) {
        String text = guestLine();
        String button = Words.get(ended() ? "sign_in" : "friends.keep");
        int buttonWidth = font.width(button) + 16;
        int gap = text.isEmpty() ? 0 : 8;
        int x = (width - font.width(text) - gap - buttonWidth) / 2;
        draw(draw -> draw.text(text, x, y + 6, Ui.WHITE));
        button(x + font.width(text) + gap, y, buttonWidth, button, () -> {
            problem = "";
            Hosts.signIn();
        });
    }

    private void goOnline() {
        copyOnceOpen = Hosting.goOnline(world);
        problem = copyOnceOpen ? "" : Words.get("failed");
    }
}
