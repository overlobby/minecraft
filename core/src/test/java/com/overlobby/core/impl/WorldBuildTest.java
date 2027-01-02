package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.fake.Certs;
import com.overlobby.core.fake.FakeGate;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Bringing a copy to a pack: built from a summary, patched pack by pack, and swapped in (PROTOCOL 13.4, 14.2). */
class WorldBuildTest {
    static final String ID = WorldGateTest.ID;

    @TempDir
    Path dir;

    FakeGate fake;
    FakeGate.World w;
    Http http;
    PopList.WorldHosts hosts;
    /** Saves the world to the gate. */
    Gate anna;
    Saver saver;
    long term;
    WorldState.Lock lock;
    Path annaWorld;
    /** Builds and patches a copy of it. */
    Fetch fetch;
    Path benWorld;

    @BeforeEach
    void start() throws Exception {
        fake = new FakeGate(Certs.localhost());
        System.setProperty("overlobby.test.trust", Certs.root().toString());
        Settings s = Settings.load(new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {}
        });
        http = new Http(s.tls());
        hosts = new PopList.WorldHosts("localhost", fake.port(), "localhost", fake.port(),
                List.of(FakeGate.raw(fake.keys.get(0).getPublic()), FakeGate.raw(fake.keys.get(1).getPublic())));
        w = fake.world(ID, 42);
        Keys.Pair a = Keys.Pair.random();
        Keys.Pair b = Keys.Pair.random();
        w.add("m1", a.publicKey(), "anna", "owner", 0);
        w.add("m2", b.publicKey(), "ben", "trusted", 1);
        anna = new Gate(http, hosts, a);
        saver = new Saver(anna, ID, dir.resolve("anna-save"));
        annaWorld = dir.resolve("anna-world");
        fetch = new Fetch(new Gate(http, hosts, b), ID, dir.resolve("ben-work"));
        benWorld = dir.resolve("ben-world");
        WorldFilesTest.world(annaWorld);
        WorldState.State st = state();
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("rev", st.lock().rev());
        claim.put("have", null);
        claim.put("mods_hash", "");
        claim.put("game_version", "26.4");
        lock = WorldState.Lock.read(Fields.map(anna.post(ID, "/claim", claim), "lock"));
        term = lock.term();
    }

    @AfterEach
    void stop() {
        http.close();
        fake.close();
    }

    WorldState.State state() throws IOException {
        return WorldState.State.read(anna.get(ID, ""));
    }

    void save() throws IOException {
        Saver.Result r = saver.save(lock, term, (from, repack, sink) -> Scanner.scan(annaWorld, from, WorldFilesTest.LEVEL,
                System.currentTimeMillis() / 1000, repack, sink), 0);
        assertEquals("", r.code());
        lock = r.lock();
    }

    void change(String what) throws IOException {
        Files.writeString(annaWorld.resolve("data/raids.dat"), what);
    }

    /** Pack {@code seq} of term 1, and a summary at it, as the API writes one, named by the state. */
    private long summarize(long seq) throws Exception {
        List<String> packs = new ArrayList<>();
        for (long s = 1; s <= seq; s++) packs.add(FakeGate.seq16(s) + "-0000000000000001");
        Map<Object, Pack.Entry> won = new LinkedHashMap<>();
        for (int i = packs.size() - 1; i >= 0; i--) {
            byte[] b = w.objects.get("pack:" + packs.get(i));
            Path f = dir.resolve("p" + i);
            Files.write(f, b);
            try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ)) {
                for (Pack.Entry e : Pack.read(c, b.length, WorldFilesTest.WORLD).entries()) {
                    if (!won.containsKey(e.id())) won.put(e.id(), WorldGateTest.inPack(e, i));
                }
            }
        }
        List<Pack.Entry> entries = new ArrayList<>();
        for (Pack.Entry e : won.values()) if (!e.gone()) entries.add(e);
        String target = packs.get(packs.size() - 1);
        byte[] summary = Summary.write(WorldFilesTest.WORLD, seq, target, packs, entries);
        w.objects.put("summary:" + FakeGate.seq16(seq), summary);
        w.summary = Map.of("seq", seq, "pack", target, "length", (long) summary.length, "sha256",
                HexFormat.of().formatHex(FakeGate.sha256(summary)));
        return summary.length;
    }

    private long ranges() {
        return fake.downloads.stream().filter(d -> d.startsWith("range ")).count();
    }

    @Test
    void aBuildFromASummaryCountsItsEntries() throws Exception {
        save();
        change("two");
        save();
        long summaryLength = summarize(2);
        List<long[]> told = new ArrayList<>();
        WorldState.State s = state();
        Manifest m = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (done, total) -> told.add(new long[] {done, total}), x -> {});
        assertEquals(WorldFilesTest.contents(annaWorld), WorldFilesTest.contents(benWorld));
        long[] last = told.get(told.size() - 1);
        assertEquals(summaryLength + m.size(), last[1], "the entries count, not only the summary");
        assertEquals(last[1], last[0]);
        assertTrue(told.size() > 2, "it moves on as ranges come");
        for (int i = 1; i < told.size(); i++) assertTrue(told.get(i)[0] >= told.get(i - 1)[0]);
    }

    @Test
    void aBuildFromASummaryIsCheckedBeforeItsFirstRange() throws Exception {
        Files.write(annaWorld.resolve("data/big.dat"), new byte[200_000]);
        save();
        long summaryLength = summarize(1);
        // Its holder said it is smaller than it is.
        w.lines.get(0).put("size", 1L);
        WorldState.State s = state();
        long size = saver.sent().size();
        IOException e = assertThrows(IOException.class, () -> fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, size - 1, (d, t) -> {}, x -> {}));
        assertEquals("the world is larger than its limit", e.getMessage());
        assertEquals(0, ranges());
        // Room for the summary, not for what it names.
        fetch.room = at -> Fetch.SPARE + summaryLength + 100_000;
        e = assertThrows(IOException.class, () -> fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {}));
        assertEquals("not enough free disk", e.getMessage());
        assertEquals(0, ranges());
        assertFalse(Files.exists(benWorld));
    }

    @Test
    void aWorldLeftAsideByAFailedSwapGoesBackBeforeTheNextBuild() throws Exception {
        save();
        WorldState.State s = state();
        Path old = dir.resolve("ben-work/old");
        Files.createDirectories(old);
        Files.writeString(old.resolve("level.dat"), "mine");
        fetch.room = at -> 0;
        assertThrows(IOException.class, () -> fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {}));
        assertEquals("mine", Files.readString(benWorld.resolve("level.dat")));
        assertFalse(Files.exists(old));
    }

    @Test
    void aLinkIsAskedForAgainOnceItIsOld() throws Exception {
        save();
        summarize(1);
        WorldState.State s = state();
        long before = fake.calls.stream().filter(c -> c.endsWith("/links")).count();
        fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        long fresh = fake.calls.stream().filter(c -> c.endsWith("/links")).count() - before;

        // Each look at the clock is 400 s later: every range asks for its link again.
        AtomicLong now = new AtomicLong();
        fetch.nanos = () -> now.addAndGet(400_000_000_000L);
        before = fake.calls.stream().filter(c -> c.endsWith("/links")).count();
        fetch.bringTo(dir.resolve("again"), new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        long slow = fake.calls.stream().filter(c -> c.endsWith("/links")).count() - before;
        assertEquals(fresh + ranges() / 2, slow);
        assertEquals(WorldFilesTest.contents(annaWorld), WorldFilesTest.contents(dir.resolve("again")));
    }

    @Test
    void theNextSaveAfterABuildSkipsWhatKeptItsTime() throws Exception {
        save();
        summarize(1);
        WorldState.State s = state();
        Manifest m = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        assertTrue(m.readAt > System.currentTimeMillis() / 1000 - 60, "read as it was written");
        // Chunk 1 (time 101) takes other bytes behind its place's back: a save that reads it would send it.
        Path region = benWorld.resolve("region/r.0.0.mca");
        try (FileChannel c = FileChannel.open(region, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            Regions.Slot slot = Regions.table(c)[1];
            c.write(ByteBuffer.wrap(new byte[] {'X'}), (long) slot.offset() * Regions.SECTOR + 5);
        }
        Scanner.Result r = Scanner.scan(benWorld, m, WorldFilesTest.LEVEL, System.currentTimeMillis() / 1000, 0, (e, d) -> 1);
        assertEquals(0, r.changed(), "unchanged places are not read");
    }

    @Test
    void aPatchCutOffInsideAPackIsBuiltAgain() throws Exception {
        save();
        WorldState.State one = state();
        Manifest first = fetch.bringTo(benWorld, new Manifest(), one.lock().whole(), one, 0, (d, t) -> {}, x -> {});
        var atOne = WorldFilesTest.contents(benWorld);
        change("two");
        save();
        WorldState.State two = state();
        assertFalse(fetch.cutOff());
        // Killed with the pack's files in, before its manifest is kept.
        assertThrows(IOException.class, () -> fetch.bringTo(benWorld, first, two.lock().whole(), two, 0, (d, t) -> {}, m -> {
            throw new IOException("killed");
        }));
        assertTrue(fetch.cutOff());
        // Even at the pack its manifest names (rolled back to it, say), the folder is built again.
        Manifest m = fetch.bringTo(benWorld, first, one.lock().whole(), two, 0, (d, t) -> {}, x -> {});
        assertEquals(one.lock().whole(), m.head);
        assertEquals(atOne, WorldFilesTest.contents(benWorld));
        assertFalse(fetch.cutOff());
        m = fetch.bringTo(benWorld, m, two.lock().whole(), two, 0, (d, t) -> {}, x -> assertTrue(fetch.cutOff(), "while the pack goes in"));
        assertEquals(WorldFilesTest.contents(annaWorld), WorldFilesTest.contents(benWorld));
        assertFalse(fetch.cutOff());
    }

    @Test
    void aPatchKeepsItsManifestAfterEachPack() throws Exception {
        save();
        WorldState.State s = state();
        Manifest first = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        change("two");
        save();
        change("three");
        save();
        s = state();
        List<String> kept = new ArrayList<>();
        List<Manifest> last = new ArrayList<>();
        WorldState.State at = s;
        // Killed once the first pack is in.
        assertThrows(IOException.class, () -> fetch.bringTo(benWorld, first, at.lock().whole(), at, 0, (d, t) -> {}, m -> {
            kept.add(m.head);
            last.add(m);
            throw new IOException("killed");
        }));
        assertEquals(List.of("0000000000000002-0000000000000001"), kept);
        assertEquals("0000000000000001-0000000000000001", first.head, "the caller's manifest is not changed");
        assertTrue(Copier.matches(benWorld, last.get(0), WorldFilesTest.LEVEL), "the folder is the copy the kept manifest says");
        Manifest m = fetch.bringTo(benWorld, last.get(0), s.lock().whole(), s, 0, (d, t) -> {}, x -> kept.add(x.head));
        assertEquals(s.lock().whole(), m.head);
        assertEquals(WorldFilesTest.contents(annaWorld), WorldFilesTest.contents(benWorld));
    }

    private static void huge(Path file, int first) throws IOException {
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            c.write(ByteBuffer.wrap(new byte[] {(byte) first}), 0);
            c.write(ByteBuffer.wrap(new byte[1]), Pack.MAX_FILE);
        }
    }

    @Test
    void aRewindKeepsTheFilesThatNeverGoUp() throws Exception {
        Files.writeString(annaWorld.resolve("data/grown.dat"), "small");
        save();
        change("two");
        Files.writeString(annaWorld.resolve("data/late.txt"), "after the mark");
        save();
        WorldState.State s = state();
        Manifest two = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        Files.writeString(benWorld.resolve("data/mod.sqlite"), "the only one");
        Files.createDirectories(benWorld.resolve("somemod/deep"));
        Files.writeString(benWorld.resolve("somemod/deep/store.db"), "the only one");
        Files.createDirectories(benWorld.resolve("DistantHorizons"));
        Files.writeString(benWorld.resolve("DistantHorizons/data.bin"), "cache");
        Files.writeString(benWorld.resolve("session.lock"), "lock");
        huge(benWorld.resolve("data/huge.dat"), 7);
        huge(benWorld.resolve("data/grown.dat"), 8);

        Manifest one = fetch.bringTo(benWorld, two, "0000000000000001-0000000000000001", s, 0, (d, t) -> {}, x -> {});
        assertEquals("raids", Files.readString(benWorld.resolve("data/raids.dat")), "rewound");
        assertFalse(Files.exists(benWorld.resolve("data/late.txt")), "what goes up is as at the mark");
        assertFalse(Files.exists(benWorld.resolve("session.lock")));
        assertEquals("the only one", Files.readString(benWorld.resolve("data/mod.sqlite")));
        assertEquals("the only one", Files.readString(benWorld.resolve("somemod/deep/store.db")));
        assertEquals("cache", Files.readString(benWorld.resolve("DistantHorizons/data.bin")));
        for (String f : List.of("data/huge.dat", "data/grown.dat")) assertEquals(Pack.MAX_FILE + 1L, Files.size(benWorld.resolve(f)), f);
        assertTrue(Copier.matches(benWorld, one, WorldFilesTest.LEVEL), "still our copy");
        assertFalse(Files.exists(dir.resolve("ben-work/old")));
    }

    @Test
    void whatFoundNoPlaceInTheLastBuildIsKeptAsAWorldOfItsOwn() throws Exception {
        save();
        WorldState.State s = state();
        fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        // A build that could not move a database along; the mod made a new one since.
        Files.writeString(benWorld.resolve("data/mod.sqlite"), "new");
        Files.createDirectories(dir.resolve("ben-work/old/data"));
        Files.writeString(dir.resolve("ben-work/old/data/mod.sqlite"), "the old one");
        Files.writeString(dir.resolve("ben-work/old/data/other.sqlite"), "free");
        fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        assertEquals("new", Files.readString(benWorld.resolve("data/mod.sqlite")));
        assertEquals("free", Files.readString(benWorld.resolve("data/other.sqlite")));
        assertFalse(Files.exists(dir.resolve("ben-work/old")));
        try (var d = Files.newDirectoryStream(benWorld.getParent(), benWorld.getFileName() + " - copy *")) {
            assertEquals("the old one", Files.readString(d.iterator().next().resolve("data/mod.sqlite")));
        }
    }

    @Test
    void aFileOnlyPackedAgainIsNotWrittenOverTheOneThatGrew() throws Exception {
        Files.writeString(annaWorld.resolve("data/grown.dat"), "small");
        save();
        WorldState.State s = state();
        Manifest m = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        huge(benWorld.resolve("data/grown.dat"), 8);
        List<Pack.Entry> again = List.of(Pack.Entry.file("data/grown.dat", 0, 5, m.files.get("data/grown.dat").sha()));
        Copier.apply(benWorld, m, again, java.util.Map.of("data/grown.dat", 9L), e -> "small".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(Pack.MAX_FILE + 1L, Files.size(benWorld.resolve("data/grown.dat")));
        assertEquals(9, m.files.get("data/grown.dat").seq());
    }

    @Test
    void anotherHostsLaterFileIsNotReplacedByAnOldLargeOne() throws Exception {
        Files.writeString(annaWorld.resolve("data/grown.dat"), "small");
        save();
        WorldState.State s = state();
        Manifest m = fetch.bringTo(benWorld, new Manifest(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        huge(benWorld.resolve("data/grown.dat"), 8);
        Files.writeString(annaWorld.resolve("data/grown.dat"), "later");
        save();
        s = state();
        // As after a patch that failed: built anew, though which files the copy had is known.
        m.head = "";
        fetch.bringTo(benWorld, m, s.lock().whole(), s, 0, (d, t) -> {}, x -> {});
        assertEquals("later", Files.readString(benWorld.resolve("data/grown.dat")));
    }

    @Test
    void aFailedSwapLeavesTheWorldWhereItWas() throws Exception {
        Path world = dir.resolve("world");
        Files.createDirectories(world);
        Files.writeString(world.resolve("level.dat"), "mine");
        Path old = dir.resolve("old");
        assertThrows(IOException.class, () -> Fetch.swapIn(dir.resolve("not built"), world, old));
        assertEquals("mine", Files.readString(world.resolve("level.dat")));
        assertFalse(Files.exists(old));
    }
}
