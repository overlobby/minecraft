package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Matched;
import com.overlobby.core.Worlds.Mod;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * One of this account's shared worlds needs mods this game lacks (PROTOCOL 15): it was left, or not opened,
 * and this says which. One button gets them, with the list read from the world itself, never the one a
 * server sent.
 */
final class MissingModsPage extends Page {
    private static final int SHOWN = 5;

    private final String headline;
    private final List<String> lines = new ArrayList<>();
    /** This account's shared world it was. */
    private final String world;
    private final boolean matchable;
    private String said = "";
    private boolean busy;
    private int titleY;

    /** @param hosting it was not opened here, for which mods it doesn't use count too */
    MissingModsPage(ModCheck check, String world, boolean hosting) {
        super(null, Ui.worldList(), "");
        World w = SharedScreens.world(world);
        String name = w == null ? Words.get("mods.this_world") : Words.clean(w.name(), 64);
        int n = check.missing().size();
        headline = n == 0 ? Words.get("mods.needs", name)
                : n == 1 ? Words.get("mods.missing.one", name) : Words.get("mods.missing", name, n);
        for (Mod m : check.missing().subList(0, Math.min(SHOWN, n))) lines.add(modName(m));
        if (n > SHOWN) lines.add(Words.get("mods.more", n - SHOWN));
        ModList theirs = check.world();
        if (theirs != null && check.gameDiffers()) lines.add(Words.get("mods.game", Words.clean(theirs.gameVersion(), 32)));
        if (theirs != null && check.loaderDiffers()) lines.add(Words.get("mods.loader", Words.clean(theirs.loader(), 32), Words.clean(theirs.loaderVersion(), 32)));
        if (hosting && !check.extra().isEmpty()) lines.add(Words.get("mods.extra", names(check.extra())));
        this.world = world;
        matchable = n > 0 && !check.gameDiffers() && !check.loaderDiffers();
    }

    static String modName(Mod m) {
        return Words.clean((m.name().isEmpty() ? m.id() : m.name()) + " " + m.version(), 64);
    }

    static String names(List<Mod> mods) {
        String all = mods.stream().limit(SHOWN).map(MissingModsPage::modName).collect(Collectors.joining(", "));
        return mods.size() > SHOWN ? all + ", " + Words.get("text.more") : all;
    }

    @Override
    Object contents() {
        return Arrays.asList(said, busy);
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        int y = Math.max(8, height / 2 - 36 - lines.size() * 6);
        y = lines(y, headline, Ui.WHITE, Ui.TEXT) + 6;
        if (said.isEmpty() && !busy) {
            for (String line : lines) y = lines(y, line, Ui.GREY, Ui.TEXT);
        } else {
            y = lines(y, busy ? Words.get("mods.matching") : said, Ui.GREY, Ui.TEXT);
        }
        int at = y + 12;
        if (matchable && !busy && said.isEmpty()) {
            pair(left, at, Words.get("mods.match"), this::match, Words.get("cancel"), this::onClose);
        } else if (!busy) {
            centred(at, Words.get("friends.done"), this::onClose);
        }
    }

    private void match() {
        ModList ours = Local.mods();
        if (ours == null) return;
        busy = true;
        Path folder = Ui.game().gameDirectory.toPath().resolve("mods");
        Local.worlds().mods(world, a -> Ui.game().execute(() -> {
            if (!a.ok() || a.value() == null) {
                busy = false;
                said = Words.get("failed");
                return;
            }
            ModCheck c = ModCheck.of(a.value(), ours);
            if (c.gameDiffers() || c.loaderDiffers() || c.missing().isEmpty()) {
                busy = false;
                said = Words.get("ended.mods_differ");
                return;
            }
            Local.worlds().matchMods(a.value(), ours, folder, m -> Ui.game().execute(() -> {
                busy = false;
                said = matched(m.ok() ? m.value() : null);
            }));
        }));
    }

    static String matched(Matched m) {
        if (m == null) return Words.get("failed");
        String off = m.disabled().isEmpty() ? "" : Words.get("mods.disabled",
                Words.clean(String.join(", ", m.disabled().subList(0, Math.min(SHOWN, m.disabled().size()))), 200)) + " ";
        return off + (m.notFound().isEmpty() ? Words.get("mods.fetched") : Words.get("mods.not_found", names(m.notFound())));
    }
}
