package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Location;
import com.overlobby.core.Overlobby.Use;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** A game that is shared: the connections {@link Links} asks for, the players, and what runs next to it. */
final class Sharing implements Links.Out {
    /** Connections to what runs next to the game. A location lets through no more than this. */
    static final int MAX_VISITORS = 128;
    private static final long RESOLVE_WITHIN = 6_000;
    private static final long NEW_SESSION_EVERY = 15_000;
    /** A location takes 5 seconds for a connection to say who it is, and some for what is still on its way. */
    private static final long OLD_ONE_MAY_ARRIVE = 10_000;
    static final int UDP = 17;
    /** Visits at once, and how long one lasts that nobody uses. */
    static final int MAX_VISITS = 32;
    static final long VISIT_IDLE = 10 * 60_000;
    private static final long VISIT_CHECK = 5_000;
    /** How long after a connection the game may say why it ended. */
    static final long TELLS_WITHIN = 10_000;
    /** The names of the game's texts. Not the texts: those can say anything, also who somebody is. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    /** TURNED_AWAY and LEFT in a second. */
    private static final int MAX_AWAY = 10;

    /** What the owner wants to hear. Never called from inside a call to this class. */
    interface Listener {
        /** Something to show changed. */
        void changed();

        /** A location does not know the key, or no longer does. */
        void keyUnknown();

        /** Another computer connected with the same key. */
        void replaced();

        /**
         * A location answered HOST for the hosted world: {@code result} of PROTOCOL 12. {@code taken}: it had
         * answered 0 to this term's HOST before, so a 4 says the world left its config.
         */
        default void hosting(int result, long term, boolean taken) {}

        /** A location changed how to connect. */
        default void tuned(Tuning now) {}
    }

    /** No HOSTING within this of HOST counts as 6, and 6 means: HOST again after this. */
    static final long HOST_AGAIN = 5_000;
    /** UNHOST goes at most this often, 5 s apart, until a location answers it. */
    static final int UNHOST_TRIES = 12;

    /** A player's id, and the link it came on. */
    private record Came(Link link, byte[] id) {}

    /** The shared world this computer hosts, with its permission. */
    private record Hosted(long game, byte[] permission, long term) {}

    private Hosted hosted;

    private final Loop loop;
    private final Executor work;
    private final Executor slow;
    private final Settings settings;
    private final Keys.Pair identity;
    private final Link.Self self;
    private final Health health;
    private final Overlobby.Log log;
    private final Listener listener;
    private final Faces faces;
    private final Links links;
    private final UdpRelay relay;
    private final Map<Long, Conn> conns = new HashMap<>();
    /** Connections to locations that have players for us, by location (PROTOCOL 2.1). */
    private final Map<Integer, Visit> visits = new HashMap<>();
    private Tuning tuning;
    private final Set<Player> players = new HashSet<>();
    private final Set<Player> visitors = new HashSet<>();
    private Map<String, Overlobby.Local> beside = Map.of();
    private final Set<Probe> probes = new HashSet<>();
    private final Pings pings;
    /** When we last gave up a connection to each location. */
    private final Map<Integer, Long> gaveUp = new HashMap<>();
    private final long started = Loop.now();

    private int gamePort;
    private boolean open;
    private int lastRun;
    private boolean ended;
    private long lastUp = started;
    private String newest = "";
    private Loop.Timer tick;
    /** Who came to the game, oldest first, until a while after they left: it may say why only then. */
    private final Map<Player, Came> came = new LinkedHashMap<>();
    private long awaySince = started;
    private int away;

