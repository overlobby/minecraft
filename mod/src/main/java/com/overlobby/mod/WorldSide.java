package com.overlobby.mod;

import com.overlobby.core.Overlobby.Pages;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Worlds;
import com.overlobby.shared.Door.Answer;
import com.overlobby.shared.Person;
import com.overlobby.shared.Sharing;
import com.overlobby.shared.Tries;
import com.overlobby.shared.VoicePort;
import com.overlobby.shared.Words;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The world that is played on this computer, from loading it until leaving it. */
public final class WorldSide {
    /** Someone in the world besides the host. */
    public record Guest(Person person, int pingMs, boolean commands) {}

    private static final long MOVE_NANOS = 10_000_000_000L;
    private static final long ASK_NANOS = 1_000_000_000L;

    /** The core ends the last connection 30 seconds after going offline. */
    private static final long LET_GO_NANOS = 45_000_000_000L;

    private static volatile WorldSide current;
    /** The screens listen here. Called on a thread of the core. */
    private static volatile Consumer<WorldSide> watcher = world -> {};

    /** This computer's game steps out of the world here. Called on the server's thread. */
    private static volatile Consumer<WorldSide> steps = world -> {};

    private final MinecraftServer server;
    private final Sharing sharing;
    private final Tries tries = new Tries(System::currentTimeMillis);
    private final Set<UUID> mayUseCommands = ConcurrentHashMap.newKeySet();
    private volatile List<Guest> guests = List.of();
    private volatile boolean hostHasCommands;
    private volatile boolean wanted;
    private volatile String refusal = "";
    /** We opened the world to the network, for friends; not the host, with the game's own screen or command. */
    private volatile boolean openedByUs;
    /** Until then those who came over the internet may still be here, in System.nanoTime(). */
    private volatile long strictUntil;
    private volatile boolean strict;
    private int ticks;
    /** The host's player left this computer's game, or is about to, and the world goes on. */
    private volatile boolean away;
    private volatile boolean hostElsewhere;
    private volatile boolean hostPlayed;
    /** The login of the host that waits until they are out where they played, and since when. Server's thread. */
    private Connection moving;
    private long movingSince;
    private long askedToStepOut;
    /** Until then somebody waits for this computer's game to step out, in System.nanoTime(). */
    private volatile long stepOutUntil = System.nanoTime();

    private WorldSide(MinecraftServer server) {
        this.server = server;
        // One core for every world of this game, since shared worlds outlive the world that is open.
        sharing = Local.sharing();
    }

    /** The core said something; for the screens of the world that is open. */
    static void changed() {
        WorldSide world = current;
        if (world != null) watcher.accept(world);
    }

    public static void watch(Consumer<WorldSide> listener) {
        watcher = listener;
    }

    /** Null when no world is played here. */
    public static WorldSide current() {
        return current;
    }

    static WorldSide of(MinecraftServer server) {
        WorldSide world = current;
        return world != null && world.server == server ? world : null;
    }

    public static boolean isShared() {
        WorldSide world = current;
        return world != null && world.sharing.isShared();
    }

    public static void loaded(MinecraftServer server) {
        WorldSide world = new WorldSide(server);
        VoicePort.use(world.sharing, world::playsHere);
        current = world;
    }

    /** The host leaves. The game drops everyone right after this without a word, so they are told here. */
    public static void closing(MinecraftServer server) {
        WorldSide world = of(server);
        // A shared world's players read why from there.
        if (world != null && world.sharing.gameOnline()) world.sendGuestsOut("closing.quit", world.pages().poweredBy());
    }

    public static void left(MinecraftServer server) {
        WorldSide world = of(server);
        if (world == null) return;
        current = null;
        VoicePort.use(null);
        SharedWorld.left(server);
        world.sharing.hostedWorld(0);
        world.sharing.close();
    }

    /** The world is open to the local network now. By the host, unless {@link #openedByUs} says so after it. */
    public static void published(MinecraftServer server) {
        WorldSide world = of(server);
        if (world == null) return;
        world.openedByUs = false;
        if (world.wanted) world.share();
    }

    /** Whether a world with co-hosts is hosted here: its players come in through the same port, so it stays open. */
    public static boolean staysOpen(MinecraftServer server) {
        WorldSide world = of(server);
        return world != null && world.sharing.hostsWorld();
    }

    /** The game is about to close the world to the local network. It may fail, or still let somebody in. */
    public static void unpublishing(MinecraftServer server) {
        WorldSide world = of(server);
        if (world != null) world.unshare();
    }

    /** The world is closed to the local network now. */
    public static void unpublished(MinecraftServer server) {
        WorldSide world = of(server);
        if (world != null) world.openedByUs = false;
    }

