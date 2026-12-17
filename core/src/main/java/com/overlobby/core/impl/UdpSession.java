package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolFamily;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;

/** The UDP session with one location: keepalives, and the packets of voice chat and Bedrock players. */
final class UdpSession implements Loop.Ready {
    static final long WORKS_FOR = 5_000;
    static final ProtocolFamily IPV4 = StandardProtocolFamily.INET;

    private static final int PACKETS_AT_ONCE = 64;
    private static final long LOST_AFTER_US = 2_000_000;
    private static final int LOSS_OF = 32;

    interface Listener {
        /** An IP packet to one of our public ports. */
        void packet(UdpSession from, byte[] buffer, int at, int length);

        /** It works now, or no longer does. */
        void changed();

        /** The location closed it, or nothing was heard for too long. */
        void lost();
    }

    private final Loop loop;
    private final Listener listener;
    private final long id;
    private final long k0;
    private final long k1;
    private final int mtu;
    private final DatagramChannel channel;
    private final ReplayWindow[] lanes = {new ReplayWindow(), new ReplayWindow()};
    private final ByteBuffer in = ByteBuffer.allocate(2048);
    private final byte[] out = new byte[Envelope.MAX];
    private final long startNs = System.nanoTime();
    /** Own clock of the last keepalives, and which were answered. */
    private final long[] sentUs = new long[64];
    private final boolean[] answered = new boolean[64];
    private int keepalives;

    private long counter;
    private boolean inUse;
    private long epoch;
    private long rttUs;
    private long lastAck;
    private long lostSaid;
    private boolean working;
    private boolean closed;
    private Loop.Timer beat;

    UdpSession(Loop loop, Link.Session s, boolean inUse, long epoch, Listener l) throws IOException {
        this.loop = loop;
        listener = l;
        id = s.id;
        k0 = SipHash.word(s.key, 0);
        k1 = SipHash.word(s.key, 8);
        // The length in front of the payload is checked again for every packet.
        mtu = Math.min(s.mtu, Envelope.MAX - Envelope.HEADER);
        this.inUse = inUse;
        this.epoch = epoch;
        channel = DatagramChannel.open(IPV4);
        try {
            // Connected: the system drops what comes from anyone else.
            channel.connect(new InetSocketAddress(InetAddress.getByAddress(s.addr), s.port));
            loop.register(channel, SelectionKey.OP_READ, this);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
        lastAck = lostSaid = Loop.now();
        keepalive();
    }

    boolean working() {
        return working;
    }

    boolean closed() {
        return closed;
    }

    void role(boolean inUse, long epoch) {
        if (closed || this.inUse == inUse && this.epoch == epoch) return;
        this.inUse = inUse;
        this.epoch = epoch;
        keepalive();
    }

    void close(boolean goodbye) {
        if (closed) return;
        if (goodbye) {
            out[Envelope.HEADER] = Envelope.CLOSE;
            out[Envelope.HEADER + 1] = 1;
            send(Envelope.CONTROL, 2);
        }
        closed = true;
        working = false;
        if (beat != null) beat.cancel();
        Loop.close(channel);
    }

    /** Sends an IP packet that is at most the inner MTU; larger ones are dropped. */
    void sendPacket(byte[] packet, int length) {
        if (closed || length > mtu) return;
        System.arraycopy(packet, 0, out, Envelope.HEADER, length);
        send(Envelope.FROM_AGENT, length);
    }

    private void send(int kind, int payload) {
        int length = Envelope.HEADER + payload;
        Envelope.seal(out, length, kind, id, ++counter, k0, k1);
        try {
            channel.write(ByteBuffer.wrap(out, 0, length));
        } catch (IOException e) {
            // No way there now, or nobody listens: the missing answers will tell.
        }
    }

    private long clockUs() {
        return (System.nanoTime() - startNs) / 1000;
    }

    private void keepalive() {
        if (closed) return;
        long now = clockUs();
        ByteBuffer b = ByteBuffer.wrap(out, Envelope.HEADER, 24);
        b.put((byte) Envelope.KEEPALIVE).put((byte) (inUse ? 1 : 0)).putLong(epoch).putLong(now);
        b.putInt((int) Math.min(rttUs, Integer.MAX_VALUE)).putShort((short) lossPerMille(now));
        send(Envelope.CONTROL, 24);
        int i = keepalives++ & 63;
        sentUs[i] = now;
        answered[i] = false;

        long quiet = Loop.now() - lastAck;
        if (working && quiet >= WORKS_FOR) {
            working = false;
            listener.changed();
        }
        if (!closed && quiet >= WORKS_FOR && Loop.now() - lostSaid >= 1_000) {
            lostSaid = Loop.now();
            listener.lost();
        }
        if (closed) return;
        if (beat != null) beat.cancel();
        beat = loop.after(inUse ? 250 : 1_000, this::keepalive);
    }

    /** Of the last 32 whose answer should be here by now. */
    private int lossPerMille(long now) {
        int seen = 0;
        int lost = 0;
        for (int n = keepalives - 1; n >= Math.max(0, keepalives - 64) && seen < LOSS_OF; n--) {
            if (now - sentUs[n & 63] < LOST_AFTER_US) continue;
            seen++;
            if (!answered[n & 63]) lost++;
        }
        return seen == 0 ? 0 : lost * 1000 / seen;
    }

    @Override
    public void ready() throws IOException {
        for (int n = 0; n < PACKETS_AT_ONCE && !closed; n++) {
            in.clear();
            int length;
            try {
                length = channel.read(in);
            } catch (java.net.PortUnreachableException e) {
                continue;
            }
            if (length <= 0) return;
            received(in.array(), length);
        }
    }

    private void received(byte[] p, int length) {
        if (!Envelope.genuine(p, length, id, k0, k1)) return;
        // The top byte of the counter says which of the two senders there it is.
        int lane = p[12] & 0xff;
        long count = ByteBuffer.wrap(p).getLong(12) & 0x00ff_ffff_ffff_ffffL;
        if (lane >= lanes.length || !lanes[lane].accept(count)) return;
        if (p[1] == Envelope.TO_AGENT) {
            listener.packet(this, p, Envelope.HEADER, length - Envelope.HEADER);
            return;
        }
        int type = p[Envelope.HEADER];
        if (type == Envelope.CLOSE) {
            close(false);
            listener.changed();
            listener.lost();
        } else if (type == Envelope.KEEPALIVE_ACK && length >= Envelope.HEADER + 10) {
            acked(ByteBuffer.wrap(p).getLong(Envelope.HEADER + 1), (p[Envelope.HEADER + 9] & 2) != 0);
        }
    }

    private void acked(long sentAt, boolean unconfirmed) {
        long now = clockUs();
        for (int n = keepalives - 1; n >= Math.max(0, keepalives - 64); n--) {
            if (sentUs[n & 63] != sentAt || answered[n & 63]) continue;
            answered[n & 63] = true;
            long sample = Math.max(now - sentAt, 0);
            rttUs = rttUs == 0 ? sample : (rttUs * 7 + sample) / 8;
            break;
        }
        if (unconfirmed) return;
        lastAck = Loop.now();
        if (!working) {
            working = true;
            listener.changed();
        }
    }

    @Override
    public void failed(Throwable t) {
        close(false);
        listener.changed();
        listener.lost();
    }
}
