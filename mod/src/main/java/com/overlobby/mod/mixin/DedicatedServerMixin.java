package com.overlobby.mod.mixin;

import com.overlobby.mod.DedicatedSide;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(DedicatedServer.class)
abstract class DedicatedServerMixin {
    @Inject(method = "initServer", at = @At("RETURN"), require = 0)
    private void overlobby$started(CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValue()) DedicatedSide.started((MinecraftServer) (Object) this);
    }
}
