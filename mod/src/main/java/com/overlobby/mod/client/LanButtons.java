package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.lang.ref.WeakReference;
import net.minecraft.client.gui.components.Button;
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
        if (world == null) return;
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

    /** The switch counts for the screen it was pressed on, not for a later "/publish". */
    static void forget(WorldSide world) {
        Screen shown = Ui.shown();
        if (shown != null && shown != last.get()) {
            last = new WeakReference<>(null);
            world.want(false);
        }
    }
}
