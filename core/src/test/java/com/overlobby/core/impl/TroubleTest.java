package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Overlobby.Use;
import com.overlobby.core.fake.Certs;
import com.overlobby.core.fake.FakePop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Sharing a game when something is wrong. */
class TroubleTest extends WholeCore {
    @BeforeEach
    void noWaiting() {
        timeRuns(5);
    }

    @Test
    void whenTheOneInUseFailsTheBackupTakesOver() throws Exception {
        net("fra", "lon", "nyc");
        two();
        net.pops.get(1).pongDelay = 40;
        net.pops.get(2).pongDelay = 80;
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", WholeCore::withBackup);
        until(5, "chosen", () -> net.pops.get(0).last().role == 1);
        long epoch = net.pops.get(0).last().epoch;
        SSLSocket player = join(net.pops.get(1));
        Socket server = joined.take();

        List<State> seen = new ArrayList<>();
        o.onChange(s -> {
            synchronized (seen) {
                seen.add(s);
            }
        });
        net.pops.get(0).close();
        until(8, "moved", () -> net.pops.get(1).last().role == 1);
        assertTrue(net.pops.get(1).last().epoch > epoch);
        write(player, "still here");
        assertEquals("still here", read(server, 10));
        synchronized (seen) {
            assertTrue(seen.stream().noneMatch(s -> s.phase() == Phase.PROBLEM), seen.toString());
        }
    }

    @Test
    void fiveSilentSecondsAreTheEnd() throws Exception {
        timeRuns(2);
        net("fra", "lon");
        two();
        net.pops.get(1).pongDelay = 40;
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", WholeCore::withBackup);
        until(5, "chosen", () -> net.pops.get(0).last().role == 1);
        net.pops.get(0).last().mute = true;
        long start = System.nanoTime();
        until(8, "moved", () -> net.pops.get(1).last().role == 1);
        long ms = (System.nanoTime() - start) / 1_000_000 * 2;
        assertTrue(ms > 3_900 && ms < 6_500, ms + " ms");
    }

