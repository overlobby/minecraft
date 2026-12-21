package com.overlobby.mod.client;

import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** Who is blocked, and the way back: from this computer's worlds, or from the shared world it hosts. */
final class BlockedPage extends Page {
    BlockedPage(WorldSide world, Screen back) {
        super(world, back, Words.get("friends.blocked.title"));
    }

    @Override
    Object contents() {
        return world.sharing().door().blocked();
    }

    @Override
    void build(int left) {
        List<Person> blocked = world.sharing().door().blocked();
        int top = 30;
        int fits = Math.max(1, (height - 28 - top - ROW) / ROW);
        int last = Math.max(0, (blocked.size() - 1) / fits);
        page = Math.min(page, last);
        int y = top;
        for (Person one : blocked.subList(page * fits, Math.min(blocked.size(), (page + 1) * fits))) {
            String name = one.name().isEmpty() ? one.id().toString() : one.name();
            int line = y + 6;
            draw(draw -> draw.text(fit(name, WIDTH - 90), left, line, Ui.WHITE));
            button(left + WIDTH - 80, y, 80, Words.get("friends.unblock"),
                    () -> world.sharing().door().unblock(one.id()));
            y += ROW;
        }
        if (last > 0) pager(left, y, WIDTH, last);
        centred(height - 28, Words.get("friends.done"), this::onClose);
    }
}
