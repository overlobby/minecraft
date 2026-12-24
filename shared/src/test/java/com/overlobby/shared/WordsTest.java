package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import java.util.List;
import org.junit.jupiter.api.Test;

class WordsTest {
    @Test
    void textFromOutsideStaysOnOneLineAndPlain() {
        assertEquals("abcdef", Words.clean("a\nb\rc d e§‮f", 20));
        assertEquals("abc", Words.clean("abcdef", 3));
        assertEquals("", Words.clean(null, 3));
    }

    @Test
    void sizesAsTheWebsiteShowsThem() {
        assertEquals("740 MB", Words.size(740L << 20));
        assertEquals("2 GB", Words.size(2L << 30));
        assertEquals("1.5 GB", Words.size(3L << 29));
        assertEquals("20 GB", Words.size(20L << 30));
    }

    @Test
    void remindsAGuestInTheLastTwoDays() {
        assertEquals("", Words.endsSoon(guest(7 * 86_400), 1000));
        assertEquals("", Words.endsSoon(guest(2 * 86_400 + 1), 1000));
        assertEquals("This address ends in 2 days.", Words.endsSoon(guest(2 * 86_400), 1000));
        assertEquals("This address ends in 1 day.", Words.endsSoon(guest(86_400), 1000));
        assertEquals("This address ends today.", Words.endsSoon(guest(60), 1000));
        assertEquals("", Words.endsSoon(guest(-1000), 1000), "signed in");
    }

    private static State guest(long left) {
        return new State(Phase.OPEN, Problem.NONE, "cozy-otter-4821.example.com", 1000 + left, "", List.of(), "", List.of(), "");
    }
}
