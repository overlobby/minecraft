package com.overlobby.core.impl;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Dimension;
import com.overlobby.core.QuietLand.Place;
import com.overlobby.core.QuietLand.Region;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** Finds {@link QuietLand}. When in doubt, a chunk stays. */
final class Quiet {
    /** A chunk that unpacks to more is not looked into, and stays. */
    private static final int MAX_CHUNK = 64 << 20;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_PLAYERS = 4096;
    /** Around the world's spawn, and around the middle of the End: its fight, portal and gateways. */
    private static final int CENTRE = 12;
    private static final int PLAYER = 4;

    // While it looks: what stays with land around it, and what may go.
    private static final byte STAYS_WITH_LAND = 3;
    private static final byte MAY_GO = 4;

    /** Blocks with data that the game's own land has: they say nothing about players. */
    private static final Set<String> NATURAL = Set.of("mob_spawner", "trial_spawner", "vault", "bell", "beehive",
            "sculk_sensor", "sculk_shrieker", "sculk_catalyst", "creaking_heart", "jigsaw", "comparator", "potent_sulfur");
    /** Those that hold things: natural while they are empty. */
    private static final Set<String> NATURAL_EMPTY = Set.of("furnace", "smoker", "blast_furnace", "campfire", "brewing_stand",
            "lectern", "decorated_pot", "barrel", "hopper", "dispenser", "dropper");
    /** The land drops a thing here and there by itself; this many in a chunk are what somebody lost as they died. */
    private static final int PILE = 5;
    /** Beings and things that a player leaves. Pets and what has a name are found by that. */
    private static final Set<String> LEFT = Set.of("item_frame", "glow_item_frame", "painting", "armor_stand",
            "leash_knot", "minecart", "text_display", "item_display", "block_display", "end_crystal", "snow_golem", "copper_golem",
            "mannequin", "cushion");
    /** Places that players make or use. {@code home} is a bed, which has no data of its own from 26.2 on. */
    private static final Set<String> MADE = Set.of("minecraft:home", "minecraft:nether_portal", "minecraft:lodestone", "minecraft:lightning_rod");

    private static final class Stopped extends RuntimeException {
        Stopped() {
            super("stopped", null, false, false);
        }
    }

    private final Path world;
    private final BooleanSupplier stop;
    private final AtomicLong spent = new AtomicLong();

    private Quiet(Path world, BooleanSupplier stop) {
        this.world = world;
        this.stop = stop;
    }

