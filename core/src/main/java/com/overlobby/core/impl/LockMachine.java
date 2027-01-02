package com.overlobby.core.impl;

import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Who holds a world's lock, from this computer's side (PROTOCOL 10.4, 10.5, 12): when to claim, what
 * to ask the member, when the door to players is open, when to give up, hand over or close. It takes
 * what happened with the time, and says what to do as {@link Step}s; it has no clock, socket or thread.
 *
 * <p>{@code now} is monotonic milliseconds; {@code wall} is Unix milliseconds of this computer.
 */
final class LockMachine {
    static final long GONE_AFTER = 45_000;
    static final long FROZEN_AFTER = 30_000;
    /** A clock that runs four times a second and says more than this since the last time: the computer slept. */
    static final long ASLEEP = 5_000;
    static final long ORDER_STEP = 5_000;
    static final long READ_EVERY = 60_000;
    static final long HAND_OVER_READ = 2_000;
    static final long HAND_OVER_FOR = 180_000;
    static final long ASK_LOSS_OVER_S = 300;
    static final long STATEMENT_AGAIN = 2_000;
    static final long RETRY_FIRST = 5_000;
    static final long RETRY_LAST = 60_000;
    static final long ASK_QUIT_ANYWAY = 20_000;
    /** How long a member who was handed the world reads again while the old host is still named. */
    static final long YOURS_FOR = 10_000;
    static final long YOURS_READ = 1_000;
    /** How long a member in the world asks the locations for a statement before it gives up. */
    static final long STATEMENT_FOR = 180_000;
    /** Statements the gate refused before a takeover ends unsure: one from each of 4 locations. */
    static final int BAD_STATEMENTS = 4;
    /** How long a member who pressed to host asks whether the named holder is gone. */
    static final long ASK_HOLDER_FOR = 60_000;
    /**
     * A takeover's first "hosted" answers count as "too soon": the frozen host's UNHOST, or the peers'
     * word about a link that is gone, may not have reached the location yet.
     */
    static final long HOSTED_EARLY = 15_000;
    /** A hook of the game that saves (a forced save, stopping its saving) not answered in this long: a frozen game. */
    static final long HOOK_WITHIN = 120_000;
    /** The world not open this long after it was asked to open: it never will be. */
    static final long OPEN_WITHIN = 300_000;
    /** Only "not yet" from the locations for this long while open: friends can't join, and the status says so. */
    static final long UNREACHABLE_AFTER = 60_000;

    /** Why a location gave no statement (PROTOCOL 11.2). */
    enum NoStatement {
        /** A link hosts the world. */
        HOSTED,
        /** A link hosted it less than 45 s ago. */
        TOO_SOON,
        /** The locations asked could not tell, or could not be reached. */
        UNSURE
    }

    /** How this computer came to want the lock. */
    enum Mode {
        /** The member pressed to host it. */
        HOST,
        /** The host's game was lost while this one played in the world. */
        GONE,
        /** The host handed it to this member (YOURS, or {@code reserved}). */
        YOURS
    }

    enum Phase { IDLE, READING, PREPARING, WAITING, ASKING, CLAIMING, LOADING, HOSTING, AWAY, LEAVING, HANDING_OVER, ENDED }

    /** The phases in which this computer holds the lock. */
    static final Set<Phase> HOLDING = Set.of(Phase.LOADING, Phase.HOSTING, Phase.AWAY, Phase.LEAVING, Phase.HANDING_OVER);

    /** What to do. The answers come back through the methods of the machine. */
    sealed interface Step {}

    /** {@code GET} the world's state; answer with {@link #state} or {@link #failed}. */
    record Read() implements Step {}

    /** Bring the copy to this pack (null: empty); answer with {@link #prepared}. */
    record Prepare(String pack) implements Step {}

    /** Ask the locations whether the host is gone at this term; answer with {@link #statement}. */
    record FetchStatement(long term) implements Step {}

    record Claim(long rev, String have, byte[] gone, boolean acceptLoss, boolean acceptOlder) implements Step {}

    /**
     * The website asked to rewind the world, and it is not open yet: rewind it first. {@code keep}: the folder
     * holds play that could not go up. Answer with {@link #rewound}, {@link #notRewound} or {@link #rewindFailed}.
     */
    record Rewind(boolean keep) implements Step {}

    /** HOST on every link, with this permission. */
    record Host(byte[] permission, long term) implements Step {}

    /** UNHOST on every link. */
    record Unhost() implements Step {}

    /** Open the world with {@link com.overlobby.core.WorldHooks#open}; answer with {@link #loaded}. */
    record Open() implements Step {}

    /** Whether players get in: STATE open or closed. */
    record Door(boolean open) implements Step {}

    record Opened(long rev, long term) implements Step {}

    /** A save; {@code last} with the world standing still. Answer with {@link #saved}. */
    record Save(boolean last) implements Step {}

    record Release(long rev, long term, boolean finished, String to) implements Step {}

    record StandStill() implements Step {}

    record Resume() implements Step {}

    record MoveAway() implements Step {}

    /** YOURS to the member who gets the world. */
    record TellYours(String member, long term) implements Step {}

    record Close(Closing why, String name) implements Step {}

    /** Keep what was not sent as a world of its own. */
    record Keep() implements Step {}

    record Ask(Worlds.Question question) implements Step {}

    record End(Worlds.Ended why, String name) implements Step {}

    private final String key;
    private final String member;
    private final boolean owner;
    private Mode mode = Mode.HOST;
    private Phase phase = Phase.IDLE;
    private List<Step> out = new ArrayList<>();

    private WorldState.State last;
    private String copyHead = "";
    /** This computer saved past {@link #copyHead} as host and has not sent it all. */
    private boolean unsent;
    private long term;
    private long rev;
    private byte[] permission;
    private byte[] statement;
    private boolean acceptLoss;
    private boolean acceptOlder;
    private Worlds.Question question;

    private long waitUntil = Long.MIN_VALUE;
    private Runnable whenWaited;
    private long firstFree = Long.MIN_VALUE;
    private int before;
    private long retry = RETRY_FIRST;

    /** HOST or YOURS mode asked the locations once whether the named holder is gone. */
    private boolean askedHolder;
    private long yoursUntil;
    private long statementSince = Long.MIN_VALUE;
    private int badStatements;
    private boolean releaseFailed;
    /** A read on its way when the release gave up, or from before the computer slept: its answer may be old. */
    private boolean staleRead;
    private boolean toldYours;

    private long lastRead = Long.MIN_VALUE / 2;
    private boolean reading;
    private long lastTick;
    private boolean ticking;
    /** When {@link #awake} was last told the time; MIN_VALUE: not since the start. */
    private long lastAwake = Long.MIN_VALUE;
    private long lastAwakeWall;
    private boolean linksUp;
    private long downSince;
    private long downSinceWall;
    private boolean doorOpen;
    private boolean saveAfterOpen;
    private boolean lastSaveGood;
    private long leftAt;
    private String handTo = "";
    /** Leaving waits for a read that may name who to hand the world to; {@code giveWhenRead}: all else is done. */
    private boolean asking;
    private boolean giveWhenRead;
    private long handedAt;
    private long handedTerm;
    private Worlds.Ended ended = Worlds.Ended.NONE;
    /** When this computer's copy was last saved by the game, Unix seconds; 0: there is none. */
    private long copySavedAt;
    private long readEvery = READ_EVERY;
    /** Reasons the game stands still or is busy on purpose (a rollback, a reload, a save hook): no frozen game. */
    private int holds;
    /** Hooks of the game asked to save and not answered yet; the oldest since {@link #askedSince}. */
    private int asked;
    private long askedSince;
    private long hookWithin = HOOK_WITHIN;
    /** When the world was asked to open (or open again); MIN_VALUE: not waiting for it. */
    private long openSince = Long.MIN_VALUE;
    /** The highest term this computer claimed, as remembered on disk; 0 unknown. */
    private long ownTerm;
    private Held held = new Held("");

