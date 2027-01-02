package com.overlobby.core;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;

/**
 * What the game side uses. No Minecraft classes here.
 *
 * <p>No method blocks: each may be called from the game thread. Listeners are called on a thread of
 * the core, so the game side moves to its own thread before it touches the game.
 */
public interface Overlobby extends AutoCloseable {

    enum Kind { WORLD, SERVER }

    /** @param folder private folder per user of the computer, shared by all game folders */
    record Setup(Kind kind, Path folder, String modVersion, String minecraftVersion, String loader, Log log) {}

    /** Never given addresses of players, keys, tokens or sign-in links. */
    interface Log {
        void info(String message);
        void warn(String message);
    }

    static Overlobby create(Setup setup) {
        return new com.overlobby.core.impl.Core(setup);
    }

    /** Shares the game on 127.0.0.1:port. Makes a guest address if there is none yet. */
    void open(int gamePort);

    /** The address stays; players read that the server isn't running. */
    void closeGame();

    /** Asks for a sign-in link and passes it to the browser opener. A server prints it instead. */
    default void signIn(Consumer<URI> opener) {
        signIn(opener, () -> {});
    }

    /** @param failed no link came, as the API could not be reached or refused */
    default void signIn(Consumer<URI> opener, Runnable failed) {
        signIn(opener, failed, false);
    }

    /** @param thenDiscord once signed in, the website goes on to posting this game in Discord */
    void signIn(Consumer<URI> opener, Runnable failed, boolean thenDiscord);

    /**
     * Where a player of ours comes from, by what the game sees as their address, from before they
     * connect until they leave. Only for a server: worlds aren't told, as the game would write it
     * into its log.
     */
    default Optional<InetSocketAddress> player(InetSocketAddress seen) {
        return Optional.empty();
    }

    /** Why the game side let somebody not in. */
    enum TurnedAway {
        BLOCKED(1),
        /** The host was asked and did not answer. */
        NO_ANSWER(2),
        /** Too many wait for the host's answer. */
        TOO_MANY_WAITING(3),
        /** This account waits already. */
        WAITING_TWICE(4),
        /** Minecraft did not confirm the account. */
        NOT_CONFIRMED(5),
        /** The account the host plays with. */
        OWN_ACCOUNT(6),
        CLOSED(7),
        /** The world does not take players yet. */
        NOT_READY(8);

        /** In TURNED_AWAY (PROTOCOL 2). */
        public final int code;

        TurnedAway(int code) {
            this.code = code;
        }
    }

    /** Somebody who came through the game's address was not let in; for our counts, with nothing about them. */
    default void turnedAway(TurnedAway why) {}

    /** How far somebody was whose connection ended. */
    enum Stage {
        /** The first packet: another version of the game, or a loader they lack. */
        HANDSHAKE(1),
        LOGIN(2),
        /** The games compare their mods. */
        MODS(3),
        WORLD(4);

        /** In LEFT (PROTOCOL 2). */
        public final int code;

        Stage(int code) {
            this.code = code;
        }
    }

    /**
     * The connection of somebody who came through the game's address ended before they really played. For our
     * counts, so nothing about them: never a text itself.
     *
     * @param seen what the game's socket has as their address
     * @param text the name of the game's text that it ended with, or empty
     */
    default void left(InetSocketAddress seen, Stage at, String text) {}

    /** Empty site: automatic. */
    void chooseLocation(String siteOrEmpty);

    /** Simple Voice Chat. */
    String VOICE = "simple-voice-chat";
    /** Geyser: players of the Bedrock edition. */
    String BEDROCK = "minecraft-bedrock";
    /** What takes the votes of server lists. */
    String VOTES = "votifier";
    /** Put online by itself once found. Anything else only by the host, on the website. */
    List<String> BY_ITSELF = List.of(VOICE, BEDROCK, VOTES);

    /** Where something next to the game listens on this computer. A null address: not over that transport. */
    record Local(InetSocketAddress tcp, InetSocketAddress udp) {}

    /** What runs next to the game, such as a voice chat or a live map. Null: it is gone. */
    void beside(String profile, Local where);

    State state();

