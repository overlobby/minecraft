package com.overlobby.shared;

import com.overlobby.core.Overlobby.TurnedAway;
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
        ENTER("", null),
        WAIT("", null),
        BLOCKED("join.blocked", TurnedAway.BLOCKED),
        ASK_HOST("join.ask", TurnedAway.NO_ANSWER),
        BUSY("join.busy", TurnedAway.TOO_MANY_WAITING),
        TWICE("join.twice", TurnedAway.WAITING_TWICE),
        NOT_CONFIRMED("join.account", TurnedAway.NOT_CONFIRMED),
        /** The account the host plays with, which the game does not ask Minecraft about. */
        OWN_ACCOUNT("join.own_account", TurnedAway.OWN_ACCOUNT),
        CLOSED("join.closed", TurnedAway.CLOSED),
        /** The shared world does not take players yet: its lists are not read, or it is not open. */
        NOT_YET("join.not_yet", TurnedAway.NOT_READY);

        private final String words;
        /** Null for who is not turned away. */
        final TurnedAway why;

        Answer(String words, TurnedAway why) {
            this.words = words;
            this.why = why;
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
    /**
     * While a shared world is hosted: its own lists. Its switch takes the place of this computer's; its
     * blocked keep out, and so do this computer's, as Block counts for every world of the host.
     */
    private volatile WorldAccess world;

    public Door(People people, LongSupplier clock) {
        this.people = people;
        this.clock = clock;
    }

    /** This computer's switch; a shared world that is hosted has its own ({@link #world}). */
    public void ask(boolean on) {
        ask = on;
    }

    public boolean asks() {
        WorldAccess w = world;
        return w != null ? w.asks() : ask;
    }

    /** The shared world that is hosted now, or null: who may join it is kept with it. */
    public void world(WorldAccess access) {
        world = access;
    }

    public WorldAccess world() {
        return world;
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
        WorldAccess w = world;
        // Nobody knows yet who is blocked from this world, or it does not take players now.
        if (w != null && !w.known()) return done(mine, Answer.NOT_YET);
        if (people.isBlocked(id) || w != null && w.isBlocked(id)) return done(mine, Answer.BLOCKED);
        boolean letIn = people.isAllowed(id) && (w == null || !w.isRemoved(id));
        if (!asks() || letIn) return done(mine, Answer.ENTER);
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
        WorldAccess w = world;
        if (w != null) w.letIn(person.id());
    }

    public void block(Person person) {
        WorldAccess w = world;
        if (w != null) w.block(person);
        else people.block(person);
    }

    /** Off every list that keeps them out now. */
    public void unblock(UUID id) {
        WorldAccess w = world;
        if (w != null && w.isBlocked(id)) w.unblock(id);
        if (people.isBlocked(id)) people.unblock(id);
    }

    /** Taken out of the world; only a shared world keeps that, so they ask again at every host. */
    public void remove(Person person) {
        WorldAccess w = world;
        if (w != null) w.remove(person);
    }

    /** Who is blocked from what is shared now: the hosted world's, then this computer's. */
    public List<Person> blocked() {
        WorldAccess w = world;
        if (w == null) return people.blocked();
        List<Person> all = new ArrayList<>(w.blocked());
        for (Person p : people.blocked()) {
            if (all.stream().noneMatch(x -> x.id().equals(p.id()))) all.add(p);
        }
        return all;
    }

    /**
     * The world open here became the shared world it is now, at the same address: whom this computer's
     * switch kept asking still asks. Its blocked keep out by themselves ({@link #answer}).
     */
    public void becameWorld() {
        WorldAccess w = world;
        if (w != null && ask && !w.asks()) w.ask(true);
    }

    /**
     * The hosted world goes on here as this computer's game, at the same address: whom its lists kept out
     * still stays out. Its blocked are blocked here; its switch is this computer's, if its lists were read.
     *
     * @return the switch to keep, or null to keep this computer's
     */
    public Boolean becameGame() {
        WorldAccess w = world;
        if (w == null) return null;
        for (Person p : w.blocked()) {
            if (!people.isBlocked(p.id())) people.block(p);
        }
        if (!w.read()) return null;
        boolean on = w.asks();
        ask = on;
        return on;
    }

    public synchronized void clear() {
        waiting.clear();
    }
}
