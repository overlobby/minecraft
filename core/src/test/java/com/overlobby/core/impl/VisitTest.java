package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.PlayerSideMods;
import com.overlobby.core.fake.FakePop;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Connecting where players come in as well (PROTOCOL 2.1), and what locations and the API can change (2.2, 6). */
class VisitTest extends WholeCore {
    private Overlobby core;
    private FakePop home;
    private FakePop other;

    @AfterEach
    void forget() {
        PlayerSideMods.alsoThese(Set.of());
    }

    private void share(int times) throws Exception {
        timeRuns(times);
        net("fra", "nyc", "syd");
        net.pops.get(1).pongDelay = 40;
        net.pops.get(2).pongDelay = 80;
        net.sharedBefore();
        core = open();
        await(core, 10, "open", WholeCore::shared);
        home = net.pops.get(0);
        other = net.pops.get(1);
        until(5, "told", () -> !home.controls.isEmpty() && home.last().state == 1 && home.last().role == 1);
    }

    private FakePop.Control visit() throws Exception {
        home.last().come(other.id);
        until(5, "came", () -> !other.visits.isEmpty() && other.visits.get(0).state == 1);
        return other.visits.get(0);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** @return the game's side and the location's */
    private Socket[] login(FakePop.Control c) throws Exception {
        FakePop.Login l = c.join(1);
        Socket plain = l.plain.get(10, TimeUnit.SECONDS);
        l.send(bytes("last"), true);
        Socket server = joined.poll(10, TimeUnit.SECONDS);
        assertEquals("last", read(server, 4));
        write(server, "answer");
        assertEquals("answer", read(plain, 6));
        return new Socket[] {server, plain};
    }

    private static void talk(Socket[] both) throws Exception {
        write(both[0], "ping");
        assertEquals("ping", read(both[1], 4));
        write(both[1], "pong");
        assertEquals("pong", read(both[0], 4));
    }

    @Test
    void theModComesWherePlayersAreAndServesThemThere() throws Exception {
        share(1);
        assertEquals(6, home.last().flags, "takes JOIN and COME");
        assertEquals(1, home.connections.get());
        assertEquals(0, other.connections.get(), "one location while nobody plays");
        FakePop.Control c = visit();
        assertEquals(List.of(3, 2), List.of(c.role, c.flags));
        assertEquals(0, other.controls.size());
        // Asked again meanwhile, and for one that is not in the list, or is linked.
        home.last().come(other.id);
        home.last().come(777);
        home.last().come(home.id);
        Socket[] first = login(c);
        SSLSocket second = c.player(1).get(10, TimeUnit.SECONDS);
        write(second, "hello");
        assertEquals("hello", read(joined.poll(10, TimeUnit.SECONDS), 5));
        assertEquals(1, other.visits.size());
        assertEquals(1, home.controls.size());
        assertEquals(0, other.badProofs.get() + home.badProofs.get());
        until(5, "in use here", () -> core.state().locations().get(0).use() == Overlobby.Use.IN_USE);
        assertEquals(Overlobby.Use.NONE, core.state().locations().get(1).use());

        // The world closes, and opens again.
        core.closeGame();
        until(5, "closed", () -> c.state == 0);
        core.open(game.getLocalPort());
        until(5, "open", () -> c.state == 1);

        // The location in use goes: who plays through the other one plays on, and more can come.
        home.close();
        talk(first);
        talk(login(c));
        until(9, "moved", () -> !other.controls.isEmpty() && other.last().role == 1);
        talk(first);
        // A link there does the same as the visit.
        until(9, "left", () -> c.ended);
        talk(first);
        talk(login(other.last()));
    }

    @Test
    void aVisitEndsWhenNobodyUsesItAndNotBefore() throws Exception {
        share(60);
        FakePop.Control c = visit();
        Socket[] player = login(c);
        // Twelve minutes.
        Thread.sleep(12_000);
        assertFalse(c.ended, "somebody plays through it");
        talk(player);
        player[1].close();
        until(13, "left", () -> c.ended);
        assertEquals(1, home.controls.size());
        // It comes again when asked.
        other.visits.clear();
        assertFalse(visit().ended);
    }

    @Test
    void aVisitThatFailsIsNotTriedAgainByItselfAndHurtsNothing() throws Exception {
        share(1);
        int before = home.connections.get();
        other.refuse = 1;
        home.last().come(other.id);
        until(5, "tried", () -> other.connections.get() == 1);
        other.refuse = 0;
        other.garbage = new byte[] {(byte) 0xff, (byte) 0xff, 1};
        until(5, "tried", () -> {
            home.last().come(other.id);
            Thread.sleep(50);
            return other.connections.get() >= 2;
        });
        other.garbage = null;
        Thread.sleep(300);
        int tries = other.connections.get();
        Thread.sleep(2_000);
        assertEquals(tries, other.connections.get());
        assertEquals(before, home.connections.get());
        assertEquals(Overlobby.Phase.OPEN, core.state().phase());
        talk(login(visit()));
        // Dropped while somebody plays.
        Socket[] player = login(other.visits.get(0));
        other.visits.get(0).raw(new byte[] {0, 2, 0x0c, 2});
        until(5, "gone", () -> other.visits.get(0).ended);
        talk(player);
    }

    @Test
    void goodbyeIsSaidEverywhere() throws Exception {
        share(1);
        FakePop.Control c = visit();
        core.close();
        until(5, "ended", () -> c.ended && home.last().ended);
        assertTrue(other.frames.stream().anyMatch(f -> f.type() == 0x0c), "BYE");
    }

    @Test
    void aClosedWorldComesNowhere() throws Exception {
        share(1);
        core.closeGame();
        until(5, "closed", () -> home.last().state == 0);
        home.last().come(other.id);
        Thread.sleep(500);
        assertEquals(0, other.connections.get());
    }

    @Test
    void aLocationChangesHowToConnectAndItIsRemembered() throws Exception {
        share(1);
        home.settings(Map.of(1, 2, 2, 3_000, 3, 8, 99, 5));
        until(5, "two", () -> net.pops.stream().filter(p -> !p.controls.isEmpty()).count() == 2);
        // The ninth player is one too many, wherever they come in.
        FakePop.Control c = net.pops.get(2).controls.isEmpty() ? home.last() : net.pops.get(2).last();
        for (int i = 0; i < 8; i++) login(i % 2 == 0 ? home.last() : c);
        FakePop.Login l = c.join(1);
        until(5, "refused", () -> l.failed == 2);

        java.nio.file.Path state = folder.resolve("home/state.properties");
        until(5, "saved", () -> Files.exists(state) && Files.readString(state).contains("tuning=2,3000,8,1048576"));
        core.close();
        core.awaitClosed(5_000);
        net.pops.forEach(p -> p.controls.clear());
        core = open();
        until(10, "two again", () -> net.pops.stream().filter(p -> !p.controls.isEmpty()).count() == 2);
        // Three silent seconds are the end now.
        FakePop used = inUse();
        used.last().mute = true;
        long start = System.nanoTime();
        until(8, "moved", () -> inUse() != null && inUse() != used || net.pops.stream().anyMatch(p -> p != used && !p.controls.isEmpty() && p.last().role == 1));
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms > 1_900 && ms < 4_500, ms + " ms");
        // Back to one, while people play.
        FakePop now = net.pops.stream().filter(p -> p != used && !p.controls.isEmpty() && p.last().role == 1).findFirst().orElseThrow();
        Socket[] player = login(now.last());
        now.settings(Map.of(1, 1));
        until(15, "one", () -> net.pops.stream().filter(p -> !p.controls.isEmpty() && !p.last().ended).count() == 1);
        talk(player);
    }

