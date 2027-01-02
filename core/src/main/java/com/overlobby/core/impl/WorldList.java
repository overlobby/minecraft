package com.overlobby.core.impl;

import static com.overlobby.core.impl.WorldsContext.now;

import com.overlobby.core.Overlobby;
import com.overlobby.core.WorldHooks;
import com.overlobby.core.Worlds.Access;
import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.Availability;
import com.overlobby.core.Worlds.Invite;
import com.overlobby.core.Worlds.InviteLink;
import com.overlobby.core.Worlds.Mark;
import com.overlobby.core.Worlds.Matched;
import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.ModCheck;
import com.overlobby.core.Worlds.Mod;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Unavailable;
import com.overlobby.core.Worlds.World;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The worlds of this account: whether shared worlds are offered, the list (from the API, kept in
 * {@code worlds.json} for when it is down, and who hosts each from the gate), the API's calls of 6.1, and the
 * turn-ons asked here. Any thread; the calls run on the core's pool and answer on its thread for callbacks.
 */
final class WorldList {
    private static final long LIST_EVERY = 30_000;

    private final WorldsContext c;
    private final WorldMemory memory;
    /** What the session does when a world is turned off from this game; on a worker. */
    private final Consumer<String> offHere;

    /** Whether the API said this mod is in an account; null while it has not said yet. */
    private final Supplier<Boolean> signedIn;
    /** What it said last time, kept on disk: so a game that starts while the API is down still hosts. */
    private volatile boolean keptAccount;
    private final boolean server;

    private volatile List<World> worlds = List.of();
    /**
     * Guards changes of {@link #worlds}, and these: which list asked for last, which one is in it, the last asked
     * for before a turn-on, and when who hosts each world was asked last.
     */
    private final Object listLock = new Object();
    private long listSerial;
    private long listIn;
    private long keptAfter;
    private long listAsked = Long.MIN_VALUE / 2;
    private final List<Consumer<List<World>>> listListeners = new CopyOnWriteArrayList<>();
    private volatile boolean askingWho;

    WorldList(WorldsContext c, WorldMemory memory, Supplier<Boolean> signedIn, boolean server, Consumer<String> offHere) {
        this.c = c;
        this.memory = memory;
        this.signedIn = signedIn;
        this.server = server;
        this.offHere = offHere;
    }

    private Path accountFile() {
        return c.dir.resolve("account");
    }

    private volatile boolean folderMade;

    /** Signed in with an account, as the API says now, or as it said last time while it can't be asked. */
    private boolean signedIn() {
        Boolean now = signedIn.get();
        if (now == null) return keptAccount;
        if (!folderMade) {
            // The folder alone says that the API was asked: without it, the game doesn't take this computer for signed out.
            folderMade = true;
            c.work.execute(() -> {
                try {
                    Files.createDirectories(c.dir);
                } catch (IOException e) {
                    // Made with the first thing kept in it.
                }
            });
        }
        if (now != keptAccount) {
            keptAccount = now;
            c.work.execute(() -> {
                try {
                    if (now) {
                        Files.createDirectories(c.dir);
                        if (!Files.exists(accountFile())) Files.createFile(accountFile());
                    } else {
                        Files.deleteIfExists(accountFile());
                    }
                } catch (IOException e) {
                    c.log.warn("Whether this computer is signed in could not be kept (" + e.getClass().getSimpleName() + ").");
                }
            });
        }
        return now;
    }

    Availability availability() {
        if (server) return new Availability(Unavailable.SERVER, List.of());
        PopList l = c.list.get();
        if (l == null || c.api == null) return new Availability(Unavailable.STARTING, List.of());
        if (l.worlds() == null) {
            // The list that came with an older or a new jar: a newer one may say where they are.
            c.links.newerList();
            return new Availability(Unavailable.NOT_IN_LIST, List.of());
        }
        WorldHooks h = c.hooks;
        List<WorldHooks.Hook> missing = new ArrayList<>();
        for (WorldHooks.Hook k : WorldHooks.Hook.values()) {
            if (WorldHooks.REQUIRED.contains(k) && (h == null || !h.available().contains(k))) missing.add(k);
        }
        if (!missing.isEmpty()) return new Availability(Unavailable.MISSING_HOOKS, List.copyOf(missing));
        if (!signedIn()) return new Availability(Unavailable.NOT_SIGNED_IN, List.of());
        return new Availability(Unavailable.NONE, List.of());
    }

    // The list.

