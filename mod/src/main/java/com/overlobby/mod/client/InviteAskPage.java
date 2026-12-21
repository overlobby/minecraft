package com.overlobby.mod.client;

import com.overlobby.shared.WorldChannel;
import com.overlobby.shared.Words;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

/**
 * "Anna wants to let you host Our base.": an invite from the server this game plays on. Nothing is taken
 * unless the person accepts; without an account, accepting signs them in first. Escape only puts it
 * away: the owner may ask again.
 */
final class InviteAskPage extends Page {
    /** The question's frame, as the game draws a tooltip's. */
    private static final int FRAME = 0xFF5028A0;

    private final WorldChannel.Message invite;

    InviteAskPage(WorldChannel.Message invite, Screen back) {
        super(null, back, "");
        this.invite = invite;
    }

    /** Asked without making the core: nothing goes online for a question. */
    private boolean signedOut() {
        return Hosts.signedOut();
    }

    @Override
    Object contents() {
        return List.of(signedOut());
    }

    @Override
    int titleY() {
        return -1;
    }

    @Override
    void build(int left) {
        boolean out = signedOut();
        String text = Words.get("invite.ask", Words.clean(invite.text(), 32), Words.clean(invite.world(), 64))
                + (out ? " " + Words.get("invite.sign_in") : "");
        int lines = Ui.wrap(font, text, Ui.TEXT).size();
        int top = height / 2 - 20 - lines * LINE / 2;
        int y = lines(top + 10, text, Ui.WHITE, Ui.TEXT) + 8;
        int half = 100;
        button(width / 2 - half - 5, y, half, Words.get(out ? "sign_in" : "invite.accept"), () -> {
            // Away first: a sign-in page goes back to what was under the question, not to it.
            Ui.show(back());
            Hosts.acceptInvite(invite);
        });
        button(width / 2 + 5, y, half, Words.get("not_now"), () -> {
            Hosts.refuseInvite();
            onClose();
        });
        int bottom = y + 20 + 10;
        int x0 = width / 2 - Ui.TEXT / 2 - 12;
        int x1 = width / 2 + Ui.TEXT / 2 + 12;
        draw(draw -> {
            draw.box(x0, top, x1 - x0, 1, FRAME);
            draw.box(x0, bottom, x1 - x0, 1, FRAME);
            draw.box(x0, top, 1, bottom - top + 1, FRAME);
            draw.box(x1 - 1, top, 1, bottom - top + 1, FRAME);
        });
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
