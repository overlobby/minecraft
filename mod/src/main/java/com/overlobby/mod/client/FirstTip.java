package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;

/**
 * Tells a new host once where to find Friends, in the first world they open with this mod: until then
 * nothing but a button in the pause menu speaks of it. On the game's thread.
 */
final class FirstTip {
    /** How long the host plays first: the game shows notes of its own as a world opens. */
    private static final int AFTER_TICKS = 100;

    private static WorldSide last;
    private static int ticks;

    private FirstTip() {}

    /** On every tick of the game. */
    static void look(WorldSide world) {
        if (world != last) {
            last = world;
            ticks = 0;
        }
        if (world == null || world.sharing().tipSeen()) return;
        // They found it, or used this mod before there was a tip.
        if (Local.usedBefore() || world.sharing().gameOnline() || ShareSwitch.on(world) || Ui.shown() instanceof FriendsPage) {
            world.sharing().sawTip();
            return;
        }
        if (Local.openingWorld() || Ui.game().player == null || Ui.shown() != null || ++ticks < AFTER_TICKS) return;
        // Not for a world that friends can't join: the next one may do.
        if (!world.whyNot().isEmpty()) {
            ticks = 0;
            return;
        }
        world.sharing().sawTip();
        Ui.toast(new NoteToast(Words.get("suggest.friends"), Words.get("suggest.where"), () -> Ui.shown() instanceof FriendsPage));
    }
}
