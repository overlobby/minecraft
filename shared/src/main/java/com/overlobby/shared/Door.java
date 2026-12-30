package com.overlobby.shared;

import com.overlobby.core.Overlobby.TurnedAway;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

        /** Its name in LEFT (PROTOCOL 2), next to those of the game's own texts. */
        public String reason() {
            return "overlobby." + (why == null ? name() : why.name()).toLowerCase(Locale.ROOT);
        }
    }

    public record Waiting(Person person, long since, Object connection, BooleanSupplier connected) {}

    /** Somebody who asked and got no answer: their game was told to try again, or they gave up. */
    public record Missed(Person person, long at) {}

    static final long MISSED_MS = 10 * 60_000;
    private static final int MAX_MISSED = 10;

    private final People people;
    private final LongSupplier clock;
    private final List<Waiting> waiting = new ArrayList<>();
    /** Newest first. */
    private final List<Missed> missed = new ArrayList<>();
    /** Whose time ran out, until the host is told. */
    private Person news;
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
        if (w != null && !w.known()) return notYet(mine);
        if (people.isBlocked(id) || w != null && w.isBlocked(id)) return done(mine, Answer.BLOCKED);
        boolean letIn = people.isAllowed(id) && (w == null || !w.isRemoved(id));
        if (!asks() || letIn) {
            forget(id);
            return done(mine, Answer.ENTER);
        }
        if (mine != null && mine.connection != connection) {
            if (mine.connected.getAsBoolean()) return Answer.TWICE;
            gone(mine);
            mine = null;
        }
        if (mine == null) {
            leave();
            if (waiting.size() >= MAX_WAITING) return Answer.BUSY;
            forget(id);
            waiting.add(new Waiting(new Person(id, name), clock.getAsLong(), connection, connected));
            return Answer.WAIT;
        }
        if (clock.getAsLong() - mine.since < WAIT_MS) return Answer.WAIT;
        gone(mine);
        news = mine.person;
        return Answer.ASK_HOST;
    }

    /** Whoever waited has to try again, and nobody answered them. */
    private Answer notYet(Waiting mine) {
        if (mine != null) gone(mine);
        return Answer.NOT_YET;
    }

    /** Whether the host decided about them: here, or in the shared world's lists. */
    private boolean decided(UUID id) {
        WorldAccess w = world;
        return people.isBlocked(id) || w != null && w.isBlocked(id) || people.isAllowed(id) && (w == null || !w.isRemoved(id));
    }

    /** Waits no more, and nobody answered. */
    private void gone(Waiting one) {
        waiting.remove(one);
        forget(one.person.id());
        missed.add(0, new Missed(one.person, clock.getAsLong()));
        if (missed.size() > MAX_MISSED) missed.remove(missed.size() - 1);
    }

    /** Those who gave up. */
    private void leave() {
        for (Waiting one : List.copyOf(waiting)) {
            if (!one.connected.getAsBoolean()) gone(one);
        }
    }

    private synchronized void forget(UUID id) {
        missed.removeIf(one -> one.person.id().equals(id));
        if (news != null && news.id().equals(id)) news = null;
    }

    private Answer done(Waiting mine, Answer answer) {
        if (mine != null) {
            waiting.remove(mine);
            forget(mine.person.id());
        }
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
        leave();
        return List.copyOf(waiting);
    }

    /** Who asked in the last minutes and got no answer, newest first. Letting them in counts for their next try. */
    public synchronized List<Missed> missed() {
        leave();
        // Asking was turned off: they get in by themselves.
        if (!asks()) return List.of();
        long now = clock.getAsLong();
        missed.removeIf(one -> now - one.at >= MISSED_MS || decided(one.person.id()));
        return List.copyOf(missed);
    }

    /** How long ago that was, on this door's clock, which is not the time of day. */
    public long minutesSince(Missed one) {
        return Math.max(0, clock.getAsLong() - one.at) / 60_000;
    }

    /** Whose time ran out since the last call; null when nobody's did. */
    public synchronized Person missedNews() {
        Person one = news;
        news = null;
        // Answered in the last moment.
        return one == null || decided(one.id()) ? null : one;
    }

    public void letIn(Person person) {
        people.allow(person);
        WorldAccess w = world;
        if (w != null) w.letIn(person.id());
        // Last: until the lists have it, their time may still run out.
        forget(person.id());
    }

    public void block(Person person) {
        WorldAccess w = world;
        if (w != null) w.block(person);
        else people.block(person);
        forget(person.id());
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
        missed.clear();
        news = null;
    }
}
