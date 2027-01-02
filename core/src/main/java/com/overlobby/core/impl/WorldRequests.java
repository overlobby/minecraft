package com.overlobby.core.impl;

import static com.overlobby.core.impl.WorldsContext.now;
import static com.overlobby.core.impl.WorldsContext.wall;

import com.overlobby.core.WorldHooks;
import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds.Access;
import com.overlobby.core.Worlds.AccessList;
import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.Mark;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * The hosted world's requests from the website (13.8), and what its host asks itself: rollbacks, restored
 * players, who may join (13.9). For the session {@link SharedWorlds} drives, on its threads: the session on
 * its thread for the session, files on the one for files, the gate on the core's pool.
 */
final class WorldRequests {
    /** {@code /done} the same way, for about 7 minutes: a request ends 15 minutes after it was made. */
    static final int DONE_TRIES = 10;
    /** A request this old, by the gate's clock, has ended whoever holds the lock (13.8). */
    private static final long REQUEST_ENDS_S = 3600;

    private final WorldsContext c;
    private final WorldMemory memory;
    private final WorldList list;
    private final SharedWorlds w;

    WorldRequests(WorldsContext c, WorldMemory memory, WorldList list, SharedWorlds w) {
        this.c = c;
        this.memory = memory;
        this.list = list;
        this.w = w;
    }

    void handle(WorldSession n, List<WorldState.Request> requests) {
        if (n.machine == null || n.machine.phase() != LockMachine.Phase.HOSTING) return;
        for (WorldState.Request q : requests) {
            if (!n.handled.add(q.id())) continue;
            switch (q.kind()) {
                case "hand_over" -> {
                    if (!n.inWorld(q.to())) {
                        done(n, q.id(), "refused", "not_in_world");
                    } else if (n.busy) {
                        done(n, q.id(), "refused", "busy");
                    } else {
                        // Reported with the release: done only once the last save worked (PROTOCOL 13.8).
                        n.handOverRequest = q.id();
                        n.handOverTo = q.to();
                        w.run(n, n.machine.quit(q.to(), now()));
                    }
                }
                case "rollback" -> {
                    // Done in an earlier session, whose report got lost.
                    if (q.id().equals(memory.remembered(n.id).getProperty("rewound", ""))) done(n, q.id(), "done", null);
                    else rollback(n, q.mark(), q.id(), null);
                }
                case "restore_player" -> {
                    UUID who;
                    try {
                        who = UUID.fromString(q.player());
                    } catch (IllegalArgumentException e) {
                        done(n, q.id(), "failed", null);
                        continue;
                    }
                    restore(n, who, q.mark(), q.id(), null);
                }
                case "let_in" -> letIn(n, q);
                case "repack" -> {
                    n.repack = q.before();
                    n.repackRequest = q.id();
                }
                default -> {}
            }
        }
    }

    /** A rollback's or a restore's result, to the game that asked for it; nothing for a request of the API. */
    private void answer(Consumer<Answer<Boolean>> then, String result, String reason) {
        if (then == null) return;
        c.tell(then, result.equals("done") ? new Answer<>(true, "") : new Answer<>(false, reason != null ? reason : result));
    }

    void done(WorldSession n, String request, String result, String reason) {
        Map<String, Object> b = doneBody(n.machine.term(), request, result, reason);
        String id = n.id;
        long session = n.begin;
        c.work.execute(() -> report(id, session, b, w.retryFirst, DONE_TRIES));
    }

    static Map<String, Object> doneBody(long term, String request, String result, String reason) {
        Map<String, Object> b = Saver.body("term", term, "request", request, "result", result);
        if (reason != null) b.put("reason", reason);
        return b;
    }

    /** Sends {@code /done}; again after {@code wait}, doubling to 60 s, while it may work later. On a worker. */
    private void report(String id, long session, Map<String, Object> b, long wait, int tries) {
        Gate.Refused busy = reportOnce(id, session, b);
        if (busy == null || tries <= 1) return;
        w.later(SharedWorlds.waitFor(wait, busy), () -> c.work.execute(() -> report(id, session, b, Math.min(wait * 2, LockMachine.RETRY_LAST), tries - 1)));
    }

