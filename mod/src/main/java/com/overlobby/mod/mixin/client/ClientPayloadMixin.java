package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.Joined;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.20.5 {
import com.overlobby.mod.WorldPayload;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
//?} else {
/*import com.overlobby.mod.Channel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
*///?}

/**
 * Messages on {@code overlobby:world} from the server this game plays on, and how the connection ends.
 * The game's other payloads go on as before.
 */
//? if >=1.20.5 {
@Mixin(ClientCommonPacketListenerImpl.class)
//?} else {
/*@Mixin(ClientPacketListener.class)
*///?}
abstract class ClientPayloadMixin {
    //? if >=1.20.5 {
    @Inject(method = "handleCustomPayload(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    //?} else {
    /*@Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true, require = 0)
    *///?}
    private void overlobby$received(ClientboundCustomPayloadPacket packet, CallbackInfo info) {
        //? if >=1.20.5 {
        // On the network's thread: the game moves only the payloads it knows to its own.
        if (!(packet.payload() instanceof WorldPayload payload)) return;
        info.cancel();
        byte[] bytes = payload.bytes();
        Minecraft.getInstance().execute(() -> Joined.received(bytes));
        //?} else {
        /*// Called twice: on the network's thread, then again on the game's.
        if (!Channel.ID.equals(packet.getIdentifier()) || !Minecraft.getInstance().isSameThread()) return;
        info.cancel();
        var data = packet.getData();
        try {
            byte[] bytes = new byte[Math.min(data.readableBytes(), com.overlobby.shared.WorldChannel.MAX)];
            data.readBytes(bytes);
            if (data.readableBytes() == 0) Joined.received(bytes);
        } finally {
            data.release();
        }
        *///?}
    }

    //? if >=1.20.5 {
    /** The server sends this game elsewhere (a shared world that moved): run on both threads, so said twice. */
    @Inject(method = "handleTransfer", at = @At("HEAD"), require = 0)
    private void overlobby$transferred(ClientboundTransferPacket packet, CallbackInfo info) {
        Joined.transferred(packet.host(), packet.port());
    }
    //?}

    @Inject(method = "handleDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$kicked(CallbackInfo info) {
        Joined.kicked();
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$dropped(CallbackInfo info) {
        Joined.dropped();
    }
}