    /**
     * What one term of holding the lock has seen. A claim starts a new one, so nothing of an earlier term's
     * HOST, {@code /opened}, saves or reloads carries over.
     */
    private static final class Held {
        /** The lock's head at the claim. */
        final String claimedHead;
        /** Some location answered HOST with 0 since the claim: only then do players get in (PROTOCOL 12). */
        boolean hostedAt;
        /** Since when the locations answer only "not yet" (3, 4) while the world is open; MIN_VALUE: not so. */
        long notTakenSince = Long.MIN_VALUE;
        /** A location dropped the HOST (1, 2, 5): it goes again once the gate says the lock is still ours. */
        boolean hostAgain;
        /**
         * A HOST that went again and no location has taken since: one dropped again waits before the read, so
         * that a location that keeps refusing what the gate says is ours makes no loop at network speed.
         */
        boolean hostedAgain;
        long hostAgainWait = RETRY_FIRST;
        /** {@code /opened} went out for this term. */
        boolean openedSent;
        /** The gate has {@code opened} for this term. */
        boolean openedDone;
        /** When {@code /opened} goes again after it did not reach the gate; MIN_VALUE: not waiting. */
        long openedAgainAt = Long.MIN_VALUE;
        long openedRetry = RETRY_FIRST;
        /** The world is closed for a reload (a rollback, a restore of the host's own player) until {@link LockMachine#reopened}. */
        boolean reloading;
        /** Since when the game stops the world by its own way and saves it; MIN_VALUE: not stopping. */
        long stoppingSince = Long.MIN_VALUE;
        /** A save while loading met another rev: it goes again once the gate says the lock is still ours. */
        boolean saveAfterRead;
        /** The copy had to be brought to {@link #claimedHead} before the world opens. */
        boolean openAfterPrepare;
        /** The website's rewind was looked for: only once, before the world opens. */
        boolean rewindAsked;
        /** No link for 45 s while the world loads: it opens away, and nobody gets in until a read says it is ours. */
        boolean awayWhileLoading;

        Held(String claimedHead) {
            this.claimedHead = claimedHead;
        }
    }

    /**
     * @param key    this computer's key, as the lock names it
     * @param member this account's member id in the world
     */
    LockMachine(String key, String member, boolean owner) {
        this.key = key;
        this.member = member;
        this.owner = owner;
    }

    Phase phase() {
        return phase;
    }

    long term() {
        return term;
    }

    Worlds.Question question() {
        return question;
    }

    Worlds.Ended ended() {
        return ended;
    }

    boolean doorOpen() {
        return doorOpen;
    }

    /** Whether a location took this game's HOST for the lock's term (answered 0). */
    boolean hostedAtLocation() {
        return held.hostedAt;
    }

    WorldState.State last() {
        return last;
    }

    private List<Step> done() {
        List<Step> s = out;
        out = new ArrayList<>();
        return s;
    }

    private void to(Phase p) {
        phase = p;
    }

    private void read(long now) {
        reading = true;
        lastRead = now;
        out.add(new Read());
    }

    private void end(Worlds.Ended why, String name) {
        ended = why;
        to(Phase.ENDED);
        out.add(new End(why, name));
    }

    // Starting.

    /**
     * @param copyHead the pack this computer's copy is at; empty: none
     * @param unsent   this computer saved past {@code copyHead} as host and has not sent it all
     * @param ownTerm  the highest term this computer claimed (0 unknown): a lock at a higher term was claimed
     *                 by somebody else since, so what this computer did not send is never laid over it
     * @param before   members before this one in the owner's order who are in the world (for {@code GONE})
     */
    List<Step> start(Mode mode, String copyHead, boolean unsent, long ownTerm, int before, long now, long wall) {
        this.mode = mode;
        this.ownTerm = ownTerm;
        this.copyHead = copyHead;
        this.unsent = unsent;
        this.before = before;
        ended = Worlds.Ended.NONE;
        acceptLoss = acceptOlder = false;
        statement = null;
        firstFree = Long.MIN_VALUE;
        retry = RETRY_FIRST;
        askedHolder = false;
        yoursUntil = now + YOURS_FOR;
        statementSince = Long.MIN_VALUE;
        badStatements = 0;
        held = new Held("");
        openSince = Long.MIN_VALUE;
        lastTick = now;
        lastAwake = Long.MIN_VALUE;
        // Counted as down from the start, until the first link comes up.
        if (!linksUp) {
            downSince = now;
            downSinceWall = wall;
        }
        to(Phase.READING);
        read(now);
        return done();
    }

    /** The highest term this computer claimed, as remembered now: a claim of an earlier session may have worked since. */
    void ownTerm(long term) {
        ownTerm = Math.max(ownTerm, term);
    }

    /** Members before this one in the owner's order who are in the world now. */
    void before(int n) {
        before = n;
    }

    /** When the game last saved the copy on this computer, Unix seconds; 0: there is none. */
    void copySavedAt(long unixS) {
        copySavedAt = Math.max(0, unixS);
    }

    // Answers.

    List<Step> state(WorldState.State s, long now) {
        reading = false;
        if (staleRead) {
            staleRead = false;
            if (phase == Phase.HANDING_OVER || phase == Phase.AWAY || phase == Phase.LOADING) {
                read(now);
                return done();
            }
        }
        last = s;
        retry = RETRY_FIRST;
        WorldState.Lock lock = s.lock();
        if (!s.worldState().equals("shared")) {
            // Whatever it was doing with the world open (leaving, handing over too): it closes, and gives the
            // lock up, so that nobody holds a world that is off (PROTOCOL 13.5 deletes a copy only then).
            boolean held = HOLDING.contains(phase) && lock.heldBy(key) && lock.term() == term;
            lose(Closing.NOT_SHARED, "");
            if (held) out.add(new Release(Math.max(rev, lock.rev()), term, false, null));
            end(Worlds.Ended.NOT_SHARED, "");
            return done();
        }
        switch (phase) {
            case READING, WAITING, PREPARING -> decide(s, now);
            case LOADING, HOSTING, LEAVING -> {
                if (!lock.heldBy(key) || lock.term() != term) {
                    lose(Closing.HOSTED_ELSEWHERE, holderName(s));
                    end(Worlds.Ended.HOSTED_ELSEWHERE, holderName(s));
                } else {
                    // A read that crossed a save may be older than what the save's answer said.
                    rev = Math.max(rev, lock.rev());
                    // Still ours after a while away; with a link again, it counts as back.
                    if (phase == Phase.LOADING && linksUp) held.awayWhileLoading = false;
                    if (lock.opened()) held.openedDone = true;
                    if (phase == Phase.LEAVING) membersRead(now);
                    else hostAgain(s);
                    if (phase == Phase.LOADING && held.saveAfterRead) {
                        // Still ours: what was not sent goes again, at the rev the gate has.
                        held.saveAfterRead = false;
                        out.add(new Save(false));
                    }
                }
            }
            case AWAY -> {
                if (lock.heldBy(key) && lock.term() == term) {
                    rev = Math.max(rev, lock.rev());
                    // Still without a link it stays away; the link coming back reads again.
                    if (linksUp) {
                        to(Phase.HOSTING);
                        hostAgain(s);
                        letIn();
                    }
                } else {
                    lose(Closing.HOSTED_ELSEWHERE, holderName(s));
                    end(Worlds.Ended.HOSTED_ELSEWHERE, holderName(s));
                }
            }
            case HANDING_OVER -> handingOver(s, now);
            default -> {}
        }
        return done();
    }

