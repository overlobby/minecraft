package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/** The cases of the host app's own tests of the same rules, on a clock that is only a number. */
class LinksTest {
    private static final long SUSTAIN = Links.SUSTAIN;

    /** Locations 1 to n, each with a ping and moods. */
    private static final class World implements Links.Out {
        final List<PopList.Pop> pops = new ArrayList<>();
        final boolean[] silent;
        final boolean[] udpBlocked;
        final boolean[] draining;
        final int[] refuse;
        final long[] rtt;
        /** {@code in use, epoch} as each location heard it last. */
        final Map<Integer, long[]> role = new HashMap<>();
        /** What an unsteady line adds to a ping on a connection. */
        LongSupplier slow = () -> 0;
        IntPredicate slowAt = p -> true;
        Links links;
        long now;
        int opened;
        int attempts;
        int moves;
        /** Every role told, in order: the location, negative if it is not in use. */
        final List<Integer> told = new ArrayList<>();
        private final Map<Long, Integer> at = new HashMap<>();
        private final Map<Long, Long> since = new HashMap<>();
        private final Map<Long, Long> pinged = new HashMap<>();
        private final Set<Long> seen = new HashSet<>();
        private final Set<Long> up = new HashSet<>();
        private final List<Runnable> later = new ArrayList<>();
        private long nonce;

        World(IntUnaryOperator random, String[] sites, long... rtt) {
            this(2, random, sites, rtt);
        }

        /** With so many connections. */
        World(int want, IntUnaryOperator random, String[] sites, long... rtt) {
            this.rtt = rtt.clone();
            silent = new boolean[rtt.length];
            udpBlocked = new boolean[rtt.length];
            draining = new boolean[rtt.length];
            refuse = new int[rtt.length];
            for (int i = 0; i < rtt.length; i++) pops.add(pop(i + 1, sites == null ? "" : sites[i]));
            links = new Links(pops, want, 0, this, random, () -> ++nonce);
        }

        World(String[] sites, long... rtt) {
            this(n -> 0, sites, rtt);
        }

        static PopList.Pop pop(int id, String site) {
            return new PopList.Pop(id, true, "p" + id, "p" + id + ".example.net", 443, List.of(new byte[] {10, 0, 0, (byte) id}), site);
        }

        @Override
        public void connect(long slot, PopList.Pop pop) {
            attempts++;
            if (seen.add(slot)) opened++;
            at.put(slot, pop.id());
            since.put(slot, now);
            up.remove(slot);
        }

        @Override
        public void disconnect(long slot) {
            at.remove(slot);
            up.remove(slot);
        }

        @Override
        public void role(long slot, boolean inUse, long epoch) {
            if (inUse) moves++;
            told.add(inUse ? at.get(slot) : -at.get(slot));
            role.put(at.get(slot), new long[] {inUse ? 1 : 0, epoch});
        }

        @Override
        public void ping(PopList.Pop pop, byte[] packet) {
            int p = pop.id() - 1;
            if (silent[p] || udpBlocked[p]) return;
            byte[] pong = new byte[40];
            pong[0] = 1;
            pong[1] = 4;
            pong[28] = 0x0b;
            System.arraycopy(packet, 29, pong, 29, 8);
            ByteBuffer.wrap(pong).putShort(37, (short) pop.id()).put(39, (byte) (draining[p] ? 1 : 0));
            long took = rtt[p] + extra(pop.id());
            later.add(() -> links.measured(now + took, pong, pong.length));
        }

        @Override
        public void probe(PopList.Pop pop) {
            int p = pop.id() - 1;
            if (!silent[p]) later.add(() -> links.probed(pop.id(), (int) rtt[p]));
        }

        private long extra(int id) {
            return slowAt.test(id) ? slow.getAsLong() : 0;
        }

        void step(long dt) {
            now += dt;
            links.poll(now, 1_000_000 + now);
            for (int round = 0; round < 5; round++) {
                for (Runnable r : List.copyOf(later)) r.run();
                later.clear();
                for (long s : new TreeSet<>(at.keySet())) {
                    Integer id = at.get(s);
                    if (id == null) continue;
                    int p = id - 1;
                    if (silent[p]) {
                        // A connection that says nothing is given up after 5 seconds, a try after 6.
                        if (since.get(s) != null && now - since.get(s) >= (up.contains(s) ? 5_000 : 6_000)) gone(s, () -> links.down(s, now));
                        continue;
                    }
                    if (up.contains(s)) {
                        since.put(s, now);
                        // One a second, as a connection does.
                        if (now - pinged.getOrDefault(s, -1_000L) >= 1_000) {
                            pinged.put(s, now);
                            links.rtt(s, (rtt[p] + extra(id)) * 1000);
                        }
                        if (draining[p]) links.draining(s, now);
                    } else if (since.get(s) != null) {
                        if (refuse[p] != 0) {
                            gone(s, () -> links.refused(s, refuse[p], now));
                        } else {
                            up.add(s);
                            since.put(s, now);
                            links.up(s, now);
                        }
                    }
                }
                links.poll(now, 1_000_000 + now);
            }
            assertTrue(links.nextWakeup() > now, "busy loop");
            assertTrue(links.slots().size() <= 2);
        }

