package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import java.util.UUID;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
//? if >=1.21
import net.minecraft.client.gui.screens.FaviconTexture;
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
    //? if >=1.21 {
    static final String KEY = "textures/item/trial_key.png";
    //?} else {
    /*// The game has no key yet: this looks most like one.
    static final String KEY = "textures/block/tripwire_hook.png";
    *///?}

    /** For a mod whose picture we don't have. */
    static final String BLOCK = "textures/block/crafting_table_front.png";

    //? if >=1.21 {
    /** A picture of {@link com.overlobby.core.Worlds#PICTURE} that this game was given. */
    void picture(FaviconTexture picture, int x, int y, int size) {
        part(picture.textureLocation(), x, y, size, 0, 0, com.overlobby.core.Worlds.PICTURE, com.overlobby.core.Worlds.PICTURE);
    }
    //?}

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

    /** The side of {@link #logo}. */
    static final int LOGO = 12;

    /** Our logo in the game's own pixels: overlobby.png would blur at this size. */
    void logo(int x, int y) {
        logo(x, y, Ui.LIME);
    }

    /** The same in another colour: {@code tile} says how the world is doing. */
    void logo(int x, int y, int tile) {
        int mark = 0xFF07060D;
        box(x + 1, y, LOGO - 2, LOGO, tile);
        box(x, y + 1, 1, LOGO - 2, tile);
        box(x + LOGO - 1, y + 1, 1, LOGO - 2, tile);
        // A ring with round corners, and the dot at one of them.
        box(x + 2, y + 4, 5, 7, mark);
        box(x + 1, y + 5, 7, 5, mark);
        box(x + 3, y + 6, 3, 3, tile);
        box(x + 8, y + 1, 3, 3, mark);
    }

    /** The side of {@link #bug}. */
    static final int BUG = 11;
    private static final String[] BUG_ROWS = {
        "..#.....#..",
        "...#...#...",
        "...#####...",
        "#..#####..#",
        ".#.......#.",
        "..###.###..",
        "#####.#####",
        "..###.###..",
        ".####.####.",
        "#..##.##..#",
        "....#.#....",
    };

    private static final String[] CHAT_ROWS = {
        ".########..",
        "##########.",
        "##########.",
        "##.##.##.#.",
        "##########.",
        "##########.",
        ".########..",
        "..##.......",
        "..#........",
    };

    /** A bug, with the shadow that the game's text has. */
    void bug(int x, int y, int color) {
        pixels(BUG_ROWS, x, y, color);
    }

    /** A speech bubble, as large as {@link #bug}. */
    void chat(int x, int y, int color) {
        pixels(CHAT_ROWS, x, y + 1, color);
    }

    private void pixels(String[] rows, int x, int y, int color) {
        flat(rows, x + 1, y + 1, 0xFF000000 | (color & 0xFCFCFC) >> 2);
        flat(rows, x, y, color);
    }

    private void flat(String[] rows, int x, int y, int color) {
        for (int row = 0; row < rows.length; row++) {
            for (int i = 0; i < BUG; i++) {
                int from = i;
                while (i < BUG && rows[row].charAt(i) == '#') i++;
                if (i > from) box(x + from, y + row, i - from, 1, color);
            }
        }
    }

    /** Only the edge of a box. */
    void frame(int x, int y, int width, int height, int color) {
        box(x, y, width, 1, color);
        box(x, y + height - 1, width, 1, color);
        box(x, y + 1, 1, height - 2, color);
        box(x + width - 1, y + 1, 1, height - 2, color);
    }

    /** A dashed edge: something goes in here. */
    void dashes(int x, int y, int side, int color) {
        for (int i = 0; i < side; i += 7) {
            int n = Math.min(4, side - i);
            box(x + i, y, n, 1, color);
            box(x + i, y + side - 1, n, 1, color);
            box(x, y + i, 1, n, color);
            box(x + side - 1, y + i, 1, n, color);
        }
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