    private Path listFile() {
        return c.dir.resolve("worlds.json");
    }

    /** Reads the list kept from last time, and whether this computer was signed in; on a worker. */
    void loadList() {
        keptAccount = Files.exists(accountFile());
        try {
            Path f = listFile();
            if (!Files.exists(f)) return;
            byte[] b = Files.readAllBytes(f);
            if (b.length > (1 << 20)) return;
            setList(worldsOf(Json.parse(new String(b, StandardCharsets.UTF_8))), false, 0);
        } catch (IOException | Bytes.Malformed | RuntimeException e) {
            // Asked again at the next refresh.
        }
    }

    void refresh(UUID minecraft) {
        if (minecraft != null) c.minecraft = minecraft;
        Availability now = availability();
        if (signedIn.get() == null && now.available() && !askingWho) {
            // Signed in as last time; the API is asked whether that is still so.
            askingWho = true;
            c.links.whoAmI(() -> askingWho = false);
        }
        if (now.why() == Unavailable.NOT_SIGNED_IN || now.why() == Unavailable.STARTING) {
            // Signed in or not is known only from the API, once the core has started: then again.
            if (!askingWho) {
                askingWho = true;
                c.links.whoAmI(() -> {
                    askingWho = false;
                    if (availability().available()) refresh(null);
                });
            }
            return;
        }
        if (!now.available()) return;
        UUID mc = c.minecraft;
        long serial;
        synchronized (listLock) {
            serial = ++listSerial;
        }
        c.work.execute(() -> {
            try {
                Map<?, ?> a = c.api.worlds(mc == null ? "" : mc.toString());
                List<World> got = worldsOf(a);
                keepList(a, serial);
                setList(got, true, serial);
            } catch (IOException e) {
                // The kept list stays: the API may be down.
                setList(null, true, serial);
            }
        });
    }

    /** Guards {@code worlds.json} and {@link #listKept}. */
    private final Object listFileLock = new Object();
    /** The serial of the list in {@code worlds.json}: an answer to an older question never goes over it. */
    private long listKept;

    /** Writes the API's answer to {@code worlds.json}, whole or not at all: refreshes may answer on several threads at once. */
    private void keepList(Map<?, ?> answer, long serial) {
        synchronized (listFileLock) {
            if (serial < listKept) return;
            try {
                Files.createDirectories(c.dir);
                Path side = c.dir.resolve("worlds.json.tmp");
                Files.writeString(side, Json.encode(answer));
                PrivateFiles.place(side, listFile());
                listKept = serial;
            } catch (IOException e) {
                c.log.warn("The list of shared worlds could not be kept (" + e.getClass().getSimpleName() + ").");
            }
        }
    }

    /**
     * {@code got}: the list as asked for at {@code serial}, or null to keep the one there is. A list asked
     * for before a newer one is in, is not taken; one asked for before a turn-on keeps the world turned on.
     */
    private void setList(List<World> got, boolean ask, long serial) {
        List<World> now;
        boolean askHosts = false;
        synchronized (listLock) {
            if (ask && now() - listAsked >= LIST_EVERY) {
                listAsked = now();
                askHosts = true;
            }
            if (got != null && serial >= listIn) {
                listIn = serial;
                List<World> out = new ArrayList<>(got);
                World k = turnedOn;
                if (k != null && serial <= keptAfter) {
                    out.removeIf(x -> x.id().equals(k.id()));
                    out.add(k);
                } else if (k != null && got.stream().noneMatch(x -> x.id().equals(k.id()) && x.shared())) {
                    // Asked for after the turn-on, and no longer shared: off or deleted elsewhere.
                    turnedOn = null;
                }
                worlds = List.copyOf(out);
            }
            now = worlds;
        }
        for (Consumer<List<World>> l : listListeners) c.tell(l, now);
        if (askHosts) hosts(now);
    }

    /** A pass of {@link #hosts} runs. */
    private final AtomicBoolean hostsRunning = new AtomicBoolean();

    /**
     * Who hosts each world now, from the gate, which works while the API is down. One pass at a time, on a
     * thread that the API's calls need too.
     */
    private void hosts(List<World> got) {
        if (!hostsRunning.compareAndSet(false, true)) return;
        try {
            c.work.execute(() -> {
                try {
                    hostsNow(got);
                } finally {
                    hostsRunning.set(false);
                }
            });
        } catch (RuntimeException e) {
            hostsRunning.set(false);
        }
    }

