package com.overlobby.core.fake;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * A location as PROTOCOL.md describes it. Written from that text and with nothing of the mod's code,
 * so that a misreading there does not cancel itself out here.
 */
public final class FakePop implements AutoCloseable {
    public record Auth(String key, int role, long epoch, int kind, String mod, String game, String minecraft, String loader) {}

    /** A frame the mod sent after it was welcome. */
    public record Frame(int type, byte[] body) {}

    public final int id;
    public final String name;
    public final String site;
    public final InetAddress udpAddr;
    public final int port;
    public final DatagramSocket udp;

    // What the test wants.
    /** Hex of the keys it knows; null: everybody. */
    public volatile Set<String> knownKeys;
    /** 0: welcome. */
    public volatile int refuse;
    public volatile byte[] games = games(1, "cozy-otter-4821.example.net", 1, 0);
    public volatile String newest = "";
    /** What SETTINGS says, by number; empty: it is not sent, as by an older location. */
    public volatile Map<Integer, Integer> settings = Map.of();
    public volatile boolean udpSession;
    public volatile boolean silentUdp;
    public volatile boolean silentAcks;
    public volatile int pongDelay;
    public volatile byte[] popList = new byte[0];
    /** Sent in place of HELLO. */
    public volatile byte[] garbage;
    public volatile InetAddress claimedUdpAddr;
    /** Null: what Java takes by itself. */
    public volatile String[] tlsVersions;

    // What happened.
    public final BlockingQueue<Auth> auths = new LinkedBlockingQueue<>();
    public final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
    /** The links. */
    public final List<Control> controls = new CopyOnWriteArrayList<>();
    /** Connections that came because of players here. */
    public final List<Control> visits = new CopyOnWriteArrayList<>();
    public final AtomicInteger badProofs = new AtomicInteger();
    public final AtomicInteger connections = new AtomicInteger();
    public final AtomicInteger listRequests = new AtomicInteger();
    public final BlockingQueue<byte[]> fromAgent = new LinkedBlockingQueue<>();
    public final BlockingQueue<byte[]> keepalives = new LinkedBlockingQueue<>();
    /** What HOST is answered with (PROTOCOL 12), and the term the location says it knows. */
    public volatile int hostResult;
    /** Results HOST gets first, one each, before {@link #hostResult}: as a location whose config lags (4, 3). */
    public final java.util.Queue<Integer> hostFirst = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Every HOST's result, in order. */
    public final List<Integer> hostResults = new CopyOnWriteArrayList<>();
    /** Before the next HOST's answer, a 0 for the term before it: an answer to an earlier HOST, late. */
    public volatile boolean staleFirst;
    /** So many UNHOSTs are lost on the way: nothing changes and nothing is answered. */
    public final AtomicInteger lostUnhosts = new AtomicInteger();
    /** "host <result>" and "state <state>" as they came and went, in order. */
    public final List<String> events = new CopyOnWriteArrayList<>();
    /** UNHOSTs that arrived, lost or not. */
    public final AtomicInteger unhosts = new AtomicInteger();
    /** The highest term this location knows for the world (PROTOCOL 12): what HOSTING says, whatever the result. */
    public volatile long highestTerm;
    /** Who hosts a shared world here: the game and the permission of the last HOST, null after UNHOST. */
    public volatile byte[] hosted;
    public volatile long hostedGame;
    /** Signs statements (11.2); the gate has its public half. */
    public final KeyPair statementKey;
    /** How {@code GET /v1/worlds/<id>/gone} is answered: null signs one; else the status and JSON. */
    public volatile String goneAnswer;
    public volatile long lastSeen;
    public final AtomicInteger goneRequests = new AtomicInteger();

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, Login> logins = new ConcurrentHashMap<>();
    private final SSLContext tls;
    private ServerSocket server;
    private Thread accepting;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final SecureRandom random = new SecureRandom();
    private volatile boolean closed;

    private record Pending(byte[] secret, CompletableFuture<SSLSocket> socket) {}

    public FakePop(int id, String name, String site, int udpPort, SSLContext tls) throws Exception {
        this.id = id;
        this.name = name;
        this.site = site;
        statementKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        this.tls = tls;
        listen();
        port = server.getLocalPort();
        udpAddr = InetAddress.getByAddress(new byte[] {127, 0, 0, (byte) (id + 1)});
        claimedUdpAddr = udpAddr;
        udp = new DatagramSocket(new InetSocketAddress(udpAddr, udpPort));
        run("udp", this::udpLoop);
    }

