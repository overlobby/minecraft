package com.overlobby.shared;

/** What "Copy invite" copies, to paste into any chat. */
public final class Invite {
    private Invite() {}

    /** @param page where a friend joins from; empty: there is none to send, and no invite */
    public static String message(String page, String address, String gameVersion) {
        if (page.isEmpty() || address.isEmpty()) return "";
        String link = Words.get("friends.invite.link", page);
        // Any other page is one for members only: the address works once they have been there.
        if (!page.startsWith("https://join.")) return link;
        return link + "\n" + Words.get("friends.invite.address", gameVersion) + "\n" + address;
    }
}
