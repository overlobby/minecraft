package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Save;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Game;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.SaveLines;
import com.overlobby.shared.Words;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
//?} elif >=1.20 {
/*import net.minecraft.client.gui.GuiGraphics;
*///?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
*///?}

/**
 * A screen of ours: built anew when what it shows has changed, and gone when its world is. Pages of
 * shared worlds have no world of this computer ({@code world} null): they also show on the title screen.
 */
abstract class Page extends Screen {
    static final int WIDTH = 310;
    /** Two buttons side by side fill {@link #WIDTH}, 10 apart. */
    static final int HALF = WIDTH / 2 - 5;
    /** A button alone in its row, in the middle. */
    static final int BUTTON = 150;
    static final int ROW = 24;
    /** The height of a line of text. */
    static final int LINE = 11;
    /** How long "Copied" stays on a button that copied something, in ticks. */
    static final int COPIED_TICKS = 30;
    private static final int TRACK = 0xFF33333D;
    /** Over the world behind a page. */
    private static final int SHADE = 0x70000000;

    final WorldSide world;
    private final Screen back;
    private final List<Consumer<Draw>> drawn = new ArrayList<>();
    /** Under the buttons. */
    private final List<Consumer<Draw>> behind = new ArrayList<>();
    private Object built;
    /** Which page of a long list shows, for pages that have one. */
    int page;

    Page(WorldSide world, Screen back, String title) {
        super(Game.text(title));
        this.world = world;
        this.back = back;
    }

    /** Adds the buttons and texts. */
    abstract void build(int left);

    /** What was pressed last on a page of ours, for a bug report. */
    private static String pressed = "";

    /** Everything that decides which buttons there are. */
    abstract Object contents();

    @Override
    protected void init() {
        drawn.clear();
        behind.clear();
        // Grey text would fade on snow or sky. Older games darken the world themselves.
        //? if >=1.20.5
        if (Ui.game().level != null) behind.add(draw -> draw.box(0, 0, width, height, SHADE));
        built = contents();
        build(width / 2 - WIDTH / 2);
        int y = titleY();
        // A long world's name would run off a narrow screen.
        String shown = fit(title.getString(), width - 20);
        if (y >= 0) drawn.add(0, draw -> draw.centered(shown, width / 2, y, Ui.WHITE));
    }

    /** Where the title goes, once the page is built; below 0 for none. */
    int titleY() {
        return 12;
    }

