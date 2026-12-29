package com.overlobby.shared;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A player's own waypoints of one shared world. Xaero's Minimap keeps them by the save's folder for who
 * hosts and by the address for who joins, so they would seem gone each time the world changes hands. Kept
 * here next to the saves, and brought to wherever the world is played next.
 *
 * <p>A place is one of the minimap's files: folder, dimension, name. What each place had when it was last
 * seen tells a waypoint that is new there from one deleted elsewhere since. One missing from a place is
 * never taken as deleted: the minimap drops a save's waypoints with the save. Worlds may have one address by
 * turns, so what another world left in a place is not this one's.
 */
public final class Waypoints {
    private static final String FILE = ".overlobby-waypoints-";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    private static final String LINE = "waypoint:";
    private static final long MAX_BYTES = 4L << 20;

    private final Path saves;
    private final Path file;
    /** By dimension. */
    private final Map<String, List<String>> now = new TreeMap<>();
    /** By place. */
    private final Map<String, List<String>> seen = new TreeMap<>();

    /** @throws IOException it can't be read: then nothing may be brought anywhere, nor written over it */
    public Waypoints(Path saves, String world) throws IOException {
        if (!ID.matcher(world).matches()) throw new IOException("not a world");
        this.saves = saves;
        file = saves.resolve(FILE + world + ".txt");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
        for (String line : lines(file)) {
            String[] parts = line.split("\t", 3);
            if (parts.length < 2) continue;
            Map<String, List<String>> to = parts[0].equals("now") ? now : seen;
            List<String> list = to.computeIfAbsent(parts[1], k -> new ArrayList<>());
            if (parts.length == 3 && parts[2].startsWith(LINE)) list.add(parts[2]);
        }
    }

    /** The place a file of the minimap is. */
    public static String place(Path minimapFile) {
        return minimapFile.getParent().getParent().getFileName() + "/" + dimension(minimapFile) + "/" + minimapFile.getFileName();
    }

    private static String dimension(Path minimapFile) {
        return minimapFile.getParent().getFileName().toString();
    }

    /** The minimap's folder for a world of this computer. */
    public static String folderOfSave(String save) {
        return save.replace("_", "%us%").replace("[", "%lb%").replace("]", "%rb%");
    }

    /** The minimap's folder for a server at this address; the port doesn't count. */
    public static String folderOfAddress(String address) {
        int port = address.indexOf(':');
        String host = port < 0 ? address : address.substring(0, port);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return "Multiplayer_" + host.replace("_", "%us%");
    }

    /** The waypoints in a file of the minimap. */
    public static List<String> read(Path minimapFile) throws IOException {
        return lines(minimapFile).stream().filter(l -> l.startsWith(LINE)).toList();
    }

    /**
     * What the place should have, now that the world is played there.
     *
     * @param here  what it has
     * @param other the minimap's folder for the same world the other way (hosted or joined), or empty: read
     *              the first time only, for the waypoints from before this was kept
     */
    public List<String> arrive(Path minimapFile, List<String> here, String other) throws IOException {
        String dimension = dimension(minimapFile);
        List<String> kept = now.get(dimension);
        Path from = null;
        if (kept == null && !other.isEmpty()) {
            from = only(minimapFile.getParent().getParent().resolveSibling(other).resolve(dimension));
            if (from != null) kept = read(from);
        }
        List<String> before = seen.get(place(minimapFile));
        Map<String, String> out = new LinkedHashMap<>();
        if (kept != null) for (String l : kept) out.put(key(l), l);
        Set<String> others = ofOthers(place(minimapFile));
        // The minimap has one latest death in a set.
        Set<String> deaths = new HashSet<>();
        if (kept != null) for (String l : kept) if (isDeath(l)) deaths.add(set(l));
        for (String l : here) {
            if (others.contains(l)) continue;
            if (before != null) {
                if (!before.contains(l)) out.put(key(l), l);
            } else if (!isDeath(l) || !deaths.contains(set(l))) {
                out.putIfAbsent(key(l), l);
            }
        }
        List<String> result = List.copyOf(out.values());
        if (from != null) {
            seen.put(place(from), kept);
            now.put(dimension, result);
            save();
        }
        return result;
    }

    /** What the place has while the world is played there, or as it was left. */
    public void stay(Path minimapFile, List<String> here) throws IOException {
        List<String> copy = List.copyOf(here);
        boolean same = copy.equals(now.put(dimension(minimapFile), copy));
        if (copy.equals(seen.put(place(minimapFile), copy)) && same) return;
        save();
    }

    /** What this person's other worlds had in this place. */
    private Set<String> ofOthers(String place) throws IOException {
        Set<String> out = new HashSet<>();
        try (Stream<Path> files = Files.list(saves)) {
            for (Path f : files.toList()) {
                String name = f.getFileName().toString();
                if (f.equals(file) || !name.startsWith(FILE) || !name.endsWith(".txt")) continue;
                String start = "seen\t" + place + "\t";
                for (String l : lines(f)) if (l.startsWith(start)) out.add(l.substring(start.length()));
            }
        }
        return out;
    }

    private static boolean isDeath(String line) {
        String[] p = line.split(":", -1);
        return p.length > 9 && p[8].equals("1");
    }

    private static String set(String line) {
        return line.split(":", -1)[9];
    }

    /** Set, name and position: the same waypoint, whatever its colour. */
    private static String key(String line) {
        String[] p = line.split(":", -1);
        return p.length < 10 ? line : String.join(":", p[9], p[1], p[3], p[4], p[5]);
    }

    /** The only file in this folder with waypoints; null: none, or nothing says which is the world's. */
    private static Path only(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return null;
        Path found = null;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".txt")).toList()) {
                if (read(f).isEmpty()) continue;
                if (found != null) return null;
                found = f;
            }
        }
        return found;
    }

    private static List<String> lines(Path f) throws IOException {
        if (Files.size(f) > MAX_BYTES) throw new IOException("too large");
        return Files.readAllLines(f);
    }

    private void save() throws IOException {
        List<String> out = new ArrayList<>();
        add(out, "now", now);
        add(out, "seen", seen);
        Path next = file.resolveSibling(file.getFileName() + ".new");
        Files.write(next, out);
        Folders.replace(next, file);
    }

    private static void add(List<String> out, String kind, Map<String, List<String>> all) {
        all.forEach((where, list) -> {
            // Also when it has none: an empty place was seen too.
            out.add(kind + "\t" + where);
            for (String l : list) out.add(kind + "\t" + where + "\t" + l);
        });
    }
}
