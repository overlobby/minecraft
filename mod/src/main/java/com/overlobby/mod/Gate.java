package com.overlobby.mod;

import com.mojang.authlib.GameProfile;
import com.overlobby.shared.Door.Answer;
import com.overlobby.shared.Sharing;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;

/** What the changed game classes ask. */
public final class Gate {
    private Gate() {}

    /**
     * Asked every tick for someone at login, when the game is done with their account and before it
     * lets them in.
     */
    public static Answer mayEnter(MinecraftServer server, Connection connection, GameProfile profile) {
        // The host's own connection never leaves the game.
        if (connection.isMemoryConnection()) return Answer.ENTER;
        WorldSide world = WorldSide.of(server);
        Sharing sharing = world != null ? world.sharing() : DedicatedSide.sharing(server);
        if (sharing == null) return Answer.ENTER;
        UUID id = Game.id(profile);
        String name = Game.name(profile);
        if (world == null || !sharing.isShared()) {
            if (id != null && sharing.people().isBlocked(id)) return Answer.BLOCKED;
            // Waited or was logging in over the internet when the host went offline.
            return world != null && world.isStrict() && isLocal(connection) ? Answer.CLOSED : Answer.ENTER;
        }
        return sharing.door().answer(connection, connection::isConnected, id, name, confirmed(server, id, name));
    }

    /**
     * An opened world is kinder than a server: if Minecraft can't confirm an account, it lets the
     * player in under an id made from the name, and whoever uses the host's name is not checked at
     * all. Neither is good enough for the internet.
     */
    private static boolean confirmed(MinecraftServer server, UUID id, String name) {
        if (id == null || name == null || Game.isOwner(server, id, name)) return false;
        UUID madeUp = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        return !madeUp.equals(id);
    }

    /** Whether a server list answer goes to a stranger: our side always connects from this computer. */
    public static boolean hidesDetails(Connection connection) {
        return WorldSide.isShared() && isLocal(connection);
    }

    private static boolean isLocal(Connection connection) {
        return isLocal(connection.getRemoteAddress());
    }

    /** Came in through the game's address: our side connects from this computer, the local network does not. */
    static boolean isLocal(java.net.SocketAddress from) {
        return from instanceof InetSocketAddress address && isLoopback(address.getAddress());
    }

    private static boolean isLoopback(InetAddress address) {
        return address != null && address.isLoopbackAddress();
    }
}
