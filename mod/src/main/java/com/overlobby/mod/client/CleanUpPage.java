package com.overlobby.mod.client;

import com.overlobby.core.QuietLand;
import com.overlobby.core.QuietLand.Dimension;
import com.overlobby.core.Worlds.Mark;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Progress;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Save;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.LandRemoval;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.mod.SharedWorld;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.LandMap;
import com.overlobby.shared.Times;
import com.overlobby.shared.Words;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.MinecraftServer;

/**
 * Friends, "Free up space": looks for land that people only passed by, shows on a map what stays and what
 * goes, and takes it out once the owner says so. Nothing is removed before that.
 */
final class CleanUpPage extends Page {
    private enum Step { LOOKING, FOUND, NOTHING, WORKING, DONE, FAILED, STOPPED }

    private static final int MAP = 120;
    private static final int GAP = 14;
    private static final int STAYS = 0xFF6B9C47;
    private static final int GOES = 0xFF7A552C;
    private static final int NEVER_SEEN = 0xFF0C0F12;
    private static final int FRAME = 0xFF808080;
    private static final int TRACK = 0xFF33333D;
    /** Less than this is not worth asking about. */
    private static final long LEAST = 1 << 20;

    /** One at a time in this game, also after its page was closed. */
    private static volatile boolean busy;

    private final MinecraftServer server;
    private final World shared;
    /** The world's size as the page opened. */
    private final long size;
    private final long limit;
    private volatile Step step = Step.LOOKING;
    private volatile Progress progress = Progress.NONE;
    private volatile boolean closed;
    private volatile long freed;
    /** The saves to go back to; null until read. */
    private volatile List<Mark> marks;
    private QuietLand land;
    private List<LandMap> maps = List.of();
    private int shown;

    CleanUpPage(WorldSide world, World shared, Screen back) {
        super(world, back, Words.get("cleanup.title"));
        this.server = world.server();
        this.shared = shared;
        Save save = SharedScreens.status().save();
        this.size = save.size();
        this.limit = save.limit();
        Local.worlds().marks(shared.id(), a -> marks = a.ok() && a.value() != null ? a.value() : List.of());
        if (busy) {
            step = Step.FAILED;
            return;
        }
        run("look", Step.FAILED, () -> {
            QuietLand found = LandRemoval.find(server, () -> closed, (done, total) -> progress = new Progress(done, total));
            List<LandMap> drawn = found.dimensions().stream().map(d -> LandMap.of(d, MAP)).toList();
            Ui.game().execute(() -> {
                land = found;
                maps = drawn;
                step = found.bytes() < LEAST ? Step.NOTHING : Step.FOUND;
            });
        });
    }

    /** Whether the owner can do this now, for the link to it. */
    static boolean can(World w) {
        return w != null && w.role() == Role.OWNER && Local.sharing().offer().freeUpSpace() && LandRemoval.can() && !busy && SharedWorld.hosted() != null
                && SharedScreens.status().phase() == Phase.HOSTING;
    }

    private interface Work {
        void run() throws IOException;
    }

