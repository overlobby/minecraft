package com.overlobby.core.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;

/**
 * Which locations to connect to and which of them is in use. Takes the time and what happened,
 * and says what to do through {@link Out}; it has no clock, socket or thread.
 *
 * <ul>
 *   <li>One connection, or two ({@link Tuning}). When the one is lost another location is connected to
 *       at once. A better one gets a second connection until it is in use or turns out not to be better.
 *   <li>Two go to different sites: machines in one place tend to fail together. Two of one
 *       site only while no other can be reached.
 *   <li>A better one is brought up as backup first. It is used once it was clearly better for a
 *       minute and up for a minute, so the choice does not jump around.
 *   <li>The host may choose the site in use. The rules fill in while it can't be reached: a choice
 *       never takes a game offline.
 *   <li>At the start last time's are used at once, while all are measured.
 *   <li>Machines of one site that measure the same share the load: one is drawn per connection.
 * </ul>
 */
final class Links {
    static final long HOLD_DOWN = 60_000;
    static final long SUSTAIN = 60_000;
    static final long REPLACE_AFTER = 15_000;
    static final int REPLACE_SPREAD = 5_000;
    static final long ISOLATED_AFTER = 30_000;
    static final long STARTUP_GRACE = 3_000;
    static final long REMEASURE = 300_000;
    static final long REMEASURE_UNANSWERED = 30_000;
    /** One connection was lost: another location within this, not everybody at the same moment. */
    static final int MOVE_SPREAD = 1_000;
    /** How long a better location has to prove itself next to the only connection. */
    static final long TRIAL = 150_000;
    /** The only connection stays so long after another took over, for who is logging in. */
    static final long LINGER = 5_000;
    /** Added to the score of a full or draining location, so that it ranks last. */
    static final long LAST = 1_000_000;
    /** Machines of one site this close to the best of them count as equal. */
    static final long SAME_MS = 5;
    /** Pings on a connection that count for the choice, about a minute of them: fewer jump around too much. */
    static final int RTTS = 30;
    private static final long SLOWEST_US = 500_000;

    private static final long PROBE_WAIT = 2_000;
    private static final long UNKNOWN_RETRY = 2_000;
    private static final long UNKNOWN_HURRY = 60_000;
    /** Worse than any score, and small enough to calculate with. */
    private static final long NOT_MEASURED = 1L << 40;
    private static final int CHOSEN = 0;
    private static final int OTHER = 1;

    static final int UNKNOWN_KEY = 1;
    static final int TOO_OLD = 2;
    static final int FULL = 3;
    static final int DRAINING = 4;
    static final int SUSPENDED = 5;

    /** What to do. The answers come later, never from inside these calls. */
    interface Out {
        void connect(long slot, PopList.Pop pop);

        void disconnect(long slot);

        void role(long slot, boolean inUse, long epoch);

        void ping(PopList.Pop pop, byte[] packet);

        /** Measures how long a TCP connection takes: {@link #probed}. */
        void probe(PopList.Pop pop);
    }

    enum Phase { CONNECTING, WAITING, UP }

    static final class Candidate {
        final PopList.Pop pop;
        Round.Score score;
        /** It failed in use: not again before this. */
        long heldUntil = Long.MIN_VALUE;
        /** It said it is full or draining: last of all until this. */
        long lastUntil = Long.MIN_VALUE;

        Candidate(PopList.Pop pop) {
            this.pop = pop;
        }
    }

    static final class Slot {
        final long id;
        Candidate at;
        Phase phase = Phase.CONNECTING;
        /** The last answer was this refusal; 0: none. A new try does not change it. */
        int refusal;
        boolean draining;
        /** The average, to show. */
        long rttUs = -1;
        /** The newest, to choose by. */
        private final long[] rtts = new long[RTTS];
        private int rttCount;
        private long downSince;
        private long upSince;
        private long retryAt;
        private long moveAt;
        /** Of two while one is wanted: when this one goes, unless it is in use by then. */
        private long goesAt = Long.MAX_VALUE;
        /** Only opened to see whether it is better. */
        private boolean trial;
        private int failures;
        private final long replaceAfter;

        private Slot(long id, Candidate at, long now, int failures, long replaceAfter) {
            this.id = id;
            this.at = at;
            this.downSince = now;
            this.failures = failures;
            this.replaceAfter = replaceAfter;
        }

