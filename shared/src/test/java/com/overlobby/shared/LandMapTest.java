package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Dimension;
import com.overlobby.core.QuietLand.Region;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class LandMapTest {
    private static Region region(int x, int z, int state) {
        byte[] s = new byte[1024];
        Arrays.fill(s, (byte) state);
        return new Region(x, z, s, new int[1024], new int[1024], new long[1024]);
    }

    @Test
    void aSmallWorldFillsTheMiddle() {
        LandMap m = LandMap.of(new Dimension("", List.of(region(-1, 0, QuietLand.GOES))), 120);
        assertEquals(32, m.strips().size());
        assertEquals(new LandMap.Strip(12, 12, 96, 3, false), m.strips().get(0));
    }

    @Test
    void aHomeInALargeWorldIsStillSeen() {
        Region home = region(0, 0, QuietLand.GOES);
        home.state()[33] = QuietLand.STAYS;
        LandMap m = LandMap.of(new Dimension("", List.of(home, region(50_000, -50_000, QuietLand.GOES))), 120);
        assertTrue(m.strips().stream().anyMatch(LandMap.Strip::stays));
        for (LandMap.Strip s : m.strips()) {
            assertTrue(s.x() >= 0 && s.y() >= 0 && s.x() + s.width() <= 120 && s.y() + s.height() <= 120, s.toString());
        }
    }

    @Test
    void nothingIsAnEmptyMap() {
        assertEquals(List.of(), LandMap.of(new Dimension("", List.of(region(0, 0, QuietLand.NONE))), 120).strips());
    }
}
