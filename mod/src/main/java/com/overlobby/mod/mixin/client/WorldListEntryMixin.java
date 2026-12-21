package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.WorldList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Opening a shared world from the game's list: joined where someone plays it, else hosted here, so that
 * its copy is never played past the world everyone else has.
 */
@Mixin(WorldSelectionList.WorldListEntry.class)
abstract class WorldListEntryMixin {
    @Shadow
    @Final
    private LevelSummary summary;

    @Inject(method = "joinWorld", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$openShared(CallbackInfo info) {
        //? if >=26.2 {
        var list = Minecraft.getInstance().gui.screen();
        //?} else {
        /*var list = Minecraft.getInstance().screen;
        *///?}
        if (WorldList.open(summary.getLevelId(), list)) info.cancel();
    }
}
