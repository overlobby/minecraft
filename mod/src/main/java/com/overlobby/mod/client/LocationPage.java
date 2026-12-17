package com.overlobby.mod.client;

import com.overlobby.core.Overlobby.Location;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Overlobby.Use;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** Automatic, or one location by choice. */
final class LocationPage extends Page {
    private int page;

    LocationPage(WorldSide world, Screen back) {
        super(world, back, Words.get("location.title"));
    }

    @Override
    Object contents() {
        return List.of(world.state().chosenSite(), world.state().locations());
    }

    @Override
    void build(int left) {
        State state = world.state();
        int y = 30;
        option(left, y, "", Words.get("location.automatic"), world.sharing().locationInUse());
        int fits = Math.max(1, (height - 28 - y - ROW - ROW) / ROW);
        List<Location> all = state.locations();
        int last = Math.max(0, (all.size() - 1) / fits);
        page = Math.min(page, last);
        for (Location one : all.subList(page * fits, Math.min(all.size(), (page + 1) * fits))) {
            y += ROW;
            option(left, y, one.site(), Words.clean(one.name(), 40), about(one));
        }
        if (last > 0) {
            button(left, y + ROW, WIDTH, (page + 1) + " / " + (last + 1), () -> {
                page = page == last ? 0 : page + 1;
                rebuild();
            });
        }
        button(width / 2 - 75, height - 28, 150, Words.get("friends.done"), this::onClose);
    }

    private static String about(Location one) {
        String ping = one.pingMs().isPresent() ? Words.get("location.ping", one.pingMs().getAsInt()) : "";
        String use = one.use() == Use.IN_USE ? Words.get("location.in_use")
                : one.use() == Use.BACKUP ? Words.get("location.backup") : "";
        return ping.isEmpty() || use.isEmpty() ? ping + use : ping + ", " + use;
    }

    private void option(int left, int y, String site, String name, String about) {
        boolean chosen = world.state().chosenSite().equals(site);
        button(left, y, WIDTH - 110, (chosen ? "> " : "") + name + (chosen ? " <" : ""),
                () -> world.sharing().chooseLocation(site));
        draw(draw -> draw.text(about, left + WIDTH - 102, y + 6, chosen ? Ui.LIME : Ui.GREY));
    }
}
