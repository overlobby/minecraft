package com.overlobby.core.impl;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Brings a world folder to a pack of storage: by the packs after the one it is at, when the chain of
 * {@code prev} goes through it, or else built anew from a summary or a {@code base} pack (PROTOCOL
 * 13.4, 10.3). Never patched across a chain that doesn't match. Waits; on a thread of its own.
 *
 * <p>Tidying deletes the packs that no kept summary or mark needs, so a copy that is built goes through
 * the first kept summary on its way ({@code GET /marks}), never back past one of them; the lock's
 * {@code whole} too, as the state's summary may be older than one kept since.
 */
final class Fetch {
    static final int MAX_LINES = 200_000;
    private static final long SPAN = 16L << 20;
    private static final long GAP = 64 << 10;
    /** For a world whose limit is not known: the largest any plan allows, with room to spare. */
    static final long MAX_WORLD = 64L << 30;
    /** Links live 600 s: one older than this is asked for again before it is used. */
    private static final long LINK_FRESH_MS = 300_000;

    interface Progress {
        void at(long done, long total);
    }

    /** The index has no way from the copy, or from anything stored, to the pack. */
    static final class NoWay extends IOException {
        NoWay() {
            super("the index has no way to that pack");
        }
    }

    /** A pack the index names is not in storage (tidied, or never there). */
    static final class Missing extends IOException {
        Missing() {
            super("a pack is missing from storage");
        }
    }

    /** The world is over its limit. */
    static final class TooLarge extends IOException {
        TooLarge() {
            super("the world is larger than its limit");
        }
    }

    /** Free bytes on the disk of a folder. */
    interface Room {
        long usable(Path at) throws IOException;
    }

    /** Kept free on a disk besides what a copy needs. */
    static final long SPARE = 64L << 20;
    /** In the work folder while a pack goes into the world's folder (see {@link #cutOff}). */
    private static final String PATCHING = "patching";

    /** A summary {@code GET /marks} lists. */
    record Kept(long seq, long length, byte[] sha) {}

    private final Gate gate;
    private final String world;
    private final byte[] worldBytes;
    private final Path work;
    /** The free disk; another only in tests. */
    Room room = at -> Files.getFileStore(at).getUsableSpace();
    /** A monotonic clock in nanoseconds, for the age of links; another only in tests. */
    LongSupplier nanos = System::nanoTime;

    /** @param work a folder of ours for what is downloaded */
    Fetch(Gate gate, String world, Path work) {
        this.gate = gate;
        this.world = world;
        this.worldBytes = HexFormat.of().parseHex(world);
        this.work = work;
    }

    /**
     * Whether a patch was cut off inside a pack (the game was killed, say): the folder is then our own
     * download, but neither the copy its manifest says nor the next one. Only a build makes it a copy again.
     */
    boolean cutOff() {
        return Files.exists(work.resolve(PATCHING), LinkOption.NOFOLLOW_LINKS);
    }

    /** Every index line from {@code from} on, with the lock's {@code recent}, by pack. */
    Map<String, WorldState.Line> lines(long from, WorldState.Lock lock) throws IOException {
        Map<String, WorldState.Line> all = new LinkedHashMap<>();
        long at = Math.max(1, from);
        while (true) {
            Map<?, ?> a = gate.get(world, "/index?from=" + at);
            long highest = at - 1;
            for (Map<?, ?> m : Fields.maps(a, "lines", 256)) {
                WorldState.Line l = WorldState.Line.read(m);
                if (l == null) throw new IOException("an index line that makes no sense");
                if (l.seq() < at) continue;
                all.put(l.pack(), l);
                highest = Math.max(highest, l.seq());
            }
            if (all.size() > MAX_LINES) throw new IOException("too many index lines");
            if (!Fields.yes(a, "more") || highest < at) break;
            at = highest + 1;
        }
        for (WorldState.Line l : lock.recent()) all.putIfAbsent(l.pack(), l);
        return all;
    }

