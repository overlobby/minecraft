package com.overlobby.core.impl;

import java.nio.charset.StandardCharsets;

/** Between two mods in one world, on {@code overlobby:world} (PROTOCOL 15). All are hints. */
final class Messages {
    static final int HEAD = 1;
    static final int MOVING = 2;
    static final int YOURS = 3;
    static final int MODS = 4;
    static final int MAX_MODS = 262_144;

    private Messages() {}

    /** One message; {@code text} is the pack, the name or the JSON, {@code term} for YOURS. */
    record Message(int type, String text, long term) {}

    static byte[] head(String pack) {
        return new Bytes.Out().u8(HEAD).str8(pack).done();
    }

    static byte[] moving(String name) {
        return new Bytes.Out().u8(MOVING).str8(name).done();
    }

    static byte[] yours(long term) {
        return new Bytes.Out().u8(YOURS).u64(term).done();
    }

    /** MODS, or null when the list is over its cap: 13.7 allows lists longer than a message carries. */
    static byte[] mods(String json) {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        if (b.length > MAX_MODS) return null;
        return new Bytes.Out().u8(MODS).u32(b.length).bytes(b).done();
    }

    static Message read(byte[] m) throws Bytes.Malformed {
        if (m.length > MAX_MODS + 5) throw new Bytes.Malformed("message too long");
        Bytes r = new Bytes(m);
        int type = r.u8();
        return switch (type) {
            case HEAD -> {
                String pack = r.str8();
                if (!Fields.isPack(pack)) throw new Bytes.Malformed("pack");
                yield new Message(HEAD, pack, 0);
            }
            case MOVING -> new Message(MOVING, Text.clean(r.str8(), 64), 0);
            case YOURS -> new Message(YOURS, "", r.u64());
            case MODS -> {
                long n = r.u32();
                if (n > MAX_MODS) throw new Bytes.Malformed("mod list too long");
                yield new Message(MODS, Bytes.utf8(r.bytes((int) n)), 0);
            }
            default -> throw new Bytes.Malformed("message type");
        };
    }
}
