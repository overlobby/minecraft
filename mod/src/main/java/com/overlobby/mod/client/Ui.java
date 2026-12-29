package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import com.overlobby.shared.Words;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.PlainTextButton;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.PageButton;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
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
//? if >=1.21 {
import net.minecraft.client.gui.screens.GenericMessageScreen;
//?} else {
/*import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
*///?}

/** The same request to every version of the game's screens. */
final class Ui {
    static final int LIME = 0xFFD4FF3D;
    static final int WHITE = 0xFFFFFFFF;
    static final int GREY = 0xFFBDBDC7;
    static final int AMBER = 0xFFFFB454;
    /** How wide a paragraph goes: narrower than the buttons, so that it reads as one. */
    static final int TEXT = 250;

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

    /** Text that is pressed as a button: a name in a list. */
    static Button plain(int x, int y, int width, String text, Font font, Runnable action) {
        return new PlainTextButton(x, y, width, font.lineHeight, Game.text(text), pressed -> action.run(), font);
    }

    /** Text that leads somewhere: underlined, in its own colour. */
    static Button link(int x, int y, String text, int color, Font font, Runnable action) {
        return new PlainTextButton(x, y, font.width(text), font.lineHeight,
                Game.text(text).withStyle(style -> style.withColor(color & 0xFFFFFF).withUnderlined(true)), pressed -> action.run(), font);
    }

    /** The arrow of the game's books. */
    static Button turn(int x, int y, boolean next, Runnable action) {
        return new PageButton(x, y, next, pressed -> action.run(), true);
    }

    /** Whether the mouse is on it, or the keyboard. */
    static boolean pointed(AbstractWidget widget) {
        //? if >=26.4 {
        return widget.isHighlighted();
        //?} else {
        /*return widget.isHoveredOrFocused();
        *///?}
    }

    static boolean isVisible(AbstractWidget widget) {
        //? if >=26.4 {
        return widget.isVisible();
        //?} else {
        /*return widget.visible;
        *///?}
    }

    static void visible(AbstractWidget widget, boolean on) {
        //? if >=26.4 {
        widget.setVisible(on);
        //?} else {
        /*widget.visible = on;
        *///?}
    }

    /** For a friend whose Minecraft account we don't know: always the same head. */
    static UUID unknown(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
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

    /** Whether the game's loading screen covers everything, as it starts: a screen may be there behind it. */
    static boolean loading() {
        //? if >=26.2 {
        return game().gui.overlay() != null;
        //?} else {
        /*return game().getOverlay() != null;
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

    /**
     * Leaves the world as the pause menu does, then shows {@code then}. A world of this computer is
     * saved and stopped before this returns.
     */
    static void leaveWorld(Screen then) {
        Minecraft game = game();
        boolean local = game.isLocalServer();
        //? if >=1.21.11 {
        boolean away = local && game.getConnection() == null;
        if (game.level != null) game.level.disconnect(Game.text(""));
        if (local) game.disconnectWithSavingScreen();
        else game.disconnectWithProgressScreen();
        // The game does this only for a player who was in the world: its own resource pack would stay.
        if (away) game.clearDownloadedResourcePacks();
        //?} elif >=1.21 {
        /*if (game.level != null) game.level.disconnect();
        if (local) game.disconnect(new GenericMessageScreen(Game.text(Words.get("saving"))));
        else game.disconnect();
        *///?} else {
        /*if (game.level != null) game.level.disconnect();
        if (local) game.clearLevel(new GenericDirtMessageScreen(Game.text(Words.get("saving"))));
        else game.clearLevel();
        *///?}
        show(then);
    }

    /** Joins a server as its entry in the server list would. */
    static void connect(Screen back, ServerData server) {
        //? if >=1.20.5 {
        ConnectScreen.startConnecting(back, game(), ServerAddress.parseString(server.ip), server, false, null);
        //?} elif >=1.20 {
        /*ConnectScreen.startConnecting(back, game(), ServerAddress.parseString(server.ip), server, false);
        *///?} else {
        /*ConnectScreen.startConnecting(back, game(), ServerAddress.parseString(server.ip), server);
        *///?}
    }

    static ServerData server(String name, String address) {
        //? if >=1.20.2 {
        return new ServerData(name, address, ServerData.Type.OTHER);
        //?} else {
        /*return new ServerData(name, address, false);
        *///?}
    }

    static Screen title() {
        return new TitleScreen();
    }

    /** The game's list of servers, where an address is joined from. */
    static Screen serverList() {
        return new JoinMultiplayerScreen(title());
    }

    /** The game's list of worlds, where shared worlds are too. */
    static Screen worldList() {
        return new SelectWorldScreen(title());
    }

    /** Cut to fit, so nothing runs into a button. */
    static String fit(Font font, String text, int width) {
        String more = Words.get("text.more");
        return font.width(text) <= width ? text : font.plainSubstrByWidth(text, width - font.width(more)) + more;
    }

    /** Text cut into lines that fit. */
    static List<String> wrap(Font font, String text, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String next = line.length() == 0 ? word : line + " " + word;
            if (font.width(next) <= width || line.length() == 0) {
                line.setLength(0);
                line.append(next);
            } else {
                lines.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) lines.add(line.toString());
        return lines;
    }
}
