package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreTest {
    @TempDir
    Path dir;

    private final List<String> warnings = new ArrayList<>();

    private Store store() {
        return new Store(dir.resolve("home"), new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {
                warnings.add(m);
            }
        });
    }

    @Test
    void theKeyIsMadeOnceAndIsPrivate() throws Exception {
        ExecutorService x = Executors.newFixedThreadPool(8);
        List<Callable<byte[]>> all = new ArrayList<>();
        for (int i = 0; i < 8; i++) all.add(() -> store().identity().publicKey());
        List<Future<byte[]>> keys = x.invokeAll(all);
        x.shutdown();
        for (Future<byte[]> k : keys) assertArrayEquals(keys.get(0).get(), k.get());
        Path key = dir.resolve("home/identity");
        if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(key)));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("home"))));
            // Copied by hand to a new computer, or the folder was made by something else.
            Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
            Files.setPosixFilePermissions(dir.resolve("home"), PosixFilePermissions.fromString("rwxr-xr-x"));
            assertArrayEquals(keys.get(0).get(), store().identity().publicKey());
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(key)));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("home"))));
        }
        try (var files = Files.list(dir.resolve("home"))) {
            assertTrue(files.noneMatch(f -> f.toString().endsWith(".tmp")));
        }
    }

    @Test
    void aGameKilledWhileWritingLeavesTheOldFile() throws Exception {
        byte[] key = store().identity().publicKey();
        Path half = dir.resolve("home/identity.1234.tmp");
        Files.writeString(half, "AAAA");
        assertArrayEquals(key, store().identity().publicKey());
        assertTrue(Files.exists(half), "another game may be writing it");
        Files.setLastModifiedTime(half, FileTime.fromMillis(System.currentTimeMillis() - 7_200_000));
        assertArrayEquals(key, store().identity().publicKey());
        assertFalse(Files.exists(half));
    }

    @Test
    void aGameStartsWhileAnotherWrites() throws Exception {
        byte[] key = store().identity().publicKey();
        ExecutorService x = Executors.newSingleThreadExecutor();
        Future<?> other = x.submit(() -> {
            for (int i = 0; i < 300; i++) store().remember(Store.Remembered.NOTHING);
            return null;
        });
        x.shutdown();
        while (!other.isDone()) assertArrayEquals(key, store().identity().publicKey());
        other.get();
    }

    @Test
    void aDamagedKeyIsKeptAside() throws Exception {
        store().identity();
        Files.writeString(dir.resolve("home/identity"), "not a key");
        byte[] key = store().identity().publicKey();
        assertEquals("not a key", Files.readString(dir.resolve("home/identity.damaged")));
        assertArrayEquals(key, store().identity().publicKey());
        assertEquals(1, warnings.size());
    }

    @Test
    void closingFreesTheLockAndTakesNoOther() throws Exception {
        Store first = store();
        Store.GameLock old = first.lockGame();
        assertNotNull(old);
        first.close();
        assertNull(first.lockGame(), "one that was being taken meanwhile");
        Store.GameLock l = store().lockGame();
        assertNotNull(l);
        old.close();
        assertNull(store().lockGame(), "closing twice frees nothing of others");
        l.close();
    }

    @Test
    void theLockIsForOne() throws Exception {
        Store.GameLock l = store().lockGame();
        assertNotNull(l);
        assertNull(store().lockGame());
        assertNull(store().lockGame());
        l.close();
        l = store().lockGame();
        assertNotNull(l);
        l.close();
    }

    /** The mark stays when a game is killed, and says where its crash reports are. */
    @Test
    void aGameThatDidNotCloseIsNoticedOnce() throws Exception {
        Path mark = dir.resolve("home/running");
        assertEquals(LastRun.CLOSED, lastRun(mark));
        assertEquals(LastRun.CLOSED, lastRun(mark), "the last one closed");
        Path game = Files.createDirectories(dir.resolve("game"));
        Path reports = Files.createDirectories(game.resolve("crash-reports"));
        Path old = Files.writeString(reports.resolve("crash-old-client.txt"), "x\n\tat com.overlobby.mod.Gate.a(Gate.java:1)\n");
        Files.setLastModifiedTime(old, FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        Files.writeString(mark, game.toString());
        assertEquals(LastRun.KILLED, lastRun(mark), "that report is of an earlier game");
        assertEquals(LastRun.CLOSED, lastRun(mark));

        Files.writeString(mark, game.toString());
        String list = "\nA detailed walkthrough of the error, its code path and all known details is as follows:\n\tat com.overlobby.mod.Gate.a(Gate.java:1)\n";
        Path report = reports.resolve("crash-new-client.txt");
        Files.writeString(report, "java.lang.Error: com.overlobby.x\n\tat net.minecraft.A.b(A.java:1)\n" + list);
        assertEquals(LastRun.CRASHED, lastRun(mark));
        Files.writeString(mark, game.toString());
        Files.writeString(report, "java.lang.Error\n\tat net.minecraft.A.handler$zza000$overlobby$closing(A.java:1)\n" + list);
        assertEquals(LastRun.CRASHED_IN_MOD, lastRun(mark));
        Files.delete(report);
        Files.writeString(mark, game.toString());
        Files.writeString(game.resolve("hs_err_pid12.log"), "#");
        assertEquals(LastRun.CRASHED, lastRun(mark));
        // Nonsense in it still means that the game did not close.
        Files.write(mark, new byte[] {0, 1, 2});
        assertEquals(LastRun.KILLED, lastRun(mark));
    }

    @Test
    void aCrashInTheModIsAskedAboutOnce() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        PrivateFiles files = new PrivateFiles(home);
        assertNull(LastRun.newCrash(files), "nothing ran yet");
        Path game = dir.resolve("game");
        Path reports = Files.createDirectories(game.resolve("crash-reports"));
        Files.writeString(home.resolve("running"), game.toString());
        Files.writeString(reports.resolve("crash-1-client.txt"), "java.lang.Error\n\tat net.minecraft.A.b(A.java:1)\n");
        assertNull(LastRun.newCrash(files), "another's");
        Path ours = Files.writeString(reports.resolve("crash-2-client.txt"), "java.lang.Error\n\tat com.overlobby.mod.Gate.a(Gate.java:1)\n");
        assertEquals(ours, LastRun.newCrash(files));
        assertNull(LastRun.newCrash(files), "asked already");
        assertEquals(LastRun.CRASHED_IN_MOD, lastRun(home.resolve("running")), "it is still counted");
    }

    private int lastRun(Path mark) throws Exception {
        Store.GameLock l = store().lockGame();
        assertTrue(Files.exists(mark));
        l.close();
        assertFalse(Files.exists(mark));
        return l.lastRun;
    }

    @Test
    void whatIsRememberedComesBackAndNonsenseDoesNot() throws Exception {
        Store.Remembered r = new Store.Remembered("fra", "a.example.net", List.of(List.of(1, 2), List.of(3)),
                new Tuning(2, 4_000, 60, 1 << 19), new Overlobby.Offer(false, 5L << 30, Set.of("zoomify", "just_zoom")),
                new Overlobby.Pages("https://join.example.net/a", "https://overlobby.com/tunnels/a/discord?post=1", false));
        store().remember(r);
        assertEquals(r, store().remembered());
        Path f = dir.resolve("home/state.properties");
        Files.writeString(f, "last=1,x\n");
        assertEquals(Store.Remembered.NOTHING, store().remembered());
        Files.writeString(f, "site=\\u12\n");
        assertEquals(Store.Remembered.NOTHING, store().remembered());
        Files.write(f, new byte[100_000]);
        assertEquals(Store.Remembered.NOTHING, store().remembered());
        // Out of bounds, unknown and not an id.
        Files.writeString(f, "tuning=9,1,,99999999999,7\nplayer_mods=ok,No Id\n");
        assertEquals(Store.Remembered.NOTHING.tuning(new Tuning(2, 3_000, 200, 2 << 20)).offer(new Overlobby.Offer(true, 20L << 30, Set.of("ok"))),
                store().remembered());
        Files.writeString(f, "invite=http\\://join.example.net/a\ndiscord=https\\://evil.example/tunnels/a\n");
        assertEquals(Store.Remembered.NOTHING, store().remembered());
        Files.writeString(f, "address=evil \\u00a7c\nsite=lon\n");
        assertEquals(Store.Remembered.NOTHING.site("lon"), store().remembered());
    }
}
