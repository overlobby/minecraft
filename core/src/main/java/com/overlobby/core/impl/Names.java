package com.overlobby.core.impl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Which files of a world are uploaded (PROTOCOL 14.1), and which names from storage may be written (14.2). */
final class Names {
    static final int MAX_BYTES = 240;
    static final int MAX_SEGMENTS = 16;
    static final int MAX_SEGMENT = 120;

    /** The folders of chunks, by their number in a pack. */
    static final List<String> CHUNK_FOLDERS = List.of("region", "entities", "poi");

    private static final List<String> DATABASES = List.of(".sqlite", ".sqlite-wal", ".sqlite-shm", ".sqlite-journal",
            ".db", ".db-wal", ".db-shm", ".db-journal", ".ldb", ".lock");
    private static final Set<String> CACHES = Set.of("distanthorizons", "voxy", "bluemap", "dynmap", "xaero",
            "xaeroworldmap", "xaerowaypoints", "journeymap");
    private static final Pattern REGION = Pattern.compile("r\\.(-?[0-9]{1,7})\\.(-?[0-9]{1,7})\\.mca");
    private static final Pattern EXTERNAL = Pattern.compile("c\\.(-?[0-9]{1,9})\\.(-?[0-9]{1,9})\\.mcc");
    private static final Pattern CHUNK_FILE = Pattern.compile("[rc]\\.-?[0-9]+\\.-?[0-9]+\\.mc[ac]", Pattern.CASE_INSENSITIVE);
    private static final Set<String> RESERVED = Set.of("con", "prn", "aux", "nul", "conin$", "conout$");

    private Names() {}

    /** Why 14.1 leaves this path out (rules 1 to 3), or null: it goes. */
    static String leftOut(String path) {
        String[] segments = path.split("/", -1);
        for (int i = 0; i < segments.length - 1; i++) {
            if (CACHES.contains(segments[i].toLowerCase(Locale.ROOT))) return "a map or far-terrain cache";
        }
        String name = segments[segments.length - 1].toLowerCase(Locale.ROOT);
        if (name.equals("session.lock")) return "the game's lock file";
        for (String d : DATABASES) if (name.endsWith(d)) return "a database that changes at every save";
        return null;
    }

    /** A region file's x and z, or null if the name is not one. */
    static int[] region(String name) {
        var m = REGION.matcher(name);
        return m.matches() ? new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : null;
    }

    static boolean isExternal(String name) {
        return EXTERNAL.matcher(name).matches();
    }

    static String regionName(int x, int z) {
        return "r." + x + "." + z + ".mca";
    }

    static String externalName(int chunkX, int chunkZ) {
        return "c." + chunkX + "." + chunkZ + ".mcc";
    }

    /** Rules 1 to 4 of 14.2, and 6 for a file. */
    static void checkFile(String path) throws Bytes.Malformed {
        checkPath(path);
        if (leftOut(path) != null) throw new Bytes.Malformed("a name that is left out");
        String[] s = path.split("/");
        if (s.length >= 2 && CHUNK_FOLDERS.contains(s[s.length - 2].toLowerCase(Locale.ROOT)) && CHUNK_FILE.matcher(s[s.length - 1]).matches()) {
            throw new Bytes.Malformed("a chunk file as a file");
        }
    }

    /** Whether {@link #checkFile} takes it. */
    static boolean mayGo(String path) {
        try {
            checkFile(path);
            return true;
        } catch (Bytes.Malformed e) {
            return false;
        }
    }

    /** A dimension: "" or a path as {@link #checkPath}. */
    static void checkDimension(String dimension) throws Bytes.Malformed {
        if (!dimension.isEmpty()) checkPath(dimension);
    }

    /** Rules 1 to 4. */
    static void checkPath(String path) throws Bytes.Malformed {
        int bytes = path.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 1 || bytes > MAX_BYTES) throw new Bytes.Malformed("name length");
        String[] segments = path.split("/", -1);
        if (segments.length > MAX_SEGMENTS) throw new Bytes.Malformed("too many folders");
        for (String s : segments) segment(s);
    }

    private static void segment(String s) throws Bytes.Malformed {
        if (s.isEmpty() || s.equals(".") || s.equals("..")) throw new Bytes.Malformed("empty or dot segment");
        if (s.getBytes(StandardCharsets.UTF_8).length > MAX_SEGMENT) throw new Bytes.Malformed("segment length");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f || "\\:*?\"<>|".indexOf(c) >= 0) throw new Bytes.Malformed("character");
        }
        char last = s.charAt(s.length() - 1);
        if (last == '.' || last == ' ') throw new Bytes.Malformed("ends in a dot or space");
        int dot = s.indexOf('.');
        String stem = (dot < 0 ? s : s.substring(0, dot)).replaceAll(" +$", "").toLowerCase(Locale.ROOT);
        if (RESERVED.contains(stem) || stem.matches("(com|lpt)[0-9\u00b9\u00b2\u00b3]")) throw new Bytes.Malformed("a reserved name");
    }

    /** Rule 5 over all the paths of one world: equal names and a folder that is another path's file. */
    static final class Clashes {
        private final Set<String> files = new HashSet<>();
        private final Set<String> folders = new HashSet<>();

        private static String fold(String path) {
            return Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        }

        void add(String path) throws Bytes.Malformed {
            String f = fold(path);
            if (folders.contains(f) || !files.add(f)) throw new Bytes.Malformed("two names that clash");
            for (int i = f.indexOf('/'); i >= 0; i = f.indexOf('/', i + 1)) {
                String folder = f.substring(0, i);
                if (files.contains(folder)) throw new Bytes.Malformed("a folder that is a file");
                folders.add(folder);
            }
        }

        /** Frees these paths' names, and the folders that only they were in. */
        void remove(Iterable<String> paths) {
            boolean any = false;
            for (String p : paths) any |= files.remove(fold(p));
            if (!any) return;
            // A folder stays taken while any path is in it: counted again from those left, once for all.
            folders.clear();
            for (String f : files) {
                for (int i = f.indexOf('/'); i >= 0; i = f.indexOf('/', i + 1)) folders.add(f.substring(0, i));
            }
        }
    }

    /**
     * Rule 7: the file's place under {@code root}, after every folder on the way is made or found to be
     * a real folder (no link, junction or other reparse point), read without following links.
     */
    static Path place(Path root, String path) throws IOException {
        Path at = root;
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            at = at.resolve(segments[i]);
            folder(at);
        }
        Path file = at.resolve(segments[segments.length - 1]);
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isRegularFile() || a.isSymbolicLink() || a.isOther()) throw new IOException("not a plain file in the world");
        } catch (NoSuchFileException e) {
            // Made new.
        }
        return file;
    }

    /** A real folder at {@code at}, made if it isn't there. */
    static void folder(Path at) throws IOException {
        try {
            BasicFileAttributes a = Files.readAttributes(at, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!a.isDirectory() || a.isSymbolicLink() || a.isOther()) throw new IOException("not a plain folder in the world");
        } catch (NoSuchFileException e) {
            try {
                Files.createDirectory(at);
            } catch (FileAlreadyExistsException made) {
                folder(at);
            }
        }
    }
}
