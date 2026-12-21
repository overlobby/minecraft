package com.overlobby.core.impl;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Fields of JSON from outside, each checked: a field that is missing or makes no sense reads as empty. */
final class Fields {
    /** Below 2^53, as PROTOCOL 7 promises; anything else is not a number we take. */
    static final long MAX = (1L << 53) - 1;
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern WORLD = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern PACK = Pattern.compile("[0-9a-f]{16}-[0-9a-f]{16}");

    private Fields() {}

    static Map<?, ?> map(Object m, String name) {
        return m instanceof Map<?, ?> o && o.get(name) instanceof Map<?, ?> v ? v : null;
    }

    static List<?> list(Object m, String name, int max) {
        if (!(m instanceof Map<?, ?> o) || !(o.get(name) instanceof List<?> l)) return List.of();
        return l.size() > max ? l.subList(0, max) : l;
    }

    static List<Map<?, ?>> maps(Object m, String name, int max) {
        List<Map<?, ?>> out = new ArrayList<>();
        for (Object o : list(m, name, max)) if (o instanceof Map<?, ?> x) out.add(x);
        return out;
    }

    /** Text of at most {@code max} characters, else "". */
    static String text(Object m, String name, int max) {
        return m instanceof Map<?, ?> o && o.get(name) instanceof String s && s.length() <= max ? s : "";
    }

    /** Text for showing. */
    static String shown(Object m, String name, int max) {
        return Text.clean(text(m, name, max * 4), max);
    }

    /** A whole number from 0 below 2^53, else -1. */
    static long number(Object m, String name) {
        if (!(m instanceof Map<?, ?> o) || !(o.get(name) instanceof Double d)) return -1;
        return d >= 0 && d <= MAX && d == Math.rint(d) ? d.longValue() : -1;
    }

    static boolean has(Object m, String name) {
        return m instanceof Map<?, ?> o && o.containsKey(name) && o.get(name) != null;
    }

    static boolean yes(Object m, String name) {
        return m instanceof Map<?, ?> o && Boolean.TRUE.equals(o.get(name));
    }

    /** A pack's name, {@code <seq16>-<term16>}, or null. */
    static String pack(Object m, String name) {
        String s = text(m, name, 33);
        return PACK.matcher(s).matches() ? s : null;
    }

    static boolean isPack(String s) {
        return s != null && PACK.matcher(s).matches();
    }

    static boolean isWorld(String s) {
        return s != null && WORLD.matcher(s).matches();
    }

    /** Lowercase hex of SHA-256, or null. */
    static byte[] sha(Object m, String name) {
        String s = text(m, name, 64);
        return HEX64.matcher(s).matches() ? HexFormat.of().parseHex(s) : null;
    }

    static String seq16(long n) {
        return String.format("%016x", n);
    }

    static String packName(long seq, long term) {
        return seq16(seq) + "-" + seq16(term);
    }

    /** The seq of a pack's name. */
    static long seqOf(String pack) {
        return Long.parseUnsignedLong(pack.substring(0, 16), 16);
    }

    static long termOf(String pack) {
        return Long.parseUnsignedLong(pack.substring(17), 16);
    }
}
