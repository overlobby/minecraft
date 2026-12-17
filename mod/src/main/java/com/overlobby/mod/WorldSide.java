package com.overlobby.mod;

import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.State;
import com.overlobby.shared.Folders;
import com.overlobby.shared.Person;
import com.overlobby.shared.Settings;
import com.overlobby.shared.Sharing;
import com.overlobby.shared.VoicePort;
import com.overlobby.shared.Words;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The world that is played on this computer, from loading it until leaving it. */
public final class WorldSide {
    /** Someone in the world besides the host. */
    public record Guest(Person person, int pingMs, boolean commands) {}

    /** The core ends the last connection 30 seconds after going offline. */
    private static final long LET_GO_NANOS = 45_000_000_000L;

    private static volatile WorldSide current;
    /** The screens listen here. Called on a thread of the core. */
    private static volatile Consumer<WorldSide> watcher = world -> {};

    private final MinecraftServer server;
    private final Sharing sharing;
    private final Set<UUID> mayUseCommands = ConcurrentHashMap.newKeySet();
    private volatile List<Guest> guests = List.of();
    private volatile boolean hostHasCommands;
    private volatile boolean wanted;
    private volatile String refusal = "";
    /** Until then those who came over the internet may still be here, in System.nanoTime(). */
    private volatile long strictUntil;
    private volatile boolean strict;
    private int ticks;

    private WorldSide(MinecraftServer server) {
        this.server = server;
        Path folder = Folders.perUser();
        Executor disk = Sharing.disk();
        Settings settings = new Settings(folder.resolve("settings.properties"), disk, false);
        sharing = new Sharing(Mod.setup(Kind.WORLD, folder), settings, disk, state -> watcher.accept(this));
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
        VoicePort.use(world.sharing);
        current = world;
    }

    public static void left(MinecraftServer server) {
        WorldSide world = of(server);
        if (world == null) return;
        current = null;
        VoicePort.use(null);
        world.sharing.stop();
    }

    /** The world is open to the local network now. */
    public static void published(MinecraftServer server) {
        WorldSide world = of(server);
        if (world != null && world.wanted) world.share();
    }

    public static void unpublished(MinecraftServer server) {
        WorldSide world = of(server);
        if (world != null) world.unshare();
    }

    /** Called by the server every tick. */
    public static void tick(MinecraftServer server) {
        WorldSide world = of(server);
        if (world == null || world.ticks++ % 10 != 0) return;
        world.look();
        if (world.strict && !world.isStrict()) {
            world.strict = false;
            world.sendPermissions();
        }
    }

    /** The screens draw this; they may not look at the server's own lists. */
    private void look() {
        List<Guest> now = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (Game.isOwner(server, player)) {
                hostHasCommands = Game.hasCommands(player);
                continue;
            }
            Person person = new Person(player.getUUID(), Game.name(player.getGameProfile()));
            now.add(new Guest(person, Game.ping(player), mayUseCommands.contains(person.id())));
        }
        guests = List.copyOf(now);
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

    public State state() {
        return sharing.state();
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

    public void share() {
        if (sharing.isShared()) return;
        refusal = !server.usesAuthentication() ? Words.get("refuse.accounts")
                : !Hooks.canShareWorld() ? Words.get("refuse.login")
                : !sharing.people().readable() ? Words.get("refuse.people") : "";
        if (refusal.isEmpty()) {
            sharing.open(server.getPort());
            server.execute(this::sendPermissions);
        }
        watcher.accept(this);
    }

    public void unshare() {
        if (!sharing.isShared()) return;
        strictUntil = System.nanoTime() + LET_GO_NANOS;
        strict = true;
        sharing.close();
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

    public void remove(UUID id) {
        kick(id, Words.get("join.removed"));
    }

    public void block(Person person) {
        mayUseCommands.remove(person.id());
        sharing.door().block(person);
        kick(person.id(), Words.get("join.blocked"));
    }

    private void kick(UUID id, String why) {
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null && !Game.isOwner(server, player)) Game.kick(player, why);
            look();
        });
    }
}
