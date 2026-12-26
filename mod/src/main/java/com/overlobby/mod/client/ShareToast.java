package com.overlobby.mod.client;

import com.overlobby.mod.Hooks;
import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.LongPlay;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.level.storage.LevelResource;

/**
 * "Share this world with Cara?", once for a world, after a friend who can only join has played for long. And
 * once, after "Save and Quit" put friends out, that a shared world goes on without its host. "Not now" ends
 * both for that world.
 */
final class ShareToast extends OurToast {
    private static final long SHOWN_MS = 15_000;
    /** How long after a world closed the title screen still counts as its end. */
    private static final int CLOSING_TICKS = 600;
    private static final String PLAY = "play ";
    private static final String LEAVE = "leave ";

    private static ShareToast shown;
    private static final LongPlay LONG = new LongPlay();
    /** The world open here at the last tick, and what it was like then. */
    private static WorldSide last;
    private static String folder = "";
    private static boolean leftBehind;
    private static int closing;

    private final WorldSide world;
    private final Person who;
    private final long since = System.currentTimeMillis();

    private ShareToast(WorldSide world, Person who) {
        this.world = world;
        this.who = who;
    }

    /** On every tick of the game. */
    static void look(WorldSide now) {
        if (now == null) {
            closed();
            return;
        }
        if (now != last) {
            last = now;
            LONG.clear();
            shown = null;
            folder = now.server().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().toString();
        }
        closing = CLOSING_TICKS;
        List<Guest> guests = now.guests();
        if (guests.isEmpty() && !leftBehind) return;
        boolean shares = ShareSwitch.mayShare(now);
        // A shared world says it as it closes (LeavingPage).
        leftBehind = shares && !guests.isEmpty() && !ShareSwitch.on(now);
        Person friend = LONG.look(canOnlyJoin(now), System.currentTimeMillis());
        if (friend == null || !shares || shown != null || Ui.shown() != null || !now.sharing().door().waiting().isEmpty()) return;
        if (Hosts.canHost(friend.id()) != Hosts.CanHost.OFF || now.sharing().suggested(PLAY + folder)) return;
        now.sharing().suggest(PLAY + folder);
        shown = new ShareToast(now, friend);
        Ui.toast(shown);
    }

    private static List<Person> canOnlyJoin(WorldSide world) {
        return Hosts.friends(world, ShareSwitch.on(world) ? Hosts.people() : null).join().stream()
                .map(f -> new Person(f.id(), f.name())).toList();
    }

    /** No world is open here: one just closed, or none was. */
    private static void closed() {
        shown = null;
        if (last == null) return;
        if (leftBehind && closing-- > 0 && !(Ui.shown() instanceof TitleScreen)) return;
        if (leftBehind && Ui.shown() instanceof TitleScreen && !last.sharing().suggested(LEAVE + folder)) {
            last.sharing().suggest(LEAVE + folder);
            Ui.toast(new NoteToast(Words.get("suggest.left"), Words.get("suggest.left.line")));
        }
        last = null;
        leftBehind = false;
    }

    /** Whether the page of a shared world that closes may suggest sharing it with more friends: once. */
    static boolean mayAskAtLeaving(WorldSide world) {
        if (world == null || world != last || !Hosts.owns() || world.sharing().suggested(LEAVE + folder)) return false;
        world.sharing().suggest(LEAVE + folder);
        return true;
    }

    /** True when the key was an answer. */
    static boolean pressed(int key) {
        ShareToast toast = shown;
        if (toast == null || toast.over() || Ui.shown() != null) return false;
        if (key != AskToast.LET_IN && key != AskToast.BLOCK || System.currentTimeMillis() - toast.since < AskToast.SETTLE_MS) return false;
        shown = null;
        if (key == AskToast.BLOCK) toast.world.sharing().suggest(LEAVE + folder);
        else ShareSwitch.press(toast.world, toast.who, new FriendsPage(toast.world, null));
        return true;
    }

    @Override
    public int width() {
        return 190;
    }

    @Override
    public int height() {
        return 46;
    }

    @Override
    protected void paint(Draw draw) {
        draw.text(Ui.fit(draw.font(), Words.get("suggest.share", who.name()), 174), 10, 7, Ui.LIME);
        draw.text(Ui.fit(draw.font(), Words.get("suggest.share.line"), 174), 10, 18, Ui.GREY);
        if (!Hooks.has("keys")) {
            draw.text(Words.get("suggest.where"), 10, 32, Ui.WHITE);
            return;
        }
        String yes = AskToast.keys("toast.share", AskToast.LET_IN);
        draw.text(yes, 10, 32, Ui.WHITE);
        draw.text(AskToast.keys("toast.not_now", AskToast.BLOCK), 10 + draw.font().width(yes) + 14, 32, Ui.GREY);
    }

    /** Also once somebody waits to be let in: the keys are for them then. */
    @Override
    protected boolean over() {
        return this != shown || seenMs >= SHOWN_MS || WorldSide.current() != world || !world.sharing().door().waiting().isEmpty();
    }
}
