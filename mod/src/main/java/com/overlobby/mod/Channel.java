package com.overlobby.mod;

import com.overlobby.shared.WorldChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
//? if >=1.21.11 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}
//? if >=1.20.5 {
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
//?} else {
/*import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
*///?}

/**
 * The custom payload channel {@code overlobby:world} (PROTOCOL 15), with the game's own packets and no
 * loader's: players without the mod never see it, and the game asks nobody for it.
 *
 * <p>It goes straight onto the {@link Connection}. A loader may refuse, in the packet listener's
 * {@code send}, a payload whose channel it did not agree with the other side (NeoForge does), and that
 * refusal ends the connection. The connection itself sends any packet the game can encode.
 */
public final class Channel {
    //? if >=1.21.11 {
    public static final Identifier ID = Identifier.fromNamespaceAndPath(WorldChannel.NAMESPACE, WorldChannel.PATH);
    //?} elif >=1.21 {
    /*public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(WorldChannel.NAMESPACE, WorldChannel.PATH);
    *///?} else {
    /*public static final ResourceLocation ID = new ResourceLocation(WorldChannel.NAMESPACE, WorldChannel.PATH);
    *///?}

    /** A server's packet listener, with its connection ({@code mixin.ServerConnectionMixin}). */
    public interface Wire {
        Connection overlobby$wire();
    }

    /** The game caps a payload to a server at this many bytes, and one to a player at 1 MiB. */
    private static final int TO_SERVER_MAX = 32767;

    private Channel() {}

    /**
     * Whether our codec is given for the direction whose payloads the game caps at {@code max} bytes. Only
     * where the hook that takes our messages is in place: else ours would reach the loader, which may end the
     * connection for a channel nobody registered (NeoForge does), while the game's own codec reads them as
     * nothing. In one game both sides share the codec, so a side without it sends nothing either.
     */
    public static boolean codecFor(int max) {
        return max <= TO_SERVER_MAX ? serverTakes() : Hooks.has("received");
    }

    /** Whether a server here takes what players send on the channel ({@code mixin.ServerPayloadMixin}). */
    private static boolean serverTakes() {
        // The class is changed as it loads: make sure it has.
        ServerGamePacketListenerImpl.class.getName();
        return Hooks.has("listening");
    }

    /**
     * Whether this game encodes what it sends to a server and reads what comes back: without our codec the
     * game's own one for unknown payloads fails on ours and ends the connection, and without the reading
     * hook a loader may end it for a payload nobody takes.
     */
    public static boolean works() {
        //? if >=1.20.5 {
        net.minecraft.network.protocol.common.custom.DiscardedPayload.class.getName();
        return Hooks.has("payload") && Hooks.has("received") && serverTakes();
        //?} else {
        /*return Hooks.has("received");
        *///?}
    }

    /** Whether the host can send to this player at all. */
    static boolean reaches(ServerPlayer player) {
        //? if >=1.20.5 {
        net.minecraft.network.protocol.common.custom.DiscardedPayload.class.getName();
        // Our codec to players is given only where this game reads what they carry (codecFor).
        boolean codec = Hooks.has("payload") && Hooks.has("received");
        //?} else {
        /*boolean codec = true;
        *///?}
        return codec && (Object) player.connection instanceof Wire;
    }

    /** From the host's world to one player. Never ends their connection. */
    static void send(ServerPlayer player, byte[] message) {
        if (!reaches(player)) return;
        try {
            ((Wire) (Object) player.connection).overlobby$wire().send(toPlayer(message));
        } catch (RuntimeException e) {
            Mod.LOG.warn("A message to a player could not be sent ({}).", e.getClass().getSimpleName());
        }
    }

    /** From this game to the server it plays on: that it has the mod. Never ends the connection. */
    public static void tellServer(Connection connection) {
        if (connection == null || !works()) return;
        try {
            connection.send(toServer(WorldChannel.LISTENING));
        } catch (RuntimeException e) {
            Mod.LOG.warn("The server could not be told about the mod ({}).", e.getClass().getSimpleName());
        }
    }

    static Packet<?> toPlayer(byte[] message) {
        //? if >=1.20.5 {
        return new ClientboundCustomPayloadPacket(new WorldPayload(message.clone()));
        //?} else {
        /*return new ClientboundCustomPayloadPacket(ID, new FriendlyByteBuf(Unpooled.wrappedBuffer(message.clone())));
        *///?}
    }

    static Packet<?> toServer(byte[] message) {
        //? if >=1.20.5 {
        return new ServerboundCustomPayloadPacket(new WorldPayload(message.clone()));
        //?} else {
        /*return new ServerboundCustomPayloadPacket(ID, new FriendlyByteBuf(Unpooled.wrappedBuffer(message.clone())));
        *///?}
    }
}
