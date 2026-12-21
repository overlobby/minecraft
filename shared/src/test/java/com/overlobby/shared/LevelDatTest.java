package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LevelDatTest {
    private static final UUID ANNA = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");

    /** NBT as the game writes it, for the parts these tests need. */
    private static final class Nbt {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);

        Nbt tag(int type, String name) throws IOException {
            out.writeByte(type);
            out.writeUTF(name);
            return this;
        }

        Nbt str(String name, String value) throws IOException {
            tag(8, name);
            out.writeUTF(value);
            return this;
        }

        Nbt uuid(String name, UUID id) throws IOException {
            tag(11, name);
            out.writeInt(4);
            out.writeInt((int) (id.getMostSignificantBits() >> 32));
            out.writeInt((int) id.getMostSignificantBits());
            out.writeInt((int) (id.getLeastSignificantBits() >> 32));
            out.writeInt((int) id.getLeastSignificantBits());
            return this;
        }

        Nbt longs(String name, long... values) throws IOException {
            tag(12, name);
            out.writeInt(values.length);
            for (long v : values) out.writeLong(v);
            return this;
        }

        Nbt list(String name) throws IOException {
            tag(9, name);
            out.writeByte(3);
            out.writeInt(2);
            out.writeInt(7);
            out.writeInt(8);
            return this;
        }

        Nbt end() throws IOException {
            out.writeByte(0);
            return this;
        }

        byte[] raw() {
            return bytes.toByteArray();
        }
    }

    private static byte[] world(boolean newLayout, boolean withHost) throws IOException {
        Nbt n = new Nbt().tag(10, "").tag(10, "Data").str("LevelName", "Island").list("Ints");
        if (withHost && newLayout) n.uuid("singleplayer_uuid", ANNA);
        if (withHost && !newLayout) n.tag(10, "Player").str("Dimension", "minecraft:overworld").uuid("UUID", ANNA).list("Pos").end();
        n.longs("Seeds", 1, 2).end().str("After", "x").end();
        return n.raw();
    }

    @Test
    void takesTheIdOutOfNewerWorlds() throws IOException {
        LevelDat.Taken t = LevelDat.take(LevelDat.gzip(world(true, true)), LevelDat.Layout.SINGLEPLAYER_UUID);
        assertEquals(ANNA, t.host());
        assertArrayEquals(world(true, false), LevelDat.gunzip(t.levelDat()));
    }

    @Test
    void takesThePlayerOutOfOlderWorlds() throws IOException {
        LevelDat.Taken t = LevelDat.take(LevelDat.gzip(world(false, true)), LevelDat.Layout.PLAYER_TAG);
        assertEquals(ANNA, t.host());
        assertArrayEquals(world(false, false), LevelDat.gunzip(t.levelDat()));
        assertArrayEquals(world(false, false), LevelDat.gunzip(LevelDat.put(LevelDat.gzip(world(false, true)), LevelDat.Layout.PLAYER_TAG)));
    }

    @Test
    void aWorldWithoutItsHostStaysAsItWas() throws IOException {
        byte[] gz = LevelDat.gzip(world(true, false));
        LevelDat.Taken t = LevelDat.take(gz, LevelDat.Layout.SINGLEPLAYER_UUID);
        assertSame(gz, t.levelDat());
        assertNull(t.host());
        // The other layout's field is not this one's.
        assertNull(LevelDat.take(LevelDat.gzip(world(false, true)), LevelDat.Layout.SINGLEPLAYER_UUID).host());
    }

    @Test
    void brokenFilesAreRefused() throws IOException {
        byte[] whole = world(true, true);
        byte[] cut = java.util.Arrays.copyOf(whole, whole.length - 30);
        assertThrows(IOException.class, () -> LevelDat.take(LevelDat.gzip(cut), LevelDat.Layout.PLAYER_TAG));
        assertThrows(IOException.class, () -> LevelDat.take(new byte[] {1, 2, 3}, LevelDat.Layout.PLAYER_TAG));
        byte[] notCompound = {8, 0, 0, 0, 0};
        assertThrows(IOException.class, () -> LevelDat.take(LevelDat.gzip(notCompound), LevelDat.Layout.PLAYER_TAG));
    }

    @Test
    void playerFilesMovedIn26() {
        assertEquals("playerdata/" + ANNA + ".dat", LevelDat.Layout.PLAYER_TAG.playerFile(ANNA));
        assertEquals("players/data/" + ANNA + ".dat", LevelDat.Layout.SINGLEPLAYER_UUID.playerFile(ANNA));
    }

    private static final UUID BEN = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @TempDir Path folder;

    @Test
    void aMarkedPlayerOfAnotherAccountBecomesTheHostsOwn() throws IOException {
        Files.write(folder.resolve("level.dat"), LevelDat.gzip(world(false, true)));
        assertTrue(LevelDat.adopt(folder, BEN, LevelDat.Layout.PLAYER_TAG));
        byte[] file = LevelDat.gunzip(Files.readAllBytes(folder.resolve("playerdata").resolve(BEN + ".dat")));
        byte[] expected = new Nbt().tag(10, "").str("Dimension", "minecraft:overworld").uuid("UUID", ANNA).list("Pos").end().raw();
        assertArrayEquals(expected, file);
        // level.dat is left as it was, and a file that is there already stays.
        assertArrayEquals(world(false, true), LevelDat.gunzip(Files.readAllBytes(folder.resolve("level.dat"))));
        assertFalse(LevelDat.adopt(folder, BEN, LevelDat.Layout.PLAYER_TAG));
        // The account's own mark changes nothing.
        assertFalse(LevelDat.adopt(folder, ANNA, LevelDat.Layout.PLAYER_TAG));
    }

    @Test
    void newerWorldsCopyTheMarkedPlayersFile() throws IOException {
        Files.write(folder.resolve("level.dat"), LevelDat.gzip(world(true, true)));
        // Without the marked player's file there is nothing to keep.
        assertFalse(LevelDat.adopt(folder, BEN, LevelDat.Layout.SINGLEPLAYER_UUID));
        Path theirs = folder.resolve("players").resolve("data").resolve(ANNA + ".dat");
        Files.createDirectories(theirs.getParent());
        Files.write(theirs, new byte[] {1, 2, 3});
        assertTrue(LevelDat.adopt(folder, BEN, LevelDat.Layout.SINGLEPLAYER_UUID));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(theirs.resolveSibling(BEN + ".dat")));
        assertFalse(LevelDat.adopt(folder, ANNA, LevelDat.Layout.SINGLEPLAYER_UUID));
    }
}
