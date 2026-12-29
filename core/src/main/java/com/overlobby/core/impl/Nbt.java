package com.overlobby.core.impl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The game's NBT, read only: compounds as maps, lists as lists, numbers as Long or Double, texts, and
 * arrays of ints and longs; arrays of bytes are left out. Texts are plain ASCII where we look at them, so modified
 * UTF-8 is read as ISO-8859-1.
 */
final class Nbt {
    private static final int MAX_DEPTH = 512;
    /** Few bytes can say millions of empty things: no more are made than this. */
    private static final int MAX_VALUES = 1 << 20;

    private final byte[] b;
    private int at;
    private int values;

    private Nbt(byte[] b) {
        this.b = b;
    }

    /** The root, with only the entries {@code wanted} says, and of those everything. */
    static Map<String, Object> read(byte[] raw, Predicate<String> wanted) throws IOException {
        Nbt n = new Nbt(raw);
        if (n.u8() != 10) throw new IOException("not a compound");
        n.skipText();
        return n.compound(wanted, 0);
    }

    private Map<String, Object> compound(Predicate<String> wanted, int depth) throws IOException {
        Map<String, Object> m = new HashMap<>();
        while (true) {
            int type = u8();
            if (type == 0) return m;
            String name = text();
            if (wanted == null || wanted.test(name)) {
                Object v = value(type, depth + 1);
                if (v != null) m.put(name, v);
            } else {
                skip(type, depth + 1);
            }
        }
    }

    private Object value(int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("nests too deep");
        if (++values > MAX_VALUES) throw new IOException("too much in it");
        switch (type) {
            case 1:
                return (long) (byte) u8();
            case 2:
                return (long) (short) u16();
            case 3:
                return (long) s32();
            case 4:
                return s64();
            case 5:
                return (double) Float.intBitsToFloat(s32());
            case 6:
                return Double.longBitsToDouble(s64());
            case 8:
                return text();
            case 9: {
                int inner = u8();
                int n = count(inner, 1);
                List<Object> l = new ArrayList<>(Math.min(n, 1024));
                for (int i = 0; i < n; i++) l.add(value(inner, depth + 1));
                return l;
            }
            case 10:
                return compound(null, depth);
            case 11: {
                int n = count(3, 4);
                int[] a = new int[n];
                for (int i = 0; i < n; i++) a[i] = s32();
                return a;
            }
            case 12: {
                int n = count(4, 8);
                long[] a = new long[n];
                for (int i = 0; i < n; i++) a[i] = s64();
                return a;
            }
            default:
                skip(type, depth);
                return null;
        }
    }

    private void skip(int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("nests too deep");
        switch (type) {
            case 1 -> go(1);
            case 2 -> go(2);
            case 3, 5 -> go(4);
            case 4, 6 -> go(8);
            case 7 -> go(count(1, 1));
            case 8 -> skipText();
            case 9 -> {
                int inner = u8();
                int n = count(inner, 1);
                for (int i = 0; i < n; i++) skip(inner, depth + 1);
            }
            case 10 -> {
                while (true) {
                    int t = u8();
                    if (t == 0) return;
                    skipText();
                    skip(t, depth + 1);
                }
            }
            case 11 -> go(count(3, 4) * 4L);
            case 12 -> go(count(4, 8) * 8L);
            default -> throw new IOException("an unknown tag");
        }
    }

    /** A length, which what follows must have room for: each takes at least {@code least} bytes. */
    private int count(int inner, int least) throws IOException {
        int n = s32();
        if (n <= 0) return 0;
        if (inner < 1 || inner > 12) throw new IOException("a list of nothing");
        if ((long) n * least > b.length - at) throw new IOException("ends early");
        return n;
    }

    private void go(long n) throws IOException {
        if (n < 0 || n > b.length - at) throw new IOException("ends early");
        at += (int) n;
    }

    private int u8() throws IOException {
        go(1);
        return b[at - 1] & 0xFF;
    }

    private int u16() throws IOException {
        go(2);
        return (b[at - 2] & 0xFF) << 8 | b[at - 1] & 0xFF;
    }

    private int s32() throws IOException {
        return u16() << 16 | u16();
    }

    private long s64() throws IOException {
        return (long) s32() << 32 | s32() & 0xFFFFFFFFL;
    }

    private String text() throws IOException {
        int n = u16();
        go(n);
        return new String(b, at - n, n, StandardCharsets.ISO_8859_1);
    }

    private void skipText() throws IOException {
        go(u16());
    }
}
