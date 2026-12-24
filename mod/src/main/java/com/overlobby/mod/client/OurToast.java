package com.overlobby.mod.client;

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

/** A toast in our look: what each version of the game asks of one is here. */
abstract class OurToast implements Toast {
    /** How long the game has shown it. */
    protected long seenMs;

    /** What stands in the frame. */
    protected abstract void paint(Draw draw);

    protected abstract boolean over();

    private void frame(Draw draw) {
        draw.box(0, 0, width(), height(), 0xFF000000);
        draw.box(1, 1, width() - 2, height() - 2, 0xF0120F1E);
        draw.box(1, 1, 2, height() - 2, Ui.LIME);
        paint(draw);
    }

    //? if >=1.21.2 {
    @Override
    public Visibility getWantedVisibility() {
        return over() ? Visibility.HIDE : Visibility.SHOW;
    }

    @Override
    public void update(ToastManager toasts, long visibleForMs) {
        seenMs = visibleForMs;
    }
    //?}

    //? if >=26.1 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, Font font, long visibleForMs) {
        frame(new Draw(graphics, font));
    }
    //?} elif >=1.21.2 {
    /*@Override
    public void render(GuiGraphics graphics, Font font, long visibleForMs) {
        frame(new Draw(graphics, font));
    }
    *///?} elif >=1.20 {
    /*@Override
    public Visibility render(GuiGraphics graphics, ToastComponent toasts, long visibleForMs) {
        seenMs = visibleForMs;
        frame(new Draw(graphics, toasts.getMinecraft().font));
        return over() ? Visibility.HIDE : Visibility.SHOW;
    }
    *///?} else {
    /*@Override
    public Visibility render(PoseStack graphics, ToastComponent toasts, long visibleForMs) {
        seenMs = visibleForMs;
        frame(new Draw(graphics, toasts.getMinecraft().font));
        return over() ? Visibility.HIDE : Visibility.SHOW;
    }
    *///?}
}
