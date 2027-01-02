package com.overlobby.core.fake;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.XECPublicKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.crypto.KeyAgreement;
import javax.net.ssl.SSLContext;

/** The API as PROTOCOL.md describes it, with one account and nothing of the mod's code. */
public final class FakeApi implements AutoCloseable {
    public final HttpsServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake api");
        t.setDaemon(true);
        return t;
    });

    public volatile String status = "none";
    public volatile String address;
    public volatile long guestUntil;
    public volatile String account;
    /** Public ports next to the game, by profile. */
    public final Map<String, Integer> ports = new ConcurrentSkipListMap<>();
    public volatile String page;
    public volatile boolean paused;
    /** JSON of {@code settings} in {@code /me}; null: it is not there. */
    public volatile String settings;
    /** The object, or null: the API doesn't say it. */
    public volatile String links;
    /** In place of every answer but those that prove the key: status and code. */
    public volatile String fail;
    /** In place of making a guest. */
    public volatile String failGuest;
    /** Nothing is answered. */
    public volatile boolean hang;
    public volatile Runnable onGuest = () -> {};
    public final List<String> calls = new CopyOnWriteArrayList<>();
    /** Bodies of the bug reports that came. */
    public final List<String> reports = new CopyOnWriteArrayList<>();
    public volatile String lastKey = "";
    /** What is served beside the API, for when no location can be reached. */
    public volatile byte[] popList = new byte[0];
    public final AtomicInteger listRequests = new AtomicInteger();
    public volatile Map<String, String> lastSession = Map.of();
    /** The answer to {@code GET /worlds} (PROTOCOL 6.1). */
    public volatile String worlds = "{\"worlds\":[]}";
    /** While set, {@code POST /worlds/:id/on} waits for it before it answers. */
    public volatile CountDownLatch holdOn;

    private record Challenge(KeyPair key, byte[] nonce, byte[] modKey) {}

    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    public final Map<String, Boolean> tokens = new ConcurrentHashMap<>();

    public FakeApi(SSLContext tls) throws IOException {
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.createContext("/poplist.signed", x -> {
            listRequests.incrementAndGet();
            byte[] l = popList;
            x.sendResponseHeaders(l.length == 0 ? 404 : 200, l.length == 0 ? -1 : l.length);
            if (l.length > 0) x.getResponseBody().write(l);
            x.close();
        });
        server.start();
    }

    public String url() {
        return "https://localhost:" + server.getAddress().getPort() + "/agent/v1/mod";
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    private void handle(HttpExchange x) throws IOException {
        String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String call = x.getRequestMethod() + " " + x.getRequestURI().getPath().replace("/agent/v1/mod", "");
        calls.add(call);
        try {
            if (hang) {
                Thread.sleep(60_000);
                return;
            }
            answer(x, call, body);
        } catch (InterruptedException e) {
            // Closing.
        } catch (Exception e) {
            say(x, 500, "{\"error\":{\"code\":\"internal\",\"message\":\"x\"}}");
        }
    }

    private void answer(HttpExchange x, String call, String body) throws Exception {
        if (call.equals("POST /challenge")) {
            KeyPair k = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            byte[] nonce = new byte[32];
            new SecureRandom().nextBytes(nonce);
            String id = "ch_" + HexFormat.of().formatHex(nonce, 0, 8);
            byte[] u = ((XECPublicKey) k.getPublic()).getU().toByteArray();
            byte[] pub = new byte[32];
            for (int i = 0; i < Math.min(32, u.length); i++) pub[i] = u[u.length - 1 - i];
            challenges.put(id, new Challenge(k, nonce, Base64.getDecoder().decode(field(body, "public_key"))));
            Base64.Encoder b = Base64.getEncoder();
            say(x, 200, "{\"challenge_id\":\"" + id + "\",\"server_key\":\"" + b.encodeToString(pub) + "\",\"nonce\":\"" + b.encodeToString(nonce) + "\",\"expires_in\":60}");
            return;
        }
        if (call.equals("POST /session")) {
            String id = field(body, "challenge_id");
            Challenge c = challenges.remove(id);
            if (c == null || !proves(c, id, body)) {
                refuse(x, "401 unauthenticated");
                return;
            }
            lastKey = HexFormat.of().formatHex(c.modKey);
            lastSession = Map.of("kind", field(body, "kind"), "device_name", field(body, "device_name"), "os", field(body, "os"), "loader", field(body, "loader"));
            String token = "tok." + id;
            tokens.put(token, true);
            say(x, 200, "{\"token\":\"" + token + "\",\"expires_in\":900}");
            return;
        }
        if (call.equals("POST /agent/v1/bug-reports")) {
            if (fail != null) {
                refuse(x, fail);
                return;
            }
            reports.add(body);
            say(x, 201, "{\"id\":123456}");
            return;
        }
        String auth = x.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ") || !tokens.containsKey(auth.substring(7))) {
            refuse(x, "401 unauthenticated");
            return;
        }
        if (fail != null) {
            refuse(x, fail);
            return;
        }
        switch (call) {
            case "GET /me" -> me(x);
            case "POST /guest" -> {
                if (failGuest != null) {
                    refuse(x, failGuest);
                    return;
                }
                status = "guest";
                address = "cozy-otter-4821.example.net";
                guestUntil = System.currentTimeMillis() / 1000 + 7 * 86_400;
                onGuest.run();
                me(x);
            }
            case "POST /extras" -> {
                Matcher names = Pattern.compile("\"([a-z-]+)\"[,\\]]").matcher(body);
                while (names.find()) ports.putIfAbsent(names.group(1), 24454 + ports.size());
                me(x);
            }
            case "POST /link" -> say(x, 200, "{\"url\":\"https://localhost/mod" + (body.contains("discord") ? "?then=discord" : "") + "#abc\",\"expires_in\":600}");
            case "GET /worlds" -> say(x, 200, worlds);
            default -> {
                // Turned on or off: the first world listed, its answer as the list has it.
                Matcher on = Pattern.compile("\\{\"worlds\":\\[(\\{.*?\\})[,\\]]").matcher(worlds);
                if (call.matches("POST /worlds/[0-9a-f]{32}/on")) await(holdOn);
                if (call.matches("POST /worlds/[0-9a-f]{32}/(on|off)") && on.find()) say(x, 200, "{\"world\":" + on.group(1) + "}");
                else refuse(x, "404 not_found");
            }
        }
    }

    private static boolean proves(Challenge c, String id, String body) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        for (String f : List.of("kind", "device_name", "os", "mod_version", "game", "game_version", "loader")) {
            h.update(u16(field(body, f)));
        }
        byte[] be = new byte[32];
        for (int i = 0; i < 32; i++) be[i] = c.modKey[31 - i];
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(c.key.getPrivate());
        ka.doPhase(KeyFactory.getInstance("X25519").generatePublic(new XECPublicKeySpec(NamedParameterSpec.X25519, new BigInteger(1, be))), true);
        byte[] want = FakePop.hmac(ka.generateSecret(), FakePop.ascii("overlobby mod api v1"), u16(id), c.nonce, h.digest());
        return MessageDigest.isEqual(want, Base64.getDecoder().decode(field(body, "proof")));
    }

    private static byte[] u16(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[b.length + 2];
        out[0] = (byte) (b.length >> 8);
        out[1] = (byte) b.length;
        System.arraycopy(b, 0, out, 2, b.length);
        return out;
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"\\\\]*)\"").matcher(json);
        if (!m.find()) throw new IllegalArgumentException("no " + name);
        return m.group(1);
    }

    private static void await(CountDownLatch l) throws InterruptedException {
        if (l != null) l.await(20, TimeUnit.SECONDS);
    }

    private void me(HttpExchange x) throws IOException {
        say(x, 200, "{\"status\":\"" + status + "\",\"address\":" + quoted(address) + ",\"guest_until\":" + (guestUntil == 0 ? "null" : guestUntil)
                + ",\"account\":" + quoted(account) + ",\"extras\":[" + ports.entrySet().stream().map(e -> "{\"profile\":\"" + e.getKey() + "\",\"port\":" + e.getValue() + "}").collect(Collectors.joining(","))
                + "],\"page\":" + (page == null ? "null" : "{\"profile\":\"bluemap\",\"url\":\"" + page + "\"}")
                + ",\"paused\":" + paused + (settings == null ? "" : ",\"settings\":" + settings) + (links == null ? "" : ",\"links\":" + links) + "}");
    }

    private static String quoted(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private static void refuse(HttpExchange x, String what) throws IOException {
        String[] p = what.split(" ");
        say(x, Integer.parseInt(p[0]), "{\"error\":{\"code\":\"" + p[1] + "\",\"message\":\"no\"}}");
    }

    private static void say(HttpExchange x, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
        x.close();
    }
}
