package com.overlobby.mod.mixin;

import com.overlobby.mod.DedicatedSide;
import com.overlobby.mod.WorldSide;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if <26.3 {
/*import com.overlobby.mod.Game;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}
//? if >=1.21.11 && <26.3
/*import net.minecraft.server.permissions.LevelBasedPermissionSet;*/
//? if >=1.21.9 && <26.3 {
/*import net.minecraft.server.players.NameAndId;
*///?} elif <1.21.9 {
/*import com.mojang.authlib.GameProfile;
*///?}

@Mixin(MinecraftServer.class)
abstract class ServerMixin {
    /** Also runs when the game crashes. */
    @Inject(method = "stopServer", at = @At("HEAD"), require = 0)
    private void overlobby$stop(CallbackInfo info) {
        WorldSide.left((MinecraftServer) (Object) this);
        DedicatedSide.stopped((MinecraftServer) (Object) this);
    }

    // Opening a world with "Allow Commands" gives them to everyone who joins.
    //? if >=1.21.11 && <26.3 {
    /*@Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$commands(NameAndId who, CallbackInfoReturnable<LevelBasedPermissionSet> info) {
        Boolean given = WorldSide.commandsFor((MinecraftServer) (Object) this, who.id(), who.name());
        if (given != null) info.setReturnValue(given ? LevelBasedPermissionSet.GAMEMASTER : LevelBasedPermissionSet.ALL);
    }
    *///?} elif <1.21.11 {
    /*@Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$commands(GameProfile who, CallbackInfoReturnable<Integer> info) {
        Boolean given = WorldSide.commandsFor((MinecraftServer) (Object) this, Game.id(who), Game.name(who));
        if (given != null) info.setReturnValue(given ? 2 : 0);
    }
    *///?}
}
