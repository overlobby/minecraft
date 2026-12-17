package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.channels.NetworkChannel;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * What a server on this computer sees of our players, and who is behind it. The game tells
 * connections apart by their port. Geyser passes on only an address, and has limits for each, so a
 * Bedrock player gets one of their own from 127.88.0.0/16. It is theirs as long as a socket has it,
 * and a little longer. Used on any thread.
 */
final class Faces {
    /** Far more than can play at once; past it, the one out of use for longest goes. */
    static final int MAX = 4_096;
    /** How long a player keeps an address without a socket: between joining and playing, and for the last word of the game. */
    static final long KEEP = 60_000;
    private static final int FIRST = 0x7f58_0001;
    private static final int COUNT = 0xfffe;
    /**
     * Linux delivers from any 127.x.y.z address to every address of this computer. Other systems only
     * to another address of that kind.
     */
    private static final boolean LINUX = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("linux");

    private final Map<Integer, InetSocketAddress> byPort = new HashMap<>();
    private final Map<InetAddress, Own> ownOf = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<InetAddress, Own> behind = new HashMap<>();
    private final LongSupplier now;
    private int next;

    private static final class Own {
        final InetAddress player;
        final InetAddress at;
        int sockets;
        long since;

        Own(InetAddress player, InetAddress at) {
            this.player = player;
            this.at = at;
        }
    }

    Faces() {
        this(Loop::now);
    }

    Faces(LongSupplier now) {
        this.now = now;
    }

    /** @return forgets it again, to be run before the port is free for another */
    synchronized Runnable put(int port, InetSocketAddress player) {
        byPort.put(port, player);
        return () -> {
            synchronized (this) {
                byPort.remove(port);
            }
        };
    }

    synchronized InetSocketAddress behind(InetSocketAddress seen) {
        if (seen.getAddress() == null || !seen.getAddress().isLoopbackAddress()) return null;
        // Any program here may use the same port at another such address.
        if (seen.getAddress().equals(Player.LOCALHOST)) return byPort.get(seen.getPort());
        Own own = behind.get(seen.getAddress());
        return own == null || over(own) ? null : new InetSocketAddress(own.player, seen.getPort());
    }

    private boolean over(Own own) {
        return own.sockets == 0 && now.getAsLong() - own.since > KEEP;
    }

    /**
     * Binds a socket to the player's own address, if this system lets us and it gets to {@code to} from there.
     *
     * @return to be run once, when the socket closes
     */
    Runnable bind(NetworkChannel socket, InetAddress player, InetSocketAddress to) throws IOException {
        if (LINUX || to.getAddress().isLoopbackAddress()) {
            Own own = take(player);
            try {
                socket.bind(new InetSocketAddress(own.at, 0));
                return () -> release(own);
            } catch (IOException e) {
                // A Mac has only 127.0.0.1. The player is on all the same.
                release(own);
            }
        }
        socket.bind(null);
        return () -> {};
    }

    private synchronized void release(Own own) {
        own.sockets--;
        own.since = now.getAsLong();
    }

    private synchronized Own take(InetAddress player) {
        Own own = ownOf.get(player);
        if (own == null) {
            tidy();
            InetAddress at;
            do {
                at = address(FIRST + next);
                next = (next + 1) % COUNT;
            } while (behind.containsKey(at));
            own = new Own(player, at);
            ownOf.put(player, own);
            behind.put(at, own);
        }
        own.sockets++;
        return own;
    }

    private void tidy() {
        for (Iterator<Own> all = ownOf.values().iterator(); all.hasNext(); ) {
            Own own = all.next();
            if (own.sockets > 0 || !over(own) && ownOf.size() < MAX) continue;
            behind.remove(own.at);
            all.remove();
        }
    }

    static InetAddress address(int ip) {
        try {
            return InetAddress.getByAddress(new byte[] {(byte) (ip >> 24), (byte) (ip >> 16), (byte) (ip >> 8), (byte) ip});
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }
}
