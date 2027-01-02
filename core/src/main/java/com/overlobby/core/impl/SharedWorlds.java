package com.overlobby.core.impl;

import static com.overlobby.core.impl.WorldsContext.now;
import static com.overlobby.core.impl.WorldsContext.wall;

import com.overlobby.core.Overlobby;
import com.overlobby.core.WorldHooks;
import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * {@link Worlds}: drives the one world at a time that this computer hosts or plays in ({@link WorldSession}),
 * from the first read of its state to its end: the lock, saving, keeping a copy, taking over, and the status.
 * The list and the API's calls are {@link WorldList}'s, what is kept on disk {@link WorldMemory}'s, and the
 * website's requests and the host's rollbacks {@link WorldRequests}'.
 *
 * <p>Threads: one ("Overlobby worlds") owns every session field and the {@link LockMachine}; one
 * ("Overlobby world files") does what takes long with files and storage; the core's pool does the
 * small calls. Listeners are called on the core's thread for them.
 */
final class SharedWorlds implements Worlds {
    private static final long POLL = 250;
    private static final long WARM_EVERY = 60_000;
    private static final long WARM_LONGEST = 30 * 60_000;
    /** After a refusal that waiting may mend (a limit, the ceiling): no upload for this long. */
    private static final long REFUSED_WAIT = 10 * 60_000;
    /**
     * {@code /release} after {@code unavailable}, {@code rate_limited} or no answer: again after 5 s, doubling
     * to 60 (PROTOCOL 9.3), 135 s in all, so that a hand-over that did not happen is known before 10.5's 180 s.
     */
    static final int RELEASE_TRIES = 6;
    private static final long WARM_HINT_EVERY = 10_000;
    private static final int PLAYER_PORT = 25565;

    /** What the core does for a hosted world on its links (on its network thread). */
    interface Links {
        /** HOST on every link from now on; the world is at {@code address}. */
        void host(long game, byte[] permission, long term, String address);

        /** STATE for the hosted world: players get in or not; {@code port} where the game listens. */
        void door(boolean open, int port);

        void unhost();

        /** As {@link #unhost()}; {@code unhosted} runs once every location answered it, or gave up on it. */
        void unhost(Runnable unhosted);

        /**
         * Asks the API who we are again: a world turned off gives its game back, with its address and
         * what runs next to it (6.1).
         */
        void askAgain();

        /**
         * Asks the API who we are, if nobody did yet; {@code known} runs once it answered, or once asking
         * failed.
         */
        void whoAmI(Runnable known);

        /** A turn-on here was answered: the game that is gone is the world's, and no reason to make one. */
        void turnedOn();

        /** Whether any link is up. */
        boolean up();

        /** The locations of the signed list, for statements (11.2). */
        List<PopList.Pop> pops();

        /**
         * The list in use doesn't say where shared worlds are: a newer one is asked for now, at most once a
         * minute, as the list refreshes by itself only while the game is online.
         */
        default void newerList() {}
    }

    private final WorldsContext c;
    private final WorldMemory memory;
    private final WorldList worlds;
    final WorldRequests requests;
    /** Owns every session and its {@link LockMachine}. */
    private final ScheduledThreadPoolExecutor control;
    /** For what takes long with files and storage, one thing at a time. */
    final ThreadPoolExecutor io;
    private volatile Status status = Status.IDLE;
    private final List<Consumer<Status>> statusListeners = new CopyOnWriteArrayList<>();
    private volatile boolean closed;
    /** The world hosted or played in; written only on {@link #control}, read by {@link #ticked} on the game's thread. */
    private volatile WorldSession s;
    /** {@link #poll} four times a second while there is a session; null while there is none. Only on {@link #control}. */
    private volatile ScheduledFuture<?> polling;
    /**
     * Per world, how many sessions sent a claim for it. A request that outlives its session (a release,
     * {@code /done}, {@code /opened} going again) goes only until a later session asked for the lock: the
     * holder's own claim keeps the term, so the gate can't tell the two apart. A later session that ends
     * before it sends a claim stops none of them (PROTOCOL 9.3).
     */
    private final Map<String, Long> begun = new ConcurrentHashMap<>();
    /** How long a hook that saves may take to answer; shorter only in tests. */
    volatile long hookWithin = LockMachine.HOOK_WITHIN;
    /** How often the holder reads the state; shorter only in tests. */
    volatile long readEvery = LockMachine.READ_EVERY;
    /** The first wait before a call to the gate goes again (PROTOCOL 9.3); shorter only in tests. */
    volatile long retryFirst = LockMachine.RETRY_FIRST;
    /** From when (monotonic ms) "Quit anyway" is offered; MAX_VALUE: not. */
    private volatile long quitFrom = Long.MAX_VALUE;

