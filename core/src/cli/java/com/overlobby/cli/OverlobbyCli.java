package com.overlobby.cli;

import com.overlobby.core.Overlobby;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shares a local TCP port through the core, for end-to-end tests without the game. Not shipped.
 *
 * <p>Every change is one line: {@code STATE <phase> <problem> <address or -> <site in use or ->
 * <site of the backup or -> <voice address or -> <voice works>}. The log goes to stderr.
 *
 * <p>Commands on stdin, one a line: {@code open [port]}, {@code close}, {@code site [name]},
 * {@code voice [port]}, {@code beside <profile> <port>} (on both transports), {@code signin [discord]} (prints {@code LINK <url>}), {@code pages}, {@code locations}, {@code
 * memory}, {@code quit}. The end of stdin is not the end of the program.
 */
public final class OverlobbyCli {
    private OverlobbyCli() {}

    public static void main(String[] args) throws IOException {
        int port = 0;
        Map<String, String> beside = new LinkedHashMap<>();
        Path folder = Path.of("overlobby-cli");
        String site = null;
        Overlobby.Kind kind = Overlobby.Kind.WORLD;
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--folder" -> folder = Path.of(args[++i]);
                    case "--voice" -> beside.put(Overlobby.VOICE, String.valueOf(Integer.parseInt(args[++i])));
                    case "--beside" -> beside.put(args[++i], String.valueOf(Integer.parseInt(args[++i])));
                    case "--site" -> site = args[++i];
                    case "--server" -> kind = Overlobby.Kind.SERVER;
                    default -> port = Integer.parseInt(args[i]);
                }
            }
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            port = 0;
        }
        if (port == 0) {
            System.err.println("usage: OverlobbyCli <game port> [--folder dir] [--voice port] [--beside profile port]... [--site name] [--server]");
            System.exit(2);
        }

        Overlobby o = Overlobby.create(new Overlobby.Setup(kind, folder, "0.0.0", "cli", "cli", new Overlobby.Log() {
            @Override
            public void info(String message) {
                System.err.println(message);
            }

            @Override
            public void warn(String message) {
                System.err.println("warning: " + message);
            }
        }));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> quit(o)));
        String[] last = {""};
        o.onChange(s -> {
            String line = line(s);
            if (!line.equals(last[0])) System.out.println(line);
            last[0] = line;
        });
        if (site != null) o.chooseLocation(site);
        beside.forEach((profile, at) -> beside(o, profile, at));
        o.open(port);

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) {
            String[] w = line.strip().split("\\s+", 2);
            String rest = w.length > 1 ? w[1] : "";
            switch (w[0]) {
                case "open" -> o.open(rest.isEmpty() ? port : Integer.parseInt(rest));
                case "close" -> o.closeGame();
                case "site" -> o.chooseLocation(rest);
                case "voice" -> beside(o, Overlobby.VOICE, rest);
                case "beside" -> beside(o, rest.split(" ")[0], rest.contains(" ") ? rest.split(" ")[1] : "");
                case "signin" -> o.signIn(url -> System.out.println("LINK " + url), () -> {}, rest.equals("discord"));
                case "pages" -> System.out.println("PAGES " + o.pages());
                case "locations" -> o.state().locations().forEach(l -> System.out.println("LOCATION " + l.site() + " "
                        + (l.pingMs().isPresent() ? l.pingMs().getAsInt() : "-") + " " + l.use() + " " + l.name()));
                case "memory" -> memory();
                case "quit" -> System.exit(0);
                default -> System.err.println("unknown command");
            }
        }
        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            System.exit(0);
        }
    }

    private static void beside(Overlobby o, String profile, String port) {
        InetSocketAddress at = port.isEmpty() ? null : new InetSocketAddress("127.0.0.1", Integer.parseInt(port));
        o.beside(profile, at == null ? null : new Overlobby.Local(at, at));
    }

    /** The program must live until the goodbyes are out. */
    private static void quit(Overlobby o) {
        o.close();
        long end = System.nanoTime() + 1_000_000_000L;
        while (System.nanoTime() < end && Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("Overlobby"))) {
            Thread.onSpinWait();
        }
    }

    private static String line(Overlobby.State s) {
        String use = "-";
        String backup = "-";
        for (Overlobby.Location l : s.locations()) {
            if (l.use() == Overlobby.Use.IN_USE) use = l.site();
            if (l.use() == Overlobby.Use.BACKUP) backup = l.site();
        }
        return String.join(" ", "STATE", s.phase().name(), s.problem().name(), s.address().isEmpty() ? "-" : s.address(), use, backup,
                s.extra(Overlobby.VOICE).map(Overlobby.Extra::address).orElse("-"), String.valueOf(s.extra(Overlobby.VOICE).filter(Overlobby.Extra::working).isPresent()));
    }

    /** {@code MEMORY <heap in use after a collection> <buffers outside the heap> <threads>}, in bytes. */
    private static void memory() {
        for (int i = 0; i < 3; i++) System.gc();
        Runtime r = Runtime.getRuntime();
        long direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(b -> b.getName().equals("direct"))
                .mapToLong(BufferPoolMXBean::getMemoryUsed)
                .sum();
        System.out.println("MEMORY " + (r.totalMemory() - r.freeMemory()) + " " + direct + " "
                + Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("Overlobby")).count());
    }
}
