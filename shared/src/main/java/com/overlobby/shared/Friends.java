package com.overlobby.shared;

import com.overlobby.core.Worlds.Member;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The two sides of the Friends screen. {@code join}: who plays now and can only join. {@code share}: who can
 * open the world any time, whoever hosts first, then who plays, then the others in the owner's order.
 * Nobody is on both.
 */
public record Friends(List<Friend> join, List<Friend> share) {
    /**
     * @param id     their Minecraft account; null: not known
     * @param member their id among who can host; empty for a player who can't
     * @param here   in the world now
     * @param me     the person at this computer
     */
    public record Friend(UUID id, String member, String name, boolean here, boolean hosting, boolean me) {}

    /**
     * @param host    the person at this computer, whose game has the world open
     * @param members who can host; empty while the world is not shared, or not read yet
     * @param me      the host's id among them; empty: not known
     * @param inWorld members the core knows are in the world, for those whose account it wasn't told
     */
    public static Friends of(Person host, List<Person> playing, List<Member> members, String me, List<String> inWorld) {
        List<Friend> share = new ArrayList<>();
        List<Person> join = new ArrayList<>(playing);
        List<Member> sorted = new ArrayList<>(members);
        sorted.sort(Comparator.comparingInt(Member::order));
        boolean found = false;
        for (Member m : sorted) {
            if (!found && (me.isEmpty() ? m.minecraft().contains(host.id()) : m.member().equals(me))) {
                found = true;
                share.add(0, new Friend(host.id(), m.member(), host.name(), true, true, true));
                continue;
            }
            Person here = null;
            for (Person p : playing) {
                if (!m.minecraft().contains(p.id())) continue;
                if (here == null) here = p;
                // Somebody may play with two accounts: neither is also on the other side.
                join.remove(p);
            }
            UUID id = here != null ? here.id() : m.minecraft().isEmpty() ? null : m.minecraft().get(0);
            String name = here != null ? here.name() : Words.clean(m.name(), 32);
            share.add(new Friend(id, m.member(), name, here != null || inWorld.contains(m.member()), false, false));
        }
        if (!found) share.add(0, new Friend(host.id(), "", host.name(), true, true, true));
        // Keeps the owner's order within each.
        share.sort(Comparator.comparingInt(f -> f.hosting() ? 0 : f.here() ? 1 : 2));
        return new Friends(join.stream().map(p -> new Friend(p.id(), "", p.name(), true, false, false)).toList(), List.copyOf(share));
    }
}
