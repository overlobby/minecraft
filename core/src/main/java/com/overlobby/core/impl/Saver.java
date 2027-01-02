package com.overlobby.core.impl;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * Saving to storage (PROTOCOL 10.3): finds what changed, writes it into packs on this disk, and sends
 * them with {@code upload}, the PUT and {@code point}. A save that was cut off is sent on from where
 * it stopped, also after a restart: a first upload of a large world takes hours. Waits; one thread.
 */
final class Saver {
    static final long SYNC_AFTER_S = 60;
    /** A pack nobody listed for this long, ms, is left over. */
    private static final long LEFT_OVER_AFTER = 86_400_000;

    /** A pack made and not yet pointed at. */
    record Pending(String name, long length, byte[] sha, boolean base, boolean continues) {}

    /**
     * What a save came to: {@code code} empty when it reached the gate; {@code not_at_head} when this
     * copy is not what the lock points at, so a save of it would lay a change over the wrong world.
     * {@code complete} false: something the world needs could not be read, and is read at the next save.
     * {@code unread}: the system refused to read something, needed or not. {@code size}:
     * the world's size as sent, 0 unknown. {@code lock}: as this save left it, also when it failed after a
     * part of it was pointed at: the next save goes on from there.
     */
    record Result(String code, WorldState.Lock lock, List<WorldState.Request> requests, int changed, List<String> leftOut,
            Map<?, ?> body, boolean complete, long size, boolean unread) {
        Result(String code, WorldState.Lock lock, List<WorldState.Request> requests, int changed, List<String> leftOut,
                Map<?, ?> body, boolean complete, long size) {
            this(code, lock, requests, changed, leftOut, body, complete, size, false);
        }

        /** What a save that threw came to. */
        static Result of(Exception e) {
            if (e instanceof Gate.Refused g) return refused(g);
            if (e instanceof Scanner.Unreadable u) return new Result("unreadable", null, List.of(), 0, List.of(u.getMessage() + " (can't be read)"), Map.of(), false, 0, true);
            return failed("offline", Map.of());
        }

        static Result failed(String code, Map<?, ?> body) {
            return new Result(code, null, List.of(), 0, List.of(), body, true, 0);
        }

        /** With the world's size, when that is what was refused before anything was sent. */
        static Result refused(Gate.Refused e) {
            long size = e.body.get("size") instanceof Long n ? n : 0;
            return new Result(e.code, null, List.of(), 0, List.of(), e.body, true, size);
        }
    }

    private final Gate gate;
    private final String world;
    private final byte[] worldBytes;
    private final Path dir;
    private final Path outbox;
    private Manifest sent;
    private Manifest staged;
    private final List<Pending> pending = new ArrayList<>();
    /** The term the pending packs were made for. */
    private long pendingTerm;
    /** The most bytes of entries in one pack; less only in tests. */
    long packBytes = Pack.MAX_BYTES;

    Saver(Gate gate, String world, Path dir) throws IOException {
        this.gate = gate;
        this.world = world;
        this.worldBytes = HexFormat.of().parseHex(world);
        this.dir = dir;
        this.outbox = dir.resolve("outbox");
        Files.createDirectories(outbox);
        sent = Manifest.load(dir.resolve("sent.manifest"));
        loadPending();
    }

    Manifest sent() {
        return sent;
    }

    /** The newest pack this computer pointed at: its last whole save, or the part of a cut-off one. */
    String newest() throws IOException {
        return pending.isEmpty() ? sent.head : firstPrev();
    }

    /**
     * A point that landed though its answer was lost, before a restart or a release: the lock names a pending
     * pack, with its length and hash, so it and those before it count as sent.
     */
    void settle(WorldState.Lock lock) throws IOException {
        if (lock == null) return;
        int landed = pending.size() - 1;
        while (landed >= 0 && !landed(lock, pending.get(landed))) landed--;
        for (; landed >= 0; landed--) pointed();
    }

    /** Whether packs were made and not all pointed at. */
    boolean hasPending() {
        return !pending.isEmpty();
    }

    /** A copy was brought to a pack by downloading: that is what storage has now. */
    void downloaded(Manifest m) throws IOException {
        dropPending();
        sent = m;
        sent.save(dir.resolve("sent.manifest"));
    }