        private void gone(long s, Runnable tell) {
            up.remove(s);
            since.remove(s);
            tell.run();
        }

        void run(long seconds) {
            for (long i = 0; i < seconds * 2; i++) step(500);
        }

        int inUse() {
            return links.active() == null ? 0 : links.active().at.pop.id();
        }

        List<Integer> linked() {
            return links.slots().stream().filter(Links.Slot::up).map(s -> s.at.pop.id()).sorted().toList();
        }

        Links.Candidate candidate(int id) {
            return links.candidates().get(id - 1);
        }
    }

    /** Past the first measurement. */
    private static World measured(String[] sites, long... rtt) {
        World w = new World(sites, rtt);
        for (int i = 0; i < rtt.length; i++) if (rtt[i] < 0) w.silent[i] = true;
        w.run(10);
        return w;
    }

    private static String[] sites(String... s) {
        return s;
    }

    @Test
    void theFirstIsUsedAndALostOneIsReplacedWithANewEpoch() {
        World w = measured(null, 10, 20);
        assertEquals(1, w.inUse());
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(1, w.role.get(1)[0]);
        long first = w.role.get(1)[1];
        assertTrue(first >= 1_000_000, "epochs are at least the time, to grow across restarts");
        w.silent[0] = true;
        long start = w.now;
        while (w.inUse() != 2) {
            w.step(50);
            assertTrue(w.now - start < 6_000, "took too long");
        }
        assertEquals(1, w.role.get(2)[0]);
        assertTrue(w.role.get(2)[1] > first);
        // It recovers as the backup; nobody is moved back at once.
        w.silent[0] = false;
        w.run(50);
        assertEquals(2, w.inUse());
        assertEquals(List.of(1, 2), w.linked());
    }

    @Test
    void thereAndBackDoesNotFlap() {
        World w = measured(null, 40, 45);
        int moves = w.moves;
        for (int i = 0; i < 1000; i++) {
            w.rtt[1] = i / 20 % 2 == 0 ? 5 : 80;
            w.step(1000);
        }
        assertEquals(moves, w.moves, "better only half of the time");
    }

    @Test
    void aLongOutageGrowsTheWaitsAndEnds() {
        World w = measured(null, 10, 20, 30);
        Arrays.fill(w.silent, true);
        w.run(60);
        int attempts = w.attempts;
        int opened = w.opened;
        w.run(60);
        assertTrue(w.attempts - attempts <= 12, (w.attempts - attempts) + " tries in the second minute");
        assertTrue(w.opened - opened <= 2 * 5);
        assertEquals(0, w.inUse());
        Arrays.fill(w.silent, false);
        w.run(45);
        assertNotEquals(0, w.inUse());
        assertEquals(2, w.linked().size());
    }

    @Test
    void aLostOneIsReplacedByTheSpare() {
        World w = measured(null, 10, 20, 30);
        for (int lost : new int[] {1, 0}) {
            Arrays.fill(w.silent, false);
            w.silent[lost] = true;
            w.run(30);
            assertEquals(2, w.linked().size(), "no backup 30 s after losing " + (lost + 1));
            assertFalse(w.linked().contains(lost + 1));
        }
    }

    /** Not before 15 seconds, and not all at the same moment. */
    @Test
    void replacingTakes15To20Seconds() {
        for (int draw : new int[] {0, 4_999}) {
            World w = new World(n -> Math.min(draw, n - 1), null, 10, 20, 30);
            w.run(10);
            w.silent[1] = true;
            long start = w.now;
            while (!w.linked().contains(3)) {
                w.step(100);
                assertTrue(w.now - start < 30_000);
            }
            // 5 seconds until the silence counts as the end.
            long took = w.now - start - 5_000;
            assertTrue(took >= 15_000 && took <= 20_200, draw + ": " + took);
        }
    }

    @Test
    void returnsToTheCloseOneSoonAfterAnOutage() {
        World w = new World(null, 13, 83, 181);
        Arrays.fill(w.silent, true);
        w.run(600);
        assertEquals(0, w.inUse());
        w.silent[1] = w.silent[2] = false;
        while (w.inUse() == 0) w.step(500);
        assertNotEquals(1, w.inUse());
        w.run(10);
        w.silent[0] = false;
        long back = w.now;
        while (w.inUse() != 1) {
            w.step(500);
            assertTrue(w.now - back < 160_000, "still on " + w.inUse());
        }
        assertTrue(w.now - back >= SUSTAIN, "moved without waiting to be sure");
    }