    /**
     * One {@code /done}: null when it reached the gate or never will (no longer the holder, or a later session
     * of the world sent a claim), else why. On a worker.
     */
    Gate.Refused reportOnce(String id, long session, Map<String, Object> b) {
        if (!w.current(id, session)) return null;
        try {
            c.gate().post(id, "/done", b);
            return null;
        } catch (Gate.Refused e) {
            return SharedWorlds.again(e.code) ? e : null;
        } catch (IOException | RuntimeException e) {
            return new Gate.Refused(0, "offline", Map.of());
        }
    }

    private void letIn(WorldSession n, WorldState.Request q) {
        UUID player;
        try {
            player = UUID.fromString(q.player());
        } catch (IllegalArgumentException e) {
            done(n, q.id(), "failed", null);
            return;
        }
        // Newer than what this host did with the player before, but not than what it does from now on.
        Map<String, Unsent> before = new HashMap<>();
        for (AccessList l : AccessList.values()) {
            Unsent u = n.accessUnsent.get(key(l, player));
            if (u != null) before.put(key(l, player), u);
        }
        if (n.accessSending) n.accessWaiting.add(() -> letIn(n, q.id(), player, before));
        else letIn(n, q.id(), player, before);
    }

    private void letIn(WorldSession n, String request, UUID player, Map<String, Unsent> before) {
        n.accessSending = true;
        changeAccess(n, a -> new Access(a.version(), a.askToJoin(), without(a.removed(), player), without(a.blocked(), player)), x -> {
            if (x.ok()) {
                before.forEach((key, u) -> {
                    if (n.accessUnsent.remove(key, u)) u.tell(x);
                });
                took(n, x.value());
            }
            if (n.machine != null) done(n, request, x.ok() ? "done" : "failed", null);
            next(n, List.of());
        });
    }

    /** The change on its way was answered: the next goes, but for those of {@code tried}, which wait. */
    private void next(WorldSession n, List<Unsent> tried) {
        n.accessSending = false;
        Runnable waiting = n.accessWaiting.poll();
        if (waiting != null) waiting.run();
        // Whoever asked waits for an answer.
        else if (n.accessUnsent.values().stream().anyMatch(u -> !tried.contains(u) && !u.then.isEmpty())) send(n);
    }

    private static List<UUID> without(List<UUID> l, UUID u) {
        List<UUID> out = new ArrayList<>(l);
        out.remove(u);
        return List.copyOf(out);
    }

    private static List<UUID> with(List<UUID> l, UUID u) {
        if (l.contains(u)) return l;
        // At most 1,000 (PROTOCOL 13.9): the oldest goes.
        List<UUID> out = new ArrayList<>(l);
        out.add(u);
        while (out.size() > 1000) out.remove(0);
        return List.copyOf(out);
    }

    /** A change the host made, until the gate has it; those who asked are told how its first try went. */
    static final class Unsent {
        private final UnaryOperator<Access> edit;
        private final List<Consumer<Answer<Access>>> then = new ArrayList<>();

        private Unsent(UnaryOperator<Access> edit) {
            this.edit = edit;
        }

        private void tell(Answer<Access> a) {
            List<Consumer<Answer<Access>>> now = List.copyOf(then);
            then.clear();
            for (Consumer<Answer<Access>> t : now) t.accept(a);
        }
    }

    private static String key(AccessList list, UUID player) {
        return list + ":" + player;
    }

    /** The lists as the gate has them, with what it doesn't have yet; an answer older than the last is none. */
    private void took(WorldSession n, Access a) {
        if (w.session() != n || n.access != null && a.version() < n.access.version()) return;
        for (Unsent u : n.accessUnsent.values()) a = u.edit.apply(a);
        n.access = a;
        w.publish();
    }

    /** Counts at once, and goes to the gate until it has it or the session is over. {@code key}: what it changes. */
    private void change(WorldSession n, String key, UnaryOperator<Access> edit, Consumer<Answer<Access>> then) {
        if (n.machine == null || !LockMachine.HOLDING.contains(n.machine.phase())) {
            then.accept(new Answer<>(null, "not_holder"));
            return;
        }
        Unsent u = new Unsent(edit);
        Unsent was = n.accessUnsent.remove(key);
        if (was != null) {
            u.then.addAll(was.then);
            was.then.clear();
        }
        u.then.add(then);
        n.accessUnsent.put(key, u);
        if (n.access != null) took(n, n.access);
        send(n);
    }

