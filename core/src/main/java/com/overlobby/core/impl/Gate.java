package com.overlobby.core.impl;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The gate of shared worlds (PROTOCOL 9), and the storage links it gives out. Every call waits, so
 * never on the {@link Loop}.
 */
final class Gate {
    static final int MAX_REQUEST = 256 * 1024;
    static final int MAX_ANSWER = 1 << 20;
    /**
     * {@code GET /mods}: 1,024 mods and 4 proposals of as many, each at the most of 13.7's lengths with JSON's
     * escapes, are about 4.2 MB (PROTOCOL 9).
     */
    static final int MAX_MODS_ANSWER = 5 << 20;
    private static final byte[] CONTEXT = "overlobby world request v1".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern HEADER = Pattern.compile("[a-z0-9-]{1,64}");
    private static final Pattern VALUE = Pattern.compile("[\\x20-\\x7e]{0,256}");

    /** The gate said no: {@code code} is one of 9.3, or {@code http_<status>}; {@code body} has its fields. */
    static final class Refused extends IOException {
        final int status;
        final String code;
        final Map<?, ?> body;
        /** A 401 whose answer could not be read: {@code unauthenticated} or {@code bad_time}. */
        final boolean unread;

        Refused(int status, String code, Map<?, ?> body) {
            this(status, code, body, false);
        }

        private Refused(int status, String code, Map<?, ?> body, boolean unread) {
            super("the gate answered " + code, null);
            this.status = status;
            this.code = code;
            this.body = body;
            this.unread = unread;
        }

        /** {@code retry_in} in seconds, or the default. */
        long retryIn(long otherwise) {
            long r = Fields.number(body, "retry_in");
            return r >= 0 ? r : otherwise;
        }
    }

    /** One link to storage: a URL that allows one object, and the headers it signs. */
    record Link(URI url, Map<String, String> headers) {
        @Override
        public String toString() {
            return "Link";
        }
    }

    private final Http http;
    private final PopList.WorldHosts hosts;
    private final Keys.Pair identity;
    /** The gate's clock less ours, in seconds, from the last answer. */
    private volatile long offset;
    /** Which of the list's gate keys requests are signed with. */
    private final AtomicInteger key = new AtomicInteger();

    Gate(Http http, PopList.WorldHosts hosts, Keys.Pair identity) {
        this.http = http;
        this.hosts = Objects.requireNonNull(hosts);
        this.identity = identity;
    }

    /** The gate's Unix seconds, as far as we know them. */
    long now() {
        return System.currentTimeMillis() / 1000 + offset;
    }

    String publicKey() {
        return Base64.getEncoder().encodeToString(identity.publicKey());
    }

    Map<?, ?> get(String world, String rest) throws IOException {
        return call("GET", world, rest, null);
    }

    Map<?, ?> post(String world, String rest, Map<String, ?> body) throws IOException {
        return call("POST", world, rest, Json.encode(body).getBytes(StandardCharsets.UTF_8));
    }

    private Map<?, ?> call(String method, String world, String rest, byte[] body) throws IOException {
        if (!Fields.isWorld(world)) throw new IllegalArgumentException("world id");
        if (body != null && body.length > MAX_REQUEST) throw new IOException("request too large");
        String path = "/v1/worlds/" + world + rest;
        int max = method.equals("GET") && rest.equals("/mods") ? MAX_MODS_ANSWER : MAX_ANSWER;
        boolean timed = false;
        boolean switched = false;
        while (true) {
            int k = key.get();
            try {
                return once(method, path, body, max, k);
            } catch (Refused r) {
                String code = r.unread ? why(world, k) : r.code;
                // Our clock is off: the answer says the gate's time. Once more with it.
                if (code.equals("bad_time") && !timed) {
                    timed = true;
                    continue;
                }
                // The gate may have moved to its other key. Only from the key this request used, so that two
                // requests refused at once don't switch it back.
                if (code.equals("unauthenticated") && !switched && hosts.gateKeys().size() > 1) {
                    switched = true;
                    key.compareAndSet(k, 1 - k);
                    continue;
                }
                throw r;
            }
        }
    }

    /**
     * Why a request was refused 401 when its answer was lost (Http streams bodies, and the JDK keeps none of
     * a 401 then): a GET of the state, signed with the same key, has its answer kept, with the gate's time.
     * {@code bad_time} when it went through, as the time it learnt may be all that was wrong.
     */
    private String why(String world, int k) throws IOException {
        try {
            once("GET", "/v1/worlds/" + world, null, MAX_ANSWER, k);
            return "bad_time";
        } catch (Refused r) {
            return r.unread ? "unauthenticated" : r.code;
        }
    }