    /** Whenever it is closed, the next one in this program gets the lock. */
    @Test
    void closingWhileItStartsLeavesNoLock() throws Exception {
        net("fra");
        net.sharedBefore();
        Store store = new Store(folder.resolve("home"), new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {}
        });
        for (int i = 0; i < 150; i++) {
            Overlobby o = open();
            long until = System.nanoTime() + i * 100_000L;
            while (System.nanoTime() < until) Thread.onSpinWait();
            o.close();
            until(2, "ended all threads", () -> threads().isEmpty());
            Store.GameLock l = store.lockGame();
            assertNotNull(l, "closed after " + i * 100 + " us");
            l.close();
        }
    }

    @Test
    void refusalsAreShownAsWhatTheyAre() throws Exception {
        net("fra", "lon");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", WholeCore::shared);
        for (Object[] c : new Object[][] {{5, Problem.SUSPENDED}, {2, Problem.MOD_TOO_OLD}}) {
            o.closeGame();
            o.close();
            net.pops.forEach(p -> p.refuse = (int) c[0]);
            o = open();
            await(o, 10, "refused " + c[0], s -> s.phase() == Phase.PROBLEM && s.problem() == c[1]);
        }
        o.close();
        net.pops.forEach(p -> p.refuse = 0);
        net.pops.forEach(p -> p.games = FakePop.games(1, ADDRESS, 2, 0));
        o = open();
        await(o, 10, "suspended game", s -> s.problem() == Problem.SUSPENDED);
        byte[] ended = FakePop.games(1, ADDRESS, 3, 0);
        for (FakePop p : net.pops) {
            // For a connection still to come; those of before may be closed by now.
            p.games = ended;
            for (FakePop.Control c : List.copyOf(p.controls)) {
                try {
                    c.send(0x08, ended);
                } catch (IOException e) {
                    // One of before.
                }
            }
        }
        await(o, 10, "ended guest", s -> s.phase() == Phase.SIGN_IN);
    }

    @Test
    void aFullLocationIsLeftForTheNext() throws Exception {
        net("fra", "lon", "nyc");
        two();
        net.pops.get(1).pongDelay = 40;
        net.pops.get(2).pongDelay = 80;
        net.pops.get(0).refuse = 3;
        net.sharedBefore();
        Overlobby o = open();
        State s = await(o, 10, "open", WholeCore::withBackup);
        assertEquals(List.of(Use.NONE, Use.IN_USE, Use.BACKUP), s.locations().stream().map(Overlobby.Location::use).toList());
    }

    @Test
    void aWrongClockIsCalledThat() throws Exception {
        net("fra");
        try (FakePop old = new FakePop(9, "Old", "", net.pops.get(0).udp.getLocalPort(), Certs.server("expired", "localhost", -20, 10))) {
            net.sharedBefore();
            Files.write(folder.resolve("test-list"), net.signedList(6, List.of(old)));
            Files.createDirectories(folder.resolve("home"));
            Files.writeString(folder.resolve("home/state.properties"), "address=" + ADDRESS + "\n");
            net.api.hang = true;
            Overlobby o = open();
            await(o, 20, "wrong clock", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.BAD_CLOCK);
            assertEquals(0, old.auths.size());
        }
    }

    @Test
    void aCertificateForAnotherNameIsNotEnough() throws Exception {
        net("fra");
        try (FakePop other = new FakePop(9, "Other", "", net.pops.get(0).udp.getLocalPort(), Certs.server("other", "other.example.net", -1, 3650))) {
            net.sharedBefore();
            Files.write(folder.resolve("test-list"), net.signedList(6, List.of(other)));
            Overlobby o = open();
            until(10, "tried", () -> other.connections.get() >= 2);
            await(o, 20, "down", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.SERVICE_DOWN);
            assertEquals(0, other.auths.size() + other.controls.size());
        }
        // And the API, with a certificate from nobody we trust.
        System.clearProperty("overlobby.test.trust");
        net.core(folder.resolve("home2")).open(game.getLocalPort());
        until(10, "refused", () -> net.log.stream().anyMatch(l -> l.startsWith("The Overlobby API can't be used now: SSL")));
        assertEquals(1, net.api.calls.stream().filter(c -> c.equals("GET /me")).count(), "only the first core's");
    }

    @Test
    void offlineIsCalledOffline() throws Exception {
        net("fra");
        System.setProperty("overlobby.test.api", "https://no-such-host.invalid/x");
        Overlobby o = open();
        await(o, 15, "offline", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.NO_INTERNET);
    }

    @Test
    void aBrokenApiIsCalledDownAndTriedAgain() throws Exception {
        net("fra");
        net.api.fail = "500 internal";
        Overlobby o = open();
        await(o, 10, "down", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.SERVICE_DOWN);
        CompletableFuture<Boolean> failed = new CompletableFuture<>();
        o.signIn(l -> failed.complete(false), () -> failed.complete(true));
        assertTrue(failed.get(10, TimeUnit.SECONDS), "whoever pressed is told");
        o.close();
        // A token that ran out is replaced without a word.
        net.api.fail = null;
        o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        net.api.tokens.clear();
        CompletableFuture<URI> link = new CompletableFuture<>();
        o.signIn(link::complete);
        link.get(10, TimeUnit.SECONDS);
    }

    @Test
    void nonsenseFromALocationEndsOnlyThatConnection() throws Exception {
        net("fra", "lon");
        two();
        net.sharedBefore();
        byte[] big = new byte[100_000];
        Arrays.fill(big, (byte) 0xff);
        List<byte[]> nonsense = List.of(
                new byte[] {0, 0},
                new byte[] {(byte) 0xff, (byte) 0xff, 1},
                new byte[] {0x10, 0x01, 1},
                new byte[] {0, 1, 1},
                new byte[] {0, 3, 3, 0, 0},
                // Another location's number.
                ByteBuffer.allocate(70).putShort((short) 68).put((byte) 1).put((byte) 1).putShort((short) 77).array(),
                // A one-use key that gives an all-zero secret.
                ByteBuffer.allocate(70).putShort((short) 68).put((byte) 1).put((byte) 1).putShort((short) 1).array(),
                big);
        net.pops.get(1).pongDelay = 40;
        for (byte[] b : nonsense) {
            net.pops.get(0).garbage = b;
            Overlobby o = open();
            await(o, 10, "open through the other", s -> s.phase() == Phase.OPEN);
            until(5, "used the other", () -> inUse() == net.pops.get(1));
            o.close();
            until(3, "ended all threads", () -> threads().isEmpty());
            net.pops.forEach(FakePop::dropAll);
        }
        net.pops.get(0).garbage = null;
        // The same after it was welcome.
        Overlobby o = open();
        await(o, 10, "open", WholeCore::withBackup);
        FakePop p = net.pops.get(0);
        for (byte[] b : List.of(new byte[] {0, 2, 0x08, 5}, new byte[] {0, 4, 0x0a, 1, 2, 3}, new byte[] {0, 0})) {
            FakePop.Control before = p.last();
            before.raw(b);
            // The waits grow while it keeps failing.
            until(15, "connected again", () -> p.last() != before && p.last().state == 1);
        }
        // Types it does not know, and bytes after the fields it knows, are for later versions.
        int before = p.connections.get();
        p.last().send(0x77, new byte[4000]);
        p.last().send(0x05, Arrays.copyOf(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, 100));
        byte[] pong;
        do pong = p.frame(0x06).body(); while (pong[0] != 1);
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, pong);
        assertEquals(before, p.connections.get());
    }

    @Test
    void playersWhoCannotGetInAreAnswered() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        FakePop p = net.pops.get(0);
        p.player(2);
        assertEquals(3, p.frame(0x0b).body()[16], "a game that is not ours");
        stopGame();
        p.player(1);
        assertEquals(1, p.frame(0x0b).body()[16], "the world is gone");
        o.closeGame();
        assertEquals(Phase.CLOSED, await(o, 5, "closed", s -> s.phase() == Phase.CLOSED).phase());
        until(5, "told", () -> p.last().state == 0);
        p.player(1);
        assertEquals(1, p.frame(0x0b).body()[16], "closed");
        assertEquals(ADDRESS, o.state().address(), "the address stays");
        startGame();
        o.open(game.getLocalPort());
        await(o, 5, "open again", s -> s.phase() == Phase.OPEN);
        until(5, "told", () -> p.last().state == 1);
        write(join(p), "hi");
        assertEquals("hi", read(joined.take(), 2));
    }

    @Test
    void aLogOrListenerThatFailsHurtsNobody() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby o = open();
        o.onChange(s -> {
            throw new IllegalStateException("10.1.2.3");
        });
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        OutputStream out = join(net.pops.get(0)).getOutputStream();
        out.write(1);
        assertEquals(1, joined.take().getInputStream().read());
    }
}
