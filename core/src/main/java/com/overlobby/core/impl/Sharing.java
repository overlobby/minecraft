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
import java.util.ArrayList;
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

/** A game that is shared: the connections {@link Links} asks for, the players, and what runs next to it. */
final class Sharing implements Links.Out {
    static final int MAX_PLAYERS = 200;
    /** Connections to what runs next to the game. A location lets through no more than this. */
    static final int MAX_VISITORS = 128;
    private static final long RESOLVE_WITHIN = 6_000;
    private static final long NEW_SESSION_EVERY = 15_000;
    /** A location takes 5 seconds for a connection to say who it is, and some for what is still on its way. */
    private static final long OLD_ONE_MAY_ARRIVE = 10_000;
    private static final int UDP = 17;

    /** What the owner wants to hear. Never called from inside a call to this class. */
    interface Listener {
        /** Something to show changed. */
        void changed();

        /** A location does not know the key, or no longer does. */
        void keyUnknown();

        /** Another computer connected with the same key. */
        void replaced();
    }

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
    private boolean ended;
    private long lastUp = started;
    private String newest = "";
    private Loop.Timer tick;

    Sharing(Loop loop, Executor work, Executor slow, Settings settings, PopList list, Keys.Pair identity, Link.Self self,
            Health health, Overlobby.Log log, Faces faces, Listener listener, String site, List<List<Integer>> last) {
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
        links = new Links(list.pops(), Loop.now(), this, random::nextInt, random::nextLong);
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
    }

    /** What runs next to the game, by profile. */
    void beside(Map<String, Overlobby.Local> now) {
        Map<String, Overlobby.Local> before = beside;
        beside = now;
        before.forEach((what, local) -> {
            if (local.udp() != null && !local.equals(now.get(what))) relay.moved(what);
        });
    }

    void choose(String site) {
        links.choose(site, Loop.now());
        tick();
    }

    void list(PopList list) {
        links.setPops(list.pops(), Loop.now());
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
    }

    /** Ends everything but the players who are on: they have connections of their own. */
    void leave() {
        if (ended) return;
        ended = true;
        if (tick != null) tick.cancel();
        for (Conn c : conns.values()) c.close();
        conns.clear();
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

    /** The game as the location in use has it, or null. */
    Link.Game game() {
        Conn c = inUse();
        return c == null || c.games.isEmpty() ? null : c.games.get(0);
    }

    /** The location in use told us our games, and there are none. */
    boolean hasNoGame() {
        Conn c = inUse();
        return c != null && c.toldGames && c.games.isEmpty();
    }

    /** Whether players get to {@code what} over UDP. */
    boolean udpWorks(String what) {
        Conn c = inUse();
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

    /** One connection to a location, from the search for its address to its end. */
    private final class Conn implements Link.Listener, UdpSession.Listener {
        private final long slot;
        private final PopList.Pop pop;
        private Link link;
        private UdpSession udp;
        private List<Link.Game> games = List.of();
        private boolean toldGames;
        private long askedSession = Long.MIN_VALUE / 2;
        private boolean askingSession;
        private boolean over;
        private Loop.Timer resolving;

        Conn(long slot, PopList.Pop pop) {
            this.slot = slot;
            this.pop = pop;
        }

        void dial() {
            resolving = loop.after(RESOLVE_WITHIN, () -> down(new UnknownHostException("no answer")));
            resolve(pop, addr -> {
                if (over) return;
                resolving.cancel();
                try {
                    link = new Link(loop, slow, settings.tls(), pop, addr, identity, self, links.epoch(), this);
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
            if (udp != null) udp.close(false);
            games = List.of();
            toldGames = false;
        }

        /** Ended by us or by the line, so the location may not know it yet. */
        private void giveUp() {
            if (!over) gaveUp.put(pop.id(), Loop.now());
            close();
        }

        void endUdp() {
            if (udp != null) udp.close(true);
        }

        private boolean stale() {
            return over || ended;
        }

        @Override
        public void up(String newestVersion) {
            health.trusted();
            if (!newestVersion.isEmpty()) newest = Text.clean(newestVersion, 32);
            links.up(slot, Loop.now());
            link.state(open);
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

        @Override
        public void open(byte[] id, long game, String what, InetSocketAddress from) {
            boolean play = what.isEmpty();
            Overlobby.Local local = beside.get(what);
            InetSocketAddress to = play ? new InetSocketAddress(Player.LOCALHOST, gamePort) : local == null ? null : local.tcp();
            Set<Player> all = play ? players : visitors;
            byte[] greeting = link.greeting(id);
            int no = !open || to == null ? Player.WORLD_CLOSED
                    : all.size() >= (play ? MAX_PLAYERS : MAX_VISITORS) ? Player.BUSY
                    : greeting == null || games.stream().noneMatch(g -> g.id() == game && g.state() == Link.READY) ? Player.ERROR
                    : 0;
            if (no == 0) {
                Link l = link;
                try {
                    boolean own = what.equals(Overlobby.BEDROCK);
                    all.add(new Player(loop, to, play || own ? from : null, faces, own, l::dialData, greeting,
                            reason -> l.openFailed(id, reason), all::remove));
                } catch (IOException e) {
                    no = Player.ERROR;
                }
            }
            if (no != 0) link.openFailed(id, no);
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
                if (g.state() != Link.READY) continue;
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
