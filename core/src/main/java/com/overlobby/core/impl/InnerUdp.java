package com.overlobby.core.impl;

import java.nio.ByteBuffer;

/** The IPv4/UDP packets inside the envelope. */
final class InnerUdp {
    static final int HEADERS = 28;
    private static final int UDP = 17;

    final int fromIp;
    final int fromPort;
    final int toIp;
    final int toPort;
    /** Of the payload, in the buffer it was read from. */
    final int at;
    final int length;

    private InnerUdp(int fromIp, int fromPort, int toIp, int toPort, int at, int length) {
        this.fromIp = fromIp;
        this.fromPort = fromPort;
        this.toIp = toIp;
        this.toPort = toPort;
        this.at = at;
        this.length = length;
    }

    /** Null for anything but one whole IPv4/UDP packet. The MAC already covered its content. */
    static InnerUdp read(byte[] p, int at, int length) {
        if (length < HEADERS || at + length > p.length) return null;
        ByteBuffer b = ByteBuffer.wrap(p);
        int ihl = (p[at] & 0x0f) * 4;
        int total = b.getShort(at + 2) & 0xffff;
        if (p[at] >> 4 != 4 || ihl < 20 || total > length || total < ihl + 8) return null;
        // A fragment, whole packets have only the "don't fragment" bit.
        if ((b.getShort(at + 6) & 0xbfff) != 0 || p[at + 9] != UDP) return null;
        int udp = at + ihl;
        int udpLength = b.getShort(udp + 4) & 0xffff;
        if (udpLength < 8 || udpLength > total - ihl) return null;
        int fromPort = b.getShort(udp) & 0xffff;
        if (fromPort == 0) return null;
        return new InnerUdp(b.getInt(at + 12), fromPort, b.getInt(at + 16), b.getShort(udp + 2) & 0xffff, udp + 8, udpLength - 8);
    }

    /** Puts the headers in front of a payload that starts at {@link #HEADERS}; returns the whole length. */
    static int write(byte[] p, int payload, int fromIp, int fromPort, int toIp, int toPort) {
        int total = HEADERS + payload;
        ByteBuffer b = ByteBuffer.wrap(p);
        b.put(0, (byte) 0x45).put(1, (byte) 0).putShort(2, (short) total);
        b.putShort(4, (short) 0).putShort(6, (short) 0x4000).put(8, (byte) 64).put(9, (byte) UDP).putShort(10, (short) 0);
        b.putInt(12, fromIp).putInt(16, toIp);
        b.putShort(10, (short) ~fold(sum(p, 0, 20, 0)));
        b.putShort(20, (short) fromPort).putShort(22, (short) toPort).putShort(24, (short) (8 + payload)).putShort(26, (short) 0);
        int check = ~fold(sum(p, 12, 16 + payload, UDP + 8 + payload)) & 0xffff;
        // 0 would mean "no checksum".
        b.putShort(26, (short) (check == 0 ? 0xffff : check));
        return total;
    }

    private static long sum(byte[] p, int at, int length, long start) {
        long s = start;
        for (int i = 0; i < length; i++) s += (p[at + i] & 0xff) << (i % 2 == 0 ? 8 : 0);
        return s;
    }

    private static int fold(long s) {
        while (s >> 16 != 0) s = (s & 0xffff) + (s >> 16);
        return (int) s;
    }
}
