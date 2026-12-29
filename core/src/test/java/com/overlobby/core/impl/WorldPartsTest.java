package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Worlds;
import com.overlobby.core.fake.Certs;
import com.overlobby.core.fake.FakeNet;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The small parts of shared worlds: the list's tag, messages between mods, mod lists, the save clock. */
class WorldPartsTest {
    @TempDir
    Path dir;

    private static byte[] list(byte[] extensions) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes("GSPL".getBytes(StandardCharsets.US_ASCII));
        b.write(1);
        b.writeBytes(ByteBuffer.allocate(18).putLong(9).putLong(1).putShort((short) extensions.length).array());
        b.writeBytes(extensions);
        b.writeBytes(new byte[2]);
        return b.toByteArray();
    }

    @Test
    void theListSaysWhereTheGateIs() throws Exception {
        byte[] k1 = new byte[32];
        byte[] k2 = new byte[32];
        k2[0] = 2;
        PopList l = PopList.read(list(FakeNet.worldsTag("gate.example.net", "store.example.net:8443", k1, k2)));
        PopList.WorldHosts w = l.worlds();
        assertEquals("gate.example.net", w.gate());
        assertEquals(443, w.gatePort());
        assertEquals("store.example.net", w.storage());
        assertEquals(8443, w.storagePort());
        assertEquals(2, w.gateKeys().size());

        assertNull(PopList.read(list(new byte[0])).worlds(), "without tag 1: none");
        // An unknown tag is skipped.
        byte[] other = {9, 0, 2, 1, 2};
        byte[] tag = FakeNet.worldsTag("gate.example.net", "store.example.net", k1);
        byte[] both = ByteBuffer.allocate(other.length + tag.length).put(other).put(tag).array();
        assertNotNull(PopList.read(list(both)).worlds());
        // A broken or repeated tag costs shared worlds, never the list.
        byte[] twice = ByteBuffer.allocate(tag.length * 2).put(tag).put(tag).array();
        assertNull(PopList.read(list(twice)).worlds());
        assertNull(PopList.read(list(FakeNet.worldsTag("gate.example.net", "store.example.net"))).worlds(), "no key");
        assertNull(PopList.read(list(FakeNet.worldsTag("gate.example.net:0", "store.example.net", k1))).worlds());
        assertNull(PopList.read(list(FakeNet.worldsTag("gate example", "store.example.net", k1))).worlds());
        byte[] cut = java.util.Arrays.copyOf(tag, tag.length - 1);
        assertEquals(9, PopList.read(list(cut)).serial());
        assertNull(PopList.read(list(cut)).worlds());
    }

    @Test
    void messagesBetweenMods() throws Exception {
        String pack = "0000000000000002-0000000000000001";
        assertEquals(new Messages.Message(Messages.HEAD, pack, 0), Messages.read(Messages.head(pack)));
        assertEquals(new Messages.Message(Messages.YOURS, "", 7), Messages.read(Messages.yours(7)));
        assertEquals("Ben", Messages.read(Messages.moving("Ben")).text());
        assertThrows(Bytes.Malformed.class, () -> Messages.read(Messages.mods("{}")), "the mod list is for the game's side");
        assertThrows(Bytes.Malformed.class, () -> Messages.read(Messages.head("../x")));
        assertThrows(Bytes.Malformed.class, () -> Messages.read(new byte[] {9}));
        assertThrows(Bytes.Malformed.class, () -> Messages.read(new byte[0]));
    }

    private static String sha512(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(b));
    }

    @Test
    void modLists() throws Exception {
        String a = "a".repeat(128);
        Worlds.ModList world = new Worlds.ModList("26.4", "fabric", "0.17.2",
                List.of(new Worlds.Mod("lithium", "Lithium", "1.0", a), new Worlds.Mod("botania", "Botania", "2.0", "b".repeat(128))));
        Worlds.ModList ours = new Worlds.ModList("26.4", "fabric", "0.17.2",
                List.of(new Worlds.Mod("lithium", "Lithium", "1.0", a), new Worlds.Mod("voice", "Voice", "1.0", "c".repeat(128))));
        Worlds.ModCheck c = Worlds.ModCheck.of(world, ours);
        assertFalse(c.same());
        assertEquals(List.of("botania"), c.missing().stream().map(Worlds.Mod::id).toList());
        assertEquals(List.of("voice"), c.extra().stream().map(Worlds.Mod::id).toList());
        assertTrue(Worlds.ModCheck.of(world, world).same());
        assertTrue(Worlds.ModCheck.of(world, new Worlds.ModList("26.5", "fabric", "0.17.2", world.mods())).gameDiffers());
        // Another version of Fabric's loader may host; with any other difference it may not.
        Worlds.ModCheck fabric = Worlds.ModCheck.of(world, new Worlds.ModList("26.4", "fabric", "0.20.1", world.mods()));
        assertTrue(fabric.same());
        assertFalse(fabric.loaderDiffers());
        assertFalse(Worlds.ModCheck.of(world, new Worlds.ModList("26.4", "fabric", "0.20.1", ours.mods())).same());
        assertFalse(Worlds.ModCheck.of(world, new Worlds.ModList("26.5", "fabric", "0.20.1", world.mods())).same());
        assertFalse(Worlds.ModCheck.of(world, new Worlds.ModList("26.4", "neoforge", "0.17.2", world.mods())).same());
        for (String strict : List.of("neoforge", "forge")) {
            Worlds.ModCheck other = Worlds.ModCheck.of(new Worlds.ModList("26.4", strict, "1", world.mods()),
                    new Worlds.ModList("26.4", strict, "2", world.mods()));
            assertFalse(other.same());
            assertTrue(other.loaderDiffers());
        }
        // A mod that only changes what its player sees may be there or not, or in another version.
        Worlds.Mod create = new Worlds.Mod("create", "Create", "6.0", a);
        Worlds.Mod minimap = new Worlds.Mod("xaerominimap", "Xaero's Minimap", "1", a);
        Worlds.ModList with = new Worlds.ModList("26.4", "neoforge", "1", List.of(create, minimap));
        Worlds.ModList without = new Worlds.ModList("26.4", "neoforge", "1", List.of(create));
        Worlds.ModList newer = new Worlds.ModList("26.4", "neoforge", "1",
                List.of(create, new Worlds.Mod("xaerominimap", "Xaero's Minimap", "2", "b".repeat(128))));
        for (Worlds.ModList one : List.of(with, without, newer)) {
            for (Worlds.ModList two : List.of(with, without, newer)) assertTrue(Worlds.ModCheck.of(one, two).same());
        }
        // Everything else still counts, beside it too.
        Worlds.ModCheck lacks = Worlds.ModCheck.of(with, new Worlds.ModList("26.4", "neoforge", "1", List.of(minimap)));
        assertFalse(lacks.same());
        assertEquals(List.of(create), lacks.missing());
        assertFalse(Worlds.ModCheck.of(with, new Worlds.ModList("26.4", "neoforge", "2", List.of(create))).same());
        assertFalse(Worlds.ModCheck.of(new Worlds.ModList("26.4", "neoforge", "1", List.of(minimap)), without).same());
        // The order of the mods doesn't change the hash.
        assertEquals(world.hash(), new Worlds.ModList("26.4", "fabric", "0.17.2", List.of(world.mods().get(1), world.mods().get(0))).hash());

        Map<String, Object> bad = Mods.json(world);
        bad.put("mods", List.of(Map.of("id", "x y", "version", "1", "sha512", a)));
        assertNull(Mods.read(bad));
        bad.put("mods", List.of(Map.of("id", "x", "version", "1", "sha512", "A".repeat(128))));
        assertNull(Mods.read(bad));
        assertNull(Mods.read(List.of()));
        bad.put("mods", List.of("lithium"));
        assertNull(Mods.read(bad), "an entry that is no object");
        bad.put("mods", "lithium");
        assertNull(Mods.read(bad), "mods that are no list");
        bad.remove("mods");
        assertNull(Mods.read(bad), "no mods at all is not an empty list");
        bad.put("mods", List.of());
        assertEquals(List.of(), Mods.read(bad).mods());
        assertTrue(Mods.jarName("lithium-fabric-0.15.0.jar"));
        for (String n : List.of("../x.jar", "a/b.jar", "a\\b.jar", "CON.jar", "x.jar.exe", ".jar", "x".repeat(117) + ".jar")) {
            assertFalse(Mods.jarName(n), n);
        }
    }

    @Test
    void modsComeOnlyWithTheirHash() throws Exception {
        byte[] good = "a jar".getBytes(StandardCharsets.UTF_8);
        byte[] other = "another jar".getBytes(StandardCharsets.UTF_8);
        String goodSha = sha512(good);
        String liarSha = sha512("what was asked".getBytes(StandardCharsets.UTF_8));
        HttpsServer s = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setHttpsConfigurator(new HttpsConfigurator(Certs.localhost()));
        String base = "https://localhost:" + s.getAddress().getPort();
        s.createContext("/v2/version_files", x -> {
            x.getRequestBody().readAllBytes();
            String b = "{\"" + goodSha + "\":{\"files\":[{\"url\":\"" + base + "/files/good.jar\",\"filename\":\"good.jar\",\"hashes\":{\"sha512\":\"" + goodSha + "\"}}]},"
                    + "\"" + liarSha + "\":{\"files\":[{\"url\":\"" + base + "/files/liar.jar\",\"filename\":\"liar.jar\",\"hashes\":{\"sha512\":\"" + liarSha + "\"}}]}}";
            byte[] out = b.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Connection", "close");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        s.createContext("/files/", x -> {
            byte[] out = x.getRequestURI().getPath().endsWith("good.jar") ? good : other;
            x.getResponseHeaders().set("Connection", "close");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        s.start();
        System.setProperty("overlobby.test.trust", Certs.root().toString());
        Settings settings = Settings.load(new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {}
        });
        try (Http http = new Http(settings.tls())) {
            Path mods = dir.resolve("mods");
            List<Worlds.Mod> missing = List.of(new Worlds.Mod("good", "Good", "1", goodSha), new Worlds.Mod("liar", "Liar", "1", liarSha),
                    new Worlds.Mod("none", "None", "1", "d".repeat(128)));
            Worlds.Matched m = Mods.match(http, URI.create(base), base + "/files/", missing, List.of(), mods);
            assertEquals(List.of("good"), m.fetched().stream().map(Worlds.Mod::id).toList());
            assertEquals(List.of("liar", "none"), m.notFound().stream().map(Worlds.Mod::id).toList());
            try (var l = Files.list(mods)) {
                assertEquals(List.of(mods.resolve("good.jar")), l.toList(), "nothing else is left in the folder");
            }
            // Only from the files host.
            Worlds.Matched elsewhere = Mods.match(http, URI.create(base), "https://cdn.example.net/", missing.subList(0, 1), List.of(), dir.resolve("m2"));
            assertTrue(elsewhere.fetched().isEmpty());
            // Another version of the same mod goes aside, as two jars of one mod stop the game.
            Path m3 = dir.resolve("m3");
            Files.createDirectories(m3);
            byte[] old = "the old jar".getBytes(StandardCharsets.UTF_8);
            Files.write(m3.resolve("good-0.jar"), old);
            Worlds.Matched replaced = Mods.match(http, URI.create(base), base + "/files/", missing.subList(0, 1),
                    List.of(new Worlds.Mod("good", "Good", "0", sha512(old))), m3);
            assertEquals(List.of("good-0.jar.disabled"), replaced.disabled());
            assertTrue(Files.exists(m3.resolve("good.jar")));
            assertFalse(Files.exists(m3.resolve("good-0.jar")));
            // A jar of that name is never replaced.
            Worlds.Matched taken = Mods.match(http, URI.create(base), base + "/files/", missing.subList(0, 1), List.of(), m3);
            assertEquals(List.of("good"), taken.notFound().stream().map(Worlds.Mod::id).toList());
            // The old jar can't go aside (here a name in the way; on Windows the game holding it): the new one goes
            // out again, so the mod is never missing altogether.
            Path m4 = dir.resolve("m4");
            Files.createDirectories(m4.resolve("good-0.jar.disabled"));
            Files.write(m4.resolve("good-0.jar"), old);
            Worlds.Matched stuck = Mods.match(http, URI.create(base), base + "/files/", missing.subList(0, 1),
                    List.of(new Worlds.Mod("good", "Good", "0", sha512(old))), m4);
            assertEquals(List.of("good"), stuck.stuck().stream().map(Worlds.Mod::id).toList());
            assertTrue(stuck.notFound().isEmpty());
            assertTrue(stuck.disabled().isEmpty());
            assertTrue(Files.exists(m4.resolve("good-0.jar")));
            assertFalse(Files.exists(m4.resolve("good.jar")));
        } finally {
            s.stop(0);
        }
    }

    @Test
    void aDroppedFileIsTakenOnlyWithItsHash() throws Exception {
        Path from = Files.createDirectories(dir.resolve("downloads"));
        Path to = dir.resolve("mods-dropped");
        byte[] jar = "a jar".getBytes(StandardCharsets.UTF_8);
        Path right = Files.write(from.resolve("good (1).jar"), jar);
        Path wrong = Files.write(from.resolve("other.jar"), "another".getBytes(StandardCharsets.UTF_8));
        Path text = Files.write(from.resolve("good.txt"), jar);
        Worlds.Mod good = new Worlds.Mod("good", "Good", "1", sha512(jar));
        Worlds.Mod none = new Worlds.Mod("none", "None", "1", "d".repeat(128));
        Worlds.Matched no = Mods.take(List.of(good, none), List.of(wrong, text, from), List.of(), to);
        assertTrue(no.fetched().isEmpty());
        try (var l = Files.list(to)) {
            assertEquals(List.of(), l.toList(), "nothing is left in the folder");
        }
        Files.write(to.resolve("good (1).jar"), "somebody else's".getBytes(StandardCharsets.UTF_8));
        Worlds.Matched yes = Mods.take(List.of(good, none), List.of(wrong, right), List.of(), to);
        assertEquals(List.of(good), yes.fetched());
        assertEquals(List.of(none), yes.notFound());
        assertTrue(Files.exists(right), "the person's own file stays");
        assertArrayEquals(jar, Files.readAllBytes(to.resolve(good.sha512().substring(0, 16) + ".jar")), "a file of that name is never replaced");
        // One that is in the folder already is no second jar.
        Path there = Files.write(to.resolve("there.jar"), jar);
        assertEquals(List.of(good), Mods.take(List.of(good), List.of(there), List.of(), to).fetched());
        assertTrue(Files.exists(there));
    }

    @Test
    void picturesAreMadeSmall() throws Exception {
        var wide = new java.awt.image.BufferedImage(200, 100, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 200; x++) for (int y = 0; y < 100; y++) wide.setRGB(x, y, 0xFF336699);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(wide, "png", bytes);
        var small = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(Pictures.small(bytes.toByteArray(), 64)));
        assertEquals(64, small.getWidth());
        assertEquals(64, small.getHeight());
        assertEquals(0xFF336699, small.getRGB(32, 32));
        assertEquals(0, small.getRGB(32, 2) >>> 24, "nothing above a wide one");
        assertNull(Pictures.small("no picture".getBytes(StandardCharsets.UTF_8), 64));
        var large = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4000, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", large);
        assertNull(Pictures.small(large.toByteArray(), 64));
    }

    @Test
    void theModListReadsBack() throws Exception {
        Worlds.ModList list = new Worlds.ModList("26.4", "fabric", "0.20.1",
                List.of(new Worlds.Mod("good", "Good \"one\" ä", "1+2", "d".repeat(128))));
        assertEquals(list, com.overlobby.core.JsonReader.modList(com.overlobby.core.JsonReader.text(list)));
    }

    @Test
    void theSaveClock() {
        SaveClock c = new SaveClock(0);
        assertFalse(c.due(1_000_000), "off");
        c.every(120);
        assertTrue(c.due(120_000));
        c.gameSaved(100_000);
        assertFalse(c.due(120_000), "the game saved by itself");
        assertTrue(c.due(220_000));
        c.started(220_000);
        assertFalse(c.due(1_000_000), "one at a time");
        // A save whose upload took most of the gap: the game played on meanwhile, so the gap stays.
        c.ended("", 320_000, 1_800_000_000_000L, 100, 1_000);
        assertEquals(120_000, c.gap());
        // A forced save that stopped the game for over a quarter of it: the gap doubles.
        c.gameTook(31_000);
        assertEquals(240_000, c.gap());
        c.started(600_000);
        c.ended("", 601_000, 1_800_000_000_000L, 100, 1_000);
        c.gameTook(1_000);
        assertEquals(120_000, c.gap(), "and comes back once they are quick");
        Worlds.Save s = c.status(601_000);
        assertFalse(s.failing());
        assertEquals(1_800_000_000_000L, s.savedAt());
        c.started(800_000);
        c.ended("unavailable", 801_000, 0, 0, 0);
        assertTrue(c.status(801_000).failing());
        assertEquals(0, c.status(801_000).behindS());
        assertEquals(400, c.status(1_001_000).behindS(), "behind once 5 minutes are not saved");
        c.every(45);
        assertFalse(c.due(10_000_000), "only 1, 2 or 5 minutes");
    }
}
