package com.overlobby.core.fake;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;

/**
 * The gate of shared worlds and its storage, in memory, as PROTOCOL.md 9 and 10 describe them, with
 * nothing of the mod's code. Storage refuses writes as the real one does: one PUT per name, of exactly
 * the length and hash the link was made for, and the lock changes only at its {@code rev}. (Its
 * "only if absent" header has a name of its own.) Every answer says "Connection: close", as the mod asks:
 * the JDK's client would otherwise send a PUT on a connection this server has closed.
 */
public final class FakeGate implements AutoCloseable {
    private static final Pattern AUTH = Pattern.compile("Overlobby key=([A-Za-z0-9+/=]{44}), t=([0-9]{1,12}), mac=([A-Za-z0-9+/=]{44})");
    private static final Pattern ROUTE = Pattern.compile("/v1/worlds/([0-9a-f]{32})(/[a-z_]+)?(/[^?]*)?");
    private static final long MAX_PACK = 256L << 20;

    public final HttpsServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake gate");
        t.setDaemon(true);
        return t;
    });
    private final SecureRandom random = new SecureRandom();
    /** X25519 keys for 9.1; the mod knows them from the list. */
    public final List<KeyPair> keys = new ArrayList<>();
    /** Which of {@link #keys} the gate answers to; -1 both. */
    public volatile int onlyKey = -1;
    /** Ed25519, for permissions. */
    public final KeyPair signing;
    /** The PoPs' statement keys, by PoP id. */
    public final Map<Integer, PublicKey> popKeys = new ConcurrentHashMap<>();
    public final Map<String, World> worlds = new ConcurrentHashMap<>();
    /** Every call: "POST /claim" and so on. */
    public final List<String> calls = new CopyOnWriteArrayList<>();
    /** The gate's clock less the real one, in seconds. */
    public volatile long clock;
    /** So many PUTs are cut off halfway: the connection ends without an answer. */
    public final AtomicInteger cutPuts = new AtomicInteger();
    /** So many PUTs are stored whole, and then the connection ends without an answer. */
    public final AtomicInteger lostPutAnswers = new AtomicInteger();
    /** Every {@code /upload} and its answer's pack, as "upload <pack>". */
    public final List<String> uploads = new CopyOnWriteArrayList<>();
    /** So many points are answered with {@link #failPointWith}, and change nothing. */
    public final AtomicInteger failPoints = new AtomicInteger();
    public volatile String failPointWith = "unavailable";
    /** What storage sent: "whole pack:<name>", "range pack:<name>". */
    public final List<String> downloads = new CopyOnWriteArrayList<>();
    /** Storage reports the SHA-256 of what it has. */
    public volatile boolean storageReportsSha = true;
    /** So many points change the lock, and then the connection ends without an answer. */
    public final AtomicInteger lostPointAnswers = new AtomicInteger();
    /** So many {@code GET /access} are answered 503. */
    public final AtomicInteger failAccessReads = new AtomicInteger();
    /** {@code POST /access} is answered 503. */
    public volatile boolean failAccessWrites;
    /** {@code GET /marks} lists the kept summaries. */
    public volatile boolean saysSummaries = true;
    /** Releases refused as "unavailable", one each. */
    public final AtomicInteger failReleases = new AtomicInteger();
    /** Runs as a release comes in, before the gate looks at it. */
    public volatile Runnable onRelease;
    /** Runs once a claim is written, before it is answered. */
    public volatile Runnable afterClaim;
    /** Runs as a point comes in, before the gate looks at it. */
    public volatile Runnable onPoint;
    /** {@code /done} refused as "unavailable", one each. */
    public final AtomicInteger failDone = new AtomicInteger();
    /** {@code /opened} refused as "unavailable", one each. */
    public final AtomicInteger failOpened = new AtomicInteger();
    /** Rollbacks done whose answers are lost on the way, one each. */
    public final AtomicInteger lostRollbackAnswers = new AtomicInteger();
    /** While set, reads of a world's state wait for it before they are answered. */
    public volatile CountDownLatch holdState;

    private record Upload(String world, String name, long length, String sha) {}

    private final Map<String, Upload> puts = new ConcurrentHashMap<>();
    private final Map<String, String> gets = new ConcurrentHashMap<>();

    public FakeGate(SSLContext tls) throws Exception {
        keys.add(KeyPairGenerator.getInstance("X25519").generateKeyPair());
        keys.add(KeyPairGenerator.getInstance("X25519").generateKeyPair());
        signing = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(threads);
        server.createContext("/v1/worlds/", this::gate);
        server.createContext("/store/", this::storage);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public long now() {
        return System.currentTimeMillis() / 1000 + clock;
    }

    /** The raw X25519 public key, as the list has it. */
    public static byte[] raw(PublicKey k) {
        byte[] u = ((XECPublicKey) k).getU().toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < Math.min(32, u.length); i++) out[i] = u[u.length - 1 - i];
        return out;
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    // The world, as the API wrote it (13.6), and the lock (10).

    public record Member(String member, String key, String name, String role, int order, List<String> minecraft) {}

    public final class World {
        public final String id;
        public final long game;
        public volatile String state = "shared";
        public volatile String name = "Our world";
        public volatile String address = "cozy-otter-4821.example.net";
        public final List<Member> members = new CopyOnWriteArrayList<>();
        public volatile long sizeLimit = 1L << 30;
        /** {@code limits.measured} (13.6): the world's size at the newest summary. */
        public volatile long measured;
        /** The holder said much less than was measured: what was measured counts (PROTOCOL 9.2). */
        public volatile boolean understated;
        public volatile long ceiling = 10L << 30;
        public volatile long daily = 5L << 30;
        public volatile String modsHash = "";
        public volatile String gameVersion = "26.4";
        public volatile long forcedSaveS = 0;
        public final Map<String, Object> lock = new LinkedHashMap<>();
        public final List<Map<String, Object>> lines = new ArrayList<>();
        /** Newest first. */
        public final List<Map<String, Object>> marks = new ArrayList<>();
        public final List<Map<String, Object>> requests = new ArrayList<>();
        public final List<Map<String, Object>> done = new CopyOnWriteArrayList<>();
        /** By object name: {@code pack:<name>}, {@code summary:<seq16>}. */
        public final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        public volatile Map<String, Object> summary;
        public volatile String mods;
        /** Who may join (13.9). */
        public final Map<String, Object> access = new LinkedHashMap<>(Map.of("version", 0L, "ask_to_join", false, "removed", List.of(), "blocked", List.of()));
        long stored;

        World(String id, long game) {
            this.id = id;
            this.game = game;
            lock.put("v", 1L);
            lock.put("rev", 0L);
            lock.put("term", 0L);
            lock.put("holder", null);
            lock.put("since", 0L);
            lock.put("opened", false);
            lock.put("reserved", null);
            lock.put("finished", true);
            lock.put("lost_s", 0L);
            lock.put("head", null);
            lock.put("whole", null);
            lock.put("next_seq", 1L);
            lock.put("saved_at", 0L);
            lock.put("synced_at", 0L);
            lock.put("last_host", null);
            lock.put("mods_hash", "");
            lock.put("game_version", "26.4");
            lock.put("size", 0L);
            lock.put("day", "2026-01-01");
            lock.put("day_bytes", 0L);
            lock.put("day_claims", 0L);
            lock.put("pointed", 0L);
            lock.put("last_mark_at", 0L);
            lock.put("recent", new ArrayList<>());
            lock.put("deleted", null);
        }

        public Member add(String member, byte[] key, String name, String role, int order, String... minecraft) {
            Member m = new Member(member, Base64.getEncoder().encodeToString(key), name, role, order, List.of(minecraft));
            members.add(m);
            return m;
        }

        public synchronized long num(String field) {
            return lock.get(field) instanceof Long l ? l : -1;
        }

        public synchronized String text(String field) {
            return lock.get(field) instanceof String s ? s : null;
        }

        @SuppressWarnings("unchecked")
        public synchronized String holder() {
            return lock.get("holder") instanceof Map<?, ?> h ? (String) ((Map<String, Object>) h).get("member") : null;
        }

        /** A mark at {@code whole}, as the gate and the API make them (13.3): its seq is the pack's. */
        public synchronized long mark(String kind) {
            long seq = Long.parseLong(((String) lock.get("whole")).substring(0, 16), 16);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", seq);
            m.put("pack", lock.get("whole"));
            m.put("at", now());
            m.put("kind", kind);
            marks.add(0, m);
            return seq;
        }

        /** A request from the website (13.8). */
        public synchronized void request(String id, String kind, Map<String, Object> fields) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", id);
            r.put("kind", kind);
            r.put("by", "m1");
            r.put("at", now());
            r.putAll(fields);
            requests.add(r);
        }

        /** The host's computer is gone for the gate (a frozen or killed game): the lock as the last host left it. */
        public synchronized void set(String field, Object value) {
            lock.put(field, value);
        }

        /** Seqs at which a summary is stored, ascending. */
        public synchronized List<Long> summaries() {
            List<Long> out = new ArrayList<>();
            for (String k : objects.keySet()) if (k.startsWith("summary:")) out.add(Long.parseLong(k.substring(8), 16));
            out.sort(null);
            return out.size() > 256 ? out.subList(out.size() - 256, out.size()) : out;
        }

        /**
         * Tidying, as the API does it: what the head, the whole and every mark need is kept (the packs back
         * to the nearest summary, that summary, and the packs a kept summary names); every other pack is
         * deleted, and every summary that is not at a mark, at the whole or needed.
         */
        @SuppressWarnings("unchecked")
        public synchronized void tidy() {
            java.util.Set<Long> sums = new java.util.HashSet<>(summaries());
            Map<String, Map<String, Object>> byPack = new LinkedHashMap<>();
            for (Map<String, Object> l : lines) byPack.put((String) l.get("pack"), l);
            java.util.Set<String> keep = new java.util.HashSet<>();
            java.util.Set<Long> keptSums = new java.util.HashSet<>();
            List<String> from = new ArrayList<>();
            if (lock.get("head") != null) from.add((String) lock.get("head"));
            if (lock.get("whole") != null) {
                from.add((String) lock.get("whole"));
                keptSums.add(Long.parseLong(((String) lock.get("whole")).substring(0, 16), 16));
            }
            for (Map<String, Object> m : marks) {
                from.add((String) m.get("pack"));
                keptSums.add((Long) m.get("seq"));
            }
            for (String f : from) {
                String at = f;
                while (at != null && byPack.containsKey(at)) {
                    Map<String, Object> l = byPack.get(at);
                    keep.add("pack:" + at);
                    long seq = (Long) l.get("seq");
                    if (sums.contains(seq)) {
                        keptSums.add(seq);
                        break;
                    }
                    if (Boolean.TRUE.equals(((Map<String, Object>) l.get("flags")).get("base"))) break;
                    at = (String) l.get("prev");
                }
            }
            for (long seq : keptSums) {
                byte[] b = objects.get("summary:" + seq16(seq));
                if (b == null) continue;
                keep.add("summary:" + seq16(seq));
                for (String p : summaryPacks(b)) keep.add("pack:" + p);
            }
            objects.keySet().removeIf(k -> !keep.contains(k));
        }

        Member byKey(String key) {
            for (Member m : members) if (m.key.equals(key)) return m;
            return null;
        }

        Member byId(String id) {
            for (Member m : members) if (m.member.equals(id)) return m;
            return null;
        }
    }

    /** The pack names a summary (13.4) holds entries of. */
    static List<String> summaryPacks(byte[] b) {
        ByteBuffer r = ByteBuffer.wrap(b);
        r.position(4 + 1 + 16 + 8);
        int len = r.get() & 0xff;
        r.position(r.position() + len);
        long count = r.getInt() & 0xffffffffL;
        List<String> out = new ArrayList<>();
        for (long i = 0; i < count; i++) {
            byte[] n = new byte[r.get() & 0xff];
            r.get(n);
            out.add(new String(n, StandardCharsets.UTF_8));
        }
        return out;
    }

    public World world(String id, long game) {
        World w = new World(id, game);
        worlds.put(id, w);
        return w;
    }

    // The gate.

    private static final class Refusal extends Exception {
        final int status;
        final String code;
        final Map<String, Object> fields;

        Refusal(int status, String code, Map<String, Object> fields) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
            this.fields = fields;
        }

        Refusal(int status, String code) {
            this(status, code, Map.of());
        }
    }

    private void gate(HttpExchange x) throws IOException {
        try {
            byte[] body = read(x.getRequestBody(), 1 << 20);
            String path = x.getRequestURI().getRawPath() + (x.getRequestURI().getRawQuery() == null ? "" : "?" + x.getRequestURI().getRawQuery());
            String key = auth(x, path, body);
            Matcher m = ROUTE.matcher(x.getRequestURI().getRawPath());
            if (!m.matches()) throw new Refusal(400, "bad_request");
            World w = worlds.get(m.group(1));
            if (w == null) throw new Refusal(404, "not_found");
            String route = x.getRequestMethod() + " " + (m.group(2) == null ? "" : m.group(2)) + (m.group(3) == null ? "" : m.group(3));
            calls.add(route.strip());
            CountDownLatch hold = holdState;
            if (route.isBlank() || route.strip().equals("GET")) {
                if (hold != null) hold.await(20, TimeUnit.SECONDS);
            }
            Map<String, Object> req = body.length == 0 ? Map.of() : MiniJson.object(new String(body, StandardCharsets.UTF_8));
            Map<String, Object> answer;
            synchronized (w) {
                Member me = w.byKey(key);
                if (me == null) throw new Refusal(403, "not_member");
                answer = route(w, me, route.strip(), req, x.getRequestURI().getRawQuery());
            }
            if (route.strip().equals("POST /rollback") && lostRollbackAnswers.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                x.close();
                return;
            }
            if (route.strip().equals("POST /point") && lostPointAnswers.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                // The lock changed; the answer is lost on the way.
                x.close();
                return;
            }
            Runnable claimed = afterClaim;
            if (route.strip().equals("POST /claim") && claimed != null) claimed.run();
            answer.put("now", now());
            say(x, 200, MiniJson.write(answer));
        } catch (Refusal r) {
            Map<String, Object> a = new LinkedHashMap<>(r.fields);
            a.put("error", Map.of("code", r.code, "message", r.code));
            a.put("now", now());
            say(x, r.status, MiniJson.write(a));
        } catch (Exception e) {
            say(x, 400, "{\"error\":{\"code\":\"bad_request\",\"message\":\"" + e.getClass().getSimpleName() + "\"}}");
        }
    }

    private String auth(HttpExchange x, String path, byte[] body) throws Exception {
        String h = x.getRequestHeaders().getFirst("Authorization");
        Matcher a = h == null ? null : AUTH.matcher(h);
        if (a == null || !a.matches()) throw new Refusal(401, "unauthenticated");
        byte[] key = Base64.getDecoder().decode(a.group(1));
        long t = Long.parseLong(a.group(2));
        byte[] mac = Base64.getDecoder().decode(a.group(3));
        boolean good = false;
        for (int i = 0; i < keys.size(); i++) {
            if (onlyKey >= 0 && onlyKey != i) continue;
            byte[] want = mac(shared(keys.get(i), key), x.getRequestMethod(), path, t, body);
            if (MessageDigest.isEqual(want, mac)) good = true;
        }
        if (!good) throw new Refusal(401, "unauthenticated");
        if (Math.abs(t - now()) > 300) throw new Refusal(401, "bad_time");
        return a.group(1);
    }

    public static byte[] shared(KeyPair ours, byte[] theirs) throws Exception {
        byte[] u = theirs.clone();
        for (int i = 0; i < 16; i++) {
            byte t = u[i];
            u[i] = u[31 - i];
            u[31 - i] = t;
        }
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(ours.getPrivate());
        ka.doPhase(KeyFactory.getInstance("X25519").generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, u))), true);
        return ka.generateSecret();
    }

    /** PROTOCOL 9.1, written again from the text. */
    public static byte[] mac(byte[] shared, String method, String path, long t, byte[] body) throws Exception {
        byte[] m = method.getBytes(StandardCharsets.US_ASCII);
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(1 + m.length + 2 + p.length + 8);
        b.put((byte) m.length).put(m).putShort((short) p.length).put(p).putLong(t);
        Mac h = Mac.getInstance("HmacSHA256");
        h.init(new SecretKeySpec(shared, "HmacSHA256"));
        h.update("overlobby world request v1".getBytes(StandardCharsets.US_ASCII));
        h.update(b.array());
        h.update(MessageDigest.getInstance("SHA-256").digest(body));
        return h.doFinal();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> route(World w, Member me, String route, Map<String, Object> q, String query) throws Exception {
        Map<String, Object> lock = w.lock;
        Map<String, Object> a = new LinkedHashMap<>();
        switch (route) {
            case "GET" -> {
                a.put("world", Map.of("id", w.id, "game", Long.toUnsignedString(w.game), "address", w.address, "name", w.name,
                        "state", w.state, "delete_at", 0L));
                a.put("you", Map.of("member", me.member, "role", me.role, "order", (long) me.order));
                List<Object> members = new ArrayList<>();
                for (Member m : w.members) {
                    members.add(Map.of("member", m.member, "name", m.name, "role", m.role, "order", (long) m.order, "minecraft", m.minecraft));
                }
                a.put("members", members);
                a.put("settings", Map.of("forced_save_s", w.forcedSaveS));
                a.put("limits", Map.of("size", w.sizeLimit, "ceiling", w.ceiling, "daily", w.daily, "stored", w.stored));
                a.put("mods_hash", w.modsHash);
                a.put("game_version", w.gameVersion);
                a.put("lock", copy(lock));
                a.put("summary", w.summary);
                a.put("requests", new ArrayList<>(w.requests));
                a.put("permission", holds(lock, me) ? Base64.getEncoder().encodeToString(permission(w, me, (Long) lock.get("term"))) : null);
            }
            case "POST /claim" -> claim(w, me, q, a);
            case "POST /upload" -> {
                holder(lock, me, q);
                long length = num(q, "length");
                String sha = str(q, "sha256");
                if (length < 1 || length > MAX_PACK || sha == null || !sha.matches("[0-9a-f]{64}")) throw new Refusal(400, "bad_request");
                pointable(w, length);
                // What point would refuse is refused before a link (PROTOCOL 9.2).
                if (w.understated && w.measured > w.sizeLimit) throw new Refusal(413, "too_large", Map.of("limit", w.sizeLimit));
                String name = seq16((Long) lock.get("next_seq")) + "-" + seq16((Long) lock.get("term"));
                byte[] old = w.objects.get("pack:" + name);
                // One of this length (and hash) is stored already, from a try whose answer was lost: kept,
                // and its PUT is refused with 412. Any other was never pointed at: deleted.
                boolean same = old != null && old.length == length && (!storageReportsSha || HexFormat.of().formatHex(sha256(old)).equals(sha));
                if (!same) w.objects.remove("pack:" + name);
                uploads.add("upload " + name);
                String token = HexFormat.of().formatHex(bytes(16));
                puts.put(token, new Upload(w.id, name, length, sha));
                a.put("pack", name);
                a.put("url", "https://localhost:" + port() + "/store/" + token);
                a.put("headers", Map.of("content-length", String.valueOf(length), "x-store-sha256", sha, "x-store-if-absent", "true"));
                a.put("expires_in", 600L);
            }
            case "POST /point" -> {
                Runnable first = onPoint;
                if (first != null) first.run();
                holder(lock, me, q);
                rev(lock, q);
                if (failPoints.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new Refusal(503, failPointWith, Map.of("retry_in", 1L));
                long next = (Long) lock.get("next_seq");
                String name = seq16(next) + "-" + seq16((Long) lock.get("term"));
                String pack = str(q, "pack");
                long length = num(q, "length");
                if (!name.equals(pack) || !java.util.Objects.equals(q.get("prev"), lock.get("head"))) throw new Refusal(409, "wrong_pack", Map.of("lock", copy(lock)));
                boolean base = Boolean.TRUE.equals(q.get("base"));
                boolean continues = Boolean.TRUE.equals(q.get("continues"));
                if (lock.get("head") == null && !base) throw new Refusal(409, "wrong_pack", Map.of("lock", copy(lock)));
                byte[] stored = w.objects.get("pack:" + pack);
                String sha = str(q, "sha256");
                if (stored == null || stored.length != length || storageReportsSha && !HexFormat.of().formatHex(sha256(stored)).equals(sha)) {
                    throw new Refusal(409, "wrong_pack", Map.of("lock", copy(lock)));
                }
                long size = num(q, "size");
                if (size > w.sizeLimit || w.understated && w.measured > w.sizeLimit) throw new Refusal(413, "too_large", Map.of("limit", w.sizeLimit));
                pointable(w, length);
                if (!w.modsHash.equals(lock.get("mods_hash"))) throw new Refusal(409, "mods_differ", Map.of("mods_hash", w.modsHash, "game_version", w.gameVersion));
                long now = now();
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("seq", next);
                line.put("term", lock.get("term"));
                line.put("pack", pack);
                line.put("prev", lock.get("head"));
                line.put("length", length);
                line.put("sha256", storageReportsSha ? HexFormat.of().formatHex(sha256(stored)) : sha);
                line.put("checked", storageReportsSha);
                line.put("at", now);
                line.put("flags", Map.of("base", base, "continues", continues));
                line.put("by", me.member);
                line.put("size", size);
                w.lines.add(line);
                lock.put("head", pack);
                if (!continues) lock.put("whole", pack);
                lock.put("next_seq", next + 1);
                lock.put("saved_at", now);
                lock.put("synced_at", now);
                lock.put("size", size);
                lock.put("day_bytes", (Long) lock.get("day_bytes") + length);
                lock.put("pointed", (Long) lock.get("pointed") + length);
                lock.put("last_host", Map.of("member", me.member, "key", me.key, "name", me.name));
                lock.put("deleted", null);
                w.stored += length;
                long segment = (next - 1) / 64;
                List<Object> recent = new ArrayList<>();
                for (Map<String, Object> l : w.lines) if (((Long) l.get("seq") - 1) / 64 == segment) recent.add(l);
                lock.put("recent", recent);
                changed(lock);
                a.put("lock", copy(lock));
                a.put("requests", new ArrayList<>(w.requests));
            }
            case "POST /synced" -> {
                holder(lock, me, q);
                rev(lock, q);
                if (!java.util.Objects.equals(q.get("head"), lock.get("head"))) throw new Refusal(409, "wrong_pack", Map.of("lock", copy(lock)));
                lock.put("synced_at", now());
                lock.put("last_host", Map.of("member", me.member, "key", me.key, "name", me.name));
                changed(lock);
                a.put("lock", copy(lock));
                a.put("requests", new ArrayList<>(w.requests));
            }
            case "POST /opened" -> {
                holder(lock, me, q);
                rev(lock, q);
                if (failOpened.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new Refusal(503, "unavailable", Map.of("retry_in", 1L));
                lock.put("opened", true);
                changed(lock);
                a.put("lock", copy(lock));
            }
            case "POST /release" -> {
                holder(lock, me, q);
                rev(lock, q);
                if (failReleases.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new Refusal(503, "unavailable", Map.of("retry_in", 1L));
                Runnable before = onRelease;
                if (before != null) before.run();
                boolean finished = Boolean.TRUE.equals(q.get("finished"));
                String to = str(q, "to");
                if (to != null && (!finished || w.byId(to) == null || to.equals(me.member))) throw new Refusal(400, "bad_request");
                lock.put("holder", null);
                lock.put("opened", false);
                lock.put("finished", finished);
                lock.put("lost_s", finished ? 0L : now() - (Long) lock.get("synced_at"));
                if (to != null) {
                    lock.put("head", lock.get("whole"));
                    lock.put("reserved", Map.of("member", to, "until", now() + 60));
                }
                changed(lock);
                a.put("lock", copy(lock));
            }
            case "POST /rollback" -> {
                rev(lock, q);
                if (lock.get("holder") != null) holder(lock, me, q);
                if (!w.state.equals("shared")) throw new Refusal(410, "not_shared");
                if (lock.get("deleted") != null) {
                    Object last = lock.get("last_host");
                    throw new Refusal(410, "files_deleted", Map.of("last_host", last == null ? Map.of() : last));
                }
                long seq = num(q, "mark");
                Map<String, Object> mark = null;
                for (Map<String, Object> m : w.marks) if ((Long) m.get("seq") == seq) mark = m;
                if (mark == null) throw new Refusal(404, "no_mark");
                if (w.marks.stream().noneMatch(m -> "rollback".equals(m.get("kind")) && java.util.Objects.equals(m.get("pack"), lock.get("whole")))) {
                    w.mark("rollback");
                }
                lock.put("head", mark.get("pack"));
                lock.put("whole", mark.get("pack"));
                lock.put("synced_at", now());
                changed(lock);
                a.put("lock", copy(lock));
            }
            case "POST /done" -> {
                if (!holds(lock, me) || num(q, "term") != (Long) lock.get("term")) throw new Refusal(403, "not_holder");
                if (failDone.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new Refusal(503, "unavailable", Map.of("retry_in", 1L));
                w.requests.removeIf(r -> r.get("id").equals(q.get("request")));
                w.done.add(new LinkedHashMap<>(q));
            }
            case "POST /access" -> {
                if (failAccessWrites) throw new Refusal(503, "unavailable", Map.of("retry_in", 5L));
                holder(lock, me, q);
                if (num(q, "version") != (Long) w.access.get("version")) throw new Refusal(409, "conflict", Map.of("version", w.access.get("version")));
                w.access.put("version", num(q, "version") + 1);
                for (String k : List.of("ask_to_join", "removed", "blocked")) w.access.put(k, q.get(k));
                a.put("version", num(q, "version") + 1);
            }
            case "GET /access" -> {
                if (failAccessReads.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new Refusal(503, "unavailable", Map.of("retry_in", 5L));
                a.putAll(w.access);
            }
            case "GET /index" -> {
                long from = query != null && query.startsWith("from=") ? Long.parseLong(query.substring(5)) : 1;
                List<Object> out = new ArrayList<>();
                boolean more = false;
                for (Map<String, Object> l : w.lines) {
                    if ((Long) l.get("seq") < from) continue;
                    if (out.size() == 256) {
                        more = true;
                        break;
                    }
                    out.add(l);
                }
                a.put("lines", out);
                a.put("more", more);
            }
            case "GET /marks" -> {
                a.put("marks", new ArrayList<>(w.marks));
                if (saysSummaries) {
                    List<Object> out = new ArrayList<>();
                    for (long seq : w.summaries()) {
                        byte[] b = w.objects.get("summary:" + seq16(seq));
                        out.add(Map.of("seq", seq, "length", (long) b.length, "sha256", HexFormat.of().formatHex(sha256(b))));
                    }
                    a.put("summaries", out);
                }
            }
            case "GET /mods" -> {
                if (w.mods == null) throw new Refusal(404, "not_found");
                a.putAll(MiniJson.object(w.mods));
            }
            case "POST /links" -> {
                List<Object> objects = (List<Object>) q.get("objects");
                if (objects == null || objects.size() > 32) throw new Refusal(400, "bad_request");
                List<Object> out = new ArrayList<>();
                for (Object o : objects) {
                    String name = (String) o;
                    Map<String, Object> l = new LinkedHashMap<>();
                    l.put("object", name);
                    if (w.objects.containsKey(name)) {
                        String token = HexFormat.of().formatHex(bytes(16));
                        gets.put(token, w.id + " " + name);
                        l.put("url", "https://localhost:" + port() + "/store/" + token);
                    } else {
                        l.put("url", null);
                    }
                    l.put("expires_in", 600L);
                    out.add(l);
                }
                a.put("links", out);
            }
            default -> throw new Refusal(400, "bad_request");
        }
        return a;
    }

    @SuppressWarnings("unchecked")
    private void claim(World w, Member me, Map<String, Object> q, Map<String, Object> a) throws Exception {
        Map<String, Object> lock = w.lock;
        rev(lock, q);
        if (!w.state.equals("shared")) throw new Refusal(410, "not_shared");
        if (!w.modsHash.equals(str(q, "mods_hash")) || !w.gameVersion.equals(str(q, "game_version"))) {
            throw new Refusal(409, "mods_differ", Map.of("mods_hash", w.modsHash, "game_version", w.gameVersion));
        }
        Object have = q.get("have");
        Map<String, Object> holder = (Map<String, Object>) lock.get("holder");
        boolean own = holder != null && me.key.equals(holder.get("key"));
        // A claim of one's own changes nothing, so it is not counted (PROTOCOL 10.2).
        if (!own && (Long) lock.get("day_claims") >= 48) throw new Refusal(429, "budget", Map.of("retry_in", 3600L));
        Map<String, Object> last = (Map<String, Object>) lock.get("last_host");
        boolean lastIsMe = last != null && me.member.equals(last.get("member"));
        Map<String, Object> deleted = (Map<String, Object>) lock.get("deleted");
        if (deleted != null) {
            if (!java.util.Objects.equals(have, deleted.get("head")) && !(me.role.equals("owner") && Boolean.TRUE.equals(q.get("accept_older")))) {
                throw new Refusal(410, "files_deleted", Map.of("last_host", last == null ? Map.of() : last));
            }
        } else {
            boolean atWhole = java.util.Objects.equals(have, lock.get("whole"));
            boolean atHead = (holder == null || own) && lastIsMe && java.util.Objects.equals(have, lock.get("head"));
            if (!atWhole && !atHead) throw new Refusal(409, "stale_copy", Map.of("lock", copy(lock)));
        }
        if (own) {
            // A game killed, and the world's mods changed since (PROTOCOL 10.2).
            if (!w.modsHash.equals(lock.get("mods_hash")) || !w.gameVersion.equals(lock.get("game_version"))) {
                lock.put("mods_hash", w.modsHash);
                lock.put("game_version", w.gameVersion);
                changed(lock);
            }
            a.put("lock", copy(lock));
            a.put("permission", Base64.getEncoder().encodeToString(permission(w, me, (Long) lock.get("term"))));
            return;
        }
        long now = now();
        Long lost;
        if (holder != null) {
            String gone = str(q, "gone");
            if (gone == null) throw new Refusal(409, "held", Map.of("lock", copy(lock)));
            ByteBuffer s = ByteBuffer.wrap(Base64.getDecoder().decode(gone));
            if (s.remaining() != 107) throw new Refusal(409, "bad_statement");
            byte[] body = new byte[43];
            s.get(body);
            byte[] sig = new byte[64];
            s.get(sig);
            ByteBuffer b = ByteBuffer.wrap(body);
            byte version = b.get();
            byte[] world = new byte[16];
            b.get(world);
            long term = b.getLong();
            int pop = b.getShort() & 0xffff;
            long at = b.getLong();
            long lastSeen = b.getLong();
            PublicKey k = popKeys.get(pop);
            if (version != 1 || k == null || !Arrays.equals(world, HexFormat.of().parseHex(w.id)) || term != (Long) lock.get("term")
                    || Math.abs(at - now) > 15 || !verify(k, "overlobby-world-gone-v1\n", body, sig)) {
                throw new Refusal(409, "bad_statement");
            }
            if (at - (Long) lock.get("since") < 45) throw new Refusal(409, "held", Map.of("lock", copy(lock)));
            lost = lastSeen == 0 ? null : Math.max(0, lastSeen - (Long) lock.get("synced_at"));
        } else {
            Map<String, Object> reserved = (Map<String, Object>) lock.get("reserved");
            if (reserved != null && (Long) reserved.get("until") > now && !me.member.equals(reserved.get("member"))) {
                throw new Refusal(409, "reserved", Map.of("until", reserved.get("until")));
            }
            lost = Boolean.TRUE.equals(lock.get("finished")) ? Long.valueOf(0) : (Long) lock.get("lost_s");
        }
        if ((lost == null || lost > 300) && !Boolean.TRUE.equals(q.get("accept_loss"))) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("lost_s", lost);
            f.put("saved_at", lock.get("saved_at"));
            throw new Refusal(409, "behind", f);
        }
        boolean goOn = holder == null && lastIsMe && java.util.Objects.equals(have, lock.get("head"));
        lock.put("holder", Map.of("member", me.member, "key", me.key));
        lock.put("term", (Long) lock.get("term") + 1);
        lock.put("since", now);
        lock.put("synced_at", now);
        lock.put("opened", false);
        lock.put("reserved", null);
        lock.put("finished", false);
        lock.put("lost_s", lost);
        lock.put("day_claims", (Long) lock.get("day_claims") + 1);
        lock.put("mods_hash", w.modsHash);
        lock.put("game_version", w.gameVersion);
        if (!goOn) lock.put("head", lock.get("whole"));
        changed(lock);
        a.put("lock", copy(lock));
        a.put("permission", Base64.getEncoder().encodeToString(permission(w, me, (Long) lock.get("term"))));
    }

    private void pointable(World w, long length) throws Refusal {
        if (!w.state.equals("shared")) throw new Refusal(410, "not_shared");
        if (w.stored + length > w.ceiling) throw new Refusal(507, "ceiling");
        if ((Long) w.lock.get("day_bytes") + length > w.daily) throw new Refusal(429, "budget", Map.of("retry_in", 3600L));
    }

    @SuppressWarnings("unchecked")
    private static boolean holds(Map<String, Object> lock, Member me) {
        return lock.get("holder") instanceof Map<?, ?> h && me.key.equals(((Map<String, Object>) h).get("key"));
    }

    private static void holder(Map<String, Object> lock, Member me, Map<String, Object> q) throws Refusal {
        if (!holds(lock, me) || num(q, "term") != (Long) lock.get("term")) throw new Refusal(403, "not_holder");
    }

    private static void rev(Map<String, Object> lock, Map<String, Object> q) throws Refusal {
        if (num(q, "rev") != (Long) lock.get("rev")) throw new Refusal(409, "conflict", Map.of("lock", copy(lock)));
    }

    private static void changed(Map<String, Object> lock) {
        lock.put("rev", (Long) lock.get("rev") + 1);
    }

    private static Map<String, Object> copy(Map<String, Object> lock) {
        return new LinkedHashMap<>(lock);
    }

    private static long num(Map<String, Object> q, String k) {
        return q.get(k) instanceof Long l ? l : -1;
    }

    private static String str(Map<String, Object> q, String k) {
        return q.get(k) instanceof String s ? s : null;
    }

    public static String seq16(long n) {
        return String.format("%016x", n);
    }

    private byte[] bytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    /** 11.1: what the gate signs for a holder. */
    public byte[] permission(World w, Member m, long term) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(73);
        b.put((byte) 1).put(HexFormat.of().parseHex(w.id)).putLong(term).put(Base64.getDecoder().decode(m.key)).putLong(w.game).putLong(now());
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(signing.getPrivate());
        s.update("overlobby-world-permit-v1\n".getBytes(StandardCharsets.US_ASCII));
        s.update(b.array());
        return ByteBuffer.allocate(137).put(b.array()).put(s.sign()).array();
    }

    private static boolean verify(PublicKey k, String context, byte[] body, byte[] sig) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initVerify(k);
        s.update(context.getBytes(StandardCharsets.US_ASCII));
        s.update(body);
        return s.verify(sig);
    }

    // Storage.

    private void storage(HttpExchange x) throws IOException {
        x.getResponseHeaders().set("Connection", "close");
        String token = x.getRequestURI().getPath().substring("/store/".length());
        try {
            if (x.getRequestMethod().equals("PUT")) {
                Upload u = puts.get(token);
                if (u == null) {
                    say(x, 403, "");
                    return;
                }
                World w = worlds.get(u.world);
                String declared = x.getRequestHeaders().getFirst("Content-Length");
                if (!String.valueOf(u.length).equals(declared) || !u.sha.equals(x.getRequestHeaders().getFirst("x-store-sha256"))
                        || !"true".equals(x.getRequestHeaders().getFirst("x-store-if-absent"))) {
                    say(x, 403, "");
                    return;
                }
                if (cutPuts.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                    // Half of it, then the line is cut.
                    x.getRequestBody().readNBytes((int) Math.min(u.length / 2, 1 << 16));
                    x.close();
                    return;
                }
                byte[] b = read(x.getRequestBody(), (int) Math.min(u.length + 1, MAX_PACK + 1));
                if (b.length != u.length || !HexFormat.of().formatHex(sha256(b)).equals(u.sha)) {
                    say(x, 400, "");
                    return;
                }
                if (w.objects.putIfAbsent("pack:" + u.name, b) != null) {
                    say(x, 412, "");
                    return;
                }
                puts.remove(token);
                if (lostPutAnswers.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                    // Stored, and the answer is lost on the way.
                    x.close();
                    return;
                }
                say(x, 200, "");
                return;
            }
            String what = gets.get(token);
            if (what == null || !x.getRequestMethod().equals("GET")) {
                say(x, 403, "");
                return;
            }
            String[] p = what.split(" ", 2);
            byte[] b = worlds.get(p[0]).objects.get(p[1]);
            if (b == null) {
                say(x, 404, "");
                return;
            }
            String range = x.getRequestHeaders().getFirst("Range");
            downloads.add((range != null ? "range " : "whole ") + p[1]);
            if (range != null) {
                Matcher m = Pattern.compile("bytes=([0-9]+)-([0-9]+)").matcher(range);
                if (!m.matches()) {
                    say(x, 416, "");
                    return;
                }
                int from = Integer.parseInt(m.group(1));
                int to = Math.min(b.length - 1, Integer.parseInt(m.group(2)));
                byte[] part = Arrays.copyOfRange(b, from, to + 1);
                x.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + b.length);
                x.sendResponseHeaders(206, part.length);
                x.getResponseBody().write(part);
                x.close();
                return;
            }
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        } catch (IOException | RuntimeException e) {
            x.close();
        }
    }

    public static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] read(InputStream in, int max) throws IOException {
        byte[] b = in.readNBytes(max);
        in.close();
        return b;
    }

    private static void say(HttpExchange x, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.getResponseHeaders().set("Connection", "close");
        x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) x.getResponseBody().write(b);
        x.close();
    }

    /** A statement (11.2) signed by a PoP's key. */
    public static byte[] gone(KeyPair pop, int popId, String world, long term, long at, long lastSeen) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(43);
        b.put((byte) 1).put(HexFormat.of().parseHex(world)).putLong(term).putShort((short) popId).putLong(at).putLong(lastSeen);
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pop.getPrivate());
        s.update("overlobby-world-gone-v1\n".getBytes(StandardCharsets.US_ASCII));
        s.update(b.array());
        return ByteBuffer.allocate(107).put(b.array()).put(s.sign()).array();
    }
}
