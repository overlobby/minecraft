package com.overlobby.shared;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Region;
import java.util.ArrayList;
import java.util.List;

/**
 * A dimension's land as a small square map: what stays and what goes. One square of the map is one chunk or,
 * in a large world, several: it stays if any of them does, so that no home is missing from the map.
 *
 * @param strips each a run of equal squares in a row, from the map's top left corner, in the game's pixels
 */
public record LandMap(List<Strip> strips) {
    /** As fine as it gets: finer costs more to draw than it shows. */
    static final int SQUARES = 60;

    public record Strip(int x, int y, int width, int height, boolean stays) {}

    /** @param side how wide and high the map is, at least {@link #SQUARES} */
    public static LandMap of(QuietLand.Dimension dimension, int side) {
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Region r : dimension.regions()) {
            for (int i = 0; i < 1024; i++) {
                if (r.state()[i] == QuietLand.NONE) continue;
                int x = r.x() * 32 + (i & 31);
                int z = r.z() * 32 + (i >> 5);
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
        }
        if (maxX < minX) return new LandMap(List.of());
        long wide = (long) maxX - minX + 1;
        long high = (long) maxZ - minZ + 1;
        long span = Math.max(wide, high);
        // Chunks to a square, then pixels to a square.
        long chunks = (span + SQUARES - 1) / SQUARES;
        int squares = (int) ((span + chunks - 1) / chunks);
        int size = Math.max(1, side / Math.max(squares, 8));
        int columns = (int) ((wide + chunks - 1) / chunks);
        int rows = (int) ((high + chunks - 1) / chunks);
        byte[][] map = new byte[rows][columns];
        for (Region r : dimension.regions()) {
            for (int i = 0; i < 1024; i++) {
                byte s = r.state()[i];
                if (s == QuietLand.NONE) continue;
                int row = (int) (((long) r.z() * 32 + (i >> 5) - minZ) / chunks);
                int column = (int) (((long) r.x() * 32 + (i & 31) - minX) / chunks);
                if (map[row][column] != QuietLand.STAYS) map[row][column] = s;
            }
        }
        int left = (side - columns * size) / 2;
        int top = (side - rows * size) / 2;
        List<Strip> strips = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            for (int from = 0; from < columns; ) {
                int to = from + 1;
                while (to < columns && map[row][to] == map[row][from]) to++;
                if (map[row][from] != QuietLand.NONE) {
                    strips.add(new Strip(left + from * size, top + row * size, (to - from) * size, size, map[row][from] == QuietLand.STAYS));
                }
                from = to;
            }
        }
        return new LandMap(List.copyOf(strips));
    }
}
