package com.overlobby.core.impl;

import com.overlobby.core.Worlds;

/**
 * When to force a save, and how saving goes: the world's setting of off or every 1, 2 or 5
 * minutes, spaced out by itself while saves take long; "saved N seconds ago", failing, behind. Time
 * is passed in: {@code now} monotonic ms, {@code wall} Unix ms.
 */
final class SaveClock {
    static final long BEHIND_AFTER = 300_000;
    /** A save that takes more than this part of the gap doubles the gap. */
    private static final int SLOW_PART = 4;
    private static final long LONGEST = 30 * 60_000;

    private long every;
    private long gap;
    private long lastStart = Long.MIN_VALUE / 2;
    private long lastGame = Long.MIN_VALUE / 2;
    private long lastGood;
    /** When this computer last saved, for the status: 0 until its first save of the session. */
    private long lastGoodWall;
    private boolean saving;
    private boolean failing;
    private String reason = "";
    private long size;
    private long limit;

    /** @param now when the lock was taken at the gate's copy: the world counts as saved then, so it is not behind */
    SaveClock(long now) {
        lastGood = now;
    }

    /** The world's {@code forced_save_s}: 0 off, else 60, 120 or 300. */
    void every(long seconds) {
        long e = seconds == 60 || seconds == 120 || seconds == 300 ? seconds * 1000 : 0;
        if (e == every) return;
        every = e;
        gap = e;
    }

    /** The game saved by itself: a forced save waits a whole gap from now. */
    void gameSaved(long now) {
        lastGame = now;
    }

    /** Whether to force a save now. */
    boolean due(long now) {
        return every > 0 && !saving && now - Math.max(lastStart, lastGame) >= gap;
    }

    void started(long now) {
        saving = true;
        lastStart = now;
    }

    /** A save ended; {@code code} empty if it reached the gate. */
    void ended(String code, long now, long wall, long size, long limit) {
        saving = false;
        if (code.isEmpty()) {
            lastGood = now;
            lastGoodWall = wall;
            failing = false;
            reason = "";
        } else {
            failing = true;
            reason = code;
        }
        if (size > 0) this.size = size;
        if (limit > 0) this.limit = limit;
    }

    /** The world is another one than the last save read: that it was too large says nothing any more. */
    void rewound() {
        if (!reason.equals("too_large")) return;
        failing = false;
        reason = "";
    }

    /**
     * How long a forced save stopped the game: its own save and the flush before the scan. Forced saves are
     * spaced out while that takes long, and come back as it gets quick; the upload after does not count, as
     * the game plays on meanwhile.
     */
    void gameTook(long took) {
        if (every <= 0) return;
        if (took * SLOW_PART > gap) gap = Math.min(gap * 2, LONGEST);
        else if (gap > every && took * SLOW_PART * 2 < gap) gap = Math.max(every, gap / 2);
    }

    long gap() {
        return gap;
    }

    boolean saving() {
        return saving;
    }

    Worlds.Save status(long now) {
        long behind = now - lastGood;
        return new Worlds.Save(lastGoodWall, failing, reason, behind > BEHIND_AFTER ? behind / 1000 : 0, size, limit);
    }
}