    @Test
    void theApiChangesWhatIsOfferedAndItIsRemembered() throws Exception {
        net("fra");
        net.sharedBefore();
        net.api.settings = "{\"player_mods\":[\"zoomify\",\"Not An Id\",7],\"free_up_space\":false,\"ultra_world_bytes\":5000000000,\"later\":{}}";
        net.api.links = "{\"invite_url\":\"https://join.example.net/cozy\",\"discord_url\":\"https://discord.example/x\",\"powered_by\":false}";
        core = open();
        until(10, "told", () -> !core.offer().freeUpSpace());
        assertEquals(new Overlobby.Offer(false, 5_000_000_000L, Set.of("zoomify")), core.offer());
        assertEquals(new Overlobby.Pages("https://join.example.net/cozy", "", false), core.pages(), "only a page of ours is opened");
        assertTrue(PlayerSideMods.has("zoomify") && PlayerSideMods.has("sodium"));
        java.nio.file.Path state = folder.resolve("home/state.properties");
        until(5, "saved", () -> Files.exists(state) && Files.readString(state).contains("player_mods=zoomify"));
        core.close();
        core.awaitClosed(5_000);
        net.api.hang = true;
        core = open();
        until(10, "remembered", () -> !core.offer().freeUpSpace() && !core.pages().poweredBy() && !core.pages().invite().isEmpty());
    }
}
