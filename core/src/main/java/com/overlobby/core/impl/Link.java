package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;
import javax.net.ssl.SSLContext;

/** A control connection to a location: a link, or a visit to one that has players for us (PROTOCOL 2.1). */
final class Link implements NetConn.Listener {
    static final String ALPN = "ovmod/1";
    static final String DATA_ALPN = "ovmod-data/1";

    static final int BYE_CLOSING = 1;
    static final int BYE_DRAINING = 2;
    static final int BYE_REPLACED = 3;
    static final int BYE_KEY_REMOVED = 4;

    static final int READY = 1;
    static final int SUSPENDED = 2;
    static final int ENDED = 3;

    private static final int HELLO = 0x01;
    private static final int AUTH = 0x02;
    private static final int WELCOME = 0x03;
    private static final int REFUSED = 0x04;
    private static final int PING = 0x05;
    private static final int PONG = 0x06;
    private static final int ROLE = 0x07;
    private static final int GAMES = 0x08;
    private static final int STATE = 0x09;
    private static final int OPEN = 0x0a;
    private static final int OPEN_FAILED = 0x0b;
    private static final int BYE = 0x0c;
    private static final int SESSION = 0x0d;
    private static final int NEW_SESSION = 0x0e;
    private static final int HOST = 0x0f;
    private static final int HOSTING = 0x10;
    private static final int UNHOST = 0x11;
    private static final int JOIN = 0x12;
    private static final int LOGIN = 0x13;
    private static final int LOGIN_END = 0x14;
    private static final int TURNED_AWAY = 0x15;
    private static final int COME = 0x16;
    private static final int SETTINGS = 0x17;
    private static final int LEFT = 0x18;
    private static final int LAST_RUN = 0x19;

    // The role in AUTH.
    private static final int IN_USE = 1;
    private static final int TO_SPARE = 2;
    private static final int VISIT = 3;

    // In STATE.
    private static final int TELL_PLAYERS = 1;
    private static final int TAKES_JOIN = 2;
    private static final int COMES = 4;
    /** In LOGIN. */
    private static final int LAST = 1;

    private static final int MAX_FRAME = 4096;
    /** Frames that wait to go out. Nothing here is ever this much unless the connection is stuck. */
    private static final int MAX_WAITING = 1024;
    /** Past it a login fails, long before the connection does. */
    private static final int MAX_WAITING_LOGIN = 512;
    /** What a LOGIN frame has room for after its type, id and flags. */
    private static final int MAX_LOGIN_BYTES = MAX_FRAME - 1 - 16 - 1;
    /** So many plain connections in a row that could not be made: something here lets none through. */
    private static final int MAX_PLAIN_FAILURES = 3;
    private static final long UP_WITHIN = 6_000;
    private static final long PING_AFTER = 1_000;
    /** Also while other frames keep it alive, as the round trip is wanted. */
    private static final long PING_AT_LEAST = 2_000;

    private static final byte[] AUTH_CONTEXT = "overlobby mod auth v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DATA_CONTEXT = "overlobby mod data v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PLAIN_CONTEXT = "overlobby mod plain v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PLAIN_MAGIC = {0, 'O', 'V', 'D'};

    record Extra(String profile, int transport, int port) {}

    record Game(long id, String address, String profile, int state, List<Extra> extras) {}

    /** Never printed: it holds the session's key. */
    static final class Session {
        final long id;
        final byte[] key;
        final int mtu;
        final byte[] addr;
        final int port;

        Session(Bytes r) throws Bytes.Malformed {
            id = r.u64();
            key = r.bytes(16);
            mtu = r.u16();
            addr = r.bytes(4);
            port = r.u16();
        }
    }

    interface Listener {
        void up(String newestVersion);

        void refused(int code);

        /** Ended, or never came up. */
        void down(Throwable why);

        void bye(int reason);

        void games(List<Game> games);

        /**
         * @param what   the profile of what runs next to the game, empty for the game itself
         * @param player where they come from, null if not told
         */
        void open(byte[] id, long game, String what, InetSocketAddress player);

        /**
         * A player of the game itself, who logs in over this connection.
         *
         * @param player where they come from, null if not told
         */
        void join(byte[] id, long game, InetSocketAddress player);

        void session(Session s);

        void rtt(long micros);

        /** The answer to HOST, and every change of it (PROTOCOL 12). */
        default void hosting(long game, long term, int result) {}

        /** Another location has players for this mod. */
        default void come(int pop) {}

        /** SETTINGS, by number. */
        default void settings(Map<Integer, Long> values) {}
    }

