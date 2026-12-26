package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Status;
import com.overlobby.mod.Game;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Words;
import java.util.Arrays;

/**
 * "Save and quit": the last upload, then the world goes by itself to the next host who is in it ("Ben
 * is taking over"). "Quit anyway" once saving takes long: what was not sent stays on this computer.
 */
final class LeavingPage extends Page {
    private static final int ANYWAY_TICKS = 20 * 20;
    private int ticks;
    /** Who was first in line when the page came, as names are read only while the world is hosted. */
    private final String next;
    /** What is said when friends are still in and none of them can take the world over; else empty. */
    private final String alone;

    LeavingPage() {
        super(null, null, "");
        next = nextHost();
        alone = alone();
    }

    /** The first other member in the world, in the owner's order: the one the core hands it to. */
    private static String nextHost() {
        Status s = SharedScreens.status();
        People p = Hosts.people();
        if (p == null || s.inWorld().isEmpty()) return "";
        for (Member m : p.members()) if (m.member().equals(s.inWorld().get(0))) return Hosts.nameOf(m);
        return "";
    }

    /** Only said: the save goes on meanwhile. How to have it otherwise next time is said once for a world. */
    private static String alone() {
        WorldSide world = WorldSide.current();
        if (world == null || world.guests().isEmpty() || !SharedScreens.status().inWorld().isEmpty()) return "";
        String line = Words.get("leave.nobody");
        return ShareToast.mayAskAtLeaving(world) ? line + " " + Words.get("leave.share_next") : line;
    }

    @Override
    Object contents() {
        Status s = SharedScreens.status();
        long percent = s.progress().total() <= 0 ? -1 : s.progress().done() * 100 / s.progress().total();
        return Arrays.asList(s.phase(), mayQuitAnyway(s), percent);
    }

    @Override
    int titleY() {
        return -1;
    }

    /**
     * After a while on this page; while saving, also once the core allows it, as it counts from "Save and
     * quit", which may be before this page came.
     */
    private boolean mayQuitAnyway(Status s) {
        return ticks >= ANYWAY_TICKS || s.phase() != Phase.HANDING_OVER && Local.worldsIfMade().mayQuitAnyway();
    }

    @Override
    public void tick() {
        ticks++;
        Phase phase = SharedScreens.status().phase();
        // Hosting again: nobody took the world over, and it goes on here.
        if (phase == Phase.HOSTING && ticks > 40 && Ui.shown() == this) {
            Ui.show(null);
            Ui.chat(Game.text(Words.get("leave.still_open")));
            return;
        }
        if ((phase == Phase.IDLE || phase == Phase.ENDED) && ticks > 40 && Ui.shown() == this) {
            // Over without the core closing the world: it was never hosted here.
            if (Ui.game().level != null) Ui.leaveWorld(Ui.title());
            else Ui.show(Ui.title());
            return;
        }
        super.tick();
    }

    @Override
    void build(int left) {
        Status s = SharedScreens.status();
        boolean handing = s.phase() == Phase.HANDING_OVER;
        // Not the status's host name: that is who held the world last, never who it goes to.
        String to = Words.clean(next, 32);
        boolean anyway = mayQuitAnyway(s);
        String text = !to.isEmpty() ? Words.get("leave.taking_over", to)
                : handing ? Words.get("leave.handing")
                : Words.get(anyway ? "leave.still" : "saving");
        int y = lines(height / 2 - 30, text, Ui.WHITE, Ui.TEXT) + 4;
        if (!anyway || !to.isEmpty()) {
            // The last upload's progress; once it is up, the bar is full while the next host opens it.
            long total = s.progress().total();
            long done = handing ? 1 : total <= 0 ? 0 : s.progress().done();
            int at = y;
            draw(draw -> draw.bar(width / 2 - BUTTON / 2, at, BUTTON, done, handing ? 1 : total));
            y += 9;
        }
        if (!alone.isEmpty() && !handing) y = lines(y + 4, alone, Ui.GREY, Ui.TEXT);
        if (!anyway) return;
        if (!handing) y = lines(y + 4, Words.get("leave.anyway.line"), Ui.GREY, Ui.TEXT);
        centred(y + 8, Words.get("leave.anyway"), () -> Local.worlds().quitAnyway());
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
