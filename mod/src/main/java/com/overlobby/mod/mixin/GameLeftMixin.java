package com.overlobby.mod.mixin;

import com.overlobby.mod.Left;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
//? if >=1.21 {
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
//?} else {
/*import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Somebody leaves the world. Right after they came, that is as a rule not what they wanted. */
@Mixin(ServerGamePacketListenerImpl.class)
//? if >=1.21 {
abstract class GameLeftMixin extends ServerCommonPacketListenerImpl {
    @Shadow public ServerPlayer player;

    private GameLeftMixin(MinecraftServer server, Connection connection, CommonListenerCookie cookie) {
        super(server, connection, cookie);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$leftWorld(DisconnectionDetails details, CallbackInfo info) {
        Left.leftWorld(server, connection, player.tickCount, details.reason());
    }
}
//?} else {
/*abstract class GameLeftMixin {
    @Shadow public ServerPlayer player;
    @Shadow @Final private MinecraftServer server;
    @Shadow @Final public Connection connection;

    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$leftWorld(Component why, CallbackInfo info) {
        Left.leftWorld(server, connection, player.tickCount, why);
    }
}
*///?}
