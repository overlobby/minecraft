package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.WorldHooks;
import com.overlobby.core.Worlds;
import com.overlobby.core.fake.Certs;
import com.overlobby.core.fake.FakeGate;
import com.overlobby.core.fake.FakeNet;
import com.overlobby.core.fake.FakePop;
import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The whole core hosting a shared world: the gate, a location, and a game behind {@link WorldHooks}. */
class SharedWorldsTest extends WholeCore {
    static final String ID = "0123456789abcdef0123456789abcdef";

    FakeGate gate;

    @AfterEach
    void closeGate() {
        if (gate != null) gate.close();
    }

    /** A game that does at once what it is asked. */
    final class Game implements WorldHooks {
        final Set<Hook> has;
        final List<String> did = new CopyOnWriteArrayList<>();
        /** A world is open: as the mod, it can't stop saving without one. */
        volatile boolean open;
        /** What {@code stopSaving} answers; null: whether a world is open. */
        volatile Boolean stopWith;
        /** {@code stopSaving} never answers: a game whose thread hangs. */
        volatile boolean stopNever;
        /** Set: {@code resumeSaving} counts down {@link #scanned} and waits for it, as a slow upload after the scan. */
        volatile java.util.concurrent.CountDownLatch resumeGate;
        final java.util.concurrent.CountDownLatch scanned = new java.util.concurrent.CountDownLatch(1);

        Game(Set<Hook> has) {
            this.has = has;
        }

        @Override
        public Set<Hook> available() {
            return has;
        }

        /** What the game does as it is asked to stop saving. */
        volatile Runnable onStopSaving;

        @Override
        public void stopSaving(Consumer<Boolean> done) {
            did.add("stop saving");
            Runnable r = onStopSaving;
            if (r != null) r.run();
            if (stopNever) return;
            done.accept(stopWith != null ? stopWith : open);
        }

        @Override
        public void resumeSaving() {
            did.add("resume saving");
            java.util.concurrent.CountDownLatch gate = resumeGate;
            if (gate != null) {
                scanned.countDown();
                try {
                    gate.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public void save(Consumer<Boolean> done) {
            done.accept(true);
        }

        @Override
        public void open(Path folder, IntConsumer loaded) {
            did.add("open");
            open = true;
            loaded.accept(game.getLocalPort());
        }

        @Override
        public void close(Closing why, String name, Runnable closed) {
            did.add("close " + why);
            open = false;
            closed.run();
        }

        @Override
        public void standStill() {
            did.add("stand still");
        }

        @Override
        public void resume() {
            did.add("resume");
        }

        /** level.dat can't be read: a save without it is not whole. */
        volatile boolean levelFails;

        @Override
        public byte[] withoutHostPlayer(byte[] levelDat) {
            if (levelFails) throw new IllegalStateException("level.dat");
            return levelDat;
        }

        @Override
        public void moveAway(byte[] moving, String address, int port) {
            did.add("move away");
            Runnable r = onMove;
            if (r != null) r.run();
        }

        /** What the game does as it is asked to move its players on. */
        volatile Runnable onMove;

        @Override
        public void kick(UUID player, Closing why, Runnable gone) {
            gone.run();
        }

        @Override
        public void send(UUID player, byte[] message) {}
    }

    private FakeGate.World setUp(String... sites) throws Exception {
        net = new FakeNet(folder, sites.length == 0 ? new String[] {"ams"} : sites);
        gate = new FakeGate(Certs.localhost());
        net.extensions = FakeNet.worldsTag("localhost:" + gate.port(), "localhost:" + gate.port(), FakeGate.raw(gate.keys.get(0).getPublic()));
        Files.write(folder.resolve("test-list"), net.signedList(5, net.pops));
        FakePop pop = net.pops.get(0);
        gate.popKeys.put(pop.id, pop.statementKey.getPublic());
        net.api.status = "account";
        net.api.account = "anna@example.net";
        return gate.world(ID, 42);
    }

    @Test
    void hostsSavesAndQuits() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Overlobby core = net.core();
        Worlds worlds = core.worlds();
        Game game = new Game(EnumSet.allOf(WorldHooks.Hook.class));
        worlds.hooks(game);
        worlds.refresh(UUID.randomUUID());
        until(10, "signed in", () -> worlds.availability().available());
        byte[] key = HexFormat.of().parseHex(net.api.lastKey);
        w.add("m1", key, "Anna", "owner", 0);

        Path world = folder.resolve("saves/Our world");
        WorldFilesTest.world(world);
        Worlds.ModList mods = new Worlds.ModList("26.4", "fabric", "0.17.2", List.of());
        w.modsHash = mods.hash();
        worlds.host(ID, world, mods);
        until(20, "hosting", () -> worlds.status().phase() == Worlds.Phase.HOSTING);
        until(10, "HOST at the location", () -> pop.hosted != null);
        Statements.check(Statements.permission(pop.hosted), ID, 1, key, 42);
        assertEquals(42, pop.hostedGame);
        until(10, "the door open", () -> pop.last().state == 1);
        until(10, "opened at the gate", () -> Boolean.TRUE.equals(w.lock.get("opened")));

        worlds.saved();
        until(20, "saved", () -> w.lines.size() == 1);
        until(10, "saving again", () -> game.did.contains("resume saving"));
        assertTrue(game.did.indexOf("stop saving") < game.did.indexOf("resume saving"));
        until(10, "told what was left out", () -> worlds.status().leftOut().size() == 3);
        assertTrue(worlds.status().save().savedAt() > 0);

        Files.writeString(world.resolve("data/raids.dat"), "later");
        worlds.quit();
        until(20, "ended", () -> worlds.status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.QUIT, worlds.status().ended());
        assertEquals(2, w.lines.size(), "the last save went up first");
        until(10, "given up", () -> w.holder() == null);
        assertEquals(Boolean.TRUE, w.lock.get("finished"));
        until(10, "UNHOST", () -> pop.hosted == null);
        assertTrue(game.did.contains("close QUIT"), game.did.toString());
    }

    @Test
    void theClockRunsOnlyWhileThereIsASession() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        SharedWorlds worlds = (SharedWorlds) a.worlds();
        Thread.sleep(500);
        assertFalse(worlds.ticking(), "signed in, nothing shared here");
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertTrue(worlds.ticking());
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(5, "still again", () -> !worlds.ticking());
        // The next session has it again.
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting again", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertTrue(worlds.ticking());
    }

    @Test
    void theStatusSaysHowFarAnUploadIs() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        List<Worlds.Progress> seen = new CopyOnWriteArrayList<>();
        a.worlds().onStatus(st -> {
            if (st.phase() == Worlds.Phase.HOSTING && st.progress().total() > 0) seen.add(st.progress());
        });
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        until(10, "the upload told", () -> seen.stream().anyMatch(p -> p.done() == p.total()));
        assertEquals(0, seen.get(0).done(), seen.toString());
        until(10, "and over", () -> a.worlds().status().progress().total() == 0);
    }

