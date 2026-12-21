package com.overlobby.core.impl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What one upload adds (PROTOCOL 13.1): a header, the entries' bytes, the trailer that lists them, a footer. */
final class Pack {
    static final long MAX_BYTES = 256L << 20;
    static final int MAX_ENTRIES = 262_144;
    static final int MAX_TRAILER = 32 << 20;
    /** 255 sectors of 4,096, less the 5-byte head of a chunk. */
    static final int MAX_REGION_CHUNK = 255 * 4096 - 5;
    static final int MAX_EXTERNAL = 64 << 20;
    static final int MAX_FILE = 64 << 20;
    static final int FOOTER = 48;
    static final int BASE = 1;
    static final int CONTINUES = 2;
    /** Bit 7 of a chunk's compression: it came from a {@code .mcc} file. */
    static final int EXTERNAL = 0x80;

    /** Where the header's fields are: "OVLP", format, flags, world, seq, term, then prev's length and bytes. */
    static final int FLAGS_AT = 5;
    static final int TERM_AT = 30;
    static final int PREV_AT = 38;

    private static final byte[] MAGIC = "OVLP".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] END = "OVLE".getBytes(StandardCharsets.US_ASCII);
    static final int KIND_CHUNK = 1;
    static final int KIND_FILE = 2;
    static final int KIND_CHUNK_GONE = 3;
    static final int KIND_FILE_GONE = 4;

    private Pack() {}

    /**
     * A chunk's place in the world.
     *
     * @param folder 1 {@code region}, 2 {@code entities}, 3 {@code poi}
     * @param index  (z mod 32) × 32 + (x mod 32)
     */
    record ChunkKey(int folder, String dimension, int rx, int rz, int index) {
        String regionPath() {
            return (dimension.isEmpty() ? "" : dimension + "/") + Names.CHUNK_FOLDERS.get(folder - 1) + "/" + Names.regionName(rx, rz);
        }

        int chunkX() {
            return rx * 32 + (index & 31);
        }

        int chunkZ() {
            return rz * 32 + (index >> 5);
        }
    }

    /**
     * One line of a trailer or summary. Data entries have {@code length} bytes at {@code offset} of
     * {@code pack}; a gone entry has neither.
     *
     * @param key   a chunk's, or null for a file
     * @param path  a file's, or null for a chunk
     * @param pack  for a summary's entries the index of its pack name; -1 in a trailer
     */
    record Entry(int kind, ChunkKey key, String path, int compression, long time, long offset, int length, byte[] sha, int pack) {
        boolean gone() {
            return kind == KIND_CHUNK_GONE || kind == KIND_FILE_GONE;
        }

        /** Chunks and files by one key each. */
        Object id() {
            return key != null ? key : path;
        }

        static Entry chunk(ChunkKey key, int compression, long time, long offset, int length, byte[] sha) {
            return new Entry(KIND_CHUNK, key, null, compression, time, offset, length, sha, -1);
        }

        static Entry file(String path, long offset, int length, byte[] sha) {
            return new Entry(KIND_FILE, null, path, 0, 0, offset, length, sha, -1);
        }

        static Entry chunkGone(ChunkKey key) {
            return new Entry(KIND_CHUNK_GONE, key, null, 0, 0, 0, 0, null, -1);
        }

        static Entry fileGone(String path) {
            return new Entry(KIND_FILE_GONE, null, path, 0, 0, 0, 0, null, -1);
        }
    }

    /** What a pack's header says. */
    record Header(byte[] world, long seq, long term, String prev, int flags) {
        boolean base() {
            return (flags & BASE) != 0;
        }

        boolean continues() {
            return (flags & CONTINUES) != 0;
        }
    }

    record Read(Header header, List<Entry> entries) {}

    static byte[] header(byte[] world, long seq, long term, String prev, int flags) {
        return new Bytes.Out().bytes(MAGIC).u8(1).u8(flags).bytes(world).u64(seq).u64(term).str8(prev).done();
    }

    static void writeEntry(Bytes.Out o, Entry e, boolean summary) {
        o.u8(e.kind);
        if (e.key != null) {
            o.u8(e.key.folder).str16(e.key.dimension).u32(e.key.rx).u32(e.key.rz).u16(e.key.index);
        } else {
            o.str16(e.path);
        }
        if (e.gone()) return;
        if (e.kind == KIND_CHUNK) o.u8(e.compression).u32(e.time);
        if (summary) o.u32(e.pack);
        o.u64(e.offset).u32(e.length).bytes(e.sha);
    }

    static Entry readEntry(Bytes r, boolean summary) throws Bytes.Malformed {
        int kind = r.u8();
        ChunkKey key = null;
        String path = null;
        if (kind == KIND_CHUNK || kind == KIND_CHUNK_GONE) {
            int folder = r.u8();
            String dimension = r.str16();
            int rx = r.i32();
            int rz = r.i32();
            int index = r.u16();
            if (folder < 1 || folder > 3 || index >= 1024) throw new Bytes.Malformed("chunk");
            Names.checkDimension(dimension);
            key = new ChunkKey(folder, dimension, rx, rz, index);
        } else if (kind == KIND_FILE || kind == KIND_FILE_GONE) {
            path = r.str16();
            Names.checkFile(path);
        } else {
            throw new Bytes.Malformed("entry kind");
        }
        if (summary && (kind == KIND_CHUNK_GONE || kind == KIND_FILE_GONE)) throw new Bytes.Malformed("gone in a summary");
        if (kind == KIND_CHUNK_GONE || kind == KIND_FILE_GONE) return new Entry(kind, key, path, 0, 0, 0, 0, null, -1);
        int compression = 0;
        long time = 0;
        if (kind == KIND_CHUNK) {
            compression = r.u8();
            time = r.u32();
        }
        int pack = summary ? r.i32() : -1;
        long offset = r.u64();
        long length = r.u32();
        byte[] sha = r.bytes(32);
        long max = kind == KIND_FILE ? MAX_FILE : (compression & EXTERNAL) != 0 ? MAX_EXTERNAL : MAX_REGION_CHUNK;
        if (length > max || offset < 0 || offset > MAX_BYTES) throw new Bytes.Malformed("entry size");
        return new Entry(kind, key, path, compression, time, offset, (int) length, sha, pack);
    }

    /** Builds a pack in a file, entry by entry, so that it never is all in memory. */
    static final class Writer implements AutoCloseable {
        private final FileChannel out;
        private final List<Entry> entries = new ArrayList<>();
        private long at;
        private long trailer = 4;

        Writer(Path file, byte[] world, long seq, long term, String prev, boolean base) throws IOException {
            out = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.READ, StandardOpenOption.WRITE);
            write(header(world, seq, term, prev, base ? BASE : 0));
        }

        private void write(byte[] b) throws IOException {
            ByteBuffer buf = ByteBuffer.wrap(b);
            while (buf.hasRemaining()) at += out.write(buf);
        }

        private static long size(Entry e) {
            Bytes.Out o = new Bytes.Out();
            writeEntry(o, e, false);
            return o.done().length;
        }

        /** Whether an entry with this many bytes of data still fits. */
        boolean fits(Entry e) {
            return entries.size() < MAX_ENTRIES && trailer + size(e) <= MAX_TRAILER
                    && at + e.length + trailer + size(e) + FOOTER <= MAX_BYTES;
        }

        /** {@code e}'s offset is set here. */
        void add(Entry e, byte[] data) throws IOException {
            Entry placed = e.gone() ? e : new Entry(e.kind, e.key, e.path, e.compression, e.time, at, data.length, sha256(data), -1);
            if (!fits(placed)) throw new IOException("the pack is full");
            if (!e.gone()) write(data);
            trailer += size(placed);
            entries.add(placed);
        }

        /** Ends it; {@code continues} goes into the flags. The pack's length. */
        long finish(boolean continues) throws IOException {
            Bytes.Out t = new Bytes.Out().u32(entries.size());
            for (Entry e : entries) writeEntry(t, e, false);
            byte[] trailerBytes = t.done();
            long trailerAt = at;
            write(trailerBytes);
            write(new Bytes.Out().u64(trailerAt).u32(entries.size()).bytes(sha256(trailerBytes)).bytes(END).done());
            if (continues) {
                ByteBuffer flags = ByteBuffer.allocate(1);
                out.read(flags, FLAGS_AT);
                flags.flip();
                out.write(ByteBuffer.wrap(new byte[] {(byte) (flags.get() | CONTINUES)}), FLAGS_AT);
            }
            out.force(true);
            return at;
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    /**
     * Gives a pack that was made but not sent the term of a new claim, and the previous pack's new
     * name. Names are of one length, so the header keeps its size and the entries their offsets.
     */
    static void retag(Path file, long term, String prev) throws IOException {
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer h = ByteBuffer.allocate(PREV_AT + 1);
            readFully(c, h, 0);
            int prevLength = h.get(PREV_AT) & 0xff;
            byte[] p = prev.getBytes(StandardCharsets.US_ASCII);
            if (prevLength != p.length) throw new IOException("a pack whose previous one can't be renamed");
            c.write(ByteBuffer.allocate(8).putLong(0, term), TERM_AT);
            c.write(ByteBuffer.wrap(p), PREV_AT + 1);
            c.force(true);
        }
    }

    /** The {@code prev} of a pack's header, read without checking the rest of the pack. */
    static String prev(Path file) throws IOException {
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer length = ByteBuffer.allocate(1);
            readFully(c, length, PREV_AT);
            ByteBuffer prev = ByteBuffer.allocate(length.get(0) & 0xff);
            readFully(c, prev, PREV_AT + 1);
            return Bytes.utf8(prev.array());
        } catch (Bytes.Malformed e) {
            throw new IOException("a damaged pack");
        }
    }

    /**
     * Reads and checks a pack's header and trailer: magic, the world, sizes against 13.1, entries in
     * order without gaps, one per chunk and file, names against 14.2. The data is not read here.
     */
    static Read read(FileChannel in, long length, byte[] world) throws IOException, Bytes.Malformed {
        if (length < FOOTER + 40 || length > MAX_BYTES) throw new Bytes.Malformed("pack size");
        ByteBuffer f = ByteBuffer.allocate(FOOTER);
        readFully(in, f, length - FOOTER);
        Bytes foot = new Bytes(f.array());
        long trailerAt = foot.u64();
        long count = foot.u32();
        byte[] trailerSha = foot.bytes(32);
        if (!Arrays.equals(foot.bytes(4), END)) throw new Bytes.Malformed("pack end");
        long trailerLength = length - FOOTER - trailerAt;
        if (trailerAt < 0 || trailerLength < 4 || trailerLength > MAX_TRAILER || count > MAX_ENTRIES) throw new Bytes.Malformed("trailer");

        ByteBuffer h = ByteBuffer.allocate((int) Math.min(300, trailerAt));
        readFully(in, h, 0);
        Bytes hr = new Bytes(h.array());
        if (!Arrays.equals(hr.bytes(4), MAGIC) || hr.u8() != 1) throw new Bytes.Malformed("pack magic");
        int flags = hr.u8();
        byte[] w = hr.bytes(16);
        if (!Arrays.equals(w, world)) throw new Bytes.Malformed("another world's pack");
        long seq = hr.u64();
        long term = hr.u64();
        String prev = hr.str8();
        int headerLength = h.capacity() - hr.left();

        ByteBuffer t = ByteBuffer.allocate((int) trailerLength);
        readFully(in, t, trailerAt);
        if (!Arrays.equals(sha256(t.array()), trailerSha)) throw new Bytes.Malformed("trailer hash");
        Bytes tr = new Bytes(t.array());
        if (tr.u32() != count) throw new Bytes.Malformed("trailer count");
        List<Entry> entries = new ArrayList<>((int) count);
        Set<Object> ids = new HashSet<>();
        long next = headerLength;
        for (long i = 0; i < count; i++) {
            Entry e = readEntry(tr, false);
            if (!ids.add(e.id())) throw new Bytes.Malformed("two entries for one place");
            if (!e.gone()) {
                if (e.offset != next) throw new Bytes.Malformed("entries out of order");
                next += e.length;
            }
            entries.add(e);
        }
        if (tr.left() != 0 || next != trailerAt) throw new Bytes.Malformed("trailer size");
        return new Read(new Header(w, seq, term, prev, flags), entries);
    }

    static void readFully(FileChannel in, ByteBuffer b, long at) throws IOException {
        while (b.hasRemaining()) {
            int n = in.read(b, at + b.position());
            if (n < 0) throw new IOException("cut short");
        }
    }

    static byte[] data(FileChannel in, Entry e) throws IOException, Bytes.Malformed {
        ByteBuffer b = ByteBuffer.allocate(e.length);
        readFully(in, b, e.offset);
        if (!MessageDigest.isEqual(sha256(b.array()), e.sha)) throw new Bytes.Malformed("entry hash");
        return b.array();
    }

    static byte[] sha256(byte[] b) {
        return sha().digest(b);
    }

    static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
