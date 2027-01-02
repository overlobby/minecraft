package com.overlobby.mod.client;

import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** One message and Done, and "Report bug" if it doesn't say why. */
final class NoticePage extends Page {
    private final String text;

    NoticePage(String text, Screen back) {
        super(null, back, "");
        this.text = text;
    }

    @Override
    Object contents() {
        return List.of(text);
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        int lines = Ui.wrap(font, text, Ui.TEXT).size();
        int y = lines(Math.max(8, height / 2 - 30 - lines * LINE / 2), text, Ui.WHITE, Ui.TEXT);
        if (!Report.unexplained(text)) {
            centred(y + 12, Words.get("friends.done"), this::onClose);
            return;
        }
        reportButton(left, y + 12, () -> reportThis(text));
        button(left + HALF + 10, y + 12, HALF, fit(Words.get("friends.done"), HALF - 8), this::onClose);
    }
}