        boolean up() {
            return phase == Phase.UP;
        }

        private void rtt(long micros) {
            rttUs = rttUs < 0 ? micros : (rttUs * 7 + micros) / 8;
            rtts[rttCount++ % RTTS] = micros;
        }

        private void forgetRtt() {
            rttUs = -1;
            rttCount = 0;
        }

        private long quickest() {
            return Arrays.stream(rtts, 0, Math.min(rttCount, RTTS)).min().orElse(0);
        }

        /** One very slow ping counts for no more than {@link #SLOWEST_US} over the quickest. */
        private double average() {
            long most = quickest() + SLOWEST_US;
            return Arrays.stream(rtts, 0, Math.min(rttCount, RTTS)).map(us -> Math.min(us, most)).average().orElse(0);
        }

        /**
         * Clearly quicker on average, which congestion and loss at a location show in. How much is
         * clear goes by the quickest ping, the distance: an unsteady line makes both averages high.
         */
        private boolean clearlyBetterThan(Slot other) {
            return rttCount > 0 && other.rttCount > 0 && average() + quickest() / 4 + 5_000 < other.average();
        }
    }

    private final Out out;
    private final IntUnaryOperator random;
    private final LongSupplier nonces;
    private final List<Slot> slots = new ArrayList<>();
    /** How many connections: 1 or 2. */
    private int want;
    private List<Candidate> candidates = new ArrayList<>();
    private long now;
    private long nextSlot = 1;
    private long epoch;
    private Slot active;
    private boolean everActive;
    private long lastUp;
    private long hurryUntil;

    private Round round;
    private Map<Integer, Integer> probes;
    private long probesEnd;
    private long nextRound;
    private long retryRound = REMEASURE_UNANSWERED;
    private boolean measuredOnce;

    /** Failures of replaced connections, so that the waits keep growing while nothing works. */
    private final List<Integer> inherited = new ArrayList<>();
    private List<Candidate> recalled = new ArrayList<>();
    private String choice = "";
    /** The host just chose: move as soon as it is up, without waiting to be sure. */
    private boolean choicePending;
    /** The same, until it was tried once: also if its pings get no answer. */
    private boolean choiceUntried;
    private Candidate betterOne;
    private long betterSince;

    /**
     * @param want   how many connections, 1 or 2
     * @param random a number from 0 to below its argument
     */
    Links(List<PopList.Pop> pops, int want, long now, Out out, IntUnaryOperator random, LongSupplier nonces) {
        this.want = want;
        this.out = out;
        this.random = random;
        this.nonces = nonces;
        this.now = now;
        lastUp = now;
        nextRound = now;
        hurryUntil = now + UNKNOWN_HURRY;
        for (PopList.Pop p : pops) if (p.usable()) candidates.add(new Candidate(p));
    }

    List<Slot> slots() {
        return slots;
    }

    List<Candidate> candidates() {
        return candidates;
    }

    Slot active() {
        return active;
    }

    /** From now on so many connections. */
    void want(int n, long now) {
        this.now = now;
        if (n == want) return;
        want = n;
        for (Slot s : slots) {
            s.trial = false;
            s.goesAt = want == 1 ? now : Long.MAX_VALUE;
        }
    }

    boolean measuring() {
        return !measuredOnce;
    }

    /** What is measured so far, also while the first round runs. */
    Round.Score score(Candidate c) {
        if (c.score != null || measuredOnce || round == null) return c.score;
        return round.scores()[candidates.indexOf(c)];
    }

    private Slot slot(long id) {
        for (Slot s : slots) if (s.id == id) return s;
        return null;
    }

    // What happened.

    void up(long id, long now) {
        this.now = now;
        Slot s = slot(id);
        if (s == null || s.up()) return;
        boolean alone = slots.stream().noneMatch(Slot::up);
        if (alone && now - lastUp >= ISOLATED_AFTER) {
            // What comes back first after an outage is rarely the closest.
            nextRound = now;
            retryRound = REMEASURE_UNANSWERED;
        }
        s.phase = Phase.UP;
        s.refusal = 0;
        s.draining = false;
        s.forgetRtt();
        s.upSince = now;
        lastUp = now;
    }