    /**
     * From {@code target} back along {@code prev} to the first of: {@code stopAt}, the summary's pack, a
     * pack with a kept summary ({@code kept}, by seq), a {@code base} pack. Newest first. Null if a line
     * is missing (ask from further back).
     */
    static Chain chain(String target, Map<String, WorldState.Line> lines, String stopAt, WorldState.Pointer summary, Map<Long, Kept> kept) {
        List<WorldState.Line> packs = new ArrayList<>();
        String at = target;
        long seq = Long.MAX_VALUE;
        long size = lines.containsKey(target) ? lines.get(target).size() : 0;
        while (true) {
            if (!stopAt.isEmpty() && at.equals(stopAt)) return new Chain(packs, Chain.AT_COPY, null, size);
            if (summary != null && at.equals(summary.pack())) return new Chain(packs, Chain.AT_SUMMARY, summary, size);
            WorldState.Line l = lines.get(at);
            if (l == null || l.seq() >= seq) return null;
            Kept k = kept.get(l.seq());
            if (k != null) return new Chain(packs, Chain.AT_SUMMARY, new WorldState.Pointer(l.seq(), l.pack(), k.length(), k.sha()), size);
            seq = l.seq();
            packs.add(l);
            if (l.base()) return new Chain(packs, Chain.AT_BASE, null, size);
            if (l.prev() == null) return null;
            at = l.prev();
        }
    }

    /**
     * @param newestFirst the packs to read; {@code end} what lies before the oldest
     * @param summary     with {@link #AT_SUMMARY}: the summary to read
     * @param size        the world's at the target, as its index line says; 0 or less unknown
     */
    record Chain(List<WorldState.Line> newestFirst, int end, WorldState.Pointer summary, long size) {
        static final int AT_COPY = 0;
        static final int AT_SUMMARY = 1;
        static final int AT_BASE = 2;
    }

    /**
     * The kept summaries by seq, from {@code GET /marks} (PROTOCOL 9.2).
     */
    Map<Long, Kept> summaries() throws IOException {
        Map<?, ?> a = gate.get(world, "/marks");
        Map<Long, Kept> out = new HashMap<>();
        for (Object o : Fields.list(a, "summaries", 256)) {
            if (!(o instanceof Map<?, ?> m)) continue;
            long seq = Fields.number(m, "seq");
            long length = Fields.number(m, "length");
            byte[] sha = Fields.sha(m, "sha256");
            if (seq >= 1 && length >= 1 && sha != null) out.put(seq, new Kept(seq, length, sha));
        }
        return out;
    }

    /**
     * The way from {@code target} back to what is there: this copy ({@code stopAt}), a summary, or a base.
     * The walk stops at the first pack that has a summary (PROTOCOL 13.4): the packs before it may be gone.
     * A copy patched from the copy needs none, so for the lock's own {@code whole} or {@code head}, with the
     * state's summary at or before it, the kept summaries are asked for only when the way is not from the
     * copy; for any other target (a mark, a rollback, a state's summary past the target) first.
     */
    private Chain plan(String target, WorldState.State state, String stopAt, long haveSeq) throws IOException {
        WorldState.Lock lock = state.lock();
        WorldState.Pointer summary = state.summary();
        boolean current = target.equals(lock.whole()) || target.equals(lock.head());
        boolean near = summary != null && summary.seq() <= Fields.seqOf(target);
        boolean keptFirst = !current || !near;
        Map<Long, Kept> kept = keptFirst ? summaries() : Map.of();
        Chain c = plan(target, state, stopAt, haveSeq, kept);
        if (!keptFirst && (c == null || c.end != Chain.AT_COPY)) {
            // A kept summary may lie on the way before the state's (a rollback to a mark kept long after it).
            kept = summaries();
            if (!kept.isEmpty()) {
                Chain k = plan(target, state, stopAt, haveSeq, kept);
                if (k != null) c = k;
            }
        }
        return c;
    }

    private Chain plan(String target, WorldState.State state, String stopAt, long haveSeq, Map<Long, Kept> kept) throws IOException {
        WorldState.Pointer summary = state.summary();
        long targetSeq = Fields.seqOf(target);
        // Lines from the newest place the chain may stop at, at or before the target; all of them if it doesn't.
        long from = 1;
        if (haveSeq > 0 && haveSeq < targetSeq) from = Math.max(from, haveSeq);
        if (summary != null && summary.seq() <= targetSeq) from = Math.max(from, summary.seq());
        for (long k : kept.keySet()) if (k <= targetSeq) from = Math.max(from, k);
        Map<String, WorldState.Line> lines = lines(from, state.lock());
        Chain c = chain(target, lines, stopAt, summary, kept);
        if (c == null && from > 1) c = chain(target, lines(1, state.lock()), stopAt, summary, kept);
        return c;
    }

