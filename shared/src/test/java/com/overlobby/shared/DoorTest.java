package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.shared.Door.Answer;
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

    private Answer join(Object connection, UUID id) {
        return door.answer(connection, () -> true, id, "mossy_kay", true);
    }

    @Test
    void waitsThenComesInAndIsRemembered() {
        assertEquals(Answer.WAIT, join("a", kay));
        assertEquals(Answer.WAIT, join("a", kay));
        assertEquals(1, door.waiting().size());
        door.letIn(door.waiting().get(0).person());
        assertEquals(Answer.ENTER, join("a", kay));
        assertEquals(0, door.waiting().size());
        People again = new People(folder.resolve("private").resolve("players.txt"), Runnable::run);
        assertTrue(again.isAllowed(kay));
    }

    @Test
    void blockedStaysOutAlsoWithoutAsking() {
        join("a", kay);
        door.block(new Person(kay, "mossy_kay"));
        assertEquals(Answer.BLOCKED, join("a", kay));
        door.ask(false);
        assertEquals(Answer.BLOCKED, join("b", kay));
        people.unblock(kay);
        assertEquals(Answer.ENTER, join("b", kay));
    }

    @Test
    void anUnconfirmedAccountNeverComesIn() {
        door.ask(false);
        assertEquals(Answer.NOT_CONFIRMED, door.answer("a", () -> true, kay, "mossy_kay", false));
    }

    @Test
    void noAnswerEndsBeforeTheGameGivesUp() {
        join("a", kay);
        now.set(Door.WAIT_MS - 1);
        assertEquals(Answer.WAIT, join("a", kay));
        now.set(Door.WAIT_MS);
        assertEquals(Answer.ASK_HOST, join("a", kay));
        assertEquals(Answer.WAIT, join("b", kay));
    }

    @Test
    void fiveWaitAndEachAccountOnce() {
        for (int i = 0; i < Door.MAX_WAITING; i++) assertEquals(Answer.WAIT, join(i, new UUID(0, i)));
        assertEquals(Answer.BUSY, join("six", kay));
        assertEquals(Answer.TWICE, join("again", new UUID(0, 1)));
    }

    @Test
    void whoLeavesMakesRoom() {
        boolean[] there = {true};
        door.answer("a", () -> there[0], kay, "mossy_kay", true);
        there[0] = false;
        assertEquals(0, door.waiting().size());
        assertEquals(Answer.WAIT, join("b", kay));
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
}
