package com.overlobby.mod.mixin;

//? if >=1.20.2 {
import com.mojang.authlib.GameProfile;
import com.overlobby.core.Overlobby.Stage;
import com.overlobby.mod.Game;
import com.overlobby.mod.Gate;
import com.overlobby.mod.Left;
import com.overlobby.shared.Tries.Why;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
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

/** Between the login and the world the games compare their mods, and part when those don't fit. */
//? if >=1.20.2 {
@Mixin(ServerConfigurationPacketListenerImpl.class)
abstract class ConfigurationMixin extends ServerCommonPacketListenerImpl {
    @Shadow @Final private GameProfile gameProfile;

    private ConfigurationMixin(MinecraftServer server, Connection connection, CommonListenerCookie cookie) {
        super(server, connection, cookie);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$leftMods(DisconnectionDetails details, CallbackInfo info) {
        Gate.failed(server, connection, Game.name(gameProfile), Why.MODS);
        Left.left(server, connection, Stage.MODS, details.reason());
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.server.network.ServerConfigurationPacketListenerImpl")
abstract class ConfigurationMixin {}
*///?}
