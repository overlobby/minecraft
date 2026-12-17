package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.lang.ref.WeakReference;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
//? if >=26.3 {
import net.minecraft.client.gui.screens.WorldOptionsScreen;
//?} elif >=26.2 {
/*import net.minecraft.client.gui.screens.MultiplayerOptionsScreen;
*///?} else {
/*import net.minecraft.client.gui.screens.ShareToLanScreen;
*///?}

/** The two switches on the game's Open to LAN screen. */
public final class LanButtons {
    /** Widths that fit the words, side by side. */
    public static final int FRIENDS = 150;
    public static final int ASK = 150;

    private static WeakReference<Screen> last = new WeakReference<>(null);
    private static boolean preset;

    private LanButtons() {}

    /** From the Friends page, with Friends online already on. */
    static void openLanScreen(WorldSide world) {
        preset = true;
        Screen back = Ui.shown();
        //? if >=26.3 {
        Ui.show(new WorldOptionsScreen(back, Ui.game().level));
        //?} elif >=26.2 {
        /*Ui.show(new MultiplayerOptionsScreen(back));
        *///?} else {
        /*Ui.show(new ShareToLanScreen(back));
        *///?}
    }

    /** A new visit to the screen starts from how it is; a resized window keeps what was chosen. */
    public static void opened(WorldSide world, Screen screen) {
        if (last.get() == screen) return;
        last = new WeakReference<>(screen);
        world.want(preset || world.sharing().isShared());
        preset = false;
    }

    public static Button friends(WorldSide world, int x, int y, int width, Runnable changed) {
        Button[] button = new Button[1];
        button[0] = Ui.button(x, y, width, friendsText(world), Words.get("lan.friends.hint"), () -> {
            world.want(!world.wanted());
            button[0].setMessage(Game.text(friendsText(world)));
            changed.run();
        });
        return button[0];
    }

    public static Button ask(WorldSide world, int x, int y, int width) {
        Button[] button = new Button[1];
        button[0] = Ui.button(x, y, width, askText(world), "", () -> {
            world.sharing().ask(!world.sharing().door().asks());
            button[0].setMessage(Game.text(askText(world)));
        });
        return button[0];
    }

    public static String friendsText(WorldSide world) {
        return Words.get("lan.friends", Words.get(world.wanted() ? "on" : "off"));
    }

    private static String askText(WorldSide world) {
        return Words.get("lan.ask", Words.get(world.sharing().door().asks() ? "on" : "off"));
    }

    /** The world was open already, so only our switch has changed. */
    public static void apply() {
        WorldSide world = WorldSide.current();
        if (world == null || !world.isPublished()) return;
        if (world.wanted()) world.share();
        else world.unshare();
    }

    /** The switch counts for the screen it was pressed on, not for a later "/publish". */
    static void forget(WorldSide world) {
        Screen shown = Ui.shown();
        if (shown != null && shown != last.get()) {
            last = new WeakReference<>(null);
            world.want(false);
        }
    }
}
