package com.overlobby.mod.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.overlobby.mod.Hooks;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.Door.Waiting;
import com.overlobby.shared.Words;
import java.util.Locale;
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

/** Someone waits to join. One at a time, so it is clear who the keys are for. */
final class AskToast implements Toast {
    static final int LET_IN = InputConstants.KEY_Y;
    static final int BLOCK = InputConstants.KEY_N;
    /** A key that was meant for the game right before shouldn't count. */
    private static final long SETTLE_MS = 600;

    private static AskToast shown;

    private final Waiting who;
    private final long since = System.currentTimeMillis();

    private AskToast(Waiting who) {
        this.who = who;
    }

    /** Called every tick of the game. */
    static void look(WorldSide world) {
        // The Friends page has the same question with buttons, and the toast would cover them.
        if (shown != null && (shown.isOver(world) || Ui.shown() instanceof FriendsPage)) shown = null;
        if (Ui.shown() instanceof FriendsPage) return;
        if (shown != null || world == null) return;
        var waiting = world.sharing().door().waiting();
        if (waiting.isEmpty()) return;
        shown = new AskToast(waiting.get(0));
        Ui.toast(shown);
    }

    /** True when the key was an answer. */
    static boolean pressed(int key) {
        WorldSide world = WorldSide.current();
        AskToast toast = shown;
        if (toast == null || world == null || toast.isOver(world) || Ui.shown() != null) return false;
        if (key != LET_IN && key != BLOCK) return false;
        if (System.currentTimeMillis() - toast.since < SETTLE_MS) return false;
        if (key == LET_IN) world.sharing().door().letIn(toast.who.person());
        else world.block(toast.who.person());
        shown = null;
        return true;
    }

    private boolean isOver(WorldSide world) {
        return world == null || world.sharing().door().waiting().stream().noneMatch(one -> one == who);
    }

    private static String key(int key) {
        //? if >=26.3 {
        return InputConstants.Type.KEYBOARD.getOrCreate(key).getDisplayName().getString();
        //?} else {
        /*return InputConstants.Type.KEYSYM.getOrCreate(key).getDisplayName().getString();
        *///?}
    }

    private static String keys(String words, int key) {
        return Words.get(words, key(key).toUpperCase(Locale.ROOT));
    }

    @Override
    public int width() {
        return 190;
    }

    @Override
    public int height() {
        return Hooks.has("keys") ? 46 : 32;
    }

    private void paint(Draw draw) {
        draw.box(0, 0, width(), height(), 0xFF000000);
        draw.box(1, 1, width() - 2, height() - 2, 0xF0120F1E);
        draw.box(1, 1, 2, height() - 2, Ui.LIME);
        draw.text(who.person().name(), 10, 7, Ui.WHITE);
        draw.text(Words.get("friends.waiting"), 10, 18, Ui.GREY);
        if (!Hooks.has("keys")) return;
        String yes = keys("toast.let_in", LET_IN);
        draw.text(yes, 10, 32, Ui.LIME);
        draw.text(keys("toast.block", BLOCK), 10 + draw.font().width(yes) + 14, 32, Ui.WHITE);
    }

    private Visibility visibility() {
        return this == shown ? Visibility.SHOW : Visibility.HIDE;
    }

    //? if >=1.21.2 {
    @Override
    public Visibility getWantedVisibility() {
        return visibility();
    }

    @Override
    public void update(ToastManager toasts, long visibleForMs) {}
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
        paint(new Draw(graphics, toasts.getMinecraft().font));
        return visibility();
    }
    *///?} else {
    /*@Override
    public Visibility render(PoseStack graphics, ToastComponent toasts, long visibleForMs) {
        paint(new Draw(graphics, toasts.getMinecraft().font));
        return visibility();
    }
    *///?}
}