    Sharing(Loop loop, Executor work, Executor slow, Settings settings, PopList list, Keys.Pair identity, Link.Self self,
            Health health, Overlobby.Log log, Faces faces, Listener listener, Tuning tuning, String site, List<List<Integer>> last) {
        this.loop = loop;
        this.work = work;
        this.slow = slow;
        this.settings = settings;
        this.identity = identity;
        this.self = self;
        this.health = health;
        this.log = log;
        this.listener = listener;
        this.faces = faces;
        relay = new UdpRelay(loop, faces, UdpRelay.IDLE);
        SecureRandom random = new SecureRandom();
        this.tuning = tuning;
        links = new Links(list.pops(), tuning.links(), Loop.now(), this, random::nextInt, random::nextLong);
        pings = new Pings();
        if (!site.isEmpty()) links.choose(site, Loop.now());
        links.recall(last);
        loop.execute(this::tick);
    }

    // What the owner says.

    void game(int port, boolean open) {
        gamePort = port;
        if (this.open == open) return;
        this.open = open;
        for (Conn c : conns.values()) if (c.link != null) c.link.state(open);
        for (Visit v : visits.values()) if (v.link != null) v.link.state(open);
    }

    /** What runs next to the game, by profile. */
    void beside(Map<String, Overlobby.Local> now) {
        Map<String, Overlobby.Local> before = beside;
        beside = now;
        before.forEach((what, local) -> {
            if (local.udp() != null && !local.equals(now.get(what))) relay.moved(what);
        });
    }

    /** For the first location reached: how the last game ended. */
    void lastRun(int how) {
        lastRun = how;
    }

    /**
     * The game did not let somebody in who came through us. Said to the location in use, and only so often:
     * anyone can try to join, and it must not fill the connection.
     */
    void turnedAway(Overlobby.TurnedAway why) {
        Conn c = inUse();
        if (c != null && c.link != null && mayTell()) c.link.turnedAway(why.code);
    }

    private boolean mayTell() {
        long now = Loop.now();
        if (now - awaySince >= 1_000) {
            awaySince = now;
            away = 0;
        }
        return away++ < MAX_AWAY;
    }

    /** The game parted with who has this port, for {@code text}. Said once, where they came from. */
    void left(int port, Overlobby.Stage at, String text) {
        Player who = null;
        // A port may be used again: the last one has it.
        for (Player p : came.keySet()) if (p.port() == port) who = p;
        if (who == null) return;
        Came c = came.remove(who);
        if (mayTell()) c.link.left(c.id, at.code, NAME.matcher(text).matches() ? text : "");
    }

    /** A player of the game itself got a connection to it. */
    private void came(Player p, Link link, byte[] id) {
        came.put(p, new Came(link, id));
        p.whenGone = () -> loop.after(TELLS_WITHIN, () -> came.remove(p));
    }

    /** From now on every link hosts this shared world (PROTOCOL 12): HOST at once and on every new link. */
    void host(long game, byte[] permission, long term) {
        hosted = new Hosted(game, permission.clone(), term);
        for (Conn c : conns.values()) c.host();
    }

    /** No link hosts it any more. */
    void unhost() {
        unhost(null);
    }

    /** What runs once no link waits for a location to answer UNHOST; null none. */
    private Runnable unhosted;

    /** As {@link #unhost()}; {@code then} runs on the loop once every link's location answered it or gave up. */
    void unhost(Runnable then) {
        Hosted h = hosted;
        hosted = null;
        if (h != null) for (Conn c : conns.values()) c.unhost(h.game);
        if (then != null) {
            Runnable before = unhosted;
            unhosted = before == null ? then : () -> {
                before.run();
                then.run();
            };
        }
        checkUnhosted();
    }

    private void checkUnhosted() {
        if (unhosted == null) return;
        for (Conn c : conns.values()) if (!c.over && c.unhosting != 0) return;
        Runnable r = unhosted;
        unhosted = null;
        r.run();
    }

    void choose(String site) {
        links.choose(site, Loop.now());
        tick();
    }

    void list(PopList list) {
        links.setPops(list.pops(), Loop.now());
        for (Visit v : List.copyOf(visits.values())) {
            if (links.candidates().stream().noneMatch(c -> c.pop.id() == v.pop.id())) v.leave();
        }
        tick();
    }

