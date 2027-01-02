package com.overlobby.core.impl;

import com.overlobby.core.JsonReader;
import com.overlobby.core.Overlobby;
import com.overlobby.core.PlayerSideMods;
import com.overlobby.core.QuietLand;
import com.overlobby.core.Worlds;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Puts the parts together: the key and files, the API, the connections, and what there is to show.
 *
 * <p>Threads, all daemons: one for the network, which owns every field below that is not marked
 * otherwise; two for TLS handshakes; four for what waits (files, names, the API); one for the
 * listeners. Only the first stays while nothing happens.
 */
public final class Core implements Overlobby {
    private static final int MAX_LIST_SOURCES = 3;

    private static final long TRY_LOCK_EVERY = 5_000;
    /** Time without any connection before it is called a problem: a short break mends itself. */
    private static final long PROBLEM_AFTER = 10_000;
    /** A world that was closed may open again in a moment; then the connections are still there. */
    private static final long LET_GO_AFTER = 30_000;
    private static final long LIST_FIRST = 60_000;
    private static final long LIST_EVERY = 6 * 3_600_000L;
    /** Without any location: ask for a list elsewhere after this, then with growing gaps. */
    private static final long LOST_AFTER = 30_000;
    private static final long LOST_FIRST_GAP = 2 * 60_000;
    private static final long LOST_LAST_GAP = 30 * 60_000;
    /** A list that doesn't say where shared worlds are: a newer one is asked for at most this often. */
    private static final long WORLDS_LIST_EVERY = 60_000;
    private static final long PAUSED_EVERY = 5 * 60_000;
    private static final long SIGN_IN_POLL = 3_000;
    private static final long LAST_WORDS = 300;

    private final Setup setup;
    private final Log log;
    private final Store store;
    private final Loop loop;
    private final ThreadPoolExecutor slow = pool("Overlobby TLS", 2);
    final ThreadPoolExecutor work = pool("Overlobby work", 4);
    private final ThreadPoolExecutor events = pool("Overlobby events", 1);
    private final Health health = new Health();
    private final Link.Self self;

    private volatile State state = new State(Phase.CLOSED, Problem.NONE, "", 0, "", List.of(), "", List.of(), "");
    private volatile boolean closed;
    private final List<Consumer<State>> listeners = new ArrayList<>();

    // Known once the files are read.
    private Settings settings;
    private volatile PopList list;
    private Keys.Pair identity;
    private Http http;
    private Api api;
    private Store.Remembered remembered = Store.Remembered.NOTHING;
    /** What is in the file. */
    private Store.Remembered written = remembered;
    private boolean broken;
    private final List<Runnable> afterStart = new ArrayList<>();

    private boolean wantOpen;
    private int gamePort;
    /** What runs next to the game, by profile. */
    private Map<String, Local> beside = Map.of();
    private Store.GameLock lock;
    private boolean locking;
    private boolean elsewhere;
    private Sharing sharing;
    /** No longer connected, but with players who are still on. */
    private final List<Sharing> left = new ArrayList<>();
    /** Another computer shares with the same key. */
    private boolean replaced;
    /** Why the account has no game for us, if the host has to do something about it. */
    private Problem noGame = Problem.NONE;
    /** The location in use said that there is no game, and we asked the API why. */
    private boolean askedWhyNoGame;
    private Loop.Timer letGo;
    private Loop.Timer listTimer;
    private Loop.Timer lockTimer;
    private boolean toldLastRun;
    private boolean refreshing;
    private long lostNext;
    /** 0: not asked since a location could last be reached. */
    private long lostGap;
    private boolean saving;

    private Api.Me me;
    private boolean askDue;
    private boolean asking;
    private boolean askAgain;
    private boolean mayMakeGuest;
    private boolean makingGuest;
    /** What we asked the API to put online. */
    private final Set<String> besideAsked = new HashSet<>();
    private boolean signInNeeded;
    private boolean suspended;
    private boolean full;
    private boolean apiFails;
    private int apiFailures;
    private long lastAsked = Long.MIN_VALUE / 2;
    private Loop.Timer askTimer;
    private Loop.Timer signInTimer;
    private int signInRound;
    private final Faces faces = new Faces();
    /** A location that was chosen before the files were read. */
    private String chosenEarly;

    private final SharedWorlds worlds;
    /** A shared world this computer hosts: the links carry it whether the game is open or not. */
    private boolean hostingWorld;
    private int worldPort;
    private boolean worldDoor;
    /** Waiting for the API to say who we are. */
    private final List<Runnable> afterMe = new ArrayList<>();
    /** Null until the API said who we are. Read on the worlds' threads. */
    private volatile Boolean signedIn;
    private volatile boolean linksUp;
    private volatile long worldsListNext = Long.MIN_VALUE;
    private volatile Offer offer = Offer.BUILT_IN;
    private volatile Pages pages = Pages.NONE;