    /**
     * After HOSTING 1, 2 or 5 the gate said the lock is still ours: HOST again, with the permission the gate
     * gives now (a key it signed with may have left). Players get in once a location answers 0 (PROTOCOL 12).
     */
    private void hostAgain(WorldState.State s) {
        if (!held.hostAgain) return;
        held.hostAgain = false;
        held.hostedAgain = true;
        if (s.permission() != null) permission = s.permission();
        out.add(new Host(permission, term));
    }

    private static String holderName(WorldState.State s) {
        return s.nameOf(s.lock().holder());
    }

    /** Before the lock is ours: what is needed for a claim, and when. */
    private void decide(WorldState.State s, long now) {
        WorldState.Lock lock = s.lock();
        // The owner goes on from the copy here, and nothing whole is stored: it is claimed as having none of it.
        if (acceptOlder && nothingWhole(lock)) copyHead = "";
        if (lock.heldBy(key)) decideOurs(s, lock);
        else if (lock.holder() != null) decideHeld(s, lock, now);
        else decideFree(s, lock, now);
    }

    /**
     * Ours already, after a restart: the claim gives the permission again. A folder that is not where this
     * computer left the world (another one of it, nothing unsent in it) is brought there first.
     */
    private void decideOurs(WorldState.State s, WorldState.Lock lock) {
        if (lock.deleted() != null) {
            // Nothing at the gate to bring it to. What this computer saved as host and did not send is the
            // newest there is; a folder at another pack goes on only as the owner says (PROTOCOL 10.4).
            String target = unsent ? deletedHead(lock) : afterDeletion(lock);
            if (target == null) filesDeleted(s, lock.lastHost());
            else claim(lock, target);
            return;
        }
        if (!unsent && newestElsewhere(lock)) {
            filesDeleted(s, lock.lastHost());
            return;
        }
        String target = have(lock);
        if (!unsent && !target.equals(copyHead)) {
            prepare(target);
            return;
        }
        claim(lock, target);
    }

    /** Somebody else holds it: it is taken over only from a holder who is gone, with a statement (PROTOCOL 10.4). */
    private void decideHeld(WorldState.State s, WorldState.Lock lock, long now) {
        if (lock.deleted() != null && afterDeletion(lock) == null) {
            // The holder's copy was deleted too: nothing at the gate can bring this one up to date.
            filesDeleted(s, lock.lastHost());
            return;
        }
        if (unsent && lock.deleted() == null && lock.whole() != null) {
            // Somebody else holds it, so held it since this computer saved: what it did not send stays as
            // a world of its own, never laid over theirs, whatever their whole is (PROTOCOL 10.4).
            prepare(whole(lock));
            return;
        }
        if (mode == Mode.YOURS && now < yoursUntil) {
            // Handed to us: the old host's release may not have reached the gate yet.
            to(Phase.WAITING);
            waitThen(now + YOURS_READ, () -> read(now + YOURS_READ));
            return;
        }
        if (mode != Mode.GONE) {
            // Somebody else is named. Maybe their game is gone: the locations say (PROTOCOL 10.4).
            if (askedHolder) {
                end(Worlds.Ended.HOSTED_ELSEWHERE, holderName(s));
                return;
            }
            askedHolder = true;
            fetchStatement(lock.term(), now);
            return;
        }
        // Only a computer that is up to date gets the lock: first the copy, then the statement.
        String target = takeOverAt(lock);
        // With nothing whole stored there is no copy to fetch: the statement decides first whether they are gone.
        if (!target.equals(copyHead) && !nothingWhole(lock)) {
            statement = null;
            prepare(target);
            return;
        }
        if (statement == null) {
            fetchStatement(lock.term(), now);
        } else {
            to(Phase.WAITING);
            orderThen(now, () -> claim(lock, target));
        }
    }

    /** Nobody holds it: claimed once the copy is what the lock says, unless it is handed to another member. */
    private void decideFree(WorldState.State s, WorldState.Lock lock, long now) {
        long gateNow = s.now();
        if (!lock.reservedFor().isEmpty() && lock.reservedUntil() > gateNow && !lock.reservedFor().equals(member)) {
            // Handed to another member, for a minute.
            to(Phase.WAITING);
            long at = now + Math.min(RETRY_LAST, (lock.reservedUntil() - gateNow + 1) * 1000);
            waitThen(at, () -> read(at));
            return;
        }
        if (unsent && ownTerm > 0 && lock.term() > ownTerm) {
            // Somebody else held it since this computer did: what it did not send is never laid over
            // their world, even one rolled back to this computer's pack (PROTOCOL 10.4).
            copyHead = "";
        }
        if (lock.deleted() != null && !deletedHead(lock).equals(copyHead)) {
            // Our copy's files were deleted (PROTOCOL 13.5) and this computer hasn't the newest version:
            // the last host uploads it again. The owner may go on from the copy here, told how old it is.
            String target = afterDeletion(lock);
            if (target == null) filesDeleted(s, lock.lastHost());
            else claim(lock, target);
            return;
        }
        if (newestElsewhere(lock)) {
            filesDeleted(s, lock.lastHost());
            return;
        }
        String target = have(lock);
        if (!target.equals(copyHead)) {
            prepare(target);
            return;
        }
        if (mode == Mode.GONE) {
            orderThen(now, () -> claim(lock, target));
        } else {
            claim(lock, target);
        }
    }

    /**
     * Our copy's files are gone and this computer hasn't the newest version: the owner with a copy here is
     * asked whether to go on from it; anyone else is told who has the newest ("" when it is this member).
     */
    private void filesDeleted(WorldState.State s, WorldState.Who h) {
        String name = h == null || h.member().equals(member) ? "" : s.nameOf(h);
        if (owner && copySavedAt > 0) {
            ask(new Worlds.Question("OLDER", name, copySavedAt, -1));
        } else {
            end(Worlds.Ended.FILES_DELETED, name);
        }
    }

    private void prepare(String target) {
        if (unsent) {
            // Somebody played since: what this computer did not send stays as a world of its own.
            out.add(new Keep());
            unsent = false;
        }
        to(Phase.PREPARING);
        out.add(new Prepare(target.isEmpty() ? null : target));
    }

    private void fetchStatement(long term, long now) {
        to(Phase.WAITING);
        if (statementSince == Long.MIN_VALUE) statementSince = now;
        out.add(new FetchStatement(term));
    }

    /** What our copy should be at for a claim: {@code whole}, or {@code head} to go on with our own cut-off save. */
    private String have(WorldState.Lock lock) {
        if (lock.deleted() != null) return deletedHead(lock);
        String head = lock.head() == null ? "" : lock.head();
        if (lock.lastHost() != null && lock.lastHost().member().equals(member) && head.equals(copyHead)) return head;
        return whole(lock);
    }

    /**
     * What our copy should be at to take over from a holder who is gone: {@code whole}, or with our copy's
     * files deleted the copy here, which {@link #decide} lets through only as {@link #afterDeletion} says.
     */
    private String takeOverAt(WorldState.Lock lock) {
        return lock.deleted() != null ? copyHead : whole(lock);
    }

