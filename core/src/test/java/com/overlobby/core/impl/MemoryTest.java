package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.fake.FakeNet;
import com.overlobby.core.fake.FakePop;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What 200 players cost the game's memory. In a program of its own, so that the test's own sockets don't count. */
class MemoryTest {
    @TempDir
    Path folder;

    private record Memory(long heap, long direct, long threads) {}

    private Process program;
    private BufferedReader out;
    private PrintStream in;

    private String line(String start) throws IOException {
        for (String l; (l = out.readLine()) != null; ) if (l.startsWith(start)) return l;
        throw new IOException("it ended");
    }

    private Memory memory() throws IOException {
        in.println("memory");
        String[] f = line("MEMORY ").split(" ");
        return new Memory(Long.parseLong(f[1]), Long.parseLong(f[2]), Long.parseLong(f[3]));
    }

    private static List<SSLSocket> join(FakeNet net, int n) throws Exception {
        List<CompletableFuture<SSLSocket>> coming = new ArrayList<>();
        for (int i = 0; i < n; i++) coming.add(net.pops.get(i % 2).player(1));
        List<SSLSocket> all = new ArrayList<>();
        for (CompletableFuture<SSLSocket> f : coming) all.add(f.get(20, TimeUnit.SECONDS));
        return all;
    }

    @Test
    @Timeout(60)
    void ofTwoHundredPlayers() throws Exception {
        BlockingQueue<Socket> joined = new LinkedBlockingQueue<>();
        try (ServerSocket game = new ServerSocket(0, 300, InetAddress.getByName("127.0.0.1"));
                FakeNet net = new FakeNet(folder, "fra", "lon");
                // Ends first, also when a check failed: a TLS socket can't close while its writer is stuck.
                AutoCloseable end = () -> {
                    if (program != null) program.destroyForcibly();
                }) {
            for (FakePop p : net.pops) p.settings = Map.of(1, 2);
            net.sharedBefore();
            Thread t = new Thread(() -> {
                try {
                    while (true) joined.add(game.accept());
                } catch (IOException e) {
                    // The test is over.
                }
            });
            t.setDaemon(true);
            t.start();

            List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx256m", "-XX:+UseG1GC",
                    "-cp", System.getProperty("cliClasspath")));
            for (String s : System.getProperties().stringPropertyNames()) {
                if (s.startsWith("overlobby.test.")) cmd.add("-D" + s + "=" + System.getProperty(s));
            }
            cmd.addAll(List.of("com.overlobby.cli.OverlobbyCli", "" + game.getLocalPort(), "--folder", folder.resolve("home").toString()));
            Process p = program = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            out = new BufferedReader(new InputStreamReader(p.getInputStream()));
            in = new PrintStream(p.getOutputStream(), true);
            line("STATE OPEN");
            FakeNet.until(10, "both connected", () -> net.pops.stream().allMatch(x -> !x.controls.isEmpty() && x.last().state == 1));

            // Once through, so that classes and caches are there before the first measurement.
            for (SSLSocket s : join(net, 20)) s.close();
            for (int i = 0; i < 20; i++) joined.take().close();
            Thread.sleep(500);
            Memory before = memory();

            List<SSLSocket> players = join(net, 200);
            for (SSLSocket s : players) s.getOutputStream().write(new byte[500]);
            List<Socket> servers = new ArrayList<>();
            for (int i = 0; i < 200; i++) servers.add(joined.poll(10, TimeUnit.SECONDS));
            for (Socket s : servers) s.getInputStream().readNBytes(500);
            Memory quiet = memory();

            // The worst case: nobody takes what is for them, in both directions.
            byte[] much = new byte[12 << 20];
            for (int i = 0; i < 200; i++) {
                for (Socket s : List.of(servers.get(i), players.get(i))) {
                    // Otherwise the kernel keeps up to 4 MB for each, and slows down every connection of a small computer.
                    s.setSendBufferSize(64 * 1024);
                    s.setReceiveBufferSize(64 * 1024);
                    Thread w = new Thread(null, () -> {
                        try {
                            s.getOutputStream().write(much);
                        } catch (IOException e) {
                            // Ended by the test.
                        }
                    }, "writer", 128 * 1024);
                    w.setDaemon(true);
                    w.start();
                }
            }
            Thread.sleep(4_000);
            Memory stuck = memory();

            System.out.printf("per player: %d KB quiet, %d KB with both sides stuck; outside the heap %d KB in all; %d threads%n",
                    (quiet.heap - before.heap) / 200 / 1024, (stuck.heap - before.heap) / 200 / 1024, stuck.direct / 1024, stuck.threads);
            assertTrue(quiet.heap - before.heap < 200 * 60 * 1024, "quiet: " + (quiet.heap - before.heap));
            assertTrue(stuck.heap - before.heap < 200 * 170 * 1024, "stuck: " + (stuck.heap - before.heap));
            assertTrue(stuck.direct < 4 << 20, "outside the heap: " + stuck.direct);
            if (Files.exists(Path.of("/proc/self/status"))) {
                String rss = Files.readAllLines(Path.of("/proc/" + p.pid() + "/status")).stream().filter(l -> l.startsWith("VmRSS")).findFirst().orElse("");
                System.out.println("the whole program: " + rss);
            }
            in.println("quit");
            assertTrue(p.waitFor(5, TimeUnit.SECONDS), "it did not quit");
        } finally {
            for (Socket s : joined) s.close();
        }
    }
}