    /** A player who is logging in over this connection. */
    interface Login {
        void login(byte[] data, boolean last);

        /** Ended by the location, or with this connection. */
        void close();
    }

    /** The game this mod is for, by its profile. */
    static final String GAME = "minecraft-java";

    /** What the mod says about itself. */
    record Self(boolean server, String modVersion, String minecraftVersion, String loader) {}

    private final Loop loop;
    private final PopList.Pop pop;
    private final Keys.Pair identity;
    private final Self self;
    private final Listener listener;
    private final TlsConn conn;
    private final InetSocketAddress addr;
    private final Executor slow;
    private final SSLContext tls;
    private final boolean visit;
    private final IntSupplier deadAfter;
    private final Loop.Timer deadline;

    /** By id, until they play. */
    private final Map<ByteBuffer, Login> logins = new HashMap<>();
    private final ArrayDeque<byte[]> waiting = new ArrayDeque<>();
    private final ByteBuffer in = ByteBuffer.allocate(2 + MAX_FRAME);
    private byte[] secret;
    private boolean inUse;
    private long epoch;
    private boolean open;
    private int plainFailures;
    private boolean up;
    private boolean closed;
    private long lastIn = Loop.now();
    private long lastOut = Loop.now();
    private long lastPing;
    private long pingNonce;
    private long pingSentNs;

    /**
     * @param addr      where the host name led; players of this link go to the same machine
     * @param visit     not one of {@link Links}: only for the players who come in there
     * @param deadAfter ms without a word that end it
     */
    Link(Loop loop, Executor slow, SSLContext tls, PopList.Pop pop, InetSocketAddress addr, Keys.Pair identity, Self self,
            long epoch, boolean visit, IntSupplier deadAfter, Listener l) throws IOException {
        this.loop = loop;
        this.slow = slow;
        this.tls = tls;
        this.pop = pop;
        this.addr = addr;
        this.identity = identity;
        this.self = self;
        this.epoch = epoch;
        this.visit = visit;
        this.deadAfter = deadAfter;
        listener = l;
        conn = new TlsConn(loop, slow, tls, addr, pop.host(), ALPN, this);
        deadline = loop.after(UP_WITHIN, () -> broken(new IOException("no answer in time")));
    }

    /** A connection for one player, to the same machine. */
    TlsConn dialData(NetConn.Listener l) throws IOException {
        return new TlsConn(loop, slow, tls, addr, pop.host(), DATA_ALPN, l);
    }

    /** The same without TLS. */
    PlainConn dialPlain(NetConn.Listener l) throws IOException {
        return new PlainConn(loop, addr, l);
    }

    /** What a data connection says first. Null once this connection is gone. */
    byte[] greeting(byte[] id) {
        return greeting(new byte[0], DATA_CONTEXT, id);
    }

    /** The same for a plain connection. */
    byte[] plainGreeting(byte[] id) {
        return greeting(PLAIN_MAGIC, PLAIN_CONTEXT, id);
    }

    private byte[] greeting(byte[] magic, byte[] context, byte[] id) {
        if (secret == null) return null;
        try {
            return new Bytes.Out().bytes(magic).bytes(id).bytes(Keys.hmac(secret, context, id)).done();
        } catch (GeneralSecurityException e) {
            return null;
        }
    }

    boolean up() {
        return up && !closed;
    }

    void role(boolean inUse, long epoch) {
        this.inUse = inUse;
        this.epoch = epoch;
        if (up()) send(ROLE, new Bytes.Out().u8(inUse ? IN_USE : TO_SPARE).u64(epoch));
    }

    void state(boolean open) {
        this.open = open;
        int flags = (self.server ? TELL_PLAYERS : 0) | (plainFailures < MAX_PLAIN_FAILURES ? TAKES_JOIN : 0) | (visit ? 0 : COMES);
        if (up()) send(STATE, new Bytes.Out().u8(open ? 1 : 0).u8(flags));
    }

    void plainWorked() {
        // Once given up, it stays so until the next control connection.
        if (plainFailures < MAX_PLAIN_FAILURES) plainFailures = 0;
    }

    void plainFailed() {
        if (plainFailures < MAX_PLAIN_FAILURES && ++plainFailures == MAX_PLAIN_FAILURES) state(open);
    }

    /** From now on {@code l} gets what the location says about this id. */
    void began(byte[] id, Login l) {
        logins.put(ByteBuffer.wrap(id), l);
    }

    /** Whether somebody is logging in over this connection. */
    boolean busy() {
        return !logins.isEmpty();
    }

