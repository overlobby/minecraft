package com.overlobby.mod.mixin;

import com.overlobby.mod.ChunkFiles;
import com.overlobby.mod.WorldSaving;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
//? if >=1.21.11
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=1.21 {
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
//?}

/**
 * Every chunk, its entities and points of interest go to disk through here. A shared world that
 * closes for another host writes none of them again, even those the game unloads as it stops.
 */
@Mixin(IOWorker.class)
abstract class ChunkWritesMixin {
    /** Which folder each writes: {@link com.overlobby.mod.LandRemoval} asks them to empty chunks. */
    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    //? if >=1.21 {
    private void overlobby$chunkFiles(RegionStorageInfo info, Path folder, boolean sync, CallbackInfo done) {
    //?} else {
    /*private void overlobby$chunkFiles(Path folder, boolean sync, String name, CallbackInfo done) {
    *///?}
        ChunkFiles.made((IOWorker) (Object) this, folder);
    }

    //? if >=1.21.11 {
    @Inject(method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"), cancellable = true, require = 0)
    //?} else {
    /*@Inject(method = "store(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"), cancellable = true, require = 0)
    *///?}
    //? if >=1.21.11 {
    private void overlobby$nosaveChunks(ChunkPos at, Supplier<CompoundTag> chunk, CallbackInfoReturnable<CompletableFuture<Void>> info) {
    //?} else {
    /*private void overlobby$nosaveChunks(ChunkPos at, CompoundTag chunk, CallbackInfoReturnable<CompletableFuture<Void>> info) {
    *///?}
        if (WorldSaving.dropsWrites()) info.setReturnValue(CompletableFuture.completedFuture(null));
        else ChunkFiles.writes((IOWorker) (Object) this, at);
    }
}
