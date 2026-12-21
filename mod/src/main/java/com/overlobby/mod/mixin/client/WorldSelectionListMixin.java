package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.WorldList;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
//? if >=1.21.11 {
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?} elif >=1.19 {
/*import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?} else {
/*import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/**
 * With no worlds yet, the game goes from its list straight to a new world. Someone not signed in stays on
 * the empty list instead: its "Sign in" is how the worlds friends let them host get there, and they come
 * a moment after.
 *
 * <p>Not a {@code @Redirect}: built against a newer Mixin, one stops some loaders with a critical error when
 * the list opens, whatever {@code require} says.
 */
@Mixin(WorldSelectionList.class)
abstract class WorldSelectionListMixin {
    //? if >=1.21.11 {
    @Shadow
    protected abstract void clearEntries();

    @Inject(method = "handleNewLevels", cancellable = true, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;openFresh(Lnet/minecraft/client/Minecraft;Ljava/lang/Runnable;)V"))
    private void overlobby$staySignedOut(CallbackInfo ci) {
        if (!WorldList.staysWhenEmpty()) return;
        clearEntries();
        ci.cancel();
    }
    //?} elif >=1.19 {
    /*@Inject(method = "loadLevels", cancellable = true, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;openFresh(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;)V"))
    private void overlobby$staySignedOut(CallbackInfoReturnable<CompletableFuture<List<LevelSummary>>> cir) {
        if (WorldList.staysWhenEmpty()) cir.setReturnValue(CompletableFuture.completedFuture(List.of()));
    }
    *///?} else {
    /*@Inject(method = "refreshList", cancellable = true, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;createFresh(Lnet/minecraft/client/gui/screens/Screen;)Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;"))
    private void overlobby$staySignedOut(CallbackInfo ci) {
        if (WorldList.staysWhenEmpty()) ci.cancel();
    }
    *///?}
}
