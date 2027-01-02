package com.overlobby.core.impl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Writes entries from storage into a world folder: whole files, and chunks into region files that are
 * built anew and moved over the old ones. Every name was checked by {@link Pack#read} or {@link
 * Summary#read}; every folder on the way is checked here (PROTOCOL 14.2, 7).
 */
final class Copier {
    private Copier() {}

    /** The bytes of an entry, checked against its hash. */
    interface Data {
        byte[] get(Pack.Entry e) throws IOException, Bytes.Malformed;
    }

    /**
     * Puts these entries (each the newest for its place, gone ones included) into the world and the
     * manifest. Region files that hold any of them are written again whole.
     *
     * @param seqs the seq of the pack each entry is in, by {@link Pack.Entry#id}
     */
    static void apply(Path world, Manifest m, List<Pack.Entry> entries, Map<Object, Long> seqs, Data data)
            throws IOException, Bytes.Malformed {
        Map<String, List<Pack.Entry>> byRegion = new LinkedHashMap<>();
        for (Pack.Entry e : entries) {
            if (e.key() != null) byRegion.computeIfAbsent(e.key().regionPath(), k -> new ArrayList<>()).add(e);
        }
        // What is gone goes first: a file that became a folder, a folder that became a file, and a name
        // whose case changed (one file on Windows and macOS) are then written into a free place.
        for (Pack.Entry e : entries) {
            if (e.key() != null || !e.gone()) continue;
            delete(world, e.path());
            m.files.remove(e.path());
        }
        for (Pack.Entry e : entries) {
            if (e.key() != null || e.gone()) continue;
            long seq = seqs.getOrDefault(e.path(), 0L);
            Manifest.FileState was = m.files.get(e.path());
            if (was != null && MessageDigest.isEqual(was.sha(), e.sha()) && grown(world, e.path())) {
                // Only packed again: no reason to write over what grew past the limit here since.
                m.files.put(e.path(), new Manifest.FileState(was.size(), was.modified(), was.length(), was.sha(), seq));
                continue;
            }
            byte[] b = data.get(e);
            Path at = writeFile(world, e.path(), b);
            long size = Files.size(at);
            m.files.put(e.path(), new Manifest.FileState(size, Files.getLastModifiedTime(at, LinkOption.NOFOLLOW_LINKS).toMillis(), b.length, e.sha(), seq));
        }
        for (Map.Entry<String, List<Pack.Entry>> r : byRegion.entrySet()) region(world, m, r.getKey(), r.getValue(), seqs, data);
    }

    private static boolean grown(Path world, String path) throws IOException {
        Path file = Names.place(world, path);
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) > Pack.MAX_FILE;
    }

    /**
     * Writes one region file anew: each place gets its change, else keeps the chunk the old file has. Chunks
     * pass one at a time, so a region of large chunks never is in memory at once; a kept chunk's {@code
     * .mcc} file stays as it is, and a changed one's is replaced only after the region file.
     */
    private static void region(Path world, Manifest m, String path, List<Pack.Entry> changes, Map<Object, Long> seqs, Data data)
            throws IOException, Bytes.Malformed {
        Pack.ChunkKey any = changes.get(0).key();
        Path file = Names.place(world, path);
        Path folder = file.getParent();
        String folderPath = path.substring(0, path.lastIndexOf('/') + 1);
        Pack.Entry[] changed = new Pack.Entry[1024];
        for (Pack.Entry e : changes) changed[e.key().index()] = e;
        boolean[] wasExternal = new boolean[1024];
        Regions.Slot[] slots = new Regions.Slot[1024];
        Path side = folder.resolve(Scanner.TEMP_PREFIX + UUID.randomUUID() + ".tmp");
        // Each changed large chunk's new .mcc bytes, beside its file until the region file is in place.
        Map<Path, Path> mccs = new LinkedHashMap<>();
        try {
            // Closed before the move: Windows won't replace a file that is open.
            try (FileChannel old = Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? FileChannel.open(file, StandardOpenOption.READ) : null) {
                Regions.Slot[] table = old == null ? null : Regions.table(old);
                for (Pack.Entry e : changes) {
                    int i = e.key().index();
                    if (table == null || table[i] == null) continue;
                    Regions.Chunk was = Regions.readInPlace(old, folder, e.key());
                    wasExternal[i] = was != null && (was.compression() & Pack.EXTERNAL) != 0;
                }
                Regions.write(side, i -> {
                    Pack.Entry e = changed[i];
                    if (e != null) return e.gone() ? null : new Regions.Chunk(e.compression(), e.time(), data.get(e));
                    if (table == null || table[i] == null) return null;
                    return Regions.readInPlace(old, folder, new Pack.ChunkKey(any.folder(), any.dimension(), any.rx(), any.rz(), i));
                }, slots, (index, bytes) -> {
                    Pack.ChunkKey k = new Pack.ChunkKey(any.folder(), any.dimension(), any.rx(), any.rz(), index);
                    Path to = Names.place(world, folderPath + Names.externalName(k.chunkX(), k.chunkZ()));
                    mccs.put(to, writeSide(to, bytes));
                });
            }
            if (Arrays.stream(slots).allMatch(Objects::isNull)) Files.deleteIfExists(file);
            else PrivateFiles.place(side, file);
            // A rewrite that stops before here leaves the old region file with its old .mcc files.
            for (Map.Entry<Path, Path> mcc : mccs.entrySet()) PrivateFiles.place(mcc.getValue(), mcc.getKey());
        } finally {
            Files.deleteIfExists(side);
            for (Path p : mccs.values()) Files.deleteIfExists(p);
        }
        for (Pack.Entry e : changes) {
            if (e.gone()) m.chunks.remove(e.key());
            else m.chunks.put(e.key(), new Manifest.ChunkState(slots[e.key().index()], e.compression(), e.length(), e.sha(), seqs.getOrDefault(e.key(), 0L)));
        }
        // Places that kept their chunk moved in the file: only this region's places, not the world's.
        for (int i = 0; i < 1024; i++) {
            Pack.ChunkKey k = new Pack.ChunkKey(any.folder(), any.dimension(), any.rx(), any.rz(), i);
            Manifest.ChunkState c = m.chunks.get(k);
            if (c != null) m.chunks.put(k, new Manifest.ChunkState(slots[i], c.compression(), c.length(), c.sha(), c.seq()));
        }
        // .mcc files of chunks that are no longer large, or gone.
        for (Pack.Entry e : changes) {
            int i = e.key().index();
            if (!wasExternal[i] || !e.gone() && (e.compression() & Pack.EXTERNAL) != 0) continue;
            Files.deleteIfExists(folder.resolve(Names.externalName(e.key().chunkX(), e.key().chunkZ())));
        }
    }

    /** Writes a file to a new name in its folder, then moves it over the old one. */
    static Path writeFile(Path world, String path, byte[] b) throws IOException {
        Path to = Names.place(world, path);
        Path side = writeSide(to, b);
        try {
            PrivateFiles.place(side, to);
        } finally {
            Files.deleteIfExists(side);
        }
        return to;
    }

    /** Writes the bytes to a new name next to {@code to}, for the caller to move over it. */
    private static Path writeSide(Path to, byte[] b) throws IOException {
        Path side = to.resolveSibling(Scanner.TEMP_PREFIX + UUID.randomUUID() + ".tmp");
        try (FileChannel c = FileChannel.open(side, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.wrap(b);
            while (buf.hasRemaining()) c.write(buf);
            c.force(true);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(side);
            throw e;
        }
        return side;
    }

    /**
     * Deletes a file of the world, never through a link (PROTOCOL 14.2, 7): every folder on the way must
     * be a real one. Folders it leaves empty go too, so that a file may take their name.
     */
    static void delete(Path world, String path) throws IOException {
        Path at = world;
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length; i++) {
            at = at.resolve(segments[i]);
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(at, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException e) {
                return;
            }
            if (a.isSymbolicLink() || a.isOther()) throw new IOException("a link in the world");
            if (i < segments.length - 1 && !a.isDirectory()) return;
        }
        Files.deleteIfExists(at);
        for (Path p = at.getParent(); p != null && !p.equals(world) && p.startsWith(world); p = p.getParent()) {
            try (DirectoryStream<Path> d = Files.newDirectoryStream(p)) {
                if (d.iterator().hasNext()) break;
            }
            Files.delete(p);
        }
    }

    /**
     * Whether the world is still what the manifest says: every chunk and file it lists, by its place and
     * time on this disk where those are known and the same, else by its hash. level.dat is compared as it
     * goes into a pack, with the host's player taken out ({@code level}). False at the first that differs.
     */
    static boolean matches(Path world, Manifest m, Scanner.Level level) {
        try {
            Map<String, List<Pack.ChunkKey>> byRegion = new HashMap<>();
            for (Pack.ChunkKey k : m.chunks.keySet()) byRegion.computeIfAbsent(k.regionPath(), x -> new ArrayList<>()).add(k);
            for (Map.Entry<String, List<Pack.ChunkKey>> r : byRegion.entrySet()) {
                Path file = world;
                for (String s : r.getKey().split("/")) file = file.resolve(s);
                try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                    Regions.Slot[] table = Regions.table(c);
                    if (table == null) return false;
                    for (Pack.ChunkKey k : r.getValue()) {
                        Manifest.ChunkState want = m.chunks.get(k);
                        if (want.slot() != null && want.slot().equals(table[k.index()])) continue;
                        Regions.Chunk ch = Regions.read(c, file.getParent(), k);
                        if (ch == null || !MessageDigest.isEqual(Pack.sha256(ch.data()), want.sha())) return false;
                    }
                }
            }
            for (Map.Entry<String, Manifest.FileState> f : m.files.entrySet()) {
                Manifest.FileState want = f.getValue();
                // The system refused to read it at the last save (Scanner): what is listed is older, and stays so.
                if (want.modified() == Scanner.NOT_READ) continue;
                Path file = world;
                for (String s : f.getKey().split("/")) file = file.resolve(s);
                BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!a.isRegularFile()) return false;
                if (a.size() == want.size() && a.lastModifiedTime().toMillis() == want.modified()) continue;
                // Left out since it grew (Scanner): what is listed is older, and stays so.
                if (a.size() > Pack.MAX_FILE) continue;
                byte[] b = Files.readAllBytes(file);
                if (Scanner.level(f.getKey())) b = level.without(b);
                if (!MessageDigest.isEqual(Pack.sha256(b), want.sha())) return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Moves what is never uploaded (PROTOCOL 14.1) from a world's old folder into the one built in its place,
     * where the place is free: nobody else has it. A file left out only for its size, or because it can't be
     * read, also takes the place of the stored one that {@code over} gives up. Chunk files and the game's lock
     * file stay behind, as do links and files over the limit whose place is taken.
     *
     * @param over null: every place taken counts as not moved
     * @return false if something could not be moved: it is still in {@code old}
     */
    static boolean carry(Path old, Path folder, Predicate<String> over) throws IOException {
        return !isRealFolder(old) || carry(old, folder, "", over);
    }

    private static boolean carry(Path from, Path world, String rel, Predicate<String> over) throws IOException {
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(from)) {
            for (Path p : d) entries.add(p);
        }
        boolean all = true;
        for (Path p : entries) {
            String name = p.getFileName().toString();
            String path = rel.isEmpty() ? name : rel + "/" + name;
            if (name.startsWith(Scanner.TEMP_PREFIX) || name.equals("session.lock")) continue;
            try {
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (isRealFolder(a)) {
                    boolean whole = Names.leftOut(path) == null && Names.leftOut(path + "/x") != null;
                    if (!whole || !move(p, world, path, false)) all &= carry(p, world, path, over);
                } else if (!a.isRegularFile()) {
                    move(p, world, path, false);
                } else if (!chunks(rel, name)) {
                    if (!Names.mayGo(path)) all &= move(p, world, path, false);
                    else if (a.size() > Pack.MAX_FILE || !opens(p)) all &= move(p, world, path, over != null && over.test(path)) || over != null;
                }
            } catch (IOException e) {
                all = false;
            }
        }
        return all;
    }

    /** Whether the system lets this file be read: one it does not was never uploaded as it is now. */
    private static boolean opens(Path p) {
        try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Whether it is a file of chunks, which go one by one and not as a file; not in a dimension that is left out. */
    private static boolean chunks(String folder, String name) {
        int slash = folder.lastIndexOf('/');
        if (!Names.CHUNK_FOLDERS.contains(folder.substring(slash + 1)) || Names.region(name) == null && !Names.isExternal(name)) return false;
        try {
            Names.checkDimension(slash < 0 ? "" : folder.substring(0, slash));
            return true;
        } catch (Bytes.Malformed e) {
            return false;
        }
    }

    /** Moves a world's folder aside as a world of its own, in the same saves. */
    static Path aside(Path from, Path folder) throws IOException {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm", Locale.ROOT));
        Path to = folder.resolveSibling(folder.getFileName() + " - copy " + stamp);
        for (int i = 2; Files.exists(to, LinkOption.NOFOLLOW_LINKS); i++) to = folder.resolveSibling(folder.getFileName() + " - copy " + stamp + " (" + i + ")");
        Files.move(from, to);
        return to;
    }

    /** False if its place is taken. */
    private static boolean move(Path p, Path world, String path, boolean over) throws IOException {
        Path at = world;
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            at = at.resolve(segments[i]);
            Names.folder(at);
        }
        at = at.resolve(segments[segments.length - 1]);
        if (Files.exists(at, LinkOption.NOFOLLOW_LINKS) && !(over && Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS))) return false;
        PrivateFiles.place(p, at);
        return true;
    }

    /** Removes what a killed write left in the world: our temporary files. Never through a link. */
    static void tidy(Path world) {
        try {
            tidy(world, 0);
        } catch (IOException | RuntimeException e) {
            // Next time.
        }
    }

    private static void tidy(Path folder, int depth) throws IOException {
        if (depth > Names.MAX_SEGMENTS) return;
        try (DirectoryStream<Path> d = Files.newDirectoryStream(folder)) {
            for (Path p : d) {
                boolean real = isRealFolder(p);
                if (p.getFileName().toString().startsWith(Scanner.TEMP_PREFIX) && !real) Files.deleteIfExists(p);
                else if (real) tidy(p, depth + 1);
            }
        }
    }

    /** Deletes a folder and everything in it; a link of any kind inside is deleted, never what it points at. */
    static void deleteAll(Path folder) throws IOException {
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) return;
        if (isRealFolder(folder)) {
            try (DirectoryStream<Path> d = Files.newDirectoryStream(folder)) {
                for (Path p : d) deleteAll(p);
            }
        }
        try {
            Files.delete(folder);
        } catch (NoSuchFileException e) {
            // Gone.
        }
    }

    /** A folder of its own, read without following links: false for a missing one, a link and a junction. */
    static boolean isRealFolder(Path p) throws IOException {
        try {
            return isRealFolder(Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    /**
     * On Windows a junction or other reparse point reads as a folder that is neither a symbolic link nor
     * plain: {@code isOther}. Going into one would reach files outside the world.
     */
    static boolean isRealFolder(BasicFileAttributes a) {
        return a.isDirectory() && !a.isSymbolicLink() && !a.isOther();
    }
}
