package com.overlobby.shared;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Friends who tried to join and did not get in, for a host who would otherwise see nothing. Their own game
 * tells them little or nothing about it. Only the last one is kept.
 */
public final class Tries {
    /** One note at a time: people try again and again. */
    static final long QUIET_MS = 10_000;
    static final long SAME_MS = 60_000;
    static final long KEPT_MS = 10 * 60_000;

    /** What kept them out. */
    public enum Why {
        /** They left before Minecraft confirmed their account: their game does that when it can't. */
        ACCOUNT("tried.account"),
        /** They play another version of Minecraft. */
        VERSION("tried.version"),
        /** They left, or were sent away, while the games compared their mods. */
        MODS("tried.mods");

        private final String words;

        Why(String words) {
            this.words = words;
        }
    }

    /** @param name empty when not known */
    public record Try(String name, Why why) {
        public String title() {
            return name.isEmpty() ? Words.get("tried.friend") : Words.get("tried", name);
        }

        /** What to do about it. */
        public String line(String gameVersion) {
            return why == Why.VERSION ? Words.get(why.words, gameVersion) : Words.get(why.words);
        }
    }

    private final LongSupplier clock;
    private Try last;
    private long at;
    private Try told;
    private long toldAt;
    private boolean fresh;

    public Tries(LongSupplier clock) {
        this.clock = clock;
    }

    /** @param name as their game gave it, or null */
    public synchronized void failed(String name, Why why) {
        last = new Try(Words.clean(name, 16), why);
        at = clock.getAsLong();
        fresh = true;
    }

    /** Somebody is in, so the way works. */
    public synchronized void clear() {
        last = null;
        fresh = false;
    }

    /** For the Friends page; null when nobody failed lately. */
    public synchronized Try last() {
        if (last != null && clock.getAsLong() - at >= KEPT_MS) clear();
        return last;
    }

    /** What to tell the host now, once; null when there is nothing new. */
    public synchronized Try news() {
        if (!fresh) return null;
        fresh = false;
        long now = clock.getAsLong();
        if (told != null && now - toldAt < (Objects.equals(told, last) ? SAME_MS : QUIET_MS)) return null;
        told = last;
        toldAt = now;
        return last;
    }
}
