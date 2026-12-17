package com.overlobby.core.impl;

import java.nio.ByteBuffer;

/**
 * The 28 bytes in front of every UDP packet: version, kind, pop (2), session (8), lane and counter
 * (8), MAC (8).
 */
final class Envelope {
    static final int HEADER = 28;
    static final int MAX = 1472;

    static final int TO_AGENT = 1;
    static final int FROM_AGENT = 2;
    static final int CONTROL = 4;

    static final int KEEPALIVE = 0x03;
    static final int KEEPALIVE_ACK = 0x04;
    static final int CLOSE = 0x09;
    static final int PING = 0x0a;
    static final int PONG = 0x0b;

    private static final int MAC = 20;

    private Envelope() {}

    /** @param draining the location takes nobody new */
    record Pong(long nonce, int pop, boolean draining) {}

    /** Measures a location before there is a session. Padded: no answer is larger than its question. */
    static byte[] ping(long nonce) {
        ByteBuffer b = ByteBuffer.allocate(HEADER + 12);
        b.put(0, (byte) 1).put(1, (byte) CONTROL).put(HEADER, (byte) PING).putLong(HEADER + 1, nonce);
        return b.array();
    }

    /** Null if it is anything else. */
    static Pong pong(byte[] p, int len) {
        if (len < HEADER + 12 || len > MAX || p[0] != 1 || p[1] != CONTROL || p[HEADER] != PONG) return null;
        for (int i = 2; i < HEADER; i++) if (p[i] != 0) return null;
        ByteBuffer b = ByteBuffer.wrap(p);
        return new Pong(b.getLong(HEADER + 1), b.getShort(HEADER + 9) & 0xffff, (p[HEADER + 11] & 1) != 0);
    }

    /** Writes the header in front of a payload that is already in place, and the MAC last. */
    static void seal(byte[] p, int len, int kind, long session, long counter, long k0, long k1) {
        ByteBuffer b = ByteBuffer.wrap(p);
        b.put(0, (byte) 1).put(1, (byte) kind).putShort(2, (short) 0).putLong(4, session).putLong(12, counter);
        // The MAC is a little-endian number, everything else is big-endian.
        b.putLong(MAC, Long.reverseBytes(mac(p, len, k0, k1)));
    }

    /** Whether this is a packet of the session, of a kind in use, with a good MAC. */
    static boolean genuine(byte[] p, int len, long session, long k0, long k1) {
        if (len <= HEADER || len > MAX || p[0] != 1 || p[1] != TO_AGENT && p[1] != CONTROL) return false;
        ByteBuffer b = ByteBuffer.wrap(p);
        if (b.getShort(2) != 0 || session == 0 || b.getLong(4) != session) return false;
        return (Long.reverseBytes(b.getLong(MAC)) ^ mac(p, len, k0, k1)) == 0;
    }

    private static long mac(byte[] p, int len, long k0, long k1) {
        return SipHash.hash(k0, k1, p, len, MAC, HEADER);
    }
}
