package com.overlobby.core.impl;

/** SipHash-2-4 with a 64-bit tag, as in the reference implementation. */
final class SipHash {
    private SipHash() {}

    /** The tag of {@code len} bytes. Those from {@code zeroFrom} to {@code zeroTo} count as zero. */
    static long hash(long k0, long k1, byte[] b, int len, int zeroFrom, int zeroTo) {
        long v0 = k0 ^ 0x736f6d6570736575L;
        long v1 = k1 ^ 0x646f72616e646f6dL;
        long v2 = k0 ^ 0x6c7967656e657261L;
        long v3 = k1 ^ 0x7465646279746573L;
        int words = len / 8;
        for (int w = 0; w <= words; w++) {
            long m = 0;
            int from = w * 8;
            for (int i = Math.min(from + 8, len) - 1; i >= from; i--) {
                m = m << 8 | (i >= zeroFrom && i < zeroTo ? 0 : b[i] & 0xffL);
            }
            if (w == words) m |= (long) len << 56;
            v3 ^= m;
            for (int r = 0; r < 2; r++) {
                v0 += v1; v1 = Long.rotateLeft(v1, 13) ^ v0; v0 = Long.rotateLeft(v0, 32);
                v2 += v3; v3 = Long.rotateLeft(v3, 16) ^ v2;
                v0 += v3; v3 = Long.rotateLeft(v3, 21) ^ v0;
                v2 += v1; v1 = Long.rotateLeft(v1, 17) ^ v2; v2 = Long.rotateLeft(v2, 32);
            }
            v0 ^= m;
        }
        v2 ^= 0xff;
        for (int r = 0; r < 4; r++) {
            v0 += v1; v1 = Long.rotateLeft(v1, 13) ^ v0; v0 = Long.rotateLeft(v0, 32);
            v2 += v3; v3 = Long.rotateLeft(v3, 16) ^ v2;
            v0 += v3; v3 = Long.rotateLeft(v3, 21) ^ v0;
            v2 += v1; v1 = Long.rotateLeft(v1, 17) ^ v2; v2 = Long.rotateLeft(v2, 32);
        }
        return v0 ^ v1 ^ v2 ^ v3;
    }

    /** Eight bytes as the little-endian number SipHash works with. */
    static long word(byte[] b, int at) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = v << 8 | b[at + i] & 0xff;
        return v;
    }
}
