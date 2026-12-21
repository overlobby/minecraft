package com.overlobby.mod.mixin.client;

import com.overlobby.mod.Local;
import com.overlobby.mod.client.Screens;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "tick", at = @At("TAIL"), require = 0)
    private void overlobby$clientTick(CallbackInfo info) {
        Screens.tick();
    }

    /** The game closes, after it left the world. */
    @Inject(method = "close", at = @At("HEAD"), require = 0)
    private void overlobby$exit(CallbackInfo info) {
        Local.exit();
    }
}
