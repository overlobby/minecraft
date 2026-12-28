package com.overlobby.mod.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * A note that needs no answer, as the game tells of an advancement: "You can host Our base", "It's in
 * Singleplayer.". The second line may take two, for a reason with what to do, where the game makes room.
 */
final class NoteToast extends OurToast {
    private static final long SHOWN_MS = 6000;
    private static final int WIDTH = 160;
    /** The room for text: from the left edge's mark to a little short of the right. */
    private static final int TEXT_WIDTH = WIDTH - 16;
    // The game gives a taller toast the slots it covers. Before 1.19 it puts each toast at its place times
    // its own height, so a taller one would cover the next: one line there.
    //? if >=1.19 {
    static final int MOST_LINES = 2;
    //?} else {
    /*static final int MOST_LINES = 1;
    *///?}

    private final String first;
    private final List<String> second;
    private final BooleanSupplier seen;

    NoteToast(String first, String second) {
        this(first, second, () -> false);
    }

    /** @param seen whether what it says is on the screen now, so the note only covers it */
    NoteToast(String first, String second, BooleanSupplier seen) {
        this.seen = seen;
        this.first = Ui.fit(Ui.game().font, first, TEXT_WIDTH);
        List<String> all = Ui.wrap(Ui.game().font, second, TEXT_WIDTH);
        List<String> shown = new ArrayList<>(all.subList(0, Math.min(MOST_LINES, all.size())));
        if (all.size() > MOST_LINES) {
            // The last line shown says that more was cut.
            String last = shown.get(MOST_LINES - 1) + " " + all.get(MOST_LINES);
            shown.set(MOST_LINES - 1, Ui.fit(Ui.game().font, last, TEXT_WIDTH));
        }
        this.second = shown;
    }

    @Override
    public int width() {
        return WIDTH;
    }

    @Override
    public int height() {
        return 21 + Math.max(1, second.size()) * Page.LINE;
    }

    @Override
    protected void paint(Draw draw) {
        draw.text(first, 10, 7, Ui.LIME);
        for (int i = 0; i < second.size(); i++) draw.text(second.get(i), 10, 18 + i * Page.LINE, Ui.WHITE);
    }

    @Override
    protected boolean over() {
        return seenMs >= SHOWN_MS || seen.getAsBoolean();
    }
}
