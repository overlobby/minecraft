package com.overlobby.mod.mixin.client;

//? if >=26.4 {
import com.overlobby.mod.client.Away;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
*///?}

/**
 * Going back into the world on this computer can fail, when the other one was faster. The game would
 * stop the world then.
 */
//? if >=26.4 {
@Mixin(ClientCommonPacketListenerImpl.class)
abstract class AwayMixin {
    @Shadow @Final protected Connection connection;

    @Inject(method = "onDisconnect", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$stayAway(DisconnectionDetails why, CallbackInfo info) {
        if (Away.stays(connection)) info.cancel();
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl")
abstract class AwayMixin {}
*///?}