    void registered() {
        links.registered(Loop.now());
        tick();
    }

    /** Says goodbye to the locations. Players who are on stay until {@link #end}. */
    void goodbye() {
        open = false;
        for (Conn c : conns.values()) {
            if (c.link != null) c.link.sayBye();
            c.endUdp();
        }
        for (Visit v : visits.values()) if (v.link != null) v.link.sayBye();
    }

    /** Ends everything but the players who are on: they have connections of their own. */
    void leave() {
        if (ended) return;
        ended = true;
        if (tick != null) tick.cancel();
        for (Conn c : conns.values()) c.close();
        conns.clear();
        for (Visit v : List.copyOf(visits.values())) v.close();
        for (Probe p : List.copyOf(probes)) p.close();
        relay.closeAll();
        pings.close();
    }

    void end() {
        leave();
        for (Player p : List.copyOf(players)) p.close();
        for (Player p : List.copyOf(visitors)) p.close();
    }

    // What there is to show.

    int players() {
        return players.size();
    }

    boolean up() {
        return links.slots().stream().anyMatch(Links.Slot::up);
    }

    /** How long nothing has been connected. */
    long downFor() {
        return up() ? 0 : Loop.now() - lastUp;
    }

    /** Nothing is connected, and nobody who proved to be a location turned us away. */
    boolean lost() {
        return links.slots().stream().noneMatch(s -> s.up() || s.refusal != 0);
    }

    /** Whether a connection was turned away for this reason and has not come up since. */
    boolean refused(int code) {
        return links.slots().stream().anyMatch(s -> s.refusal == code);
    }

    String newest() {
        return newest;
    }

    List<List<Integer>> linked() {
        return links.linked();
    }

    /** The game as the location in use has it, or null. While a shared world is hosted, that one's. */
    Link.Game game() {
        Conn c = telling();
        if (c == null || c.games.isEmpty()) return null;
        return hosted != null ? c.world() : c.games.get(0);
    }

    /**
     * Whose word on the game counts: the location in use. One may hear of a shared world later than another,
     * and its players come through either, so while the one in use doesn't have it, any that does.
     */
    private Conn telling() {
        Conn c = inUse();
        if (hosted == null || c != null && c.world() != null) return c;
        return conns.values().stream().filter(o -> o.world() != null).findFirst().orElse(c);
    }

    /** The location in use told us our games, and there are none. */
    boolean hasNoGame() {
        Conn c = inUse();
        return c != null && c.toldGames && c.games.isEmpty();
    }

    /** Whether players get to {@code what} over UDP. */
    boolean udpWorks(String what) {
        Conn c = telling();
        return c != null && c.udp != null && c.udp.working() && c.hasUdp(what);
    }

    private Conn inUse() {
        Links.Slot a = links.active();
        return a == null || !a.up() ? null : conns.get(a.id);
    }

    List<Location> locations() {
        Map<String, Location> all = new LinkedHashMap<>();
        for (Links.Candidate c : links.candidates()) {
            Use use = Use.NONE;
            Round.Score score = links.score(c);
            OptionalInt ping = score == null ? OptionalInt.empty() : OptionalInt.of(score.rttMs());
            for (Links.Slot s : links.slots()) {
                if (s.at != c || !s.up()) continue;
                use = s == links.active() ? Use.IN_USE : Use.BACKUP;
                if (s.rttUs >= 0) ping = OptionalInt.of((int) Math.min((s.rttUs + 500) / 1000, Integer.MAX_VALUE));
            }
            all.merge(c.pop.location(), new Location(c.pop.location(), c.pop.name(), ping, use), Sharing::both);
        }
        return List.copyOf(all.values());
    }

