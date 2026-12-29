package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import com.overlobby.core.Overlobby.Use;
import com.overlobby.core.fake.FakeNet;
import com.overlobby.core.fake.FakePop;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A game, and locations and an API written from PROTOCOL.md for the whole core to talk to. */
@Timeout(60)
abstract class WholeCore {
    static final String ADDRESS = "cozy-otter-4821.example.net";

    @TempDir
    Path folder;

    ServerSocket game;
    final BlockingQueue<Socket> joined = new LinkedBlockingQueue<>();
    FakeNet net;

    private Thread gameThread;

    @BeforeEach
    void startGame() throws IOException {
        game = new ServerSocket(0, 300, InetAddress.getByName("127.0.0.1"));
        ServerSocket g = game;
        gameThread = new Thread(() -> {
            try {
                while (true) joined.add(g.accept());
            } catch (IOException e) {
                // The test is over.
            }
        }, "game");
        gameThread.setDaemon(true);
        gameThread.start();
    }

    /** The port still takes connections until the thread waiting in accept() has left it. */
    void stopGame() throws Exception {
        game.close();
        gameThread.join();
    }

    /** For what takes long. Before anything is started, as the clock jumps. */
    static void timeRuns(int times) {
        Loop.speed = times;
    }

    @AfterEach
    void stop() throws Exception {
        try {
            if (net != null) {
                net.close();
                noSecretsIn(net);
            }
            game.close();
            for (Socket s : joined) s.close();
            until(2, "ended all threads", () -> threads().isEmpty());
        } finally {
            Loop.speed = 1;
        }
    }

    static List<String> threads() {
        return Thread.getAllStackTraces().keySet().stream().map(Thread::getName).filter(n -> n.startsWith("Overlobby")).toList();
    }

    /** Whatever a test did, the log can be shown to anybody. */
    private static void noSecretsIn(FakeNet net) throws Exception {
        String log = String.join("\n", net.log);
        for (String s : net.api.tokens.keySet()) assertFalse(log.contains(s), "token");
        assertFalse(log.contains("#abc"), "sign-in link");
        assertFalse(log.matches("(?s).*\\d+\\.\\d+\\.\\d+\\.\\d+.*"), "an IP address: " + log);
        if (!net.api.lastKey.isEmpty()) {
            assertFalse(log.contains(net.api.lastKey));
            assertFalse(log.contains(Base64.getEncoder().encodeToString(HexFormat.of().parseHex(net.api.lastKey))));
        }
        assertFalse(log.contains("Unexpected"), log);
    }

    FakeNet net(String... sites) throws Exception {
        net = new FakeNet(folder, sites);
        return net;
    }

    /** The locations have mods keep two links. */
    void two() {
        for (FakePop p : net.pops) p.settings = Map.of(1, 2);
    }

    Overlobby open() throws Exception {
        Overlobby o = net.core();
        o.open(game.getLocalPort());
        return o;
    }

    static boolean shared(State s) {
        return s.phase() == Phase.OPEN && s.locations().stream().anyMatch(l -> l.use() == Use.IN_USE);
    }

    static boolean withBackup(State s) {
        return shared(s) && s.locations().stream().anyMatch(l -> l.use() == Use.BACKUP);
    }

    FakePop inUse() {
        return net.pops.stream().filter(p -> !p.controls.isEmpty() && p.last().role == 1).findFirst().orElse(null);
    }

    static void write(Socket s, String text) throws IOException {
        s.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
        s.getOutputStream().flush();
    }

    static String read(Socket s, int n) throws IOException {
        s.setSoTimeout(10_000);
        byte[] b = new byte[n];
        new DataInputStream(s.getInputStream()).readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** Through the location in use. The mod knows which one that is a moment before the location does. */
    SSLSocket join() throws Exception {
        FakeNet.until(5, "in use", () -> inUse() != null);
        return join(inUse());
    }

    SSLSocket join(FakePop p) throws Exception {
        return p.player(1).get(10, TimeUnit.SECONDS);
    }
}
