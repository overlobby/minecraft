package com.overlobby.shared;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Local;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds what runs next to the game: where its settings say it listens, and only if it answers there
 * as itself. Looks often in the first minutes, as everything starts in its own time.
 */
final class Nearby {
    private static final String BLUEMAP = "bluemap";
    private static final String DYNMAP = "dynmap";
    /** An IPv4 or IPv6 address, written out. */
    private static final Pattern LITERAL = Pattern.compile("N(\\.N){3}|[0-9a-fA-F:][0-9a-fA-F:.]*:[0-9a-fA-F:.]*|:[0-9a-fA-F:.]*".replace("N", "(25[0-5]|(2[0-4]|1?[0-9])?[0-9])"));
    private static final int ANSWER_WITHIN_MS = 2_000;
    /** Looks before we say that Geyser doesn't answer. */
    private static final int PATIENCE = 6;

    private final Path game;
    private final boolean server;
    private final int gamePort;
    private final BiConsumer<String, Local> found;
    private final Consumer<String> advice;
    private final Map<String, Local> known = new HashMap<>();
    private final Thread thread;
    private int looks;
    private String advised = "";

    /**
     * @param game   the folder the game runs in
     * @param found  a profile and where it is
     * @param advice the key of a text: why Bedrock players can't join; empty once they can
     */
    Nearby(Path game, boolean server, int gamePort, BiConsumer<String, Local> found, Consumer<String> advice) {
        this.game = game;
        this.server = server;
        this.gamePort = gamePort;
        this.found = found;
        this.advice = advice;
        thread = new Thread(this::run, "Overlobby nearby");
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void stop() {
        thread.interrupt();
    }

    private void run() {
        try {
            while (true) {
                try {
                    look();
                } catch (RuntimeException e) {
                    // A file changed while it was read, for example. The next look may work.
                }
                Thread.sleep(looks < 12 ? 10_000 : 300_000);
            }
        } catch (InterruptedException e) {
            // Over.
        }
    }

    void look() {
        looks++;
        if (server) {
            geyser();
            for (String plugin : List.of("Votifier", "NuVotifier", "VotifierPlus")) votes(config("plugins/" + plugin + "/config.yml"));
        }
        map(BLUEMAP, first("plugins/BlueMap/webserver.conf", "config/bluemap/webserver.conf"), "enabled", "ip", "port", 8100);
        map(DYNMAP, first("plugins/dynmap/configuration.txt", "dynmap/configuration.txt"), "", "webserver-bindaddress", "webserver-port", 8123);
    }

    private void is(String profile, Local at) {
        // Never taken back: if it is gone, nobody gets there, and if it was only busy, nobody is cut off.
        if (!at.equals(known.put(profile, at))) found.accept(profile, at);
    }

    // Geyser.

    private void geyser() {
        Map<String, String> c = null;
        for (String folder : List.of("plugins", "config")) {
            try (Stream<Path> all = Files.list(game.resolve(folder))) {
                // Its program is there too, with nearly the same name.
                Path at = all.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("geyser-"))
                        .map(p -> p.resolve("config.yml")).filter(Files::isRegularFile).findFirst().orElse(null);
                if (c == null && at != null) c = config(at);
            } catch (IOException e) {
                // No such folder.
            }
        }
        if (c == null) return;
        // Hosting companies set these for the whole program; Geyser reads them too.
        String given = System.getProperty("geyserUdpPort", System.getProperty("pluginUdpPort", ""));
        boolean same = given.equals("server") || given.isEmpty() && Boolean.parseBoolean(c.get("bedrock.clone-remote-port"));
        int port = same ? gamePort : number(given, number(c.get("bedrock.port"), 19132));
        int joins = number(System.getProperty("geyserSignalingPort"), port);
        int play = number(c.get("bedrock.webrtc-port"), port);
        String mode = System.getProperty("geyserSignalingMode", c.getOrDefault("bedrock.signaling.mode", "builtin"));
        String wrong = mode.equalsIgnoreCase("nxs") ? "server.geyser.mode"
                : joins == gamePort ? "server.geyser.port"
                : !c.getOrDefault("bedrock.signaling.builtin.https.certificate", "").isEmpty() ? "server.geyser.https" : "";
        if (wrong.isEmpty() && !known.containsKey(Overlobby.BEDROCK)) {
            InetAddress host = host(System.getProperty("geyserUdpAddress", System.getProperty("pluginUdpAddress", c.get("bedrock.address"))));
            InetSocketAddress at = new InetSocketAddress(host, joins);
            String answer = ask(at, "GET /v1/join HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n", 12);
            if (answer.matches("HTTP/1\\.[01] 200")) is(Overlobby.BEDROCK, new Local(at, new InetSocketAddress(host, play)));
            else if (looks >= PATIENCE) wrong = "server.geyser.silent";
        }
        if (!wrong.equals(advised)) advice.accept(wrong);
        advised = wrong;
    }