    /** Who hosts a world now, by name, and when it was saved, Unix seconds. */
    private record Hosted(String by, long savedAt) {}

    private void hostsNow(List<World> got) {
        // By world: put into the list as it is by then, which may have changed meanwhile.
        Map<String, Hosted> seen = new HashMap<>();
        for (World w : got) {
            try {
                WorldState.State st = WorldState.State.read(c.gate().get(w.id(), ""));
                if (st == null) continue;
                WorldState.Who h = st.lock().holder();
                seen.put(w.id(), new Hosted(h == null ? "" : st.nameOf(h.member()), Math.max(0, st.lock().savedAt())));
            } catch (Gate.Refused | RuntimeException e) {
                // As it was.
            } catch (IOException e) {
                // No answer: the others would wait as long. As they were, until the next pass.
                break;
            }
        }
        List<World> now;
        synchronized (listLock) {
            List<World> out = new ArrayList<>();
            for (World w : worlds) {
                Hosted h = seen.get(w.id());
                out.add(h == null ? w : new World(w.id(), w.game(), w.address(), w.name(), w.role(), w.owner(), w.order(), w.forcedSaveS(),
                        w.modsHash(), w.sizeLimit(), w.deleteAt(), h.by(), true, h.savedAt(), w.shared(), w.discord(), w.pages()));
            }
            worlds = now = List.copyOf(out);
        }
        for (Consumer<List<World>> l : listListeners) c.tell(l, now);
    }

    static List<World> worldsOf(Object answer) {
        List<World> out = new ArrayList<>();
        for (Map<?, ?> m : Fields.maps(answer, "worlds", 64)) {
            World w = world(m);
            if (w != null) out.add(w);
        }
        return List.copyOf(out);
    }

    static World world(Map<?, ?> m) {
        if (m == null) return null;
        String id = Fields.text(m, "id", 32);
        String game = Fields.text(m, "game", 20);
        if (!Fields.isWorld(id) || !game.matches("[0-9]{1,19}")) return null;
        Role role = Fields.text(m, "role", 16).equals("owner") ? Role.OWNER : Role.TRUSTED;
        long forced = Fields.number(m, "forced_save_s");
        return new World(id, Long.parseUnsignedLong(game), Text.address(Fields.text(m, "address", 253)), Fields.shown(m, "name", 64), role,
                Fields.shown(m, "owner", 64), (int) Math.max(0, Math.min(100, Fields.number(m, "order"))), (int) Math.max(0, forced),
                Fields.text(m, "mods_hash", 64), Math.max(0, Fields.number(m, "size_limit")), Math.max(0, Fields.number(m, "delete_at")),
                "", false, 0, !Fields.text(m, "state", 16).equals("off"), Fields.yes(m, "discord"),
                m.get("links") instanceof Map<?, ?> l ? Api.pages(l) : Overlobby.Pages.NONE);
    }

    List<World> list() {
        return worlds;
    }

    private static String hostOf(String address) {
        return address == null ? "" : address.toLowerCase(Locale.ROOT).replaceAll(":[0-9]+$", "").replaceAll("\\.$", "");
    }

    World worldAt(String address) {
        String host = hostOf(address);
        if (host.isEmpty()) return null;
        for (World x : worlds) if (x.address().equalsIgnoreCase(host)) return x;
        return null;
    }

    void onList(Consumer<List<World>> listener) {
        listListeners.add(listener);
        c.tell(listener, worlds);
    }

    // The API's calls.

    private interface Call<T> {
        T run() throws IOException;
    }

    private <T> void call(Call<T> asked, Consumer<Answer<T>> then, boolean refreshAfter) {
        Objects.requireNonNull(then);
        c.work.execute(() -> {
            Answer<T> a;
            try {
                a = new Answer<>(asked.run(), "");
            } catch (Api.Refused e) {
                a = refused(e);
            } catch (Gate.Refused e) {
                a = new Answer<>(null, e.code, Math.max(0, Fields.number(e.body, "limit")));
            } catch (IllegalArgumentException e) {
                a = new Answer<>(null, "bad_request");
            } catch (IOException | RuntimeException e) {
                a = new Answer<>(null, "offline");
            }
            c.tell(then, a);
            if (refreshAfter && a.ok()) refresh(null);
        });
    }

