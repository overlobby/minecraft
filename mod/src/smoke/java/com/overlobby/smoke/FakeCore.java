package com.overlobby.smoke;

import com.overlobby.core.Overlobby;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A core without a network: says what the real one would, and writes down what it was told. */
final class FakeCore implements Overlobby {
    static volatile FakeCore last;
    static final List<String> CALLS = new CopyOnWriteArrayList<>();

    private final List<Consumer<State>> listeners = new CopyOnWriteArrayList<>();
    private final boolean server;
    private volatile State state;
    private volatile boolean voice;
    /** What a bug report is answered: a code, or empty once it was taken. */
    static volatile String reportAnswer = "";
    /** Not for a host with the paid plan. */
    volatile boolean poweredBy = true;
    /** Signed in as this account; empty: a guest. Set by the smoke test, or by "Sign in". */
    private volatile String account = System.getProperty("overlobby.smoke.account", "");

    FakeCore(Setup setup) {
        last = this;
        server = setup.kind() == Kind.SERVER;
        note("create " + setup.kind() + " " + setup.modVersion() + " " + setup.minecraftVersion() + " "
                + setup.loader() + " " + setup.folder());
        state = make(Phase.CLOSED, Problem.NONE, "", "");
    }

    private static void note(String call) {
        CALLS.add(call);
        System.out.println("[fake core] " + call);
    }

    private State make(Phase phase, Problem problem, String address, String site) {
        long in5Days = System.currentTimeMillis() / 1000 + 5 * 86_400 + 3_600;
        boolean open = phase == Phase.OPEN;
        List<Location> locations = List.of(
                new Location("lon", "London", OptionalInt.of(12), open ? Use.IN_USE : Use.NONE),
                new Location("fra", "Frankfurt", OptionalInt.of(21), open ? Use.BACKUP : Use.NONE),
                new Location("nyc", "New York", OptionalInt.of(78), Use.NONE),
                new Location("sin", "Singapore", OptionalInt.empty(), Use.NONE));
        return new State(phase, problem, address, address.isEmpty() || !account.isEmpty() ? 0 : in5Days, account,
                phase == Phase.CLOSED ? List.of() : locations, site,
                open && voice ? List.of(new Extra(VOICE, "voice.example.com:4242", true)) : List.of(), "");
    }

    void push(Phase phase, Problem problem) {
        String address = phase == Phase.CLOSED || phase == Phase.STARTING ? state.address()
                : "cozy-otter-4821.play.example.com";
        set(make(phase, problem, address, state.chosenSite()));
    }

    /** The person signed in, as the API would say once they finished in the browser. */
    void signedIn(String as) {
        account = as;
        set(make(state.phase(), state.problem(), state.address(), state.chosenSite()));
    }

    String account() {
        return account;
    }

    void newer(String version) {
        State s = state;
        set(new State(s.phase(), s.problem(), s.address(), s.guestUntil(), s.account(), s.locations(),
                s.chosenSite(), s.extras(), version));
    }

    private void set(State next) {
        state = next;
        CompletableFuture.runAsync(() -> listeners.forEach(one -> one.accept(next)));
    }

    private void later(Runnable what) {
        CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS).execute(what);
    }

    @Override
    public void open(int gamePort) {
        note("open " + gamePort);
        push(Phase.STARTING, Problem.NONE);
        later(() -> push(Phase.OPEN, Problem.NONE));
    }

    @Override
    public Optional<InetSocketAddress> player(InetSocketAddress seen) {
        return server ? Optional.of(new InetSocketAddress("198.51.100.7", 5000)) : Optional.empty();
    }

    @Override
    public void closeGame() {
        note("closeGame");
        push(Phase.CLOSED, Problem.NONE);
    }

    @Override
    public void signIn(Consumer<URI> opener, Runnable failed, boolean thenDiscord) {
        note(thenDiscord ? "signIn for Discord" : "signIn");
        later(() -> opener.accept(URI.create("https://overlobby.com/link/example")));
    }

    @Override
    public void report(Report r, Consumer<String> sent) {
        note("report " + r.page() + " / " + r.message() + " / crash " + (r.crash() == null ? "none" : r.crash().getFileName())
                + " / mods " + r.mods().size());
        later(() -> sent.accept(reportAnswer));
    }

    @Override
    public void chooseLocation(String siteOrEmpty) {
        note("chooseLocation " + siteOrEmpty);
        set(make(state.phase(), state.problem(), state.address(), siteOrEmpty));
    }

    @Override
    public void beside(String profile, Local where) {
        note("beside " + profile + " " + (where == null ? "gone" : (where.udp() == null ? where.tcp() : where.udp()).getPort()));
        if (profile.equals(VOICE)) voice = where != null;
    }

    @Override
    public State state() {
        return state;
    }

    @Override
    public Pages pages() {
        return state.address().isEmpty() ? Pages.NONE
                : new Pages("https://join.example.com/cozy-otter-4821", "https://overlobby.com/tunnels/cozy-otter-4821/discord?post=1", poweredBy);
    }

    @Override
    public void onChange(Consumer<State> listener) {
        listeners.add(listener);
        listener.accept(state);
    }

    @Override
    public void close() {
        note("close");
    }

    @Override
    public void awaitClosed(long atMostMs) {}

    @Override
    public com.overlobby.core.Worlds worlds() {
        // By name: the plugin's smoke jar has no FakeWorlds, as it needs the mod.
        try {
            return (com.overlobby.core.Worlds) Class.forName("com.overlobby.smoke.FakeWorlds").getDeclaredField("INSTANCE").get(null);
        } catch (ReflectiveOperationException e) {
            return com.overlobby.core.Worlds.NONE;
        }
    }
}