    /** Two machines of one location are one line: the one in use counts, else the quicker one. */
    private static Location both(Location a, Location b) {
        if (a.use() != b.use()) {
            Location used = a.use() == Use.IN_USE || a.use() == Use.BACKUP && b.use() == Use.NONE ? a : b;
            return new Location(a.site(), a.name(), used.pingMs(), used.use());
        }
        if (b.pingMs().isEmpty() || a.pingMs().isPresent() && a.pingMs().getAsInt() <= b.pingMs().getAsInt()) return a;
        return new Location(a.site(), a.name(), b.pingMs(), a.use());
    }

    // What Links wants.

    private void tick() {
        if (ended) return;
        if (tick != null) tick.cancel();
        links.poll(Loop.now(), System.currentTimeMillis());
        tick = loop.after(Math.max(1, links.nextWakeup() - Loop.now()), this::tick);
        listener.changed();
    }

    @Override
    public void connect(long slot, PopList.Pop pop) {
        Conn old = conns.get(slot);
        if (old != null) old.giveUp();
        Conn c = new Conn(slot, pop);
        conns.put(slot, c);
        c.dial();
    }

    @Override
    public void disconnect(long slot) {
        Conn c = conns.remove(slot);
        if (c == null) return;
        if (c.link != null) c.link.sayBye();
        c.endUdp();
        c.giveUp();
    }

    @Override
    public void role(long slot, boolean inUse, long epoch) {
        Conn c = conns.get(slot);
        if (c == null) return;
        if (c.link != null) c.link.role(inUse, epoch);
        if (c.udp != null) c.udp.role(inUse, epoch);
    }

    @Override
    public void ping(PopList.Pop pop, byte[] packet) {
        pings.send(pop, packet);
    }

    @Override
    public void probe(PopList.Pop pop) {
        resolve(pop, addr -> {
            if (ended) return;
            try {
                probes.add(new Probe(pop, addr));
            } catch (IOException e) {
                health.failed(e);
            }
        }, health::failed);
    }

    /** Asks for the address elsewhere, because that may take long, and answers here. */
    private void resolve(PopList.Pop pop, Consumer<InetSocketAddress> found, Consumer<Exception> failed) {
        work.execute(() -> {
            try {
                InetAddress[] all = InetAddress.getAllByName(pop.host());
                InetAddress a = Arrays.stream(all).filter(Inet4Address.class::isInstance).findFirst().orElse(all[0]);
                // Says nothing about the network: names are remembered for a while.
                loop.execute(() -> found.accept(new InetSocketAddress(a, pop.port())));
            } catch (UnknownHostException | SecurityException e) {
                loop.execute(() -> failed.accept(e));
            }
        });
    }

    /** A connection to a location, from the search for its address to its end, and the players who come over it. */
    private abstract class Way implements Link.Listener {
        final PopList.Pop pop;
        final boolean visit;
        Link link;
        List<Link.Game> games = List.of();
        boolean over;
        private Loop.Timer resolving;

        Way(PopList.Pop pop, boolean visit) {
            this.pop = pop;
            this.visit = visit;
        }

        void dial() {
            resolving = loop.after(RESOLVE_WITHIN, () -> down(new UnknownHostException("no answer")));
            resolve(pop, addr -> {
                if (over) return;
                resolving.cancel();
                try {
                    link = new Link(loop, slow, settings.tls(), pop, addr, identity, self, links.epoch(), visit,
                            () -> tuning.deadAfterMs(), this);
                } catch (IOException | RuntimeException e) {
                    down(e);
                }
            }, e -> {
                if (!over) down(e);
            });
        }

        void close() {
            over = true;
            resolving.cancel();
            if (link != null) link.close();
            games = List.of();
        }

        boolean stale() {
            return over || ended;
        }

        /** Somebody comes over it. */
        void used(Player p) {}