    /** All that is unsent, in one change; one at a time. */
    private void send(WorldSession n) {
        if (n.accessSending || n.accessUnsent.isEmpty()) return;
        n.accessSending = true;
        List<Unsent> sent = List.copyOf(n.accessUnsent.values());
        changeAccess(n, all(sent), x -> {
            if (x.ok()) {
                n.accessUnsent.values().removeAll(sent);
                n.accessSendEvery = 5_000;
                took(n, x.value());
            } else {
                n.accessSendAt = now() + n.accessSendEvery;
                n.accessSendEvery = Math.min(n.accessSendEvery * 2, 60_000);
            }
            // While the lists were never read the change shows nowhere yet: those who asked hear of a later try.
            if (x.ok() || n.access != null || n.ended) for (Unsent u : sent) u.tell(x);
            next(n, sent);
        });
    }

    private static UnaryOperator<Access> all(List<Unsent> unsent) {
        return a -> {
            for (Unsent u : unsent) a = u.edit.apply(a);
            return a;
        };
    }

    /** What is unsent, tried once more before the lock is given up, for the next host; to run on a worker. */
    Runnable lastAccess(WorldSession n, long term) {
        if (n.accessUnsent.isEmpty()) return () -> {};
        List<Unsent> sent = List.copyOf(n.accessUnsent.values());
        return () -> {
            if (!w.current(n.id, n.begin)) return;
            Answer<Access> x = write(n.id, term, all(sent));
            // The world may yet go on here: what the gate has is not sent twice.
            if (x.ok()) w.onControl(() -> {
                n.accessUnsent.values().removeAll(sent);
                took(n, x.value());
                for (Unsent u : sent) u.tell(x);
            });
        };
    }

    /** The session has ended: nothing of it is sent any more. */
    void over(WorldSession n) {
        for (Unsent u : n.accessUnsent.values()) u.tell(new Answer<>(null, "not_holder"));
    }

    /** What the gate did not take goes again, after 5 s and then less often, while this game holds the world. */
    void sendAccessAgain(WorldSession n) {
        if (n.accessUnsent.isEmpty() || now() < n.accessSendAt || !LockMachine.HOLDING.contains(n.machine.phase())) return;
        send(n);
    }

    /**
     * Changes who may join the hosted world: read, changed, written at the version read; again after a
     * {@code conflict}, three times. {@code then} on the worlds' thread.
     */
    private void changeAccess(WorldSession n, UnaryOperator<Access> edit, Consumer<Answer<Access>> then) {
        if (n.machine == null || !LockMachine.HOLDING.contains(n.machine.phase())) {
            then.accept(new Answer<>(null, "not_holder"));
            return;
        }
        long term = n.machine.term();
        c.work.execute(() -> {
            Answer<Access> done = write(n.id, term, edit);
            w.onControl(() -> then.accept(done));
        });
    }

    /** On a worker; one at a time, so that an older change never goes over a newer one after a {@code conflict}. */
    private synchronized Answer<Access> write(String id, long term, UnaryOperator<Access> edit) {
        try {
            Gate g = c.gate();
            for (int tries = 0; tries < 3; tries++) {
                Access a = WorldState.access(g.get(id, "/access"));
                if (a == null) throw new IOException("the gate's answer makes no sense");
                Access next = edit.apply(a);
                try {
                    Map<?, ?> r = g.post(id, "/access", WorldState.accessBody(term, next));
                    long version = Fields.number(r, "version");
                    Access stored = new Access(version >= 0 ? version : next.version() + 1, next.askToJoin(), next.removed(), next.blocked());
                    memory.keepAccess(id, stored);
                    return new Answer<>(stored, "");
                } catch (Gate.Refused e) {
                    if (!e.code.equals("conflict")) throw e;
                }
            }
            return new Answer<>(null, "conflict");
        } catch (Gate.Refused e) {
            return new Answer<>(null, e.code);
        } catch (IOException | RuntimeException e) {
            return new Answer<>(null, "offline");
        }
    }

