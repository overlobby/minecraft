package com.overlobby.shared;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Extra;
import com.overlobby.core.Overlobby.Local;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Between the voice chat mod and the core, which start in any order. Knows nothing of the voice chat
 * mod's classes, so it works without it.
 */
public final class VoicePort {
    /** 0: it doesn't listen. */
    private static int port;
    private static Sharing sharing;
    private static Predicate<UUID> here = player -> false;

    private VoicePort() {}

    public static void use(Sharing with) {
        use(with, player -> false);
    }

    /** @param playsHere whether this player's game is the one the world runs in; asked on any thread */
    public static synchronized void use(Sharing with, Predicate<UUID> playsHere) {
        sharing = with;
        here = playsHere;
        if (with != null && port != 0) set(port);
    }

    static synchronized void listens(int localPort) {
        set(localPort);
    }

    /** Opening a world moves voice chat to a new port, and the old one may close after that. */
    static synchronized void closed(int localPort) {
        if (port == localPort) set(0);
    }

    private static void set(int to) {
        port = to;
        if (sharing != null) sharing.beside(Overlobby.VOICE, to == 0 ? null : new Local(null, new InetSocketAddress("127.0.0.1", to)));
    }

    /**
     * Whether this player's game is the one the world runs in. The voice chat mod's own setting leads it to
     * this computer, without a way over the internet and back.
     */
    static synchronized boolean playsHere(UUID player) {
        return here.test(player);
    }

    /** Our public name and port, or empty: then the voice chat mod's own setting stays. */
    static synchronized String address() {
        if (sharing == null || !sharing.isShared()) return "";
        State state = sharing.state();
        return state.phase() == Phase.OPEN || sharing.hostsWorld() ? Words.clean(state.extra(Overlobby.VOICE).map(Extra::address).orElse(""), 300) : "";
    }
}
