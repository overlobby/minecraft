package com.overlobby.mod.mixin;

import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21 {
import com.overlobby.mod.HostOnly;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import org.spongepowered.asm.mixin.Pseudo;
*///?}

/** An effect of the host's own mods is never sent to a friend: their game was not told of it. */
//? if >=1.21 {
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class EffectsMixin {
    @Shadow @Final protected Connection connection;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$effects(Packet<?> packet, CallbackInfo info) {
        if (HostOnly.hides(packet) && !connection.isMemoryConnection()) info.cancel();
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.server.network.ServerCommonPacketListenerImpl")
abstract class EffectsMixin {}
*///?}