    void over(byte[] id) {
        logins.remove(ByteBuffer.wrap(id));
    }

    /** @return false if too much waits to go out already: then the login can't go on */
    boolean login(byte[] id, ByteBuffer data) {
        while (data.hasRemaining()) {
            if (!up() || waiting.size() >= MAX_WAITING_LOGIN) return false;
            byte[] part = new byte[Math.min(data.remaining(), MAX_LOGIN_BYTES)];
            data.get(part);
            send(LOGIN, new Bytes.Out().bytes(id).u8(0).bytes(part));
        }
        return true;
    }

    /** @param why one of {@link Joining}'s */
    void loginEnd(byte[] id, int why) {
        if (up()) send(LOGIN_END, new Bytes.Out().bytes(id).u8(why));
    }

    void turnedAway(int why) {
        if (up()) send(TURNED_AWAY, new Bytes.Out().u8(why));
    }

    /** @param text a name of at most 64 letters, or empty */
    void left(byte[] id, int at, String text) {
        if (up()) send(LEFT, new Bytes.Out().bytes(id).u8(at).str8(text));
    }

    /** @param how one of {@link LastRun}'s */
    void lastRun(int how) {
        if (up()) send(LAST_RUN, new Bytes.Out().u8(how));
    }

    /** This link hosts that shared world, with the gate's permission (PROTOCOL 12). */
    void host(long game, byte[] permission) {
        if (up()) send(HOST, new Bytes.Out().u64(game).u16(permission.length).bytes(permission));
    }

    void unhost(long game) {
        if (up()) send(UNHOST, new Bytes.Out().u64(game));
    }

    void openFailed(byte[] id, int reason) {
        if (up()) send(OPEN_FAILED, new Bytes.Out().bytes(id).u8(reason));
    }

    void newSession() {
        if (up()) send(NEW_SESSION, new Bytes.Out());
    }

    void sayBye() {
        if (up()) send(BYE, new Bytes.Out().u8(BYE_CLOSING));
    }

    void close() {
        if (closed) return;
        closed = true;
        deadline.cancel();
        waiting.clear();
        if (secret != null) Arrays.fill(secret, (byte) 0);
        secret = null;
        conn.close();
        for (Login l : List.copyOf(logins.values())) l.close();
    }

    private void send(int type, Bytes.Out body) {
        byte[] b = body.done();
        if (waiting.size() >= MAX_WAITING) {
            broken(new IOException("connection is stuck"));
            return;
        }
        waiting.add(new Bytes.Out().u16(b.length + 1).u8(type).bytes(b).done());
        lastOut = Loop.now();
        drained();
    }

    @Override
    public void drained() {
        while (!waiting.isEmpty() && conn.canWrite()) conn.write(ByteBuffer.wrap(waiting.poll()));
    }

    @Override
    public void opened() {}

    @Override
    public void ended() {
        broken(new IOException("ended by the location"));
    }

    @Override
    public void broken(Throwable why) {
        if (closed) return;
        close();
        // Not at once: it may have broken while the listener was telling it something.
        loop.execute(() -> listener.down(why));
    }

    @Override
    public void received(ByteBuffer data) {
        lastIn = Loop.now();
        while (data.hasRemaining() && !closed) {
            int n = Math.min(data.remaining(), in.remaining());
            in.put(data.slice(data.position(), n));
            data.position(data.position() + n);
            in.flip();
            try {
                frames();
            } catch (Bytes.Malformed | GeneralSecurityException e) {
                broken(e);
                return;
            }
            in.compact();
        }
    }

    private void frames() throws Bytes.Malformed, GeneralSecurityException {
        while (!closed && in.remaining() >= 2) {
            int length = in.getShort(in.position()) & 0xffff;
            if (length < 1 || length > MAX_FRAME) throw new Bytes.Malformed("frame length");
            if (in.remaining() < 2 + length) return;
            byte[] frame = new byte[length];
            in.position(in.position() + 2);
            in.get(frame);
            Bytes r = new Bytes(frame);
            frame(r.u8(), r);
        }
    }

