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
}
