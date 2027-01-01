package com.overlobby.shared;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.Access;
import com.overlobby.core.Worlds.AccessList;
import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.Phase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Who may join a shared world while this game hosts it: the lists kept with the world (PROTOCOL 13.9),
 * so that a player blocked by one host stays blocked for the next. Its "Ask to join" switch takes the
 * place of this computer's; its blocked keep out as well as this computer's ({@link Door}). Who was let
 * in stays on this computer, as the world keeps no such list; the world's removed must ask again
 * everywhere.
 *
 * <p>A change counts here at once, until the core's lists have it: they keep it if the gate can't be
 * reached ({@link Worlds#changeAccess}).
 */
public final class WorldAccess {
    /** How the core changes the lists. */
    public interface Changes {
        void change(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then);

        void ask(boolean on, Consumer<Answer<Access>> then);
    }

    private final Supplier<Access> read;
    private final BooleanSupplier open;
    private final Changes changes;
    private final Map<UUID, Boolean> blocked = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> removed = new ConcurrentHashMap<>();
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private volatile Boolean ask;
    /** Names are only for showing: at most this many. */
    private static final int MAX_NAMES = 2048;

    /** @param read the lists as the core last had them; null: not read yet */
    public WorldAccess(Supplier<Access> read, Changes changes) {
        this(read, () -> true, changes);
    }

    /**
     * @param open whether the world takes players now: not while it loads, and not while the host
     *             checks that the world is still its own (PROTOCOL 10.4, "Away")
     */
    public WorldAccess(Supplier<Access> read, BooleanSupplier open, Changes changes) {
        this.read = read;
        this.open = open;
        this.changes = changes;
    }

    /** The world this game hosts now, through the core: it takes players only while it is hosted. */
    public static WorldAccess of(Worlds worlds) {
        return new WorldAccess(() -> worlds.status().access(), () -> worlds.status().phase() == Phase.HOSTING, new Changes() {
            @Override
            public void change(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
                worlds.changeAccess(player, list, add, then);
            }

            @Override
            public void ask(boolean on, Consumer<Answer<Access>> then) {
                worlds.askToJoin(on, then);
            }
        });
    }

    /**
     * False until the lists were read, as nobody knows who is blocked, and while the world does not
     * take players: then nobody is let in, also from the local network.
     */
    public boolean known() {
        return read.get() != null && open.getAsBoolean();
    }

    /** Whether the lists were read once, or this host changed the switch. */
    public boolean read() {
        return ask != null || read.get() != null;
    }

    public boolean isBlocked(UUID id) {
        Boolean mine = blocked.get(id);
        if (mine != null) return mine;
        Access a = read.get();
        return a != null && a.blocked().contains(id);
    }

    public boolean isRemoved(UUID id) {
        Boolean mine = removed.get(id);
        if (mine != null) return mine;
        Access a = read.get();
        return a != null && a.removed().contains(id);
    }

    public boolean asks() {
        Boolean mine = ask;
        if (mine != null) return mine;
        Access a = read.get();
        return a != null && a.askToJoin();
    }

    public void ask(boolean on) {
        ask = on;
        changes.ask(on, a -> {
            Access has = read.get();
            if (a.ok() || has != null && has.askToJoin() == on) ask = null;
        });
    }

    public void block(Person person) {
        saw(person);
        change(blocked, person.id(), AccessList.BLOCKED, true);
    }

    public void unblock(UUID id) {
        change(blocked, id, AccessList.BLOCKED, false);
    }

    /** Out of the world: with "Ask to join" on, they ask again, also at the next host. */
    public void remove(Person person) {
        saw(person);
        change(removed, person.id(), AccessList.REMOVED, true);
    }

    /** Let in by this host: no longer removed or blocked. */
    public void letIn(UUID id) {
        if (isRemoved(id)) change(removed, id, AccessList.REMOVED, false);
        if (isBlocked(id)) change(blocked, id, AccessList.BLOCKED, false);
    }

    private void change(Map<UUID, Boolean> mine, UUID id, AccessList list, boolean add) {
        mine.put(id, add);
        changes.change(id, list, add, a -> {
            // The core's lists have it now; ours would hide a later change, such as one from the website.
            Access has = read.get();
            if (a.ok() || has != null && (list == AccessList.BLOCKED ? has.blocked() : has.removed()).contains(id) == add) mine.remove(id, add);
        });
    }

    /** The blocked, with the names this game saw; an empty name where it saw none. */
    public List<Person> blocked() {
        Set<UUID> ids = new LinkedHashSet<>();
        Access a = read.get();
        if (a != null) ids.addAll(a.blocked());
        blocked.forEach((id, on) -> {
            if (on) ids.add(id);
            else ids.remove(id);
        });
        List<Person> out = new ArrayList<>();
        for (UUID id : ids) out.add(new Person(id, names.getOrDefault(id, "")));
        return out;
    }

    /** A name for a player of the lists. */
    void saw(Person person) {
        if (!person.name().isEmpty() && (names.size() < MAX_NAMES || names.containsKey(person.id()))) {
            names.put(person.id(), person.name());
        }
    }
}
