package com.overlobby.mod;

import com.overlobby.core.WorldHooks.Closing;
import java.lang.ref.WeakReference;
import java.util.List;
import net.minecraft.server.MinecraftServer;

/**
 * The shared world this game hosts, on the server's side: which server hosts it, from {@link #hosting}
 * until it is left or closes. Its saving is {@link WorldSaving}'s and its players {@link WorldPlayers}'.
 * The rest (opening and closing) is the player's side, in {@code client.Hosting}.
 */
public final class SharedWorld {
    private static final WeakReference<MinecraftServer> NONE = new WeakReference<>(null);

    private static volatile MinecraftServer hosted;
    /** The last server that hosted one, until it is gone: it may still be stopping. */
    private static volatile WeakReference<MinecraftServer> last = NONE;
    /** The core asked this server to close, and why: its players read it as it stops. */
    private static volatile MinecraftServer closeAsked;
    private static volatile Closing closeWhy = Closing.FAILED;
    private static volatile String closeName = "";
    /** A hosted world that the game stopped by its own way (the death screen, the window closed). */
    private static volatile MinecraftServer stoppedByItself;
    /** That world's server has ended: its folder is closed and holds everything the game wrote. */
    private static volatile boolean closedWhole;
    // Only on the server's thread.
    private static int ticks;

    private SharedWorld() {}

    /** The world open on this server is a shared world, hosted here, and open to players. */
    public static void hosting(MinecraftServer server) {
        WorldSaving.hosting(server);
        WorldPlayers.hosting();
        closeAsked = null;
        stoppedByItself = null;
        closedWhole = false;
        hosted = server;
        last = new WeakReference<>(server);
    }

    public static MinecraftServer hosted() {
        return hosted;
    }

    public static boolean hosts(MinecraftServer server) {
        return server != null && server == hosted;
    }

    /** The server that hosted a shared world last, if it has not stopped yet; else null. */
    public static MinecraftServer stopping() {
        MinecraftServer s = last.get();
        return s == null || s.isShutdown() ? null : s;
    }

    /**
     * The world stays open, but no longer as a shared world (its owner turned sharing off): it goes on and
     * saves as any world.
     */
    public static void detach(MinecraftServer server) {
        if (hosted != server) return;
        // It runs on as any world: nothing waits for it to stop.
        last = NONE;
        WorldSaving.resume();
        server.execute(() -> {
            hosted = null;
            WorldPlayers.unhosted();
            closeAsked = null;
        });
    }

    /**
     * The core asked the hosted world to close. {@code drop}: the folder stays the copy that was sent;
     * else the game saves it as it stops, as any world.
     */
    public static void closing(MinecraftServer server, Closing why, String name, boolean drop) {
        closeWhy = why;
        closeName = name == null ? "" : name;
        closeAsked = server;
        WorldSaving.closing(server, drop);
    }

    /** The world could not be left after {@link #closing}, and its server runs on: its writes are kept again. */
    public static void closeFailed(MinecraftServer server) {
        if (closeAsked == server) closeAsked = null;
        WorldSaving.closeFailed(server);
    }

    /** As the server stops, on its thread, before the game puts the players out and saves. */
    static void left(MinecraftServer server) {
        WorldPlayers.serverLeft();
        WorldSaving.endHold();
        if (hosted != server) return;
        boolean asked = closeAsked == server;
        closeAsked = null;
        // The players read why, before the game puts them out with its own words.
        if (asked) WorldPlayers.kickAll(server, closeWhy, closeName);
        boolean scanning = WorldSaving.left(server);
        hosted = null;
        WorldPlayers.unhosted();
        if (!asked) {
            // Nobody else is in it now: the core does not hand it to someone who was put out.
            stoppedByItself = server;
            Local.worldsIfMade().players(List.of());
            // The game saves it as it stops, without ticks, maybe for long: that is no frozen game.
            Local.worldsIfMade().stopping();
            if (scanning) WorldSaving.waitForScan();
        }
    }

    /** A hosted world the game stopped by itself, until {@link #ended}; else null. */
    public static MinecraftServer stoppedByItself() {
        return stoppedByItself;
    }

    /**
     * Its server has ended: the core may read the folder as it is for its last save, and again if that
     * save is tried again, until another world is hosted here.
     */
    public static void ended(MinecraftServer server) {
        if (stoppedByItself != server) return;
        stoppedByItself = null;
        closedWhole = true;
    }

    static boolean closedWhole() {
        return closedWhole;
    }

    /** Every tick of a world opened here, on its server's thread. */
    static void tick(MinecraftServer server) {
        boolean hostsIt = hosts(server);
        if (ticks++ % 20 == 0) WorldPlayers.look(server, hostsIt);
        if (hostsIt) Local.worldsIfMade().ticked();
    }
}
