package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * The game's region files: a table of 1,024 places and times, then each chunk in sectors of 4,096
 * bytes as a u32 length, a compression byte and its data. A chunk too large for that is in a
 * {@code c.<x>.<z>.mcc} file next to it, with bit 7 of its compression set.
 */
final class Regions {
    static final int SECTOR = 4096;
    static final int TABLE = 2 * SECTOR;
    private static final int TRIES = 5;

    private Regions() {}

    /** One place of the table. {@code time} is the game's, in Unix seconds. */
    record Slot(int offset, int sectors, long time) {
        boolean empty() {
            return offset == 0 && sectors == 0;
        }
    }

    /**
     * A chunk as a pack holds it: its compression byte and the bytes that follow, or the whole {@code .mcc}.
     * {@code data} is null for a {@code .mcc} chunk read in place: its file stays as it is.
     */
    record Chunk(int compression, long time, byte[] data) {}

    /** The table or a chunk makes no sense now: the game is writing it, or it is damaged. */
    static final class Torn extends IOException {
        Torn(String what) {
            super(what, null);
        }
    }

    /** Null for a file shorter than the table (the game is making it); empty places for an empty file. */
    static Slot[] table(FileChannel c) throws IOException {
        long size = c.size();
        if (size == 0) return new Slot[1024];
        if (size < TABLE) return null;
        ByteBuffer b = ByteBuffer.allocate(TABLE);
        Pack.readFully(c, b, 0);
        Slot[] slots = new Slot[1024];
        for (int i = 0; i < 1024; i++) {
            int loc = b.getInt(i * 4);
            Slot s = new Slot(loc >>> 8, loc & 0xff, b.getInt(SECTOR + i * 4) & 0xffffffffL);
            if (!s.empty()) slots[i] = s;
        }
        return slots;
    }

    private static Slot slot(FileChannel c, int index) throws IOException {
        ByteBuffer loc = ByteBuffer.allocate(4);
        ByteBuffer time = ByteBuffer.allocate(4);
        Pack.readFully(c, loc, index * 4L);
        Pack.readFully(c, time, SECTOR + index * 4L);
        int l = loc.getInt(0);
        Slot s = new Slot(l >>> 8, l & 0xff, time.getInt(0) & 0xffffffffL);
        return s.empty() ? null : s;
    }

    /**
     * Reads a chunk and then its place in the table again: if the game moved it meanwhile, it is read
     * again. Null if the place is empty now.
     *
     * @param folder where the region file is, for its {@code .mcc} files
     */
    static Chunk read(FileChannel c, Path folder, Pack.ChunkKey key) throws IOException {
        return read(c, folder, key, true);
    }

    /**
     * As {@link #read}, but a chunk in a {@code .mcc} file is not read: its {@code data} is null. For
     * rewriting a region file one chunk at a time, where those files stay where they are.
     */
    static Chunk readInPlace(FileChannel c, Path folder, Pack.ChunkKey key) throws IOException {
        return read(c, folder, key, false);
    }

    private static Chunk read(FileChannel c, Path folder, Pack.ChunkKey key, boolean external) throws IOException {
        for (int t = 0; t < TRIES; t++) {
            Slot s = slot(c, key.index());
            if (s == null) return null;
            Chunk chunk = at(c, folder, key, s, external);
            Slot again = slot(c, key.index());
            if (chunk != null && s.equals(again)) return chunk;
        }
        throw new Torn("a chunk that keeps moving");
    }

    /** Null if what is there makes no sense now. {@code external}: read a {@code .mcc} file's bytes. */
    private static Chunk at(FileChannel c, Path folder, Pack.ChunkKey key, Slot s, boolean external) throws IOException {
        long size = c.size();
        if (s.offset < 2 || s.sectors == 0 || (long) (s.offset + s.sectors) * SECTOR > roundUp(size)) return null;
        long at = (long) s.offset * SECTOR;
        // A file cut short: nothing there to read, as for any chunk that makes no sense.
        if (at + 5 > size) return null;
        ByteBuffer head = ByteBuffer.allocate(5);
        Pack.readFully(c, head, at);
        long length = head.getInt(0) & 0xffffffffL;
        int compression = head.get(4) & 0xff;
        if (length < 1 || length + 4 > (long) s.sectors * SECTOR || length - 1 > Pack.MAX_REGION_CHUNK) return null;
        if ((compression & Pack.EXTERNAL) != 0) {
            Path file = folder.resolve(Names.externalName(key.chunkX(), key.chunkZ()));
            if (!external) return Files.isRegularFile(file) ? new Chunk(compression, s.time, null) : null;
            try (InputStream in = Files.newInputStream(file)) {
                byte[] data = in.readNBytes(Pack.MAX_EXTERNAL + 1);
                if (data.length > Pack.MAX_EXTERNAL) return null;
                return new Chunk(compression, s.time, data);
            } catch (NoSuchFileException e) {
                return null;
            }
        }
        if (at + 4 + length > size) return null;
        ByteBuffer data = ByteBuffer.allocate((int) length - 1);
        Pack.readFully(c, data, at + 5);
        return new Chunk(compression, s.time, data.array());
    }

    private static long roundUp(long size) {
        return (size + SECTOR - 1) / SECTOR * SECTOR;
    }

    /**
     * Writes a region file and its {@code .mcc} files to the side, for the caller to move into place.
     * The slots it wrote are put in {@code slots}. Each chunk is asked for as it is written, so that only
     * one is in memory at a time.
     *
     * @param chunks   the chunk at each place, null for none
     * @param external called with the name and bytes of each {@code .mcc} file that has bytes
     */
    static void write(Path file, Chunks chunks, Slot[] slots, External external) throws IOException, Bytes.Malformed {
        try (FileChannel out = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer table = ByteBuffer.allocate(TABLE);
            long at = TABLE;
            for (int i = 0; i < 1024; i++) {
                Chunk ch = chunks.get(i);
                if (ch == null) continue;
                boolean big = (ch.compression & Pack.EXTERNAL) != 0;
                byte[] body = big ? new byte[0] : ch.data;
                int length = body.length + 1;
                int sectors = (length + 4 + SECTOR - 1) / SECTOR;
                if (sectors > 255) throw new IOException("a chunk too large for a region");
                ByteBuffer b = ByteBuffer.allocate(sectors * SECTOR);
                b.putInt(length).put((byte) ch.compression).put(body);
                b.clear();
                while (b.hasRemaining()) out.write(b, at + b.position());
                int offset = (int) (at / SECTOR);
                table.putInt(i * 4, offset << 8 | sectors);
                table.putInt(SECTOR + i * 4, (int) ch.time);
                slots[i] = new Slot(offset, sectors, ch.time);
                at += (long) sectors * SECTOR;
                if (big && ch.data != null) external.write(i, ch.data);
            }
            table.clear();
            while (table.hasRemaining()) out.write(table, table.position());
            out.force(true);
        }
    }

    interface Chunks {
        Chunk get(int index) throws IOException, Bytes.Malformed;
    }

    interface External {
        void write(int index, byte[] data) throws IOException;
    }
}
