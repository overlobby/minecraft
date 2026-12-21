package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.WorldList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A shared world in the game's list says who plays in it now, in place of its game mode and version. */
@Mixin(LevelSummary.class)
abstract class LevelSummaryMixin {
    @Shadow
    public abstract String getLevelId();

    @Inject(method = "getInfo", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$worldInfo(CallbackInfoReturnable<Component> info) {
        Component ours = WorldList.info(getLevelId());
        if (ours != null) info.setReturnValue(ours);
    }

    //? if >=1.20.3 {
    @Inject(method = "primaryActionMessage", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$worldButton(CallbackInfoReturnable<Component> info) {
        Component ours = WorldList.mainButton(getLevelId());
        if (ours != null) info.setReturnValue(ours);
    }
    //?}
}
