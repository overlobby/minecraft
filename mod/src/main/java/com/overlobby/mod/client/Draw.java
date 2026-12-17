package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import net.minecraft.client.gui.Font;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.GuiComponent;
*///?}

/** Text and boxes, in every version. */
//? if >=26.1 {
record Draw(GuiGraphicsExtractor to, Font font) {
//?} elif >=1.20 {
/*record Draw(GuiGraphics to, Font font) {
*///?} else {
/*record Draw(PoseStack to, Font font) {
*///?}
    void text(String text, int x, int y, int color) {
        //? if >=26.1 {
        to.text(font, Game.text(text), x, y, color);
        //?} elif >=1.20 {
        /*to.drawString(font, Game.text(text), x, y, color);
        *///?} else {
        /*GuiComponent.drawString(to, font, Game.text(text), x, y, color);
        *///?}
    }

    void centered(String text, int x, int y, int color) {
        text(text, x - font.width(text) / 2, y, color);
    }

    void box(int x, int y, int width, int height, int color) {
        //? if >=1.20 {
        to.fill(x, y, x + width, y + height, color);
        //?} else {
        /*GuiComponent.fill(to, x, y, x + width, y + height, color);
        *///?}
    }
}
