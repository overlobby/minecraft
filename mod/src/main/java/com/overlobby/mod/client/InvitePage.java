package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/**
 * "Invite a host": a link that lets one friend host the world, to copy and send. A link nobody copied is
 * cancelled as the page goes, as anyone who saw it on the screen could use it.
 */
final class InvitePage extends Page {
    private final String world;
    private String link = "";
    private String invite = "";
    private boolean failed;
    private boolean copied;
    /** The page went before the link came: it is cancelled as it comes. */
    private boolean gone;
    private int copiedTicks;

    InvitePage(String world, Screen back) {
        super(null, back, Words.get("invite.button"));
        this.world = world;
        Local.worlds().invite(world, a -> Ui.game().execute(() -> {
            if (!a.ok() || a.value() == null) {
                failed = true;
            } else if (gone) {
                Local.worlds().cancelInvite(world, a.value().id(), ignored -> {});
            } else {
                link = a.value().url().toString();
                invite = a.value().id();
            }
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
    public void removed() {
        super.removed();
        gone = true;
        if (!copied && !invite.isEmpty()) Local.worlds().cancelInvite(world, invite, ignored -> {});
    }

    @Override
    int titleY() {
        return height / 2 - 48;
    }

    @Override
    void build(int left) {
        int y = height / 2 - 30;
        // Who it lets in, as the link may be seen by more than the friend it is for.
        if (!link.isEmpty()) y = lines(y - 6, Words.get("invite.line"), Ui.GREY, Ui.TEXT) + 6;
        String text = failed ? Words.get("failed") : link.isEmpty() ? Words.get("invite.making") : fit(link, WIDTH);
        int color = failed ? Ui.AMBER : link.isEmpty() ? Ui.GREY : Ui.LIME;
        int at = y;
        draw(draw -> draw.centered(text, width / 2, at, color));
        if (!link.isEmpty()) {
            pair(left, y + 20, Words.get(copiedTicks > 0 ? "friends.copied" : "friends.copy_link"), () -> {
                Ui.copy(link);
                copied = true;
                copiedTicks = COPIED_TICKS;
            }, Words.get("friends.done"), this::onClose);
        } else {
            centred(y + 20, Words.get("friends.done"), this::onClose);
        }
    }
}
