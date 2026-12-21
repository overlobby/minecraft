package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import java.util.Locale;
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

    /** A player's square: their first letter on a colour of their own, as near to a head as we get. */
    void face(String name, int x, int y) {
        int hue = name.toLowerCase(Locale.ROOT).hashCode();
        int[] colors = {0xFF7A2E55, 0xFF3F7A2E, 0xFF7A4E22, 0xFF2E557A, 0xFF5A2E7A, 0xFF2E7A6E};
        box(x, y, 9, 9, colors[Math.floorMod(hue, colors.length)]);
        String letter = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
        text(letter, x + 5 - font.width(letter) / 2, y + 1, 0xFFE8E8E8);
    }

    /** A word on a dark box, such as "owner" beside a name. */
    void tag(String text, int x, int y) {
        box(x, y - 2, font.width(text) + 6, 12, 0xB0404050);
        text(text, x + 3, y, Ui.GREY);
    }

    /** The game's own loading bar: a white frame, filled as far as {@code done} of {@code total}. */
    void bar(int x, int y, int width, long done, long total) {
        box(x, y, width, 5, 0xFFFFFFFF);
        box(x + 1, y + 1, width - 2, 3, 0xFF000000);
        int filled = total <= 0 ? 0 : (int) Math.min(width - 2, (width - 2) * Math.max(0, done) / total);
        box(x + 1, y + 1, filled, 3, 0xFFFFFFFF);
    }

    void box(int x, int y, int width, int height, int color) {
        //? if >=1.20 {
        to.fill(x, y, x + width, y + height, color);
        //?} else {
        /*GuiComponent.fill(to, x, y, x + width, y + height, color);
        *///?}
    }
}
