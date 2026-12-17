package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.PortUnreachableException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Between the sessions with the locations and what listens for UDP next to the game: one local
 * socket per player, so it can tell them apart.
 */
final class UdpRelay {
    /** For each of the things next to the game. */
    static final int MAX_PLAYERS = 256;
    static final long IDLE = 60_000;
    private static final int PACKETS_AT_ONCE = 16;

    private final Loop loop;
    private final long idle;
    private final Faces faces;
    private final Map<Key, Flow> flows = new LinkedHashMap<>();
    private final ByteBuffer scratch = ByteBuffer.allocate(Envelope.MAX + 1);
    private boolean sweeping;

    private record Key(String what, int ip, int port) {}

    UdpRelay(Loop loop, Faces faces, long idle) {
        this.faces = faces;
        this.loop = loop;
        this.idle = idle;
    }

    /** {@code what} is gone, or listens elsewhere. */
    void moved(String what) {
        for (Flow f : List.copyOf(flows.values())) if (f.key.what.equals(what)) f.close();
    }

    void closeAll() {
        for (Flow f : List.copyOf(flows.values())) f.close();
    }

    int players() {
        return flows.size();
    }

    /**
     * A packet to a public port that was already checked to be that of {@code what}.
     *
     * @param to  where it listens
     * @param own whether it is to see an address of the player's own
     */
    void in(UdpSession from, byte[] buffer, InnerUdp p, String what, InetSocketAddress to, boolean own) {
        Key key = new Key(what, p.fromIp, p.fromPort);
        Flow f = flows.get(key);
        if (f == null) {
            if (flows.keySet().stream().filter(k -> k.what.equals(what)).count() >= MAX_PLAYERS) {
                // Nobody who was ever answered goes for somebody new; a flood of made-up addresses never was.
                Flow first = flows.values().stream().filter(o -> !o.answered && o.key.what.equals(what)).findFirst().orElse(null);
                if (first == null) return;
                first.close();
            }
            try {
                f = new Flow(key, to, own);
            } catch (IOException e) {
                return;
            }
            flows.put(key, f);
            sweep();
        }
        f.session = from;
        f.publicIp = p.toIp;
        f.publicPort = p.toPort;
        f.lastHeard = Loop.now();
        try {
            f.channel.write(ByteBuffer.wrap(buffer, p.at, p.length));
        } catch (IOException e) {
            // It isn't listening yet. UDP may lose packets.
        }
    }

    private void sweep() {
        if (sweeping) return;
        sweeping = true;
        loop.after(Math.min(idle, 5_000), () -> {
            sweeping = false;
            long now = Loop.now();
            for (Flow f : List.copyOf(flows.values())) if (now - f.lastHeard >= idle) f.close();
            if (!flows.isEmpty()) sweep();
        });
    }

    private final class Flow implements Loop.Ready {
        private final Key key;
        private final DatagramChannel channel = DatagramChannel.open(UdpSession.IPV4);
        private UdpSession session;
        private int publicIp;
        private int publicPort;
        private long lastHeard;
        /** What listens there spoke to them. */
        private boolean answered;
        private Runnable forget = () -> {};

        Flow(Key key, InetSocketAddress to, boolean own) throws IOException {
            this.key = key;
            try {
                if (own) forget = faces.bind(channel, Faces.address(key.ip), to);
                else channel.bind(to.getAddress().isLoopbackAddress() ? new InetSocketAddress(Player.LOCALHOST, 0) : null);
                channel.connect(to);
                loop.register(channel, SelectionKey.OP_READ, this);
            } catch (IOException | RuntimeException e) {
                forget.run();
                channel.close();
                throw e;
            }
        }

        @Override
        public void ready() throws IOException {
            for (int n = 0; n < PACKETS_AT_ONCE && channel.isOpen(); n++) {
                scratch.clear().position(InnerUdp.HEADERS);
                int length;
                try {
                    length = channel.read(scratch);
                } catch (PortUnreachableException e) {
                    continue;
                }
                if (length < 0 || scratch.position() == InnerUdp.HEADERS) return;
                answered = true;
                // Filled to the last byte: it was cut, and too long anyway.
                if (!scratch.hasRemaining() || Loop.now() - lastHeard >= idle) continue;
                byte[] p = scratch.array();
                int total = InnerUdp.write(p, length, publicIp, publicPort, key.ip, key.port);
                session.sendPacket(p, total);
            }
        }

        @Override
        public void failed(Throwable t) {
            close();
        }

        private void close() {
            if (flows.remove(key, this)) forget.run();
            Loop.close(channel);
        }
    }
}
