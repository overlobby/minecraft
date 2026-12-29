package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Worlds.ModList;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SharedWorldPartsTest {
    private static final String SHA = "ab".repeat(64);

    private static byte[] mods(String json) throws IOException {
        byte[] j = json.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeByte(WorldChannel.MODS);
        d.writeInt(j.length);
        d.write(j);
        return b.toByteArray();
    }

    @Test
    void readsMovingAndMods() throws IOException {
        byte[] name = "Ben\n".getBytes(StandardCharsets.UTF_8);
        byte[] moving = new byte[2 + name.length];
        moving[0] = WorldChannel.MOVING;
        moving[1] = (byte) name.length;
        System.arraycopy(name, 0, moving, 2, name.length);
        assertEquals("Ben", WorldChannel.read(moving).text());

        WorldChannel.Message m = WorldChannel.read(mods("{\"v\":1,\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"0.20.1\","
                + "\"mods\":[{\"id\":\"lithium\",\"name\":\"Lithium\",\"version\":\"0.18\",\"sha512\":\"" + SHA + "\"}]}"));
        assertEquals(WorldChannel.MODS, m.type());
        assertEquals("lithium", m.mods().mods().get(0).id());
        assertEquals("26.4", m.mods().gameVersion());
    }

    @Test
    void anInviteGoesThereAndBack() {
        String code = "k3P9xQ".repeat(7) + "a";
        WorldChannel.Message m = WorldChannel.read(WorldChannel.invite("Anna\n", "Our base", code));
        assertEquals(WorldChannel.INVITE, m.type());
        assertEquals("Anna", m.text());
        assertEquals("Our base", m.world());
        assertEquals(code, m.code());
        // Only a code as an invite link has it.
        assertNull(WorldChannel.read(WorldChannel.invite("Anna", "Our base", "short")));
        byte[] cut = WorldChannel.invite("Anna", "Our base", code);
        assertNull(WorldChannel.read(java.util.Arrays.copyOf(cut, cut.length - 1)));
        // A long name is cut to fit, never the message refused.
        assertEquals(64, WorldChannel.read(WorldChannel.invite("é".repeat(300), "x", code)).text().length());
    }

    @Test
    void aLongNameIsCutBetweenCharacters() {
        String code = "k3P9xQ".repeat(7) + "a";
        // Four bytes each, two chars in Java: 255 falls inside the 64th.
        String emoji = "\uD83D\uDE00";
        byte[] m = WorldChannel.invite("a" + emoji.repeat(64), "x", code);
        int n = m[1] & 0xFF;
        assertEquals(1 + 4 * 63, n);
        assertEquals("a" + emoji.repeat(63), new String(m, 2, n, StandardCharsets.UTF_8));
    }

    @Test
    void refusesWhatBreaksTheRules() throws IOException {
        assertNull(WorldChannel.read(new byte[0]));
        assertNull(WorldChannel.read(new byte[] {WorldChannel.HEAD, 1, 'x'}));
        assertNull(WorldChannel.read(new byte[] {WorldChannel.MOVING, 9, 'x'}));
        assertNull(WorldChannel.read(new byte[] {99}));
        assertNull(WorldChannel.read(mods("{\"game_version\":\"26 4\",\"loader\":\"fabric\",\"loader_version\":\"1\",\"mods\":[]}")));
        assertNull(WorldChannel.read(mods("{\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"1\",\"mods\":[{\"id\":\"a\",\"version\":\"1\",\"sha512\":\"00\"}]}")));
        assertNull(WorldChannel.read(mods("[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]")));
        assertNull(WorldChannel.read(mods("{\"a\":")));
    }

    @Test
    void timesAsWords() {
        assertEquals("Saved just now", Times.saved(10_000, 12_000));
        assertEquals("Saved 20 seconds ago", Times.saved(10_000, 30_000));
        assertEquals("Saved a minute ago", Times.saved(0 + 1, 90_001));
        assertEquals("Saved 40 minutes ago", Times.saved(1, 40 * 60_000 + 1));
        assertEquals("", Times.saved(0, 5));
        assertEquals("Anna’s last 40 minutes weren’t saved.", Times.lost("Anna", 40 * 60));
        assertEquals("Anna’s last hour wasn’t saved.", Times.lost("Anna", 3600));
        assertEquals("Anna’s last minute or so wasn’t saved.", Times.lost("Anna", 50));
        long at = 1_766_068_260L; // 2025-12-18 14:31 UTC
        assertEquals("14:31", Times.clock(at, at * 1000 + 60_000, ZoneOffset.UTC));
        assertEquals("18 Dec 14:31", Times.clock(at, at * 1000 + 86_400_000L, ZoneOffset.UTC));
    }

    @Test
    void aWorldIsOpenWhenItAnswersAsAGame() throws Exception {
        assertTrue(StatusPing.isOpen("{\"version\":{\"name\":\"26.4\",\"protocol\":1},\"players\":{\"max\":8,\"online\":1},\"description\":\"x\"}"));
        assertFalse(StatusPing.isOpen("{\"version\":{\"name\":\"\",\"protocol\":767},\"players\":{\"max\":0,\"online\":0},\"description\":{\"text\":\"The world is loading\"}}"));
        assertFalse(StatusPing.isOpen("[]"));
        String json = "{\"version\":{\"name\":\"26.4\"},\"players\":{\"max\":8}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    s.getInputStream().readNBytes(StatusPing.handshake("127.0.0.1", server.getLocalPort()).length + 2);
                    byte[] j = json.getBytes(StandardCharsets.UTF_8);
                    OutputStream out = s.getOutputStream();
                    out.write(new byte[] {(byte) (j.length + 2), 0, (byte) j.length});
                    out.write(j);
                    out.flush();
                } catch (IOException e) {
                    // The test fails on its own.
                }
            });
            t.start();
            assertTrue(StatusPing.ask("127.0.0.1", server.getLocalPort()));
            t.join();
        }
        assertEquals("{}", StatusPing.answer(new ByteArrayInputStream(new byte[] {4, 0, 2, '{', '}'})));
    }

    @Test
    void foldersForWorlds(@TempDir Path saves) throws IOException {
        WorldFolders f = new WorldFolders(saves);
        String id = "0123456789abcdef0123456789abcdef";
        Files.createDirectories(saves.resolve("Island"));
        assertEquals("Island (2)", f.folderFor(id, "Island"));
        assertEquals("", f.folderOf(id));
        Files.createDirectories(saves.resolve("Island (2)"));
        assertEquals("Island (2)", f.folderOf(id));
        assertEquals(id, new WorldFolders(saves).worldIn("Island (2)"));
        assertEquals("_CON.txt", WorldFolders.clean("CON.txt"));
        assertEquals("a_b_", WorldFolders.clean("a/b: ."));
        assertEquals("Shared world", WorldFolders.clean(".."));
        assertFalse(WorldFolders.safe("../x"));
        // Deleted, or its download cancelled: the same name again, not "(3)".
        Files.delete(saves.resolve("Island (2)"));
        assertEquals("Island (2)", f.folderFor(id, "Island"));
        // A name never takes the list's own files.
        String other = "fedcba9876543210fedcba9876543210";
        String named = f.folderFor(other, WorldFolders.FILE + ".new");
        assertFalse(named.equalsIgnoreCase(WorldFolders.FILE + ".new"), named);
        Files.createDirectories(saves.resolve(named));
        f.remember("00000000000000000000000000000000", "Another");
        assertEquals(other, f.worldIn(named));
        // Another world's folder in another case is one folder on Windows and macOS, while it is not there now.
        String third = "11111111111111111111111111111111";
        assertEquals("ISLAND (2) (2)", f.folderFor(third, "ISLAND (2)"));
    }

    @Test
    void modListFromWhatTheLoaderSays(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("a.jar");
        Files.writeString(jar, "abc");
        ModList l = ModFiles.list("26.4", "fabric", "0.20 1", List.of(
                new ModFiles.Found("lithium", "Lithium", "0.18 beta", jar),
                new ModFiles.Found("lithium", "Again", "1", jar),
                new ModFiles.Found("minecraft", "Minecraft", "26.4", jar),
                new ModFiles.Found("inside", "Inside", "1", null)));
        assertEquals("0.20_1", l.loaderVersion());
        assertEquals(1, l.mods().size());
        assertEquals("0.18_beta", l.mods().get(0).version());
        assertEquals("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
                l.mods().get(0).sha512());
    }

    @Test
    void aPlaceholderIsListedAndGoesWithoutTouchingAWorld(@TempDir Path saves) throws IOException {
        Path f = saves.resolve("Our base");
        WorldPlaceholder.make(f, "Our base", 1_700_000_000_000L, 4671, "26.4");
        assertTrue(WorldPlaceholder.is(f));
        byte[] raw = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(Files.readAllBytes(f.resolve("level.dat")))).readAllBytes();
        String text = new String(raw, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("LevelName") && text.contains("Our base") && text.contains("DataVersion"));
        assertEquals(10, raw[0]);
        // Made once: a folder that is there stays as it is.
        Files.writeString(f.resolve("level.dat"), "kept");
        WorldPlaceholder.make(f, "Other", 0, 1, "1");
        assertEquals("kept", Files.readString(f.resolve("level.dat")));
        assertTrue(WorldPlaceholder.remove(f));
        assertFalse(Files.exists(f));
        // Played by the game: no longer only ours, and left alone.
        WorldPlaceholder.make(f, "Our base", 0, 4671, "26.4");
        Files.createDirectories(f.resolve("region"));
        assertFalse(WorldPlaceholder.is(f));
        assertFalse(WorldPlaceholder.remove(f));
        assertTrue(Files.isDirectory(f.resolve("region")));
    }

    @Test
    void aHostsModsAreReadAsTheyWereSent() {
        var list = new com.overlobby.core.Worlds.ModList("26.4", "fabric", "0.20.1",
                List.of(new com.overlobby.core.Worlds.Mod("good", "Good", "1", "d".repeat(128))));
        byte[] sent = WorldChannel.hostMods("Our base", com.overlobby.core.JsonReader.text(list));
        assertEquals(new WorldChannel.HostMods("Our base", list), WorldChannel.readHostMods(sent));
        for (int n = 0; n < sent.length; n++) assertNull(WorldChannel.readHostMods(java.util.Arrays.copyOf(sent, n)), "cut at " + n);
        assertNull(WorldChannel.hostMods("Our base", "x".repeat(WorldChannel.MAX_MODS + 1)));
    }
}
