package com.overlobby.mod.mixin.client;

//? if >=26.4 {
import com.overlobby.mod.client.Away;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
*///?}

/** As {@link AwayMixin}, before the game also drops the world's own resource pack. */
//? if >=26.4 {
@Mixin(ClientConfigurationPacketListenerImpl.class)
abstract class AwayPackMixin extends ClientCommonPacketListenerImpl {
    private AwayPackMixin(Minecraft game, Connection connection, CommonListenerCookie cookie) {
        super(game, connection, cookie);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$stayWithPack(DisconnectionDetails why, CallbackInfo info) {
        if (Away.stays(connection)) info.cancel();
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl")
abstract class AwayPackMixin {}
*///?}
