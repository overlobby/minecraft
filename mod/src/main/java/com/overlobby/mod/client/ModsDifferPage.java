package com.overlobby.mod.client;

import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.WorldPlaceholder;
import com.overlobby.shared.Words;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/**
 * A shared world did not open here because this game's mods are not the world's. Its owner is asked
 * whether the world takes this game's mods from now on; anyone else is shown what to get.
 */
final class ModsDifferPage extends Page {
    private final World world;
    private final ModCheck check;
    private String said = "";
    private boolean busy;

    private ModsDifferPage(World world, ModCheck check, Screen back) {
        super(null, back, "");
        this.world = world;
        this.check = check;
    }

    /** The page for this person: the owner's question, or what a host who isn't the owner lacks. */
    static Page of(World world, ModCheck check, Screen back) {
        if (world.role() != Role.OWNER && check.world() != null
                && (!check.missing().isEmpty() || check.gameDiffers() || check.loaderDiffers())) {
            return new MissingModsPage(check, world.id(), true);
        }
        if (world.role() != Role.OWNER) {
            String extra = check.extra().isEmpty() ? "" : " " + Words.get("mods.extra", MissingModsPage.names(check.extra()));
            return new NoticePage(Words.get("ended.mods_differ") + extra, back);
        }
        return new ModsDifferPage(world, check, back);
    }

    @Override
    Object contents() {
        return Arrays.asList(said, busy);
    }

    @Override
    int titleY() {
        return -1;
    }

    private List<String> lines() {
        List<String> out = new ArrayList<>();
        ModList ours = Local.mods();
        if (ours != null && check.gameDiffers()) out.add(Words.get("mods.now_game", Words.clean(ours.gameVersion(), 32)));
        if (ours != null && check.loaderDiffers()) {
            out.add(Words.get("mods.now_loader", Words.clean(ours.loader(), 32), Words.clean(ours.loaderVersion(), 32)));
        }
        if (!check.extra().isEmpty()) out.add(Words.get("mods.added", MissingModsPage.names(check.extra())));
        if (!check.missing().isEmpty()) out.add(Words.get("mods.removed", MissingModsPage.names(check.missing())));
        return out;
    }

    @Override
    void build(int left) {
        List<String> lines = lines();
        int y = Math.max(8, height / 2 - 36 - lines.size() * 6);
        y = lines(y, Words.get("mods.use_new.title", Words.clean(world.name(), 64)), Ui.WHITE, Ui.TEXT) + 6;
        for (String line : lines) y = lines(y, line, Ui.GREY, Ui.TEXT);
        if (!said.isEmpty()) y = lines(y + 4, said, Ui.AMBER, Ui.TEXT);
        int at = y + 12;
        if (busy) return;
        pair(left, at, Words.get("mods.use_new"), this::useNew, Words.get("not_now"), this::onClose);
    }

    /** The world's list becomes this game's, and the world opens here. */
    private void useNew() {
        ModList ours = Local.mods();
        if (ours == null) return;
        busy = true;
        Local.worlds().setMods(world.id(), ours, a -> Ui.game().execute(() -> {
            busy = false;
            if (!a.ok()) {
                // Somebody hosts it: the list changes only while nobody does.
                said = a.code().equals("conflict") ? Words.get("mods.busy") : Words.get("failed");
                return;
            }
            Path saves = Ui.game().getLevelSource().getBaseDir();
            Ui.show(new HostingPage(Ui.worldList()));
            Local.files().execute(() -> {
                try {
                    String folder = new WorldFolders(saves).folderFor(world.id(), world.name());
                    WorldPlaceholder.remove(saves.resolve(folder));
                    Local.worlds().host(world.id(), saves.resolve(folder), ours);
                } catch (IOException e) {
                    Ui.game().execute(() -> Ui.show(new NoticePage(Words.get("ended.failed"), Ui.worldList())));
                }
            });
        }));
    }
}
