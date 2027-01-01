package com.overlobby.shared;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Extra;
import com.overlobby.core.Overlobby.Location;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.State;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What a server without screens says in its console, and its {@code /overlobby} command. */
public final class ServerSide {
    /** What differs between a plugin and a mod. Called on any thread. */
    public interface Game {
        void print(String line);

        Optional<Person> online(String name);

        /** @param key of the text they read, in their own language */
        void kick(UUID id, String key);
    }

    public static final List<String> COMMANDS = List.of("status", "link", "location", "block", "unblock");

    /** The address of everyone who joins through us, on a server that can't be told the real one. */
    private static final String EVERYONE = "127.0.0.1";

    private final Game game;
    private final Settings settings;
    private Sharing sharing;
    private String lastAddress = "";
    private String lastLine = "";
    private String lastAccount = "";
    private boolean hintShown;
    /** The hint was shown again, or for the first time, when the address was about to end. */
    private boolean endShown;
    /** What is next to the game and online, as it was last said. */
    private Set<String> lastExtras = Set.of();
    /** Why Bedrock players can't join, or empty. */
    private volatile String bedrock = "";

    public ServerSide(Game game, Settings settings) {
        this.game = game;
        this.settings = settings;
    }

    /** @param listensOn the address the server is tied to, or empty */
    public void start(Sharing with, int port, String listensOn, boolean checksAccounts, boolean checksLogin) {
        sharing = with;
        forgetLink();
        boolean reachable = listensOn == null || Set.of("", "0.0.0.0", "127.0.0.1", "localhost", "::").contains(listensOn);
        String refused = !settings.enabled() ? "server.off"
                : !checksAccounts ? "refuse.accounts.server"
                : !reachable ? "refuse.address"
                : preventsProxies() ? "refuse.proxy"
                : !checksLogin ? "refuse.login"
                : !sharing.people().readable() ? "refuse.people" : null;
        if (refused != null) {
            game.print(Words.get(refused));
            return;
        }
        if (!settings.location().isEmpty()) sharing.chooseLocation(settings.location());
        sharing.advice(key -> {
            bedrock = key;
            if (!key.isEmpty()) game.print(Words.get(key));
        });
        sharing.open(port);
    }

    /**
     * That setting makes Minecraft's login service compare the player's address with the one the
     * server sees, which is always this computer's.
     */
    private static boolean preventsProxies() {
        Properties server = new Properties();
        try (Reader in = Files.newBufferedReader(Path.of("server.properties"))) {
            server.load(in);
        } catch (IOException | IllegalArgumentException e) {
            // Not there or not readable: then it has its usual value.
        }
        return Boolean.parseBoolean(server.getProperty("prevent-proxy-connections", "false").trim());
    }

    /**
     * Our connections come from this computer, so banning its address would shut out everyone who
     * joins through us, now or after a restart.
     *
     * @param command as typed, with or without a slash
     * @param address of a player who is on, or empty
     */
    public static boolean bansEveryone(String command, Function<String, Optional<InetAddress>> address) {
        String[] words = command.trim().split("\\s+", 3);
        String name = words[0].toLowerCase(Locale.ROOT).replaceFirst("^/", "").replaceFirst("^[a-z0-9_.-]+:", "");
        if (words.length < 2 || !Set.of("ban-ip", "banip", "ipban", "tempbanip").contains(name)) return false;
        return isThisComputer(words[1]) || address.apply(words[1]).filter(InetAddress::isLoopbackAddress).isPresent();
    }

    /** From before, or by a plugin or command that {@link #bansEveryone} doesn't know. */
    public void letEveryoneBackIn(Predicate<String> banned, Consumer<String> unban) {
        if (sharing == null || !sharing.isShared() || !banned.test(EVERYONE)) return;
        unban.accept(EVERYONE);
        game.print(Words.get("server.unban_ip"));
    }

    public static boolean isThisComputer(String address) {
        return address.matches("127\\.\\d+\\.\\d+\\.\\d+") || address.equals("::1");
    }

