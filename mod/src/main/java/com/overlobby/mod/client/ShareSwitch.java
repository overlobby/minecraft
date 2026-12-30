package com.overlobby.mod.client;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Status;
import com.overlobby.core.Worlds.Unavailable;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.mod.SharedWorld;
import com.overlobby.mod.WorldSaving;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Person;
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.Words;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Co-hosts of the Friends screen: turning sharing on as somebody is first given the world, and off again, and
 * a friend who hosts it leaving it. Keeps how that goes until the core takes over. On the game's thread.
 */
final class ShareSwitch {
    /** Saves the mod asks for between the game's own, so that a host who vanishes loses little. */
    private static final int EXTRA_SAVES_S = 120;
    /** How long turning on may go without a word from the core before it counts as failed. */
    private static final long SILENT_MS = 15_000;

    /** The world this game is turning sharing on for, by its folder; empty: none. */
    private static String turning = "";
    /** Why turning it on did not work; empty: it did, or nothing was tried. */
    private static String turnFailed = "";
    /** The world sharing was turned on for, once the answer came; empty: none. */
    private static String turnedId = "";
    /** When the core was asked to host the world sharing was turned on for; 0: not waiting. */
    private static long hostAskedAt;
    private static boolean heardSinceHost;
    /** The world open here at the last tick: another one clears why turning on failed. */
    private static WorldSide lastWorld;
    /** A world this game leaves once it has quit it; empty: none. */
    private static String leaving = "";
    /** The world this game turned off last; empty for none. Read on the game's thread and the core's. */
    private static volatile String turnedOff = "";

    /** What was pressed, to go on with once the world is shared. {@code friend} null: the link. */
    private record Wish(WorldSide world, Person friend) {}

    /** How long a wish waits for the sign-in, which takes the person to their browser. */
    private static final int SIGN_IN_TICKS = 20 * 60 * 15;
    /** After signing in: the account's worlds are read, among them this one if it was shared before. */
    private static final int LIST_TICKS = 60;
    /** Once shared: which players have the mod is counted every second. */
    private static final int COUNT_TICKS = 40;

    /** The email of a new account may not be confirmed yet: how often it is asked again, and for how long. */
    private static final long EMAIL_ASK_MS = 10_000;
    private static final long EMAIL_WAIT_MS = 15 * 60_000;

    /** When the wait for the confirmed email began; 0: not waiting. */
    private static long emailSince;
    private static long emailAskedAt;
    private static boolean emailAsking;
    /** The code of the last answer while waiting for the email. */
    private static String emailSaid = "";
    /** The game's address when the wait began: a world that has it was made by a call whose answer was lost. */
    private static String emailAddress = "";

    /** Shared by the API, but not begun here yet: undone if the world is closed first. Empty: none. */
    private static String accepted = "";
    /** A world that got shared and must not be: turned off again until the API has it. Empty: none. */
    private static String undoing = "";
    private static boolean undoAsking;
    private static long undoAskedAt;

    private static Wish wish;
    private static boolean signingIn;
    private static int wishTicks;

    private ShareSwitch() {}

    /**
     * Whether sharing can be pressed for the world open here now: by whoever plays it on this computer while
     * it is online, and once it is shared by its owner.
     */
    static boolean mayShare(WorldSide here) {
        // What was cancelled may still be on its way.
        if (emailAsking || !undoing.isEmpty()) return false;
        if (here.isAway() || gettingReady() || wish != null && !signingIn || !whyNot(here).isEmpty()) return false;
        return on(here) ? Hosts.owns() : here.sharing().gameOnline();
    }

    /** Why the world open here can't be shared at all, in words; empty when it can. */
    static String whyNot(WorldSide here) {
        if (on(here)) return "";
        String why = here.whyNot();
        if (!why.isEmpty()) return why;
        if (!WorldSaving.canStandStill()) return Words.get("share.old");
        Worlds worlds = Local.worldsIfMade();
        // Not made yet: nothing went online, so nothing is known.
        if (worlds == Worlds.NONE) return "";
        Worlds.Availability a = worlds.availability();
        return switch (a.why()) {
            case NONE, STARTING, NOT_SIGNED_IN -> "";
            default -> SharedScreens.why(a);
        };
    }

