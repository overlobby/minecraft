package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/**
 * "Share link": a link that lets one friend open the world any time, to copy and send. The world has one open
 * link at a time, the same each time this page opens: it may have been sent before, so nothing here cancels it.
 */
final class InvitePage extends Page {
    private final String friend;
    private String link = "";
    private boolean failed;
    private int copiedTicks;

    /** @param friend who it is for, whose game can't be asked as it lacks the mod; empty: anyone */
    InvitePage(String world, String friend, Screen back) {
        super(null, back, Words.get("invite.title"));
        this.friend = friend;
        Local.worlds().invite(world, a -> Ui.game().execute(() -> {
            if (!a.ok() || a.value() == null) failed = true;
            else link = a.value().url().toString();
        }));
    }

    @Override
    Object contents() {
        return Arrays.asList(link, failed, copiedTicks > 0);
    }

    @Override
    public void tick() {
        if (copiedTicks > 0) copiedTicks--;
        super.tick();
    }

    @Override
    int titleY() {
        return Math.max(12, height / 2 - 70);
    }

    @Override
    void build(int left) {
        int y = titleY() + 18;
        // Who it lets in, as the link may be seen by more than the friend it is for.
        if (!link.isEmpty()) {
            if (!friend.isEmpty()) y = lines(y, Words.get("invite.no_mod", friend), Ui.WHITE, Ui.TEXT) + 4;
            y = lines(y, Words.get("invite.line"), Ui.GREY, Ui.TEXT) + 6;
        }
        String text = failed ? Words.get("failed") : link.isEmpty() ? Words.get("invite.making") : fit(link, WIDTH);
        int color = failed ? Ui.AMBER : link.isEmpty() ? Ui.GREY : Ui.LIME;
        int at = y;
        draw(draw -> draw.centered(text, width / 2, at, color));
        if (!link.isEmpty()) {
            pair(left, y + 20, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy_link"), () -> {
                Ui.copy(link);
                copiedTicks = COPIED_TICKS;
            }, Words.get("friends.done"), this::onClose);
        } else {
            centred(y + 20, Words.get("friends.done"), this::onClose);
        }
    }
}
