package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.WorldList;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?}

/**
 * The game's own list of worlds: who plays in the shared ones is asked again as it opens, and someone not
 * signed in can sign in there, as the worlds friends let them host show only then. While it is empty, a
 * line says so.
 */
@Mixin(SelectWorldScreen.class)
abstract class SelectWorldScreenMixin extends Screen {
    @Shadow
    private WorldSelectionList list;

    private SelectWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("HEAD"), require = 0)
    private void overlobby$worldList(CallbackInfo info) {
        WorldList.opened();
    }

    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void overlobby$signIn(CallbackInfo info) {
        Button button = WorldList.signInButton(width);
        if (button != null) addRenderableWidget(button);
    }

    /** No world in the list, and none still loading. */
    private boolean overlobby$empty() {
        if (list == null) return false;
        for (Object entry : list.children()) {
            if (entry instanceof WorldSelectionList.WorldListEntry) return false;
            //? if >=1.19
            if (entry instanceof WorldSelectionList.LoadingHeader) return false;
        }
        return true;
    }

    // Before 1.21.11 this screen has drawing of its own, and the line follows it; from then on, the drawing it inherits is extended.
    //? if >=26.4 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        WorldList.drawEmpty(graphics, font, width, height, overlobby$empty());
    }
    //?} elif >=26.1 {
    /*@Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float part) {
        super.extractRenderState(graphics, mouseX, mouseY, part);
        WorldList.drawEmpty(graphics, font, width, height, overlobby$empty());
    }
    *///?} elif >=1.21.11 {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float part) {
        super.render(graphics, mouseX, mouseY, part);
        WorldList.drawEmpty(graphics, font, width, height, overlobby$empty());
    }
    *///?} elif >=1.20 {
    /*@Inject(method = "render", at = @At("TAIL"), require = 0)
    private void overlobby$emptyList(GuiGraphics graphics, int mouseX, int mouseY, float part, CallbackInfo info) {
        WorldList.drawEmpty(graphics, font, width, height, overlobby$empty());
    }
    *///?} else {
    /*@Inject(method = "render", at = @At("TAIL"), require = 0)
    private void overlobby$emptyList(PoseStack graphics, int mouseX, int mouseY, float part, CallbackInfo info) {
        WorldList.drawEmpty(graphics, font, width, height, overlobby$empty());
    }
    *///?}
}