    /**
     * The API's refusal as an answer. The limit is {@code limit} in the error's details for
     * {@code limit_reached}, and {@code size_limit} there and next to {@code error} for {@code too_large} (PROTOCOL 6).
     */
    static <T> Answer<T> refused(Api.Refused e) {
        Map<?, ?> d = details(e);
        long limit = Math.max(Fields.number(d, "limit"), Math.max(Fields.number(d, "size_limit"), Fields.number(e.body, "size_limit")));
        return new Answer<>(null, e.code, Math.max(0, limit));
    }

    private static Map<?, ?> details(Api.Refused e) {
        return Fields.map(Fields.map(e.body, "error"), "details");
    }

    private static String path(String world, String rest) {
        if (!Fields.isWorld(world)) throw new IllegalArgumentException("world id");
        return "/worlds/" + world + rest;
    }

    private static World worldOrFail(Map<?, ?> a) throws IOException {
        World w = world(Fields.map(a, "world"));
        if (w == null) throw new IOException("the API's answer makes no sense");
        return w;
    }

    /** {@code {world: null}}: this account no longer sees the world (it left it). */
    private static World worldOrNull(Map<?, ?> a) throws IOException {
        if (a.containsKey("world") && a.get("world") == null) return null;
        return worldOrFail(a);
    }

    void share(Path folder, String name, ModList mods, Consumer<Answer<World>> then) {
        call(() -> {
            long size = uploadSize(folder);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", Text.clean(name, 64));
            b.put("mods", Mods.json(mods));
            b.put("size", size);
            World w = turnOn(() -> worldOrFail(c.api.world("POST", "/worlds", b)));
            // Ours from the start: the first upload is a save of the world this folder holds.
            memory.markHosting(w.id(), folder);
            return w;
        }, then, true);
    }

    /**
     * Bytes of the files in the world's folder that are uploaded, found as the scan finds them: never through
     * a link or a junction, without our own side files and what 14.1 leaves out.
     */
    static long uploadSize(Path folder) throws IOException {
        return uploadSize(folder, "", 0);
    }

