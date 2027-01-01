package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/** What the core remembers, shared by all game folders of the user. Every method may wait for the disk. */
final class Store {
    private static final String KEY = "identity";
    private static final String KEY_LOCK = "identity.lock";
    private static final String GAME_LOCK = "game.lock";
    private static final String LIST = "locations.signed";
    private static final String STATE = "state.properties";
    private static final int MAX_STATE = 64 * 1024;
    /**
     * The game locks this program holds, by path. The system counts a lock for the whole program:
     * taking it twice fails with an error, and closing any channel of the file frees it.
     */
    private static final Set<Path> HELD_HERE = new HashSet<>();

    /**
     * @param address of the game, so that a start does not need the API
     * @param last    the locations used last, see {@link Links#linked}
     * @param tuning  as a location said last
     * @param offer   as the API said last
     * @param pages   likewise
     */
    record Remembered(String site, String address, List<List<Integer>> last, Tuning tuning, Overlobby.Offer offer,
            Overlobby.Pages pages) {
        static final Remembered NOTHING = new Remembered("", "", List.of(), Tuning.BUILT_IN, Overlobby.Offer.BUILT_IN,
                Overlobby.Pages.NONE);

        Remembered site(String s) {
            return new Remembered(s, address, last, tuning, offer, pages);
        }

        Remembered address(String a) {
            return new Remembered(site, a, last, tuning, offer, pages);
        }

        Remembered last(List<List<Integer>> l) {
            return new Remembered(site, address, l, tuning, offer, pages);
        }

        Remembered tuning(Tuning t) {
            return new Remembered(site, address, last, t, offer, pages);
        }

        Remembered offer(Overlobby.Offer o) {
            return new Remembered(site, address, last, tuning, o, pages);
        }

        Remembered pages(Overlobby.Pages l) {
            return new Remembered(site, address, last, tuning, offer, l);
        }
    }

    private final PrivateFiles files;
    private final Overlobby.Log log;
    /** Taken through this one. Guarded, like {@link #closed}, by {@link #HELD_HERE}. */
    private final List<GameLock> taken = new ArrayList<>();
    private boolean closed;

    Store(Path folder, Overlobby.Log log) {
        files = new PrivateFiles(folder);
        this.log = log;
    }

