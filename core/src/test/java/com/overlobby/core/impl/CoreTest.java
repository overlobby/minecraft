package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Overlobby.Use;
import com.overlobby.core.fake.FakePop;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;

/** Sharing a game, as it should go. */
class CoreTest extends WholeCore {
    @Test
    void theFirstPressMakesAnAddressAndFriendsCanJoin() throws Exception {
        net("fra", "lon", "nyc");
        two();
        net.pops.get(1).pongDelay = 40;
        net.pops.get(2).pongDelay = 80;
        net.pops.get(0).newest = "1.3.0";
        net.pops.get(1).newest = "1.3.0";
        for (FakePop p : net.pops) p.knownKeys = Set.of();
        // The locations know the key only some seconds after the API made the guest.
        net.api.onGuest = () -> new Thread(() -> {
            try {
                Thread.sleep(2_500);
            } catch (InterruptedException e) {
                return;
            }
            for (FakePop p : net.pops) p.knownKeys = null;
        }).start();

        Overlobby o = net.core();
        assertEquals(Phase.CLOSED, o.state().phase());
        List<State> seen = new ArrayList<>();
        o.onChange(s -> {
            synchronized (seen) {
                seen.add(s);
            }
        });
        o.open(game.getLocalPort());
        State s = await(o, 20, "open", CoreTest::withBackup);

        assertEquals(ADDRESS, s.address());
        assertTrue(s.guestUntil() > System.currentTimeMillis() / 1000);
        assertEquals("", s.account());
        assertEquals("1.3.0", s.newerVersion());
        assertEquals(List.of(Use.IN_USE, Use.BACKUP, Use.NONE), s.locations().stream().map(Overlobby.Location::use).toList());
        assertEquals("fra", s.locations().get(0).site());
        assertEquals("Place 1", s.locations().get(0).name());
        assertTrue(s.locations().stream().allMatch(l -> l.pingMs().isPresent()), s.toString());
        assertEquals("world", net.api.lastSession.get("kind"));
        FakePop.Auth a = net.pops.get(0).auths.take();
        assertEquals(net.api.lastKey, a.key());
        assertEquals(List.of(1, "1.2.0", "minecraft-java", "26.4", "fabric"), List.of(a.kind(), a.mod(), a.game(), a.minecraft(), a.loader()));
        assertEquals(1, net.pops.get(0).frame(0x09).body()[0]);
        until(5, "told its role", () -> net.pops.get(0).last().role == 1 && net.pops.get(1).last().role == 2);

        SSLSocket player = join(net.pops.get(0));
        Socket server = joined.take();
        assertTrue(server.getInetAddress().isLoopbackAddress());
        write(player, "hello server");
        assertEquals("hello server", read(server, 12));
        write(server, "hello player");
        assertEquals("hello player", read(player, 12));
        // Also through the other location.
        SSLSocket second = join(net.pops.get(1));
        write(second, "me too");
        assertEquals("me too", read(joined.take(), 6));

        assertEquals(0, net.pops.stream().mapToInt(p -> p.badProofs.get()).sum());
        synchronized (seen) {
            assertEquals(Phase.CLOSED, seen.get(0).phase());
            assertTrue(seen.stream().anyMatch(x -> x.phase() == Phase.STARTING));
            assertTrue(seen.stream().noneMatch(x -> x.phase() == Phase.PROBLEM), seen.toString());
        }
        assertEquals(1, net.log.stream().filter(l -> l.contains("Test settings")).count());
        assertEquals(1, net.api.calls.stream().filter(c -> c.equals("POST /guest")).count());
    }

    @Test
    void onlyAServerLearnsWherePlayersComeFrom() throws Exception {
        net("fra");
        net.sharedBefore();
        net.kind = Overlobby.Kind.SERVER;
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        assertEquals(1, net.pops.get(0).frame(0x09).body()[1] & 1, "asks");
        SSLSocket player = join(net.pops.get(0));
        InetSocketAddress seen = (InetSocketAddress) joined.take().getRemoteSocketAddress();
        assertEquals("198.51.100.7:5000", o.player(seen).map(a -> a.getAddress().getHostAddress() + ":" + a.getPort()).orElse(""));
        assertTrue(o.player(new InetSocketAddress("127.0.0.1", 1)).isEmpty());
        assertTrue(o.player(new InetSocketAddress("192.0.2.1", seen.getPort())).isEmpty(), "only from this computer");
        player.close();
        until(5, "forgotten", () -> o.player(seen).isEmpty());
        o.close();

        net.kind = Overlobby.Kind.WORLD;
        Overlobby world = open();
        await(world, 10, "open", s -> s.phase() == Phase.OPEN);
        join(net.pops.get(0));
        assertTrue(world.player((InetSocketAddress) joined.take().getRemoteSocketAddress()).isEmpty());
        assertEquals(0, net.pops.get(0).frame(0x09).body()[1] & 1, "doesn't ask");
    }

