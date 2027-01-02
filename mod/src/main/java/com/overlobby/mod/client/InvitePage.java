package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/**
 * "Co-host link": a link that lets one friend open the world any time, copied as it comes, to send. The world has one open
 * link at a time, and one for each friend it is made for, the same each time this page opens: it may have been sent before, so nothing here cancels it.
 */
final class InvitePage extends Page {
    /** How long "Copied" stays as the page opens, in ticks: longer, as nobody pressed for it. */
    private static final int MADE_TICKS = 100;

    private final String friend;
    private String link = "";
    /** Why there is no link, or empty. */
    private String failed = "";
    private int copiedTicks;

    /** @param friend who it is for, whose game can't be asked as it lacks the mod; null: anyone */
    InvitePage(String world, Person friend, Screen back) {
        super(null, back, Words.get("invite.title"));
        this.friend = friend == null ? "" : friend.name();
        Local.worlds().invite(world, friend == null ? null : friend.id(), a -> Ui.game().execute(() -> {
            if (!a.ok() || a.value() == null) {
                failed = Hosts.notMade(a);
                return;
            }
            link = a.value().url().toString();
            // They asked for it to copy it; on another page by now, their clipboard is left alone.
            if (Ui.shown() == this) copy(MADE_TICKS);
        }));
    }

    private void copy(int ticks) {
        Ui.copy(link);
        copiedTicks = ticks;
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
        if (!failed.isEmpty()) {
            centred(wrong(y, failed, Ui.TEXT) + 9, Words.get("friends.done"), this::onClose);
            return;
        }
        String text = link.isEmpty() ? Words.get("invite.making") : fit(link, WIDTH);
        int color = link.isEmpty() ? Ui.GREY : Ui.LIME;
        int at = y;
        draw(draw -> draw.centered(text, width / 2, at, color));
        if (!link.isEmpty()) {
            pair(left, y + 20, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy_link"), () -> {
                copy(COPIED_TICKS);
            }, Words.get("friends.done"), this::onClose);
        } else {
            centred(y + 20, Words.get("friends.done"), this::onClose);
        }
    }
}