    /** Reads who may join the hosted world again, once it is open. */
    void refreshAccess(WorldSession n) {
        n.accessReading = true;
        n.accessAsked = now();
        c.work.execute(() -> {
            Access a = null;
            try {
                a = memory.readAccess(c.gate(), n.id);
            } catch (IOException | RuntimeException e) {
                // As before.
            }
            Access got = a;
            w.onControl(() -> {
                n.accessReading = false;
                if (w.session() == n && got != null) {
                    n.accessEvery = 5_000;
                    took(n, got);
                } else {
                    n.accessEvery = Math.min(n.accessEvery * 2, 60_000);
                }
            });
        });
    }

    /**
     * Without the lists nobody but the host gets in, as nobody knows who is blocked: they are read again,
     * after 5 s and then less often, until the gate answers.
     */
    void readAccessAgain(WorldSession n) {
        if (n.accessReading || now() - n.accessAsked < n.accessEvery) return;
        refreshAccess(n);
    }

    void changeAccess(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(then);
        w.onControl(() -> {
            WorldSession n = w.session();
            Consumer<Answer<Access>> told = a -> c.tell(then, a);
            if (n == null || n.playing) {
                told.accept(new Answer<>(null, "not_holder"));
                return;
            }
            change(n, key(list, player), a -> {
                List<UUID> removed = a.removed();
                List<UUID> blocked = a.blocked();
                if (list == AccessList.REMOVED) removed = add ? with(removed, player) : without(removed, player);
                else blocked = add ? with(blocked, player) : without(blocked, player);
                return new Access(a.version(), a.askToJoin(), removed, blocked);
            }, told);
        });
    }

    void askToJoin(boolean on, Consumer<Answer<Access>> then) {
        Objects.requireNonNull(then);
        w.onControl(() -> {
            WorldSession n = w.session();
            Consumer<Answer<Access>> told = a -> c.tell(then, a);
            if (n == null || n.playing) {
                told.accept(new Answer<>(null, "not_holder"));
                return;
            }
            change(n, "ask", a -> new Access(a.version(), on, a.removed(), a.blocked()), told);
        });
    }

    /** The gate's {@code /rollback} to this mark: the lock after it. */
    private WorldState.Lock rolledBack(Gate g, String id, long rev, long term, Mark target) throws IOException {
        try {
            WorldState.Lock after = WorldState.Lock.read(Fields.map(g.post(id, "/rollback", Saver.body("rev", rev, "term", term, "mark", target.seq())), "lock"));
            if (after == null) throw new IOException("answer");
            return after;
        } catch (Gate.Refused e) {
            throw e;
        } catch (IOException e) {
            // The gate may have rolled back and the answer been lost: the lock says so (as for a point).
            WorldState.State again = WorldState.State.read(g.get(id, ""));
            WorldState.Lock l = again == null ? null : again.lock();
            if (l == null || !l.heldBy(c.ownKey()) || l.term() != term || !target.pack().equals(l.whole())) throw e;
            return l;
        }
    }

    /**
     * The website's rewind for a world that is not open here yet ({@link LockMachine.Rewind}): the gate rewinds
     * it, and the copy follows before the game opens it. What was not sent went up before this, so the rewind
     * can be undone; {@code keep} where it could not.
     */
    void rewindBeforeOpen(WorldSession n, boolean keep) {
        n.busy = true;
        long term = n.machine.term();
        w.io.execute(() -> {
            WorldState.State at = null;
            boolean failed = false;
            try {
                at = rewind(n, term, keep);
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                c.log.warn("A rollback did not work (" + e.getClass().getSimpleName() + ").");
                failed = true;
            }
            WorldState.State st = at;
            boolean broke = failed;
            w.onControl(() -> {
                n.busy = false;
                if (w.session() != n || n.ended) return;
                if (broke) {
                    w.run(n, n.machine.rewindFailed());
                } else if (st == null) {
                    w.run(n, n.machine.notRewound(now()));
                } else {
                    n.last = st;
                    // What was refused is the world as it was before.
                    if (n.blockedCode.equals("too_large")) n.blockedUntil = 0;
                    n.clock.rewound();
                    w.run(n, n.machine.rewound(st.lock(), keep, now()));
                }
            });
        });
    }

