package com.overlobby.mod.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.toasts.Toast;
//? if >=26.1 {
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.ToastManager;
//?} elif >=1.21.2 {
/*import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.ToastManager;
*///?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.ToastComponent;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.components.toasts.ToastComponent;
*///?}

/**
 * A note that needs no answer, as the game tells of an advancement: "You can host Our base", "It's in
 * Singleplayer.". The second line may take two, for a reason with what to do, where the game makes room.
 */
final class NoteToast implements Toast {
    private static final long SHOWN_MS = 6000;
    private static final int WIDTH = 160;
    /** The room for text: from the left edge's mark to a little short of the right. */
    private static final int TEXT_WIDTH = WIDTH - 16;
    // The game gives a taller toast the slots it covers. Before 1.19 it puts each toast at its place times
    // its own height, so a taller one would cover the next: one line there.
    //? if >=1.19 {
    private static final int MOST_LINES = 2;
    //?} else {
    /*private static final int MOST_LINES = 1;
    *///?}

    private final String first;
    private final List<String> second;
    private long seenMs;

    NoteToast(String first, String second) {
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

    private void paint(Draw draw) {
        draw.box(0, 0, width(), height(), 0xFF000000);
        draw.box(1, 1, width() - 2, height() - 2, 0xF0120F1E);
        draw.box(1, 1, 2, height() - 2, Ui.LIME);
        draw.text(first, 10, 7, Ui.LIME);
        for (int i = 0; i < second.size(); i++) draw.text(second.get(i), 10, 18 + i * Page.LINE, Ui.WHITE);
    }

    private Visibility visibility() {
        return seenMs >= SHOWN_MS ? Visibility.HIDE : Visibility.SHOW;
    }

    //? if >=1.21.2 {
    @Override
    public Visibility getWantedVisibility() {
        return visibility();
    }

    @Override
    public void update(ToastManager toasts, long visibleForMs) {
        seenMs = visibleForMs;
    }
    //?}

    //? if >=26.1 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, Font font, long visibleForMs) {
        paint(new Draw(graphics, font));
    }
    //?} elif >=1.21.2 {
    /*@Override
    public void render(GuiGraphics graphics, Font font, long visibleForMs) {
        paint(new Draw(graphics, font));
    }
    *///?} elif >=1.20 {
    /*@Override
    public Visibility render(GuiGraphics graphics, ToastComponent toasts, long visibleForMs) {
        seenMs = visibleForMs;
        paint(new Draw(graphics, toasts.getMinecraft().font));
        return visibility();
    }
    *///?} else {
    /*@Override
    public Visibility render(PoseStack graphics, ToastComponent toasts, long visibleForMs) {
        seenMs = visibleForMs;
        paint(new Draw(graphics, toasts.getMinecraft().font));
        return visibility();
    }
    *///?}
}
