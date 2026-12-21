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
import java.util.List;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;

/** The control connection to one location. */
final class Link implements TlsConn.Listener {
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

    private static final int MAX_FRAME = 4096;
    /** Frames that wait to go out. Nothing here is ever this much unless the connection is stuck. */
    private static final int MAX_WAITING = 1024;
    private static final long UP_WITHIN = 6_000;
    private static final long PING_AFTER = 1_000;
    /** Also while other frames keep it alive, as the round trip is wanted. */
    private static final long PING_AT_LEAST = 2_000;
    private static final long DEAD_AFTER = 5_000;

    private static final byte[] AUTH_CONTEXT = "overlobby mod auth v1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DATA_CONTEXT = "overlobby mod data v1".getBytes(StandardCharsets.US_ASCII);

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

        void session(Session s);

        void rtt(long micros);

        /** The answer to HOST, and every change of it (PROTOCOL 12). */
        default void hosting(long game, long term, int result) {}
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
    private final Loop.Timer deadline;

    private final ArrayDeque<byte[]> waiting = new ArrayDeque<>();
    private final ByteBuffer in = ByteBuffer.allocate(2 + MAX_FRAME);
    private byte[] secret;
    private boolean inUse;
    private long epoch;
    private boolean up;
    private boolean closed;
    private long lastIn = Loop.now();
    private long lastOut = Loop.now();
    private long lastPing;
    private long pingNonce;
    private long pingSentNs;

    /** @param addr where the host name led; players of this link go to the same machine */
    Link(Loop loop, Executor slow, SSLContext tls, PopList.Pop pop, InetSocketAddress addr, Keys.Pair identity, Self self,
            long epoch, Listener l) throws IOException {
        this.loop = loop;
        this.slow = slow;
        this.tls = tls;
        this.pop = pop;
        this.addr = addr;
        this.identity = identity;
        this.self = self;
        this.epoch = epoch;
        listener = l;
        conn = new TlsConn(loop, slow, tls, addr, pop.host(), ALPN, this);
        deadline = loop.after(UP_WITHIN, () -> broken(new IOException("no answer in time")));
    }

    /** A connection for one player, to the same machine. */
    TlsConn dialData(TlsConn.Listener l) throws IOException {
        return new TlsConn(loop, slow, tls, addr, pop.host(), DATA_ALPN, l);
    }

    /** What a data connection says first. Null once this connection is gone. */
    byte[] greeting(byte[] id) {
        if (secret == null) return null;
        try {
            return new Bytes.Out().bytes(id).bytes(Keys.hmac(secret, DATA_CONTEXT, id)).done();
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
        if (up()) send(ROLE, new Bytes.Out().u8(inUse ? 1 : 2).u64(epoch));
    }

    void state(boolean open) {
        if (up()) send(STATE, new Bytes.Out().u8(open ? 1 : 0).u8(self.server ? 1 : 0));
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
            case SESSION -> listener.session(new Session(r));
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
                .u8(inUse ? 1 : 2)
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
        if (now - lastIn >= DEAD_AFTER) {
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
