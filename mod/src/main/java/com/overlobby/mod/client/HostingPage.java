package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Question;
import com.overlobby.core.Worlds.Status;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.shared.Times;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/**
 * Opening a shared world here: how far the copy is, and the one question there is when the last host
 * vanished and progress may be lost.
 */
final class HostingPage extends Page {
    /** How long the core may take to say that it began, before this page is taken for over. */
    private static final int BEGIN_TICKS = 200;

    /** What the core said last as this page came: the end of an earlier world, or nothing yet. */
    private final Status before = SharedScreens.status();
    private int ticks;

    HostingPage(Screen back) {
        super(null, back instanceof HostingPage ? null : back, "");
    }

    @Override
    Object contents() {
        Status s = SharedScreens.status();
        long percent = s.progress().total() <= 0 ? -1 : s.progress().done() * 100 / s.progress().total();
        return Arrays.asList(s.phase(), s.question(), percent, s.hostName(), cancellable(), name());
    }

    @Override
    int titleY() {
        return -1;
    }

    private static String name() {
        World w = SharedScreens.world(SharedScreens.status().world());
        return w == null ? "" : Words.clean(w.name(), 64);
    }

    @Override
    public void tick() {
        Phase phase = SharedScreens.status().phase();
        // Not begun yet: the core says so a moment after this page is there.
        if ((phase == Phase.IDLE || phase == Phase.ENDED) && SharedScreens.status() == before && ++ticks < BEGIN_TICKS) {
            super.tick();
            return;
        }
        // Open, or over: the game's own screens or the notice take it from here.
        if (phase == Phase.HOSTING || phase == Phase.IDLE || phase == Phase.ENDED) {
            if (Ui.shown() == this && SharedScreens.status().question() == null) Ui.show(Ui.game().level == null ? Ui.worldList() : null);
            return;
        }
        super.tick();
    }

    @Override
    void build(int left) {
        Status s = SharedScreens.status();
        Question q = s.question();
        int y = height / 2 - 30;
        if (q != null) {
            question(left, y, q);
            return;
        }
        String name = name();
        String text = s.phase() == Phase.AWAY ? Words.get("host.away")
                : name.isEmpty() ? Words.get("host.opening.nobody") : Words.get("host.opening", name);
        y = lines(y, text, Ui.WHITE, Ui.TEXT) + 4;
        if (s.progress().total() > 0) {
            int at = y;
            draw(draw -> draw.bar(width / 2 - BUTTON / 2, at, BUTTON, s.progress().done(), s.progress().total()));
            y += 9;
        }
        if (cancellable()) centred(y + 14, Words.get("cancel"), this::onClose);
    }

    /**
     * "Anna's last 40 minutes weren't saved", or "Our copy of this world is gone": go on from the last save
     * there is, or wait for whoever has a newer one. Waiting is offered only for someone by name: for nobody
     * in particular it could last for ever.
     */
    private void question(int left, int y, Question q) {
        String host = Words.clean(q.lastHost(), 32);
        String text = switch (q.kind()) {
            case "OLDER" -> host.isEmpty() ? Words.get("question.older.nobody") : Words.get("question.older", host);
            default -> Times.lost(host, q.lostS());
        };
        y = lines(y, text, Ui.WHITE, Ui.TEXT) + 10;
        String go = q.savedAt() <= 0 ? Words.get("question.go.unknown") : Words.get("question.go", Times.clock(q.savedAt()));
        // Only to be told: under five minutes, from someone who didn't finish.
        if (q.kind().equals("TOLD") || host.isEmpty()) {
            button(width / 2 - 100, y, 200, fit(go, 192), () -> Local.worlds().answer(true));
            return;
        }
        pair(left, y, go, () -> Local.worlds().answer(true), Words.get("question.wait", host), this::waitFor);
    }

    /** Waits for the last host: this game joins the world once it is open again, wherever. */
    private void waitFor() {
        pressedAs("wait for the last host");
        Status s = SharedScreens.status();
        World w = SharedScreens.world(s.world());
        String host = s.question() == null ? "" : s.question().lastHost();
        Local.worlds().answer(false);
        if (w != null) {
            Ui.show(new MovingPage(Ui.server(Words.clean(w.name(), 64), w.address()), host, true));
        } else {
            Ui.show(Ui.game().level == null ? Ui.worldList() : null);
        }
    }

    /** Nothing is held yet: getting the copy ready, or waiting for a turn. */
    private static boolean cancellable() {
        Phase phase = SharedScreens.status().phase();
        return phase == Phase.PREPARING || phase == Phase.WAITING;
    }

    /** Leaving this page stops what holds nothing yet, so that no world opens later by itself. */
    @Override
    public void onClose() {
        if (cancellable()) Local.worldsIfMade().cancel();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