    @Test
    void aBetterBackupTakesOverAfterOneWait() {
        World w = measured(null, 83, 181, -1);
        assertEquals(1, w.inUse());
        w.silent[2] = false;
        w.rtt[2] = 13;
        w.candidate(3).score = new Round.Score(13, 0, false);
        long start = w.now;
        while (w.inUse() != 3) {
            w.step(500);
            assertTrue(w.now - start < SUSTAIN + 15_000);
        }
    }

    @Test
    void theBackupGoesToAnotherSite() {
        World w = measured(sites("lon", "lon", "par"), 10, 11, 60);
        assertEquals(List.of(1, 3), w.linked());
        assertEquals(1, w.inUse());
        w.run(100);
        assertEquals(2, w.opened, "rebalancing must not undo it");
        w.silent[0] = true;
        w.run(30);
        assertEquals(List.of(2, 3), w.linked());
        assertEquals(3, w.inUse());
    }

    @Test
    void withoutSitesTheTwoBestAreUsed() {
        assertEquals(List.of(1, 2), measured(null, 10, 11, 60).linked());
    }

    @Test
    void oneSiteTwiceOnlyWhileNoOtherAnswers() {
        assertEquals(List.of(1, 2), measured(sites("lon", "lon"), 10, 11).linked());

        World w = measured(sites("lon", "lon", "par"), 10, 11, -1);
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(2, w.opened);
        w.silent[2] = false;
        w.rtt[2] = 60;
        w.candidate(3).score = new Round.Score(60, 0, false);
        w.run(100);
        assertEquals(List.of(1, 3), w.linked());
        assertEquals(1, w.inUse());
        assertEquals(3, w.opened);
    }

    @Test
    void aNewListWithSitesSeparatesThem() {
        World w = measured(null, 10, 11, 60);
        assertEquals(List.of(1, 2), w.linked());
        w.links.setPops(List.of(World.pop(1, "lon"), World.pop(2, "lon"), World.pop(3, "par")), w.now);
        w.run(10);
        assertEquals(List.of(1, 3), w.linked());
        assertEquals(1, w.inUse());
        // One that left the list is let go, and one that is in it stays connected.
        w.links.setPops(List.of(World.pop(2, "lon"), World.pop(3, "par")), w.now);
        w.run(5);
        assertEquals(List.of(2, 3), w.linked());
        assertEquals(3, w.inUse());
    }

    private static World restarted(long[] rtt, int[] silent, Integer... last) {
        World w = new World(null, rtt);
        for (int s : silent) w.silent[s - 1] = true;
        w.links.recall(Arrays.stream(last).map(List::of).toList());
        return w;
    }

    @Test
    void aRestartUsesTheLastTwoBeforeMeasuring() {
        World w = restarted(new long[] {80, 20, 10, 90}, new int[0], 3, 2);
        w.step(0);
        w.step(10);
        assertEquals(List.of(2, 3), w.linked());
        assertEquals(3, w.inUse());
        assertEquals(List.of(List.of(3), List.of(2)), w.links.linked(), "the one in use first");
        for (int i = 0; i < 600; i++) w.step(100);
        assertEquals(2, w.opened);
        assertEquals(3, w.inUse());
    }

    @Test
    void lastOnesThatDoNotAnswerAreReplaced() {
        for (Integer[] last : new Integer[][] {{3, 4}, {3}, {4, 1}}) {
            World w = restarted(new long[] {10, 20, 30, 40}, new int[] {3, 4}, last);
            while (!w.linked().equals(List.of(1, 2))) {
                w.step(100);
                assertTrue(w.now < 3_000, Arrays.toString(last) + ": " + w.linked());
            }
            w.step(100);
            assertNotEquals(0, w.inUse());
        }
    }

    /** The computer moved: the last ones work but are far away now. */
    @Test
    void lastOnesThatAreFarServeUntilBetterOnesTakeOver() {
        World w = restarted(new long[] {10, 20, 180, 190}, new int[0], 3, 4);
        w.step(0);
        w.step(200);
        assertEquals(3, w.inUse());
        while (!w.linked().equals(List.of(1, 2))) {
            w.step(500);
            assertNotEquals(0, w.inUse());
            assertTrue(w.now < 2 * SUSTAIN + 10_000, "linked to " + w.linked());
        }
        assertEquals(1, w.inUse());
    }

    @Test
    void onlyListedOnesAreRecalled() {
        World w = restarted(new long[] {10, 20}, new int[0], 99, 98);
        w.step(0);
        assertEquals(0, w.opened);
    }

