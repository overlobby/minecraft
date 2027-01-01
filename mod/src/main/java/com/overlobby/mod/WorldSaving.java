package com.overlobby.mod;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * The game's own saving of the shared world hosted here, which the core turns off and on: while it reads
 * the files of a save, while the world stands still, while it closes for another host, and before its
 * first upload. What the changed game classes ask is answered here too.
 */
public final class WorldSaving {
    /** How long a world that stops by itself waits for the core to finish reading its files. */
    private static final long SCAN_WAIT_MS = 10_000;
    private static final WeakReference<MinecraftServer> NONE = new WeakReference<>(null);

    /** Our own saves: the core saves after them by itself. */
    private static volatile boolean ourSave;
    /** The game's saving waits for the first upload of a world that was open when it was shared. */
    private static volatile boolean held;
    /**
     * This server closes without saving again (WorldHooks#close), until its thread has ended. Weak: a
     * world that stopped by itself is never told that it has ended.
     */
    private static volatile WeakReference<MinecraftServer> dropping = NONE;
    /** Between stopSaving and resumeSaving: the core reads the files. */
    private static volatile boolean paused;
    /** Open from stopSaving until resumeSaving. */
    private static volatile CountDownLatch scan = new CountDownLatch(0);
    /** The world stands still: what happens now is not kept (PROTOCOL 10.5). */
    private static volatile boolean still;
    /** Asked to stand still while the core read the files: it does once they are read. */
    private static volatile boolean stillAfterScan;
    // Only on the server's thread.
    private static final Set<ServerLevel> heldOff = new HashSet<>();
    private static final Set<ServerLevel> savingOff = new HashSet<>();
    private static final Set<ServerLevel> stillOff = new HashSet<>();
    private static boolean frozenByUs;
    /** Everything was written as the world began to stand still. */
    private static boolean writtenStill;

    private WorldSaving() {}

    // As the world is hosted and closes (SharedWorld).

    static void hosting(MinecraftServer server) {
        if (held) releaseHold(server);
        paused = false;
        still = false;
        stillAfterScan = false;
    }

    /**
     * Sharing is turned on for the world open on this server: it is written whole now, and the game's own
     * saves wait until the world is hosted. A chunk the game unloads meanwhile, or a player who leaves, is
     * still written, as while the core reads the files of any save.
     */
    public static void holdForFirstUpload(MinecraftServer server) {
        server.execute(() -> {
            // A stopping server still runs its tasks, after its last save was let through (endHold).
            if (!server.isRunning()) return;
            save(server, true);
            held = true;
            for (ServerLevel level : server.getAllLevels()) {
                if (!level.noSave) {
                    level.noSave = true;
                    heldOff.add(level);
                }
            }
        });
    }

    /** The game saves again by itself: the world is hosted, or it was not shared after all. */
    public static void releaseHold(MinecraftServer server) {
        server.execute(WorldSaving::endHold);
    }

    /** On the server's thread. */
    static void endHold() {
        held = false;
        for (ServerLevel level : heldOff) {
            if (!savingOff.contains(level) && !stillOff.contains(level)) level.noSave = false;
        }
        heldOff.clear();
    }

    /**
     * The core asked the hosted world to close. {@code drop}: the folder stays the copy that was sent;
     * else the game saves it as it stops, as any world.
     */
    static void closing(MinecraftServer server, boolean drop) {
        if (drop) {
            dropping = new WeakReference<>(server);
        } else {
            still = false;
            paused = false;
        }
    }

    static void closeFailed(MinecraftServer server) {
        if (dropping.get() == server) dropping = NONE;
    }

    /** The world closed and its server ended: writes are kept again. */
    public static void doneDropping() {
        dropping = NONE;
    }

    /** Whether the hosted world stands still now: what was done since is not kept. */
    public static boolean standsStill() {
        return SharedWorld.hosted() != null && still;
    }

    /**
     * The hosted world's server stops, on its thread, before the game's stop save. Returns whether the
     * core is reading the files of a save that the stop save would change under it ({@link #waitForScan}).
     */
    static boolean left(MinecraftServer server) {
        // What was done while it stood still is not kept, however it stops.
        if (still) dropping = new WeakReference<>(server);
        boolean scanning = paused && !still;
        paused = false;
        still = false;
        stillAfterScan = false;
        // The game turns saving on again for its last save itself; a frozen tick stays with the world.
        savingOff.clear();
        stillOff.clear();
        frozenByUs = false;
        return scanning;
    }

