package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Whether the last game that was online closed. It leaves a mark while it is, so one that is still there is of a
 * game that was killed or crashed, or whose computer went off.
 */
final class LastRun {
    /** In LAST_RUN (PROTOCOL 2); 0 is not sent. */
    static final int CLOSED = 0;
    static final int KILLED = 1;
    static final int CRASHED = 2;
    static final int CRASHED_IN_MOD = 3;

    private static final String MARK = "running";
    /** The name of the crash report the person was asked about last. */
    private static final String ASKED = "asked";
    private static final int MAX_MARK = 4_096;
    /** The error comes first in a report. */
    private static final int MAX_REPORT = 64 * 1024;

    private LastRun() {}

    /** Leaves the mark of this game, which runs in folder {@code game}. Returns how the last one ended. */
    static int begin(PrivateFiles files, Path game) throws IOException {
        int last = CLOSED;
        Path mark = files.path(MARK);
        if (Files.exists(mark)) {
            last = KILLED;
            try {
                byte[] b = files.read(MARK, MAX_MARK);
                if (b != null) last = ended(Path.of(new String(b, StandardCharsets.UTF_8)), Files.getLastModifiedTime(mark).toMillis());
            } catch (IOException | InvalidPathException e) {
                // It didn't close, and no more is known.
            }
        }
        files.write(MARK, game.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8));
        return last;
    }

    /** The crash report that {@link #CRASHED_IN_MOD} is about, before {@link #begin}: each once, else null. */
    static Path newCrash(PrivateFiles files) throws IOException {
        byte[] mark = files.read(MARK, MAX_MARK);
        if (mark == null) return null;
        Path game;
        try {
            game = Path.of(new String(mark, StandardCharsets.UTF_8));
        } catch (InvalidPathException e) {
            return null;
        }
        for (Path p : crashes(game, Files.getLastModifiedTime(files.path(MARK)).toMillis())) {
            if (!throughUs(p)) continue;
            byte[] name = p.getFileName().toString().getBytes(StandardCharsets.UTF_8);
            if (Arrays.equals(name, files.read(ASKED, MAX_MARK))) return null;
            files.write(ASKED, name);
            return p;
        }
        return null;
    }

    private static List<Path> crashes(Path game, long since) {
        return newer(game.resolve("crash-reports"), "crash-*.txt", since);
    }

    static void closed(PrivateFiles files) {
        try {
            Files.deleteIfExists(files.path(MARK));
        } catch (IOException e) {
            // Counts as killed at the next start.
        }
    }

    private static int ended(Path game, long since) {
        int how = KILLED;
        for (Path p : crashes(game, since)) {
            if (throughUs(p)) return CRASHED_IN_MOD;
            how = CRASHED;
        }
        // Java itself crashed: most often the graphics driver.
        return newer(game, "hs_err_pid*.log", since).isEmpty() ? how : CRASHED;
    }

    private static List<Path> newer(Path folder, String name, long since) {
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(folder)) return found;
        try (DirectoryStream<Path> all = Files.newDirectoryStream(folder, name)) {
            for (Path p : all) if (Files.isRegularFile(p) && Files.getLastModifiedTime(p).toMillis() >= since) found.add(p);
        } catch (IOException | DirectoryIteratorException e) {
            // What was found counts.
        }
        return found;
    }

    /** Whether the error passed through our code. Every report names this mod further down, in the list of mods. */
    private static boolean throughUs(Path report) {
        try (InputStream in = Files.newInputStream(report)) {
            String start = new String(in.readNBytes(MAX_REPORT), StandardCharsets.UTF_8);
            for (String line : (Iterable<String>) start.lines()::iterator) {
                if (line.startsWith("A detailed walkthrough")) return false;
                // What we add to the game's own classes has overlobby$ in its name.
                if (line.strip().startsWith("at ") && (line.contains("com.overlobby.") || line.contains("overlobby$"))) return true;
            }
        } catch (IOException e) {
            // A crash all the same.
        }
        return false;
    }
}
