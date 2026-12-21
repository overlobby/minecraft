package com.overlobby.core.impl;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The newest entry of every chunk and file at one pack (PROTOCOL 13.4), written by the API. */
record Summary(long seq, String pack, List<String> packs, List<Pack.Entry> entries) {
    static final int MAX_PACKS = 65_536;
    static final int MAX_ENTRIES = 4_194_304;
    /** The largest entry: a chunk whose dimension has the longest name a path may have (PROTOCOL 13.1, 14.2), with its pack index. */
    private static final long MAX_ENTRY = 1 + 1 + 2 + Names.MAX_BYTES + 4 + 4 + 2 + 1 + 4 + 4 + 8 + 4 + 32;
    /** The most bytes the format's bounds allow: 1,289,879,623. */
    static final long MAX_BYTES = 4 + 1 + 16 + 8 + 1 + 33 + 4 + MAX_PACKS * (1L + 33) + 4 + MAX_ENTRIES * MAX_ENTRY;
    private static final byte[] MAGIC = "OVLS".getBytes(StandardCharsets.US_ASCII);

    /** Reads a summary that was checked against its pointer already. */
    static Summary read(Path file, byte[] world) throws IOException, Bytes.Malformed {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            return read(new DataInputStream(in), world);
        }
    }

    static Summary read(DataInputStream in, byte[] world) throws IOException, Bytes.Malformed {
        Stream s = new Stream(in);
        if (!Arrays.equals(s.bytes(4), MAGIC) || s.u8() != 1) throw new Bytes.Malformed("summary magic");
        if (!Arrays.equals(s.bytes(16), world)) throw new Bytes.Malformed("another world's summary");
        long seq = s.u64();
        String pack = s.str8();
        if (!Fields.isPack(pack)) throw new Bytes.Malformed("summary pack");
        long names = s.u32();
        if (names > MAX_PACKS) throw new Bytes.Malformed("summary packs");
        List<String> packs = new ArrayList<>();
        for (long i = 0; i < names; i++) {
            String p = s.str8();
            if (!Fields.isPack(p)) throw new Bytes.Malformed("summary pack");
            packs.add(p);
        }
        long count = s.u32();
        if (count > MAX_ENTRIES) throw new Bytes.Malformed("summary entries");
        List<Pack.Entry> entries = new ArrayList<>((int) Math.min(count, 65_536));
        Set<Object> ids = new HashSet<>();
        for (long i = 0; i < count; i++) {
            Pack.Entry e = s.entry();
            if (e.pack() < 0 || e.pack() >= packs.size()) throw new Bytes.Malformed("summary pack index");
            if (!ids.add(e.id())) throw new Bytes.Malformed("two entries for one place");
            entries.add(e);
        }
        if (in.read() >= 0) throw new Bytes.Malformed("summary too long");
        return new Summary(seq, pack, List.copyOf(packs), entries);
    }

    /** Written as the API does; for tests and for checking that both read the same. */
    static byte[] write(byte[] world, long seq, String pack, List<String> packs, List<Pack.Entry> entries) {
        Bytes.Out o = new Bytes.Out().bytes(MAGIC).u8(1).bytes(world).u64(seq).str8(pack).u32(packs.size());
        for (String p : packs) o.str8(p);
        o.u32(entries.size());
        for (Pack.Entry e : entries) Pack.writeEntry(o, e, true);
        return o.done();
    }

    /** Reads one entry at a time from a stream, through {@link Bytes}, so each is checked the same way. */
    private static final class Stream {
        private final DataInputStream in;

        Stream(DataInputStream in) {
            this.in = in;
        }

        byte[] bytes(int n) throws IOException {
            byte[] b = new byte[n];
            in.readFully(b);
            return b;
        }

        int u8() throws IOException {
            return in.readUnsignedByte();
        }

        long u32() throws IOException {
            return in.readInt() & 0xffffffffL;
        }

        long u64() throws IOException {
            return in.readLong();
        }

        String str8() throws IOException, Bytes.Malformed {
            return Bytes.utf8(bytes(u8()));
        }

        Pack.Entry entry() throws IOException, Bytes.Malformed {
            int kind = u8();
            Bytes.Out raw = new Bytes.Out().u8(kind);
            if (kind == Pack.KIND_CHUNK) {
                raw.bytes(bytes(1));
                int dim = in.readUnsignedShort();
                raw.u16(dim).bytes(bytes(dim)).bytes(bytes(4 + 4 + 2 + 1 + 4));
            } else if (kind == Pack.KIND_FILE) {
                int path = in.readUnsignedShort();
                raw.u16(path).bytes(bytes(path));
            } else {
                throw new Bytes.Malformed("summary entry kind");
            }
            raw.bytes(bytes(4 + 8 + 4 + 32));
            return Pack.readEntry(new Bytes(raw.done()), true);
        }
    }
}
