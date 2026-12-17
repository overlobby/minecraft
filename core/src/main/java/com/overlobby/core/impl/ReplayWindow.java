package com.overlobby.core.impl;

/**
 * Which counters of one sender were seen: the last 960 exactly, older ones are refused. Use it only
 * after the packet's MAC was checked.
 */
final class ReplayWindow {
    static final long DEPTH = 960;
    private static final int WORDS = 16;

    private long top;
    private final long[] bits = new long[WORDS];

    /** Whether the counter is new; then it counts as seen. */
    boolean accept(long counter) {
        if (counter <= 0 || counter <= top && top - counter >= DEPTH) return false;
        if (counter > top) {
            long steps = Math.min((counter >> 6) - (top >> 6), WORDS);
            for (long i = 1; i <= steps; i++) bits[(int) ((top >> 6) + i) & WORDS - 1] = 0;
            top = counter;
        }
        int word = (int) (counter >> 6) & WORDS - 1;
        long bit = 1L << (counter & 63);
        if ((bits[word] & bit) != 0) return false;
        bits[word] |= bit;
        return true;
    }
}
