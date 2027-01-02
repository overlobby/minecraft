package com.overlobby.mod;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.WorldHooks;
import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.shared.Folders;
import com.overlobby.shared.ModFiles;
import com.overlobby.shared.Settings;
import com.overlobby.shared.Sharing;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/**
 * The core of the game on this computer, for as long as the game runs: worlds opened here use it, and
 * so do shared worlds, which are hosted, handed over and saved also while no world is open.
 */
public final class Local {
    /** Files, and what must follow them in order: off the game's thread, one after another. */
    private static final Executor FILES = Sharing.disk();
    private static final long EXIT_WAIT_NANOS = 10_000_000_000L;

    private static Sharing sharing;
    private static volatile WorldHooks hooks;
    private static volatile Supplier<List<ModFiles.Found>> loaderMods = List::of;
    private static volatile Supplier<List<ModFiles.Found>> everyMod = List::of;
    private static volatile Path crash;
    private static volatile Supplier<String> loaderVersion = () -> "unknown";
    private static volatile ModList mods;
    private static boolean counting;
    private static volatile boolean used;
    private static volatile boolean signedInBefore;
    private static volatile boolean neverAsked;
    private static volatile boolean usedBefore;

    private Local() {}

    /**
     * The loader says which mods there are, at its start.
     *
     * @param every also those that run only on the player's side
     */
    public static void loader(Supplier<List<ModFiles.Found>> found, Supplier<List<ModFiles.Found>> every, Supplier<String> version) {
        loaderMods = found;
        everyMod = every;
        loaderVersion = version;
    }

    /** Set once by the game's own side, before the core is made. */
    public static void hooks(WorldHooks worldHooks) {
        hooks = worldHooks;
    }

    /** Made on first use, so nothing goes online before someone asks. */
    public static synchronized Sharing sharing() {
        if (sharing == null) {
            Path folder = Folders.perUser();
            Executor disk = Sharing.disk();
            Settings settings = new Settings(folder.resolve("settings.properties"), disk, false);
            sharing = new Sharing(Mod.setup(Kind.WORLD, folder), settings, disk, state -> WorldSide.changed());
            sharing.whenMade(core -> {
                WorldHooks h = hooks;
                if (h != null) core.worlds().hooks(h);
            });
        }
        return sharing;
    }

    /** Shared worlds; makes the core. */
    public static Worlds worlds() {
        return sharing().worlds();
    }

    /** Shared worlds if the core is made, else {@link Worlds#NONE}: for what only matters once it runs. */
    public static Worlds worldsIfMade() {
        Sharing s;
        synchronized (Local.class) {
            s = sharing;
        }
        Worlds w = s == null ? null : s.worldsIfMade();
        return w == null ? Worlds.NONE : w;
    }

    /** Whether this computer opens or hosts a shared world: the core's own pages show that. */
    public static boolean openingWorld() {
        return switch (worldsIfMade().status().phase()) {
            case IDLE, PLAYING, MOVING, ENDED -> false;
            default -> true;
        };
    }

    public static Executor files() {
        return FILES;
    }

    /**
     * Whether this person has used shared worlds on this computer: then the core is made at once for
     * the world list and for joining, and not otherwise. Looked up once, off the game's thread; false
     * until then.
     */
    public static boolean used() {
        return used;
    }

    /** The person opened shared worlds. */
    public static void use() {
        used = true;
    }

    /** At the game's start. */
    public static void lookUp() {
        FILES.execute(() -> {
            Path worlds = Folders.perUser().resolve("worlds");
            signedInBefore = Files.exists(worlds.resolve("account"));
            // A folder from a version before shared worlds: it has a key, and nothing says whether it is signed in.
            usedBefore = Files.exists(Folders.perUser().resolve("identity"));
            neverAsked = !Files.isDirectory(worlds) && usedBefore;
            crash = Overlobby.crashed(Folders.perUser()).orElse(null);
            used = signedInBefore || Files.exists(worlds.resolve("worlds.json"));
        });
    }

    /**
     * Whether this computer is signed in with an account: as the core says while it runs, else as it
     * said last time. Never makes the core.
     */
    public static boolean signedIn() {
        Sharing s;
        synchronized (Local.class) {
            s = sharing;
        }
        if (s != null && s.worldsIfMade() != null && !s.state().account().isEmpty()) return true;
        return signedInBefore;
    }

    /**
     * Whether this computer was used before shared worlds and has not asked since whether it is signed
     * in: then nobody is told to sign in before the core says so.
     */
    public static boolean neverAsked() {
        return neverAsked;
    }

    /** Whether this computer had gone online or signed in with the mod before this game started. */
    public static boolean usedBefore() {
        return usedBefore;
    }

    /**
     * The game closes. A shared world it stopped by itself gets its last save and is given up (for a
     * few seconds at most, while the window goes), then the core ends, so that nobody waits for this
     * computer.
     *
     * <p>This is the one wait on the game's thread (CONTRIBUTING: nothing waits there). The process ends
     * once this returns, and with it the core: without the wait the last save would not reach the other
     * players, who would wait for this computer to come back. The window has nothing left to draw.
     */
    public static void exit() {
        Sharing s;
        synchronized (Local.class) {
            s = sharing;
        }
        if (s == null) return;
        Worlds w = worldsIfMade();
        MinecraftServer byItself = SharedWorld.stoppedByItself();
        if (byItself != null && byItself.isShutdown()) {
            SharedWorld.ended(byItself);
            Worlds.Phase phase = w.status().phase();
            if (phase == Worlds.Phase.HOSTING || phase == Worlds.Phase.AWAY || phase == Worlds.Phase.LOADING) w.quit();
        }
        long until = System.nanoTime() + EXIT_WAIT_NANOS;
        while (System.nanoTime() - until < 0 && busy(w.status().phase())) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        s.stop(1000);
    }

    /** Holds the lock of a world that has no game any more. */
    private static boolean busy(Worlds.Phase phase) {
        return phase == Worlds.Phase.HOSTING || phase == Worlds.Phase.AWAY || phase == Worlds.Phase.LEAVING
                || phase == Worlds.Phase.HANDING_OVER || phase == Worlds.Phase.LOADING;
    }

    /** The crash report to ask about, the first time; then null. */
    public static Path newCrash() {
        Path now = crash;
        if (now != null) crash = null;
        return now;
    }

    /**
     * Sends a bug report; makes the core.
     *
     * @param crashReport or null
     * @param sent        as for {@link Overlobby#report}, on another thread
     */
    public static void report(String page, String message, Path crashReport, Consumer<String> sent) {
        FILES.execute(() -> {
            List<String> mods = everyMod.get().stream().map(f -> f.id() + " " + f.version()).toList();
            sharing().report(new Overlobby.Report(page, message, Mod.kept(), mods, crashReport), sent);
        });
    }

    /** What this game runs, as a world's mod list; null while it is counted, off the game's thread. */
    public static ModList mods() {
        ModList now = mods;
        if (now == null) count();
        return now;
    }

    private static synchronized void count() {
        if (counting) return;
        counting = true;
        Thread t = new Thread(() -> {
            try {
                mods = ModFiles.list(Mod.gameVersion(), Mod.loader(), loaderVersion.get(), loaderMods.get());
            } catch (RuntimeException e) {
                Mod.warn("The list of mods could not be made ({}).", e.getClass().getSimpleName());
                synchronized (Local.class) {
                    counting = false;
                }
            }
        }, "Overlobby mods");
        t.setDaemon(true);
        t.start();
    }
}
