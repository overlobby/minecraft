package com.overlobby.core.impl;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.Access;
import com.overlobby.core.Worlds.Ended;
import com.overlobby.core.Worlds.InWorld;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Progress;
import com.overlobby.core.Worlds.Question;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * One world that this computer hosts or plays in, as {@link SharedWorlds} drives it: only on its thread for
 * the session ("Overlobby worlds"), but where a field says otherwise.
 */
final class WorldSession {
    final String id;
    final Path folder;
    final ModList mods;
    final boolean playing;
    final String address;
    /** A server that is none of this account's worlds: only MOVING and MODS are read. */
    boolean visitor;
    /** A takeover that started while this game played in the world, which it has not left for the world opened here yet. */
    boolean fromPlaying;
    /** Playing: whether the state's reservation for this member starts a takeover (PROTOCOL 10.5). */
    boolean takesReserved = true;
    /**
     * The folder is the world the game has open ({@link Worlds#hostOpen}), until the lock is ours: nothing may
     * move it aside or write over it.
     */
    boolean openHere;
    /** The game had the world open when the lock became ours ({@link #openHere}). */
    boolean wasOpenHere;
    /** Its number in {@link SharedWorlds}'s count of claims, from its first claim that worked; 0: none yet. */
    long begin;
    /** Written on the worlds' thread; read by {@link SharedWorlds#ticked} on the game's thread. */
    volatile LockMachine machine;
    volatile Saver saver;
    volatile Fetch fetch;
    /** Done once the game no longer uses the folder, after a Close; null: not closing. */
    volatile CompletableFuture<Boolean> closing;
    /** What was not sent could not be moved aside: nothing may be written over the folder. */
    volatile boolean keepFailed;
    long blockedUntil;
    String blockedCode = "";
    /** Land was taken out of the world while a save was on its way. */
    boolean shrunk;
    long blockedLimit;
    int warmFails;
    boolean checked;
    Access access;
    SaveClock clock;
    WorldState.State last;
    String member = "";
    boolean owner;
    long game;
    int port;
    List<InWorld> players = List.of();
    /** The players' Minecraft accounts, as the gate writes them. */
    Set<String> accounts = Set.of();
    /** MODS for players who join; null until one did, empty when the list is over the message's cap. */
    byte[] modsMessage;
    final Set<String> handled = new HashSet<>();
    long repack;
    String repackRequest = "";
    /** A {@code hand_over} request this host is doing, reported with its release; and to whom. */
    String handOverRequest = "";
    String handOverTo = "";
    /** When the game last saved the copy in {@link #folder}, Unix seconds; 0: there is none. */
    long copySavedAt;
    long lastWarm = Long.MIN_VALUE / 2;
    long lastHint = Long.MIN_VALUE / 2;
    /** Of its own: YOURS follows HEAD within seconds at every planned hand-over. */
    long lastYours = Long.MIN_VALUE / 2;
    boolean warming;
    boolean busy;
    boolean saveQueued;
    volatile boolean ended;
    Phase phase;
    Ended why = Ended.NONE;
    String hostName = "";
    Question question;
    Progress progress = Progress.NONE;
    List<String> leftOut = List.of();
    String kept = "";
    /** What this game's mods lack to host the world; null when they are the world's, or not checked yet. */
    ModCheck modCheck;
    /** The world's list, once this game's {@link #mods} were checked against it: what a claim is made with. */
    ModList worldMods;
    String handTo = "";
    /** The location whose statement the last claim carried; -1 none. */
    int statementFrom = -1;
    /** Locations whose statements the gate refused, asked last. */
    final Set<Integer> refusedPops = new HashSet<>();
    /** Failures to bring the copy up to date that were not the network's: the next try builds it anew. */
    int patchFails;
    long accessAsked = Long.MIN_VALUE / 2;
    long accessEvery = 5_000;
    boolean accessReading;
    /** What the host changed of {@link #access} that the gate doesn't have yet, by what it changes; counted in it. */
    final Map<String, WorldRequests.Unsent> accessUnsent = new LinkedHashMap<>();
    /** A change is on its way to the gate; what the website asked meanwhile waits for its turn. */
    boolean accessSending;
    final Deque<Runnable> accessWaiting = new ArrayDeque<>();
    long accessSendAt;
    long accessSendEvery = 5_000;

    WorldSession(String id, Path folder, ModList mods, boolean playing, String address) {
        this.id = id;
        this.folder = folder;
        this.mods = mods;
        this.playing = playing;
        this.address = address;
        phase = playing ? Phase.PLAYING : Phase.PREPARING;
    }

    /** Who is in the world now ({@link Worlds#players}). */
    void players(List<InWorld> now) {
        players = now;
        Set<String> a = new HashSet<>();
        for (InWorld p : now) a.add(p.player().toString());
        accounts = Set.copyOf(a);
    }

    /**
     * The other members in the world now, in the owner's order: those with a Minecraft account among the
     * players, but this one and the lock's holder (a host that is gone may still be in the player list).
     */
    List<WorldState.Member> othersIn(WorldState.State st) {
        if (st == null || players.isEmpty()) return List.of();
        WorldState.Who holder = st.lock().holder();
        List<WorldState.Member> out = new ArrayList<>();
        for (WorldState.Member m : st.members()) {
            if (m.member().equals(member) || holder != null && m.member().equals(holder.member())) continue;
            if (m.minecraft().stream().anyMatch(accounts::contains)) out.add(m);
        }
        out.sort(Comparator.comparingInt(WorldState.Member::order));
        return out;
    }

    /** Members before this one in the owner's order who are in the world (PROTOCOL 10.4). */
    int before(WorldState.State st) {
        int mine = Integer.MAX_VALUE;
        for (WorldState.Member m : st.members()) if (m.member().equals(member)) mine = m.order();
        int r = 0;
        for (WorldState.Member m : othersIn(st)) if (m.order() < mine) r++;
        return r;
    }

    /** The first other member in the owner's order who is in the world, or "". */
    String next() {
        List<WorldState.Member> in = othersIn(last);
        return in.isEmpty() ? "" : in.get(0).member();
    }

    /** Whether a player with the mod is in the world whose Minecraft account is no member's, as far as we know. */
    boolean stranger() {
        if (last == null) return false;
        return players.stream().anyMatch(p -> p.withMod()
                && last.members().stream().noneMatch(m -> m.minecraft().contains(p.player().toString())));
    }

    /** Whether this other member is in the world: never the holder itself. */
    boolean inWorld(String member) {
        return othersIn(last).stream().anyMatch(m -> m.member().equals(member));
    }

    /** The other members in the world now, by member id, in the owner's order. */
    List<String> membersIn() {
        return othersIn(last).stream().map(WorldState.Member::member).toList();
    }
}
