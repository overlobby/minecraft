package com.overlobby.core;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Shared worlds (PROTOCOL.md 6.1 and 7 to 15): a world opened from a player's game that the service
 * keeps a copy of, so that it can be rolled back and hosted by another member at the same address.
 *
 * <p>As {@link Overlobby}: no method waits, each may be called from the game's thread, and listeners
 * and callbacks are called on a thread of the core ({@link #NONE} alone answers on the caller's thread).
 * The game side does its part through {@link WorldHooks}, set once with {@link #hooks}.
 */
public interface Worlds {

    // Whether it is offered.

    enum Unavailable {
        NONE,
        /** The core is still reading its files. */
        STARTING,
        /** Only worlds opened from a player's game are shared. */
        SERVER,
        /** The list of locations has no gate (PROTOCOL 8). */
        NOT_IN_LIST,
        /** Shared worlds need an account. */
        NOT_SIGNED_IN,
        /** No {@link WorldHooks}, or not all of {@link WorldHooks#REQUIRED}: {@link Availability#missing}. */
        MISSING_HOOKS,
        /** No core runs shared worlds here ({@link Worlds#NONE}): it is not made yet, or runs without a network. */
        OFF
    }

    record Availability(Unavailable why, List<WorldHooks.Hook> missing) {
        public boolean available() {
            return why == Unavailable.NONE;
        }
    }

    Availability availability();

    /** Once, before anything else of this interface. */
    void hooks(WorldHooks hooks);

    // The worlds.

    enum Role { OWNER, TRUSTED }

    /**
     * A world this account owns or may host.
     *
     * @param game        its game's id at the locations
     * @param order       this account's place among those who may host, 0 the owner
     * @param forcedSaveS how often the host's game is made to save, in seconds; 0 never (only its own autosaves)
     * @param modsHash    the hash of the world's mod list ({@link ModList#hash})
     * @param sizeLimit   the plan's limit of the world's size in bytes; 0 unknown
     * @param deleteAt    Unix seconds when our copy goes, 0 never
     * @param hostedBy    who hosts it now; empty: nobody, or not known yet
     * @param hostKnown   whether {@code hostedBy} and {@code savedAt} were read from the gate: false until it answered
     * @param savedAt     Unix seconds of its last save, 0 unknown (unlike {@link Save#savedAt}, which is in ms)
     * @param shared      false: sharing is off ({@link #off}); {@link #on} turns it on again
     * @param discord     whether "Ben is hosting now" goes to the group's Discord
     * @param pages       where people go for it
     */
    record World(String id, long game, String address, String name, Role role, String owner, int order,
            int forcedSaveS, String modsHash, long sizeLimit, long deleteAt, String hostedBy, boolean hostKnown,
            long savedAt, boolean shared, boolean discord, Overlobby.Pages pages) {
        public World(String id, long game, String address, String name, Role role, String owner, int order,
                int forcedSaveS, String modsHash, long sizeLimit, long deleteAt, String hostedBy, boolean hostKnown,
                long savedAt, boolean shared, boolean discord) {
            this(id, game, address, name, role, owner, order, forcedSaveS, modsHash, sizeLimit, deleteAt, hostedBy, hostKnown,
                    savedAt, shared, discord, Overlobby.Pages.NONE);
        }
    }

    /** Asks for the list again; {@code minecraft} is the account the game is signed in with (PROTOCOL 13.6). */
    void refresh(UUID minecraft);

    /** The last list; while the API can't be reached, the one kept from last time. */
    List<World> list();

    /**
     * The world of this list at this address (as typed, a port allowed), or null: the same match as
     * {@link #playing} makes, so that the game can pick the folder for its copy.
     */
    World worldAt(String address);

    /**
     * The world at this address that this game may host, or null: only while it is signed in and shared worlds
     * work here, from the list the API gave this account, never from what a server says. A world's mods
     * are checked only for its members (PROTOCOL 15).
     */
    default World memberAt(String address) {
        return availability().available() ? worldAt(address) : null;
    }

    /** Called on every change, and once at once. */
    void onList(Consumer<List<World>> listener);

    /**
     * What an action came to.
     *
     * @param code  empty when it worked; else the API's or the gate's code ({@code not_found},
     *              {@code forbidden}, {@code conflict}, {@code limit_reached}, {@code too_large},
     *              {@code invite_used}, {@code invite_expired}, ...), {@code offline} when neither could be
     *              reached, or {@code bad_request} for what was not sent at all. At {@link #share} and
     *              {@link #on}, {@code limit_reached} is the account's having as many shared worlds as its plan
     *              allows, {@code plan_limit} another of the plan's limits (its games, say), and
     *              {@code unavailable} that shared worlds are not available right now
     * @param limit with {@code too_large}: the plan's size limit in bytes; with {@code limit_reached}, the plan's
     *              number when the API gives it; else 0
     */
    record Answer<T>(T value, String code, long limit) {
        public Answer(T value, String code) {
            this(value, code, 0);
        }

        public boolean ok() {
            return code.isEmpty();
        }
    }

    // The owner's and members' actions (PROTOCOL 6.1). They need the API.

    /** Turns sharing on for the world in this folder; then the core uploads it while it is hosted. */
    void share(Path folder, String name, ModList mods, Consumer<Answer<World>> then);

    /**
     * An invite: the link as the owner sent it ({@code https://overlobby.com/worlds/join#<code>}), or its
     * code alone. This account becomes a trusted host.
     */
    void accept(String codeOrLink, Consumer<Answer<World>> then);

    /** @param minecraft their Minecraft accounts, as their mods last said; empty: not known */
    record Member(String member, String name, Role role, int order, List<UUID> minecraft) {
        public Member(String member, String name, Role role, int order) {
            this(member, name, role, order, List.of());
        }
    }

    record Invite(String id) {}

    /**
     * Who may join a world, kept with it, so it holds whoever hosts (PROTOCOL 13.9).
     *
     * @param askToJoin players nobody let in yet ask first
     */
    record Access(long version, boolean askToJoin, List<UUID> removed, List<UUID> blocked) {
        public static final Access NONE = new Access(0, false, List.of(), List.of());
    }

    enum AccessList { REMOVED, BLOCKED }

    /**
     * @param invites the open invites, for the owner only; empty while the API can't be reached
     * @param me      this account's member id in the world; empty if not known
     * @param access  null if it could not be read
     */
    record People(List<Member> members, List<Invite> invites, String me, Access access) {
        public People(List<Member> members, List<Invite> invites) {
            this(members, invites, "", null);
        }
    }

    record InviteLink(String id, URI url, long expiresIn) {}

    /** The members from the gate (so also while the API is down), and the invites from the API. */
    void people(String world, Consumer<Answer<People>> then);

    /**
     * The world's one open link, or with {@code player}, a Minecraft account, that player's own: neither uses up
     * nor cancels another's.
     */
    void invite(String world, UUID player, Consumer<Answer<InviteLink>> then);

    void cancelInvite(String world, String invite, Consumer<Answer<Boolean>> then);

    /** The owner removes a member; a trusted host removes itself, and then the answer's value is null. */
    void remove(String world, String member, Consumer<Answer<World>> then);

    void passOwnership(String world, String member, Consumer<Answer<World>> then);

    /** @param forcedSaveS 0, 60, 120 or 300; null: unchanged. {@code discord} null: unchanged. */
    void settings(String world, Integer forcedSaveS, Boolean discord, Consumer<Answer<World>> then);

    /** Only the owner's. */
    void setMods(String world, ModList mods, Consumer<Answer<World>> then);

    /** A snapshot. @param at Unix seconds; {@code kind} {@code hour}, {@code rollback} or {@code mods} */
    record Mark(long seq, String pack, long at, String kind) {}

    /** Newest first. From the gate, so also while the API is down. */
    void marks(String world, Consumer<Answer<List<Mark>>> then);

    /** The world's mod list, from the gate. */
    void mods(String world, Consumer<Answer<ModList>> then);

    void off(String world, Consumer<Answer<World>> then);

    /** Sharing on again, for a world that is off. */
    void on(String world, Consumer<Answer<World>> then);

    // Hosting.

    /**
     * Starts hosting: brings the copy in {@code folder} up to date, takes the lock, tells the locations,
     * and then opens it with {@link WorldHooks#open}. Follow it in {@link #status}.
     *
     * @param mods what this game runs, compared with the world's before the lock is taken
     */
    void host(String world, Path folder, ModList mods);

    /**
     * {@link #host} for the world open in the game now, as sharing is turned on for it: its folder goes on as
     * it is, and what was played in it is uploaded. It is never moved aside or brought up to date under the
     * running game: when somebody else played the world since, it ends with {@link Ended#PLAYED_ELSEWHERE}.
     */
    void hostOpen(String world, Path folder, ModList mods);

    /**
     * Stops a {@link #host}, or a takeover, that holds nothing yet: while the copy is brought up to date,
     * it waits for its turn, or it asks a question. Once the lock is held, {@link #quit} instead.
     */
    void cancel();

    /** On every tick of the hosted world, from any thread. Costs next to nothing. */
    void ticked();

    /** The game's own autosave finished: what changed is uploaded. */
    void saved();

    /**
     * Land was taken out of the hosted world ({@link QuietLand}): it is saved now, also if the gate refused
     * the last save as too large and the next would wait.
     */
    default void shrunk() {
        saved();
    }

    /**
     * The game began to stop the hosted world by its own way (the death screen, the window closed), and
     * saves it as it stops: no tick meanwhile is no frozen game. {@link #quit} follows once it has stopped.
     */
    void stopping();

    /** "Save and quit": the last upload, then the lock goes to the next host in the world, or is given up. */
    void quit();

    /** "Quit anyway", offered 20 s after {@link #quit}: what was not sent stays on this computer. */
    void quitAnyway();

    /**
     * Whether "Quit anyway" is offered now: 20 s after "Save and quit" started, and at once while handing
     * over (PROTOCOL 10.4, 10.5). From any thread; it changes with time, so ask it on every tick.
     */
    default boolean mayQuitAnyway() {
        return false;
    }

    /**
     * The whole world goes back to this mark; first what happened since is saved, as a mark of kind
     * {@code rollback}, so going back to that one undoes it. The answer comes once it is done at the
     * gate: {@code not_hosting} when this game holds no lock now, {@code busy}, {@code no_mark},
     * {@code not_saved} when the save before it could not read all of the world (it would not be undone
     * whole), or {@code failed} when it did not.
     */
    void rollback(long mark, Consumer<Answer<Boolean>> then);

    /** One player's items, place, advancements and statistics go back to this mark. The answer is as {@link #rollback}'s. */
    void restorePlayer(UUID player, long mark, Consumer<Answer<Boolean>> then);

    /** The answer to {@link Status#question}: true to go on. */
    void answer(boolean go);

    /** @param withMod whether their game has this mod (they get messages on {@code overlobby:world}) */
    record InWorld(UUID player, boolean withMod) {}

    /**
     * Who is in the world now: on the host, every player; on a member's game, the player list it sees.
     * {@code withMod}: the player's mod sent the empty message on {@code overlobby:world} (PROTOCOL 15).
     */
    void players(List<InWorld> inWorld);

    /** Who may join the world, from the gate; while it can't be reached, as last read on this computer. */
    void access(String world, Consumer<Answer<Access>> then);

    /**
     * The host puts a player on, or takes them off, a list of the hosted world's {@link Access}; the
     * answer is the new one, also in {@link Status#access}. {@code not_holder} when this game does not
     * host it now. Any other failure means the gate doesn't have it yet: it counts in {@link Status#access}
     * from the start, and is sent again for as long as this game hosts the world.
     */
    void changeAccess(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then);

    /** The host turns "ask to join" on or off for the hosted world. */
    void askToJoin(boolean on, Consumer<Answer<Access>> then);

    // Playing in a member's world.

    /**
     * This game joined a server at this address (as typed). If it is one of this account's shared
     * worlds ({@link #worldAt}) and {@code folder} is not null, the core keeps a copy of it there while it
     * plays, and takes over when the host is gone. Any other server: nothing is kept, and only MOVING
     * and MODS are read (PROTOCOL 15).
     */
    void playing(String address, Path folder, ModList mods);

    /** The connection to the world's host was lost, not left: the core may take over (PROTOCOL 10.4). */
    void lost();

    /** This game left the world. */
    void left();

    /**
     * A message on {@code overlobby:world} from the server this game plays on. The core reads HEAD and
     * YOURS, and shows MOVING in {@link #status}; MODS is the game side's alone, which compares them
     * only for a member.
     */
    void received(byte[] message);

    // What there is to show.

    enum Phase {
        IDLE,
        /** Reading the world's state and bringing the copy up to date: {@link Status#progress}. */
        PREPARING,
        /** Waiting for the lock: its turn in the owner's order, a location's word, or a hand-over. */
        WAITING,
        /** It has the lock and the world is loading. */
        LOADING,
        HOSTING,
        /** Closed to new players until the gate says that the lock is still its own. */
        AWAY,
        /** "Save and quit": the last upload, then giving the lock up. */
        LEAVING,
        /** Waiting for the next host to open the world; players stay on a world that stands still. */
        HANDING_OVER,
        /** In another member's world, keeping a copy. */
        PLAYING,
        /** The host moves the world: show the waiting screen and join the same address again. */
        MOVING,
        /** See {@link Status#ended}. */
        ENDED
    }

    enum Ended {
        NONE,
        QUIT,
        HANDED_OVER,
        /** Somebody else hosts it: {@link Status#hostName}. */
        HOSTED_ELSEWHERE,
        /**
         * {@link Status#hostName} was hosting it, and the locations can't tell yet whether they still are
         * (their game may be gone): nothing was taken over. Trying again in a moment may.
         */
        UNSURE,
        NOT_SHARED,
        NOT_MEMBER,
        /** Our copy's files were deleted; {@link Status#hostName} has the latest version. */
        FILES_DELETED,
        /** {@link Status#mods} says how. */
        MODS_DIFFER,
        /** The world is over its size limit. */
        TOO_LARGE,
        /** The day's claims or uploads are used up. */
        BUDGET,
        /** The game stood still for 30 s. */
        FROZEN,
        /** It answered no to {@link Status#question}. */
        DECLINED,
        /**
         * Turned on for the world open here ({@link #hostOpen}), but somebody played the shared world since this
         * computer last did: the open folder is left as it is. Opened from the list once it is closed, it is
         * kept as a copy and the shared world is fetched.
         */
        PLAYED_ELSEWHERE,
        FAILED
    }

    /**
     * How saving goes.
     *
     * @param savedAt  Unix ms of the last save that reached us (an upload or a check that nothing changed); 0 none
     *                 (unlike {@link World#savedAt}, which is in seconds)
     * @param failing  the last try failed; {@code reason} is a code of the gate or {@code offline}
     * @param behindS  seconds not saved, once that is over 5 minutes; else 0
     * @param size     the world's size in bytes, as last measured; {@code limit} its limit, 0 unknown
     */
    record Save(long savedAt, boolean failing, String reason, long behindS, long size, long limit) {
        public static final Save NONE = new Save(0, false, "", 0, 0, 0);
    }

    /**
     * A question for the member before it goes on (PROTOCOL 10.4).
     *
     * @param kind    {@code BEHIND}: the last host's last minutes were not saved; continue from
     *                {@code savedAt}? {@code TOLD}: the same, under 5 minutes: only to be told.
     *                {@code OLDER}: our copy's files were deleted and {@code lastHost} has the newest:
     *                go on from the copy on this computer (owner only); "" when no other member has it.
     * @param lostS   seconds not saved, -1 unknown
     * @param savedAt Unix seconds of the last save; for {@code OLDER}, when the game last saved this computer's copy
     */
    record Question(String kind, String lastHost, long savedAt, long lostS) {}

    /** Bytes done of bytes to do, for uploads and downloads. */
    record Progress(long done, long total) {
        public static final Progress NONE = new Progress(0, 0);
    }

    /**
     * @param hostName   who hosts now, or who has the newest copy; empty: unknown or nobody
     * @param question   null: none
     * @param progress   while {@code PREPARING}, the download; while it hosts or leaves, the upload of the save
     *                   on its way (by packs pointed at); else none
     * @param leftOut   files that are never uploaded, by path, for a warning (PROTOCOL 14.1)
     * @param keptCopy   the folder where what was not sent is kept as a world of its own; empty: none
     * @param mods       what this game lacks of the world's mods, or has besides; null: not compared
     * @param member     this account's member id in the world; empty until the gate said
     * @param inWorld    the other members who are in the world now, by member id, in the owner's order
     * @param access     who may join the world, while this game hosts it; null until read
     * @param unreachable the world is open here (phase {@code LOADING}), but for a minute no location has taken it:
     *                   friends can't join yet. A location's config may lag; one that never catches up is ours to mend
     */
    record Status(Phase phase, String world, String hostName, Ended ended, Save save, Question question,
            Progress progress, List<String> leftOut, String keptCopy, ModCheck mods, String member,
            List<String> inWorld, Access access, boolean unreachable) {
        public static final Status IDLE = new Status(Phase.IDLE, "", "", Ended.NONE, Save.NONE, null, Progress.NONE,
                List.of(), "", null, "", List.of(), null, false);

        public Status(Phase phase, String world, String hostName, Ended ended, Save save, Question question,
                Progress progress, List<String> leftOut, String keptCopy, ModCheck mods, String member,
                List<String> inWorld, Access access) {
            this(phase, world, hostName, ended, save, question, progress, leftOut, keptCopy, mods, member, inWorld, access, false);
        }
    }

    Status status();

    /** Called on every change, and once at once. */
    void onStatus(Consumer<Status> listener);

    // Mods (PROTOCOL 13.7).

    /** @param sha512 lowercase hex */
    record Mod(String id, String name, String version, String sha512) {}

    /** Only mods that run on the server side. */
    record ModList(String gameVersion, String loader, String loaderVersion, List<Mod> mods) {
        /** The hash of PROTOCOL 13.7. */
        public String hash() {
            StringBuilder b = new StringBuilder();
            b.append("minecraft ").append(gameVersion).append('\n');
            b.append("loader ").append(loader).append(' ').append(loaderVersion).append('\n');
            List<Mod> sorted = new ArrayList<>(mods);
            sorted.sort(Comparator.comparing(m -> m.id().getBytes(StandardCharsets.UTF_8), Arrays::compareUnsigned));
            for (Mod m : sorted) b.append("mod ").append(m.id()).append(' ').append(m.version()).append(' ').append(m.sha512()).append('\n');
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * How this game's mods differ from a world's.
     *
     * @param same          this game may host it: nothing differs, but for the version of Fabric's loader and
     *                      mods that only run on the player's side ({@link PlayerSideMods}), which are in no list here
     * @param loaderDiffers another loader, or for Forge and NeoForge, which can change what is in a world,
     *                      another version of it
     * @param missing       the world's mods this game lacks or has in another file
     * @param extra         mods this game has that the world doesn't
     * @param world         the world's list; null when it can't be read
     */
    record ModCheck(boolean same, boolean gameDiffers, boolean loaderDiffers, List<Mod> missing, List<Mod> extra, ModList world) {
        public static ModCheck of(ModList world, ModList runs) {
            ModList ours = world.loader().equals("fabric") && runs.loader().equals("fabric")
                    ? new ModList(runs.gameVersion(), runs.loader(), world.loaderVersion(), runs.mods()) : runs;
            Map<String, Mod> mine = new HashMap<>();
            for (Mod m : ours.mods()) mine.put(m.id(), m);
            Map<String, Mod> theirs = new HashMap<>();
            for (Mod m : world.mods()) theirs.put(m.id(), m);
            List<Mod> missing = world.mods().stream().filter(m -> {
                if (PlayerSideMods.has(m.id())) return false;
                Mod o = mine.get(m.id());
                return o == null || !o.sha512().equals(m.sha512());
            }).toList();
            List<Mod> extra = ours.mods().stream().filter(m -> !theirs.containsKey(m.id()) && !PlayerSideMods.has(m.id())).toList();
            boolean game = !world.gameVersion().equals(ours.gameVersion());
            boolean loader = !world.loader().equals(ours.loader()) || !world.loaderVersion().equals(ours.loaderVersion());
            boolean same = world.hash().equals(ours.hash()) || !game && !loader && missing.isEmpty() && extra.isEmpty();
            return new ModCheck(same, game, loader, missing, extra, world);
        }
    }

    /**
     * @param fetched  put in the mods folder; restart the game. {@code notFound}: name them, with their versions.
     * @param disabled jars of other versions of those mods, renamed to {@code <name>.jar.disabled}
     * @param stuck    found, but this game's other version of it could not be renamed: on Windows the game holds it
     */
    record Matched(List<Mod> fetched, List<Mod> notFound, List<String> disabled, List<Mod> stuck) {
        public Matched(List<Mod> fetched, List<Mod> notFound) {
            this(fetched, notFound, List.of(), List.of());
        }
    }

    /**
     * Only after the person pressed the button: finds the world's mods that this game lacks on
     * Modrinth by their hash, and puts each in {@code modsFolder} once its SHA-512 is the one in the
     * list. Nothing is run.
     */
    void matchMods(ModList world, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then);

    /**
     * Files the person dropped on the game: each that is one of {@code wanted}, by its SHA-512, is copied into
     * {@code modsFolder}; {@code notFound} are those that none of them is.
     */
    void takeMods(List<Mod> wanted, List<Path> files, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then);

    /**
     * The pictures Modrinth has of these mods, by the SHA-512 of the mod: PNG, {@link #PICTURE} wide and high.
     * One that it doesn't know, or whose picture can't be read, is left out.
     */
    void pictures(List<Mod> mods, Consumer<Answer<Map<String, byte[]>>> then);

    int PICTURE = 64;

    /** For a game without shared worlds. */
    Worlds NONE = new Off();

    /**
     * The {@link #NONE} implementation: says why, and does nothing. It has no thread of its own, so it answers
     * and calls listeners at once, on the caller's thread.
     */
    final class Off implements Worlds {
        private Off() {}

        private static <T> void no(Consumer<Answer<T>> then) {
            Objects.requireNonNull(then);
            then.accept(new Answer<>(null, "unavailable"));
        }

        @Override public Availability availability() { return new Availability(Unavailable.OFF, List.of()); }
        @Override public void hooks(WorldHooks hooks) {}
        @Override public void refresh(UUID minecraft) {}
        @Override public List<World> list() { return List.of(); }
        @Override public World worldAt(String address) { return null; }
        @Override public void onList(Consumer<List<World>> listener) { listener.accept(List.of()); }
        @Override public void share(Path folder, String name, ModList mods, Consumer<Answer<World>> then) { no(then); }
        @Override public void accept(String code, Consumer<Answer<World>> then) { no(then); }
        @Override public void people(String world, Consumer<Answer<People>> then) { no(then); }
        @Override public void invite(String world, UUID player, Consumer<Answer<InviteLink>> then) { no(then); }
        @Override public void cancelInvite(String world, String invite, Consumer<Answer<Boolean>> then) { no(then); }
        @Override public void remove(String world, String member, Consumer<Answer<World>> then) { no(then); }
        @Override public void passOwnership(String world, String member, Consumer<Answer<World>> then) { no(then); }
        @Override public void settings(String world, Integer forcedSaveS, Boolean discord, Consumer<Answer<World>> then) { no(then); }
        @Override public void setMods(String world, ModList mods, Consumer<Answer<World>> then) { no(then); }
        @Override public void on(String world, Consumer<Answer<World>> then) { no(then); }
        @Override public void cancel() {}
        @Override public void access(String world, Consumer<Answer<Access>> then) { no(then); }
        @Override public void changeAccess(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) { no(then); }
        @Override public void askToJoin(boolean on, Consumer<Answer<Access>> then) { no(then); }
        @Override public void marks(String world, Consumer<Answer<List<Mark>>> then) { no(then); }
        @Override public void mods(String world, Consumer<Answer<ModList>> then) { no(then); }
        @Override public void off(String world, Consumer<Answer<World>> then) { no(then); }
        @Override public void host(String world, Path folder, ModList mods) {}
        @Override public void hostOpen(String world, Path folder, ModList mods) {}
        @Override public void ticked() {}
        @Override public void saved() {}
        @Override public void stopping() {}
        @Override public void quit() {}
        @Override public void quitAnyway() {}
        @Override public void rollback(long mark, Consumer<Answer<Boolean>> then) { no(then); }
        @Override public void restorePlayer(UUID player, long mark, Consumer<Answer<Boolean>> then) { no(then); }
        @Override public void answer(boolean go) {}
        @Override public void players(List<InWorld> inWorld) {}
        @Override public void playing(String address, Path folder, ModList mods) {}
        @Override public void lost() {}
        @Override public void left() {}
        @Override public void received(byte[] message) {}
        @Override public Status status() { return Status.IDLE; }
        @Override public void onStatus(Consumer<Status> listener) { listener.accept(Status.IDLE); }
        @Override public void matchMods(ModList world, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) { no(then); }
        @Override public void takeMods(List<Mod> wanted, List<Path> files, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) { no(then); }
        @Override public void pictures(List<Mod> mods, Consumer<Answer<Map<String, byte[]>>> then) { no(then); }
    }
}