    /** The state after the gate rewound the world as the website asked last; null: there is nothing to rewind. On the files thread. */
    private WorldState.State rewind(WorldSession n, long term, boolean keep) throws Exception {
        Gate g = c.gate();
        for (int tries = 0; ; tries++) {
            if (n.ended) return null;
            try {
                WorldState.State st = WorldState.State.read(g.get(n.id, ""));
                if (st == null) throw new IOException("answer");
                WorldState.Lock lock = st.lock();
                if (!lock.heldBy(c.ownKey()) || lock.term() != term) throw new IllegalStateException("the lock is not ours");
                // One the API ends by itself (13.8) is none.
                List<WorldState.Request> open = new ArrayList<>(st.requests().stream()
                        .filter(q -> q.kind().equals("rollback") && st.now() - q.at() < REQUEST_ENDS_S).toList());
                if (open.isEmpty()) return null;
                WorldState.Request q = open.get(0);
                for (WorldState.Request x : open) if (x.at() >= q.at()) q = x;
                open.remove(q);
                // What was asked before the last one would be undone by it.
                for (WorldState.Request x : open) report(n, x.id(), "failed", null);
                if (q.id().equals(memory.remembered(n.id).getProperty("rewound", ""))) {
                    // Done in an earlier session, whose report got lost.
                    report(n, q.id(), "done", null);
                    return null;
                }
                long mark = q.mark();
                Mark target = list.marks(n.id).stream().filter(x -> x.seq() == mark).findFirst().orElse(null);
                WorldState.Lock after = lock;
                try {
                    if (target == null) throw new Gate.Refused(404, "no_mark", Map.of());
                    // At the mark already: a rewind whose answer and report both got lost.
                    if (!target.pack().equals(lock.whole()) || !target.pack().equals(lock.head())) after = rolledBack(g, n.id, lock.rev(), term, target);
                } catch (Gate.Refused e) {
                    if (!e.code.equals("no_mark")) throw e;
                    report(n, q.id(), "refused", "no_mark");
                    return null;
                }
                memory.rewound(n.id, q.id());
                // All of it is stored: a game killed from here on has nothing to send.
                if (!keep) memory.unmarkHosting(n.id, n.folder);
                report(n, q.id(), "done", null);
                try {
                    WorldState.State now = WorldState.State.read(g.get(n.id, ""));
                    if (now != null && now.lock().term() == term && now.lock().rev() >= after.rev()) return now;
                } catch (IOException e) {
                    // As the gate answered.
                }
                return st.withLock(after);
            } catch (IOException e) {
                boolean again = !(e instanceof Gate.Refused r) || SharedWorlds.again(r.code) || r.code.equals("conflict");
                if (!again || tries >= 2) throw e;
                Thread.sleep(2_000L << tries);
            }
        }
    }

    /** {@code /done} for a request that is not to be done again. Any thread. */
    private void report(WorldSession n, String request, String result, String reason) {
        w.onControl(() -> {
            if (n.handled.add(request)) done(n, request, result, reason);
        });
    }

