package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Local;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class NearbyTest {
    private static final int GAME = 25565;

    @TempDir
    Path game;

    private final Map<String, Local> found = new TreeMap<>();
    private final List<String> advice = new ArrayList<>();

    private Nearby nearby(boolean server) {
        return new Nearby(game, server, GAME, found::put, advice::add);
    }

    private void file(String path, String text) throws Exception {
        Files.createDirectories(game.resolve(path).getParent());
        Files.writeString(game.resolve(path), text);
    }

    /** Says this to everyone who comes. */
    private static int says(String text) throws Exception {
        ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    try (Socket s = server.accept()) {
                        s.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
                        s.shutdownOutput();
                        s.getInputStream().readAllBytes();
                    }
                }
            } catch (java.io.IOException e) {
                // Over.
            }
        });
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    private static InetSocketAddress at(int port) {
        return new InetSocketAddress("127.0.0.1", port);
    }

    private static String geyser(String port, String clone, String mode) {
        return "bedrock:\n  # The port\n  address: 0.0.0.0\n\n  port: " + port + "\n  webrtc-port: 0\n  clone-remote-port: " + clone
                + "\n  signaling:\n    mode: " + mode + "\n    builtin:\n      https:\n        certificate: ''\njava:\n  port: 1\n";
    }

    @Test
    void findsWhatAnswersAsItself() throws Exception {
        int geyser = says("HTTP/1.1 200 OK\r\n\r\n{}");
        int votes = says("VOTIFIER 2 x\n");
        int map = says("HTTP/1.1 200 OK\r\n\r\n");
        file("plugins/Geyser-Spigot.jar", "");
        file("plugins/Geyser-Spigot/config.yml", geyser("" + geyser, "false", "builtin"));
        file("plugins/Votifier/config.yml", "host: 0.0.0.0\nport: " + votes + " # usual 8192\n");
        // Something else has the port in its settings.
        file("plugins/VotifierPlus/config.yml", "port: " + map);
        file("plugins/BlueMap/webserver.conf", "enabled: true\nwebroot: \"bluemap/web\"\nport: " + map + "\n");
        file("plugins/dynmap/configuration.txt", "disable-webserver: true\nwebserver-port: " + map);
        nearby(true).look();
        assertEquals(Map.of(
                Overlobby.BEDROCK, new Local(at(geyser), at(geyser)),
                Overlobby.VOTES, new Local(at(votes), null),
                "bluemap", new Local(at(map), null)), found);
        assertEquals(List.of(), advice);

        found.clear();
        nearby(false).look();
        assertEquals(List.of("bluemap"), List.copyOf(found.keySet()), "a world has only a map");
    }

    @Test
    void onlyOnThisComputer() {
        assertEquals("127.0.0.5", Nearby.host("127.0.0.5").getHostAddress());
        for (String other : new String[] {null, "", "0.0.0.0", "::", "192.0.2.1", "localhost", "maps.example.com", "1.2.3.999", "'"}) {
            assertEquals("127.0.0.1", Nearby.host(other).getHostAddress(), other);
        }
    }

    @Test
    void saysWhatToChangeForBedrockPlayers() throws Exception {
        String path = "config/Geyser-Fabric/config.yml";
        file(path, geyser("19132", "true", "builtin"));
        Nearby n = nearby(true);
        n.look();
        n.look();
        assertEquals(List.of("server.geyser.port"), advice, "once");
        file(path, geyser("1", "false", "nxs"));
        n.look();
        file(path, geyser("1", "false", "hybrid"));
        for (int i = 0; i < 5; i++) n.look();
        assertEquals(List.of("server.geyser.port", "server.geyser.mode", "", "server.geyser.silent"), advice);
        file(path, geyser("" + says("HTTP/1.1 200 OK\r\n\r\n{}"), "false", "hybrid"));
        n.look();
        assertEquals("", advice.get(4));
        advice.forEach(key -> assertEquals(false, !key.isEmpty() && Words.get(key).equals(key), key));
    }
}