    /**
     * With our copy's files deleted (PROTOCOL 10.4, "Deleted"), the pack a claim names: {@code deleted.head}
     * when this copy is at it, or the copy here once the owner said to go on from it. Null when neither:
     * nothing at the gate can bring a copy there, so nothing is prepared or claimed.
     */
    private String afterDeletion(WorldState.Lock lock) {
        if (deletedHead(lock).equals(copyHead)) return copyHead;
        return acceptOlder ? copyHead : null;
    }

    /** An upload was never finished: a first one, or one after our copy's files were deleted. */
    private static boolean nothingWhole(WorldState.Lock lock) {
        return lock.deleted() == null && lock.whole() == null;
    }

    /**
     * Nothing whole is stored, and what there is of it is not from here: the newest version is on the computer
     * whose upload was cut off. The copy here is never emptied for that, nor is that upload dropped, unless the
     * owner says to go on from the copy here.
     */
    private boolean newestElsewhere(WorldState.Lock lock) {
        if (!nothingWhole(lock) || acceptOlder) return false;
        return !have(lock).equals(copyHead) || copyHead.isEmpty() && lock.head() != null;
    }

    private static String deletedHead(WorldState.Lock lock) {
        return lock.deleted().pack() == null ? "" : lock.deleted().pack();
    }

    private static String whole(WorldState.Lock lock) {
        return lock.whole() == null ? "" : lock.whole();
    }

    /** The members before this one claim first, 5 s each (PROTOCOL 10.4). */
    private void orderThen(long now, Runnable then) {
        if (firstFree == Long.MIN_VALUE) firstFree = now;
        long at = firstFree + ORDER_STEP * before;
        if (now >= at) {
            then.run();
            return;
        }
        to(Phase.WAITING);
        // The lock may have changed meanwhile: at our turn a new statement, which the gate checks against
        // the lock as it is then, or else a new read.
        waitThen(at, () -> {
            if (statement != null) {
                statement = null;
                out.add(new FetchStatement(last.lock().term()));
            } else {
                read(at);
            }
        });
    }

    private void waitThen(long at, Runnable r) {
        waitUntil = at;
        whenWaited = r;
    }

    private void claim(WorldState.Lock lock, String have) {
        to(Phase.CLAIMING);
        boolean gone = lock.holder() != null && !lock.heldBy(key);
        out.add(new Claim(lock.rev(), have.isEmpty() ? null : have, gone ? statement : null, acceptLoss, acceptOlder));
    }

    List<Step> prepared(String head, long now) {
        copyHead = head == null ? "" : head;
        if (phase == Phase.LOADING && held.openAfterPrepare) {
            held.openAfterPrepare = false;
            openAtMark(false, now);
        } else if (phase == Phase.PREPARING) {
            to(Phase.READING);
            read(now);
        }
        return done();
    }

    List<Step> statement(byte[] gone, long now) {
        if (phase != Phase.WAITING || last == null) return done();
        // The host is gone: from here on this is a takeover, whatever started it.
        mode = Mode.GONE;
        WorldState.Lock lock = last.lock();
        if (lock.deleted() != null && afterDeletion(lock) == null || newestElsewhere(lock)) {
            filesDeleted(last, lock.lastHost());
            return done();
        }
        String target = takeOverAt(lock);
        if (!target.equals(copyHead)) {
            // Good for 15 s only: a new one once the copy is up to date (PROTOCOL 11.2).
            statement = null;
            prepare(target);
            return done();
        }
        statement = gone;
        orderThen(now, () -> claim(lock, target));
        return done();
    }

    /**
     * No statement now. A link that hosts the world ends it: nobody takes it over. Else the locations
     * are asked again, for a while; then it ends saying only what is known: the holder was hosting,
     * and whether they still are can't be told yet.
     */
    List<Step> noStatement(long retryInMs, NoStatement why, long now) {
        if (phase != Phase.WAITING || last == null) return done();
        String holder = holderName(last);
        long asked = now - statementSince;
        boolean hosted = why == NoStatement.HOSTED && !(mode == Mode.GONE && asked < HOSTED_EARLY);
        if (hosted) {
            end(Worlds.Ended.HOSTED_ELSEWHERE, holder);
            return done();
        }
        if (asked >= (mode == Mode.GONE ? STATEMENT_FOR : ASK_HOLDER_FOR)) {
            end(Worlds.Ended.UNSURE, holder);
            return done();
        }
        long term = last.lock().term();
        waitThen(now + Math.max(STATEMENT_AGAIN, retryInMs), () -> out.add(new FetchStatement(term)));
        return done();
    }

    /** A location knows a newer term: somebody hosts it already. */
    List<Step> newerTerm(long now) {
        if (phase != Phase.WAITING) return done();
        to(Phase.READING);
        statement = null;
        mode = Mode.HOST;
        read(now);
        return done();
    }

    List<Step> claimed(WorldState.Lock lock, byte[] permission, long now) {
        if (phase == Phase.CLAIMING) took(lock, permission, now);
        return done();
    }

    /** The claim worked: this lock, with this permission. */
    private void took(WorldState.Lock lock, byte[] permission, long now) {
        WorldState.State before = last;
        term = lock.term();
        rev = lock.rev();
        this.permission = permission;
        ownTerm = Math.max(ownTerm, term);
        statement = null;
        // What is stored, if anything, is not the copy here.
        boolean fromHere = acceptOlder || lock.deleted() != null;
        acceptLoss = acceptOlder = false;
        held = new Held(lock.head() == null ? "" : lock.head());
        out.add(new Host(permission, term));
        WorldState.Who prev = before == null ? null : before.lock().lastHost();
        if (lock.lostS() > 0 && lock.lostS() < ASK_LOSS_OVER_S && prev != null && !prev.member().equals(member)) {
            // Under 5 minutes lost is told, not asked (PROTOCOL 10.4).
            question = new Worlds.Question("TOLD", before.nameOf(prev), before.lock().savedAt(), lock.lostS());
            out.add(new Ask(question));
        }
        if (handedTerm != 0) {
            // Claimed back after a hand-over that did not happen: the world is open already.
            handedTerm = 0;
            to(Phase.HOSTING);
            resume(now);
            letIn();
            return;
        }
        to(Phase.LOADING);
        if (unsent && lock.whole() != null) {
            // What was not sent goes first (PROTOCOL 10.4, coming back).
            out.add(new Save(false));
        } else {
            // A first upload takes long: the world opens, and its first save is the whole world. So it is
            // after our copy's files were deleted: this computer uploads it again (PROTOCOL 10.2).
            saveAfterOpen = unsent || fromHere;
            unsent = false;
            if (lock.whole() == null || lock.deleted() != null) open(now);
            else openAtMark(false, now);
        }
        lastTick = now;
    }

    List<Step> refused(String code, Map<?, ?> body, long now) {
        if (phase != Phase.CLAIMING) return done();
        if (handedTerm != 0) claimBackRefused(code, now);
        else claimRefused(code, body, now);
        return done();
    }

    /** A claim-back after a hand-over that did not happen was refused: the players still wait on this world. */
    private void claimBackRefused(String code, long now) {
        switch (code) {
            case "conflict", "stale_copy", "unavailable", "rate_limited", "offline" -> {
                // Read again: the new host may have it now, it is free again, or the claim worked.
                to(Phase.HANDING_OVER);
                if (!reading) read(now);
            }
            // Somebody else has it, or it can't be had: the players go to the address.
            default -> moved();
        }
    }

