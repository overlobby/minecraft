package com.overlobby.mod.client;

import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;

/** On the computer that runs the world, while its host plays from another one. */
final class AwayPage extends Page {
    AwayPage(WorldSide world) {
        super(world, null, "");
    }

    @Override
    Object contents() {
        return world.isHostElsewhere();
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        String text = Words.get(world.isHostElsewhere() ? "away.playing" : "away.open");
        int y = lines(height / 2 - 40, text, Ui.WHITE, Ui.TEXT) + 12;
        pair(left, y, Words.get("away.here"), () -> Away.comeBack(world),
                Words.get("leave.button"), () -> Ui.leaveWorld(Ui.title()));
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
