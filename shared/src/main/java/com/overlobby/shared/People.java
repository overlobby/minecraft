package com.overlobby.shared;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Who was let in and who is blocked, by account id, in one small text file: {@code blocked <id>
 * <name>} on each line.
 *
 * <p>Asking is answered from memory. Changes are written by the given executor, so nothing waits for
 * the disk. A second running game has the same file: its changes are kept when we write, and read
 * then.
 */
public final class People {
    private enum Side { ALLOWED, BLOCKED }

    private record Entry(Side list, Person person) {}

    private final Path file;
    private final Executor disk;
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    /** Changes that are still to be written, by how many. */
    private final Map<UUID, Integer> unwritten = new ConcurrentHashMap<>();
    private volatile boolean readable = true;

    /** Reads the file at once, so make it while the game starts. */
    public People(Path file, Executor disk) {
        this.file = file;
        this.disk = disk;
        try {
            entries.putAll(read());
        } catch (IOException e) {
            readable = false;
        }
    }

    /** False: the list is there but can't be read, so we don't know who is blocked. */
    public boolean readable() {
        return readable;
    }

    public boolean isBlocked(UUID id) {
        Entry entry = entries.get(id);
        return entry != null && entry.list == Side.BLOCKED;
    }

    public boolean isAllowed(UUID id) {
        Entry entry = entries.get(id);
        return entry != null && entry.list == Side.ALLOWED;
    }

    public List<Person> blocked() {
        return entries.values().stream()
                .filter(entry -> entry.list == Side.BLOCKED)
                .map(Entry::person)
                .sorted((a, b) -> a.name().compareToIgnoreCase(b.name()))
                .toList();
    }

    public void allow(Person person) {
        change(person.id(), new Entry(Side.ALLOWED, person));
    }

    public void block(Person person) {
        change(person.id(), new Entry(Side.BLOCKED, person));
    }

    public void unblock(UUID id) {
        if (isBlocked(id)) change(id, null);
    }

    private void change(UUID id, Entry entry) {
        unwritten.merge(id, 1, Integer::sum);
        put(entries, id, entry);
        disk.execute(() -> {
            write(id, entry);
            unwritten.computeIfPresent(id, (who, n) -> n == 1 ? null : n - 1);
        });
    }

    private static void put(Map<UUID, Entry> map, UUID id, Entry entry) {
        if (entry == null) map.remove(id);
        else map.put(id, entry);
    }

    private void write(UUID id, Entry entry) {
        Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
        Path next = file.resolveSibling(file.getFileName() + ".new");
        try {
            Folders.createPrivate(file.getParent());
            try (FileChannel channel =
                            FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                Map<UUID, Entry> now = read();
                put(now, id, entry);
                List<String> lines = new ArrayList<>();
                for (Entry e : now.values()) {
                    String list = e.list == Side.BLOCKED ? "blocked" : "allowed";
                    lines.add(list + " " + e.person.id() + " " + e.person.name());
                }
                Files.write(next, lines);
                Folders.replace(next, file);
                readable = true;
                // Take over what another game wrote. Newer changes of ours are still to be written.
                now.forEach((who, one) -> {
                    if (!unwritten.containsKey(who)) entries.putIfAbsent(who, one);
                });
            }
        } catch (IOException e) {
            readable = Files.notExists(file);
        }
    }

    private Map<UUID, Entry> read() throws IOException {
        Map<UUID, Entry> found = new java.util.LinkedHashMap<>();
        if (Files.notExists(file)) return found;
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        for (String line : lines) {
            String[] parts = line.split(" ", 3);
            if (parts.length < 2) continue;
            try {
                UUID id = UUID.fromString(parts[1]);
                Person person = new Person(id, parts.length == 3 ? parts[2] : "");
                if (parts[0].equals("blocked")) found.put(id, new Entry(Side.BLOCKED, person));
                if (parts[0].equals("allowed")) found.put(id, new Entry(Side.ALLOWED, person));
            } catch (IllegalArgumentException e) {
                // Not a line of ours.
            }
        }
        return found;
    }
}
