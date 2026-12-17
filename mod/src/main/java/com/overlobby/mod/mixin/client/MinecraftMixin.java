package com.overlobby.mod.mixin.client;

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
}
