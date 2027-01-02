package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.fake.Certs;
import com.overlobby.core.fake.FakeGate;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Two computers, a gate and storage: saving, copies, the lock (PROTOCOL 9, 10, 13). */
class WorldGateTest {
    static final String ID = "0123456789abcdef0123456789abcdef";
    static final String P1 = "0000000000000001-0000000000000001";

    @TempDir
    Path dir;

    FakeGate fake;
    FakeGate.World w;
    Http http;
    PopList.WorldHosts hosts;
    Computer anna;
    Computer ben;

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
        anna = new Computer("anna", "m1", "owner");
        ben = new Computer("ben", "m2", "trusted");
    }

    @AfterEach
    void stop() {
        http.close();
        fake.close();
    }

    final class Computer {
        final Keys.Pair key;
        final Gate gate;
        Saver saver;
        final Fetch fetch;
        final Path world;
        final Path home;
        long term;
        WorldState.Lock lock;

        Computer(String name, String member, String role) throws Exception {
            key = Keys.Pair.random();
            w.add(member, key.publicKey(), name, role, w.members.size());
            gate = new Gate(http, hosts, key);
            home = dir.resolve(name + "-home");
            world = dir.resolve(name + "-world");
            saver = new Saver(gate, ID, home.resolve("save"));
            fetch = new Fetch(gate, ID, home.resolve("work"));
        }

        WorldState.State state() throws IOException {
            return WorldState.State.read(gate.get(ID, ""));
        }

        /** Claims at the lock as it is now; the answer's lock is kept. */
        Map<?, ?> claim(Map<String, Object> extra) throws IOException {
            WorldState.State s = state();
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("rev", s.lock().rev());
            b.put("have", saver.newest().isEmpty() ? null : saver.newest());
            b.put("mods_hash", "");
            b.put("game_version", "26.4");
            b.putAll(extra);
            Map<?, ?> a = gate.post(ID, "/claim", b);
            lock = WorldState.Lock.read(Fields.map(a, "lock"));
            term = lock.term();
            return a;
        }

        Saver.Result save() throws IOException {
            Saver.Result r = saver.save(lock, term, (from, repack, sink) -> Scanner.scan(world, from, WorldFilesTest.LEVEL,
                    System.currentTimeMillis() / 1000, repack, sink), 0);
            if (r.lock() != null) lock = r.lock();
            return r;
        }

        /** The save of a world that stands still, as at "Save and quit". */
        Saver.Result saveStill(Saver.Sent told) throws IOException {
            Saver.Result r = SharedWorlds.saveStill(saver, lock, term, settled -> (from, repack, sink) -> Scanner.scan(world, from, WorldFilesTest.LEVEL,
                    System.currentTimeMillis() / 1000, repack, settled, sink), 0, told);
            if (r.lock() != null) lock = r.lock();
            return r;
        }

        /** Brings this computer's world to the gate's {@code whole}. */
        void copy() throws Exception {
            WorldState.State s = state();
            Manifest m = fetch.bringTo(world, saver.sent(), s.lock().whole(), s, 0, (done, total) -> {}, x -> {});
            saver.downloaded(m);
        }

        String code(Throwing t) throws Exception {
            try {
                t.run();
                return "";
            } catch (Gate.Refused r) {
                return r.code;
            }
        }
    }

    interface Throwing {
        void run() throws Exception;
    }

    private void change(Path world, String what) throws IOException {
        Files.writeString(world.resolve("data/raids.dat"), what);
        // As the game does it: a chunk it writes gets the time in the region's table.
        long now = System.currentTimeMillis() / 1000;
        WorldFilesTest.region(world.resolve("region"), 0, 0, Map.of(0, WorldFilesTest.chunk(2, now, "chunk 0 " + what),
                33, WorldFilesTest.chunk(2 | Pack.EXTERNAL, now, "a large chunk " + what)));
    }

    @Test
    void savesAndCopies() throws Exception {
        WorldFilesTest.world(anna.world);
        Map<?, ?> claimed = anna.claim(Map.of());
        assertEquals(1, anna.term);
        Statements.Permission p = Statements.permission(Base64.getDecoder().decode((String) claimed.get("permission")));
        Statements.check(p, ID, 1, anna.key.publicKey(), 42);

        Saver.Result r = anna.save();
        assertEquals("", r.code());
        assertEquals(P1, r.lock().head());
        assertEquals(P1, r.lock().whole());
        assertTrue(Boolean.TRUE.equals(((Map<?, ?>) w.lines.get(0).get("flags")).get("base")), "a first upload is a base");
        assertEquals(3, r.leftOut().size());

        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));

        change(anna.world, "two");
        r = anna.save();
        assertEquals("", r.code());
        assertEquals("0000000000000002-0000000000000001", r.lock().whole());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
        assertTrue(Copier.matches(ben.world, ben.saver.sent(), WorldFilesTest.LEVEL));

        // Nothing changed: no pack.
        r = anna.save();
        assertEquals(0, r.changed());
        assertEquals(2, w.lines.size());
    }

    @Test
    void twoHostsAtOnce() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<String> a = new AtomicReference<>();
        AtomicReference<String> b = new AtomicReference<>();
        Thread t1 = new Thread(() -> a.set(attempt(anna, go)));
        Thread t2 = new Thread(() -> b.set(attempt(ben, go)));
        t1.start();
        t2.start();
        go.countDown();
        t1.join();
        t2.join();
        List<String> both = new ArrayList<>(List.of(a.get(), b.get()));
        both.sort(null);
        assertTrue(both.get(0).isEmpty(), both.toString());
        assertTrue(List.of("conflict", "held").contains(both.get(1)), both.toString());
        assertEquals(1, w.num("term"));
    }

    private static String attempt(Computer c, CountDownLatch go) {
        try {
            WorldState.State s = c.state();
            go.await();
            return c.code(() -> c.gate.post(ID, "/claim", Map.of("rev", s.lock().rev(), "mods_hash", "", "game_version", "26.4")));
        } catch (Exception e) {
            return e.toString();
        }
    }

    @Test
    void aCutOffUploadGoesOnAfterARestart() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        assertTrue(anna.saver.hasPending());
        assertTrue(w.objects.isEmpty());
        // The game and the computer restarted: the same pack goes up, not a new one.
        anna.saver = new Saver(anna.gate, ID, anna.home.resolve("save"));
        assertTrue(anna.saver.hasPending());
        anna.claim(Map.of());
        assertEquals(1, anna.term, "a claim of one's own");
        Saver.Result r = anna.save();
        assertEquals("", r.code());
        assertEquals(P1, r.lock().whole());
        assertFalse(anna.saver.hasPending());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aHostThatReturnsLateKeepsItsPartAsACopy() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        // Anna plays on, her save is cut off, and her game is gone.
        change(anna.world, "anna's");
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);

        // Ben's game asks a location for a statement, and takes over.
        KeyPair pop = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        fake.popKeys.put(7, pop.getPublic());
        ben.copy();
        assertEquals("held", ben.code(() -> ben.claim(Map.of())));
        w.set("since", fake.now() - 100);
        byte[] gone = FakeGate.gone(pop, 7, ID, 1, fake.now(), fake.now() - 10);
        assertEquals("", ben.code(() -> ben.claim(Map.of("gone", Base64.getEncoder().encodeToString(gone)))));
        assertEquals(2, ben.term);
        change(ben.world, "ben's");
        assertEquals("", ben.save().code());

        // Anna is back: her copy is not the gate's (checked before the holder), and the lock is not hers.
        Computer late = anna;
        assertEquals("stale_copy", late.code(() -> late.claim(Map.of())));
        assertEquals("not_holder", late.code(() -> late.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", false))));
        ben.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 2L, "finished", true));
        assertEquals("stale_copy", late.code(() -> late.claim(Map.of())));
        // So what she did is kept as a world of its own, and her world is the gate's again.
        Path kept = dir.resolve("anna's copy");
        Files.move(anna.world, kept);
        anna.copy();
        assertFalse(anna.saver.hasPending());
        assertEquals("anna's", Files.readString(kept.resolve("data/raids.dat")));
        assertEquals(WorldFilesTest.contents(ben.world), WorldFilesTest.contents(anna.world));
        assertEquals("", anna.code(() -> anna.claim(Map.of())));
    }

    @Test
    void aFullWorldIsRefused() throws Exception {
        WorldFilesTest.world(anna.world);
        w.sizeLimit = 10;
        anna.claim(Map.of());
        Saver.Result r = anna.save();
        assertEquals("too_large", r.code());
        assertEquals(10, Fields.number(r.body(), "limit"));
        assertTrue(w.lines.isEmpty());
    }

    @Test
    void hoursBehindNeedsTheMembersWord() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        // Anna's game ended without a save three hours long.
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", false));
        w.set("lost_s", 10_800L);
        ben.copy();
        Gate.Refused r = assertThrows(Gate.Refused.class, () -> ben.claim(Map.of()));
        assertEquals("behind", r.code);
        assertEquals(10_800, Fields.number(r.body, "lost_s"));
        assertEquals("", ben.code(() -> ben.claim(Map.of("accept_loss", true))));
    }

    @Test
    void handOverIsReserved() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", true, "to", "m2"));
        assertEquals("reserved", anna.code(() -> anna.claim(Map.of())));
        ben.copy();
        assertEquals("", ben.code(() -> ben.claim(Map.of())));
    }

    @Test
    void aRollbackUnderAWarmCopyBuildsItAgain() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        Map<String, String> before = WorldFilesTest.contents(anna.world);
        long mark = w.mark("hour");
        change(anna.world, "later");
        anna.save();
        ben.copy();
        assertEquals("later", Files.readString(ben.world.resolve("data/raids.dat")));

        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", mark));
        assertEquals(P1, w.text("whole"));
        // Ben's copy is past the mark: never patched back, built again.
        ben.copy();
        assertEquals(before, WorldFilesTest.contents(ben.world));
        assertEquals(P1, ben.saver.sent().head);
    }

    @Test
    void aCopyFromASummary() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "two");
        anna.save();
        // The API wrote a summary at pack 2.
        String p2 = "0000000000000002-0000000000000001";
        List<String> packs = List.of(P1, p2);
        Map<Object, Pack.Entry> won = new LinkedHashMap<>();
        for (int i = packs.size() - 1; i >= 0; i--) {
            byte[] b = w.objects.get("pack:" + packs.get(i));
            Path f = dir.resolve("p" + i);
            Files.write(f, b);
            try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ)) {
                for (Pack.Entry e : Pack.read(c, b.length, WorldFilesTest.WORLD).entries()) {
                    if (!won.containsKey(e.id())) won.put(e.id(), inPack(e, i));
                }
            }
        }
        List<Pack.Entry> entries = new ArrayList<>();
        for (Pack.Entry e : won.values()) if (!e.gone()) entries.add(e);
        byte[] summary = Summary.write(WorldFilesTest.WORLD, 2, p2, packs, entries);
        w.objects.put("summary:" + FakeGate.seq16(2), summary);
        w.summary = Map.of("seq", 2L, "pack", p2, "length", (long) summary.length, "sha256", HexFormat.of().formatHex(FakeGate.sha256(summary)));
        change(anna.world, "three");
        anna.save();
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
        // The chain stopped at the summary: packs 1 and 2 only by ranges, pack 3 whole.
        assertTrue(fake.downloads.contains("whole pack:0000000000000003-0000000000000001"), fake.downloads.toString());
        assertTrue(fake.downloads.contains("range pack:" + P1), fake.downloads.toString());
        assertFalse(fake.downloads.contains("whole pack:" + P1), fake.downloads.toString());
    }

    /** The entry as a summary names it: in the pack at this index of its list. */
    static Pack.Entry inPack(Pack.Entry e, int pack) {
        return new Pack.Entry(e.kind(), e.key(), e.path(), e.compression(), e.time(), e.offset(), e.length(), e.sha(), pack);
    }

    /** A summary at this pack, as the API writes one (13.4): the newest entry of each place along the chain. */
    private byte[] summarize(String target) throws Exception {
        Map<String, Map<String, Object>> byPack = new HashMap<>();
        for (Map<String, Object> l : w.lines) byPack.put((String) l.get("pack"), l);
        List<String> chain = new ArrayList<>();
        for (String at = target; at != null; ) {
            Map<String, Object> l = byPack.get(at);
            chain.add(at);
            if (Boolean.TRUE.equals(((Map<?, ?>) l.get("flags")).get("base"))) break;
            at = (String) l.get("prev");
        }
        List<String> packs = new ArrayList<>(chain);
        java.util.Collections.reverse(packs);
        Map<Object, Pack.Entry> won = new LinkedHashMap<>();
        for (int i = packs.size() - 1; i >= 0; i--) {
            byte[] b = w.objects.get("pack:" + packs.get(i));
            Path f = dir.resolve("p" + i);
            Files.write(f, b);
            try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ)) {
                for (Pack.Entry e : Pack.read(c, b.length, WorldFilesTest.WORLD).entries()) {
                    if (!won.containsKey(e.id())) won.put(e.id(), inPack(e, i));
                }
            }
        }
        // Only the packs that hold a newest entry are named.
        List<String> named = new ArrayList<>();
        Map<Integer, Integer> index = new HashMap<>();
        List<Pack.Entry> entries = new ArrayList<>();
        for (Pack.Entry e : won.values()) {
            if (e.gone()) continue;
            int i = index.computeIfAbsent(e.pack(), k -> {
                named.add(packs.get(k));
                return named.size() - 1;
            });
            entries.add(inPack(e, i));
        }
        long seq = Fields.seqOf(target);
        byte[] summary = Summary.write(WorldFilesTest.WORLD, seq, target, named, entries);
        w.objects.put("summary:" + FakeGate.seq16(seq), summary);
        return summary;
    }

    private static String pack(long seq) {
        return FakeGate.seq16(seq) + "-0000000000000001";
    }

    @Test
    void aRollbackToAnOldMarkAndAColdBuildAfterTidying() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "two");
        anna.save();
        change(anna.world, "three");
        anna.save();
        Map<String, String> atMark = WorldFilesTest.contents(anna.world);
        long mark = w.mark("hour");
        summarize(pack(3));
        change(anna.world, "four");
        anna.save();
        byte[] newest = summarize(pack(4));
        w.summary = Map.of("seq", 4L, "pack", pack(4), "length", (long) newest.length, "sha256", HexFormat.of().formatHex(FakeGate.sha256(newest)));
        w.tidy();
        // Pack 2 holds only what packs 3 and 4 wrote again: nothing kept needs it.
        assertFalse(w.objects.containsKey("pack:" + pack(2)), w.objects.keySet().toString());
        assertTrue(w.objects.containsKey("pack:" + P1));

        // One player's files from the mark: through its summary, never back to the base.
        Map<String, byte[]> found = ben.fetch.find(pack(3), ben.state(), p -> p.equals("data/raids.dat"));
        assertEquals("three", new String(found.get("data/raids.dat"), StandardCharsets.UTF_8));

        // The whole world back to the mark; then a computer without a copy builds it.
        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", mark));
        assertEquals(pack(3), w.text("whole"));
        ben.copy();
        assertEquals(atMark, WorldFilesTest.contents(ben.world));
        // And the host's own copy, which is past the mark.
        anna.copy();
        assertEquals(atMark, WorldFilesTest.contents(anna.world));
    }

    @Test
    void aWorldWithoutKeptSummariesBuildsFromItsPacks() throws Exception {
        fake.saysSummaries = false;
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        long mark = w.mark("hour");
        Map<String, String> atMark = WorldFilesTest.contents(anna.world);
        change(anna.world, "two");
        anna.save();
        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", mark));
        ben.copy();
        assertEquals(atMark, WorldFilesTest.contents(ben.world));
    }

    @Test
    void aPointWhoseAnswerWasLostCountsAsPointed() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "two");
        fake.lostPointAnswers.set(1);
        assertThrows(IOException.class, anna::save);
        assertEquals(pack(2), w.text("head"), "the gate pointed at it");
        // The lock the save knows is from before: the pack is not dropped, and saving goes on.
        change(anna.world, "three");
        Saver.Result r = anna.save();
        assertEquals("", r.code());
        assertFalse(anna.saver.hasPending());
        assertEquals(pack(3), r.lock().whole());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));

        // Also when the lock it is given already names the pack.
        change(anna.world, "four");
        fake.lostPointAnswers.set(1);
        assertThrows(IOException.class, anna::save);
        anna.lock = anna.state().lock();
        assertEquals("", anna.save().code());
        assertFalse(anna.saver.hasPending());
        assertEquals(pack(4), w.text("whole"));
    }

    @Test
    void aPackThatIsNotWhatItsLineSaysIsRefused() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        byte[] b = w.objects.get("pack:" + P1);
        b[b.length / 2] ^= 1;
        assertThrows(IOException.class, ben::copy);
        assertFalse(Files.exists(ben.world.resolve("level.dat")));
    }

    @Test
    void theGatesClockAndKeys() throws Exception {
        fake.clock = 1_000;
        assertNotNull(anna.state(), "bad_time, then again with the gate's time");
        assertEquals(fake.now(), anna.gate.now(), 2);
        fake.onlyKey = 1;
        assertNotNull(anna.state(), "unauthenticated, then the second key");
        fake.onlyKey = 0;
        assertNotNull(anna.state());
    }

    @Test
    void aPostWhoseTimeIsOffIsMadeAgain() throws Exception {
        // A computer that has asked the gate nothing yet, so it doesn't know the gate's time.
        fake.clock = 1_000;
        Gate g = new Gate(http, hosts, anna.key);
        Map<?, ?> a = g.post(ID, "/claim", Map.of("rev", 0L, "mods_hash", "", "game_version", "26.4"));
        assertEquals(1, WorldState.Lock.read(Fields.map(a, "lock")).term());
        assertEquals(fake.now(), g.now(), 2, "the gate's time, learnt from its answers");
        // And one signed with the gate's other key.
        fake.onlyKey = 1;
        assertEquals("", anna.code(() -> new Gate(http, hosts, anna.key).post(ID, "/release",
                Map.of("rev", w.num("rev"), "term", 1L, "finished", false))));
    }

    /** {@code /upload} and the PUT, by hand: what {@code /point} is then asked about is stored. */
    private Map<String, Object> uploaded(Computer c, byte[] pack) throws Exception {
        String sha = HexFormat.of().formatHex(FakeGate.sha256(pack));
        Map<?, ?> u = c.gate.post(ID, "/upload", Map.of("term", c.term, "length", (long) pack.length, "sha256", sha));
        Path f = dir.resolve("pack");
        Files.write(f, pack);
        c.gate.put(c.gate.link(u, true), f, pack.length);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("rev", w.num("rev"));
        b.put("term", c.term);
        b.put("pack", u.get("pack"));
        b.put("prev", null);
        b.put("length", (long) pack.length);
        b.put("sha256", sha);
        b.put("base", true);
        b.put("continues", false);
        b.put("size", 1L);
        return b;
    }

    @Test
    void aFirstPointMustHoldTheWholeWorld() throws Exception {
        anna.claim(Map.of());
        Map<String, Object> b = uploaded(anna, "x".getBytes(StandardCharsets.UTF_8));
        b.put("base", false);
        assertEquals("wrong_pack", anna.code(() -> anna.gate.post(ID, "/point", b)));
        b.put("base", true);
        assertEquals("", anna.code(() -> anna.gate.post(ID, "/point", b)));
    }

    @Test
    void aPointIsCheckedAgainstTheMeasuredSize() throws Exception {
        anna.claim(Map.of());
        Map<String, Object> b = uploaded(anna, "x".getBytes(StandardCharsets.UTF_8));
        // The API measured more than the host says since the link was given.
        w.sizeLimit = 10;
        w.measured = 11;
        w.understated = true;
        Gate.Refused r = assertThrows(Gate.Refused.class, () -> anna.gate.post(ID, "/point", b));
        assertEquals("too_large", r.code);
        assertEquals(10, Fields.number(r.body, "limit"));
    }

    @Test
    void theDaysClaimsAreCountedButNotOnesOwn() throws Exception {
        anna.claim(Map.of());
        w.set("day_claims", 48L);
        assertEquals("", anna.code(() -> anna.claim(Map.of())), "a claim of one's own");
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", true));
        Gate.Refused r = assertThrows(Gate.Refused.class, () -> ben.claim(Map.of()));
        assertEquals("budget", r.code);
        assertTrue(Fields.number(r.body, "retry_in") > 0);
    }

    @Test
    void aRollbackNeedsASharedWorldAndItsFiles() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        long mark = w.mark("hour");
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", true));
        w.state = "off";
        assertEquals("not_shared", ben.code(() -> ben.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "mark", mark))));
        w.state = "shared";
        w.set("deleted", Map.of("at", fake.now(), "head", P1));
        Gate.Refused r = assertThrows(Gate.Refused.class, () -> ben.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "mark", mark)));
        assertEquals("files_deleted", r.code);
        assertEquals("m1", Fields.text(Fields.map(r.body, "last_host"), "member", 64));
    }

    @Test
    void linksGoOnlyToStorage() throws Exception {
        Gate g = anna.gate;
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://elsewhere.example:" + fake.port() + "/x"), false));
        assertThrows(IOException.class, () -> g.link(Map.of("url", "http://localhost:" + fake.port() + "/x"), false));
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://localhost:1/x"), false));
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://user@localhost:" + fake.port() + "/x"), false));
        Map<String, Object> many = new HashMap<>();
        for (int i = 0; i < 9; i++) many.put("h" + i, "v");
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://localhost:" + fake.port() + "/x", "headers", many), true));
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://localhost:" + fake.port() + "/x", "headers", Map.of("X-Up", "v")), true));
        assertThrows(IOException.class, () -> g.link(Map.of("url", "https://localhost:" + fake.port() + "/x", "headers", Map.of("x", "\n")), true));
        assertEquals("v", g.link(Map.of("url", "https://LOCALHOST:" + fake.port() + "/x", "headers", Map.of("x", "v")), true).headers().get("x"));
    }

    @Test
    void storageTakesANameOnce() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        // A second PUT of the same name with the same link is refused, whatever it holds.
        Path f = dir.resolve("again");
        Files.write(f, "x".getBytes(StandardCharsets.UTF_8));
        Map<?, ?> u = anna.gate.post(ID, "/upload", Map.of("term", 1L, "length", 1L, "sha256", HexFormat.of().formatHex(FakeGate.sha256("x".getBytes(StandardCharsets.UTF_8)))));
        Gate.Link link = anna.gate.link(u, true);
        anna.gate.put(link, f, 1);
        assertThrows(IOException.class, () -> anna.gate.put(link, f, 1));
        // And a length other than the link's never goes.
        assertThrows(IOException.class, () -> anna.gate.put(link, f, 2));
        assertNotEquals(P1, u.get("pack"));
    }
    @Test
    void aStoredPackWhoseAnswerWasLostIsPointedAt() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        fake.lostPutAnswers.set(1);
        assertThrows(IOException.class, anna::save);
        assertTrue(anna.saver.hasPending());
        assertTrue(w.objects.containsKey("pack:" + P1), "storage has it");
        // Again: the gate keeps the stored one, storage answers 412, and the save goes on to /point.
        Saver.Result r = anna.save();
        assertEquals("", r.code());
        assertEquals(P1, r.lock().whole());
        assertFalse(anna.saver.hasPending());
        assertEquals(List.of("upload " + P1, "upload " + P1), fake.uploads);
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aSaveAfterACutOffOneAlsoSendsWhatWasPlayedSince() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "one");
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        change(anna.world, "two: played since");
        List<long[]> told = new ArrayList<>();
        Saver.Result r = anna.saveStill((done, total) -> told.add(new long[] {done, total}));
        assertEquals("", r.code());
        assertTrue(r.complete());
        assertEquals(pack(3), r.lock().whole());
        assertTrue(r.changed() > 0);
        long done = 0;
        for (long[] t : told) {
            assertTrue(t[0] >= done && t[0] <= t[1], "never back");
            done = t[0];
        }
        assertEquals(done, told.get(told.size() - 1)[1]);
        ben.copy();
        assertEquals("two: played since", Files.readString(ben.world.resolve("data/raids.dat")));
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    /** {@code file} can't be written after the points of so many saves; then the game is killed, and starts again. */
    private void stopsAtWriting(String file, int saves) throws Exception {
        Path blocked = anna.home.resolve("save").resolve(file + ".tmp");
        fake.onPoint = () -> blocked.toFile().mkdirs();
        for (int i = 0; i < saves; i++) assertEquals("offline", anna.save().code());
        fake.onPoint = null;
        Files.delete(blocked);
        anna.saver = new Saver(anna.gate, ID, anna.home.resolve("save"));
        anna.lock = anna.state().lock();
    }

    private void goesOnFromThere() throws Exception {
        change(anna.world, "after the restart");
        Saver.Result r = anna.saveStill((done, total) -> {});
        assertEquals("", r.code());
        assertFalse(anna.saver.hasPending());
        try (var left = Files.list(anna.home.resolve("save/outbox"))) {
            assertEquals(List.of(), left.toList());
        }
        ben.copy();
        assertEquals("after the restart", Files.readString(ben.world.resolve("data/raids.dat")));
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aGameKilledRightAfterAPointGoesOnFromThatPack() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "one");
        stopsAtWriting("sent.manifest", 1);
        assertEquals(pack(2), anna.lock.head(), "it was pointed at");
        goesOnFromThere();
    }

    @Test
    void aGameKilledInTheMiddleOfAFirstUploadGoesOnFromThatPart() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.saver.packBytes = 1;
        stopsAtWriting("pending.properties", 2);
        assertEquals(pack(2), anna.lock.head());
        assertNull(anna.lock.whole(), "a part of the upload");
        assertTrue(anna.saver.hasPending());
        goesOnFromThere();
        assertEquals(1, w.lines.stream().filter(l -> l.get("flags") instanceof Map<?, ?> f && Boolean.TRUE.equals(f.get("base"))).count(), "not from the start");
    }

    @Test
    void aGameKilledWhileItsPacksGetANewTermKeepsThem() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.saver.packBytes = 1;
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", false));
        anna.claim(Map.of());
        // Renamed already, and the list of them still has the old names.
        Path blocked = anna.home.resolve("save/staged.manifest.tmp");
        Files.createDirectory(blocked);
        assertThrows(IOException.class, anna::save);
        Files.delete(blocked);
        anna.saver = new Saver(anna.gate, ID, anna.home.resolve("save"));
        assertTrue(anna.saver.hasPending());
        goesOnFromThere();
    }

    @Test
    void packsOnlySomeOfWhichGotTheNewTermGoOn() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.saver.packBytes = 1;
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", false));
        anna.claim(Map.of());
        // The second can't be renamed: something is in the way.
        Path save = anna.home.resolve("save");
        Path inTheWay = save.resolve("outbox/" + Fields.packName(2, 2) + ".pack/x");
        Files.createDirectories(inTheWay);
        assertThrows(IOException.class, anna::save);
        Files.delete(inTheWay);
        Files.delete(inTheWay.getParent());
        // After a restart they are found as well.
        assertTrue(new Saver(anna.gate, ID, save).hasPending());
        goesOnFromThere();
    }

    @Test
    void onlyOldPacksNobodyListedAreDeleted() throws Exception {
        Path outbox = anna.home.resolve("save/outbox");
        Path old = Files.write(outbox.resolve(pack(7) + ".pack"), new byte[1]);
        Path another = Files.write(outbox.resolve(pack(8) + ".pack"), new byte[1]);
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 2 * 86_400_000L));
        new Saver(anna.gate, ID, anna.home.resolve("save"));
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(another), "another game may be writing it");
    }

    @Test
    void aSaveWhoseSecondPartFailsSaysSoAndGoesOnFromTheFirst() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "one");
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        change(anna.world, "two");
        w.request("r1", "repack", Map.of("before", 1L));
        // The pack from before goes; the one of what was played since is cut off.
        fake.onPoint = () -> {
            fake.onPoint = null;
            fake.cutPuts.set(1);
        };
        Saver.Result r = anna.saveStill((done, total) -> {});
        assertEquals("offline", r.code());
        assertFalse(r.complete());
        assertEquals(pack(2), r.lock().head(), "the lock as the first part left it");
        assertEquals(List.of("r1"), r.requests().stream().map(WorldState.Request::id).toList());
        r = anna.saveStill((done, total) -> {});
        assertEquals("", r.code());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aWorldTrimmedAfterItWasTooLargeIsSavedAgain() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        w.sizeLimit = anna.saver.sent().size() + 1_000;
        Path big = anna.world.resolve("data/big.dat");
        Files.write(big, new byte[5_000]);
        assertEquals("too_large", anna.save().code());
        assertFalse(anna.saver.hasPending());
        Files.delete(big);
        change(anna.world, "trimmed");
        assertEquals("", anna.save().code());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aSaveTooLargeAfterItsFirstPacksWentGoesOnWhole() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        long limit = w.sizeLimit;
        Path big = anna.world.resolve("data/a.dat");
        Files.write(big, new byte[5_000]);
        Files.write(anna.world.resolve("data/b.dat"), new byte[5_000]);
        Files.delete(anna.world.resolve("region/notes.txt"));
        anna.saver.packBytes = 6_000;
        // The first pack is pointed at, then the limit is lowered.
        fake.onPoint = () -> fake.onPoint = () -> w.sizeLimit = 6_000;
        Saver.Result r = anna.save();
        fake.onPoint = null;
        assertEquals("too_large", r.code());
        assertEquals(pack(2), r.lock().head());
        assertEquals(P1, r.lock().whole());
        assertFalse(anna.saver.hasPending());
        // Trimmed, also of what the pack pointed at holds, and the game started again.
        w.sizeLimit = limit;
        Files.delete(big);
        anna.saver = new Saver(anna.gate, ID, anna.home.resolve("save"));
        r = anna.save();
        assertEquals("", r.code());
        assertEquals(pack(3), r.lock().whole());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
        // And from there as ever.
        change(anna.world, "later");
        assertEquals("", anna.save().code());
        assertEquals(Boolean.FALSE, ((Map<?, ?>) w.lines.get(3).get("flags")).get("base"));
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aCutOffSaveFromBeforeARollbackIsDropped() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        long mark = w.mark("hour");
        change(anna.world, "two");
        assertEquals("", anna.save().code());
        change(anna.world, "three");
        fake.cutPuts.set(1);
        assertThrows(IOException.class, anna::save);
        assertTrue(anna.saver.hasPending());
        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", mark));
        anna.lock = anna.state().lock();
        // The pending pack is over pack 2, the lock is at pack 1: it can never go, and neither can a
        // delta of this copy.
        assertEquals("not_at_head", anna.save().code());
        assertFalse(anna.saver.hasPending());
        anna.copy();
        assertEquals("", anna.save().code());
    }

    @Test
    void aFullWorldGetsNoLink() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        w.measured = 100;
        w.understated = true;
        w.sizeLimit = 10;
        Saver.Result r = anna.save();
        assertEquals("too_large", r.code());
        assertEquals(10, Fields.number(r.body(), "limit"));
        assertTrue(fake.uploads.isEmpty());
        w.measured = 0;
        w.sizeLimit = 1L << 30;
        w.ceiling = 1;
        assertEquals("ceiling", anna.save().code());
        assertTrue(fake.uploads.isEmpty());
    }

    @Test
    void aSaveRefusedAsNotHolderKeepsItsPacks() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        // "Quit anyway" while the first upload is on its way: the lock is given up, not finished.
        anna.gate.post(ID, "/release", Map.of("rev", w.num("rev"), "term", 1L, "finished", false));
        assertEquals("not_holder", anna.save().code());
        assertTrue(anna.saver.hasPending(), "a first upload of hours never starts from zero again");
        // The next claim goes on with them, under its own term.
        anna.claim(Map.of());
        assertEquals(2, anna.term);
        assertEquals("", anna.save().code());
        assertEquals("0000000000000001-0000000000000002", w.text("whole"));
        assertFalse(anna.saver.hasPending());
        ben.copy();
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void undoingARollbackStopsAtTheKeptSummaryOnTheWay() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        change(anna.world, "two");
        anna.save();
        long mark = w.mark("hour");
        byte[] atTwo = summarize(pack(2));
        w.summary = Map.of("seq", 2L, "pack", pack(2), "length", (long) atTwo.length, "sha256", HexFormat.of().formatHex(FakeGate.sha256(atTwo)));
        change(anna.world, "three");
        anna.save();
        change(anna.world, "four");
        anna.save();
        Map<String, String> atFour = WorldFilesTest.contents(anna.world);
        // Back to the mark; the gate keeps a mark where the world was.
        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", mark));
        assertEquals(pack(2), w.text("whole"));
        // Days later the API keeps a summary at that mark, and pack 3, which nothing needs then, is tidied.
        summarize(pack(4));
        w.tidy();
        assertFalse(w.objects.containsKey("pack:" + pack(3)), w.objects.keySet().toString());
        // Undone: the state's summary is still the one at 2, behind the summary at 4 on the way.
        anna.gate.post(ID, "/rollback", Map.of("rev", w.num("rev"), "term", 1L, "mark", 4L));
        assertEquals(pack(4), w.text("whole"));
        ben.copy();
        assertEquals(atFour, WorldFilesTest.contents(ben.world));
        anna.copy();
        assertEquals(atFour, WorldFilesTest.contents(anna.world));
    }

    @Test
    void aPatchIsCheckedForTheSizeLimitAndTheFreeDiskBeforeItIsWritten() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        ben.copy();
        Files.write(anna.world.resolve("data/big.dat"), new byte[200_000]);
        assertEquals("", anna.save().code());
        // Its holder said it is smaller than it is.
        w.lines.get(1).put("size", 1L);
        WorldState.State s = ben.state();
        long limit = ben.saver.sent().size() + 100_000;
        IOException e = assertThrows(IOException.class, () -> ben.fetch.bringTo(ben.world, ben.saver.sent(), s.lock().whole(), s, limit, (d, t) -> {}, x -> {}));
        assertEquals("the world is larger than its limit", e.getMessage());
        assertFalse(Files.exists(ben.world.resolve("data/big.dat")));
        ben.fetch.room = at -> 0;
        e = assertThrows(IOException.class, () -> ben.fetch.bringTo(ben.world, ben.saver.sent(), s.lock().whole(), s, 0, (d, t) -> {}, x -> {}));
        assertEquals("not enough free disk", e.getMessage());
        assertFalse(Files.exists(ben.world.resolve("data/big.dat")));
        // With room, and within the limit: patched.
        ben.fetch.room = at -> Long.MAX_VALUE;
        Manifest m = ben.fetch.bringTo(ben.world, ben.saver.sent(), s.lock().whole(), s, limit + 200_000, (d, t) -> {}, x -> {});
        assertEquals(s.lock().whole(), m.head);
        assertTrue(Files.exists(ben.world.resolve("data/big.dat")));
    }

    @Test
    void aDamagedChunkIsNoReasonToKeepTheWorldUnfinished() throws Exception {
        SharedWorlds.settleMs = 50;
        try {
            WorldFilesTest.world(anna.world);
            anna.claim(Map.of());
            anna.save();
            ben.copy();
            change(anna.world, "one");
            Path region = anna.world.resolve("region/r.0.0.mca");
            try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(region, java.nio.file.StandardOpenOption.WRITE)) {
                c.write(java.nio.ByteBuffer.allocate(8), 2L * Regions.SECTOR);
            }
            Saver.Result r = anna.saveStill((done, total) -> {});
            assertEquals("", r.code());
            assertTrue(r.complete());
            assertTrue(r.leftOut().get(0).startsWith("region/r.0.0.mca (damaged"), r.leftOut().toString());

            // Ben's own file is damaged as well: no patch goes over it, the copy is built anew.
            Path bens = ben.world.resolve("region/r.0.0.mca");
            try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(bens, java.nio.file.StandardOpenOption.WRITE)) {
                c.write(java.nio.ByteBuffer.allocate(8), 2L * Regions.SECTOR);
            }
            ben.copy();
            assertEquals("one", Files.readString(ben.world.resolve("data/raids.dat")));
            assertTrue(WorldFilesTest.contents(ben.world).get("region/r.0.0.mca#0").endsWith("chunk 0"), "as last stored");
        } finally {
            SharedWorlds.settleMs = 5_000;
        }
    }

    @Test
    void aCopyOfAWorldOverALimitThatFellIsMade() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        w.sizeLimit = 10;
        WorldState.State s = ben.state();
        assertEquals(s.lock().size(), s.copyLimit());
        ben.fetch.bringTo(ben.world, ben.saver.sent(), s.lock().whole(), s, s.copyLimit(), (done, total) -> {}, x -> {});
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }

    @Test
    void aSaveFromBeforeTheLimitFellCanBeRewoundTo() throws Exception {
        WorldFilesTest.world(anna.world);
        Path big = anna.world.resolve("data/big.dat");
        Files.write(big, new byte[50_000]);
        anna.claim(Map.of());
        anna.save();
        ben.copy();
        Map<String, String> before = WorldFilesTest.contents(ben.world);
        Files.delete(big);
        anna.save();
        WorldState.State s = ben.state();
        // The lock's size is the trimmed world's; the line of the save rewound to says its own.
        w.sizeLimit = s.lock().size();
        s = ben.state();
        assertTrue(s.copyLimit() < 50_000);
        ben.fetch.bringTo(ben.world, new Manifest(), pack(1), s, s.copyLimit(), (done, total) -> {}, x -> {});
        assertEquals(before, WorldFilesTest.contents(ben.world));
    }

    @Test
    void nothingIsEverPutInPlaceOfAWorld() throws Exception {
        WorldFilesTest.world(ben.world);
        Map<String, String> before = WorldFilesTest.contents(ben.world);
        assertThrows(java.io.IOException.class, () -> ben.fetch.bringTo(ben.world, new Manifest(), null, null, 0, (done, total) -> {}, x -> {}));
        assertEquals(before, WorldFilesTest.contents(ben.world));
    }

    @Test
    void aWorldOverItsLimitOnTheWayIsBuiltInstead() throws Exception {
        WorldFilesTest.world(anna.world);
        anna.claim(Map.of());
        anna.save();
        ben.copy();
        Path big = anna.world.resolve("data/big.dat");
        Files.write(big, new byte[50_000]);
        anna.save();
        Files.delete(big);
        anna.save();
        WorldState.State s = ben.state();
        Manifest m = ben.fetch.bringTo(ben.world, ben.saver.sent(), s.lock().whole(), s, s.lock().size(), (done, total) -> {}, x -> {});
        assertEquals(pack(3), m.head);
        assertEquals(WorldFilesTest.contents(anna.world), WorldFilesTest.contents(ben.world));
    }
}
