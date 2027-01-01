package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.fake.FakePop;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Players who log in over the control connection and play over a plain one (PROTOCOL 3.1). */
class JoinTest extends WholeCore {
    private Overlobby core;
    private FakePop pop;

    private void share() throws Exception {
        net("fra");
        net.sharedBefore();
        core = open();
        await(core, 10, "open", s -> s.phase() == Phase.OPEN);
        pop = net.pops.get(0);
        until(5, "told", () -> pop.last().state == 1);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        new Random(n).nextBytes(b);
        return b;
    }

    private static byte[] take(Socket s, int n) throws IOException {
        s.setSoTimeout(10_000);
        byte[] b = new byte[n];
        new DataInputStream(s.getInputStream()).readFully(b);
        return b;
    }

    private static void silent(Socket s, int ms) throws IOException {
        s.setSoTimeout(ms);
        assertThrows(SocketTimeoutException.class, () -> s.getInputStream().read());
    }

    private static void over(Socket s) throws IOException {
        s.setSoTimeout(10_000);
        try {
            assertEquals(-1, s.getInputStream().read());
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (IOException e) {
            // Reset: it had not read everything.
        }
    }

    private Socket plain(FakePop.Login l) throws Exception {
        return l.plain.get(10, TimeUnit.SECONDS);
    }

    private Socket server() throws Exception {
        Socket s = joined.poll(10, TimeUnit.SECONDS);
        assertTrue(s != null, "nobody came to the game");
        return s;
    }

    /** @return the game's side and the location's, after a login */
    private Socket[] playing() throws Exception {
        FakePop.Login l = pop.last().join(1);
        Socket plain = plain(l);
        l.send(bytes("last"), true);
        Socket server = server();
        assertEquals("last", read(server, 4));
        write(server, "answer");
        assertEquals("answer", read(plain, 6));
        return new Socket[] {server, plain};
    }

    @Test
    void theLoginGoesOverTheControlConnectionAndTheRestOverThePlainOne() throws Exception {
        share();
        assertEquals(6, pop.last().flags, "takes JOIN and COME, and doesn't ask who comes");
        FakePop.Login l = pop.last().join(1);
        byte[] hello = random(4_078);
        byte[] more = random(1_000);
        l.send(hello, false);
        l.send(more, false);
        l.send(new byte[0], false);
        Socket server = server();
        assertTrue(core.player((InetSocketAddress) server.getRemoteSocketAddress()).isEmpty());
        assertArrayEquals(hello, take(server, hello.length));
        assertArrayEquals(more, take(server, more.length));
        byte[] question = random(10_000);
        server.getOutputStream().write(question);
        until(5, "asked", () -> l.login().length == question.length);
        assertArrayEquals(question, l.login());
        assertTrue(l.parts.stream().allMatch(n -> n <= 4_096), l.parts.toString());

        Socket plain = plain(l);
        l.send(bytes("la"), false);
        l.send(bytes("st"), true);
        assertEquals("last", read(server, 4));
        for (Socket[] way : new Socket[][] {{server, plain}, {plain, server}}) {
            byte[] data = random(20 << 20);
            CompletableFuture<Void> wrote = CompletableFuture.runAsync(() -> {
                try {
                    way[0].getOutputStream().write(data);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            // A side that does not read stops the other.
            Thread.sleep(300);
            assertFalse(wrote.isDone());
            assertArrayEquals(data, take(way[1], data.length));
            wrote.get(5, TimeUnit.SECONDS);
        }
        assertEquals(question.length, l.login().length, "nothing in LOGIN after the last");
        assertEquals(0, l.ends.get() + l.failed + pop.badProofs.get());
        plain.close();
        over(server);
    }

    @Test
    void aServerLearnsWhoJoins() throws Exception {
        net("fra");
        net.sharedBefore();
        net.kind = Overlobby.Kind.SERVER;
        core = open();
        await(core, 10, "open", s -> s.phase() == Phase.OPEN);
        pop = net.pops.get(0);
        until(5, "told", () -> pop.last().state == 1);
        assertEquals(7, pop.last().flags);
        FakePop.Login l = pop.last().join(1);
        InetSocketAddress seen = (InetSocketAddress) server().getRemoteSocketAddress();
        assertEquals("198.51.100.7:5000", core.player(seen).map(a -> a.getAddress().getHostAddress() + ":" + a.getPort()).orElse(""));
        l.end();
        until(5, "forgotten", () -> core.player(seen).isEmpty());
    }

    /** Before its answer the game would take them for bytes that nobody encrypted. */
    @Test
    void nothingFromThePlainConnectionReachesTheGameBeforeItAnswered() throws Exception {
        share();
        for (int i = 0; i < 10; i++) {
            FakePop.Login l = pop.last().join(1);
            Socket plain = plain(l);
            write(plain, "early");
            Socket server = server();
            // Not an answer to the last bytes.
            write(server, "x");
            until(5, "said", () -> l.login().length == 1);
            l.send(bytes("last"), true);
            assertEquals("last", read(server, 4));
            silent(server, 100);
            write(server, "answer");
            assertEquals("early", read(server, 5));
            assertEquals("answer", read(plain, 6));
            plain.close();
            over(server);
        }
    }

    /** As at a door that waits for the host: the game says nothing for long, and must hear of it. */
    @Test
    void whoLeavesBeforeTheGameAnsweredIsGoneAtOnce() throws Exception {
        share();
        for (boolean reset : new boolean[] {false, true}) {
            FakePop.Login l = pop.last().join(1);
            Socket plain = plain(l);
            l.send(bytes("last"), true);
            Socket server = server();
            assertEquals("last", read(server, 4));
            silent(server, 100);
            if (reset) plain.setSoLinger(true, 0);
            plain.close();
            over(server);
            assertEquals(0, l.ends.get(), "the login was over");
        }
    }

    /** It is not encrypted, and the player could not read it any more. */
    @Test
    void whatTheGameSaysJustBeforeTheLastBytesStaysInTheLoginAndEndsIt() throws Exception {
        share();
        Field f = core.getClass().getDeclaredField("loop");
        f.setAccessible(true);
        Loop loop = (Loop) f.get(core);
        for (int i = 0; i < 10; i++) {
            FakePop.Login l = pop.last().join(1);
            Socket plain = plain(l);
            Socket server = server();
            l.send(bytes("hello"), false);
            assertEquals("hello", read(server, 5));
            // Both are there when the mod looks again, the last bytes first.
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch go = new CountDownLatch(1);
            loop.execute(() -> {
                busy.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            busy.await();
            l.send(bytes("last"), true);
            Thread.sleep(50);
            write(server, "you are banned");
            Thread.sleep(20);
            go.countDown();
            until(5, "ended", () -> l.ends.get() == 1);
            assertEquals("you are banned", new String(l.login(), StandardCharsets.UTF_8));
            assertEquals(Joining.SPOKE_LATE, l.why);
            over(server);
            over(plain);
        }
    }

    @Test
    void aLoginThatIsNotFinishedInTimeEnds() throws Exception {
        timeRuns(10);
        share();
        FakePop.Login l = pop.last().join(1);
        Socket plain = plain(l);
        l.send(bytes("hello"), false);
        Socket server = server();
        assertEquals("hello", read(server, 5));
        silent(server, 1_000);
        over(server);
        over(plain);
        until(5, "said so", () -> l.ends.get() == 1);

        // The game never answers: nobody would see the player leave.
        FakePop.Login mute = pop.last().join(1);
        plain = plain(mute);
        mute.send(bytes("last"), true);
        server = server();
        assertEquals("last", read(server, 4));
        over(server);
        over(plain);
        assertEquals(0, mute.ends.get(), "the login was over");
        assertEquals(6, pop.last().flags);
    }

    @Test
    void afterThreePlainConnectionsThatFailItTakesNoMoreJoins() throws Exception {
        share();
        FakePop.Control c = pop.last();
        // Connections there are go on; new ones are refused.
        pop.stopListening();
        for (int i = 1; i <= 3; i++) {
            assertEquals(6, c.flags, "after " + (i - 1));
            FakePop.Login l = c.join(1);
            until(5, "said so", () -> l.ends.get() == 1);
            assertEquals(0, l.failed);
            over(server());
        }
        until(5, "told", () -> c.flags == 4);
        assertEquals(1, c.state);
        pop.listen();
        pop.dropAll();
        until(20, "tries again", () -> pop.controls.stream().anyMatch(n -> n != c && n.state == 1 && n.flags == 6));
    }

    /** Only three in a row say that something lets none through. */
    @Test
    void aPlainConnectionThatWorksForgivesTheOnesBefore() throws Exception {
        share();
        FakePop.Control c = pop.last();
        for (int round = 0; round < 2; round++) {
            pop.stopListening();
            for (int i = 0; i < 2; i++) {
                FakePop.Login l = c.join(1);
                until(5, "said so", () -> l.ends.get() == 1);
                over(server());
            }
            pop.listen();
            playing();
        }
        assertEquals(6, c.flags);
    }

    /** As Forge does before it lets anyone in whom the game doesn't ask to encrypt: whoever has the host's name. */
    @Test
    void aGameMaySayMuchBeforeThePlayerEncrypts() throws Exception {
        share();
        FakePop.Login l = pop.last().join(1);
        Socket plain = plain(l);
        l.send(bytes("hello"), false);
        Socket server = server();
        assertEquals("hello", read(server, 5));
        byte[] registries = random(300_000);
        server.getOutputStream().write(registries);
        until(5, "all of it", () -> l.ends.get() > 0 || l.login().length == registries.length);
        assertArrayEquals(registries, l.login());
        l.send(bytes("last"), true);
        assertEquals("last", read(server, 4));
        write(server, "answer");
        assertEquals("answer", read(plain, 6));
    }

    @Test
    void aLoginHasItsLimits() throws Exception {
        share();
        FakePop.Login in = pop.last().join(1);
        Socket plain = plain(in);
        for (int i = 0; i < 8; i++) in.send(new byte[4_000], false);
        in.send(new byte[768], false);
        Socket server = server();
        take(server, 32 * 1024);
        assertEquals(0, in.ends.get());
        in.send(new byte[1], false);
        until(5, "too much came", () -> in.ends.get() == 1);
        over(server);
        over(plain);

        assertEquals(Joining.TOO_MUCH, in.why);

        FakePop.Login out = pop.last().join(1);
        plain = plain(out);
        server = server();
        server.getOutputStream().write(new byte[1024 * 1024]);
        until(5, "all of it", () -> out.login().length == 1024 * 1024);
        assertEquals(0, out.ends.get());
        server.getOutputStream().write(1);
        until(5, "too much went", () -> out.ends.get() == 1);
        assertEquals(1024 * 1024, out.login().length);
        assertEquals(Joining.TOO_MUCH, out.why);
        over(server);
        over(plain);
    }

    @Test
    void aHalfCloseIsPassedOnBothWays() throws Exception {
        share();
        Socket[] both = playing();
        Socket server = both[0];
        Socket plain = both[1];
        write(plain, "bye");
        plain.shutdownOutput();
        assertEquals("bye", read(server, 3));
        assertEquals(-1, server.getInputStream().read());
        write(server, "goodbye to you");
        assertEquals("goodbye to you", read(plain, 14));
        server.close();
        assertEquals(-1, plain.getInputStream().read());

        both = playing();
        server = both[0];
        plain = both[1];
        write(server, "you are banned");
        server.shutdownOutput();
        assertEquals("you are banned", read(plain, 14));
        assertEquals(-1, plain.getInputStream().read());
        write(plain, "oh");
        assertEquals("oh", read(server, 2));
        plain.close();
        assertEquals(-1, server.getInputStream().read());
    }

    @Test
    void eitherSideCanEndALogin() throws Exception {
        share();
        FakePop.Login l = pop.last().join(1);
        Socket plain = plain(l);
        Socket server = server();
        write(server, "you are banned");
        server.close();
        until(5, "ended by the game", () -> l.ends.get() == 1);
        assertEquals(Joining.GAME_ENDED, l.why);
        assertEquals("you are banned", new String(l.login(), StandardCharsets.UTF_8), "before the end");
        over(plain);

        FakePop.Login left = pop.last().join(1);
        plain = plain(left);
        server = server();
        left.end();
        over(server);
        over(plain);
        assertEquals(0, left.ends.get(), "not answered");

        // One who plays outlives the control connection, one who logs in doesn't.
        Socket[] both = playing();
        FakePop.Login l3 = pop.last().join(1);
        plain = plain(l3);
        server = server();
        pop.last().replaced();
        over(server);
        over(plain);
        write(both[1], "still here");
        assertEquals("still here", read(both[0], 10));
    }

    @Test
    void whoCannotGetInIsAnsweredAsToOpen() throws Exception {
        share();
        FakePop.Login other = pop.last().join(2);
        until(5, "a game that is not ours", () -> other.failed == 3);
        stopGame();
        FakePop.Login gone = pop.last().join(1);
        until(5, "the world is gone", () -> gone.failed == 1);
        core.closeGame();
        until(5, "told", () -> pop.last().state == 0);
        FakePop.Login closed = pop.last().join(1);
        until(5, "closed", () -> closed.failed == 1);
        for (FakePop.Login l : List.of(other, gone, closed)) assertEquals(0, l.ends.get());
        assertEquals(6, pop.last().flags);
    }

    /** One that knows nothing of JOIN sends OPEN, whatever STATE says. */
    @Test
    void anOlderLocationNoticesNothing() throws Exception {
        share();
        try (Socket player = join(pop)) {
            Socket server = server();
            write(player, "hello");
            assertEquals("hello", read(server, 5));
            write(server, "hi");
            assertEquals("hi", read(player, 2));
        }
        // Unknown types and ids are ignored.
        int before = pop.connections.get();
        pop.last().send(0x15, new byte[40]);
        pop.last().send(0x13, new byte[40]);
        pop.last().send(0x14, new byte[16]);
        Socket[] both = playing();
        assertEquals(before + 1, pop.connections.get());
        both[1].close();
        assertTrue(pop.frames.stream().noneMatch(f -> f.type() == 0x13 || f.type() == 0x14));
    }

    /** By the port the game sees, before the end or right after it, and never a sentence. */
    @Test
    void theLocationHearsWhyTheGamePartedWithSomebody() throws Exception {
        share();
        String name = "multiplayer.disconnect.incompatible";
        for (String text : List.of(name, "Go away, Ben")) {
            FakePop.Login l = pop.last().join(1);
            Socket plain = plain(l);
            Socket server = server();
            InetSocketAddress seen = (InetSocketAddress) server.getRemoteSocketAddress();
            boolean after = text.equals(name);
            if (after) {
                server.close();
                until(5, "over", () -> l.ends.get() == 1);
            }
            int before = (int) pop.frames.stream().filter(f -> f.type() == 0x18).count();
            for (int i = 0; i < 2; i++) core.left(seen, Overlobby.Stage.MODS, text);
            until(5, "told", () -> pop.frames.stream().filter(f -> f.type() == 0x18).count() > before);
            Thread.sleep(100);
            List<FakePop.Frame> told = pop.frames.stream().filter(f -> f.type() == 0x18).toList();
            assertEquals(before + 1, told.size(), "once");
            byte[] body = told.get(before).body();
            String said = after ? name : "";
            assertEquals(16 + 1 + 1 + said.length(), body.length);
            assertEquals(3, body[16]);
            assertEquals(said, new String(body, 18, body[17], StandardCharsets.UTF_8));
            server.close();
            over(plain);
        }
        // Nobody of ours.
        core.left(new InetSocketAddress("127.0.0.1", 9), Overlobby.Stage.MODS, name);
        Thread.sleep(100);
        assertEquals(2, pop.frames.stream().filter(f -> f.type() == 0x18).count());
    }

    /** Only a number, and never so many that they fill the connection. */
    @Test
    void theLocationInUseHearsWhyTheDoorTurnedSomebodyAway() throws Exception {
        share();
        for (int i = 0; i < 1_000; i++) core.turnedAway(Overlobby.TurnedAway.OWN_ACCOUNT);
        until(5, "told", () -> pop.frames.stream().filter(f -> f.type() == 0x15).count() == 10);
        Thread.sleep(200);
        List<FakePop.Frame> told = pop.frames.stream().filter(f -> f.type() == 0x15).toList();
        assertTrue(told.size() <= 20, "at most ten a second: " + told.size());
        assertTrue(told.stream().allMatch(f -> f.body().length == 1 && f.body()[0] == 6));
        assertEquals(1, pop.last().state);
    }

    @Test
    void theFirstLocationHearsThatTheLastGameDidNotClose() throws Exception {
        net("fra");
        net.sharedBefore();
        Files.createDirectories(folder.resolve("home"));
        Files.writeString(folder.resolve("home/running"), folder.toString());
        core = open();
        await(core, 10, "open", s -> s.phase() == Phase.OPEN);
        pop = net.pops.get(0);
        until(5, "told", () -> pop.frames.stream().anyMatch(f -> f.type() == 0x19));
        FakePop.Frame told = pop.frames.stream().filter(f -> f.type() == 0x19).findFirst().get();
        assertEquals(1, told.body().length);
        assertEquals(LastRun.KILLED, told.body()[0]);
    }
}
