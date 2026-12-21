package com.overlobby.mod.mixin;

import com.overlobby.mod.WorldSaving;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.1 {
import net.minecraft.world.level.storage.SavedDataStorage;
//?} else {
/*import net.minecraft.world.level.storage.DimensionDataStorage;
*///?}

/**
 * The files in data/ (maps, raids, the scoreboard and others) go to disk through here, also as the
 * world closes. A shared world that stands still or closes writes none of them again.
 */
//? if >=26.1 {
@Mixin(SavedDataStorage.class)
//?} else {
/*@Mixin(DimensionDataStorage.class)
*///?}
abstract class DataWritesMixin {
    //? if >=1.21.11 {
    @Inject(method = "tryWrite", at = @At("HEAD"), cancellable = true, require = 0)
    //?} else {
    /*@Inject(method = "save()V", at = @At("HEAD"), cancellable = true, require = 0)
    *///?}
    private void overlobby$nosaveData(CallbackInfo info) {
        if (WorldSaving.dropsWrites()) info.cancel();
    }
}
