package com.overlobby.mod.client;

import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/** A question before something that one click should not do: yes, or back. */
final class AskPage extends Page {
    private final String text;
    private final String yes;
    private final Runnable then;
    private int titleY;

    AskPage(String title, String text, String yes, Runnable then, Screen back) {
        super(null, back, title);
        this.text = text;
        this.yes = yes;
        this.then = then;
    }

    @Override
    Object contents() {
        return List.of(text);
    }

    @Override
    int titleY() {
        return titleY;
    }

    @Override
    void build(int left) {
        int lines = Ui.wrap(font, text, Ui.TEXT).size();
        titleY = Math.max(8, height / 2 - 40 - lines * LINE / 2);
        int y = lines(titleY + 18, text, Ui.GREY, Ui.TEXT) + 12;
        pair(left, y, yes, then, Words.get("cancel"), this::onClose);
    }
}