    /** Says what is new, once. */
    public synchronized void changed(State state) {
        if (state.phase() == Phase.OPEN && !state.address().equals(lastAddress)) {
            lastAddress = state.address();
            game.print(Words.get("server.address", state.address()));
        }
        if (state.phase() == Phase.OPEN) {
            Set<String> now = state.extras().stream().filter(Extra::working).map(ServerSide::line)
                    .filter(text -> !text.isEmpty()).collect(Collectors.toCollection(TreeSet::new));
            // Adds up, so that a short break doesn't say it all again.
            now.removeAll(lastExtras);
            now.forEach(game::print);
            now.addAll(lastExtras);
            lastExtras = now;
        }
        String line = line(state);
        boolean wrong = state.phase() == Phase.PROBLEM || state.phase() == Phase.SIGN_IN;
        if (!line.equals(lastLine) && (wrong || (state.phase() == Phase.OPEN && !lastLine.isEmpty()))) {
            game.print(line);
        }
        lastLine = wrong ? line : "";
        if (!state.account().isEmpty() && !state.account().equals(lastAccount)) {
            game.print(Words.get("server.signed_in", Words.clean(state.account(), 64)));
            forgetLink();
        }
        lastAccount = state.account();
        boolean guest = state.account().isEmpty()
                && (state.phase() == Phase.SIGN_IN || (state.phase() == Phase.OPEN && state.guestUntil() != 0));
        // Never the link by itself: consoles are pasted in public, and whoever opens it owns the address.
        long now = System.currentTimeMillis() / 1000;
        boolean ends = !Words.endsSoon(state, now).isEmpty();
        if (guest && (!hintShown || ends && !endShown)) {
            hintShown = true;
            endShown = ends;
            String left = Words.daysLeft(state, now);
            game.print((left + " " + Words.get("server.hint")).trim());
        }
    }

    /** A server has no button to press again. */
    private static String line(State state) {
        return switch (state.phase() == Phase.PROBLEM ? state.problem() : Problem.NONE) {
            case DELETED -> Words.get("server.deleted");
            case NO_ROOM -> Words.get("server.no_room");
            default -> Words.status(state);
        };
    }

    /** Where people reach something next to the game; voice chat tells them itself. */
    private static String line(Extra extra) {
        String address = Words.clean(extra.address(), 300);
        return switch (extra.profile()) {
            case Overlobby.VOICE -> "";
            case Overlobby.BEDROCK -> Words.get("server.bedrock", address);
            case Overlobby.VOTES -> Words.get("server.votes", address);
            default -> Words.get("server.page", address);
        };
    }

    private Path linkFile() {
        return sharing.folder().resolve("sign-in-link.txt");
    }

    private void forgetLink() {
        try {
            Files.deleteIfExists(linkFile());
        } catch (IOException e) {
            // It works once and not for long.
        }
    }

    /**
     * Whoever opens the link owns the address. So it isn't in the log file, and not in the chat either,
     * which every player's game writes to a log. The file is for servers whose terminal nobody sees.
     */
    private void showLink(URI link) {
        try {
            Folders.createPrivate(sharing.folder());
            Folders.writePrivate(linkFile(), link + System.lineSeparator());
        } catch (IOException e) {
            game.print(Words.get("server.link.no_file", linkFile()));
        }
        try {
            FileOutputStream terminal = new FileOutputStream(FileDescriptor.out);
            terminal.write(("[Overlobby] " + Words.get("server.link", link) + System.lineSeparator())
                    .getBytes(StandardCharsets.UTF_8));
            terminal.flush();
        } catch (IOException e) {
            // No terminal, so nobody to show it to.
        }
    }

    public void command(String[] words, Consumer<String> reply) {
        String what = words.length == 0 ? "status" : words[0].toLowerCase(Locale.ROOT);
        String value = words.length < 2 ? "" : words[1];
        // Switched off, nothing is sent to us: these would start the core, and a link asks our API.
        if (!settings.enabled() && Set.of("status", "link", "location").contains(what)) {
            reply.accept(Words.get("server.off"));
            return;
        }
        State state = sharing.state();
        switch (what) {
            case "status" -> status(state, reply);
            case "link" -> {
                if (!state.account().isEmpty()) {
                    reply.accept(Words.get("server.no_guest", Words.clean(state.account(), 64)));
                } else {
                    sharing.signIn(this::showLink);
                    reply.accept(Words.get("server.link.where", linkFile()));
                }
            }
            case "location" -> location(state, value.toLowerCase(Locale.ROOT), reply);
            case "block" -> block(value, reply);
            case "unblock" -> {
                Optional<Person> person = sharing.people().blocked().stream()
                        .filter(one -> one.name().equalsIgnoreCase(value) || one.id().toString().equals(value))
                        .findFirst();
                person.ifPresent(one -> sharing.people().unblock(one.id()));
                reply.accept(person.map(one -> Words.get("server.unblock.done", label(one)))
                        .orElse(Words.get("server.who")));
            }
            default -> reply.accept(Words.get("server.usage"));
        }
    }

