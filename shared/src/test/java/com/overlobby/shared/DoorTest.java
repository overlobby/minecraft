package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Worlds.Access;
import com.overlobby.core.Worlds.AccessList;
import com.overlobby.core.Worlds.Answer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DoorTest {
    @TempDir Path folder;
    private final AtomicLong now = new AtomicLong();
    private final UUID kay = UUID.randomUUID();
    private People people;
    private Door door;

    @BeforeEach
    void setUp() {
        people = new People(folder.resolve("private").resolve("players.txt"), Runnable::run);
        door = new Door(people, now::get);
        door.ask(true);
    }

    private Door.Answer join(Object connection, UUID id) {
        return door.answer(connection, () -> true, id, "mossy_kay", true);
    }

    @Test
    void waitsThenComesInAndIsRemembered() {
        assertEquals(Door.Answer.WAIT, join("a", kay));
        assertEquals(Door.Answer.WAIT, join("a", kay));
        assertEquals(1, door.waiting().size());
        door.letIn(door.waiting().get(0).person());
        assertEquals(Door.Answer.ENTER, join("a", kay));
        assertEquals(0, door.waiting().size());
        People again = new People(folder.resolve("private").resolve("players.txt"), Runnable::run);
        assertTrue(again.isAllowed(kay));
    }

    @Test
    void blockedStaysOutAlsoWithoutAsking() {
        join("a", kay);
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(Door.Answer.BLOCKED, join("a", kay));
        door.ask(false);
        assertEquals(Door.Answer.BLOCKED, join("b", kay));
        people.unblock(kay);
        assertEquals(Door.Answer.ENTER, join("b", kay));
    }

    @Test
    void anUnconfirmedAccountNeverComesIn() {
        door.ask(false);
        assertEquals(Door.Answer.NOT_CONFIRMED, door.answer("a", () -> true, kay, "mossy_kay", false));
    }

    @Test
    void everyoneTurnedAwayReadsWhyAndTheReasonIsKnown() {
        for (Door.Answer a : Door.Answer.values()) {
            boolean away = a != Door.Answer.ENTER && a != Door.Answer.WAIT;
            assertEquals(away, a.why != null, a.name());
            // A key without a text would show as the key.
            if (away) assertTrue(a.text().contains(" "), a.name());
        }
        assertEquals("You’re using the host’s Minecraft account. Join with your own.", Door.Answer.OWN_ACCOUNT.text());
    }

    @Test
    void noAnswerEndsBeforeTheGameGivesUp() {
        join("a", kay);
        now.set(Door.WAIT_MS - 1);
        assertEquals(Door.Answer.WAIT, join("a", kay));
        now.set(Door.WAIT_MS);
        assertEquals(Door.Answer.ASK_HOST, join("a", kay));
        assertEquals(Door.Answer.WAIT, join("b", kay));
    }

    @Test
    void whoGotNoAnswerIsKeptForAWhile() {
        join("a", kay);
        assertEquals(List.of(), door.missed());
        now.set(Door.WAIT_MS);
        join("a", kay);
        assertEquals(kay, door.missedNews().id());
        assertNull(door.missedNews());
        assertEquals(List.of(kay), missed());
        // At the door again: the question is the one to answer.
        join("b", kay);
        assertEquals(List.of(), door.missed());
        now.addAndGet(Door.WAIT_MS);
        join("b", kay);
        assertEquals(List.of(kay), missed());
        now.addAndGet(Door.MISSED_MS - 1);
        assertEquals(9, door.minutesSince(door.missed().get(0)));
        now.addAndGet(1);
        assertEquals(List.of(), door.missed());
    }

    @Test
    void lettingInAfterwardsCountsForTheNextTry() {
        join("a", kay);
        now.set(Door.WAIT_MS);
        join("a", kay);
        door.letIn(door.missed().get(0).person());
        assertEquals(List.of(), door.missed());
        assertNull(door.missedNews());
        assertEquals(Door.Answer.ENTER, join("b", kay));
    }

    @Test
    void whoGaveUpIsKeptTooAndWhoIsBlockedIsNot() {
        boolean[] there = {true};
        UUID other = UUID.randomUUID();
        door.answer("a", () -> there[0], kay, "mossy_kay", true);
        door.answer("b", () -> there[0], other, "cara", true);
        there[0] = false;
        assertEquals(List.of(other, kay), missed());
        // They left by themselves: no news of an answer that came too late.
        assertNull(door.missedNews());
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(List.of(other), missed());
        // Everybody gets in now.
        door.ask(false);
        assertEquals(List.of(), door.missed());
    }

    @Test
    void whoGotAnAnswerIsNeverListedAsMissed() {
        boolean[] there = {true};
        UUID other = UUID.randomUUID();
        door.answer("a", () -> there[0], kay, "mossy_kay", true);
        door.answer("b", () -> there[0], other, "cara", true);
        // Answered, and gone before the game asks the door again.
        door.letIn(new Person(kay, "mossy_kay"));
        door.block(new Person(other, "cara"));
        there[0] = false;
        assertEquals(List.of(), missed());
    }

    @Test
    void whoIsBlockedFromTheSharedWorldElsewhereIsNotListed() {
        Kept kept = new Kept();
        kept.access = new Access(1, true, List.of(), List.of());
        door.world(new WorldAccess(() -> kept.access, kept));
        join("a", kay);
        now.set(Door.WAIT_MS);
        join("a", kay);
        assertEquals(List.of(kay), missed());
        kept.access = new Access(2, true, List.of(), List.of(kay));
        assertEquals(List.of(), door.missed());
        assertNull(door.missedNews());
    }

    @Test
    void whoWaitsWhileTheWorldBecomesSharedIsListed() {
        join("a", kay);
        Kept kept = new Kept();
        kept.access = new Access(1, true, List.of(), List.of());
        java.util.concurrent.atomic.AtomicBoolean open = new java.util.concurrent.atomic.AtomicBoolean(false);
        door.world(new WorldAccess(() -> kept.access, open::get, kept));
        assertEquals(Door.Answer.NOT_YET, join("a", kay));
        assertEquals(List.of(kay), missed());
    }

    @Test
    void strangersDontFillTheMemory() {
        boolean[] there = {true};
        for (int i = 0; i < 100; i++) {
            there[0] = true;
            door.answer(i, () -> there[0], new UUID(1, i), "p" + i, true);
            there[0] = false;
            door.waiting();
        }
        assertEquals(10, door.missed().size());
        assertEquals(new UUID(1, 99), door.missed().get(0).person().id());
    }

    private List<UUID> missed() {
        return door.missed().stream().map(one -> one.person().id()).toList();
    }

    @Test
    void fiveWaitAndEachAccountOnce() {
        for (int i = 0; i < Door.MAX_WAITING; i++) assertEquals(Door.Answer.WAIT, join(i, new UUID(0, i)));
        assertEquals(Door.Answer.BUSY, join("six", kay));
        assertEquals(Door.Answer.TWICE, join("again", new UUID(0, 1)));
    }

    @Test
    void whoLeavesMakesRoom() {
        boolean[] there = {true};
        door.answer("a", () -> there[0], kay, "mossy_kay", true);
        there[0] = false;
        assertEquals(0, door.waiting().size());
        assertEquals(Door.Answer.WAIT, join("b", kay));
    }

    @Test
    void twoGamesKeepEachOthersBlocks() throws Exception {
        Path file = folder.resolve("private").resolve("players.txt");
        People other = new People(file, Runnable::run);
        UUID second = UUID.randomUUID();
        people.block(new Person(kay, "a"));
        other.block(new Person(second, "b\nblocked x"));
        assertTrue(other.isBlocked(kay));
        People again = new People(file, Runnable::run);
        assertTrue(again.isBlocked(kay) && again.isBlocked(second));
        assertEquals(2, Files.readAllLines(file).size());
    }

    @Test
    void anUnreadableListIsKnown() throws Exception {
        Path file = folder.resolve("players.txt");
        Files.createDirectory(file);
        assertFalse(new People(file, Runnable::run).readable());
    }

    /** A shared world's lists, as the core would keep them; {@code answers} false: the gate can't be reached. */
    private static final class Kept implements WorldAccess.Changes {
        Access access = Access.NONE;
        boolean answers = true;

        @Override
        public void change(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
            if (!answers) {
                then.accept(new Answer<>(null, "offline"));
                return;
            }
            List<UUID> removed = new ArrayList<>(access.removed());
            List<UUID> blocked = new ArrayList<>(access.blocked());
            List<UUID> one = list == AccessList.REMOVED ? removed : blocked;
            one.remove(player);
            if (add) one.add(player);
            access = new Access(access.version() + 1, access.askToJoin(), removed, blocked);
            then.accept(new Answer<>(access, ""));
        }

        @Override
        public void ask(boolean on, Consumer<Answer<Access>> then) {
            access = new Access(access.version() + 1, on, access.removed(), access.blocked());
            then.accept(new Answer<>(access, ""));
        }
    }

    @Test
    void aBlockTheCoreStillSendsIsNotKeptHereToo() {
        // The gate can't be reached, but the core counts the change already.
        Kept kept = new Kept();
        WorldAccess.Changes core = new WorldAccess.Changes() {
            @Override
            public void change(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
                kept.change(player, list, add, a -> then.accept(new Answer<>(null, "offline")));
            }

            @Override
            public void ask(boolean on, Consumer<Answer<Access>> then) {
                kept.ask(on, a -> then.accept(new Answer<>(null, "offline")));
            }
        };
        door.world(new WorldAccess(() -> kept.access, core));
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(Door.Answer.BLOCKED, join("a", kay));
        // Let in on the website since: nothing here hides it.
        kept.access = Access.NONE;
        assertEquals(Door.Answer.ENTER, join("b", kay));
    }

    @Test
    void aSharedWorldKeepsItsOwnLists() {
        Kept kept = new Kept();
        door.world(new WorldAccess(() -> kept.access, kept));
        // This computer's switch is on; the world's is off.
        assertEquals(Door.Answer.ENTER, join("a", kay));
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(List.of(kay), kept.access.blocked());
        assertFalse(people.isBlocked(kay));
        assertEquals(Door.Answer.BLOCKED, join("b", kay));
        assertEquals("mossy_kay", door.blocked().get(0).name());
        door.unblock(kay);
        assertEquals(Door.Answer.ENTER, join("c", kay));

        // The next host: blocked there stays blocked here, and this computer's switch doesn't count.
        kept.access = new Access(9, true, List.of(), List.of(kay));
        door.world(new WorldAccess(() -> kept.access, kept));
        assertEquals(Door.Answer.BLOCKED, join("d", kay));
        door.world(null);
        assertEquals(Door.Answer.WAIT, join("e", kay));
    }

    @Test
    void turnedOnAtTheSameAddressWhoWasKeptOutStaysOut() {
        UUID griefer = UUID.randomUUID();
        door.block(new Person(griefer, "griefer"));
        Kept kept = new Kept();
        door.world(new WorldAccess(() -> kept.access, kept));
        door.becameWorld();
        assertTrue(kept.access.askToJoin(), "this computer's switch went to the world");
        assertTrue(door.asks());
        assertEquals(Door.Answer.BLOCKED, door.answer("a", () -> true, griefer, "griefer", true));
        assertEquals(Door.Answer.WAIT, join("b", kay));
        assertEquals(List.of(griefer), door.blocked().stream().map(Person::id).toList());
        door.unblock(griefer);
        assertFalse(people.isBlocked(griefer));
    }

    @Test
    void aWorldThatAsksKeepsAskingWhenTurnedOn() {
        door.ask(false);
        Kept kept = new Kept();
        kept.access = new Access(3, true, List.of(), List.of());
        door.world(new WorldAccess(() -> kept.access, kept));
        door.becameWorld();
        assertTrue(door.asks());
    }

    @Test
    void turnedOffAtTheSameAddressWhoWasKeptOutStaysOut() {
        door.ask(false);
        Kept kept = new Kept();
        kept.access = new Access(3, true, List.of(), List.of());
        door.world(new WorldAccess(() -> kept.access, kept));
        door.block(new Person(kay, "mossy_kay"));
        assertFalse(people.isBlocked(kay), "blocked from the world only, while it is hosted");
        assertEquals(Boolean.TRUE, door.becameGame());
        door.world(null);
        assertTrue(people.isBlocked(kay));
        assertTrue(door.asks(), "the world's switch is this computer's now");
        assertEquals(Door.Answer.BLOCKED, join("a", kay));
    }

    @Test
    void turnedOffBeforeTheListsWereReadKeepsThisComputersSwitch() {
        door.world(new WorldAccess(() -> null, new Kept()));
        assertEquals(null, door.becameGame());
        door.world(null);
        assertTrue(door.asks());
    }

    @Test
    void theRemovedAskAgainAndALetInTakesThemOff() {
        Kept kept = new Kept();
        kept.access = new Access(0, true, List.of(), List.of());
        door.world(new WorldAccess(() -> kept.access, kept));
        people.allow(new Person(kay, "mossy_kay"));
        assertEquals(Door.Answer.ENTER, join("a", kay));
        door.remove(new Person(kay, "mossy_kay"));
        assertEquals(List.of(kay), kept.access.removed());
        assertEquals(Door.Answer.WAIT, join("b", kay));
        door.letIn(door.waiting().get(0).person());
        assertEquals(List.of(), kept.access.removed());
        assertEquals(Door.Answer.ENTER, join("b", kay));
        door.ask(false);
        assertTrue(door.asks());
    }

    @Test
    void aChangeHoldsWhileTheGateCantBeReached() {
        Kept kept = new Kept();
        kept.answers = false;
        door.world(new WorldAccess(() -> kept.access, kept));
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(Door.Answer.BLOCKED, join("a", kay));
        assertEquals(1, door.blocked().size());
    }

    @Test
    void unreadListsLetNobodyIn() {
        door.world(new WorldAccess(() -> null, new Kept()));
        assertEquals(Door.Answer.NOT_YET, join("a", kay));
        assertEquals(Door.Answer.NOT_CONFIRMED, door.answer("b", () -> true, kay, "mossy_kay", false));
    }

    @Test
    void aWorldThatIsNotHostedNowLetsNobodyIn() {
        Kept kept = new Kept();
        java.util.concurrent.atomic.AtomicBoolean open = new java.util.concurrent.atomic.AtomicBoolean(false);
        door.world(new WorldAccess(() -> kept.access, open::get, kept));
        // Loading, or away: also nobody from the local network.
        assertEquals(Door.Answer.NOT_YET, join("a", kay));
        open.set(true);
        assertEquals(Door.Answer.ENTER, join("b", kay));
    }

    @Test
    void itsAnswersHaveNamesForOurCounts() {
        assertEquals("overlobby.no_answer", Door.Answer.ASK_HOST.reason());
        assertEquals("overlobby.wait", Door.Answer.WAIT.reason());
        for (Door.Answer answer : Door.Answer.values()) assertTrue(answer.reason().matches("overlobby\\.[a-z_]{1,54}"));
    }
}
