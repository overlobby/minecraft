package com.overlobby.shared;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Who has played for long in one sitting: they may want the world while its owner is away. */
public final class LongPlay {
    static final long LONG_MS = 20 * 60_000;

    private final Map<UUID, Long> since = new HashMap<>();

    /** Asked again and again with who plays now. The one here longest, once that is long; else null. */
    public Person look(List<Person> playing, long nowMs) {
        since.keySet().removeIf(id -> playing.stream().noneMatch(p -> p.id().equals(id)));
        Person longest = null;
        for (Person p : playing) {
            long from = since.computeIfAbsent(p.id(), id -> nowMs);
            if (nowMs - from >= LONG_MS && (longest == null || from < since.get(longest.id()))) longest = p;
        }
        return longest;
    }

    public void clear() {
        since.clear();
    }
}
