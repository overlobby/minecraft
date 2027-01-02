package com.overlobby.shared;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.Local;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.Setup;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Overlobby.Use;
import com.overlobby.core.Worlds;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The game side's one way to the core. Everything here may be called from the game thread and
 * returns at once. The core is made on the first use, so nothing goes online before someone asks.
 */
public final class Sharing {
    /**
     * Makes the core. The tests in the real game replace it with one that has no network, from a mod
     * of their own (mod/src/smoke) that is never shipped. No setting or file changes it.
     */
    public static Function<Setup, Overlobby> factory = Overlobby::create;

    private static final State CLOSED =
            new State(Phase.CLOSED, Problem.NONE, "", 0, "", List.of(), "", List.of(), "");

    private final Setup setup;
    private final People people;
    private final Door door;
    private final Settings settings;
    private final Consumer<State> listener;
    private volatile State state = CLOSED;
    private volatile int port;
    /** A shared world this computer hosts: the core puts it online by itself, but who may join is ours. */
    private volatile int hostedPort;
    private volatile Consumer<Overlobby> made = core -> {};
    /** What runs next to the game, by profile. */
    private final Map<String, Local> beside = new ConcurrentHashMap<>();
    private volatile Consumer<String> advice = key -> {};
    private volatile Overlobby core;
    private Nearby nearby;
    /** Undoes {@link Floodgate#tell}. */
    private Runnable floodgate;

    /** @param listener called on a thread of the core */
    public Sharing(Setup setup, Settings settings, Executor disk, Consumer<State> listener) {
        this.setup = setup;
        this.settings = settings;
        this.listener = listener;
        people = new People(setup.folder().resolve("players.txt"), disk);
        door = new Door(people, () -> System.nanoTime() / 1_000_000);
        door.ask(setup.kind() == Kind.WORLD && settings.ask());
    }

    /** Writes files one after another. Its thread ends when idle, and the game waits for it at the end. */
    public static Executor disk() {
        ThreadPoolExecutor disk = new ThreadPoolExecutor(
                1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> new Thread(task, "Overlobby files"));
        disk.allowCoreThreadTimeOut(true);
        return disk;
    }

    public synchronized void open(int gamePort) {
        port = gamePort;
        core().open(gamePort);
        if (nearby != null) nearby.stop();
        nearby = new Nearby(Path.of("").toAbsolutePath(), setup.kind() == Kind.SERVER, gamePort, this::beside, key -> advice.accept(key));
        nearby.start();
        if (floodgate == null && setup.kind() == Kind.SERVER) floodgate = Floodgate.tell(this::player);
    }

    /** @param to hears why Bedrock players can't join, as the key of a text; empty once they can */
    void advice(Consumer<String> to) {
        advice = to;
    }

    public synchronized void close() {
        if (port == 0) return;
        port = 0;
        door.clear();
        if (nearby != null) nearby.stop();
        core().closeGame();
    }

    /** Whether the host wants the game online, or hosts a shared world. {@link #state} says whether it is. */
    public boolean isShared() {
        return port != 0 || hostedPort != 0;
    }

    /** Whether a shared world is hosted here. {@link State#phase} is not about it. */
    public boolean hostsWorld() {
        return hostedPort != 0;
    }

    /** Whether the game is wanted online as any world; a shared world is online as the world it is. */
    public boolean gameOnline() {
        return port != 0;
    }

    /** The shared world on this port is hosted here (0: no longer). The door checks who joins it. */
    public synchronized void hostedWorld(int gamePort) {
        hostedPort = gamePort;
        Worlds worlds = worldsIfMade();
        door.world(gamePort == 0 || worlds == null ? null : WorldAccess.of(worlds));
        if (gamePort == 0 && port == 0) door.clear();
    }

    /**
     * As {@link #hostedWorld}, for the world open here that sharing was turned on for: it keeps the game's
     * address, so whom this computer's "Ask to join" kept asking still asks.
     */
    public synchronized void hostedWorldOpenHere(int gamePort) {
        hostedWorld(gamePort);
        door.becameWorld();
    }

    /**
     * The hosted world stays open here as any world, at the same address (sharing was turned off): it
     * keeps out whom the world's lists did, and is online as the game on {@code gamePort} (0: not) before
     * it is no longer online as the world, so the door is never left unchecked.
     */
    public synchronized void worldBecameGame(int gamePort) {
        Boolean on = door.becameGame();
        if (on != null) settings.ask(on);
        if (gamePort > 0 && port == 0) open(gamePort);
        hostedWorld(0);
    }