    private void votes(Map<String, String> c) {
        int port = c == null ? 0 : number(c.get("port"), 8192);
        if (port == 0) return;
        InetSocketAddress at = new InetSocketAddress(host(c.get("host")), port);
        Local here = new Local(at, null);
        if (here.equals(known.get(Overlobby.VOTES))) return;
        if (ask(at, "", 9).equals("VOTIFIER ")) is(Overlobby.VOTES, here);
    }

    private void map(String profile, Map<String, String> c, String enabled, String address, String port, int usual) {
        if (c == null || "false".equals(c.get(enabled)) || "true".equals(c.get("disable-webserver"))) return;
        InetSocketAddress at = new InetSocketAddress(host(c.get(address)), number(c.get(port), usual));
        Local here = new Local(at, null);
        if (here.equals(known.get(profile))) return;
        if (ask(at, "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n", 5).equals("HTTP/")) is(profile, here);
    }

    /** The first {@code n} characters it says, or less. */
    private static String ask(InetSocketAddress at, String hello, int n) {
        try (Socket s = new Socket()) {
            s.connect(at, ANSWER_WITHIN_MS);
            s.setSoTimeout(ANSWER_WITHIN_MS);
            s.getOutputStream().write(hello.getBytes(StandardCharsets.US_ASCII));
            InputStream in = s.getInputStream();
            return new String(in.readNBytes(n), StandardCharsets.US_ASCII);
        } catch (IOException e) {
            return "";
        }
    }

    /** An address of this computer as it is, and this computer for all else: nothing on another one is put online. */
    static InetAddress host(String address) {
        try {
            // Never a name, which would be looked up.
            if (address != null && LITERAL.matcher(address).matches()) {
                InetAddress a = InetAddress.getByName(address);
                if (a.isLoopbackAddress() || !a.isAnyLocalAddress() && NetworkInterface.getByInetAddress(a) != null) return a;
            }
        } catch (IOException e) {
            // Not an address.
        }
        return new InetSocketAddress("127.0.0.1", 0).getAddress();
    }

    private static int number(String s, int otherwise) {
        try {
            int n = s == null ? 0 : Integer.parseInt(s);
            return n > 0 && n < 65536 ? n : otherwise;
        } catch (NumberFormatException e) {
            return otherwise;
        }
    }

    private Map<String, String> first(String... paths) {
        for (String path : paths) {
            Map<String, String> c = config(path);
            if (c != null) return c;
        }
        return null;
    }

    private Map<String, String> config(String path) {
        return config(game.resolve(path));
    }

    private static Map<String, String> config(Path file) {
        try {
            return Files.isRegularFile(file) ? read(Files.readAllLines(file)) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * As much of YAML and HOCON as these files need: {@code name: value}, and names inside names by how
     * far in they are.
     */
    static Map<String, String> read(List<String> lines) {
        Map<String, String> all = new HashMap<>();
        String[] names = new String[16];
        int[] depths = new int[16];
        int n = 0;
        for (String line : lines) {
            String text = line.strip();
            int at = text.indexOf(':');
            if (at < 0) at = text.indexOf('=');
            if (at < 1 || text.startsWith("#") || text.startsWith("-") || text.startsWith("//")) continue;
            int depth = line.indexOf(text.charAt(0));
            while (n > 0 && depths[n - 1] >= depth) n--;
            if (n == names.length) continue;
            names[n] = text.substring(0, at).strip();
            depths[n++] = depth;
            String value = text.substring(at + 1).strip();
            if (value.startsWith("\"") || value.startsWith("'")) {
                int end = value.indexOf(value.charAt(0), 1);
                value = end < 0 ? "" : value.substring(1, end);
            } else {
                value = value.split("\\s#", 2)[0].strip();
                if (value.startsWith("#")) value = "";
            }
            all.put(String.join(".", Arrays.copyOf(names, n)), value);
        }
        return all;
    }
}
