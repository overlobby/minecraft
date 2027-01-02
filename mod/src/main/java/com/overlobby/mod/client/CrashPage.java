package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

/** Once, on the title screen after a crash whose error passed through our code: asks for the crash report. */
final class CrashPage extends Page {
    private final Path crash;

    private CrashPage(Path crash, Screen back) {
        super(null, back, "");
        this.crash = crash;
    }

    /** On every tick of the game. */
    static void look() {
        if (!(Ui.shown() instanceof TitleScreen title) || Ui.loading()) return;
        Path crash = Local.newCrash();
        if (crash != null) Ui.show(new CrashPage(crash, title));
    }

    @Override
    Object contents() {
        return List.of();
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        int y = lines(height / 2 - 44, Words.get("crash.title"), Ui.WHITE, Ui.TEXT);
        y = lines(y + 7, Words.get("crash.line"), Ui.GREY, WIDTH) + 12;
        reportButton(left, y, () -> Ui.show(new ReportPage(back(), "Minecraft crashed", true, crash)));
        button(left + HALF + 10, y, HALF, fit(Words.get("not_now"), HALF - 8), this::onClose);
    }
}
