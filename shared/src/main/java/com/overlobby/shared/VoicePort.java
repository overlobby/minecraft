package com.overlobby.shared;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Extra;
import com.overlobby.core.Overlobby.Local;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.State;
import java.net.InetSocketAddress;

/**
 * Between the voice chat mod and the core, which start in any order. Knows nothing of the voice chat
 * mod's classes, so it works without it.
 */
public final class VoicePort {
    /** 0: it doesn't listen. */
    private static int port;
    private static Sharing sharing;

    private VoicePort() {}

    public static synchronized void use(Sharing with) {
        sharing = with;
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

    /** Our public name and port, or empty: then the voice chat mod's own setting stays. */
    static synchronized String address() {
        if (sharing == null || !sharing.isShared()) return "";
        State state = sharing.state();
        return state.phase() == Phase.OPEN ? Words.clean(state.extra(Overlobby.VOICE).map(Extra::address).orElse(""), 300) : "";
    }
}