    @Test
    void theHostsChoiceIsUsedAtOnceWhateverThePing() {
        World w = measured(null, 10, 20, 90, 80);
        assertEquals(1, w.inUse());
        w.links.choose("pop-3", w.now);
        for (int i = 0; i < 10; i++) {
            w.step(500);
            assertNotEquals(0, w.inUse(), "no gap while moving");
        }
        assertEquals(3, w.inUse());
        assertEquals(List.of(1, 3), w.linked(), "the backup stays the best of the others");
        int opened = w.opened;
        w.run(200);
        assertEquals(3, w.inUse());
        assertEquals(opened, w.opened, "better ones must not undo it");
        // Automatic again: back to the best two, without a hurry.
        w.links.choose("", w.now);
        w.run(5);
        assertEquals(3, w.inUse());
        w.run(150);
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(1, w.inUse());
    }

    /** The other location sends its players to the one in use, so there must always be one. */
    @Test
    void theNewOneIsToldFirstAndAtOnce() {
        World w = measured(null, 10, 20, 90);
        w.told.clear();
        w.silent[0] = true;
        while (w.links.active() != null && w.inUse() == 1) w.step(50);
        assertEquals(List.of(2), w.told, "in the same step in which the other was lost");
        w.silent[0] = false;
        w.run(30);
        w.told.clear();
        w.links.choose("pop-3", w.now);
        w.step(1);
        assertEquals(List.of(3, -2), w.told);
        assertEquals(w.role.get(2)[1], w.role.get(3)[1], "one epoch for both");
    }

    @Test
    void aChoiceIsTriedAtOnceWhateverHappenedToItBefore() {
        // It is the backup and waits long after many failures.
        World w = measured(null, 10, 20);
        w.silent[1] = true;
        w.run(300);
        assertEquals(List.of(1), w.linked());
        w.silent[1] = false;
        w.links.choose("pop-2", w.now);
        w.step(1);
        w.step(1);
        assertEquals(2, w.inUse());

        // It never answered a ping: tried once, and not again and again at the cost of the backup.
        w = measured(null, 10, 20, -1);
        int opened = w.opened;
        w.links.choose("pop-3", w.now);
        w.run(5);
        assertEquals(opened + 1, w.opened);
        w.run(290);
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(opened + 2, w.opened);
    }

    @Test
    void othersFillInWhileTheChosenSiteIsDown() {
        World w = measured(null, 10, 20, 90, 80);
        w.links.choose("pop-3", w.now);
        w.run(5);
        assertEquals(3, w.inUse());
        w.silent[2] = true;
        w.candidate(3).score = null;
        w.run(60);
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(1, w.inUse());
        // It is back: connected again soon, in use once it stayed up.
        w.silent[2] = false;
        w.candidate(3).score = new Round.Score(90, 0, false);
        w.run(20);
        assertNotEquals(3, w.inUse(), "not before it stayed up");
        w.run(150);
        assertEquals(3, w.inUse());
    }

    @Test
    void aChosenSiteIsUsedOnceAndItsMachinesFillInForEachOther() {
        World w = measured(sites("lon", "lon", "par", "ams"), 10, 11, 60, 70);
        w.links.choose("par", w.now);
        w.run(5);
        assertEquals(3, w.inUse());
        assertEquals(List.of(1, 3), w.linked());
        w.links.choose("lon", w.now);
        w.run(5);
        assertEquals(1, w.inUse());
        assertEquals(List.of(1, 3), w.linked(), "two of one site would fail together");
        w.silent[0] = true;
        w.run(200);
        assertEquals(2, w.inUse(), "the other machine of the chosen site");
        assertEquals(List.of(2, 3), w.linked());
    }

    @Test
    void aRestartUsesTheChosenSite() {
        World w = new World(null, 10, 20, 90, 80);
        w.links.choose("pop-3", 0);
        w.links.recall(List.of(List.of(1), List.of(2)));
        w.step(0);
        w.step(100);
        assertEquals(List.of(1, 3), w.linked());
        assertEquals(3, w.inUse());
        w.run(200);
        assertEquals(3, w.inUse());
        assertEquals(2, w.opened);
        // A list without it: the others take over.
        w.links.setPops(w.pops.subList(0, 2), w.now);
        w.run(5);
        assertEquals(List.of(1, 2), w.linked());
    }

    @Test
    void aDrainingChoiceIsLeftAlone() {
        World w = measured(null, 10, 20, 90);
        w.draining[2] = true;
        w.candidate(3).score = new Round.Score(90, 0, true);
        w.links.choose("pop-3", w.now);
        w.run(120);
        assertEquals(List.of(1, 2), w.linked());
        assertEquals(1, w.inUse());
        assertEquals(2, w.opened);
    }