    private static long uploadSize(Path dir, String rel, int depth) throws IOException {
        if (depth > Names.MAX_SEGMENTS) return 0;
        long n = 0;
        try (DirectoryStream<Path> d = Files.newDirectoryStream(dir)) {
            for (Path p : d) {
                String name = p.getFileName().toString();
                if (name.startsWith(Scanner.TEMP_PREFIX)) continue;
                String path = rel.isEmpty() ? name : rel + "/" + name;
                BasicFileAttributes a;
                try {
                    a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (IOException e) {
                    // Gone meanwhile, or unreadable: counted as nothing.
                    continue;
                }
                if (Copier.isRealFolder(a)) {
                    if (Names.leftOut(path + "/x") != null) continue;
                    try {
                        n += uploadSize(p, path, depth + 1);
                    } catch (IOException | DirectoryIteratorException e) {
                        // Unreadable: counted as nothing.
                    }
                } else if (a.isRegularFile() && Names.leftOut(path) == null) {
                    n += a.size();
                }
            }
        }
        return n;
    }

    void accept(String codeOrLink, Consumer<Answer<World>> then) {
        call(() -> worldOrFail(c.api.world("POST", "/worlds/accept", Map.of("code", inviteCode(codeOrLink)))), then, true);
    }

    /** The code of an invite link {@code <website>/worlds/join#<code>}: 43 base64url characters. */
    static String inviteCode(String codeOrLink) {
        String c = codeOrLink == null ? "" : codeOrLink.strip();
        int hash = c.lastIndexOf('#');
        if (hash >= 0) c = c.substring(hash + 1);
        if (!c.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException("invite code");
        return c;
    }

    void people(String world, Consumer<Answer<People>> then) {
        call(() -> {
            if (!Fields.isWorld(world)) throw new IllegalArgumentException("world id");
            // The gate has the members with their Minecraft accounts, also while the API is down.
            WorldState.State st = null;
            try {
                st = WorldState.State.read(c.gate().get(world, ""));
            } catch (Gate.Refused e) {
                if (e.code.equals("not_member") || e.code.equals("not_found")) throw e;
            } catch (IOException e) {
                // The API may still answer.
            }
            Map<?, ?> a = null;
            try {
                a = c.api.world("GET", path(world, "/people"), null);
            } catch (Api.Refused e) {
                if (st == null) throw e;
            } catch (IOException e) {
                if (st == null) throw e;
            }
            List<Member> members = new ArrayList<>();
            if (st != null) {
                for (WorldState.Member m : st.members()) {
                    members.add(new Member(m.member(), m.name(), m.role().equals("owner") ? Role.OWNER : Role.TRUSTED, m.order(), uuids(m.minecraft())));
                }
            } else {
                for (Map<?, ?> m : Fields.maps(a, "members", 11)) {
                    members.add(new Member(Fields.text(m, "member", 64), Fields.shown(m, "name", 64),
                            Fields.text(m, "role", 16).equals("owner") ? Role.OWNER : Role.TRUSTED, (int) Math.max(0, Math.min(100, Fields.number(m, "order")))));
                }
            }
            List<Invite> invites = new ArrayList<>();
            for (Map<?, ?> m : Fields.maps(a, "invites", 64)) invites.add(new Invite(Fields.text(m, "id", 64)));
            String me = st != null && st.you() != null ? st.you().member() : "";
            Access access = WorldState.access(Fields.map(a, "access"));
            if (access == null) access = memory.keptAccess(world);
            return new People(List.copyOf(members), List.copyOf(invites), me, access);
        }, then, false);
    }

    private static List<UUID> uuids(List<String> l) {
        List<UUID> out = new ArrayList<>();
        for (String x : l) {
            try {
                out.add(UUID.fromString(x));
            } catch (IllegalArgumentException e) {
                // Not an account.
            }
        }
        return List.copyOf(out);
    }

    void invite(String world, UUID player, Consumer<Answer<InviteLink>> then) {
        call(() -> {
            Map<?, ?> a = c.api.world("POST", path(world, "/invites"), player == null ? Map.of() : Map.of("minecraft", player.toString()));
            URI url = URI.create(Fields.text(a, "url", 2048));
            String host = url.getHost() == null ? "" : url.getHost();
            boolean ours = "https".equals(url.getScheme()) && url.getRawUserInfo() == null && (host.equals("overlobby.com") || host.endsWith(".overlobby.com"));
            if (!ours && !c.settings.test()) throw new IOException("an invite link that is not ours");
            return new InviteLink(Fields.text(a, "id", 64), url, Math.max(0, Fields.number(a, "expires_in")));
        }, then, false);
    }

    void cancelInvite(String world, String invite, Consumer<Answer<Boolean>> then) {
        call(() -> {
            if (!invite.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("invite id");
            c.api.world("POST", path(world, "/invites/" + invite + "/cancel"), Map.of());
            return true;
        }, then, false);
    }

    void remove(String world, String member, Consumer<Answer<World>> then) {
        call(() -> worldOrNull(c.api.world("POST", path(world, "/remove"), Map.of("member", member))), then, true);
    }

    void passOwnership(String world, String member, Consumer<Answer<World>> then) {
        call(() -> worldOrFail(c.api.world("POST", path(world, "/owner"), Map.of("member", member))), then, true);
    }

    void settings(String world, Integer forcedSaveS, Boolean discord, Consumer<Answer<World>> then) {
        call(() -> {
            Map<String, Object> b = new LinkedHashMap<>();
            if (forcedSaveS != null) b.put("forced_save_s", (long) forcedSaveS);
            if (discord != null) b.put("discord", discord);
            return worldOrFail(c.api.world("POST", path(world, "/settings"), b));
        }, then, true);
    }

    void setMods(String world, ModList mods, Consumer<Answer<World>> then) {
        call(() -> worldOrFail(c.api.world("POST", path(world, "/mods"), Map.of("mods", Mods.json(mods)))), then, true);
    }

    void on(String world, Consumer<Answer<World>> then) {
        call(() -> {
            String p = path(world, "/on");
            return turnOn(() -> worldOrFail(c.api.world("POST", p, Map.of())));
        }, then, true);
    }

    /** The world this computer turned on last, as the API answered, until it hosts it or has a game again ({@link #turnedOnAt}). */
    private volatile World turnedOn;
    /** Turn-ons asked of the API and not answered yet, and what waits for them. */
    private final AtomicInteger turning = new AtomicInteger();
    private final Queue<Runnable> afterTurnOn = new ConcurrentLinkedQueue<>();

    /**
     * Whether a turn-on is asked here and not answered yet. The API may take this computer's game for the
     * world before it answers, so the game may be gone for a reason that is not known yet.
     */
    boolean turningOn() {
        return turning.get() > 0;
    }

    /** Runs {@code r} once no turn-on is waiting for its answer, at once if none is. */
    void whenTurnedOn(Runnable r) {
        afterTurnOn.add(r);
        if (!turningOn()) runAfterTurnOn();
    }

    private void runAfterTurnOn() {
        for (Runnable r; (r = afterTurnOn.poll()) != null; ) r.run();
    }

    /** Whether this computer turned on the world at that address, and does not host it yet: its game is the world's now. */
    boolean turnedOnAt(String address) {
        World w = turnedOn;
        String host = hostOf(address);
        return w != null && !host.isEmpty() && w.address().equalsIgnoreCase(host);
    }

    /** Hosting began, or the computer has a game of its own: a turn-on here is over. */
    void turnOnOver() {
        turnedOn = null;
    }

    /**
     * Turns a world on, marked as asked until the answer is in. The world answered is kept, also in the list
     * at once before the list is asked for again ({@link #setList}).
     */
    private World turnOn(Call<World> asked) throws IOException {
        turning.incrementAndGet();
        try {
            World w;
            try {
                w = asked.run();
            } catch (Api.Refused e) {
                throw planLimit(e);
            }
            c.links.turnedOn();
            synchronized (listLock) {
                turnedOn = w;
                keptAfter = listSerial;
                List<World> out = new ArrayList<>();
                for (World x : worlds) if (!x.id().equals(w.id())) out.add(x);
                out.add(w);
                worlds = List.copyOf(out);
            }
            return w;
        } finally {
            if (turning.decrementAndGet() == 0) runAfterTurnOn();
        }
    }

    /**
     * A {@code limit_reached} for anything but the number of worlds (the plan's games, say) is {@code plan_limit}:
     * only the number of worlds is the account's having as many shared worlds as it may.
     */
    static Api.Refused planLimit(Api.Refused e) {
        if (!e.code.equals("limit_reached")) return e;
        String feature = Fields.text(details(e), "feature", 64);
        return feature.isEmpty() || feature.equals("max_worlds") ? e : new Api.Refused("plan_limit", e.body);
    }

    void marks(String world, Consumer<Answer<List<Mark>>> then) {
        call(() -> marks(world), then, false);
    }

    List<Mark> marks(String world) throws IOException {
        Map<?, ?> a = c.gate().get(world, "/marks");
        List<Mark> out = new ArrayList<>();
        for (Map<?, ?> m : Fields.maps(a, "marks", 256)) {
            String pack = Fields.pack(m, "pack");
            long seq = Fields.number(m, "seq");
            if (pack == null || seq < 1) continue;
            out.add(new Mark(seq, pack, Math.max(0, Fields.number(m, "at")), Fields.text(m, "kind", 16)));
        }
        return List.copyOf(out);
    }

    void mods(String world, Consumer<Answer<ModList>> then) {
        call(() -> {
            ModList l = Mods.read(c.gate().get(world, "/mods"));
            if (l == null) throw new IOException("a mod list that makes no sense");
            return l;
        }, then, false);
    }

    void off(String world, Consumer<Answer<World>> then) {
        call(() -> {
            World w = worldOrFail(c.api.world("POST", path(world, "/off"), Map.of()));
            turnedOff(world);
            // Its game may be this computer's again, which the session asks once it has closed the world.
            offHere.accept(world);
            return w;
        }, then, true);
    }

    /** Off: a turn-on of it here no longer says why the game is gone. */
    private void turnedOff(String world) {
        synchronized (listLock) {
            World t = turnedOn;
            if (t != null && t.id().equals(world)) turnedOn = null;
        }
    }

    void matchMods(ModList world, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        call(() -> Mods.match(c.http, c.settings.modrinthApi(), c.settings.modrinthFiles(), ModCheck.of(world, ours).missing(), ours.mods(), modsFolder), then, false);
    }

    void takeMods(List<Mod> wanted, List<Path> files, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        call(() -> Mods.take(wanted, files, ours.mods(), modsFolder), then, false);
    }

    void pictures(List<Mod> mods, Consumer<Answer<Map<String, byte[]>>> then) {
        call(() -> Mods.pictures(c.http, c.settings.modrinthApi(), c.settings.modrinthFiles(), mods), then, false);
    }

    World find(String id) {
        for (World w : worlds) if (w.id().equals(id)) return w;
        return null;
    }

    void access(String world, Consumer<Answer<Access>> then) {
        call(() -> {
            if (!Fields.isWorld(world)) throw new IllegalArgumentException("world id");
            Access a = memory.readAccess(c.gate(), world);
            if (a == null) throw new IOException("not known");
            return a;
        }, then, false);
    }
}
