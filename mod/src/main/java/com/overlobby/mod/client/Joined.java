package com.overlobby.mod.client;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.InWorld;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Channel;
import com.overlobby.mod.Game;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.shared.WorldChannel;
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.WorldPlaceholder;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;

/**
 * This game in a server of somebody else: tells the server that it reads {@code overlobby:world}, and
 * the core where it plays, who is there and how it left. Only on the game's thread, but for the flags
 * that the network's thread sets.
 */
public final class Joined {
    /** The server this game plays on; null: none, or a world of this computer. */
    private static ServerData server;
    /** A message came on our channel from this server: its host runs the mod. */
    private static boolean heard;
    private static volatile boolean kicked;
    private static volatile boolean dropped;
    /** Where the server sent this game with the game's transfer, from the network's thread; null: nowhere. */
    private static volatile String transferTo;
    /** A transfer away from the server at {@link #movedFrom}, to this address, until the next join. */
    private static String movedTo;
    private static String movedFrom;
    private static long movedAt;
    /** A transfer that did not end in a join this soon is over: a later join of that server is by hand. */
    private static final long MOVED_FOR_NANOS = 60_000_000_000L;
    private static boolean quitting;
    private static List<InWorld> told = List.of();
    private static int ticks;
    /** When the list of worlds was last asked for because of a message, at this server; 0: not yet. */
    private static long askedAt;
    private static final long ASK_AGAIN_NANOS = 60_000_000_000L;

    private Joined() {}

    /** The address of the server this game plays on, as it joined it; empty: none. */
    static String address() {
        ServerData now = server;
        return now == null ? "" : now.ip;
    }

    /** The server let this game in: called from the game's own login. */
    public static void joined() {
        Refused.joined();
        if (Ui.game().isLocalServer()) {
            server = null;
            return;
        }
        ServerData now = Ui.game().getCurrentServer();
        if (now == null) return;
        // The game's transfer keeps the old server's entry, with its address: the world's is the one it joined.
        String to = transferTo;
        transferTo = null;
        if (to != null && server != null) {
            movedTo = to;
            movedFrom = server.ip;
            movedAt = System.nanoTime();
        }
        boolean moved = movedTo != null && now.ip.equals(movedFrom) && System.nanoTime() - movedAt < MOVED_FOR_NANOS;
        if (moved) now = Ui.server(now.name, movedTo);
        movedTo = null;
        server = now;
        heard = false;
        kicked = false;
        dropped = false;
        quitting = false;
        told = List.of();
        askedAt = 0;
        Hosts.serverChanged();
        ClientPacketListener connection = Ui.game().getConnection();
        if (connection != null) Channel.tellServer(connection.getConnection());
        // Who never used shared worlds here has no copies to keep: the core is not made for them.
        if (!Local.used() && !Local.signedIn()) return;
        String address = now.ip;
        ModList mods = Local.mods();
        Worlds worlds = Local.worlds();
        Path saves = Ui.game().getLevelSource().getBaseDir();
        // The folder is looked up on disk; what the core hears after keeps its order.
        Local.files().execute(() -> {
            // Any other server is played as a visitor (no folder): the core keeps nothing then.
            World w = worlds.memberAt(address);
            worlds.playing(address, w == null || mods == null ? null : folderFor(saves, w), mods);
        });
    }

    /**
     * The list of worlds changed. A world this game plays in as a visitor may be one of its own now (its
     * owner just let this person host it): from now on the core keeps a copy of it.
     */
    static void listChanged() {
        ServerData now = server;
        if (now == null) return;
        Worlds worlds = Local.worldsIfMade();
        Worlds.Status s = worlds.status();
        if (s.phase() != Phase.IDLE || !s.world().isEmpty()) return;
        World w = worlds.memberAt(now.ip);
        ModList mods = Local.mods();
        if (w == null || mods == null) return;
        Path saves = Ui.game().getLevelSource().getBaseDir();
        Local.files().execute(() -> {
            worlds.playing(now.ip, folderFor(saves, w), mods);
            Ui.game().execute(WorldList::reloadFolders);
        });
    }

    /** The folder of the saves for the copy of this world, its placeholder taken away; null: none can be made. */
    private static Path folderFor(Path saves, World w) {
        try {
            Path folder = saves.resolve(new WorldFolders(saves).folderFor(w.id(), w.name()));
            WorldPlaceholder.remove(folder);
            return folder;
        } catch (IOException e) {
            Mod.LOG.warn("No folder for the shared world ({}).", e.getClass().getSimpleName());
            return null;
        }
    }

