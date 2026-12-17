package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import java.net.URI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
//? if >=26.3 {
import com.mojang.blaze3d.Blaze3D;
//?} elif >=1.21.11 {
/*import net.minecraft.util.Util;
*///?} else {
/*import net.minecraft.Util;
*///?}
//? if >=1.19.4
import net.minecraft.client.gui.components.Tooltip;

/** The same request to every version of the game's screens. */
final class Ui {
    static final int LIME = 0xFFD4FF3D;
    static final int WHITE = 0xFFFFFFFF;
    static final int GREY = 0xFFBDBDC7;
    static final int AMBER = 0xFFFFB454;

    private Ui() {}

    static Minecraft game() {
        return Minecraft.getInstance();
    }

    /** @param hint shown when the mouse is on it, or empty */
    static Button button(int x, int y, int width, String text, String hint, Runnable action) {
        //? if >=1.19.4 {
        Button button = Button.builder(Game.text(text), pressed -> action.run()).bounds(x, y, width, 20).build();
        if (!hint.isEmpty()) button.setTooltip(Tooltip.create(Game.text(hint)));
        return button;
        //?} else {
        /*return new Button(x, y, width, 20, Game.text(text), pressed -> action.run());
        *///?}
    }

    static int y(AbstractWidget widget) {
        //? if >=1.19.4 {
        return widget.getY();
        //?} else {
        /*return widget.y;
        *///?}
    }

    static int x(AbstractWidget widget) {
        //? if >=1.19.4 {
        return widget.getX();
        //?} else {
        /*return widget.x;
        *///?}
    }

    static void moveTo(AbstractWidget widget, int y) {
        //? if >=1.19.4 {
        widget.setY(y);
        //?} else {
        /*widget.y = y;
        *///?}
    }

    static void show(Screen screen) {
        //? if >=26.2 {
        game().gui.setScreen(screen);
        //?} else {
        /*game().setScreen(screen);
        *///?}
    }

    static Screen shown() {
        //? if >=26.2 {
        return game().gui.screen();
        //?} else {
        /*return game().screen;
        *///?}
    }

    /** A line that only the host sees. */
    static void chat(Component line) {
        //? if >=26.2 {
        game().gui.hud.getChat().addClientSystemMessage(line);
        //?} elif >=26.1 {
        /*game().gui.getChat().addClientSystemMessage(line);
        *///?} else {
        /*game().gui.getChat().addMessage(line);
        *///?}
    }

    static void toast(Toast toast) {
        //? if >=26.2 {
        game().gui.toastManager().addToast(toast);
        //?} elif >=1.21.2 {
        /*game().getToastManager().addToast(toast);
        *///?} else {
        /*game().getToasts().addToast(toast);
        *///?}
    }

    static void copy(String text) {
        game().keyboardHandler.setClipboard(text);
    }

    static void browse(URI page) {
        //? if >=26.3 {
        Blaze3D.openUri(page);
        //?} else {
        /*Util.getPlatform().openUri(page);
        *///?}
    }
}
