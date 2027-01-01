package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Finds what changed in a world folder since {@link Manifest}: chunks by their region tables, other
 * files whole. Runs while the game's saving is off; reads only what may have changed.
 */
final class Scanner {
    static final String LEVEL = "level.dat";
    /**
     * The game's copy of the previous level.dat, which it opens when level.dat can't be read. It goes as
     * level.dat does, without the host's player (PROTOCOL 13.1): else the next host would open it as that
     * player.
     */
    static final String LEVEL_OLD = "level.dat_old";

    /** Whether a path is a level.dat that goes without the host's player. */
    static boolean level(String path) {
        return path.equals(LEVEL) || path.equals(LEVEL_OLD);
    }
    /** Files of ours in a world folder while they are written; never uploaded. */
    static final String TEMP_PREFIX = ".overlobby-";

    /** Takes the entries of a save, in order. Returns the seq of the pack the entry went into. */
    interface Sink {
        long put(Pack.Entry entry, byte[] data) throws IOException;
    }

    /** Turns level.dat as the game wrote it into what goes into a pack (PROTOCOL 13.1). */
    interface Level {
        byte[] without(byte[] levelDat) throws IOException;
    }

    /**
     * @param next     the manifest after this save
     * @param leftOut  what is never uploaded, by path, and why
     * @param complete false if something could not be read now; it is read at the next save
     */
    record Result(Manifest next, List<String> leftOut, boolean complete, int changed) {}

    private final Path world;
    private final Manifest sent;
    private final Manifest next;
    private final Level level;
    private final Sink sink;
    private final long repackBefore;
    private final long since;
    private final List<String> leftOut = new ArrayList<>();
    private final Names.Clashes clashes = new Names.Clashes();
    private final Set<Pack.ChunkKey> seenChunks = new HashSet<>();
    private final Set<String> seenFiles = new HashSet<>();
    /** Region files that could not be read now: their chunks stay as they were. */
    private final Set<String> skippedRegions = new HashSet<>();
    /** Links, each with a "/" after it: what was stored at or below one before it became a link stays. */
    private final Set<String> links = new HashSet<>();
    private boolean complete = true;
    private int changed;

    private Scanner(Path world, Manifest sent, Level level, Sink sink, long nowS, long repackBefore) {
        this.world = world;
        this.sent = sent;
        this.next = sent.copy();
        this.next.readAt = nowS;
        this.level = level;
        this.sink = sink;
        this.repackBefore = repackBefore;
        // What was written in the second of the last read, or after, is read again.
        this.since = sent.readAt - 1;
    }

    /**
     * @param repackBefore entries in packs with a lower seq are written again (a {@code repack} request); 0 none
     */
    static Result scan(Path world, Manifest sent, Level level, long nowS, long repackBefore, Sink sink) throws IOException {
        Scanner s = new Scanner(world, sent, level, sink, nowS, repackBefore);
        s.walk(world, "", 0);
        // A world always has one: without it this is a folder that was lost, not a world whose every file was deleted.
        if (sent.files.containsKey(LEVEL) && !s.seenFiles.contains(LEVEL)) throw new NoSuchFileException(LEVEL);
        s.gone();
        return new Result(s.next, List.copyOf(s.leftOut), s.complete, s.changed);
    }