    /** A connection ended, or could not be made. */
    void down(long id, long now) {
        this.now = now;
        Slot s = slot(id);
        if (s == null || s.phase == Phase.WAITING) return;
        s.refusal = 0;
        ended(s);
        retryIn(s, 1_000, 30_000);
    }

    void refused(long id, int code, long now) {
        this.now = now;
        Slot s = slot(id);
        if (s == null || s.phase == Phase.WAITING) return;
        ended(s);
        s.refusal = code;
        if (code == FULL || code == DRAINING) s.at.lastUntil = now + REMEASURE;
        if (code == UNKNOWN_KEY && now < hurryUntil) {
            s.retryAt = now + UNKNOWN_RETRY;
        } else if (forTheKey(code)) {
            retryIn(s, 10_000, 120_000);
        } else {
            retryIn(s, 1_000, 30_000);
        }
    }

    /** Says something about this mod, not about the location. */
    private static boolean forTheKey(int refusal) {
        return refusal == UNKNOWN_KEY || refusal == TOO_OLD || refusal == SUSPENDED;
    }

    /** The location is about to stop. While nothing else works the connection is still used. */
    void draining(long id, long now) {
        this.now = now;
        Slot s = slot(id);
        if (s == null) return;
        s.draining = true;
        s.at.lastUntil = now + REMEASURE;
    }

    void rtt(long id, long micros) {
        Slot s = slot(id);
        if (s != null) s.rtt(micros);
    }

    /** The key was just made known to the locations: a refusal is about to be out of date. */
    void registered(long now) {
        this.now = now;
        hurryUntil = now + UNKNOWN_HURRY;
        for (Slot s : slots) {
            if (s.phase == Phase.WAITING && s.refusal == UNKNOWN_KEY) {
                s.failures = 0;
                s.retryAt = now;
            }
        }
    }

    boolean measured(long now, byte[] packet, int len) {
        return round != null && round.received(now, packet, len);
    }

    /** A TCP connection to the location took this long. */
    void probed(int pop, int ms) {
        if (probes != null) probes.put(pop, ms);
    }

    private void ended(Slot s) {
        if (s.up()) {
            if (now - s.upSince >= 10_000) s.failures = 0;
            s.downSince = now;
            if (slots.stream().noneMatch(o -> o != s && o.up())) lastUp = now;
        }
        s.phase = Phase.WAITING;
        s.moveAt = now + random.applyAsInt(MOVE_SPREAD);
        s.draining = false;
        s.forgetRtt();
        if (active == s) {
            s.at.heldUntil = now + HOLD_DOWN;
            active = null;
        }
    }

    /** Half to one and a half times the wait: those who lost a location together must not return together. */
    private void retryIn(Slot s, long base, long cap) {
        long wait = Math.min(base << Math.min(s.failures, 16), cap);
        s.failures++;
        s.retryAt = now + wait * (500 + random.applyAsInt(1001)) / 1000;
    }

    // What the host and the list say.

    /** The site to use from now on; empty: the best one. */
    void choose(String site, long now) {
        this.now = now;
        choice = site;
        choicePending = !site.isEmpty() && (active == null || rank(active.at) != CHOSEN);
        choiceUntried = choicePending;
        betterOne = null;
        for (Slot s : slots) {
            if (s.phase == Phase.WAITING && rank(s.at) == CHOSEN) {
                s.failures = 0;
                s.retryAt = now;
            }
        }
        for (Candidate c : candidates) {
            if (rank(c) == CHOSEN) {
                // Try it now, whatever happened to it before.
                c.heldUntil = Long.MIN_VALUE;
                if (c.score == null) nextRound = now;
            }
        }
    }

    /**
     * Connects to last time's without waiting for the first measurement. Those no longer in the
     * list are left out: only the list says what may be dialled.
     *
     * @param last from {@link #linked}: per connection the machines that were as good
     */
    void recall(List<List<Integer>> last) {
        if (measuredOnce) return;
        List<List<Integer>> groups = new ArrayList<>(last);
        if (!choice.isEmpty()) {
            List<Integer> chosen = candidates.stream().filter(c -> rank(c) == CHOSEN).map(c -> c.pop.id()).toList();
            groups.removeIf(g -> g.stream().anyMatch(chosen::contains));
            groups.add(0, chosen);
        }
        recalled = new ArrayList<>();
        for (List<Integer> g : groups) {
            List<Candidate> known = candidates.stream().filter(c -> g.contains(c.pop.id())).toList();
            if (known.isEmpty() || recalled.size() >= want) continue;
            Candidate c = known.get(random.applyAsInt(known.size()));
            if (recalled.stream().noneMatch(r -> r == c || sameSite(r, c))) recalled.add(c);
        }
    }

