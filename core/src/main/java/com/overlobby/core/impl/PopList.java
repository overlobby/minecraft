package com.overlobby.core.impl;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The signed list of locations: besides the API and where a newer list is, the only machines ever
 * dialled. Its format is that of {@code poplist.rs} in github.com/overlobby/agent; fields the mod doesn't need are skipped.
 */
record PopList(long serial, long issuedAt, List<Pop> pops) {
    static final int MAX_BYTES = 1 << 20;
    private static final int MAX_POPS = 1024;
    private static final byte[] CONTEXT = "overlobby-poplist-v1\n".getBytes(StandardCharsets.US_ASCII);
    private static final int SIGNATURE = 64;
    private static final int ACTIVE = 1;
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]{0,252}");

    /** At most two at a time, so that one can replace the other. */
    static final List<byte[]> TRUSTED = List.of(
            Base64.getDecoder().decode("KEkiS9ZBrSj0Z1XMpts6LoQtheQ1YS1ol1e0IqBFZbw="));

    /**
     * @param host     without the port
     * @param addrs    IPv4 addresses for UDP
     * @param site     empty: alone at its location
     */
    record Pop(int id, boolean active, String name, String host, int port, List<byte[]> addrs, String site) {
        /** Whether the connection can be made at all. */
        boolean usable() {
            return active && !host.isEmpty() && !addrs.isEmpty();
        }

        /** The location, also for one without a site. */
        String location() {
            return site.isEmpty() ? "pop-" + id : site;
        }

        /** A choice made before this machine got a site stays good. */
        boolean isAt(String choice) {
            return choice.equals(site) || choice.equals("pop-" + id);
        }

        @Override
        public String toString() {
            return "Pop " + id;
        }
    }

    /** Checks the signature by one of the keys, then reads the list. */
    static PopList open(byte[] file, List<byte[]> trusted) throws Bytes.Malformed {
        if (file.length > MAX_BYTES) throw new Bytes.Malformed("list too long");
        if (file.length < SIGNATURE) throw new Bytes.Malformed("cut short");
        byte[] body = Arrays.copyOf(file, file.length - SIGNATURE);
        byte[] signature = Arrays.copyOfRange(file, body.length, file.length);
        if (trusted.stream().noneMatch(k -> Keys.signed(k, signature, CONTEXT, body))) {
            throw new Bytes.Malformed("signature");
        }
        return read(body);
    }

    static PopList read(byte[] body) throws Bytes.Malformed {
        Bytes r = new Bytes(body);
        if (r.i32() != 0x4753504c) throw new Bytes.Malformed("magic");
        if (r.u8() != 1) throw new Bytes.Malformed("format");
        long serial = r.u64();
        long issued = r.u64();
        r.skip(r.u16());
        int count = r.u16();
        if (count > MAX_POPS) throw new Bytes.Malformed("too many locations");
        List<Pop> pops = new ArrayList<>();
        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < count; i++) {
            Pop p = pop(r.part(r.u16()));
            if (p.id == 0 || !ids.add(p.id)) throw new Bytes.Malformed("location id");
            pops.add(p);
        }
        return new PopList(serial, issued, List.copyOf(pops));
    }

    private static Pop pop(Bytes r) throws Bytes.Malformed {
        int id = r.u16();
        int state = r.u8();
        // The key for the host app's own handshake, which the mod doesn't use.
        r.skip(32);
        String name = Text.clean(r.str8(), 64);
        // The region.
        r.str8();
        String https = r.str8();
        List<byte[]> v4 = new ArrayList<>();
        for (int n = r.u8(); n > 0; n--) v4.add(r.bytes(4));
        // IPv6 addresses.
        r.skip(r.u8() * 16);
        // Player-facing addresses: the PoP's, but not where a mod connects.
        r.skip(r.u8() * 8);
        String site = r.left() == 0 ? "" : Text.clean(r.str8(), 64);

        int colon = https.indexOf(':');
        String host = colon < 0 ? https : https.substring(0, colon);
        int port = 443;
        if (colon >= 0) {
            try {
                port = Integer.parseInt(https.substring(colon + 1));
            } catch (NumberFormatException e) {
                port = 0;
            }
        }
        // One odd entry must not cost the whole list.
        if (!HOST.matcher(host).matches() || port < 1 || port > 65535) {
            host = "";
            port = 443;
        }
        return new Pop(id, state == ACTIVE, name, host, port, List.copyOf(v4), site);
    }
}
