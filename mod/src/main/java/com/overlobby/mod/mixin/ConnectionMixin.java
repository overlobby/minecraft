package com.overlobby.mod.mixin;

import com.overlobby.mod.DedicatedSide;
import java.net.SocketAddress;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A server sees where a player really comes from, so bans by address and its log are right. */
@Mixin(Connection.class)
abstract class ConnectionMixin {
    @Shadow private SocketAddress address;

    @Inject(method = "channelActive", at = @At("TAIL"), require = 0)
    private void overlobby$address(CallbackInfo info) {
        address = DedicatedSide.player(address);
    }
}
