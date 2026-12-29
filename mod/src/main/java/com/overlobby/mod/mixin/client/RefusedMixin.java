package com.overlobby.mod.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21 {
import com.overlobby.mod.client.Refused;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import org.spongepowered.asm.mixin.Pseudo;
*///?}

/** Why the connection ended, before this game was in the world. */
//? if >=1.21 {
@Mixin(ClientCommonPacketListenerImpl.class)
abstract class RefusedMixin {
    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$refused(DisconnectionDetails why, CallbackInfo info) {
        Refused.ended(why.reason());
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl")
abstract class RefusedMixin {}
*///?}