    @Test
    void theOnlyOneThatWorksIsKeptWhileItDrains() {
        for (int n : new int[] {3, 2}) {
            World w = measured(null, Arrays.copyOf(new long[] {10, 20, 30}, n));
            assertEquals(1, w.inUse());
            for (int i = 1; i < n; i++) w.silent[i] = true;
            w.run(6);
            w.draining[0] = true;
            int moves = w.moves;
            w.run(60);
            assertEquals(List.of(1), w.linked());
            assertEquals(1, w.inUse());
            assertEquals(moves, w.moves);
            w.silent[1] = false;
            w.run(300);
            assertEquals(2, w.inUse());
        }
    }

    @Test
    void bothDrainingAreReplaced() {
        World w = measured(null, 10, 20, 30, 40);
        w.draining[0] = w.draining[1] = true;
        for (int i = 0; i < 60; i++) {
            w.step(500);
            assertNotEquals(0, w.inUse());
        }
        assertEquals(List.of(3, 4), w.linked());
    }

    /** New here: the next one is tried at once, and the full one is left alone for a while. */
    @Test
    void aFullOneIsLeftForTheNext() {
        World w = new World(null, 10, 20, 30);
        w.refuse[0] = Links.FULL;
        while (w.linked().size() < 2) {
            w.step(100);
            assertTrue(w.now < 3_500, "linked to " + w.linked());
        }
        assertEquals(List.of(2, 3), w.linked());
        w.refuse[0] = 0;
        w.run(120);
        assertEquals(List.of(2, 3), w.linked());
        w.run(400);
        assertEquals(1, w.inUse(), "it had five minutes to empty");
    }

    @Test
    void allFullIsAskedAgainEverSlower() {
        World w = new World(null, 10, 20, 30);
        Arrays.fill(w.refuse, Links.FULL);
        w.run(60);
        int attempts = w.attempts;
        assertTrue(w.links.slots().stream().allMatch(s -> s.refusal == Links.FULL));
        w.run(60);
        // The draw of 0 makes every wait half as long as it should be.
        assertTrue(w.attempts - attempts <= 16, (w.attempts - attempts) + " tries a minute");
        w.refuse[1] = 0;
        w.run(60);
        assertEquals(2, w.inUse());
    }

    /** Refusing the key is an answer, not an outage. */
    @Test
    void anUnknownKeyIsAskedEveryTwoSecondsAndNotElsewhere() {
        World w = new World(null, 10, 20, 30);
        Arrays.fill(w.refuse, Links.UNKNOWN_KEY);
        w.run(12);
        assertEquals(2, w.opened);
        assertTrue(w.attempts >= 8 && w.attempts <= 14, w.attempts + " tries in ten seconds");
        w.run(50);
        int attempts = w.attempts;
        w.run(300);
        assertTrue(w.attempts - attempts < 30, "it slows down: " + (w.attempts - attempts));
        assertEquals(2, w.opened);
        Arrays.fill(w.refuse, 0);
        w.links.registered(w.now);
        w.step(0);
        w.step(10);
        assertEquals(2, w.linked().size());
    }

    @Test
    void measuredByTcpWhereUdpIsBlocked() {
        World w = new World(null, 60, 20, 40);
        Arrays.fill(w.udpBlocked, true);
        w.run(6);
        assertEquals(List.of(2, 3), w.linked());
        assertEquals(2, w.inUse());
        assertEquals(20, w.candidate(2).score.rttMs());
        // Nothing at all answers: it tries all the same.
        w = new World(null, 60, 20);
        Arrays.fill(w.silent, true);
        w.run(6);
        assertEquals(2, w.opened);
    }

    @Test
    void equalMachinesOfASiteShareTheLoad() {
        Set<Integer> used = new TreeSet<>();
        for (int draw = 0; draw < 8; draw++) {
            int d = draw;
            World w = new World(n -> d % n, sites("lon", "lon", "lon", "par"), 10, 14, 16, 90);
            w.run(5);
            used.add(w.inUse());
            int opened = w.opened;
            w.run(400);
            assertEquals(opened, w.opened, "a draw is not drawn again");
            // The next start draws among the same ones.
            List<List<Integer>> last = w.links.linked();
            assertEquals(Set.of(1, 2), new HashSet<>(last.get(0)));
            World next = new World(n -> (d + 1) % n, sites("lon", "lon", "lon", "par"), 10, 14, 16, 90);
            next.links.recall(last);
            next.step(0);
            next.step(10);
            assertNotEquals(w.inUse(), next.inUse());
        }
        assertEquals(Set.of(1, 2), used, "the third is more than 5 ms away from the best");
    }