        @Override
        public void open(byte[] id, long game, String what, InetSocketAddress from) {
            boolean play = what.isEmpty();
            Overlobby.Local local = beside.get(what);
            InetSocketAddress to = play ? new InetSocketAddress(Player.LOCALHOST, gamePort) : local == null ? null : local.tcp();
            Set<Player> all = play ? players : visitors;
            byte[] greeting = link.greeting(id);
            int no = to == null ? Player.WORLD_CLOSED : refusal(game, play, greeting);
            if (no == 0) {
                Link l = link;
                try {
                    boolean own = what.equals(Overlobby.BEDROCK);
                    Player p = new Player(loop, to, play || own ? from : null, faces, own, l::dialData, greeting,
                            reason -> l.openFailed(id, reason), all::remove);
                    all.add(p);
                    if (play) came(p, l, id);
                    used(p);
                } catch (IOException e) {
                    no = Player.ERROR;
                }
            }
            if (no != 0) link.openFailed(id, no);
        }

        @Override
        public void join(byte[] id, long game, InetSocketAddress from) {
            byte[] greeting = link.plainGreeting(id);
            int no = refusal(game, true, greeting);
            if (no == 0) {
                try {
                    Joining j = new Joining(loop, new InetSocketAddress(Player.LOCALHOST, gamePort), from, faces, link, id,
                            greeting, tuning.loginBytes(), players::remove);
                    players.add(j);
                    came(j, link, id);
                    used(j);
                    j.start();
                } catch (IOException e) {
                    no = Player.ERROR;
                }
            }
            if (no != 0) link.openFailed(id, no);
        }

        /** Why nobody can come in now; 0 if they can. */
        private int refusal(long game, boolean play, byte[] greeting) {
            boolean other = hosted != null && play && game != hosted.game;
            return !open || other ? Player.WORLD_CLOSED
                    : play && players.size() >= tuning.maxPlayers() || !play && visitors.size() >= MAX_VISITORS ? Player.BUSY
                    : greeting == null || games.stream().noneMatch(g -> g.id() == game && g.state() == Link.READY) ? Player.ERROR
                    : 0;
        }
    }

    /**
     * A connection to a location that has players for us, next to those of {@link Links}: they take the short
     * way. The location in use asks for it (COME). It is not made again by itself.
     */
    private final class Visit extends Way {
        private long lastUsed = Loop.now();
        /** Who came over it and is still here. */
        private final Set<Player> mine = new HashSet<>();

        Visit(PopList.Pop pop) {
            super(pop, true);
            loop.after(VISIT_CHECK, this::check);
        }

        /** Whether it still has a use. */
        private void check() {
            if (stale()) return;
            mine.removeIf(p -> !players.contains(p) && !visitors.contains(p));
            if (!mine.isEmpty()) lastUsed = Loop.now();
            boolean linked = links.slots().stream().anyMatch(s -> s.up() && s.at.pop.id() == pop.id());
            // A link there does the same.
            if ((link == null || !link.busy()) && (linked || Loop.now() - lastUsed >= VISIT_IDLE)) leave();
            else loop.after(VISIT_CHECK, this::check);
        }

        void leave() {
            if (link != null) link.sayBye();
            close();
        }

        @Override
        void close() {
            super.close();
            visits.remove(pop.id(), this);
        }

        @Override
        void used(Player p) {
            lastUsed = Loop.now();
            mine.add(p);
        }

        @Override
        public void up(String newestVersion) {
            link.state(open);
        }

        @Override
        public void refused(int code) {
            close();
        }

        @Override
        public void down(Throwable why) {
            // Says nothing about the network: the links do.
            close();
        }

        @Override
        public void bye(int reason) {
            close();
        }

        @Override
        public void games(List<Link.Game> games) {
            this.games = games;
        }

        @Override
        public void session(Link.Session s) {}

        @Override
        public void rtt(long micros) {}
    }

    /** One of {@link Links}'. */
    private final class Conn extends Way implements UdpSession.Listener {
        private final long slot;
        private UdpSession udp;
        private boolean toldGames;
        private long askedSession = Long.MIN_VALUE / 2;
        /** When HOST went out on this link and no HOSTING came yet; MIN_VALUE: none waiting. */
        private long hostedAt = Long.MIN_VALUE;
        /** The term this location answered 0 to; 0 none. */
        private long took;
        private Loop.Timer hostTimer;
        /** The game UNHOST went out for and no HOSTING 5 came yet; 0 none. */
        private long unhosting;
        private Loop.Timer unhostTimer;
        private boolean askingSession;