    /** What was not sent is dropped: it stays only in the world kept as a copy. */
    void dropPending() throws IOException {
        pending.clear();
        staged = null;
        Copier.deleteAll(outbox);
        Files.createDirectories(outbox);
        Files.deleteIfExists(dir.resolve("staged.manifest"));
        Files.deleteIfExists(dir.resolve("pending.properties"));
    }

    /**
     * One save: first what is pending from before, then what changed since.
     *
     * @param scan   finds what changed and writes it with the sink; called once nothing is pending
     * @param lock   the lock as last seen, held by this computer
     * @param repack {@code before} of a repack request, 0 none
     */
    Result save(WorldState.Lock lock, long term, Scan scan, long repack) throws IOException {
        return save(lock, term, scan, repack, (done, total) -> {});
    }

    /** What a save has sent: bytes of its packs that were pointed at, of all it has to send. */
    interface Sent {
        void sent(long done, long total);
    }

    /** As {@link #save(WorldState.Lock, long, Scan, long)}, telling {@code told} as each pack is pointed at. */
    Result save(WorldState.Lock lock, long term, Scan scan, long repack, Sent told) throws IOException {
        WorldState.Lock at = lock;
        List<WorldState.Request> requests = List.of();
        int changed = 0;
        List<String> leftOut = List.of();
        boolean complete = true;
        boolean unread = false;
        settle(at);
        String head = at.head() == null ? "" : at.head();
        if (!pending.isEmpty()) {
            // Our own cut-off save goes on only where the lock still is, and as its next pack: after a
            // rollback the gate names another pack, and the pending one would block every save.
            if (!firstPrev().equals(head) || Fields.seqOf(pending.get(0).name) != at.nextSeq()) {
                dropPending();
            } else if (pendingTerm != term) {
                retag(term);
            }
        }
        boolean older = !pending.isEmpty();
        if (!older) {
            // A delta counts only over the pack it was made from.
            if (at.head() != null && !sent.head.equals(head)) return new Result("not_at_head", at, List.of(), 0, List.of(), Map.of(), true, 0);
            // An empty manifest at a head: the rest of that save was dropped (dropTooLarge).
            boolean base = at.head() == null || sent.chunks.isEmpty() && sent.files.isEmpty();
            Manifest from = base ? new Manifest() : sent;
            Packer packer = new Packer(at.nextSeq(), term, at.head() == null ? "" : at.head(), base);
            Scanner.Result r;
            try {
                r = scan.run(from, repack, packer);
                packer.finish();
            } catch (IOException | RuntimeException e) {
                packer.abandon();
                throw e;
            }
            changed = r.changed();
            leftOut = r.leftOut();
            complete = r.complete();
            unread = r.unread();
            if (packer.made.isEmpty()) {
                // Nothing changed: the manifest still learns where things are on this disk.
                r.next().head = sent.head;
                sent = r.next();
                sent.save(dir.resolve("sent.manifest"));
                if (at.syncedAt() >= 0 && gate.now() - at.syncedAt() < SYNC_AFTER_S) return new Result("", at, List.of(), 0, leftOut, Map.of(), complete, sent.size(), unread);
                try {
                    Map<?, ?> a = gate.post(world, "/synced", body("rev", at.rev(), "term", term, "head", at.head()));
                    return new Result("", WorldState.Lock.read(Fields.map(a, "lock")), WorldState.Request.all(a), 0, leftOut, a, complete, sent.size(), unread);
                } catch (Gate.Refused e) {
                    return new Result(e.code, null, List.of(), 0, leftOut, e.body, complete, 0);
                }
            }
            staged = r.next();
            staged.head = packer.made.get(packer.made.size() - 1).name;
            staged.save(dir.resolve("staged.manifest"));
            pending.addAll(packer.made);
            pendingTerm = term;
            savePending();
        }
        long size = staged.size();
        int again = 0;
        long total = 0;
        for (Pending p : pending) total += p.length;
        long done = 0;
        told.sent(0, total);
        while (!pending.isEmpty()) {
            Pending p = pending.get(0);
            Path file = outbox.resolve(p.name + ".pack");
            boolean pointing = false;
            try {
                Map<?, ?> u = gate.post(world, "/upload", body("term", term, "length", p.length, "sha256", HexFormat.of().formatHex(p.sha)));
                if (!p.name.equals(Fields.text(u, "pack", 33))) {
                    // The lock moved on: by our own point whose answer was lost, or by a rollback or
                    // another host, and then this pack can never be pointed at.
                    WorldState.Lock now = WorldState.Lock.read(Fields.map(gate.get(world, ""), "lock"));
                    if (now != null && landed(now, p)) {
                        at = now;
                        pointed();
                        continue;
                    }
                    dropPending();
                    return new Result("wrong_pack", at, requests, changed, leftOut, Map.of(), complete, 0);
                }
                try {
                    gate.put(gate.link(u, true), file, p.length);
                } catch (Gate.Refused e) {
                    // 412: an object of that name is stored already, of this length (the gate checked):
                    // an earlier try of ours whose answer was lost. Point decides whether it is ours.
                    if (e.status != 412) throw e;
                }
                pointing = true;
                Map<?, ?> a = gate.post(world, "/point", body("rev", at.rev(), "term", term, "pack", p.name, "prev", at.head(),
                        "length", p.length, "sha256", HexFormat.of().formatHex(p.sha), "base", p.base, "continues", p.continues, "size", size));
                WorldState.Lock l = WorldState.Lock.read(Fields.map(a, "lock"));
                if (l == null) throw new IOException("the gate's answer makes no sense");
                at = l;
                requests = WorldState.Request.all(a);
                done += p.length;
                pointed();
            } catch (Gate.Refused e) {
                WorldState.Lock now = WorldState.Lock.read(Fields.map(e.body, "lock"));
                if ((e.code.equals("conflict") || e.code.equals("wrong_pack")) && now != null) {
                    if (landed(now, p)) {
                        // Pointed already, by a try whose answer was lost.
                        at = now;
                        pointed();
                        continue;
                    }
                    if (e.code.equals("conflict") && again++ < 2 && ours(now, term) && Objects.equals(now.head(), at.head())) {
                        // Only the rev moved (an /opened or /synced crossed it): the same pack, at the gate's rev.
                        at = now;
                        continue;
                    }
                }
                // Only a pack the gate can never take is dropped. A too large one was sized as the world was when
                // it was made; /upload says too_large whatever the pack, and before it tells whether the lock
                // moved on, so there it stays. One refused as not_holder (the lock was given up, "Quit anyway")
                // goes on after the next claim, or is dropped at the top of save() if it no longer fits the
                // lock; a first upload of hours never starts from zero again.
                if (e.code.equals("wrong_pack")) dropPending();
                if (e.code.equals("too_large") && pointing) dropTooLarge(at);
                return new Result(e.code, at, requests, changed, leftOut, e.body, complete, 0);
            } catch (IOException e) {
                // The packs before this one moved the lock: the caller must learn of it.
                if (Objects.equals(at.head(), lock.head())) throw e;
                return new Result("offline", at, requests, changed, leftOut, Map.of(), false, 0);
            }
            told.sent(done, total);
        }
        Result r = new Result("", at, requests, changed, leftOut, Map.of(), complete, sent.size(), unread);
        if (!older) return r;
        // Those packs were made at an earlier save: what changed since goes too, or this is no whole save.
        long before = done;
        return andAgain(r, at, term, scan, repack, (d, t) -> told.sent(before + d, before + t));
    }