    /**
     * The whole world to a mark, as if its host pressed it: players wait, then it opens as at the mark. The
     * world stands still only once the files thread takes it up: a save on its way goes first, while the
     * game plays on.
     */
    void rollback(WorldSession n, long mark, String request, Consumer<Answer<Boolean>> then) {
        if (n.busy) {
            if (request != null) done(n, request, "refused", "busy");
            answer(then, "refused", "busy");
            return;
        }
        n.busy = true;
        WorldHooks h = c.hooks;
        w.io.execute(() -> {
            String[] result = {"failed", null};
            // What the game that asked is told, when it is not the result or reason of 13.8.
            String[] told = {null};
            boolean stood = false;
            boolean rolledBack = false;
            try {
                Gate g = c.gate();
                List<Mark> marks = list.marks(n.id);
                Mark target = marks.stream().filter(x -> x.seq() == mark).findFirst().orElse(null);
                if (target == null) {
                    result[0] = "refused";
                    result[1] = "no_mark";
                    throw new IOException("no mark");
                }
                long[] still = standStill(n);
                if (still == null) throw new IOException("no longer hosting");
                stood = true;
                long term = still[0];
                long repack = still[1];
                // What happened since goes up first, so the rollback can be undone. From the lock as the gate
                // has it now: a save that was on its way when this began has moved it on.
                if (!Boolean.TRUE.equals(SharedWorlds.await(h::stopSaving, w.hookWithin))) throw new IOException("the game did not stop saving");
                WorldState.State now = WorldState.State.read(g.get(n.id, ""));
                WorldState.Lock lock = now == null ? null : now.lock();
                if (lock == null || !lock.heldBy(c.ownKey()) || lock.term() != term) throw new IOException("the lock is not ours");
                SharedWorlds.StillScan scan = settled -> (from, rp, sink) -> Scanner.scan(n.folder, from, h::withoutHostPlayer, wall() / 1000, rp, settled, sink);
                Saver.Result r = SharedWorlds.saveStill(n.saver, lock, term, scan, repack, (done, total) -> {});
                // Whatever comes of the rollback, the next save goes on from here.
                w.onControl(() -> w.movedOn(n, r.lock()));
                if (!r.code().isEmpty()) throw new IOException("the last save did not work");
                if (!r.complete()) {
                    // What it would undo is not all saved: "Before a rewind" would not bring it back.
                    told[0] = "not_saved";
                    throw new IOException("the save before it is not whole");
                }
                WorldState.Lock at = r.lock() != null ? r.lock() : lock;
                WorldState.Lock after;
                try {
                    after = rolledBack(g, n.id, at.rev(), term, target);
                } catch (Gate.Refused e) {
                    if (e.code.equals("no_mark")) {
                        // Gone since it was listed (13.3): ended meanwhile.
                        result[0] = "refused";
                        result[1] = "no_mark";
                    }
                    throw e;
                }
                // Done at the gate: reported now, so that a crash below never rolls back twice.
                rolledBack = true;
                result[0] = "done";
                if (request != null) memory.rewound(n.id, request);
                String req = request;
                WorldState.Lock rolled = after;
                CompletableFuture<Boolean> closed = new CompletableFuture<>();
                w.onControl(() -> {
                    n.machine.lock(rolled);
                    if (n.last != null) n.last = n.last.withLock(rolled);
                    if (req != null) done(n, req, "done", null);
                    answer(then, "done", null);
                    // MOVING first: a close that reached the game before it would only kick the players.
                    w.moveAway(n);
                    w.hook(x -> x.close(Closing.RELOAD, "", () -> closed.complete(true)));
                });
                closed.get(LockMachine.HOOK_WITHIN, TimeUnit.MILLISECONDS);
                // The world on disk must be the lock's before anything is saved again (Saver: not_at_head).
                Manifest m = null;
                IOException last = null;
                for (int tries = 0; tries < 3 && m == null; tries++) {
                    try {
                        WorldState.State st = WorldState.State.read(g.get(n.id, ""));
                        if (st == null) throw new IOException("answer");
                        m = n.fetch.bringTo(n.folder, n.saver.sent(), after.whole(), st, st.copyLimit(), (d, t) -> {}, n.saver::downloaded);
                    } catch (IOException | Bytes.Malformed e) {
                        last = new IOException(e.getClass().getSimpleName());
                        Thread.sleep(2_000L << tries);
                    }
                }
                if (m == null) throw last;
                n.saver.downloaded(m);
                Manifest got = m;
                w.onControl(() -> {
                    if (w.session() != n || n.ended) return;
                    n.machine.copyAt(got.head);
                    w.reopen(n);
                });
            } catch (Exception e) {
                if (result[1] == null) c.log.warn("A rollback did not work (" + e.getClass().getSimpleName() + ").");
                if (rolledBack) {
                    // The gate rolled back but this world could not follow: it can't go on here.
                    w.onControl(() -> {
                        n.machine.unhold(now());
                        if (w.session() == n && n.machine != null) w.run(n, n.machine.giveUp());
                    });
                } else if (stood) {
                    w.onControl(() -> {
                        // Whether or not the game stopped saving, or did so late: on again.
                        w.hook(WorldHooks::resumeSaving);
                        w.hook(WorldHooks::resume);
                        n.machine.unhold(now());
                        if (w.session() == n) w.run(n, n.machine.reopened(true));
                    });
                }
            } finally {
                boolean reported = rolledBack;
                w.onControl(() -> {
                    n.busy = false;
                    if (request != null && !reported) done(n, request, result[0], result[1]);
                    if (!reported) answer(then, result[0], told[0] != null ? told[0] : result[1]);
                    w.publish();
                });
            }
        });
    }

