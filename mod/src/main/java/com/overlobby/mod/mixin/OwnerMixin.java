package com.overlobby.mod.mixin;

//? if >=26.4 {
import com.overlobby.mod.Here;
import com.overlobby.mod.WorldSide;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
*///?}

/**
 * The game stops a world when its host leaves, and never asks whether the host is still there. Neither
 * is right for a host who plays from another computer.
 */
//? if >=26.4 {
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class OwnerMixin implements Here {
    @Shadow @Final protected MinecraftServer server;
    @Shadow @Final protected Connection connection;

    @Override
    public boolean overlobby$here() {
        return connection.isMemoryConnection();
    }

    @Inject(method = "isSingleplayerOwner", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$owner(CallbackInfoReturnable<Boolean> info) {
        if (WorldSide.goesOnWithout(server, connection)) info.setReturnValue(false);
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.server.network.ServerCommonPacketListenerImpl")
abstract class OwnerMixin {}
*///?}
