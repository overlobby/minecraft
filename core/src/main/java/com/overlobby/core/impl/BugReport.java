package com.overlobby.core.impl;

import com.overlobby.core.Overlobby.Report;
import com.overlobby.core.Overlobby.State;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What is sent when the person presses Send on a bug report (PROTOCOL 6). The form and the README say what
 * that is: change them together. Every part is bounded, as the API takes at most 1 MiB.
 */
final class BugReport {
    private static final int MAX_LOG = 64 * 1024;
    private static final int MAX_CRASH = 192 * 1024;
    private static final int MAX_MODS = 1_000;
    private static final int MAX_PAGE = 200;

    /** The user's folder has their name in it. */
    private static final Pattern HOME = Pattern.compile("(?i)([\\\\/](?:users|home)[\\\\/])[^\\\\/\r\n\"':;]+");
    /** As Java writes the address of a connection. */
    private static final Pattern ADDRESS = Pattern.compile("/(?:\\d{1,3}(?:\\.\\d{1,3}){3}|\\[?[0-9a-fA-F]{0,4}(?::[0-9a-fA-F]{0,4}){2,7}(?:%\\w+)?\\]?)(?::\\d+)?(?![\\w.])");
    /** A player's account, in the names of their files. */
    private static final Pattern PLAYER = Pattern.compile("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b");
    /** A launcher's sign-in, should another mod have put the command line into the report. */
    private static final Pattern TOKEN = Pattern.compile("(?i)(token[\"']?[ =:,]+)\\S+|eyJ[\\w-]{10,}[\\w.-]*");

    private BugReport() {}

    /** Reads the crash report, so never on the {@link Loop}. */
    static Map<String, Object> body(Report r, Api.Self self, byte[] publicKey, State state) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("minecraft", self.minecraftVersion());
        data.put("loader", self.loader());
        data.put("java", System.getProperty("java.version", ""));
        data.put("phase", state.phase().name());
        data.put("problem", state.problem().name());
        data.put("mods", r.mods().stream().limit(MAX_MODS).map(m -> Text.clean(m, 130)).toList());
        List<Object> logs = new ArrayList<>();
        logs.add(Map.of("name", "overlobby.log", "text", last(clean(String.join("\n", r.log())), MAX_LOG)));
        if (r.crash() != null) logs.add(Map.of("name", "crash-report.txt", "text", read(r.crash())));
        String page = cut(Text.clean(r.page(), MAX_PAGE), MAX_PAGE);
        String typed = cut(r.message().strip(), Report.MAX_MESSAGE);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("public_key", Base64.getEncoder().encodeToString(publicKey));
        m.put("agent_version", cut("Minecraft mod " + self.modVersion(), 32));
        m.put("os", cut(self.os() + " " + System.getProperty("os.version", "") + ", Minecraft " + self.minecraftVersion() + ", " + self.loader(), 128));
        m.put("page", page);
        m.put("message", typed.isEmpty() ? "No message. " + page : typed);
        m.put("data", data);
        m.put("logs", logs);
        return m;
    }

    /** The error stands first, so the start is what is kept. */
    private static String read(Path crash) {
        try (InputStream in = Files.newInputStream(crash)) {
            return clean(new String(in.readNBytes(MAX_CRASH), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return "It can't be read (" + e.getClass().getSimpleName() + ").";
        }
    }

    static String clean(String s) {
        String home = System.getProperty("user.home", "");
        // Also where it is not below a folder of users. A short one, such as "/", would hit anything.
        if (home.length() > 3) s = s.replace(home, "~");
        s = HOME.matcher(s).replaceAll("$1~");
        s = ADDRESS.matcher(s).replaceAll("/address");
        s = PLAYER.matcher(s).replaceAll("player");
        s = TOKEN.matcher(s).replaceAll("$1...");
        // JSON makes six bytes of each of these.
        return s.replaceAll("[\\x00-\\x08\\x0B-\\x1F\\x7F]", "");
    }

    private static String last(String s, int max) {
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
