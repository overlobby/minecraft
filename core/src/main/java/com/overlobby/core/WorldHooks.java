package com.overlobby.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * What the game does for shared worlds ({@link Worlds}), one implementation per version of the game.
 *
 * <p>The core calls these on its own threads. Each returns at once: what needs the game's thread moves
 * there ({@code server.execute}) and reports back through its callback, which may be called from any
 * thread, once. The byte transforms of {@link Hook#HOST_PLAYER} are the exception: they work on bytes
 * only, touch nothing of the game, and may take as long as they need.
 *
 * <p>A version that can't do a {@link #REQUIRED} hook leaves it out of {@link #available}; the core
 * then doesn't offer shared worlds and says which hook is missing ({@link Worlds#availability}).
 */
public interface WorldHooks {

    enum Hook {
        /** {@link #stopSaving}, {@link #resumeSaving}, {@link #save}. */
        SAVING,
        /** {@link #open}, {@link #close}. */
        OPEN,
        /** {@link #standStill}, {@link #resume}. */
        STAND_STILL,
        /** {@link #takeHostPlayer}, {@link #putHostPlayer}, {@link #playerFile}. */
        HOST_PLAYER,
        /** The game calls {@link Worlds#ticked} on every tick of the world. Nothing to implement. */
        TICK,
        /** {@link #moveAway}, {@link #kick}, {@link #send}. */
        MOVE,
        /** Optional: {@link #moveAway} can use the game's own transfer (1.20.5 and newer). */
        TRANSFER
    }

    Set<Hook> REQUIRED = Set.copyOf(EnumSet.of(Hook.SAVING, Hook.OPEN, Hook.STAND_STILL, Hook.HOST_PLAYER, Hook.TICK, Hook.MOVE));

    /** The hooks this version has. */
    Set<Hook> available();

    // SAVING

    /**
     * Turns the game's own saving off and has it write everything pending (chunks, players, level.dat),
     * then calls {@code done} with true; false if it could not. Saving stays off until {@link #resumeSaving}.
     */
    void stopSaving(Consumer<Boolean> done);

    void resumeSaving();

    /** A forced save: the game's own full save, as its autosave does, then {@code done}. */
    void save(Consumer<Boolean> done);

    // OPEN

    /**
     * Opens the world in this folder (or reopens it, if it is open: after a rollback), opens it to
     * players on a local port as for any shared world, and calls {@code loaded} with that port; 0 if it
     * failed. The core then shares it ({@link Overlobby#open} is not needed for a shared world).
     */
    void open(Path folder, IntConsumer loaded);

    /** Why the world closes; the game side has the words. */
    enum Closing {
        /** The host quit. */
        QUIT,
        /** Somebody else hosts it now: {@code name} who. What was not sent is kept as a copy. */
        HOSTED_ELSEWHERE,
        /** It was handed over and the players have moved. */
        MOVED,
        /** Sharing was turned off or the world deleted. */
        NOT_SHARED,
        /** The game stood still too long, or the core could not go on. */
        FAILED,
        /** It opens again in a moment ({@link #open}): a rollback, or the host's own player restored. */
        RELOAD,
        /** For {@link #kick}: their items and place are put back; they may join again at once. */
        RESTORE
    }

    /**
     * Closes the world without saving it again; players still on are disconnected. {@code closed} is
     * called once the game no longer uses the world's files.
     */
    void close(Closing why, String name, Runnable closed);

    // STAND_STILL

    /** The world stops ticking and saving; players stay connected and see it stand still. */
    void standStill();

    /** Lets a world that stood still go on (a hand-over that did not happen). */
    void resume();

    // HOST_PLAYER: bytes only, on a core thread.

    /**
     * The host's own player, taken out of level.dat: what a pack holds instead of the host's level.dat.
     *
     * @param path   where this version keeps that player's file, relative to the world's folder, with
     *               {@code /}, such as {@code playerdata/<uuid>.dat}
     * @param player the file's bytes; null if level.dat had no player
     */
    record HostPlayer(byte[] levelDat, UUID uuid, String path, byte[] player) {}

    HostPlayer takeHostPlayer(byte[] levelDat) throws IOException;

    /** level.dat with this computer's player put in; {@code player} null: a new player. */
    byte[] putHostPlayer(byte[] levelDat, byte[] player) throws IOException;

    /** Where this version keeps a player's file, relative to the world's folder, with {@code /}. */
    String playerFile(UUID player);

    // MOVE

    /**
     * The world moved (PROTOCOL 10.5, step 4): to each player, with the mod {@code moving} on the
     * channel {@code overlobby:world}; without it on 1.20.5 or newer, with {@link Hook#TRANSFER}, the
     * game's transfer to {@code address} and {@code port}; else disconnected with "The world moved. Join
     * again."
     */
    void moveAway(byte[] moving, String address, int port);

    /**
     * Disconnects one player, such as for {@link Worlds#restorePlayer}; they may join again. {@code gone}
     * is called once the game has written their file.
     */
    void kick(UUID player, Closing why, Runnable gone);

    /** A message on {@code overlobby:world} to one player who has the mod. */
    void send(UUID player, byte[] message);
}
