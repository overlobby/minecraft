package com.overlobby.mod.client;

import com.overlobby.core.WorldHooks;
import com.overlobby.core.Worlds;
import com.overlobby.mod.Game;
import com.overlobby.mod.Hooks;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.mod.SharedWorld;
import com.overlobby.mod.WorldPlayers;
import com.overlobby.mod.WorldSaving;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.LevelDat;
import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.HttpUtil;
import net.minecraft.world.level.storage.LevelResource;
//? if >=26.2
import net.minecraft.server.MinecraftServer.MultiplayerScope;

/**
 * {@link WorldHooks} for this version of the game: opening and closing a shared world is the player's
 * side; the rest is on the server's ({@link SharedWorld}, {@link WorldSaving}, {@link WorldPlayers}). Called on the core's threads: what touches
 * the game moves to its thread.
 */
public final class Hosting implements WorldHooks {
    //? if >=26.1 {
    static final LevelDat.Layout LAYOUT = LevelDat.Layout.SINGLEPLAYER_UUID;
    //?} else {
    /*static final LevelDat.Layout LAYOUT = LevelDat.Layout.PLAYER_TAG;
    *///?}
    /**
     * A world the core asked to open counts as not opened once the game shows its menus again, but only
     * after this long: until then the menus may still be those from before it began loading.
     */
    private static final long GIVE_UP_NANOS = 5_000_000_000L;

    /** A world the core asked to open, until the game has it open. */
    private static final class Pending {
        final Path folder;
        final long since;
        /** Null once answered. */
        IntConsumer loaded;
        /** A close that came while it loaded: carried out once it is open, or the game gave up. */
        Runnable closed;
        Closing why;
        String name = "";

        Pending(Path folder, IntConsumer loaded, long since) {
            this.folder = folder;
            this.loaded = loaded;
            this.since = since;
        }

        void answer(int port) {
            IntConsumer l = loaded;
            loaded = null;
            if (l != null) l.accept(port);
        }
    }

    // On the game's thread.
    private static Pending pending;
    private static MinecraftServer closing;
    private static Runnable closed;

    /** What saving, closing and opening need: each is optional, so another mod may have kept one out. */
    static final String[] SAVING_HOOKS = {"nosaveChunks", "nosaveData", "nosavePlayers", "nosaveAll", "nosaveLevel", "saved", "stop"};
    /** "openShared": a shared world in the game's list opens through us, never as an ordinary world. */
    static final String[] OPEN_HOOKS = {"loaded", "clientTick", "openShared"};

    @Override
    public Set<Hook> available() {
        // The classes are changed as they load: make sure they have.
        IntegratedServer.class.getName();
        net.minecraft.server.players.PlayerList.class.getName();
        net.minecraft.world.level.chunk.storage.IOWorker.class.getName();
        net.minecraft.client.gui.screens.worldselection.WorldSelectionList.WorldListEntry.class.getName();
        //? if >=26.1 {
        net.minecraft.world.level.storage.SavedDataStorage.class.getName();
        //?} else {
        /*net.minecraft.world.level.storage.DimensionDataStorage.class.getName();
        *///?}
        Set<Hook> has = EnumSet.of(Hook.HOST_PLAYER, Hook.MOVE);
        if (all(SAVING_HOOKS)) has.add(Hook.SAVING);
        if (all(OPEN_HOOKS)) has.add(Hook.OPEN);
        if (Hooks.has("tick")) has.add(Hook.TICK);
        if (WorldSaving.canStandStill()) has.add(Hook.STAND_STILL);
        return has;
    }

    private static boolean all(String[] hooks) {
        for (String h : hooks) if (!Hooks.has(h)) return false;
        return true;
    }

    // SAVING, STAND_STILL, MOVE: the server's side.

    @Override
    public void stopSaving(Consumer<Boolean> done) {
        WorldSaving.stopSaving(done);
    }

    @Override
    public void resumeSaving() {
        WorldSaving.resumeSaving();
    }

    @Override
    public void save(Consumer<Boolean> done) {
        WorldSaving.save(done);
    }

    @Override
    public void standStill() {
        WorldSaving.standStill();
    }

    @Override
    public void resume() {
        WorldSaving.resume();
    }

    @Override
    public void moveAway(byte[] moving, String address, int port) {
        WorldPlayers.moveAway(moving, address, port);
    }

    @Override
    public void kick(UUID player, Closing why, Runnable gone) {
        WorldPlayers.kick(player, why, "", gone);
    }

    @Override
    public void send(UUID player, byte[] message) {
        WorldPlayers.send(player, message);
    }

    // HOST_PLAYER: bytes only.

    @Override
    public byte[] withoutHostPlayer(byte[] levelDat) throws IOException {
        // The player file next to it holds the same player, written by the same save: it goes as it is.
        return LevelDat.withoutHost(levelDat, LAYOUT);
    }

