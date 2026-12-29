package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Region;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which land goes, and above all which stays. */
class QuietTest {
    private static final long LONG = QuietLand.SPENT_TICKS;
    /** Chunks from here on are far from the world's middle, which always stays. */
    private static final int RX = 4;

    @TempDir
    Path world;

    private static void value(DataOutputStream o, Object v) throws IOException {
        if (v instanceof Byte b) o.writeByte(b);
        else if (v instanceof Integer i) o.writeInt(i);
        else if (v instanceof Long l) o.writeLong(l);
        else if (v instanceof Double d) o.writeDouble(d);
        else if (v instanceof String s) o.writeUTF(s);
        else if (v instanceof int[] a) {
            o.writeInt(a.length);
            for (int i : a) o.writeInt(i);
        } else if (v instanceof long[] a) {
            o.writeInt(a.length);
            for (long i : a) o.writeLong(i);
        } else if (v instanceof List<?> l) {
            o.writeByte(l.isEmpty() ? 0 : type(l.get(0)));
            o.writeInt(l.size());
            for (Object x : l) value(o, x);
        } else {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                o.writeByte(type(e.getValue()));
                o.writeUTF((String) e.getKey());
                value(o, e.getValue());
            }
            o.writeByte(0);
        }
    }

    private static int type(Object v) {
        return v instanceof Byte ? 1 : v instanceof Integer ? 3 : v instanceof Long ? 4 : v instanceof Double ? 6 : v instanceof String ? 8
                : v instanceof List ? 9 : v instanceof int[] ? 11 : v instanceof long[] ? 12 : 10;
    }

    private static byte[] nbt(Map<?, ?> m) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(10);
        o.writeUTF("");
        value(o, m);
        return b.toByteArray();
    }

    private static Regions.Chunk packed(Map<?, ?> m) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(b)) {
            z.write(nbt(m));
        }
        return new Regions.Chunk(2, 100, b.toByteArray());
    }

    private static Map<String, Object> land(long time, Object... blocks) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "minecraft:full");
        m.put("yPos", -4);
        m.put("Heightmaps", Map.of("MOTION_BLOCKING_NO_LEAVES", heights(), "OCEAN_FLOOR", heights()));
        m.put("sections", List.of(Map.of("data", new long[] {1, 2, 3})));
        m.put("block_entities", List.of(blocks));
        m.put("InhabitedTime", time);
        return m;
    }

    /** 9 bits each, 7 to a long: the ground rises from -64 by one block with each column. */
    private static long[] heights() {
        long[] all = new long[37];
        for (int i = 0; i < 256; i++) all[i / 7] |= (long) i << i % 7 * 9;
        return all;
    }

    @BeforeEach
    void aWorld() throws IOException {
        write("level.dat", Map.of("Data", Map.of("SpawnX", 0, "SpawnZ", 0)));
    }

    private static int at(int x, int z) {
        return z * 32 + x;
    }

    /** A region full of land that nobody stayed in, with these chunks instead. */
    private void region(String dimension, int rx, int rz, Map<Integer, Map<String, Object>> other) throws IOException {
        Map<Integer, Regions.Chunk> all = new HashMap<>();
        for (int i = 0; i < 1024; i++) all.put(i, packed(other.getOrDefault(i, land(100))));
        WorldFilesTest.region(world.resolve(dimension).resolve("region"), rx, rz, all);
    }

    private void write(String path, Map<?, ?> m) throws IOException {
        Files.createDirectories(world.resolve(path).getParent());
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(b)) {
            z.write(nbt(m));
        }
        Files.write(world.resolve(path), b.toByteArray());
    }

    private QuietLand find() throws IOException {
        return QuietLand.find(world, List.of(), () -> false, (d, t) -> {});
    }

    private static Region region(QuietLand q, String dimension, int x, int z) {
        return q.dimensions().stream().filter(d -> d.path().equals(dimension)).findFirst().orElseThrow()
                .regions().stream().filter(r -> r.x() == x && r.z() == z).findFirst().orElseThrow();
    }

    private static int staying(Region r) {
        int n = 0;
        for (byte b : r.state()) if (b == QuietLand.STAYS) n++;
        return n;
    }

    @Test
    void landWhereTimeWasSpentStaysWithTheLandAroundIt() throws IOException {
        region("", RX, 0, Map.of(at(10, 10), land(LONG), at(20, 20), land(LONG - 1)));
        QuietLand q = find();
        Region r = region(q, "", RX, 0);
        assertEquals(25, staying(r));
        assertEquals(QuietLand.STAYS, r.state()[at(8, 12)]);
        assertEquals(QuietLand.GOES, r.state()[at(7, 10)]);
        assertEquals(QuietLand.GOES, r.state()[at(20, 20)]);
        long bytes = 0;
        for (int i = 0; i < 1024; i++) if (r.state()[i] == QuietLand.GOES) bytes += r.bytes()[i];
        assertTrue(bytes > 0);
        assertEquals(bytes, q.bytes());
        assertEquals(QuietLand.NO_GROUND, r.ground()[at(10, 10)]);
        for (int c = 0; c < QuietLand.COLUMNS.length; c++) {
            assertEquals(QuietLand.COLUMNS[c][1] * 16 + QuietLand.COLUMNS[c][0] - 64, QuietLand.height(r.ground()[at(20, 20)], c));
        }
    }

    @Test
    void theLandAroundReachesIntoTheNextRegion() throws IOException {
        region("", RX, 0, Map.of(at(31, 5), land(LONG)));
        region("", RX + 1, 0, Map.of());
        QuietLand q = find();
        assertEquals(QuietLand.STAYS, region(q, "", RX + 1, 0).state()[at(1, 5)]);
        assertEquals(QuietLand.GOES, region(q, "", RX + 1, 0).state()[at(2, 5)]);
    }

    @Test
    void whatAPlayerLeftStays() throws IOException {
        Map<String, Object> lootChest = Map.of("id", "minecraft:chest", "LootTable", "minecraft:chests/simple_dungeon");
        Map<String, Object> openedChest = Map.of("id", "minecraft:chest", "Items", List.of(Map.of("id", "minecraft:dirt")));
        Map<String, Object> modded = Map.of("id", "create:belt");
        Map<String, Object> spawner = Map.of("id", "minecraft:mob_spawner");
        Map<String, Object> burning = Map.of("id", "minecraft:furnace", "Items", List.of(Map.of("id", "minecraft:coal")));
        region("", RX, 0, Map.of(at(2, 2), land(LONG), at(10, 2), land(0, lootChest, spawner), at(20, 2), land(0, spawner, openedChest),
                at(2, 20), land(0, modded), at(10, 20), land(0, burning), at(20, 20), land(0, Map.of("id", "minecraft:furnace", "Items", List.of()))));
        Region r = region(find(), "", RX, 0);
        assertEquals(QuietLand.GOES, r.state()[at(10, 2)]);
        assertEquals(QuietLand.STAYS, r.state()[at(20, 2)]);
        assertEquals(QuietLand.STAYS, r.state()[at(2, 20)]);
        assertEquals(QuietLand.STAYS, r.state()[at(10, 20)]);
        assertEquals(QuietLand.GOES, r.state()[at(20, 20)]);
    }

    @Test
    void petsDroppedThingsAndPortalsStay() throws IOException {
        region("", RX, 0, Map.of(at(2, 2), land(LONG)));
        Map<Integer, Regions.Chunk> entities = new HashMap<>();
        entities.put(at(10, 2), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:pig")))));
        entities.put(at(20, 2), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:wolf", "Owner", new int[4])))));
        entities.put(at(28, 2), packed(Map.of("Entities", java.util.Collections.nCopies(5, Map.of("id", "minecraft:item")))));
        // One that fell off a cliff by itself, and one that somebody threw.
        entities.put(at(28, 12), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:item")))));
        entities.put(at(28, 20), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:item", "Thrower", new int[4])))));
        entities.put(at(4, 28), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:fox", "Trusted", List.of(new int[4]))))));
        entities.put(at(14, 28), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:iron_golem", "PlayerCreated", (byte) 1)))));
        entities.put(at(24, 28), packed(Map.of("Entities", List.of(Map.of("id", "minecraft:strider", "equipment", Map.of("saddle", Map.of("id", "minecraft:saddle")))))));
        WorldFilesTest.region(world.resolve("entities"), RX, 0, entities);
        WorldFilesTest.region(world.resolve("poi"), RX, 0, Map.of(
                at(10, 20), packed(Map.of("Sections", Map.of("4", Map.of("Records", List.of(Map.of("type", "minecraft:nether_portal")))))),
                at(20, 20), packed(Map.of("Sections", Map.of("4", Map.of("Records", List.of(Map.of("type", "minecraft:meeting"))))))));
        Region r = region(find(), "", RX, 0);
        assertEquals(QuietLand.GOES, r.state()[at(10, 2)]);
        assertEquals(QuietLand.STAYS, r.state()[at(20, 2)]);
        assertEquals(QuietLand.STAYS, r.state()[at(28, 2)]);
        assertEquals(QuietLand.GOES, r.state()[at(28, 12)]);
        assertEquals(QuietLand.STAYS, r.state()[at(28, 20)]);
        for (int x : new int[] {4, 14, 24}) assertEquals(QuietLand.STAYS, r.state()[at(x, 28)], "x " + x);
        assertEquals(QuietLand.STAYS, r.state()[at(10, 20)]);
        assertEquals(QuietLand.GOES, r.state()[at(20, 20)]);
        // What is beside the land counts too.
        assertTrue(r.bytes()[at(10, 2)] > r.bytes()[at(11, 2)]);
    }

    @Test
    void whereAPlayerIsSleepsOrDiedStays() throws IOException {
        region("", RX, 0, Map.of(at(2, 2), land(LONG)));
        int west = RX * 512;
        write("playerdata/4fd5f3a2-0b7a-4c55-9d0e-3a1f6c2b7e01.dat", Map.of("Pos", List.of(west + 16 * 10 + 0.5, 64.0, 16 * 10 + 0.5), "SpawnX", west + 16 * 20, "SpawnZ", 16 * 10));
        write("players/data/4fd5f3a2-0b7a-4c55-9d0e-3a1f6c2b7e02.dat", Map.of("respawn", Map.of("pos", new int[] {west + 16 * 10, 64, 16 * 24}),
                "LastDeathLocation", Map.of("pos", new int[] {west + 16 * 24, 64, 16 * 24})));
        Region r = region(find(), "", RX, 0);
        for (int[] xz : new int[][] {{10, 10}, {14, 14}, {20, 10}, {10, 24}, {24, 28}}) {
            assertEquals(QuietLand.STAYS, r.state()[at(xz[0], xz[1])], xz[0] + " " + xz[1]);
        }
        assertEquals(QuietLand.GOES, r.state()[at(30, 1)]);
    }

    @Test
    void theMiddleAndTheSpawnStay() throws IOException {
        region("", 0, 0, Map.of(at(31, 31), land(LONG)));
        region("DIM1", 0, 0, Map.of());
        write("level.dat", Map.of("Data", Map.of("SpawnX", 16 * 25, "SpawnZ", 0)));
        QuietLand q = find();
        assertEquals(List.of("", "DIM1"), q.dimensions().stream().map(QuietLand.Dimension::path).toList());
        assertEquals(QuietLand.STAYS, region(q, "DIM1", 0, 0).state()[at(12, 12)]);
        assertEquals(QuietLand.GOES, region(q, "DIM1", 0, 0).state()[at(5, 13)]);
        assertEquals(QuietLand.STAYS, region(q, "", 0, 0).state()[at(25, 5)]);
    }

    @Test
    void whatCantBeReadStays() throws IOException {
        Map<Integer, Regions.Chunk> all = new HashMap<>();
        all.put(at(2, 2), packed(land(LONG)));
        all.put(at(10, 10), new Regions.Chunk(2, 100, new byte[] {1, 2, 3}));
        all.put(at(20, 20), new Regions.Chunk(4, 100, packed(land(0)).data()));
        all.put(at(28, 28), packed(land(0)));
        WorldFilesTest.region(world.resolve("region"), RX, 0, all);
        Region r = region(find(), "", RX, 0);
        assertEquals(QuietLand.STAYS, r.state()[at(10, 10)]);
        assertEquals(QuietLand.STAYS, r.state()[at(20, 20)]);
        assertEquals(QuietLand.GOES, r.state()[at(28, 28)]);
        assertEquals(QuietLand.NONE, r.state()[at(0, 0)]);
        // A player's file that can't be read may name a place to keep.
        Files.createDirectories(world.resolve("playerdata"));
        Files.write(world.resolve("playerdata/4fd5f3a2-0b7a-4c55-9d0e-3a1f6c2b7e01_corrupted_2026-12-01.dat"), new byte[] {1, 2, 3});
        find();
        Files.write(world.resolve("playerdata/4fd5f3a2-0b7a-4c55-9d0e-3a1f6c2b7e01.dat"), new byte[] {1, 2, 3});
        assertThrows(IOException.class, this::find);
    }

    @Test
    void aWorldWithoutCountedTimeKeepsAll() throws IOException {
        region("", RX, 0, Map.of(at(2, 2), land(LONG - 1)));
        assertEquals(0, find().bytes());
    }

    @Test
    void aPiglinsStriderIsNobodys() {
        Map<String, Object> saddled = Map.of("id", "minecraft:strider", "equipment", Map.of("saddle", Map.of("id", "minecraft:saddle")));
        Map<String, Object> ridden = new LinkedHashMap<>(saddled);
        ridden.put("Passengers", List.of(Map.of("id", "minecraft:zombified_piglin")));
        assertEquals(List.of(true, false), List.of(Quiet.left(saddled), Quiet.left(ridden)));
    }

    @Test
    void oldLandStaysAndUnfinishedLandGoes() throws IOException {
        Map<String, Object> old = new LinkedHashMap<>(Map.of("Level", Map.of("InhabitedTime", 5L, "TileEntities", List.of())));
        Map<String, Object> unfinished = new LinkedHashMap<>(Map.of("Status", "minecraft:features", "InhabitedTime", 0L, "block_entities", List.of(Map.of("id", "DUMMY"))));
        // What the game makes of finished land from before 1.18 until somebody comes near.
        Map<String, Object> upgraded = new LinkedHashMap<>(unfinished);
        upgraded.put("Status", "minecraft:empty");
        upgraded.put("below_zero_retrogen", Map.of("target_status", "minecraft:full"));
        Map<String, Object> noTime = land(0);
        noTime.remove("InhabitedTime");
        Map<String, Object> noShape = land(0);
        noShape.remove("Heightmaps");
        region("", RX, 0, Map.of(at(2, 2), land(LONG), at(20, 20), old, at(10, 10), unfinished, at(20, 4), noTime, at(4, 20), noShape, at(4, 28), upgraded));
        Region r = region(find(), "", RX, 0);
        assertEquals(QuietLand.STAYS, r.state()[at(20, 20)]);
        assertEquals(QuietLand.STAYS, r.state()[at(22, 22)]);
        assertEquals(QuietLand.GOES, r.state()[at(10, 10)]);
        assertEquals(QuietLand.NO_GROUND, r.ground()[at(10, 10)]);
        assertEquals(QuietLand.STAYS, r.state()[at(20, 4)]);
        assertEquals(QuietLand.STAYS, r.state()[at(4, 20)]);
        assertEquals(QuietLand.STAYS, r.state()[at(4, 28)]);
    }

    @Test
    void aFileThatIsNotWholeKeepsItsRegion() throws IOException {
        region("", RX, 0, Map.of(at(2, 2), land(LONG)));
        region("", RX + 2, 0, Map.of());
        Files.createDirectories(world.resolve("entities"));
        Files.write(world.resolve("entities/r." + RX + ".0.mca"), new byte[100]);
        QuietLand q = find();
        assertEquals(1024, staying(region(q, "", RX, 0)));
        Files.delete(world.resolve("entities/r." + RX + ".0.mca"));
        assertEquals(0, staying(region(find(), "", RX + 2, 0)));
    }

    @Test
    void aFewBytesDontFillTheMemory() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(10);
        o.writeUTF("");
        o.writeByte(9);
        o.writeUTF("all");
        o.writeByte(10);
        o.writeInt(30_000_000);
        o.write(new byte[30_000_000]);
        assertThrows(IOException.class, () -> Nbt.read(b.toByteArray(), n -> true));
        assertThrows(IOException.class, () -> QuietLand.find(world.resolve("nothing"), List.of(), () -> false, (d, t) -> {}));
    }

    @Test
    void stampsTellWhatWasWrittenSince() throws IOException {
        region("", RX, 0, Map.of(at(2, 2), land(LONG)));
        int[] before = QuietLand.stamps(world, RX, 0);
        assertArrayEquals(before, region(find(), "", RX, 0).stamp());
        WorldFilesTest.region(world.resolve("entities"), RX, 0, Map.of(at(5, 5), packed(Map.of("Entities", List.of()))));
        int[] after = QuietLand.stamps(world, RX, 0);
        assertNotEquals(before[at(5, 5)], after[at(5, 5)]);
        assertArrayEquals(new int[1024], QuietLand.stamps(world, 9, 9));
    }

    @Test
    void itStopsWhenAsked() throws IOException {
        region("", RX, 0, Map.of());
        assertThrows(IOException.class, () -> QuietLand.find(world, List.of(), () -> true, (d, t) -> {}));
    }
}