    @Test
    void aRoundSpreadsItsPingsAndCountsLoss() {
        long[] n = {0};
        Round r = new Round(0, new int[] {1, 2});
        int sent = 0;
        for (long t = 0; !r.done(t); t += 10) {
            int now = r.poll(t, () -> ++n[0]).size();
            assertTrue(now <= 1, "spread, not all at once");
            sent += now;
            assertTrue(t < 5_000);
        }
        assertEquals(2 * Round.PINGS, sent);
        r = new Round(0, new int[] {1, 2});
        boolean answered = false;
        for (long t = 0; t < 2000; t += 5) {
            for (Round.Ping p : r.poll(t, () -> ++n[0])) {
                if (p.candidate() == 0) {
                    assertFalse(r.received(t + 1, pong(p.packet(), 7), 40), "another location's answer");
                    assertFalse(r.received(t + 1, "junk".getBytes(), 4));
                    assertTrue(r.received(t + 20, pong(p.packet(), 1), 40));
                    assertFalse(r.received(t + 20, pong(p.packet(), 1), 40), "twice");
                } else if (!answered) {
                    answered = true;
                    assertTrue(r.received(t + 5, pong(p.packet(), 2), 40));
                }
            }
        }
        Round.Score[] s = r.scores();
        assertEquals(new Round.Score(20, 0, false), s[0]);
        assertEquals(new Round.Score(5, 90, false), s[1]);
        assertTrue(s[0].value() < s[1].value(), "loss outweighs a small gain");
    }

    /** One lost ping made New York, 60 ms away, look farther than Los Angeles, at 110. */
    @Test
    void aLostPingOrASlowOneDoesNotMakeAFartherLocationWin() {
        long[] n = {0};
        Round r = new Round(0, new int[] {1, 2});
        int[] count = {0, 0};
        for (long t = 0; t < 3000; t += 5) {
            for (Round.Ping p : r.poll(t, () -> ++n[0])) {
                int c = p.candidate();
                int i = count[c]++;
                if (c == 0 && i == 0) continue;
                int slow = c == 0 && i % 4 == 0 ? 150 : 0;
                assertTrue(r.received(t + (c == 0 ? 60 : 110) + slow, pong(p.packet(), c + 1), 40));
            }
        }
        Round.Score[] s = r.scores();
        assertEquals(new Round.Score(60, 10, false), s[0]);
        assertTrue(s[0].value() < s[1].value());
        assertTrue(new Round.Score(60, 50, false).value() > s[1].value(), "half of them lost is worse than far away");
    }

    @Test
    void anUnsteadyLineStillMovesToTheCloserLocation() {
        World w = measured(null, 150, 110);
        assertEquals(2, w.inUse());
        Random line = new Random(1);
        w.slow = () -> line.nextInt(3) == 0 ? 0 : line.nextInt(200);
        w.rtt[0] = 60;
        int moves = w.moves;
        w.run(150);
        assertEquals(1, w.inUse());
        w.run(3600);
        assertEquals(moves + 1, w.moves, "once, and it stays");
    }

    /** Some pings still get through at once, so a round sees nothing of it. */
    @Test
    void aCongestedLocationIsLeftAlthoughItIsTheClosest() {
        World w = measured(null, 60, 110);
        assertEquals(1, w.inUse());
        w.slowAt = p -> p == 1;
        Random line = new Random(1);
        w.slow = () -> line.nextInt(5) == 0 ? 0 : 150;
        int moves = w.moves;
        w.run(150);
        assertEquals(2, w.inUse());
        w.run(1800);
        assertEquals(moves + 1, w.moves);
        w.slow = () -> 0;
        w.run(150);
        assertEquals(1, w.inUse(), "back when it is over");
    }

    /** The two closest are congested: a third, farther one is clean. */
    @Test
    void aThirdOneIsTriedWhenBothAreCongested() {
        World w = measured(null, 60, 70, 110);
        Random line = new Random(1);
        w.slow = () -> line.nextInt(5) == 0 ? 0 : 150;
        w.slowAt = p -> p != 3;
        w.run(Links.REMEASURE / 1000 * 2 + 150);
        assertEquals(3, w.inUse());
    }

    @Test
    void oneVerySlowPingMovesNothing() {
        World w = measured(null, 40, 50);
        w.run(100);
        int moves = w.moves;
        long[] left = {1};
        w.slowAt = p -> p == 1;
        w.slow = () -> left[0]-- > 0 ? 5_000 : 0;
        w.run(300);
        assertEquals(moves, w.moves);
    }

    /** The key is known everywhere only seconds after the first start. */
    @Test
    void theClosestIsWaitedForHoweverLateTheFirstOneIsUp() {
        World w = new World(null, 60, 110);
        w.refuse[0] = w.refuse[1] = Links.UNKNOWN_KEY;
        w.run(30);
        assertEquals(0, w.inUse());
        Links.Slot near = w.links.slots().stream().filter(s -> s.at.pop.id() == 1).findFirst().orElseThrow();
        Links.Slot far = w.links.slots().stream().filter(s -> s != near).findFirst().orElseThrow();
        assertEquals(Links.Phase.WAITING, near.phase, "refused, and about to ask again");
        w.links.up(far.id, w.now);
        w.links.poll(w.now, w.now);
        assertEquals(0, w.inUse());
        w.links.up(near.id, w.now + 500);
        w.links.poll(w.now + 500, w.now);
        assertEquals(1, w.inUse());
    }

