package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Who holds the lock, from one computer's side: the cases of PROTOCOL 10.4 and 10.5, with time passed in. */
class LockMachineTest {
    private static final String ME = "keyA";
    private static final String P1 = "0000000000000001-0000000000000001";
    private static final String P2 = "0000000000000002-0000000000000002";
    private static final String P3 = "0000000000000003-0000000000000003";
    private static final byte[] PERMISSION = new byte[137];

    private long now = 1_000_000;
    private long wall = 1_800_000_000_000L;

    /** A state as the gate answers it; {@code lock} fields over a free lock at P1 that was finished. */
    private static WorldState.State state(Object... lock) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("rev", 7.0);
        l.put("term", 1.0);
        l.put("holder", null);
        l.put("since", 0.0);
        l.put("opened", false);
        l.put("finished", true);
        l.put("lost_s", 0.0);
        l.put("head", P1);
        l.put("whole", P1);
        l.put("next_seq", 2.0);
        l.put("saved_at", 1_800_000_000.0);
        l.put("synced_at", 1_800_000_000.0);
        l.put("last_host", who("m2", "keyB", "Ben"));
        for (int i = 0; i < lock.length; i += 2) l.put((String) lock[i], lock[i + 1] instanceof Integer n ? (double) n : lock[i + 1]);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("now", 1_800_000_100.0);
        s.put("world", Map.of("id", "0123456789abcdef0123456789abcdef", "game", "42", "address", "a.example.net", "name", "W", "state", "shared"));
        s.put("members", List.of(Map.of("member", "m1", "name", "Anna", "role", "owner", "order", 0.0),
                Map.of("member", "m2", "name", "Ben", "role", "trusted", "order", 1.0)));
        s.put("lock", l);
        return WorldState.State.read(s);
    }

    private static Map<String, Object> who(String member, String key, String name) {
        return Map.of("member", member, "key", key, "name", name);
    }

    private static Map<String, Object> mine() {
        return who("m1", ME, "Anna");
    }

    private static List<Class<?>> kinds(List<LockMachine.Step> steps) {
        List<Class<?>> out = new ArrayList<>();
        for (LockMachine.Step s : steps) out.add(s.getClass());
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <T> T find(List<LockMachine.Step> steps, Class<T> c) {
        for (LockMachine.Step s : steps) if (c.isInstance(s)) return (T) s;
        throw new AssertionError("no " + c.getSimpleName() + " in " + kinds(steps));
    }

    private static boolean has(List<LockMachine.Step> steps, Class<?> c) {
        return steps.stream().anyMatch(c::isInstance);
    }

    private LockMachine machine() {
        return new LockMachine(ME, "m1", true);
    }

    /** Claims the free lock at P1 and opens the world: HOSTING at term 2. */
    private LockMachine hosting() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.links(true, now, wall);
        List<LockMachine.Step> s = m.state(state(), now);
        assertEquals(P1, find(s, LockMachine.Claim.class).have());
        s = m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 2.0, "rev", 8.0)), PERMISSION, now);
        assertArrayEquals(PERMISSION, find(s, LockMachine.Host.class).permission());
        assertTrue(has(s, LockMachine.Open.class));
        assertTrue(m.hosting(0, false, now).isEmpty(), "taken at a location while it loads");
        s = m.loaded(true, now);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(new LockMachine.Opened(8, 2), find(s, LockMachine.Opened.class));
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        return m;
    }

    private static Map<String, Object> lock(Object... fields) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("rev", 8.0);
        l.put("term", 2.0);
        l.put("next_seq", 2.0);
        l.put("head", P1);
        l.put("whole", P1);
        for (int i = 0; i < fields.length; i += 2) l.put((String) fields[i], fields[i + 1]);
        return l;
    }

    @Test
    void claimsWhenFreeAndOpens() {
        hosting();
    }

    @Test
    void twoHostsAtOnce() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state(), now);
        // The other computer's claim got there first.
        List<LockMachine.Step> s = m.refused("conflict", Map.of(), now);
        assertTrue(has(s, LockMachine.Read.class));
        s = m.state(state("holder", who("m2", "keyB", "Ben"), "term", 2.0), now);
        // Ben may be gone: the locations are asked once. They say he hosts.
        assertEquals(2, find(s, LockMachine.FetchStatement.class).term());
        s = m.noStatement(0, LockMachine.NoStatement.HOSTED, now);
        assertEquals(new LockMachine.End(Worlds.Ended.HOSTED_ELSEWHERE, "Ben"), find(s, LockMachine.End.class));
    }

    @Test
    void aHostThatReturnsLateKeepsItsPart() {
        LockMachine m = machine();
        // Saved P1 and more that never reached the gate; Ben hosted since and saved P2.
        m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(state("head", P2, "whole", P2), now);
        assertEquals(List.of(LockMachine.Keep.class, LockMachine.Prepare.class), kinds(s));
        assertEquals(P2, find(s, LockMachine.Prepare.class).pack());
        s = m.prepared(P2, now);
        assertTrue(has(s, LockMachine.Read.class));
        s = m.state(state("head", P2, "whole", P2), now);
        assertEquals(P2, find(s, LockMachine.Claim.class).have());
    }

    @Test
    void comingBackSendsWhatItHasFirst() {
        LockMachine m = machine();
        // Our own P1 is still the whole: our part goes up before the world opens.
        m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
        m.state(state("last_host", mine()), now);
        List<LockMachine.Step> s = m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        assertTrue(has(s, LockMachine.Save.class));
        assertFalse(has(s, LockMachine.Open.class));
        s = m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        assertTrue(has(s, LockMachine.Open.class));
    }

    @Test
    void aCutOffSaveGoesOnWhereItStopped() {
        LockMachine m = machine();
        // P2 went up with "continues", then the line was cut: head P2, whole P1, and we were the last host.
        m.start(LockMachine.Mode.HOST, P2, true, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(state("head", P2, "whole", P1, "last_host", mine(), "finished", false, "lost_s", 30.0), now);
        assertEquals(P2, find(s, LockMachine.Claim.class).have());
    }

    @Test
    void aFirstUploadOpensTheWorldFirst() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, "", true, 0, 0, now, wall);
        m.state(state("head", null, "whole", null, "last_host", null), now);
        List<LockMachine.Step> s = m.claimed(WorldState.Lock.read(lock("holder", mine(), "head", null, "whole", null)), PERMISSION, now);
        assertTrue(has(s, LockMachine.Open.class));
        s = m.loaded(true, now);
        assertTrue(has(s, LockMachine.Save.class), "the whole world goes up while players play");
    }

    @Test
    void hoursBehindIsAsked() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state("finished", false, "lost_s", 10_800.0), now);
        List<LockMachine.Step> s = m.refused("behind", Map.of("lost_s", 10_800.0, "saved_at", 1_799_989_000.0), now);
        Worlds.Question q = find(s, LockMachine.Ask.class).question();
        assertEquals("BEHIND", q.kind());
        assertEquals("Ben", q.lastHost());
        assertEquals(10_800, q.lostS());
        assertEquals(LockMachine.Phase.ASKING, m.phase());
        s = m.answer(true, now);
        assertTrue(has(s, LockMachine.Read.class));
        s = m.state(state("finished", false, "lost_s", 10_800.0), now);
        assertTrue(find(s, LockMachine.Claim.class).acceptLoss());
    }

    @Test
    void declinedEnds() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state(), now);
        m.refused("behind", Map.of(), now);
        assertEquals(Worlds.Ended.DECLINED, find(m.answer(false, now), LockMachine.End.class).why());
    }

    @Test
    void aMinuteLostIsToldNotAsked() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state("finished", false, "lost_s", 60.0), now);
        List<LockMachine.Step> s = m.claimed(WorldState.Lock.read(lock("holder", mine(), "lost_s", 60.0)), PERMISSION, now);
        Worlds.Question q = find(s, LockMachine.Ask.class).question();
        assertEquals("TOLD", q.kind());
        assertEquals("Ben", q.lastHost());
        assertTrue(has(s, LockMachine.Open.class), "it goes on at once");
    }

    @Test
    void goneClaimsInTheOwnersOrder() {
        LockMachine m = new LockMachine(ME, "m1", false);
        // Two members before us are in the world: we claim 10 s after the statement.
        m.start(LockMachine.Mode.GONE, P1, false, 0, 2, now, wall);
        List<LockMachine.Step> s = m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0), now);
        assertEquals(4, find(s, LockMachine.FetchStatement.class).term());
        byte[] gone = new byte[107];
        assertTrue(m.statement(gone, now).isEmpty());
        assertTrue(m.poll(now + 9_999, wall).isEmpty());
        // Our turn: the lock may have changed, so a new statement.
        s = m.poll(now + 10_000, wall);
        assertTrue(has(s, LockMachine.FetchStatement.class));
        s = m.statement(gone, now + 10_100);
        LockMachine.Claim c = find(s, LockMachine.Claim.class);
        assertArrayEquals(gone, c.gone());
        assertEquals(P1, c.have());
    }

    @Test
    void loadingCountsAsThere() {
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0), now);
        m.statement(new byte[107], now);
        List<LockMachine.Step> s = m.refused("held", Map.of(), now);
        assertTrue(s.isEmpty());
        assertTrue(has(m.poll(now + LockMachine.RETRY_FIRST, wall), LockMachine.Read.class));
    }

    @Test
    void awayAfter45sByEitherClock() {
        LockMachine m = hosting();
        m.links(false, now, wall);
        m.ticked(now + 40_000);
        assertFalse(has(m.poll(now + 44_999, wall + 44_999), LockMachine.Door.class));
        List<LockMachine.Step> s = m.poll(now + 45_000, wall + 45_000);
        assertFalse(find(s, LockMachine.Door.class).open());
        assertTrue(has(s, LockMachine.Read.class));
        assertEquals(LockMachine.Phase.AWAY, m.phase());

        // A computer that slept: the monotonic clock stood still, the wall clock did not.
        LockMachine n = hosting();
        n.links(false, now, wall);
        s = n.poll(now + 1_000, wall + 46_000);
        assertEquals(LockMachine.Phase.AWAY, n.phase());
        // Back: the gate says it is still ours, and the new link's HOST was taken, so the door opens again.
        n.links(true, now + 2_000, wall + 47_000);
        s = n.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now + 2_000);
        assertFalse(has(s, LockMachine.Door.class));
        assertEquals(LockMachine.Phase.HOSTING, n.phase());
        s = n.hosting(0, false, now + 2_100);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertFalse(has(s, LockMachine.Opened.class), "opened once per term");
    }

    @Test
    void awayAndSomebodyElseHostsIt() {
        LockMachine m = hosting();
        List<LockMachine.Step> s = m.hosting(1, false, now);
        assertFalse(find(s, LockMachine.Door.class).open());
        s = m.state(state("holder", who("m2", "keyB", "Ben"), "term", 3.0), now);
        assertTrue(has(s, LockMachine.Keep.class), "what was not sent stays");
        assertEquals(new LockMachine.Close(Closing.HOSTED_ELSEWHERE, "Ben"), find(s, LockMachine.Close.class));
        assertEquals(Worlds.Ended.HOSTED_ELSEWHERE, find(s, LockMachine.End.class).why());
    }

    @Test
    void notReadyIsNotAway() {
        LockMachine m = hosting();
        for (int r : new int[] {6, 4, 3, 0}) assertTrue(m.hosting(r, false, now).isEmpty(), "result " + r);
    }

    @Test
    void playersGetInOnlyOnceALocationTookTheHost() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.links(true, now, wall);
        m.state(state(), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 2.0, "rev", 8.0)), PERMISSION, now);
        // A world just shared: the locations' config doesn't have it yet (4), or not this key (3).
        assertTrue(m.hosting(4, false, now).isEmpty());
        List<LockMachine.Step> s = m.loaded(true, now);
        assertFalse(has(s, LockMachine.Door.class), "nobody is let in yet");
        assertFalse(has(s, LockMachine.Opened.class));
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        assertFalse(m.hostedAtLocation());
        assertTrue(m.hosting(3, false, now).isEmpty());
        s = m.hosting(0, false, now + 5_000);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(new LockMachine.Opened(8, 2), find(s, LockMachine.Opened.class));
        assertTrue(m.hostedAtLocation());
    }

    @Test
    void frozenGivesUp() {
        LockMachine m = hosting();
        m.ticked(now + 1_000);
        assertTrue(m.poll(now + 30_999, wall).stream().noneMatch(s -> s instanceof LockMachine.Release));
        List<LockMachine.Step> s = m.poll(now + 31_000, wall);
        assertTrue(has(s, LockMachine.Unhost.class));
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.FROZEN, find(s, LockMachine.End.class).why());
    }

    @Test
    void standingStillOnPurposeIsNotFrozen() {
        LockMachine m = hosting();
        m.still();
        assertFalse(has(m.poll(now + 60_000, wall), LockMachine.End.class));
    }

    @Test
    void heldIsNotFrozenThoughItTicks() {
        LockMachine m = hosting();
        // A rollback: the world stands still, then a tick or two before it closes, then a long download.
        m.hold();
        m.ticked(now + 1_000);
        assertFalse(has(m.poll(now + 120_000, wall), LockMachine.End.class));
        // A save hook in flight at the same time ends first: still held by the rollback.
        m.hold();
        m.unhold(now + 120_000);
        assertFalse(has(m.poll(now + 200_000, wall), LockMachine.End.class));
        // Open again: the 30 s count from here.
        m.unhold(now + 200_000);
        assertFalse(has(m.poll(now + 229_999, wall), LockMachine.End.class));
        assertEquals(Worlds.Ended.FROZEN, find(m.poll(now + 230_000, wall), LockMachine.End.class).why());
    }

    @Test
    void aHostedAnswerEarlyInATakeoverIsAskedAgain() {
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0), now);
        // The frozen host's UNHOST may not be there yet.
        assertFalse(has(m.noStatement(0, LockMachine.NoStatement.HOSTED, now + 1_000), LockMachine.End.class));
        assertTrue(has(m.poll(now + 1_000 + LockMachine.STATEMENT_AGAIN, wall), LockMachine.FetchStatement.class));
        List<LockMachine.Step> s = m.noStatement(0, LockMachine.NoStatement.HOSTED, now + LockMachine.HOSTED_EARLY);
        assertEquals(new LockMachine.End(Worlds.Ended.HOSTED_ELSEWHERE, "Cleo"), find(s, LockMachine.End.class));
    }

    @Test
    void aMemberNotInTheWorldIsToldWhatIsKnown() {
        for (LockMachine.NoStatement why : List.of(LockMachine.NoStatement.TOO_SOON, LockMachine.NoStatement.UNSURE)) {
            LockMachine m = machine();
            m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
            m.state(state("holder", who("m2", "keyB", "Ben"), "term", 4.0), now);
            // Not "Ben is hosting now": asked again for a while.
            assertFalse(has(m.noStatement(10_000, why, now), LockMachine.End.class), why.name());
            assertTrue(m.poll(now + 9_999, wall).isEmpty());
            assertTrue(has(m.poll(now + 10_000, wall), LockMachine.FetchStatement.class));
            List<LockMachine.Step> s = m.noStatement(0, why, now + LockMachine.ASK_HOLDER_FOR);
            assertEquals(new LockMachine.End(Worlds.Ended.UNSURE, "Ben"), find(s, LockMachine.End.class), why.name());
        }
    }

    @Test
    void quitHandsOver() {
        LockMachine m = hosting();
        List<LockMachine.Step> s = m.quit("m2", now);
        assertEquals(List.of(LockMachine.StandStill.class, LockMachine.Door.class, LockMachine.Save.class), kinds(s));
        assertTrue(find(s, LockMachine.Save.class).last());
        assertFalse(m.mayQuitAnyway(now + 19_999));
        assertTrue(m.mayQuitAnyway(now + 20_000));
        s = m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        assertEquals(new LockMachine.Release(9, 2, true, "m2"), find(s, LockMachine.Release.class));
        assertFalse(has(s, LockMachine.TellYours.class), "not before the gate has the release");
        assertEquals(LockMachine.Phase.HANDING_OVER, m.phase());
        s = m.released(WorldState.Lock.read(lock("rev", 10.0)));
        assertEquals(new LockMachine.TellYours("m2", 2), find(s, LockMachine.TellYours.class));
        // Ben claimed and opened: the players follow, and the world closes here.
        s = m.state(state("holder", who("m2", "keyB", "Ben"), "term", 3.0, "opened", true), now + 2_000);
        assertEquals(List.of(LockMachine.MoveAway.class, LockMachine.Unhost.class, LockMachine.Close.class, LockMachine.End.class), kinds(s));
        assertEquals(Worlds.Ended.HANDED_OVER, find(s, LockMachine.End.class).why());
    }

    @Test
    void aBadLastSaveIsTriedAgainUntilQuitAnyway() {
        LockMachine m = hosting();
        m.quit("m2", now);
        List<LockMachine.Step> s = m.saved("offline", null, true, now);
        assertFalse(has(s, LockMachine.Release.class), "it waits for the last upload");
        assertTrue(find(m.poll(now + LockMachine.RETRY_FIRST, wall), LockMachine.Save.class).last());
        m.saved("offline", null, true, now + LockMachine.RETRY_FIRST);
        assertFalse(has(m.poll(now + LockMachine.RETRY_FIRST + 9_999, wall), LockMachine.Save.class), "the tries space out");
        s = m.quitAnyway(now + 30_000);
        assertEquals(new LockMachine.Release(8, 2, false, null), find(s, LockMachine.Release.class));
        assertFalse(has(s, LockMachine.TellYours.class));
    }

    @Test
    void aHandOverNobodyTookIsTakenBack() {
        LockMachine m = hosting();
        m.quit("m2", now);
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        m.copyAt(P1);
        WorldState.State free = state("rev", 10.0, "term", 2.0, "reserved", null);
        assertFalse(has(m.state(free, now + 179_000), LockMachine.Claim.class));
        assertTrue(has(m.poll(now + 179_000 + LockMachine.HAND_OVER_READ, wall), LockMachine.Read.class));
        List<LockMachine.Step> s = m.state(free, now + 180_000);
        assertEquals(P1, find(s, LockMachine.Claim.class).have());
        s = m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 3.0, "rev", 11.0)), PERMISSION, now + 180_100);
        assertTrue(has(s, LockMachine.Resume.class));
        assertFalse(has(s, LockMachine.Door.class), "players get in once a location took the new term");
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        s = m.hosting(0, false, now + 180_200);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(new LockMachine.Opened(11, 3), find(s, LockMachine.Opened.class));
    }

    @Test
    void aClaimBackThatLosesMovesThePlayers() {
        LockMachine m = hosting();
        m.quit("m2", now);
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        m.copyAt(P1);
        WorldState.State free = state("rev", 10.0, "term", 2.0, "reserved", null);
        assertTrue(has(m.state(free, now + 180_000), LockMachine.Claim.class));
        // The gate's rev moved: read again, and claim again if it is still free.
        List<LockMachine.Step> s = m.refused("conflict", Map.of(), now + 180_100);
        assertTrue(has(s, LockMachine.Read.class));
        assertEquals(LockMachine.Phase.HANDING_OVER, m.phase());
        assertTrue(has(m.state(free, now + 180_200), LockMachine.Claim.class));
        // Ben claimed meanwhile: the players go to the address, and the world closes here.
        s = m.refused("held", Map.of(), now + 180_300);
        assertEquals(List.of(LockMachine.MoveAway.class, LockMachine.Unhost.class, LockMachine.Close.class, LockMachine.End.class), kinds(s));
        assertEquals(Worlds.Ended.HANDED_OVER, find(s, LockMachine.End.class).why());
    }

    @Test
    void ownerAsksBeforeAnOlderCopy() {
        LockMachine m = machine();
        m.copySavedAt(1_799_000_000L);
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state(), now);
        List<LockMachine.Step> s = m.refused("files_deleted", Map.of("last_host", who("m2", "keyB", "Ben")), now);
        assertEquals(new Worlds.Question("OLDER", "Ben", 1_799_000_000L, -1), find(s, LockMachine.Ask.class).question());
        m.answer(true, now);
        assertTrue(find(m.state(state(), now), LockMachine.Claim.class).acceptOlder());
    }

    @Test
    void reservedForAnotherWaits() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(state("reserved", Map.of("member", "m2", "until", 1_800_000_130.0)), now);
        assertTrue(s.isEmpty());
        assertTrue(m.poll(now + 30_000, wall).isEmpty());
        assertTrue(has(m.poll(now + 31_000, wall), LockMachine.Read.class));
    }

    @Test
    void offEnds() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        WorldState.State s = state();
        WorldState.State off = new WorldState.State(s.now(), s.id(), s.game(), s.address(), s.name(), "off", 0, s.you(), s.members(),
                0, 0, 0, "", "", s.lock(), null, List.of(), null);
        assertEquals(Worlds.Ended.NOT_SHARED, find(m.state(off, now), LockMachine.End.class).why());
    }

    @Test
    void aTakeoverBringsTheCopyToTheWholeBeforeItClaims() {
        LockMachine m = new LockMachine(ME, "m1", false);
        // Our copy is at P1; the gone host saved P2.
        m.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0, "head", P2, "whole", P2), now);
        assertEquals(P2, find(s, LockMachine.Prepare.class).pack());
        assertFalse(has(s, LockMachine.Claim.class));
        s = m.prepared(P2, now);
        s = m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0, "head", P2, "whole", P2), now);
        assertEquals(4, find(s, LockMachine.FetchStatement.class).term());
        s = m.statement(new byte[107], now);
        assertEquals(P2, find(s, LockMachine.Claim.class).have());
    }

    @Test
    void aMemberNotInTheWorldTakesOverFromAGoneHost() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        WorldState.State held = state("holder", who("m2", "keyB", "Ben"), "term", 4.0, "head", P2, "whole", P2);
        List<LockMachine.Step> s = m.state(held, now);
        assertEquals(4, find(s, LockMachine.FetchStatement.class).term());
        // Ben's game is gone, but this copy is behind: first the copy, then a fresh statement.
        s = m.statement(new byte[107], now);
        assertEquals(P2, find(s, LockMachine.Prepare.class).pack());
        m.prepared(P2, now);
        s = m.state(held, now);
        assertTrue(has(s, LockMachine.FetchStatement.class));
        s = m.statement(new byte[107], now + 100);
        LockMachine.Claim c = find(s, LockMachine.Claim.class);
        assertEquals(P2, c.have());
        assertEquals(107, c.gone().length);
    }

    @Test
    void aComingBackSaveThatCanNeverGoKeepsItAndOpensTheLocksWorld() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
        m.state(state("last_host", mine()), now);
        List<LockMachine.Step> s = m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        assertTrue(has(s, LockMachine.Save.class));
        m.hosting(0, false, now);
        s = m.saved("not_at_head", null, true, now);
        assertEquals(List.of(LockMachine.Keep.class, LockMachine.Prepare.class), kinds(s));
        assertEquals(P1, find(s, LockMachine.Prepare.class).pack());
        assertTrue(has(m.prepared(P1, now), LockMachine.Open.class));
        assertTrue(find(m.loaded(true, now), LockMachine.Door.class).open());
    }

    @Test
    void aComingBackSaveRefusedForNowOpensTheWorldAsItIs() {
        // Ours and nobody played since: nothing is moved aside, the world opens behind and saves go on.
        for (String code : List.of("too_large", "ceiling", "budget", "offline", "disk")) {
            LockMachine m = machine();
            m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
            m.state(state("last_host", mine()), now);
            m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
            m.hosting(0, false, now);
            List<LockMachine.Step> s = m.saved(code, null, true, now);
            assertEquals(List.of(LockMachine.Open.class), kinds(s), code);
            s = m.loaded(true, now);
            assertTrue(find(s, LockMachine.Door.class).open(), code);
            assertTrue(has(s, LockMachine.Save.class), "what was not sent is tried again at once: " + code);
        }
    }

    @Test
    void aConflictWhileComingBackReadsAndSavesAgain() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
        m.state(state("last_host", mine()), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        List<LockMachine.Step> s = m.saved("conflict", null, true, now);
        assertEquals(List.of(LockMachine.Read.class), kinds(s));
        assertEquals(LockMachine.Phase.LOADING, m.phase());
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0, "last_host", mine()), now);
        assertEquals(List.of(LockMachine.Save.class), kinds(s));
        assertEquals(9, m.rev());
        assertTrue(has(m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 10.0)), true, now), LockMachine.Open.class));
    }

    @Test
    void quitWhileLoadingGivesTheLockBack() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state(), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        List<LockMachine.Step> s = m.quit("", now);
        assertTrue(has(s, LockMachine.Unhost.class));
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.QUIT, find(s, LockMachine.End.class).why());
    }

    @Test
    void handedToUsWaitsForTheRelease() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.YOURS, P1, false, 0, 0, now, wall);
        WorldState.State still = state("holder", who("m2", "keyB", "Ben"), "term", 4.0);
        assertTrue(m.state(still, now).isEmpty());
        assertTrue(has(m.poll(now + LockMachine.YOURS_READ, wall), LockMachine.Read.class));
        // Released: free and reserved for us.
        List<LockMachine.Step> s = m.state(state("term", 4.0, "reserved", Map.of("member", "m1", "until", 1_800_000_160.0)), now + 1_000);
        assertEquals(P1, find(s, LockMachine.Claim.class).have());
        // Never released: after 10 s the locations are asked.
        LockMachine n = machine();
        n.start(LockMachine.Mode.YOURS, P1, false, 0, 0, now, wall);
        assertTrue(has(n.state(still, now + LockMachine.YOURS_FOR), LockMachine.FetchStatement.class));
    }

    @Test
    void aLostReleaseAnswerGoesOnHosting() {
        LockMachine m = hosting();
        m.quit("m2", now);
        assertTrue(has(m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now), LockMachine.Read.class));
        // The read answered before the release gave up: still ours, but the release may yet land.
        assertTrue(m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now).isEmpty());
        assertTrue(has(m.releaseFailed(now), LockMachine.Read.class));
        List<LockMachine.Step> s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now);
        assertTrue(has(s, LockMachine.Resume.class));
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        assertFalse(has(s, LockMachine.TellYours.class));
    }

    @Test
    void aLastSaveThatCanNeverGoQuits() {
        LockMachine m = hosting();
        m.quit("m2", now);
        List<LockMachine.Step> s = m.saved("not_at_head", null, true, now);
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.QUIT, find(s, LockMachine.End.class).why());
    }

    @Test
    void anIncompleteLastSaveIsNotFinished() {
        LockMachine m = hosting();
        m.quit("m2", now);
        List<LockMachine.Step> s = m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), false, now);
        assertEquals(new LockMachine.Release(9, 2, false, null), find(s, LockMachine.Release.class));
    }

    @Test
    void noStatementForThreeMinutesEnds() {
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        m.state(state("holder", who("m3", "keyC", "Cleo"), "term", 4.0), now);
        assertFalse(has(m.noStatement(0, LockMachine.NoStatement.UNSURE, now + 1_000), LockMachine.End.class));
        assertTrue(has(m.poll(now + 1_000 + LockMachine.STATEMENT_AGAIN, wall), LockMachine.FetchStatement.class));
        List<LockMachine.Step> s = m.noStatement(0, LockMachine.NoStatement.UNSURE, now + LockMachine.STATEMENT_FOR);
        // Nobody said a link hosts it: what is known, not "Cleo is hosting now".
        assertEquals(new LockMachine.End(Worlds.Ended.UNSURE, "Cleo"), find(s, LockMachine.End.class));
    }

    @Test
    void removedWhileHostingCloses() {
        LockMachine m = hosting();
        List<LockMachine.Step> s = m.saved("not_member", null, true, now);
        assertTrue(has(s, LockMachine.Unhost.class));
        assertTrue(has(s, LockMachine.Close.class));
        assertEquals(Worlds.Ended.NOT_MEMBER, find(s, LockMachine.End.class).why());
    }

    @Test
    void refusalsThatWillNotChangeEnd() {
        for (String code : List.of("not_found", "bad_request", "unauthenticated", "not_holder")) {
            LockMachine m = machine();
            m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
            m.state(state(), now);
            assertEquals(Worlds.Ended.FAILED, find(m.refused(code, Map.of(), now), LockMachine.End.class).why(), code);
        }
    }

    @Test
    void keepWaitsForTheClose() {
        LockMachine m = hosting();
        m.hosting(1, false, now);
        List<LockMachine.Step> s = m.state(state("holder", who("m2", "keyB", "Ben"), "term", 3.0), now);
        assertTrue(kinds(s).indexOf(LockMachine.Close.class) < kinds(s).indexOf(LockMachine.Keep.class));
    }

    @Test
    void retriesBackOff() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.failed(now);
        assertTrue(m.poll(now + 4_999, wall).isEmpty());
        assertTrue(has(m.poll(now + 5_000, wall), LockMachine.Read.class));
        m.failed(now + 5_000);
        assertTrue(m.poll(now + 14_999, wall).isEmpty());
        assertTrue(has(m.poll(now + 15_000, wall), LockMachine.Read.class));
        assertNull(m.question());
    }

    @Test
    void aForcedSaveTheGameNeverAnswersIsAFrozenGame() {
        LockMachine m = hosting();
        // A forced save is asked; the game's thread hangs. Forced saves every minute ask no other meanwhile.
        m.asked(now);
        assertTrue(m.askingGame());
        assertFalse(has(m.poll(now + 60_000, wall), LockMachine.End.class), "no ticks while it saves is no sign");
        assertFalse(has(m.poll(now + LockMachine.HOOK_WITHIN - 1, wall), LockMachine.End.class));
        List<LockMachine.Step> s = m.poll(now + LockMachine.HOOK_WITHIN, wall);
        assertTrue(has(s, LockMachine.Unhost.class));
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.FROZEN, find(s, LockMachine.End.class).why());

        // Answered: the 30 s of a frozen game count from the answer.
        LockMachine n = hosting();
        n.asked(now);
        n.answered(now + 50_000);
        assertFalse(n.askingGame());
        assertFalse(has(n.poll(now + 79_999, wall), LockMachine.End.class));
        assertTrue(has(n.poll(now + 80_000, wall), LockMachine.End.class));
    }

    @Test
    void aLocationThatDroppedTheHostGetsItAgainOnceTheGateSaysItIsOurs() {
        for (int result : new int[] {1, 2, 5}) {
            LockMachine m = hosting();
            List<LockMachine.Step> s = m.hosting(result, false, now);
            assertFalse(find(s, LockMachine.Door.class).open());
            assertTrue(has(s, LockMachine.Read.class));
            assertEquals(LockMachine.Phase.AWAY, m.phase());
            s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now);
            assertEquals(new LockMachine.Host(PERMISSION, 2).term(), find(s, LockMachine.Host.class).term(), "result " + result);
            assertFalse(has(s, LockMachine.Door.class), "nobody gets in before a location took it again");
            assertEquals(LockMachine.Phase.HOSTING, m.phase());
            assertFalse(m.hostedAtLocation());
            s = m.hosting(0, false, now + 100);
            assertTrue(find(s, LockMachine.Door.class).open());
            // Once only.
            assertFalse(has(m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now), LockMachine.Host.class));
        }
    }

    @Test
    void aFailedReadAfterAConflictWhileComingBackReadsAgain() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, true, 0, 0, now, wall);
        m.state(state("last_host", mine()), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        assertEquals(List.of(LockMachine.Read.class), kinds(m.saved("conflict", null, true, now)));
        assertTrue(m.failed(now).isEmpty());
        assertTrue(has(m.poll(now + LockMachine.RETRY_FIRST, wall), LockMachine.Read.class), "asked again");
        List<LockMachine.Step> s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0, "last_host", mine()), now + 6_000);
        assertEquals(List.of(LockMachine.Save.class), kinds(s));
    }

    @Test
    void aWorldThatNeverOpensIsGivenUp() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.state(state(), now);
        assertTrue(has(m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now), LockMachine.Open.class));
        assertFalse(has(m.poll(now + LockMachine.OPEN_WITHIN - 1, wall), LockMachine.Release.class));
        List<LockMachine.Step> s = m.poll(now + LockMachine.OPEN_WITHIN, wall);
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.FAILED, find(s, LockMachine.End.class).why());

        // Nor again after a rollback.
        LockMachine n = hosting();
        n.hold();
        n.shut();
        n.reopening(now);
        assertFalse(has(n.poll(now + LockMachine.OPEN_WITHIN - 1, wall), LockMachine.End.class));
        assertTrue(has(n.poll(now + LockMachine.OPEN_WITHIN, wall), LockMachine.End.class));
    }

    @Test
    void aGameThatNeverTicksAfterAHandOverThatDidNotHappenIsFrozen() {
        LockMachine m = hosting();
        m.quit("m2", now);
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now);
        m.releaseFailed(now + 7_000);
        List<LockMachine.Step> s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now + 7_000);
        assertTrue(has(s, LockMachine.Resume.class));
        assertFalse(has(m.poll(now + 36_999, wall), LockMachine.End.class));
        assertEquals(Worlds.Ended.FROZEN, find(m.poll(now + 37_000, wall), LockMachine.End.class).why());
    }

    @Test
    void onlyNotYetForAMinuteIsUnreachable() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.links(true, now, wall);
        m.state(state(), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 2.0, "rev", 8.0)), PERMISSION, now);
        m.loaded(true, now);
        m.hosting(4, false, now);
        assertFalse(m.unreachable(now + LockMachine.UNREACHABLE_AFTER - 1));
        m.hosting(4, false, now + 5_000);
        assertTrue(m.unreachable(now + LockMachine.UNREACHABLE_AFTER));
        m.hosting(0, false, now + 65_000);
        assertFalse(m.unreachable(now + 65_000));
    }

    @Test
    void aPartNotSentIsKeptWhenSomebodyElseHeldTheLockSince() {
        // This computer last claimed term 2; Ben held it at term 3 and rolled it back to this computer's P1.
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, true, 2, 0, now, wall);
        List<LockMachine.Step> s = m.state(state("term", 3.0, "last_host", mine()), now);
        assertTrue(has(s, LockMachine.Keep.class), "never laid over a world somebody else played");
        assertEquals(P1, find(s, LockMachine.Prepare.class).pack());
        // Nobody else since its own claim: it goes on.
        LockMachine n = machine();
        n.start(LockMachine.Mode.HOST, P1, true, 3, 0, now, wall);
        s = n.state(state("term", 3.0, "last_host", mine()), now);
        assertEquals(P1, find(s, LockMachine.Claim.class).have());
    }

    @Test
    void quitAnywayAfter20sOrAtOnceWhileHandingOver() {
        LockMachine m = hosting();
        assertFalse(m.mayQuitAnyway(now));
        m.quit("m2", now);
        assertEquals(now, m.leftAt());
        assertFalse(m.mayQuitAnyway(now + LockMachine.ASK_QUIT_ANYWAY - 1));
        assertTrue(m.mayQuitAnyway(now + LockMachine.ASK_QUIT_ANYWAY));
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now + 1_000);
        assertEquals(LockMachine.Phase.HANDING_OVER, m.phase());
        assertTrue(m.mayQuitAnyway(now + 1_000));
    }

    @Test
    void anOpenedThatDidNotReachTheGateGoesAgain() {
        LockMachine m = hosting();
        // The gate was busy: again after 5 s, then 10.
        assertTrue(m.opened("unavailable", null, now).isEmpty());
        assertFalse(has(m.poll(now + LockMachine.RETRY_FIRST - 1, wall), LockMachine.Opened.class));
        assertEquals(new LockMachine.Opened(8, 2), find(m.poll(now + LockMachine.RETRY_FIRST, wall), LockMachine.Opened.class));
        // A save crossed it: at the gate's rev.
        m.opened("conflict", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), now + 5_000);
        assertFalse(has(m.poll(now + 14_999, wall), LockMachine.Opened.class));
        assertEquals(new LockMachine.Opened(9, 2), find(m.poll(now + 15_000, wall), LockMachine.Opened.class));
        // It landed, its answer lost: the lock says so, and nothing goes again.
        m.opened("offline", WorldState.Lock.read(lock("holder", mine(), "rev", 10.0, "opened", true)), now + 15_000);
        assertFalse(has(m.poll(now + 120_000, wall), LockMachine.Opened.class));
    }

    @Test
    void afterTheFilesWereDeletedOnlyTheNewestCopyOrTheOwnersOwnGoesOn() {
        Map<String, Object> deleted = Map.of("at", 1_800_000_050.0, "head", P2);
        Object[] gone = {"head", null, "whole", null, "deleted", deleted};
        // Ben, the last host, has P2: he claims it and uploads it again, whole, as the world opens.
        LockMachine ben = new LockMachine("keyB", "m2", false);
        ben.start(LockMachine.Mode.HOST, P2, false, 0, 0, now, wall);
        List<LockMachine.Step> s = ben.state(state(gone), now);
        assertEquals(P2, find(s, LockMachine.Claim.class).have());
        s = ben.claimed(WorldState.Lock.read(lock("holder", who("m2", "keyB", "Ben"), "head", null, "whole", null, "deleted", deleted)), PERMISSION, now);
        assertTrue(has(s, LockMachine.Open.class));
        assertTrue(has(ben.loaded(true, now), LockMachine.Save.class), "uploaded again at once");

        // Anyone else is told who has it: nothing at the gate to bring a copy to.
        LockMachine cleo = new LockMachine("keyC", "m3", false);
        cleo.copySavedAt(1_799_000_000L);
        cleo.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        s = cleo.state(state(gone), now);
        assertFalse(has(s, LockMachine.Prepare.class));
        assertEquals(new LockMachine.End(Worlds.Ended.FILES_DELETED, "Ben"), find(s, LockMachine.End.class));

        // So is the owner without a copy here.
        LockMachine none = machine();
        none.start(LockMachine.Mode.HOST, "", false, 0, 0, now, wall);
        assertEquals(new LockMachine.End(Worlds.Ended.FILES_DELETED, "Ben"), find(none.state(state(gone), now), LockMachine.End.class));

        // The owner with an older copy is asked, told how old it is, and goes on from it.
        LockMachine anna = machine();
        anna.copySavedAt(1_799_000_000L);
        anna.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        s = anna.state(state(gone), now);
        assertEquals(new Worlds.Question("OLDER", "Ben", 1_799_000_000L, -1), find(s, LockMachine.Ask.class).question());
        assertTrue(has(anna.answer(true, now), LockMachine.Read.class));
        LockMachine.Claim c = find(anna.state(state(gone), now), LockMachine.Claim.class);
        assertTrue(c.acceptOlder());
        assertEquals(P1, c.have());
    }

    private static final Map<String, Object> DELETED_AT_P2 = Map.of("at", 1_800_000_050.0, "head", P2);

    /** Cleo held it, her game is gone, and the stored copy was deleted a week later: head and whole are null. */
    private static WorldState.State deletedUnderCleo() {
        return state("holder", who("m3", "keyC", "Cleo"), "term", 4.0, "head", null, "whole", null, "deleted", DELETED_AT_P2);
    }

    @Test
    void aTakeoverOfADeletedCopyNeverEmptiesTheFolder() {
        // A copy at the deleted head claims with it, with a statement.
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.GONE, P2, false, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(deletedUnderCleo(), now);
        assertFalse(has(s, LockMachine.Prepare.class));
        assertEquals(4, find(s, LockMachine.FetchStatement.class).term());
        s = m.statement(new byte[107], now);
        assertFalse(has(s, LockMachine.Prepare.class));
        LockMachine.Claim c = find(s, LockMachine.Claim.class);
        assertEquals(P2, c.have());
        assertEquals(107, c.gone().length);

        // Any other copy is told who has the newest; the folder is left as it is.
        LockMachine n = new LockMachine(ME, "m1", false);
        n.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        s = n.state(deletedUnderCleo(), now);
        assertFalse(has(s, LockMachine.Prepare.class));
        assertEquals(new LockMachine.End(Worlds.Ended.FILES_DELETED, "Ben"), find(s, LockMachine.End.class));
    }

    /** Our copy's files were deleted, and Ben's upload of his was cut off after its first pack. */
    private static WorldState.State uploadCutOff(Object... more) {
        Object[] lock = {"head", P3, "whole", null, "finished", false};
        Object[] all = java.util.Arrays.copyOf(lock, lock.length + more.length);
        System.arraycopy(more, 0, all, lock.length, more.length);
        return state(all);
    }

    @Test
    void anUploadCutOffHalfwayNeverEmptiesAnotherCopy() {
        // A co-host opens the world: told who has the newest.
        LockMachine cleo = new LockMachine("keyC", "m3", false);
        cleo.copySavedAt(1_799_000_000L);
        cleo.start(LockMachine.Mode.HOST, P2, false, 0, 0, now, wall);
        List<LockMachine.Step> s = cleo.state(uploadCutOff(), now);
        assertEquals(List.of(LockMachine.End.class), kinds(s));
        assertEquals(new LockMachine.End(Worlds.Ended.FILES_DELETED, "Ben"), find(s, LockMachine.End.class));

        // Nor does one without a copy drop what Ben sent.
        LockMachine none = new LockMachine("keyC", "m3", false);
        none.start(LockMachine.Mode.HOST, "", false, 0, 0, now, wall);
        assertEquals(List.of(LockMachine.End.class), kinds(none.state(uploadCutOff(), now)));

        // A takeover from Ben, whose game is gone: also with play of its own that was not sent.
        for (boolean unsent : List.of(false, true)) {
            LockMachine gone = new LockMachine("keyC", "m3", false);
            gone.start(LockMachine.Mode.GONE, P2, unsent, 0, 0, now, wall);
            s = gone.state(uploadCutOff("holder", who("m2", "keyB", "Ben"), "term", 4.0), now);
            assertEquals(List.of(LockMachine.FetchStatement.class), kinds(s));
            s = gone.statement(new byte[107], now);
            assertEquals(List.of(LockMachine.End.class), kinds(s));
        }

        // Ben goes on where it stopped.
        LockMachine ben = new LockMachine("keyB", "m2", false);
        ben.start(LockMachine.Mode.HOST, P3, true, 1, 0, now, wall);
        assertEquals(P3, find(ben.state(uploadCutOff(), now), LockMachine.Claim.class).have());

        // The owner may go on from the copy here, which is uploaded whole.
        LockMachine anna = machine();
        anna.copySavedAt(1_799_000_000L);
        anna.start(LockMachine.Mode.HOST, P2, false, 0, 0, now, wall);
        assertEquals("OLDER", find(anna.state(uploadCutOff(), now), LockMachine.Ask.class).question().kind());
        anna.answer(true, now);
        s = anna.state(uploadCutOff(), now);
        assertFalse(has(s, LockMachine.Prepare.class));
        assertNull(find(s, LockMachine.Claim.class).have());
        s = anna.claimed(WorldState.Lock.read(lock("holder", mine(), "head", null, "whole", null)), PERMISSION, now);
        assertTrue(has(s, LockMachine.Open.class));
        assertTrue(has(anna.loaded(true, now), LockMachine.Save.class));
    }

    @Test
    void aDownloadThatFailsAfterAWhileAwayGivesTheLockBack() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 1, 0, now, wall);
        m.links(true, now, wall);
        m.state(rewindAsked(), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
        m.rewound(WorldState.Lock.read(lock("holder", mine(), "rev", 9.0, "whole", P3)), false, now);
        m.links(false, now, wall);
        assertTrue(has(m.poll(now + 45_000, wall + 45_000), LockMachine.Read.class));
        // The read fails first: that is no failed download.
        assertFalse(has(m.failed(now + 50_000), LockMachine.End.class));
        List<LockMachine.Step> s = m.prepareFailed(now + 60_000);
        assertEquals(List.of(LockMachine.Unhost.class, LockMachine.Release.class, LockMachine.End.class), kinds(s));
        assertEquals(Worlds.Ended.FAILED, find(s, LockMachine.End.class).why());
    }

    @Test
    void theOwnerGoesOnFromAnOlderCopyUnderAGoneHolder() {
        LockMachine m = machine();
        m.copySavedAt(1_799_000_000L);
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(deletedUnderCleo(), now);
        assertFalse(has(s, LockMachine.Prepare.class));
        assertEquals("OLDER", find(s, LockMachine.Ask.class).question().kind());
        assertTrue(has(m.answer(true, now), LockMachine.Read.class));
        s = m.state(deletedUnderCleo(), now);
        assertEquals(4, find(s, LockMachine.FetchStatement.class).term());
        s = m.statement(new byte[107], now);
        assertFalse(has(s, LockMachine.Prepare.class));
        LockMachine.Claim c = find(s, LockMachine.Claim.class);
        assertEquals(P1, c.have());
        assertTrue(c.acceptOlder());
        assertEquals(107, c.gone().length);
    }

    @Test
    void theHolderWhoseCopyWasDeletedClaimsOnlyWhatItHas() {
        Object[] ours = {"holder", mine(), "term", 4.0, "head", null, "whole", null, "deleted", DELETED_AT_P2};
        // Its folder is at another pack, nothing unsent in it: not claimed as if it were the deleted head.
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        List<LockMachine.Step> s = m.state(state(ours), now);
        assertFalse(has(s, LockMachine.Claim.class));
        assertFalse(has(s, LockMachine.Prepare.class));
        assertEquals(new LockMachine.End(Worlds.Ended.FILES_DELETED, "Ben"), find(s, LockMachine.End.class));

        // The owner is asked, and goes on from it.
        LockMachine o = machine();
        o.copySavedAt(1_799_000_000L);
        o.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        assertEquals("OLDER", find(o.state(state(ours), now), LockMachine.Ask.class).question().kind());
        o.answer(true, now);
        LockMachine.Claim c = find(o.state(state(ours), now), LockMachine.Claim.class);
        assertEquals(P1, c.have());
        assertTrue(c.acceptOlder());

        // At the deleted head, or with its own save not sent: it claims with the deleted head.
        for (boolean unsent : new boolean[] {false, true}) {
            LockMachine h = new LockMachine(ME, "m1", false);
            h.start(LockMachine.Mode.HOST, unsent ? P1 : P2, unsent, 0, 0, now, wall);
            assertEquals(P2, find(h.state(state(ours), now), LockMachine.Claim.class).have(), "unsent " + unsent);
        }
    }

    @Test
    void aClaimBackWhoseAnswerWasLostGoesOnHosting() {
        LockMachine m = hosting();
        m.quit("m2", now);
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        m.copyAt(P1);
        assertTrue(has(m.state(state("rev", 10.0, "term", 2.0, "reserved", null), now + 180_000), LockMachine.Claim.class));
        assertTrue(has(m.refused("offline", Map.of(), now + 180_100), LockMachine.Read.class));
        // The claim landed: the lock is ours at the next term.
        List<LockMachine.Step> s = m.state(state("holder", mine(), "term", 3.0, "rev", 11.0), now + 182_000);
        assertFalse(has(s, LockMachine.MoveAway.class), "nobody is sent to an address nobody hosts");
        assertTrue(has(s, LockMachine.Resume.class));
        assertEquals(3, find(s, LockMachine.Host.class).term());
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        s = m.hosting(0, false, now + 182_100);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(new LockMachine.Opened(11, 3), find(s, LockMachine.Opened.class));
    }

    @Test
    void aHandOverRefusedForGoodQuits() {
        LockMachine m = hosting();
        m.quit("m2", now);
        m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        // The member it named was removed meanwhile: given up to nobody, and the world does not go on.
        List<LockMachine.Step> s = m.releaseRefused();
        assertEquals(new LockMachine.Release(9, 2, true, null), find(s, LockMachine.Release.class));
        assertTrue(has(s, LockMachine.Unhost.class));
        assertEquals(Closing.QUIT, find(s, LockMachine.Close.class).why());
        assertEquals(Worlds.Ended.QUIT, find(s, LockMachine.End.class).why());
        assertFalse(has(s, LockMachine.Resume.class));
    }

    @Test
    void aReadFromBeforeTheReleaseGaveUpIsNotTaken() {
        LockMachine m = hosting();
        m.quit("m2", now);
        assertTrue(has(m.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now), LockMachine.Read.class));
        // That read is still on its way when the release gives up.
        assertTrue(m.releaseFailed(now + 7_000).isEmpty());
        List<LockMachine.Step> s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now + 7_100);
        assertEquals(List.of(LockMachine.Read.class), kinds(s), "asked again");
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now + 7_200);
        assertTrue(has(s, LockMachine.Resume.class));
    }

    @Test
    void refusedStatementsEndAfterFour() {
        LockMachine m = new LockMachine(ME, "m1", false);
        m.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        WorldState.State held = state("holder", who("m3", "keyC", "Cleo"), "term", 4.0);
        m.state(held, now);
        long t = now;
        for (int i = 1; i < LockMachine.BAD_STATEMENTS; i++) {
            assertTrue(has(m.statement(new byte[107], t), LockMachine.Claim.class));
            assertFalse(has(m.refused("bad_statement", Map.of(), t), LockMachine.End.class), "refused " + i);
            t += LockMachine.STATEMENT_AGAIN;
            assertTrue(has(m.poll(t, wall), LockMachine.Read.class));
            assertTrue(has(m.state(held, t), LockMachine.FetchStatement.class));
        }
        m.statement(new byte[107], t);
        assertEquals(new LockMachine.End(Worlds.Ended.UNSURE, "Cleo"), find(m.refused("bad_statement", Map.of(), t), LockMachine.End.class));

        // Or once it has asked for 3 minutes.
        LockMachine n = new LockMachine(ME, "m1", false);
        n.start(LockMachine.Mode.GONE, P1, false, 0, 0, now, wall);
        n.state(held, now);
        n.statement(new byte[107], now + LockMachine.STATEMENT_FOR);
        assertEquals(Worlds.Ended.UNSURE, find(n.refused("bad_statement", Map.of(), now + LockMachine.STATEMENT_FOR), LockMachine.End.class).why());
    }

    @Test
    void awayWhileLoadingOpensOnlyOnceTheGateSaysItIsOurs() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        m.links(true, now, wall);
        m.state(state(), now);
        m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 2.0, "rev", 8.0)), PERMISSION, now);
        m.links(false, now, wall);
        assertFalse(has(m.poll(now + 44_999, wall + 44_999), LockMachine.Read.class));
        assertTrue(has(m.poll(now + 45_000, wall + 45_000), LockMachine.Read.class));
        // Back, and a location takes the HOST; the world opens before the gate answers.
        m.links(true, now + 50_000, wall + 50_000);
        m.hosting(0, false, now + 50_000);
        List<LockMachine.Step> s = m.loaded(true, now + 51_000);
        assertFalse(has(s, LockMachine.Door.class), "nobody gets in before the gate said it is ours");
        assertEquals(LockMachine.Phase.AWAY, m.phase());
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 8.0), now + 52_000);
        assertTrue(find(s, LockMachine.Door.class).open());
        assertEquals(LockMachine.Phase.HOSTING, m.phase());

        // The gate answers while it still loads: it opens as ever.
        LockMachine n = machine();
        n.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        n.links(true, now, wall);
        n.state(state(), now);
        n.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 2.0, "rev", 8.0)), PERMISSION, now);
        n.links(false, now, wall);
        n.poll(now + 45_000, wall + 45_000);
        n.links(true, now + 50_000, wall + 50_000);
        n.state(state("holder", mine(), "term", 2.0, "rev", 8.0), now + 50_000);
        n.hosting(0, false, now + 50_000);
        assertTrue(find(n.loaded(true, now + 51_000), LockMachine.Door.class).open());
    }

    @Test
    void longWaitsFromTheGateAreCapped() {
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 0, 0, now, wall);
        assertTrue(m.state(state("reserved", Map.of("member", "m2", "until", 1_800_090_000.0)), now).isEmpty());
        assertFalse(has(m.poll(now + LockMachine.RETRY_LAST - 1, wall), LockMachine.Read.class));
        assertTrue(has(m.poll(now + LockMachine.RETRY_LAST, wall), LockMachine.Read.class));
        m.state(state(), now + LockMachine.RETRY_LAST);
        long t = now + LockMachine.RETRY_LAST;
        m.refused("unavailable", Map.of("retry_in", 3600.0), t);
        assertFalse(has(m.poll(t + LockMachine.RETRY_LAST - 1, wall), LockMachine.Read.class));
        assertTrue(has(m.poll(t + LockMachine.RETRY_LAST, wall), LockMachine.Read.class));
    }

    @Test
    void aPartNotSentIsKeptWhenSomebodyElseHoldsTheLock() {
        // This computer crashed with a part not sent; Ben took over at its own P1 and holds it, gone now too.
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, true, 2, 0, now, wall);
        WorldState.State held = state("holder", who("m2", "keyB", "Ben"), "term", 3.0, "last_host", mine());
        List<LockMachine.Step> s = m.state(held, now);
        assertEquals(List.of(LockMachine.Keep.class, LockMachine.Prepare.class), kinds(s), "never laid over Ben's term");
        assertEquals(P1, find(s, LockMachine.Prepare.class).pack());
        m.prepared(P1, now);
        s = m.state(held, now);
        assertEquals(3, find(s, LockMachine.FetchStatement.class).term());
        s = m.statement(new byte[107], now);
        assertEquals(P1, find(s, LockMachine.Claim.class).have());
        s = m.claimed(WorldState.Lock.read(lock("holder", mine(), "term", 4.0)), PERMISSION, now);
        assertFalse(has(s, LockMachine.Save.class), "nothing of its own goes up");
        assertTrue(has(s, LockMachine.Open.class));
    }

    @Test
    void aWorldThatLeftTheLocationsConfigIsAway() {
        LockMachine m = hosting();
        // A 4 from a location that had taken this term: hosting there ended (PROTOCOL 12).
        List<LockMachine.Step> s = m.hosting(4, true, now);
        assertFalse(find(s, LockMachine.Door.class).open());
        assertTrue(has(s, LockMachine.Read.class));
        assertEquals(LockMachine.Phase.AWAY, m.phase());
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now);
        assertTrue(has(s, LockMachine.Host.class));
        // Not yet in the config again: the door stays shut, and friends are told after a minute.
        assertTrue(m.hosting(4, false, now).isEmpty());
        assertTrue(m.unreachable(now + LockMachine.UNREACHABLE_AFTER));
        assertTrue(find(m.hosting(0, false, now + 70_000), LockMachine.Door.class).open());
    }

    @Test
    void aGameThatStopsItselfIsNotFrozenWhileItSaves() {
        LockMachine m = hosting();
        m.ticked(now);
        m.stopping(now + 1_000);
        assertFalse(has(m.poll(now + 60_000, wall), LockMachine.End.class), "its stop and save take long, without ticks");
        assertTrue(m.quit("", now + 70_000).contains(new LockMachine.StandStill()));
        assertFalse(has(m.poll(now + 200_000, wall), LockMachine.End.class));
        // A stop that never ends is a frozen game.
        LockMachine n = hosting();
        n.stopping(now);
        assertFalse(has(n.poll(now + LockMachine.HOOK_WITHIN - 1, wall), LockMachine.End.class));
        assertEquals(Worlds.Ended.FROZEN, find(n.poll(now + LockMachine.HOOK_WITHIN, wall), LockMachine.End.class).why());
    }

    @Test
    void theDoorStaysShutWhileTheWorldReloadsAndOpensWithTheNewPort() {
        LockMachine m = hosting();
        assertFalse(find(m.shut(), LockMachine.Door.class).open());
        // A link reconnects meanwhile: a location takes the HOST again, but the world is closed.
        assertFalse(has(m.hosting(0, false, now), LockMachine.Door.class), "not at the old port");
        assertTrue(find(m.reopened(true), LockMachine.Door.class).open());
        // Even had the door been open: the game listens at a new port, so a Door goes out again.
        m.shut();
        m.hosting(0, false, now);
        m.reopened(true);
        assertTrue(m.doorOpen());
        assertTrue(find(m.reopened(true), LockMachine.Door.class).open());
    }

    private static WorldState.State off(WorldState.State s) {
        return new WorldState.State(s.now(), s.id(), s.game(), s.address(), s.name(), "off", 0, s.you(), s.members(),
                0, 0, 0, "", "", s.lock(), null, List.of(), null);
    }

    @Test
    void notSharedWhileLeavingOrHandingOverCloses() {
        LockMachine m = hosting();
        m.quit("", now);
        List<LockMachine.Step> s = m.state(off(state("holder", mine(), "term", 2.0)), now);
        assertEquals(Closing.NOT_SHARED, find(s, LockMachine.Close.class).why());
        LockMachine h = hosting();
        h.quit("m2", now);
        h.saved("", WorldState.Lock.read(lock("holder", mine(), "rev", 9.0)), true, now);
        assertEquals(LockMachine.Phase.HANDING_OVER, h.phase());
        s = h.state(off(state("rev", 10.0, "term", 2.0)), now);
        assertEquals(Closing.NOT_SHARED, find(s, LockMachine.Close.class).why());
    }

    @Test
    void turnedOffWhileHostedTheLockIsGivenUp() {
        LockMachine m = hosting();
        List<LockMachine.Step> s = m.state(off(state("holder", mine(), "term", 2.0, "rev", 12.0)), now);
        LockMachine.Release r = find(s, LockMachine.Release.class);
        assertEquals(12, r.rev());
        assertEquals(2, r.term());
        assertFalse(r.finished());
        assertTrue(s.indexOf(find(s, LockMachine.Close.class)) < s.indexOf(r));
        // Held by somebody else by then: nothing to give up.
        LockMachine o = hosting();
        assertFalse(has(o.state(off(state("term", 3.0)), now), LockMachine.Release.class));
    }

    @Test
    void aReadThatCrossedASaveDoesNotLowerTheRev() {
        LockMachine m = hosting();
        m.state(state("holder", mine(), "term", 2.0, "rev", 12.0), now);
        m.state(state("holder", mine(), "term", 2.0, "rev", 10.0), now);
        assertEquals(12, find(m.state(off(state("holder", mine(), "term", 2.0, "rev", 10.0)), now), LockMachine.Release.class).rev());
    }

    @Test
    void aLocationThatKeepsDroppingTheHostIsAskedAgainMoreSlowly() {
        LockMachine m = hosting();
        WorldState.State ours = state("holder", mine(), "term", 2.0, "rev", 9.0);
        assertTrue(has(m.hosting(5, false, now), LockMachine.Read.class));
        assertTrue(has(m.state(ours, now), LockMachine.Host.class));
        // Dropped again though the gate says it is ours: the read waits.
        assertFalse(has(m.hosting(5, false, now + 10), LockMachine.Read.class));
        assertEquals(LockMachine.Phase.AWAY, m.phase());
        assertFalse(has(m.poll(now + 10 + LockMachine.RETRY_FIRST - 1, wall), LockMachine.Read.class));
        assertTrue(has(m.poll(now + 10 + LockMachine.RETRY_FIRST, wall), LockMachine.Read.class));
        assertTrue(has(m.state(ours, now + 6_000), LockMachine.Host.class));
        m.hosting(5, false, now + 6_000);
        assertFalse(has(m.poll(now + 6_000 + 2 * LockMachine.RETRY_FIRST - 1, wall), LockMachine.Read.class), "longer each time");
        assertTrue(has(m.poll(now + 6_000 + 2 * LockMachine.RETRY_FIRST, wall), LockMachine.Read.class));
        // Taken: the next drop reads at once again.
        assertTrue(has(m.state(ours, now + 20_000), LockMachine.Host.class));
        m.hosting(0, false, now + 20_000);
        assertTrue(has(m.hosting(5, false, now + 30_000), LockMachine.Read.class));
    }

    @Test
    void aComputerThatSleptIsNoFrozenGame() {
        LockMachine m = hosting();
        m.awake(now, wall);
        m.ticked(now);
        // Ten minutes asleep, on a clock that ran on; the last tick before it is told late.
        long at = now + 600_000;
        List<LockMachine.Step> s = m.awake(at, wall + 600_000);
        assertFalse(find(s, LockMachine.Door.class).open());
        assertTrue(has(s, LockMachine.Read.class));
        assertEquals(LockMachine.Phase.AWAY, m.phase());
        m.ticked(now + 100);
        assertFalse(has(m.poll(at, wall + 600_000), LockMachine.End.class));
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), at + 500);
        assertEquals(2, find(s, LockMachine.Host.class).term());
        assertFalse(m.doorOpen(), "until a location has it again");
        assertTrue(find(m.hosting(0, false, at + 600), LockMachine.Door.class).open());
        // And from then on it can freeze.
        assertEquals(Worlds.Ended.FROZEN, find(m.poll(at + 30_000, wall + 630_000), LockMachine.End.class).why());
    }

    @Test
    void aShortSleepChangesNothing() {
        LockMachine m = hosting();
        m.awake(now, wall);
        m.ticked(now);
        assertEquals(List.of(), m.awake(now + 35_000, wall + 35_000));
        assertEquals(List.of(), m.poll(now + 35_000, wall + 35_000));
        assertEquals(LockMachine.Phase.HOSTING, m.phase());
        long at = now + 35_000;
        for (int i = 250; i < 30_000; i += 250) {
            m.awake(at + i, wall + 35_000 + i);
            assertFalse(has(m.poll(at + i, wall + 35_000 + i), LockMachine.End.class));
        }
        m.awake(at + 30_000, wall + 65_000);
        assertEquals(Worlds.Ended.FROZEN, find(m.poll(at + 30_000, wall + 65_000), LockMachine.End.class).why());
    }

    @Test
    void aReadFromBeforeTheSleepIsNotTaken() {
        LockMachine m = hosting();
        m.awake(now, wall);
        // The minute's read is on its way as the computer sleeps, on a clock that stands still meanwhile.
        m.ticked(now + LockMachine.READ_EVERY);
        assertTrue(has(m.poll(now + LockMachine.READ_EVERY, wall), LockMachine.Read.class));
        List<LockMachine.Step> s = m.awake(now + 1_000, wall + 3_600_000);
        assertFalse(has(s, LockMachine.Read.class), "one is on its way");
        s = m.state(state("holder", mine(), "term", 2.0, "rev", 9.0), now + 61_000);
        assertEquals(List.of(LockMachine.Read.class), kinds(s), "asked again");
        s = m.state(state("holder", who("m2", "keyB", "Ben"), "term", 3.0), now + 62_000);
        assertEquals(Worlds.Ended.HOSTED_ELSEWHERE, find(s, LockMachine.End.class).why());
    }

    @Test
    void aClaimOfAnEarlierSessionThatWorkedIsNobodyElses() {
        for (boolean known : new boolean[] {true, false}) {
            LockMachine m = machine();
            m.start(LockMachine.Mode.HOST, P1, true, 1, 0, now, wall);
            if (known) m.ownTerm(2);
            List<LockMachine.Step> s = m.state(state("term", 2.0, "finished", false, "last_host", mine()), now);
            assertEquals(!known, has(s, LockMachine.Keep.class));
            assertEquals(known, has(s, LockMachine.Claim.class));
        }
    }

    private static WorldState.State rewindAsked() {
        WorldState.State s = state("last_host", mine());
        return new WorldState.State(s.now(), s.id(), s.game(), s.address(), s.name(), s.worldState(), s.deleteAt(), s.you(), s.members(), s.forcedSaveS(),
                s.sizeLimit(), s.stored(), s.modsHash(), s.gameVersion(), s.lock(), s.summary(),
                List.of(new WorldState.Request("r1", "rollback", "m1", s.now(), 1, "", "", -1)), s.permission());
    }

    @Test
    void aRewindAskedWhileTheWorldWasClosedGoesBeforeItOpens() {
        for (String code : List.of("", "too_large")) {
            LockMachine m = machine();
            m.start(LockMachine.Mode.HOST, P1, true, 1, 0, now, wall);
            m.state(rewindAsked(), now);
            List<LockMachine.Step> s = m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now);
            assertFalse(has(s, LockMachine.Rewind.class), "what was not sent goes first");
            s = m.saved(code, null, true, now);
            assertFalse(has(s, LockMachine.Open.class));
            boolean keep = find(s, LockMachine.Rewind.class).keep();
            assertEquals(!code.isEmpty(), keep);
            s = m.rewound(WorldState.Lock.read(lock("holder", mine(), "rev", 9.0, "whole", P3)), keep, now);
            assertEquals(keep ? List.of(LockMachine.Keep.class, LockMachine.Prepare.class) : List.of(LockMachine.Prepare.class), kinds(s));
            assertEquals(P3, find(s, LockMachine.Prepare.class).pack());
            assertEquals(List.of(LockMachine.Open.class), kinds(m.prepared(P3, now)), "once");
            assertFalse(has(m.loaded(true, now), LockMachine.Save.class), "nothing of before the rewind is left to send");
        }
        LockMachine m = machine();
        m.start(LockMachine.Mode.HOST, P1, false, 1, 0, now, wall);
        m.state(rewindAsked(), now);
        assertTrue(has(m.claimed(WorldState.Lock.read(lock("holder", mine())), PERMISSION, now), LockMachine.Rewind.class));
        List<LockMachine.Step> s = m.rewindFailed();
        assertFalse(find(s, LockMachine.Release.class).finished());
        assertEquals(Worlds.Ended.FAILED, find(s, LockMachine.End.class).why());
    }
}
