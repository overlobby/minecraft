package com.overlobby.mod.mixin;

import com.overlobby.mod.WorldPlayers;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.20.5 {
import com.overlobby.mod.WorldPayload;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
//?} else {
/*import com.overlobby.mod.Channel;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
*///?}

/**
 * A player's mod says on {@code overlobby:world}, with an empty message, that it reads the channel
 * (PROTOCOL 15). Taken on the network's thread, before the game moves the packet to its own; nothing
 * else of the game needs it, and anything else on the channel is dropped.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerPayloadMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$listening(ServerboundCustomPayloadPacket packet, CallbackInfo info) {
        //? if >=1.20.5 {
        if (!(packet.payload() instanceof WorldPayload payload)) return;
        boolean empty = payload.bytes().length == 0;
        //?} else {
        /*// The packet frees its own bytes once this returns.
        if (!Channel.ID.equals(packet.getIdentifier())) return;
        boolean empty = packet.getData().readableBytes() == 0;
        *///?}
        info.cancel();
        ServerPlayer who = player;
        //? if >=1.21.6 {
        MinecraftServer server = who == null ? null : who.level().getServer();
        //?} else {
        /*MinecraftServer server = who == null ? null : who.server;
        *///?}
        if (server != null) WorldPlayers.listening(server, who.getUUID(), this, empty);
    }
}