    /**
     * Another save right after {@code first}, which went: one result for both, which is what the second came
     * to. Also when that throws: {@code first} moved the lock, and may have brought requests.
     */
    Result andAgain(Result first, WorldState.Lock at, long term, Scan scan, long repack, Sent told) {
        Result r;
        try {
            r = save(at, term, scan, repack, told);
        } catch (IOException | RuntimeException e) {
            r = Result.of(e);
        }
        return new Result(r.code, r.lock != null ? r.lock : at, r.requests.isEmpty() ? first.requests : r.requests, first.changed + r.changed,
                r.leftOut.isEmpty() ? first.leftOut : r.leftOut, r.body, r.code.isEmpty() && r.complete, r.size, r.unread);
    }

    /**
     * The pending packs are over the world's limit: dropped, and the next save reads the world as it is then.
     * With a part of them pointed at, the lock's head is half a save that no manifest here describes: the
     * next save is a whole one ({@code base}) over it.
     */
    private void dropTooLarge(WorldState.Lock at) throws IOException {
        if (at.head() != null && !at.head().equals(sent.head)) {
            sent = new Manifest();
            sent.head = at.head();
            sent.save(dir.resolve("sent.manifest"));
        }
        dropPending();
    }

    /**
     * The lock's head is this pending pack, as its index line says: the same name, length and hash. A name
     * alone could be another save's that was made from an older lock.
     */
    private static boolean landed(WorldState.Lock l, Pending p) {
        if (!p.name.equals(l.head())) return false;
        for (WorldState.Line line : l.recent()) {
            if (line.pack().equals(p.name)) return line.length() == p.length && MessageDigest.isEqual(line.sha(), p.sha);
        }
        return false;
    }