    /**
     * On the stopping server's thread, until the core has read the files of its save: the stop save writes
     * level.dat, the players' files and data/ whatever saving says, and a scan that read some of them
     * before and some after would mix two saves. This holds the server's thread, not the game's, which
     * draws "Saving world" meanwhile. Past {@link #SCAN_WAIT_MS} the stop save goes ahead; the core's last
     * save, once the server has ended, reads the folder again.
     */
    static void waitForScan() {
        try {
            if (!scan.await(SCAN_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Mod.LOG.warn("The shared world stopped while its files were read, and saves now.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // What the changed game classes ask.

    /**
     * Writes that are not kept: the world's files, the players', their statistics and advancements,
     * level.dat and data/. While the world closes for the core (until its server has ended); and while a
     * hosted world stands still, but for our own saves, so that the folder stays the copy that was sent
     * and is not taken for one changed by hand. Any other world writes as always.
     */
    public static boolean dropsWrites() {
        MinecraftServer d = dropping.get();
        if (d != null && !d.isShutdown()) return true;
        return SharedWorld.hosted() != null && still && !ourSave;
    }

    /**
     * The game's own saves of the whole world (the autosave, "/save-all"): none while the core reads the
     * files after {@link #stopSaving} or before the first upload, so that level.dat and the players' files
     * are those written for that save, and none while the world stands still or closes. A player who
     * leaves meanwhile is still written, and so are chunks the game unloads: the core reads those again.
     */
    public static boolean skipsSaves() {
        return dropsWrites() || !ourSave && (held || SharedWorld.hosted() != null && paused);
    }

    /** The game's own save finished: the autosave, or one somebody asked for with a command. */
    public static void saved(MinecraftServer server) {
        if (SharedWorld.hosts(server) && !ourSave && !skipsSaves()) Local.worldsIfMade().saved();
    }

    // What the core asks; each returns at once. A task that runs after its world stopped does nothing.

    public static void stopSaving(Consumer<Boolean> done) {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) {
            // A world the game stopped by itself is whole on disk: the core may read it.
            done.accept(SharedWorld.closedWhole());
            return;
        }
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) {
                done.accept(false);
                return;
            }
            // What was done since the world stood still is not kept, so it is not written now either.
            boolean ok = still && writtenStill || save(s, true);
            // Off only after a save that worked: else the game's own saving would stay off until the next try.
            if (ok) {
                scan = new CountDownLatch(1);
                paused = true;
                for (ServerLevel level : s.getAllLevels()) {
                    if (!level.noSave) {
                        level.noSave = true;
                        savingOff.add(level);
                    }
                }
            }
            done.accept(ok);
        });
    }

    public static void resumeSaving() {
        // Before anything else: a server that stops meanwhile waits for this on its own thread.
        scan.countDown();
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) return;
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) return;
            paused = false;
            for (ServerLevel level : savingOff) if (!stillOff.contains(level)) level.noSave = false;
            savingOff.clear();
            if (stillAfterScan) {
                stillAfterScan = false;
                standStill(s);
            }
        });
    }

    /** The game's own full save, as its autosave does. */
    public static void save(Consumer<Boolean> done) {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) {
            done.accept(false);
            return;
        }
        s.execute(() -> done.accept(SharedWorld.hosts(s) && save(s, false)));
    }

    /** @param flush wait for every chunk to be written, saving or not, as "/save-all flush" does */
    private static boolean save(MinecraftServer s, boolean flush) {
        ourSave = true;
        try {
            s.saveEverything(true, flush, flush);
            return true;
        } catch (RuntimeException e) {
            Mod.LOG.warn("The game could not save the shared world ({}).", e.getClass().getSimpleName());
            return false;
        } finally {
            ourSave = false;
        }
    }

    /** Whether this version can make the world stand still with its players connected. */
    public static boolean canStandStill() {
        //? if >=1.20.3 {
        return true;
        //?} else {
        /*return false;
        *///?}
    }

    public static void standStill() {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) return;
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) return;
            // The core reads the files of a save: a flush now would change them under it. It stands still
            // once they are read (resumeSaving, which always follows), and the last save waits for that one.
            if (paused) {
                stillAfterScan = true;
                return;
            }
            standStill(s);
        });
    }

    /** On the server's thread. */
    private static void standStill(MinecraftServer s) {
        // Everything up to now is written first: a chunk that unloads, or a player who leaves, while
        // the world stands still is not written again.
        writtenStill = save(s, true);
        still = true;
        //? if >=1.20.3 {
        if (!s.tickRateManager().isFrozen()) {
            s.tickRateManager().setFrozen(true);
            frozenByUs = true;
        }
        //?}
        for (ServerLevel level : s.getAllLevels()) {
            if (!level.noSave) {
                level.noSave = true;
                stillOff.add(level);
            }
        }
    }

    /**
     * The world goes on (a hand-over that did not happen), and so does the game's own saving: the last
     * save turned it off and nothing else turns it on.
     */
    public static void resume() {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) return;
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) return;
            //? if >=1.20.3 {
            if (frozenByUs) s.tickRateManager().setFrozen(false);
            //?}
            frozenByUs = false;
            still = false;
            stillAfterScan = false;
            paused = false;
            for (ServerLevel level : stillOff) level.noSave = false;
            for (ServerLevel level : savingOff) level.noSave = false;
            stillOff.clear();
            savingOff.clear();
        });
    }
}
