package com.overlobby.shared;

import com.overlobby.core.JsonReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Asks a server for its status, as the server list does, to learn whether a world is open again. A
 * location that stands in for a world nobody has open answers with no version name and room for
 * nobody; a world that is open answers with both. Waits: never on the game's thread.
 */
public final class StatusPing {
    public enum Result { OPEN, NOT_OPEN, UNREACHABLE }

    private static final int TIMEOUT_MS = 5_000;
    private static final int MAX_ANSWER = 64 * 1024;

    private StatusPing() {}

    /** @param host as the player typed it, without the port */
    public static Result ask(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            s.setSoTimeout(TIMEOUT_MS);
            OutputStream out = s.getOutputStream();
            out.write(handshake(host, port));
            out.write(new byte[] {1, 0});
            out.flush();
            return isOpen(answer(s.getInputStream())) ? Result.OPEN : Result.NOT_OPEN;
        } catch (IOException | JsonReader.Malformed | RuntimeException e) {
            return Result.UNREACHABLE;
        }
    }

    static byte[] handshake(String host, int port) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0);
        varInt(body, -1);
        byte[] h = host.getBytes(StandardCharsets.UTF_8);
        varInt(body, h.length);
        body.writeBytes(h);
        body.write(port >> 8);
        body.write(port);
        varInt(body, 1);
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        varInt(packet, body.size());
        packet.writeBytes(body.toByteArray());
        return packet.toByteArray();
    }

    static String answer(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(in);
        int length = varInt(d);
        if (length < 2 || length > MAX_ANSWER) throw new IOException("answer length");
        byte[] packet = d.readNBytes(length);
        if (packet.length != length) throw new IOException("answer ends early");
        DataInputStream p = new DataInputStream(new java.io.ByteArrayInputStream(packet));
        if (varInt(p) != 0) throw new IOException("not a status answer");
        int n = varInt(p);
        if (n < 0 || n > p.available()) throw new IOException("text length");
        return new String(p.readNBytes(n), StandardCharsets.UTF_8);
    }

    static boolean isOpen(String json) throws JsonReader.Malformed {
        if (!(JsonReader.read(json) instanceof Map<?, ?> m)) return false;
        String name = m.get("version") instanceof Map<?, ?> v && v.get("name") instanceof String s ? s : "";
        double max = m.get("players") instanceof Map<?, ?> p && p.get("max") instanceof Double x ? x : 0;
        return !name.isEmpty() && max > 0;
    }

    private static void varInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    private static int varInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int b = in.readUnsignedByte();
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("varint too long");
    }
}
