package com.overlobby.mod.client;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Game;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.WorldPlaceholder;
import com.overlobby.shared.Words;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?}
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Shared worlds in the game's own list of worlds: a folder of the saves for each, who plays in it, and
 * opening one. What the game's list classes call. On the game's thread.
 */
public final class WorldList {
    /** The width of the game's search box above its list of worlds. */
    private static final int SEARCH_WIDTH = 200;

    /** Which shared world each folder of the saves holds, by folder; read off the game's thread. */
    private static volatile Map<String, String> folders = Map.of();
    /** "Sign in" of the game's list was used since the game started. */
    private static boolean signedInFromList;

    private WorldList() {}

    /** The core's list of worlds changed, or a world is over: the saves follow it. */
    static void changed() {
        Worlds worlds = Local.worldsIfMade();
        List<World> list = worlds.list();
        boolean sure = worlds.availability().available();
        Path saves = Ui.game().getLevelSource().getBaseDir();
        int dataVersion = Mod.dataVersion();
        String game = Mod.gameVersion();
        // A world being turned on here is listed before its folder is noted: no placeholder for it.
        boolean make = !ShareSwitch.turning();
        Local.files().execute(() -> {
            boolean changed = placeholders(saves, list, make, sure, dataVersion, game);
            Ui.game().execute(() -> {
                reloadFolders();
                Joined.listChanged();
                // The game reads its list as the screen opens: open it again to show what came.
                if (changed && Ui.shown() instanceof SelectWorldScreen) {
                    Ui.show(Ui.worldList());
                }
            });
        });
    }

    /**
     * Every shared world of the list has a folder in the saves, so that the game's own list shows it: one
     * this computer has no copy of gets a placeholder, which opening it replaces with the world. Those of
     * worlds no longer listed go, once the list is sure. Off the game's thread; true if anything changed.
     */
    private static boolean placeholders(Path saves, List<World> list, boolean make, boolean sure, int dataVersion, String game) {
        boolean changed = false;
        try {
            WorldFolders f = new WorldFolders(saves);
            Set<String> listed = new HashSet<>();
            for (World w : list) {
                if (!w.shared()) continue;
                listed.add(w.id());
                if (!make || !f.folderOf(w.id()).isEmpty()) continue;
                String folder = f.folderFor(w.id(), w.name());
                WorldPlaceholder.make(saves.resolve(folder), w.name(), w.savedAt() * 1000, dataVersion, game);
                changed = true;
            }
            if (sure && Files.isDirectory(saves)) {
                // Any placeholder but those of listed worlds goes, noted or not.
                Set<String> keep = new HashSet<>();
                for (String id : listed) keep.add(f.folderOf(id));
                List<Path> all;
                try (var folders = Files.list(saves)) {
                    all = folders.toList();
                }
                for (Path at : all) {
                    if (keep.contains(at.getFileName().toString())) continue;
                    if (WorldPlaceholder.is(at) && WorldPlaceholder.remove(at)) changed = true;
                }
            }
        } catch (IOException e) {
            Mod.LOG.warn("A shared world could not be put in the list ({}).", e.getClass().getSimpleName());
        }
        return changed;
    }

    /** Which folder of the saves holds which shared world, read again off the game's thread. */
    static void reloadFolders() {
        Path saves = Ui.game().getLevelSource().getBaseDir();
        Local.files().execute(() -> {
            WorldFolders f = new WorldFolders(saves);
            Map<String, String> byFolder = new HashMap<>();
            for (String folder : f.folders()) {
                String id = f.worldIn(folder);
                if (!id.isEmpty()) byFolder.put(folder, id);
            }
            folders = Map.copyOf(byFolder);
        });
    }

    /** A shared world in this folder of the saves, as the list last said; null: an ordinary world. */
    static World inFolder(String folder) {
        String id = folders.get(folder);
        if (id == null) return null;
        World w = SharedScreens.world(id);
        return w != null && w.shared() ? w : null;
    }

