package com.overlobby.mod.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21 {
import com.overlobby.mod.HostMods;
import com.overlobby.mod.client.Refused;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import org.spongepowered.asm.mixin.Pseudo;
*///?}

/** A host told its mods, as this game logs in. The game goes on, and answers that it doesn't know the question. */
//? if >=1.21 {
@Mixin(ClientHandshakePacketListenerImpl.class)
abstract class ClientQuestionMixin {
    @Inject(method = "handleCustomQuery", at = @At("HEAD"), require = 0)
    private void overlobby$hostMods(ClientboundCustomQueryPacket packet, CallbackInfo info) {
        if (packet.payload() instanceof HostMods.Question question) Refused.told(question.bytes());
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl")
abstract class ClientQuestionMixin {}
*///?}
