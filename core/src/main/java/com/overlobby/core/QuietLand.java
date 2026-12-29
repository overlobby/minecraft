package com.overlobby.core;

import com.overlobby.core.impl.Core;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The land of a world where nobody spent time: chunks that players only passed by, which the game makes
 * again from the seed when somebody comes back. Only read here; the game's side removes them.
 *
 * <p>What stays, with the land up to {@link #MARGIN} chunks around it: a chunk that players spent a minute
 * near, by the time the game itself counts; one that holds something a player may have left (a chest they
 * filled or opened, a bed, a sign, a portal, a pet, a pile of dropped things); and one that can't be read,
 * or was last written before 1.18. Also the land near where a player stands, sleeps or died, around the
 * world's spawn, and in the middle of each dimension. In a world where nobody spent time anywhere, all of it.
 *
 * <p>Whether the seed really makes the land again is for the game's side to see, with {@link Region#ground}.
 *
 * @param dimensions those with chunks, the main one first
 */
public record QuietLand(List<Dimension> dimensions) {
    /** Time near a chunk, in ticks, from which it was more than passed by. */
    public static final long SPENT_TICKS = 60 * 20;
    /** How far around what stays the land stays too, in chunks. */
    public static final int MARGIN = 2;

    public static final byte NONE = 0;
    public static final byte STAYS = 1;
    public static final byte GOES = 2;

    /** @param path its folder in the world, with "/": empty, {@code DIM-1}, {@code dimensions/minecraft/the_end} */
    public record Dimension(String path, List<Region> regions) {
        public long bytes() {
            long n = 0;
            for (Region r : regions) for (int i = 0; i < 1024; i++) if (r.state[i] == GOES) n += r.bytes[i];
            return n;
        }
    }

    /**
     * 32 by 32 chunks, by (z mod 32) × 32 + (x mod 32).
     *
     * @param state {@link #NONE}, {@link #STAYS} or {@link #GOES}
     * @param bytes what a chunk takes, as the world's size counts it, with its entities and points of interest
     * @param stamp what {@link #stamps} said when it was read: another now means that the game wrote it since
     * @param ground for finished land that may go, the {@link #height} of its ground at {@link #COLUMNS}, 16 bits
     *               each; else {@link #NO_GROUND}
     */
    public record Region(int x, int z, byte[] state, int[] bytes, int[] stamp, long[] ground) {}

    /** Where in a chunk its ground is measured: x and z. */
    public static final int[][] COLUMNS = {{8, 8}, {2, 3}, {13, 5}, {4, 13}};
    public static final long NO_GROUND = Long.MIN_VALUE;

    /** The first block over the ground at one of {@link #COLUMNS} that isn't solid: in the sea, over its floor. Leaves don't count. */
    public static int height(long ground, int column) {
        return (short) (ground >>> column * 16);
    }

    /** What a world takes less without it. */
    public long bytes() {
        return dimensions.stream().mapToLong(Dimension::bytes).sum();
    }

    /** A place whose land stays, in every dimension. In chunks. */
    public record Place(int x, int z, int radius) {}

    public interface Progress {
        void at(long done, long total);
    }

    /**
     * Reads the whole world, which takes minutes for a large one: on a thread of its own. The game may go on
     * writing it.
     *
     * @param keep places to leave alone besides those above: where players are now
     * @param stop asked now and then; once true, this throws
     */
    public static QuietLand find(Path world, List<Place> keep, BooleanSupplier stop, Progress progress) throws IOException {
        return Core.quietLand(world, keep, stop, progress);
    }

    /** How each chunk of a region is on disk now, 0 for none: to see that nothing changed since {@link #find}. */
    public static int[] stamps(Path dimension, int x, int z) throws IOException {
        return Core.regionStamps(dimension, x, z);
    }
}
