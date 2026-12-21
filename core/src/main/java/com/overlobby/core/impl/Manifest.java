package com.overlobby.core.impl;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/**
 * What a world folder holds as far as storage is concerned: the newest entry of every chunk and file,
 * with its hash and the pack it is in, and how it looked on this disk when that was known. It tells a
 * save what changed, a copy what it is at, and a repack what is old.
 */
final class Manifest {
    private static final int FORMAT = 1;
    private static final int MAX_ENTRIES = Summary.MAX_ENTRIES;

    /**
     * @param slot   where the chunk was in its region file on this disk; null: unknown, read it again
     * @param length the bytes of its entry
     * @param seq    the pack its newest entry is in
     */
    record ChunkState(Regions.Slot slot, int compression, int length, byte[] sha, long seq) {}

    /**
     * @param size,modified how the file was on this disk; -1: unknown
     * @param sha           of the bytes as they went into a pack (level.dat without the host's player)
     */
    record FileState(long size, long modified, int length, byte[] sha, long seq) {}

    final Map<Pack.ChunkKey, ChunkState> chunks;
    final Map<String, FileState> files;
    /** The pack this is at; empty: nothing. */
    String head;
    /** Unix seconds of the read this came from; what changed in that second is read again. */
    long readAt;

    Manifest() {
        this(new HashMap<>(), new HashMap<>(), "", 0);
    }

    private Manifest(Map<Pack.ChunkKey, ChunkState> chunks, Map<String, FileState> files, String head, long readAt) {
        this.chunks = chunks;
        this.files = files;
        this.head = head;
        this.readAt = readAt;
    }

    Manifest copy() {
        return new Manifest(new HashMap<>(chunks), new HashMap<>(files), head, readAt);
    }

    /** The world's size as PROTOCOL 9.2 counts it: the newest entry of every chunk and file. */
    long size() {
        long n = 0;
        for (ChunkState c : chunks.values()) n += c.length;
        for (FileState f : files.values()) n += f.length;
        return n;
    }

    void save(Path file) throws IOException {
        // What load() would read as empty is never written: the world is too large for a copy.
        if (chunks.size() > MAX_ENTRIES || files.size() > MAX_ENTRIES) throw new IOException("too many chunks and files for one world");
        Path side = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream o = Files.newOutputStream(side); DataOutputStream out = new DataOutputStream(new BufferedOutputStream(o, 1 << 16))) {
            out.writeInt(FORMAT);
            out.writeUTF(head);
            out.writeLong(readAt);
            out.writeInt(chunks.size());
            for (Map.Entry<Pack.ChunkKey, ChunkState> e : chunks.entrySet()) {
                Pack.ChunkKey k = e.getKey();
                ChunkState c = e.getValue();
                out.writeByte(k.folder());
                writeText(out, k.dimension());
                out.writeInt(k.rx());
                out.writeInt(k.rz());
                out.writeShort(k.index());
                out.writeBoolean(c.slot != null);
                if (c.slot != null) {
                    out.writeInt(c.slot.offset());
                    out.writeByte(c.slot.sectors());
                    out.writeLong(c.slot.time());
                }
                out.writeByte(c.compression);
                out.writeInt(c.length);
                out.write(c.sha);
                out.writeLong(c.seq);
            }
            out.writeInt(files.size());
            for (Map.Entry<String, FileState> e : files.entrySet()) {
                FileState f = e.getValue();
                writeText(out, e.getKey());
                out.writeLong(f.size);
                out.writeLong(f.modified);
                out.writeInt(f.length);
                out.write(f.sha);
                out.writeLong(f.seq);
            }
            out.flush();
            o.flush();
        }
        try (FileChannel c = FileChannel.open(side, StandardOpenOption.WRITE)) {
            c.force(true);
        }
        Files.move(side, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeText(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.write(b);
    }

    private static String readText(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedShort()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** An empty one if there is no file; a damaged file counts as none, so everything is read again. */
    static Manifest load(Path file) {
        try (InputStream raw = Files.newInputStream(file); DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 16))) {
            if (in.readInt() != FORMAT) return new Manifest();
            String head = in.readUTF();
            long readAt = in.readLong();
            Map<Pack.ChunkKey, ChunkState> chunks = new HashMap<>();
            int n = in.readInt();
            if (n < 0 || n > MAX_ENTRIES) return new Manifest();
            for (int i = 0; i < n; i++) {
                Pack.ChunkKey k = new Pack.ChunkKey(in.readUnsignedByte(), readText(in), in.readInt(), in.readInt(), in.readUnsignedShort());
                Regions.Slot slot = in.readBoolean() ? new Regions.Slot(in.readInt(), in.readUnsignedByte(), in.readLong()) : null;
                int compression = in.readUnsignedByte();
                int length = in.readInt();
                byte[] sha = new byte[32];
                in.readFully(sha);
                chunks.put(k, new ChunkState(slot, compression, length, sha, in.readLong()));
            }
            Map<String, FileState> files = new HashMap<>();
            n = in.readInt();
            if (n < 0 || n > MAX_ENTRIES) return new Manifest();
            for (int i = 0; i < n; i++) {
                String path = readText(in);
                long size = in.readLong();
                long modified = in.readLong();
                int length = in.readInt();
                byte[] sha = new byte[32];
                in.readFully(sha);
                files.put(path, new FileState(size, modified, length, sha, in.readLong()));
            }
            return new Manifest(chunks, files, head, readAt);
        } catch (NoSuchFileException e) {
            return new Manifest();
        } catch (IOException | RuntimeException e) {
            return new Manifest();
        }
    }
}