    private Map<?, ?> once(String method, String path, byte[] body, int max, int k) throws IOException {
        long t = now();
        byte[] mac;
        try {
            byte[] s = identity.shared(hosts.gateKeys().get(Math.min(k, hosts.gateKeys().size() - 1)));
            mac = mac(s, method, path, t, body == null ? new byte[0] : body);
        } catch (GeneralSecurityException e) {
            throw new IOException("the gate's key can't be used");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Overlobby key=" + publicKey() + ", t=" + t + ", mac=" + Base64.getEncoder().encodeToString(mac));
        URI uri = URI.create("https://" + hosts.gate() + ":" + hosts.gatePort() + path);
        Http.Answer a = http.send(uri, new Http.Request(method, headers, body, null, 0), max, null, 0);
        Object json;
        try {
            json = Json.parse(new String(a.body(), StandardCharsets.UTF_8));
        } catch (Bytes.Malformed e) {
            json = null;
        }
        long now = Fields.number(json, "now");
        if (now > 0) offset = now - System.currentTimeMillis() / 1000;
        if (a.status() >= 200 && a.status() < 300 && json instanceof Map<?, ?> m) return m;
        Map<?, ?> m = json instanceof Map<?, ?> x ? x : Map.of();
        String code = Fields.text(Fields.map(m, "error"), "code", 64);
        if (code.matches("[a-z_]+")) throw new Refused(a.status(), code, m);
        if (a.status() == 401) throw new Refused(401, "unauthenticated", m, a.body().length == 0);
        throw new Refused(a.status(), "http_" + a.status(), m);
    }

    /** PROTOCOL 9.1. */
    static byte[] mac(byte[] shared, String method, String path, long t, byte[] body) throws GeneralSecurityException {
        byte[] m = method.getBytes(StandardCharsets.US_ASCII);
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        byte[] head = new Bytes.Out().u8(m.length).bytes(m).u16(p.length).bytes(p).u64(t).done();
        return Keys.hmac(shared, CONTEXT, head, MessageDigest.getInstance("SHA-256").digest(body));
    }

    // Links to storage.

    /** Checks a link from the gate: {@code https} to the storage host exactly (PROTOCOL 8), headers as 9.2 allows. */
    Link link(Map<?, ?> m, boolean withHeaders) throws IOException {
        String url = Fields.text(m, "url", 4096);
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            throw new IOException("a link that makes no sense");
        }
        int port = uri.getPort() < 0 ? 443 : uri.getPort();
        if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getHost() == null
                || !uri.getHost().equalsIgnoreCase(hosts.storage()) || port != hosts.storagePort()) {
            throw new IOException("a link to somewhere other than storage");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        if (withHeaders) {
            Map<?, ?> h = Fields.map(m, "headers");
            if (h == null || h.size() > 8) throw new IOException("a link's headers make no sense");
            for (Map.Entry<?, ?> e : h.entrySet()) {
                if (!(e.getKey() instanceof String k) || !(e.getValue() instanceof String v) || !HEADER.matcher(k).matches() || !VALUE.matcher(v).matches()) {
                    throw new IOException("a link's headers make no sense");
                }
                headers.put(k, v);
            }
        }
        return new Link(uri, headers);
    }

    /** The PUT of a link: the file's bytes exactly, with the headers as they are. */
    void put(Link link, Path file, long length) throws IOException {
        String signed = link.headers.get("content-length");
        if (signed != null && !signed.equals(String.valueOf(length))) throw new IOException("the link is for another length");
        if (Files.size(file) != length) throw new IOException("the pack changed");
        Http.Answer a = http.send(link.url, new Http.Request("PUT", link.headers, null, file, length), 64 * 1024, null, 0);
        if (a.status() < 200 || a.status() >= 300) throw new Refused(a.status(), "storage_" + a.status(), Map.of());
    }

    /**
     * Downloads a whole object into {@code to}, and checks its length and SHA-256 before anything uses it.
     */
    void download(Link link, Path to, long length, byte[] sha) throws IOException {
        Http.Answer a = http.send(link.url, new Http.Request("GET", Map.of(), null, null, 0), 64 * 1024, to, length);
        if (a.status() != 200) throw new Refused(a.status(), "storage_" + a.status(), Map.of());
        if (Files.size(to) != length || !MessageDigest.isEqual(sha256(to), sha)) throw new IOException("a download that is not what the index says");
    }

    /**
     * Downloads a whole object of at most {@code max} bytes into {@code to}, for one whose length and
     * hash are not known; the caller checks what it holds.
     */
    void downloadUpTo(Link link, Path to, long max) throws IOException {
        Http.Answer a = http.send(link.url, new Http.Request("GET", Map.of(), null, null, 0), 64 * 1024, to, max);
        if (a.status() != 200) throw new Refused(a.status(), "storage_" + a.status(), Map.of());
    }

    /** Bytes {@code from} to {@code to} (exclusive) of an object; the caller checks each entry's hash. */
    byte[] range(Link link, long from, long to) throws IOException {
        Map<String, String> h = Map.of("Range", "bytes=" + from + "-" + (to - 1));
        long n = to - from;
        if (n <= 0 || n > Pack.MAX_BYTES) throw new IOException("range");
        Path tmp = Files.createTempFile("overlobby-range", ".tmp");
        try {
            Http.Answer a = http.send(link.url, new Http.Request("GET", h, null, null, 0), 64 * 1024, tmp, n);
            if (a.status() != 206 && a.status() != 200) throw new Refused(a.status(), "storage_" + a.status(), Map.of());
            byte[] b = Files.readAllBytes(tmp);
            if (a.status() == 200) {
                // A store that ignored the range: only if it is the whole object from the start.
                if (from != 0 || b.length < n) throw new IOException("range");
                b = java.util.Arrays.copyOf(b, (int) n);
            }
            if (b.length != n) throw new IOException("range");
            return b;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static byte[] sha256(Path file) throws IOException {
        MessageDigest d = Pack.sha();
        try (var in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) >= 0; ) d.update(buf, 0, n);
        }
        return d.digest();
    }

    /** {@code POST /links} for up to 32 objects; a null link for one that is not stored. */
    List<Link> links(String world, List<String> objects) throws IOException {
        if (objects.size() > 32) throw new IllegalArgumentException("too many");
        Map<?, ?> a = post(world, "/links", Map.of("objects", objects));
        List<Map<?, ?>> got = Fields.maps(a, "links", 32);
        if (got.size() != objects.size()) throw new IOException("the gate's links make no sense");
        List<Link> out = new ArrayList<>();
        for (int i = 0; i < got.size(); i++) {
            Map<?, ?> l = got.get(i);
            if (!objects.get(i).equals(Fields.text(l, "object", 64))) throw new IOException("the gate's links make no sense");
            out.add(Fields.has(l, "url") ? link(l, false) : null);
        }
        return out;
    }
}