    // OPEN

    @Override
    public void open(Path folder, IntConsumer loaded) {
        Ui.game().execute(() -> {
            try {
                openNow(folder, loaded);
            } catch (RuntimeException e) {
                Mod.LOG.warn("The shared world could not be opened ({}).", e.getClass().getSimpleName());
                loaded.accept(0);
            }
        });
    }

    private static void openNow(Path folder, IntConsumer loaded) {
        IntegratedServer server = Ui.game().getSingleplayerServer();
        if (server != null) {
            // Sharing was turned on for the world that is open: it stays open.
            if (same(server.getWorldPath(LevelResource.ROOT), folder)) publish(server, loaded, true);
            else loaded.accept(0);
            return;
        }
        Path saves = Ui.game().getLevelSource().getBaseDir();
        if (folder.getParent() == null || !same(folder.getParent(), saves)) {
            loaded.accept(0);
            return;
        }
        Pending before = pending;
        if (before != null) {
            before.answer(0);
            if (before.closed != null) before.closed.run();
        }
        pending = new Pending(folder, loaded, System.nanoTime());
        // Still in the old host's world (a hand-over): leave it first, as the pause menu does.
        if (Ui.game().level != null) {
            Joined.quitting();
            Ui.leaveWorld(null);
        }
        String id = folder.getFileName().toString();
        //? if >=1.20.5 {
        Ui.game().createWorldOpenFlows().openWorld(id, Hosting::cancelled);
        //?} elif >=1.19 {
        /*Ui.game().createWorldOpenFlows().loadLevel(Ui.shown(), id);
        *///?} else {
        /*Ui.game().loadLevel(id);
        *///?}
    }

    private static void cancelled() {
        Pending p = pending;
        pending = null;
        if (p != null) {
            p.answer(0);
            if (p.closed != null) p.closed.run();
        }
        Ui.show(Ui.worldList());
    }

    /**
     * Opened to players as any shared world, once the host is in it. {@code openHere}: sharing was turned
     * on for the world open here, which keeps the game's address.
     */
    private static void publish(IntegratedServer server, IntConsumer loaded, boolean openHere) {
        WorldSide world = WorldSide.current();
        String why = world == null ? "no world" : world.whyNot();
        if (!why.isEmpty()) {
            // It would let in whoever comes: never for a world from the internet.
            if (world != null) Ui.chat(Game.text(why));
            loaded.accept(0);
            return;
        }
        int port = server.isPublished() ? server.getPort() : HttpUtil.getAvailablePort();
        // The world's door before the port opens, so nobody comes in through the game's own.
        if (openHere) world.sharing().hostedWorldOpenHere(port);
        else world.sharing().hostedWorld(port);
        if (!server.isPublished() && !openPort(world, server, port)) {
            world.sharing().hostedWorld(0);
            loaded.accept(0);
            return;
        }
        SharedWorld.hosting(server);
        loaded.accept(port);
    }

    /** The game takes players on this port, in the world's own game mode and without cheats. Our door comes first. */
    private static boolean openPort(WorldSide world, IntegratedServer server, int port) {
        //? if >=26.2 {
        boolean ok = server.publishServer(MultiplayerScope.LAN, port);
        //?} else {
        /*boolean ok = server.publishServer(server.getDefaultGameType(), false, port);
        *///?}
        if (ok) world.openedByUs(true);
        return ok;
    }

    /**
     * "Go online": opens the world itself if it isn't open to the network yet.
     *
     * @return false if it did not work; {@link WorldSide#refusal} says why if the world was refused
     */
    static boolean goOnline(WorldSide world) {
        IntegratedServer server = Ui.game().getSingleplayerServer();
        if (server == null || world.server() != server) return false;
        if (server.isPublished()) return world.share(server.getPort());
        // The game opens a world only with its player in it.
        if (Ui.game().player == null) return false;
        int port = HttpUtil.getAvailablePort();
        // A refused world is never opened to the network.
        if (!world.share(port)) return false;
        if (openPort(world, server, port)) return true;
        world.unshare();
        return false;
    }

    /**
     * "Go offline": what we opened closes to the local network too. Before 26.2 the game can't stop
     * listening, so {@link com.overlobby.mod.Gate} turns everyone away, and who is in it is sent out.
     */
    static void goOffline(WorldSide world) {
        OnlineAgain.stop(world);
        world.unshare();
        //? if >=26.2 {
        IntegratedServer server = Ui.game().getSingleplayerServer();
        if (server == null || world.server() != server || !world.openedByUs()) return;
        // While the host plays from another computer, the game here could not open it again: Gate holds then.
        if (!world.isAway() && server.unpublishServer()) world.openedByUs(false);
        //?}
    }

