package com.overlobby.mod;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Dimension;
import com.overlobby.core.QuietLand.Place;
import com.overlobby.core.QuietLand.Region;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Takes {@link QuietLand} out of the shared world hosted here, while it is open. The game itself empties the
 * chunks' places in its files. Left alone: land that is loaded, and land the game wrote since it was looked
 * at. Everything here waits, so it runs on a thread of its own.
 */
public final class LandRemoval {
    private static final int WAIT_S = 60;
    /** Around a player, past what they see: chunks there may be on their way to or from the files. */
    private static final int AROUND_PLAYER = 4;

    private LandRemoval() {}

    /** Whether the game lets us: another mod may write chunks its own way. */
    public static boolean can() {
        return Hooks.has("chunkFiles") && Hooks.has("nosaveChunks") && WorldSaving.canStandStill();
    }

    private static Path world(MinecraftServer server) {
        return ChunkFiles.whole(server.getWorldPath(LevelResource.ROOT));
    }

    /** Looks at the world as it is now: what the game has not written yet is written first. */
    public static QuietLand find(MinecraftServer server, BooleanSupplier stop, QuietLand.Progress progress) throws IOException {
        List<Place> players = new ArrayList<>();
        onServer(server, () -> {
            int radius = server.getPlayerList().getViewDistance() + AROUND_PLAYER;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                players.add(new Place(p.blockPosition().getX() >> 4, p.blockPosition().getZ() >> 4, radius));
            }
        });
        CompletableFuture<Boolean> saved = new CompletableFuture<>();
        // While the core reads the files of a save they were just written, and must not change.
        if (WorldSaving.skipsSaves()) saved.complete(true);
        else WorldSaving.save(saved::complete);
        if (!Boolean.TRUE.equals(await(server, saved))) throw new IOException("not saved");
        for (ServerLevel level : server.getAllLevels()) {
            IOWorker[] files = files(folder(server, level));
            if (files != null) written(server, files);
        }
        QuietLand land = QuietLand.find(world(server), players, stop, progress);
        // Land the seed doesn't make would not come back: a map somebody built, or of another seed.
        boolean mapped = false;
        boolean told = false;
        for (Dimension d : land.dimensions()) {
            ServerLevel level = level(server, d);
            boolean known = level != null && files(folder(server, level)) != null;
            // The generator takes its time: several at once.
            AtomicInteger odd = new AtomicInteger();
            AtomicInteger compared = new AtomicInteger();
            Set<Long> strange = !known ? Set.of() : d.regions().parallelStream()
                    .filter(r -> !stop.getAsBoolean() && !madeBySeed(level, r, odd, compared)).map(r -> key(r.x(), r.z())).collect(Collectors.toSet());
            if (stop.getAsBoolean()) throw new IOException("stopped");
            if (!strange.isEmpty()) Mod.LOG.info("Land the seed doesn't make stays: {} of {} regions in {}, {} of {} chunks odd.", strange.size(), d.regions().size(), d.path(), odd, compared);
            // Under a roof all land has one height, so there it says nothing: such a dimension goes by the main one.
            if (level == server.overworld()) {
                mapped = strange(odd.get(), compared.get());
                told = compared.get() >= COMPARED / 2;
            }
            boolean goes = known && !mapped && (told || !level.dimensionType().hasCeiling());
            for (Region r : d.regions()) {
                if (goes && !nextTo(strange, r)) continue;
                for (int i = 0; i < 1024; i++) if (r.state()[i] == QuietLand.GOES) r.state()[i] = QuietLand.STAYS;
            }
        }
        return land;
    }

    /** The shore of a built island may be all sea, as the seed has it. */
    private static boolean nextTo(Set<Long> strange, Region r) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (strange.contains(key(r.x() + dx, r.z() + dz))) return true;
        return false;
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private static ServerLevel level(MinecraftServer server, Dimension d) {
        Path folder = ChunkFiles.whole(world(server).resolve(d.path()));
        for (ServerLevel one : server.getAllLevels()) if (folder(server, one).equals(folder)) return one;
        // A dimension this game doesn't have now: a mod that is gone.
        return null;
    }

    /**
     * How many chunks of a region are compared with what the seed makes, and how many of them may be odd.
     * The ground comes out the same to the block, but for a trunk, a house or a cave here and there.
     */
    private static final int COMPARED = 16;
    private static final double ODD = 0.3;
    private static final int BLOCKS = 1;

    /** Whether the ground of a region's land that goes is where the world's generator puts it. A chunk seen to be odd stays. */
    private static boolean madeBySeed(ServerLevel level, Region r, AtomicInteger allOdd, AtomicInteger allCompared) {
        List<Integer> known = new ArrayList<>();
        for (int i = 0; i < 1024; i++) if (r.state()[i] == QuietLand.GOES && r.ground()[i] != QuietLand.NO_GROUND) known.add(i);
        int step = Math.max(1, known.size() / COMPARED);
        int compared = 0;
        int odd = 0;
        for (int n = 0; n < known.size(); n += step) {
            int i = known.get(n);
            Boolean same = asSeed(level, r, i);
            if (same == null) continue;
            compared++;
            if (same) continue;
            odd++;
            r.state()[i] = QuietLand.STAYS;
        }
        allOdd.addAndGet(odd);
        allCompared.addAndGet(compared);
        return !strange(odd, compared);
    }

    /** Whether the ground is as the seed makes it in one of the columns: a trunk or a house may be in the others. Null: can't be told. */
    private static Boolean asSeed(ServerLevel level, Region r, int i) {
        try {
            return compare(level, r, i);
        } catch (RuntimeException | LinkageError e) {
            // A mod's generator that can't be asked: its land stays, and the rest goes on.
            return false;
        }
    }

    private static Boolean compare(ServerLevel level, Region r, int i) {
        boolean ice = false;
        for (int c = 0; c < QuietLand.COLUMNS.length; c++) {
            int is = QuietLand.height(r.ground()[i], c);
            int[] made = seedGround(level, (r.x() * 32 + (i & 31)) * 16 + QuietLand.COLUMNS[c][0], (r.z() * 32 + (i >> 5)) * 16 + QuietLand.COLUMNS[c][1]);
            if (Math.abs(made[0] - is) <= BLOCKS) return true;
            // Ice on the sea comes after the generator's part, and hides the floor.
            ice |= made[1] > made[0] && is == made[1];
        }
        return ice ? null : false;
    }

    /** With only a few compared, the odd ones stay and that is all. */
    private static boolean strange(int odd, int compared) {
        return compared >= COMPARED / 2 && odd > compared * ODD;
    }

    /** The first block over the ground the generator makes there, and over the water on it. */
    private static int[] seedGround(ServerLevel level, int x, int z) {
        //? if >=1.21.11 {
        int bottom = level.getMinY();
        //?} else {
        /*int bottom = level.getMinBuildHeight();
        *///?}
        int water = bottom;
        //? if >=1.19 {
        var column = level.getChunkSource().getGenerator().getBaseColumn(x, z, level, level.getChunkSource().randomState());
        for (int y = bottom + level.getHeight() - 1; y >= bottom; y--) {
            var block = column.getBlock(y);
            // From 26.4 on, null is the generator's word for solid.
            if (block == null || !block.isAir() && block.getFluidState().isEmpty()) return new int[] {y + 1, Math.max(water, y + 1)};
            if (!block.isAir() && water == bottom) water = y + 1;
        }
        //?}
        return new int[] {bottom, water};
    }

    /** Returns the bytes the world takes less. When this throws, some may be gone already. */
    public static long remove(MinecraftServer server, QuietLand land, QuietLand.Progress progress) throws IOException {
        long total = land.dimensions().stream().mapToLong(d -> d.regions().size()).sum();
        long done = 0;
        long freed = 0;
        ChunkFiles.watch(true);
        try {
            for (Dimension d : land.dimensions()) {
                ServerLevel level = level(server, d);
                IOWorker[] files = level == null ? null : files(folder(server, level));
                for (Region r : d.regions()) {
                    if (files != null) freed += remove(server, level, files, folder(server, level), r);
                    progress.at(++done, total);
                }
            }
        } finally {
            ChunkFiles.watch(false);
        }
        return freed;
    }

    private static long remove(MinecraftServer server, ServerLevel level, IOWorker[] files, Path folder, Region r) throws IOException {
        List<Integer> goes = new ArrayList<>();
        for (int i = 0; i < 1024; i++) if (r.state()[i] == QuietLand.GOES) goes.add(i);
        if (goes.isEmpty()) return 0;
        written(server, files);
        int[] now = QuietLand.stamps(folder, r.x(), r.z());
        List<Integer> asked = new ArrayList<>();
        onServer(server, () -> {
            for (int i : goes) {
                ChunkPos at = new ChunkPos(r.x() * 32 + (i & 31), r.z() * 32 + (i >> 5));
                if (now[i] != r.stamp()[i] || inUse(server, level, r.x() * 32 + (i & 31), r.z() * 32 + (i >> 5))) continue;
                // Written since the files were looked at, and maybe not in them yet.
                if (ChunkFiles.wroteSince(files[0], at) || ChunkFiles.wroteSince(files[1], at) || ChunkFiles.wroteSince(files[2], at)) continue;
                // Nothing in a chunk's place: how the game itself empties one.
                for (IOWorker one : files) one.store(at, (CompoundTag) null);
                asked.add(i);
            }
        });
        written(server, files);
        // What counts is what is on disk: another mod may have kept a write out.
        int[] after = QuietLand.stamps(folder, r.x(), r.z());
        long freed = 0;
        for (int i : asked) if (after[i] == 0) freed += r.bytes()[i];
        return freed;
    }

    /** Loaded, or so near a player that it may be on its way in or out. */
    private static boolean inUse(MinecraftServer server, ServerLevel level, int x, int z) {
        if (level.getChunkSource().hasChunk(x, z)) return true;
        int radius = server.getPlayerList().getViewDistance() + AROUND_PLAYER;
        for (ServerPlayer p : level.players()) {
            if (Math.abs((p.blockPosition().getX() >> 4) - x) <= radius && Math.abs((p.blockPosition().getZ() >> 4) - z) <= radius) return true;
        }
        return false;
    }

    private static Path folder(MinecraftServer server, ServerLevel level) {
        return ChunkFiles.whole(DimensionType.getStorageFolder(level.dimension(), world(server)));
    }

    /** The writers of a dimension's land, entities and points of interest; null unless we have all. */
    private static IOWorker[] files(Path dimension) {
        IOWorker[] all = {ChunkFiles.of(dimension.resolve("region")), ChunkFiles.of(dimension.resolve("entities")), ChunkFiles.of(dimension.resolve("poi"))};
        for (IOWorker one : all) if (one == null) return null;
        return all;
    }

    private static void written(MinecraftServer server, IOWorker[] files) throws IOException {
        for (IOWorker one : files) await(server, one.synchronize(false));
    }

    /** On the server's thread, and only while the world is hosted here and its writes are kept. */
    private static void onServer(MinecraftServer server, Runnable what) throws IOException {
        CompletableFuture<Boolean> ran = new CompletableFuture<>();
        server.execute(() -> {
            // Nobody waits for it any more: what it was to go by is old.
            if (ran.isDone()) return;
            try {
                boolean ok = SharedWorld.hosts(server) && server.isRunning() && !WorldSaving.dropsWrites();
                if (ok) what.run();
                ran.complete(ok);
            } catch (RuntimeException e) {
                ran.completeExceptionally(e);
            }
        });
        if (!await(server, ran)) throw new IOException("the world is closing");
    }

    private static <T> T await(MinecraftServer server, CompletableFuture<T> what) throws IOException {
        for (int s = 0; s < WAIT_S; s++) {
            try {
                return what.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                if (!SharedWorld.hosts(server)) throw new IOException("the world closed");
            } catch (ExecutionException | CancellationException e) {
                throw new IOException("the game could not do it: " + (e.getCause() == null ? e : e.getCause()).getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("stopped");
            }
        }
        what.cancel(false);
        throw new IOException("the game took too long");
    }
}
