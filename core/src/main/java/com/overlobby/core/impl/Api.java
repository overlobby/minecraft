package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** The calls to the API. They wait, so never on the {@link Loop}. */
final class Api {
    private static final int MAX_ANSWER = 64 * 1024;
    static final int MAX_PLAYER_MODS = 200;
    static final Pattern MOD_ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern PAGE = Pattern.compile("https://[a-zA-Z0-9.-]+/[a-zA-Z0-9./?=&_-]{1,200}");
    private static final byte[] CONTEXT = "overlobby mod api v1".getBytes(StandardCharsets.US_ASCII);

    /** The API said no. The code is one of its own, or {@code http_<status>}. */
    static final class Refused extends IOException {
        final String code;
        /** The whole answer, for fields such as {@code size_limit}. */
        final Map<?, ?> body;

        Refused(String code) {
            this(code, Map.of());
        }

        Refused(String code, Map<?, ?> body) {
            super("the API answered " + code);
            this.code = code;
            this.body = body;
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
     * @param offer     null: it said nothing about it
     * @param pages     null: it said nothing about them
     */
    record Me(String status, String address, long guestUntil, String account, Map<String, Integer> ports, String page, String pageOf,
            boolean paused, Overlobby.Offer offer, Overlobby.Pages pages) {
        Me running() {
            return new Me(status, address, guestUntil, account, ports, page, pageOf, false, offer, pages);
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

    Self self() {
        return self;
    }

    Me me() throws IOException {
        return me(call("GET", "/me", null, MAX_ANSWER));
    }

    Me guest() throws IOException {
        return me(call("POST", "/guest", Map.of(), MAX_ANSWER));
    }

    /** Puts these online, as far as they aren't. */
    Me extras(List<String> profiles) throws IOException {
        return me(call("POST", "/extras", Map.of("profiles", profiles), MAX_ANSWER));
    }

    /** Needs no session: a computer that gets none is worth a report too. */
    void report(Map<String, ?> report) throws IOException {
        // Beside the mod's calls: it is the same as the host app's.
        send("POST", settings.api().resolve("bug-reports"), null, report, MAX_ANSWER);
    }

    /** @param thenDiscord the website goes on to Discord */
    SignIn link(boolean thenDiscord) throws IOException {
        Map<?, ?> a = call("POST", "/link", thenDiscord ? Map.of("then", "discord") : Map.of(), MAX_ANSWER);
        try {
            URI url = URI.create(text(a, "url", 2048));
            // Goes straight to the browser, so only a page of ours.
            if (ours(url) || settings.test()) return new SignIn(url, number(a, "expires_in"));
        } catch (IllegalArgumentException e) {
            // Its message holds the link.
        }
        throw new IOException("the sign-in link makes no sense");
    }

    private static boolean ours(URI url) {
        String host = url.getHost() == null ? "" : url.getHost();
        return "https".equals(url.getScheme()) && url.getRawUserInfo() == null
                && (host.equals("overlobby.com") || host.endsWith(".overlobby.com"));
    }

    // Shared worlds (PROTOCOL 6.1). Answers are checked by the caller, field by field.

    private static final int MAX_WORLDS_ANSWER = 1 << 20;

    /** {@code GET /worlds}; {@code minecraft}: the account the game is signed in with, or empty. */
    Map<?, ?> worlds(String minecraft) throws IOException {
        return world("GET", "/worlds" + (minecraft.matches("[0-9a-f-]{32,36}") ? "?minecraft=" + minecraft : ""), null);
    }

    /** Any call of 6.1 under {@code /worlds}; {@code body} null for GET. */
    Map<?, ?> world(String method, String path, Map<String, ?> body) throws IOException {
        return call(method, path, body, MAX_WORLDS_ANSWER);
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
                Boolean.TRUE.equals(a.get("paused")),
                a.get("settings") instanceof Map<?, ?> s ? offer(s) : null,
                a.get("links") instanceof Map<?, ?> l ? pages(l) : null);
    }

    static Overlobby.Pages pages(Map<?, ?> l) {
        return pages(text(l, "invite_url", 300), text(l, "discord_url", 300), !Boolean.FALSE.equals(l.get("powered_by")));
    }

    /** What is not a page of the kind it should be is left out. */
    static Overlobby.Pages pages(String invite, String discord, boolean poweredBy) {
        return new Overlobby.Pages(page(invite, true) ? invite : "", page(discord, false) ? discord : "", poweredBy);
    }

    /** @param invites also where games' invites are: {@code join.} and a domain of theirs */
    private static boolean page(String link, boolean invites) {
        // Plain ASCII: an invite goes into the message that is copied.
        if (!PAGE.matcher(link).matches()) return false;
        try {
            URI url = new URI(link);
            return ours(url) || invites && url.getRawUserInfo() == null && url.getHost() != null && url.getHost().startsWith("join.");
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static Overlobby.Offer offer(Map<?, ?> s) {
        Set<String> mods = new HashSet<>();
        if (s.get("player_mods") instanceof List<?> ids) {
            for (Object id : ids.subList(0, Math.min(ids.size(), MAX_PLAYER_MODS))) {
                if (id instanceof String m && MOD_ID.matcher(m).matches()) mods.add(m);
            }
        }
        long world = number(s, "ultra_world_bytes");
        return new Overlobby.Offer(!Boolean.FALSE.equals(s.get("free_up_space")),
                world > 0 ? world : Overlobby.Offer.BUILT_IN.ultraWorld(), mods);
    }

    private static String text(Map<?, ?> a, String name, int max) {
        return a.get(name) instanceof String s && s.length() <= max ? s : "";
    }

    private static long number(Map<?, ?> a, String name) {
        return a.get(name) instanceof Double d && d >= 0 && d < 1e15 ? d.longValue() : 0;
    }

    /** A call with the session's token, made again with a new one if the API no longer takes it. */
    private synchronized Map<?, ?> call(String method, String path, Map<String, ?> body, int max) throws IOException {
        boolean fresh = token == null;
        if (fresh) token = newToken();
        try {
            return send(method, path, token, body, max);
        } catch (Refused e) {
            if (!e.code.equals("unauthenticated")) throw e;
            token = null;
            // A token that was just made and is refused will not get better.
            if (fresh) throw e;
            token = newToken();
            return send(method, path, token, body, max);
        }
    }

    private String newToken() throws IOException {
        Base64.Encoder b64 = Base64.getEncoder();
        Map<?, ?> c = send("POST", "/challenge", null, Map.of("public_key", b64.encodeToString(identity.publicKey())), MAX_ANSWER);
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
        String t = text(send("POST", "/session", null, m, MAX_ANSWER), "token", 4096);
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

    /** {@code token} null: none; {@code body} null: none. */
    private Map<?, ?> send(String method, String path, String token, Map<String, ?> body, int max) throws IOException {
        return send(method, URI.create(settings.api() + path), token, body, max);
    }

    private Map<?, ?> send(String method, URI at, String token, Map<String, ?> body, int max) throws IOException {
        Map<String, String> headers = token == null ? Map.of() : Map.of("Authorization", "Bearer " + token);
        byte[] b = body == null ? null : Json.encode(body).getBytes(StandardCharsets.UTF_8);
        Http.Answer a = http.send(at, new Http.Request(method, headers, b, null, 0), max, null, 0);
        Object json;
        try {
            json = Json.parse(new String(a.body(), StandardCharsets.UTF_8));
        } catch (Bytes.Malformed e) {
            json = null;
        }
        if (a.status() >= 200 && a.status() < 300 && json instanceof Map<?, ?> m) return m;
        String code = json instanceof Map<?, ?> m && m.get("error") instanceof Map<?, ?> e ? text(e, "code", 64) : "";
        if (!code.matches("[a-z_]+")) code = a.status() == 401 ? "unauthenticated" : "http_" + a.status();
        throw new Refused(code, json instanceof Map<?, ?> m ? m : Map.of());
    }
}