    /** The one in use and its equals, then the backup's. Empty while none is in use. */
    List<List<Integer>> linked() {
        List<List<Integer>> all = new ArrayList<>();
        if (active == null) return all;
        all.add(asGoodAs(active.at));
        for (Slot s : slots) if (s != active && usable(s)) all.add(asGoodAs(s.at));
        return all;
    }

    private List<Integer> asGoodAs(Candidate c) {
        List<Integer> ids = new ArrayList<>(List.of(c.pop.id()));
        long best = candidates.stream().filter(o -> o == c || sameSite(o, c)).mapToLong(this::value).min().orElse(0);
        for (Candidate o : candidates) {
            if (o != c && sameSite(o, c) && o.score != null && value(o) - best <= SAME_MS) ids.add(o.pop.id());
        }
        return ids;
    }

    /** A newer list. Connections to machines still in it go on. */
    void setPops(List<PopList.Pop> pops, long now) {
        this.now = now;
        Map<Integer, Candidate> old = new HashMap<>();
        for (Candidate c : candidates) old.put(c.pop.id(), c);
        Map<Candidate, Candidate> moved = new HashMap<>();
        List<Candidate> next = new ArrayList<>();
        for (PopList.Pop p : pops) {
            if (!p.usable()) continue;
            Candidate n = new Candidate(p);
            Candidate o = old.get(p.id());
            if (o != null && sameMachine(o.pop, p)) {
                n.score = o.score;
                n.heldUntil = o.heldUntil;
                n.lastUntil = o.lastUntil;
                moved.put(o, n);
            }
            next.add(n);
        }
        candidates = next;
        round = null;
        probes = null;
        recalled = new ArrayList<>(recalled.stream().map(moved::get).filter(c -> c != null).toList());
        betterOne = moved.get(betterOne);
        for (Slot s : List.copyOf(slots)) {
            s.at = moved.getOrDefault(s.at, s.at);
            if (!candidates.contains(s.at)) close(s);
        }
    }

    private static boolean sameMachine(PopList.Pop a, PopList.Pop b) {
        return a.host().equals(b.host()) && a.port() == b.port() && java.util.Arrays.equals(a.addrs().get(0), b.addrs().get(0));
    }

    // Timers and decisions.

    long nextWakeup() {
        long t = now + 1_000;
        for (Slot s : slots) {
            if (s.phase == Phase.WAITING) t = Math.min(t, want == 1 && s.moveAt > now ? Math.min(s.moveAt, s.retryAt) : s.retryAt);
        }
        if (probes == null) t = Math.min(t, round != null ? round.nextWakeup() : nextRound);
        return Math.max(t, now + 1);
    }

    void poll(long now, long wallMs) {
        this.now = now;
        measure();
        if (measuredOnce && want == 1) moveOn();
        for (Slot s : slots) {
            if (s.phase == Phase.WAITING && now >= s.retryAt) {
                s.phase = Phase.CONNECTING;
                out.connect(s.id, s.at.pop);
            }
        }
        maintain();
        chooseActive(wallMs);
    }

    private void measure() {
        if (probes != null) {
            if (probes.size() < candidates.size() && now < probesEnd) return;
            Round.Score[] scores = new Round.Score[candidates.size()];
            for (int i = 0; i < scores.length; i++) {
                Integer ms = probes.get(candidates.get(i).pop.id());
                if (ms != null) scores[i] = new Round.Score(ms, 0, false);
            }
            probes = null;
            finish(scores);
            return;
        }
        if (round == null && now >= nextRound) {
            round = new Round(now, candidates.stream().mapToInt(c -> c.pop.id()).toArray());
        }
        if (round == null) return;
        for (Round.Ping p : round.poll(now, nonces)) out.ping(candidates.get(p.candidate()).pop, p.packet());
        if (!round.done(now)) return;
        Round.Score[] scores = round.scores();
        round = null;
        for (Round.Score s : scores) {
            if (s != null) {
                finish(scores);
                return;
            }
        }
        // UDP seems to be blocked here.
        probes = new HashMap<>();
        probesEnd = now + PROBE_WAIT;
        for (Candidate c : candidates) out.probe(c.pop);
    }