    @Override
    public void tick() {
        if (world != null && WorldSide.current() != world) {
            // A page of a world that is gone; pages without one stay.
            if (Ui.shown() == this) Ui.show(null);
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

    final Button button(int x, int y, int width, String text, String hint, Runnable action) {
        return addRenderableWidget(Ui.button(x, y, width, text, hint, () -> {
            pressed = text.strip();
            action.run();
        }));
    }

    /** In the action of a button with somebody's name on it: what a bug report says was pressed instead. */
    static void pressedAs(String what) {
        pressed = what;
    }

    final Button button(int x, int y, int width, String text, Runnable action) {
        return button(x, y, width, text, "", action);
    }

    /** A button alone in its row, in the middle of the screen. */
    final Button centred(int y, String text, Runnable action) {
        return button(width / 2 - BUTTON / 2, y, BUTTON, fit(text, BUTTON - 8), action);
    }

    /** Two buttons side by side, across the page from {@code left}. */
    final void pair(int left, int y, String first, Runnable firstAction, String second, Runnable secondAction) {
        button(left, y, HALF, fit(first, HALF - 8), firstAction);
        button(left + HALF + 10, y, HALF, fit(second, HALF - 8), secondAction);
    }

    /** The part of a long list that shows now, {@code fits} at a time. */
    final <T> List<T> shown(List<T> all, int fits) {
        page = Math.min(page, last(all, fits));
        return all.subList(page * fits, Math.min(all.size(), (page + 1) * fits));
    }

    /** The last page of a list, from 0. */
    static int last(List<?> all, int fits) {
        return Math.max(0, (all.size() - 1) / fits);
    }

    /** "2 / 3": turns to the next page of a list of {@code last + 1} pages, and from the last to the first. */
    final void pager(int x, int y, int width, int last) {
        button(x, y, width, Words.get("page.of", page + 1, last + 1), () -> {
            page = page == last ? 0 : page + 1;
            rebuild();
        });
    }

    final void draw(Consumer<Draw> what) {
        drawn.add(what);
    }

    /** Drawn before the buttons, so also the place to say which of them show. */
    final void behind(Consumer<Draw> what) {
        behind.add(what);
    }

    /** What went wrong with something pressed on this page, for those that have a place for it. */
    void say(String problem) {}

    /** Text over as many lines as it takes, as wide as {@code width}, centred on the page; returns the y below it. */
    final int lines(int y, String text, int color, int width) {
        for (String line : Ui.wrap(font, text, width)) {
            int at = y;
            draw(draw -> draw.centered(line, this.width / 2, at, color));
            y += LINE;
        }
        return y;
    }

    /** What went wrong, as {@link #lines}, with "Report" behind it if nobody knows why. */
    final int wrong(int y, String text, int width) {
        List<String> all = Ui.wrap(font, text, width);
        if (!Report.unexplained(text)) return lines(y, text, Ui.AMBER, width);
        for (int i = 0; i < all.size() - 1; i++) y = lines(y, all.get(i), Ui.AMBER, width);
        String last = all.get(all.size() - 1);
        int link = reportWidth();
        if (font.width(last) + 6 + link > width) {
            y = lines(y, last, Ui.AMBER, width) + 2;
            report(this.width / 2 - link / 2, y, text);
            return y + LINE;
        }
        int x = (this.width - font.width(last) - 6 - link) / 2;
        int at = y;
        draw(draw -> draw.text(last, x, at, Ui.AMBER));
        report(x + font.width(last) + 6, y, text);
        return y + LINE;
    }

    /** How many lines {@link #wrong} takes. */
    final int wrongLines(String text, int width) {
        List<String> all = Ui.wrap(font, text, width);
        boolean below = Report.unexplained(text) && font.width(all.get(all.size() - 1)) + 6 + reportWidth() > width;
        return all.size() + (below ? 1 : 0);
    }

    final int reportWidth() {
        return Draw.BUG + 4 + font.width(Words.get("report.short"));
    }

    /** The bug and "Report", beside a line of text at {@code y}. */
    final void report(int x, int y, String wrong) {
        String text = Words.get("report.short");
        Spot spot = addRenderableWidget(new Spot(x, y - 2, reportWidth(), 13, Words.get("report.title"), font, () -> reportThis(wrong)));
        draw(draw -> {
            int color = spot.pointed() ? Ui.LIME : Ui.WHITE;
            draw.bug(x, y - 2, color);
            link(draw, text, x + Draw.BUG + 4, y, color);
        });
    }

    /** @param wrong what this page says went wrong */
    final void reportThis(String wrong) {
        Ui.show(new ReportPage(this, getClass().getSimpleName() + ", " + pressed + ": " + wrong, true, null));
    }

    /** Grey text that leads somewhere, for what few people need. */
    final void link(int x, int y, String text, Runnable action) {
        addRenderableWidget(Ui.link(x, y, text, Ui.GREY, font, action));
    }

    static void link(Draw draw, String text, int x, int y, int color) {
        draw.text(text, x, y, color);
        draw.box(x, y + 9, draw.font().width(text) - 1, 1, color);
    }

    /** "Report bug" with the bug before it, half a page wide. */
    final void reportButton(int x, int y, Runnable action) {
        // The spaces are the bug's room.
        String text = "    " + fit(Words.get("report.button"), HALF - 24);
        button(x, y, HALF, text, action);
        draw(draw -> draw.bug(x + (HALF - font.width(text)) / 2, y + 4, Ui.WHITE));
    }

    static Save save() {
        return SharedScreens.status().save();
    }

    /** The world has co-hosts and is hosted here, and its size was measured. */
    final boolean sizeShown() {
        return ShareSwitch.on(world) && SharedScreens.hosted() != null && save().size() > 0 && save().limit() > 0;
    }

    /** How full the world is, and under that what makes room; {@link com.overlobby.shared.FriendsLayout#SIZE} high. */
    final void size(int x, int y, int room) {
        String title = Words.get("world_size");
        draw(draw -> {
            Save save = save();
            boolean nearly = SaveLines.nearlyFull(save);
            String of = Words.get("world_size.of", Words.size(save.size()), Words.size(save.limit()));
            draw.text(title, x, y, Ui.GREY);
            draw.text(of, x + room - font.width(of), y, nearly ? Ui.AMBER : Ui.WHITE);
            draw.box(x, y + 11, room, 4, TRACK);
            draw.box(x, y + 11, (int) (room * Math.min(save.size(), save.limit()) / Math.max(1, save.limit())), 4, nearly ? Ui.AMBER : Ui.LIME);
        });
        World w = SharedScreens.hosted();
        if (w == null) return;
        int under = y + 18;
        int left = room;
        if (SaveLines.nearlyFull(save()) && CleanUpPage.can(w)) {
            String clean = Words.get("cleanup.title");
            link(x, under, clean, () -> Ui.show(new CleanUpPage(world, w, this)));
            left -= font.width(clean) + 8;
        }
        if (save().limit() >= Ultra.world()) return;
        String more = Words.size(Ultra.world());
        if (w.role() == Role.OWNER) {
            String text = longest(left, Words.get("ultra", more), Words.get("ultra.short", more), Words.get("ultra.shortest"));
            addRenderableWidget(Ui.link(x + room - font.width(text), under, text, Ui.LIME, font, () -> Ui.browse(Ultra.PAGE)));
        } else if (SaveLines.nearlyFull(save())) {
            // Only the owner's plan counts.
            String owner = Words.clean(w.owner(), 32);
            String text = fit(longest(room, Words.get("ultra.owner", owner, more), Words.get("ultra.owner.short", owner)), room);
            draw(draw -> draw.text(text, x + room - font.width(text), under, Ui.GREY));
        }
    }

    /** The first that has room, else the last. */
    private String longest(int room, String... texts) {
        for (String text : texts) if (font.width(text) <= room) return text;
        return texts[texts.length - 1];
    }

    /** A name the person can click, in the game's plain-text style. */
    final void name(int x, int y, int width, String text, Runnable action) {
        addRenderableWidget(Ui.plain(x, y, Math.min(width, font.width(text)), text, font, action));
    }

    /** Cut to fit, so nothing runs into a button. */
    final String fit(String text, int width) {
        return Ui.fit(font, text, width);
    }

    @Override
    public void onClose() {
        Ui.show(back);
    }

    /** The screen this page goes back to. */
    final Screen back() {
        return back;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    //? if >=26.4 {
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        Draw draw = new Draw(graphics, font);
        behind.forEach(one -> one.accept(draw));
        super.extractRenderState(graphics);
    //?} elif >=26.1 {
    /*@Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float part) {
        Draw draw = new Draw(graphics, font);
        behind.forEach(one -> one.accept(draw));
        super.extractRenderState(graphics, mouseX, mouseY, part);
    *///?} elif >=1.20 {
    /*@Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float part) {
        Draw draw = new Draw(graphics, font);
        // From 1.20.2 to 1.21.5 the game draws the background in there: see renderBackground.
        //? if <1.20.2
        /^renderBackground(graphics);^/
        //? if <1.20.2 || >=1.21.6
        /^behind.forEach(one -> one.accept(draw));^/
        super.render(graphics, mouseX, mouseY, part);
    *///?} else {
    /*@Override
    public void render(PoseStack graphics, int mouseX, int mouseY, float part) {
        Draw draw = new Draw(graphics, font);
        renderBackground(graphics);
        behind.forEach(one -> one.accept(draw));
        super.render(graphics, mouseX, mouseY, part);
    *///?}
        drawn.forEach(one -> one.accept(draw));
    }

    //? if >=1.20.2 && <1.21.6 {
    /*@Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float part) {
        super.renderBackground(graphics, mouseX, mouseY, part);
        Draw draw = new Draw(graphics, font);
        behind.forEach(one -> one.accept(draw));
    }
    *///?}
}
