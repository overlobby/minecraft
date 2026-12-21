package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Worlds.Save;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TimesTest {
    private static final long NOW_MS = 1_800_000_000_000L;

    @Test
    void aTimeOutOfRangeIsUnknown() {
        assertEquals(Words.get("time.unknown"), Times.clock(Long.MAX_VALUE, NOW_MS, ZoneOffset.UTC));
        assertEquals("08:00", Times.clock(NOW_MS / 1000, NOW_MS, ZoneOffset.UTC));
    }

    @Test
    void lostWithoutANameSaysTheLastHost() {
        assertEquals("The last host’s last 40 minutes weren’t saved.", Times.lost("", 40 * 60));
        assertEquals("Anna’s last 40 minutes weren’t saved.", Times.lost("Anna", 40 * 60));
        assertEquals("We don’t know how much of the last host’s game was saved.", Times.lost("", -1));
        assertEquals("The last host’s last 3 days weren’t saved.", Times.lost("", 3 * 86_400));
    }

    @Test
    void oneOfAnythingLostIsSingular() {
        assertEquals("Anna’s last minute or so wasn’t saved.", Times.lost("Anna", 90));
        assertEquals("Anna’s last 2 minutes weren’t saved.", Times.lost("Anna", 120));
        assertEquals("Anna’s last hour wasn’t saved.", Times.lost("Anna", 3600));
        assertEquals("Anna’s last 2 hours weren’t saved.", Times.lost("Anna", 7200));
        assertEquals("Anna’s last day wasn’t saved.", Times.lost("Anna", 30 * 3600));
        assertEquals("The last host’s last day wasn’t saved.", Times.lost("", 30 * 3600));
        assertEquals("Anna’s last 2 days weren’t saved.", Times.lost("Anna", 2 * 86_400));
    }

    @Test
    void theHostIsWarnedFromNinetyPercentOfTheLimit() {
        long gb = 1L << 30;
        assertFalse(SaveLines.nearLimit(new Save(0, false, "", 0, gb, 0)));
        assertFalse(SaveLines.nearLimit(new Save(0, false, "", 0, 2 * gb, 3 * gb)));
        assertTrue(SaveLines.nearLimit(new Save(0, false, "", 0, 3 * gb - 3 * gb / 10, 3 * gb)));
        assertTrue(SaveLines.nearLimit(new Save(0, false, "", 0, 3 * gb, 3 * gb)));
        // Over it, saving fails and says so itself.
        assertFalse(SaveLines.nearLimit(new Save(0, false, "", 0, 3 * gb + 1, 3 * gb)));
        assertEquals("This world uses 2.8 GB of its 3 GB. Make it smaller, or saving stops.",
                SaveLines.nearLimitLine(new Save(0, false, "", 0, 3 * gb - gb / 5, 3 * gb)));
    }
}
