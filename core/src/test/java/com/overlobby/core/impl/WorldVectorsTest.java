package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.overlobby.core.Worlds;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Shared worlds against values the gate's own code wrote: signing, statements, packs, summaries, mod lists, names. */
class WorldVectorsTest {
    private static Map<?, ?> file;

    @TempDir
    Path dir;

    @BeforeAll
    static void load() throws Exception {
        try (var in = WorldVectorsTest.class.getResourceAsStream("/vectors-worlds.json")) {
            assertNotNull(in, "no vectors-worlds.json");
            file = (Map<?, ?>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static List<Map<?, ?>> list(Object m, String field) {
        List<Map<?, ?>> out = new ArrayList<>();
        for (Object o : (List<?>) ((Map<?, ?>) m).get(field)) out.add((Map<?, ?>) o);
        assertFalse(out.isEmpty(), field);
        return out;
    }

    private static byte[] b64(Map<?, ?> v, String field) {
        return Base64.getDecoder().decode((String) v.get(field));
    }

    private static long num(Map<?, ?> v, String field) {
        Object o = v.get(field);
        return o instanceof String s ? Long.parseUnsignedLong(s) : ((Double) o).longValue();
    }

    @Test
    void requests() throws Exception {
        for (Map<?, ?> v : list(file, "requests")) {
            String name = (String) v.get("name");
            Keys.Pair mod = new Keys.Pair(b64(v, "mod_private_key"));
            assertArrayEquals(b64(v, "mod_public_key"), mod.publicKey(), name);
            byte[] shared = mod.shared(b64(v, "gate_public_key"));
            assertArrayEquals(b64(v, "shared_secret"), shared, name);
            byte[] body = b64(v, "body");
            byte[] mac = Gate.mac(shared, (String) v.get("method"), (String) v.get("path"), num(v, "t"), body);
            assertArrayEquals(b64(v, "mac"), mac, name);
            assertEquals(v.get("authorization"), "Overlobby key=" + Base64.getEncoder().encodeToString(mod.publicKey()) + ", t=" + num(v, "t")
                    + ", mac=" + Base64.getEncoder().encodeToString(mac), name);
        }
    }

    @Test
    void permissions() throws Exception {
        Map<?, ?> p = (Map<?, ?>) file.get("permissions");
        byte[] gate = b64(p, "gate_public_key");
        byte[] context = Statements.PERMISSION_CONTEXT;
        assertEquals(p.get("context"), new String(context, StandardCharsets.US_ASCII));
        for (Map<?, ?> v : list(p, "good")) {
            byte[] all = b64(v, "permission");
            Statements.Permission got = Statements.permission(all);
            String world = (String) v.get("world");
            Statements.check(got, world, num(v, "term"), b64(v, "host_key"), num(v, "game"));
            assertEquals(num(v, "issued"), got.issued());
            assertArrayEquals(b64(v, "body"), java.util.Arrays.copyOf(all, Statements.PERMISSION_BODY));
            assertTrue(signed(gate, all, Statements.PERMISSION_BODY, context), (String) v.get("name"));
            assertThrows(Bytes.Malformed.class, () -> Statements.check(got, world, num(v, "term") + 1, b64(v, "host_key"), num(v, "game")));
        }
        for (Map<?, ?> v : list(p, "bad")) {
            byte[] all = b64(v, "permission");
            // The mod refuses what it can read as wrong; the rest only the signature shows, which the PoP checks.
            boolean refused;
            try {
                Statements.permission(all);
                refused = !signed(gate, all, Statements.PERMISSION_BODY, context);
            } catch (Bytes.Malformed e) {
                refused = true;
            }
            assertTrue(refused, (String) v.get("name"));
        }
    }

    @Test
    void statements() throws Exception {
        Map<?, ?> s = (Map<?, ?>) file.get("statements");
        byte[] pop = b64(s, "pop_public_key");
        assertEquals(s.get("context"), new String(Statements.GONE_CONTEXT, StandardCharsets.US_ASCII));
        for (Map<?, ?> v : list(s, "good")) {
            byte[] all = b64(v, "statement");
            Statements.Gone g = Statements.gone(all);
            assertArrayEquals(HexFormat.of().parseHex((String) v.get("world")), g.world());
            assertEquals(num(v, "term"), g.term());
            assertEquals(num(v, "pop"), g.pop());
            assertEquals(num(v, "at"), g.at());
            assertEquals(num(v, "last_seen"), g.lastSeen());
            assertTrue(signed(pop, all, Statements.GONE_BODY, Statements.GONE_CONTEXT));
        }
        for (Map<?, ?> v : list(s, "bad")) {
            byte[] all = b64(v, "statement");
            boolean refused;
            try {
                Statements.gone(all);
                refused = !signed(pop, all, Statements.GONE_BODY, Statements.GONE_CONTEXT);
            } catch (Bytes.Malformed e) {
                refused = true;
            }
            assertTrue(refused, (String) v.get("name"));
        }
    }

    private static boolean signed(byte[] key, byte[] all, int body, byte[] context) {
        if (all.length != body + Statements.SIGNATURE) return false;
        return Keys.signed(key, java.util.Arrays.copyOfRange(all, body, all.length), context, java.util.Arrays.copyOf(all, body));
    }

    private static Pack.Entry entry(Map<?, ?> e) {
        int kind = (int) num(e, "kind");
        Pack.ChunkKey key = kind == Pack.KIND_CHUNK || kind == Pack.KIND_CHUNK_GONE
                ? new Pack.ChunkKey((int) num(e, "folder"), (String) e.get("dimension"), (int) num(e, "region_x"), (int) num(e, "region_z"), (int) num(e, "index"))
                : null;
        String path = key == null ? (String) e.get("path") : null;
        return switch (kind) {
            case Pack.KIND_CHUNK -> Pack.Entry.chunk(key, (int) num(e, "compression"), num(e, "time"), 0, 0, null);
            case Pack.KIND_FILE -> Pack.Entry.file(path, 0, 0, null);
            case Pack.KIND_CHUNK_GONE -> Pack.Entry.chunkGone(key);
            default -> Pack.Entry.fileGone(path);
        };
    }

    @Test
    void packs() throws Exception {
        Map<?, ?> p = (Map<?, ?>) file.get("packs");
        for (Map<?, ?> v : list(p, "good")) {
            String name = (String) v.get("name");
            byte[] world = HexFormat.of().parseHex((String) v.get("world"));
            byte[] want = b64(v, "pack");
            assertEquals(v.get("sha256"), HexFormat.of().formatHex(Pack.sha256(want)), name);
            assertEquals(v.get("pack_name"), Fields.packName(num(v, "seq"), num(v, "term")), name);
            // Written by the mod: the same bytes.
            Path out = dir.resolve("written.pack");
            try (Pack.Writer w = new Pack.Writer(out, world, num(v, "seq"), num(v, "term"), (String) v.get("prev"), Boolean.TRUE.equals(v.get("base")))) {
                for (Map<?, ?> e : list(v, "entries")) {
                    w.add(entry(e), e.containsKey("data") ? Base64.getDecoder().decode((String) e.get("data")) : new byte[0]);
                }
                assertEquals(want.length, w.finish(Boolean.TRUE.equals(v.get("continues"))), name);
            }
            assertArrayEquals(want, Files.readAllBytes(out), name);
            // Read by the mod: the same entries.
            List<Pack.Entry> got = unpack(want, world);
            List<Map<?, ?>> entries = list(v, "entries");
            assertEquals(entries.size(), got.size(), name);
            for (int i = 0; i < got.size(); i++) {
                Map<?, ?> e = entries.get(i);
                Pack.Entry g = got.get(i);
                assertEquals(num(e, "kind"), g.kind(), name);
                if (!g.gone()) {
                    assertEquals(num(e, "offset"), g.offset(), name);
                    assertEquals(num(e, "length"), g.length(), name);
                    assertEquals(e.get("sha256"), HexFormat.of().formatHex(g.sha()), name);
                }
            }
        }
        for (Map<?, ?> v : list(p, "bad")) {
            byte[] bad = b64(v, "pack");
            byte[] world = HexFormat.of().parseHex("0123456789abcdef0123456789abcdef");
            try {
                unpack(bad, world);
                fail("taken: " + v.get("name"));
            } catch (Bytes.Malformed | IOException e) {
                // Refused, with its whole pack.
            }
        }
    }

    /** All that a copy checks before it writes a pack's entries: the pack, rule 5 of 14.2, each hash. */
    private List<Pack.Entry> unpack(byte[] pack, byte[] world) throws IOException, Bytes.Malformed {
        Path f = dir.resolve("read.pack");
        Files.write(f, pack);
        try (FileChannel c = FileChannel.open(f, StandardOpenOption.READ)) {
            Pack.Read r = Pack.read(c, pack.length, world);
            Names.Clashes names = new Names.Clashes();
            java.util.Set<String> regions = new java.util.HashSet<>();
            for (Pack.Entry e : r.entries()) {
                if (e.gone()) continue;
                if (e.path() != null) names.add(e.path());
                else if (regions.add(e.key().regionPath())) names.add(e.key().regionPath());
                Pack.data(c, e);
            }
            return r.entries();
        }
    }

    @Test
    void summaries() throws Exception {
        for (Map<?, ?> v : list(file, "summaries")) {
            byte[] world = HexFormat.of().parseHex((String) v.get("world"));
            Summary s = Summary.read(new DataInputStream(new ByteArrayInputStream(b64(v, "summary"))), world);
            assertEquals(num(v, "seq"), s.seq());
            assertEquals(v.get("pack"), s.pack());
            assertEquals(v.get("packs"), s.packs());
            List<Map<?, ?>> entries = list(v, "entries");
            assertEquals(entries.size(), s.entries().size());
            for (int i = 0; i < entries.size(); i++) {
                Pack.Entry e = s.entries().get(i);
                assertEquals(num(entries.get(i), "pack"), e.pack());
                assertEquals(num(entries.get(i), "offset"), e.offset());
                assertEquals(entries.get(i).get("sha256"), HexFormat.of().formatHex(e.sha()));
            }
            // And written by the mod's test code: the same bytes.
            assertArrayEquals(b64(v, "summary"), Summary.write(world, s.seq(), s.pack(), s.packs(), s.entries()));
            byte[] other = HexFormat.of().parseHex("ffffffffffffffffffffffffffffffff");
            assertThrows(Bytes.Malformed.class, () -> Summary.read(new DataInputStream(new ByteArrayInputStream(b64(v, "summary"))), other));
        }
    }

    @Test
    void modLists() {
        for (Map<?, ?> v : list(file, "mod_lists")) {
            List<Worlds.Mod> mods = new ArrayList<>();
            for (Object o : (List<?>) v.get("mods")) {
                Map<?, ?> m = (Map<?, ?>) o;
                mods.add(new Worlds.Mod((String) m.get("id"), (String) m.get("name"), (String) m.get("version"), (String) m.get("sha512")));
            }
            Worlds.ModList l = new Worlds.ModList((String) v.get("game_version"), (String) v.get("loader"), (String) v.get("loader_version"), mods);
            assertEquals(v.get("hash"), l.hash(), (String) v.get("name"));
            Worlds.ModList back = Mods.read(Mods.json(l));
            assertNotNull(back, (String) v.get("name"));
            assertEquals(l.hash(), back.hash());
        }
    }

    @Test
    void paths() {
        Map<?, ?> p = (Map<?, ?>) file.get("paths");
        for (Map<?, ?> v : list(p, "left_out")) assertNotNull(Names.leftOut((String) v.get("path")), (String) v.get("path"));
        for (Object o : (List<?>) p.get("taken")) {
            String path = (String) o;
            assertNull(Names.leftOut(path), path);
            assertDoesNotThrow(() -> Names.checkFile(path), path);
        }
        for (Object o : (List<?>) p.get("chunk_files")) {
            String path = (String) o;
            String name = path.substring(path.lastIndexOf('/') + 1);
            assertTrue(Names.region(name) != null || Names.isExternal(name), path);
            assertThrows(Bytes.Malformed.class, () -> Names.checkFile(path), path);
        }
        for (Map<?, ?> v : list(p, "refused")) {
            String path = (String) v.get("path");
            assertThrows(Bytes.Malformed.class, () -> Names.checkFile(path), path + " rule " + v.get("rule"));
        }
        for (Map<?, ?> v : list(p, "dimensions")) {
            String d = (String) v.get("dimension");
            if (v.get("rule") == null) assertDoesNotThrow(() -> Names.checkDimension(d), d);
            else assertThrows(Bytes.Malformed.class, () -> Names.checkDimension(d), d);
        }
        for (Map<?, ?> v : list(p, "together")) {
            List<?> paths = (List<?>) v.get("paths");
            Names.Clashes c = new Names.Clashes();
            boolean clashed = false;
            for (Object o : paths) {
                try {
                    c.add((String) o);
                } catch (Bytes.Malformed e) {
                    clashed = true;
                }
            }
            assertEquals(v.get("collide") != null, clashed, paths.toString());
        }
    }

    private interface Throwing {
        void run() throws Exception;
    }

    private static void assertDoesNotThrow(Throwing t, String what) {
        try {
            t.run();
        } catch (Exception e) {
            fail(what + ": " + e.getMessage());
        }
    }
}
