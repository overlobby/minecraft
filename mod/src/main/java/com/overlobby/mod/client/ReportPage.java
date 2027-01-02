package com.overlobby.mod.client;

import com.overlobby.core.Overlobby;
import com.overlobby.mod.Game;
import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
//? if >=1.19.2 {
import net.minecraft.client.gui.components.MultiLineEditBox;
//?} else {
/*import net.minecraft.client.gui.components.EditBox;
*///?}
import net.minecraft.client.gui.screens.Screen;

/**
 * "Report a bug": what the person types, and what goes with it. That is listed here, so change the text with
 * the core's BugReport.
 */
final class ReportPage extends Page {
    /** The core may have no way to answer, such as when its folder can't be used. */
    private static final int GIVE_UP_TICKS = 30 * 20;
    //? if >=1.19.2 {
    private static final int BOX = 72;
    /** The game counts the characters below the box. */
    private static final int COUNT = 16;
    //?} else {
    /*private static final int BOX = 20;
    private static final int COUNT = 7;
    *///?}

    private enum Step { TYPING, SENDING, SENT }

    private final String about;
    private final Path crash;
    /** We know what failed, so nothing has to be typed. */
    private final boolean known;
    private String typed = "";
    private String problem = "";
    private Step step = Step.TYPING;
    private int ticks;
    private Button send;

    /**
     * @param about where the person was and what failed
     * @param known whether something failed, or they came by themselves
     * @param crash the game's crash report, or null
     */
    ReportPage(Screen back, String about, boolean known, Path crash) {
        super(null, back, Words.get("report.title"));
        this.about = about;
        this.known = known;
        this.crash = crash;
    }

    @Override
    Object contents() {
        return List.of(step, problem);
    }

    @Override
    int titleY() {
        return step == Step.SENT ? -1 : top();
    }

    private int top() {
        return Math.max(8, (height - 74 - BOX - COUNT - 3 * LINE) / 2);
    }

    @Override
    public void tick() {
        if (step == Step.SENDING && ++ticks > GIVE_UP_TICKS) sent("unreachable");
        super.tick();
    }

    @Override
    void build(int left) {
        if (step == Step.SENT) {
            int y = lines(height / 2 - 44, Words.get("report.sent"), Ui.WHITE, Ui.TEXT);
            y = lines(y + 7, Words.get("report.sent.line"), Ui.GREY, Ui.TEXT);
            pair(left, y + 12, Words.get("report.discord"), () -> Ui.browse(FriendsPage.DISCORD), Words.get("friends.done"), this::onClose);
            return;
        }
        int y = top() + 20;
        String label = fit(Words.get(known ? "report.doing" : "report.what"), WIDTH);
        draw(draw -> draw.text(label, left, y, Ui.WHITE));
        AbstractWidget box = addRenderableWidget(box(left, y + 12));
        box.active = step == Step.TYPING;
        int at = y + 12 + BOX + COUNT;
        for (String line : Ui.wrap(font, Words.get(crash == null ? "report.gets" : "report.gets.crash"), WIDTH)) {
            int here = at;
            draw(draw -> draw.text(line, left, here, Ui.GREY));
            at += LINE;
        }
        if (!problem.isEmpty()) at = lines(at + 3, problem, Ui.AMBER, WIDTH);
        send = button(left, at + 7, HALF, fit(Words.get(step == Step.SENDING ? "report.sending" : "report.send"), HALF - 8), this::send);
        button(left + HALF + 10, at + 7, HALF, fit(Words.get("cancel"), HALF - 8), this::onClose);
        mayBeSent();
        // The game hides the example once the box has the cursor.
        if (step == Step.TYPING && (!known || !typed.isEmpty())) setInitialFocus(box);
    }

    private AbstractWidget box(int x, int y) {
        //? if >=1.21.6 {
        MultiLineEditBox box = MultiLineEditBox.builder().setX(x).setY(y).setPlaceholder(Game.text(known ? Words.get("report.example") : ""))
                .build(font, WIDTH, BOX, Game.text(Words.get("report.what")));
        //?} elif >=1.19.2 {
        /*MultiLineEditBox box = new MultiLineEditBox(font, x, y, WIDTH, BOX, Game.text(known ? Words.get("report.example") : ""),
                Game.text(Words.get("report.what")));
        *///?}
        //? if >=1.19.2 {
        box.setCharacterLimit(Overlobby.Report.MAX_MESSAGE);
        box.setValue(typed);
        box.setValueListener(this::typed);
        //?} else {
        /*EditBox box = new EditBox(font, x + 1, y, WIDTH - 2, BOX, Game.text(Words.get("report.what")));
        box.setMaxLength(Overlobby.Report.MAX_MESSAGE);
        box.setValue(typed);
        box.setResponder(this::typed);
        *///?}
        return box;
    }

    private void typed(String now) {
        typed = now;
        mayBeSent();
    }

    private void mayBeSent() {
        if (send != null) send.active = step == Step.TYPING && (known || !typed.isBlank());
    }

    private void send() {
        step = Step.SENDING;
        problem = "";
        ticks = 0;
        Local.report(about, typed, crash, why -> Ui.game().execute(() -> {
            if (step == Step.SENDING) sent(why);
        }));
    }

    private void sent(String why) {
        step = why.isEmpty() ? Step.SENT : Step.TYPING;
        // What they typed stays.
        problem = why.isEmpty() ? "" : Words.get(why.equals("rate_limited") ? "report.busy" : "report.failed");
    }
}