    public Core(Setup setup) {
        this.setup = setup;
        log = setup.log();
        store = new Store(setup.folder(), log);
        self = new Link.Self(setup.kind() == Kind.SERVER, label(setup.modVersion()), label(setup.minecraftVersion()), label(setup.loader()));
        try {
            loop = new Loop("Overlobby network", log);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        loop.start();
        worlds = new SharedWorlds(log, work, events, setup.folder().resolve("worlds"), new WorldLinks(), () -> list,
                () -> signedIn, setup.kind() == Kind.SERVER);
        start();
    }

    /** For {@link QuietLand}. */
    public static QuietLand quietLand(Path world, List<QuietLand.Place> keep,
            BooleanSupplier stop, QuietLand.Progress progress) throws IOException {
        return Quiet.find(world, keep, stop, progress);
    }

    /** For {@link QuietLand#stamps}. */
    public static int[] regionStamps(Path dimension, int x, int z) throws IOException {
        return Quiet.stamps(dimension, x, z);
    }

    /** For {@link Overlobby#crashed}. */
    public static Optional<Path> crashed(Path folder) {
        try {
            return Optional.ofNullable(LastRun.newCrash(new PrivateFiles(folder)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** For {@link JsonReader#read}: the classes of {@code core.impl} are not seen outside it. */
    public static Object readJson(String text) throws JsonReader.Malformed {
        try {
            return Json.parse(text);
        } catch (Bytes.Malformed e) {
            throw new JsonReader.Malformed();
        }
    }

    /** For {@link JsonReader#modList}. */
    public static Worlds.ModList readModList(Object json) {
        return Mods.read(json);
    }

    /** For {@link JsonReader#text}. */
    public static String modListText(Worlds.ModList list) {
        return Json.encode(Mods.json(list));
    }

    /** What a hosted world needs of the links, done on the network thread. */
    private final class WorldLinks implements SharedWorlds.Links {
        @Override
        public void host(long game, byte[] permission, long term, String address) {
            byte[] p = permission.clone();
            loop.execute(() -> {
                if (closed) return;
                hostingWorld = true;
                worlds.turnOnOver();
                if (letGo != null) letGo.cancel();
                letGo = null;
                if (sharing == null) share();
                sharing.host(game, p, term);
                advance();
            });
        }

        @Override
        public void door(boolean open, int port) {
            loop.execute(() -> {
                if (closed || !hostingWorld) return;
                worldDoor = open;
                if (port > 0) worldPort = port;
                advance();
            });
        }

        @Override
        public void unhost() {
            unhost(null);
        }

        @Override
        public void unhost(Runnable unhosted) {
            loop.execute(() -> {
                if (closed) return;
                if (!hostingWorld) {
                    if (unhosted != null) events.execute(unhosted);
                    return;
                }
                hostingWorld = false;
                worldDoor = false;
                if (sharing != null) sharing.unhost(unhosted == null ? null : () -> events.execute(unhosted));
                else if (unhosted != null) events.execute(unhosted);
                // The links stay a while, as at closeGame: what the game sends its players as it moves them on
                // or closes (MOVING, the transfer, why) goes before their connections end.
                if (!wantOpen) {
                    if (letGo != null) letGo.cancel();
                    letGo = loop.after(LET_GO_AFTER, Core.this::stopSharing);
                }
                advance();
            });
        }

        @Override
        public void askAgain() {
            loop.execute(() -> {
                if (closed) return;
                // What runs next to the game is asked for again too: the world had those ports.
                besideAsked.clear();
                if (api != null) ask();
                else onceStarted(Core.this::ask);
            });
        }

        @Override
        public void turnedOn() {
            loop.execute(() -> mayMakeGuest = false);
        }

        @Override
        public void whoAmI(Runnable known) {
            loop.execute(() -> {
                if (closed) return;
                if (me != null) {
                    events.execute(known);
                    return;
                }
                if (afterMe.size() < 16) afterMe.add(known);
                if (api != null) ask();
                else onceStarted(Core.this::ask);
            });
        }

        @Override
        public boolean up() {
            return linksUp;
        }

        @Override
        public List<PopList.Pop> pops() {
            PopList l = list;
            return l == null ? List.of() : l.pops();
        }

        @Override
        public void newerList() {
            long now = Loop.now();
            if (now < worldsListNext) return;
            worldsListNext = now + WORLDS_LIST_EVERY;
            loop.execute(() -> {
                if (closed || list == null || list.worlds() != null) return;
                List<URI> at = new ArrayList<>(listSources());
                // Also where it is while no location can be reached: nothing here says that one can.
                at.add(settings.listElsewhere());
                refreshList(at);
            });
        }
    }

    private static ThreadPoolExecutor pool(String name, int threads) {
        ThreadPoolExecutor p = new ThreadPoolExecutor(threads, threads, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    /** What the API and the locations take as a version or name. */
    private static String label(String s) {
        String l = Text.clean(String.valueOf(s), 32).replaceAll("[^\\p{L}\\p{M}\\p{N} ._()+-]", "-");
        return l.isBlank() ? "unknown" : l;
    }

    /** The name of the system, not of the computer: that one often holds a person's name. */
    private static String os() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return n.contains("win") ? "windows" : n.contains("mac") ? "macos" : n.contains("linux") ? "linux" : "other";
    }

    private static String deviceName(Kind kind) {
        String os = switch (os()) {
            case "windows" -> " (Windows)";
            case "macos" -> " (Mac)";
            case "linux" -> " (Linux)";
            default -> "";
        };
        return (kind == Kind.SERVER ? "Minecraft server" : "Minecraft") + os;
    }

    private interface Waiting<T> {
        T get() throws Exception;
    }

    /** Runs something that waits elsewhere, and hands the result or the error back to the network thread. */
    private <T> void away(Waiting<T> task, Consumer<T> then, Consumer<Exception> failed) {
        work.execute(() -> {
            try {
                T t = task.get();
                loop.execute(() -> {
                    if (!closed) then.accept(t);
                });
            } catch (Exception e) {
                loop.execute(() -> {
                    if (!closed) failed.accept(e);
                });
            }
        });
    }

    private record Started(Settings settings, PopList list, Keys.Pair identity, Store.Remembered remembered) {}

    private void start() {
        away(() -> {
            Settings s = Settings.load(log);
            return new Started(s, store.list(s.list(), s.listKeys()), store.identity(), store.remembered());
        }, s -> {
            broken = false;
            settings = s.settings;
            list = s.list;
            identity = s.identity;
            // A site chosen before this moment wins.
            remembered = chosenEarly != null ? s.remembered.site(chosenEarly) : s.remembered;
            offer(remembered.offer());
            pages = remembered.pages();
            written = s.remembered;
            http = new Http(settings.tls());
            api = new Api(http, settings, identity, new Api.Self(setup.kind() == Kind.SERVER ? "server" : "world",
                    deviceName(setup.kind()), os(), self.modVersion(), self.minecraftVersion(), self.loader()));
            worlds.started(identity, http, api, settings);
            if (chosenEarly != null) save();
            for (Runnable r : afterStart) r.run();
            afterStart.clear();
            advance();
        }, e -> {
            if (!broken) log.warn("Overlobby can't start: its folder or settings can't be used (" + e.getClass().getSimpleName() + ").");
            broken = true;
            loop.after(30_000, this::start);
            publish();
        });
    }

    private void onceStarted(Runnable r) {
        if (api != null) r.run();
        else if (afterStart.size() < 16) afterStart.add(r);
    }

    // The Overlobby interface.

    @Override
    public void open(int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port");
        loop.execute(() -> {
            if (closed) return;
            if (!wantOpen || stopped()) {
                // A press of the button.
                mayMakeGuest = true;
                besideAsked.clear();
                signInNeeded = suspended = full = apiFails = elsewhere = replaced = false;
                noGame = Problem.NONE;
                apiFailures = 0;
                askDue = true;
            }
            wantOpen = true;
            gamePort = port;
            advance();
        });
    }

    @Override
    public void closeGame() {
        loop.execute(() -> {
            if (closed || !wantOpen) return;
            wantOpen = false;
            letGo = loop.after(LET_GO_AFTER, this::stopSharing);
            advance();
        });
    }

    @Override
    public void signIn(Consumer<URI> opener, Runnable failed, boolean thenDiscord) {
        loop.execute(() -> onceStarted(() -> away(() -> {
            Api.SignIn s = api.link(thenDiscord);
            if (closed) return 0L;
            try {
                opener.accept(s.url);
            } catch (RuntimeException e) {
                log.warn("The sign-in page could not be opened (" + e.getClass().getSimpleName() + ").");
            }
            return s.expiresIn;
        }, expiresIn -> {
            apiFails = false;
            health.trusted();
            signInRound++;
            pollSignIn(Loop.now() + Math.min(expiresIn, 3_600) * 1000);
            publish();
        }, e -> {
            health.failed(e);
            if (e instanceof Api.Refused r && r.code.equals("conflict")) {
                // Signed in already, on the website for example.
                ask();
                return;
            }
            apiFails = true;
            log.warn("Can't sign in now: " + reason(e));
            publish();
            failed.run();
        })));
    }

    @Override
    public void report(Report report, Consumer<String> sent) {
        loop.execute(() -> onceStarted(() -> {
            State now = state;
            away(() -> {
                api.report(BugReport.body(report, api.self(), identity.publicKey(), now));
                return "";
            }, sent, e -> {
                log.warn("The bug report could not be sent: " + reason(e));
                sent.accept(e instanceof Api.Refused r ? r.code : "unreachable");
            });
        }));
    }

    @Override
    public Optional<InetSocketAddress> player(InetSocketAddress seen) {
        return Optional.ofNullable(faces.behind(seen));
    }

    @Override
    public void turnedAway(TurnedAway why) {
        loop.execute(() -> {
            if (sharing != null) sharing.turnedAway(why);
        });
    }

    @Override
    public void left(InetSocketAddress seen, Stage at, String text) {
        if (seen.getAddress() == null || !seen.getAddress().isLoopbackAddress()) return;
        loop.execute(() -> {
            if (sharing != null) sharing.left(seen.getPort(), at, text);
        });
    }

    @Override
    public void chooseLocation(String siteOrEmpty) {
        String site = Text.clean(siteOrEmpty, 64);
        loop.execute(() -> {
            if (closed) return;
            if (api == null) {
                chosenEarly = site;
                return;
            }
            if (site.equals(remembered.site())) return;
            remembered = remembered.site(site);
            save();
            if (sharing != null) sharing.choose(site);
            publish();
        });
    }

    @Override
    public void beside(String profile, Local where) {
        loop.execute(() -> {
            if (closed) return;
            Map<String, Local> now = new TreeMap<>(beside);
            if (where == null) now.remove(profile);
            else now.put(profile, where);
            if (now.equals(beside)) return;
            beside = Collections.unmodifiableMap(now);
            advance();
        });
    }

    @Override
    public State state() {
        return state;
    }

    @Override
    public Offer offer() {
        return offer;
    }

    @Override
    public Pages pages() {
        return pages;
    }

    private void offer(Offer now) {
        offer = now;
        PlayerSideMods.alsoThese(now.playerMods());
    }

    @Override
    public Worlds worlds() {
        return worlds;
    }

    @Override
    public void onChange(Consumer<State> listener) {
        loop.execute(() -> {
            listeners.add(listener);
            tell(listener, state);
        });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        worlds.close();
        loop.execute(() -> {
            if (http != null) http.close();
            work.shutdownNow();
            events.shutdown();
            wantOpen = false;
            if (sharing != null) {
                sharing.goodbye();
                left.add(sharing);
            }
            // Lets the last bytes of the game through, such as why it closed.
            if (left.stream().allMatch(s -> s.players() == 0)) finish();
            else loop.after(LAST_WORDS, this::finish);
        });
    }

    @Override
    public void awaitClosed(long atMostMs) throws InterruptedException {
        long end = System.nanoTime() + atMostMs * 1_000_000;
        loop.join(atMostMs);
        worlds.awaitClosed(Math.max(0, (end - System.nanoTime()) / 1_000_000));
        for (ThreadPoolExecutor p : List.of(work, slow, events)) {
            p.awaitTermination(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS);
        }
    }

    private void finish() {
        if (!remembered.equals(written)) {
            // Chosen just before quitting.
            try {
                store.remember(remembered);
            } catch (IOException e) {
                log.warn("The settings could not be saved (" + e.getClass().getSimpleName() + ").");
            }
        }
        left.forEach(Sharing::end);
        store.close();
        slow.shutdownNow();
        loop.stop();
    }

    // Sharing.

    /** Only the host can make it go on: asking again by itself would go on for ever. */
    private boolean stopped() {
        return signInNeeded || replaced || noGame != Problem.NONE;
    }

    /** Goes one step further with whatever is missing. */
    private void advance() {
        if (closed || api == null) {
            publish();
            return;
        }
        if (wantOpen) {
            if (letGo != null) letGo.cancel();
            letGo = null;
            if (lock == null) takeLock();
            if (lock != null) {
                if (askDue) ask();
                // Known from last time: friends can join again even while the API is down.
                if (sharing == null && !stopped() && !remembered.address().isEmpty()) share();
                // A hosted world's ports are not this computer's to ask for.
                if (!hostingWorld && me != null && !me.address().isEmpty()) askBeside();
            }
        }
        if (sharing != null) {
            if (hostingWorld) sharing.game(worldPort, worldDoor);
            else sharing.game(gamePort, wantOpen);
            sharing.beside(beside);
        }
        publish();
    }

    private void takeLock() {
        if (locking) return;
        locking = true;
        away(store::lockGame, l -> {
            locking = broken = false;
            elsewhere = l == null;
            if (l == null) {
                // Not advance(), which would ask again at once.
                lockLater();
                publish();
                return;
            }
            if (wantOpen) lock = l;
            else l.close();
            advance();
        }, e -> {
            locking = false;
            log.warn("Overlobby can't use its folder (" + e.getClass().getSimpleName() + ").");
            broken = true;
            lockLater();
            publish();
        });
    }

    private void lockLater() {
        if (lockTimer != null) lockTimer.cancel();
        lockTimer = loop.after(TRY_LOCK_EVERY, () -> {
            if (wantOpen && lock == null) takeLock();
        });
    }

    private void share() {
        broken = false;
        sharing = new Sharing(loop, work, slow, settings, list, identity, self, health, log, faces, new Sharing.Listener() {
            @Override
            public void changed() {
                rememberLinks();
                watchGame();
                lookElsewhere();
                publish();
            }

            @Override
            public void keyUnknown() {
                askSoon();
            }

            @Override
            public void hosting(int result, long term, boolean taken) {
                worlds.hosting(result, term, taken);
            }

            @Override
            public void replaced() {
                log.warn("Another computer shares with the same key.");
                replaced = true;
                leave();
                publish();
            }

            @Override
            public void tuned(Tuning now) {
                remembered = remembered.tuning(now);
                save();
            }
        }, remembered.tuning(), remembered.site(), remembered.last());
        if (!toldLastRun && lock != null) {
            toldLastRun = true;
            sharing.lastRun(lock.lastRun);
        }
        listTimer = loop.after(LIST_FIRST, this::refreshList);
    }

    private void leave() {
        if (sharing == null) return;
        sharing.goodbye();
        sharing.leave();
        left.removeIf(s -> s.players() == 0);
        left.add(sharing);
        sharing = null;
        listTimer.cancel();
    }

    /** There is no address any more, so nothing to connect for, now or at the next start. */
    private void forgetAddress() {
        // A shared world's links don't hang on this computer's own game.
        if (!hostingWorld) leave();
        if (remembered.address().isEmpty()) return;
        remembered = remembered.address("");
        save();
    }

    private void stopSharing() {
        if (wantOpen || hostingWorld) return;
        leave();
        left.forEach(Sharing::end);
        left.clear();
        if (askTimer != null) askTimer.cancel();
        Loop.close(lock);
        lock = null;
        publish();
    }

    private void rememberLinks() {
        List<List<Integer>> last = sharing == null ? List.of() : sharing.linked();
        // Both or nothing: a short break must not make it forget the backup.
        if (last.size() < remembered.tuning().links() || last.equals(remembered.last())) return;
        remembered = remembered.last(last);
        save();
    }

    /** Writes what is remembered now, once for several changes in a row. */
    private void save() {
        if (saving) return;
        saving = true;
        loop.after(500, () -> {
            Store.Remembered r = remembered;
            away(() -> {
                store.remember(r);
                return true;
            }, ok -> saved(r), e -> {
                log.warn("The settings could not be saved (" + e.getClass().getSimpleName() + ").");
                saving = false;
            });
        });
    }

    private void saved(Store.Remembered r) {
        saving = false;
        written = r;
        if (!r.equals(remembered)) save();
    }

    private void refreshList() {
        listTimer = loop.after(LIST_EVERY, this::refreshList);
        refreshList(listSources());
    }

    /** Some locations to ask for a newer list, in no order. */
    private List<URI> listSources() {
        List<PopList.Pop> from = new ArrayList<>(list.pops());
        from.removeIf(p -> p.host().isEmpty());
        Collections.shuffle(from);
        return from.stream().limit(MAX_LIST_SOURCES).map(ListRefresh::at).toList();
    }

    /** While no location can be reached: they may all have moved. */
    private void lookElsewhere() {
        if (sharing == null) return;
        if (!sharing.lost()) {
            lostGap = 0;
            return;
        }
        long now = Loop.now();
        if (refreshing || sharing.downFor() < (settings.test() ? LOST_AFTER / 30 : LOST_AFTER) || lostGap != 0 && now < lostNext) return;
        lostGap = lostGap == 0 ? LOST_FIRST_GAP : Math.min(lostGap * 2, LOST_LAST_GAP);
        lostNext = now + lostGap;
        refreshList(List.of(settings.listElsewhere()));
    }

    private void refreshList(List<URI> from) {
        if (refreshing) return;
        refreshing = true;
        long serial = list.serial();
        away(() -> ListRefresh.newer(http, from, serial, settings.listKeys(), store, log), newer -> {
            refreshing = false;
            if (newer == null) return;
            list = newer;
            if (sharing != null) sharing.list(newer);
            publish();
        }, e -> {
            refreshing = false;
            log.info("The list of locations could not be refreshed. The old one still works.");
        });
    }

    // The API.

    private static String reason(Exception e) {
        return e instanceof Api.Refused r ? r.code : e.getClass().getSimpleName();
    }

    /** The shared world that is on at this address: then it is no computer's game. */
    private Worlds.World sharedWorldAt(String address) {
        if (address.isEmpty()) return null;
        Worlds.World w = worlds.worldAt(address);
        return w != null && w.shared() ? w : null;
    }

    /** Asks who we are, and makes a guest if we are nobody. */
    private void ask() {
        if (asking) {
            askAgain = true;
            return;
        }
        askDue = false;
        asking = true;
        lastAsked = Loop.now();
        if (askTimer != null) askTimer.cancel();
        away(api::me, m -> {
            asking = false;
            known(m);
        }, this::apiFailed);
    }

    /** Not more than once in ten seconds, however often the locations give a reason to. */
    private void askSoon() {
        if (askTimer != null) askTimer.cancel();
        askTimer = loop.after(Math.max(0, lastAsked + 10_000 - Loop.now()), () -> {
            if (wantOpen) ask();
        });
    }

    private void known(Api.Me m) {
        health.trusted();
        Api.Me before = me;
        me = m;
        if (m.offer() != null && !m.offer().equals(remembered.offer())) {
            offer(m.offer());
            remembered = remembered.offer(m.offer());
            save();
        }
        if (m.pages() != null && !m.pages().equals(pages)) {
            pages = m.pages();
            remembered = remembered.pages(pages);
            save();
        }
        apiFails = suspended = full = false;
        apiFailures = 0;
        boolean ended = m.status().equals("ended");
        boolean has = !m.address().isEmpty() && !ended && !m.status().equals("none");
        // This computer's game is a shared world's now, at the same address.
        boolean account = !has && m.status().equals("account");
        Worlds.World taken = account ? sharedWorldAt(remembered.address()) : null;
        // Turned on here, it is the world open here; turned on elsewhere, the world open here needs a game.
        // A turn-on not answered yet may be why it is gone: asked again once it is.
        boolean turning = account && worlds.turningOn();
        boolean becameWorld = account && (turning || worlds.turnedOnAt(remembered.address()));
        if (turning) worlds.whenTurnedOn(() -> loop.execute(() -> {
            if (!closed) ask();
        }));
        if (has) worlds.turnOnOver();
        if (!has && !becameWorld) forgetAddress();
        if (ended) {
            signInNeeded = true;
        } else if (has) {
            signInNeeded = mayMakeGuest = false;
            noGame = Problem.NONE;
            if (!m.address().equals(remembered.address())) {
                remembered = remembered.address(m.address());
                save();
            }
            // The locations may have said "unknown" until now.
            if (sharing != null && (before == null || !before.status().equals(m.status()) || !before.address().equals(m.address()))) {
                sharing.registered();
            }
        } else if (hostingWorld) {
            // Not a problem: the hosted world is what is online.
            noGame = Problem.NONE;
        } else if (wantOpen && !turning && (mayMakeGuest || (taken != null && !becameWorld))) {
            // Only for a press of the button, or a game a world took from under the world open here:
            // otherwise it would change the address without being asked. So a computer whose game a
            // shared world took gets a game again when it next goes online.
            mayMakeGuest = false;
            asking = makingGuest = true;
            away(api::guest, g -> {
                asking = makingGuest = false;
                known(g);
            }, this::apiFailed);
            return;
        } else if (becameWorld) {
            noGame = Problem.NONE;
        } else if (wantOpen && m.status().equals("account")) {
            noGame = Problem.DELETED;
        } else if (wantOpen) {
            signInNeeded = true;
        }
        if (m.status().equals("guest") && m.guestUntil() > 0) {
            long left = m.guestUntil() * 1000 - System.currentTimeMillis();
            if (left > 0 && left < 30L * 24 * 3_600_000) askAt(left + 2_000);
        } else if (m.paused()) {
            // Deleting it changes nothing that the locations would tell us.
            askAt(PAUSED_EVERY);
        }
        if (askAgain) {
            askAgain = false;
            askSoon();
        }
        advance();
        for (Runnable r : afterMe) events.execute(r);
        afterMe.clear();
    }

    private void askAt(long ms) {
        if (askTimer != null) askTimer.cancel();
        askTimer = loop.after(ms, () -> {
            if (wantOpen) ask();
        });
    }

    private void apiFailed(Exception e) {
        asking = false;
        boolean noGuest = makingGuest;
        makingGuest = false;
        health.failed(e);
        long wait = Math.min(2_000L << Math.min(apiFailures++, 5), 60_000);
        if (e instanceof Api.Refused r) {
            switch (r.code) {
                case "sign_in_required", "limit_reached" -> {
                    // Signing in again would not help an account that is full.
                    if (me != null && me.status().equals("account")) noGame = Problem.NO_ROOM;
                    else signInNeeded = true;
                    forgetAddress();
                    advance();
                    return;
                }
                case "account_suspended" -> suspended = true;
                case "at_capacity" -> full = true;
                default -> apiFails = true;
            }
            wait = Math.max(wait, 30_000);
        } else {
            apiFails = true;
        }
        // It was not made, so the next try may make it.
        mayMakeGuest |= noGuest;
        // Those waiting to know who we are learn nothing now: they may ask again.
        for (Runnable r : afterMe) events.execute(r);
        afterMe.clear();
        if (apiFailures == 1) log.info("The Overlobby API can't be used now: " + reason(e));
        // Half to one and a half times: everybody's mod tries again after an outage.
        if (wantOpen) askAt((long) (wait * (0.5 + Math.random())));
        publish();
    }

    private void askBeside() {
        List<String> missing = BY_ITSELF.stream().filter(p -> beside.containsKey(p) && !me.ports().containsKey(p) && !besideAsked.contains(p)).toList();
        if (missing.isEmpty()) return;
        besideAsked.addAll(missing);
        away(() -> api.extras(missing), m -> {
            me = m;
            publish();
        }, e -> {
            log.info("No public port for " + String.join(", ", missing) + ": " + reason(e));
            // An answer stays the same until the next start; a failure may not.
            if (!(e instanceof Api.Refused)) loop.after(60_000, () -> {
                missing.forEach(besideAsked::remove);
                advance();
            });
        });
    }

    private void pollSignIn(long until) {
        if (signInTimer != null) signInTimer.cancel();
        int round = signInRound;
        signInTimer = loop.after(SIGN_IN_POLL, () -> {
            if (Loop.now() >= until) return;
            away(api::me, m -> {
                known(m);
                // A newer link has its own.
                if (round == signInRound && !m.status().equals("account")) pollSignIn(until);
            }, e -> {
                if (round == signInRound) pollSignIn(until);
            });
        });
    }

    private long askedForGame = Long.MIN_VALUE;

    /** The location's view of the game changed: the API knows more about it. */
    private void watchGame() {
        Link.Game g = sharing == null ? null : sharing.game();
        // A hosted world is another game than the one the API tells us of.
        if (me == null || hostingWorld) return;
        if (g == null) {
            if (sharing == null || !sharing.hasNoGame() || askedWhyNoGame) return;
            askedWhyNoGame = true;
            askSoon();
            return;
        }
        askedWhyNoGame = false;
        // On again at the website. Without this a cut line would read as "paused" later.
        if (me.paused() && g.state() == Link.READY) me = me.running();
        long seen = g.state() * 31L + g.address().hashCode();
        boolean differs = !g.address().isEmpty() && !me.address().isEmpty() && !g.address().equals(me.address())
                || g.state() == Link.ENDED && !me.status().equals("ended");
        if (!differs || seen == askedForGame) return;
        askedForGame = seen;
        askSoon();
    }

    // What there is to show.

    private void publish() {
        linksUp = sharing != null && sharing.up();
        signedIn = me == null ? null : me.status().equals("account");
        State next = look();
        if (next.equals(state)) return;
        Phase before = state.phase();
        state = next;
        if (next.phase() != before) {
            log.info("Overlobby: " + next.phase() + (next.problem() == Problem.NONE ? "" : " " + next.problem()));
        }
        for (Consumer<State> l : listeners) tell(l, next);
    }

    private void tell(Consumer<State> l, State s) {
        events.execute(() -> {
            try {
                l.accept(s);
            } catch (RuntimeException e) {
                log.warn("A listener failed: " + e.getClass().getSimpleName());
            }
        });
    }

    private State look() {
        Link.Game g = sharing == null ? null : sharing.game();
        String address = g != null && !g.address().isEmpty() ? g.address()
                : me != null && !me.address().isEmpty() ? me.address() : remembered.address();
        Problem problem = wantOpen ? problem(g) : apiFails ? health.problem() : Problem.NONE;
        Phase phase = !wantOpen ? Phase.CLOSED
                : problem == Problem.NONE && g != null && g.state() == Link.READY ? Phase.OPEN
                : problem == Problem.NONE && signIn(g) ? Phase.SIGN_IN
                : problem == Problem.NONE ? Phase.STARTING : Phase.PROBLEM;
        boolean account = me != null && me.status().equals("account");
        return new State(
                phase,
                problem,
                address,
                me == null || account ? 0 : me.guestUntil(),
                me == null ? "" : me.account(),
                sharing != null ? sharing.locations() : unmeasured(),
                remembered.site(),
                extras(),
                sharing == null ? state.newerVersion() : Text.newer(sharing.newest(), setup.modVersion()));
    }

    private List<Extra> extras() {
        if (hostingWorld) return worldExtras();
        if (!wantOpen || me == null || me.address().isEmpty()) return List.of();
        List<Extra> all = new ArrayList<>();
        for (String what : BY_ITSELF) {
            Integer port = me.ports().get(what);
            if (port == null) continue;
            boolean works = beside.containsKey(what) && sharing != null && (what.equals(VOTES) ? sharing.up() : sharing.udpWorks(what));
            // Bedrock players come to the port that its name has by itself.
            all.add(new Extra(what, what.equals(BEDROCK) ? me.address() : me.address() + ":" + port, works));
        }
        if (!me.page().isEmpty()) all.add(new Extra(me.pageOf(), me.page(), beside.containsKey(me.pageOf()) && sharing != null && sharing.up()));
        return List.copyOf(all);
    }

    /** What the hosted world has next to it, as the locations say: this computer's own game has other ports. */
    private List<Extra> worldExtras() {
        Link.Game g = sharing == null ? null : sharing.game();
        if (g == null || g.state() != Link.READY || g.address().isEmpty()) return List.of();
        return g.extras().stream()
                .filter(e -> e.transport() == Sharing.UDP && e.profile().equals(VOICE))
                .map(e -> new Extra(VOICE, g.address() + ":" + e.port(), beside.containsKey(VOICE) && sharing.udpWorks(VOICE)))
                .toList();
    }

    private boolean signIn(Link.Game g) {
        // Right after signing in the locations still have the guest for some seconds.
        if (g != null && g.state() == Link.ENDED) return me == null || !me.status().equals("account");
        return signInNeeded;
    }

    /** The one thing that keeps friends from joining, if it is one the person should know of. */
    private Problem problem(Link.Game g) {
        if (replaced || lock == null && elsewhere) return Problem.OPEN_ELSEWHERE;
        if (g != null && g.state() == Link.READY) return Problem.NONE;
        if (g != null && g.state() == Link.SUSPENDED || suspended) return Problem.SUSPENDED;
        if (sharing != null && !sharing.up()) {
            if (sharing.refused(Links.SUSPENDED)) return Problem.SUSPENDED;
            if (sharing.refused(Links.TOO_OLD)) return Problem.MOD_TOO_OLD;
        }
        if (noGame != Problem.NONE) return noGame;
        if (g == null && me != null && me.paused()) return Problem.PAUSED;
        if (signIn(g)) return Problem.NONE;
        if (full) return Problem.FULL;
        if (broken) return Problem.SERVICE_DOWN;
        if (sharing == null) return apiFails ? health.problem() : Problem.NONE;
        if (sharing.downFor() < PROBLEM_AFTER) return Problem.NONE;
        if (sharing.refused(Links.FULL)) return Problem.FULL;
        // Known to us but not yet to the locations: that takes some seconds.
        if (sharing.refused(Links.UNKNOWN_KEY) && me != null && !me.address().isEmpty() && sharing.downFor() < 3 * PROBLEM_AFTER) {
            return Problem.NONE;
        }
        return health.problem();
    }

    private List<Location> unmeasured() {
        if (list == null) return List.of();
        List<Location> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (PopList.Pop p : list.pops()) {
            if (p.usable() && seen.add(p.location())) all.add(new Location(p.location(), p.name(), OptionalInt.empty(), Use.NONE));
        }
        return List.copyOf(all);
    }
}
