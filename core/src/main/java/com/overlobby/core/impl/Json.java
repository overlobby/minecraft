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

    /** An object of strings and lists of strings. */
    static String write(Map<String, ?> fields) {
        StringBuilder b = new StringBuilder("{");
        fields.forEach((k, v) -> {
            if (b.length() > 1) b.append(',');
            quote(b, k);
            b.append(':');
            if (v instanceof List<?> all) {
                b.append('[');
                for (int i = 0; i < all.size(); i++) quote(i == 0 ? b : b.append(','), String.valueOf(all.get(i)));
                b.append(']');
            } else {
                quote(b, String.valueOf(v));
            }
        });
        return b.append('}').toString();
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
        int from = at;
        while (at < s.length() && "+-.eE0123456789".indexOf(s.charAt(at)) >= 0) at++;
        try {
            return Double.valueOf(s.substring(from, at));
        } catch (NumberFormatException e) {
            throw new Bytes.Malformed("JSON");
        }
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
        return b.toString();
    }
}
