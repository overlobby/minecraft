package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import java.util.UUID;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
//? if >=26.4 {
import net.minecraft.client.gui.GuiPipeline;
//?} elif >=1.21.11 {
/*import net.minecraft.client.renderer.RenderPipelines;
*///?}
//? if >=1.21.11 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.GameRenderer;
*///?}

/** Text, boxes and the game's pictures, in every version. */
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

    /** The game's own pictures, as its resource packs have them. */
    static final String DOOR = "textures/item/oak_door.png";
    //? if >=1.21 {
    static final String KEY = "textures/item/trial_key.png";
    //?} else {
    /*// The game has no key yet: this looks most like one.
    static final String KEY = "textures/block/tripwire_hook.png";
    *///?}

    /** One of the game's pictures of 16 by 16. */
    void picture(String path, int x, int y, int size) {
        //? if >=1.21.11 {
        part(Identifier.withDefaultNamespace(path), x, y, size, 0, 0, 16, 16);
        //?} elif >=1.21 {
        /*part(ResourceLocation.withDefaultNamespace(path), x, y, size, 0, 0, 16, 16);
        *///?} else {
        /*part(new ResourceLocation(path), x, y, size, 0, 0, 16, 16);
        *///?}
    }

    /**
     * A player's head: their own once this game has it, as in the list of players, else the one the game
     * gives an account without a skin. Nothing is fetched for it.
     */
    void head(UUID id, int x, int y, int size) {
        ClientPacketListener connection = Ui.game().getConnection();
        PlayerInfo player = connection == null ? null : connection.getPlayerInfo(id);
        //? if >=1.21.11 {
        var skin = (player == null ? DefaultPlayerSkin.get(id) : player.getSkin()).body().texturePath();
        //?} elif >=1.20.2 {
        /*var skin = (player == null ? DefaultPlayerSkin.get(id) : player.getSkin()).texture();
        *///?} else {
        /*var skin = player == null ? DefaultPlayerSkin.getDefaultSkin(id) : player.getSkinLocation();
        *///?}
        part(skin, x, y, size, 8, 8, 8, 64);
        // The hat over it.
        part(skin, x, y, size, 40, 8, 8, 64);
    }

    /** A square of a picture that is {@code whole} wide and high. */
    //? if >=26.4 {
    private void part(Identifier picture, int x, int y, int size, int u, int v, int of, int whole) {
        to.blit(GuiPipeline.TEXTURED, picture, x, y, u, v, size, size, of, of, whole, whole);
    }
    //?} elif >=1.21.11 {
    /*private void part(Identifier picture, int x, int y, int size, int u, int v, int of, int whole) {
        to.blit(RenderPipelines.GUI_TEXTURED, picture, x, y, u, v, size, size, of, of, whole, whole);
    }
    *///?} elif >=1.20 {
    /*private void part(ResourceLocation picture, int x, int y, int size, int u, int v, int of, int whole) {
        to.blit(picture, x, y, size, size, u, v, of, of, whole, whole);
    }
    *///?} else {
    /*private void part(ResourceLocation picture, int x, int y, int size, int u, int v, int of, int whole) {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.setShaderTexture(0, picture);
        GuiComponent.blit(to, x, y, size, size, u, v, of, of, whole, whole);
    }
    *///?}

    /** Only the edge of a box. */
    void frame(int x, int y, int width, int height, int color) {
        box(x, y, width, 1, color);
        box(x, y + height - 1, width, 1, color);
        box(x, y + 1, 1, height - 2, color);
        box(x + width - 1, y + 1, 1, height - 2, color);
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
