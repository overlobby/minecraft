package com.overlobby.mod.mixin.client;

import com.overlobby.mod.WorldSide;
//? if >=26.2 {
import com.overlobby.mod.client.LanButtons;
//?}
import java.util.function.BooleanSupplier;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=26.3 {
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.players.NameAndId;
//?}

@Mixin(IntegratedServer.class)
abstract class IntegratedServerMixin {
    @Inject(method = "initServer", at = @At("RETURN"), require = 0)
    private void overlobby$loaded(CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValue()) WorldSide.loaded(overlobby$self());
    }

    /** On the server's thread, as the game does with what comes next. */
    @Inject(method = "halt", at = @At("HEAD"), require = 0)
    private void overlobby$closing(boolean wait, CallbackInfo info) {
        overlobby$self().executeBlocking(() -> WorldSide.closing(overlobby$self()));
    }

    //? if >=26.2 {
    @Inject(
            method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z",
            at = @At("RETURN"),
            require = 0)
    private void overlobby$published(CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValue()) WorldSide.published(overlobby$self());
    }

    @Inject(method = "unpublishServer", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$unpublishing(CallbackInfoReturnable<Boolean> info) {
        if (WorldSide.staysOpen(overlobby$self())) {
            LanButtons.refused();
            info.setReturnValue(false);
            return;
        }
        WorldSide.unpublishing(overlobby$self());
    }

    @Inject(method = "unpublishServer", at = @At("RETURN"), require = 0)
    private void overlobby$unpublished(CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValue()) WorldSide.unpublished(overlobby$self());
    }
    //?} else {
    /*@Inject(method = "publishServer", at = @At("RETURN"), require = 0)
    private void overlobby$published(CallbackInfoReturnable<Boolean> info) {
        if (info.getReturnValue()) WorldSide.published(overlobby$self());
    }
    *///?}

    @Inject(method = "tickServer", at = @At("TAIL"), require = 0)
    private void overlobby$tick(BooleanSupplier haveTime, CallbackInfo info) {
        WorldSide.tick(overlobby$self());
    }

    //? if >=26.3 {
    /** The game's own switch gives commands to every guest at once. We give them to one at a time. */
    @Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$commands(NameAndId who, CallbackInfoReturnable<LevelBasedPermissionSet> info) {
        Boolean given = WorldSide.commandsFor(overlobby$self(), who.id(), who.name());
        if (given != null) info.setReturnValue(given ? LevelBasedPermissionSet.GAMEMASTER : LevelBasedPermissionSet.ALL);
    }
    //?}

    private MinecraftServer overlobby$self() {
        return (MinecraftServer) (Object) this;
    }
}
