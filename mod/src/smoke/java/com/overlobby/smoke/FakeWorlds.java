package com.overlobby.smoke;

import com.overlobby.core.WorldHooks;
import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds;
import com.overlobby.mod.Local;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Shared worlds without a network: sample worlds, people, moments and mods, and a status that the remote
 * control moves from phase to phase ({@link #command}), so that every page can be seen in the real game.
 */
final class FakeWorlds implements Worlds {
    static final FakeWorlds INSTANCE = new FakeWorlds();

    private static final String OURS = "0a1b2c3d4e5f60718293a4b5c6d7e8f9";
    private static final String BENS = "1a1b2c3d4e5f60718293a4b5c6d7e8f9";
    /** Another world, that has our address by turns ({@code worlds second}). */
    private static final String SECOND = "2a1b2c3d4e5f60718293a4b5c6d7e8f9";
    private static final String ANNA = "m-anna";
    private static final String BEN = "m-ben";
    private static final String KAI = "m-kai";
    /** An invite's code is 43 characters (PROTOCOL 6.1). */
    private static final String CODE = "k3P9xQk3P9xQk3P9xQk3P9xQk3P9xQk3P9xQk3P9xQ0";

    private final List<Consumer<List<World>>> listListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Status>> statusListeners = new CopyOnWriteArrayList<>();
    private volatile List<World> list;
    private volatile Status status = Status.IDLE;
    /** Set by {@code worlds unavailable}; otherwise it follows the sign-in. */
    private volatile Availability forced;
    /** A friend sees the world they were let host; others see Ben's. */
    private final boolean friend = Boolean.getBoolean("overlobby.smoke.friend");
    private volatile boolean signedIn;
    private final List<UUID> accepted = new CopyOnWriteArrayList<>();
    private volatile WorldHooks hooks;
    private volatile Path folder;
    private volatile boolean anyway;
    /** The account's email is not confirmed yet. */
    private volatile boolean unconfirmed;
    /** The next world is shared, but the answer gets lost. */
    private volatile boolean losing;

    private FakeWorlds() {
        list = List.of();
    }

    private static boolean signedInNow() {
        FakeCore core = FakeCore.last;
        return core != null && !core.account().isEmpty();
    }

    private volatile boolean sameMods;

    /** What the service lists for this account. */
    private List<World> listed() {
        if (!signedInNow()) return List.of();
        return friend ? List.of(world(OURS, "Our base", Role.TRUSTED, "Anna", 1, "", true, now() - 3_600))
                : List.of(world(BENS, "Ben's island", Role.TRUSTED, "Ben", 1, "Ben", true, now() - 120));
    }

    private static long now() {
        return System.currentTimeMillis() / 1000;
    }

    private static World world(String id, String name, Role role, String owner, int order, String hostedBy, boolean known,
            long savedAt) {
        return new World(id, 7, "cozy-otter-4821.play.example.com", name, role, owner, order, 120, "", 3L << 30,
                0, hostedBy, known, savedAt, true, false);
    }

    private static void note(String what) {
        System.out.println("[fake worlds] " + what);
    }

    private void setStatus(Status next) {
        status = next;
        CompletableFuture.runAsync(() -> statusListeners.forEach(one -> one.accept(next)));
    }

    private void setList(List<World> next) {
        list = next;
        CompletableFuture.runAsync(() -> listListeners.forEach(one -> one.accept(next)));
    }

    private static <T> void later(Consumer<Answer<T>> then, T value) {
        CompletableFuture.runAsync(() -> then.accept(new Answer<>(value, "")));
    }

    private Status status(Phase phase, String hostName, Save save, Question question, Progress progress) {
        return new Status(phase, OURS, hostName, Ended.NONE, save, question, progress, List.of(), "", null, ANNA,
                List.of(BEN), Access.NONE, false);
    }

    private Save saved(long agoS) {
        return new Save(System.currentTimeMillis() - agoS * 1000, false, "", 0, 310L << 20, 3L << 30);
    }

    private static Progress percent(String arg) {
        return new Progress(Long.parseLong(arg) * 4_000_000L, 400_000_000L);
    }

    /** The remote control: {@code worlds <verb> [argument]}. */
    String command(String line) {
        String[] words = line.split(" ", 2);
        String arg = words.length > 1 ? words[1] : "";
        switch (words[0]) {
            case "progress" -> setStatus(status(Phase.PREPARING, "", Save.NONE, null, percent(arg)));
            case "preparing" -> setStatus(status(Phase.PREPARING, "", Save.NONE, null, Progress.NONE));
            case "open" -> {
                Path f = folder;
                if (f == null || hooks == null) return "no folder or hooks";
                setStatus(status(Phase.LOADING, "", Save.NONE, null, Progress.NONE));
                hooks.open(f, port -> {
                    note("opened on " + port);
                    if (port > 0) setStatus(status(Phase.HOSTING, "", saved(20), null, Progress.NONE));
                });
            }
            case "hosting" -> {
                anyway = false;
                setStatus(status(Phase.HOSTING, "", saved(Long.parseLong(arg.isEmpty() ? "20" : arg)), null, Progress.NONE));
            }
            // The first upload, while it hosts.
            case "upload" -> setStatus(status(Phase.HOSTING, "", Save.NONE, null, percent(arg)));
            case "failing" -> setStatus(status(Phase.HOSTING, "",
                    new Save(System.currentTimeMillis() - 7 * 60_000, true, "offline", 7 * 60, 310L << 20, 3L << 30),
                    null, Progress.NONE));
            // The world takes this many MB.
            case "size" -> setStatus(status(Phase.HOSTING, "",
                    new Save(System.currentTimeMillis() - 20_000, false, "", 0, Long.parseLong(arg) << 20, 3L << 30), null, Progress.NONE));
            case "full" -> setStatus(status(Phase.HOSTING, "",
                    new Save(System.currentTimeMillis() - 7 * 60_000, true, "too_large", 7 * 60, 3174L << 20, 3L << 30), null, Progress.NONE));
            case "anyway" -> anyway = true;
            case "unconfirmed" -> unconfirmed = true;
            case "confirm" -> unconfirmed = false;
            case "lose" -> {
                unconfirmed = false;
                losing = true;
            }
            case "leaving" -> setStatus(status(Phase.LEAVING, "", status.save(), null, percent(arg)));
            case "handing" -> setStatus(status(Phase.HANDING_OVER, "Ben", status.save(), null, Progress.NONE));
            // Handed over: the game moves its players on, as the core asks it at PROTOCOL 10.5 step 4.
            case "moveaway" -> {
                WorldHooks h = hooks;
                if (h == null) return "no hooks";
                byte[] name = "Ben".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] moving = new byte[2 + name.length];
                moving[0] = (byte) com.overlobby.shared.WorldChannel.MOVING;
                moving[1] = (byte) name.length;
                System.arraycopy(name, 0, moving, 2, name.length);
                h.moveAway(moving, "cozy-otter-4821.play.example.com", 25565);
            }
            case "moved" -> {
                WorldHooks h = hooks;
                if (h == null) return "no hooks";
                h.close(Closing.HOSTED_ELSEWHERE, "Ben", () -> {
                    note("closed");
                    setStatus(Status.IDLE);
                });
            }
            case "question" -> setStatus(new Status(Phase.PREPARING, OURS, "Ben", Ended.NONE, Save.NONE,
                    new Question("BEHIND", "Ben", now() - 40 * 60, 40 * 60), Progress.NONE, List.of(), "", null,
                    ANNA, List.of(), null, false));
            case "idle" -> setStatus(Status.IDLE);
            // Who plays our world now, as the list says: a name, or nobody.
            case "hostedby" -> {
                List<World> next = new ArrayList<>();
                for (World w : list) {
                    next.add(!w.id().equals(OURS) ? w : new World(w.id(), w.game(), w.address(), w.name(), w.role(), w.owner(),
                            w.order(), w.forcedSaveS(), w.modsHash(), w.sizeLimit(), w.deleteAt(), arg, true, w.savedAt(), true, false));
                }
                setList(next);
            }
            // Our world is at this address: a game that runs here, so that joining it works.
            case "address" -> {
                List<World> next = new ArrayList<>();
                for (World w : list) {
                    if (w.id().equals(SECOND)) continue;
                    next.add(!w.id().equals(OURS) ? w : new World(w.id(), w.game(), arg, w.name(), w.role(), w.owner(),
                            w.order(), w.forcedSaveS(), w.modsHash(), w.sizeLimit(), w.deleteAt(), w.hostedBy(), true, w.savedAt(), true, false));
                }
                setList(next);
            }
            // The world at this address is another one now, and ours is nowhere, until "worlds address".
            case "second" -> {
                List<World> next = new ArrayList<>();
                for (World w : list) if (!w.id().equals(OURS)) next.add(w);
                next.add(world(OURS, "Our base", Role.TRUSTED, "Anna", 1, "", true, now() - 3_600));
                World w = world(SECOND, "Second base", Role.TRUSTED, "Anna", 2, "", true, now() - 3_600);
                next.add(new World(w.id(), w.game(), arg, w.name(), w.role(), w.owner(), w.order(), w.forcedSaveS(), w.modsHash(),
                        w.sizeLimit(), w.deleteAt(), "", true, w.savedAt(), true, false));
                setList(next);
            }
            // Whether ours is shared at all: its owner may have turned that off.
            case "shared" -> {
                List<World> next = new ArrayList<>();
                for (World w : list) {
                    next.add(!w.id().equals(OURS) ? w : new World(w.id(), w.game(), w.address(), w.name(), w.role(), w.owner(),
                            w.order(), w.forcedSaveS(), w.modsHash(), w.sizeLimit(), w.deleteAt(), w.hostedBy(), true, w.savedAt(),
                            arg.equals("true"), false));
                }
                setList(next);
            }
            // Somebody else opened it while this game was about to.
            case "faster" -> setStatus(new Status(Phase.ENDED, OURS, arg, Ended.HOSTED_ELSEWHERE, Save.NONE, null, Progress.NONE,
                    List.of(), "", null, ANNA, List.of(), null, false));
            // MODS (PROTOCOL 15) to a player, with the mods this game really runs, but for the one named after them.
            case "sendmods" -> {
                WorldHooks h = hooks;
                ModList ours = Local.mods();
                if (h == null || ours == null) return "no hooks or mods yet";
                String[] who = arg.split(" ");
                List<Mod> mods = ours.mods().stream().filter(m -> who.length < 2 || !m.id().equals(who[1])).toList();
                h.send(UUID.fromString(who[0]), modsMessage(new ModList(ours.gameVersion(), ours.loader(), ours.loaderVersion(), mods)));
                return "ok " + mods.stream().map(Mod::id).toList();
            }
            // Ours, as the owner who changed mods; or Ben's, as a host who lacks theirs.
            case "modsdiffer" -> {
                Mod create = new Mod("create", "Create", "6.0.4", "a1".repeat(64));
                Mod delight = new Mod("farmersdelight", "Farmer's Delight", "1.2.7", "b2".repeat(64));
                ModCheck check = arg.equals("owner")
                        ? new ModCheck(false, false, false, List.of(create), List.of(delight), worldMods())
                        : new ModCheck(false, false, false, List.of(create, delight,
                                new Mod("jei", "Just Enough Items", "19.21.0", "c3".repeat(64)),
                                new Mod("waystones", "Waystones", "21.1.4", "d4".repeat(64)),
                                new Mod("supplementaries", "Supplementaries", "3.1.10", "e5".repeat(64)),
                                new Mod("sophisticatedbackpacks", "Sophisticated Backpacks", "3.23.4", "f6".repeat(64))), List.of(), worldMods());
                setStatus(new Status(Phase.ENDED, arg.equals("owner") ? OURS : BENS, "", Ended.MODS_DIFFER, Save.NONE, null,
                        Progress.NONE, List.of(), "", check, ANNA, List.of(), null, false));
            }
            // Whether the world runs this game's own mods, so that nothing is missing here.
            case "samemods" -> sameMods = arg.equals("true");
            // Ben accepted the invite: the service now knows their game account.
            case "accepted" -> accepted.add(UUID.fromString(arg));
            case "unavailable" -> forced = new Availability(Unavailable.valueOf(arg),
                    arg.equals("MISSING_HOOKS") ? List.of(WorldHooks.Hook.STAND_STILL, WorldHooks.Hook.TICK) : List.of());
            case "available" -> forced = null;
            case "hooks" -> {
                WorldHooks h = hooks;
                return h == null ? "none" : h.available().toString();
            }
            case "status" -> {
                return status.toString();
            }
            default -> {
                return "unknown";
            }
        }
        return "ok";
    }

    private static byte[] modsMessage(ModList l) {
        StringBuilder mods = new StringBuilder();
        for (Mod m : l.mods()) {
            mods.append(mods.length() == 0 ? "" : ",").append(String.format("{\"id\":\"%s\",\"name\":\"%s\",\"version\":\"%s\",\"sha512\":\"%s\"}",
                    m.id(), m.name().replace("\"", ""), m.version(), m.sha512()));
        }
        byte[] json = String.format("{\"v\":1,\"game_version\":\"%s\",\"loader\":\"%s\",\"loader_version\":\"%s\",\"mods\":[%s]}",
                l.gameVersion(), l.loader(), l.loaderVersion(), mods).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return java.nio.ByteBuffer.allocate(5 + json.length).put((byte) com.overlobby.shared.WorldChannel.MODS)
                .putInt(json.length).put(json).array();
    }

    /** The world's list: this game's, and one more mod. */
    ModList worldMods() {
        ModList ours = Local.mods();
        if (ours == null) return null;
        List<Mod> mods = new ArrayList<>(ours.mods());
        mods.add(new Mod("create", "Create", "6.0.4", "a1".repeat(64)));
        return new ModList(ours.gameVersion(), ours.loader(), ours.loaderVersion(), mods);
    }

    @Override
    public Availability availability() {
        Availability f = forced;
        if (f != null) return f;
        return new Availability(signedInNow() ? Unavailable.NONE : Unavailable.NOT_SIGNED_IN, List.of());
    }

    @Override
    public void hooks(WorldHooks hooks) {
        this.hooks = hooks;
        note("hooks");
    }

    @Override
    public void refresh(UUID minecraft) {
        boolean now = signedInNow();
        if (list.isEmpty() || now != signedIn) {
            signedIn = now;
            note("refresh " + (now ? "signed in" : "signed out"));
            setList(listed());
        }
    }
    @Override public List<World> list() { return list; }

    @Override
    public World worldAt(String address) {
        for (World w : list) if (!w.id().equals(BENS) && w.address().equals(address)) return w;
        return null;
    }

    @Override
    public void onList(Consumer<List<World>> listener) {
        listListeners.add(listener);
        listener.accept(list);
    }

    @Override
    public void share(Path folder, String name, ModList mods, Consumer<Answer<World>> then) {
        note("share " + name);
        if (unconfirmed) {
            CompletableFuture.runAsync(() -> then.accept(new Answer<>(null, "email_not_verified")));
            return;
        }
        this.folder = folder;
        World ours = world(OURS, name, Role.OWNER, "Anna", 0, "", true, 0);
        List<World> next = new ArrayList<>(list);
        next.add(0, ours);
        setList(next);
        if (losing) {
            losing = false;
            CompletableFuture.runAsync(() -> then.accept(new Answer<>(null, "offline")));
            return;
        }
        later(then, ours);
    }

    @Override
    public void accept(String codeOrLink, Consumer<Answer<World>> then) {
        note("accept " + (codeOrLink.equals(CODE) ? "the code" : "another code"));
        World ours = world(OURS, "Our base", Role.TRUSTED, "Anna", 1, "Anna", true, now() - 20);
        List<World> next = new ArrayList<>(list);
        next.add(ours);
        setList(next);
        later(then, ours);
    }

    @Override
    public void people(String world, Consumer<Answer<People>> then) {
        List<Member> members = new ArrayList<>(List.of(new Member(ANNA, "Anna", Role.OWNER, 0), new Member(KAI, "Kai", Role.TRUSTED, 2)));
        // Only once he took the invite.
        if (!accepted.isEmpty()) members.add(new Member(BEN, "Ben", Role.TRUSTED, 1, List.copyOf(accepted)));
        later(then, new People(members, List.of(new Invite("i-1"), new Invite("i-2")), ANNA, Access.NONE));
    }

    @Override
    public void invite(String world, UUID player, Consumer<Answer<InviteLink>> then) {
        later(then, new InviteLink("i-2", URI.create("https://overlobby.com/worlds/join#" + CODE), 7 * 86_400));
    }

    @Override
    public void cancelInvite(String world, String invite, Consumer<Answer<Boolean>> then) {
        note("cancelInvite " + invite);
        later(then, true);
    }
    @Override
    public void remove(String world, String member, Consumer<Answer<World>> then) {
        note("remove " + member);
        if (member.equals(BEN)) accepted.clear();
        later(then, null);
    }
    @Override public void passOwnership(String world, String member, Consumer<Answer<World>> then) { later(then, null); }
    @Override public void settings(String world, Integer forcedSaveS, Boolean discord, Consumer<Answer<World>> then) { later(then, null); }
    @Override public void setMods(String world, ModList mods, Consumer<Answer<World>> then) { later(then, null); }

    @Override
    public void marks(String world, Consumer<Answer<List<Mark>>> then) {
        // Today's recent saves, then whole hours of today and the days before.
        long now = now();
        long hour = now / 3_600 * 3_600;
        List<Mark> marks = new ArrayList<>(List.of(
                new Mark(12, "", now - 20, "hour"),
                new Mark(11, "", now - 10 * 60, "hour"),
                new Mark(10, "", now - 70 * 60, "hour"),
                new Mark(13, "", now - 5 * 60, "rollback")));
        long seq = 9;
        for (long at : new long[] {hour - 3 * 3_600, hour - 5 * 3_600, hour - 26 * 3_600, hour - 28 * 3_600, hour - 30 * 3_600,
                hour - 74 * 3_600, hour - 77 * 3_600}) {
            marks.add(new Mark(seq--, "", at, "hour"));
        }
        later(then, marks);
    }

    @Override
    public void mods(String world, Consumer<Answer<ModList>> then) {
        ModList m = sameMods ? Local.mods() : worldMods();
        CompletableFuture.runAsync(() -> then.accept(new Answer<>(m, m == null ? "offline" : "")));
    }

    @Override
    public void off(String world, Consumer<Answer<World>> then) {
        note("off");
        List<World> next = new ArrayList<>();
        for (World w : list) if (!w.id().equals(world)) next.add(w);
        setList(next);
        if (status.phase() == Phase.IDLE) {
            // Never hosted here.
            later(then, null);
            return;
        }
        setStatus(new Status(Phase.ENDED, OURS, "", Ended.NOT_SHARED, status.save(), null, Progress.NONE, List.of(), "",
                null, ANNA, List.of(), Access.NONE, false));
        WorldHooks h = hooks;
        if (h != null) h.close(Closing.NOT_SHARED, "", () -> note("closed"));
        later(then, null);
    }
    @Override public void on(String world, Consumer<Answer<World>> then) { later(then, null); }

    @Override
    public void host(String world, Path folder, ModList mods) {
        note("host " + world + " " + folder.getFileName());
        this.folder = folder;
        setStatus(status(Phase.PREPARING, "", Save.NONE, null, Progress.NONE));
    }

    @Override
    public void hostOpen(String world, Path folder, ModList mods) {
        host(world, folder, mods);
    }

    @Override
    public void cancel() {
        note("cancel");
        setStatus(Status.IDLE);
    }

    @Override public void ticked() {}
    @Override public void saved() {}
    @Override public void shrunk() { note("shrunk"); }
    @Override public void stopping() { note("stopping"); }

    @Override
    public void quit() {
        note("quit");
        setStatus(status(Phase.LEAVING, "", status.save(), null, Progress.NONE));
    }

    @Override
    public void quitAnyway() {
        note("quitAnyway");
    }

    @Override
    public boolean mayQuitAnyway() {
        return anyway;
    }

    @Override
    public void rollback(long mark, Consumer<Answer<Boolean>> then) {
        note("rollback " + mark);
        CompletableFuture.runAsync(() -> then.accept(new Answer<>(false, "busy")));
    }

    @Override
    public void restorePlayer(UUID player, long mark, Consumer<Answer<Boolean>> then) {
        note("restorePlayer " + mark);
        later(then, true);
    }
    @Override public void answer(boolean go) { note("answer " + go); }
    @Override public void players(List<InWorld> inWorld) {}

    @Override
    public void access(String world, Consumer<Answer<Access>> then) {
        later(then, Access.NONE);
    }

    @Override
    public void changeAccess(UUID player, AccessList list, boolean add, Consumer<Answer<Access>> then) {
        later(then, Access.NONE);
    }

    @Override public void askToJoin(boolean on, Consumer<Answer<Access>> then) { later(then, Access.NONE); }
    @Override public void playing(String address, Path folder, ModList mods) {}
    @Override public void lost() {}
    @Override public void left() {}
    @Override public void received(byte[] message) {}
    @Override public Status status() { return status; }

    @Override
    public void onStatus(Consumer<Status> listener) {
        statusListeners.add(listener);
        listener.accept(status);
    }

    /** The first is there; the others are not. */
    @Override
    public void matchMods(ModList world, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        List<Mod> missing = ModCheck.of(world, ours).missing();
        int n = Math.min(1, missing.size());
        later(then, new Matched(missing.subList(0, n), missing.subList(n, missing.size())));
    }

    /** Takes what is dropped for the first one wanted, if its name starts so. */
    @Override
    public void takeMods(List<Mod> wanted, List<Path> files, ModList ours, Path modsFolder, Consumer<Answer<Matched>> then) {
        int n = files.stream().anyMatch(f -> f.getFileName().toString().startsWith(wanted.get(0).id())) ? 1 : 0;
        later(then, new Matched(wanted.subList(0, n), wanted.subList(n, wanted.size())));
    }

    /** One of plain colour for the first. */
    @Override
    public void pictures(List<Mod> mods, Consumer<Answer<java.util.Map<String, byte[]>>> then) {
        var image = new java.awt.image.BufferedImage(PICTURE, PICTURE, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < PICTURE; x++) for (int y = 0; y < PICTURE; y++) image.setRGB(x, y, 0xFF3366CC + x * 2);
        var png = new java.io.ByteArrayOutputStream();
        try {
            javax.imageio.ImageIO.write(image, "png", png);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        later(then, java.util.Map.of(mods.get(0).sha512(), png.toByteArray()));
    }
}
