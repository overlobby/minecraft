package com.overlobby.mod;

import com.mojang.authlib.GameProfile;
import com.overlobby.shared.Door.Answer;
import com.overlobby.shared.Sharing;
import com.overlobby.shared.Tries.Why;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;

/** What the changed game classes ask. */
public final class Gate {
    /** Whom Minecraft confirmed, by the connection they log in with. */
    private static final Map<Connection, UUID> REAL = Collections.synchronizedMap(new WeakHashMap<>());

    /** Called on a thread of the login. */
    public static void isReal(Connection connection, UUID id) {
        REAL.put(connection, id);
    }

    private Gate() {}

    /**
     * Asked every tick for someone at login, when the game is done with their account and before it
     * lets them in.
     */
    public static Answer mayEnter(MinecraftServer server, Connection connection, GameProfile profile) {
        Answer answer = answer(server, connection, profile);
        // Counted by the time they are let in: HostMods tells them.
        if (!connection.isMemoryConnection() && isOnline(server)) Local.mods();
        if (answer == Answer.NOT_CONFIRMED) failed(server, connection, Game.name(profile), Why.ACCOUNT);
        return answer == Answer.ENTER || answer == Answer.WAIT ? answer : away(server, connection, answer);
    }

    /**
     * Asked every tick before that: Forge tells a player all about its mods first, and whoever uses the
     * host's name would get that without encryption, only to be turned away.
     */
    public static Answer mayStart(MinecraftServer server, Connection connection, GameProfile profile) {
        if (profile == null || connection.isMemoryConnection()) return Answer.ENTER;
        WorldSide world = WorldSide.of(server);
        if (world == null || !world.sharing().isShared()) return Answer.ENTER;
        // Not yet checked, so they may have no id.
        if (!Game.isOwner(server, Game.id(profile), Game.name(profile))) return Answer.ENTER;
        return away(server, connection, Answer.OWN_ACCOUNT);
    }

    private static Answer away(MinecraftServer server, Connection connection, Answer answer) {
        Sharing sharing = sharing(WorldSide.of(server), server);
        if (sharing != null && isLocal(connection)) sharing.turnedAway(answer);
        return answer;
    }

    /**
     * Someone's login ended before the door was asked about them.
     *
     * @param profile what is known of them; null when they said nothing yet
     */
    public static void leftLogin(MinecraftServer server, Connection connection, GameProfile profile) {
        if (profile == null) return;
        // Forge compares mods between the account and the door.
        failed(server, connection, Game.name(profile), atMods(profile) ? Why.MODS : Why.ACCOUNT);
    }

    /** Before Minecraft 1.20.2: whether a login is past the account, so that what follows is about mods. */
    public static boolean atMods(GameProfile profile) {
        return profile != null && confirmed(Game.id(profile), Game.name(profile));
    }

    static Sharing sharing(MinecraftServer server) {
        return sharing(WorldSide.of(server), server);
    }

    /** For the host's screens: somebody who came over the internet did not get in. Any thread. */
    public static void failed(MinecraftServer server, Connection connection, String name, Why why) {
        WorldSide world = WorldSide.of(server);
        if (world != null && world.sharing().isShared() && isLocal(connection)) world.tries().failed(name, why);
    }

    private static Sharing sharing(WorldSide world, MinecraftServer server) {
        return world != null ? world.sharing() : DedicatedSide.sharing(server);
    }

    private static Answer answer(MinecraftServer server, Connection connection, GameProfile profile) {
        WorldSide world = WorldSide.of(server);
        // The host's own connection never leaves the game.
        if (connection.isMemoryConnection()) {
            return world != null && world.isAway() ? world.hostJoins(connection, Game.id(profile)) : Answer.ENTER;
        }
        Sharing sharing = sharing(world, server);
        if (sharing == null) return Answer.ENTER;
        UUID id = Game.id(profile);
        String name = Game.name(profile);
        if (world == null || !sharing.isShared()) {
            if (id != null && sharing.people().isBlocked(id)) return Answer.BLOCKED;
            // The game lets in whoever has the host's name, as it takes the host to be in the world.
            if (world != null && world.isAway() && (world.isHost(id) || Game.isOwner(server, id, name))) return Answer.CLOSED;
            // We opened the world for friends, and the host went offline: the local network stays out too.
            if (world != null && world.isClosed()) return Answer.CLOSED;
            // Waited or was logging in over the internet when the host went offline.
            return world != null && world.isStrict() && isLocal(connection) ? Answer.CLOSED : Answer.ENTER;
        }
        if (id != null && name != null && (Game.isOwner(server, id, name) || world != null && world.isHost(id))) {
            if (!Hooks.canHostMove() || SharedWorld.hosts(server)) return Answer.OWN_ACCOUNT;
            // Their real account, and Minecraft said so: the game takes anyone for the host who has the name.
            boolean real = world != null && world.isHost(id) && confirmed(id, name) && id.equals(REAL.get(connection));
            return real ? world.hostJoins(connection, id) : Answer.NOT_CONFIRMED;
        }
        return sharing.door().answer(connection, connection::isConnected, id, name, confirmed(id, name));
    }

    /**
     * An opened world is kinder than a server: if Minecraft can't confirm an account, it lets the
     * player in under an id made from the name, which is not good enough for the internet.
     */
    private static boolean confirmed(UUID id, String name) {
        if (id == null || name == null) return false;
        UUID madeUp = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        return !madeUp.equals(id);
    }

    /** Whether a server list answer goes to a stranger: our side always connects from this computer. */
    public static boolean hidesDetails(Connection connection) {
        return WorldSide.isShared() && isLocal(connection);
    }

    /** Whether the server list and who is put out read "Powered by overlobby.com". */
    public static boolean poweredBy() {
        WorldSide world = WorldSide.current();
        return world != null && world.pages().poweredBy();
    }

    /** Whether this is the world opened here, and friends can join it through us. */
    static boolean isOnline(MinecraftServer server) {
        WorldSide world = WorldSide.of(server);
        return world != null && world.sharing().isShared();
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
