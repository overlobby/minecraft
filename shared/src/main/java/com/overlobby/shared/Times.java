package com.overlobby.shared;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Times and ages as words. */
public final class Times {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private Times() {}

    /** A length of time, rounded down: "20 seconds", "a minute", "40 minutes", "2 hours". */
    public static String span(long seconds) {
        long s = Math.max(0, seconds);
        if (s < 60) return Words.get(s == 1 ? "time.second" : "time.seconds", s);
        if (s < 120) return Words.get("time.minute");
        if (s < 3600) return Words.get("time.minutes", s / 60);
        if (s < 7200) return Words.get("time.hour");
        if (s < 86_400) return Words.get("time.hours", s / 3600);
        if (s < 172_800) return Words.get("time.day");
        return Words.get("time.days", s / 86_400);
    }

    /** "Saved 20 seconds ago"; empty when nothing was saved yet. */
    public static String saved(long savedAtMs, long nowMs) {
        if (savedAtMs <= 0) return "";
        long s = (nowMs - savedAtMs) / 1000;
        return s < 5 ? Words.get("save.now") : Words.get("save.ago", span(s));
    }

    /** "14:31" today, else "17 Dec 14:31", on this computer's clock; "?" for a time out of range. */
    public static String clock(long unixSeconds, long nowMs, ZoneId zone) {
        try {
            ZonedDateTime at = Instant.ofEpochSecond(unixSeconds).atZone(zone);
            LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
            return at.format(at.toLocalDate().equals(today) ? CLOCK : DateTimeFormatter.ofPattern(Words.get("time.date"), Words.locale()));
        } catch (DateTimeException | ArithmeticException e) {
            return Words.get("time.unknown");
        }
    }

    /** "17 Dec". */
    public static String day(LocalDate day) {
        return day.format(DateTimeFormatter.ofPattern(Words.get("time.date").replace(" HH:mm", ""), Words.locale()));
    }

    public static String clock(long unixSeconds) {
        return clock(unixSeconds, System.currentTimeMillis(), ZoneId.systemDefault());
    }

    /** "Anna's last 40 minutes weren't saved."; without a name, "The last host's ...". Rounded down, as {@link #span}. */
    public static String lost(String name, long seconds) {
        String n = name.isEmpty() ? ".nobody" : "";
        if (seconds < 0) return Words.get("lost.unknown" + n, name);
        long s = seconds;
        if (s < 120) return Words.get("lost.minute" + n, name);
        if (s < 3600) return Words.get("lost.minutes" + n, name, s / 60);
        if (s < 7200) return Words.get("lost.hour" + n, name);
        if (s < 86_400) return Words.get("lost.hours" + n, name, s / 3600);
        if (s < 172_800) return Words.get("lost.day" + n, name);
        return Words.get("lost.days" + n, name, s / 86_400);
    }
}
