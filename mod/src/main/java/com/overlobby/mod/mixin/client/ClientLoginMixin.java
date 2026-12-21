package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.Joined;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** This game joined a server: our channel and the core hear of it. */
@Mixin(ClientPacketListener.class)
abstract class ClientLoginMixin {
    @Inject(method = "handleLogin", at = @At("TAIL"), require = 0)
    private void overlobby$joined(CallbackInfo info) {
        Joined.joined();
    }
}