    /** The key of this user, made on first use. */
    Keys.Pair identity() throws IOException, GeneralSecurityException {
        files.prepare();
        // Two games started together must not each make a key.
        synchronized (Store.class) {
            try (FileChannel c = lockFile(KEY_LOCK); FileLock ignored = c.lock()) {
                byte[] b = files.read(KEY, 256);
                if (b != null) {
                    PrivateFiles.restrict(files.path(KEY), false);
                    try {
                        return new Keys.Pair(Base64.getDecoder().decode(new String(b, StandardCharsets.US_ASCII).strip()));
                    } catch (IllegalArgumentException | GeneralSecurityException e) {
                        log.warn("The key file is damaged. It is kept as identity.damaged, and a new key is made.");
                        Files.move(files.path(KEY), files.path(KEY + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                Keys.Pair p = Keys.Pair.random();
                files.write(KEY, Base64.getEncoder().encode(p.secret()));
                return p;
            }
        }
    }

    private FileChannel lockFile(String name) throws IOException {
        Path p = files.path(name);
        FileChannel c = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            PrivateFiles.restrict(p, false);
        } catch (IOException | RuntimeException e) {
            Loop.close(c);
            throw e;
        }
        return c;
    }

    /** Held while a game shares. The system frees it if the game is killed. */
    final class GameLock implements AutoCloseable {
        private final FileChannel channel;
        private final Path path;
        /** How the last game that held it ended, one of {@link LastRun}'s. */
        final int lastRun;

        private GameLock(FileChannel channel, Path path, int lastRun) {
            this.channel = channel;
            this.path = path;
            this.lastRun = lastRun;
        }

        @Override
        public void close() {
            synchronized (HELD_HERE) {
                // Closed twice, it must not free what somebody else took meanwhile.
                if (!taken.remove(this)) return;
                LastRun.closed(files);
                Loop.close(channel);
                HELD_HERE.remove(path);
            }
        }
    }

    /** Frees the lock, also one that another thread is taking right now. Nothing is locked afterwards. */
    void close() {
        synchronized (HELD_HERE) {
            closed = true;
            for (GameLock l : List.copyOf(taken)) l.close();
        }
    }

    /** Null if another game shares. */
    GameLock lockGame() throws IOException {
        files.prepare();
        Path path = files.path(GAME_LOCK).toAbsolutePath().normalize();
        synchronized (HELD_HERE) {
            // Opening and closing the file again would drop the lock this program already has.
            if (closed || HELD_HERE.contains(path)) return null;
            FileChannel c = lockFile(GAME_LOCK);
            try {
                if (c.tryLock() != null) {
                    HELD_HERE.add(path);
                    GameLock l = new GameLock(c, path, lastRun());
                    taken.add(l);
                    return l;
                }
            } catch (OverlappingFileLockException e) {
                // The same, under another name of the folder.
            } catch (IOException e) {
                c.close();
                throw e;
            }
            c.close();
            return null;
        }
    }

    private int lastRun() {
        try {
            return LastRun.begin(files, Path.of(""));
        } catch (IOException e) {
            // Only for counting.
            return LastRun.CLOSED;
        }
    }

    /** The newer of the kept list and the one that came with the mod. */
    PopList list(byte[] bundled, List<byte[]> trusted) throws Bytes.Malformed {
        PopList ours = PopList.open(bundled, trusted);
        try {
            byte[] kept = files.read(LIST, PopList.MAX_BYTES);
            if (kept != null) {
                PopList k = PopList.open(kept, trusted);
                if (k.serial() > ours.serial()) return k;
            }
        } catch (IOException | Bytes.Malformed e) {
            log.warn("The kept list of locations can't be used; the one that came with the mod is.");
        }
        return ours;
    }

    void keepList(byte[] signed) throws IOException {
        files.prepare();
        files.write(LIST, signed);
    }

    Remembered remembered() {
        try {
            byte[] b = files.read(STATE, MAX_STATE);
            if (b == null) return Remembered.NOTHING;
            Properties p = new Properties();
            p.load(new StringReader(new String(b, StandardCharsets.UTF_8)));
            List<List<Integer>> last = new ArrayList<>();
            for (String group : p.getProperty("last", "").split(";")) {
                if (group.isBlank()) continue;
                List<Integer> ids = new ArrayList<>();
                for (String id : group.split(",")) ids.add(Integer.parseInt(id.strip()));
                last.add(ids);
            }
            Tuning t = Tuning.BUILT_IN;
            String[] values = p.getProperty("tuning", "").split(",");
            for (int i = 0; i < values.length; i++) if (!values[i].isBlank()) t = t.with(i + 1, Long.parseLong(values[i].strip()));
            Overlobby.Offer o = Overlobby.Offer.BUILT_IN;
            Set<String> mods = Arrays.stream(p.getProperty("player_mods", "").split(","))
                    .filter(m -> Api.MOD_ID.matcher(m).matches()).limit(Api.MAX_PLAYER_MODS).collect(Collectors.toSet());
            o = new Overlobby.Offer(!p.getProperty("free_up_space", "").equals("false"),
                    Long.parseLong(p.getProperty("ultra_world", "" + o.ultraWorld())), mods);
            Overlobby.Pages l = Api.pages(p.getProperty("invite", ""), p.getProperty("discord", ""), !p.getProperty("powered_by", "").equals("false"));
            return new Remembered(Text.clean(p.getProperty("site", ""), 64), Text.address(p.getProperty("address", "")), last, t, o, l);
        } catch (IOException | IllegalArgumentException e) {
            return Remembered.NOTHING;
        }
    }

    void remember(Remembered r) throws IOException {
        Properties p = new Properties();
        p.setProperty("site", r.site);
        p.setProperty("address", r.address);
        p.setProperty("last", r.last.stream()
                .map(g -> g.stream().map(String::valueOf).collect(Collectors.joining(",")))
                .collect(Collectors.joining(";")));
        // By their numbers in SETTINGS.
        Tuning t = r.tuning;
        p.setProperty("tuning", t.links() + "," + t.deadAfterMs() + "," + t.maxPlayers() + "," + t.loginBytes());
        p.setProperty("free_up_space", "" + r.offer.freeUpSpace());
        p.setProperty("ultra_world", "" + r.offer.ultraWorld());
        p.setProperty("player_mods", String.join(",", r.offer.playerMods()));
        p.setProperty("invite", r.pages.invite());
        p.setProperty("discord", r.pages.discord());
        p.setProperty("powered_by", "" + r.pages.poweredBy());
        StringWriter w = new StringWriter();
        p.store(w, null);
        files.prepare();
        files.write(STATE, w.toString().getBytes(StandardCharsets.UTF_8));
    }
}
