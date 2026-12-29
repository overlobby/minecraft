package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.fake.FakePop;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When only the host can make it go on, and when it only looks like that. */
class StoppedTest extends WholeCore {
    @BeforeEach
    void noWaiting() {
        timeRuns(5);
    }

    /** The key was copied to another computer, and both are online. */
    @Test
    void aCopyOfTheKeyDoesNotStartAFight() throws Exception {
        net("fra", "lon");
        net.sharedBefore();
        Overlobby here = open();
        await(here, 10, "open", WholeCore::shared);
        SSLSocket player = join(net.pops.get(0));
        Socket server = joined.take();
        Files.createDirectories(folder.resolve("home2"));
        Files.copy(folder.resolve("home/identity"), folder.resolve("home2/identity"));
        // Past the time in which it could be an older connection of our own.
        Thread.sleep(2_100);
        Overlobby there = net.core(folder.resolve("home2"));
        there.open(game.getLocalPort());
        await(here, 5, "told so", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.OPEN_ELSEWHERE);
        await(there, 5, "open there", WholeCore::shared);
        int before = connections();
        // 15 seconds, more than the first wait ever was.
        Thread.sleep(3_000);
        assertEquals(before, connections());
        assertEquals(Problem.OPEN_ELSEWHERE, here.state().problem());
        assertTrue(shared(there.state()));
        write(player, "still here");
        assertEquals("still here", read(server, 10), "who is on stays");
        // Whoever presses last has it.
        here.open(game.getLocalPort());
        await(here, 5, "open again", WholeCore::shared);
        await(there, 5, "told so", s -> s.problem() == Problem.OPEN_ELSEWHERE);
    }

    private int connections() {
        return net.pops.stream().mapToInt(p -> p.connections.get()).sum();
    }