    private void status(State state, Consumer<String> reply) {
        reply.accept(line(state));
        if (!state.address().isEmpty()) reply.accept(Words.get("server.address", state.address()));
        for (Extra extra : state.extras()) {
            boolean udp = extra.profile().equals(Overlobby.VOICE) || extra.profile().equals(Overlobby.BEDROCK);
            if (extra.working()) {
                if (!line(extra).isEmpty()) reply.accept(line(extra));
            } else if (udp && state.phase() == Phase.OPEN && sharing.has(extra.profile())) {
                reply.accept(Words.get(extra.profile().equals(Overlobby.VOICE) ? "friends.voice" : "server.bedrock.no_udp"));
            }
        }
        if (!bedrock.isEmpty()) reply.accept(Words.get(bedrock));
        for (String map : List.of("bluemap", "dynmap")) {
            if (sharing.has(map) && state.extra(map).isEmpty()) reply.accept(Words.get("server.map", Words.get("map." + map)));
        }
        String left = Words.daysLeft(state, System.currentTimeMillis() / 1000);
        if (!left.isEmpty()) reply.accept(left);
        if (!sharing.locationInUse().isEmpty()) {
            reply.accept(Words.get("server.location", sharing.locationInUse()));
        }
        String blocked = sharing.people().blocked().stream().map(ServerSide::label).collect(Collectors.joining(", "));
        reply.accept(blocked.isEmpty() ? Words.get("server.blocked.nobody") : Words.get("server.blocked", blocked));
        if (!state.newerVersion().isEmpty()) {
            reply.accept(Words.get("friends.update", Words.clean(state.newerVersion(), 20)));
        }
    }

    private void location(State state, String site, Consumer<String> reply) {
        String sites = state.locations().stream().map(Location::site).collect(Collectors.joining(", "));
        if (site.isEmpty()) {
            reply.accept(Words.get("server.location.choose", sites));
            return;
        }
        boolean auto = site.equals("auto");
        Optional<Location> chosen =
                state.locations().stream().filter(one -> one.site().equalsIgnoreCase(site)).findFirst();
        if (!auto && chosen.isEmpty()) {
            reply.accept(Words.get("server.location.unknown", sites));
            return;
        }
        String id = auto ? "" : chosen.get().site();
        settings.location(id);
        sharing.chooseLocation(id);
        reply.accept(Words.get("server.location",
                auto ? Words.get("location.automatic") : Words.clean(chosen.get().name(), 40)));
    }

    private void block(String who, Consumer<String> reply) {
        Optional<Person> person = game.online(who);
        if (person.isEmpty()) {
            try {
                person = Optional.of(new Person(UUID.fromString(who), ""));
            } catch (IllegalArgumentException e) {
                reply.accept(Words.get("server.who"));
                return;
            }
        }
        sharing.people().block(person.get());
        game.kick(person.get().id(), "join.blocked");
        reply.accept(Words.get("server.block.done", label(person.get())));
    }

    private static String label(Person person) {
        return person.name().isEmpty() ? person.id().toString() : person.name();
    }

    public List<String> complete(String[] words) {
        Stream<String> all = words.length <= 1 ? COMMANDS.stream() : switch (words[0]) {
            case "location" -> Stream.concat(
                    Stream.of("auto"), sharing.state().locations().stream().map(Location::site));
            case "unblock" -> sharing.people().blocked().stream().map(ServerSide::label);
            default -> Stream.empty();
        };
        String typed = words.length == 0 ? "" : words[words.length - 1].toLowerCase(Locale.ROOT);
        return all.filter(one -> one.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }
}