        Conn(long slot, PopList.Pop pop) {
            super(pop, false);
            this.slot = slot;
        }

        @Override
        public void come(int id) {
            if (stale() || !open || visits.containsKey(id) || visits.size() >= MAX_VISITS) return;
            // A link there does the same, or will in a moment.
            if (links.slots().stream().anyMatch(s -> s.phase != Links.Phase.WAITING && s.at.pop.id() == id)) return;
            // Only the signed list says what may be connected to.
            links.candidates().stream().map(c -> c.pop).filter(p -> p.id() == id).findFirst().ifPresent(p -> {
                Visit v = new Visit(p);
                visits.put(id, v);
                v.dial();
            });
        }

        @Override
        public void settings(Map<Integer, Long> values) {
            if (stale()) return;
            Tuning now = tuning;
            for (Map.Entry<Integer, Long> e : values.entrySet()) now = now.with(e.getKey(), e.getValue());
            if (now.equals(tuning)) return;
            tuning = now;
            links.want(now.links(), Loop.now());
            listener.tuned(now);
            tick();
        }

        /** HOST on this link, if one is up and a world is hosted; again after 5 s until it is answered. */
        void host() {
            Hosted h = hosted;
            if (h == null || link == null || !link.up() || stale()) return;
            boolean wasUnhosting = unhosting != 0;
            unhosting = 0;
            if (unhostTimer != null) unhostTimer.cancel();
            link.host(h.game, h.permission);
            hostedAt = Loop.now();
            if (hostTimer != null) hostTimer.cancel();
            hostTimer = loop.after(HOST_AGAIN, () -> {
                // No answer within 5 s counts as "not ready".
                if (hostedAt != Long.MIN_VALUE && hosted == h) host();
            });
            // No UNHOST waits on this link any more: what waits for every link may run.
            if (wasUnhosting) checkUnhosted();
        }

        /**
         * UNHOST on this link, again every 5 s until the location says it no longer hosts it (HOSTING 5,
         * or 1) or the connection ends: a dropped UNHOST would leave this link hosting (PROTOCOL 12).
         */
        void unhost(long game) {
            unhost(game, UNHOST_TRIES);
        }

        private void unhost(long game, int tries) {
            hostedAt = Long.MIN_VALUE;
            if (hostTimer != null) hostTimer.cancel();
            if (link == null || !link.up() || stale()) {
                // The connection ended: its location hosts nothing on it.
                if (unhosting == game) {
                    unhosting = 0;
                    checkUnhosted();
                }
                return;
            }
            unhosting = game;
            link.unhost(game);
            if (unhostTimer != null) unhostTimer.cancel();
            // A location answers no UNHOST on a link it no longer takes as the host's: a minute is enough, as
            // 45 s without a host link count as gone anyway.
            unhostTimer = loop.after(HOST_AGAIN, () -> {
                Hosted now = hosted;
                if (unhosting != game || now != null && now.game == game) return;
                if (tries > 1) {
                    unhost(game, tries - 1);
                } else {
                    unhosting = 0;
                    checkUnhosted();
                }
            });
        }

