package com.overlobby.core.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The little JSON the API needs: maps, lists, strings, numbers (as Double), booleans and null. */
final class Json {
    private static final int MAX_DEPTH = 16;

    private final String s;
    private int at;

    private Json(String s) {
        this.s = s;
    }

    static Object parse(String text) throws Bytes.Malformed {
        Json j = new Json(text);
        Object v = j.value(0);
        j.space();
        if (j.at != text.length()) throw new Bytes.Malformed("JSON");
        return v;
    }

    /** Any value: maps with text keys, lists, text, whole numbers, booleans and null. */
    static String encode(Object v) {
        StringBuilder b = new StringBuilder();
        encode(b, v, 0);
        return b.toString();
    }

    private static void encode(StringBuilder b, Object v, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("too deep");
        if (v == null) {
            b.append("null");
        } else if (v instanceof Map<?, ?> m) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                encode(b, e.getValue(), depth + 1);
            }
            b.append('}');
        } else if (v instanceof List<?> l) {
            b.append('[');
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) b.append(',');
                encode(b, l.get(i), depth + 1);
            }
            b.append(']');
        } else if (v instanceof Long || v instanceof Integer) {
            b.append(v);
        } else if (v instanceof Double d) {
            // As parsed: whole numbers without a fraction, so that they read back the same.
            if (!Double.isFinite(d)) b.append("null");
            else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append(d.longValue());
            else b.append(d);
        } else if (v instanceof Boolean) {
            b.append(v);
        } else {
            quote(b, String.valueOf(v));
        }
    }

    private static void quote(StringBuilder b, String v) {
        b.append('"');
        for (char c : v.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || Character.isSurrogate(c)) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    private void space() {
        while (at < s.length() && " \t\r\n".indexOf(s.charAt(at)) >= 0) at++;
    }

    private char next() throws Bytes.Malformed {
        if (at >= s.length()) throw new Bytes.Malformed("JSON");
        return s.charAt(at++);
    }

    private boolean take(char c) {
        space();
        if (at < s.length() && s.charAt(at) == c) {
            at++;
            return true;
        }
        return false;
    }

    private void expect(char c) throws Bytes.Malformed {
        if (!take(c)) throw new Bytes.Malformed("JSON");
    }

    private Object value(int depth) throws Bytes.Malformed {
        if (depth > MAX_DEPTH) throw new Bytes.Malformed("JSON");
        space();
        if (take('{')) {
            Map<String, Object> m = new LinkedHashMap<>();
            if (take('}')) return m;
            do {
                expect('"');
                String k = string();
                expect(':');
                // Two readers could take different ones of the two.
                if (m.containsKey(k)) throw new Bytes.Malformed("JSON");
                m.put(k, value(depth + 1));
            } while (take(','));
            expect('}');
            return m;
        }
        if (take('[')) {
            List<Object> l = new ArrayList<>();
            if (take(']')) return l;
            do {
                l.add(value(depth + 1));
            } while (take(','));
            expect(']');
            return l;
        }
        if (take('"')) return string();
        if (s.startsWith("true", at)) return word(4, Boolean.TRUE);
        if (s.startsWith("false", at)) return word(5, Boolean.FALSE);
        if (s.startsWith("null", at)) return word(4, null);
        return number();
    }

    /** JSON's grammar exactly: {@code -?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?}. */
    private Double number() throws Bytes.Malformed {
        int from = at;
        if (at < s.length() && s.charAt(at) == '-') at++;
        if (at < s.length() && s.charAt(at) == '0') at++;
        else if (digits() == 0) throw new Bytes.Malformed("JSON");
        if (at < s.length() && s.charAt(at) == '.') {
            at++;
            if (digits() == 0) throw new Bytes.Malformed("JSON");
        }
        if (at < s.length() && (s.charAt(at) == 'e' || s.charAt(at) == 'E')) {
            at++;
            if (at < s.length() && (s.charAt(at) == '+' || s.charAt(at) == '-')) at++;
            if (digits() == 0) throw new Bytes.Malformed("JSON");
        }
        return Double.valueOf(s.substring(from, at));
    }

    private int digits() {
        int from = at;
        while (at < s.length() && s.charAt(at) >= '0' && s.charAt(at) <= '9') at++;
        return at - from;
    }

    private Object word(int length, Object v) {
        at += length;
        return v;
    }

    private String string() throws Bytes.Malformed {
        StringBuilder b = new StringBuilder();
        for (char c = next(); c != '"'; c = next()) {
            if (c < 0x20) throw new Bytes.Malformed("JSON");
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = next();
            switch (e) {
                case '"', '\\', '/' -> b.append(e);
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'n' -> b.append('\n');
                case 'r' -> b.append('\r');
                case 't' -> b.append('\t');
                case 'u' -> {
                    int v = 0;
                    for (int i = 0; i < 4; i++) {
                        int d = Character.digit(next(), 16);
                        if (d < 0) throw new Bytes.Malformed("JSON");
                        v = v << 4 | d;
                    }
                    b.append((char) v);
                }
                default -> throw new Bytes.Malformed("JSON");
            }
        }
        // Half of a pair is no character: it can't be written as UTF-8, shown or compared.
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < b.length() && Character.isLowSurrogate(b.charAt(i + 1))) i++;
            else if (Character.isSurrogate(c)) throw new Bytes.Malformed("JSON");
        }
        return b.toString();
    }
}
