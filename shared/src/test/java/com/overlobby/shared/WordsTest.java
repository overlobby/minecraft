package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

    @Test
    void speaksTheLanguageOfTheGame() {
        try {
            Words.language("de_at");
            assertEquals("Fertig", Words.get("friends.done"));
            assertEquals("1,5 GB", Words.size(3L << 29));
            assertEquals("Vor einer Minute gespeichert", Times.saved(1, 61_001));
            assertEquals("El anfitrión cerró el mundo.", Words.in("es_mx", "closing.quit"), "a player's own");
            assertEquals("The host closed the world.", Words.in("../x", "closing.quit"), "one we don't have");
            assertEquals("Der Host hat die Welt geschlossen.", Words.in("", "closing.quit"), "not known: the host's");
            Words.language("tlh_aa");
            assertEquals("Done", Words.get("friends.done"));
        } finally {
            Words.language("en_us");
        }
    }

    /** A wrong placeholder would end the game where its text is shown. */
    @Test
    void everyLanguageHasEveryTextWithTheSamePlaces() {
        Properties english = Words.load("en_us");
        for (String file : Words.FILES.values()) {
            Properties words = Words.load(file);
            for (String key : words.stringPropertyNames()) assertNotNull(english.getProperty(key), file + ": " + key);
            for (String key : english.stringPropertyNames()) {
                String text = words.getProperty(key);
                if (text == null) {
                    assertTrue(key.matches("(server|map)\\..*|refuse\\.(accounts\\.server|address|proxy)"), file + " lacks " + key);
                    continue;
                }
                assertEquals(places(english.getProperty(key)), places(text), file + ": " + key);
                assertFalse(text.isBlank() || !text.equals(text.strip()) || text.contains("\u2014"), file + ": " + key);
            }
            assertTrue(words.getProperty("time.date").endsWith(" HH:mm"), "Times.day takes the time off");
            DateTimeFormatter.ofPattern(words.getProperty("time.date"));
        }
    }

    /** "1s", "2d": which value goes where, whatever their order. */
    private static Set<String> places(String text) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("%(?:(\\d)\\$)?([a-z%])").matcher(text);
        int next = 1;
        while (m.find()) if (!m.group(2).equals("%")) out.add((m.group(1) == null ? "" + next++ : m.group(1)) + m.group(2));
        assertEquals(text.replace("%%", "").chars().filter(c -> c == '%').count(), out.size(), text);
        return out;
    }

    @Test
    void breaksLinesWithoutSpacesToo() {
        ToIntFunction<String> wide = text -> text.length();
        assertEquals(List.of("one two", "three"), Lines.wrap("one two three", 8, wide));
        assertEquals(List.of("ホストが", "ワールドを", "閉じまし", "た。"), Lines.wrap("ホストがワールドを閉じました。", 5, wide));
        assertEquals(List.of("今は", "Minecraft", "です"), Lines.wrap("今はMinecraftです", 9, wide), "a name stays whole");
        assertEquals(List.of("abcd", "efg"), Lines.wrap("abcdefg", 4, wide));
    }

    @Test
    void anInviteSaysBothWaysToJoin() {
        assertEquals("""
                Join my Minecraft world: https://join.example.net/a
                Or add this under Multiplayer, in Minecraft Java 1.21.4:
                a.play.example.net""", Invite.message("https://join.example.net/a", "a.play.example.net", "1.21.4"));
        assertEquals("Join my Minecraft world: https://overlobby.com/join/a", Invite.message("https://overlobby.com/join/a", "a.play.example.net", "1.21.4"));
        assertEquals("", Invite.message("", "a.play.example.net", "1.21.4"));
    }

    private static State guest(long left) {
        return new State(Phase.OPEN, Problem.NONE, "cozy-otter-4821.example.com", 1000 + left, "", List.of(), "", List.of(), "");
    }
}
