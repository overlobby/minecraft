package com.overlobby.shared;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * A shared world this computer has no copy of yet, as a folder of the saves: a level.dat that names it, so
 * that the game's own list shows it, and a mark that says it is only that. Opening it fetches the world
 * into its place; the placeholder is taken away first, so it is never mistaken for a world played here.
 */
public final class WorldPlaceholder {
    static final String MARK = ".overlobby-placeholder";
    static final String LEVEL = "level.dat";
    /** The game's format of a world's folder (anvil), as every version here reads it. */
    private static final int ANVIL = 19133;
    /** What the game may add to the folder by only listing it. */
    private static final Set<String> OURS = Set.of(MARK, LEVEL, "session.lock");

    private WorldPlaceholder() {}

    /**
     * Makes it, unless the folder holds anything already.
     *
     * @param lastPlayedMs when the world was last saved, for the list's order; 0: now
     * @param dataVersion  the game's own data version, so that it reads the file without converting it
     */
    public static void make(Path folder, String name, long lastPlayedMs, int dataVersion, String gameVersion) throws IOException {
        if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) return;
        Files.createDirectories(folder);
        Files.write(folder.resolve(MARK), new byte[0]);
        Files.write(folder.resolve(LEVEL), levelDat(Words.clean(name, 64),
                lastPlayedMs > 0 ? lastPlayedMs : System.currentTimeMillis(), dataVersion, gameVersion));
    }

    /** Whether this folder is a placeholder and nothing else: the game never opened it. */
    public static boolean is(Path folder) {
        if (!Files.isRegularFile(folder.resolve(MARK), LinkOption.NOFOLLOW_LINKS)) return false;
        try (Stream<Path> all = Files.list(folder)) {
            return all.allMatch(p -> OURS.contains(p.getFileName().toString()) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException e) {
            return false;
        }
    }

    /** Takes a placeholder away; anything else stays as it is. True if the folder is gone now. */
    public static boolean remove(Path folder) throws IOException {
        if (!is(folder)) return !Files.exists(folder, LinkOption.NOFOLLOW_LINKS);
        // The mark last: until then it is no world.
        for (String f : List.of(LEVEL, "session.lock", MARK)) Files.deleteIfExists(folder.resolve(f));
        Files.deleteIfExists(folder);
        return true;
    }

    /** level.dat as the game reads it for its list: gzipped NBT with the few fields the list shows. */
    static byte[] levelDat(String name, long lastPlayedMs, int dataVersion, String gameVersion) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(10);
            out.writeUTF("Data");
            string(out, "LevelName", name);
            out.writeByte(4);
            out.writeUTF("LastPlayed");
            out.writeLong(lastPlayedMs);
            integer(out, "DataVersion", dataVersion);
            integer(out, "version", ANVIL);
            integer(out, "GameType", 0);
            small(out, "hardcore", 0);
            small(out, "allowCommands", 0);
            small(out, "Difficulty", 2);
            out.writeByte(10);
            out.writeUTF("Version");
            integer(out, "Id", dataVersion);
            string(out, "Name", Words.clean(gameVersion, 32));
            small(out, "Snapshot", 0);
            string(out, "Series", "main");
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private static void string(DataOutputStream out, String key, String value) throws IOException {
        out.writeByte(8);
        out.writeUTF(key);
        out.writeUTF(value);
    }

    private static void integer(DataOutputStream out, String key, int value) throws IOException {
        out.writeByte(3);
        out.writeUTF(key);
        out.writeInt(value);
    }

    private static void small(DataOutputStream out, String key, int value) throws IOException {
        out.writeByte(1);
        out.writeUTF(key);
        out.writeByte(value);
    }

}