    private static Thread run(String what, Job j) {
        Thread t = new Thread(null, () -> {
            try {
                j.run();
            } catch (Exception e) {
                // Connections end like this all the time.
            }
        }, "fake " + what, 256 * 1024);
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** At the same port as before, if it did. */
    public void listen() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress("127.0.0.1", port()), 512);
        server = s;
        accepting = run("accept", () -> accept(s));
    }

    private int port() {
        return server == null ? 0 : server.getLocalPort();
    }

    /** New connections are refused; those there are go on. */
    public void stopListening() throws Exception {
        server.close();
        // The port still takes connections until the thread waiting in accept() has left it.
        accepting.join();
    }

    private interface Job {
        void run() throws Exception;
    }

    private void accept(ServerSocket server) throws Exception {
        while (!closed) {
            Socket raw = server.accept();
            connections.incrementAndGet();
            sockets.add(raw);
            run("connection", () -> {
                Socket now = raw;
                try {
                    raw.setTcpNoDelay(true);
                    // TLS starts with 0x16, a plain connection with 0x00.
                    int first = raw.getInputStream().read();
                    if (first <= 0) {
                        if (first == 0) plain(raw);
                        else raw.close();
                        return;
                    }
                    SSLSocket s = (SSLSocket) tls.getSocketFactory().createSocket(raw, new ByteArrayInputStream(new byte[] {(byte) first}), true);
                    now = s;
                    sockets.add(s);
                    sockets.remove(raw);
                    if (tlsVersions != null) s.setEnabledProtocols(tlsVersions);
                    s.setHandshakeApplicationProtocolSelector((x, offered) ->
                            offered.contains("ovmod/1") ? "ovmod/1" : offered.contains("ovmod-data/1") ? "ovmod-data/1" : "");
                    s.startHandshake();
                    switch (s.getApplicationProtocol()) {
                        case "ovmod/1" -> {
                            Control c = new Control(s);
                            try {
                                c.serve();
                            } finally {
                                c.ended = true;
                            }
                        }
                        case "ovmod-data/1" -> data(s);
                        default -> http(s);
                    }
                } catch (Exception e) {
                    now.close();
                }
            });
        }
    }

    /** Like a machine that vanishes: nothing is said. */
    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException e) {
            // Closing anyway.
        }
        udp.close();
        dropAll();
    }

    public void dropAll() {
        for (Socket s : sockets) {
            try {
                s.close();
            } catch (IOException e) {
                // Closing anyway.
            }
        }
        sockets.clear();
        controls.clear();
        visits.clear();
    }

    /** Tells every link and visit. */
    public void settings(Map<Integer, Integer> now) throws IOException {
        settings = now;
        for (Control c : controls) c.settings();
        for (Control c : visits) c.settings();
    }

    private void http(SSLSocket s) throws Exception {
        StringBuilder head = new StringBuilder();
        while (!head.toString().endsWith("\r\n\r\n")) {
            int c = s.getInputStream().read();
            if (c < 0) return;
            head.append((char) c);
        }
        if (head.toString().startsWith("GET /v1/poplist ")) {
            listRequests.incrementAndGet();
            byte[] l = popList;
            s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + l.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().write(l);
        }
        java.util.regex.Matcher gone = java.util.regex.Pattern.compile("GET /v1/worlds/([0-9a-f]{32})/gone\\?term=([0-9]+) .*", java.util.regex.Pattern.DOTALL).matcher(head);
        if (gone.matches()) {
            goneRequests.incrementAndGet();
            String a = goneAnswer;
            byte[] body;
            String status;
            if (a == null) {
                body = FakeGate.gone(statementKey, id, gone.group(1), Long.parseLong(gone.group(2)), System.currentTimeMillis() / 1000, lastSeen);
                status = "200 OK\r\nContent-Type: application/octet-stream";
            } else {
                String[] p = a.split(" ", 2);
                body = p[1].getBytes(StandardCharsets.UTF_8);
                status = p[0] + " No\r\nContent-Type: application/json";
            }
            s.getOutputStream().write(("HTTP/1.1 " + status + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().write(body);
        }
        s.close();
    }

    // Data connections.

    private void data(SSLSocket s) throws Exception {
        byte[] first = new byte[48];
        new DataInputStream(s.getInputStream()).readFully(first);
        byte[] id = Arrays.copyOf(first, 16);
        Pending p = pending.remove(HexFormat.of().formatHex(id));
        byte[] want = p == null ? new byte[32] : hmac(p.secret, ascii("overlobby mod data v1"), id);
        if (p == null || !MessageDigest.isEqual(want, Arrays.copyOfRange(first, 16, 48))) {
            badProofs.incrementAndGet();
            s.close();
            return;
        }
        p.socket.complete(s);
    }

    /** The first byte is read already. */
    private void plain(Socket s) throws Exception {
        byte[] rest = new byte[51];
        new DataInputStream(s.getInputStream()).readFully(rest);
        byte[] id = Arrays.copyOfRange(rest, 3, 19);
        Login l = logins.get(HexFormat.of().formatHex(id));
        byte[] want = l == null ? new byte[32] : hmac(l.control.secret, ascii("overlobby mod plain v1"), id);
        if (l == null || l.plain.isDone() || !Arrays.equals(ascii("OVD"), Arrays.copyOf(rest, 3))
                || !MessageDigest.isEqual(want, Arrays.copyOfRange(rest, 19, 51))) {
            badProofs.incrementAndGet();
            s.close();
            return;
        }
        l.plain.complete(s);
    }

    /** A player who logs in over the control connection. */
    public static final class Login {
        private final Control control;
        private final byte[] id;
        /** The claimed plain connection. */
        public final CompletableFuture<Socket> plain = new CompletableFuture<>();
        private final ByteArrayOutputStream fromGame = new ByteArrayOutputStream();
        /** The lengths of the LOGIN frames that came. */
        public final List<Integer> parts = new CopyOnWriteArrayList<>();
        /** LOGIN_ENDs that came. */
        public final AtomicInteger ends = new AtomicInteger();
        /** The reason in the last one. */
        public volatile int why;
        /** The reason in OPEN_FAILED; 0 none. */
        public volatile int failed;

        private Login(Control control, byte[] id) {
            this.control = control;
            this.id = id;
        }

        /** What came of the login so far. */
        public byte[] login() {
            synchronized (fromGame) {
                return fromGame.toByteArray();
            }
        }

        public void send(byte[] data, boolean last) throws IOException {
            control.send(0x13, ByteBuffer.allocate(17 + data.length).put(id).put((byte) (last ? 1 : 0)).put(data).array());
        }

        public void end() throws IOException {
            control.send(0x14, id);
        }
    }

    private void login(Frame f) {
        Login l = logins.get(HexFormat.of().formatHex(Arrays.copyOf(f.body, 16)));
        if (l == null) return;
        switch (f.type) {
            case 0x0b -> l.failed = f.body[16];
            case 0x14 -> {
                l.why = f.body[16];
                l.ends.incrementAndGet();
            }
            default -> {
                if (f.body[16] != 0) throw new IllegalStateException("flags from the mod");
                l.parts.add(f.body.length + 1);
                synchronized (l.fromGame) {
                    l.fromGame.write(f.body, 17, f.body.length - 17);
                }
            }
        }
    }

    /** A player arrives; the result is their connection to the mod. */
    public CompletableFuture<SSLSocket> player(long game) throws Exception {
        return last().player(game);
    }

    public Control last() {
        List<Control> now = List.copyOf(controls);
        return now.get(now.size() - 1);
    }

    public Frame frame(int type) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            Frame f = frames.poll(100, TimeUnit.MILLISECONDS);
            if (f != null && f.type == type) return f;
        }
        throw new AssertionError("no frame " + type);
    }

    public static byte[] games(long id, String address, int state, int voicePort) {
        return games(id, address, state, voicePort == 0 ? Map.of() : Map.of("simple-voice-chat", voicePort));
    }

    /** @param udp public UDP ports next to the game, by profile */
    public static byte[] games(long id, String address, int state, Map<String, Integer> udp) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(1);
        b.writeBytes(ByteBuffer.allocate(8).putLong(id).array());
        str8(b, address);
        b.writeBytes(new byte[2]);
        str8(b, "minecraft-java");
        b.write(state);
        b.write(udp.size());
        udp.forEach((profile, port) -> {
            str8(b, profile);
            b.write(17);
            b.write(port >> 8);
            b.write(port);
        });
        return b.toByteArray();
    }

    private static void str8(ByteArrayOutputStream b, String s) {
        byte[] u = s.getBytes(StandardCharsets.UTF_8);
        b.write(u.length);
        b.writeBytes(u);
    }

    /** One control connection. */
    public final class Control {
        private final SSLSocket socket;
        private final DataOutputStream out;
        private byte[] secret;
        private String key;
        public volatile int role;
        public volatile long epoch;
        public volatile int state = -1;
        /** The flags of the last STATE. */
        public volatile int flags;
        public volatile Udp session;
        public volatile boolean ended;
        /** Answers nothing and says nothing, like a cut cable. */
        public volatile boolean mute;

        Control(SSLSocket s) throws IOException {
            socket = s;
            out = new DataOutputStream(s.getOutputStream());
        }

        public synchronized void send(int type, byte[] body) throws IOException {
            if (mute) return;
            ByteBuffer b = ByteBuffer.allocate(3 + body.length);
            b.putShort((short) (1 + body.length)).put((byte) type).put(body);
            out.write(b.array());
            out.flush();
        }

        public synchronized void raw(byte[] b) throws IOException {
            out.write(b);
            out.flush();
        }

        /** This location's number {@code pop} has players for the mod. */
        public void come(int pop) throws IOException {
            send(0x16, new byte[] {(byte) (pop >> 8), (byte) pop});
        }

        private void settings() throws IOException {
            Map<Integer, Integer> now = settings;
            if (now.isEmpty()) return;
            ByteBuffer b = ByteBuffer.allocate(1 + 5 * now.size()).put((byte) now.size());
            now.forEach((key, value) -> b.put((byte) (int) key).putInt(value));
            send(0x17, b.array());
        }

        void serve() throws Exception {
            KeyPair oneUse = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            byte[] pub = little(((XECPublicKey) oneUse.getPublic()).getU());
            byte[] nonce = new byte[32];
            random.nextBytes(nonce);
            if (garbage != null) {
                raw(garbage);
                return;
            }
            send(0x01, ByteBuffer.allocate(67).put((byte) 1).putShort((short) id).put(pub).put(nonce).array());

            DataInputStream in = new DataInputStream(socket.getInputStream());
            Frame f = read(in);
            if (f.type != 0x02) return;
            ByteBuffer b = ByteBuffer.wrap(f.body);
            byte[] key = new byte[32];
            b.get(key);
            role = b.get();
            epoch = b.getLong();
            Auth a = new Auth(HexFormat.of().formatHex(key), role, epoch, b.get(), str8(b), str8(b), str8(b), str8(b));
            int signed = b.position();
            byte[] proof = new byte[32];
            b.get(proof);
            byte[] u = key.clone();
            for (int i = 0; i < 16; i++) {
                byte t = u[i];
                u[i] = u[31 - i];
                u[31 - i] = t;
            }
            KeyAgreement ka = KeyAgreement.getInstance("X25519");
            ka.init(oneUse.getPrivate());
            ka.doPhase(KeyFactory.getInstance("X25519").generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, u))), true);
            secret = ka.generateSecret();
            byte[] want = hmac(secret, ascii("overlobby mod auth v1"), new byte[] {(byte) (id >> 8), (byte) id}, pub, nonce, Arrays.copyOf(f.body, signed));
            if (!MessageDigest.isEqual(want, proof)) {
                badProofs.incrementAndGet();
                send(0x04, new byte[] {6});
                return;
            }
            auths.add(a);
            int no = refuse != 0 ? refuse : knownKeys != null && !knownKeys.contains(a.key) ? 1 : 0;
            if (no != 0) {
                send(0x04, new byte[] {(byte) no});
                socket.close();
                return;
            }
            ByteArrayOutputStream w = new ByteArrayOutputStream();
            FakePop.str8(w, newest);
            w.writeBytes(newSession());
            send(0x03, w.toByteArray());
            settings();
            byte[] told = games;
            send(0x08, told);
            this.key = a.key;
            List<Control> kind = role == 3 ? visits : controls;
            kind.add(this);
            // A test that changed them in between did not find this one.
            if (games != told) send(0x08, games);
            for (Control c : kind) if (c != this && c.key.equals(a.key)) c.replaced();
            while (true) {
                f = read(in);
                switch (f.type) {
                    case 0x05 -> send(0x06, f.body);
                    case 0x07 -> {
                        role = f.body[0];
                        epoch = ByteBuffer.wrap(f.body).getLong(1);
                    }
                    case 0x09 -> {
                        flags = f.body[1];
                        state = f.body[0];
                        events.add("state " + state);
                    }
                    case 0x0e -> send(0x0d, newSession());
                    case 0x0f -> {
                        ByteBuffer h = ByteBuffer.wrap(f.body);
                        long game = h.getLong();
                        byte[] permission = new byte[h.getShort() & 0xffff];
                        h.get(permission);
                        long term = ByteBuffer.wrap(permission).getLong(17);
                        if (staleFirst) {
                            staleFirst = false;
                            send(0x10, ByteBuffer.allocate(17).putLong(game).putLong(term - 1).put((byte) 0).array());
                        }
                        Integer first = hostFirst.poll();
                        int result = first != null ? first : hostResult;
                        // As a location: a lower term than it knows is "a newer term hosts it" (1).
                        if (result == 0 && term < highestTerm) result = 1;
                        if (result == 0) {
                            highestTerm = Math.max(highestTerm, term);
                            hostedGame = game;
                            hosted = permission;
                        }
                        hostResults.add(result);
                        events.add("host " + result);
                        send(0x10, ByteBuffer.allocate(17).putLong(game).putLong(highestTerm).put((byte) result).array());
                    }
                    case 0x11 -> {
                        long game = ByteBuffer.wrap(f.body).getLong();
                        unhosts.incrementAndGet();
                        if (lostUnhosts.getAndUpdate(n -> Math.max(0, n - 1)) == 0) {
                            hosted = null;
                            send(0x10, ByteBuffer.allocate(17).putLong(game).putLong(highestTerm).put((byte) 5).array());
                        }
                    }
                    case 0x0b, 0x13, 0x14 -> login(f);
                    default -> {}
                }
                frames.add(f);
            }
        }

        /** A newer connection with the same key came. */
        public void replaced() throws IOException {
            controls.remove(this);
            try {
                raw(new byte[] {0, 2, 0x0c, 3});
            } catch (IOException e) {
                // It was gone already.
            }
            socket.close();
        }

        private byte[] newSession() {
            byte[] key = new byte[16];
            random.nextBytes(key);
            long sid = udpSession ? random.nextLong() | 1 : 0;
            if (udpSession) session = new Udp(sid, key);
            return ByteBuffer.allocate(32).putLong(sid).put(key).putShort((short) 1400).put(claimedUdpAddr.getAddress())
                    .putShort((short) udp.getLocalPort()).array();
        }

        public CompletableFuture<SSLSocket> player(long game) throws Exception {
            return visitor(game, "");
        }

        /** @param what the profile of what runs next to the game */
        public CompletableFuture<SSLSocket> visitor(long game, String what) throws Exception {
            byte[] id = new byte[16];
            random.nextBytes(id);
            CompletableFuture<SSLSocket> f = new CompletableFuture<>();
            pending.put(HexFormat.of().formatHex(id), new Pending(secret, f));
            // Also to who didn't ask.
            byte[] name = ascii(what);
            send(0x0a, ByteBuffer.allocate(32 + name.length).put(id).putLong(game).put((byte) name.length).put(name).put(new byte[] {4, (byte) 198, 51, 100, 7}).putShort((short) 5000).array());
            return f;
        }

        /** As {@link #player}, for a mod that takes JOIN. */
        public Login join(long game) throws Exception {
            byte[] id = new byte[16];
            random.nextBytes(id);
            Login l = new Login(this, id);
            logins.put(HexFormat.of().formatHex(id), l);
            // Also to who didn't ask.
            send(0x12, ByteBuffer.allocate(31).put(id).putLong(game).put(new byte[] {4, (byte) 198, 51, 100, 7}).putShort((short) 5000).array());
            return l;
        }

        private Frame read(DataInputStream in) throws IOException {
            int n = in.readUnsignedShort();
            if (n < 1 || n > 4096) throw new IOException("frame length " + n);
            int type = in.read();
            byte[] body = new byte[n - 1];
            in.readFully(body);
            return new Frame(type, body);
        }

        private String str8(ByteBuffer b) {
            byte[] s = new byte[b.get() & 0xff];
            b.get(s);
            return new String(s, StandardCharsets.UTF_8);
        }
    }

    // UDP.

    public final class Udp {
        final long id;
        final byte[] key;
        volatile SocketAddress mod;
        private final long[] counters = new long[2];

        Udp(long id, byte[] key) {
            this.id = id;
            this.key = key;
        }

        /** Sends an inner packet to the mod, as XDP does. */
        public synchronized byte[] toAgent(byte[] inner) throws IOException {
            return send(1, 0, inner);
        }

        synchronized byte[] send(int kind, int lane, byte[] payload) throws IOException {
            ByteBuffer b = ByteBuffer.allocate(28 + payload.length);
            b.put((byte) 1).put((byte) kind).putShort((short) 0).putLong(id).putLong((long) lane << 56 | ++counters[lane]).putLong(0).put(payload);
            b.putLong(20, Long.reverseBytes(sip(key, b.array())));
            raw(b.array());
            return b.array();
        }

        public void raw(byte[] p) throws IOException {
            udp.send(new DatagramPacket(p, p.length, mod));
        }
    }

    private void udpLoop() throws Exception {
        byte[] buf = new byte[2048];
        while (!closed) {
            DatagramPacket d = new DatagramPacket(buf, buf.length);
            udp.receive(d);
            byte[] p = Arrays.copyOf(d.getData(), d.getLength());
            if (silentUdp || p.length < 29 || p[0] != 1) continue;
            ByteBuffer b = ByteBuffer.wrap(p);
            long sid = b.getLong(4);
            if (sid == 0) {
                if (p[1] != 4 || p[28] != 0x0a || p.length < 40) continue;
                byte[] pong = new byte[40];
                pong[0] = 1;
                pong[1] = 4;
                pong[28] = 0x0b;
                System.arraycopy(p, 29, pong, 29, 8);
                pong[38] = (byte) id;
                SocketAddress to = d.getSocketAddress();
                run("pong", () -> {
                    Thread.sleep(pongDelay);
                    udp.send(new DatagramPacket(pong, pong.length, to));
                });
                continue;
            }
            for (Control c : controls) {
                Udp s = c.session;
                if (s == null || s.id != sid) continue;
                long mac = Long.reverseBytes(b.getLong(20));
                b.putLong(20, 0);
                if (sip(s.key, p) != mac || b.getLong(12) >>> 56 != 0) {
                    badProofs.incrementAndGet();
                    continue;
                }
                s.mod = d.getSocketAddress();
                if (p[1] == 2) {
                    fromAgent.add(Arrays.copyOfRange(p, 28, p.length));
                } else if (p[1] == 4 && p[28] == 0x03) {
                    keepalives.add(Arrays.copyOfRange(p, 28, p.length));
                    if (silentAcks) continue;
                    ByteBuffer ack = ByteBuffer.allocate(24);
                    ack.put((byte) 0x04).putLong(b.getLong(28 + 10)).put((byte) 0).putInt(0x7f000001).putShort((short) d.getPort()).putLong(1);
                    s.send(4, 1, ack.array());
                }
            }
        }
    }

    // Arithmetic.

    private static byte[] little(BigInteger u) {
        byte[] out = new byte[32];
        byte[] be = u.toByteArray();
        for (int i = 0; i < Math.min(32, be.length); i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    static byte[] hmac(byte[] key, byte[]... parts) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /** SipHash-2-4 from the paper. */
    static long sip(byte[] key, byte[] m) {
        ByteBuffer k = ByteBuffer.wrap(key).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        long[] v = {k.getLong(0) ^ 0x736f6d6570736575L, k.getLong(8) ^ 0x646f72616e646f6dL, k.getLong(0) ^ 0x6c7967656e657261L, k.getLong(8) ^ 0x7465646279746573L};
        byte[] padded = Arrays.copyOf(m, (m.length / 8 + 1) * 8);
        padded[padded.length - 1] = (byte) m.length;
        ByteBuffer b = ByteBuffer.wrap(padded).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) {
            long w = b.getLong();
            v[3] ^= w;
            rounds(v, 2);
            v[0] ^= w;
        }
        v[2] ^= 0xff;
        rounds(v, 4);
        return v[0] ^ v[1] ^ v[2] ^ v[3];
    }

    private static void rounds(long[] v, int n) {
        for (int i = 0; i < n; i++) {
            v[0] += v[1];
            v[2] += v[3];
            v[1] = Long.rotateLeft(v[1], 13) ^ v[0];
            v[3] = Long.rotateLeft(v[3], 16) ^ v[2];
            v[0] = Long.rotateLeft(v[0], 32);
            v[2] += v[1];
            v[0] += v[3];
            v[1] = Long.rotateLeft(v[1], 17) ^ v[2];
            v[3] = Long.rotateLeft(v[3], 21) ^ v[0];
            v[2] = Long.rotateLeft(v[2], 32);
        }
    }
}
