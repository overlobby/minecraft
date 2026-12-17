package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import com.overlobby.mod.WorldSide;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?}

/**
 * A screen of ours: built anew when what it shows has changed, and gone when the world is.
 */
abstract class Page extends Screen {
    static final int WIDTH = 310;
    static final int ROW = 24;

    final WorldSide world;
    private final Screen back;
    private final List<Consumer<Draw>> drawn = new ArrayList<>();
    private Object built;

    Page(WorldSide world, Screen back, String title) {
        super(Game.text(title));
        this.world = world;
        this.back = back;
    }

    /** Adds the buttons and texts. */
    abstract void build(int left);

    /** Everything that decides which buttons there are. */
    abstract Object contents();

    @Override
    protected void init() {
        drawn.clear();
        built = contents();
        drawn.add(draw -> draw.centered(title.getString(), width / 2, 12, Ui.WHITE));
        build(width / 2 - WIDTH / 2);
    }

    @Override
    public void tick() {
        if (WorldSide.current() != world) {
            Ui.show(null);
        } else if (!contents().equals(built)) {
            rebuild();
        }
    }

    final void rebuild() {
        //? if >=1.19.4 {
        rebuildWidgets();
        //?} else {
        /*init(Ui.game(), width, height);
        *///?}
    }

    final void button(int x, int y, int width, String text, String hint, Runnable action) {
        addRenderableWidget(Ui.button(x, y, width, text, hint, action));
    }

    final void button(int x, int y, int width, String text, Runnable action) {
        button(x, y, width, text, "", action);
    }

    final void draw(Consumer<Draw> what) {
        drawn.add(what);
    }

    /** Cut to fit, so nothing runs into a button. */
    final String fit(String text, int width) {
        return font.width(text) <= width ? text : font.plainSubstrByWidth(text, width - font.width("…")) + "…";
    }

    @Override
    public void onClose() {
        Ui.show(back);
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    //? if >=26.4 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        Draw draw = new Draw(graphics, font);
    //?} elif >=26.1 {
    /*@Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float part) {
        super.extractRenderState(graphics, mouseX, mouseY, part);
        Draw draw = new Draw(graphics, font);
    *///?} elif >=1.20 {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float part) {
        //? if <1.20.2
        /^renderBackground(graphics);^/
        super.render(graphics, mouseX, mouseY, part);
        Draw draw = new Draw(graphics, font);
    *///?} else {
    /*@Override
    public void render(PoseStack graphics, int mouseX, int mouseY, float part) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, part);
        Draw draw = new Draw(graphics, font);
    *///?}
        drawn.forEach(one -> one.accept(draw));
    }
}
