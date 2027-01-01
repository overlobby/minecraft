package com.overlobby.mod;

import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds.InWorld;
import com.overlobby.shared.Words;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
//? if >=1.20.5
import net.minecraft.network.protocol.common.ClientboundTransferPacket;

/**
 * The players of the shared world hosted here: who is in it, whose mod can be told things on
 * {@code overlobby:world}, and moving or putting them out for the core.
 */
public final class WorldPlayers {
    /**
     * Players whose mod said it reads {@code overlobby:world} (PROTOCOL 15), with the connection it
     * said so on: a player who joins again without the mod is not taken for one. Kept for any world
     * opened here, so that those already in a world that becomes a shared world count too.
     */
    private static final Map<UUID, Object> listeners = new ConcurrentHashMap<>();
    /** Who is in the hosted world, as the core was told last. */
    private static volatile List<InWorld> told = List.of();
    /** Who is in the world, for the player's screens; set on the server's thread. */
    private static volatile List<InGame> inGame = List.of();

    private WorldPlayers() {}

    /** Who is in the world, for the player's screens. */
    public record InGame(UUID id, String name) {}

    // As the world is hosted and closes (SharedWorld).

    static void hosting() {
        told = List.of();
    }

    static void unhosted() {
        inGame = List.of();
        told = List.of();
    }

    /** Any world opened here stops: its connections are gone. */
    static void serverLeft() {
        listeners.clear();
    }

    /** Every 20 ticks, on the server's thread; {@code hosted}: it is the shared world hosted here. */
    static void look(MinecraftServer server, boolean hosted) {
        listeners.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        if (hosted) count(server);
    }

    private static void count(MinecraftServer server) {
        List<InWorld> now = new ArrayList<>();
        List<InGame> names = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            names.add(new InGame(p.getUUID(), Game.name(p.getGameProfile())));
            // The host's own game needs no messages from itself.
            boolean mod = !Game.isOwner(server, p) && listens(p);
            now.add(new InWorld(p.getUUID(), mod));
        }
        inGame = List.copyOf(names);
        if (now.equals(told)) return;
        told = List.copyOf(now);
        Local.worldsIfMade().players(told);
    }

    /** Who is in the hosted world, as last counted. */
    public static List<InGame> inGame() {
        return inGame;
    }

    /** Whether this player's mod reads {@code overlobby:world} on the hosted world, so it can be told things. */
    public static boolean hasMod(UUID player) {
        if (SharedWorld.hosted() == null) return false;
        for (InWorld one : told) if (one.player().equals(player)) return one.withMod();
        return false;
    }

    // What the changed game classes tell.

    /**
     * A player's mod sent the empty message (PROTOCOL 15) on this connection. Anything else, and the
     * same again, changes nothing. Only for a world opened here: a server keeps nothing of it.
     */
    public static void listening(MinecraftServer server, UUID player, Object connection, boolean empty) {
        if (empty && WorldSide.of(server) != null) listeners.put(player, connection);
    }

    private static boolean listens(ServerPlayer p) {
        return listeners.get(p.getUUID()) == p.connection && Channel.reaches(p);
    }

    /** A shared world takes players that the old host sent over with the game's transfer. */
    public static boolean acceptsTransfers(MinecraftServer server) {
        return SharedWorld.hosts(server) && Hooks.has("transfers");
    }

    // What the core asks; each returns at once. A task that runs after its world stopped does nothing.

    /** Whether this version has the game's own transfer, and the world takes transferred players. */
    public static boolean canTransfer() {
        //? if >=1.20.5 {
        return Hooks.has("transfers");
        //?} else {
        /*return false;
        *///?}
    }

    public static void moveAway(byte[] moving, String address, int port) {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) return;
        boolean transfer = canTransfer();
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) return;
            for (ServerPlayer p : List.copyOf(s.getPlayerList().getPlayers())) {
                if (Game.isOwner(s, p)) continue;
                // A player's mod waits and joins again by itself, at the address they came by: the world's,
                // unless they came over the local network.
                if (listens(p) && Gate.isLocal(from(p))) {
                    Channel.send(p, moving);
                } else if (transfer) {
                    //? if >=26.4 {
                    p.connection.send(new ClientboundTransferPacket(address, port, Map.of()));
                    //?} elif >=1.20.5 {
                    /*p.connection.send(new ClientboundTransferPacket(address, port));
                    *///?}
                } else {
                    Game.kick(p, "closing.moved");
                }
            }
        });
    }

    private static SocketAddress from(ServerPlayer p) {
        //? if >=1.20 {
        return p.connection.getRemoteAddress();
        //?} else {
        /*return p.connection.connection.getRemoteAddress();
        *///?}
    }

    public static void kick(UUID player, Closing why, String name, Runnable gone) {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) {
            gone.run();
            return;
        }
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) {
                gone.run();
                return;
            }
            ServerPlayer p = s.getPlayerList().getPlayer(player);
            // Leaving writes their file, on this thread, before it returns.
            if (p != null && !Game.isOwner(s, p)) close(p, why, name);
            gone.run();
        });
    }

    /** Everyone but the host, before the world closes. */
    static void kickAll(MinecraftServer s, Closing why, String name) {
        for (ServerPlayer p : List.copyOf(s.getPlayerList().getPlayers())) {
            if (!Game.isOwner(s, p)) close(p, why, name);
        }
    }

    public static void send(UUID player, byte[] message) {
        MinecraftServer s = SharedWorld.hosted();
        if (s == null) return;
        s.execute(() -> {
            if (!SharedWorld.hosts(s)) return;
            ServerPlayer p = s.getPlayerList().getPlayer(player);
            if (p != null && listens(p)) Channel.send(p, message);
        });
    }

    /** They read why the world closes on them. */
    private static void close(ServerPlayer p, Closing why, String name) {
        String key = "closing." + why.name().toLowerCase(Locale.ROOT);
        // The others ask them to join again: nothing else should stand there.
        if (why == Closing.QUIT || why == Closing.NOT_SHARED) Game.closed(p, Gate.poweredBy(), key);
        else if (why == Closing.HOSTED_ELSEWHERE) Game.kick(p, key, Words.clean(name, 64));
        else Game.kick(p, key);
    }
}
