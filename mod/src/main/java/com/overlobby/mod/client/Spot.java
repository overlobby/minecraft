package com.overlobby.mod.client;

import com.overlobby.mod.Game;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.PlainTextButton;
//? if >=1.19.4
import net.minecraft.client.gui.components.Tooltip;

/** A place that is pressed as a button and shows nothing of its own: the page draws what is there. */
final class Spot extends PlainTextButton {
    /** @param name what it is, for the game's narrator */
    Spot(int x, int y, int width, int height, String name, Font font, Runnable action) {
        // It draws the text it is made with, not the message.
        super(x, y, width, height, Game.text(""), pressed -> action.run(), font);
        setMessage(Game.text(name));
    }

    /** Shows its name when the mouse is on it. */
    void hint() {
        //? if >=1.19.4
        setTooltip(Tooltip.create(getMessage()));
    }

    /** Shows this when the mouse is on it. */
    void hint(String text) {
        //? if >=1.19.4
        setTooltip(Tooltip.create(Game.text(text)));
    }

    boolean pointed() {
        return Ui.pointed(this);
    }
}
