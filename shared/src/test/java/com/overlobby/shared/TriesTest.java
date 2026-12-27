package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.overlobby.shared.Tries.Why;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TriesTest {
    private final AtomicLong now = new AtomicLong();
    private final Tries tries = new Tries(now::get);

    @Test
    void tellsOnceThoughTheyTryAgainAndAgain() {
        for (int i = 0; i < 20; i++) {
            tries.failed("mossy_kay", Why.ACCOUNT);
            if (i == 0) assertEquals("mossy_kay couldn’t join", tries.news().title());
            else assertNull(tries.news());
            now.addAndGet(2_000);
        }
        now.addAndGet(Tries.SAME_MS);
        assertNull(tries.news());
        tries.failed("mossy_kay", Why.ACCOUNT);
        assertNotNull(tries.news());
    }

    @Test
    void tellsOfSomebodyElseSoonerButNotAtOnce() {
        tries.failed("mossy_kay", Why.ACCOUNT);
        assertNotNull(tries.news());
        tries.failed("cara", Why.MODS);
        assertNull(tries.news());
        assertEquals("cara", tries.last().name());
        now.addAndGet(Tries.QUIET_MS);
        tries.failed("cara", Why.MODS);
        assertNotNull(tries.news());
    }

    @Test
    void forgetsWhenSomebodyIsInOrAfterAWhile() {
        tries.failed("mossy_kay", Why.MODS);
        tries.clear();
        assertNull(tries.news());
        assertNull(tries.last());
        tries.failed("mossy_kay", Why.MODS);
        now.addAndGet(Tries.KEPT_MS);
        assertNull(tries.last());
    }

    @Test
    void namesComeFromOutside() {
        tries.failed("§cred\nname that is far too long", Why.VERSION);
        assertEquals("credname that is", tries.last().name());
        assertEquals("They need Minecraft 26.4.", tries.last().line("26.4"));
        tries.failed(null, Why.VERSION);
        assertEquals("A friend couldn’t join", tries.last().title());
    }
}
