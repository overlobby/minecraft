package com.overlobby.shared;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

/** The few things we remember, in a file people may edit. */
public final class Settings {
    /** More than anybody has worlds; the oldest go. */
    private static final int MOST_SUGGESTED = 200;

    private final Path file;
    private final Executor disk;
    private final boolean server;
    private volatile boolean ask;
    private volatile boolean enabled = true;
    private volatile String location = "";
    /** What was suggested once and is not again, the oldest first. */
    private final Set<String> suggested = new LinkedHashSet<>();

    public Settings(Path file, Executor disk, boolean server) {
        this.file = file;
        this.disk = disk;
        this.server = server;
        Properties saved = new Properties();
        if (Files.exists(file)) {
            try (Reader in = Files.newBufferedReader(file)) {
                saved.load(in);
            } catch (IOException | IllegalArgumentException e) {
                // Broken file: the defaults, and the next change writes a good one.
            }
        }
        ask = Boolean.parseBoolean(saved.getProperty("ask", "false").trim());
        enabled = Boolean.parseBoolean(saved.getProperty("enabled", "true").trim());
        location = saved.getProperty("location", "").trim();
        for (String one : saved.getProperty("suggested", "").trim().split(" ")) if (!one.isEmpty()) remember(one);
        if (server && Files.notExists(file)) save();
    }

    public boolean ask() {
        return ask;
    }

    public void ask(boolean on) {
        ask = on;
        save();
    }

    public boolean enabled() {
        return enabled;
    }

    /** A server's forced location. Empty: automatic. */
    public String location() {
        return location;
    }

    public void location(String site) {
        location = site;
        save();
    }

    /** Whether this was suggested before. */
    public synchronized boolean suggested(String what) {
        return suggested.contains(key(what));
    }

    /** Never suggests this again. */
    public synchronized void suggest(String what) {
        if (remember(key(what))) save();
    }

    private boolean remember(String key) {
        boolean added = suggested.add(key);
        if (suggested.size() > MOST_SUGGESTED) suggested.remove(suggested.iterator().next());
        return added;
    }

    /** One word, whatever a world's folder is called. */
    private static String key(String what) {
        return UUID.nameUUIDFromBytes(what.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private synchronized void save() {
        List<String> lines = server
                ? List.of(
                        "# false: friends can't join through Overlobby",
                        "enabled=" + enabled,
                        "# Empty: the best one. Or one that \"/overlobby location\" shows.",
                        "location=" + location)
                : List.of("ask=" + ask, "suggested=" + String.join(" ", suggested));
        disk.execute(() -> {
            try {
                Path next = file.resolveSibling(file.getFileName() + ".new");
                Files.createDirectories(file.getParent());
                Files.write(next, lines);
                Folders.replace(next, file);
            } catch (IOException e) {
                // Not remembered, then. It still holds until the game ends.
            }
        });
    }
}