    /** The lock is this computer's at this term. */
    private boolean ours(WorldState.Lock l, long term) {
        return l.heldBy(gate.publicKey()) && l.term() == term;
    }

    /**
     * The first pending pack is pointed at: it leaves the outbox, and the last one makes the staged manifest the
     * sent one. The pack goes last: a game killed before that finds it still pending, and {@link #settle} does
     * this again.
     */
    private void pointed() throws IOException {
        Pending p = pending.remove(0);
        if (pending.isEmpty() && staged != null) {
            sent = staged;
            staged = null;
            sent.save(dir.resolve("sent.manifest"));
        }
        savePending();
        try {
            if (pending.isEmpty()) Files.deleteIfExists(dir.resolve("staged.manifest"));
            Files.deleteIfExists(outbox.resolve(p.name + ".pack"));
        } catch (IOException e) {
            // Windows, while something reads it: cleanOutbox() deletes it.
        }
    }

    private String firstPrev() throws IOException {
        return Pack.prev(outbox.resolve(pending.get(0).name + ".pack"));
    }

    /**
     * A claim gave a new term: the pending packs get it, and their new names. Done again from the start when the
     * game was killed halfway: {@link #loadPending} finds the packs under either name, still of the old term.
     */
    private void retag(long term) throws IOException {
        String prev = null;
        for (int i = 0; i < pending.size(); i++) {
            Pending p = pending.get(i);
            String name = Fields.packName(Fields.seqOf(p.name), term);
            Path from = outbox.resolve(p.name + ".pack");
            Pack.retag(from, term, prev != null ? prev : firstPrev());
            byte[] sha = Gate.sha256(from);
            if (!name.equals(p.name)) PrivateFiles.place(from, outbox.resolve(name + ".pack"));
            // At once: when a later one fails, the next save finds this one under its new name.
            pending.set(i, new Pending(name, p.length, sha, p.base, p.continues));
            prev = name;
        }
        pendingTerm = term;
        if (staged != null) {
            staged.head = prev;
            // Entries keep their seqs; only names changed.
            staged.save(dir.resolve("staged.manifest"));
        }
        savePending();
    }

    static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    interface Scan {
        Scanner.Result run(Manifest from, long repack, Scanner.Sink sink) throws IOException;
    }

    /** The packs of one save: a new one each time the last is full, all but the last with {@code continues}. */
    private final class Packer implements Scanner.Sink {
        private final List<Pending> made = new ArrayList<>();
        private Pack.Writer w;
        private long seq;
        private final long term;
        private String prev;
        private boolean base;
        private String name;
        private long filled;

        Packer(long seq, long term, String prev, boolean base) {
            this.seq = seq;
            this.term = term;
            this.prev = prev;
            this.base = base;
        }

        @Override
        public long put(Pack.Entry e, byte[] data) throws IOException {
            if (w != null && (!w.fits(e) || filled + e.length() > packBytes)) close(true);
            if (w == null) {
                filled = 0;
                name = Fields.packName(seq, term);
                w = new Pack.Writer(outbox.resolve(name + ".pack"), worldBytes, seq, term, prev, base);
            }
            w.add(e, data);
            filled += e.length();
            return seq;
        }

