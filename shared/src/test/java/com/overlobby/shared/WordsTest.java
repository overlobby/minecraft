package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
