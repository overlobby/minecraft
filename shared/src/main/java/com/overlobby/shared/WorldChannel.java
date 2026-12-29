package com.overlobby.shared;

import com.overlobby.core.JsonReader;
import com.overlobby.core.Worlds.ModList;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * The channel {@code overlobby:world} between two mods in one world (PROTOCOL 15), for what the game
 * side reads itself: MOVING and MODS come from any server, also to a player who has no account, so
 * they can't wait for the core; INVITE is for the person, who may not be signed in yet. Everything goes
 * to the core as well, which reads HEAD and YOURS.
 */
public final class WorldChannel {
    public static final String NAMESPACE = "overlobby";
    public static final String PATH = "world";
    public static final int HEAD = 1;
    public static final int MOVING = 2;
    public static final int YOURS = 3;
    public static final int MODS = 4;
    public static final int INVITE = 5;
    static final int MAX_MODS = 262_144;
    /** Larger than any message of PROTOCOL 15. */
    public static final int MAX = MAX_MODS + 5;
    /**
     * What a player's mod sends once it plays on a server: that it reads this channel. Empty, so no
     * message of the host's kind can be mistaken for it.
     */
    public static final byte[] LISTENING = new byte[0];

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private WorldChannel() {}

    /**
     * One message for the game side: {@code text} the new host's name for MOVING, the owner's for INVITE;
     * {@code world} the world's name and {@code code} the invite's code for INVITE.
     */
    public record Message(int type, String text, ModList mods, String world, String code) {
        Message(int type, String text, ModList mods) {
            this(type, text, mods, "", "");
        }
    }

    /** INVITE: the owner lets this player host the world; {@code code} as in an invite link. */
    public static byte[] invite(String owner, String world, String code) {
        byte[][] parts = {str8(owner), str8(world), str8(code)};
        ByteBuffer b = ByteBuffer.allocate(1 + parts[0].length + parts[1].length + parts[2].length);
        b.put((byte) INVITE);
        for (byte[] p : parts) b.put(p);
        return b.array();
    }

    /** A length byte and at most 255 bytes of UTF-8, cut at a whole character. */
    private static byte[] str8(String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(b.length, 255);
        // A byte 10xxxxxx continues a character: the cut goes before the byte that began it.
        if (n < b.length) while (n > 0 && (b[n] & 0xC0) == 0x80) n--;
        byte[] out = new byte[n + 1];
        out[0] = (byte) n;
        System.arraycopy(b, 0, out, 1, n);
        return out;
    }

    private static String readStr8(ByteBuffer b) throws CharacterCodingException {
        if (!b.hasRemaining()) return null;
        int n = b.get() & 0xFF;
        if (b.remaining() < n) return null;
        byte[] s = new byte[n];
        b.get(s);
        return utf8(s);
    }

    /** What a host tells a game that logs in (PROTOCOL 15.1): the world's name, and its mods. */
    public record HostMods(String world, ModList mods) {}

    /** The largest such message. */
    public static final int MAX_HOST_MODS = 256 + 4 + MAX_MODS;

    /** @param mods the list as JSON; null when it is over its cap */
    public static byte[] hostMods(String world, String mods) {
        byte[] name = str8(world);
        byte[] json = mods.getBytes(StandardCharsets.UTF_8);
        if (json.length > MAX_MODS) return null;
        return ByteBuffer.allocate(name.length + 4 + json.length).put(name).putInt(json.length).put(json).array();
    }

    /** Null if it breaks PROTOCOL 15.1. */
    public static HostMods readHostMods(byte[] m) {
        if (m == null || m.length > MAX_HOST_MODS) return null;
        ByteBuffer b = ByteBuffer.wrap(m);
        try {
            String world = readStr8(b);
            ModList list = world == null ? null : readMods(b);
            return list == null ? null : new HostMods(Words.clean(world, 64), list);
        } catch (CharacterCodingException | JsonReader.Malformed e) {
            return null;
        }
    }

    private static ModList readMods(ByteBuffer b) throws CharacterCodingException, JsonReader.Malformed {
        if (b.remaining() < 4) return null;
        long n = b.getInt() & 0xFFFFFFFFL;
        if (n > MAX_MODS || b.remaining() < n) return null;
        byte[] json = new byte[(int) n];
        b.get(json);
        return JsonReader.modList(utf8(json));
    }

    /** Null if it is not MOVING, MODS or INVITE, or breaks PROTOCOL 15. */
    public static Message read(byte[] m) {
        if (m == null || m.length == 0 || m.length > MAX) return null;
        ByteBuffer b = ByteBuffer.wrap(m);
        int type = b.get() & 0xFF;
        try {
            if (type == MOVING) {
                if (!b.hasRemaining()) return null;
                int n = b.get() & 0xFF;
                if (b.remaining() < n) return null;
                byte[] name = new byte[n];
                b.get(name);
                return new Message(MOVING, Words.clean(utf8(name), 64), null);
            }
            if (type == INVITE) {
                String owner = readStr8(b);
                String world = readStr8(b);
                String code = readStr8(b);
                if (owner == null || world == null || code == null || !CODE.matcher(code).matches()) return null;
                return new Message(INVITE, Words.clean(owner, 64), null, Words.clean(world, 64), code);
            }
            if (type == MODS) {
                ModList list = readMods(b);
                return list == null ? null : new Message(MODS, "", list);
            }
        } catch (CharacterCodingException | JsonReader.Malformed e) {
            return null;
        }
        return null;
    }

    private static String utf8(byte[] b) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString();
    }
}
