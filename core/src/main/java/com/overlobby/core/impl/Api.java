package com.overlobby.core.impl;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The calls to the API. They wait, so never on the {@link Loop}. */
final class Api {
    private static final int MAX_ANSWER = 64 * 1024;
    private static final byte[] CONTEXT = "overlobby mod api v1".getBytes(StandardCharsets.US_ASCII);

    /** The API said no. The code is one of its own, or {@code http_<status>}. */
    static final class Refused extends IOException {
        final String code;

        Refused(String code) {
            super("the API answered " + code);
            this.code = code;
        }
    }

    /** What is the same in every call. */
    record Self(String kind, String deviceName, String os, String modVersion, String minecraftVersion, String loader) {}

    /**
     * @param address empty: none
     * @param ports     public ports of what runs next to the game, by profile
     * @param page      the game's web page, empty: none
     * @param pageOf    and its profile
     * @param paused    it has an address, but no location serves it
     */
    record Me(String status, String address, long guestUntil, String account, Map<String, Integer> ports, String page, String pageOf, boolean paused) {
        Me running() {
            return new Me(status, address, guestUntil, account, ports, page, pageOf, false);
        }
    }

    /** Never printed. */
    static final class SignIn {
        final URI url;
        final long expiresIn;

        SignIn(URI url, long expiresIn) {
            this.url = url;
            this.expiresIn = expiresIn;
        }
    }

    private final Http http;
    private final Settings settings;
    private final Keys.Pair identity;
    private final Self self;
    private String token;

    Api(Http http, Settings settings, Keys.Pair identity, Self self) {
        this.http = http;
        this.settings = settings;
        this.identity = identity;
        this.self = self;
        boolean https = "https".equals(settings.api().getScheme());
        if (!https && !settings.test()) throw new IllegalStateException("the API needs https");
    }

    Me me() throws IOException {
        return me(call("/me", null));
    }

    Me guest() throws IOException {
        return me(call("/guest", Map.of()));
    }

    /** Puts these online, as far as they aren't. */
    Me extras(List<String> profiles) throws IOException {
        return me(call("/extras", Map.of("profiles", profiles)));
    }

    SignIn link() throws IOException {
        Map<?, ?> a = call("/link", Map.of());
        try {
            URI url = URI.create(text(a, "url", 2048));
            String host = url.getHost() == null ? "" : url.getHost();
            // Goes straight to the browser, so only a page of ours.
            boolean ours = "https".equals(url.getScheme()) && url.getRawUserInfo() == null
                    && (host.equals("overlobby.com") || host.endsWith(".overlobby.com"));
            if (ours || settings.test()) return new SignIn(url, number(a, "expires_in"));
        } catch (IllegalArgumentException e) {
            // Its message holds the link.
        }
        throw new IOException("the sign-in link makes no sense");
    }

    /** The whole answer is checked; a missing field that may be missing is empty. */
    private static Me me(Map<?, ?> a) throws IOException {
        String status = text(a, "status", 32);
        if (status.isEmpty()) throw new IOException("the API's answer makes no sense");
        Map<String, Integer> ports = new LinkedHashMap<>();
        if (a.get("extras") instanceof List<?> extras) {
            for (Object one : extras.subList(0, Math.min(extras.size(), 16))) {
                if (!(one instanceof Map<?, ?> extra)) continue;
                long port = number(extra, "port");
                if (port > 0 && port < 65536) ports.put(Text.clean(text(extra, "profile", 64), 64), (int) port);
            }
        }
        Map<?, ?> page = a.get("page") instanceof Map<?, ?> m ? m : Map.of();
        String url = Text.clean(text(page, "url", 300), 300);
        return new Me(
                status,
                Text.address(text(a, "address", 253)),
                number(a, "guest_until"),
                Text.clean(text(a, "account", 1000), 64),
                Collections.unmodifiableMap(ports),
                url.startsWith("https://") ? url : "",
                Text.clean(text(page, "profile", 64), 64),
                Boolean.TRUE.equals(a.get("paused")));
    }

    private static String text(Map<?, ?> a, String name, int max) {
        return a.get(name) instanceof String s && s.length() <= max ? s : "";
    }

    private static long number(Map<?, ?> a, String name) {
        return a.get(name) instanceof Double d && d >= 0 && d < 1e15 ? d.longValue() : 0;
    }

    private synchronized Map<?, ?> call(String path, Map<String, ?> body) throws IOException {
        boolean fresh = token == null;
        if (fresh) token = newToken();
        try {
            return send(path, token, body);
        } catch (Refused e) {
            if (!e.code.equals("unauthenticated")) throw e;
            token = null;
            // A token that was just made and is refused will not get better.
            if (fresh) throw e;
            token = newToken();
            return send(path, token, body);
        }
    }

    private String newToken() throws IOException {
        Base64.Encoder b64 = Base64.getEncoder();
        Map<?, ?> c = send("/challenge", null, Map.of("public_key", b64.encodeToString(identity.publicKey())));
        String id = text(c, "challenge_id", 1024);
        String proof;
        try {
            byte[] serverKey = Base64.getDecoder().decode(text(c, "server_key", 64));
            byte[] nonce = Base64.getDecoder().decode(text(c, "nonce", 64));
            if (id.isEmpty() || nonce.length != 32) throw new IOException("the API's answer makes no sense");
            proof = b64.encodeToString(proof(identity.shared(serverKey), id, nonce, self));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("the API's answer makes no sense");
        }
        Map<String, String> m = new LinkedHashMap<>();
        m.put("challenge_id", id);
        m.put("proof", proof);
        m.put("kind", self.kind);
        m.put("device_name", self.deviceName);
        m.put("os", self.os);
        m.put("mod_version", self.modVersion);
        m.put("game", Link.GAME);
        m.put("game_version", self.minecraftVersion);
        m.put("loader", self.loader);
        String t = text(send("/session", null, m), "token", 4096);
        if (t.isEmpty() || !t.chars().allMatch(ch -> ch > 0x20 && ch < 0x7f)) throw new IOException("the API's answer makes no sense");
        return t;
    }

    static byte[] proof(byte[] shared, String challengeId, byte[] nonce, Self s) throws GeneralSecurityException {
        byte[] fields = new Bytes.Out()
                .str16(s.kind)
                .str16(s.deviceName)
                .str16(s.os)
                .str16(s.modVersion)
                .str16(Link.GAME)
                .str16(s.minecraftVersion)
                .str16(s.loader)
                .done();
        return Keys.hmac(shared, CONTEXT, new Bytes.Out().str16(challengeId).done(), nonce,
                MessageDigest.getInstance("SHA-256").digest(fields));
    }

    private Map<?, ?> send(String path, String token, Map<String, ?> body) throws IOException {
        Http.Answer a = http.request(URI.create(settings.api() + path), token, body == null ? null : Json.write(body), MAX_ANSWER);
        Object json;
        try {
            json = Json.parse(new String(a.body(), StandardCharsets.UTF_8));
        } catch (Bytes.Malformed e) {
            json = null;
        }
        if (a.status() >= 200 && a.status() < 300 && json instanceof Map<?, ?> m) return m;
        String code = json instanceof Map<?, ?> m && m.get("error") instanceof Map<?, ?> e ? text(e, "code", 64) : "";
        if (!code.matches("[a-z_]+")) code = a.status() == 401 ? "unauthenticated" : "http_" + a.status();
        throw new Refused(code);
    }
}