    private void run(String what, Step otherwise, Work work) {
        busy = true;
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (Throwable e) {
                if (!closed) Mod.warn("Freeing up space ({}) did not work: {}", what, e.toString());
                Ui.game().execute(() -> step = otherwise);
            } finally {
                busy = false;
            }
        }, "Overlobby clean-up");
        t.setDaemon(true);
        t.start();
    }

    private void remove() {
        if (busy || step != Step.FOUND) return;
        progress = Progress.NONE;
        step = Step.WORKING;
        QuietLand goes = land;
        run("remove", Step.STOPPED, () -> {
            try {
                freed = LandRemoval.remove(server, goes, (done, total) -> progress = new Progress(done, total));
            } finally {
                // Also when it stopped half way: what is gone is gone.
                Local.worldsIfMade().shrunk();
            }
            Ui.game().execute(() -> step = Step.DONE);
        });
    }

    @Override
    public void removed() {
        super.removed();
        // Looking is for nothing then; removing goes on.
        if (step == Step.LOOKING) closed = true;
    }

    @Override
    Object contents() {
        return Arrays.asList(step, shown, marks);
    }

    /**
     * How long ago the newest save was that can be gone back to, as the page opened, so before anything went;
     * empty when there is none, or when much was not saved since.
     */
    private String undo() {
        List<Mark> m = marks;
        if (m == null || SharedScreens.status().save().failing()) return "";
        long at = m.stream().mapToLong(Mark::at).max().orElse(0);
        return at <= 0 ? "" : Times.span(Math.max(60, System.currentTimeMillis() / 1000 - at));
    }

    @Override
    void build(int left) {
        switch (step) {
            case LOOKING, WORKING -> waiting();
            case FOUND -> found(left);
            case NOTHING, FAILED, STOPPED -> {
                int top = height / 2 - 24;
                int y = step == Step.NOTHING ? lines(top, Words.get("cleanup.nothing"), Ui.GREY, Ui.TEXT)
                        : wrong(top, Words.get(step == Step.STOPPED ? "cleanup.stopped" : "failed"), Ui.TEXT);
                centred(y + 12, Words.get("friends.done"), this::onClose);
            }
            case DONE -> done(left);
        }
    }

    private void waiting() {
        int y = height / 2 - 24;
        String text = Words.get(step == Step.LOOKING ? "cleanup.looking" : "cleanup.working");
        draw(draw -> {
            draw.centered(text, width / 2, y, Ui.GREY);
            draw.bar(width / 2 - 91, y + 16, 182, progress.done(), progress.total());
        });
        if (step == Step.LOOKING) centred(y + 36, Words.get("cancel"), this::onClose);
    }

    private int top() {
        return Math.max(28, height / 2 - 92);
    }

    /** The map on the left; returns where the text beside it begins. */
    private int map(int left, int top, boolean gone) {
        shown = Math.min(shown, Math.max(0, maps.size() - 1));
        LandMap map = maps.isEmpty() ? new LandMap(List.of()) : maps.get(shown);
        behind(draw -> {
            draw.box(left, top, MAP, MAP, NEVER_SEEN);
            for (LandMap.Strip s : map.strips()) {
                if (s.stays() || !gone) draw.box(left + s.x(), top + s.y(), s.width(), s.height(), s.stays() ? STAYS : GOES);
            }
            draw.frame(left - 1, top - 1, MAP + 2, MAP + 2, FRAME);
        });
        if (maps.size() > 1) {
            String name = name(land.dimensions().get(shown));
            button(left - 1, top + MAP + 4, MAP + 2, fit(name + " (" + Words.get("page.of", shown + 1, maps.size()) + ")", MAP - 6), () -> {
                shown = (shown + 1) % maps.size();
                rebuild();
            });
        }
        return left + MAP + GAP;
    }

    private static String name(Dimension d) {
        return switch (d.path()) {
            case "", "dimensions/minecraft/overworld" -> Words.get("cleanup.overworld");
            case "DIM-1", "dimensions/minecraft/the_nether" -> Words.get("cleanup.nether");
            case "DIM1", "dimensions/minecraft/the_end" -> Words.get("cleanup.end");
            default -> Words.clean(d.path().substring(d.path().lastIndexOf('/') + 1).replace('_', ' '), 32);
        };
    }

    /** Text beside the map; returns the y below it. */
    private int beside(int x, int y, String text, int color, int room) {
        for (String line : Ui.wrap(font, text, room)) {
            int at = y;
            draw(draw -> draw.text(line, x, at, color));
            y += LINE;
        }
        return y + 4;
    }

    private int legend(int x, int y, String text, int color, int room) {
        int at = y;
        draw(draw -> draw.box(x, at, 7, 7, color));
        return beside(x + 11, y, text, Ui.WHITE, room - 11);
    }

    private int size(int x, int y, String value, long now, long less, int room) {
        String title = Words.get("world_size");
        draw(draw -> {
            draw.text(title, x, y, Ui.GREY);
            draw.text(value, x + room - font.width(value), y, Ui.WHITE);
            bar(draw, x, y + 11, room, now, less, limit);
        });
        return y + 22;
    }

    /** How full the world is, and in the land's colour what goes of it. */
    private static void bar(Draw draw, int x, int y, int width, long now, long less, long limit) {
        long all = Math.max(limit, now);
        draw.box(x, y, width, 4, TRACK);
        if (all <= 0) return;
        draw.box(x, y, (int) (width * now / all), 4, GOES);
        draw.box(x, y, (int) (width * Math.max(0, now - less) / all), 4, Ui.LIME);
    }

    private void found(int left) {
        int top = top();
        int x = map(left, top, false);
        int room = WIDTH - MAP - GAP;
        long less = Math.min(land.bytes(), size);
        int y = legend(x, top, Words.get("cleanup.stays"), STAYS, room);
        y = legend(x, y - 2, Words.get("cleanup.goes"), GOES, room);
        y = beside(x, y + 1, Words.get("cleanup.line"), Ui.GREY, room);
        y = size(x, y, Words.get("world_size.after", Words.size(size), Words.size(size - less)), size, less, room);
        // Until the saves are read, nothing is promised.
        String undo = undo();
        if (marks != null) beside(x, y, undo.isEmpty() ? Words.get("cleanup.forever") : Words.get("cleanup.undo", undo), undo.isEmpty() ? Ui.AMBER : Ui.GREY, room);
        pair(left, bottom(top), Words.get("cleanup.button", Words.size(less)), this::remove, Words.get("cancel"), this::onClose);
    }

    private void done(int left) {
        int top = top();
        int x = map(left, top, true);
        int room = WIDTH - MAP - GAP;
        long less = Math.min(freed, size);
        int y = beside(x, top + 20, Words.get("cleanup.done", Words.size(less)), Ui.WHITE, room);
        y = size(x, y + 4, Words.get("world_size.of", Words.size(size - less), Words.size(limit)), size - less, 0, room);
        String undo = undo();
        if (undo.isEmpty()) {
            centred(bottom(top), Words.get("friends.done"), this::onClose);
            return;
        }
        beside(x, y, Words.get("cleanup.missing", undo), Ui.GREY, room);
        pair(left, bottom(top), Words.get("rewind.button"), () -> Ui.show(new RewindPage(shared.id(), shared.name(), this)),
                Words.get("friends.done"), this::onClose);
    }

    /** The buttons, under the map and its own. */
    private int bottom(int top) {
        return Math.min(height - 26, top + MAP + 34);
    }
}
