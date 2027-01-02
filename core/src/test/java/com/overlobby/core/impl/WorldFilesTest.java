package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A world's files into packs and back: regions found by their shape, .mcc files, names, kill-safe writes. */
class WorldFilesTest {
    static final byte[] WORLD = HexFormat.of().parseHex("0123456789abcdef0123456789abcdef");
    static final Scanner.Level LEVEL = d -> d;
    /** A level.dat that holds the host's player after a bar. */
    static final Scanner.Level WITHOUT = d -> new String(d, StandardCharsets.UTF_8).split("\\|")[0].getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;

    static Regions.Chunk chunk(int compression, long time, String text) {
        return new Regions.Chunk(compression, time, text.getBytes(StandardCharsets.UTF_8));
    }

    /** A region file as the game writes it, with its .mcc files next to it. */
    static void region(Path folder, int rx, int rz, Map<Integer, Regions.Chunk> chunks) throws IOException {
        Files.createDirectories(folder);
        try {
            Regions.write(folder.resolve(Names.regionName(rx, rz)), chunks::get, new Regions.Slot[1024],
                    (i, b) -> Files.write(folder.resolve(Names.externalName(rx * 32 + (i & 31), rz * 32 + (i >> 5))), b));
        } catch (Bytes.Malformed e) {
            throw new AssertionError(e);
        }
    }

    /** A world with a bit of everything. */
    static void world(Path w) throws IOException {
        Files.createDirectories(w.resolve("data"));
        Files.writeString(w.resolve("level.dat"), "level");
        Files.writeString(w.resolve("data/raids.dat"), "raids");
        Map<Integer, Regions.Chunk> overworld = new HashMap<>();
        overworld.put(0, chunk(2, 100, "chunk 0"));
        overworld.put(1, chunk(2, 101, "chunk 1"));
        overworld.put(33, chunk(2 | Pack.EXTERNAL, 102, "a large chunk, kept in its own file"));
        region(w.resolve("region"), 0, 0, overworld);
        region(w.resolve("entities"), 0, 0, Map.of(5, chunk(2, 103, "entities")));
        region(w.resolve("DIM-1/region"), -1, 2, Map.of(1023, chunk(2, 104, "nether")));
        region(w.resolve("dimensions/minecraft/the_end/poi"), 3, -4, Map.of(7, chunk(2, 105, "poi")));
        Files.writeString(w.resolve("region/notes.txt"), "not a chunk");
        // Left out (14.1).
        Files.writeString(w.resolve("session.lock"), "lock");
        Files.createDirectories(w.resolve("DistantHorizons"));
        Files.writeString(w.resolve("DistantHorizons/data.bin"), "cache");
        Files.writeString(w.resolve("data/map.sqlite"), "db");
    }

    record Saved(Scanner.Result result, Path pack, List<Pack.Entry> entries) {}

    Saved scan(Path world, Manifest from, String name) throws IOException, Bytes.Malformed {
        Path pack = dir.resolve(name);
        Scanner.Result r;
        try (Pack.Writer w = new Pack.Writer(pack, WORLD, 1, 1, "", from.chunks.isEmpty() && from.files.isEmpty())) {
            r = Scanner.scan(world, from, LEVEL, System.currentTimeMillis() / 1000, 0, (e, d) -> {
                w.add(e, d);
                return 1;
            });
            w.finish(false);
        }
        try (FileChannel c = FileChannel.open(pack, StandardOpenOption.READ)) {
            return new Saved(r, pack, Pack.read(c, Files.size(pack), WORLD).entries());
        }
    }

    static void apply(Path to, Manifest m, Saved s) throws IOException, Bytes.Malformed {
        Map<Object, Long> seqs = new HashMap<>();
        for (Pack.Entry e : s.entries) seqs.put(e.id(), 1L);
        try (FileChannel c = FileChannel.open(s.pack, StandardOpenOption.READ)) {
            Copier.apply(to, m, s.entries, seqs, e -> Pack.data(c, e));
        }
    }

