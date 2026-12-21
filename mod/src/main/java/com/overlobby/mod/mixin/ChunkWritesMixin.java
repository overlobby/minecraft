package com.overlobby.mod.mixin;

import com.overlobby.mod.WorldSaving;
import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every chunk, its entities and points of interest go to disk through here. A shared world that
 * closes for another host writes none of them again, even those the game unloads as it stops.
 */
@Mixin(IOWorker.class)
abstract class ChunkWritesMixin {
    //? if >=1.21.11 {
    @Inject(method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"), cancellable = true, require = 0)
    //?} else {
    /*@Inject(method = "store(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"), cancellable = true, require = 0)
    *///?}
    private void overlobby$nosaveChunks(CallbackInfoReturnable<CompletableFuture<Void>> info) {
        if (WorldSaving.dropsWrites()) info.setReturnValue(CompletableFuture.completedFuture(null));
    }
}