    private void finish(Round.Score[] scores) {
        boolean all = true;
        for (int i = 0; i < scores.length; i++) {
            candidates.get(i).score = scores[i];
            all &= scores[i] != null;
        }
        if (all) {
            retryRound = REMEASURE_UNANSWERED;
            nextRound = now + REMEASURE;
        } else {
            nextRound = now + retryRound;
            retryRound = Math.min(retryRound * 2, REMEASURE);
        }
        measuredOnce = true;
        recalled = new ArrayList<>();
    }

    private boolean last(Candidate c) {
        return now < c.lastUntil || c.score != null && c.score.draining();
    }

    private boolean held(Candidate c) {
        return now < c.heldUntil;
    }

    private long value(Candidate c) {
        if (c.score == null) return NOT_MEASURED;
        return c.score.value() + (!c.score.draining() && now < c.lastUntil ? LAST : 0);
    }

    private int rank(Candidate c) {
        return !choice.isEmpty() && c.pop.isAt(choice) && !last(c) ? CHOSEN : OTHER;
    }

    private static boolean sameSite(Candidate a, Candidate b) {
        return !a.pop.site().isEmpty() && a.pop.site().equals(b.pop.site());
    }

    /** In the site of another connection than {@code except}, and no more wanted than that one. */
    private boolean sharesSite(Candidate c, Slot except) {
        return slots.stream().anyMatch(s -> s != except && sameSite(s.at, c) && rank(s.at) <= rank(c));
    }

    /** Candidates without a connection, best first. */
    private List<Candidate> free() {
        List<Candidate> l = new ArrayList<>(candidates);
        l.removeIf(c -> slots.stream().anyMatch(s -> s.at == c));
        l.sort(Comparator.comparing(this::held)
                // Of those that failed, the one that had the most time since.
                .thenComparing(c -> held(c) ? c.heldUntil : 0)
                .thenComparing(c -> !worthATry(c))
                .thenComparing(this::rank)
                .thenComparing(this::value));
        return l;
    }

    /** It answered, or the host just asked for it. */
    private boolean worthATry(Candidate c) {
        return c.score != null || choiceUntried && rank(c) == CHOSEN;
    }

    /** One of those that are as good as this one in its site. */
    private Candidate draw(Candidate c, List<Candidate> free) {
        if (c.score == null) return c;
        List<Candidate> as = free.stream()
                .filter(o -> o == c || sameSite(o, c) && !held(o) && o.score != null && value(o) - value(c) <= SAME_MS)
                .toList();
        return as.get(random.applyAsInt(as.size()));
    }

    private Candidate nextCandidate(List<Candidate> justLeft) {
        List<Candidate> free = free();
        free.removeAll(justLeft);
        for (Candidate c : free) {
            if (!held(c) && c.score != null && !last(c) && !sharesSite(c, null)) return draw(c, free);
        }
        return free.isEmpty() ? null : draw(free.get(0), free);
    }

    private Slot open(Candidate c, int failures) {
        Slot s = new Slot(nextSlot++, c, now, failures, REPLACE_AFTER + random.applyAsInt(REPLACE_SPREAD));
        slots.add(s);
        out.connect(s.id, c.pop);
        return s;
    }

    private void close(Slot s) {
        slots.remove(s);
        if (active == s) active = null;
        out.disconnect(s.id);
    }

    private static boolean usable(Slot s) {
        return s.up() && !s.draining;
    }