    /**
     * What we can change for every mod without a new version of it (PROTOCOL 6).
     *
     * @param freeUpSpace whether an owner is offered to take unused land out of a shared world
     * @param ultraWorld  how large a shared world may be with our paid plan, in bytes
     * @param playerMods  mods that only their player notices, besides those of {@link PlayerSideMods}
     */
    record Offer(boolean freeUpSpace, long ultraWorld, Set<String> playerMods) {
        /** Until the API said anything. */
        public static final Offer BUILT_IN = new Offer(true, 20L << 30, Set.of());

        public Offer {
            playerMods = Set.copyOf(playerMods);
        }
    }

    /** As the API said last. */
    default Offer offer() {
        return Offer.BUILT_IN;
    }

    /**
     * Where people go for one game (PROTOCOL 6).
     *
     * @param invite    the page a friend opens to join, empty until known
     * @param discord   where its owner posts it in Discord, signed in; empty: not theirs to post, or not possible now
     * @param poweredBy whether friends read "Powered by overlobby.com"
     */
    record Pages(String invite, String discord, boolean poweredBy) {
        /** Until the API said anything. */
        public static final Pages NONE = new Pages("", "", true);
    }

    /** Those of this computer's own game, as the API said last. A shared world has its own ({@link Worlds.World#pages}). */
    default Pages pages() {
        return Pages.NONE;
    }

    /**
     * A bug report: sent only when the person presses Send.
     *
     * @param page    where they were, and what they pressed last
     * @param message what they typed, or empty
     * @param crash   the game's crash report, or null
     */
    record Report(String page, String message, List<String> log, List<String> mods, Path crash) {
        /** The longest message, in UTF-16 units, as the API counts. */
        public static final int MAX_MESSAGE = 2000;
    }

    /** @param sent told the API's code for why it could not be sent, or empty once it was */
    default void report(Report report, Consumer<String> sent) {
        sent.accept("unavailable");
    }

    /**
     * The crash report of the last game that was online, if its error passed through the mod's own code: each
     * one once. Reads files, so not on the game's thread. Needs no core.
     *
     * @param folder as in {@link Setup}
     */
    static Optional<Path> crashed(Path folder) {
        return com.overlobby.core.impl.Core.crashed(folder);
    }

    /** Shared worlds. A core that can't have them says why in {@link Worlds#availability}. */
    default Worlds worlds() {
        return Worlds.NONE;
    }

    /** Called on every change, and once at once. */
    void onChange(Consumer<State> listener);

    /** Stops everything, within a second. */
    @Override
    void close();

    /** Waits until everything has stopped: after that none of the core's classes are used. */
    void awaitClosed(long atMostMs) throws InterruptedException;

    enum Phase {
        /** Not shared. */
        CLOSED,
        /** Getting an address or connecting. */
        STARTING,
        /** Friends can join. */
        OPEN,
        /** The guest address ended, or no guest address can be made: sign in. */
        SIGN_IN,
        /** See {@link State#problem}. Tries again by itself. */
        PROBLEM
    }

    /** Why it does not work, for words of the game side. */
    enum Problem {
        NONE, NO_INTERNET, SERVICE_DOWN, MOD_TOO_OLD, FULL, SUSPENDED, OPEN_ELSEWHERE, BAD_CLOCK,
        /** The account's owner paused the game, or the plan has no room for it. */
        PAUSED,
        /** Deleted on the website. {@link Overlobby#open} again makes a new one. */
        DELETED,
        /** The account has as many games as it may. */
        NO_ROOM
    }

    enum Use { NONE, IN_USE, BACKUP }

    /** @param pingMs empty: not known */
    record Location(String site, String name, OptionalInt pingMs, Use use) {}

    /**
     * Something next to the game that is online.
     *
     * @param address public name and port, only the name for {@link #BEDROCK}, or a web page
     * @param working whether it can be reached now, as far as we know
     */
    record Extra(String profile, String address, boolean working) {}

    /**
     * @param address      empty until known
     * @param guestUntil   Unix seconds, 0 when signed in or unknown
     * @param account      display name, empty for a guest
     * @param chosenSite   empty: automatic
     * @param newerVersion empty: none
     */
    record State(
            Phase phase,
            Problem problem,
            String address,
            long guestUntil,
            String account,
            List<Location> locations,
            String chosenSite,
            List<Extra> extras,
            String newerVersion) {
        public Optional<Extra> extra(String profile) {
            return extras.stream().filter(e -> e.profile().equals(profile)).findFirst();
        }
    }
}