    private void claimRefused(String code, Map<?, ?> body, long now) {
        WorldState.Lock lock = last.lock();
        switch (code) {
            case "conflict", "stale_copy" -> {
                to(Phase.READING);
                read(now);
            }
            case "held" -> {
                if (mode == Mode.GONE) {
                    // The statement was not good yet: loading counts as there.
                    to(Phase.WAITING);
                    statement = null;
                    waitThen(now + RETRY_FIRST, () -> read(now + RETRY_FIRST));
                } else {
                    to(Phase.READING);
                    read(now);
                }
            }
            case "bad_statement" -> {
                // Another location is asked, up to 4 in all (PROTOCOL 10.4).
                statement = null;
                if (++badStatements >= BAD_STATEMENTS || now - statementSince >= STATEMENT_FOR) {
                    end(Worlds.Ended.UNSURE, holderName(last));
                } else {
                    to(Phase.WAITING);
                    waitThen(now + STATEMENT_AGAIN, () -> read(now + STATEMENT_AGAIN));
                }
            }
            case "reserved" -> {
                to(Phase.WAITING);
                long until = Fields.number(body, "until");
                long wait = until > 0 && last != null ? Math.min(60, Math.max(1, until - last.now() + 1)) * 1000 : RETRY_FIRST;
                waitThen(now + wait, () -> read(now + wait));
            }
            case "behind" -> {
                long lost = Fields.number(body, "lost_s");
                long savedAt = Fields.number(body, "saved_at");
                ask(new Worlds.Question("BEHIND", last.nameOf(lock.lastHost()),
                        savedAt >= 0 ? savedAt : lock.savedAt(), lost));
            }
            case "files_deleted" -> {
                if (acceptOlder) {
                    end(Worlds.Ended.FILES_DELETED, "");
                } else {
                    // Deleted since the state was read: as if the state had said so.
                    WorldState.Who h = WorldState.who(Fields.map(body, "last_host"));
                    filesDeleted(last, h != null ? h : lock.lastHost());
                }
            }
            case "mods_differ" -> end(Worlds.Ended.MODS_DIFFER, "");
            case "not_shared" -> end(Worlds.Ended.NOT_SHARED, "");
            case "not_member" -> end(Worlds.Ended.NOT_MEMBER, "");
            case "too_large" -> end(Worlds.Ended.TOO_LARGE, "");
            case "budget" -> end(Worlds.Ended.BUDGET, "");
            // Not what the gate says to a mod that does what PROTOCOL says: asking again would not help.
            case "not_found", "bad_request", "unauthenticated", "not_holder" -> end(Worlds.Ended.FAILED, "");
            default -> {
                // Unavailable, rate limited, or no answer: again, later.
                to(Phase.READING);
                long wait = retry;
                retry = Math.min(retry * 2, RETRY_LAST);
                if (code.equals("rate_limited") || code.equals("unavailable")) {
                    wait = Math.min(RETRY_LAST, Math.max(wait, Fields.number(body, "retry_in") * 1000));
                }
                long at = now + wait;
                waitThen(at, () -> read(at));
            }
        }
    }

    private void ask(Worlds.Question q) {
        to(Phase.ASKING);
        question = q;
        out.add(new Ask(q));
    }

    /** The member's answer to the question. */
    List<Step> answer(boolean go, long now) {
        Worlds.Question q = question;
        question = null;
        // Only told: nothing to decide.
        if (q == null || phase != Phase.ASKING) return done();
        if (!go) {
            end(Worlds.Ended.DECLINED, q.lastHost());
            return done();
        }
        if (q.kind().equals("BEHIND")) acceptLoss = true;
        if (q.kind().equals("OLDER")) acceptOlder = true;
        to(Phase.READING);
        read(now);
        return done();
    }

    /** A {@code GET} or another call to the gate did not work. */
    List<Step> failed(long now) {
        reading = false;
        staleRead = false;
        long wait = retry;
        retry = Math.min(retry * 2, RETRY_LAST);
        long at = now + wait;
        switch (phase) {
            case READING, WAITING, CLAIMING, PREPARING -> {
                to(phase == Phase.CLAIMING || phase == Phase.PREPARING ? Phase.READING : phase);
                waitThen(at, () -> read(at));
            }
            case LOADING -> {
                if (held.saveAfterRead || held.awayWhileLoading) {
                    // Whether the lock is still ours decides whether what was not sent goes again, and whether
                    // players get in after a while away: asked again.
                    waitThen(at, () -> read(at));
                }
            }
            // It can't reach the gate: it stays closed until it can.
            case AWAY, HANDING_OVER -> waitThen(at, () -> read(at));
            case LEAVING -> membersRead(now);
            default -> {}
        }
        return done();
    }

    /** The copy could not be brought to the pack asked for. */
    List<Step> prepareFailed(long now) {
        if (phase != Phase.LOADING || !held.openAfterPrepare) return failed(now);
        // The lock is ours, but nothing prepares the copy again: it is given back, also after a while away.
        held.openAfterPrepare = false;
        out.add(new Unhost());
        out.add(new Release(rev, term, false, null));
        end(Worlds.Ended.FAILED, "");
        return done();
    }

    // While it holds the lock.

    private void open(long now) {
        openSince = now;
        out.add(new Open());
    }

    /**
     * Opens the world, or first rewinds it when the website asked for that: the host's game need not open a world
     * that it closes again at once, or that it can't open (PROTOCOL 13.8).
     *
     * @param keep the folder holds play that did not go up, or not all of it
     */
    private void openAtMark(boolean keep, long now) {
        boolean asked = last != null && last.requests().stream().anyMatch(q -> q.kind().equals("rollback"));
        if (!asked || held.rewindAsked) {
            open(now);
            return;
        }
        held.rewindAsked = true;
        out.add(new Rewind(keep));
    }

    /** The gate rewound the world to this lock: the copy follows, and then it opens. {@code keep} as in {@link Rewind}. */
    List<Step> rewound(WorldState.Lock lock, boolean keep, long now) {
        if (phase != Phase.LOADING) return done();
        lock(lock);
        saveAfterOpen = false;
        held.openAfterPrepare = true;
        if (keep) out.add(new Keep());
        out.add(new Prepare(lock.whole()));
        return done();
    }

    /** Nothing to rewind to, or no longer: the world opens as it is. */
    List<Step> notRewound(long now) {
        if (phase == Phase.LOADING) open(now);
        return done();
    }

    /** The gate did not rewind it, and may yet be asked: opened now, the world would go on past what was asked for. */
    List<Step> rewindFailed() {
        if (phase != Phase.LOADING) return done();
        out.add(new Unhost());
        out.add(new Release(rev, term, false, null));
        end(Worlds.Ended.FAILED, "");
        return done();
    }

    /** The world stood still for a hand-over that did not happen: it goes on, and ticks are watched again. */
    private void resume(long now) {
        out.add(new Resume());
        ticking = true;
        lastTick = now;
    }

    List<Step> loaded(boolean ok, long now) {
        if (phase != Phase.LOADING) return done();
        openSince = Long.MIN_VALUE;
        if (!ok) {
            out.add(new Unhost());
            out.add(new Release(rev, term, false, null));
            end(Worlds.Ended.FAILED, "");
            return done();
        }
        lastTick = now;
        ticking = true;
        if (held.awayWhileLoading) {
            // Opened while away: the door waits for the gate, as for a host that is away.
            held.awayWhileLoading = false;
            to(Phase.AWAY);
            if (!reading) read(now);
        } else {
            to(Phase.HOSTING);
            letIn();
        }
        if (saveAfterOpen) {
            saveAfterOpen = false;
            out.add(new Save(false));
        }
        return done();
    }

