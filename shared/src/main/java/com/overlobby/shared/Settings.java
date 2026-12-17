package com.overlobby.shared;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executor;

/** The few things we remember, in a file people may edit. */
public final class Settings {
    private final Path file;
    private final Executor disk;
    private final boolean server;
    private volatile boolean ask;
    private volatile boolean enabled = true;
    private volatile String location = "";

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

    private void save() {
        List<String> lines = server
                ? List.of(
                        "# false: friends can't join through Overlobby",
                        "enabled=" + enabled,
                        "# Empty: the best one. Or one that \"/overlobby location\" shows.",
                        "location=" + location)
                : List.of("ask=" + ask);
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