    private void frame(int type, Bytes r) throws Bytes.Malformed, GeneralSecurityException {
        if (type == REFUSED) {
            int code = r.u8();
            close();
            listener.refused(code);
            return;
        }
        if (secret == null) {
            if (type != HELLO) throw new Bytes.Malformed("no greeting");
            hello(r);
            return;
        }
        if (!up && type == WELCOME) {
            String newest = r.str8();
            Session s = new Session(r);
            up = true;
            deadline.cancel();
            beat();
            listener.up(newest);
            if (!closed) listener.session(s);
            return;
        }
        if (type == PING) {
            send(PONG, new Bytes.Out().u64(r.u64()));
            return;
        }
        if (type == BYE) {
            int reason = r.u8();
            close();
            listener.bye(reason);
            return;
        }
        if (!up) return;
        switch (type) {
            case PONG -> {
                if (pingSentNs != 0 && r.u64() == pingNonce) {
                    listener.rtt((System.nanoTime() - pingSentNs) / 1000);
                    pingSentNs = 0;
                }
            }
            case GAMES -> listener.games(games(r));
            case OPEN -> listener.open(r.bytes(16), r.u64(), r.str8(), self.server ? player(r) : null);
            case JOIN -> {
                byte[] id = r.bytes(16);
                long game = r.u64();
                InetSocketAddress player = self.server ? player(r) : null;
                if (!logins.containsKey(ByteBuffer.wrap(id))) listener.join(id, game, player);
            }
            case LOGIN -> {
                Login l = logins.get(ByteBuffer.wrap(r.bytes(16)));
                boolean last = (r.u8() & LAST) != 0;
                // Not there: it ended here while this was on its way.
                if (l != null) l.login(r.bytes(r.left()), last);
            }
            case LOGIN_END -> {
                Login l = logins.get(ByteBuffer.wrap(r.bytes(16)));
                if (l != null) l.close();
            }
            case SESSION -> listener.session(new Session(r));
            case COME -> listener.come(r.u16());
            case SETTINGS -> {
                Map<Integer, Long> values = new HashMap<>();
                for (int n = r.u8(); n > 0; n--) values.put(r.u8(), r.u32());
                listener.settings(values);
            }
            case HOSTING -> listener.hosting(r.u64(), r.u64(), r.u8());
            default -> {}
        }
    }

    private static InetSocketAddress player(Bytes r) throws Bytes.Malformed {
        if (r.left() == 0) return null;
        int family = r.u8();
        if (family != 4 && family != 6) return null;
        try {
            return new InetSocketAddress(InetAddress.getByAddress(r.bytes(family == 4 ? 4 : 16)), r.u16());
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }

    private static List<Game> games(Bytes r) throws Bytes.Malformed {
        List<Game> games = new ArrayList<>();
        for (int n = r.u8(); n > 0; n--) {
            long id = r.u64();
            String address = Text.address(r.str8());
            // The port players type after it: Minecraft finds its own.
            r.u16();
            String profile = Text.clean(r.str8(), 64);
            int state = r.u8();
            List<Extra> extras = new ArrayList<>();
            for (int e = r.u8(); e > 0; e--) extras.add(new Extra(Text.clean(r.str8(), 64), r.u8(), r.u16()));
            games.add(new Game(id, address, profile, state, List.copyOf(extras)));
        }
        return List.copyOf(games);
    }

    private void hello(Bytes r) throws Bytes.Malformed, GeneralSecurityException {
        if (r.u8() != 1) {
            // A later protocol: only a later mod speaks it.
            close();
            listener.refused(Links.TOO_OLD);
            return;
        }
        int id = r.u16();
        byte[] oneUse = r.bytes(32);
        byte[] nonce = r.bytes(32);
        if (id != pop.id()) throw new Bytes.Malformed("another location answered");
        secret = identity.shared(oneUse);
        byte[] body = new Bytes.Out()
                .bytes(identity.publicKey())
                .u8(visit ? VISIT : inUse ? IN_USE : TO_SPARE)
                .u64(epoch)
                .u8(self.server ? 2 : 1)
                .str8(self.modVersion)
                .str8(GAME)
                .str8(self.minecraftVersion)
                .str8(self.loader)
                .done();
        byte[] proof = Keys.hmac(secret, AUTH_CONTEXT, new Bytes.Out().u16(id).done(), oneUse, nonce, body);
        send(AUTH, new Bytes.Out().bytes(body).bytes(proof));
    }

    /** Keeps the connection alive and notices when it is not. */
    private void beat() {
        if (closed) return;
        long now = Loop.now();
        if (now - lastIn >= deadAfter.getAsInt()) {
            broken(new IOException("silent"));
            return;
        }
        if (now - lastOut >= PING_AFTER || now - lastPing >= PING_AT_LEAST) {
            lastPing = now;
            pingNonce = System.nanoTime();
            pingSentNs = System.nanoTime();
            send(PING, new Bytes.Out().u64(pingNonce));
        }
        loop.after(250, this::beat);
    }
}
