package com.overlobby.mod.client;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.components.Button;

/** On the computer that runs the world, while its host plays from another one. */
final class AwayPage extends Page {
    AwayPage(WorldSide world) {
        super(world, null, "");
    }

    @Override
    Object contents() {
        return List.of(world.isHostElsewhere(), problem(), friends());
    }

    /** Why nobody can join now, or empty. The chat, where this is said otherwise, isn't there. */
    private String problem() {
        State state = world.state();
        return !world.sharing().isShared() ? Words.status(state)
                : state.phase() == Phase.PROBLEM || state.phase() == Phase.SIGN_IN ? Words.status(state) : "";
    }

    private String friends() {
        int friends = world.guests().size() + world.sharing().door().waiting().size() + world.sharing().door().missed().size();
        return friends == 0 ? Words.get("friends.button") : Words.get("friends.button.count", friends);
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        String text = Words.get(world.isHostElsewhere() ? "away.playing" : "away.open");
        int y = lines(height / 2 - 50, text, Ui.WHITE, Ui.TEXT);
        if (!problem().isEmpty()) y = lines(y + 4, problem(), Ui.AMBER, Ui.TEXT);
        y += 12;
        pair(left, y, Words.get("away.here"), () -> Away.comeBack(world),
                Words.get("leave.button"), () -> Ui.leaveWorld(Ui.title()));
        // Who asks to join is let in there.
        Button friends = centred(y + ROW, friends(), () -> Ui.show(new FriendsPage(world, this)));
        draw(draw -> Logo.on(friends, draw));
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
