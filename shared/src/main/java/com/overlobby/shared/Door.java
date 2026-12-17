package com.overlobby.shared;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Who may come in. The game asks once per tick for everyone at login, after Minecraft confirmed the
 * account, and holds them while the answer is {@link Answer#WAIT}.
 */
public final class Door {
    /**
     * A friend's game gives up after 30 seconds without hearing from us, and nothing can be sent
     * while they wait. This leaves time for our answer to arrive.
     */
    public static final long WAIT_MS = 25_000;

    public static final int MAX_WAITING = 5;

    public enum Answer {
        ENTER(""),
        WAIT(""),
        BLOCKED("join.blocked"),
        ASK_HOST("join.ask"),
        BUSY("join.busy"),
        TWICE("join.twice"),
        NOT_CONFIRMED("join.account"),
        CLOSED("join.closed");

        private final String words;

        Answer(String words) {
            this.words = words;
        }

        public String text() {
            return Words.get(words);
        }
    }

    public record Waiting(Person person, long since, Object connection, BooleanSupplier connected) {}

    private final People people;
    private final LongSupplier clock;
    private final List<Waiting> waiting = new ArrayList<>();
    private volatile boolean ask;

    public Door(People people, LongSupplier clock) {
        this.people = people;
        this.clock = clock;
    }

    public void ask(boolean on) {
        ask = on;
    }

    public boolean asks() {
        return ask;
    }

    /**
     * @param connection stands for this attempt to join
     * @param connected  whether they are still there
     * @param confirmed  whether Minecraft confirmed the account
     */
    public synchronized Answer answer(
            Object connection, BooleanSupplier connected, UUID id, String name, boolean confirmed) {
        if (!confirmed) return Answer.NOT_CONFIRMED;
        Waiting mine = find(id);
        if (people.isBlocked(id)) return done(mine, Answer.BLOCKED);
        if (!ask || people.isAllowed(id)) return done(mine, Answer.ENTER);
        if (mine != null && mine.connection != connection) {
            if (mine.connected.getAsBoolean()) return Answer.TWICE;
            waiting.remove(mine);
            mine = null;
        }
        if (mine == null) {
            waiting.removeIf(other -> !other.connected.getAsBoolean());
            if (waiting.size() >= MAX_WAITING) return Answer.BUSY;
            waiting.add(new Waiting(new Person(id, name), clock.getAsLong(), connection, connected));
            return Answer.WAIT;
        }
        return clock.getAsLong() - mine.since < WAIT_MS ? Answer.WAIT : done(mine, Answer.ASK_HOST);
    }

    private Answer done(Waiting mine, Answer answer) {
        if (mine != null) waiting.remove(mine);
        return answer;
    }

    private Waiting find(UUID id) {
        for (Waiting one : waiting) {
            if (one.person.id().equals(id)) return one;
        }
        return null;
    }

    /** Oldest first. */
    public synchronized List<Waiting> waiting() {
        waiting.removeIf(one -> !one.connected.getAsBoolean());
        return List.copyOf(waiting);
    }

    public void letIn(Person person) {
        people.allow(person);
    }

    public void block(Person person) {
        people.block(person);
    }

    public synchronized void clear() {
        waiting.clear();
    }
}
