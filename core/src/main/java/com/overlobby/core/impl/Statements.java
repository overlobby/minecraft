package com.overlobby.core.impl;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * The signed statements of PROTOCOL 11. The mod can't check their signatures (the keys are the PoPs'
 * and the gate's), so it checks what they say before it passes them on.
 */
final class Statements {
    static final int SIGNATURE = 64;
    static final int PERMISSION_BODY = 73;
    static final int GONE_BODY = 43;
    static final byte[] PERMISSION_CONTEXT = "overlobby-world-permit-v1\n".getBytes(StandardCharsets.US_ASCII);
    static final byte[] GONE_CONTEXT = "overlobby-world-gone-v1\n".getBytes(StandardCharsets.US_ASCII);

    private Statements() {}

    record Permission(byte[] world, long term, byte[] host, long game, long issued) {}

    record Gone(byte[] world, long term, int pop, long at, long lastSeen) {}

    static Permission permission(byte[] b) throws Bytes.Malformed {
        if (b == null || b.length != PERMISSION_BODY + SIGNATURE) throw new Bytes.Malformed("permission length");
        Bytes r = new Bytes(b);
        if (r.u8() != 1) throw new Bytes.Malformed("permission version");
        return new Permission(r.bytes(16), r.u64(), r.bytes(32), r.u64(), r.u64());
    }

    /** That a permission is for this world, term, key and game. */
    static void check(Permission p, String world, long term, byte[] key, long game) throws Bytes.Malformed {
        if (!Arrays.equals(p.world, HexFormat.of().parseHex(world)) || p.term != term || !Arrays.equals(p.host, key) || p.game != game) {
            throw new Bytes.Malformed("a permission for something else");
        }
    }

    static Gone gone(byte[] b) throws Bytes.Malformed {
        if (b == null || b.length != GONE_BODY + SIGNATURE) throw new Bytes.Malformed("statement length");
        Bytes r = new Bytes(b);
        if (r.u8() != 1) throw new Bytes.Malformed("statement version");
        return new Gone(r.bytes(16), r.u64(), r.u16(), r.u64(), r.u64());
    }
}
