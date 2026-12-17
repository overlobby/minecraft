package com.overlobby.mod.mixin;

import com.overlobby.mod.DedicatedSide;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.BanIpCommands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The game comes here with the address, also when a player's name was typed. */
@Mixin(BanIpCommands.class)
abstract class BanIpMixin {
    @Inject(method = "banIp", at = @At("HEAD"), cancellable = true, require = 0)
    private static void overlobby$banIp(
            CommandSourceStack source, String address, Component reason, CallbackInfoReturnable<Integer> info) {
        if (DedicatedSide.bansEveryone(source, address)) info.setReturnValue(0);
    }
}