    /** The third line of the world list for a shared world: who plays in it now; null: the game's own. */
    public static Component info(String folder) {
        World w = inFolder(folder);
        if (w == null || !w.hostKnown()) return null;
        if (w.hostedBy().isEmpty()) return Game.text(Words.get("list.nobody")).withStyle(ChatFormatting.GRAY);
        return Game.text(Words.get("list.playing", Words.clean(w.hostedBy(), 32))).withStyle(ChatFormatting.GREEN);
    }

    /** The world list's main button for this world; null: the game's own. */
    public static Component mainButton(String folder) {
        World w = inFolder(folder);
        return w == null || w.hostedBy().isEmpty() ? null : Game.text(Words.get("list.join"));
    }

    /**
     * A world of the list is opened. A shared world is joined where someone plays it, or hosted here; true
     * when that is what happens, and the game's own opening is skipped.
     */
    public static boolean open(String folder, Screen list) {
        World w = inFolder(folder);
        if (w == null) return false;
        if (!w.hostedBy().isEmpty()) {
            Ui.connect(list, Ui.server(Words.clean(w.name(), 64), w.address()));
            return true;
        }
        Worlds worlds = Local.worlds();
        if (!worlds.availability().available()) {
            ShareSwitch.unavailable(worlds.availability(), list);
            return true;
        }
        ModList mods = Local.mods();
        if (mods == null) {
            Ui.show(new NoticePage(Words.get("mods.counting"), list));
            return true;
        }
        Path folderPath = Ui.game().getLevelSource().getBaseDir().resolve(folder);
        Ui.show(new HostingPage(list));
        Local.files().execute(() -> {
            // Not here yet: the core fetches it into the placeholder's place.
            try {
                WorldPlaceholder.remove(folderPath);
            } catch (IOException e) {
                Mod.LOG.warn("A placeholder could not be taken away ({}).", e.getClass().getSimpleName());
            }
            worlds.host(w.id(), folderPath, mods);
        });
        return true;
    }

    /**
     * The world list's way to sign in, for a person whose friends' worlds can't show until they do: only
     * while this computer is not signed in. Null otherwise.
     */
    public static Button signInButton(int width) {
        if (!Hosts.signedOut()) return null;
        // Right of the game's search box, which is 200 wide in the middle: narrower where the screen is.
        int room = (width - SEARCH_WIDTH) / 2 - 10;
        int w = Math.min(100, room);
        return Ui.button(width - 5 - w, 22, w, Words.get("sign_in"), Words.get("list.sign_in.line"), () -> {
            signedInFromList = true;
            SharedScreens.watch();
            Hosts.signIn();
        });
    }

    /** The empty world list of someone not signed in: what signing in there gives. {@code empty}: it has no worlds. */
    //? if >=26.1 {
    public static void drawEmpty(GuiGraphicsExtractor graphics, Font font, int width, int height, boolean empty) {
    //?} elif >=1.20 {
    /*public static void drawEmpty(GuiGraphics graphics, Font font, int width, int height, boolean empty) {
    *///?} else {
    /*public static void drawEmpty(PoseStack graphics, Font font, int width, int height, boolean empty) {
    *///?}
        if (!empty || !Hosts.signedOut()) return;
        Draw draw = new Draw(graphics, font);
        List<String> lines = Ui.wrap(font, Words.get("list.sign_in.line"), Ui.TEXT);
        int y = height / 2 - lines.size() * Page.LINE / 2;
        for (String line : lines) {
            draw.centered(line, width / 2, y, Ui.GREY);
            y += Page.LINE;
        }
    }

    /**
     * Whether the game's list stays open when it has no worlds, where the game would go straight to a new
     * world: while not signed in, as it is the only place to sign in before any world exists, and after
     * signing in there, until the worlds friends let this person host come. Also while there are shared
     * worlds: their folders are on their way.
     */
    public static boolean staysWhenEmpty() {
        return signedInFromList || Hosts.signedOut() || Local.worldsIfMade().list().stream().anyMatch(World::shared);
    }

    /** The list of worlds is shown: who plays where is asked again. */
    public static void opened() {
        reloadFolders();
        if (!Local.used()) return;
        SharedScreens.watch();
        Local.worlds().refresh(SharedScreens.me());
    }
}