    /**
     * Stands the hosted world still for a rollback, on the worlds' thread, and waits for it. On the one for files.
     *
     * @return its term and the repack asked for; null when the session no longer hosts it
     */
    private long[] standStill(WorldSession n) throws Exception {
        CompletableFuture<long[]> done = new CompletableFuture<>();
        w.onControl(() -> {
            if (w.session() != n || n.ended || n.machine == null || n.machine.phase() != LockMachine.Phase.HOSTING) {
                done.complete(null);
                return;
            }
            // Held until the world is open again: the download to an older pack takes long, without ticks.
            n.machine.hold();
            w.hook(WorldHooks::standStill);
            w.run(n, n.machine.shut());
            done.complete(new long[] {n.machine.term(), n.repack});
        });
        return done.get(LockMachine.HOOK_WITHIN, TimeUnit.MILLISECONDS);
    }

    /** One player's files from a mark: items, place, advancements, statistics (13.8). */
    void restore(WorldSession n, UUID player, long mark, String request, Consumer<Answer<Boolean>> then) {
        if (n.busy) {
            if (request != null) done(n, request, "refused", "busy");
            answer(then, "refused", "busy");
            return;
        }
        n.busy = true;
        WorldHooks h = c.hooks;
        boolean own = player.equals(c.minecraft);
        WorldState.State st = n.last;
        // The host's own player: the world closes and opens again, on purpose; held until it is open.
        if (own) n.machine.hold();
        w.io.execute(() -> {
            String result = "failed";
            String reason = null;
            boolean closedIt = false;
            try {
                List<Mark> marks = list.marks(n.id);
                Mark at = marks.stream().filter(x -> x.seq() == mark).findFirst().orElse(null);
                if (at == null) {
                    result = "refused";
                    reason = "no_mark";
                    throw new IOException("no mark");
                }
                String id = player.toString();
                Map<String, byte[]> files = n.fetch.find(at.pack(), st, p -> {
                    String name = p.substring(p.lastIndexOf('/') + 1);
                    return name.equals(id + ".dat") || name.equals(id + ".json");
                });
                CompletableFuture<Boolean> gone = new CompletableFuture<>();
                if (own) {
                    // The world closes and opens again: what the game has not written yet goes to disk first,
                    // or everybody's play since its last save would be lost.
                    if (!Boolean.TRUE.equals(SharedWorlds.await(h::stopSaving, w.hookWithin))) {
                        w.hook(WorldHooks::resumeSaving);
                        throw new IOException("the game did not stop saving");
                    }
                    closedIt = true;
                    w.onControl(() -> {
                        w.run(n, n.machine.shut());
                        // MOVING first, so the players wait and come back, as after a rollback.
                        w.moveAway(n);
                        w.hook(x -> x.close(Closing.RELOAD, "", () -> gone.complete(true)));
                    });
                } else {
                    h.kick(player, Closing.RESTORE, () -> gone.complete(true));
                }
                gone.get(LockMachine.HOOK_WITHIN, TimeUnit.MILLISECONDS);
                for (Map.Entry<String, byte[]> f : files.entrySet()) {
                    if (f.getValue() == null) Copier.delete(n.folder, f.getKey());
                    else Copier.writeFile(n.folder, f.getKey(), f.getValue());
                }
                result = "done";
            } catch (Exception e) {
                if (reason == null) c.log.warn("A player could not be restored (" + e.getClass().getSimpleName() + ").");
            } finally {
                String res = result;
                String why = reason;
                boolean reopenIt = closedIt;
                w.onControl(() -> {
                    // The world that closed opens again, restored or not; one that stayed open goes on.
                    if (own && reopenIt) w.reopen(n);
                    else if (own) n.machine.unhold(now());
                    n.busy = false;
                    if (request != null) done(n, request, res, why);
                    answer(then, res, why);
                    w.publish();
                });
            }
        });
    }
}