    @Test
    void aRefusalNamingTheTermBeforeOursIsNotOldNews() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        // Hosted before at term 4: the location knows it, and says so with a refusal of term 5.
        w.set("term", 4L);
        pop.highestTerm = 4;
        pop.hostFirst.add(2);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(List.of(2, 0), pop.hostResults.subList(0, 2), "HOST again after the gate said it is ours");
        Statements.check(Statements.permission(pop.hosted), ID, 5, a.key(), 42);
    }

    @Test
    void aWorldTheGameStoppedItselfGetsItsLastSaveAndIsFinished() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        // Death screen, then the title: the game saved and stopped its server, then the mod says quit.
        Files.writeString(a.world().resolve("data/raids.dat"), "saved by the game as it stopped");
        a.game().open = false;
        a.game().stopWith = true;
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.QUIT, a.worlds().status().ended());
        assertEquals(2, w.lines.size(), "the closed folder went up");
        until(10, "given up", () -> w.holder() == null);
        assertEquals(Boolean.TRUE, w.lock.get("finished"));
        assertNull(w.lock.get("reserved"), "nobody was in it to hand it to");
        until(10, "UNHOST", () -> pop.hosted == null);
    }

    /** A core signed in, with Anna as the world's owner. */
    private record Started(Overlobby core, Worlds worlds, Game game, byte[] key, Path world, Worlds.ModList mods) {}

    private Started start(FakeGate.World w, boolean addMember) throws Exception {
        return start(w, addMember, net.core());
    }

    private Started start(FakeGate.World w, boolean addMember, Overlobby core) throws Exception {
        Worlds worlds = core.worlds();
        Game game = new Game(EnumSet.allOf(WorldHooks.Hook.class));
        worlds.hooks(game);
        worlds.refresh(UUID.randomUUID());
        until(10, "signed in", () -> worlds.availability().available());
        byte[] key = HexFormat.of().parseHex(net.api.lastKey);
        if (addMember) w.add("m1", key, "Anna", "owner", 0);
        Path world = folder.resolve("saves/Our world");
        if (!Files.exists(world)) WorldFilesTest.world(world);
        Worlds.ModList mods = new Worlds.ModList("26.4", "fabric", "0.17.2", List.of());
        w.modsHash = mods.hash();
        w.set("mods_hash", mods.hash());
        return new Started(core, worlds, game, key, world, mods);
    }

    private static boolean keptCopy(Path world) throws Exception {
        try (var d = Files.list(world.getParent())) {
            return d.anyMatch(p -> p.getFileName().toString().contains(" - copy "));
        }
    }

    @Test
    void aWorldJustSharedLetsPlayersInOnceALocationHasIt() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        // The locations' config doesn't have the world yet, then not this key: HOST again until it does.
        pop.hostFirst.add(4);
        pop.hostFirst.add(3);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(10, "open here", () -> a.game().open);
        until(10, "refused twice", () -> pop.hostResults.size() >= 2);
        assertEquals(Worlds.Phase.LOADING, a.worlds().status().phase(), "not hosting at any location yet");
        assertTrue(pop.events.stream().noneMatch(e -> e.equals("state 1")), pop.events.toString());
        assertFalse(Boolean.TRUE.equals(w.lock.get("opened")));
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(List.of(4, 3, 0), pop.hostResults.subList(0, 3));
        until(10, "the door open", () -> pop.events.contains("state 1"));
        assertTrue(pop.events.indexOf("host 0") < pop.events.indexOf("state 1"), pop.events.toString());
        until(10, "opened at the gate", () -> Boolean.TRUE.equals(w.lock.get("opened")));
    }

    @Test
    void aHostThatComesBackSendsWhatItHadNotSentFirst() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        // More is played, and the game is gone before it is sent.
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(2, w.lines.size(), "the part that was not sent went up");
        assertTrue(b.game().did.contains("open"));
        assertFalse(b.game().did.contains("stop saving"), "the world was closed: nothing to stop");
        assertEquals("", b.worlds().status().keptCopy());
        assertFalse(keptCopy(b.world()), "nothing moved aside");
        assertEquals("not sent", Files.readString(b.world().resolve("data/raids.dat")));
    }

    @Test
    void aDownloadCutOffInsideAPackIsBuiltAgainNotKept() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().quit();
        until(20, "given up", () -> a.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
        String saved = Files.readString(a.world().resolve("data/raids.dat"));
        a.core().close();
        a.game().open = false;
        // The game was killed while a pack went into the folder.
        Files.writeString(a.world().resolve("data/raids.dat"), "half of a pack");
        Path download = folder.resolve("home/worlds/" + ID + "/download");
        Files.createDirectories(download);
        Files.createFile(download.resolve("patching"));

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertFalse(keptCopy(b.world()), "our own download is nobody's world");
        assertEquals(saved, Files.readString(b.world().resolve("data/raids.dat")));
        assertFalse(Files.exists(download.resolve("patching")));
    }

    /** The mark of what was not sent is the folder's: another folder of the world, older, never goes up over newer saves. */
    @Test
    void onlyTheFolderThatHostedGoesOnWithoutADownload() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        // A second game's copy of the world, from before the saves below.
        Path older = folder.resolve("other/saves/Our world");
        WorldFilesTest.world(older);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        Files.writeString(a.world().resolve("data/raids.dat"), "newer");
        a.worlds().saved();
        until(20, "saved again", () -> w.lines.size() == 2);
        // The gate has it a moment before this computer has written down that it was sent.
        Thread.sleep(500);
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;

        Started b = start(w, false);
        b.worlds().host(ID, older, b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(2, w.lines.size(), "the older folder went nowhere");
        assertEquals("newer", Files.readString(older.resolve("data/raids.dat")), "brought up to date");
        until(10, "the older folder kept as a world of its own", () -> keptCopy(older));
        b.worlds().quit();
        until(20, "given up", () -> b.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
        b.core().close();

        // The first folder lost the mark when the other hosted: what it did not send is a world of its own.
        Started c = start(w, false);
        c.worlds().host(ID, a.world(), c.mods());
        until(20, "hosting from the first folder", () -> c.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(2, w.lines.size());
        assertEquals("newer", Files.readString(a.world().resolve("data/raids.dat")));
        until(10, "kept", () -> keptCopy(a.world()));
    }

    @Test
    void theMarkIsOneFolders() {
        Properties p = new Properties();
        Path f = Path.of("saves", "Our world");
        assertFalse(WorldMemory.hostingIn(p, f));
        p.setProperty("hosting", "true");
        assertFalse(WorldMemory.hostingIn(p, f), "a mark without a folder is nobody's");
        p.setProperty("folder", f.toAbsolutePath().toString());
        assertTrue(WorldMemory.hostingIn(p, f));
        assertTrue(WorldMemory.hostingIn(p, Path.of("saves", ".", "Our world")));
        assertFalse(WorldMemory.hostingIn(p, Path.of("other", "saves", "Our world")));
        p.setProperty("hosting", "false");
        assertFalse(WorldMemory.hostingIn(p, f));
    }

    @Test
    void aHostThatComesBackOverTheCeilingOpensItAsItIs() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;
        // Uploads wait until old snapshots are gone; nobody played since, so nothing is lost by going on.
        w.ceiling = 1;

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(1, w.lines.size());
        assertFalse(keptCopy(b.world()), "nothing moved aside");
        assertEquals("not sent", Files.readString(b.world().resolve("data/raids.dat")));
        until(10, "says so", () -> b.worlds().status().save().failing());
        assertEquals("ceiling", b.worlds().status().save().reason());
    }

    @Test
    void aGameThatBecameASharedWorldsIsNoProblem() throws Exception {
        FakeGate.World w = setUp();
        String address = "cozy-otter-4821.example.net";
        net.api.address = address;
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.core().open(game.getLocalPort());
        until(10, "open", () -> a.core().state().phase() == Overlobby.Phase.OPEN);
        // Shared world turned on here: the world's game is this computer's game, at its address.
        net.api.worlds = "{\"worlds\":[{\"id\":\"" + ID + "\",\"game\":\"42\",\"address\":\"" + address
                + "\",\"name\":\"Our world\",\"role\":\"owner\",\"owner\":\"Anna\",\"order\":0,\"state\":\"shared\"}]}";
        CompletableFuture<Worlds.Answer<Worlds.World>> on = new CompletableFuture<>();
        a.worlds().on(ID, on::complete);
        assertTrue(on.get(10, TimeUnit.SECONDS).ok());
        List<Overlobby.State> seen = new CopyOnWriteArrayList<>();
        a.core().onChange(seen::add);
        long asked = net.api.calls.stream().filter("GET /me"::equals).count();
        net.api.address = null;
        pop.games = new byte[] {0};
        pop.last().send(0x08, pop.games);
        until(15, "asked again", () -> net.api.calls.stream().filter("GET /me"::equals).count() > asked);
        Thread.sleep(500);
        assertTrue(seen.stream().noneMatch(x -> x.problem() == Overlobby.Problem.DELETED), seen.toString());
        assertFalse(net.api.calls.contains("POST /guest"), "no game of its own while the world has it");
        // Online again with a world that is not shared: a game of its own, made then.
        a.core().closeGame();
        a.core().open(game.getLocalPort());
        until(10, "a new game", () -> net.api.calls.contains("POST /guest"));
    }

    @Test
    void aGameTakenBeforeTheTurnOnIsAnsweredIsNoProblem() throws Exception {
        FakeGate.World w = setUp();
        String address = "cozy-otter-4821.example.net";
        net.api.address = address;
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.core().open(game.getLocalPort());
        until(10, "open", () -> a.core().state().phase() == Overlobby.Phase.OPEN);
        net.api.worlds = listOf(ID, address);
        List<Overlobby.State> seen = new CopyOnWriteArrayList<>();
        a.core().onChange(seen::add);
        // The API took the game and a location said so, before the turn-on is answered: who it is is asked meanwhile.
        CountDownLatch answer = new CountDownLatch(1);
        net.api.holdOn = answer;
        CompletableFuture<Worlds.Answer<Worlds.World>> on = new CompletableFuture<>();
        a.worlds().on(ID, on::complete);
        until(10, "asked", () -> net.api.calls.contains("POST /worlds/" + ID + "/on"));
        long asked = net.api.calls.stream().filter("GET /me"::equals).count();
        net.api.address = null;
        pop.games = new byte[] {0};
        pop.last().send(0x08, pop.games);
        Thread.sleep(1_000);
        answer.countDown();
        assertTrue(on.get(10, TimeUnit.SECONDS).ok());
        until(15, "asked who it is", () -> net.api.calls.stream().filter("GET /me"::equals).count() > asked);
        Thread.sleep(500);
        assertTrue(seen.stream().noneMatch(x -> x.problem() == Overlobby.Problem.DELETED), seen.toString());
        assertFalse(net.api.calls.contains("POST /guest"), "no game of its own while the world has it");
    }

    @Test
    void whoHostsAskedBeforeATurnOnDoesNotUndoIt() throws Exception {
        FakeGate.World w = setUp();
        String address = "cozy-otter-4821.example.net";
        String other = "fedcba9876543210fedcba9876543210";
        String there = "brave-fox-1234.example.net";
        net.api.worlds = listOf(ID, address);
        // Who hosts is asked of the gate with the list as it was, and answered after a turn-on.
        CountDownLatch answer = new CountDownLatch(1);
        gate.holdState = answer;
        Started a = start(w, true);
        until(10, "who hosts asked", () -> gate.calls.contains("GET"));
        net.api.worlds = listOf(other, there).replace("]}", "," + listOf(ID, address).substring(11));
        CompletableFuture<Worlds.Answer<Worlds.World>> on = new CompletableFuture<>();
        a.worlds().on(other, on::complete);
        assertTrue(on.get(10, TimeUnit.SECONDS).ok());
        assertNotNull(a.worlds().worldAt(there));
        Thread.sleep(500);
        answer.countDown();
        until(10, "who hosts known", () -> a.worlds().worldAt(address) != null && a.worlds().worldAt(address).hostKnown());
        assertNotNull(a.worlds().worldAt(there), "still listed");
    }

    @Test
    void aMemberIsOnlyWhoIsSignedInWithTheWorldInItsList() throws Exception {
        setUp();
        String address = "cozy-otter-4821.example.net";
        // The list kept from an account that has signed out since.
        Path dir = folder.resolve("home").resolve("worlds");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("worlds.json"), listOf(ID, address));
        net.api.status = "guest";
        Worlds worlds = net.core().worlds();
        worlds.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        worlds.refresh(UUID.randomUUID());
        until(10, "not signed in", () -> worlds.availability().why() == Worlds.Unavailable.NOT_SIGNED_IN);
        until(10, "kept list read", () -> worlds.worldAt(address) != null);
        assertNull(worlds.memberAt(address), "signed out: not a member");
        net.api.status = "account";
        net.api.worlds = listOf(ID, address);
        worlds.refresh(null);
        until(10, "signed in", () -> worlds.memberAt(address) != null);
        assertEquals(ID, worlds.memberAt(address).id());
        assertNull(worlds.memberAt("brave-fox-1234.example.net"), "a world not in the list");
        assertNull(Worlds.NONE.memberAt(address));
    }

    private static String listOf(String id, String address) {
        return "{\"worlds\":[{\"id\":\"" + id + "\",\"game\":\"42\",\"address\":\"" + address
                + "\",\"name\":\"Our world\",\"role\":\"owner\",\"owner\":\"Anna\",\"order\":0,\"state\":\"shared\"}]}";
    }

    @Test
    void aGameAWorldTookElsewhereIsMadeAgainForTheWorldOpenHere() throws Exception {
        FakeGate.World w = setUp();
        String address = "cozy-otter-4821.example.net";
        net.api.address = address;
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.core().open(game.getLocalPort());
        until(10, "open", () -> a.core().state().phase() == Overlobby.Phase.OPEN);
        // Turned on from the website while another world is open here: that one needs a game.
        net.api.worlds = "{\"worlds\":[{\"id\":\"" + ID + "\",\"game\":\"42\",\"address\":\"" + address
                + "\",\"name\":\"Our world\",\"role\":\"owner\",\"owner\":\"Anna\",\"order\":0,\"state\":\"shared\"}]}";
        a.worlds().refresh(null);
        until(10, "listed", () -> a.worlds().worldAt(address) != null);
        net.api.address = null;
        pop.games = new byte[] {0};
        pop.last().send(0x08, pop.games);
        until(15, "a new game", () -> net.api.calls.contains("POST /guest"));
    }

    @Test
    void aLostUnhostIsSentAgain() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        // Other games stay shared: the connection stays, and only UNHOST says the world is not hosted here.
        a.core().open(game.getLocalPort());
        pop.lostUnhosts.set(1);
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(15, "UNHOST again", () -> pop.hosted == null);
        assertTrue(pop.unhosts.get() >= 2);
    }

    /** Turned off while hosted here, and online as any world too: who it is is asked again, but not before every UNHOST is answered. */
    @Test
    void aWorldTurnedOffAsksWhoItIsOnceNoLocationHostsIt() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        String address = "cozy-otter-4821.example.net";
        net.api.worlds = listOf(ID, address);
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        long before = net.api.calls.stream().filter("GET /me"::equals).count();
        a.core().open(game.getLocalPort());
        until(10, "asked who it is as it went online", () -> net.api.calls.stream().filter("GET /me"::equals).count() > before);
        Thread.sleep(300);
        pop.lostUnhosts.set(1);
        // Off: the game is this computer's again, with its voice chat.
        net.api.address = address;
        net.api.ports.put("simple-voice-chat", 24454);
        w.state = "off";
        long asked = net.api.calls.stream().filter("GET /me"::equals).count();
        int[] unhostsWhenAsked = {-1};
        CompletableFuture<Worlds.Answer<Worlds.World>> off = new CompletableFuture<>();
        a.worlds().off(ID, off::complete);
        assertTrue(off.get(10, TimeUnit.SECONDS).ok());
        until(20, "asked again", () -> {
            boolean now = net.api.calls.stream().filter("GET /me"::equals).count() > asked;
            if (now && unhostsWhenAsked[0] < 0) unhostsWhenAsked[0] = pop.unhosts.get();
            return now;
        });
        assertTrue(unhostsWhenAsked[0] >= 2, "asked only once the UNHOST that was lost went again: " + unhostsWhenAsked[0]);
        until(10, "unhosted", () -> pop.hosted == null);
        until(10, "the voice chat's address", () -> a.core().state().extras().stream().anyMatch(x -> x.profile().equals("simple-voice-chat")));
    }

    /** Turned off while its session here has not hosted it yet: nothing closes, so who it is is asked at once. */
    @Test
    void aWorldTurnedOffBeforeItIsHostedHereAsksWhoItIsAtOnce() throws Exception {
        FakeGate.World w = setUp();
        net.api.worlds = listOf(ID, "cozy-otter-4821.example.net");
        Started a = start(w, true);
        CountDownLatch answer = new CountDownLatch(1);
        gate.holdState = answer;
        a.worlds().host(ID, a.world(), a.mods());
        until(10, "reading the state", () -> a.worlds().status().phase() != Worlds.Phase.IDLE);
        w.state = "off";
        long asked = net.api.calls.stream().filter("GET /me"::equals).count();
        CompletableFuture<Worlds.Answer<Worlds.World>> off = new CompletableFuture<>();
        a.worlds().off(ID, off::complete);
        assertTrue(off.get(10, TimeUnit.SECONDS).ok());
        until(10, "asked again", () -> net.api.calls.stream().filter("GET /me"::equals).count() > asked);
        answer.countDown();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
    }

    @Test
    void aRollbackWhileHostingOpensTheWorldAtTheMark() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        // Not hosted here: the game that asked is told.
        java.util.concurrent.CompletableFuture<Worlds.Answer<Boolean>> early = new java.util.concurrent.CompletableFuture<>();
        a.worlds().rollback(1, early::complete);
        assertEquals("not_hosting", early.get(10, java.util.concurrent.TimeUnit.SECONDS).code());
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        long mark = w.mark("hour");
        Files.writeString(a.world().resolve("data/raids.dat"), "later");
        java.util.concurrent.CompletableFuture<Worlds.Answer<Boolean>> told = new java.util.concurrent.CompletableFuture<>();
        a.worlds().rollback(mark, told::complete);
        assertTrue(told.get(20, java.util.concurrent.TimeUnit.SECONDS).ok());
        // The game ticks while it stands still: that ends nothing.
        for (int i = 0; i < 20; i++) a.worlds().ticked();
        until(20, "rolled back", () -> w.text("whole").startsWith(FakeGate.seq16(1)) && w.lines.size() == 2);
        until(20, "opened again", () -> a.game().did.stream().filter(d -> d.equals("open")).count() == 2);
        until(10, "the door open again", () -> pop.last().state == 1);
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase());
        assertEquals("raids", Files.readString(a.world().resolve("data/raids.dat")));
        assertTrue(a.game().did.contains("close RELOAD"), a.game().did.toString());
    }

    @Test
    void noRollbackWhenTheSaveBeforeItIsNotWhole() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        long mark = w.mark("hour");
        String whole = w.text("whole");
        a.game().levelFails = true;
        // Written again, as by every save of the game: else a slow start leaves it old enough to be skipped.
        Files.writeString(a.world().resolve("level.dat"), "level again");
        Files.writeString(a.world().resolve("data/raids.dat"), "later");
        CompletableFuture<Worlds.Answer<Boolean>> told = new CompletableFuture<>();
        a.worlds().rollback(mark, told::complete);
        assertEquals("not_saved", told.get(20, TimeUnit.SECONDS).code());
        assertFalse(gate.calls.contains("POST /rollback"), gate.calls.toString());
        assertFalse(a.game().did.contains("close RELOAD"));
        until(10, "going on", () -> a.game().did.contains("resume") && a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("later", Files.readString(a.world().resolve("data/raids.dat")));
        // Readable again: it rewinds.
        a.game().levelFails = false;
        CompletableFuture<Worlds.Answer<Boolean>> again = new CompletableFuture<>();
        a.worlds().rollback(mark, again::complete);
        assertTrue(again.get(20, TimeUnit.SECONDS).ok());
        until(20, "rolled back", () -> w.text("whole").equals(whole) && gate.calls.contains("POST /rollback"));
    }

    @Test
    void saveAndQuitWhileASaveIsOnItsWayMakesTheLastSave() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        // A second save: scanned, its upload still on its way.
        Files.writeString(a.world().resolve("data/raids.dat"), "before the scan");
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        a.game().resumeGate = go;
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, java.util.concurrent.TimeUnit.SECONDS));
        // Played on meanwhile, then "Save and quit".
        Files.writeString(a.world().resolve("data/raids.dat"), "after the scan");
        a.worlds().quit();
        until(10, "leaving", () -> a.worlds().status().phase() == Worlds.Phase.LEAVING);
        assertFalse(a.worlds().mayQuitAnyway(), "not before 20 s");
        a.game().resumeGate = null;
        go.countDown();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(10, "given up", () -> w.holder() == null);
        assertEquals(3, w.lines.size(), "the last save went up after the one on its way");
        assertEquals(Boolean.TRUE, w.lock.get("finished"));
        assertEquals(3, a.game().did.stream().filter(d -> d.equals("stop saving")).count(), a.game().did.toString());
        assertEquals(2, a.game().did.stream().filter(d -> d.equals("resume saving")).count(), "the world stood still for the last");
    }

    @Test
    void aGameThatNeverAnswersASaveIsFrozen() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).hookWithin = 2_000;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.game().stopNever = true;
        a.worlds().saved();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.FROZEN, a.worlds().status().ended());
        until(10, "given up", () -> w.holder() == null);
        assertEquals(Boolean.FALSE, w.lock.get("finished"));
    }

    @Test
    void aSaveLongerThanTheHookLimitIsNoFrozenGame() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).hookWithin = 1_000;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        // The game answers at once; the scan and the upload after it take six times the hook's limit (a first
        // upload may take hours), while the game ticks.
        Files.writeString(a.world().resolve("data/raids.dat"), "more");
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        a.game().resumeGate = go;
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, java.util.concurrent.TimeUnit.SECONDS));
        long end = System.nanoTime() + 6_000_000_000L;
        while (System.nanoTime() < end) {
            a.worlds().ticked();
            Thread.sleep(50);
        }
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase(), a.game().did.toString());
        a.game().resumeGate = null;
        go.countDown();
        until(20, "the save landed", () -> w.lines.size() == 2);
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase());
        assertEquals("m1", w.holder());
    }

    @Test
    void savingIsOnAgainAfterAStopThatFailed() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        // The game's own save threw.
        a.game().stopWith = false;
        a.worlds().saved();
        until(20, "says so", () -> a.worlds().status().save().failing());
        until(10, "saving again", () -> a.game().did.contains("resume saving"));
        assertTrue(a.game().did.indexOf("stop saving") < a.game().did.indexOf("resume saving"));
        assertTrue(w.lines.isEmpty());
    }

    @Test
    void aFriendWhoAcceptedAMomentAgoIsHandedTheWorld() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        UUID ben = UUID.randomUUID();
        a.worlds().players(List.of(new Worlds.InWorld(ben, true)));
        // After the last read of the members, and the next is up to a minute away.
        w.add("m2", new byte[32], "Ben", "trusted", 1, ben.toString());
        // Slower than the last save: leaving waits for who is a member now.
        java.util.concurrent.CountDownLatch answer = new java.util.concurrent.CountDownLatch(1);
        gate.holdState = answer;
        a.worlds().quit();
        until(20, "saved", () -> w.lines.size() == 1);
        Thread.sleep(300);
        assertEquals("m1", w.holder(), "not given up before the answer");
        answer.countDown();
        gate.holdState = null;
        until(20, "handing over", () -> a.worlds().status().phase() == Worlds.Phase.HANDING_OVER);
    }

    @Test
    void aHandOverThatDidNotHappenTurnsSavingOnAgain() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        UUID ben = UUID.randomUUID();
        w.add("m2", new byte[32], "Ben", "trusted", 1, ben.toString());
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().players(List.of(new Worlds.InWorld(ben, false)));
        until(10, "Ben in the world", () -> a.worlds().status().inWorld().contains("m2"));
        // The last save goes up; the release never reaches the gate.
        ((SharedWorlds) a.worlds()).retryFirst = 100;
        gate.failReleases.set(SharedWorlds.RELEASE_TRIES);
        a.worlds().quit();
        until(20, "handing over", () -> a.worlds().status().phase() == Worlds.Phase.HANDING_OVER);
        assertTrue(a.worlds().mayQuitAnyway(), "at once while handing over");
        until(30, "hosting again", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING && a.game().did.contains("resume"));
        List<String> did = a.game().did;
        assertTrue(did.lastIndexOf("stop saving") < did.lastIndexOf("resume saving"), did.toString());
        assertEquals(1, w.lines.size());
        assertEquals("m1", w.holder());
        // What is played from now on is not sent yet: after a crash it goes first, not aside as a copy.
        until(10, "unsent again", () -> Files.readString(folder.resolve("home/worlds/" + ID + "/world.properties")).contains("hosting=true"));
    }

    @Test
    void restoringTheHostsOwnPlayerSavesAndMovesThePlayersFirst() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        UUID me = UUID.randomUUID();
        a.worlds().refresh(me);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        long mark = w.mark("hour");
        int before = a.game().did.size();
        a.worlds().restorePlayer(me, mark, x -> {});
        until(20, "opened again", () -> a.game().did.stream().filter(d -> d.equals("open")).count() == 2);
        List<String> did = a.game().did.subList(before, a.game().did.size());
        // What the game had not written goes to disk first; the players wait for the world, not kicked.
        assertTrue(did.indexOf("stop saving") >= 0 && did.indexOf("stop saving") < did.indexOf("move away"), did.toString());
        assertTrue(did.indexOf("move away") < did.indexOf("close RELOAD"), did.toString());
        until(10, "the door open again", () -> pop.last().state == 1);
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase());
    }

    @Test
    void aRollbackWhoseAnswerWasLostGoesOnAsRolledBack() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        long mark = w.mark("hour");
        Files.writeString(a.world().resolve("data/raids.dat"), "later");
        gate.lostRollbackAnswers.set(1);
        a.worlds().rollback(mark, x -> {});
        until(20, "opened again", () -> a.game().did.stream().filter(d -> d.equals("open")).count() == 2);
        assertEquals(FakeGate.seq16(1), w.text("whole").substring(0, 16));
        assertEquals("raids", Files.readString(a.world().resolve("data/raids.dat")));
        until(10, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        // And it is saved again, from the mark.
        Files.writeString(a.world().resolve("data/raids.dat"), "after the rollback");
        a.worlds().saved();
        until(20, "saved again", () -> w.lines.size() == 3 && !a.worlds().status().save().failing());
    }

    @Test
    void aPointThatLandedBeforeTheLockWasFreedKeepsNoCopy() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "landed");
        gate.lostPointAnswers.set(1);
        a.worlds().saved();
        until(20, "pointed, its answer lost", () -> w.lines.size() == 2 && a.worlds().status().save().failing());
        a.core().close();
        a.game().open = false;
        // "Quit anyway" gave the lock up, not finished, before a save found out.
        w.set("holder", null);
        w.set("finished", false);
        w.set("lost_s", 10L);

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertFalse(keptCopy(b.world()), "nothing moved aside");
        assertEquals("", b.worlds().status().keptCopy());
        assertEquals(2, w.lines.size());
        assertEquals("landed", Files.readString(b.world().resolve("data/raids.dat")));
    }

    @Test
    void yoursRightAfterHeadIsTaken() throws Exception {
        FakeGate.World w = setUp();
        w.add("m1", new byte[32], "Anna", "owner", 0);
        Started b = start(w, false);
        w.add("m2", b.key(), "Ben", "trusted", 1);
        w.set("holder", java.util.Map.of("member", "m1", "key", java.util.Base64.getEncoder().encodeToString(new byte[32])));
        w.set("term", 1L);
        net.api.worlds = "{\"worlds\":[{\"id\":\"" + ID + "\",\"game\":\"42\",\"address\":\"" + w.address
                + "\",\"name\":\"Our world\",\"role\":\"trusted\",\"owner\":\"Anna\",\"order\":1,\"state\":\"shared\"}]}";
        b.worlds().refresh(null);
        until(10, "listed", () -> b.worlds().worldAt(w.address) != null);
        b.worlds().playing(w.address, folder.resolve("saves/Anna's world"), b.mods());
        until(10, "playing", () -> b.worlds().status().phase() == Worlds.Phase.PLAYING);
        // A planned hand-over: HEAD of the last save, then YOURS a moment later.
        b.worlds().received(Messages.head(FakeGate.seq16(1) + "-" + FakeGate.seq16(1)));
        b.worlds().received(Messages.yours(1));
        until(10, "taking it", () -> b.worlds().status().phase() != Worlds.Phase.PLAYING);
    }

    @Test
    void aLateAnswerToAnEarlierHostLetsNobodyIn() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        pop.staleFirst = true;
        pop.hostFirst.add(6);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(10, "the door open", () -> pop.events.contains("state 1"));
        assertTrue(pop.events.indexOf("host 0") >= 0 && pop.events.indexOf("host 0") < pop.events.indexOf("state 1"), pop.events.toString());
    }

    @Test
    void whoMayJoinIsReadAgainUntilTheGateAnswers() throws Exception {
        FakeGate.World w = setUp();
        gate.failAccessReads.set(2);
        UUID blocked = UUID.randomUUID();
        w.access.put("blocked", List.of(blocked.toString()));
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(30, "read", () -> a.worlds().status().access() != null);
        assertEquals(List.of(blocked), a.worlds().status().access().blocked());
    }

    @Test
    void aStatementTheGateRefusesSendsTheQuestionElsewhere() throws Exception {
        FakeGate.World w = setUp("ams", "fra");
        FakePop known = net.pops.get(0);
        FakePop fresh = net.pops.get(1);
        // A location whose statement key the gate doesn't have yet.
        gate.popKeys.remove(fresh.id);
        Started a = start(w, true);
        w.add("m2", new byte[32], "Ben", "trusted", 1);
        // Ben's game is gone: the lock names him, since long ago.
        w.set("holder", java.util.Map.of("member", "m2", "key", java.util.Base64.getEncoder().encodeToString(new byte[32])));
        w.set("term", 1L);
        w.set("since", gate.now() - 100);
        w.set("synced_at", gate.now() - 20);
        w.set("finished", false);
        for (FakePop p : net.pops) p.lastSeen = gate.now() - 10;
        a.worlds().host(ID, a.world(), a.mods());
        until(30, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("m1", w.holder());
        assertTrue(known.goneRequests.get() >= 1);
        // Asked again, the one refused comes last, so it is asked at most once.
        assertTrue(fresh.goneRequests.get() <= 1, "asked " + fresh.goneRequests.get());
    }

    @Test
    void onlyACopyThatCantBePatchedIsBuiltAnew() {
        // What makes no sense over the copy, or no way from it: built anew from the index.
        assertTrue(SharedWorlds.broken(new Bytes.Malformed("entry hash")));
        assertTrue(SharedWorlds.broken(new Fetch.NoWay()));
        // The network, a body cut off ("Premature EOF", or the length check), a busy or missing store: the same way again.
        assertFalse(SharedWorlds.broken(new java.net.ConnectException()));
        assertFalse(SharedWorlds.broken(new java.io.IOException("Premature EOF")));
        assertFalse(SharedWorlds.broken(new java.io.IOException("a download that is not what the index says")));
        assertFalse(SharedWorlds.broken(new Gate.Refused(503, "unavailable", java.util.Map.of())));
        assertFalse(SharedWorlds.broken(new Fetch.Missing()));
    }

    @Test
    void withoutAHookThereAreNoSharedWorlds() throws Exception {
        setUp();
        Overlobby core = net.core();
        Worlds worlds = core.worlds();
        worlds.hooks(new Game(EnumSet.of(WorldHooks.Hook.SAVING, WorldHooks.Hook.OPEN)));
        until(10, "started", () -> worlds.availability().why() != Worlds.Unavailable.STARTING);
        Worlds.Availability a = worlds.availability();
        assertEquals(Worlds.Unavailable.MISSING_HOOKS, a.why());
        assertEquals(List.of(WorldHooks.Hook.STAND_STILL, WorldHooks.Hook.HOST_PLAYER, WorldHooks.Hook.TICK, WorldHooks.Hook.MOVE), a.missing());
    }

    @Test
    void aListWithoutTheGateHasNone() throws Exception {
        net = new FakeNet(folder, "ams");
        Overlobby core = net.core();
        Worlds worlds = core.worlds();
        worlds.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        until(10, "started", () -> worlds.availability().why() != Worlds.Unavailable.STARTING);
        assertEquals(Worlds.Unavailable.NOT_IN_LIST, worlds.availability().why());
    }

    /** The list a jar came with may be older than shared worlds: asking for them fetches a newer one. */
    @Test
    void aListWithoutTheGateIsReplacedByANewerOneWhenAskedForWorlds() throws Exception {
        net = new FakeNet(folder, "ams");
        net.extensions = FakeNet.worldsTag("localhost:1", "localhost:1", new byte[32]);
        // Not at the location: where the list is while none can be reached. The game is not online.
        net.api.popList = net.signedList(6, net.pops);
        Overlobby core = net.core();
        Worlds worlds = core.worlds();
        worlds.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        until(10, "a newer list", () -> {
            Worlds.Unavailable why = worlds.availability().why();
            return why != Worlds.Unavailable.STARTING && why != Worlds.Unavailable.NOT_IN_LIST;
        });
    }
    @Test
    void signedInIsKeptForWhenTheApiCantBeReached() throws Exception {
        setUp();
        Overlobby first = net.core();
        Worlds worlds = first.worlds();
        worlds.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        worlds.refresh(UUID.randomUUID());
        until(10, "signed in", () -> worlds.availability().available());
        until(10, "kept", () -> Files.exists(folder.resolve("home").resolve("worlds").resolve("account")));
        first.close();
        // The game starts again while the API is down: shared worlds still play, save and hand over.
        net.api.fail = "503 unavailable";
        Overlobby second = net.core();
        Worlds again = second.worlds();
        again.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        until(10, "available without the API", () -> again.availability().available());
    }

    @Test
    void invitesWorldsByAddressAndNoWorlds() {
        String code = "A".repeat(42) + "_";
        assertEquals(code, WorldList.inviteCode(code));
        assertEquals(code, WorldList.inviteCode(" https://example.net/worlds/join#" + code + " "));
        assertThrows(IllegalArgumentException.class, () -> WorldList.inviteCode("https://example.net/worlds/join#short"));
        assertThrows(IllegalArgumentException.class, () -> WorldList.inviteCode(code + "/"));
        assertEquals(Worlds.Unavailable.OFF, Worlds.NONE.availability().why());
        assertNull(Worlds.NONE.worldAt("a.example.net"));
    }

    private static String b64(byte[] b) {
        return java.util.Base64.getEncoder().encodeToString(b);
    }

    private long calls(String route) {
        return gate.calls.stream().filter(route::equals).count();
    }

    @Test
    void anOpenedThatDidNotReachTheGateGoesAgain() throws Exception {
        FakeGate.World w = setUp();
        gate.failOpened.set(1);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        // A new host waits for it at every hand-over: it goes again, not after the 180 s.
        until(20, "opened at the gate", () -> Boolean.TRUE.equals(w.lock.get("opened")));
        assertEquals(2, calls("POST /opened"));
    }

    @Test
    void aRepackIsDoneOnlyByASaveThatScannedWithIt() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        // A save scanned without it, its upload still on its way when the request is read.
        Files.writeString(a.world().resolve("data/raids.dat"), "two");
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        a.game().resumeGate = go;
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, java.util.concurrent.TimeUnit.SECONDS));
        w.request("r1", "repack", java.util.Map.of("before", 2L));
        long reads = calls("GET");
        until(10, "read", () -> calls("GET") >= reads + 2);
        a.game().resumeGate = null;
        go.countDown();
        until(20, "saved", () -> w.lines.size() == 2);
        Thread.sleep(1_000);
        assertTrue(w.done.isEmpty(), "nothing was repacked: " + w.done);
        // The next save scans with it: what is in pack 1 goes up again.
        a.worlds().saved();
        until(20, "repacked", () -> w.done.stream().anyMatch(d -> "r1".equals(d.get("request")) && "done".equals(d.get("result"))));
        assertEquals(3, w.lines.size());
    }

    @Test
    void aWorldOverItsLimitIsNotSentToBeRefused() throws Exception {
        FakeGate.World w = setUp();
        w.sizeLimit = 10;
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "too large", () -> a.worlds().status().save().reason().equals("too_large"));
        assertEquals(0, calls("POST /upload"));
        until(10, "saving on again", () -> a.game().did.contains("resume saving"));
    }

    /** Hosts, saves, plays on, and the game is killed. */
    private FakeGate.World crashedWithUnsentPlay() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;
        return w;
    }

    private void comesBackFromStorage(FakeGate.World w, Started b) throws Exception {
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("raids", Files.readString(b.world().resolve("data/raids.dat")), "as it was last sent");
        assertFalse(keptCopy(b.world()), "nothing worth keeping was moved aside");
        b.worlds().saved();
        until(20, "saved", () -> b.game().did.contains("resume saving"));
        assertEquals(1, w.lines.size(), "nothing was sent as deleted");
    }

    @Test
    void aWorldWhoseFolderWasDeletedIsDownloadedNotEmptied() throws Exception {
        FakeGate.World w = crashedWithUnsentPlay();
        Started b = start(w, false);
        Copier.deleteAll(b.world());
        comesBackFromStorage(w, b);
    }

    @Test
    void aFolderTheGameFailedToOpenIsNoWorldWithEverythingDeleted() throws Exception {
        FakeGate.World w = crashedWithUnsentPlay();
        Path world = folder.resolve("saves/Our world");
        Copier.deleteAll(world);
        Files.createDirectories(world);
        Files.writeString(world.resolve("session.lock"), "lock");
        comesBackFromStorage(w, start(w, false));
    }

    @Test
    void aStandInForAWorldIsNeverSentAsTheWorld() throws Exception {
        FakeGate.World w = crashedWithUnsentPlay();
        Path world = folder.resolve("saves/Our world");
        Copier.deleteAll(world);
        Files.createDirectories(world);
        Files.writeString(world.resolve(SharedWorlds.STAND_IN), "");
        Files.writeString(world.resolve("level.dat"), "only a name");
        comesBackFromStorage(w, start(w, false));
    }

    @Test
    void aGameKilledWhileItReplacedLevelDatGoesOnFromItsSpare() throws Exception {
        FakeGate.World w = crashedWithUnsentPlay();
        Path world = folder.resolve("saves/Our world");
        Files.move(world.resolve("level.dat"), world.resolve("level.dat_old"));
        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("not sent", Files.readString(world.resolve("data/raids.dat")));
        assertFalse(keptCopy(world));
        // The game opened its spare, and writes the file again with its next save.
        Files.writeString(world.resolve("level.dat"), "level");
        b.worlds().saved();
        until(20, "sent", () -> w.lines.size() == 2);
    }

    @Test
    void aBlockTheGateDidNotTakeHoldsAfterARewindAndGoesAgain() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING && a.worlds().status().access() != null);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        long mark = w.mark("hour");
        gate.failAccessWrites = true;
        UUID griefer = UUID.randomUUID();
        CompletableFuture<Worlds.Answer<Worlds.Access>> told = new CompletableFuture<>();
        a.worlds().changeAccess(griefer, Worlds.AccessList.BLOCKED, true, told::complete);
        assertFalse(told.get(10, TimeUnit.SECONDS).ok(), "the host is told");
        a.worlds().rollback(mark, x -> {});
        until(20, "opened again", () -> a.game().did.stream().filter(d -> d.equals("open")).count() == 2
                && a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(List.of(griefer), a.worlds().status().access().blocked());
        gate.failAccessWrites = false;
        until(20, "the gate has it", () -> List.of(griefer.toString()).equals(w.access.get("blocked")));
        assertEquals(List.of(griefer), a.worlds().status().access().blocked());
    }

    private Started hostingWithLists(FakeGate.World w) throws Exception {
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING && a.worlds().status().access() != null);
        return a;
    }

    @Test
    void everyChangeOfWhoMayJoinIsAnsweredOnceAndTheLastCounts() throws Exception {
        FakeGate.World w = setUp();
        Started a = hostingWithLists(w);
        UUID x = UUID.randomUUID();
        List<String> told = new java.util.concurrent.CopyOnWriteArrayList<>();
        for (boolean on : new boolean[] {true, false, true}) a.worlds().changeAccess(x, Worlds.AccessList.BLOCKED, on, r -> told.add(r.code()));
        until(10, "all told", () -> told.size() >= 3);
        until(10, "blocked", () -> List.of(x.toString()).equals(w.access.get("blocked")));
        Thread.sleep(300);
        assertEquals(List.of("", "", ""), told);
        assertEquals(List.of(x), a.worlds().status().access().blocked());
    }

    @Test
    void lettingInFromTheWebsiteIsNewerThanABlockTheGateNeverGot() throws Exception {
        FakeGate.World w = setUp();
        Started a = hostingWithLists(w);
        gate.failAccessWrites = true;
        UUID x = UUID.randomUUID();
        CompletableFuture<Worlds.Answer<Worlds.Access>> told = new CompletableFuture<>();
        a.worlds().changeAccess(x, Worlds.AccessList.BLOCKED, true, told::complete);
        assertFalse(told.get(10, TimeUnit.SECONDS).ok());
        gate.failAccessWrites = false;
        w.request("l1", "let_in", java.util.Map.of("player", x.toString()));
        until(10, "let in", () -> !w.done.isEmpty());
        assertEquals("done", w.done.get(0).get("result"));
        // Longer than the wait before an unsent change goes again.
        Thread.sleep(6_000);
        assertEquals(List.of(), a.worlds().status().access().blocked());
        assertEquals(List.of(), w.access.get("blocked"));
    }

    @Test
    void aBlockMadeWhileALetInWaitsItsTurnIsNewer() throws Exception {
        FakeGate.World w = setUp();
        Started a = hostingWithLists(w);
        SharedWorlds worlds = (SharedWorlds) a.worlds();
        UUID x = UUID.randomUUID();
        w.access.put("removed", List.of(x.toString()));
        CompletableFuture<Worlds.Answer<Worlds.Access>> told = new CompletableFuture<>();
        // On the worlds' thread in one go: the first change is still on its way when the others come.
        worlds.onControl(() -> {
            worlds.changeAccess(UUID.randomUUID(), Worlds.AccessList.REMOVED, true, r -> {});
            worlds.onControl(() -> worlds.requests.handle(worlds.session(),
                    List.of(new WorldState.Request("l1", "let_in", "", 0, 0, x.toString(), "", 0))));
            worlds.changeAccess(x, Worlds.AccessList.BLOCKED, true, told::complete);
        });
        assertTrue(told.get(10, TimeUnit.SECONDS).ok());
        until(10, "let in", () -> !w.done.isEmpty());
        until(10, "blocked", () -> List.of(x.toString()).equals(w.access.get("blocked")));
        assertEquals(List.of(x), a.worlds().status().access().blocked());
    }

    @Test
    void aBlockTheGateDidNotTakeGoesBeforeTheWorldIsGivenUp() throws Exception {
        FakeGate.World w = setUp();
        Started a = hostingWithLists(w);
        gate.failAccessWrites = true;
        UUID x = UUID.randomUUID();
        CompletableFuture<Worlds.Answer<Worlds.Access>> told = new CompletableFuture<>();
        a.worlds().changeAccess(x, Worlds.AccessList.BLOCKED, true, told::complete);
        assertFalse(told.get(10, TimeUnit.SECONDS).ok());
        gate.failAccessWrites = false;
        a.worlds().quit();
        until(20, "given up", () -> w.holder() == null);
        assertEquals(List.of(x.toString()), w.access.get("blocked"), "the next host has it");
    }

    @Test
    void theGameSavesWhileACutOffSaveIsSentOn() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "one");
        gate.cutPuts.set(1);
        a.worlds().saved();
        until(20, "cut off", () -> a.worlds().status().save().failing());
        Files.writeString(a.world().resolve("data/raids.dat"), "two: played since");
        List<String> did = a.game().did;
        List<String> lastDid = new CopyOnWriteArrayList<>();
        gate.onPoint = () -> lastDid.add(did.get(did.size() - 1));
        a.worlds().saved();
        until(20, "both went up", () -> w.lines.size() == 3 && !a.worlds().status().save().failing());
        // The upload from before may take hours: the game's own saving is off only for the scan after it.
        assertEquals(List.of("resume saving", "resume saving"), lastDid, did.toString());
        assertEquals(3, did.stream().filter(d -> d.equals("stop saving")).count(), did.toString());
    }

    @Test
    void theLastSaveGoesOnAfterItsFirstPartWent() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "one");
        gate.cutPuts.set(1);
        a.worlds().saved();
        until(20, "cut off", () -> a.worlds().status().save().failing());
        Files.writeString(a.world().resolve("data/raids.dat"), "two: played since");
        // The cut-off pack goes up now, and what was played since is cut off in turn.
        gate.onPoint = () -> {
            gate.onPoint = null;
            gate.cutPuts.set(1);
        };
        a.worlds().quit();
        until(30, "given up", () -> a.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
        assertEquals(3, w.lines.size());
        assertEquals(Boolean.TRUE, w.lock.get("finished"), "the last save is whole");
    }

    @Test
    void afterTheFilesWereDeletedTheOwnerGoesOnFromTheCopyHere() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        w.add("m2", new byte[32], "Ben", "trusted", 1);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        a.worlds().quit();
        until(20, "given up", () -> a.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
        a.core().close();
        // Ben hosted since, and then our copy's files were deleted: only Ben's computer has the newest.
        synchronized (w) {
            w.set("last_host", java.util.Map.of("member", "m2", "key", b64(new byte[32]), "name", "Ben"));
            w.set("deleted", java.util.Map.of("at", gate.now(), "head", FakeGate.seq16(2) + "-" + FakeGate.seq16(2)));
            w.set("head", null);
            w.set("whole", null);
            w.set("recent", new java.util.ArrayList<>());
            w.set("next_seq", 3L);
            w.lines.clear();
            w.objects.clear();
        }

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "asked", () -> b.worlds().status().question() != null);
        Worlds.Question q = b.worlds().status().question();
        assertEquals("OLDER", q.kind());
        assertEquals("Ben", q.lastHost());
        assertTrue(q.savedAt() > 0, "told how old the copy here is");
        b.worlds().answer(true);
        until(20, "hosting", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(20, "uploaded again, whole", () -> w.lines.size() == 1);
        assertEquals(Boolean.TRUE, ((java.util.Map<?, ?>) w.lines.get(0).get("flags")).get("base"));
        assertNull(w.lock.get("deleted"));
        assertEquals("raids", Files.readString(b.world().resolve("data/raids.dat")));
    }

    @Test
    void aCrashedHostsPartIsKeptWhenAnotherMemberHeldTheLockSince() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        w.add("m2", new byte[32], "Ben", "trusted", 1);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        // More is played, and the game is gone before it is sent.
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;
        // Ben took over at our pack, saved nothing, and his game is gone too.
        synchronized (w) {
            w.set("holder", java.util.Map.of("member", "m2", "key", b64(new byte[32])));
            w.set("term", w.num("term") + 1);
            w.set("since", gate.now() - 100);
            w.set("synced_at", gate.now() - 20);
            w.set("finished", false);
        }
        pop.lastSeen = gate.now() - 10;

        Started b = start(w, false);
        b.worlds().host(ID, b.world(), b.mods());
        until(30, "hosting", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("m1", w.holder());
        assertEquals(1, w.lines.size(), "what was not sent never goes over Ben's term");
        until(10, "kept as a world of its own", () -> keptCopy(b.world()) && !b.worlds().status().keptCopy().isEmpty());
        assertEquals("raids", Files.readString(b.world().resolve("data/raids.dat")));
    }

    private Started handingOver(FakeGate.World w, UUID ben) throws Exception {
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        w.add("m2", new byte[32], "Ben", "trusted", 1, ben.toString());
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().players(List.of(new Worlds.InWorld(ben, false)));
        until(10, "Ben in the world", () -> a.worlds().status().inWorld().contains("m2"));
        Files.writeString(a.world().resolve("data/raids.dat"), "later");
        return a;
    }

    @Test
    void aHandOverToAMemberRemovedMeanwhileEndsTheWorldHere() throws Exception {
        FakeGate.World w = setUp();
        Started a = handingOver(w, UUID.randomUUID());
        // Ben is removed after the last read named him: the gate refuses the release for good.
        gate.onRelease = () -> w.members.removeIf(m -> m.member().equals("m2"));
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.QUIT, a.worlds().status().ended());
        until(10, "given up", () -> w.holder() == null);
        assertEquals(Boolean.TRUE, w.lock.get("finished"));
        assertNull(w.lock.get("reserved"));
        assertTrue(a.game().did.contains("close QUIT"), a.game().did.toString());
    }

    @Test
    void aHandOverRequestIsNotDoneUntilTheLastSaveWorked() throws Exception {
        FakeGate.World w = setUp();
        Started a = handingOver(w, UUID.randomUUID());
        // The last save can't go up.
        gate.failPointWith = "unavailable";
        gate.failPoints.set(1_000);
        w.request("h1", "hand_over", java.util.Map.of("to", "m2"));
        until(10, "leaving", () -> a.worlds().status().phase() == Worlds.Phase.LEAVING);
        Thread.sleep(1_000);
        assertTrue(w.done.isEmpty(), "nobody has the world yet: " + w.done);
        a.worlds().quitAnyway();
        until(10, "reported", () -> !w.done.isEmpty());
        assertEquals("failed", w.done.get(0).get("result"));
        assertNull(w.done.get(0).get("reason"), "the gate takes a reason only with refused");
        until(10, "given up", () -> w.holder() == null);
        assertNull(w.lock.get("reserved"));
    }

    @Test
    void aHandOverRequestIsDoneWithTheRelease() throws Exception {
        FakeGate.World w = setUp();
        handingOver(w, UUID.randomUUID());
        w.request("h1", "hand_over", java.util.Map.of("to", "m2"));
        until(20, "handed over", () -> w.lock.get("reserved") instanceof java.util.Map<?, ?> r && "m2".equals(r.get("member")));
        assertEquals(1, w.lines.size(), "the last save went up first");
        assertEquals("done", w.done.get(0).get("result"));
        // /done needs the holder: it went just before the release.
        assertTrue(gate.calls.lastIndexOf("POST /done") < gate.calls.lastIndexOf("POST /release"), gate.calls.toString());
    }

    @Test
    void aModListOfAThousandModsAndFourProposalsIsRead() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        StringBuilder mods = new StringBuilder();
        for (int i = 0; i < 1024; i++) {
            if (i > 0) mods.append(',');
            String id = String.format("%064d", i);
            mods.append("{\"id\":\"").append(id).append("\",\"name\":\"").append("N".repeat(64)).append("\",\"version\":\"")
                    .append("v".repeat(64)).append("\",\"sha512\":\"").append("a".repeat(128)).append("\"}");
        }
        StringBuilder proposals = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) proposals.append(',');
            proposals.append("{\"id\":\"p").append(i).append("\",\"member\":\"m").append(i + 2).append("\",\"mods\":[").append(mods).append("],\"at\":1}");
        }
        w.mods = "{\"v\":1,\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"0.17.2\",\"mods\":[" + mods + "],\"hash\":\"x\",\"proposals\":["
                + proposals + "]}";
        assertTrue(w.mods.length() > Gate.MAX_ANSWER, "over the cap of other answers: " + w.mods.length());
        java.util.concurrent.CompletableFuture<Worlds.Answer<Worlds.ModList>> list = new java.util.concurrent.CompletableFuture<>();
        a.worlds().mods(ID, list::complete);
        assertEquals(1024, list.get(10, java.util.concurrent.TimeUnit.SECONDS).value().mods().size());
    }

    @Test
    void aWorldThatLeftTheLocationsConfigShutsTheDoor() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(10, "the door open", () -> pop.last().state == 1);
        // The location hosts it no more: the world left its config (PROTOCOL 12).
        pop.hostResult = 4;
        pop.last().send(0x10, java.nio.ByteBuffer.allocate(17).putLong(42).putLong(w.num("term")).put((byte) 4).array());
        until(10, "the door shut", () -> pop.last().state == 0);
        assertTrue(a.worlds().status().phase() != Worlds.Phase.HOSTING, "nobody can reach it");
        // Back in the config: in again.
        pop.hostResult = 0;
        until(20, "open again", () -> pop.last().state == 1 && a.worlds().status().phase() == Worlds.Phase.HOSTING);
    }

    @Test
    void aReportThatDidNotReachTheGateGoesAgain() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        ((SharedWorlds) a.worlds()).retryFirst = 100;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        gate.failDone.set(2);
        w.request("l1", "let_in", java.util.Map.of("player", UUID.randomUUID().toString()));
        until(20, "reported", () -> !w.done.isEmpty());
        assertEquals("done", w.done.get(0).get("result"));
        assertEquals(3, calls("POST /done"));
    }

    @Test
    void aReleaseStillTriedNeverGivesUpTheNextSessionsLock() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).retryFirst = 4_000;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        long term = ((Number) w.lock.get("term")).longValue();
        // The gate can't be reached for a moment: "Save and quit" waits on a save, then "Quit anyway".
        gate.failReleases.set(1);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        a.game().resumeGate = go;
        Files.writeString(a.world().resolve("data/raids.dat"), "more");
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, java.util.concurrent.TimeUnit.SECONDS));
        a.worlds().quit();
        until(10, "leaving", () -> a.worlds().status().phase() == Worlds.Phase.LEAVING);
        a.worlds().quitAnyway();
        until(10, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(10, "the release refused", () -> gate.failReleases.get() == 0);
        // Only now does the save go on: its point moves the rev, and a release after that goes again at once.
        a.game().resumeGate = null;
        go.countDown();
        // Opened again before the release goes again: the holder's own claim keeps the term.
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting again", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(term, ((Number) w.lock.get("term")).longValue());
        long end = System.nanoTime() + 6_000_000_000L;
        while (System.nanoTime() < end) {
            a.worlds().ticked();
            Thread.sleep(50);
        }
        assertEquals("m1", w.holder(), "the old session's release did not go again");
        assertEquals(1, calls("POST /release"), gate.calls.toString());
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase());
    }

    @Test
    void aReleaseStillTriedStopsOnceTheNextSessionsClaimIsSent() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).retryFirst = 2_000;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        gate.failReleases.set(1);
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(10, "the release tried", () -> calls("POST /release") == 1);
        // The next session's claim is at the gate, and its answer is slow: the old release must not go meanwhile.
        gate.afterClaim = () -> {
            gate.afterClaim = null;
            long end = System.nanoTime() + 5_000_000_000L;
            while (calls("POST /release") < 2 && System.nanoTime() < end) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        };
        a.worlds().host(ID, a.world(), a.mods());
        until(30, "hosting again", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("m1", w.holder(), "the old session's release did not go again");
        assertEquals(1, calls("POST /release"));
    }

    private void movingReaches(boolean hop) throws Exception {
        movingReaches(hop, false);
    }

    private void movingReaches(boolean hop, boolean online) throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        pop.games = FakePop.games(42, ADDRESS, 1, 0);
        Started a = start(w, true);
        UUID ben = UUID.randomUUID();
        w.add("m2", new byte[32], "Ben", "trusted", 1, ben.toString());
        if (online) a.core().open(game.getLocalPort());
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(10, "the door open", () -> pop.last().state == 1);
        javax.net.ssl.SSLSocket player = pop.last().player(42).get(10, TimeUnit.SECONDS);
        java.net.Socket inGame = joined.poll(10, TimeUnit.SECONDS);
        assertNotNull(inGame, "the player reached the game");
        inGame.getOutputStream().write('a');
        inGame.getOutputStream().flush();
        assertEquals('a', player.getInputStream().read());
        a.worlds().players(List.of(new Worlds.InWorld(ben, false)));
        until(10, "Ben in the world", () -> a.worlds().status().inWorld().contains("m2"));
        Runnable say = () -> {
            try {
                inGame.getOutputStream().write("moving".getBytes());
                inGame.getOutputStream().flush();
            } catch (java.io.IOException e) {
                // The assertion below says so.
            }
        };
        // As the game: it sends MOVING on its own thread, a moment after it is asked.
        a.game().onMove = hop ? () -> new Thread(say).start() : say;
        a.worlds().quit();
        until(20, "handing over", () -> a.worlds().status().phase() == Worlds.Phase.HANDING_OVER);
        a.worlds().quitAnyway();
        player.setSoTimeout(5_000);
        byte[] got = new byte[6];
        int n = 0;
        try {
            while (n < 6) {
                int r = player.getInputStream().read(got, n, 6 - n);
                if (r < 0) break;
                n += r;
            }
        } catch (java.io.IOException e) {
            // Cut.
        }
        assertEquals("moving", new String(got, 0, n), "the player got MOVING before the connection ended");
    }

    /** The game is not also online as any world: the links stay until the game has moved its players on. */
    @Test
    void movingReachesAPlayerSentFromTheGamesThread() throws Exception {
        movingReaches(true);
    }

    @Test
    void movingReachesAPlayerSentInTheHook() throws Exception {
        movingReaches(false);
    }

    @Test
    void movingReachesAPlayerWhenTheGameIsOnlineToo() throws Exception {
        movingReaches(true, true);
    }

    @Test
    void noGuestAfterATurnOnThoughThePressWasNeverAnswered() throws Exception {
        FakeGate.World w = setUp();
        String address = "cozy-otter-4821.example.net";
        net.api.address = address;
        FakePop pop = net.pops.get(0);
        Started a = start(w, true);
        // Online once, so the address is remembered; then again while the API can't be used.
        a.core().open(game.getLocalPort());
        until(10, "open", () -> a.core().state().phase() == Overlobby.Phase.OPEN);
        a.core().closeGame();
        net.api.fail = "500 internal";
        long failedBefore = net.api.calls.stream().filter("GET /me"::equals).count();
        a.core().open(game.getLocalPort());
        until(10, "asked and failed", () -> net.api.calls.stream().filter("GET /me"::equals).count() > failedBefore);
        Thread.sleep(300);
        net.api.fail = null;
        net.api.worlds = listOf(ID, address);
        CompletableFuture<Worlds.Answer<Worlds.World>> on = new CompletableFuture<>();
        a.worlds().on(ID, on::complete);
        assertTrue(on.get(10, TimeUnit.SECONDS).ok());
        long asked = net.api.calls.stream().filter("GET /me"::equals).count();
        net.api.address = null;
        pop.games = new byte[] {0};
        pop.last().send(0x08, pop.games);
        until(40, "asked again", () -> net.api.calls.stream().filter("GET /me"::equals).count() > asked);
        Thread.sleep(700);
        assertFalse(net.api.calls.contains("POST /guest"), "no game of its own while the world has it");
    }

    @Test
    void aFailedWhoAmIIsAskedAgainAtTheNextRefresh() throws Exception {
        setUp();
        net.api.fail = "500 internal";
        Overlobby core = net.core();
        Worlds worlds = core.worlds();
        worlds.hooks(new Game(EnumSet.allOf(WorldHooks.Hook.class)));
        until(10, "started", () -> worlds.availability().why() != Worlds.Unavailable.STARTING);
        worlds.refresh(UUID.randomUUID());
        until(10, "asked and failed", () -> net.api.calls.contains("GET /me"));
        Thread.sleep(300);
        net.api.fail = null;
        worlds.refresh(null);
        until(10, "asked again, and signed in", () -> worlds.availability().available());
    }

    /** Turned off and played as any world; turned on again for the world that is open: it goes on from that folder. */
    @Test
    void turnedOnAgainForTheOpenWorldItGoesOnFromItsFolder() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        playedWhileOff(w, a);
        a.worlds().hostOpen(ID, a.world(), a.mods());
        until(30, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(20, "what was played went up", () -> w.lines.size() == 2);
        assertFalse(keptCopy(a.world()), "the open world's folder was moved aside");
        assertEquals("played while it was off", Files.readString(a.world().resolve("level.dat")));
    }

    /** As above, but somebody else hosted it since: the open folder is left as it is, and the session says why. */
    @Test
    void turnedOnAgainForTheOpenWorldPlayedElsewhereItsFolderStays() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        playedWhileOff(w, a);
        w.set("term", 9L);
        a.worlds().hostOpen(ID, a.world(), a.mods());
        // The session before it has ended too, so ENDED alone may still be that one.
        until(30, "played elsewhere", () -> a.worlds().status().ended() == Worlds.Ended.PLAYED_ELSEWHERE);
        assertFalse(keptCopy(a.world()), "the open world's folder was moved aside");
        assertEquals("played while it was off", Files.readString(a.world().resolve("level.dat")));
        assertEquals(null, w.holder(), "nothing claimed");
    }

    private void playedWhileOff(FakeGate.World w, Started a) throws Exception {
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(10, "given up", () -> w.holder() == null);
        until(10, "nothing unsent", () -> Files.readString(folder.resolve("home/worlds/" + ID + "/world.properties")).contains("hosting=false"));
        Files.writeString(a.world().resolve("level.dat"), "played while it was off");
        a.game().open = true;
    }

    /** GAMES with this computer's own game, and the world with its voice chat if {@code world} is not null. */
    private static byte[] ownAnd(FakeGate.World world) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(world == null ? 1 : 2);
        byte[] own = FakePop.games(1, "own-fox-1234.example.net", 1, OWN_VOICE);
        b.write(own, 1, own.length - 1);
        if (world != null) {
            byte[] w = FakePop.games(42, world.address, 1, WORLD_VOICE);
            b.write(w, 1, w.length - 1);
        }
        return b.toByteArray();
    }

    private static final int OWN_VOICE = 24454;
    private static final int WORLD_VOICE = 31042;
    private static final int FRIEND = 0xcb007109;

    private static DatagramSocket voiceMod(Overlobby core) throws Exception {
        DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        core.beside(Overlobby.VOICE, new Overlobby.Local(null, new InetSocketAddress(s.getLocalAddress(), s.getLocalPort())));
        return s;
    }

    /** What the voice chat mod heard; null: nothing for a while. */
    private static String heard(DatagramSocket voice, int withinMs) throws Exception {
        DatagramPacket d = new DatagramPacket(new byte[100], 100);
        voice.setSoTimeout(withinMs);
        try {
            voice.receive(d);
        } catch (SocketTimeoutException e) {
            return null;
        }
        return new String(d.getData(), 0, d.getLength(), StandardCharsets.UTF_8);
    }

    private static List<Overlobby.Extra> voiceAt(String address, boolean works) {
        return List.of(new Overlobby.Extra(Overlobby.VOICE, address + ":" + WORLD_VOICE, works));
    }

    @Test
    void aHostedWorldsVoiceChatIsAtTheWorldsAddress() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        pop.udpSession = true;
        pop.games = ownAnd(null);
        // This computer has a game of its own, with voice chat at another port.
        net.api.address = "own-fox-1234.example.net";
        net.api.ports.put(Overlobby.VOICE, OWN_VOICE);
        Started a = start(w, true);
        try (DatagramSocket voice = voiceMod(a.core())) {
            a.worlds().host(ID, a.world(), a.mods());
            until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
            assertEquals(List.of(), a.core().state().extras(), "never this computer's own port");
            pop.last().send(0x08, ownAnd(w));
            until(10, "the world's voice chat", () -> a.core().state().extras().equals(voiceAt(w.address, true)));
            assertEquals(Overlobby.Phase.CLOSED, a.core().state().phase());

            pop.last().session.toAgent(VoiceTest.inner(FRIEND, 50_000, OWN_VOICE, "own"));
            pop.last().session.toAgent(VoiceTest.inner(FRIEND, 50_000, WORLD_VOICE, "world"));
            assertEquals("world", heard(voice, 5_000), "this computer's own game is closed meanwhile");
            assertNull(heard(voice, 300));

            // Its voice chat stopped: known, and said to work no more.
            a.core().beside(Overlobby.VOICE, null);
            until(10, "off", () -> a.core().state().extras().equals(voiceAt(w.address, false)));
            a.worlds().quit();
            until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
            until(10, "nothing is online", () -> a.core().state().extras().isEmpty());
        }
        assertFalse(net.api.calls.contains("POST /extras"), "a world's ports are not the mod's to ask for");
    }

    /** A location that is not in use yet may hear of a world first, and players come through it. */
    @Test
    void theVoiceChatsAddressIsKnownFromAnyLocation() throws Exception {
        FakeGate.World w = setUp("ams", "fra");
        two();
        for (FakePop p : net.pops) {
            p.udpSession = true;
            p.games = ownAnd(null);
        }
        Started a = start(w, true);
        try (DatagramSocket voice = voiceMod(a.core())) {
            a.worlds().host(ID, a.world(), a.mods());
            until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
            until(20, "both", () -> net.pops.stream().allMatch(p -> !p.controls.isEmpty())
                    && net.pops.stream().filter(p -> p.last().role == 1).count() == 1);
            FakePop backup = net.pops.stream().filter(p -> p.last().role != 1).findFirst().orElseThrow();
            backup.last().send(0x08, ownAnd(w));
            until(10, "known", () -> a.core().state().extras().equals(voiceAt(w.address, true)));
        }
    }

    @Test
    void afterAHandOverTheNewHostHasTheVoiceChat() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        pop.udpSession = true;
        pop.games = new byte[] {0};
        Started a = start(w, true);
        try (DatagramSocket annas = voiceMod(a.core())) {
            a.worlds().host(ID, a.world(), a.mods());
            until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
            FakePop.Control toAnna = pop.last();
            toAnna.send(0x08, FakePop.games(42, w.address, 1, WORLD_VOICE));
            until(10, "Anna's voice chat", () -> a.core().state().extras().equals(voiceAt(w.address, true)));
            toAnna.session.toAgent(VoiceTest.inner(FRIEND, 50_000, WORLD_VOICE, "to Anna"));
            assertEquals("to Anna", heard(annas, 5_000));
            a.worlds().saved();
            until(20, "saved", () -> w.lines.size() == 1);
            a.worlds().quit();
            until(20, "given up", () -> a.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
            until(10, "Anna tells no address", () -> a.core().state().extras().isEmpty());
            toAnna.send(0x08, new byte[] {0});

            Overlobby ben = net.core(folder.resolve("ben"));
            Game game = new Game(EnumSet.allOf(WorldHooks.Hook.class));
            ben.worlds().hooks(game);
            ben.worlds().refresh(UUID.randomUUID());
            until(10, "signed in", () -> ben.worlds().availability().available());
            w.add("m2", HexFormat.of().parseHex(net.api.lastKey), "Ben", "trusted", 1);
            try (DatagramSocket bens = voiceMod(ben)) {
                ben.worlds().host(ID, folder.resolve("bens/Our world"), a.mods());
                until(30, "Ben hosts", () -> ben.worlds().status().phase() == Worlds.Phase.HOSTING);
                FakePop.Control toBen = pop.last();
                assertNotEquals(toAnna, toBen);
                toBen.send(0x08, FakePop.games(42, w.address, 1, WORLD_VOICE));
                until(10, "the same address", () -> ben.state().extras().equals(voiceAt(w.address, true)));
                toBen.session.toAgent(VoiceTest.inner(FRIEND, 50_001, WORLD_VOICE, "to Ben"));
                assertEquals("to Ben", heard(bens, 5_000));
                // Still on its way as the world moved.
                toAnna.session.toAgent(VoiceTest.inner(FRIEND, 50_000, WORLD_VOICE, "late"));
                assertNull(heard(annas, 500), "Anna hears no more of it");
                assertEquals(List.of(), a.core().state().extras());
            }
        }
    }

    @Test
    void aWorldHandedOverNamesWhoHostsItNow() throws Exception {
        FakeGate.World w = setUp();
        Started a = handingOver(w, UUID.randomUUID());
        a.worlds().quit();
        until(20, "handing over", () -> a.worlds().status().phase() == Worlds.Phase.HANDING_OVER);
        a.worlds().quitAnyway();
        until(10, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.HANDED_OVER, a.worlds().status().ended());
        assertEquals("Ben", a.worlds().status().hostName(), "a name, never a member id");
    }

    @Test
    void aHandOverRequestNamingTheHolderIsRefused() throws Exception {
        FakeGate.World w = setUp();
        UUID anna = UUID.randomUUID();
        Started a = start(w, false);
        w.add("m1", a.key(), "Anna", "owner", 0, anna.toString());
        ((SharedWorlds) a.worlds()).readEvery = 200;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().players(List.of(new Worlds.InWorld(anna, true)));
        w.request("h1", "hand_over", java.util.Map.of("to", "m1"));
        until(10, "reported", () -> !w.done.isEmpty());
        assertEquals("refused", w.done.get(0).get("result"));
        assertEquals("not_in_world", w.done.get(0).get("reason"));
        assertEquals(Worlds.Phase.HOSTING, a.worlds().status().phase());
    }

    @Test
    void aRollbackStandsStillOnlyAfterTheSaveOnItsWay() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        long mark = w.mark("hour");
        Files.writeString(a.world().resolve("data/raids.dat"), "more");
        CountDownLatch go = new CountDownLatch(1);
        a.game().resumeGate = go;
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, TimeUnit.SECONDS));
        CompletableFuture<Worlds.Answer<Boolean>> told = new CompletableFuture<>();
        a.worlds().rollback(mark, told::complete);
        Thread.sleep(500);
        assertFalse(a.game().did.contains("stand still"), "the game plays on while the save goes up");
        a.game().resumeGate = null;
        go.countDown();
        assertTrue(told.get(20, TimeUnit.SECONDS).ok());
        assertEquals(2, w.lines.size(), "the save on its way landed first");
        assertTrue(gate.calls.contains("POST /rollback"));
        assertTrue(a.game().did.contains("stand still"));
    }

    @Test
    void aMarkGoneBeforeTheRollbackIsRefused() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        long mark = w.mark("hour");
        // Listed when the rollback began, ended before it reached the gate.
        a.game().onStopSaving = () -> {
            synchronized (w) {
                w.marks.clear();
            }
        };
        CompletableFuture<Worlds.Answer<Boolean>> told = new CompletableFuture<>();
        a.worlds().rollback(mark, told::complete);
        assertEquals("no_mark", told.get(20, TimeUnit.SECONDS).code());
        assertTrue(gate.calls.contains("POST /rollback"), gate.calls.toString());
        until(10, "going on", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
    }

    @Test
    void anotherFabricVersionHostsWithTheWorldsOwnList() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        w.mods = "{\"v\":1,\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"0.17.2\",\"mods\":[],\"hash\":\"" + a.mods().hash() + "\"}";
        a.worlds().host(ID, a.world(), new Worlds.ModList("26.4", "fabric", "0.20.1", List.of()));
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1);
        assertEquals(a.mods().hash(), w.lock.get("mods_hash"));
        assertEquals(a.mods().hash(), w.modsHash, "the world's list stays as it is");
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.QUIT, a.worlds().status().ended());
    }

    @Test
    void anOldReleaseGoesOnWhenTheNextSessionNeverClaims() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).retryFirst = 2_000;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.game().did.contains("resume saving"));
        gate.failReleases.set(1);
        a.worlds().quit();
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        until(10, "the release tried", () -> calls("POST /release") == 1);
        // Opened again with other mods: it ends before it claims, and the release still goes.
        w.mods = "{\"v\":1,\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"0.17.2\",\"mods\":[],\"hash\":\"x\"}";
        a.worlds().host(ID, a.world(), new Worlds.ModList("26.5", "fabric", "0.17.2", List.of()));
        until(20, "ended again", () -> a.worlds().status().ended() == Worlds.Ended.MODS_DIFFER);
        until(20, "given up", () -> w.holder() == null);
        assertEquals(2, calls("POST /release"));
    }

    /** Ben's game plays in Anna's world, which Anna's game holds at term 1; Anna is in the player list. */
    private Started benPlaying(FakeGate.World w, Worlds.ModList mods, UUID anna) throws Exception {
        w.add("m1", new byte[32], "Anna", "owner", 0, anna.toString());
        Started b = start(w, false);
        w.add("m2", b.key(), "Ben", "trusted", 1);
        w.set("holder", java.util.Map.of("member", "m1", "key", java.util.Base64.getEncoder().encodeToString(new byte[32])));
        w.set("term", 1L);
        net.api.worlds = "{\"worlds\":[{\"id\":\"" + ID + "\",\"game\":\"42\",\"address\":\"" + w.address
                + "\",\"name\":\"Our world\",\"role\":\"trusted\",\"owner\":\"Anna\",\"order\":1,\"state\":\"shared\"}]}";
        b.worlds().refresh(null);
        until(10, "listed", () -> b.worlds().worldAt(w.address) != null);
        b.worlds().playing(w.address, folder.resolve("saves/Anna's world"), mods == null ? b.mods() : mods);
        until(10, "playing", () -> b.worlds().status().phase() == Worlds.Phase.PLAYING);
        b.worlds().players(List.of(new Worlds.InWorld(anna, true)));
        return b;
    }

    @Test
    void aLostHostIsTakenOverWithAStatement() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        // Anna hosted it on a computer of her own.
        Started a = start(w, true, net.core(folder.resolve("annas")));
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosted", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        a.core().close();
        w.members.clear();
        Started b = benPlaying(w, null, UUID.randomUUID());
        // Anna's game is gone: the lock names her, since long ago, and the location last saw her 10 s ago.
        w.set("since", gate.now() - 100);
        w.set("synced_at", gate.now() - 20);
        w.set("finished", false);
        pop.lastSeen = gate.now() - 10;
        // Anna is still in the player list: as the holder, she is no member before Ben.
        b.worlds().lost();
        until(30, "hosting", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("m2", w.holder());
        assertTrue(pop.goneRequests.get() >= 1);
        assertEquals(2L, w.num("term"));
        assertEquals("raids", Files.readString(folder.resolve("saves/Anna's world/data/raids.dat")));
    }

    @Test
    void leavingDuringATakeoverEndsIt() throws Exception {
        FakeGate.World w = setUp();
        FakePop pop = net.pops.get(0);
        pop.goneAnswer = "409 {\"error\":\"unsure\"}";
        // Saved once: with nothing to go on from, a takeover ends by itself at once.
        Started a = start(w, true, net.core(folder.resolve("annas")));
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosted", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        a.core().close();
        w.members.clear();
        Started b = benPlaying(w, null, UUID.randomUUID());
        b.worlds().lost();
        until(20, "waiting for the lock", () -> b.worlds().status().phase() == Worlds.Phase.WAITING);
        b.worlds().left();
        until(10, "idle", () -> b.worlds().status().phase() == Worlds.Phase.IDLE);
        assertEquals("m1", w.holder());
    }

    @Test
    void aTakeoverThatHoldsTheLockWhenTheGameLeavesDoesNotPlayAgainAsItEnds() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        // More is played, and the game is gone before it is sent: a takeover sends it before it opens.
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;

        Started b = start(w, false);
        w.add("m2", new byte[32], "Ben", "trusted", 1);
        net.api.worlds = "{\"worlds\":[{\"id\":\"" + ID + "\",\"game\":\"42\",\"address\":\"" + w.address
                + "\",\"name\":\"Our world\",\"role\":\"owner\",\"owner\":\"Anna\",\"order\":0,\"state\":\"shared\"}]}";
        b.worlds().refresh(null);
        until(10, "listed", () -> b.worlds().worldAt(w.address) != null);
        b.worlds().playing(w.address, b.world(), b.mods());
        until(10, "playing", () -> b.worlds().status().phase() == Worlds.Phase.PLAYING);
        // The game leaves while that save goes, and Ben takes the world meanwhile.
        gate.onPoint = () -> {
            gate.onPoint = null;
            b.worlds().left();
            w.set("holder", java.util.Map.of("member", "m2", "key", java.util.Base64.getEncoder().encodeToString(new byte[32])));
            w.set("term", (Long) w.lock.get("term") + 1);
        };
        List<Worlds.Status> seen = new CopyOnWriteArrayList<>();
        b.worlds().onStatus(seen::add);
        b.worlds().lost();
        until(20, "ended", () -> seen.stream().anyMatch(st -> st.ended() == Worlds.Ended.HOSTED_ELSEWHERE));
        Thread.sleep(500);
        assertEquals(Worlds.Phase.ENDED, b.worlds().status().phase(), "the game left the world: nothing plays in it again");
    }

    @Test
    void aTakeoverThatEndsInTheWorldPlaysOn() throws Exception {
        FakeGate.World w = setUp();
        w.mods = "{\"v\":1,\"game_version\":\"26.4\",\"loader\":\"fabric\",\"loader_version\":\"0.17.2\",\"mods\":[],\"hash\":\"x\"}";
        Started b = benPlaying(w, new Worlds.ModList("26.5", "fabric", "0.17.2", List.of()), UUID.randomUUID());
        List<Worlds.Status> seen = new CopyOnWriteArrayList<>();
        b.worlds().onStatus(seen::add);
        b.worlds().received(Messages.yours(1));
        until(20, "ended", () -> seen.stream().anyMatch(st -> st.ended() == Worlds.Ended.MODS_DIFFER));
        until(10, "playing again", () -> b.worlds().status().phase() == Worlds.Phase.PLAYING);
        // HEAD is heard again: the copy is read.
        Thread.sleep(1_000);
        long reads = calls("GET");
        b.worlds().received(Messages.head(FakeGate.seq16(1) + "-" + FakeGate.seq16(1)));
        until(10, "read", () -> calls("GET") > reads);
        b.worlds().left();
        until(10, "idle", () -> b.worlds().status().phase() == Worlds.Phase.IDLE);
    }

    @Test
    void aRemovedHostClosesTheWorld() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        ((SharedWorlds) a.worlds()).readEvery = 200;
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        w.members.removeIf(m -> m.member().equals("m1"));
        until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.NOT_MEMBER, a.worlds().status().ended());
        assertTrue(a.game().did.contains("close NOT_SHARED"), a.game().did.toString());
    }

    @Test
    void closingDuringASaveWaitsOnNothing() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        CountDownLatch go = new CountDownLatch(1);
        a.game().resumeGate = go;
        a.worlds().saved();
        assertTrue(a.game().scanned.await(20, TimeUnit.SECONDS));
        long at = System.nanoTime();
        a.core().close();
        assertTrue(System.nanoTime() - at < 5_000_000_000L, "closed at once");
        go.countDown();
        Thread.sleep(500);
        assertEquals("m1", w.holder(), "a game that closes says nothing to anyone");
    }

    @Test
    void theApisRefusalsSayWhatTheScreensNeed() {
        Worlds.World listed = WorldList.world(java.util.Map.of("id", "0123456789abcdef0123456789abcdef", "game", "7", "links",
                java.util.Map.of("invite_url", "https://join.example.net/a", "powered_by", false)));
        assertEquals(new com.overlobby.core.Overlobby.Pages("https://join.example.net/a", "", false), listed.pages());
        Api.Refused large = new Api.Refused("too_large", java.util.Map.of("size_limit", (double) (3L << 30), "error",
                java.util.Map.of("code", "too_large", "details", java.util.Map.of("size_limit", (double) (3L << 30)))));
        assertEquals(3L << 30, WorldList.<Worlds.World>refused(large).limit());
        Api.Refused largeTopOnly = new Api.Refused("too_large", java.util.Map.of("size_limit", (double) (2L << 30), "error",
                java.util.Map.of("code", "too_large")));
        assertEquals(2L << 30, WorldList.<Worlds.World>refused(largeTopOnly).limit());
        Api.Refused members = new Api.Refused("limit_reached", java.util.Map.of("error", java.util.Map.of("code", "limit_reached",
                "details", java.util.Map.of("feature", "world_members", "limit", 10.0, "current", 10.0))));
        assertEquals(10, WorldList.<Worlds.World>refused(members).limit());
        Api.Refused worlds = new Api.Refused("limit_reached", java.util.Map.of("error",
                java.util.Map.of("code", "limit_reached", "details", java.util.Map.of("feature", "max_worlds"))));
        assertEquals("limit_reached", WorldList.planLimit(worlds).code);
        Api.Refused games = new Api.Refused("limit_reached", java.util.Map.of("error",
                java.util.Map.of("code", "limit_reached", "details", java.util.Map.of("feature", "max_agents"))));
        assertEquals("plan_limit", WorldList.planLimit(games).code);
    }

    @Test
    void theSizeAskedForIsWhatIsUploaded() throws Exception {
        Path world = folder.resolve("sized");
        Files.createDirectories(world.resolve("region"));
        Files.createDirectories(world.resolve("xaero"));
        Files.write(world.resolve("region/r.0.0.mca"), new byte[100]);
        Files.write(world.resolve("session.lock"), new byte[10]);
        Files.write(world.resolve("xaero/map.bin"), new byte[1000]);
        Files.write(world.resolve("stats.db"), new byte[1000]);
        Files.write(world.resolve("region/" + Scanner.TEMP_PREFIX + "x.tmp"), new byte[1000]);
        Path outside = folder.resolve("outside");
        Files.createDirectories(outside);
        Files.write(outside.resolve("big.dat"), new byte[1000]);
        try {
            Files.createSymbolicLink(world.resolve("data"), outside);
        } catch (java.io.IOException | UnsupportedOperationException e) {
            // No links here: the rest is still counted.
        }
        assertEquals(100, WorldList.uploadSize(world));
    }

    @Test
    void aModListOverTheMessagesCapIsNotSent() {
        assertNull(Messages.mods("x".repeat(Messages.MAX_MODS + 1)));
        assertNotNull(Messages.mods("x".repeat(Messages.MAX_MODS)));
    }

    /** Anna's world is stored with a mark at it, then played on without that being sent, and the game is gone. */
    private Started playedOnSinceTheMark(FakeGate.World w, Started a) throws Exception {
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        w.request("r1", "rollback", java.util.Map.of("mark", w.mark("hour")));
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;
        return start(w, false);
    }

    private static List<Object> results(FakeGate.World w) {
        return w.done.stream().map(d -> (Object) (d.get("request") + " " + d.get("result"))).toList();
    }

    @Test
    void aRewindAskedWhileTheWorldWasClosedComesBeforeItOpens() throws Exception {
        FakeGate.World w = setUp();
        Started b = playedOnSinceTheMark(w, start(w, true));
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("raids", Files.readString(b.world().resolve("data/raids.dat")));
        assertEquals(2, w.lines.size(), "what was not sent went up first, to undo it");
        assertEquals(1, calls("POST /rollback"));
        until(10, "reported", () -> results(w).equals(List.of("r1 done")));
        assertEquals(1, b.game().did.stream().filter(d -> d.equals("open")).count(), b.game().did.toString());
        assertFalse(keptCopy(b.world()));
        // What is played now is unsent again: a game killed here sends it first.
        Files.writeString(b.world().resolve("data/raids.dat"), "after the rewind");
        b.core().close();
        b.game().open = false;
        Started c = start(w, false);
        c.worlds().host(ID, c.world(), c.mods());
        until(20, "hosting a third time", () -> c.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(3, w.lines.size());
        assertEquals("after the rewind", Files.readString(c.world().resolve("data/raids.dat")));
        assertFalse(keptCopy(c.world()));
    }

    @Test
    void aRewindBeforeOpeningKeepsWhatCouldNotGoUp() throws Exception {
        FakeGate.World w = setUp();
        Started b = playedOnSinceTheMark(w, start(w, true));
        w.ceiling = 1;
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("raids", Files.readString(b.world().resolve("data/raids.dat")));
        assertTrue(keptCopy(b.world()), "the only place it is");
        until(10, "reported", () -> results(w).equals(List.of("r1 done")));
    }

    @Test
    void aWorldThatFitsAfterARewindIsSavedAgainAtOnce() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        Started b = playedOnSinceTheMark(w, a);
        Files.write(b.world().resolve("data/big.dat"), new byte[200_000]);
        w.sizeLimit = 100_000;
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertTrue(keptCopy(b.world()));
        assertEquals("", b.worlds().status().save().reason());
        int before = w.lines.size();
        Files.writeString(b.world().resolve("data/raids.dat"), "after the rewind");
        b.worlds().saved();
        until(20, "saved", () -> w.lines.size() == before + 1);
    }

    @Test
    void aWorldNeverUploadedWholeIsNotOpenedWithoutIt() throws Exception {
        FakeGate.World w = setUp();
        w.add("m2", new byte[32], "Ben", "trusted", 1);
        w.set("head", FakeGate.seq16(1) + "-" + FakeGate.seq16(1));
        w.set("next_seq", 2L);
        w.set("last_host", java.util.Map.of("member", "m2", "key", b64(new byte[32]), "name", "Ben"));
        Started b = start(w, true);
        Path notHere = folder.resolve("saves/Not here");
        b.worlds().host(ID, notHere, b.mods());
        until(20, "ended", () -> b.worlds().status().phase() == Worlds.Phase.ENDED);
        assertEquals(Worlds.Ended.FILES_DELETED, b.worlds().status().ended());
        assertEquals("Ben", b.worlds().status().hostName());
        assertEquals(0, calls("POST /claim"));
        assertFalse(Files.exists(notHere));
    }

    @Test
    void aRewindWhoseReportGotLostIsNotDoneTwice() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        gate.failDone.set(1);
        Started b = playedOnSinceTheMark(w, a);
        ((SharedWorlds) b.worlds()).retryFirst = 60_000;
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        until(10, "the report lost", () -> gate.failDone.get() == 0);
        Files.writeString(b.world().resolve("data/raids.dat"), "after the rewind");
        b.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 3 && b.worlds().status().save().savedAt() > 0);
        b.core().close();
        b.game().open = false;
        Started c = start(w, false);
        c.worlds().host(ID, c.world(), c.mods());
        until(20, "hosting a third time", () -> c.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals("after the rewind", Files.readString(c.world().resolve("data/raids.dat")));
        assertEquals(1, calls("POST /rollback"));
        until(10, "reported", () -> results(w).equals(List.of("r1 done")));
    }

    @Test
    void aClaimThatWorkedAfterItWasCancelledIsNobodyElses() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(a.world().resolve("data/raids.dat"), "not sent");
        a.core().close();
        a.game().open = false;
        w.set("holder", null);
        w.set("finished", false);
        w.set("lost_s", 10L);

        Started b = start(w, false);
        gate.afterClaim = () -> {
            gate.afterClaim = null;
            b.worlds().cancel();
            try {
                until(10, "cancelled", () -> b.worlds().status().phase() == Worlds.Phase.ENDED);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "given back", () -> b.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null && w.num("term") == 2);
        w.set("lost_s", 10L);
        b.worlds().host(ID, b.world(), b.mods());
        until(20, "hosting again", () -> b.worlds().status().phase() == Worlds.Phase.HOSTING);
        assertEquals(2, w.lines.size(), "what was played went up");
        assertEquals("not sent", Files.readString(b.world().resolve("data/raids.dat")));
        assertFalse(keptCopy(b.world()));
    }

    @Test
    void aFileOfTheWorldThatCantBeReadDoesNotEndItsSaves() throws Exception {
        FakeGate.World w = setUp();
        Started a = start(w, true);
        Files.createDirectories(a.world().resolve("config"));
        Path config = Files.writeString(a.world().resolve("config/mod.toml"), "stored");
        a.worlds().host(ID, a.world(), a.mods());
        until(20, "hosting", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
        a.worlds().saved();
        until(20, "saved", () -> w.lines.size() == 1 && a.worlds().status().save().savedAt() > 0);
        Files.writeString(config, "changed");
        Files.writeString(a.world().resolve("data/raids.dat"), "later");
        Files.setPosixFilePermissions(config, Set.of());
        Path region = a.world().resolve("region/r.0.0.mca");
        try {
            if (Files.isReadable(config)) return;
            a.worlds().saved();
            until(20, "saved without it", () -> w.lines.size() == 2 && !a.worlds().status().save().failing());
            until(10, "told", () -> a.worlds().status().leftOut().get(0).equals("config/mod.toml (can't be read)"));
            // One the world needs is a save that fails, by name.
            Files.setLastModifiedTime(region, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
            Files.setPosixFilePermissions(region, Set.of());
            a.worlds().saved();
            until(20, "says so", () -> a.worlds().status().save().reason().equals("unreadable"));
            assertEquals("region/r.0.0.mca (can't be read)", a.worlds().status().leftOut().get(1));
            Files.setPosixFilePermissions(region, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            a.worlds().quit();
            until(20, "ended", () -> a.worlds().status().phase() == Worlds.Phase.ENDED && w.holder() == null);
            assertEquals(Boolean.TRUE, w.lock.get("finished"));
            a.game().open = false;
            a.worlds().host(ID, a.world(), a.mods());
            until(20, "hosting again", () -> a.worlds().status().phase() == Worlds.Phase.HOSTING);
            assertFalse(keptCopy(a.world()), "still our copy");
        } finally {
            Files.setPosixFilePermissions(config, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            Files.setPosixFilePermissions(region, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
    }
}
