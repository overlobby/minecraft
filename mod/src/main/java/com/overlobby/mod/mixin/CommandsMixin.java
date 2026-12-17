package com.overlobby.mod.mixin;

import com.mojang.brigadier.CommandDispatcher;
import com.overlobby.mod.DedicatedSide;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if <26.4 {
/*import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
*///?}
//? if >=1.19
import net.minecraft.commands.CommandBuildContext;

@Mixin(Commands.class)
abstract class CommandsMixin {
    //? if >=26.4 {
    @Inject(method = "registerVanillaCommands", at = @At("TAIL"), require = 0)
    private static void overlobby$command(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Commands.CommandSelection side,
            CommandBuildContext context,
            CallbackInfo info) {
        if (side == Commands.CommandSelection.DEDICATED) DedicatedSide.addCommand(dispatcher);
    }
    //?} elif >=1.19 {
    /*@Shadow @Final private CommandDispatcher<CommandSourceStack> dispatcher;

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void overlobby$command(Commands.CommandSelection side, CommandBuildContext context, CallbackInfo info) {
        if (side == Commands.CommandSelection.DEDICATED) DedicatedSide.addCommand(dispatcher);
    }
    *///?} else {
    /*@Shadow @Final private CommandDispatcher<CommandSourceStack> dispatcher;

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void overlobby$command(Commands.CommandSelection side, CallbackInfo info) {
        if (side == Commands.CommandSelection.DEDICATED) DedicatedSide.addCommand(dispatcher);
    }
    *///?}
}
