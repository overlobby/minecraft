package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.Joined;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The player leaves the server on purpose: the connection ends, but nothing was lost. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
    @Inject(method = "disconnect", at = @At("HEAD"), require = 0)
    private void overlobby$quitting(CallbackInfo info) {
        Joined.quitting();
    }
}
