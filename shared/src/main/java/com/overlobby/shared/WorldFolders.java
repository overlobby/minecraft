package com.overlobby.shared;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which folder of the game's saves holds which shared world. Kept next to the saves, since each game
 * folder has saves of its own; a world that has none here yet gets a new folder named after it.
 */
public final class WorldFolders {
    static final String FILE = ".overlobby-shared-worlds.properties";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]|conin\\$|conout\\$)");

    private final Path saves;

    public WorldFolders(Path saves) {
        this.saves = saves;
    }

    /** The folder's name in the saves, or empty when this world has none here. */
    public synchronized String folderOf(String world) {
        String name = read().getProperty(world, "");
        return safe(name) && Files.isDirectory(saves.resolve(name), LinkOption.NOFOLLOW_LINKS) ? name : "";
    }

    /** The world's id for a folder of the saves, or empty. */
    public synchronized String worldIn(String folder) {
        for (var e : read().entrySet()) {
            if (folder.equals(e.getValue())) return String.valueOf(e.getKey());
        }
        return "";
    }

    /** Every folder of the saves that holds a shared world, read once. */
    public synchronized Set<String> folders() {
        Set<String> out = new HashSet<>();
        for (Object v : read().values()) out.add(String.valueOf(v));
        return out;
    }

    /** The folder for this world: the one it has here, else a new name after {@code name}. */
    public synchronized String folderFor(String world, String name) throws IOException {
        String had = folderOf(world);
        if (!had.isEmpty()) return had;
        String base = clean(name);
        String next = base;
        // A name this world had before (its folder deleted, or its download cancelled) is its own again.
        for (int i = 2; Files.exists(saves.resolve(next), LinkOption.NOFOLLOW_LINKS) || heldByAnother(next, world); i++) {
            next = base + " (" + i + ")";
        }
        remember(world, next);
        return next;
    }

    /**
     * Whether another world has this folder, in any case: Windows and macOS keep "Island" and "island" in
     * one folder.
     */
    private boolean heldByAnother(String folder, String world) {
        for (var e : read().entrySet()) {
            if (String.valueOf(e.getValue()).equalsIgnoreCase(folder) && !world.equals(e.getKey())) return true;
        }
        return false;
    }

    /** This folder holds this world from now on, such as a world that sharing was turned on for. */
    public synchronized void remember(String world, String folder) throws IOException {
        if (!ID.matcher(world).matches() || !safe(folder)) throw new IOException("not a world or a folder");
        Properties p = read();
        p.setProperty(world, folder);
        StringWriter w = new StringWriter();
        p.store(w, " Which folder holds which of your shared worlds.");
        Files.createDirectories(saves);
        Path next = saves.resolve(FILE + ".new");
        Files.writeString(next, w.toString());
        Folders.replace(next, saves.resolve(FILE));
    }

    private Properties read() {
        Properties p = new Properties();
        Path f = saves.resolve(FILE);
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) return p;
        try (Reader in = Files.newBufferedReader(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            // Unreadable: worlds get folders anew, and the old ones stay where they are.
        }
        return p;
    }

    /** One plain name inside the saves. */
    static boolean safe(String name) {
        return !name.isEmpty() && name.equals(clean(name));
    }

    /** A folder name every system takes, from a world's name. */
    static String clean(String name) {
        StringBuilder b = new StringBuilder();
        for (char c : Words.clean(name, 64).toCharArray()) {
            b.append(c < 0x20 || c == 0x7F || "<>:\"/\\|?*".indexOf(c) >= 0 ? '_' : c);
        }
        String s = b.toString().strip();
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1).strip();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) s = "Shared world";
        int dot = s.indexOf('.');
        if (RESERVED.matcher((dot < 0 ? s : s.substring(0, dot)).strip()).matches()) s = "_" + s;
        // Never the list's own file, nor the one it is written to first.
        return s.toLowerCase(Locale.ROOT).startsWith(FILE.toLowerCase(Locale.ROOT)) ? "_" + s : s;
    }
}