    /** A message on {@code overlobby:world} from the server. */
    public static void received(byte[] message) {
        if (server == null) return;
        heard = true;
        Local.files().execute(() -> Local.worldsIfMade().received(message));
        WorldChannel.Message m = WorldChannel.read(message);
        if (m == null) return;
        askWhetherOurs();
        if (m.type() == WorldChannel.MOVING) {
            // The core shows this only for its own worlds: anyone else's game waits here as well.
            ServerData back = server;
            quitting = true;
            Ui.leaveWorld(new MovingPage(back, m.text(), false));
        } else if (m.type() == WorldChannel.INVITE) {
            Hosts.invited(m);
        } else if (m.type() == WorldChannel.MODS && m.mods() != null) {
            // Only who may host this world, by this account's own list, must have its mods (PROTOCOL 15): anyone
            // else plays as the game lets them.
            World w = Local.worldsIfMade().memberAt(server.ip);
            ModList ours = Local.mods();
            if (w == null || ours == null) return;
            ModCheck check = ModCheck.of(m.mods(), ours);
            if (check.missing().isEmpty()) return;
            // Missing a mod, a member does not play the world: the page names what is missing.
            quitting = true;
            Ui.leaveWorld(new MissingModsPage(check, w.id(), false));
        }
    }

    /**
     * A shared world's host wrote (MODS as this game joins, HEAD after each save), and the world is not in this
     * person's list: they may have taken its invite on the website since the list was read, and then it can be
     * handed to them. {@link #listChanged} goes on from there.
     */
    private static void askWhetherOurs() {
        if (!Local.signedIn() || Local.worldsIfMade().memberAt(server.ip) != null) return;
        long now = System.nanoTime();
        if (askedAt != 0 && now - askedAt < ASK_AGAIN_NANOS) return;
        askedAt = now;
        Local.worlds().refresh(SharedScreens.me());
    }

    /** The game's transfer: the world moved to this address. From the network's thread, then the game's. */
    public static void transferred(String host, int port) {
        String h = host == null ? "" : host.strip();
        if (h.isEmpty() || port < 1 || port > 65535) return;
        transferTo = port == 25565 ? h : h + ":" + port;
    }

    /** The server said why it ends the connection. From the network's thread. */
    public static void kicked() {
        kicked = true;
    }

    /** The connection ended, however. From the network's thread or the game's. */
    public static void dropped() {
        dropped = true;
    }

    /** The player leaves, from the pause menu or by our doing. */
    public static void quitting() {
        quitting = true;
    }

    /** On every tick of the game. */
    static void tick() {
        if (server == null) return;
        boolean gone = Ui.game().level == null || Ui.game().getConnection() == null;
        if (!gone && !dropped) {
            if (ticks++ % 20 == 0) players();
            return;
        }
        ServerData was = server;
        Hosts.serverChanged();
        String to = transferTo;
        if (to != null) {
            // Moved on by the game itself, which shows its own connect screen: no page of ours over it.
            transferTo = null;
            movedTo = to;
            movedFrom = was.ip;
            movedAt = System.nanoTime();
            quitting = true;
        }
        boolean lost = !quitting && !kicked;
        boolean wait = lost && heard;
        server = null;
        Worlds worlds = Local.worldsIfMade();
        Local.files().execute(lost ? worlds::lost : worlds::left);
        // The connection was lost: the host's game may have ended, and the next host opens it at the same
        // address, or this computer's own internet went. Nobody is known to open it: this game waits for the
        // world. Unless the core takes it here, or this game opens a world of its own (a hand-over to it):
        // its own pages show that.
        if (wait && !Local.openingWorld() && !(Ui.shown() instanceof MovingPage)) Ui.show(new MovingPage(was, "", true));
    }

    /** The player list as this game sees it: who of the world's hosts is there. */
    private static void players() {
        ClientPacketListener connection = Ui.game().getConnection();
        if (connection == null) return;
        List<InWorld> now = new ArrayList<>();
        for (PlayerInfo one : connection.getOnlinePlayers()) now.add(new InWorld(Game.id(one.getProfile()), false));
        if (now.equals(told)) return;
        List<InWorld> copy = List.copyOf(now);
        told = copy;
        Local.files().execute(() -> Local.worldsIfMade().players(copy));
    }
}
