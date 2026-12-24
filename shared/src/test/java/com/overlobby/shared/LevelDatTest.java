package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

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
        byte[] without = LevelDat.withoutHost(LevelDat.gzip(world(true, true)), LevelDat.Layout.SINGLEPLAYER_UUID);
        assertArrayEquals(world(true, false), LevelDat.gunzip(without));
    }

    @Test
    void takesThePlayerOutOfOlderWorlds() throws IOException {
        byte[] without = LevelDat.withoutHost(LevelDat.gzip(world(false, true)), LevelDat.Layout.PLAYER_TAG);
        assertArrayEquals(world(false, false), LevelDat.gunzip(without));
    }

    @Test
    void aWorldWithoutItsHostStaysAsItWas() throws IOException {
        byte[] gz = LevelDat.gzip(world(true, false));
        assertSame(gz, LevelDat.withoutHost(gz, LevelDat.Layout.SINGLEPLAYER_UUID));
        // The other layout's field is not this one's.
        byte[] older = LevelDat.gzip(world(false, true));
        assertSame(older, LevelDat.withoutHost(older, LevelDat.Layout.SINGLEPLAYER_UUID));
    }

    @Test
    void brokenFilesAreRefused() throws IOException {
        byte[] whole = world(true, true);
        byte[] cut = java.util.Arrays.copyOf(whole, whole.length - 30);
        assertThrows(IOException.class, () -> LevelDat.withoutHost(LevelDat.gzip(cut), LevelDat.Layout.PLAYER_TAG));
        assertThrows(IOException.class, () -> LevelDat.withoutHost(new byte[] {1, 2, 3}, LevelDat.Layout.PLAYER_TAG));
        byte[] notCompound = {8, 0, 0, 0, 0};
        assertThrows(IOException.class, () -> LevelDat.withoutHost(LevelDat.gzip(notCompound), LevelDat.Layout.PLAYER_TAG));
    }
}
