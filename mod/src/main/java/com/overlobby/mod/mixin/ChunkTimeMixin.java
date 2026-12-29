package com.overlobby.mod.mixin;

import com.overlobby.core.QuietLand;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The game counts the time players spend near a chunk, but writes it only with some other change. "Free up
 * space" goes by it: so the first minute is written, in steps, also where nothing else changed.
 */
@Mixin(ChunkAccess.class)
abstract class ChunkTimeMixin {
    @Shadow private long inhabitedTime;

    @Inject(method = "incrementInhabitedTime", at = @At("RETURN"), require = 0)
    private void overlobby$chunkTime(CallbackInfo info) {
        if (inhabitedTime > QuietLand.SPENT_TICKS || inhabitedTime % (QuietLand.SPENT_TICKS / 4) != 0) return;
        //? if >=1.21.11 {
        ((ChunkAccess) (Object) this).markUnsaved();
        //?} else {
        /*((ChunkAccess) (Object) this).setUnsaved(true);
        *///?}
    }
}