    private static byte[] pong(byte[] ping, int pop) {
        byte[] p = Arrays.copyOf(ping, 40);
        p[28] = 0x0b;
        p[37] = 0;
        p[38] = (byte) pop;
        p[39] = 0;
        return p;
    }

    // One connection.

    private static World one(String[] sites, long... rtt) {
        World w = new World(1, n -> n / 2, sites, rtt);
        for (int i = 0; i < rtt.length; i++) if (rtt[i] < 0) w.silent[i] = true;
        w.run(10);
        return w;
    }

    /** Steps until this one is in use, with one in use all the time unless told otherwise. */
    private static long movesTo(World w, int id, long within, boolean gap) {
        long start = w.now;
        while (w.inUse() != id) {
            w.step(50);
            assertTrue(gap || w.inUse() != 0, "nothing in use while moving");
            assertTrue(w.now - start <= within, "still on " + w.inUse() + " after " + within + " ms");
        }
        return w.now - start;
    }

    @Test
    void oneIsKeptAndNoMore() {
        World w = one(null, 10, 20, 30);
        assertEquals(1, w.inUse());
        w.run(1_000);
        assertEquals(List.of(1), w.linked());
        assertEquals(1, w.opened);
        assertEquals(List.of(List.of(1)), w.links.linked());
    }

    @Test
    void theLostOneIsReplacedAtOnceAndTakesOverAgainOnceItIsBack() {
        World w = one(null, 10, 40, 50);
        w.silent[0] = true;
        // 5 seconds until the silence counts as the end, and a second at most.
        assertTrue(movesTo(w, 2, 6_100, true) >= 5_000);
        w.run(30);
        assertEquals(List.of(2), w.linked());
        assertEquals(2, w.opened, "the one that failed waits");
        w.silent[0] = false;
        long took = movesTo(w, 1, 200_000, false);
        assertTrue(took >= SUSTAIN, "moved without waiting to be sure");
        assertEquals(List.of(1, 2), w.linked(), "both for a moment, for who is logging in");
        w.run(6);
        assertEquals(List.of(1), w.linked());
        w.run(600);
        assertEquals(3, w.opened);
    }

    @Test
    void whileNothingWorksTheTriesAreFewAndAnyoneThatComesBackIsFound() {
        for (int back = 0; back < 4; back++) {
            World w = one(null, 10, 20, 30, 40);
            Arrays.fill(w.silent, true);
            w.run(120);
            int attempts = w.attempts;
            w.run(600);
            assertTrue(w.attempts - attempts <= 40, w.attempts - attempts + " tries in ten minutes");
            assertEquals(0, w.inUse());
            w.silent[back] = false;
            movesTo(w, back + 1, 240_000, true);
        }
        World w = one(null, 10, 20, 30, 40);
        Arrays.fill(w.silent, true);
        w.run(600);
        Arrays.fill(w.silent, false);
        long start = w.now;
        while (w.inUse() == 0) w.step(100);
        assertTrue(w.now - start <= 46_000, "back after " + (w.now - start));
    }

    @Test
    void theOneAndOnlyLocationIsTriedAgain() {
        World w = one(null, 10);
        w.silent[0] = true;
        w.run(120);
        w.silent[0] = false;
        movesTo(w, 1, 46_000, true);
    }

    @Test
    void theHostsChoiceMovesTheOneWithoutAGap() {
        World w = one(null, 10, 20, 90);
        w.links.choose("pop-3", w.now);
        assertTrue(movesTo(w, 3, 200, false) <= 200);
        w.run(6);
        assertEquals(List.of(3), w.linked());
        w.run(400);
        assertEquals(3, w.inUse());
        assertEquals(2, w.opened, "better ones must not undo it");
        // It fails: another fills in, and it is back later.
        w.silent[2] = true;
        movesTo(w, 1, 6_600, true);
        w.run(100);
        assertEquals(1, w.inUse());
        w.silent[2] = false;
        movesTo(w, 3, 300_000, false);
        // Another choice while one is still being tried.
        w.links.choose("", w.now);
        w.run(5);
        assertEquals(List.of(1, 3), w.linked());
        w.links.choose("pop-2", w.now);
        movesTo(w, 2, 500, false);
    }

    @Test
    void aChoiceThatCannotBeReachedCostsNothing() {
        World w = one(null, 10, 20, -1);
        w.links.choose("pop-3", w.now);
        w.run(600);
        assertEquals(List.of(1), w.linked());
        assertEquals(1, w.moves);
        assertTrue(w.opened <= 3, w.opened + " opened");
    }