    private void walk(Path dir, String rel, int depth) throws IOException {
        if (depth > Names.MAX_SEGMENTS) return;
        Map<String, Path> entries = new TreeMap<>();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(dir)) {
            for (Path p : d) entries.put(p.getFileName().toString(), p);
        }
        if (depth == 0 && entries.containsKey(LEVEL)) {
            // First, so that no other file with its name in another case takes its place (Names.Clashes).
            Map<String, Path> first = new LinkedHashMap<>();
            first.put(LEVEL, entries.remove(LEVEL));
            first.putAll(entries);
            entries = first;
        }
        Set<String> containers = new HashSet<>();
        for (Map.Entry<String, Path> e : entries.entrySet()) {
            String name = e.getKey();
            if (Names.CHUNK_FOLDERS.contains(name) && isContainer(e.getValue())) containers.add(name);
        }
        for (Map.Entry<String, Path> e : entries.entrySet()) {
            String name = e.getKey();
            Path p = e.getValue();
            String path = rel.isEmpty() ? name : rel + "/" + name;
            if (name.startsWith(TEMP_PREFIX)) continue;
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException gone) {
                continue;
            }
            if (a.isSymbolicLink() || a.isOther()) {
                link(path);
                continue;
            }
            if (a.isDirectory()) {
                String why = Names.leftOut(path + "/x");
                if (why != null && Names.leftOut(path) == null) {
                    leave(path + "/", why);
                    continue;
                }
                if (containers.contains(name)) {
                    container(p, rel, Names.CHUNK_FOLDERS.indexOf(name) + 1, path, depth + 1);
                } else {
                    walk(p, path, depth + 1);
                }
            } else if (a.isRegularFile()) {
                file(p, path, a);
            }
        }
    }

    private static boolean isContainer(Path p) throws IOException {
        if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) return false;
        try (DirectoryStream<Path> d = Files.newDirectoryStream(p, "r.*.mca")) {
            for (Path f : d) if (Names.region(f.getFileName().toString()) != null) return true;
        }
        return false;
    }

    private void leave(String path, String why) {
        if (leftOut.size() < 1000) leftOut.add(path + " (" + why + ")");
    }

    private void link(String path) {
        links.add(path + "/");
        leave(path, "a link");
    }

    private boolean linked(String path) {
        if (links.isEmpty()) return false;
        String p = path + "/";
        for (int i = p.indexOf('/'); i >= 0; i = p.indexOf('/', i + 1)) if (links.contains(p.substring(0, i + 1))) return true;
        return false;
    }

    /** @param depth the container's own, as {@link #walk} counts */
    private void container(Path dir, String dimension, int folder, String rel, int depth) throws IOException {
        try {
            Names.checkDimension(dimension);
        } catch (Bytes.Malformed e) {
            leave(rel + "/", "a name that other computers can't take");
            return;
        }
        try (DirectoryStream<Path> d = Files.newDirectoryStream(dir)) {
            for (Path p : d) {
                String name = p.getFileName().toString();
                String path = rel + "/" + name;
                if (name.startsWith(TEMP_PREFIX) || Names.isExternal(name)) continue;
                int[] xz = Names.region(name);
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!a.isRegularFile()) {
                    if (a.isSymbolicLink() || a.isOther()) link(path);
                    else if (a.isDirectory()) walk(p, path, depth + 1);
                    continue;
                }
                if (xz == null) {
                    file(p, path, a);
                    continue;
                }
                try {
                    clashes.add(path);
                } catch (Bytes.Malformed e) {
                    leave(path, "a name that clashes with another");
                    continue;
                }
                region(p, dir, new int[] {folder, xz[0], xz[1]}, dimension, path);
            }
        }
    }

    private void region(Path file, Path dir, int[] fxz, String dimension, String path) throws IOException {
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ)) {
            Regions.Slot[] table = Regions.table(c);
            if (table == null) {
                skippedRegions.add(path);
                complete = false;
                return;
            }
            for (int i = 0; i < 1024; i++) {
                Pack.ChunkKey key = new Pack.ChunkKey(fxz[0], dimension, fxz[1], fxz[2], i);
                Regions.Slot s = table[i];
                if (s == null) continue;
                seenChunks.add(key);
                Manifest.ChunkState was = sent.chunks.get(key);
                boolean repack = was != null && was.seq() < repackBefore;
                if (was != null && !repack && s.equals(was.slot()) && s.time() < since) continue;
                Regions.Chunk ch;
                try {
                    ch = Regions.read(c, dir, key);
                } catch (Regions.Torn t) {
                    complete = false;
                    continue;
                }
                if (ch == null) {
                    // Emptied while we looked.
                    seenChunks.remove(key);
                    continue;
                }
                byte[] sha = Pack.sha256(ch.data());
                if (was != null && !repack && MessageDigest.isEqual(sha, was.sha()) && was.compression() == ch.compression()) {
                    next.chunks.put(key, new Manifest.ChunkState(s, was.compression(), was.length(), was.sha(), was.seq()));
                    continue;
                }
                long seq = sink.put(Pack.Entry.chunk(key, ch.compression(), ch.time(), 0, ch.data().length, sha), ch.data());
                next.chunks.put(key, new Manifest.ChunkState(s, ch.compression(), ch.data().length, sha, seq));
                changed++;
            }
        } catch (NoSuchFileException e) {
            // Gone while we looked: its chunks are gone too.
        }
    }

    private void file(Path p, String path, BasicFileAttributes a) throws IOException {
        String why = Names.leftOut(path);
        if (why != null) {
            leave(path, why);
            return;
        }
        try {
            Names.checkFile(path);
            clashes.add(path);
        } catch (Bytes.Malformed e) {
            leave(path, "a name that other computers can't take");
            return;
        }
        if (a.size() > Pack.MAX_FILE) {
            // Not gone: what was stored before it grew stays.
            seenFiles.add(path);
            leave(path, "over 64 MiB");
            return;
        }
        seenFiles.add(path);
        Manifest.FileState was = sent.files.get(path);
        long modified = a.lastModifiedTime().toMillis();
        boolean repack = was != null && was.seq() < repackBefore;
        boolean level = level(path);
        if (was != null && !repack && was.size() == a.size() && was.modified() == modified && modified < since * 1000) {
            return;
        }
        byte[] data;
        try (InputStream in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
            data = in.readNBytes(Pack.MAX_FILE + 1);
        } catch (NoSuchFileException e) {
            seenFiles.remove(path);
            return;
        }
        BasicFileAttributes after;
        try {
            after = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            seenFiles.remove(path);
            return;
        }
        if (data.length != a.size() || after.size() != a.size() || after.lastModifiedTime().toMillis() != modified) {
            // Taken only when it did not change while it was read; the next save tries again.
            leave(path, "changed while it was read");
            complete = false;
            if (was == null) seenFiles.remove(path);
            return;
        }
        if (level) {
            try {
                data = this.level.without(data);
            } catch (IOException | RuntimeException e) {
                leave(path, "the host's player could not be taken out");
                // The game's spare copy only: a save without it still counts as whole.
                if (path.equals(LEVEL)) complete = false;
                return;
            }
        }
        put(path, data, a.size(), modified);
    }

    private void put(String path, byte[] data, long size, long modified) throws IOException {
        if (data.length > Pack.MAX_FILE) {
            leave(path, "over 64 MiB");
            return;
        }
        seenFiles.add(path);
        Manifest.FileState was = sent.files.get(path);
        byte[] sha = Pack.sha256(data);
        boolean repack = was != null && was.seq() < repackBefore;
        if (was != null && !repack && MessageDigest.isEqual(sha, was.sha())) {
            next.files.put(path, new Manifest.FileState(size, modified, was.length(), was.sha(), was.seq()));
            return;
        }
        long seq = sink.put(Pack.Entry.file(path, 0, data.length, sha), data);
        next.files.put(path, new Manifest.FileState(size, modified, data.length, sha, seq));
        changed++;
    }

    /** What was there and is no more. */
    private void gone() throws IOException {
        for (Pack.ChunkKey k : List.copyOf(sent.chunks.keySet())) {
            if (seenChunks.contains(k) || skippedRegions.contains(k.regionPath()) || linked(k.regionPath())) continue;
            sink.put(Pack.Entry.chunkGone(k), null);
            next.chunks.remove(k);
            changed++;
        }
        for (String path : List.copyOf(sent.files.keySet())) {
            if (seenFiles.contains(path)) continue;
            // A file now left out stays in storage as it was: a cache that a mod made later is no reason to delete.
            if (Names.leftOut(path) != null || linked(path)) continue;
            sink.put(Pack.Entry.fileGone(path), null);
            next.files.remove(path);
            changed++;
        }
    }
}
