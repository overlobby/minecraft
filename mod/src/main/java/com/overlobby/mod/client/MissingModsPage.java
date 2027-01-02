package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.Matched;
import com.overlobby.core.Worlds.Mod;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.gui.screens.Screen;
//? if >=1.21 {
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import net.minecraft.client.gui.screens.FaviconTexture;
//?}

/**
 * A world needs mods this game lacks: it was left, or not opened, and this shows which. One button gets them
 * from Modrinth; for one that isn't there, another opens CurseForge, and the file is dropped on this page. Of a
 * world this account may host, the list is read from the world itself; else it is the host's, and the page says so.
 */
final class MissingModsPage extends Page {
    private static final String CURSEFORGE = "https://www.curseforge.com/minecraft/search?class=mc-mods&search=";
    private static final int NAMED = 5;
    private static final int INSIDE = 0xB8080A0E;
    private static final int FRAME = 0xFF85858C;
    /** A mod's picture, and the room for its name. */
    private static final int SIDE = 40;
    private static final int CELL = 90;
    private static final int PANEL = 3 * CELL + 10;

    /** What no button here helps with: another Minecraft or loader. Empty: the mods are shown. */
    private final List<String> differs = new ArrayList<>();
    private final String extra;
    /** This account's shared world it was; null: the list is the host's. */
    private final String world;
    private final ModList list;
    private List<Mod> mods;
    /** By their hash. */
    private final Set<String> ready = new HashSet<>();
    private final Set<String> stuck = new HashSet<>();
    private final Set<String> off = new HashSet<>();
    /** Modrinth was asked: what isn't ready is not there. */
    private boolean looked;
    private boolean busy;
    private String problem = "";
    private boolean askedPictures;
    private boolean gone;
    private int titleY;
    //? if >=1.21
    private final Map<String, FaviconTexture> pictures = new HashMap<>();

    /** @param hosting it was not opened here, for which mods it doesn't use count too */
    MissingModsPage(ModCheck check, String world, boolean hosting) {
        this(check, name(SharedScreens.world(world)), world, hosting, Ui.worldList());
    }

    /** A host refused this game, and said which mods it runs. */
    MissingModsPage(ModCheck check, String name, Screen back) {
        this(check, name.isEmpty() ? Words.get("mods.this_world") : name, null, false, back);
    }

    private MissingModsPage(ModCheck check, String name, String world, boolean hosting, Screen back) {
        super(null, back, name);
        this.world = world;
        list = check.world();
        mods = check.missing();
        ModList ours = Local.mods();
        // Who only plays needs the loader, not the same version of it.
        boolean loader = check.loaderDiffers() && (world != null || ours == null || !ours.loader().equals(list.loader()));
        if (mods.isEmpty() || check.gameDiffers() || loader) {
            if (list != null && check.gameDiffers()) differs.add(Words.get("mods.game", Words.clean(list.gameVersion(), 32)));
            if (list != null && loader) differs.add(Words.get("mods.loader", Words.clean(list.loader(), 32), Words.clean(list.loaderVersion(), 32)));
            if (!mods.isEmpty()) differs.add(names(mods));
            if (differs.isEmpty()) differs.add(Words.get("mods.needs", name));
        }
        extra = hosting && !check.extra().isEmpty() ? Words.get("mods.extra", names(check.extra())) : "";
    }

    private static String name(World w) {
        return w == null ? Words.get("mods.this_world") : Words.clean(w.name(), 64);
    }

    private static String shortName(Mod m) {
        return Words.clean(m.name().isEmpty() ? m.id() : m.name(), 64);
    }

    static String modName(Mod m) {
        return Words.clean((m.name().isEmpty() ? m.id() : m.name()) + " " + m.version(), 64);
    }

    static String names(List<Mod> mods) {
        String all = mods.stream().limit(NAMED).map(MissingModsPage::modName).collect(Collectors.joining(", "));
        return mods.size() > NAMED ? all + ", " + Words.get("text.more") : all;
    }

    @Override
    Object contents() {
        return Arrays.asList(mods, Set.copyOf(ready), Set.copyOf(stuck), looked, busy, problem);
    }

    @Override
    int titleY() {
        return titleY;
    }

    private boolean isReady(Mod m) {
        return ready.contains(m.sha512());
    }

    /** The one to get by hand now; null: none. */
    private Mod next() {
        if (!looked) return null;
        return mods.stream().filter(m -> !isReady(m) && !stuck.contains(m.sha512())).findFirst().orElse(null);
    }

