package com.overlobby.shared;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;

/** Where our files are, and how they are written. */
public final class Folders {
    private Folders() {}

    /** One folder per user of the computer, so every game folder has the same address. */
    public static Path perUser() {
        String home = System.getProperty("user.home", ".");
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            Path base = local == null || local.isEmpty() ? Path.of(home, "AppData", "Local") : Path.of(local);
            return base.resolve("Overlobby").resolve("minecraft");
        }
        if (os.contains("mac")) {
            return Path.of(home, "Library", "Application Support", "Overlobby", "minecraft");
        }
        String data = System.getenv("XDG_DATA_HOME");
        Path base = data == null || data.isEmpty() ? Path.of(home, ".local", "share") : Path.of(data);
        return base.resolve("overlobby").resolve("minecraft");
    }

    /** Only this user may look inside. On Windows the folders above already see to that. */
    public static void createPrivate(Path folder) throws IOException {
        if (Files.isDirectory(folder)) return;
        Files.createDirectories(folder);
        if (folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    /**
     * Writes a file that only this user may read, also in a folder that others can look into. An old
     * one is removed first: it may have been made with other rights.
     */
    static void writePrivate(Path file, String text) throws IOException {
        Files.deleteIfExists(file);
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        Files.writeString(file, text);
    }

    /** The file is the old one or the new one, also after a power cut. */
    static void replace(Path next, Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(next, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
