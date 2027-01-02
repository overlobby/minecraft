package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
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

    /** {@link Manifest.FileState#modified} of a stored file that could not be read here since: always read again. */
    static final long NOT_READ = -1;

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
     * @param leftOut  what is not uploaded, by path, and why: what could not be read first
     * @param complete false if something the world needs could not be read now; it is read at the next save
     * @param unread   the system refused to read a file or folder: its stored version stays, and it is read at the next save
     */
    record Result(Manifest next, List<String> leftOut, boolean complete, int changed, boolean unread) {}

    /** Nothing can be saved: the system refuses to read a file that the world is no world without. */
    static final class Unreadable extends IOException {
        Unreadable(String path, IOException why) {
            super(path, why);
        }
    }

    private final Path world;
    private final Manifest sent;
    private final Manifest next;
    private final Level level;
    private final Sink sink;
    private final long repackBefore;
    private final long since;
    /** Nothing writes the world, and it was read before: a chunk that makes no sense is damaged, not half written. */
    private final boolean settled;
    private final List<String> leftOut = new ArrayList<>();
    /** What could not be read, named before what is never uploaded. */
    private final List<String> unreadable = new ArrayList<>();
    private final Names.Clashes clashes = new Names.Clashes();
    private final Set<Pack.ChunkKey> seenChunks = new HashSet<>();
    private final Set<String> seenFiles = new HashSet<>();
    /** Region files that could not be read now: their chunks stay as they were. */
    private final Set<String> skippedRegions = new HashSet<>();
    /** Links, and what could not be read, each with a "/" after it: what was stored at or below one stays. */
    private final Set<String> kept = new HashSet<>();
    private boolean complete = true;
    private boolean unread;
    private int changed;

    private Scanner(Path world, Manifest sent, Level level, Sink sink, long nowS, long repackBefore, boolean settled) {
        this.settled = settled;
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
        return scan(world, sent, level, nowS, repackBefore, false, sink);
    }

    /**
     * @param settled nothing writes the world, and a scan a while ago met a chunk that makes no sense: one that
     *                still does is damaged. It is left out, its stored version stays, and the save counts as whole.
     */
    static Result scan(Path world, Manifest sent, Level level, long nowS, long repackBefore, boolean settled, Sink sink) throws IOException {
        Scanner s = new Scanner(world, sent, level, sink, nowS, repackBefore, settled);
        s.walk(world, "", 0);
        s.stillThere();
        s.gone();
        List<String> out = new ArrayList<>(s.unreadable);
        out.addAll(s.leftOut);
        return new Result(s.next, List.copyOf(out), s.complete, s.changed, s.unread);
    }

    /**
     * A world always has a level.dat: without it this is a folder that was lost (a disk pulled out while it was
     * read), not a world whose every file was deleted. Asked before anything counts as gone.
     */
    private void stillThere() throws IOException {
        if (!sent.files.containsKey(LEVEL) && !seenFiles.contains(LEVEL)) return;
        try {
            if (!seenFiles.contains(LEVEL)) throw new NoSuchFileException(LEVEL);
            list(world);
            Files.readAttributes(world.resolve(LEVEL), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new Unreadable(LEVEL, e);
        }
    }

    /** What is in a folder, by name; all of it before any of it is used, so that a listing cut short counts as none. */
    private static Map<String, Path> list(Path dir) throws IOException {
        Map<String, Path> entries = new TreeMap<>();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(dir)) {
            for (Path p : d) entries.put(p.getFileName().toString(), p);
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        return entries;
    }

    /**
     * The system refused to read this file or folder (locked by another program, no permission, a bad disk): what
     * is stored of it stays, and it is read again at the next save. The save counts as whole without it, but for
     * what the world needs; without a stored version of that there is no save.
     */
    private void unread(String path, IOException why) throws IOException {
        if (Names.leftOut(path) != null || Names.leftOut(path + "/x") != null) return;
        boolean stored = false;
        boolean needed = needed(path);
        for (Map.Entry<String, Manifest.FileState> f : sent.files.entrySet()) {
            if (!f.getKey().equals(path) && !f.getKey().startsWith(path + "/")) continue;
            stored = true;
            needed |= needed(f.getKey());
            Manifest.FileState was = f.getValue();
            // How it is on this disk is not known.
            next.files.put(f.getKey(), new Manifest.FileState(was.size(), NOT_READ, was.length(), was.sha(), was.seq()));
        }
        for (Pack.ChunkKey k : sent.chunks.keySet()) {
            if (!k.regionPath().equals(path) && !k.regionPath().startsWith(path + "/")) continue;
            stored = needed = true;
            break;
        }
        if (path.isEmpty() || path.equals(LEVEL) || needed && !stored) throw new Unreadable(path, why);
        kept.add(path + "/");
        if (needed) complete = false;
        unread = true;
        if (unreadable.size() < 1000) unreadable.add(path + " (can't be read)");
    }

    /** Chunks, players and what the game and mods keep of the world; not a mod's settings or a data pack. */
    private static boolean needed(String path) {
        if (path.equals(LEVEL)) return true;
        String[] s = path.split("/");
        if (s[0].equals("datapacks")) return false;
        for (int i = 0; i < s.length; i++) {
            if (Names.CHUNK_FOLDERS.contains(s[i]) || s[i].equals("playerdata") || s[i].equals("players") || s[i].equals("data")
                    || i == 0 && (s[i].equals("dimensions") || s[i].matches("DIM-?[0-9]+"))) return true;
        }
        return false;
    }

    private void walk(Path dir, String rel, int depth) throws IOException {
        if (depth > Names.MAX_SEGMENTS) return;
        Map<String, Path> entries;
        try {
            entries = list(dir);
        } catch (NoSuchFileException e) {
            if (depth == 0) throw new Unreadable("", e);
            // Gone while we looked.
            return;
        } catch (IOException e) {
            unread(rel, e);
            return;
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
            try {
                if (Names.CHUNK_FOLDERS.contains(name) && isContainer(e.getValue())) containers.add(name);
            } catch (NoSuchFileException gone) {
                // Gone while we looked.
            } catch (IOException x) {
                unread(rel.isEmpty() ? name : rel + "/" + name, x);
            }
        }
        for (Map.Entry<String, Path> e : entries.entrySet()) {
            String name = e.getKey();
            Path p = e.getValue();
            String path = rel.isEmpty() ? name : rel + "/" + name;
            if (name.startsWith(TEMP_PREFIX) || kept.contains(path + "/")) continue;
            BasicFileAttributes a = attributes(p, path);
            if (a == null) continue;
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
        return list(p).keySet().stream().anyMatch(name -> Names.region(name) != null);
    }

    /** Null if it is gone, or can't be read ({@link #unread}). */
    private BasicFileAttributes attributes(Path p, String path) throws IOException {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException gone) {
            return null;
        } catch (IOException e) {
            unread(path, e);
            return null;
        }
    }

    private void leave(String path, String why) {
        if (leftOut.size() < 1000) leftOut.add(path + " (" + why + ")");
    }

    private void link(String path) {
        kept.add(path + "/");
        leave(path, "a link");
    }

    /** Whether it is a link or could not be read, or is below one that is. */
    private boolean stays(String path) {
        if (kept.isEmpty()) return false;
        String p = path + "/";
        for (int i = p.indexOf('/'); i >= 0; i = p.indexOf('/', i + 1)) if (kept.contains(p.substring(0, i + 1))) return true;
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
        Map<String, Path> entries;
        try {
            entries = list(dir);
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException e) {
            unread(rel, e);
            return;
        }
        for (Map.Entry<String, Path> e : entries.entrySet()) {
            String name = e.getKey();
            Path p = e.getValue();
            String path = rel + "/" + name;
            if (name.startsWith(TEMP_PREFIX) || Names.isExternal(name)) continue;
            int[] xz = Names.region(name);
            BasicFileAttributes a = attributes(p, path);
            if (a == null) continue;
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
            } catch (Bytes.Malformed x) {
                leave(path, "a name that clashes with another");
                continue;
            }
            region(p, dir, new int[] {folder, xz[0], xz[1]}, dimension, path);
        }
    }

    private void region(Path file, Path dir, int[] fxz, String dimension, String path) throws IOException {
        FileChannel open;
        try {
            open = FileChannel.open(file, StandardOpenOption.READ);
        } catch (NoSuchFileException e) {
            // Gone while we looked: its chunks are gone too.
            return;
        } catch (IOException e) {
            unread(path, e);
            return;
        }
        int damaged = 0;
        try (FileChannel c = open) {
            Regions.Slot[] table;
            try {
                table = Regions.table(c);
                // The game leaves no empty file where chunks were: that is one a crash or a full disk cut off.
                if (table != null && c.size() == 0 && storedIn(path)) table = null;
            } catch (IOException e) {
                unread(path, e);
                return;
            }
            if (table == null) {
                skippedRegions.add(path);
                if (settled) unreadable.add(path + " (damaged)");
                else complete = false;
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
                    if (settled) {
                        damaged++;
                        // Not read again until the game writes it anew.
                        if (was != null) next.chunks.put(key, new Manifest.ChunkState(s, was.compression(), was.length(), was.sha(), was.seq()));
                    } else {
                        complete = false;
                    }
                    continue;
                } catch (IOException e) {
                    unread(path, e);
                    return;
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
        } finally {
            if (damaged > 0) unreadable.add(path + " (damaged chunks: " + damaged + ")");
        }
    }

    private boolean storedIn(String region) {
        return sent.chunks.keySet().stream().anyMatch(k -> k.regionPath().equals(region));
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
        } catch (IOException e) {
            unread(path, e);
            return;
        }
        BasicFileAttributes after = attributes(p, path);
        if (after == null) {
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
            if (seenChunks.contains(k) || skippedRegions.contains(k.regionPath()) || stays(k.regionPath())) continue;
            sink.put(Pack.Entry.chunkGone(k), null);
            next.chunks.remove(k);
            changed++;
        }
        for (String path : List.copyOf(sent.files.keySet())) {
            if (seenFiles.contains(path)) continue;
            // A file now left out stays in storage as it was: a cache that a mod made later is no reason to delete.
            if (Names.leftOut(path) != null || stays(path)) continue;
            sink.put(Pack.Entry.fileGone(path), null);
            next.files.remove(path);
            changed++;
        }
    }
}
