package com.overlobby.mod;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;

/**
 * The game's writers of chunks, by the folder each writes: one for a dimension's land, one for its
 * entities, one for its points of interest. Whoever wants a chunk's file changed asks them, as the game
 * does, and never writes a region file under them.
 */
public final class ChunkFiles {
    private static final Map<Path, WeakReference<IOWorker>> WRITERS = new ConcurrentHashMap<>();

    private ChunkFiles() {}

    /** The last one made for a folder is the one in use. */
    public static void made(IOWorker writer, Path folder) {
        WRITERS.values().removeIf(one -> one.get() == null);
        WRITERS.put(whole(folder), new WeakReference<>(writer));
    }

    /** While land is removed: the chunks the game itself wrote meanwhile, by their writer. */
    private static volatile Map<IOWorker, Set<Long>> written;

    /** From now on {@link #wroteSince} knows. One removal at a time. */
    static void watch(boolean on) {
        written = on ? new ConcurrentHashMap<>() : null;
    }

    /** Called as the game gives a chunk to be written. */
    public static void writes(IOWorker writer, ChunkPos at) {
        Map<IOWorker, Set<Long>> all = written;
        if (all != null) all.computeIfAbsent(writer, w -> ConcurrentHashMap.newKeySet()).add(key(at));
    }

    static boolean wroteSince(IOWorker writer, ChunkPos at) {
        Map<IOWorker, Set<Long>> all = written;
        return all == null || all.getOrDefault(writer, Set.of()).contains(key(at));
    }

    private static long key(ChunkPos at) {
        //? if >=26.1 {
        return at.pack();
        //?} else {
        /*return at.toLong();
        *///?}
    }

    /** Null when the game has none there, or we could not see it. */
    static IOWorker of(Path folder) {
        WeakReference<IOWorker> one = WRITERS.get(whole(folder));
        return one == null ? null : one.get();
    }

    static Path whole(Path p) {
        return p.toAbsolutePath().normalize();
    }
}