    /**
     * "Co-host" at a friend, or "Copy co-host link" ({@code friend} null). While the world is not shared, asks
     * first, signs in if needed, turns sharing on, and then goes on with what was pressed.
     */
    static void press(WorldSide here, Person friend, Screen back) {
        if (on(here)) {
            if (Hosts.owns()) give(friend, back);
            return;
        }
        SharedScreens.watch();
        turnFailed = "";
        Worlds.Availability a = Local.worlds().availability();
        boolean signIn = a.why() == Unavailable.NOT_SIGNED_IN;
        if (!a.available() && !signIn) {
            Ui.show(new NoticePage(SharedScreens.why(a), back));
            return;
        }
        String text = friend == null ? Words.get("turn_on.line") : Words.get("turn_on.line.friend", friend.name());
        if (signIn) text += " " + Words.get("unavailable.not_signed_in");
        Ui.show(new AskPage(Words.get("turn_on.title"), text, Words.get(signIn ? "sign_in" : friend == null ? "share.add" : "share.make"), () -> {
            wish = new Wish(here, friend);
            signingIn = signIn;
            wishTicks = 0;
            // Away first: the page with the link to copy goes back to what was under the question.
            Ui.show(back);
            if (signIn) Hosts.signIn();
            else share(here);
        }, back));
    }

    /** Follows a wish: signed in, shared, given. On every tick. */
    private static void follow(WorldSide here) {
        Wish w = wish;
        if (w == null) {
            emailSince = 0;
            return;
        }
        if (w.world() != here || !turnFailed.isEmpty()) {
            stopWaiting();
            return;
        }
        if (waitsForEmail()) {
            askAgain(here);
            return;
        }
        if (signingIn) {
            if (!Local.worldsIfMade().availability().available()) {
                if (++wishTicks > SIGN_IN_TICKS) wish = null;
                return;
            }
            signingIn = false;
            wishTicks = -LIST_TICKS;
        }
        if (wishTicks < 0) {
            if (++wishTicks == 0) {
                if (here.isAway() || !here.sharing().gameOnline()) wish = null;
                else share(here);
            }
            return;
        }
        if (turning.isEmpty() && SharedScreens.hosted() == null) {
            // It ended before the world was shared.
            wish = null;
            return;
        }
        if (gettingReady() || !Hosts.owns()) return;
        if (++wishTicks < COUNT_TICKS) return;
        boolean asksHere = w.friend() != null && Hosts.mayLetHost(w.friend().id());
        // The link to send waits for the Friends screen: it never comes over the game.
        if (!asksHere && !(Ui.shown() instanceof FriendsPage)) return;
        wish = null;
        give(w.friend(), Ui.shown());
    }