    private boolean all() {
        return mods.stream().allMatch(this::isReady);
    }

    @Override
    void build(int left) {
        int panel = Math.min(PANEL, width - 20);
        List<String> note = note(panel - 16);
        int columns = Math.max(1, Math.min(mods.size(), (panel - 10) / CELL));
        int more = mods.size() - columns;
        int inside = differs.isEmpty() ? 14 + SIDE + 6 + 2 * LINE + (more > 0 ? LINE : 0) : 10;
        int panelHeight = inside + 6 + note.size() * LINE + 4 + (action() == null ? 0 : 27);
        int top = Math.max(32, (height - panelHeight - 26 + 28) / 2);
        titleY = top - 26;
        int x = (width - panel) / 2;
        boolean done = differs.isEmpty() && all();
        behind(draw -> {
            draw.box(x, top, panel, panelHeight, INSIDE);
            draw.frame(x, top, panel, panelHeight, done ? Ui.LIME : FRAME);
        });
        if (differs.isEmpty()) {
            state(top - 13);
            mods(top + 14, x, panel, columns, more);
        }
        int y = top + inside + 6;
        boolean unexplained = note.size() == 1 && Report.unexplained(problem);
        for (String line : note) {
            int at = y;
            if (unexplained && font.width(line) + 6 + reportWidth() <= panel - 16) {
                wrong(y, problem, panel - 16);
                y += LINE;
                continue;
            }
            draw(draw -> draw.centered(line, width / 2, at, problem.isEmpty() && stuck.isEmpty() ? Ui.GREY : Ui.AMBER));
            y += LINE;
        }
        String action = action();
        if (action != null) button(width / 2 - 100, y + 2, 200, Words.get(action), this::act);
        String close = !differs.isEmpty() ? "friends.done" : looked ? "mods.later" : "cancel";
        button(width / 2 - 50, top + panelHeight + 6, 100, Words.get(close), this::onClose);
    }

    /** How many are here, under the title. */
    private void state(int y) {
        int n = mods.size();
        int here = (int) mods.stream().filter(this::isReady).count();
        String text = here == n ? Words.get("mods.ready.all") : looked ? Words.get("mods.ready.some", here, n)
                : n == 1 ? Words.get("mods.need.one") : Words.get("mods.need", n);
        boolean square = looked;
        int x = (width - font.width(text) - (square ? 11 : 0)) / 2;
        draw(draw -> {
            if (square) draw.box(x, y, 7, 7, here == n ? Ui.LIME : Ui.GREY);
            draw.text(text, square ? x + 11 : x, y, Ui.GREY);
        });
    }

    private void mods(int y, int x, int panel, int columns, int more) {
        askPictures();
        Mod next = next();
        // Those still to get come first.
        List<Mod> order = new ArrayList<>(mods);
        order.sort((a, b) -> Boolean.compare(isReady(a), isReady(b)));
        int cell = (panel - 10) / columns;
        for (int i = 0; i < columns; i++) {
            Mod m = order.get(i);
            int middle = x + 5 + cell * i + cell / 2;
            String name = fit(shortName(m), cell - 4);
            boolean here = isReady(m);
            String under = here ? Words.get("mods.ready") : fit(Words.clean(m.version(), 64), cell - 4);
            draw(draw -> {
                picture(draw, m, middle - SIDE / 2, y);
                if (m == next) draw.dashes(middle - SIDE / 2 - 4, y - 4, SIDE + 8, Ui.LIME);
                draw.centered(name, middle, y + SIDE + 6, Ui.WHITE);
                draw.centered(under, middle, y + SIDE + 6 + LINE, here ? Ui.LIME : Ui.GREY);
            });
        }
        if (more > 0) draw(draw -> draw.centered(Words.get("mods.more", more), width / 2, y + SIDE + 6 + 2 * LINE + 2, Ui.GREY));
    }

    private void picture(Draw draw, Mod m, int x, int y) {
        //? if >=1.21 {
        FaviconTexture picture = pictures.get(m.sha512());
        if (picture != null) {
            draw.picture(picture, x, y, SIDE);
            return;
        }
        //?}
        draw.picture(Draw.BLOCK, x + 4, y + 4, SIDE - 8);
    }