    private void maintain() {
        if (!measuredOnce) {
            for (Candidate c : recalled) {
                if (slots.stream().noneMatch(s -> s.at == c)) open(c, 0);
            }
            return;
        }
        if (want == 1) {
            one();
            return;
        }
        // A key that is unknown, suspended or too old is so everywhere: asking others gives the same
        // answer, so the connections keep their waits.
        boolean refusedEverywhere = slots.stream()
                .allMatch(s -> forTheKey(s.refusal));
        List<Candidate> justLeft = new ArrayList<>();
        if (candidates.size() > slots.size() && !refusedEverywhere) {
            boolean roomElsewhere = free().stream().anyMatch(c -> !held(c) && c.score != null && !last(c));
            Slot keep = slots.stream().anyMatch(Links::usable) ? null : lastResort();
            for (Slot s : List.copyOf(slots)) {
                boolean turnedAway = !s.up() && (s.refusal == FULL || s.refusal == DRAINING) && roomElsewhere;
                boolean lost = !s.up() && now - s.downSince >= s.replaceAfter;
                boolean leaving = s.up() && s.draining && s != active && s != keep;
                if (!turnedAway && !lost && !leaving) continue;
                if (rank(s.at) == CHOSEN) choiceUntried = false;
                s.at.heldUntil = now + HOLD_DOWN;
                justLeft.add(s.at);
                inherited.add(s.failures);
                close(s);
            }
        }
        while (slots.size() < want) {
            Candidate c = nextCandidate(justLeft);
            // With one to spare the second of two opens at the next poll.
            if (c == null) break;
            open(c, inherited.isEmpty() ? 0 : inherited.remove(inherited.size() - 1));
        }
        rebalance();
    }

    /**
     * Brings a clearly better location up as backup; {@link #chooseActive} then decides whether to
     * move to it. It must be outside the other connection's site, unless the backup is in it too
     * because nothing else could be reached: then anything that can be reached elsewhere is better.
     */
    private void rebalance() {
        if (slots.size() < want || candidates.size() <= want) return;
        Slot backup = slots.stream().filter(s -> s != active).max(this::byPreference).orElse(null);
        if (backup == null) return;
        List<Candidate> free = free();
        free.removeIf(this::held);
        Candidate elsewhere = free.stream().filter(c -> !sharesSite(c, backup)).findFirst().orElse(null);
        boolean together = sharesSite(backup.at, backup);
        boolean separates = together && elsewhere != null && elsewhere.score != null;
        Candidate c = together && !separates ? (free.isEmpty() ? null : free.get(0)) : elsewhere;
        if (c == null) return;
        int byRank = Integer.compare(rank(c), rank(backup.at));
        boolean better = byRank < 0 ? worthATry(c) : byRank == 0 && value(c) * 5 / 4 + 5 < value(backup.at);
        if (!separates && !better) return;
        int failures = backup.failures;
        close(backup);
        open(draw(c, free), failures);
    }

    // With one connection.

    /**
     * The only connection was lost, or can't be made: another location at once, if one is known to answer
     * and has not failed lately. Else at each retry the one that had the most time since it failed.
     */
    private void moveOn() {
        if (slots.size() != 1) return;
        Slot s = slots.get(0);
        // A key that is unknown, suspended or too old is so everywhere.
        if (s.up() || forTheKey(s.refusal)) return;
        List<Candidate> free = free();
        if (free.isEmpty()) return;
        Candidate c = free.get(0);
        boolean good = !held(c) && c.score != null && !last(c);
        // Last time's, and it does not answer now.
        boolean hopeless = s.phase == Phase.CONNECTING && !worthATry(s.at);
        if (!(good && (hopeless || s.phase == Phase.WAITING && now >= s.moveAt) || s.phase == Phase.WAITING && now >= s.retryAt)) return;
        if (rank(s.at) == CHOSEN) choiceUntried = false;
        s.at.heldUntil = now + HOLD_DOWN;
        close(s);
        // The waits grow only once all were tried.
        open(draw(c, free), good ? Math.max(0, s.failures - 1) : s.failures);
    }