        private void close(boolean continues) throws IOException {
            long length = w.finish(continues);
            w.close();
            w = null;
            Path f = outbox.resolve(name + ".pack");
            made.add(new Pending(name, length, Gate.sha256(f), base, continues));
            prev = name;
            base = false;
            seq++;
        }

        void finish() throws IOException {
            if (w != null) close(false);
        }

        void abandon() {
            try {
                if (w != null) w.close();
            } catch (IOException e) {
                // Deleted below.
            }
            for (Pending p : made) outbox.resolve(p.name + ".pack").toFile().delete();
            if (name != null) outbox.resolve(name + ".pack").toFile().delete();
        }
    }

    private void savePending() throws IOException {
        Path f = dir.resolve("pending.properties");
        if (pending.isEmpty()) {
            Files.deleteIfExists(f);
            return;
        }
        Properties p = new Properties();
        p.setProperty("term", String.valueOf(pendingTerm));
        p.setProperty("count", String.valueOf(pending.size()));
        for (int i = 0; i < pending.size(); i++) {
            Pending x = pending.get(i);
            p.setProperty(i + ".name", x.name);
            p.setProperty(i + ".length", String.valueOf(x.length));
            p.setProperty(i + ".sha", HexFormat.of().formatHex(x.sha));
            p.setProperty(i + ".base", String.valueOf(x.base));
            p.setProperty(i + ".continues", String.valueOf(x.continues));
        }
        StringWriter w = new StringWriter();
        p.store(w, null);
        Path side = dir.resolve("pending.properties.tmp");
        Files.writeString(side, w.toString(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
                StandardOpenOption.SYNC);
        PrivateFiles.place(side, f);
    }

    /** The name a listed pack has now: a {@link #retag} that was cut off may have given it its new one. */
    private String nameNow(String listed) throws IOException {
        if (!Fields.isPack(listed)) throw new IOException("pending");
        if (Files.exists(outbox.resolve(listed + ".pack"))) return listed;
        try (DirectoryStream<Path> same = Files.newDirectoryStream(outbox, listed.substring(0, 17) + "*.pack")) {
            for (Path p : same) {
                String name = p.getFileName().toString().replace(".pack", "");
                if (Fields.isPack(name) && Fields.termOf(name) > Fields.termOf(listed)) return name;
            }
        }
        throw new IOException("pending");
    }

    /**
     * Deletes the packs that are not pending: pointed at, or never finished. Only old ones: another game on this
     * computer may be writing packs here that it has not listed yet.
     */
    private void cleanOutbox() {
        Set<String> keep = new HashSet<>();
        for (Pending p : pending) keep.add(p.name + ".pack");
        try (DirectoryStream<Path> all = Files.newDirectoryStream(outbox)) {
            for (Path p : all) {
                if (keep.contains(p.getFileName().toString())) continue;
                if (System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis() > LEFT_OVER_AFTER) Files.deleteIfExists(p);
            }
        } catch (IOException | DirectoryIteratorException e) {
            // At the next start.
        }
    }

    private void loadPending() {
        try {
            Path f = dir.resolve("pending.properties");
            if (!Files.exists(f)) {
                cleanOutbox();
                return;
            }
            Properties p = new Properties();
            p.load(new StringReader(Files.readString(f, StandardCharsets.UTF_8)));
            pendingTerm = Long.parseLong(p.getProperty("term"));
            int n = Integer.parseInt(p.getProperty("count"));
            for (int i = 0; i < n && i < 100_000; i++) {
                String name = nameNow(p.getProperty(i + ".name"));
                pending.add(new Pending(name, Long.parseLong(p.getProperty(i + ".length")), HexFormat.of().parseHex(p.getProperty(i + ".sha")),
                        Boolean.parseBoolean(p.getProperty(i + ".base")), Boolean.parseBoolean(p.getProperty(i + ".continues"))));
            }
            staged = Manifest.load(dir.resolve("staged.manifest"));
            // By its seq: a retag that was cut off changed the term in only some of the names.
            if (!pending.isEmpty() && (!Fields.isPack(staged.head)
                    || Fields.seqOf(staged.head) != Fields.seqOf(pending.get(pending.size() - 1).name))) throw new IOException("staged");
            cleanOutbox();
        } catch (IOException | RuntimeException e) {
            pending.clear();
            staged = null;
        }
    }
}
