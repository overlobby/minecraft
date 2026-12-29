package com.overlobby.core.impl;

/**
 * What a location may change about how the mod connects (PROTOCOL 2.2). Nothing that players or the host
 * have to trust: a value out of bounds counts as the nearest one within.
 *
 * @param links       connections kept while sharing: 1, or 2 with one to spare
 * @param deadAfterMs a control connection that says nothing for so long is over
 * @param maxPlayers  of the game, at once
 * @param loginBytes  most that the game says before a player is in
 */
record Tuning(int links, int deadAfterMs, int maxPlayers, int loginBytes) {
    /** Until a location said anything. */
    static final Tuning BUILT_IN = new Tuning(1, 5_000, 200, 1 << 20);

    Tuning {
        links = Math.max(1, Math.min(links, 2));
        deadAfterMs = Math.max(3_000, Math.min(deadAfterMs, 15_000));
        maxPlayers = Math.max(8, Math.min(maxPlayers, 500));
        loginBytes = Math.max(256 << 10, Math.min(loginBytes, 2 << 20));
    }

    /** @param key its number in SETTINGS; one this mod does not know changes nothing */
    Tuning with(int key, long value) {
        int v = (int) Math.min(value, Integer.MAX_VALUE);
        return switch (key) {
            case 1 -> new Tuning(v, deadAfterMs, maxPlayers, loginBytes);
            case 2 -> new Tuning(links, v, maxPlayers, loginBytes);
            case 3 -> new Tuning(links, deadAfterMs, v, loginBytes);
            case 4 -> new Tuning(links, deadAfterMs, maxPlayers, v);
            default -> this;
        };
    }
}
