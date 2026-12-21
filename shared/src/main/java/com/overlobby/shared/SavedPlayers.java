package com.overlobby.shared;

import com.overlobby.core.JsonReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The players a world has a file of, by the names this game knows them by (its {@code usercache.json}),
 * played last first: who can go back alone, also when they are not in the world now. A player this
 * game never saw has no name here, and is left out. Read from files; bounded, so it may run on any thread
 * but the game's.
 */
public final class SavedPlayers {
    /**
     * Player files looked at, in the order the folder lists them; in a world with more, the rest are left
     * out whatever their age.
     */
    static final int MAX_FILES = 4096;
    /** A usercache.json larger than this is not read. */
    static final long MAX_CACHE = 4 << 20;

    public record Saved(UUID id, String name) {}

    private SavedPlayers() {}

    /**
     * @param world     the world's folder
     * @param layout    where the game's version keeps a player's file
     * @param userCache the game's {@code usercache.json}
     * @param max       how many at most
     */
    public static List<Saved> of(Path world, LevelDat.Layout layout, Path userCache, int max) {
        Map<UUID, String> names = names(userCache);
        if (names.isEmpty() || max <= 0) return List.of();
        record File(UUID id, long modified) {}
        List<File> files = new ArrayList<>();
        Path folder = world.resolve(layout.folder);
        try (DirectoryStream<Path> d = Files.newDirectoryStream(folder, "*.dat")) {
            for (Path p : d) {
                if (files.size() >= MAX_FILES) break;
                String n = p.getFileName().toString();
                UUID id;
                try {
                    id = UUID.fromString(n.substring(0, n.length() - 4));
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (!names.containsKey(id)) continue;
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (a.isRegularFile()) files.add(new File(id, a.lastModifiedTime().toMillis()));
            }
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        files.sort((x, y) -> Long.compare(y.modified, x.modified));
        List<Saved> out = new ArrayList<>();
        for (File f : files) {
            if (out.size() >= max) break;
            out.add(new Saved(f.id, names.get(f.id)));
        }
        return List.copyOf(out);
    }

    /** {@code [{"name", "uuid", ...}]}; nothing when it can't be read. */
    static Map<UUID, String> names(Path userCache) {
        Map<UUID, String> out = new HashMap<>();
        try {
            if (!Files.isRegularFile(userCache) || Files.size(userCache) > MAX_CACHE) return out;
            Object all = JsonReader.read(new String(Files.readAllBytes(userCache), StandardCharsets.UTF_8));
            if (!(all instanceof List<?> list)) return out;
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m) || !(m.get("name") instanceof String name) || !(m.get("uuid") instanceof String uuid)) continue;
                String shown = Words.clean(name, 32);
                if (shown.isBlank()) continue;
                try {
                    out.put(UUID.fromString(uuid), shown);
                } catch (IllegalArgumentException e) {
                    // Not an account.
                }
            }
        } catch (IOException | JsonReader.Malformed | RuntimeException e) {
            return Map.of();
        }
        return out;
    }
}
