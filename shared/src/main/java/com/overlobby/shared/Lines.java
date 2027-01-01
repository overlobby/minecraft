package com.overlobby.shared;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** Text cut into lines that fit. */
public final class Lines {
    /** Japanese has no spaces, and these never begin a line. */
    private static final String NOT_FIRST = "、。，．・：；！？」』）】ーぁぃぅぇぉっゃゅょァィゥェォッャュョ…%)";

    private Lines() {}

    /** @param measure how wide a text is */
    public static List<String> wrap(String text, int width, ToIntFunction<String> measure) {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : text.split(" ")) {
            String next = line.isEmpty() ? word : line + " " + word;
            if (measure.applyAsInt(next) <= width) {
                line = next;
                continue;
            }
            if (!line.isEmpty()) lines.add(line);
            line = word;
            while (measure.applyAsInt(line) > width) {
                int cut = cut(line, width, measure);
                lines.add(line.substring(0, cut));
                line = line.substring(cut);
            }
        }
        if (!line.isEmpty()) lines.add(line);
        return lines;
    }

    /** Where to break a word that is wider than a line; at least 1. */
    private static int cut(String word, int width, ToIntFunction<String> measure) {
        int most = 1;
        while (most < word.length() - 1 && measure.applyAsInt(word.substring(0, most + 1)) <= width) most++;
        for (int at = most; at > 0; at--) if (breaks(word, at)) return at;
        return Character.isHighSurrogate(word.charAt(most - 1)) && word.length() > most ? most + 1 : most;
    }

    private static boolean breaks(String word, int at) {
        char before = word.charAt(at - 1);
        char after = word.charAt(at);
        // Not inside a name or a number in Latin letters.
        return NOT_FIRST.indexOf(after) < 0 && before != '「' && !(before < 0x250 && after < 0x250) && !Character.isLowSurrogate(after);
    }
}