    /** What a world holds, as a player would see it: files, and every chunk's bytes and compression. */
    static Map<String, String> contents(Path w) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (var all = Files.walk(w)) {
            for (Path p : (Iterable<Path>) all::iterator) {
                if (!Files.isRegularFile(p)) continue;
                String rel = w.relativize(p).toString().replace('\\', '/');
                String name = p.getFileName().toString();
                if (Names.isExternal(name) || Names.leftOut(rel) != null) continue;
                if (Names.region(name) != null && Names.CHUNK_FOLDERS.contains(p.getParent().getFileName().toString())) {
                    try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
                        Regions.Slot[] t = Regions.table(c);
                        for (int i = 0; i < 1024; i++) {
                            if (t[i] == null) continue;
                            Regions.Chunk ch = Regions.read(c, p.getParent(), new Pack.ChunkKey(1, "", 0, 0, i));
                            out.put(rel + "#" + i, ch.compression() + " " + ch.time() + " " + new String(ch.data(), StandardCharsets.UTF_8));
                        }
                    }
                } else {
                    out.put(rel, Files.readString(p));
                }
            }
        }
        return out;
    }

    @Test
    void roundTrip() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Saved s = scan(a, new Manifest(), "1.pack");
        assertTrue(s.result.complete());
        assertEquals(3, s.result.leftOut().size(), s.result.leftOut().toString());
        assertTrue(s.result.leftOut().stream().anyMatch(l -> l.startsWith("session.lock")));
        assertTrue(s.result.leftOut().stream().anyMatch(l -> l.startsWith("DistantHorizons/")));
        Pack.Entry big = s.entries.stream().filter(e -> e.key() != null && e.key().index() == 33).findFirst().orElseThrow();
        assertEquals(2 | Pack.EXTERNAL, big.compression(), "a .mcc chunk keeps bit 7");
        assertEquals("dimensions/minecraft/the_end/poi/r.3.-4.mca",
                s.entries.stream().filter(e -> e.key() != null && e.key().folder() == 3).findFirst().orElseThrow().key().regionPath());

        Path b = dir.resolve("b");
        Files.createDirectories(b);
        Manifest m = new Manifest();
        apply(b, m, s);
        assertEquals(contents(a), contents(b));
        assertTrue(Files.exists(b.resolve("region/c.1.1.mcc")));
        assertTrue(Copier.matches(b, m, LEVEL));
        Files.writeString(b.resolve("data/raids.dat"), "changed");
        assertFalse(Copier.matches(b, m, LEVEL));
    }

    @Test
    void onlyWhatChangedGoesAgain() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Saved first = scan(a, new Manifest(), "1.pack");
        Manifest sent = first.result.next();
        // Read at least a second later, so nothing counts as "written while we read".
        sent.readAt -= 5;
        Saved same = scan(a, sent, "2.pack");
        assertEquals(0, same.result.changed());
        assertTrue(same.entries.isEmpty());

        // The game moves chunks around in the file as it saves: same bytes, other sectors.
        Map<Integer, Regions.Chunk> moved = new HashMap<>();
        moved.put(1, chunk(2, 101, "chunk 1"));
        moved.put(0, chunk(2, 100, "chunk 0 is longer now ".repeat(300)));
        moved.put(33, chunk(2 | Pack.EXTERNAL, 102, "a large chunk, kept in its own file"));
        region(a.resolve("region"), 0, 0, moved);
        Files.delete(a.resolve("data/raids.dat"));
        region(a.resolve("entities"), 0, 0, Map.of());
        Manifest next = same.result.next();
        next.readAt -= 5;
        Saved changed = scan(a, next, "3.pack");
        List<String> what = new ArrayList<>();
        for (Pack.Entry e : changed.entries) what.add(e.kind() + " " + (e.path() != null ? e.path() : e.key().regionPath() + "#" + e.key().index()));
        what.sort(null);
        assertEquals(List.of("1 region/r.0.0.mca#0", "3 entities/r.0.0.mca#5", "4 data/raids.dat"), what);
    }

    @Test
    void aTornTableIsReadNextTime() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Saved first = scan(a, new Manifest(), "1.pack");
        // The game is writing the file again: shorter than its table.
        try (RandomAccessFile f = new RandomAccessFile(a.resolve("region/r.0.0.mca").toFile(), "rw")) {
            f.setLength(5000);
        }
        Manifest sent = first.result.next();
        sent.readAt -= 5;
        Saved torn = scan(a, sent, "2.pack");
        assertFalse(torn.result.complete());
        assertTrue(torn.entries.isEmpty(), "its chunks are not gone: " + torn.entries);
    }

    @Test
    void largeFilesAndLinksAreLeftOut() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        try (RandomAccessFile f = new RandomAccessFile(a.resolve("data/huge.dat").toFile(), "rw")) {
            f.setLength(Pack.MAX_FILE + 1L);
        }
        boolean links = true;
        try {
            Files.createSymbolicLink(a.resolve("data/elsewhere"), dir);
        } catch (IOException | UnsupportedOperationException e) {
            links = false;
        }
        Saved s = scan(a, new Manifest(), "1.pack");
        assertTrue(s.result.leftOut().stream().anyMatch(l -> l.startsWith("data/huge.dat (over 64 MiB")), s.result.leftOut().toString());
        if (links) assertTrue(s.result.leftOut().stream().anyMatch(l -> l.startsWith("data/elsewhere (a link")));
        assertTrue(s.entries.stream().noneMatch(e -> "data/huge.dat".equals(e.path())));
    }

    @Test
    void aFileThatGrewPastTheLimitStaysStoredAsItWas() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Files.writeString(a.resolve("data/grown.dat"), "small");
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        try (RandomAccessFile f = new RandomAccessFile(a.resolve("data/grown.dat").toFile(), "rw")) {
            f.setLength(Pack.MAX_FILE + 1L);
        }
        Saved s = scan(a, sent, "2.pack");
        assertTrue(s.entries.stream().noneMatch(e -> "data/grown.dat".equals(e.path())), "not gone: " + s.entries);
        assertTrue(s.result.leftOut().stream().anyMatch(l -> l.startsWith("data/grown.dat (over 64 MiB")));
        assertTrue(s.result.next().files.containsKey("data/grown.dat"));
        assertTrue(Copier.matches(a, s.result.next(), LEVEL), "still our copy, or it would be moved aside");
        // Deleted for good it is gone.
        Files.delete(a.resolve("data/grown.dat"));
        assertTrue(scan(a, s.result.next(), "3.pack").entries.stream().anyMatch(e -> e.gone() && "data/grown.dat".equals(e.path())));
    }

    @Test
    void whatBecameALinkStaysStored() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Files.createDirectories(a.resolve("mine"));
        Files.writeString(a.resolve("mine/deep.dat"), "stored");
        Files.writeString(a.resolve("mine.dat"), "deleted");
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        int chunks = sent.chunks.size();
        assertTrue(chunks > 0);
        Files.move(a.resolve("region"), dir.resolve("elsewhere-region"));
        Files.createSymbolicLink(a.resolve("region"), dir.resolve("elsewhere-region"));
        Files.move(a.resolve("mine"), dir.resolve("elsewhere-mine"));
        Files.createSymbolicLink(a.resolve("mine"), dir.resolve("elsewhere-mine"));
        Files.delete(a.resolve("mine.dat"));
        Saved s = scan(a, sent, "2.pack");
        assertEquals(List.of("mine.dat"), s.entries.stream().filter(Pack.Entry::gone).map(Pack.Entry::path).toList());
        assertEquals(chunks, s.result.next().chunks.size());
        assertTrue(s.result.next().files.containsKey("mine/deep.dat"));
    }

    @Test
    void aFolderWithoutLevelDatIsNotRead() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Files.delete(a.resolve("level.dat"));
        assertThrows(IOException.class, () -> scan(a, sent, "2.pack"));
    }

    @Test
    void nothingIsWrittenThroughALink() throws Exception {
        Path b = dir.resolve("b");
        Path outside = dir.resolve("outside");
        Files.createDirectories(b);
        Files.createDirectories(outside);
        try {
            Files.createSymbolicLink(b.resolve("data"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            return;
        }
        assertThrows(IOException.class, () -> Copier.writeFile(b, "data/raids.dat", new byte[1]));
        assertFalse(Files.exists(outside.resolve("raids.dat")));
    }

    @Test
    void aKilledWriteLeavesTheOldFile() throws Exception {
        Path b = dir.resolve("b");
        Files.createDirectories(b);
        Copier.writeFile(b, "level.dat", "old".getBytes(StandardCharsets.UTF_8));
        // What a kill between writing and moving leaves: a temporary file next to the old one.
        Files.writeString(b.resolve(Scanner.TEMP_PREFIX + "x.tmp"), "half");
        assertEquals("old", Files.readString(b.resolve("level.dat")));
        Copier.tidy(b);
        try (var l = Files.list(b)) {
            assertEquals(List.of(b.resolve("level.dat")), l.toList());
        }
    }

    @Test
    void everyDamagedByteIsRefused() throws Exception {
        Path a = dir.resolve("a");
        Files.createDirectories(a);
        Files.writeString(a.resolve("level.dat"), "level");
        region(a.resolve("region"), 0, 0, Map.of(0, chunk(2, 1, "x")));
        Saved s = scan(a, new Manifest(), "1.pack");
        byte[] good = Files.readAllBytes(s.pack);
        Path bad = dir.resolve("bad.pack");
        for (int i = 0; i < good.length; i++) {
            byte[] b = good.clone();
            b[i] ^= 0x41;
            Files.write(bad, b);
            try (FileChannel c = FileChannel.open(bad, StandardOpenOption.READ)) {
                Pack.Read r = Pack.read(c, b.length, WORLD);
                for (Pack.Entry e : r.entries()) Pack.data(c, e);
                // Taken only if its entries are still exactly the same; the header (flags, seq, term,
                // prev) is checked against the pack's index line instead.
                assertEquals(describe(s.entries), describe(r.entries()), "byte " + i);
            } catch (Bytes.Malformed | IOException e) {
                // Refused.
            }
        }
        // Cut short anywhere.
        for (int n = 0; n < good.length; n += 7) {
            Files.write(bad, java.util.Arrays.copyOf(good, n));
            int len = n;
            assertThrows(Exception.class, () -> {
                try (FileChannel c = FileChannel.open(bad, StandardOpenOption.READ)) {
                    Pack.read(c, len, WORLD);
                }
            });
        }
    }

    private static List<String> describe(List<Pack.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (Pack.Entry e : entries) {
            out.add(e.kind() + " " + e.key() + " " + e.path() + " " + e.compression() + " " + e.time() + " " + e.offset() + " " + e.length()
                    + " " + (e.sha() == null ? "" : HexFormat.of().formatHex(e.sha())));
        }
        return out;
    }

    @Test
    void retagGivesANewTerm() throws Exception {
        Path p = dir.resolve("p.pack");
        try (Pack.Writer w = new Pack.Writer(p, WORLD, 5, 2, "0000000000000004-0000000000000002", false)) {
            w.add(Pack.Entry.file("level.dat", 0, 0, null), new byte[] {1, 2, 3});
            w.finish(true);
        }
        Pack.retag(p, 3, "0000000000000004-0000000000000003");
        assertEquals("0000000000000004-0000000000000003", Pack.prev(p));
        try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
            Pack.Read r = Pack.read(c, Files.size(p), WORLD);
            assertEquals(3, r.header().term());
            assertEquals("0000000000000004-0000000000000003", r.header().prev());
            assertTrue(r.header().continues());
            assertFalse(r.header().base());
            assertArrayEquals(new byte[] {1, 2, 3}, Pack.data(c, r.entries().get(0)));
        }
    }

    @Test
    void theManifestSurvivesARestart() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest m = scan(a, new Manifest(), "1.pack").result.next();
        m.head = "0000000000000001-0000000000000001";
        Path f = dir.resolve("sent.manifest");
        m.save(f);
        Manifest back = Manifest.load(f);
        assertEquals(m.head, back.head);
        assertEquals(m.chunks.keySet(), back.chunks.keySet());
        assertEquals(m.files.keySet(), back.files.keySet());
        assertEquals(m.size(), back.size());
        Files.write(f, new byte[] {1, 2, 3});
        assertTrue(Manifest.load(f).files.isEmpty(), "a damaged one counts as none");
        assertNull(Names.leftOut("level.dat"));
    }
    @Test
    void aCopyWhoseLevelDatHoldsTheHostsPlayerStillMatches() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Files.writeString(a.resolve("level.dat"), "level|player");
        Path pack = dir.resolve("1.pack");
        Manifest m;
        try (Pack.Writer w = new Pack.Writer(pack, WORLD, 1, 1, "", true)) {
            m = Scanner.scan(a, new Manifest(), WITHOUT, System.currentTimeMillis() / 1000, 0, (e, d) -> {
                w.add(e, d);
                return 1;
            }).next();
            w.finish(false);
        }
        // The game saved level.dat again, with the same bytes: only its time changed.
        Files.setLastModifiedTime(a.resolve("level.dat"), FileTime.fromMillis(1_000_000));
        assertFalse(Copier.matches(a, m, LEVEL), "level.dat as it is on disk is not what went");
        assertTrue(Copier.matches(a, m, WITHOUT));
    }

    @Test
    void theGamesSpareLevelDatGoesWithoutTheHostsPlayerToo() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Files.writeString(a.resolve("level.dat"), "level|player");
        // The game's previous level.dat, which it opens when level.dat can't be read: an older host player in it.
        Files.writeString(a.resolve("level.dat_old"), "older level|older player");
        Map<String, String> went = new HashMap<>();
        Manifest m = Scanner.scan(a, new Manifest(), WITHOUT, System.currentTimeMillis() / 1000, 0, (e, d) -> {
            if (e.path() != null) went.put(e.path(), new String(d, StandardCharsets.UTF_8));
            return 1;
        }).next();
        assertEquals("level", went.get("level.dat"));
        assertEquals("older level", went.get("level.dat_old"));
        Files.setLastModifiedTime(a.resolve("level.dat_old"), FileTime.fromMillis(1_000_000));
        assertTrue(Copier.matches(a, m, WITHOUT), "compared as it went");
    }

    @Test
    void aFileThatBecameAFolder() throws Exception {
        Path b = dir.resolve("b");
        Files.createDirectories(b.resolve("data"));
        Files.writeString(b.resolve("data/x"), "a file");
        Manifest m = new Manifest();
        byte[] inside = "inside".getBytes(StandardCharsets.UTF_8);
        List<Pack.Entry> entries = List.of(Pack.Entry.file("data/x/y", 0, inside.length, Pack.sha256(inside)), Pack.Entry.fileGone("data/x"));
        Copier.apply(b, m, entries, Map.of(), e -> inside);
        assertEquals("inside", Files.readString(b.resolve("data/x/y")));
        // And back: the folder emptied goes, so the file takes its name.
        byte[] file = "a file again".getBytes(StandardCharsets.UTF_8);
        Copier.apply(b, m, List.of(Pack.Entry.file("data/x", 0, file.length, Pack.sha256(file)), Pack.Entry.fileGone("data/x/y")),
                Map.of(), e -> file);
        assertEquals("a file again", Files.readString(b.resolve("data/x")));
        assertEquals(java.util.Set.of("data/x"), m.files.keySet());
    }

    @Test
    void oneRegionWrittenLeavesTheOthersPlaces() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        region(a.resolve("region"), 1, 0, Map.of(0, chunk(2, 200, "east"), 5, chunk(2, 201, "east 5")));
        Saved s = scan(a, new Manifest(), "1.pack");
        Path b = dir.resolve("b");
        Files.createDirectories(b);
        Manifest m = new Manifest();
        apply(b, m, s);
        byte[] longer = "chunk 0 is longer now ".repeat(300).getBytes(StandardCharsets.UTF_8);
        Pack.ChunkKey k = new Pack.ChunkKey(1, "", 0, 0, 0);
        Copier.apply(b, m, List.of(Pack.Entry.chunk(k, 2, 300, 0, longer.length, Pack.sha256(longer))), Map.of(), e -> longer);
        for (Map.Entry<Pack.ChunkKey, Manifest.ChunkState> c : m.chunks.entrySet()) {
            try (FileChannel f = FileChannel.open(Names.place(b, c.getKey().regionPath()), StandardOpenOption.READ)) {
                assertEquals(Regions.table(f)[c.getKey().index()], c.getValue().slot(), c.getKey().regionPath() + "#" + c.getKey().index());
            }
        }
        assertTrue(Copier.matches(b, m, LEVEL));
    }

    @Test
    void nothingIsDeletedThroughALink() throws Exception {
        Path b = dir.resolve("b");
        Path outside = dir.resolve("outside");
        Files.createDirectories(b);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("raids.dat"), "theirs");
        try {
            Files.createSymbolicLink(b.resolve("data"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            return;
        }
        assertThrows(IOException.class, () -> Copier.delete(b, "data/raids.dat"));
        assertTrue(Files.exists(outside.resolve("raids.dat")));
    }

    @Test
    void nothingIsDeletedOrTidiedThroughALink() throws Exception {
        Path b = dir.resolve("b");
        Path outside = dir.resolve("outside");
        Files.createDirectories(b);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("raids.dat"), "theirs");
        Files.writeString(outside.resolve(Scanner.TEMP_PREFIX + "x.tmp"), "theirs too");
        try {
            Files.createSymbolicLink(b.resolve("DIM1"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            return;
        }
        Copier.tidy(b);
        assertTrue(Files.exists(outside.resolve(Scanner.TEMP_PREFIX + "x.tmp")));
        Copier.deleteAll(b);
        assertFalse(Files.exists(b));
        assertEquals("theirs", Files.readString(outside.resolve("raids.dat")));
    }

    @Test
    void aJunctionIsNoFolderOfTheWorld() {
        // What Windows says of a junction, read without following it.
        BasicFileAttributes junction = new BasicFileAttributes() {
            public FileTime lastModifiedTime() { return FileTime.fromMillis(0); }
            public FileTime lastAccessTime() { return FileTime.fromMillis(0); }
            public FileTime creationTime() { return FileTime.fromMillis(0); }
            public boolean isRegularFile() { return false; }
            public boolean isDirectory() { return true; }
            public boolean isSymbolicLink() { return false; }
            public boolean isOther() { return true; }
            public long size() { return 0; }
            public Object fileKey() { return null; }
        };
        assertFalse(Copier.isRealFolder(junction));
    }

    @Test
    void aRegionWrittenAgainLeavesItsLargeChunksFilesAlone() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Saved s = scan(a, new Manifest(), "1.pack");
        Path b = dir.resolve("b");
        Files.createDirectories(b);
        Manifest m = new Manifest();
        apply(b, m, s);
        Path mcc = b.resolve("region/c.1.1.mcc");
        FileTime written = FileTime.fromMillis(1_000_000);
        Files.setLastModifiedTime(mcc, written);
        byte[] other = "chunk 1, again".getBytes(StandardCharsets.UTF_8);
        Copier.apply(b, m, List.of(Pack.Entry.chunk(new Pack.ChunkKey(1, "", 0, 0, 1), 2, 300, 0, other.length, Pack.sha256(other))),
                Map.of(), e -> other);
        assertEquals(written, Files.getLastModifiedTime(mcc), "not read nor written");
        assertTrue(Copier.matches(b, m, LEVEL));
        // A large chunk that is small now: its file goes.
        byte[] small = "small now".getBytes(StandardCharsets.UTF_8);
        Copier.apply(b, m, List.of(Pack.Entry.chunk(new Pack.ChunkKey(1, "", 0, 0, 33), 2, 301, 0, small.length, Pack.sha256(small))),
                Map.of(), e -> small);
        assertFalse(Files.exists(mcc));
        assertTrue(Copier.matches(b, m, LEVEL));
        // Every chunk gone: so is the file.
        List<Pack.Entry> gone = new ArrayList<>();
        for (int i : new int[] {0, 1, 33}) gone.add(Pack.Entry.chunkGone(new Pack.ChunkKey(1, "", 0, 0, i)));
        Copier.apply(b, m, gone, Map.of(), e -> null);
        assertFalse(Files.exists(b.resolve("region/r.0.0.mca")));
    }

    @Test
    void aRewriteThatStopsLeavesTheLargeChunksFilesAsTheyWere() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Saved s = scan(a, new Manifest(), "1.pack");
        Path b = dir.resolve("b");
        Files.createDirectories(b);
        Manifest m = new Manifest();
        apply(b, m, s);
        Path mcc = b.resolve("region/c.1.1.mcc");
        byte[] before = Files.readAllBytes(mcc);
        byte[] region = Files.readAllBytes(b.resolve("region/r.0.0.mca"));
        byte[] large = "a large chunk, changed".getBytes(StandardCharsets.UTF_8);
        Pack.ChunkKey big = new Pack.ChunkKey(1, "", 0, 0, 33);
        Pack.ChunkKey later = new Pack.ChunkKey(1, "", 0, 0, 40);
        List<Pack.Entry> changes = List.of(Pack.Entry.chunk(big, 2 | Pack.EXTERNAL, 300, 0, large.length, Pack.sha256(large)),
                Pack.Entry.chunk(later, 2, 300, 0, 1, Pack.sha256(new byte[1])));
        assertThrows(IOException.class, () -> Copier.apply(b, m, changes, Map.of(), e -> {
            if (e.key().equals(later)) throw new IOException("storage went away");
            return large;
        }));
        assertArrayEquals(before, Files.readAllBytes(mcc));
        assertArrayEquals(region, Files.readAllBytes(b.resolve("region/r.0.0.mca")));
        try (var left = Files.list(b.resolve("region"))) {
            assertTrue(left.noneMatch(p -> p.getFileName().toString().startsWith(Scanner.TEMP_PREFIX)), "no side files left");
        }
        assertTrue(Copier.matches(b, m, LEVEL));
    }

    @Test
    void foldersInsideChunkFoldersAreCountedToo() throws Exception {
        Path a = dir.resolve("a");
        Files.createDirectories(a);
        Path at = a;
        for (int n = 0; n < 12; n++) {
            region(at.resolve("region"), 0, 0, Map.of(0, chunk(2, 1, "level " + n)));
            at = at.resolve("region/a");
        }
        Saved s = scan(a, new Manifest(), "1.pack");
        assertEquals(List.of(), s.result.leftOut(), "nothing past the depth of 14.2 is even looked at");
        for (Pack.Entry e : s.entries) assertTrue(e.key().regionPath().split("/").length <= Names.MAX_SEGMENTS + 2, e.key().regionPath());
        assertEquals(9, s.entries.size());
    }

    @Test
    void aNameTakenAwayIsFreeAgain() throws Exception {
        Names.Clashes c = new Names.Clashes();
        c.add("data/x/y");
        c.add("data/x/z");
        assertThrows(Bytes.Malformed.class, () -> c.add("data/x"));
        c.remove(List.of("data/x/y"));
        assertThrows(Bytes.Malformed.class, () -> c.add("data/x"), "z is still in it");
        c.remove(List.of("DATA/X/Z"));
        c.add("data/x");
        assertThrows(Bytes.Malformed.class, () -> c.add("Data/X"));
    }

    private Scanner.Result settled(Path world, Manifest from, boolean settled, List<Pack.Entry> put) throws IOException {
        return Scanner.scan(world, from, LEVEL, System.currentTimeMillis() / 1000, 0, settled, (e, d) -> {
            put.add(e);
            return 9;
        });
    }

    /** The place of a chunk says something else than the length it starts with. */
    private static void damage(Path region, int index) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(region.toFile(), "rw")) {
            f.seek(index * 4L);
            int at = f.readInt() >>> 8;
            // Newer than what was read, as after a crash while the game wrote it.
            f.seek(Regions.SECTOR + index * 4L);
            f.writeInt((int) (System.currentTimeMillis() / 1000) - 100);
            f.seek((long) at * Regions.SECTOR);
            f.writeInt(0x7fffffff);
        }
    }

    @Test
    void aDamagedChunkStaysStoredAndTheSaveIsWhole() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Path region = a.resolve("region/r.0.0.mca");
        damage(region, 1);
        Files.writeString(a.resolve("data/raids.dat"), "later");
        List<Pack.Entry> put = new ArrayList<>();
        assertFalse(settled(a, sent, false, put).complete(), "the game may be writing it");
        put.clear();
        Scanner.Result r = settled(a, sent, true, put);
        assertTrue(r.complete());
        assertFalse(r.unread());
        assertEquals(List.of("data/raids.dat"), put.stream().map(Pack.Entry::path).toList(), "nothing gone");
        assertEquals("region/r.0.0.mca (damaged chunks: 1)", r.leftOut().get(0));
        Pack.ChunkKey key = new Pack.ChunkKey(1, "", 0, 0, 1);
        assertTrue(java.util.Arrays.equals(sent.chunks.get(key).sha(), r.next().chunks.get(key).sha()));
        put.clear();
        r.next().readAt -= 5;
        assertTrue(settled(a, r.next(), false, put).complete(), "not met again until the game writes it");
        assertTrue(Copier.matches(a, r.next(), LEVEL));

        // Cut short inside a chunk, and never stored: left out.
        try (RandomAccessFile f = new RandomAccessFile(region.toFile(), "rw")) {
            f.setLength(Regions.TABLE + 2);
        }
        put.clear();
        r = settled(a, new Manifest(), true, put);
        assertTrue(r.complete());
        assertTrue(put.stream().noneMatch(e -> e.key() != null && e.key().regionPath().equals("region/r.0.0.mca")));
    }

    @Test
    void anEmptiedRegionFileDeletesNothing() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Files.write(a.resolve("region/r.0.0.mca"), new byte[0]);
        for (boolean settled : new boolean[] {false, true}) {
            List<Pack.Entry> put = new ArrayList<>();
            Scanner.Result r = settled(a, sent, settled, put);
            assertTrue(put.isEmpty(), put.toString());
            assertEquals(settled, r.complete());
            assertEquals(sent.chunks.size(), r.next().chunks.size());
        }
        // One the game is making holds nothing yet.
        assertTrue(settled(a, new Manifest(), false, new ArrayList<>()).complete());
    }

    /** False where the system reads everything (root, Windows): nothing to test. */
    private static boolean lock(Path p) throws IOException {
        try {
            Files.setPosixFilePermissions(p, Set.of());
        } catch (UnsupportedOperationException e) {
            return false;
        }
        return !Files.isReadable(p);
    }

    private static void unlock(Path p) throws IOException {
        Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void whatTheSystemWontReadStaysStored() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Files.createDirectories(a.resolve("config/mod"));
        Files.writeString(a.resolve("config/x.toml"), "stored");
        Files.writeString(a.resolve("config/mod/y.toml"), "stored");
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Files.writeString(a.resolve("config/x.toml"), "changed here");
        Files.writeString(a.resolve("config/new.toml"), "new");
        List<Path> locked = List.of(a.resolve("config/x.toml"), a.resolve("config/new.toml"), a.resolve("config/mod"));
        for (Path p : locked) if (!lock(p)) return;
        try {
            List<Pack.Entry> put = new ArrayList<>();
            Scanner.Result r = settled(a, sent, false, put);
            assertTrue(put.isEmpty(), put.toString());
            assertTrue(r.complete(), "the world is whole without them");
            assertTrue(r.unread());
            assertEquals(List.of("config/mod (can't be read)", "config/new.toml (can't be read)", "config/x.toml (can't be read)"), r.leftOut().subList(0, 3));
            assertEquals(sent.files.keySet(), r.next().files.keySet());
            assertTrue(Copier.matches(a, r.next(), LEVEL), "still our copy, or it would be moved aside");
            // Built anew, the file that could not go up is not lost with the old folder.
            Path built = dir.resolve("built");
            Files.createDirectories(built.resolve("config"));
            Files.writeString(built.resolve("config/x.toml"), "stored");
            unlock(locked.get(2));
            Copier.carry(a, built, p -> true);
            unlock(built.resolve("config/x.toml"));
            assertEquals("changed here", Files.readString(built.resolve("config/x.toml")));
        } finally {
            for (Path p : locked) if (Files.exists(p)) unlock(p);
        }
    }

    @Test
    void whatTheWorldNeedsAndTheSystemWontReadIsNoWholeSave() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Files.writeString(a.resolve("data/raids.dat"), "later");
        for (String needed : List.of("region/r.0.0.mca", "data", "DIM-1")) {
            Path p = a.resolve(needed);
            if (!lock(p)) return;
            try {
                List<Pack.Entry> put = new ArrayList<>();
                Scanner.Result r = settled(a, sent, true, put);
                assertFalse(r.complete(), needed);
                assertTrue(r.unread());
                assertTrue(put.stream().noneMatch(Pack.Entry::gone), put.toString());
                assertEquals(sent.chunks.keySet(), r.next().chunks.keySet());
                assertEquals(sent.files.keySet(), r.next().files.keySet());
                assertThrows(Scanner.Unreadable.class, () -> settled(a, new Manifest(), false, new ArrayList<>()), "no world without it");
            } finally {
                unlock(p);
            }
        }
        Path level = a.resolve("level.dat");
        Files.writeString(level, "played");
        lock(level);
        try {
            assertEquals("level.dat", assertThrows(Scanner.Unreadable.class, () -> settled(a, sent, false, new ArrayList<>())).getMessage());
        } finally {
            unlock(level);
        }
        // What goes wrong with the pack is no file left out.
        assertFalse(assertThrows(IOException.class, () -> Scanner.scan(a, sent, LEVEL, System.currentTimeMillis() / 1000, 0, (e, d) -> {
            throw new IOException("disk full");
        })) instanceof Scanner.Unreadable);
    }

    /** A disk pulled out while it is read: what it no longer has is not deleted. */
    @Test
    void aWorldThatVanishesWhileItIsReadDeletesNothing() throws Exception {
        Path a = dir.resolve("a");
        world(a);
        Manifest sent = scan(a, new Manifest(), "1.pack").result.next();
        Files.writeString(a.resolve("level.dat"), "played");
        List<Pack.Entry> put = new ArrayList<>();
        assertThrows(Scanner.Unreadable.class, () -> Scanner.scan(a, sent, LEVEL, System.currentTimeMillis() / 1000, 0, (e, d) -> {
            put.add(e);
            Files.move(a, dir.resolve("gone"));
            return 9;
        }));
        assertTrue(put.stream().noneMatch(Pack.Entry::gone), put.toString());
    }
}
