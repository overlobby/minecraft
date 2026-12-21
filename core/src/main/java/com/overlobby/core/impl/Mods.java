package com.overlobby.core.impl;

import com.overlobby.core.Worlds;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** A world's mod list (PROTOCOL 13.7) as JSON, and matching missing mods through Modrinth by their hash. */
final class Mods {
    static final int MAX_MODS = 1024;
    static final long MAX_FILE = 256L << 20;
    private static final Pattern WORD = Pattern.compile("[\\x21-\\x7e]{1,64}");
    private static final Pattern SHA512 = Pattern.compile("[0-9a-f]{128}");
    /** Modrinth's file names have spaces and brackets; the rest of 14.2 is checked by {@link Names}. */
    private static final Pattern JAR = Pattern.compile("[^/\\\\]{1,116}\\.jar");

    private Mods() {}

    /** Null if anything in it breaks 13.7. A {@code mods} missing or not a list of objects is unreadable, not "no mods". */
    static Worlds.ModList read(Object json) {
        if (!(json instanceof Map<?, ?> m)) return null;
        String game = Fields.text(m, "game_version", 64);
        String loader = Fields.text(m, "loader", 64);
        String loaderVersion = Fields.text(m, "loader_version", 64);
        if (!WORD.matcher(game).matches() || !WORD.matcher(loader).matches() || !WORD.matcher(loaderVersion).matches()) return null;
        if (!(m.get("mods") instanceof List<?> all) || all.size() > MAX_MODS) return null;
        List<Worlds.Mod> mods = new ArrayList<>();
        for (Object o : all) {
            if (!(o instanceof Map<?, ?> x)) return null;
            String id = Fields.text(x, "id", 64);
            String version = Fields.text(x, "version", 64);
            String sha = Fields.text(x, "sha512", 128);
            if (!WORD.matcher(id).matches() || !WORD.matcher(version).matches() || !SHA512.matcher(sha).matches()) return null;
            mods.add(new Worlds.Mod(id, Fields.shown(x, "name", 64), version, sha));
        }
        return new Worlds.ModList(game, loader, loaderVersion, List.copyOf(mods));
    }

    /** The list as the API takes it, and as MODS carries it: without {@code hash} and {@code proposals}. */
    static Map<String, Object> json(Worlds.ModList l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", 1L);
        m.put("game_version", l.gameVersion());
        m.put("loader", l.loader());
        m.put("loader_version", l.loaderVersion());
        List<Object> mods = new ArrayList<>();
        for (Worlds.Mod x : l.mods()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", x.id());
            e.put("name", x.name());
            e.put("version", x.version());
            e.put("sha512", x.sha512());
            mods.add(e);
        }
        m.put("mods", mods);
        return m;
    }

    /**
     * PROTOCOL 13.7, matching: asks Modrinth for the files of these hashes; puts each in the mods folder
     * only once its SHA-512 is the one asked, from {@code cdn.modrinth.com} only. Runs nothing. Waits.
     */
    static Worlds.Matched match(Http http, URI api, String files, List<Worlds.Mod> missing, Path modsFolder) throws IOException {
        return match(http, api, files, missing, List.of(), modsFolder);
    }

