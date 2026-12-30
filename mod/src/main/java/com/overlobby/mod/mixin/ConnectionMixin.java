package com.overlobby.mod.mixin;

import com.overlobby.mod.DedicatedSide;
import com.overlobby.mod.Seen;
import java.net.SocketAddress;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A server sees where a player really comes from, so bans by address and its log are right. */
@Mixin(Connection.class)
abstract class ConnectionMixin implements Seen {
    @Shadow private SocketAddress address;

    @Unique private SocketAddress overlobby$seen;

    @Override
    public SocketAddress overlobby$seen() {
        return overlobby$seen;
    }

    @Inject(method = "channelActive", at = @At("TAIL"), require = 0)
    private void overlobby$address(CallbackInfo info) {
        overlobby$seen = address;
        address = DedicatedSide.player(address);
    }
}
