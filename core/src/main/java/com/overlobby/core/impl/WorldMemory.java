package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Worlds.Access;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * What this computer keeps of each shared world, in a folder of its own: what it remembers
 * ({@code world.properties}: the hosting mark, the highest term it claimed) and who may join as last read.
 * Any thread; writes of {@code world.properties} one at a time.
 */
final class WorldMemory {
    private final Overlobby.Log log;
    private final Path dir;
    /** Guards the writes of {@code world.properties}, which read it first. */
    private final Object memoryLock = new Object();

    WorldMemory(Overlobby.Log log, Path dir) {
        this.log = log;
        this.dir = dir;
    }

    /** The world's own folder of this computer's files. */
    Path worldDir(String id) {
        return dir.resolve(id);
    }

    /** What is remembered of the world ({@code world.properties}); empty if nothing is. */
    Properties remembered(String id) {
        Properties p = new Properties();
        try {
            Path f = worldDir(id).resolve("world.properties");
            if (Files.exists(f)) p.load(new StringReader(Files.readString(f)));
        } catch (IOException | IllegalArgumentException e) {
            // Nothing remembered.
        }
        return p;
    }

    void remember(String id, String key, String value) {
        remember(id, Map.of(key, value));
    }

    /** Sets these at once; an empty value removes its key. */
    void remember(String id, Map<String, String> values) {
        synchronized (memoryLock) {
            rememberNow(id, values);
        }
    }

    private void rememberNow(String id, Map<String, String> values) {
        try {
            Properties p = remembered(id);
            for (Map.Entry<String, String> e : values.entrySet()) {
                if (e.getValue().isEmpty()) p.remove(e.getKey());
                else p.setProperty(e.getKey(), e.getValue());
            }
            StringWriter w = new StringWriter();
            p.store(w, null);
            Files.createDirectories(worldDir(id));
            Path side = worldDir(id).resolve("world.properties.tmp");
            Files.writeString(side, w.toString());
            PrivateFiles.place(side, worldDir(id).resolve("world.properties"));
        } catch (IOException e) {
            log.warn("A shared world's state could not be kept (" + e.getClass().getSimpleName() + ").");
        }
    }

    // What this computer played and did not send yet (PROTOCOL 10.4) is in one folder: the one marked. Only
    // that folder goes on without a download; any other (a second game, the world copied or moved) is no
    // unsent save of ours, so an older folder never goes up over newer saves.

    void markHosting(String id, Path folder) {
        remember(id, Map.of("hosting", "true", "folder", folder.toAbsolutePath().normalize().toString()));
    }

    /** Clears the mark, only if it is {@code folder}'s. */
    void unmarkHosting(String id, Path folder) {
        synchronized (memoryLock) {
            if (hostingIn(remembered(id), folder)) rememberNow(id, Map.of("hosting", "false", "folder", ""));
        }
    }

    /**
     * A claim of this term worked though its session had ended: nobody held the world since what is unsent in
     * {@code folder}. Not when the mark is another folder's: that one is older than the term.
     */
    void claimed(String id, Path folder, long term) {
        synchronized (memoryLock) {
            Properties kept = remembered(id);
            if (hostingIn(kept, folder) && term > termOf(kept)) rememberNow(id, Map.of("term", String.valueOf(term)));
        }
    }

    /** The website's rewind this computer did last, by its request: never done twice, though its report got lost. */
    void rewound(String id, String request) {
        remember(id, "rewound", request);
    }

    /** Whether the mark is this folder's. Paths compare as the system does (Windows: whatever the case). */
    static boolean hostingIn(Properties kept, Path folder) {
        if (!Boolean.parseBoolean(kept.getProperty("hosting", "false"))) return false;
        try {
            String marked = kept.getProperty("folder", "");
            return !marked.isEmpty() && Path.of(marked).equals(folder.toAbsolutePath().normalize());
        } catch (InvalidPathException e) {
            return false;
        }
    }

    // Who may join (13.9), kept on this computer for when the gate can't be reached.

    private Path accessFile(String id) {
        return worldDir(id).resolve("access.json");
    }

    /** From the gate, kept on disk; the kept one if the gate can't be reached. On a worker. */
    Access readAccess(Gate g, String id) {
        try {
            Access a = WorldState.access(g.get(id, "/access"));
            if (a != null) {
                keepAccess(id, a);
                return a;
            }
        } catch (IOException | RuntimeException e) {
            // As last read.
        }
        return keptAccess(id);
    }

    void keepAccess(String id, Access a) {
        try {
            Files.createDirectories(worldDir(id));
            Path side = worldDir(id).resolve("access.json.tmp");
            Files.writeString(side, Json.encode(WorldState.accessBody(0, a)));
            PrivateFiles.place(side, accessFile(id));
        } catch (IOException e) {
            log.warn("Who may join a shared world could not be kept (" + e.getClass().getSimpleName() + ").");
        }
    }

    /** Who may join, as last read on this computer; null if it never was. */
    Access keptAccess(String id) {
        try {
            Path f = accessFile(id);
            if (!Files.exists(f) || Files.size(f) > (1 << 20)) return null;
            return WorldState.access((Map<?, ?>) Json.parse(Files.readString(f)));
        } catch (IOException | Bytes.Malformed | RuntimeException e) {
            return null;
        }
    }

    /** The highest term this computer claimed for the world, as remembered; 0 unknown. */
    static long termOf(Properties kept) {
        try {
            return Math.max(0, Long.parseLong(kept.getProperty("term", "0")));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