    /**
     * Takes the copy's manifest each time a pack is in the folder, to keep it for a restart. The manifest is
     * its own: the patch goes on with another.
     */
    interface Patched {
        void at(Manifest m) throws IOException;
    }

    private static boolean holdsAnything(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return false;
        try (var d = Files.newDirectoryStream(folder)) {
            for (Path p : d) if (!p.getFileName().toString().equals("session.lock")) return true;
            return false;
        }
    }

    /**
     * Brings {@code folder} to {@code target} (null: an empty world). The folder must hold nothing that
     * was not sent: the caller keeps such a part elsewhere first. {@code m} is not changed: the manifest
     * of the copy is returned, and given to {@code patched} after each pack while the copy is patched.
     *
     * @param sizeLimit the world's, 0 unknown; the target's own size counts when that is larger, as a save
     *                  from before the limit fell can be rewound to (PROTOCOL 14.2, 8)
     */
    Manifest bringTo(Path folder, Manifest m, String target, WorldState.State state, long sizeLimit, Progress progress, Patched patched)
            throws IOException, Bytes.Malformed {
        if (target == null) {
            // Never over a world: the caller kept it elsewhere, or there is none.
            if (holdsAnything(folder)) throw new IOException("the folder is not empty");
            Files.createDirectories(folder);
            Files.deleteIfExists(work.resolve(PATCHING));
            return new Manifest();
        }
        boolean cut = cutOff();
        if (!cut && target.equals(m.head) && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return m;
        long haveSeq = cut || m.head.isEmpty() || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) ? 0 : Fields.seqOf(m.head);
        Chain c = plan(target, state, haveSeq > 0 ? m.head : "", haveSeq);
        if (c == null) throw new NoWay();
        if (sizeLimit > 0) sizeLimit = Math.max(sizeLimit, Math.min(c.size, MAX_WORLD));
        Files.createDirectories(work);
        if (c.end == Chain.AT_COPY) {
            try {
                return patch(folder, m, c, sizeLimit, progress, patched);
            } catch (Missing | Regions.Torn | TooLarge e) {
                // The way from the copy passed a kept summary whose packs before it are tidied, a region file
                // here is damaged, or the world was over its limit on the way: built from the summary.
                c = plan(target, state, "", 0);
                if (c == null) throw new NoWay();
            }
        }
        return build(folder, m, c, sizeLimit, progress);
    }

    /**
     * Some files as they were at {@code target}, without building the world: the newest entry of each
     * path that {@code wanted} picks. A path gone at {@code target} maps to null; one never saved is left out.
     */
    Map<String, byte[]> find(String target, WorldState.State state, Predicate<String> wanted)
            throws IOException, Bytes.Malformed {
        Chain c = plan(target, state, "", 0);
        if (c == null) throw new NoWay();
        Files.createDirectories(work);
        Map<String, byte[]> found = new LinkedHashMap<>();
        for (WorldState.Line l : c.newestFirst) {
            Path pack = download(l);
            try (FileChannel ch = FileChannel.open(pack, StandardOpenOption.READ)) {
                Pack.Read r = Pack.read(ch, l.length(), worldBytes);
                header(r.header(), l);
                for (Pack.Entry e : r.entries()) {
                    if (e.path() == null || found.containsKey(e.path()) || !wanted.test(e.path())) continue;
                    found.put(e.path(), e.gone() ? null : Pack.data(ch, e));
                }
            } finally {
                Files.deleteIfExists(pack);
            }
        }
        if (c.end == Chain.AT_SUMMARY) {
            Path file = work.resolve("summary");
            try {
                Summary s = summary(c.summary, file);
                for (Pack.Entry e : s.entries()) {
                    if (e.path() == null || found.containsKey(e.path()) || !wanted.test(e.path())) continue;
                    Gate.Link p = gate.links(world, List.of("pack:" + s.packs().get(e.pack()))).get(0);
                    if (p == null) throw new IOException("a pack is missing from storage");
                    byte[] data = e.length() == 0 ? new byte[0] : gate.range(p, e.offset(), e.offset() + e.length());
                    if (!MessageDigest.isEqual(Pack.sha256(data), e.sha())) throw new Bytes.Malformed("entry hash");
                    found.put(e.path(), data);
                }
            } finally {
                Files.deleteIfExists(file);
            }
        }
        return found;
    }