    @Test
    void aRestartNeedsNoApi() throws Exception {
        net("fra", "lon");
        net.pops.get(1).pongDelay = 40;
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", CoreTest::shared);
        until(5, "in use", () -> inUse() != null);
        String key = inUse().auths.take().key();
        Path saved = folder.resolve("home/state.properties");
        until(5, "saved", () -> Files.exists(saved) && Files.readString(saved).matches("(?s).*last=1\\R.*"));
        o.close();
        until(2, "ended all threads", () -> threads().isEmpty());

        net.api.hang = true;
        net.pops.forEach(p -> p.silentUdp = true);
        net.pops.get(0).auths.clear();
        long start = System.nanoTime();
        o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms < 1_500, "last time's locations are used at once, not after " + ms + " ms");
        assertEquals(key, net.pops.get(0).auths.poll(5, TimeUnit.SECONDS).key());
        // A request that hangs must not keep anything alive: see stop().
    }

    @Test
    void aHalfCloseIsPassedOnBothWays() throws Exception {
        net("fra");
        net.sharedBefore();
        open();
        until(10, "connected", () -> !net.pops.get(0).controls.isEmpty() && net.pops.get(0).last().state == 1);
        FakePop p = net.pops.get(0);

        SSLSocket player = join(p);
        Socket server = joined.take();
        assertEquals("TLSv1.3", player.getSession().getProtocol());
        write(player, "bye");
        player.shutdownOutput();
        assertEquals("bye", read(server, 3));
        assertEquals(-1, server.getInputStream().read());
        write(server, "goodbye to you");
        assertEquals("goodbye to you", read(player, 14));
        server.close();
        assertEquals(-1, player.getInputStream().read());

        player = join(p);
        server = joined.take();
        write(server, "you are banned");
        server.shutdownOutput();
        assertEquals("you are banned", read(player, 14));
        assertEquals(-1, player.getInputStream().read());
        write(player, "oh");
        assertEquals("oh", read(server, 2));
        player.close();
        assertEquals(-1, server.getInputStream().read());
    }

    @Test
    void tls12WorksToo() throws Exception {
        net("fra");
        net.sharedBefore();
        net.pops.get(0).tlsVersions = new String[] {"TLSv1.2"};
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        SSLSocket player = join(net.pops.get(0));
        assertEquals("TLSv1.2", player.getSession().getProtocol());
        Socket server = joined.take();
        write(player, "hello");
        assertEquals("hello", read(server, 5));
        write(server, "the last words");
        server.close();
        assertEquals("the last words", read(player, 14));
        assertEquals(-1, player.getInputStream().read());
        player = join(net.pops.get(0));
        server = joined.take();
        player.close();
        server.setSoTimeout(5_000);
        assertEquals(-1, server.getInputStream().read());
    }

    /** A side that does not read stops the other side, and nothing is lost. */
    @Test
    void aSlowSideSlowsTheOtherDown() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", s -> s.phase() == Phase.OPEN);
        SSLSocket player = join(net.pops.get(0));
        Socket server = joined.take();
        for (Socket[] way : new Socket[][] {{server, player}, {player, server}}) {
            byte[] data = new byte[40 << 20];
            new Random(7).nextBytes(data);
            CompletableFuture<Void> wrote = CompletableFuture.runAsync(() -> {
                try {
                    way[0].getOutputStream().write(data);
                    way[0].getOutputStream().flush();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            Thread.sleep(700);
            assertFalse(wrote.isDone(), "40 MB went somewhere although nobody reads");
            // The others are not held up meanwhile.
            SSLSocket other = join(net.pops.get(0));
            write(other, "quick");
            assertEquals("quick", read(joined.take(), 5));
            other.close();
            byte[] got = new byte[data.length];
            way[1].setSoTimeout(10_000);
            new DataInputStream(way[1].getInputStream()).readFully(got);
            assertArrayEquals(data, got);
            wrote.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void theHostChoosesALocationAndNobodyIsDropped() throws Exception {
        net("fra", "lon", "nyc");
        net.pops.get(1).pongDelay = 40;
        net.pops.get(2).pongDelay = 80;
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", CoreTest::shared);
        SSLSocket player = join();
        Socket server = joined.take();
        o.chooseLocation("nyc");
        State s = await(o, 5, "moved", x -> x.locations().get(2).use() == Use.IN_USE);
        assertEquals("nyc", s.chosenSite());
        until(5, "told", () -> net.pops.get(2).last().role == 1 && net.pops.get(2).last().state == 1);
        write(player, "still here");
        assertEquals("still here", read(server, 10));
        o.close();
        until(2, "ended all threads", () -> threads().isEmpty());
        assertEquals("nyc", await(net.core(), 5, "remembered", x -> !x.chosenSite().isEmpty()).chosenSite());
    }

    /** Its answers to pings get lost, but it can be reached. */
    @Test
    void aChosenLocationThatCannotBeMeasuredIsUsedToo() throws Exception {
        net("fra", "lon", "nyc");
        net.pops.get(2).silentUdp = true;
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", CoreTest::shared);
        until(5, "measured", () -> o.state().locations().stream().filter(l -> l.pingMs().isPresent()).count() == 2);
        Thread.sleep(2_000);
        o.chooseLocation("nyc");
        await(o, 3, "moved", x -> x.locations().get(2).use() == Use.IN_USE);
    }

    @Test
    void oneGameAtATime() throws Exception {
        net("fra");
        net.sharedBefore();
        Overlobby first = open();
        await(first, 10, "open", s -> s.phase() == Phase.OPEN);
        Overlobby second = open();
        await(second, 5, "told so", s -> s.phase() == Phase.PROBLEM && s.problem() == Problem.OPEN_ELSEWHERE);
        assertEquals(1, net.pops.get(0).controls.size());
        long before = ((Core) second).work.getCompletedTaskCount();
        Thread.sleep(1000);
        long tries = ((Core) second).work.getCompletedTaskCount() - before;
        assertTrue(tries < 10, "asks for the lock every 5 s, not " + tries + " times a second");
        first.close();
        await(second, 15, "open after the first ended", s -> s.phase() == Phase.OPEN);
    }

    @Test
    void signingIn() throws Exception {
        net("fra");
        net.api.failGuest = "403 sign_in_required";
        Overlobby o = open();
        await(o, 10, "asked", s -> s.phase() == Phase.SIGN_IN && s.problem() == Problem.NONE);
        assertEquals(0, net.pops.get(0).connections.get(), "there is nothing to connect for yet");
        CompletableFuture<URI> link = new CompletableFuture<>();
        o.signIn(link::complete);
        assertEquals("https://localhost/mod#abc", link.get(10, TimeUnit.SECONDS).toString());
        CompletableFuture<URI> discord = new CompletableFuture<>();
        o.signIn(discord::complete, () -> {}, true);
        assertEquals("https://localhost/mod?then=discord#abc", discord.get(10, TimeUnit.SECONDS).toString());
        net.api.status = "account";
        net.api.account = "Al\u00a7cex";
        net.api.address = "frank.example.net";
        net.pops.get(0).games = FakePop.games(9, "frank.example.net", 1, 0);
        State s = await(o, 15, "signed in", x -> x.phase() == Phase.OPEN);
        assertEquals("Alcex", s.account());
        assertEquals("frank.example.net", s.address());
        assertEquals(0, s.guestUntil());
    }

    @Test
    void closingWhilePlayersAreOn() throws Exception {
        net("fra", "lon");
        two();
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", CoreTest::withBackup);
        List<SSLSocket> players = new ArrayList<>();
        for (int i = 0; i < 20; i++) players.add(join(net.pops.get(i % 2)));
        List<Socket> servers = new ArrayList<>();
        for (int i = 0; i < 20; i++) servers.add(joined.poll(5, TimeUnit.SECONDS));
        for (Socket s : servers) {
            write(s, "Server closed");
            s.close();
        }
        long start = System.nanoTime();
        o.close();
        assertTrue(System.nanoTime() - start < 50_000_000, "close() must not wait");
        until(1, "ended all threads", () -> threads().isEmpty());
        for (SSLSocket p : players) assertEquals("Server closed", read(p, 13));
        for (FakePop p : net.pops) assertEquals(1, p.frame(0x0c).body()[0]);
        assertFalse(o.state().phase() == Phase.PROBLEM);
        // Nothing comes of it afterwards.
        o.open(1);
        o.close();
    }

    /** 200 players with two sockets each, on one thread. */
    @Test
    void twoHundredPlayers() throws Exception {
        net("fra", "lon");
        two();
        net.sharedBefore();
        Overlobby o = open();
        await(o, 10, "open", CoreTest::withBackup);
        List<SSLSocket> warm = List.of(join(net.pops.get(0)), join(net.pops.get(1)));
        for (SSLSocket s : warm) s.close();
        for (int i = 0; i < 2; i++) joined.take().close();

        long start = System.nanoTime();
        List<CompletableFuture<SSLSocket>> coming = new ArrayList<>();
        for (int i = 0; i < 198; i++) coming.add(net.pops.get(i % 2).player(1));
        List<SSLSocket> players = new ArrayList<>();
        for (CompletableFuture<SSLSocket> f : coming) players.add(f.get(20, TimeUnit.SECONDS));
        until(10, "all in the game", () -> joined.size() == 198);
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(threads().size() <= 9, threads().toString());
        long threads = threads().size();

        // Everybody plays for a moment: 20 KB a tick would be a busy one.
        byte[] chunk = new byte[20_000];
        for (int n = 0; n < 5; n++) {
            for (Socket s : joined) if (!s.isClosed()) s.getOutputStream().write(chunk);
            for (SSLSocket p : players) {
                p.setSoTimeout(10_000);
                p.getInputStream().readNBytes(chunk.length);
                p.getOutputStream().write(n);
            }
        }
        System.out.printf("200 players joined in %d ms, %d threads of the core%n", ms, threads);
        for (SSLSocket p : players) p.close();
        until(10, "all gone", () -> joined.stream().filter(s -> !s.isClosed()).allMatch(CoreTest::ended));
    }

    private static boolean ended(Socket s) {
        try {
            s.setSoTimeout(50);
            InputStream in = s.getInputStream();
            while (in.read() >= 0) {}
            return true;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    @Test
    void newerListsComeFromTheLocations() throws Exception {
        net("fra", "lon");
        Overlobby.Log log = new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {
                net.log.add(m);
            }
        };
        Settings settings = Settings.load(log);
        Store store = new Store(folder.resolve("home"), log);
        PopList now = store.list(settings.list(), settings.listKeys());
        assertEquals(5, now.serial());
        List<URI> from = now.pops().stream().map(ListRefresh::at).toList();
        try (Http http = new Http(settings.tls())) {
            net.pops.get(0).popList = net.signedList(5, net.pops);
            net.pops.get(1).popList = net.signedList(4, net.pops);
            assertEquals(null, ListRefresh.newer(http, from, 5, settings.listKeys(), store, log));
            byte[] good = net.signedList(7, net.pops.subList(0, 1));
            byte[] bad = good.clone();
            bad[12] ^= 1;
            net.pops.get(0).popList = bad;
            assertEquals(null, ListRefresh.newer(http, from, 5, settings.listKeys(), store, log));
            assertTrue(net.log.stream().anyMatch(l -> l.contains("isn't signed")));
            net.pops.get(1).popList = good;
            assertEquals(7, ListRefresh.newer(http, from, 5, settings.listKeys(), store, log).serial());
            assertEquals(7, store.list(settings.list(), settings.listKeys()).serial(), "kept");
            net.pops.get(0).popList = new byte[PopList.MAX_BYTES + 1];
            assertThrows(IOException.class, () -> ListRefresh.newer(http, from.subList(0, 1), 5, settings.listKeys(), store, log));
        }
        Files.write(folder.resolve("home/locations.signed"), new byte[100]);
        assertEquals(5, store.list(settings.list(), settings.listKeys()).serial());
        assertNotEquals(0, net.pops.get(0).listRequests.get());
    }

    @Test
    void findsLocationsThatHaveAllMoved() throws Exception {
        net("fra", "lon");
        net.sharedBefore();
        FakePop moved = net.pops.remove(1);
        net.api.popList = net.signedList(8, List.of(moved));
        Files.write(folder.resolve("test-list"), net.signedList(5, net.pops));
        net.pops.get(0).close();
        net.pops.set(0, moved);
        Overlobby o = net.core();
        o.open(game.getLocalPort());
        State s = await(o, 20, "open", CoreTest::shared);
        assertEquals(List.of("lon"), s.locations().stream().map(Overlobby.Location::site).toList());
        assertEquals(1, net.api.listRequests.get());
    }
}
