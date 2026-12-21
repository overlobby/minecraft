package com.overlobby.shared;

import com.overlobby.core.Worlds.Mod;
import com.overlobby.core.Worlds.ModList;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What this game runs, as a world's mod list (PROTOCOL 13.7). Each loader says which mods there are;
 * this makes the list from that. Reads every mod's file: never on the game's thread.
 */
public final class ModFiles {
    /** Not mods of a world: the game, the loaders, and this mod, which changes nothing in a world. */
    private static final List<String> NOT_LISTED = List.of("minecraft", "java", "fabricloader", "forge", "neoforge", "fml",
            "mixinextras", "overlobby");

    /** A mod as its loader knows it; {@code file} null when it has none of its own (built in, or inside another). */
    public record Found(String id, String name, String version, Path file) {}

    private ModFiles() {}

    public static ModList list(String gameVersion, String loader, String loaderVersion, List<Found> found) {
        Map<String, Mod> mods = new LinkedHashMap<>();
        Map<Path, String> hashes = new HashMap<>();
        for (Found f : found) {
            String id = word(f.id());
            if (f.file() == null || NOT_LISTED.contains(id) || mods.containsKey(id)) continue;
            String sha = hashes.computeIfAbsent(f.file(), ModFiles::sha512);
            if (sha.isEmpty()) continue;
            mods.put(id, new Mod(id, Words.clean(f.name(), 64), word(f.version()), sha));
        }
        return new ModList(word(gameVersion), word(loader), word(loaderVersion), List.copyOf(mods.values()));
    }

    /** 1 to 64 printable ASCII characters without a space, as 13.7 wants. */
    static String word(String s) {
        StringBuilder b = new StringBuilder();
        String in = s == null ? "" : s;
        for (int i = 0; i < in.length() && b.length() < 64; i++) {
            char c = in.charAt(i);
            b.append(c > 0x20 && c < 0x7F ? c : '_');
        }
        return b.length() == 0 ? "unknown" : b.toString();
    }

    /** Lowercase hex, or empty if the file can't be read as a plain file. */
    static String sha512(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "";
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest d = MessageDigest.getInstance("SHA-512");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) d.update(buf, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return "";
        }
    }
}
