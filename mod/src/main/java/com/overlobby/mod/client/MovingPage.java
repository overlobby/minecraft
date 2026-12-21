package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Phase;
import com.overlobby.mod.Local;
import com.overlobby.shared.StatusPing;
import com.overlobby.shared.Words;
import java.util.ArrayDeque;
import java.util.Arrays;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * "The host left. Ben is opening the world.", or "Waiting for Anna": asks the address every few seconds,
 * and joins once the world is open there. No time limit: the player cancels.
 */
final class MovingPage extends Page {
    private static final int ASK_EVERY_TICKS = 60;
    /**
     * Joins from this page, when they were: a server that sends MOVING at every join would keep the game
     * joining for ever. After this many in a minute the page says it gave up, and waits for Cancel.
     */
    private static final ArrayDeque<Long> JOINS = new ArrayDeque<>();
    private static final int MAX_JOINS = 3;
    private static final long JOINS_WITHIN_NANOS = 60_000_000_000L;

    private final ServerData server;
    private final String name;
    private volatile boolean asking;
    private volatile boolean open;
    private int ticks;
    private boolean gaveUp;

    /**
     * @param waiting nobody is known to be opening the world: this game waits for {@code name}, who it chose to
     *                wait for rather than go on without their last minutes, or for the world when it is empty
     */
    MovingPage(ServerData server, String name, boolean waiting) {
        this(server, name, title(Words.clean(name, 32), waiting));
    }

    /** With a title of its own, such as "Anna is hosting now." for the game that lost the world while away. */
    MovingPage(ServerData server, String name, String title) {
        super(null, Ui.title(), title);
        this.server = server;
        this.name = name;
    }

    private static String title(String name, boolean waiting) {
        if (waiting) return name.isEmpty() ? Words.get("moving.waiting.nobody") : Words.get("moving.waiting", name);
        return name.isEmpty() ? Words.get("moving.nobody") : Words.get("moving.title", name);
    }

    @Override
    Object contents() {
        return Arrays.asList(name, gaveUp);
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        // The title over as many lines as it takes: a long name would run off a narrow screen.
        int y = lines(height / 2 - 30, title.getString(), Ui.WHITE, Ui.TEXT) + 5;
        y = lines(y, Words.get(gaveUp ? "moving.gave_up" : "moving.line"), gaveUp ? Ui.AMBER : Ui.GREY, Ui.TEXT);
        centred(y + LINE, Words.get("cancel"), this::onClose);
    }

    @Override
    public void tick() {
        super.tick();
        if (Ui.shown() != this || gaveUp) return;
        // This game hosts it now: the core's own page shows that.
        Phase phase = Local.worldsIfMade().status().phase();
        if (phase != Phase.IDLE && phase != Phase.PLAYING && phase != Phase.MOVING && phase != Phase.ENDED) return;
        if (open) {
            open = false;
            long now = System.nanoTime();
            while (!JOINS.isEmpty() && now - JOINS.peekFirst() > JOINS_WITHIN_NANOS) JOINS.pollFirst();
            if (JOINS.size() >= MAX_JOINS) {
                gaveUp = true;
                return;
            }
            JOINS.addLast(now);
            Ui.connect(Ui.title(), server);
            return;
        }
        // Not at once: the world was open there a moment ago, and Cancel is on screen meanwhile.
        if (asking || ++ticks % ASK_EVERY_TICKS != 0) return;
        asking = true;
        ServerAddress at = ServerAddress.parseString(server.ip);
        Thread t = new Thread(() -> {
            try {
                open = StatusPing.ask(at.getHost(), at.getPort()) == StatusPing.Result.OPEN;
            } finally {
                asking = false;
            }
        }, "Overlobby waiting");
        t.setDaemon(true);
        t.start();
    }

    /** A takeover this game started meanwhile, holding nothing yet, ends with the wait. */
    @Override
    public void onClose() {
        Phase phase = Local.worldsIfMade().status().phase();
        if (phase == Phase.PREPARING || phase == Phase.WAITING) Local.worldsIfMade().cancel();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
