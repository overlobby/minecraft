package com.overlobby.core.impl;

import java.util.regex.Pattern;

/** Text that came from outside, made safe to show. */
final class Text {
    private static final Pattern ADDRESS = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]{0,252}(:[0-9]{1,5})?");
    private static final Pattern NUMBERS = Pattern.compile("[0-9]{1,6}(\\.[0-9]{1,6}){0,3}");

    private Text() {}

    /** No control characters, no formatting sign of the game, not too long. */
    static String clean(String s, int max) {
        StringBuilder b = new StringBuilder();
        s.codePoints()
                .filter(c -> c != 0xa7 && Character.isDefined(c) && switch (Character.getType(c)) {
                    case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE,
                            Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
                    default -> true;
                })
                .limit(max)
                .forEach(b::appendCodePoint);
        return b.toString().strip();
    }

    /** A host name with or without a port, or empty if it is anything else. */
    static String address(String s) {
        return ADDRESS.matcher(s).matches() ? s : "";
    }

    /** {@code newest} if it is a later version than {@code ours}, else empty. */
    static String newer(String newest, String ours) {
        String a = numbers(newest);
        String b = numbers(ours);
        if (a.isEmpty() || b.isEmpty()) return "";
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int d = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (d != 0) return d > 0 ? clean(newest, 32) : "";
        }
        return "";
    }

    private static String numbers(String v) {
        String n = v.split("[-+]", 2)[0];
        return NUMBERS.matcher(n).matches() ? n : "";
    }
}