    private void door(boolean open) {
        doorOpen = open;
        out.add(new Door(open));
    }

    /**
     * Players get in once the world is open here and a location took the HOST of this term (PROTOCOL
     * 12): before that the address leads nowhere, and the locations would count this host as gone.
     */
    private void letIn() {
        // Not while the world is closed for a reload: the door opens with the port it opens at.
        if (phase != Phase.HOSTING || !held.hostedAt || held.reloading) return;
        if (!doorOpen) door(true);
        if (!held.openedSent) {
            held.openedSent = true;
            out.add(new Opened(rev, term));
        }
    }

    /**
     * The answer of {@code /opened}: {@code code} empty when it reached the gate; {@code lock} the lock it
     * gave, if any. One that did not reach the gate goes again after 5 s, doubling to 60 (PROTOCOL 9.3):
     * a new host waits for it at every hand-over.
     */
    List<Step> opened(String code, WorldState.Lock lock, long now) {
        lock(lock);
        if (code.isEmpty() || lock != null && lock.heldBy(key) && lock.term() == term && lock.opened()) {
            held.openedDone = true;
            held.openedAgainAt = Long.MIN_VALUE;
            return done();
        }
        switch (code) {
            case "conflict", "unavailable", "rate_limited", "offline" -> {
                held.openedAgainAt = now + held.openedRetry;
                held.openedRetry = Math.min(held.openedRetry * 2, RETRY_LAST);
            }
            // Not the holder, or refused for good: the next read tells.
            default -> {}
        }
        return done();
    }

    /** The world closes and is asked to open again (a rollback, the host's own player restored). */
    void reopening(long now) {
        openSince = now;
    }

    /** The world opened again after a reload (a rollback, the host's own player restored); false: it could not. */
    List<Step> reopened(boolean ok) {
        openSince = Long.MIN_VALUE;
        held.reloading = false;
        if (!ok) return giveUp();
        // The game listens at a new port: the door opens again, with it.
        doorOpen = false;
        letIn();
        return done();
    }

    /** The world closes to players for a moment on purpose (a rollback). */
    List<Step> shut() {
        held.reloading = true;
        if (doorOpen) door(false);
        return done();
    }

    /** The answer of {@code /opened}, {@code /point} or {@code /synced}: the lock as it is now. */
    void lock(WorldState.Lock lock) {
        if (lock != null && lock.heldBy(key) && lock.term() == term) rev = lock.rev();
    }

    long rev() {
        return rev;
    }

    /** The world stands still for a hand-over: no tick is no sign of a frozen game, until it ticks again. */
    void still() {
        ticking = false;
    }

    /**
     * The game stands still or is busy on purpose until {@link #unhold}: a rollback, a reload, a restore of
     * the host's own player, a save hook on the game's thread. Ticks don't end it, so none of these reads
     * as a frozen game.
     */
    void hold() {
        holds++;
    }

    void unhold(long now) {
        if (holds > 0) holds--;
        // The 30 s count from here, not from the last tick before.
        if (holds == 0) lastTick = Math.max(lastTick, now);
    }

    void ticked(long now) {
        // One told late never takes back what was counted since (awake).
        lastTick = Math.max(lastTick, now);
        ticking = true;
    }

    /**
     * A hook of the game that saves was asked (a forced save, or stopping its saving before a save): until
     * {@link #answered}, no tick is no sign of a frozen game, but no answer in {@link #HOOK_WITHIN} is.
     */
    void asked(long now) {
        if (asked++ == 0) askedSince = now;
    }

    void answered(long now) {
        if (asked == 0) return;
        asked--;
        // The 30 s count from here; one still unanswered gets its time from here too.
        if (asked > 0) askedSince = now;
        else lastTick = Math.max(lastTick, now);
    }

    /** Whether a hook that saves is unanswered: no other is asked meanwhile (one forced save at a time). */
    boolean askingGame() {
        return asked > 0;
    }

    /** For tests, which can't wait two minutes. */
    void hookWithin(long ms) {
        hookWithin = ms;
    }

    /** For tests, which can't wait a minute for a read. */
    void readEvery(long ms) {
        readEvery = ms;
    }

    /**
     * The game stops the hosted world by its own way (the death screen, the window closed) and saves it, as
     * it stops, on its thread: no tick meanwhile is no sign of a frozen game, but a stop that takes longer
     * than {@link #HOOK_WITHIN} is. The game side says {@code quit} once it has stopped.
     */
    void stopping(long now) {
        if (HOLDING.contains(phase) && held.stoppingSince == Long.MIN_VALUE) held.stoppingSince = now;
    }

    /**
     * Whether any link is up. A mod with none for 45 s, by the monotonic clock or the wall clock,
     * whichever says more, closes the door until the gate says it still holds the lock (PROTOCOL 10.4).
     */
    List<Step> links(boolean up, long now, long wall) {
        if (up == linksUp) return done();
        linksUp = up;
        if (!up) {
            downSince = now;
            downSinceWall = wall;
        } else if ((phase == Phase.AWAY || phase == Phase.LOADING && held.awayWhileLoading) && !reading) {
            read(now);
        }
        return done();
    }

    long downFor(long now, long wall) {
        return linksUp ? 0 : Math.max(now - downSince, wall - downSinceWall);
    }

    /**
     * A location answered HOST with this result (PROTOCOL 12). 3 and 4 (the location's config doesn't
     * have this key or world yet) and 6 (not ready) are "not yet": HOST goes again in 5 s.
     *
     * @param taken the location that answered had answered 0 to this term's HOST before: a 4 from it says
     *              the world left its config, which ends hosting there (PROTOCOL 12), so it counts as 5
     */
    List<Step> hosting(int result, boolean taken, long now) {
        if (result == 0) {
            held.notTakenSince = Long.MIN_VALUE;
            held.hostedAgain = false;
            held.hostAgainWait = RETRY_FIRST;
            if (HOLDING.contains(phase)) {
                held.hostedAt = true;
                letIn();
            }
            return done();
        }
        if (result == 3 || result == 4 && !taken) {
            if (held.notTakenSince == Long.MIN_VALUE && !held.hostedAt) held.notTakenSince = now;
            return done();
        }
        if (result == 6) return done();
        if (phase == Phase.HOSTING || phase == Phase.LOADING) {
            // A location hosts it no more (PROTOCOL 12): HOST goes again once the gate says the lock is
            // still ours, and the door waits for a 0.
            held.hostedAt = false;
            held.hostAgain = true;
            if (!held.hostedAgain) {
                away(now);
            } else {
                // Dropped again though the gate said it is ours: the next read waits, longer each time.
                if (phase == Phase.HOSTING) to(Phase.AWAY);
                if (doorOpen) door(false);
                long at = now + held.hostAgainWait;
                held.hostAgainWait = Math.min(held.hostAgainWait * 2, RETRY_LAST);
                if (!reading) waitThen(at, () -> read(at));
            }
        }
        return done();
    }

    /**
     * Open here, and for a minute every location said only "not yet" (3, 4): players can't reach it, though
     * the lock is held and saves go on. A location's config may lag; one that never catches up is a fault
     * of ours the host can only report.
     */
    boolean unreachable(long now) {
        return phase == Phase.HOSTING && !held.hostedAt && held.notTakenSince != Long.MIN_VALUE && now - held.notTakenSince >= UNREACHABLE_AFTER;
    }

    private void away(long now) {
        if (phase == Phase.HOSTING) to(Phase.AWAY);
        if (doorOpen) door(false);
        if (!reading) read(now);
    }

