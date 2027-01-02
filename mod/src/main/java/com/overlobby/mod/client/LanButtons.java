package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.lang.ref.WeakReference;
//? if >=26.2 {
import net.minecraft.client.gui.components.AbstractWidget;
//?}
import net.minecraft.client.gui.components.Button;
//? if >=26.3 {
import net.minecraft.client.gui.components.PopupScreen;
//?}
//? if >=26.2 {
import net.minecraft.client.gui.components.Tooltip;
//?}
import net.minecraft.client.gui.screens.Screen;

/** The two switches on the game's Open to LAN screen. */
public final class LanButtons {
    /** Widths that fit the words, side by side. */
    public static final int FRIENDS = 150;
    public static final int ASK = 150;

    private static WeakReference<Screen> last = new WeakReference<>(null);

    private LanButtons() {}

    /** A new visit to the screen starts from how it is; a resized window keeps what was chosen. */
    public static void opened(WorldSide world, Screen screen) {
        if (last.get() == screen) return;
        last = new WeakReference<>(screen);
        world.want(world.sharing().isShared());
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
        // With co-hosts there was nothing of ours to choose on this screen.
        if (world == null || world.sharing().hostsWorld()) return;
        // Also when the screen has closed the world to the network by now.
        if (!world.wanted()) OnlineAgain.stop(world);
        if (!world.isPublished()) return;
        if (world.wanted()) {
            world.share();
        } else {
            // Off for friends, and still open to the local network: as the host left it on this screen. Said
            // first, or the players from there would be sent out.
            world.openedByUs(false);
            world.unshare();
        }
    }

    /** The game was asked to close a world with co-hosts to the network. Any thread. */
    public static void refused() {
        Ui.game().execute(() -> Ui.chat(Game.text(Words.get("lan.cohosts"))));
    }

    //? if >=26.2 {
    /** What the screen shows and can't change while the world has co-hosts. */
    public static void lock(AbstractWidget widget) {
        if (widget == null) return;
        widget.active = false;
        widget.setTooltip(Tooltip.create(Game.text(Words.get("lan.cohosts"))));
    }
    //?}

    /** The switch counts for the screen it was pressed on, not for a later "/publish". */
    static void forget(WorldSide world) {
        Screen shown = Ui.shown();
        //? if >=26.3 {
        // A question of that screen, over it.
        if (shown instanceof PopupScreen) return;
        //?}
        if (shown != null && shown != last.get()) {
            last = new WeakReference<>(null);
            world.want(false);
        }
    }
}
