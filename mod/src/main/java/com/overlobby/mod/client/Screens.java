package com.overlobby.mod.client;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.mod.Game;
import com.overlobby.mod.Mod;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Person;
import com.overlobby.shared.Tries;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

/** What the game's own client classes call. All of it on the game's thread. */
public final class Screens {
    private static WorldSide seen;
    private static String saidAddress = "";
    private static String saidProblem = "";
    private static boolean saidEnd;

    private Screens() {}

    public static void tick() {
        SharedScreens.tick();
        WorldSide world = WorldSide.current();
        if (world != seen) {
            seen = world;
            saidAddress = "";
            saidProblem = "";
            saidEnd = false;
            WorldSide.onHostMoves(left -> Ui.game().execute(() -> Away.stepOut(left)));
            WorldSide.watch(changed -> Ui.game().execute(() -> say(changed)));
        }
        AskToast.look(world);
        ShareToast.look(world);
        OnlineAgain.look(world);
        Away.tick(world);
        Tries.Try failed = world == null ? null : world.tries().news();
        if (failed != null) Ui.toast(new NoteToast(failed.title(), failed.line(Mod.gameVersion())));
        Person missed = world == null ? null : world.sharing().door().missedNews();
        // The Friends page shows them already.
        if (missed != null && !(Ui.shown() instanceof FriendsPage)) {
            // With room for one line, what to do.
            String line = Words.get(Ui.shown() instanceof AwayPage ? "tried.open" : NoteToast.MOST_LINES > 1 ? "tried.answer" : "suggest.where");
            Ui.toast(new NoteToast(Words.get("tried", missed.name()), line, () -> Ui.shown() instanceof FriendsPage));
        }
        if (world != null && world.wanted()) LanButtons.forget(world);
    }

    /** The address once, that a guest's ends soon once, and each problem once, in the chat. */
    private static void say(WorldSide world) {
        if (world != WorldSide.current()) return;
        State state = world.state();
        if (!world.sharing().isShared()) {
            saidAddress = "";
            if (!world.refusal().isEmpty()) problem(world.refusal());
            return;
        }
        if (state.phase() == Phase.OPEN) {
            saidProblem = "";
            if (!state.address().equals(saidAddress)) {
                saidAddress = state.address();
                String[] around = Words.get("chat.open", "\n").split("\n", -1);
                Ui.chat(Game.text(around[0])
                        .append(Game.copyable(Words.clean(state.address(), 253), Words.get("chat.copy")))
                        .append(around.length > 1 ? Game.text(around[1]) : Game.text("")));
            }
            String end = Words.endsSoon(state, System.currentTimeMillis() / 1000);
            if (!end.isEmpty() && !saidEnd) {
                saidEnd = true;
                Ui.chat(Game.text(end + " " + Words.get("chat.keep")));
            }
        } else if (state.phase() == Phase.PROBLEM || state.phase() == Phase.SIGN_IN) {
            problem(Words.status(state));
        }
    }

    private static void problem(String line) {
        if (line.equals(saidProblem)) return;
        saidProblem = line;
        Ui.chat(Game.text(line));
    }

    /**
     * Friends, right above "Save and Quit". That one is found by its place, so it also works beside
     * other mods that add buttons.
     */
    public static Button pauseButton(Screen pause, List<? extends GuiEventListener> widgets) {
        WorldSide world = WorldSide.current();
        if (world == null) return null;
        AbstractWidget lowest = null;
        for (GuiEventListener one : widgets) {
            if (one instanceof Button button && (lowest == null || Ui.y(button) > Ui.y(lowest))) lowest = button;
        }
        // No buttons: the game was paused without its menu.
        if (lowest == null) return null;
        int y = Ui.y(lowest);
        int x = Ui.x(lowest);
        int width = lowest.getWidth();
        if (y + 44 <= pause.height) {
            for (GuiEventListener one : widgets) {
                if (one instanceof AbstractWidget widget && Ui.y(widget) >= y) Ui.moveTo(widget, Ui.y(widget) + 24);
            }
        } else {
            x = 4;
            y = 4;
            width = 98;
        }
        int friends = world.guests().size() + world.sharing().door().waiting().size() + world.sharing().door().missed().size();
        String text = friends == 0 ? Words.get("friends.button") : Words.get("friends.button.count", friends);
        return Ui.button(x, y, width, text, "", () -> Ui.show(new FriendsPage(world, pause)));
    }

    /** True when the key was for us. */
    public static boolean key(int key) {
        return AskToast.pressed(key) || ShareToast.pressed(key);
    }
}
