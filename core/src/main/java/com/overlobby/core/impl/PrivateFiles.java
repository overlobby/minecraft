package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Files only the user of the computer can read. They are written to the side and then put in place
 * in one step, so a game killed halfway leaves the old file or the new one, never half of one.
 */
final class PrivateFiles {
    private static final String UNFINISHED = ".tmp";
    private static final long UNFINISHED_FOR = 3_600_000;

    private final Path folder;
    private volatile boolean restricted;

    PrivateFiles(Path folder) {
        this.folder = folder;
    }

    Path path(String name) {
        return folder.resolve(name);
    }

    /** Makes the folder, and removes what a killed game left behind. */
    void prepare() throws IOException {
        if (!restricted) {
            // Also one that is there already: something else may have made it, open to everyone.
            Files.createDirectories(folder);
            restrict(folder, true);
            restricted = true;
        }
        try (DirectoryStream<Path> old = Files.newDirectoryStream(folder, "*" + UNFINISHED)) {
            for (Path p : old) {
                // Another game may be writing one right now.
                if (System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis() > UNFINISHED_FOR) Files.deleteIfExists(p);
            }
        } catch (IOException | DirectoryIteratorException e) {
            // That game finished its file meanwhile. What is left over is removed next time.
        }
    }

    /** Null if there is none. */
    byte[] read(String name, int max) throws IOException {
        try (InputStream in = Files.newInputStream(path(name))) {
            byte[] b = in.readNBytes(max + 1);
            if (b.length > max) throw new IOException(name + " is too long");
            return b;
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    void write(String name, byte[] content) throws IOException {
        Path side = path(name + "." + UUID.randomUUID() + UNFINISHED);
        try {
            // Closed to others while it is still empty.
            Files.createFile(side);
            restrict(side, false);
            try (FileChannel c = FileChannel.open(side, StandardOpenOption.WRITE)) {
                ByteBuffer b = ByteBuffer.wrap(content);
                while (b.hasRemaining()) c.write(b);
                c.force(true);
            }
            place(side, path(name));
        } finally {
            Files.deleteIfExists(side);
        }
    }

    /** Moves a file or folder to its place in one step, over a file that is there. */
    static void place(Path side, Path to) throws IOException {
        for (int tries = 1; ; tries++) {
            try {
                Files.move(side, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (AtomicMoveNotSupportedException e) {
                throw e;
            } catch (FileSystemException e) {
                // Windows refuses while a virus scanner reads one of them.
                if (tries == 5) throw e;
                try {
                    Thread.sleep(50);
                } catch (InterruptedException i) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** Only the owner from now on, also for a file that was copied here by hand. */
    static void restrict(Path p, boolean folder) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(p, PosixFileAttributeView.class);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------"));
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(p, AclFileAttributeView.class);
        if (acl == null) return;
        Set<UserPrincipal> who = new LinkedHashSet<>();
        // For a game started as administrator the owner is the administrators' group, not the user.
        who.add(acl.getOwner());
        try {
            who.add(p.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name")));
        } catch (IOException e) {
            // The owner alone will do.
        }
        List<AclEntry> entries = new ArrayList<>();
        for (UserPrincipal u : who) {
            entries.add(AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(u)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build());
        }
        acl.setAcl(entries);
    }
}
