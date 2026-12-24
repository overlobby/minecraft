package com.overlobby.shared;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The host's own player in level.dat, at the level of bytes (the NBT format, gzipped). A world opened
 * from a player's game marks whose it is there; a shared world is hosted by others too, so each host
 * takes that mark out before an upload and out again before opening, and every player, the host too,
 * is read from the player files.
 *
 * <p>The mark of a map from somebody else needs no more than that. Only a world that is open here can be
 * shared: the game has given the marked player to whoever opened it by then, under their own id, and
 * the save before the first upload writes them to their own file.
 */
public final class LevelDat {
    /** A level.dat larger than this is not a level.dat. */
    static final int MAX = 32 << 20;
    private static final int MAX_DEPTH = 512;

    /** How the version keeps its host's player. */
    public enum Layout {
        /**
         * Before 26.1: the whole player in {@code Data.Player}, and the same player in
         * {@code playerdata/<uuid>.dat}, written by the same save.
         */
        PLAYER_TAG("Player", "playerdata/"),
        /** 26.1 and newer: only the host's id in {@code Data.singleplayer_uuid}; the player is in {@code players/data}. */
        SINGLEPLAYER_UUID("singleplayer_uuid", "players/data/");

        final String field;
        /** Where this version keeps the players' files, relative to the world's folder. */
        final String folder;

        Layout(String field, String folder) {
            this.field = field;
            this.folder = folder;
        }
    }

    private LevelDat() {}

    /** Takes the host's mark out. Without one, the same bytes come back. */
    public static byte[] withoutHost(byte[] levelDat, Layout layout) throws IOException {
        byte[] raw = gunzip(levelDat);
        Found f = find(raw, layout.field);
        return f == null ? levelDat : gzip(cut(raw, f));
    }

    // Where the field is.

    /** The entry {@code Data.<field>}: its tag's first byte and its end. */
    private record Found(int start, int end) {}

    private static Found find(byte[] b, String field) throws IOException {
        Reader r = new Reader(b);
        if (r.u8() != 10) throw new IOException("level.dat is not a compound");
        r.skipString();
        while (true) {
            int type = r.u8();
            if (type == 0) return null;
            String name = r.string();
            if (type == 10 && name.equals("Data")) {
                while (true) {
                    int start = r.at;
                    int t = r.u8();
                    if (t == 0) return null;
                    String n = r.string();
                    r.skip(t, 0);
                    if (n.equals(field)) return new Found(start, r.at);
                }
            }
            r.skip(type, 0);
        }
    }

    private static byte[] cut(byte[] b, Found f) {
        byte[] out = new byte[b.length - (f.end - f.start)];
        System.arraycopy(b, 0, out, 0, f.start);
        System.arraycopy(b, f.end, out, f.start, b.length - f.end);
        return out;
    }

    // The bytes.

    private static final class Reader {
        final byte[] b;
        int at;

        Reader(byte[] b) {
            this.b = b;
        }

        private void need(long n) throws IOException {
            if (n < 0 || at + n > b.length) throw new IOException("level.dat ends early");
        }

        int u8() throws IOException {
            need(1);
            return b[at++] & 0xFF;
        }

        int u16() throws IOException {
            need(2);
            int v = ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
            at += 2;
            return v;
        }

        int s32() throws IOException {
            need(4);
            int v = ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
            at += 4;
            return v;
        }

        /** Names we look for are plain ASCII, so modified UTF-8 reads as ISO-8859-1 for comparing. */
        String string() throws IOException {
            int n = u16();
            need(n);
            String s = new String(b, at, n, StandardCharsets.ISO_8859_1);
            at += n;
            return s;
        }

        void skipString() throws IOException {
            int n = u16();
            need(n);
            at += n;
        }

        void skip(int type, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw new IOException("level.dat nests too deep");
            switch (type) {
                case 1 -> { need(1); at += 1; }
                case 2 -> { need(2); at += 2; }
                case 3, 5 -> { need(4); at += 4; }
                case 4, 6 -> { need(8); at += 8; }
                case 7 -> { long n = count(); need(n); at += (int) n; }
                case 8 -> skipString();
                case 9 -> {
                    int inner = u8();
                    long n = count();
                    if (n > 0 && (inner == 0 || inner > 12)) throw new IOException("a list of nothing");
                    for (long i = 0; i < n; i++) skip(inner, depth + 1);
                }
                case 10 -> {
                    while (true) {
                        int t = u8();
                        if (t == 0) break;
                        skipString();
                        skip(t, depth + 1);
                    }
                }
                case 11 -> { long n = count() * 4; need(n); at += (int) n; }
                case 12 -> { long n = count() * 8; need(n); at += (int) n; }
                default -> throw new IOException("an unknown tag");
            }
        }

        private long count() throws IOException {
            int n = s32();
            if (n < 0) throw new IOException("a negative length");
            return n;
        }
    }

    static byte[] gunzip(byte[] gz) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            byte[] raw = in.readNBytes(MAX + 1);
            if (raw.length > MAX) throw new IOException("level.dat is too large");
            return raw;
        }
    }

    static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 2 + 64);
        try (GZIPOutputStream z = new GZIPOutputStream(out)) {
            z.write(raw);
        }
        return out.toByteArray();
    }
}