    /**
     * The packs after the copy's, oldest first, each written whole into the folder. Each is checked before
     * a byte of it is written: the free disk for its download and what it adds, and the world's size limit
     * (PROTOCOL 14.2, 8). The manifest goes to {@code patched} after each, so that a game killed between
     * two packs still finds the folder to be its copy; one killed inside a pack leaves {@link #cutOff}.
     */
    private Manifest patch(Path folder, Manifest from, Chain c, long sizeLimit, Progress progress, Patched patched)
            throws IOException, Bytes.Malformed {
        Manifest m = from.copy();
        List<WorldState.Line> oldestFirst = new ArrayList<>(c.newestFirst);
        Collections.reverse(oldestFirst);
        long total = oldestFirst.stream().mapToLong(WorldState.Line::length).sum();
        long limit = sizeLimit > 0 ? sizeLimit : MAX_WORLD;
        long done = 0;
        Clash places = new Clash();
        for (String f : m.files.keySet()) places.claim(f);
        for (Pack.ChunkKey k : m.chunks.keySet()) places.claim(k.regionPath());
        for (WorldState.Line l : oldestFirst) {
            if (room.usable(work) < l.length() + SPARE) throw new IOException("not enough free disk");
            Path pack = download(l);
            try (FileChannel ch = FileChannel.open(pack, StandardOpenOption.READ)) {
                Pack.Read r = Pack.read(ch, l.length(), worldBytes);
                header(r.header(), l);
                long size = m.size();
                long adds = 0;
                for (Pack.Entry e : r.entries()) {
                    size -= had(m, e);
                    if (!e.gone()) {
                        size += e.length();
                        adds += e.length();
                    }
                }
                if (size > limit) throw new TooLarge();
                if (room.usable(folder) < adds + SPARE) throw new IOException("not enough free disk");
                // Rule 5 of 14.2 over the copy as it will be, before anything of this pack is written.
                List<String> gone = new ArrayList<>();
                for (Pack.Entry e : r.entries()) if (e.gone() && e.path() != null) gone.add(e.path());
                places.release(gone);
                for (Pack.Entry e : r.entries()) if (!e.gone()) places.claim(e);
                Map<Object, Long> seqs = new HashMap<>();
                for (Pack.Entry e : r.entries()) seqs.put(e.id(), l.seq());
                // Until its manifest is kept, the folder is no copy to patch on from.
                Files.write(work.resolve(PATCHING), new byte[0]);
                Copier.apply(folder, m, r.entries(), seqs, e -> Pack.data(ch, e));
                m.head = l.pack();
            } finally {
                Files.deleteIfExists(pack);
            }
            patched.at(m.copy());
            Files.deleteIfExists(work.resolve(PATCHING));
            done += l.length();
            progress.at(done, total);
        }
        return m;
    }

    /** The length of the copy's entry that this one replaces or takes away; 0 none. */
    private static long had(Manifest m, Pack.Entry e) {
        if (e.path() != null) {
            Manifest.FileState f = m.files.get(e.path());
            return f == null ? 0 : f.length();
        }
        Manifest.ChunkState k = m.chunks.get(e.key());
        return k == null ? 0 : k.length();
    }

    private void header(Pack.Header h, WorldState.Line l) throws Bytes.Malformed {
        String prev = l.prev() == null ? "" : l.prev();
        if (h.seq() != l.seq() || h.term() != l.term() || !h.prev().equals(prev) || h.base() != l.base() || h.continues() != l.continues()) {
            throw new Bytes.Malformed("a pack that is not what its index line says");
        }
    }

    private Path download(WorldState.Line l) throws IOException {
        Gate.Link link = gate.links(world, List.of("pack:" + l.pack())).get(0);
        if (link == null) throw new Missing();
        Path to = work.resolve(l.pack() + ".pack");
        gate.download(link, to, l.length(), l.sha());
        return to;
    }

    /** A winner: the newest entry of a place, and where its bytes are kept until the folder is written. */
    private record Won(Pack.Entry entry, long seq, long at) {}

