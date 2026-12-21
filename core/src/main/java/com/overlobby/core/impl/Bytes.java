package com.overlobby.core.impl;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** Reads what came from the network: every length is checked before anything is made of it. */
final class Bytes {
    /** The input is too short or makes no sense. Says which field, never its value. */
    static final class Malformed extends Exception {
        Malformed(String what) {
            super(what, null, false, false);
        }
    }

    private final ByteBuffer in;

    Bytes(byte[] b) {
        this(ByteBuffer.wrap(b));
    }

    Bytes(ByteBuffer b) {
        in = b;
    }

    int left() {
        return in.remaining();
    }

    private void need(int n) throws Malformed {
        if (in.remaining() < n) throw new Malformed("cut short");
    }

    int u8() throws Malformed {
        need(1);
        return in.get() & 0xff;
    }

    int u16() throws Malformed {
        need(2);
        return in.getShort() & 0xffff;
    }

    int i32() throws Malformed {
        need(4);
        return in.getInt();
    }

    long u32() throws Malformed {
        return i32() & 0xffffffffL;
    }

    long u64() throws Malformed {
        need(8);
        return in.getLong();
    }

    byte[] bytes(int n) throws Malformed {
        need(n);
        byte[] b = new byte[n];
        in.get(b);
        return b;
    }

    void skip(int n) throws Malformed {
        need(n);
        in.position(in.position() + n);
    }

    /** A part of its own: reading past its end fails. */
    Bytes part(int n) throws Malformed {
        need(n);
        ByteBuffer p = in.slice(in.position(), n);
        in.position(in.position() + n);
        return new Bytes(p);
    }

    String str8() throws Malformed {
        return utf8(bytes(u8()));
    }

    String str16() throws Malformed {
        return utf8(bytes(u16()));
    }

    static String utf8(byte[] b) throws Malformed {
        ByteBuffer p = ByteBuffer.wrap(b);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(p).toString();
        } catch (CharacterCodingException e) {
            throw new Malformed("text is not UTF-8");
        }
    }

    /** Builds a message. */
    static final class Out {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(128);

        Out u8(int v) {
            out.write(v);
            return this;
        }

        Out u16(int v) {
            return u8(v >> 8).u8(v);
        }

        Out u32(long v) {
            return u16((int) (v >> 16)).u16((int) v);
        }

        Out u64(long v) {
            for (int s = 56; s >= 0; s -= 8) out.write((int) (v >> s));
            return this;
        }

        Out bytes(byte[] b) {
            out.writeBytes(b);
            return this;
        }

        /** Cut to what fits, between characters. */
        Out str8(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            while (b.length > 255) {
                s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
                b = s.getBytes(StandardCharsets.UTF_8);
            }
            return u8(b.length).bytes(b);
        }

        Out str16(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            return u16(b.length).bytes(b);
        }

        byte[] done() {
            return out.toByteArray();
        }
    }
}
