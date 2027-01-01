package com.overlobby.shared;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every text we show, in the language of the game on this computer; a server speaks English. Not
 * Minecraft's own language files: friends without the mod read our texts too, each in the language
 * their game told ours ({@link #in}).
 */
public final class Words {
    private static final String DEFAULT = "en_us";
    /** Our files, by what Minecraft's codes of a language and its regions begin with: es_mx reads es_es. */
    static final Map<String, String> FILES = Map.of("en", DEFAULT, "de", "de_de", "es", "es_es", "fr", "fr_fr",
            "ja", "ja_jp", "ko", "ko_kr", "pl", "pl_pl", "pt", "pt_br");
    private static final Map<String, Properties> LOADED = new ConcurrentHashMap<>();
    private static final Properties ENGLISH = file(DEFAULT);

    private static volatile String language = DEFAULT;
    private static volatile Properties current = ENGLISH;

    private Words() {}

    /** The language the game on this computer is set to, as Minecraft writes it: {@code pt_br}. English if we don't have it. Cheap when it is the same. */
    public static void language(String code) {
        if (code.equals(language)) return;
        language = code;
        current = file(fileOf(code));
    }

    public static String language() {
        return language;
    }

    /** For dates. */
    public static Locale locale() {
        return current == ENGLISH ? Locale.ROOT : Locale.forLanguageTag(fileOf(language).substring(0, 2));
    }

    public static String get(String key, Object... values) {
        return fill(current, key, values);
    }

    /**
     * For somebody else, in their language, which is from outside: English if we don't have it, and this
     * computer's while it is not known (null or empty).
     */
    public static String in(String code, String key, Object... values) {
        return fill(code == null || code.isEmpty() ? current : file(fileOf(code)), key, values);
    }

    private static String fileOf(String code) {
        return FILES.getOrDefault(code.split("_", 2)[0].toLowerCase(Locale.ROOT), DEFAULT);
    }

    private static Properties file(String name) {
        return LOADED.computeIfAbsent(name, Words::load);
    }

    private static String fill(Properties words, String key, Object... values) {
        String text = words.getProperty(key, ENGLISH.getProperty(key));
        if (text == null) return key;
        return values.length == 0 ? text : String.format(Locale.ROOT, text, values);
    }

    /** Text from outside: plain, on one line, and no longer than this. */
    public static String clean(String text, int max) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length() && out.length() < max; i++) {
            char c = text.charAt(i);
            // § starts Minecraft's colours. Format characters can turn text around, and the two
            // Unicode line breaks would start a new line in a log or a file.
            int type = Character.getType(c);
            if (c != '§' && !Character.isISOControl(c) && type != Character.FORMAT
                    && type != Character.LINE_SEPARATOR && type != Character.PARAGRAPH_SEPARATOR) {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** A size in binary units, as the website shows it: "740 MB", "1.5 GB", "20 GB". */
    public static String size(long bytes) {
        long b = Math.max(0, bytes);
        if (b < 1L << 30) return get("size.mb", Math.max(1, Math.round(b / (double) (1L << 20))));
        double gb = b / (double) (1L << 30);
        long tenths = Math.round(gb * 10);
        String shown = gb >= 10 || tenths % 10 == 0 ? String.valueOf(Math.round(gb)) : tenths / 10 + get("size.point") + tenths % 10;
        return get("size.gb", shown);
    }

    /** The one status line. */
    public static String status(State state) {
        return switch (state.phase()) {
            case CLOSED -> get("status.closed");
            case STARTING -> get(state.address().isEmpty() ? "status.address" : "status.connecting");
            case OPEN -> get("status.open");
            case SIGN_IN -> get(state.address().isEmpty() ? "status.sign_in" : "status.ended");
            case PROBLEM -> get("problem." + state.problem().name().toLowerCase(Locale.ROOT));
        };
    }

    /** How long a guest address lasts, or empty when it has no end. */
    public static String daysLeft(State state, long nowSeconds) {
        if (state.guestUntil() == 0 || state.phase() == Phase.SIGN_IN) return "";
        long left = state.guestUntil() - nowSeconds;
        if (left <= 0) return "";
        if (left < 86_400) return get("guest.today");
        // To the nearest: one made a minute ago has 7 days.
        long days = (left + 43_200) / 86_400;
        return days == 1 ? get("guest.day") : get("guest.days", days);
    }

    /** How long a guest address lasts, once that is two days or less; else empty. */
    public static String endsSoon(State state, long nowSeconds) {
        return state.guestUntil() - nowSeconds > 2 * 86_400 ? "" : daysLeft(state, nowSeconds);
    }

    static Properties load(String name) {
        Properties words = new Properties();
        try (InputStream in = Words.class.getResourceAsStream(name + ".properties")) {
            if (in != null) words.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            // The keys are shown instead.
        }
        return words;
    }
}