    static QuietLand find(Path world, List<Place> near, BooleanSupplier stop, QuietLand.Progress progress) throws IOException {
        Quiet q = new Quiet(world, stop);
        List<Place> keep = new ArrayList<>(near);
        keep.add(new Place(0, 0, CENTRE));
        q.places(keep);
        Map<String, List<int[]>> dimensions = new TreeMap<>(
                Comparator.comparing((String p) -> !main(p)).thenComparing(Comparator.naturalOrder()));
        q.dimensions(world, "", 0, dimensions);
        long total = dimensions.values().stream().mapToLong(List::size).sum();
        progress.at(0, total);
        AtomicLong done = new AtomicLong();
        AtomicBoolean over = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)), r -> {
            Thread t = new Thread(r, "Overlobby land");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        Map<String, List<Region>> read = new TreeMap<>(dimensions instanceof TreeMap<String, List<int[]>> t ? t.comparator() : null);
        try {
            Map<String, List<Future<Region>>> asked = new HashMap<>();
            for (Map.Entry<String, List<int[]>> d : dimensions.entrySet()) {
                List<Future<Region>> l = new ArrayList<>();
                for (int[] xz : d.getValue()) {
                    l.add(pool.submit(() -> {
                        if (over.get()) throw new Stopped();
                        Region r = q.region(d.getKey(), xz[0], xz[1]);
                        progress.at(done.incrementAndGet(), total);
                        return r;
                    }));
                }
                asked.put(d.getKey(), l);
            }
            for (String d : dimensions.keySet()) {
                List<Region> l = new ArrayList<>();
                for (Future<Region> f : asked.get(d)) l.add(f.get());
                read.put(d, l);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("stopped");
        } catch (ExecutionException e) {
            throw new IOException(e.getCause() instanceof Stopped ? "stopped" : "the world can't be read");
        } finally {
            over.set(true);
            pool.shutdownNow();
        }
        // Nobody spent time anywhere: a map somebody made with a tool, or a game that doesn't count it.
        boolean counted = q.spent.get() > 0;
        List<Dimension> out = new ArrayList<>();
        for (Map.Entry<String, List<Region>> d : read.entrySet()) {
            List<Region> regions = d.getValue();
            settle(regions, keep, counted);
            if (regions.stream().anyMatch(r -> any(r.state()))) out.add(new Dimension(d.getKey(), regions));
        }
        return new QuietLand(List.copyOf(out));
    }

    private static boolean any(byte[] state) {
        for (byte b : state) if (b != QuietLand.NONE) return true;
        return false;
    }

    private static boolean main(String path) {
        return path.isEmpty() || path.equals("dimensions/minecraft/overworld");
    }

    // Which regions there are.

    private void dimensions(Path dir, String rel, int depth, Map<String, List<int[]>> out) throws IOException {
        if (depth > MAX_DEPTH) return;
        List<Path> below = new ArrayList<>();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(dir)) {
            for (Path p : d) if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) below.add(p);
        }
        for (Path p : below) {
            String name = p.getFileName().toString();
            if (name.equals("region")) {
                List<int[]> regions = new ArrayList<>();
                try (DirectoryStream<Path> d = Files.newDirectoryStream(p, "r.*.mca")) {
                    for (Path f : d) {
                        int[] xz = Names.region(f.getFileName().toString());
                        // Only a name as the game writes it: "r.03.3.mca" is no second region 3, 3.
                        if (xz != null && f.getFileName().toString().equals(Names.regionName(xz[0], xz[1])) && Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) regions.add(xz);
                    }
                }
                if (!regions.isEmpty()) out.put(rel, regions);
            } else if (!Names.CHUNK_FOLDERS.contains(name) && Names.leftOut(name + "/x") == null) {
                dimensions(p, rel.isEmpty() ? name : rel + "/" + name, depth + 1, out);
            }
        }
    }

    // One region.

    private Region region(String dimension, int x, int z) throws IOException {
        int[] stamp;
        try {
            stamp = stamps(world.resolve(dimension), x, z);
        } catch (IOException e) {
            // One of its files is not whole: all of it stays.
            stamp = null;
        }
        Region r = new Region(x, z, new byte[1024], new int[1024], stamp == null ? new int[1024] : stamp, new long[1024]);
        Arrays.fill(r.ground(), QuietLand.NO_GROUND);
        boolean some = false;
        try (FileChannel c = open(dimension, 1, x, z)) {
            Regions.Slot[] table = c == null ? null : Regions.table(c);
            if (table == null) return r;
            for (int i = 0; i < 1024; i++) {
                if (table[i] == null) continue;
                if (stop.getAsBoolean()) throw new Stopped();
                r.state()[i] = STAYS_WITH_LAND;
                if (stamp == null) continue;
                try {
                    Regions.Chunk ch = Regions.read(c, folder(dimension, 1), new Pack.ChunkKey(1, dimension, x, z, i));
                    if (ch == null) continue;
                    r.bytes()[i] = ch.data().length;
                    r.state()[i] = land(ch, r, i);
                    some |= r.state()[i] == MAY_GO;
                } catch (IOException | RuntimeException e) {
                    // Can't be read now: it stays.
                }
            }
        }
        if (some) {
            beside(r, dimension, 2);
            beside(r, dimension, 3);
        }
        return r;
    }

    private Path folder(String dimension, int folder) {
        return world.resolve(dimension).resolve(Names.CHUNK_FOLDERS.get(folder - 1));
    }

    private FileChannel open(String dimension, int folder, int x, int z) throws IOException {
        Path file = folder(dimension, folder).resolve(Names.regionName(x, z));
        try {
            // Never waits for what only looks like a file.
            if (Files.exists(file) && !Files.isRegularFile(file)) throw new IOException("not a file");
            return FileChannel.open(file, StandardOpenOption.READ);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private byte land(Regions.Chunk ch, Region r, int i) throws IOException {
        Map<String, Object> m = Nbt.read(unpack(ch), Quiet::landEntry);
        // Before 1.18 it was one level down: land that old has another shape now.
        if (!(m.get("InhabitedTime") instanceof Long time)) return STAYS_WITH_LAND;
        if (time >= QuietLand.SPENT_TICKS) {
            spent.incrementAndGet();
            return STAYS_WITH_LAND;
        }
        // Finished before 1.18, and called unfinished only until the game has added what is below it.
        if (m.get("below_zero_retrogen") != null || m.get("retrogen") != null) return STAYS_WITH_LAND;
        Object status = m.get("status") != null ? m.get("status") : m.get("Status");
        if (!(status instanceof String s)) return STAYS_WITH_LAND;
        // Not finished: nobody was ever there.
        if (!s.equals("full") && !s.equals("minecraft:full")) return MAY_GO;
        if (m.get("block_entities") instanceof List<?> all) for (Object o : all) if (!naturalBlock(o)) return STAYS_WITH_LAND;
        r.ground()[i] = ground(m);
        // Land whose shape is not known can't be compared with what the seed makes.
        return r.ground()[i] == QuietLand.NO_GROUND ? STAYS_WITH_LAND : MAY_GO;
    }

    private static boolean landEntry(String name) {
        return switch (name) {
            case "InhabitedTime", "block_entities", "status", "Status", "Heightmaps", "yPos", "below_zero_retrogen", "retrogen" -> true;
            default -> false;
        };
    }

    /** The lower of two of the game's own maps of heights: one leaves out leaves, the other water. */
    private static long ground(Map<?, ?> m) {
        if (!(m.get("yPos") instanceof Long bottom) || !(m.get("Heightmaps") instanceof Map<?, ?> maps)
                || !(maps.get("MOTION_BLOCKING_NO_LEAVES") instanceof long[] land) || !(maps.get("OCEAN_FLOOR") instanceof long[] floor)) {
            return QuietLand.NO_GROUND;
        }
        long out = 0;
        for (int c = 0; c < QuietLand.COLUMNS.length; c++) {
            int at = QuietLand.COLUMNS[c][1] * 16 + QuietLand.COLUMNS[c][0];
            int height = Math.min(number(land, at), number(floor, at));
            if (height < 0) return QuietLand.NO_GROUND;
            out |= (height + bottom * 16 & 0xFFFF) << c * 16;
        }
        return out;
    }

    /** Of 256 numbers, each of as many bits as the dimension's height needs, whole ones to a long. -1 when it isn't that. */
    private static int number(long[] all, int at) {
        if (all.length == 0) return -1;
        int each = (256 + all.length - 1) / all.length;
        int bits = 64 / each;
        if ((256 + each - 1) / each != all.length || bits > 15) return -1;
        return (int) (all[at / each] >>> at % each * bits & (1L << bits) - 1);
    }

    /** What is in the entities (2) or points of interest (3) of the chunks that may go. */
    private void beside(Region r, String dimension, int folder) throws IOException {
        try (FileChannel c = open(dimension, folder, r.x(), r.z())) {
            Regions.Slot[] table = c == null ? new Regions.Slot[1024] : Regions.table(c);
            for (int i = 0; i < 1024; i++) {
                if (r.state()[i] != MAY_GO || table != null && table[i] == null) continue;
                if (stop.getAsBoolean()) throw new Stopped();
                boolean stays = true;
                try {
                    Regions.Chunk ch = table == null ? null : Regions.read(c, folder(dimension, folder), new Pack.ChunkKey(folder, dimension, r.x(), r.z(), i));
                    if (ch != null) {
                        r.bytes()[i] += ch.data().length;
                        Map<String, Object> m = Nbt.read(unpack(ch), n -> n.equals(folder == 2 ? "Entities" : "Sections"));
                        stays = folder == 2 ? m.get("Entities") instanceof List<?> all && anyLeft(all) : made(m.get("Sections"));
                    }
                } catch (IOException | RuntimeException e) {
                    // Can't be read now: it stays.
                }
                if (stays) r.state()[i] = STAYS_WITH_LAND;
            }
        }
    }

    private static byte[] unpack(Regions.Chunk ch) throws IOException {
        InputStream raw = new ByteArrayInputStream(ch.data());
        try (InputStream in = switch (ch.compression() & ~Pack.EXTERNAL) {
            case 1 -> new GZIPInputStream(raw);
            case 2 -> new InflaterInputStream(raw);
            case 3 -> raw;
            default -> throw new IOException("a compression we don't know");
        }) {
            byte[] b = in.readNBytes(MAX_CHUNK + 1);
            if (b.length > MAX_CHUNK) throw new IOException("a chunk too large");
            return b;
        }
    }

    // What players leave.

    /** The game's own names without their namespace; others whole, so that they match nothing of ours. */
    private static String id(Map<?, ?> m) {
        String id = m.get("id") instanceof String s ? s.toLowerCase(Locale.ROOT) : "";
        return id.startsWith("minecraft:") ? id.substring(10) : id.contains(":") ? id : "?" + id;
    }

    static boolean naturalBlock(Object o) {
        if (!(o instanceof Map<?, ?> m)) return false;
        String id = id(m);
        if (m.get("CustomName") != null) return false;
        // The game's own chests keep this until somebody opens them.
        if (m.get("LootTable") instanceof String) return true;
        if (NATURAL.contains(id)) return true;
        // Of a skeleton or a dragon, not of somebody.
        if (id.equals("skull")) return m.get("profile") == null && m.get("SkullOwner") == null;
        return NATURAL_EMPTY.contains(id) && !(m.get("Items") instanceof List<?> l && !l.isEmpty()) && m.get("Book") == null && m.get("item") == null;
    }

    private static boolean anyLeft(List<?> entities) {
        int things = 0;
        for (Object o : entities) {
            if (left(o)) return true;
            if (o instanceof Map<?, ?> m && id(m).equals("item") && ++things >= PILE) return true;
        }
        return false;
    }

    static boolean left(Object o) {
        if (!(o instanceof Map<?, ?> m)) return true;
        if (m.get("CustomName") != null || m.get("Owner") != null || m.get("OwnerUUID") != null || m.get("leash") != null || m.get("Leash") != null) return true;
        if (m.get("Tame") instanceof Long t && t != 0) return true;
        if (m.get("PlayerCreated") instanceof Long c && c != 0) return true;
        if (m.get("Trusted") instanceof List<?> l && !l.isEmpty()) return true;
        if (m.get("Passengers") instanceof List<?> l && !l.isEmpty()) {
            if (l.stream().anyMatch(Quiet::left)) return true;
        } else if (m.get("Saddle") instanceof Long s && s != 0 || m.get("SaddleItem") != null
                || m.get("equipment") instanceof Map<?, ?> e && (e.get("saddle") != null || e.get("body") != null)) {
            // The game saddles some itself, for a piglin that rides them.
            return true;
        }
        String id = id(m);
        if (id.equals("item")) return m.get("Thrower") != null;
        if (id.endsWith("_minecart")) return !(m.get("LootTable") instanceof String) && !id.equals("spawner_minecart");
        return LEFT.contains(id) || id.endsWith("boat") || id.endsWith("raft");
    }

    private static boolean made(Object sections) {
        if (!(sections instanceof Map<?, ?> all)) return false;
        for (Object s : all.values()) {
            if (!(s instanceof Map<?, ?> m) || !(m.get("Records") instanceof List<?> records)) continue;
            for (Object r : records) if (r instanceof Map<?, ?> one && one.get("type") instanceof String t && MADE.contains(t)) return true;
        }
        return false;
    }

    // Where players are.

    /**
     * The world's spawn, and where each player was, sleeps and died: in every dimension, whichever it was.
     * A file that can't be read fails the whole: what it would say to keep is not known.
     */
    private void places(List<Place> out) throws IOException {
        if (!(Nbt.read(unpack(file(world.resolve("level.dat"))), "Data"::equals).get("Data") instanceof Map<?, ?> data)) {
            throw new IOException("no world");
        }
        spots(data, "SpawnX", "SpawnZ", CENTRE, out);
        if (data.get("spawn") instanceof Map<?, ?> s) spot(s.get("pos"), CENTRE, out);
        if (data.get("Player") instanceof Map<?, ?> p) player(p, out);
        int players = 0;
        for (String folder : List.of("playerdata", "players/data")) {
            Path dir = world.resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            try (DirectoryStream<Path> d = Files.newDirectoryStream(dir, "*.dat")) {
                for (Path p : d) {
                    // The game's own copies of files it could not read, or was still writing, lie beside them.
                    if (!PLAYER_FILE.matcher(p.getFileName().toString()).matches()) continue;
                    if (++players > MAX_PLAYERS) throw new IOException("too many players");
                    try {
                        // Empty after a crash: the game knows nothing of them either.
                        if (Files.size(p) == 0) continue;
                        player(Nbt.read(unpack(file(p)), Quiet::playerEntry), out);
                    } catch (NoSuchFileException e) {
                        // Being written: the game knows where a player of now is.
                    }
                }
            }
        }
    }

    private static final Pattern PLAYER_FILE = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.dat");

    private static boolean playerEntry(String name) {
        return switch (name) {
            case "Pos", "SpawnX", "SpawnZ", "respawn", "LastDeathLocation" -> true;
            default -> false;
        };
    }

    private static Regions.Chunk file(Path p) throws IOException {
        try (InputStream in = Files.newInputStream(p)) {
            return new Regions.Chunk(1, 0, in.readNBytes(MAX_CHUNK));
        }
    }

    private static void player(Map<?, ?> p, List<Place> out) {
        spot(p.get("Pos"), PLAYER, out);
        spots(p, "SpawnX", "SpawnZ", PLAYER, out);
        for (String name : List.of("respawn", "LastDeathLocation")) if (p.get(name) instanceof Map<?, ?> m) spot(m.get("pos"), PLAYER, out);
    }

    private static void spots(Map<?, ?> m, String x, String z, int radius, List<Place> out) {
        if (m.get(x) instanceof Long a && m.get(z) instanceof Long b) out.add(new Place((int) (a >> 4), (int) (b >> 4), radius));
    }

    /** x, y, z as the game writes them: numbers in a list, or an array. */
    private static void spot(Object pos, int radius, List<Place> out) {
        if (pos instanceof int[] a && a.length == 3) {
            out.add(new Place(a[0] >> 4, a[2] >> 4, radius));
        } else if (pos instanceof List<?> l && l.size() == 3 && l.get(0) instanceof Number a && l.get(2) instanceof Number b) {
            out.add(new Place((int) Math.floor(a.doubleValue()) >> 4, (int) Math.floor(b.doubleValue()) >> 4, radius));
        }
    }

    // What stays because of what is near it.

    private static void settle(List<Region> regions, List<Place> keep, boolean counted) {
        Map<Long, Region> at = new HashMap<>();
        for (Region r : regions) at.put(key(r.x(), r.z()), r);
        for (Place p : keep) stay(at, p.x(), p.z(), p.radius());
        for (Region r : regions) {
            for (int i = 0; i < 1024; i++) {
                if (r.state()[i] == STAYS_WITH_LAND) stay(at, r.x() * 32 + (i & 31), r.z() * 32 + (i >> 5), QuietLand.MARGIN);
            }
        }
        for (Region r : regions) {
            for (int i = 0; i < 1024; i++) {
                byte s = r.state()[i];
                if (s == STAYS_WITH_LAND) r.state()[i] = QuietLand.STAYS;
                else if (s == MAY_GO) r.state()[i] = counted ? QuietLand.GOES : QuietLand.STAYS;
            }
        }
    }

    private static void stay(Map<Long, Region> at, int x, int z, int radius) {
        for (int cz = z - radius; cz <= z + radius; cz++) {
            for (int cx = x - radius; cx <= x + radius; cx++) {
                Region r = at.get(key(cx >> 5, cz >> 5));
                int i = (cz & 31) * 32 + (cx & 31);
                if (r != null && r.state()[i] == MAY_GO) r.state()[i] = QuietLand.STAYS;
            }
        }
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    /** See {@link QuietLand#stamps}. */
    static int[] stamps(Path dimension, int x, int z) throws IOException {
        int[] out = new int[1024];
        for (int f = 0; f < 3; f++) {
            Path file = dimension.resolve(Names.CHUNK_FOLDERS.get(f)).resolve(Names.regionName(x, z));
            if (Files.exists(file) && !Files.isRegularFile(file)) throw new IOException("not a file");
            try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ)) {
                Regions.Slot[] table = Regions.table(c);
                if (table == null) throw new Regions.Torn("a region file being made");
                for (int i = 0; i < 1024; i++) {
                    // Only where there is land; and then never 0.
                    if (f == 0) out[i] = table[i] == null ? 0 : table[i].hashCode() | 1;
                    else if (out[i] != 0) out[i] = (out[i] * 31 + (table[i] == null ? 0 : table[i].hashCode())) | 1;
                }
            } catch (NoSuchFileException e) {
                if (f == 0) return out;
            }
        }
        return out;
    }
}
