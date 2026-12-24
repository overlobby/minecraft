package com.overlobby.mod;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

/**
 * Which of our changes to the game's classes are really in place. Another mod or a new version may
 * keep one out: then that feature is off, and without the checks at login nothing is shared.
 */
public final class Hooks {
    private static final Set<String> PLACED = ConcurrentHashMap.newKeySet();

    /** Changed as they load, and not loaded before the first player logs in. */
    private static final List<String> CLASSES = List.of(
            "net.minecraft.server.network.ServerLoginPacketListenerImpl$1",
            "net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl");

    private Hooks() {}

    private static void load(String type) {
        try {
            Class.forName(type, false, Hooks.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            // Its hook is missing then, too.
        }
    }

    /** Called by {@link com.overlobby.mod.mixin.Plugin} as it looks at the finished classes. */
    public static void placed(String hook) {
        PLACED.add(hook);
    }

    public static boolean has(String hook) {
        return PLACED.contains(hook);
    }

    /** Whether we see everyone who logs in. */
    static boolean canCheckLogin() {
        // The class is changed as it loads, so make sure it has.
        ServerLoginPacketListenerImpl.class.getName();
        return has("door");
    }

    /** Whether the host can play from another computer: every part of it, or their progress is not safe. */
    static boolean canHostMove() {
        CLASSES.forEach(Hooks::load);
        return has("askOwner") && has("owner") && has("ownFile") && has("came") && has("went") && has("place") && has("answered")
                && has("stayAway") && has("stayWithPack");
    }

    /** A world is also refused if joining could give commands. */
    static boolean canShareWorld() {
        MinecraftServer.class.getName();
        return canCheckLogin() && has("commands");
    }
}