    /** Closes the world and gives the lock back, so that nobody waits for this game. */
    private void giveBack(Closing why, Worlds.Ended ended) {
        out.add(new Unhost());
        out.add(new Release(rev, term, false, null));
        lose(why, "");
        end(ended, "");
    }

    /** This game can't go on hosting (its world could not be made what the lock says): give the lock up. */
    List<Step> giveUp() {
        if (!HOLDING.contains(phase)) return done();
        giveBack(Closing.FAILED, Worlds.Ended.FAILED);
        return done();
    }

    /** The member was removed from the world: the gate answers it no more. */
    List<Step> removed() {
        if (phase == Phase.ENDED || phase == Phase.IDLE) return done();
        if (HOLDING.contains(phase)) out.add(new Unhost());
        lose(Closing.NOT_SHARED, "");
        end(Worlds.Ended.NOT_MEMBER, "");
        return done();
    }

    /**
     * The result of a save: {@code code} empty when it reached the gate. {@code complete} false: something
     * could not be read (PROTOCOL 14.1, 4), so the last save does not count as finished.
     */
    List<Step> saved(String code, WorldState.Lock lock, boolean complete, long now) {
        if (code.isEmpty()) {
            lock(lock);
            lastSaveGood = complete;
            unsent = false;
            retry = RETRY_FIRST;
        } else {
            lastSaveGood = false;
        }
        switch (code) {
            case "not_member" -> {
                return removed();
            }
            case "mods_differ" -> {
                // The owner changed the list while we held the lock: no more saves, give up.
                giveBack(Closing.FAILED, Worlds.Ended.MODS_DIFFER);
                return done();
            }
            default -> {}
        }
        // Somebody else may have it now.
        boolean taken = code.equals("not_holder") || code.equals("conflict");
        if (phase == Phase.LOADING) savedWhileLoading(code, taken, complete, now);
        else if (phase == Phase.LEAVING) savedWhileLeaving(code, taken, now);
        else if (taken) away(now);
        return done();
    }

    /** What was not sent went first, before the world opens (PROTOCOL 10.4, coming back). */
    private void savedWhileLoading(String code, boolean taken, boolean complete, long now) {
        if (taken) {
            // Read first: still ours, and what was not sent goes again; else it closes and is kept.
            held.saveAfterRead = true;
            if (!reading) read(now);
            return;
        }
        if (code.isEmpty()) {
            openAtMark(!complete, now);
            return;
        }
        if (code.equals("not_at_head") || code.equals("wrong_pack")) {
            // The part that was not sent can never go: it stays as a copy, and the world opens as the
            // lock has it, once the copy is that (PROTOCOL 10.4, coming back).
            out.add(new Keep());
            unsent = false;
            held.openAfterPrepare = true;
            out.add(new Prepare(held.claimedHead.isEmpty() ? null : held.claimedHead));
            return;
        }
        // Refused for now (the size, the ceiling, the day's budget) or not sent (offline): this host
        // holds the lock and nobody played since, so nothing is lost by going on. The world opens as
        // it is, behind, and later saves send it (PROTOCOL 10.3).
        unsent = false;
        saveAfterOpen = true;
        openAtMark(true, now);
    }

    /** The last save of "Save and quit": once it went, the lock is handed over or given up. */
    private void savedWhileLeaving(String code, boolean taken, long now) {
        // Read first: still ours, and the save goes again below; else it closes.
        if (taken && !reading) read(now);
        if (code.isEmpty() || code.equals("not_at_head")) {
            // not_at_head: this copy is not what the lock says, so no save of it will ever go.
            give(now);
            return;
        }
        // "Save and quit" waits for the last upload; "Quit anyway" is offered meanwhile.
        long wait = retry;
        retry = Math.min(retry * 2, RETRY_LAST);
        long at = now + wait;
        waitThen(at, () -> {
            if (phase == Phase.LEAVING) out.add(new Save(true));
        });
    }

    // Leaving.

    /**
     * "Save and quit": the world stands still, the last save, then the lock goes to {@code next} (the
     * first other member in the owner's order who is in the world) or is given up.
     */
    List<Step> quit(String next, long now) {
        if (phase == Phase.LOADING) {
            // The lock is ours already: give it back, so that nobody waits for this game.
            giveBack(Closing.QUIT, Worlds.Ended.QUIT);
        } else if (phase == Phase.HOSTING || phase == Phase.AWAY) {
            leftAt = now;
            handTo = next == null ? "" : next;
            to(Phase.LEAVING);
            out.add(new StandStill());
            door(false);
            out.add(new Save(true));
        } else if (phase != Phase.LEAVING && phase != Phase.HANDING_OVER) {
            lose(Closing.QUIT, "");
            end(Worlds.Ended.QUIT, "");
        }
        return done();
    }

    /**
     * Somebody with the mod is in the world whom the last read did not name: they may have accepted their
     * invite since. The members are read again while the last save goes up.
     */
    List<Step> quitWithStranger(long now) {
        List<Step> steps = new ArrayList<>(quit("", now));
        if (phase == Phase.LEAVING) {
            asking = true;
            if (!reading) read(now);
            steps.addAll(done());
        }
        return steps;
    }

    /** The read that leaving waited for is over, with an answer or without. */
    private void membersRead(long now) {
        asking = false;
        if (!giveWhenRead) return;
        giveWhenRead = false;
        give(now);
    }

    /** Who a read during the last save found to hand the world to; "" nobody. */
    void found(String next) {
        if (phase == Phase.LEAVING && handTo.isEmpty()) handTo = next;
    }

    /** Whether "Quit anyway" is offered: 20 s after "Save and quit", at once while handing over (PROTOCOL 10.4). */
    boolean mayQuitAnyway(long now) {
        return phase == Phase.LEAVING && now - leftAt >= ASK_QUIT_ANYWAY || phase == Phase.HANDING_OVER;
    }

    /** When "Save and quit" started. */
    long leftAt() {
        return leftAt;
    }

    List<Step> quitAnyway(long now) {
        if (phase == Phase.LEAVING) {
            // finished and to only after a good last save.
            out.add(new Release(rev, term, false, null));
            out.add(new Unhost());
            lose(Closing.QUIT, "");
            end(Worlds.Ended.QUIT, "");
        } else if (phase == Phase.HANDING_OVER) {
            out.add(new MoveAway());
            out.add(new Unhost());
            out.add(new Close(Closing.MOVED, ""));
            end(Worlds.Ended.HANDED_OVER, handTo);
        }
        return done();
    }

    private void give(long now) {
        if (!lastSaveGood) {
            out.add(new Release(rev, term, false, null));
            out.add(new Unhost());
            lose(Closing.QUIT, "");
            end(Worlds.Ended.QUIT, "");
            return;
        }
        if (asking) {
            giveWhenRead = true;
            return;
        }
        out.add(new Release(rev, term, true, handTo.isEmpty() ? null : handTo));
        if (handTo.isEmpty()) {
            out.add(new Unhost());
            lose(Closing.QUIT, "");
            end(Worlds.Ended.QUIT, "");
            return;
        }
        to(Phase.HANDING_OVER);
        handedAt = now;
        handedTerm = term;
        toldYours = false;
        releaseFailed = false;
        // YOURS only once the gate has the release: before it, the new host would read the lock as ours.
        if (!reading) read(now);
    }

    /** The answer of {@code /release}. */
    List<Step> released(WorldState.Lock lock) {
        if (lock != null) rev = lock.rev();
        tellYours();
        return done();
    }

    private void tellYours() {
        if (phase == Phase.HANDING_OVER && !toldYours && !handTo.isEmpty()) {
            toldYours = true;
            out.add(new TellYours(handTo, handedTerm));
        }
    }