    SharedWorlds(Overlobby.Log log, Executor work, Executor events, Path dir, Links links, Supplier<PopList> list,
            Supplier<Boolean> signedIn, boolean server) {
        c = new WorldsContext(log, work, events, dir, links, list);
        memory = new WorldMemory(log, dir);
        worlds = new WorldList(c, memory, signedIn, server, this::turnedOffHere);
        requests = new WorldRequests(c, memory, worlds, this);
        control = new ScheduledThreadPoolExecutor(1, r -> thread(r, "Overlobby worlds"));
        control.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        control.setRemoveOnCancelPolicy(true);
        io = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> thread(r, "Overlobby world files"));
        io.allowCoreThreadTimeOut(true);
        c.work.execute(worlds::loadList);
    }

    private static Thread thread(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    /** What the core read from its files; until then nothing is available. */
    void started(Keys.Pair identity, Http http, Api api, Settings settings) {
        c.started(identity, http, api, settings);
    }

    void close() {
        closed = true;
        control.execute(() -> {
            if (s != null && s.machine != null) s.machine.stop();
            s = null;
        });
        control.shutdown();
        io.shutdownNow();
    }

    /** Both within {@code ms} in all: the game waits on this as it closes. */
    void awaitClosed(long ms) throws InterruptedException {
        long end = System.nanoTime() + ms * 1_000_000;
        control.awaitTermination(ms, TimeUnit.MILLISECONDS);
        io.awaitTermination(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    void onControl(Runnable r) {
        if (closed) return;
        try {
            control.execute(() -> {
                try {
                    r.run();
                } catch (RuntimeException e) {
                    StackTraceElement[] at = e.getStackTrace();
                    c.log.warn("Unexpected " + e.getClass().getSimpleName() + (at.length > 0 ? " at " + at[0] : ""));
                }
            });
        } catch (RejectedExecutionException e) {
            // Closing.
        }
    }

    // The list and the API's calls (WorldList), who may join (WorldRequests).

    @Override public Availability availability() { return worlds.availability(); }
    @Override public void refresh(UUID minecraft) { worlds.refresh(minecraft); }
    @Override public List<World> list() { return worlds.list(); }
    @Override public World worldAt(String address) { return worlds.worldAt(address); }
    @Override public void onList(Consumer<List<World>> listener) { worlds.onList(listener); }
    @Override public void share(Path folder, String name, ModList mods, Consumer<Answer<World>> then) { worlds.share(folder, name, mods, then); }
    @Override public void accept(String codeOrLink, Consumer<Answer<World>> then) { worlds.accept(codeOrLink, then); }
    @Override public void people(String world, Consumer<Answer<People>> then) { worlds.people(world, then); }
    @Override public void invite(String world, UUID player, Consumer<Answer<InviteLink>> then) { worlds.invite(world, player, then); }
    @Override public void cancelInvite(String world, String invite, Consumer<Answer<Boolean>> then) { worlds.cancelInvite(world, invite, then); }
    @Override public void remove(String world, String member, Consumer<Answer<World>> then) { worlds.remove(world, member, then); }
    @Override public void passOwnership(String world, String member, Consumer<Answer<World>> then) { worlds.passOwnership(world, member, then); }
    @Override public void settings(String world, Integer forcedSaveS, Boolean discord, Consumer<Answer<World>> then) {
        worlds.settings(world, forcedSaveS, discord, then);
    }
    @Override public void setMods(String world, ModList mods, Consumer<Answer<World>> then) { worlds.setMods(world, mods, then); }
    @Override public void marks(String world, Consumer<Answer<List<Mark>>> then) { worlds.marks(world, then); }
    @Override public void mods(String world, Consumer<Answer<ModList>> then) { worlds.mods(world, then); }
    @Override public void off(String world, Consumer<Answer<World>> then) { worlds.off(world, then); }
    @Override public void on(String world, Consumer<Answer<World>> then) { worlds.on(world, then); }
    @Override public void access(String world, Consumer<Answer<Access>> then) { worlds.access(world, then); }
    @Override public void changeAccess(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
        requests.changeAccess(player, list, add, then);
    }
    @Override public void askToJoin(boolean on, Consumer<Answer<Access>> then) { requests.askToJoin(on, then); }
    @Override public void matchMods(ModList world, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        worlds.matchMods(world, ours, modsFolder, then);
    }

    @Override public void takeMods(List<Mod> wanted, List<Path> files, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        worlds.takeMods(wanted, files, ours, modsFolder, then);
    }

    @Override public void pictures(List<Mod> mods, Consumer<Answer<Map<String, byte[]>>> then) {
        worlds.pictures(mods, then);
    }

    /** See {@link WorldList#turningOn}. */
    boolean turningOn() {
        return worlds.turningOn();
    }

    void whenTurnedOn(Runnable r) {
        worlds.whenTurnedOn(r);
    }

    boolean turnedOnAt(String address) {
        return worlds.turnedOnAt(address);
    }

    void turnOnOver() {
        worlds.turnOnOver();
    }

    /**
     * A world turned off from this game: its game may be this computer's again. When the world is open here as
     * its host, that is asked once the session has closed it and no location hosts it (LockMachine.Close); a
     * session that has not got that far ends without closing anything, and nothing of it waits.
     */
    private void turnedOffHere(String world) {
        onControl(() -> {
            WorldSession n = s;
            boolean closes = n != null && !n.ended && !n.playing && n.id.equals(world)
                    && n.machine != null && LockMachine.HOLDING.contains(n.machine.phase());
            if (!closes) c.links.askAgain();
        });
    }

    @Override
    public void hooks(WorldHooks hooks) {
        c.hooks = Objects.requireNonNull(hooks);
        if (!availability().available() && availability().why() == Unavailable.MISSING_HOOKS) {
            c.log.info("Shared worlds are off: this version of the game lacks " + availability().missing());
        }
    }

    // Sessions.

    @Override
    public void cancel() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.ended || n.playing) return;
            if (n.machine == null) {
                end(n, Ended.QUIT, "");
            } else if (n.machine.cancellable()) {
                run(n, n.machine.quit("", now()));
            }
        });
    }

    @Override
    public void host(String world, Path folder, ModList mods) {
        host(world, folder, mods, false);
    }

    @Override
    public void hostOpen(String world, Path folder, ModList mods) {
        host(world, folder, mods, true);
    }

    private void host(String world, Path folder, ModList mods, boolean openHere) {
        onControl(() -> {
            if (!availability().available() || s != null && !s.ended && !s.playing) return;
            World w = worlds.find(world);
            WorldSession n = new WorldSession(world, folder, mods, false, w == null ? "" : w.address());
            n.openHere = openHere;
            setSession(n);
            begin(n, LockMachine.Mode.HOST);
        });
    }

    /** Reads the state, checks the mods and the copy, then starts the machine. */
    private void begin(WorldSession n, LockMachine.Mode mode) {
        n.phase = Phase.PREPARING;
        publish();
        io.execute(() -> {
            try {
                Gate g = c.gate();
                WorldState.State st = WorldState.State.read(g.get(n.id, ""));
                if (st == null || st.you() == null) throw new IOException("the gate's answer makes no sense");
                ModCheck check = null;
                ModList list = n.mods;
                if (!st.modsHash().equals(n.mods.hash()) || !st.gameVersion().equals(n.mods.gameVersion())) {
                    ModList theirs = Mods.read(g.get(n.id, "/mods"));
                    check = theirs == null ? new ModCheck(false, true, true, List.of(), List.of(), null) : ModCheck.of(theirs, n.mods);
                    // The world's own, which may name another version of Fabric's loader or other player-side mods: it stays as it is.
                    if (check.same()) list = theirs;
                }
                Saver saver = new Saver(g, n.id, memory.worldDir(n.id));
                Fetch fetch = new Fetch(g, n.id, memory.worldDir(n.id).resolve("download"));
                // On a disk that is not there now: its world may hold what was not sent.
                if (Files.isSymbolicLink(n.folder) && !Files.exists(n.folder)) throw new IOException("the folder is a link to nowhere");
                // The saves' stand-in for a world that is not here yet, which could not be taken away.
                boolean standIn = Files.exists(n.folder.resolve(STAND_IN), LinkOption.NOFOLLOW_LINKS);
                boolean modsFit = check == null || check.same();
                if (modsFit && st.lock().whole() == null && (st.lock().deleted() == null || st.lock().deleted().pack() == null) && !n.openHere
                        && (standIn || !holdsWorld(n.folder))) {
                    // Its first upload was not finished, and the world is not here: only its computer can go on.
                    String newest = whoHasIt(st);
                    onControl(() -> end(n, Ended.FILES_DELETED, newest));
                    return;
                }
                if (!standIn) Copier.tidy(n.folder);
                // A point that landed though its answer was lost: the lock says so, and the pack counts as sent.
                saver.settle(st.lock());
                Properties kept = memory.remembered(n.id);
                // Packs made from another folder are never sent from this one, whose saves would then go over
                // them. What they hold stays in that folder, kept as a world of its own when it is opened.
                if (!WorldMemory.hostingIn(kept, n.folder) && saver.hasPending()) saver.dropPending();
                // The world open here goes on as it is, as a world shared the first time does: what was played
                // in it since its last upload is this computer's to send.
                if (n.openHere) memory.markHosting(n.id, n.folder);
                boolean dirty = n.openHere || WorldMemory.hostingIn(kept, n.folder);
                long ownTerm = WorldMemory.termOf(kept);
                boolean exists = Files.isDirectory(n.folder, LinkOption.NOFOLLOW_LINKS);
                // Our own download cut off inside a pack: no copy to go on from, and nobody's world to keep.
                boolean cutOff = !dirty && fetch.cutOff();
                // The folder is gone, or holds no world any more (deleted or moved by hand): nothing in it to
                // send, and no reason to delete the stored world. That is downloaded again.
                if (!n.openHere && !cutOff && st.lock().whole() != null && (standIn || !holdsWorld(n.folder))
                        && (dirty || saver.hasPending() || !saver.sent().head.isEmpty())) {
                    if (exists && !nothingIn(n.folder, standIn)) {
                        keep(n, saver);
                    } else {
                        // No copy any more, but which of its files are older than the stored ones stays known.
                        Manifest was = saver.sent().copy();
                        was.head = "";
                        saver.downloaded(was);
                        memory.unmarkHosting(n.id, n.folder);
                    }
                    dirty = false;
                    exists = Files.isDirectory(n.folder, LinkOption.NOFOLLOW_LINKS);
                }
                String head = exists && !cutOff ? saver.newest() : "";
                // A copy changed outside of us (opened by hand, say) is kept, never patched; so is a
                // world that was never a copy, when the gate has one to put in its place.
                boolean neverACopy = saver.sent().head.isEmpty() && !saver.hasPending() && st.lock().whole() != null;
                if (exists && !cutOff && ((!dirty && !isOurCopy(n.folder, saver)) || (neverACopy && !nothingIn(n.folder, standIn)))) {
                    if (n.openHere) {
                        onControl(() -> end(n, Ended.PLAYED_ELSEWHERE, ""));
                        return;
                    }
                    // What was not sent goes with the folder: nothing here is unsent any more.
                    keep(n, saver);
                    head = "";
                    dirty = false;
                }
                String h = head;
                boolean unsent = dirty || saver.hasPending();
                ModCheck differs = check == null || check.same() ? null : check;
                ModList worldMods = list;
                Access access = memory.readAccess(g, n.id);
                long copyAt = savedAt(n.folder);
                onControl(() -> {
                    n.access = access;
                    n.worldMods = worldMods;
                    n.copySavedAt = copyAt;
                    started(n, mode, st, saver, fetch, h, unsent, ownTerm, differs);
                });
            } catch (Gate.Refused e) {
                Ended why = e.code.equals("not_member") ? Ended.NOT_MEMBER : e.code.equals("not_found") ? Ended.NOT_SHARED : Ended.FAILED;
                onControl(() -> end(n, why, ""));
            } catch (IOException | RuntimeException e) {
                onControl(() -> end(n, Ended.FAILED, ""));
            }
        });
    }

    /** Who can go on with an upload that was not finished; "" for this member, at another computer. */
    private static String whoHasIt(WorldState.State st) {
        WorldState.Who h = st.lock().lastHost() != null ? st.lock().lastHost() : st.lock().holder();
        if (h != null) return h.member().equals(st.you().member()) ? "" : st.nameOf(h);
        for (WorldState.Member m : st.members()) if (m.role().equals("owner") && !m.member().equals(st.you().member())) return m.name();
        return "";
    }

    /** When the game last wrote the world in this folder (its level.dat), Unix seconds; 0: there is none. */
    private static long savedAt(Path folder) {
        try {
            Path level = folder.resolve(Scanner.LEVEL);
            if (!Files.isRegularFile(level, LinkOption.NOFOLLOW_LINKS)) return 0;
            return Math.max(0, Files.getLastModifiedTime(level, LinkOption.NOFOLLOW_LINKS).toMillis() / 1000);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** Whether the folder is still the copy the manifest says (level.dat without the host's player); true when it says nothing. */
    private boolean isOurCopy(Path folder, Saver saver) {
        if (saver.sent().head.isEmpty()) return true;
        WorldHooks h = c.hooks;
        return Copier.matches(folder, saver.sent(), h == null ? d -> d : h::withoutHostPlayer);
    }

    /** Whether there is a world to open: the game goes on from the spare when it was killed replacing level.dat. */
    private static boolean holdsWorld(Path folder) {
        return Files.isRegularFile(folder.resolve(Scanner.LEVEL), LinkOption.NOFOLLOW_LINKS)
                || Files.isRegularFile(folder.resolve(Scanner.LEVEL_OLD), LinkOption.NOFOLLOW_LINKS);
    }

    /** The mark of {@code WorldPlaceholder} in the saves. */
    static final String STAND_IN = Scanner.TEMP_PREFIX + "placeholder";

    /** Empty, but for the file the game locks a folder with as it tries to open it, and a stand-in's own two. */
    private static boolean nothingIn(Path folder, boolean standIn) throws IOException {
        try (var d = Files.newDirectoryStream(folder)) {
            for (Path p : d) {
                String name = p.getFileName().toString();
                if (!name.equals("session.lock") && !(standIn && (name.equals(STAND_IN) || name.equals(Scanner.LEVEL)))) return false;
            }
            return true;
        }
    }

    private void started(WorldSession n, LockMachine.Mode mode, WorldState.State st, Saver saver, Fetch fetch, String head, boolean unsent,
            long ownTerm, ModCheck check) {
        if (s != n || n.ended) return;
        n.last = st;
        n.saver = saver;
        n.fetch = fetch;
        n.member = st.you().member();
        n.owner = st.you().role().equals("owner");
        n.game = st.game();
        n.modCheck = check;
        if (check != null) {
            end(n, Ended.MODS_DIFFER, "");
            return;
        }
        n.machine = new LockMachine(c.ownKey(), n.member, n.owner);
        n.machine.hookWithin(hookWithin);
        n.machine.readEvery(readEvery);
        n.machine.copySavedAt(n.copySavedAt);
        n.clock = new SaveClock(now());
        n.clock.every(st.forcedSaveS());
        run(n, n.machine.start(mode, head, unsent, ownTerm, n.before(st), now(), wall()));
    }

    /**
     * What a location answered to HOST (PROTOCOL 12); called on the core's network thread. {@code taken}: that
     * location had answered 0 to this HOST's term before.
     */
    void hosting(int result, long term, boolean taken) {
        onControl(() -> {
            WorldSession n = s;
            // term is the highest the location knows (PROTOCOL 12): above ours for result 1, below ours for a
            // refusal (2, 3, 4) where it hosted an earlier term. Only a 0 for an earlier term is old news.
            if (n == null || n.machine == null || result == 0 && term > 0 && term < n.machine.term()) return;
            run(n, n.machine.hosting(result, taken, now()));
        });
    }

    void run(WorldSession n, List<LockMachine.Step> steps) {
        for (LockMachine.Step st : steps) step(n, st);
        publish();
    }

    private void step(WorldSession n, LockMachine.Step step) {
        if (s != n) return;
        LockMachine m = n.machine;
        if (n.openHere && (step instanceof LockMachine.Keep || step instanceof LockMachine.Prepare)) {
            // Somebody played it since: the folder the game has open is never moved or written over.
            end(n, Ended.PLAYED_ELSEWHERE, "");
            return;
        }
        if (step instanceof LockMachine.Read) {
            read(n);
        } else if (step instanceof LockMachine.Prepare p) {
            prepare(n, p.pack());
        } else if (step instanceof LockMachine.FetchStatement f) {
            statement(n, f.term());
        } else if (step instanceof LockMachine.Claim claim) {
            claim(n, claim);
        } else if (step instanceof LockMachine.Host h) {
            // The lock is ours: from here on the session closes the world before it touches the folder.
            n.wasOpenHere |= n.openHere;
            n.openHere = false;
            memory.markHosting(n.id, n.folder);
            // Whoever claims after this term held it since (PROTOCOL 10.4, coming back).
            if (h.term() > WorldMemory.termOf(memory.remembered(n.id))) memory.remember(n.id, "term", String.valueOf(h.term()));
            String address = n.last != null ? n.last.address() : n.address;
            c.links.host(n.game, h.permission(), h.term(), address);
        } else if (step instanceof LockMachine.Unhost) {
            c.links.unhost();
        } else if (step instanceof LockMachine.Open) {
            // The game leaves the world it played in for the one opened here.
            n.fromPlaying = false;
            // A folder kept aside took the mark with it: what is played from now on is unsent, in this one.
            memory.markHosting(n.id, n.folder);
            open(n);
        } else if (step instanceof LockMachine.Rewind r) {
            // The game has it open: rewound as any open world, once it is hosted.
            if (n.wasOpenHere) run(n, m.notRewound(now()));
            else requests.rewindBeforeOpen(n, r.keep());
        } else if (step instanceof LockMachine.Door d) {
            c.links.door(d.open(), n.port);
        } else if (step instanceof LockMachine.Opened o) {
            opened(n, o);
        } else if (step instanceof LockMachine.Save sv) {
            save(n, sv.last());
        } else if (step instanceof LockMachine.Release r) {
            release(n, r);
        } else if (step instanceof LockMachine.StandStill) {
            m.still();
            hook(WorldHooks::standStill);
        } else if (step instanceof LockMachine.Resume) {
            // The last save stopped the game's saving and nothing turned it on again: the world goes on here.
            // Its release wrote that nothing is unsent; what is played from now on is, until it is sent.
            memory.markHosting(n.id, n.folder);
            // The lock may have been nobody's meanwhile, and the lists the website's to change.
            requests.refreshAccess(n);
            hook(WorldHooks::resumeSaving);
            hook(WorldHooks::resume);
        } else if (step instanceof LockMachine.MoveAway) {
            moveAway(n);
        } else if (step instanceof LockMachine.TellYours t) {
            tellYours(n, t.member(), t.term());
        } else if (step instanceof LockMachine.Close close) {
            n.hostName = close.name();
            CompletableFuture<Boolean> closed = new CompletableFuture<>();
            n.closing = closed;
            hook(h -> h.close(close.why(), close.name(), () -> closed.complete(true)));
            if (c.hooks == null) closed.complete(true);
            // Turned off: hosted no more once the game has closed it, or put it online as any world. Only while
            // no later session began: that one's links are its own. Who this computer is, and so its game's
            // address and extras, is asked again only once no location hosts the world: an answer before
            // that could take the links the UNHOST still goes on.
            if (close.why() == Closing.NOT_SHARED) {
                AtomicBoolean once = new AtomicBoolean();
                Runnable unhost = () -> onControl(() -> {
                    if (s == n && once.compareAndSet(false, true)) c.links.unhost(c.links::askAgain);
                });
                closed.thenRun(unhost);
                later(LockMachine.HOOK_WITHIN, unhost);
            }
            c.links.door(false, n.port);
        } else if (step instanceof LockMachine.Keep) {
            CompletableFuture<Boolean> closing = n.closing;
            io.execute(() -> {
                try {
                    // The game may still write the world while it closes: the folder moves only after.
                    if (closing != null) closing.get(LockMachine.HOOK_WITHIN, TimeUnit.MILLISECONDS);
                    keep(n, n.saver);
                } catch (Exception e) {
                    n.keepFailed = true;
                    c.log.warn("What was not sent could not be kept as a copy (" + e.getClass().getSimpleName() + ").");
                }
                onControl(this::publish);
            });
        } else if (step instanceof LockMachine.Ask a) {
            n.question = a.question();
        } else if (step instanceof LockMachine.End e) {
            end(n, e.why(), e.name());
        }
    }

    /** Runs on {@link #control} after {@code ms}. */
    void later(long ms, Runnable r) {
        if (closed) return;
        try {
            control.schedule(() -> {
                try {
                    r.run();
                } catch (RuntimeException e) {
                    c.log.warn("Unexpected " + e.getClass().getSimpleName());
                }
            }, ms, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Closing.
        }
    }

    void hook(Consumer<WorldHooks> call) {
        WorldHooks h = c.hooks;
        if (h == null) return;
        try {
            call.accept(h);
        } catch (RuntimeException e) {
            c.log.warn("A hook of the game failed: " + e.getClass().getSimpleName());
        }
    }

    /** Moves the folder aside as a world of its own, with what was not sent. On {@link #io}. */
    private void keep(WorldSession n, Saver saver) throws IOException {
        if (!Files.exists(n.folder, LinkOption.NOFOLLOW_LINKS)) return;
        Path to = Copier.aside(n.folder, n.folder);
        saver.dropPending();
        saver.downloaded(new Manifest());
        memory.unmarkHosting(n.id, n.folder);
        String name = to.getFileName().toString();
        onControl(() -> n.kept = name);
        c.log.info("What was not sent of a shared world is kept as a world of its own.");
    }

    private void read(WorldSession n) {
        c.work.execute(() -> {
            try {
                WorldState.State st = WorldState.State.read(c.gate().get(n.id, ""));
                if (st == null) throw new IOException("the gate's answer makes no sense");
                onControl(() -> {
                    if (s != n || n.machine == null) return;
                    // A read that crossed a save's answer must not take the lock back.
                    if (n.last == null || st.lock().rev() >= n.last.lock().rev() || st.lock().term() != n.last.lock().term()) n.last = st;
                    n.clock.every(st.forcedSaveS());
                    if (st.sizeLimit() != n.blockedLimit && n.blockedCode.equals("too_large")) n.blockedUntil = 0;
                    n.machine.found(n.next());
                    if (n.machine.cancellable()) n.machine.ownTerm(WorldMemory.termOf(memory.remembered(n.id)));
                    run(n, n.machine.state(st, now()));
                    requests.handle(n, st.requests());
                });
            } catch (Gate.Refused e) {
                onControl(() -> {
                    if (s != n || n.machine == null) return;
                    // Removed: the gate answers this key no more (PROTOCOL 9.1).
                    if (e.code.equals("not_member")) run(n, n.machine.removed());
                    else run(n, n.machine.failed(now()));
                });
            } catch (IOException e) {
                onControl(() -> {
                    if (s == n && n.machine != null) run(n, n.machine.failed(now()));
                });
            }
        });
    }

    private void prepare(WorldSession n, String pack) {
        n.phase = Phase.PREPARING;
        WorldState.State st = n.last;
        long limit = st == null ? 0 : st.copyLimit();
        io.execute(() -> {
            try {
                if (n.keepFailed) throw new IOException("what was not sent is still in the folder");
                Manifest m = n.fetch.bringTo(n.folder, n.saver.sent(), pack, st, limit, (done, total) -> onControl(() -> {
                    n.progress = new Progress(done, total);
                    publish();
                }), n.saver::downloaded);
                n.saver.downloaded(m);
                onControl(() -> {
                    n.progress = Progress.NONE;
                    if (s == n && n.machine != null) run(n, n.machine.prepared(pack, now()));
                });
            } catch (IOException | Bytes.Malformed e) {
                c.log.warn("The world could not be brought up to date (" + e.getClass().getSimpleName() + ").");
                onControl(() -> {
                    n.progress = Progress.NONE;
                    if (s == n && n.machine != null) run(n, n.machine.prepareFailed(now()));
                });
            }
        });
    }

    /**
     * Asks up to 4 locations, shuffled, for a statement that the host is gone (PROTOCOL 11.2). One whose
     * statement the gate refused goes last, so that another is asked (a location whose key the gate
     * doesn't have yet); one that can't tell, or can't be reached, passes the question on.
     */
    private void statement(WorldSession n, long term) {
        List<PopList.Pop> pops = new ArrayList<>(c.links.pops());
        pops.removeIf(p -> !p.usable());
        Collections.shuffle(pops);
        Set<Integer> refused = Set.copyOf(n.refusedPops);
        pops.sort((a, b) -> Boolean.compare(refused.contains(a.id()), refused.contains(b.id())));
        c.work.execute(() -> {
            long retry = 5_000;
            LockMachine.NoStatement why = LockMachine.NoStatement.UNSURE;
            for (PopList.Pop p : pops.subList(0, Math.min(4, pops.size()))) {
                try {
                    URI uri = URI.create("https://" + p.host() + ":" + p.port() + "/v1/worlds/" + n.id + "/gone?term=" + term);
                    Http.Answer a = c.http.send(uri, new Http.Request("GET", Map.of(), null, null, 0), 4096, null, 0);
                    if (a.status() == 200) {
                        Statements.Gone g = Statements.gone(a.body());
                        if (!Arrays.equals(g.world(), HexFormat.of().parseHex(n.id)) || g.term() != term) continue;
                        byte[] b = a.body();
                        onControl(() -> {
                            n.statementFrom = p.id();
                            if (s == n) run(n, n.machine.statement(b, now()));
                        });
                        return;
                    }
                    Object json = Json.parse(new String(a.body(), StandardCharsets.UTF_8));
                    String error = Fields.text(json, "error", 32);
                    if (error.equals("newer")) {
                        onControl(() -> {
                            if (s == n) run(n, n.machine.newerTerm(now()));
                        });
                        return;
                    }
                    if (error.equals("hosted")) {
                        why = LockMachine.NoStatement.HOSTED;
                        break;
                    }
                    if (error.equals("too_soon")) {
                        long r = Fields.number(json, "retry_in");
                        retry = r > 0 ? Math.min(r, 60) * 1000 : 5_000;
                        why = LockMachine.NoStatement.TOO_SOON;
                        break;
                    }
                    // unsure, unknown_world: ask another.
                } catch (IOException | Bytes.Malformed | RuntimeException e) {
                    // Another location may know.
                }
            }
            long r = retry;
            LockMachine.NoStatement w = why;
            onControl(() -> {
                if (s == n) run(n, n.machine.noStatement(r, w, now()));
            });
        });
    }

    private void claim(WorldSession n, LockMachine.Claim claim) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("rev", claim.rev());
        b.put("have", claim.have());
        b.put("mods_hash", n.worldMods.hash());
        b.put("game_version", n.worldMods.gameVersion());
        if (claim.gone() != null) b.put("gone", Base64.getEncoder().encodeToString(claim.gone()));
        if (claim.acceptLoss()) b.put("accept_loss", true);
        if (claim.acceptOlder()) b.put("accept_older", true);
        // Counted before the claim goes: once it reaches the gate it keeps the term, so what earlier sessions
        // still send at that term could give up this one's lock, whether or not its answer is in yet.
        if (n.begin == 0) n.begin = begun.merge(n.id, 1L, Long::sum);
        c.work.execute(() -> {
            try {
                Map<?, ?> a = c.gate().post(n.id, "/claim", b);
                WorldState.Lock lock = WorldState.Lock.read(Fields.map(a, "lock"));
                byte[] permission = Base64.getDecoder().decode(Fields.text(a, "permission", 400));
                if (lock == null) throw new IOException("the gate's answer makes no sense");
                Statements.check(Statements.permission(permission), n.id, lock.term(), c.identity.publicKey(), n.game);
                onControl(() -> {
                    if (s == n && !n.ended && n.machine.phase() == LockMachine.Phase.CLAIMING) {
                        if (n.last != null) n.last = n.last.withLock(lock);
                        run(n, n.machine.claimed(lock, permission, now()));
                    } else if (!lock.free()) {
                        memory.claimed(n.id, n.folder, lock.term());
                        // Quit or cancelled while the claim was on its way: nobody waits for this game.
                        c.work.execute(() -> giveBack(n, lock));
                    }
                });
            } catch (Gate.Refused e) {
                onControl(() -> {
                    // That location's statements are not taken (its key may be new to the gate): ask others first.
                    if (e.code.equals("bad_statement") && n.statementFrom >= 0 && n.refusedPops.size() < 64) n.refusedPops.add(n.statementFrom);
                    if (s == n) run(n, n.machine.refused(e.code, e.body, now()));
                });
            } catch (IOException | Bytes.Malformed | IllegalArgumentException e) {
                onControl(() -> {
                    if (s == n) run(n, n.machine.refused("offline", Map.of(), now()));
                });
            }
        });
    }

    /**
     * Gives up a lock this game claimed but no longer wants, with the tries of any release. If none
     * works the lock stays with this key, and a member takes over with a statement (PROTOCOL 10.4). On a worker.
     */
    private void giveBack(WorldSession n, WorldState.Lock lock) {
        releaseTries(n.id, n.begin, lock.rev(), lock.term(), false, null, retryFirst, RELEASE_TRIES, (a, refused) -> {});
    }

    /** Whether no later session of the world sent a claim since {@code session} (see {@link #begun}). Any thread. */
    boolean current(String id, long session) {
        return begun.getOrDefault(id, 0L) == session;
    }

    /** What may work if sent again later (PROTOCOL 9.3): the gate busy, too many requests, or no answer. */
    static boolean again(String code) {
        return code.equals("unavailable") || code.equals("rate_limited");
    }

    /** How long to wait before the next try: {@code wait}, or longer if the gate said so. */
    static long waitFor(long wait, Gate.Refused e) {
        return e == null ? wait : Math.max(wait, Math.min(e.retryIn(0), 60) * 1000);
    }

    /**
     * {@code /release}: after {@code unavailable}, {@code rate_limited} or no answer again after {@code wait},
     * doubling to 60 s, {@code tries} times in all; after a {@code conflict} at once, at the rev the gate has,
     * while the lock is still ours at that term. {@code then} gets the answer on {@link #control}, or null and
     * the code of a refusal that no try changes (null if it did not reach the gate). Nothing goes once a later
     * session of the world sent a claim: that claim keeps the term, so this release would give up its lock;
     * {@code then} is not called then. On a worker; it waits on none.
     */
    private void releaseTries(String id, long session, long rev, long term, boolean finished, String to, long wait, int tries,
            BiConsumer<Map<?, ?>, String> then) {
        long at = rev;
        Gate.Refused busy = null;
        for (int conflicts = 0; conflicts < 3; conflicts++) {
            if (!current(id, session)) return;
            Map<String, Object> b = Saver.body("rev", at, "term", term, "finished", finished);
            if (to != null) b.put("to", to);
            try {
                Map<?, ?> a = c.gate().post(id, "/release", b);
                onControl(() -> then.accept(a, null));
                return;
            } catch (Gate.Refused e) {
                if (e.code.equals("conflict")) {
                    WorldState.Lock now = WorldState.Lock.read(Fields.map(e.body, "lock"));
                    if (now == null || now.term() != term || now.free()) break;
                    at = now.rev();
                    continue;
                }
                if (!again(e.code)) {
                    onControl(() -> then.accept(null, e.code));
                    return;
                }
                busy = e;
            } catch (IOException | RuntimeException e) {
                busy = new Gate.Refused(0, "offline", Map.of());
            }
            if (tries > 1) {
                long r = at;
                later(waitFor(wait, busy), () -> c.work.execute(() ->
                        releaseTries(id, session, r, term, finished, to, Math.min(wait * 2, LockMachine.RETRY_LAST), tries - 1, then)));
                return;
            }
            break;
        }
        onControl(() -> then.accept(null, null));
    }

    private void open(WorldSession n) {
        n.phase = Phase.LOADING;
        openFolder(n, port -> {
            run(n, n.machine.loaded(port > 0, now()));
            if (port > 0) requests.refreshAccess(n);
        });
    }

    /**
     * After a rollback or a restored host: the same lock, the world opened again. The caller holds the
     * machine ({@link LockMachine#hold}) since the world closed; this lets it go once the world is open.
     */
    void reopen(WorldSession n) {
        if (s != n || n.ended) return;
        n.machine.reopening(now());
        openFolder(n, port -> {
            n.machine.unhold(now());
            run(n, n.machine.reopened(port > 0));
        });
    }

    /**
     * Has the game open the folder. {@code opened} gets the port the game listens at on {@link #control},
     * 0 if it could not open it; nothing opens, and nothing is told, for a session that has ended meanwhile.
     */
    private void openFolder(WorldSession n, IntConsumer opened) {
        IntConsumer told = port -> onControl(() -> {
            if (s != n || n.ended) return;
            n.port = port;
            opened.accept(port);
        });
        io.execute(() -> {
            if (n.ended) return;
            try {
                if (n.keepFailed) throw new IOException("what was not sent is still in the folder");
                WorldHooks h = c.hooks;
                // The host's player is read from its own file, whoever hosted last (PROTOCOL 13.1).
                Path level = n.folder.resolve(Scanner.LEVEL);
                if (Files.exists(level, LinkOption.NOFOLLOW_LINKS)) {
                    Copier.writeFile(n.folder, Scanner.LEVEL, h.withoutHostPlayer(Files.readAllBytes(level)));
                }
                h.open(n.folder, told);
            } catch (IOException | RuntimeException e) {
                c.log.warn("The world could not be opened (" + e.getClass().getSimpleName() + ").");
                told.accept(0);
            }
        });
    }

    /** {@code /opened}; the machine sends it again if it did not reach the gate. */
    private void opened(WorldSession n, LockMachine.Opened o) {
        Map<String, Object> body = Saver.body("rev", o.rev(), "term", o.term());
        long session = n.begin;
        c.work.execute(() -> {
            if (!current(n.id, session)) return;
            String code = "";
            WorldState.Lock lock;
            try {
                lock = WorldState.Lock.read(Fields.map(c.gate().post(n.id, "/opened", body), "lock"));
            } catch (Gate.Refused e) {
                code = e.code;
                lock = WorldState.Lock.read(Fields.map(e.body, "lock"));
            } catch (IOException | RuntimeException e) {
                code = "offline";
                lock = null;
            }
            String c = code;
            WorldState.Lock l = lock;
            onControl(() -> {
                if (s == n && n.machine != null) run(n, n.machine.opened(c, l, now()));
            });
        });
    }

    /**
     * Gives the lock up (see {@link #releaseTries}). A {@code hand_over} request from the website is reported
     * first, as {@code /done} needs the holder: {@code done} once the last save worked and the lock goes to
     * the member it named, else {@code failed} (PROTOCOL 13.8).
     */
    private void release(WorldSession n, LockMachine.Release r) {
        if (r.finished()) memory.unmarkHosting(n.id, n.folder);
        n.handTo = r.to() == null ? "" : r.to();
        Map<String, Object> report = null;
        if (!n.handOverRequest.isEmpty()) {
            boolean to = r.to() != null && r.to().equals(n.handOverTo);
            report = WorldRequests.doneBody(r.term(), n.handOverRequest, to ? "done" : "failed", null);
            n.handOverRequest = "";
        }
        Map<String, Object> first = report;
        Runnable access = requests.lastAccess(n, r.term());
        c.work.execute(() -> {
            access.run();
            if (first != null) requests.reportOnce(n.id, n.begin, first);
            releaseTries(n.id, n.begin, r.rev(), r.term(), r.finished(), r.to(), retryFirst, RELEASE_TRIES, (a, refused) -> {
                if (s != n || n.machine == null) return;
                if (a != null) run(n, n.machine.released(WorldState.Lock.read(Fields.map(a, "lock"))));
                // The member it named may not host: the gate has the release, so it is given up to nobody.
                else if ("bad_request".equals(refused) && r.to() != null) run(n, n.machine.releaseRefused());
                // The lock may stay with us; a member then takes over as from a host that is gone.
                else run(n, n.machine.releaseFailed(now()));
            });
        });
    }

    void moveAway(WorldSession n) {
        String name = n.last == null ? "" : n.last.nameOf(n.handTo);
        String address = n.last == null ? n.address : n.last.address();
        hook(h -> h.moveAway(Messages.moving(name), address, PLAYER_PORT));
    }

    private void tellYours(WorldSession n, String member, long term) {
        if (n.last == null) return;
        for (WorldState.Member m : n.last.members()) {
            if (!m.member().equals(member)) continue;
            for (InWorld p : n.players) {
                if (p.withMod() && m.minecraft().contains(p.player().toString())) hook(h -> h.send(p.player(), Messages.yours(term)));
            }
        }
    }

    // Saving.

    private void save(WorldSession n, boolean last) {
        save(n, last, -1);
    }

    private interface Stop {
        void run() throws IOException;
    }

    /** @param forcedTook how long the forced save that led to this one stopped the game, ms; -1: not forced */
    private void save(WorldSession n, boolean last, long forcedTook) {
        if (n.saver == null || n.machine == null) return;
        LockMachine m = n.machine;
        LockMachine.Phase phase = m.phase();
        // Once the world stands still for "Save and quit", only its last save runs: any other would turn the
        // game's saving on again, and would be taken for the last one.
        if (!last && (phase == LockMachine.Phase.LEAVING || phase == LockMachine.Phase.HANDING_OVER || phase == LockMachine.Phase.ENDED)) return;
        // A rollback or a restore saves what it needs itself; one asked before it began (a forced save that
        // answered late) would wait behind it on the files thread, at a lock it has moved on. The next comes.
        if (!last && n.busy) return;
        if (n.clock.saving()) {
            // A last save waits for the one on its way, which then starts it (saved()).
            if (!last) n.saveQueued = true;
            return;
        }
        if (now() < n.blockedUntil) {
            // The gate refused the last pack for a while: no upload of up to 256 MiB to be refused again.
            if (last) {
                Saver.Result blocked = Saver.Result.failed(n.blockedCode, Map.of());
                onControl(() -> saved(n, blocked, true, -1, ""));
            }
            return;
        }
        n.clock.started(now());
        WorldState.Lock lock = n.last == null ? null : n.last.lock();
        long term = m.term();
        long rev = m.rev();
        long repack = n.repack;
        String repackFor = n.repackRequest;
        long limit = n.last == null ? 0 : n.last.sizeLimit();
        long within = hookWithin;
        WorldHooks h = c.hooks;
        // Coming back with what was not sent: the world is not open yet, so the game has nothing to stop
        // or write; the closed folder is read as it is (PROTOCOL 10.4).
        boolean open = phase != LockMachine.Phase.LOADING;
        io.execute(() -> {
            Saver.Result r;
            long[] stopTook = {0};
            // Whether the game's saving is to be turned on again: after every save but the last, whatever happened.
            boolean[] resume = {false};
            // Whether this save scanned the world, with the repack it was given.
            boolean[] scanned = {false};
            try {
                if (!n.saver.hasPending() && !roomToSave(n, lock, limit)) {
                    r = Saver.Result.failed("disk", Map.of());
                } else {
                    Stop stop = () -> {
                        if (!open) return;
                        long asked = now();
                        resume[0] = !last;
                        // Only the game's answer counts towards a frozen game (LockMachine.HOOK_WITHIN): it writes
                        // everything pending on its own thread, which may take long. The scan and the upload that
                        // follow may take hours, while the game ticks. One that never answers stays asked.
                        onControl(() -> m.asked(asked));
                        Boolean stopped = await(h::stopSaving, within);
                        stopTook[0] = now() - asked;
                        if (stopped != null) onControl(() -> m.answered(now()));
                        if (!Boolean.TRUE.equals(stopped)) throw new IOException("the game did not stop saving");
                    };
                    // The last save is of a world that stands still. Any other stops the game's saving only for
                    // its scan: what an earlier save left to send goes up before that, maybe for hours.
                    if (last) stop.run();
                    WorldState.Lock at = withRev(lock, rev);
                    StillScan scan = settled -> (from, rp, sink) -> {
                        if (!last) stop.run();
                        Scanner.Result x = Scanner.scan(n.folder, from, h::withoutHostPlayer, wall() / 1000, rp, settled, sink);
                        scanned[0] = true;
                        if (resume[0]) {
                            resume[0] = false;
                            h.resumeSaving();
                        }
                        // The gate would refuse it only once its first pack is up, at every try.
                        if (x.changed() > 0 && limit > 0 && x.next().size() > limit) {
                            throw new Gate.Refused(413, "too_large", Map.of("limit", limit, "size", x.next().size()));
                        }
                        return x;
                    };
                    // How far the upload is, for the host's screens: a first one takes long.
                    Saver.Sent sent = (done, total) -> onControl(() -> {
                        if (s != n || n.ended) return;
                        n.progress = new Progress(done, total);
                        publish();
                    });
                    r = last ? saveStill(n.saver, at, term, scan, repack, sent) : n.saver.save(at, term, scan.of(false), repack, sent);
                }
            } catch (IOException | RuntimeException e) {
                r = Saver.Result.of(e);
            } finally {
                if (resume[0]) {
                    try {
                        h.resumeSaving();
                    } catch (RuntimeException e) {
                        c.log.warn("A hook of the game failed: " + e.getClass().getSimpleName());
                    }
                }
            }
            Saver.Result done = r;
            long took = forcedTook >= 0 ? forcedTook + stopTook[0] : -1;
            String repacked = scanned[0] && repack > 0 ? repackFor : "";
            onControl(() -> saved(n, done, last, took, repacked));
        });
    }

    /**
     * Whether this computer's disk has room for the packs of a save: the world's folder for a first save
     * (at most its limit), one pack for any other. Else the save waits and the status says why. On {@link #io}.
     */
    private boolean roomToSave(WorldSession n, WorldState.Lock lock, long limit) {
        long need;
        try {
            if (lock == null || lock.head() == null) {
                need = WorldList.uploadSize(n.folder);
                if (limit > 0) need = Math.min(need, limit);
            } else {
                need = Math.min(Pack.MAX_BYTES, limit > 0 ? limit : Pack.MAX_BYTES);
            }
            Path at = memory.worldDir(n.id);
            Files.createDirectories(at);
            return Files.getFileStore(at).getUsableSpace() >= need + (64L << 20);
        } catch (IOException | RuntimeException e) {
            // Not known: the save tries, and says so if it fails.
            return true;
        }
    }

    /** How a save of a world that stands still reads it; {@code settled} as {@link Scanner#scan} takes it. */
    interface StillScan {
        Saver.Scan of(boolean settled);
    }

    /** Before a world that stands still is read again: by then nothing is half written. Shorter only in tests. */
    static volatile long settleMs = 5_000;
    /** The same for a file the system would not let us read: a virus scanner or a backup is done with it by then. */
    static volatile long unreadMs = 2_000;

    /**
     * A save of a world that stands still: once more, a little later, if something could not be read the first
     * time. What still makes no sense then is damaged, and the save is whole without it. On {@link #io}.
     */
    static Saver.Result saveStill(Saver saver, WorldState.Lock at, long term, StillScan scan, long repack, Saver.Sent sent)
            throws IOException {
        Saver.Result r;
        try {
            r = saver.save(at, term, scan.of(false), repack, sent);
        } catch (Scanner.Unreadable e) {
            pause(unreadMs);
            return saver.save(at, term, scan.of(false), repack, sent);
        }
        if (!r.code().isEmpty() || r.complete() && !r.unread()) return r;
        pause(r.complete() ? unreadMs : settleMs);
        return saver.andAgain(r, r.lock() != null ? r.lock() : at, term, scan.of(!r.complete()), repack, sent);
    }

    private static void pause(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("closing");
        }
    }

    /**
     * The lock as a save left it, unless a newer one is known: also after one that failed with a part of it
     * pointed at, or the next save would take its own part for somebody else's. On {@link #control}.
     */
    void movedOn(WorldSession n, WorldState.Lock lock) {
        if (s != n || n.machine == null || lock == null) return;
        if (n.last != null && lock.rev() > n.last.lock().rev()) n.last = n.last.withLock(lock);
        if (lock.rev() > n.machine.rev()) n.machine.lock(lock);
    }

    private static WorldState.Lock withRev(WorldState.Lock l, long rev) {
        if (l == null) return null;
        return new WorldState.Lock(rev, l.term(), l.holder(), l.since(), l.opened(), l.reservedFor(), l.reservedUntil(), l.finished(), l.lostS(),
                l.head(), l.whole(), l.nextSeq(), l.savedAt(), l.syncedAt(), l.lastHost(), l.modsHash(), l.gameVersion(), l.size(), l.deleted(), l.recent());
    }

    /**
     * @param gameTook how long a forced save stopped the game, ms: the clock spaces them out; -1 not forced
     * @param repacked the repack request whose {@code before} this save scanned with; "" none
     */
    private void saved(WorldSession n, Saver.Result r, boolean last, long gameTook, String repacked) {
        if (s != n) return;
        n.progress = Progress.NONE;
        if (!r.code().isEmpty()) movedOn(n, r.lock());
        long limit = n.last == null ? 0 : n.last.sizeLimit();
        // Saved, but for a file the world needs: to the host that is a save that does not work.
        boolean missing = r.code().isEmpty() && r.unread() && !r.complete();
        n.clock.ended(missing ? "unreadable" : r.code(), now(), wall(), r.size(), limit);
        if (gameTook >= 0) n.clock.gameTook(gameTook);
        switch (r.code()) {
            // Refused until something changes: the day's budget, a limit, the ceiling (PROTOCOL 9.3).
            case "budget", "rate_limited" -> block(n, r.code(), Math.max(60_000, Math.min(Fields.number(r.body(), "retry_in"), 86_400) * 1000));
            case "too_large", "ceiling" -> block(n, r.code(), REFUSED_WAIT);
            default -> {}
        }
        if (n.shrunk && r.code().equals("too_large")) n.blockedUntil = 0;
        n.shrunk = false;
        // Names from the world's folder may hold anything, control characters too.
        List<String> leftOut = r.leftOut().stream().map(x -> Text.clean(x, Names.MAX_BYTES + 80)).toList();
        if (!leftOut.isEmpty() && !leftOut.equals(n.leftOut)) {
            c.log.warn("Not uploaded: " + String.join(", ", leftOut.subList(0, Math.min(10, leftOut.size()))));
            n.leftOut = leftOut;
        }
        if (r.code().isEmpty() && r.lock() != null && n.last != null) {
            n.last = n.last.withLock(r.lock());
            n.machine.copyAt(n.saver.sent().head);
            if (r.changed() > 0) head(n, n.saver.sent().head);
            // Done only by a save that scanned with it, whole: one that began before the request came
            // repacked nothing.
            if (!n.repackRequest.isEmpty() && n.repackRequest.equals(repacked) && r.complete() && !r.unread()) {
                requests.done(n, n.repackRequest, "done", null);
                n.repackRequest = "";
                n.repack = 0;
            }
        }
        if (!r.code().isEmpty()) c.log.info("A save of the shared world did not reach us: " + r.code());
        if (r.code().equals("not_at_head")) c.log.warn("The shared world on this computer is not the one stored, so it is not saved.");
        if (!last && n.machine.phase() == LockMachine.Phase.LEAVING) {
            // A save that began before "Save and quit" is not its last one: what was played after its scan
            // is not in it. Its lock is taken, then the last save runs.
            if (r.code().isEmpty()) n.machine.lock(r.lock());
            n.saveQueued = false;
            save(n, true);
            publish();
            return;
        }
        run(n, n.machine.saved(r.code(), r.lock(), r.complete(), now()));
        requests.handle(n, r.requests());
        if (n.saveQueued) {
            n.saveQueued = false;
            if (n.machine.phase() == LockMachine.Phase.HOSTING) save(n, false);
        }
    }

    private void block(WorldSession n, String code, long ms) {
        n.blockedCode = code;
        n.blockedUntil = now() + ms;
        n.blockedLimit = n.last == null ? 0 : n.last.sizeLimit();
    }

    /** HEAD to every player with the mod, so that their copies needn't wait a minute. */
    private void head(WorldSession n, String pack) {
        if (pack.isEmpty()) return;
        for (InWorld p : n.players) if (p.withMod()) hook(h -> h.send(p.player(), Messages.head(pack)));
    }

    interface Async {
        void run(Consumer<Boolean> done);
    }

    /** Waits for a hook's callback, at most {@code within} ms; null if it did not answer by then. On {@link #io} only. */
    static Boolean await(Async a, long within) {
        CompletableFuture<Boolean> f = new CompletableFuture<>();
        try {
            a.run(f::complete);
            return f.get(within, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return null;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    // Time.

    /** The session now, or null; on {@link #control}. */
    WorldSession session() {
        return s;
    }

    /** {@code n} is the session from now on; the clock runs for it. On {@link #control}. */
    private void setSession(WorldSession n) {
        s = n;
        if (polling != null || closed) return;
        try {
            polling = control.scheduleWithFixedDelay(() -> {
                try {
                    poll();
                } catch (RuntimeException e) {
                    // A task that throws is never run again: the clock goes on.
                    c.log.warn("Unexpected " + e.getClass().getSimpleName());
                }
            }, POLL, POLL, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Closing.
        }
    }

    /** Whether the clock runs; for tests. */
    boolean ticking() {
        return polling != null;
    }

    private void poll() {
        WorldSession n = s;
        if (n == null || n.ended) {
            // Nothing runs until the next session: a game that never shares a world has no clock ticking.
            if (polling != null) polling.cancel(false);
            polling = null;
            return;
        }
        if (n.machine == null) {
            if (n.playing) warm(n);
            return;
        }
        LockMachine m = n.machine;
        long now = now();
        long wall = wall();
        run(n, m.awake(now, wall));
        run(n, m.links(c.links.up(), now, wall));
        run(n, m.poll(now, wall));
        // One forced save at a time: one the game has not answered is the frozen game's sign, not a reason to ask again.
        if (m.phase() == LockMachine.Phase.HOSTING && n.clock.due(now()) && !n.busy && !m.askingGame()) {
            n.clock.gameSaved(now());
            WorldHooks hk = c.hooks;
            if (hk != null) {
                long asked = now();
                // The game's own save runs on its thread and may take long: no frozen game meanwhile, unless
                // it never answers.
                m.asked(asked);
                boolean[] answered = {false};
                try {
                    hk.save(ok -> onControl(() -> {
                        if (answered[0]) return;
                        answered[0] = true;
                        m.answered(now());
                        if (s == n && ok) save(n, false, now() - asked);
                    }));
                } catch (RuntimeException e) {
                    if (!answered[0]) {
                        answered[0] = true;
                        m.answered(now());
                    }
                    c.log.warn("A hook of the game failed: " + e.getClass().getSimpleName());
                }
            }
        }
        if (LockMachine.HOLDING.contains(m.phase()) && n.access == null) requests.readAccessAgain(n);
        requests.sendAccessAgain(n);
    }

    // What the game says while hosting.

    @Override
    public void ticked() {
        WorldSession n = s;
        if (n != null && n.machine != null) {
            long t = now();
            onControl(() -> {
                if (s == n) n.machine.ticked(t);
            });
        }
    }

    @Override
    public void saved() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.machine == null || n.machine.phase() != LockMachine.Phase.HOSTING || n.busy) return;
            n.clock.gameSaved(now());
            save(n, false);
        });
    }

    @Override
    public void shrunk() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.machine == null || n.machine.phase() != LockMachine.Phase.HOSTING || n.busy) return;
            // One on its way read the world as it was before: being refused doesn't count.
            n.shrunk = n.clock.saving();
            if (n.blockedCode.equals("too_large")) n.blockedUntil = 0;
            save(n, false);
        });
    }

    @Override
    public void stopping() {
        onControl(() -> {
            WorldSession n = s;
            if (n != null && n.machine != null) n.machine.stopping(now());
        });
    }

    @Override
    public void quit() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.machine == null) return;
            String next = n.next();
            run(n, next.isEmpty() && n.stranger() ? n.machine.quitWithStranger(now()) : n.machine.quit(next, now()));
        });
    }

    @Override
    public void quitAnyway() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.machine == null) return;
            run(n, n.machine.quitAnyway(now()));
        });
    }

    @Override
    public void rollback(long mark, Consumer<Answer<Boolean>> then) {
        Objects.requireNonNull(then);
        onControl(() -> {
            WorldSession n = s;
            if (n != null && n.machine != null && n.machine.phase() == LockMachine.Phase.HOSTING) requests.rollback(n, mark, null, then);
            else c.tell(then, new Answer<>(false, "not_hosting"));
        });
    }

    @Override
    public void restorePlayer(UUID player, long mark, Consumer<Answer<Boolean>> then) {
        Objects.requireNonNull(then);
        onControl(() -> {
            WorldSession n = s;
            if (n != null && n.machine != null && n.machine.phase() == LockMachine.Phase.HOSTING) requests.restore(n, player, mark, null, then);
            else c.tell(then, new Answer<>(false, "not_hosting"));
        });
    }

    @Override
    public void answer(boolean go) {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || n.machine == null) return;
            n.question = null;
            run(n, n.machine.answer(go, now()));
        });
    }

    @Override
    public void players(List<InWorld> inWorld) {
        List<InWorld> copy = List.copyOf(inWorld);
        onControl(() -> {
            WorldSession n = s;
            if (n == null) return;
            Set<UUID> before = new HashSet<>();
            for (InWorld p : n.players) if (p.withMod()) before.add(p.player());
            n.players(copy);
            publish();
            if (n.machine != null && n.last != null) n.machine.before(n.before(n.last));
            // A player with the mod who just joined learns the world's mods (MODS).
            if (!n.playing && n.machine != null && n.machine.phase() == LockMachine.Phase.HOSTING) {
                for (InWorld p : copy) {
                    if (!p.withMod() || before.contains(p.player())) continue;
                    byte[] msg = modsMessage(n);
                    if (msg == null) break;
                    hook(h -> h.send(p.player(), msg));
                }
            }
        });
    }

    /** MODS with the world's mod list, or null when it is over the message's cap (PROTOCOL 15): then it is never sent. */
    private byte[] modsMessage(WorldSession n) {
        if (n.modsMessage == null) {
            byte[] m = Messages.mods(Json.encode(Mods.json(n.worldMods)));
            if (m == null) c.log.warn("The mod list is too long for a message: players are not told the world's mods.");
            n.modsMessage = m == null ? new byte[0] : m;
        }
        return n.modsMessage.length == 0 ? null : n.modsMessage;
    }

    // Playing in another member's world.

    @Override
    public void playing(String address, Path folder, ModList mods) {
        onControl(() -> {
            if (s != null && !s.ended && !s.playing) return;
            World w = memberAt(address);
            if (w == null || folder == null) {
                // Not a world of ours to keep: only what the host's mod says is read.
                WorldSession n = new WorldSession(w == null ? "" : w.id(), null, mods, true, w == null ? "" : w.address());
                n.visitor = true;
                n.phase = Phase.IDLE;
                setSession(n);
                publish();
                return;
            }
            WorldSession n = new WorldSession(w.id(), folder, mods, true, w.address());
            setSession(n);
            publish();
            warm(n);
        });
    }

    /**
     * Keeps the copy at {@code whole}: a read at most every minute, or after a HEAD (PROTOCOL 10.3). A
     * copy that can't be patched is built again; a try that the network cut off is only tried again.
     * Tries space out while they fail.
     */
    private void warm(WorldSession n) {
        if (n.visitor || n.warming) return;
        long every = Math.min(WARM_EVERY << Math.min(n.warmFails, 5), WARM_LONGEST);
        if (now() - n.lastWarm < every) return;
        n.warming = true;
        n.lastWarm = now();
        boolean rebuild = n.patchFails > 0;
        boolean check = !n.checked;
        io.execute(() -> {
            boolean ok = false;
            boolean broke = false;
            try {
                Gate g = c.gate();
                WorldState.State st = WorldState.State.read(g.get(n.id, ""));
                if (st == null || st.you() == null) throw new IOException("answer");
                if (n.saver == null) {
                    n.saver = new Saver(g, n.id, memory.worldDir(n.id));
                    n.fetch = new Fetch(g, n.id, memory.worldDir(n.id).resolve("download"));
                }
                boolean dirty = WorldMemory.hostingIn(memory.remembered(n.id), n.folder);
                boolean cutOff = !dirty && n.fetch.cutOff();
                if (check && !dirty && !cutOff && Files.isDirectory(n.folder, LinkOption.NOFOLLOW_LINKS)) {
                    // A copy changed by hand is kept as a world of its own, never patched or deleted.
                    boolean never = n.saver.sent().head.isEmpty() && !n.saver.hasPending();
                    if (never ? !nothingIn(n.folder, false) : !isOurCopy(n.folder, n.saver)) keep(n, n.saver);
                }
                String whole = st.lock().whole();
                if (!dirty && whole != null && (cutOff || !whole.equals(n.saver.sent().head))) {
                    // A patch that failed is not tried again from the same copy: built anew from the index.
                    Manifest from = n.saver.sent().copy();
                    if (rebuild) from.head = "";
                    Manifest m;
                    try {
                        m = n.fetch.bringTo(n.folder, from, whole, st, st.copyLimit(), (d, t) -> {}, n.saver::downloaded);
                    } catch (IOException | Bytes.Malformed e) {
                        broke = broken(e);
                        throw e;
                    }
                    n.saver.downloaded(m);
                }
                ok = true;
                onControl(() -> {
                    n.checked = true;
                    n.last = st;
                    n.member = st.you().member();
                    n.owner = st.you().role().equals("owner");
                    n.game = st.game();
                    WorldState.Who h = st.lock().holder();
                    n.hostName = h == null ? "" : st.nameOf(h.member());
                    // Handed to this member, and YOURS was missed: the state says so too (PROTOCOL 10.5).
                    if (s == n && !n.ended && n.takesReserved && st.lock().reservedFor().equals(n.member) && st.lock().reservedUntil() > st.now()) {
                        takeOver(n, LockMachine.Mode.YOURS);
                    }
                });
            } catch (IOException | Bytes.Malformed | RuntimeException e) {
                // Tried again in a minute, then less often.
            } finally {
                boolean good = ok;
                boolean patch = broke;
                onControl(() -> {
                    n.warming = false;
                    n.warmFails = good ? 0 : Math.min(n.warmFails + 1, 10);
                    n.patchFails = good ? 0 : patch ? Math.min(n.patchFails + 1, 10) : n.patchFails;
                    publish();
                });
            }
        });
    }

    /**
     * Whether a failure says that the copy can't be patched, so the next try builds it anew: what was read
     * makes no sense over it, or the index has no way from it. Anything else (the network, a body cut off,
     * storage) is only tried again.
     */
    static boolean broken(Throwable e) {
        return e instanceof Bytes.Malformed || e instanceof Fetch.NoWay;
    }

    @Override
    public void lost() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null || !n.playing || n.visitor || n.machine != null) return;
            takeOver(n, LockMachine.Mode.GONE);
        });
    }

    private void takeOver(WorldSession n, LockMachine.Mode mode) {
        if (n.visitor || !availability().available()) return;
        WorldSession h = new WorldSession(n.id, n.folder, n.mods, false, n.address);
        h.players(n.players);
        h.fromPlaying = true;
        setSession(h);
        begin(h, mode);
    }

    @Override
    public void left() {
        onControl(() -> {
            WorldSession n = s;
            if (n == null) return;
            if (n.playing && n.machine == null) {
                s = null;
                publish();
            } else if (n.fromPlaying && (n.ended || n.machine == null || n.machine.cancellable())) {
                // A takeover that holds nothing yet ends with the game's stay in the world.
                if (n.machine != null) n.machine.stop();
                s = null;
                publish();
            } else if (n.fromPlaying) {
                // One that holds the lock goes on to open the world here. The game is in no world now, so if
                // the takeover ends first, nothing plays on.
                n.fromPlaying = false;
            }
        });
    }

    @Override
    public void received(byte[] message) {
        byte[] copy = message.clone();
        onControl(() -> {
            WorldSession n = s;
            if (n == null || !n.playing) return;
            Messages.Message m;
            // Elsewhere only the game side's MOVING counts. MODS is the game side's alone: it compares them
            // for a member, and a player who cannot host plays whatever mods it has (PROTOCOL 15).
            try {
                m = Messages.read(copy);
            } catch (Bytes.Malformed e) {
                return;
            }
            switch (m.type()) {
                case Messages.HEAD -> {
                    if (!n.visitor && now() - n.lastHint >= WARM_HINT_EVERY) {
                        n.lastHint = now();
                        n.lastWarm = Long.MIN_VALUE / 2;
                        warm(n);
                    }
                }
                case Messages.YOURS -> {
                    // A time of its own: the HEAD of the old host's last save comes a moment before.
                    if (!n.visitor && now() - n.lastYours >= WARM_HINT_EVERY) {
                        n.lastYours = now();
                        takeOver(n, LockMachine.Mode.YOURS);
                    }
                }
                case Messages.MOVING -> {
                    n.phase = Phase.MOVING;
                    n.hostName = m.text();
                    publish();
                }
                default -> {}
            }
        });
    }

    // What there is to show.

    /** @param name who hosts now, or has the newest copy; for {@code HANDED_OVER}, the member id it went to */
    private void end(WorldSession n, Ended why, String name) {
        n.ended = true;
        n.why = why;
        requests.over(n);
        // The status shows names, never member ids.
        String shown = why == Ended.HANDED_OVER ? n.last == null ? "" : n.last.nameOf(name) : name;
        if (!shown.isEmpty()) n.hostName = shown;
        if (n.machine != null) n.machine.stop();
        publish();
        if (s == n && n.fromPlaying) playAgain(n);
    }

    /**
     * A takeover that ended while the game is still in the world: it plays there again, keeping its copy and
     * hearing HEAD, YOURS and a lost connection, until {@link #left}.
     */
    private void playAgain(WorldSession h) {
        WorldSession n = new WorldSession(h.id, h.folder, h.mods, true, h.address);
        n.players(h.players);
        // The reservation that may have started it is no reason to try again at once.
        n.takesReserved = false;
        setSession(n);
        publish();
        warm(n);
    }

    void publish() {
        WorldSession n = s;
        Status next;
        if (n == null) {
            next = Status.IDLE;
        } else {
            Phase p = n.ended ? Phase.ENDED : n.machine == null ? n.phase : switch (n.machine.phase()) {
                case IDLE -> n.playing ? Phase.PLAYING : Phase.IDLE;
                case READING, PREPARING -> Phase.PREPARING;
                case WAITING, ASKING, CLAIMING -> Phase.WAITING;
                case LOADING -> Phase.LOADING;
                // Open here, but no location has taken the HOST yet: players can't reach it.
                case HOSTING -> n.machine.hostedAtLocation() ? Phase.HOSTING : Phase.LOADING;
                case AWAY -> Phase.AWAY;
                case LEAVING -> Phase.LEAVING;
                case HANDING_OVER -> Phase.HANDING_OVER;
                case ENDED -> Phase.ENDED;
            };
            Save save = n.clock == null ? Save.NONE : n.clock.status(now());
            boolean unreachable = !n.ended && n.machine != null && n.machine.unreachable(now());
            next = new Status(p, n.id, n.hostName, n.why, save, n.question, n.progress, n.leftOut, n.kept, n.modCheck, n.member,
                    n.membersIn(), n.playing ? null : n.access, unreachable);
        }
        LockMachine.Phase mp = n == null || n.ended || n.machine == null ? LockMachine.Phase.IDLE : n.machine.phase();
        quitFrom = mp == LockMachine.Phase.LEAVING ? n.machine.leftAt() + LockMachine.ASK_QUIT_ANYWAY
                : mp == LockMachine.Phase.HANDING_OVER ? Long.MIN_VALUE : Long.MAX_VALUE;
        if (next.equals(status)) return;
        status = next;
        for (Consumer<Status> l : statusListeners) c.tell(l, next);
    }

    @Override
    public Status status() {
        return status;
    }

    @Override
    public boolean mayQuitAnyway() {
        return now() >= quitFrom;
    }

    @Override
    public void onStatus(Consumer<Status> listener) {
        statusListeners.add(listener);
        c.tell(listener, status);
    }
}