        @Override
        public void hosting(long game, long term, int result) {
            if (unhosting != 0 && game == unhosting && (result == 5 || result == 1)) {
                unhosting = 0;
                if (unhostTimer != null) unhostTimer.cancel();
                checkUnhosted();
            }
            Hosted h = hosted;
            if (h == null || game != h.game || stale()) return;
            // A 0 for an earlier HOST of this game (a claim before this one): no location took this term yet,
            // and this HOST still waits for its answer.
            if (result == 0 && term != h.term) return;
            boolean taken = took == h.term;
            took = result == 0 ? h.term : 0;
            hostedAt = Long.MIN_VALUE;
            if (hostTimer != null) hostTimer.cancel();
            // Not yet: not ready (6), or the location's config doesn't have this key (3) or world (4) yet,
            // as when a world was just shared. HOST again in 5 s for as long as this link should host.
            if (result == 6 || result == 3 || result == 4) {
                hostTimer = loop.after(HOST_AGAIN, () -> {
                    if (hosted == h) host();
                });
            }
            listener.hosting(result, term, taken);
        }

        @Override
        void close() {
            super.close();
            if (hostTimer != null) hostTimer.cancel();
            if (unhostTimer != null) unhostTimer.cancel();
            if (udp != null) udp.close(false);
            toldGames = false;
            checkUnhosted();
        }

        /** Ended by us or by the line, so the location may not know it yet. */
        private void giveUp() {
            if (!over) gaveUp.put(pop.id(), Loop.now());
            close();
        }

        void endUdp() {
            if (udp != null) udp.close(true);
        }

        @Override
        public void up(String newestVersion) {
            health.trusted();
            if (!newestVersion.isEmpty()) newest = Text.clean(newestVersion, 32);
            links.up(slot, Loop.now());
            // Before STATE, so that a host that is loading counts as there.
            host();
            link.state(open);
            if (lastRun != LastRun.CLOSED) link.lastRun(lastRun);
            lastRun = LastRun.CLOSED;
            tick();
        }

        @Override
        public void refused(int code) {
            if (stale()) return;
            health.trusted();
            boolean was = wasUp();
            close();
            links.refused(slot, code, Loop.now());
            if (code == Links.UNKNOWN_KEY) listener.keyUnknown();
            if (was) lastUp = Loop.now();
            tick();
        }

        @Override
        public void down(Throwable why) {
            if (stale()) return;
            health.failed(why);
            boolean was = wasUp();
            giveUp();
            links.down(slot, Loop.now());
            if (was) {
                lastUp = Loop.now();
                log.info("The connection to " + pop.name() + " ended.");
            }
            tick();
        }

        private boolean wasUp() {
            return links.slots().stream().anyMatch(s -> s.id == slot && s.up());
        }

        @Override
        public void bye(int reason) {
            switch (reason) {
                case Link.BYE_DRAINING -> refused(Links.DRAINING);
                case Link.BYE_REPLACED -> replaced();
                case Link.BYE_KEY_REMOVED -> refused(Links.UNKNOWN_KEY);
                default -> down(new IOException("closed by the location"));
            }
        }

        private void replaced() {
            if (stale()) return;
            Long before = gaveUp.remove(pop.id());
            if (before != null && Loop.now() - before < OLD_ONE_MAY_ARRIVE) {
                // Our own last one, which got there only now.
                down(new IOException("replaced by an older connection"));
                gaveUp.remove(pop.id());
                return;
            }
            close();
            listener.replaced();
        }

        @Override
        public void games(List<Link.Game> games) {
            this.games = games;
            toldGames = true;
            listener.changed();
        }

        @Override
        public void rtt(long micros) {
            links.rtt(slot, micros);
        }

        /** The hosted shared world as this location has it, or null. */
        private Link.Game world() {
            Hosted h = hosted;
            return h == null ? null : games.stream().filter(g -> g.id() == h.game).findFirst().orElse(null);
        }

        boolean hasUdp(String what) {
            return games.stream().anyMatch(g -> g.extras().stream().anyMatch(e -> e.transport() == UDP && e.profile().equals(what)));
        }