    /**
     * {@code /release} did not reach the gate, after its tries. A read already on its way may have left
     * before the last try, so its answer is not taken for the lock after them: a read goes once it is in.
     */
    List<Step> releaseFailed(long now) {
        if (phase == Phase.HANDING_OVER) {
            releaseFailed = true;
            if (reading) staleRead = true;
            else read(now);
        }
        return done();
    }

    /**
     * {@code /release} with {@code to} was refused for good ({@code bad_request}: the member it named may not
     * host). The release reached the gate, so the world does not go on here (PROTOCOL 10.5): it is given up,
     * finished, to nobody, as "Save and quit" without a next host.
     */
    List<Step> releaseRefused() {
        if (phase != Phase.HANDING_OVER) return done();
        handTo = "";
        out.add(new Release(rev, handedTerm, true, null));
        out.add(new Unhost());
        lose(Closing.QUIT, "");
        end(Worlds.Ended.QUIT, "");
        return done();
    }

    private void handingOver(WorldState.State s, long now) {
        WorldState.Lock lock = s.lock();
        if (lock.heldBy(key) && lock.term() > handedTerm) {
            // Our claim-back worked, though its answer was lost: the world goes on here at the new term.
            took(lock, s.permission() != null ? s.permission() : permission, now);
            return;
        }
        if (lock.heldBy(key) && lock.term() == handedTerm) {
            if (releaseFailed) {
                // Still ours: the hand-over did not happen, and the world goes on here.
                releaseFailed = false;
                handedTerm = 0;
                rev = lock.rev();
                to(Phase.HOSTING);
                resume(now);
                letIn();
            }
            return;
        }
        // Released, though its answer may have been lost: the new host may be told now.
        if (lock.reservedFor().equals(handTo) || lock.term() > handedTerm) tellYours();
        if (lock.term() > handedTerm && lock.opened()) {
            moved();
            return;
        }
        if (now - handedAt < HAND_OVER_FOR) return;
        String whole = whole(lock);
        boolean reservedOver = lock.reservedFor().isEmpty() || lock.reservedUntil() <= s.now();
        if (lock.free() && reservedOver && whole.equals(copyHead)) {
            // Nobody took it: ours again.
            to(Phase.CLAIMING);
            out.add(new Claim(lock.rev(), whole.isEmpty() ? null : whole, null, false, false));
            return;
        }
        moved();
    }

    private void moved() {
        out.add(new MoveAway());
        out.add(new Unhost());
        out.add(new Close(Closing.MOVED, ""));
        end(Worlds.Ended.HANDED_OVER, handTo);
    }

    /** It lost the lock while it had the world open: players out, what was not sent kept. */
    private void lose(Closing why, String name) {
        if (HOLDING.contains(phase)) {
            if (doorOpen) door(false);
            if (why == Closing.HOSTED_ELSEWHERE) out.add(new Unhost());
            out.add(new Close(why, name));
            // Only once the game no longer uses the folder: Keep waits for the Close.
            if (why == Closing.HOSTED_ELSEWHERE) out.add(new Keep());
        }
    }

    /** The copy is at this pack now (after a save that reached the gate, or a download). */
    void copyAt(String head) {
        copyHead = head == null ? "" : head;
    }

    // Time.

    /**
     * Before every {@link #poll}. The computer may have slept since the last one, and a monotonic clock that
     * runs on meanwhile (Windows) makes that look like a game that stands still: the time asleep is not
     * counted. After 45 s the others may have taken the world over: the door closes until the gate says the
     * lock is still ours (PROTOCOL 10.4).
     */
    List<Step> awake(long now, long wall) {
        long gap = lastAwake == Long.MIN_VALUE ? 0 : now - lastAwake;
        long wallGap = lastAwake == Long.MIN_VALUE ? 0 : wall - lastAwakeWall;
        lastAwake = now;
        lastAwakeWall = wall;
        if (gap >= ASLEEP) {
            lastTick = Math.min(now, lastTick + gap);
            askedSince = Math.min(now, askedSince + gap);
            if (openSince != Long.MIN_VALUE) openSince = Math.min(now, openSince + gap);
            if (held.stoppingSince != Long.MIN_VALUE) held.stoppingSince = Math.min(now, held.stoppingSince + gap);
        }
        if (Math.max(gap, wallGap) < GONE_AFTER || phase != Phase.HOSTING && phase != Phase.LOADING) return done();
        // The locations dropped this link: HOST goes again once the gate says the lock is still ours.
        held.hostedAt = false;
        held.hostAgain = true;
        if (phase == Phase.LOADING) held.awayWhileLoading = true;
        if (reading) staleRead = true;
        away(now);
        return done();
    }

    List<Step> poll(long now, long wall) {
        if (whenWaited != null && now >= waitUntil) {
            Runnable r = whenWaited;
            whenWaited = null;
            r.run();
        }
        switch (phase) {
            case HOSTING, AWAY, LEAVING -> {
                boolean stopping = held.stoppingSince != Long.MIN_VALUE;
                boolean hung = asked > 0 && now - askedSince >= hookWithin
                        || openSince != Long.MIN_VALUE && now - openSince >= OPEN_WITHIN
                        || stopping && phase != Phase.LEAVING && now - held.stoppingSince >= hookWithin;
                if (hung || ticking && holds == 0 && asked == 0 && !stopping && phase != Phase.LEAVING && now - lastTick >= FROZEN_AFTER) {
                    // The network thread goes on while the game hangs: a game that stands still is gone. So is
                    // one that never answers a save, or never opens the world again.
                    giveBack(Closing.FAILED, Worlds.Ended.FROZEN);
                    return done();
                }
                if (phase == Phase.HOSTING && downFor(now, wall) >= GONE_AFTER) {
                    // The locations dropped this link: players get in again once one takes the HOST anew.
                    held.hostedAt = false;
                    away(now);
                }
                if (phase == Phase.HOSTING && held.openedAgainAt != Long.MIN_VALUE && now >= held.openedAgainAt && !held.openedDone) {
                    held.openedAgainAt = Long.MIN_VALUE;
                    out.add(new Opened(rev, term));
                }
                if (!reading && now - lastRead >= readEvery) read(now);
            }
            case LOADING -> {
                if (!held.awayWhileLoading && downFor(now, wall) >= GONE_AFTER) {
                    // Away before the world is open: once it is, nobody gets in until the gate says the lock
                    // is still ours (PROTOCOL 10.4).
                    held.awayWhileLoading = true;
                    held.hostedAt = false;
                    if (!reading) read(now);
                }
                if (openSince != Long.MIN_VALUE && now - openSince >= OPEN_WITHIN) {
                    // Asked to open minutes ago and never said whether it could: it can't.
                    openSince = Long.MIN_VALUE;
                    giveBack(Closing.FAILED, Worlds.Ended.FAILED);
                }
            }
            case HANDING_OVER -> {
                if (!reading && now - lastRead >= HAND_OVER_READ) read(now);
                // Without an answer from the gate it moves the players all the same.
                if (now - handedAt >= HAND_OVER_FOR + 10_000 && phase == Phase.HANDING_OVER) moved();
            }
            default -> {}
        }
        return done();
    }

    /** Stops a start that holds nothing yet; false if the lock is held (then it is {@link #quit}). */
    boolean cancellable() {
        return !HOLDING.contains(phase);
    }

    /** Ends without a word to anyone (the game closed). */
    void stop() {
        to(Phase.IDLE);
        whenWaited = null;
    }
}
