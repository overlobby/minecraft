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
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.Words;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * "Shared world" of the Friends screen: turning sharing on and off for the world open here, and a trusted
 * host leaving the world it hosts. Keeps how that goes until the core takes over. On the game's thread.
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

    private ShareSwitch() {}

    /** On every tick of the game. */
    static void tick() {
        WorldSide here = WorldSide.current();
        if (here != lastWorld) {
            lastWorld = here;
            turnFailed = "";
        }
        if (!turning.isEmpty() && hostAskedAt > 0 && !heardSinceHost && System.currentTimeMillis() - hostAskedAt > SILENT_MS) {
            // The core took the world but never began: signed out meanwhile, say. Saving goes on as before.
            MinecraftServer server = Ui.game().getSingleplayerServer();
            if (server != null) WorldSaving.releaseHold(server);
            turning = "";
            hostAskedAt = 0;
            turnFailed = Words.get("failed");
        }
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

    /** Whether "Shared world" reads ON for the world open here. */
    static boolean on(WorldSide here) {
        World w = SharedScreens.hosted();
        return !turning.isEmpty() || w != null && w.shared() && here != null && SharedWorld.hosts(here.server());
    }

    /** Whether the world is still on its way to being shared: its page has nothing to show yet. */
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

    /** "Shared world: OFF" pressed: asks, then shares the world open here. */
    static void turnOn(WorldSide here, Screen back) {
        Worlds worlds = Local.worlds();
        SharedScreens.watch();
        turnFailed = "";
        Worlds.Availability a = worlds.availability();
        if (!a.available()) {
            // Someone not signed in reads what it is first, as they would before turning it on.
            unavailable(a, back, a.why() == Unavailable.NOT_SIGNED_IN ? Words.get("turn_on.line") + " " : "");
            return;
        }
        Ui.show(new AskPage(Words.get("shared.title"), Words.get("turn_on.line"), Words.get("turn_on.go"), () -> {
            share(here);
            Ui.show(back);
        }, back));
    }

    /** Why shared worlds can't be had here; signing in, when that is what they need. */
    static void unavailable(Worlds.Availability a, Screen back) {
        unavailable(a, back, "");
    }

    private static void unavailable(Worlds.Availability a, Screen back, String before) {
        String why = before + SharedScreens.why(a);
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

    private static void share(WorldSide here) {
        MinecraftServer server = here.server();
        Path folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        String folderName = folder.getFileName().toString();
        String name = Words.clean(server.getWorldData().getLevelName(), 64);
        ModList mods = Local.mods();
        if (mods == null) {
            turnFailed = Words.get("mods.counting");
            return;
        }
        Worlds worlds = Local.worlds();
        Path saves = Ui.game().getLevelSource().getBaseDir();
        turning = folderName;
        turnedId = "";
        hostAskedAt = 0;
        WorldSaving.holdForFirstUpload(server);
        Local.files().execute(() -> {
            String known = new WorldFolders(saves).worldIn(folderName);
            World had = known.isEmpty() ? null : SharedScreens.world(known);
            if (had != null && had.role() == Role.OWNER) {
                // Shared before, and turned off since: on again, with its copy.
                worlds.on(had.id(), a -> Ui.game().execute(() -> shared(saves, folderName, folder, a, mods)));
            } else {
                worlds.share(folder, name, mods, a -> Ui.game().execute(() -> shared(saves, folderName, folder, a, mods)));
            }
        });
    }

    private static void shared(Path saves, String folderName, Path folder, Answer<World> a, ModList mods) {
        if (!a.ok() || a.value() == null) {
            MinecraftServer here = Ui.game().getSingleplayerServer();
            if (here != null) WorldSaving.releaseHold(here);
            turning = "";
            turnFailed = switch (a.code()) {
                case "too_large" -> a.limit() > 0 ? Words.get("share.too_large.limit", Words.size(a.limit())) : Words.get("share.too_large");
                case "limit_reached" -> Words.get("share.full");
                case "plan_limit" -> Words.get("share.plan_limit");
                case "unavailable" -> Words.get("share.unavailable");
                default -> Words.get("failed");
            };
            return;
        }
        World w = a.value();
        Worlds worlds = Local.worlds();
        MinecraftServer open = Ui.game().getSingleplayerServer();
        if (turning.isEmpty() || open == null || !open.getWorldPath(LevelResource.ROOT)
                .toAbsolutePath().normalize().equals(folder)) {
            // The world was closed meanwhile: it is shared, and opens the next time it is chosen.
            turning = "";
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

    /** "Turn off", asked first by the Shared world page. The world stays open here, as any world. */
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
