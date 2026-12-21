package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.WorldList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * With no worlds yet, the game goes from its list straight to a new world. Someone not signed in stays on
 * the empty list instead: its "Sign in" is how the worlds friends let them host get there, and they come
 * a moment after.
 */
@Mixin(WorldSelectionList.class)
abstract class WorldSelectionListMixin {
    //? if >=1.21.11 {
    @Shadow
    protected abstract void clearEntries();

    @Redirect(method = "handleNewLevels", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;openFresh(Lnet/minecraft/client/Minecraft;Ljava/lang/Runnable;)V"))
    private void overlobby$staySignedOut(Minecraft minecraft, Runnable back) {
        if (WorldList.staysWhenEmpty()) clearEntries();
        else CreateWorldScreen.openFresh(minecraft, back);
    }
    //?} elif >=1.19 {
    /*@Redirect(method = "loadLevels", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;openFresh(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;)V"))
    private void overlobby$staySignedOut(Minecraft minecraft, Screen back) {
        if (!WorldList.staysWhenEmpty()) CreateWorldScreen.openFresh(minecraft, back);
    }
    *///?} else {
    /*@Redirect(method = "refreshList", require = 0, at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/client/Minecraft;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"))
    private void overlobby$staySignedOut(Minecraft minecraft, Screen next) {
        if (!(next instanceof CreateWorldScreen) || !WorldList.staysWhenEmpty()) minecraft.setScreen(next);
    }
    *///?}
}