        @Override
        public void session(Link.Session s) {
            if (udp != null) udp.close(false);
            udp = null;
            if (s.id == 0) return;
            // Only machines of the signed list are ever sent anything.
            if (s.port == 0 || pop.addrs().stream().noneMatch(a -> Arrays.equals(a, s.addr))) {
                log.warn("Voice chat and Bedrock players are off: " + pop.name() + " gave an address that is not in the list.");
                return;
            }
            Links.Slot a = links.active();
            try {
                udp = new UdpSession(loop, s, a != null && a.id == slot, links.epoch(), this);
            } catch (IOException e) {
                askSession();
            }
        }

        @Override
        public void packet(UdpSession from, byte[] buffer, int at, int length) {
            InnerUdp p = InnerUdp.read(buffer, at, length);
            if (p == null) return;
            for (Link.Game g : games) {
                // While a shared world is hosted, this computer's own game is closed (PROTOCOL 12).
                if (g.state() != Link.READY || hosted != null && g.id() != hosted.game) continue;
                for (Link.Extra e : g.extras()) {
                    if (e.transport() == UDP && e.port() == p.toPort) {
                        Overlobby.Local local = beside.get(e.profile());
                        if (local == null || local.udp() == null) return;
                        relay.in(from, buffer, p, e.profile(), local.udp(), self.server() && e.profile().equals(Overlobby.BEDROCK));
                        return;
                    }
                }
            }
        }

        @Override
        public void changed() {
            listener.changed();
        }

        @Override
        public void lost() {
            askSession();
        }

        private void askSession() {
            if (askingSession || stale() || link == null || !link.up()) return;
            long wait = askedSession + NEW_SESSION_EVERY - Loop.now();
            if (wait <= 0) {
                askedSession = Loop.now();
                link.newSession();
                return;
            }
            askingSession = true;
            loop.after(wait, () -> {
                askingSession = false;
                if (udp == null || udp.closed() || !udp.working()) askSession();
            });
        }
    }

    /** The socket that measures the locations. */
    private final class Pings implements Loop.Ready {
        private final ByteBuffer in = ByteBuffer.allocate(2048);
        private DatagramChannel channel;

        private void send(PopList.Pop pop, byte[] packet) {
            try {
                if (channel == null) {
                    channel = DatagramChannel.open(UdpSession.IPV4);
                    loop.register(channel, SelectionKey.OP_READ, this);
                }
                channel.send(ByteBuffer.wrap(packet), new InetSocketAddress(InetAddress.getByAddress(pop.addrs().get(0)), settings.udpPort()));
            } catch (IOException e) {
                // A missing answer says the same.
            }
        }

        @Override
        public void ready() throws IOException {
            boolean any = false;
            for (int n = 0; n < 64; n++) {
                in.clear();
                if (channel.receive(in) == null) break;
                any |= links.measured(Loop.now(), in.array(), in.position());
            }
            if (any) {
                health.heard();
                tick();
            }
        }

        @Override
        public void failed(Throwable t) {
            close();
        }

        private void close() {
            Loop.close(channel);
            channel = null;
        }
    }

    /** Measures how long a TCP connection takes, where UDP does not get through. */
    private final class Probe implements Loop.Ready {
        private final PopList.Pop pop;
        private final SocketChannel channel = SocketChannel.open();
        private final long started = Loop.now();

        Probe(PopList.Pop pop, InetSocketAddress addr) throws IOException {
            this.pop = pop;
            try {
                channel.configureBlocking(false);
                // Connected at once only on this very computer; the selector reports it all the same.
                boolean now = channel.connect(addr);
                loop.register(channel, now ? SelectionKey.OP_WRITE : SelectionKey.OP_CONNECT, this);
                loop.after(RESOLVE_WITHIN, this::close);
            } catch (IOException | RuntimeException e) {
                channel.close();
                throw e;
            }
        }

        @Override
        public void ready() throws IOException {
            channel.finishConnect();
            health.heard();
            close();
            links.probed(pop.id(), (int) (Loop.now() - started));
            tick();
        }

        @Override
        public void failed(Throwable t) {
            health.failed(t);
            close();
        }

        private void close() {
            probes.remove(this);
            Loop.close(channel);
        }
    }
}