    /**
     * As above. {@code ours}: this game's mods; a jar of one of them with the same id as a fetched one
     * (another version) is renamed to {@code .jar.disabled} first, as two jars of one mod stop the game.
     * A jar of the fetched one's name is never replaced: such a mod is reported as not found.
     */
    static Worlds.Matched match(Http http, URI api, String files, List<Worlds.Mod> missing, List<Worlds.Mod> ours, Path modsFolder)
            throws IOException {
        if (missing.isEmpty()) return new Worlds.Matched(List.of(), List.of());
        List<String> hashes = missing.stream().map(Worlds.Mod::sha512).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("hashes", hashes);
        body.put("algorithm", "sha512");
        Http.Answer a = http.send(URI.create(api + "/v2/version_files"),
                new Http.Request("POST", Map.of(), Json.encode(body).getBytes(StandardCharsets.UTF_8), null, 0), 16 << 20, null, 0);
        Object json;
        try {
            json = a.status() == 200 ? Json.parse(new String(a.body(), StandardCharsets.UTF_8)) : null;
        } catch (Bytes.Malformed e) {
            json = null;
        }
        if (!(json instanceof Map<?, ?> found)) throw new IOException("Modrinth's answer makes no sense");
        List<Worlds.Mod> fetched = new ArrayList<>();
        List<Worlds.Mod> notFound = new ArrayList<>();
        List<String> disabled = new ArrayList<>();
        Files.createDirectories(modsFolder);
        Map<String, Path> jars = null;
        for (Worlds.Mod m : missing) {
            Map<?, ?> version = Fields.map(found, m.sha512());
            Map<?, ?> file = null;
            for (Map<?, ?> f : Fields.maps(version, "files", 64)) {
                if (m.sha512().equals(Fields.text(Fields.map(f, "hashes"), "sha512", 128))) file = f;
            }
            String url = Fields.text(file, "url", 2048);
            String name = Fields.text(file, "filename", 128);
            if (file == null || !url.startsWith(files) || !jarName(name) || Files.exists(modsFolder.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                notFound.add(m);
                continue;
            }
            Path side = modsFolder.resolve(Scanner.TEMP_PREFIX + name + ".tmp");
            try {
                Http.Answer got = http.send(URI.create(url), new Http.Request("GET", Map.of(), null, null, 0), 0, side, MAX_FILE);
                if (got.status() != 200 || !HexFormat.of().formatHex(sha512(side)).equals(m.sha512())) {
                    notFound.add(m);
                    continue;
                }
                // Another version of the same mod in another jar goes aside, but only once the new one is in:
                // a move that fails never leaves the mod (or the other mods of its jar) out altogether.
                Worlds.Mod old = ours.stream().filter(o -> o.id().equals(m.id())).findFirst().orElse(null);
                Path jar = null;
                if (old != null) {
                    if (jars == null) jars = jars(modsFolder);
                    jar = jars.get(old.sha512());
                }
                Path in = modsFolder.resolve(name);
                Files.move(side, in);
                if (jar != null) {
                    Path aside = jar.resolveSibling(jar.getFileName() + ".disabled");
                    try {
                        // Windows refuses while the game has it open: then the new one goes out again.
                        Files.move(jar, aside);
                    } catch (IOException e) {
                        Files.deleteIfExists(in);
                        throw e;
                    }
                    disabled.add(aside.getFileName().toString());
                }
                fetched.add(m);
            } catch (IOException | IllegalArgumentException e) {
                notFound.add(m);
            } finally {
                Files.deleteIfExists(side);
            }
        }
        return new Worlds.Matched(List.copyOf(fetched), List.copyOf(notFound), List.copyOf(disabled));
    }

    /** A name a jar may be put under: no folder, no name Windows keeps for itself (PROTOCOL 14.2). */
    static boolean jarName(String name) {
        if (!JAR.matcher(name).matches()) return false;
        try {
            Names.checkPath(name);
            return true;
        } catch (Bytes.Malformed e) {
            return false;
        }
    }

    /** The jars in the mods folder, by their SHA-512. */
    private static Map<String, Path> jars(Path folder) throws IOException {
        Map<String, Path> out = new HashMap<>();
        try (var d = Files.newDirectoryStream(folder, "*.jar")) {
            int n = 0;
            for (Path p : d) {
                if (++n > 4096) break;
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.size(p) > MAX_FILE) continue;
                out.put(HexFormat.of().formatHex(sha512(p)), p);
            }
        }
        return out;
    }

    private static byte[] sha512(Path f) throws IOException {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-512");
            try (var in = Files.newInputStream(f)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) >= 0; ) d.update(buf, 0, n);
            }
            return d.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e.getClass().getSimpleName());
        }
    }
}
