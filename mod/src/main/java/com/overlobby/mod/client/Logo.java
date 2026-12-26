package com.overlobby.mod.client;

import net.minecraft.client.gui.components.Button;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Renderable;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Renderable;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.components.Widget;
*///?}
//? if >=26.4 {
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.narration.NarrationTrigger;
//?}

/** Our logo before the words of a button on one of the game's own screens; our pages draw it themselves. */
//? if >=26.4 {
public final class Logo implements Renderable, GuiEventListener, NarratableEntry {
//?} elif >=1.20 {
/*public final class Logo implements Renderable {
*///?} else {
/*public final class Logo implements Widget {
*///?}
    private final Button button;

    public Logo(Button button) {
        this.button = button;
    }

    /** The words stay in the middle, in line with those of the other buttons. */
    static void on(Button button, Draw draw) {
        int middle = Ui.x(button) + button.getWidth() / 2;
        draw.logo(middle - draw.font().width(button.getMessage()) / 2 - Draw.LOGO - 5, Ui.y(button) + 4);
    }

    //? if >=26.4 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
    //?} elif >=26.1 {
    /*@Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float part) {
    *///?} elif >=1.20 {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float part) {
    *///?} else {
    /*@Override
    public void render(PoseStack graphics, int mouseX, int mouseY, float part) {
    *///?}
        on(button, new Draw(graphics, Ui.game().font));
    }

    // From 26.4 a screen takes nothing that is only drawn: this can't be pressed, reached or read out.
    //? if >=26.4 {
    @Override
    public void setFocused(boolean focused) {}

    @Override
    public boolean isFocused() {
        return false;
    }

    @Override
    public NarrationPriority narrationPriority(NarrationTrigger trigger) {
        return NarrationPriority.NONE;
    }

    @Override
    public void updateNarration(NarrationElementOutput output) {}
    //?}
}