    @Test
    void comingBackAfterACutLineIsNotAnotherComputer() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        List<State> seen = new ArrayList<>();
        o.onChange(s -> {
            synchronized (seen) {
                seen.add(s);
            }
        });
        FakePop p = net.pops.get(0);
        FakePop.Control first = p.last();
        // The location still has the old one when the new one comes, and ends it as replaced.
        first.mute = true;
        until(5, "connected again", () -> p.last() != first && p.last().state == 1);
        // An attempt of ours from before arrives late and takes the place of the good one.
        FakePop.Control second = p.last();
        second.replaced();
        until(5, "connected once more", () -> !p.controls.isEmpty() && p.last() != second && p.last().state == 1);
        await(o, 5, "open", s -> s.phase() == Phase.OPEN);
        synchronized (seen) {
            assertTrue(seen.stream().noneMatch(s -> s.problem() == Problem.OPEN_ELSEWHERE), seen.toString());
        }
    }

    @Test
    void aKeyNobodyOwnsIsLeftAlone() throws Exception {
        net("fra", "lon");
        two();
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", WholeCore::withBackup);
        Path saved = folder.resolve("home/state.properties");
        until(5, "saved", () -> Files.exists(saved) && Files.readString(saved).contains("address=" + ADDRESS));
        SSLSocket player = join(net.pops.get(0));
        Socket server = joined.take();

        // Removed on the website.
        net.api.status = "none";
        net.api.address = null;
        for (FakePop p : net.pops) {
            p.knownKeys = Set.of();
            p.last().send(0x0c, new byte[] {4});
        }
        State s = await(o, 10, "asked", x -> x.phase() == Phase.SIGN_IN);
        assertEquals("", s.address());
        until(5, "forgotten", () -> !Files.readString(saved).contains(ADDRESS));
        write(player, "still here");
        assertEquals("still here", read(server, 10), "who is on stays");
        int before = connections();
        int calls = net.api.calls.size();
        Thread.sleep(3_000);
        assertEquals(before, connections());
        assertEquals(calls, net.api.calls.size(), "nor is the API asked for ever");

        // The next start knows of nothing to connect for, and a press that gets no guest changes nothing.
        o.close();
        net.api.failGuest = "403 sign_in_required";
        o = open();
        await(o, 10, "asked", x -> x.phase() == Phase.SIGN_IN);
        o.closeGame();
        await(o, 5, "closed", x -> x.phase() == Phase.CLOSED);
        assertEquals(before, connections());
        // Pressed again.
        net.api.failGuest = null;
        net.pops.forEach(p -> p.knownKeys = null);
        o.open(game.getLocalPort());
        await(o, 10, "open", WholeCore::withBackup);
    }

    @Test
    void anEndedGuestIsLeftAloneUntilSignedIn() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        net.api.status = "ended";
        FakePop p = net.pops.get(0);
        p.games = FakePop.games(1, ADDRESS, 3, 0);
        p.last().send(0x08, p.games);
        assertEquals(1, p.frame(0x0c).body()[0], "said goodbye");
        State s = await(o, 5, "ended", x -> x.phase() == Phase.SIGN_IN);
        assertEquals(ADDRESS, s.address(), "which one ended");
        int before = connections();
        Thread.sleep(3_000);
        assertEquals(before, connections());
        assertFalse(net.api.calls.contains("POST /link"), "the link is only for who asks");
        CompletableFuture<URI> link = new CompletableFuture<>();
        o.signIn(link::complete);
        link.get(5, TimeUnit.SECONDS);
        assertEquals(1, net.api.calls.stream().filter(c -> c.equals("POST /link")).count());
        assertFalse(o.state().toString().contains("#abc"));
        net.api.status = "account";
        net.api.account = "Alex";
        p.games = FakePop.games(1, ADDRESS, 1, 0);
        await(o, 10, "open", x -> x.phase() == Phase.OPEN && x.account().equals("Alex"));
    }

    /** The account has the game, and the website took it from the locations. */
    @Test
    void aPausedGameSaysSo() throws Exception {
        net("fra");
        net.sharedBefore();
        net.api.status = "account";
        net.api.account = "Alex";
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        FakePop p = net.pops.get(0);
        net.api.paused = true;
        p.games = new byte[] {0};
        p.last().send(0x08, p.games);
        State s = await(o, 15, "paused", x -> x.problem() == Problem.PAUSED);
        assertEquals(ADDRESS, s.address());
        p.games = FakePop.games(1, ADDRESS, 1, 0);
        p.last().send(0x08, p.games);
        await(o, 5, "on again", x -> x.phase() == Phase.OPEN);

        // Nobody asks the API again, and the line is cut.
        List<State> seen = new ArrayList<>();
        o.onChange(x -> {
            synchronized (seen) {
                seen.add(x);
            }
        });
        FakePop.Control first = p.last();
        first.mute = true;
        until(5, "connected again", () -> p.last() != first && p.last().state == 1);
        await(o, 5, "open", x -> x.phase() == Phase.OPEN);
        synchronized (seen) {
            assertTrue(seen.stream().noneMatch(x -> x.problem() == Problem.PAUSED), seen.toString());
        }
    }

    @Test
    void aDeletedGameIsNotAReasonToSignIn() throws Exception {
        net("fra");
        net.sharedBefore();
        net.api.status = "account";
        net.api.account = "Alex";
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        FakePop p = net.pops.get(0);
        net.api.address = null;
        p.games = new byte[] {0};
        p.last().send(0x08, p.games);
        State s = await(o, 15, "deleted", x -> x.problem() == Problem.DELETED);
        assertEquals("", s.address());
        assertFalse(net.api.calls.contains("POST /guest"), "no new address without being asked");
        // Pressed again, and the account is full.
        net.api.failGuest = "403 limit_reached";
        o.open(game.getLocalPort());
        await(o, 10, "full", x -> x.problem() == Problem.NO_ROOM);
        net.api.failGuest = null;
        p.games = FakePop.games(1, ADDRESS, 1, 0);
        o.open(game.getLocalPort());
        await(o, 10, "a new game", x -> x.phase() == Phase.OPEN);
    }

    @Test
    void nothingRunsAfterWaitingForTheEnd() throws Exception {
        net("fra", "lon");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", WholeCore::shared);
        o.close();
        o.awaitClosed(3_000);
        assertTrue(threads().isEmpty(), threads().toString());
    }
}
