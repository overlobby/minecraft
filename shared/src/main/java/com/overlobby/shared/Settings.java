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
    private static final int MOST_REMEMBERED = 200;

    private final Path file;
    private final Executor disk;
    private final boolean server;
    private volatile boolean ask;
    private volatile boolean enabled = true;
    private volatile boolean tipSeen;
    private volatile String location = "";
    /** Worlds that go online as they are opened, the oldest first. */
    private final Set<String> online = new LinkedHashSet<>();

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
        tipSeen = Boolean.parseBoolean(saved.getProperty("tip_seen", "false").trim());
        for (String one : saved.getProperty("online", "").trim().split(" ")) if (!one.isEmpty()) remember(online, one);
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

    /** Whether the host was told where to find Friends, which happens once. */
    public boolean tipSeen() {
        return tipSeen;
    }

    public void sawTip() {
        if (tipSeen) return;
        tipSeen = true;
        save();
    }

    /** Whether this world goes online as it is opened. */
    public synchronized boolean online(String world) {
        return online.contains(key(world));
    }

    public synchronized void online(String world, boolean on) {
        if (on ? remember(online, key(world)) : online.remove(key(world))) save();
    }

    private static boolean remember(Set<String> in, String key) {
        boolean added = in.add(key);
        if (in.size() > MOST_REMEMBERED) in.remove(in.iterator().next());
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
                : List.of("ask=" + ask, "online=" + String.join(" ", online), "tip_seen=" + tipSeen);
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
