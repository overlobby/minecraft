package com.overlobby.mod.mixin;

import com.overlobby.mod.WorldSaving;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A player's file, statistics and advancements are written together here, when they leave and at every
 * save. A shared world that stands still or closes writes none again: the next host has them.
 */
@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    @Inject(method = "save", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$nosavePlayers(ServerPlayer player, CallbackInfo info) {
        if (WorldSaving.dropsWrites()) info.cancel();
    }

    /** Every player, at a save of the whole world: none while the core reads the files (WorldSaving#skipsSaves). */
    @Inject(method = "saveAll", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$nosaveAll(CallbackInfo info) {
        if (WorldSaving.skipsSaves()) info.cancel();
    }
}
