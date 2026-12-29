package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/**
 * Joining a shared world of the list that somebody hosts: its mods are looked at first, since a loader may
 * refuse who lacks one before the host's mod can say which. Without an answer in time it joins all the same.
 */
final class JoiningPage extends Page {
    private static final int ANSWER_TICKS = 100;

    private final World world;
    private int ticks;

    private JoiningPage(World world, Screen back) {
        super(null, back, "");
        this.world = world;
    }

    static void open(World world, Screen list) {
        ModList ours = Local.mods();
        JoiningPage page = new JoiningPage(world, list);
        if (ours == null) {
            page.join();
            return;
        }
        Ui.show(page);
        Local.worlds().mods(world.id(), a -> Ui.game().execute(() -> page.answered(a, ours)));
    }

    private void answered(Answer<ModList> a, ModList ours) {
        // Cancelled, or joined without it.
        if (Ui.shown() != this) return;
        ModCheck check = a.ok() && a.value() != null ? ModCheck.of(a.value(), ours) : null;
        if (check == null || check.missing().isEmpty()) join();
        else Ui.show(new MissingModsPage(check, world.id(), false));
    }

    private void join() {
        Ui.connect(back(), Ui.server(Words.clean(world.name(), 64), world.address()));
    }

    @Override
    public void tick() {
        if (++ticks == ANSWER_TICKS && Ui.shown() == this) {
            join();
            return;
        }
        super.tick();
    }

    @Override
    Object contents() {
        return List.of();
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        int y = lines(height / 2 - 30, Words.get("host.opening", Words.clean(world.name(), 64)), Ui.WHITE, Ui.TEXT);
        centred(y + 14, Words.get("cancel"), this::onClose);
    }
}
