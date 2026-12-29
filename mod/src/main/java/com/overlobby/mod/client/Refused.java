package com.overlobby.mod.client;

import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.mod.Local;
import com.overlobby.shared.WorldChannel;
import java.util.Set;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
//? if >=1.19
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * A host told which mods it runs as this game logged in (PROTOCOL 15.1). Nothing comes of it if the loaders let
 * this game in, whatever it lacks. If they don't, {@link MissingModsPage} takes the place of what they say.
 */
public final class Refused {
    /** The game's own words for a connection that was lost, or that the player gave up. */
    private static final Set<String> NOT_MODS = Set.of("disconnect.endOfStream", "disconnect.timeout", "disconnect.lost",
            "disconnect.closed", "disconnect.spam", "disconnect.quitting", "disconnect.transfer", "connect.aborted");

    /** From the login until this game is in the world, or out; set by the network's thread. */
    private static volatile WorldChannel.HostMods told;
    private static volatile boolean refused;

    private Refused() {}

    /** From the network's thread. */
    public static void told(byte[] message) {
        refused = false;
        told = WorldChannel.readHostMods(message);
        // Counted by the time it matters.
        if (told != null) Local.mods();
    }

    /** The connection ended, in or before a world. */
    public static void ended(Component why) {
        if (told == null) return;
        if (byMods(why)) refused = true;
        else told = null;
    }

    /** Not when the host's game or this one said something else: full, banned, or the internet went. */
    private static boolean byMods(Component why) {
        //? if >=1.19 {
        if (!(why.getContents() instanceof TranslatableContents words)) return true;
        String key = words.getKey();
        return !NOT_MODS.contains(key) && (!key.startsWith("multiplayer.") || key.equals("multiplayer.disconnect.incompatible"));
        //?} else {
        /*return false;
        *///?}
    }

    /** This game is in the world. */
    static void joined() {
        told = null;
        refused = false;
    }

    /** On every tick of the game. */
    static void tick() {
        WorldChannel.HostMods host = told;
        if (!refused || host == null) return;
        Screen shown = Ui.shown();
        // NeoForge has one of its own.
        if (shown == null || !shown.getClass().getSimpleName().contains("Disconnected")
                && !(shown instanceof net.minecraft.client.gui.screens.DisconnectedScreen)) {
            // Closed before the mods here were counted.
            if (!(shown instanceof net.minecraft.client.gui.screens.ConnectScreen)) joined();
            return;
        }
        ModList ours = Local.mods();
        if (ours == null) return;
        joined();
        ModCheck check = ModCheck.of(host.mods(), ours);
        if (check.missing().isEmpty() && !check.gameDiffers() && ours.loader().equals(host.mods().loader())) return;
        Ui.show(new MissingModsPage(check, host.world(), Ui.serverList()));
    }
}