    @Test
    void aDrainingOneIsLeftWithoutAGapAndTheOnlyOneIsKept() {
        World w = one(null, 10, 20, 30);
        w.draining[0] = true;
        movesTo(w, 2, 1_000, false);
        w.run(10);
        assertEquals(List.of(2), w.linked());

        w = one(null, 10, -1);
        w.draining[0] = true;
        w.run(300);
        assertEquals(1, w.inUse());
        w.silent[1] = false;
        movesTo(w, 2, 400_000, false);
    }

    @Test
    void oneThatOnlyLookedBetterIsLetGo() {
        World w = one(null, 40, 90);
        assertEquals(1, w.inUse());
        for (int i = 0; i < 3_600; i++) {
            // What is measured now and then says otherwise than the connections.
            w.candidate(1).score = new Round.Score(90, 0, false);
            w.candidate(2).score = new Round.Score(20, 0, false);
            w.step(1_000);
        }
        assertEquals(1, w.moves);
        assertTrue(w.opened <= 10, w.opened + " opened in an hour");
    }

    @Test
    void aRefusalOfTheKeyIsNotTakenElsewhere() {
        World w = one(null, 10, 20, 30);
        Arrays.fill(w.refuse, Links.SUSPENDED);
        w.links.refused(w.links.slots().get(0).id, Links.SUSPENDED, w.now);
        int opened = w.opened;
        w.run(300);
        assertEquals(opened, w.opened);
        assertTrue(w.links.slots().get(0).refusal == Links.SUSPENDED);
        Arrays.fill(w.refuse, 0);
        w.run(200);
        assertEquals(1, w.inUse());
    }

    @Test
    void aFullOnlyOneIsLeftForTheNext() {
        World w = new World(1, n -> 0, null, 10, 20, 30);
        w.refuse[0] = Links.FULL;
        w.run(10);
        assertEquals(List.of(2), w.linked());
    }

    @Test
    void lastTimesOneIsUsedAtOnceUnlessItDoesNotAnswer() {
        World w = new World(1, n -> 0, null, 30, 20, 28);
        w.links.recall(List.of(List.of(3), List.of(1)));
        w.step(0);
        w.step(10);
        assertEquals(3, w.inUse());
        assertEquals(1, w.opened);

        w = new World(1, n -> 0, null, 10, 20, 30);
        w.silent[2] = true;
        w.links.recall(List.of(List.of(3)));
        while (w.inUse() != 1) {
            w.step(100);
            assertTrue(w.now < 3_500);
        }
    }

    @Test
    void howManyCanChangeWhileConnected() {
        World w = one(null, 10, 20, 30);
        w.links.want(2, w.now);
        w.run(5);
        assertEquals(List.of(1, 2), w.linked());
        w.links.want(1, w.now);
        w.run(2);
        assertEquals(List.of(1), w.linked());
        w.run(400);
        assertEquals(List.of(1), w.linked());
        assertEquals(1, w.moves, "the one in use never changed");
    }

    /** Whatever happens: one in use soon after things work again, and one connection in the end. */
    @Test
    void anythingGoesAndItEndsWell() {
        for (int seed = 0; seed < 300; seed++) {
            Random r = new Random(seed);
            int n = 1 + r.nextInt(5);
            long[] rtt = r.longs(n, 5, 200).toArray();
            World w = new World(1 + r.nextInt(2), r::nextInt, null, rtt);
            for (int i = 0; i < 40; i++) {
                int p = r.nextInt(n);
                switch (r.nextInt(8)) {
                    case 0, 1 -> w.silent[p] = !w.silent[p];
                    case 2 -> w.draining[p] = !w.draining[p];
                    case 3 -> w.refuse[p] = r.nextBoolean() ? 0 : 1 + r.nextInt(5);
                    case 4 -> w.links.choose(r.nextBoolean() ? "" : "pop-" + (p + 1), w.now);
                    case 5 -> w.links.want(1 + r.nextInt(2), w.now);
                    case 6 -> w.rtt[p] = 5 + r.nextInt(200);
                    default -> w.udpBlocked[p] = !w.udpBlocked[p];
                }
                w.run(r.nextInt(60));
            }
            w.links.want(1, w.now);
            Arrays.fill(w.silent, false);
            Arrays.fill(w.draining, false);
            Arrays.fill(w.udpBlocked, false);
            Arrays.fill(w.refuse, 0);
            long start = w.now;
            // A refusal for the key waits for up to 3 minutes.
            while (w.inUse() == 0) {
                w.step(500);
                assertTrue(w.now - start <= 181_000, "seed " + seed + ": nothing in use");
            }
            w.run(1_500);
            assertEquals(1, w.linked().size(), "seed " + seed);
        }
    }
}