    /** The world is shared: their mod asks them, or without it there is the link to send. */
    private static void give(Person friend, Screen back) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        if (friend != null && Hosts.mayLetHost(friend.id())) {
            Hosts.letHost(friend.id(), true, problem -> {
                if (Ui.shown() instanceof Page page) page.say(problem);
            });
            if (Ui.shown() != back) Ui.show(back);
        } else {
            Ui.show(new InvitePage(w.id(), friend, back));
        }
    }

    /** On every tick of the game. */
    static void tick() {
        WorldSide here = WorldSide.current();
        if (here != lastWorld) {
            lastWorld = here;
            turnFailed = "";
            if (!accepted.isEmpty()) {
                // Closed before the world was written whole.
                undo(accepted);
                accepted = "";
                turning = "";
            }
        }
        follow(here);
        turnBackOff();
        if (!turning.isEmpty() && hostAskedAt > 0 && !heardSinceHost && System.currentTimeMillis() - hostAskedAt > SILENT_MS) {
            // The core took the world but never began: signed out meanwhile, say. Saving goes on as before.
            MinecraftServer server = Ui.game().getSingleplayerServer();
            if (server != null) WorldSaving.releaseHold(server);
            turning = "";
            hostAskedAt = 0;
            turnFailed = Words.get("failed");
        }
    }

    private static void undo(String id) {
        undoing = id;
        undoAskedAt = 0;
    }

    /** A shared world that nobody hosts would hold the address friends use. */
    private static void turnBackOff() {
        long now = System.currentTimeMillis();
        if (undoing.isEmpty() || undoAsking || now - undoAskedAt < EMAIL_ASK_MS) return;
        undoAsking = true;
        undoAskedAt = now;
        Local.worlds().off(undoing, a -> Ui.game().execute(() -> {
            undoAsking = false;
            if (a.ok() || !passes(a.code())) undoing = "";
        }));
    }

    /** Whether the API may answer otherwise in a moment. After all but the second it may also have done what was asked. */
    private static boolean passes(String code) {
        return code.equals("offline") || code.equals("rate_limited") || code.equals("internal") || code.startsWith("http_5");
    }

    /** The core's status changed from {@code was} to {@code now}. */
    static void changed(Status was, Status now) {
        heardSinceHost = true;
        Phase phase = now.phase();
        if (phase == Phase.HOSTING && was.phase() != Phase.HOSTING) {
            turning = "";
            hostAskedAt = 0;
            // Hosting again after "Leave" began: the quit did not go through, and nothing is left.
            if (was.phase() == Phase.LEAVING || was.phase() == Phase.HANDING_OVER) leaving = "";
        }
        boolean over = phase == Phase.IDLE || phase == Phase.ENDED;
        if (over && !was.phase().equals(phase)) {
            MinecraftServer here = Ui.game().getSingleplayerServer();
            if (!turning.isEmpty() && here != null) WorldSaving.releaseHold(here);
            if (!turning.isEmpty() && phase == Phase.ENDED) {
                String why = SharedScreens.ended(now);
                turnFailed = why.isEmpty() ? Words.get("failed") : why;
            }
            turning = "";
        }
        if (!leaving.isEmpty() && over && now.world().equals(leaving)) leaveNow(now);
    }

    /** Whether sharing is being turned on for the world open here. */
    static boolean turning() {
        return !turning.isEmpty();
    }

    /** Why turning it on did not work; empty: it did, or nothing was tried. */
    static String failure() {
        return turnFailed;
    }

    static boolean failedToTurnOn() {
        return !turnFailed.isEmpty();
    }

    /** Whether the world open here is shared, or about to be. */
    static boolean on(WorldSide here) {
        World w = SharedScreens.hosted();
        return !turning.isEmpty() || w != null && w.shared() && here != null && SharedWorld.hosts(here.server());
    }

    /** Whether the world is still on its way to being shared: nobody can be given it yet. */
    static boolean gettingReady() {
        return !turning.isEmpty() && SharedScreens.hosted() == null;
    }

    /**
     * The address friends join with while the world open here is shared, which works whoever hosts: the
     * game's address it was turned on at, or the one kept for it while it was off. Empty when no shared
     * world is open here, or before its address is known.
     */
    static String address() {
        World w = SharedScreens.hosted();
        if (w != null) return w.address();
        if (!turning.isEmpty() && !turnedId.isEmpty()) {
            World t = SharedScreens.world(turnedId);
            if (t != null) return t.address();
        }
        return "";
    }

    /** Why a shared world of the list can't be opened here; signing in, when that is what it needs. */
    static void unavailable(Worlds.Availability a, Screen back) {
        String why = SharedScreens.why(a);
        if (a.why() == Unavailable.NOT_SIGNED_IN) {
            Ui.show(new AskPage(Words.get("shared.title"), why, Words.get("sign_in"), () -> {
                // Away first: the page with the link to copy goes back to what was under the question.
                Ui.show(back);
                Hosts.signIn();
            }, back));
        } else {
            Ui.show(new NoticePage(why, back));
        }
    }

    /** Whether sharing goes on by itself once the account's email is confirmed. */
    static boolean waitsForEmail() {
        return emailSince > 0;
    }

    /** Nothing that was pressed goes on. */
    static void stopWaiting() {
        wish = null;
        emailSince = 0;
    }

    /**
     * Asks the API to share the world until it no longer says that the email is not confirmed. The game saves
     * and plays on meanwhile, and friends can join.
     */
    private static void askAgain(WorldSide here) {
        long now = System.currentTimeMillis();
        if (emailAsking || !undoing.isEmpty()) return;
        if (here.isAway() || !here.sharing().gameOnline()) {
            stopWaiting();
            return;
        }
        if (now - emailSince > EMAIL_WAIT_MS) {
            stopWaiting();
            turnFailed = Words.get(emailSaid.equals("email_not_verified") ? "share.email" : "failed");
            return;
        }
        if (now - emailAskedAt < EMAIL_ASK_MS) return;
        World lost = !passes(emailSaid) || emailAddress.isEmpty() ? null : Local.worlds().worldAt(emailAddress);
        if (lost != null && lost.shared() && lost.role() == Role.OWNER) {
            // Shared, but the answer never came. Asked again, that would be a second world.
            undo(lost.id());
            emailAskedAt = now;
            return;
        }
        emailAskedAt = now;
        emailAsking = true;
        if (!share(here, true)) emailAsking = false;
    }

    private static void share(WorldSide here) {
        share(here, false);
    }

    /**
     * @param again asked while waiting for the email: nothing of the world is held for it until the API agrees
     * @return whether it was asked
     */
    private static boolean share(WorldSide here, boolean again) {
        MinecraftServer server = here.server();
        Path folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        String folderName = folder.getFileName().toString();
        String name = Words.clean(server.getWorldData().getLevelName(), 64);
        ModList mods = Local.mods();
        if (mods == null) {
            if (!again) turnFailed = Words.get("mods.counting");
            return false;
        }
        Worlds worlds = Local.worlds();
        Path saves = Ui.game().getLevelSource().getBaseDir();
        if (!again) hold(server, folderName);
        Consumer<Answer<World>> then = a -> Ui.game().execute(() -> {
            if (again) answeredAgain(here, saves, folderName, folder, a, mods);
            else shared(saves, folderName, folder, a, mods);
        });
        Local.files().execute(() -> {
            String known = new WorldFolders(saves).worldIn(folderName);
            World had = known.isEmpty() ? null : SharedScreens.world(known);
            if (had != null && had.role() == Role.OWNER) {
                // Shared before, and turned off since: on again, with its copy.
                worlds.on(had.id(), then);
            } else {
                worlds.share(folder, name, mods, then);
            }
        });
        return true;
    }

    private static void hold(MinecraftServer server, String folderName) {
        turning = folderName;
        turnedId = "";
        hostAskedAt = 0;
        WorldSaving.holdForFirstUpload(server);
    }

    /** The answer to {@link #askAgain}. */
    private static void answeredAgain(WorldSide here, Path saves, String folderName, Path folder, Answer<World> a, ModList mods) {
        emailAsking = false;
        if (!waitsForEmail() || WorldSide.current() != here || here.isAway() || !here.sharing().gameOnline()) {
            // Cancelled, closed or taken offline while it was asked.
            if (a.ok() && a.value() != null) undo(a.value().id());
            return;
        }
        if (!a.ok() || a.value() == null) {
            // Still not confirmed, or the API can't be reached for a moment.
            emailSaid = a.code();
            if (a.code().equals("email_not_verified")) return;
            if (passes(a.code())) {
                Local.worlds().refresh(SharedScreens.me());
                return;
            }
            stopWaiting();
            turnFailed = refused(a);
            return;
        }
        emailSince = 0;
        wishTicks = 0;
        accepted = a.value().id();
        hold(here.server(), folderName);
        // Once the world is written whole.
        here.server().execute(() -> Ui.game().execute(() -> shared(saves, folderName, folder, a, mods)));
    }

    private static String refused(Answer<World> a) {
        return switch (a.code()) {
            case "too_large" -> a.limit() > 0 ? Words.get("share.too_large.limit", Words.size(a.limit())) : Words.get("share.too_large");
            case "limit_reached" -> Words.get("share.full");
            case "plan_limit" -> Words.get("share.plan_limit");
            case "unavailable" -> Words.get("share.unavailable");
            case "email_not_verified" -> Words.get("share.email");
            default -> Words.get("failed");
        };
    }

    private static void shared(Path saves, String folderName, Path folder, Answer<World> a, ModList mods) {
        accepted = "";
        if (!a.ok() || a.value() == null) {
            MinecraftServer here = Ui.game().getSingleplayerServer();
            if (here != null) WorldSaving.releaseHold(here);
            turning = "";
            if (a.code().equals("email_not_verified") && wish != null) {
                emailSince = System.currentTimeMillis();
                emailAskedAt = emailSince;
                emailSaid = a.code();
                emailAddress = wish.world().state().address();
            } else {
                turnFailed = refused(a);
            }
            return;
        }
        World w = a.value();
        Worlds worlds = Local.worlds();
        MinecraftServer open = Ui.game().getSingleplayerServer();
        if (turning.isEmpty() || open == null || !open.getWorldPath(LevelResource.ROOT)
                .toAbsolutePath().normalize().equals(folder)) {
            // The world was closed meanwhile, before there was a copy: as if nothing was pressed.
            turning = "";
            undo(w.id());
            return;
        }
        turnedId = w.id();
        hostAskedAt = System.currentTimeMillis();
        heardSinceHost = false;
        Local.files().execute(() -> {
            try {
                new WorldFolders(saves).remember(w.id(), folderName);
            } catch (IOException e) {
                Mod.LOG.warn("The shared world's folder could not be noted ({}).", e.getClass().getSimpleName());
            }
            WorldList.reloadFolders();
            worlds.settings(w.id(), EXTRA_SAVES_S, null, ignored -> {});
            // The world stays open: hosting it uploads it the first time, and the Friends screen shows how far.
            worlds.hostOpen(w.id(), folder, mods);
        });
    }

    /** "Remove co-hosts", asked first by the page. The world stays open here, as any world. */
    static void turnOff(String id, Consumer<Boolean> done) {
        turnedOff = id;
        Local.worlds().off(id, a -> Ui.game().execute(() -> {
            if (!a.ok()) turnedOff = "";
            Local.worlds().refresh(SharedScreens.me());
            done.accept(a.ok());
        }));
    }

    /** Whether this game turned this world off last. */
    static boolean turnedOff(String id) {
        return id != null && !id.isEmpty() && id.equals(turnedOff);
    }

    /** Whether the hosted world's owner keeps it open when sharing goes off: it is their own world. */
    static boolean keepsOpenWhenOff() {
        // The core has ended the world by now: by the world it was, not by what it hosts. The list may
        // already have dropped it, so the world this game turned off counts too.
        String id = Local.worldsIfMade().status().world();
        World w = SharedScreens.world(id);
        return SharedWorld.hosted() != null && (turnedOff(id) || w != null && w.role() == Role.OWNER);
    }

    /**
     * A trusted host takes itself off the world it hosts here. It quits it first, as "Save and quit": the
     * world goes to whoever is next, and this game leaves it once that is done.
     */
    static void leave(String id) {
        leaving = id;
        Local.worlds().quit();
        Ui.show(new LeavingPage());
    }

    private static void leaveNow(Status s) {
        String id = leaving;
        leaving = "";
        if (s.member().isEmpty()) return;
        Local.worlds().remove(id, s.member(), a -> Local.worlds().refresh(SharedScreens.me()));
    }
}