    private static boolean same(Path a, Path b) {
        try {
            return a.toRealPath().equals(b.toRealPath());
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    @Override
    public void close(Closing why, String name, Runnable whenClosed) {
        Ui.game().execute(() -> {
            Pending p = pending;
            if (p != null) {
                // Still loading: the core hears that it did not open, and the world closes once it has.
                p.answer(0);
                p.why = why;
                p.name = name == null ? "" : name;
                Runnable before = p.closed;
                p.closed = before == null ? whenClosed : () -> {
                    before.run();
                    whenClosed.run();
                };
                return;
            }
            IntegratedServer here = Ui.game().getSingleplayerServer();
            if (why == Closing.NOT_SHARED && here != null && SharedWorld.hosts(here) && ShareSwitch.keepsOpenWhenOff()) {
                // The owner turned sharing off: their world stays open here, as any world, at the same
                // address. Online as a game before the core stops hosting, so the links and players stay.
                SharedWorld.detach(here);
                WorldSide world = WorldSide.current();
                if (world != null) world.becameGame();
                whenClosed.run();
                return;
            }
            try {
                closeNow(why, name);
            } catch (RuntimeException e) {
                Mod.LOG.warn("The shared world could not be closed ({}).", e.getClass().getSimpleName());
                // Still running: it must not go on with every write dropped.
                IntegratedServer server = Ui.game().getSingleplayerServer();
                if (server != null && server.isRunning()) SharedWorld.closeFailed(server);
            }
            afterStop(whenClosed);
        });
    }

    /** Only once the server has stopped: until then it may write the folder, and on Windows its open files keep the core from moving it. */
    private static void afterStop(Runnable whenClosed) {
        MinecraftServer stopping = SharedWorld.stopping();
        if (stopping == null) {
            WorldSaving.doneDropping();
            whenClosed.run();
            return;
        }
        waitFor(stopping, whenClosed);
    }

    private static void waitFor(MinecraftServer server, Runnable then) {
        Runnable before = closed;
        closing = server;
        closed = before == null ? then : () -> {
            before.run();
            then.run();
        };
    }

    /**
     * What is not kept: after a hand-over or before a reload, the folder stays the copy that was sent;
     * after "Save and quit", what was done while the world stood still. Any other close keeps what the
     * game had not written yet, as any world that stops.
     */
    static boolean drops(Closing why) {
        return why == Closing.MOVED || why == Closing.RELOAD || why == Closing.QUIT && WorldSaving.standsStill();
    }

    private static void closeNow(Closing why, String name) {
        IntegratedServer server = Ui.game().getSingleplayerServer();
        // Not ours, or already stopping by itself: nothing to close, but its end is waited for.
        if (server == null || !SharedWorld.hosts(server) || !server.isRunning()) return;
        // Its players read why as it stops (SharedWorld#left): nothing here waits for the server's thread.
        SharedWorld.closing(server, why, name, drops(why));
        Ui.leaveWorld(SharedScreens.afterClosing(why, name));
    }

    /** On every tick of the game. */
    static void tick() {
        Pending p = pending;
        if (p != null) {
            IntegratedServer server = Ui.game().getSingleplayerServer();
            if (server != null && Ui.game().player != null && Ui.game().level != null && WorldSide.current() != null) {
                pending = null;
                boolean right = same(server.getWorldPath(LevelResource.ROOT), p.folder);
                if (p.closed != null) {
                    // Closed while it loaded: the game saves it as it stops, as it was never hosted.
                    if (right) {
                        Ui.leaveWorld(SharedScreens.afterClosing(p.why, p.name));
                        waitFor(server, p.closed);
                    } else {
                        p.closed.run();
                    }
                } else if (right && p.loaded != null) {
                    IntConsumer loaded = p.loaded;
                    p.loaded = null;
                    publish(server, loaded, false);
                } else {
                    p.answer(0);
                }
            } else if (server == null && Ui.game().level == null && System.nanoTime() - p.since > GIVE_UP_NANOS
                    && (Ui.shown() instanceof TitleScreen || Ui.shown() instanceof SelectWorldScreen || Ui.shown() instanceof Page)) {
                // The game went back to its menus: it did not open the world.
                pending = null;
                p.answer(0);
                if (p.closed != null) p.closed.run();
            }
        }
        MinecraftServer byItself = SharedWorld.stoppedByItself();
        if (byItself != null && byItself.isShutdown()) {
            // The game closed the hosted world its own way, and saved it: that save is the last upload.
            SharedWorld.ended(byItself);
            Worlds.Phase phase = Local.worldsIfMade().status().phase();
            if (phase == Worlds.Phase.HOSTING || phase == Worlds.Phase.AWAY || phase == Worlds.Phase.LOADING) Local.worldsIfMade().quit();
        }
        if (closing != null && closing.isShutdown()) {
            // The server's thread has ended: its files are closed.
            closing = null;
            WorldSaving.doneDropping();
            Runnable then = closed;
            closed = null;
            if (then != null) then.run();
        }
    }
}