    private void askPictures() {
        //? if >=1.21 {
        if (askedPictures) return;
        askedPictures = true;
        Local.worlds().pictures(mods, a -> Ui.game().execute(() -> {
            if (gone || !a.ok()) return;
            a.value().forEach((mod, png) -> {
                if (pictures.containsKey(mod)) return;
                FaviconTexture picture = FaviconTexture.forServer(Ui.game().getTextureManager(), "overlobby " + mod);
                try {
                    picture.upload(NativeImage.read(png));
                    pictures.put(mod, picture);
                } catch (IOException | RuntimeException e) {
                    picture.close();
                }
            });
        }));
        //?}
    }

    @Override
    public void removed() {
        super.removed();
        gone = true;
        //? if >=1.21 {
        pictures.values().forEach(FaviconTexture::close);
        pictures.clear();
        //?}
    }

    /** The lines over the button: the one thing to know now. */
    private List<String> note(int room) {
        if (!differs.isEmpty()) return differs.stream().flatMap(line -> Ui.wrap(font, line, room).stream()).toList();
        Mod held = mods.stream().filter(m -> stuck.contains(m.sha512())).findFirst().orElse(null);
        String text = busy ? Words.get("mods.matching")
                : !problem.isEmpty() ? problem
                : next() != null ? Words.get("mods.drop")
                : held != null ? Words.get("mods.stuck", shortName(held))
                : all() ? (off.isEmpty() ? "" : Words.get("mods.disabled", Words.clean(String.join(", ", off), 120)) + " ") + Words.get("mods.restart")
                : (extra.isEmpty() ? "" : extra + ". ") + (world == null ? Words.get("mods.trust") : "");
        return Ui.wrap(font, text, room);
    }

    /** What the button does now; null: there is none. */
    private String action() {
        if (!differs.isEmpty() || busy) return null;
        if (!looked) return "mods.match";
        return next() != null ? "mods.curseforge" : "mods.quit";
    }

    private void act() {
        Mod next = next();
        if (!looked) {
            match();
        } else if (next != null) {
            Ui.browse(URI.create(CURSEFORGE + URLEncoder.encode(shortName(next), StandardCharsets.UTF_8)));
        } else {
            Ui.game().stop();
        }
    }

    private static Path folder() {
        return Ui.game().gameDirectory.toPath().resolve("mods");
    }

    private void match() {
        ModList ours = Local.mods();
        if (ours == null) return;
        busy = true;
        problem = "";
        if (world == null) {
            get(list, ours);
            return;
        }
        Local.worlds().mods(world, a -> Ui.game().execute(() -> {
            if (!a.ok() || a.value() == null) {
                fails(Words.get("failed"));
                return;
            }
            ModCheck c = ModCheck.of(a.value(), ours);
            if (c.gameDiffers() || c.loaderDiffers() || c.missing().isEmpty()) {
                fails(Words.get("ended.mods_differ"));
                return;
            }
            // The host's list may have been another: its pictures too.
            if (!mods.equals(c.missing())) askedPictures = false;
            mods = c.missing();
            get(a.value(), ours);
        }));
    }

    private void fails(String why) {
        busy = false;
        problem = why;
    }

    private void get(ModList all, ModList ours) {
        Local.worlds().matchMods(all, ours, folder(), a -> Ui.game().execute(() -> {
            if (!a.ok()) {
                fails(Words.get("failed"));
                return;
            }
            looked = true;
            took(a.value());
        }));
    }

    private void took(Matched m) {
        busy = false;
        m.fetched().forEach(one -> ready.add(one.sha512()));
        m.stuck().forEach(one -> stuck.add(one.sha512()));
        off.addAll(m.disabled());
    }

    /** Files dropped on the game's window: only one that is just what the host has is taken. */
    @Override
    public void onFilesDrop(List<Path> files) {
        Mod next = next();
        ModList ours = Local.mods();
        if (next == null || busy || ours == null) return;
        busy = true;
        problem = "";
        List<Mod> wanted = mods.stream().filter(m -> !isReady(m)).toList();
        Local.worlds().takeMods(wanted, List.copyOf(files), ours, folder(), a -> Ui.game().execute(() -> dropped(next, a)));
    }

    private void dropped(Mod next, Answer<Matched> a) {
        if (!a.ok()) {
            fails(Words.get("failed"));
            return;
        }
        took(a.value());
        if (a.value().fetched().isEmpty() && a.value().stuck().isEmpty()) problem = Words.get("mods.wrong_file", modName(next));
    }
}