    /** Sees to it that there is one connection, and a second only for a move to a better location. */
    private void one() {
        Slot main = active != null && active.up() ? active : slots.stream().filter(Slot::up).findFirst().orElse(null);
        Candidate better = main == null ? null : better(main);
        for (Slot s : List.copyOf(slots)) {
            if (s == main || slots.size() == 1) continue;
            boolean failed = s.phase == Phase.WAITING;
            // The host chose a place meanwhile.
            boolean outdone = better != null && rank(better) < Math.min(rank(s.at), rank(main.at));
            if (!failed && !outdone && now < s.goesAt) continue;
            if (failed && rank(s.at) == CHOSEN) choiceUntried = false;
            if (failed || s.trial && !outdone) s.at.heldUntil = now + (rank(s.at) == CHOSEN ? HOLD_DOWN : REMEASURE);
            close(s);
        }
        if (slots.isEmpty()) {
            Candidate c = nextCandidate(List.of());
            if (c != null) open(c, 0);
        } else if (slots.size() == 1 && main != null) {
            better = better(main);
            if (better == null) return;
            Slot s = open(draw(better, free()), 0);
            s.trial = true;
            s.goesAt = now + TRIAL;
        }
    }

    /** Clearly better than this connection as far as measured, or any that works while this one drains. */
    private Candidate better(Slot than) {
        List<Candidate> free = free();
        free.removeIf(this::held);
        if (free.isEmpty()) return null;
        Candidate c = free.get(0);
        if (!worthATry(c)) return null;
        if (than.draining) return last(c) ? null : c;
        int byRank = Integer.compare(rank(c), rank(than.at));
        return byRank < 0 || byRank == 0 && value(c) * 5 / 4 + 5 < value(than.at) ? c : null;
    }

    /** Best first. */
    private int byPreference(Slot a, Slot b) {
        return Comparator.<Slot>comparingInt(s -> rank(s.at))
                .thenComparingLong(s -> value(s.at))
                .thenComparingInt(s -> order(s.at))
                .compare(a, b);
    }

    private int order(Candidate c) {
        int r = recalled.indexOf(c);
        return r >= 0 ? r : candidates.indexOf(c);
    }

    /** The connection to use when all that are up are draining. */
    private Slot lastResort() {
        if (active != null && active.up()) return active;
        return slots.stream().filter(Slot::up).findFirst().orElse(null);
    }

    private void chooseActive(long wallMs) {
        Slot cur = active != null && usable(active) ? active : null;
        // One that works is only left for what the connections themselves measure: they ping all the time.
        Slot best = slots.stream()
                .filter(s -> usable(s) && (cur == null || s != cur && !held(s.at) && rank(s.at) <= rank(cur.at) && (!last(s.at) || last(cur.at))))
                .min(Comparator.<Slot, Boolean>comparing(s -> held(s.at)).thenComparing(this::byPreference))
                .orElse(cur == null ? lastResort() : null);
        if (best == null || best == active) {
            // Nothing, no other, or draining and still all there is.
            betterOne = null;
            return;
        }
        if (cur == null) {
            if (!everActive && now - best.upSince < STARTUP_GRACE) {
                // The most wanted one may still be connecting, or about to ask again whether the key is known.
                Slot wanted = slots.stream().min(this::byPreference).orElse(best);
                if (wanted != best && (wanted.phase == Phase.CONNECTING || wanted.refusal == UNKNOWN_KEY)) return;
            }
            activate(best, wallMs);
            return;
        }
        int byRank = Integer.compare(rank(best.at), rank(cur.at));
        boolean sure = sustained(byRank < 0 || best.clearlyBetterThan(cur) ? best.at : null);
        if (sure && now - best.upSince >= HOLD_DOWN || choicePending && byRank < 0) activate(best, wallMs);
    }

    /** Whether this one has been better without a break for long enough. */
    private boolean sustained(Candidate c) {
        if (c != betterOne) {
            betterOne = c;
            betterSince = now;
        }
        return c != null && now - betterSince >= SUSTAIN;
    }

    private void activate(Slot s, long wallMs) {
        // Keeps growing across restarts of the game.
        epoch = Math.max(epoch + 1, wallMs);
        active = s;
        everActive = true;
        betterOne = null;
        s.trial = false;
        s.goesAt = Long.MAX_VALUE;
        if (want == 1) {
            for (Slot o : slots) {
                if (o == s) continue;
                o.trial = false;
                o.goesAt = now + LINGER;
            }
        }
        if (rank(s.at) == CHOSEN) choicePending = choiceUntried = false;
        // The new one first, so the locations never see a moment without one in use.
        out.role(s.id, true, epoch);
        for (Slot o : slots) if (o != s && o.up()) out.role(o.id, false, epoch);
    }

    long epoch() {
        return epoch;
    }
}
