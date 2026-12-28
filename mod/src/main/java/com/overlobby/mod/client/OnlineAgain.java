package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSide;
import net.minecraft.world.level.storage.LevelResource;

/**
 * A world that a friend has joined goes online by itself each time it is opened, until the host goes offline
 * in it. A world nobody joined stays as the game opens it: offline, and paused with the menu. A shared world
 * goes online by its own way ({@link Hosting}). On the game's thread.
 */
final class OnlineAgain {
    /** How long the host is in the world first: the game is still sending it the world. */
    private static final int SETTLE_TICKS = 20;

    private static WorldSide last;
    private static String key = "";
    private static boolean kept;
    private static boolean tried;
    private static int ticks;

    private OnlineAgain() {}

    /** On every tick of the game. */
    static void look(WorldSide world) {
        if (world != last) {
            last = world;
            tried = false;
            ticks = 0;
            key = world == null ? "" : key(world);
            kept = world != null && world.sharing().goesOnline(key);
        }
        if (world == null || ShareSwitch.on(world) || Local.openingWorld()) return;
        if (world.sharing().gameOnline()) {
            // Also when the host pressed first.
            tried = true;
            if (!kept && !world.guests().isEmpty()) keep(true);
            return;
        }
        if (tried || !kept || Ui.game().player == null || ++ticks < SETTLE_TICKS) return;
        // Once: a world that is refused now says why in the chat.
        tried = true;
        Hosting.goOnline(world);
    }

    /** The host went offline: from now on they decide each time, until a friend joins again. */
    static void stop(WorldSide world) {
        if (world != last) return;
        tried = true;
        if (kept) keep(false);
    }

    private static void keep(boolean on) {
        kept = on;
        last.sharing().goesOnline(key, on);
    }

    /** With its seed: another world made later in a folder of the same name was never online. */
    private static String key(WorldSide world) {
        return world.server().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize() + " " + world.server().overworld().getSeed();
    }
}
