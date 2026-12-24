package com.overlobby.mod.mixin;

import com.overlobby.mod.WorldSaving;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.4 {
import com.overlobby.mod.WorldSide;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?}

/**
 * A player's file, statistics and advancements are written together here, when they leave and at every
 * save. A shared world that stands still or closes writes none again: the next host has them.
 */
@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    //? if >=26.4 {
    @Shadow @Final private MinecraftServer server;
    @Shadow @Final private PlayerDataStorage playerIo;

    /**
     * The game gives a world's host the file of whoever hosted it before, as it was when the world was
     * opened. That is right once: a host who comes back has a file of their own by then.
     */
    @Inject(method = "loadPlayerData", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$ownFile(NameAndId who, CallbackInfoReturnable<Optional<CompoundTag>> info) {
        if (WorldSide.hostHasPlayed(server, who.id())) info.setReturnValue(playerIo.load(who));
    }

    @Inject(method = "canBypassPlayerLimit", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$place(NameAndId who, CallbackInfoReturnable<Boolean> info) {
        if (WorldSide.hasPlace(server, who.id())) info.setReturnValue(true);
    }

    @Inject(method = "placeNewPlayer", at = @At("TAIL"), require = 0)
    private void overlobby$came(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo info) {
        WorldSide.came(server, connection, player);
    }

    /** Said here as well as every tick: the game has no ticks while nobody is in the world. */
    @Inject(method = "remove", at = @At("TAIL"), require = 0)
    private void overlobby$went(ServerPlayer player, CallbackInfo info) {
        WorldSide.went(server);
    }
    //?}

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