    /** Shared worlds. Makes the core: call it only when the person asked for something of them. */
    public synchronized Worlds worlds() {
        return core().worlds();
    }

    /** As the core knows it; what is built in until it is made. */
    public Overlobby.Offer offer() {
        Overlobby now = core;
        return now == null ? Overlobby.Offer.BUILT_IN : now.offer();
    }

    /** Of this computer's own game, as the core knows them. */
    public Overlobby.Pages pages() {
        Overlobby now = core;
        return now == null ? Overlobby.Pages.NONE : now.pages();
    }

    /** Null until the core is made. */
    public Worlds worldsIfMade() {
        Overlobby now = core;
        return now == null ? null : now.worlds();
    }

    /** Called with the core as soon as it is made, before anything else uses it. */
    public void whenMade(Consumer<Overlobby> then) {
        made = then;
    }

    public void stop() {
        stop(0);
    }

    /** @param waitMs how long to wait for the last of it, for a plugin whose classes are about to go */
    public synchronized void stop(long waitMs) {
        port = 0;
        hostedPort = 0;
        door.world(null);
        door.clear();
        if (nearby != null) nearby.stop();
        if (floodgate != null) floodgate.run();
        floodgate = null;
        if (core != null) {
            core.close();
            try {
                if (waitMs > 0) core.awaitClosed(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        core = null;
        state = CLOSED;
    }

    public void signIn(Consumer<URI> opener) {
        signIn(opener, () -> {}, false);
    }

    /**
     * @param failed      no link came; on the core's thread
     * @param thenDiscord the website goes on to posting this game in Discord
     */
    public synchronized void signIn(Consumer<URI> opener, Runnable failed, boolean thenDiscord) {
        core().signIn(link -> {
            // Only ever a web page, whatever was sent to us.
            if ("https".equals(link.getScheme())) opener.accept(link);
        }, failed, thenDiscord);
    }

    /** As {@link Overlobby#report}; makes the core. */
    public synchronized void report(Overlobby.Report report, Consumer<String> sent) {
        core().report(report, sent);
    }

    public synchronized void chooseLocation(String site) {
        core().chooseLocation(site);
    }

    /** Something runs next to the game, here; null: no longer. */
    synchronized void beside(String profile, Local where) {
        if (where == null) beside.remove(profile);
        else beside.put(profile, where);
        if (core != null) core.beside(profile, where);
    }

    /** Whether {@code profile} runs next to the game. */
    public boolean has(String profile) {
        return beside.containsKey(profile);
    }

    public State state() {
        return state;
    }

    /** The name of the location in use, or empty. */
    public String locationInUse() {
        for (Overlobby.Location location : state.locations()) {
            if (location.use() == Use.IN_USE) return Words.clean(location.name(), 40);
        }
        return "";
    }

    /** Where a player of a server comes from, by what the game sees as their address. */
    public Optional<InetSocketAddress> player(InetSocketAddress seen) {
        Overlobby now = core;
        return now == null ? Optional.empty() : now.player(seen);
    }

    /** The door did not let somebody in who came through us. */
    public void turnedAway(Door.Answer answer) {
        Overlobby now = core;
        if (now != null && answer.why != null) now.turnedAway(answer.why);
    }

    /** See {@link Overlobby#left}. */
    public void left(InetSocketAddress seen, Overlobby.Stage at, String text) {
        Overlobby now = core;
        if (now != null) now.left(seen, at, text);
    }

    /** Where this game's own files are. */
    public Path folder() {
        return setup.folder();
    }

    public People people() {
        return people;
    }

    public Door door() {
        return door;
    }

    /** "Ask to join": the hosted shared world's own, or this computer's. */
    public void ask(boolean on) {
        WorldAccess world = door.world();
        if (world != null) {
            world.ask(on);
            return;
        }
        door.ask(on);
        settings.ask(on);
    }

    /** Whether this world goes online as it is opened: a friend joined it, and the host didn't go offline since. */
    public boolean goesOnline(String world) {
        return settings.online(world);
    }

    public void goesOnline(String world, boolean on) {
        settings.online(world, on);
    }

    /** Whether the host was told where to find Friends, which happens once. */
    public boolean tipSeen() {
        return settings.tipSeen();
    }

    public void sawTip() {
        settings.sawTip();
    }

    private Overlobby core() {
        if (core == null) {
            core = factory.apply(setup);
            made.accept(core);
            beside.forEach(core::beside);
            core.onChange(next -> {
                state = next;
                listener.accept(next);
            });
        }
        return core;
    }
}
