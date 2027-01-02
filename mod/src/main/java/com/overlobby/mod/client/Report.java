package com.overlobby.mod.client;

import com.overlobby.shared.Words;
import java.util.stream.Stream;

/** Where "Report" is offered: only for what we can't explain. A wrong clock or no internet says what to do itself. */
final class Report {
    private Report() {}

    /** Whether this text says that something failed, and not why. */
    static boolean unexplained(String text) {
        return Stream.of("failed", "ended.failed", "problem.none", "save.failing").anyMatch(key -> Words.get(key).equals(text));
    }
}