    /** Called by the server every tick. */
    public static void tick(MinecraftServer server) {
        SharedWorld.tick(server);
        WorldSide world = of(server);
        if (world == null || world.ticks++ % 10 != 0) return;
        // Also who was still on their way in as the host went offline.
        if (world.isClosed()) world.sendGuestsOut("join.closed", world.pages().poweredBy());
        world.look();
        if (world.strict && !world.isStrict()) {
            world.strict = false;
            world.sendPermissions();
        }
    }

    /** The screens draw this; they may not look at the server's own lists. */
    private void look() {
        List<Guest> now = new ArrayList<>();
        boolean elsewhere = false;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (Game.isOwner(server, player)) {
                hostHasCommands = Game.hasCommands(player);
                elsewhere = !isHere(player);
                continue;
            }
            Person person = new Person(player.getUUID(), Game.name(player.getGameProfile()));
            now.add(new Guest(person, Game.ping(player), mayUseCommands.contains(person.id())));
        }
        guests = List.copyOf(now);
        hostElsewhere = elsewhere;
    }

    /**
     * Whether the rules for the internet hold: while shared, and then as long as the core takes to let
     * the last players go.
     */
    boolean isStrict() {
        return sharing.isShared() || strict && System.nanoTime() - strictUntil < 0;
    }

    public Sharing sharing() {
        return sharing;
    }

    /** Who did not get in. */
    public Tries tries() {
        return tries;
    }

    public State state() {
        return sharing.state();
    }

    /** Where people go for what is online here: the hosted shared world's, or this computer's game's. */
    public Pages pages() {
        if (SharedWorld.hosts(server)) {
            Worlds worlds = Local.worldsIfMade();
            String id = worlds.status().world();
            for (Worlds.World one : worlds.list()) if (one.id().equals(id)) return one.pages();
        }
        return sharing.pages();
    }

    public List<Guest> guests() {
        return guests;
    }

    /** Without commands in this world there is nothing to give. */
    public boolean canGiveCommands() {
        return hostHasCommands;
    }

    /** What the host chose on the Open to LAN screen. It counts when that screen opens the world. */
    public boolean wanted() {
        return wanted;
    }

    public void want(boolean on) {
        wanted = on;
    }

    /** Why this world can't go online, or empty. */
    public String refusal() {
        return refusal;
    }

    public boolean isPublished() {
        return server.isPublished();
    }

    /** Whether we opened the world to the network: then it is open for friends, and no longer than that. */
    public boolean openedByUs() {
        return openedByUs;
    }

    public void openedByUs(boolean us) {
        openedByUs = us;
    }

    /** Whether nobody may join now, though the game may still listen: it can't stop before 26.2. */
    boolean isClosed() {
        return openedByUs && !sharing.isShared();
    }

    public void share() {
        share(server.getPort());
    }

    /**
     * Online on this port of the game. It may open just after: then nobody comes in before our door is there.
     *
     * @return false if this world is refused, as {@link #refusal} says
     */
    public boolean share(int port) {
        if (sharing.isShared()) return true;
        refusal = whyNot();
        if (refusal.isEmpty()) {
            sharing.open(port);
            server.execute(this::sendPermissions);
        }
        watcher.accept(this);
        return refusal.isEmpty();
    }

    /**
     * The shared world hosted here goes on as this world, online at the same address if it may be, with
     * whom the world's lists kept out still kept out.
     */
    public void becameGame() {
        wanted = true;
        refusal = whyNot();
        sharing.worldBecameGame(refusal.isEmpty() ? server.getPort() : 0);
        server.execute(this::sendPermissions);
        watcher.accept(this);
    }

    /** Why this world can't take players from the internet, or empty. Shared worlds hold to it too. */
    public String whyNot() {
        return !server.usesAuthentication() ? Words.get("refuse.accounts")
                : !Hooks.canShareWorld() ? Words.get("refuse.login")
                : !sharing.people().readable() ? Words.get("refuse.people") : "";
    }

    public MinecraftServer server() {
        return server;
    }

    public void unshare() {
        if (!sharing.isShared()) return;
        strictUntil = System.nanoTime() + LET_GO_NANOS;
        strict = true;
        sharing.close();
        tries.clear();
        server.execute(this::sendPermissions);
        watcher.accept(this);
    }

    /** Null: the game decides, as without us. */
    public static Boolean commandsFor(MinecraftServer server, UUID id, String name) {
        WorldSide world = of(server);
        if (world == null || !world.isStrict() || Game.isOwner(server, id, name)) return null;
        return world.mayUseCommands.contains(id);
    }

    public void allowCommands(UUID id, boolean on) {
        if (on) mayUseCommands.add(id);
        else mayUseCommands.remove(id);
        server.execute(() -> {
            sendPermissions();
            look();
        });
    }

    private void sendPermissions() {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            server.getPlayerList().sendPlayerPermissionLevel(player);
        }
    }

    /**
     * Everyone but the host, wherever they play from. On the server's thread. The game does this itself as it
     * closes a world to the local network, which it can't before 26.2, and which we don't ask for while the
     * host plays from another computer.
     */
    private void sendGuestsOut(String why, boolean poweredBy) {
        try {
            for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
                if (!Game.isOwner(server, player)) Game.closed(player, poweredBy, why);
            }
        } catch (RuntimeException e) {
            // The world may be stopping after a crash: the game still has to save it, and puts them out itself.
            Mod.warn("Players could not be told that the world closed ({}).", e.getClass().getSimpleName());
        }
    }

    // The host plays from another computer, with the same account.

    public static void onHostMoves(Consumer<WorldSide> stepOut) {
        steps = stepOut;
    }

    /** Whether Minecraft is asked about this player though they may have the host's name. Any thread. */
    public static boolean asks(MinecraftServer server, Connection connection) {
        WorldSide world = of(server);
        return world != null && !connection.isMemoryConnection() && (world.sharing.isShared() || world.away);
    }

    boolean isHost(UUID id) {
        //? if >=1.19 {
        return server.getSingleplayerProfile() != null && id.equals(Game.id(server.getSingleplayerProfile()));
        //?} else {
        /*// This one knows the host by name alone.
        return false;
        *///?}
    }

    /**
     * Lets the host in once they are out, and so saved, where they played until now. The game itself
     * refuses a host who is still in the world.
     */
    Answer hostJoins(Connection connection, UUID id) {
        ServerPlayer old = server.getPlayerList().getPlayer(id);
        if (old == null) {
            moving = null;
            return Answer.ENTER;
        }
        if (moving != connection) {
            moving = connection;
            movingSince = System.nanoTime();
            askedToStepOut = movingSince - ASK_NANOS;
            if (!isHere(old)) Game.kick(old, "join.moved");
        } else if (System.nanoTime() - movingSince > MOVE_NANOS) {
            moving = null;
            return Answer.NOT_YET;
        }
        // Again and again: the game here may be busy, or still on its way into the world.
        long now = System.nanoTime();
        if (isHere(old) && now - askedToStepOut >= ASK_NANOS) {
            askedToStepOut = now;
            stepOutUntil = now + 2 * ASK_NANOS;
            steps.accept(this);
        }
        return Answer.WAIT;
    }

    /** Whether the host still waits at the door: a game that was busy for long steps out for nobody. */
    public boolean isStepOutWanted() {
        return stepOutUntil - System.nanoTime() > 0;
    }

    /** The host gets into their own world though it is full: friends may have taken the place meanwhile. */
    public static boolean hasPlace(MinecraftServer server, UUID id) {
        WorldSide world = of(server);
        return world != null && world.isHost(id);
    }

    private boolean playsHere(UUID id) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        return player != null && isHere(player);
    }

    private static boolean isHere(ServerPlayer player) {
        return !((Object) player.connection instanceof Here one) || one.overlobby$here();
    }

    /** This computer's game leaves the world now, which goes on. */
    public void stepsOut() {
        away = true;
    }

    /** Whether the world runs here without this computer's game in it. */
    public boolean isAway() {
        return away;
    }

    /** Whether the host is in the world, from another computer. */
    public boolean isHostElsewhere() {
        return hostElsewhere;
    }

    /** Whether the world goes on when a host with this connection leaves. */
    public static boolean goesOnWithout(MinecraftServer server, Connection connection) {
        WorldSide world = of(server);
        return world != null && (world.away || !connection.isMemoryConnection());
    }

    public static boolean hostHasPlayed(MinecraftServer server, UUID id) {
        WorldSide world = of(server);
        return world != null && world.hostPlayed && world.isHost(id);
    }

    public static void came(MinecraftServer server, Connection connection, ServerPlayer player) {
        WorldSide world = of(server);
        if (world == null) return;
        if (world.isHost(player.getUUID())) {
            world.hostPlayed = true;
            if (connection.isMemoryConnection()) world.away = false;
        } else if (!connection.isMemoryConnection()) {
            world.tries.clear();
        }
        world.look();
    }

    public static void went(MinecraftServer server) {
        WorldSide world = of(server);
        if (world != null) world.look();
    }

    /** Out of the world. A shared world that is hosted keeps it: they ask again at every host. */
    public void remove(Person person) {
        mayUseCommands.remove(person.id());
        sharing.door().remove(person);
        kick(person.id(), "join.removed");
    }

    /** Kept on this computer, or with the shared world that is hosted. */
    public void block(Person person) {
        mayUseCommands.remove(person.id());
        sharing.door().block(person);
        kick(person.id(), "join.blocked");
    }

    private void kick(UUID id, String why) {
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null && !Game.isOwner(server, player)) Game.kick(player, why);
            look();
        });
    }
}