    /**
     * Builds the copy anew in a folder of ours, so that the game's world list never shows it half done, and
     * then swaps it in. Next to the world only when ours is on another disk, as a folder is moved only within one.
     * What is never uploaded moves along from the old folder ({@link Copier#carry}).
     *
     * @param from the manifest of the copy it replaces
     */
    private Manifest build(Path folder, Manifest from, Chain c, long sizeLimit, Progress progress) throws IOException, Bytes.Malformed {
        Files.createDirectories(work);
        if (folder.getParent() != null) Files.createDirectories(folder.getParent());
        boolean beside = folder.getParent() == null || !Files.getFileStore(work).equals(Files.getFileStore(folder.getParent()));
        Path staging = beside ? folder.resolveSibling(folder.getFileName() + Scanner.TEMP_PREFIX + "build") : work.resolve("build");
        Path old = beside ? folder.resolveSibling(folder.getFileName() + Scanner.TEMP_PREFIX + "old") : work.resolve("old");
        // A swap that failed both ways left the world aside, and the next one would delete it: it goes back first.
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(old, LinkOption.NOFOLLOW_LINKS)) PrivateFiles.place(old, folder);
        // Left by a build that did not move everything along: what still has no place is kept with its world.
        if (Files.exists(old, LinkOption.NOFOLLOW_LINKS) && !Copier.carry(old, folder, null)) Copier.aside(old, folder);
        long limit = sizeLimit > 0 ? sizeLimit : MAX_WORLD;
        Copier.deleteAll(staging);
        Path blobFile = work.resolve("blob");
        try (RandomAccessFile b = new RandomAccessFile(blobFile.toFile(), "rw")) {
            b.setLength(0);
            FileChannel blob = b.getChannel();
            Map<Object, Won> won = gather(c, blob, limit, !beside, progress);
            Manifest m = write(staging, won, blob);
            m.head = c.newestFirst.isEmpty() ? c.summary.pack() : c.newestFirst.get(0).pack();
            swapIn(staging, folder, old);
            dropOld(old, folder, path -> {
                // Grown past the limit here since it was stored; another host's later one is newer.
                Manifest.FileState had = from.files.get(path);
                Manifest.FileState stored = m.files.get(path);
                return stored == null || had != null && (stored.seq() <= had.seq() || MessageDigest.isEqual(stored.sha(), had.sha()));
            });
            Files.deleteIfExists(work.resolve(PATCHING));
            // The folder is now what the manifest says, as after a save's read (Scanner): the next save
            // skips what kept its time, and reads again what has a time of this second or the one before.
            // The game stamps what it writes with the time it writes it, a file on the disk and a chunk in
            // its region table, so nothing it changes later keeps an older time; the second before covers a
            // disk that keeps times to 2 seconds (FAT).
            m.readAt = System.currentTimeMillis() / 1000;
            return m;
        } finally {
            Files.deleteIfExists(blobFile);
            Copier.deleteAll(staging);
        }
    }

    /** What a build has fetched of all it will: packs, the summary, then the summary's entries as they come. */
    private static final class Tally {
        private final Progress progress;
        long done;
        long total;

        Tally(Progress progress, long total) {
            this.progress = progress;
            this.total = total;
        }

        void add(long bytes) {
            done += bytes;
            progress.at(done, total);
        }
    }

    /**
     * The newest entry of every place, its bytes kept in {@code blob}: the packs of the chain newest first,
     * then the summary's entries that no pack replaced. Every name is claimed before its bytes come.
     *
     * @param together the world is built on the disk of {@link #work}, so its bytes count there too
     */
    private Map<Object, Won> gather(Chain c, FileChannel blob, long limit, boolean together, Progress progress)
            throws IOException, Bytes.Malformed {
        Map<Object, Won> won = new LinkedHashMap<>();
        Clash clashes = new Clash();
        long packs = c.newestFirst.stream().mapToLong(WorldState.Line::length).sum();
        long summaryLength = c.summary != null ? Math.max(0, c.summary.length()) : 0;
        // Before a byte: the packs' entries in the blob and in the world, and the summary. What the summary's
        // entries add is checked once it is read.
        roomFor(Math.min(packs, limit) + summaryLength, Math.min(packs, limit), together);
        Tally tally = new Tally(progress, packs + summaryLength);
        long newest = 0;
        for (WorldState.Line l : c.newestFirst) {
            Path pack = download(l);
            try (FileChannel ch = FileChannel.open(pack, StandardOpenOption.READ)) {
                Pack.Read r = Pack.read(ch, l.length(), worldBytes);
                header(r.header(), l);
                // Every name of the pack first: one that breaks a rule refuses all of it.
                for (Pack.Entry e : r.entries()) {
                    if (!won.containsKey(e.id()) && !e.gone()) clashes.claim(e);
                }
                for (Pack.Entry e : r.entries()) {
                    if (won.containsKey(e.id())) continue;
                    // An older pack only adds to it: over the limit here, the world is over it.
                    if (!e.gone() && (newest += e.length()) > limit) throw new TooLarge();
                    won.put(e.id(), e.gone() ? new Won(e, l.seq(), -1) : new Won(e, l.seq(), keep(blob, Pack.data(ch, e))));
                }
            } finally {
                Files.deleteIfExists(pack);
            }
            tally.add(l.length());
        }
        if (c.summary == null) return won;
        Path file = work.resolve("summary");
        Summary s;
        try {
            s = summary(c.summary, file);
        } finally {
            Files.deleteIfExists(file);
        }
        Map<String, List<Pack.Entry>> byPack = new LinkedHashMap<>();
        long entries = 0;
        for (Pack.Entry e : s.entries()) {
            if (won.containsKey(e.id())) continue;
            clashes.claim(e);
            byPack.computeIfAbsent(s.packs().get(e.pack()), k -> new ArrayList<>()).add(e);
            entries += e.length();
        }
        long size = size(won) + entries;
        if (size > limit) throw new TooLarge();
        roomFor(entries, size, together);
        tally.total += entries;
        tally.add(summaryLength);
        List<String> names = new ArrayList<>(byPack.keySet());
        for (int i = 0; i < names.size(); i += 32) {
            List<String> part = names.subList(i, Math.min(names.size(), i + 32));
            long asked = nanos.getAsLong();
            List<Gate.Link> links = gate.links(world, part.stream().map(n -> "pack:" + n).toList());
            for (int j = 0; j < part.size(); j++) {
                ranges(new PackLink(part.get(j), links.get(j), asked), byPack.get(part.get(j)), Fields.seqOf(part.get(j)), won, blob, tally);
            }
        }
        return won;
    }

    /** Room on the disk of {@link #work} for what the blob takes yet, and for the world when it is built there. */
    private void roomFor(long blob, long world, boolean together) throws IOException {
        if (room.usable(work) < blob + (together ? world : 0) + SPARE) throw new IOException("not enough free disk");
    }

    private static long size(Map<Object, Won> won) {
        long size = 0;
        for (Won w : won.values()) if (!w.entry.gone()) size += w.entry.length();
        return size;
    }

    /** Writes every place's entry from the blob into {@code staging}; the manifest of what it wrote. */
    private Manifest write(Path staging, Map<Object, Won> won, FileChannel blob) throws IOException, Bytes.Malformed {
        long size = size(won);
        Files.createDirectories(staging);
        if (room.usable(staging) < size + SPARE) throw new IOException("not enough free disk");
        List<Pack.Entry> entries = new ArrayList<>();
        Map<Object, Long> seqs = new HashMap<>();
        Map<Object, Long> at = new HashMap<>();
        for (Won w : won.values()) {
            if (w.entry.gone()) continue;
            entries.add(w.entry);
            seqs.put(w.entry.id(), w.seq);
            at.put(w.entry.id(), w.at);
        }
        Manifest m = new Manifest();
        Copier.apply(staging, m, entries, seqs, e -> {
            byte[] bytes = new byte[e.length()];
            Pack.readFully(blob, ByteBuffer.wrap(bytes), at.get(e.id()));
            if (!MessageDigest.isEqual(Pack.sha256(bytes), e.sha())) throw new Bytes.Malformed("entry hash");
            return bytes;
        });
        return m;
    }

    /**
     * Puts the built folder where the world is, the old one aside until then. Renames retry, as Windows
     * refuses them while a virus scanner reads the new files; if the second fails, the old world goes back.
     */
    static void swapIn(Path staging, Path folder, Path old) throws IOException {
        Copier.deleteAll(old);
        boolean had = Files.exists(folder, LinkOption.NOFOLLOW_LINKS);
        if (had) PrivateFiles.place(folder, old);
        try {
            PrivateFiles.place(staging, folder);
        } catch (IOException e) {
            if (had) {
                try {
                    PrivateFiles.place(old, folder);
                } catch (IOException back) {
                    e.addSuppressed(back);
                }
            }
            throw e;
        }
    }

    /** Deletes the old folder, once what is never uploaded is in the new one. */
    private static void dropOld(Path old, Path folder, Predicate<String> over) {
        try {
            if (Copier.carry(old, folder, over)) Copier.deleteAll(old);
        } catch (IOException e) {
            // The world is in place; the next build takes what is left of the old one first.
        }
    }

    /**
     * Rule 5 of 14.2 over the copy: one name for each region file, however many of its chunks there are,
     * and a name claimed again as it is is no clash.
     */
    private static final class Clash {
        private final Names.Clashes names = new Names.Clashes();
        private final Set<String> held = new HashSet<>();

        void claim(Pack.Entry e) throws Bytes.Malformed {
            claim(e.path() != null ? e.path() : e.key().regionPath());
        }

        void claim(String path) throws Bytes.Malformed {
            if (held.contains(path)) return;
            names.add(path);
            held.add(path);
        }

        /** Frees the names of files that are gone; another case of a name frees nothing. */
        void release(List<String> paths) {
            List<String> freed = new ArrayList<>();
            for (String p : paths) if (held.remove(p)) freed.add(p);
            names.remove(freed);
        }
    }

    private static long keep(FileChannel out, byte[] data) throws IOException {
        long at = out.size();
        ByteBuffer b = ByteBuffer.wrap(data);
        while (b.hasRemaining()) out.write(b, at + b.position());
        return at;
    }

    /** Downloads and reads a summary: it must be at its pointer's seq and pack, and every entry have its hash. */
    private Summary summary(WorldState.Pointer p, Path file) throws IOException, Bytes.Malformed {
        if (p.length() > Summary.MAX_BYTES) throw new IOException("summary too large");
        Gate.Link link = gate.links(world, List.of("summary:" + Fields.seq16(p.seq()))).get(0);
        if (link == null) throw new IOException("the summary is missing from storage");
        gate.download(link, file, p.length(), p.sha());
        Summary s = Summary.read(file, worldBytes);
        if (s.seq() != p.seq() || !s.pack().equals(p.pack())) throw new Bytes.Malformed("a summary that is not what its pointer says");
        return s;
    }

    /**
     * A pack's link, asked for again once it is older than {@link #LINK_FRESH_MS}: the entries of one pack
     * may take many requests on a slow line, and a link that ends during one fails the whole build.
     */
    private final class PackLink {
        private final String pack;
        private Gate.Link link;
        private long asked;

        PackLink(String pack, Gate.Link link, long asked) {
            this.pack = pack;
            this.link = link;
            this.asked = asked;
        }

        Gate.Link get() throws IOException {
            if (nanos.getAsLong() - asked > LINK_FRESH_MS * 1_000_000) {
                asked = nanos.getAsLong();
                link = gate.links(world, List.of("pack:" + pack)).get(0);
            }
            if (link == null) throw new Missing();
            return link;
        }
    }

    /** Entries of one pack by ranges, those close together in one; each checked against its hash. */
    private void ranges(PackLink link, List<Pack.Entry> entries, long seq, Map<Object, Won> won, FileChannel out, Tally tally)
            throws IOException, Bytes.Malformed {
        entries.sort((a, b) -> Long.compare(a.offset(), b.offset()));
        int i = 0;
        while (i < entries.size()) {
            long from = entries.get(i).offset();
            int j = i;
            long to = from + entries.get(i).length();
            while (j + 1 < entries.size()) {
                Pack.Entry n = entries.get(j + 1);
                if (n.offset() - to > GAP || n.offset() + n.length() - from > SPAN) break;
                j++;
                to = Math.max(to, n.offset() + n.length());
            }
            byte[] span = to > from ? gate.range(link.get(), from, to) : new byte[0];
            long got = 0;
            for (int k = i; k <= j; k++) {
                Pack.Entry e = entries.get(k);
                byte[] data = Arrays.copyOfRange(span, (int) (e.offset() - from), (int) (e.offset() - from + e.length()));
                if (!MessageDigest.isEqual(Pack.sha256(data), e.sha())) throw new Bytes.Malformed("entry hash");
                won.put(e.id(), new Won(e, seq, keep(out, data)));
                got += e.length();
            }
            tally.add(got);
            i = j + 1;
        }
    }
}
