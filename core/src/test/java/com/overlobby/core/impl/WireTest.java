package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Every format, against the files the PoP's own code is tested with. */
class WireTest {
    private static final long SESSION = 0x1122334455667788L;
    private static final byte[] KEY = HexFormat.of().parseHex("000102030405060708090a0b0c0d0e0f");
    private static final long K0 = SipHash.word(KEY, 0);
    private static final long K1 = SipHash.word(KEY, 8);

    static List<String> lines(String name) throws IOException {
        try (var in = WireTest.class.getResourceAsStream("/proto/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(l -> !l.startsWith("#") && !l.isBlank()).toList();
        }
    }

    static byte[] fixture(String name) throws IOException {
        return HexFormat.of().parseHex(lines(name + ".hex").stream().collect(Collectors.joining()));
    }

    @Test
    void sipHashReferenceVectors() throws IOException {
        List<String> want = lines("siphash.txt");
        assertEquals(64, want.size());
        byte[] m = new byte[64];
        for (int i = 0; i < 64; i++) {
            m[i] = (byte) i;
            long h = SipHash.hash(K0, K1, m, i, 0, 0);
            assertEquals(want.get(i), HexFormat.of().toHexDigits(Long.reverseBytes(h)), "length " + i);
        }
    }

    @Test
    void envelopeMacVectors() throws IOException {
        for (String l : lines("envelope_mac_vectors.txt")) {
            String[] f = l.split(" ");
            byte[] packet = HexFormat.of().parseHex(f[1]);
            byte[] ours = packet.clone();
            Arrays.fill(ours, 0, Envelope.HEADER, (byte) 0x7f);
            Envelope.seal(ours, ours.length, Envelope.FROM_AGENT, SESSION, 1, K0, K1);
            assertArrayEquals(packet, ours, "payload " + f[0]);
        }
    }

    @Test
    void controlFixtures() throws IOException {
        assertArrayEquals(fixture("control_ping"), Envelope.ping(0x0102030405060708L));
        byte[] pong = fixture("control_pong");
        assertEquals(new Envelope.Pong(0x0102030405060708L, 12, true), Envelope.pong(pong, pong.length));
        assertNull(Envelope.pong(pong, pong.length - 1));
        assertNull(Envelope.pong(fixture("control_ping"), 40));
        for (String name : List.of("control_keepalive", "control_keepalive_ack", "control_close")) {
            byte[] p = fixture(name);
            assertTrue(Envelope.genuine(p, p.length, SESSION, K0, K1), name);
            assertFalse(Envelope.genuine(p, p.length, SESSION + 1, K0, K1));
            assertFalse(Envelope.genuine(p, p.length - 1, SESSION, K0, K1));
            for (int i = 0; i < p.length; i++) {
                p[i] ^= 1;
                assertFalse(Envelope.genuine(p, p.length, SESSION, K0, K1), name + " byte " + i);
                p[i] ^= 1;
            }
        }
    }

    @Test
    void replayWindow() {
        ReplayWindow w = new ReplayWindow();
        assertFalse(w.accept(0));
        for (long c = 1; c <= 3000; c++) {
            assertTrue(w.accept(c));
            assertFalse(w.accept(c));
        }
        for (long top = 1000; top < 1128; top++) {
            w = new ReplayWindow();
            assertTrue(w.accept(top));
            assertFalse(w.accept(top - ReplayWindow.DEPTH));
            for (long c = top - ReplayWindow.DEPTH + 1; c < top; c++) assertTrue(w.accept(c));
            for (long c = top - ReplayWindow.DEPTH + 1; c <= top; c++) assertFalse(w.accept(c));
        }
        w = new ReplayWindow();
        for (long c = 1; c <= 100; c++) w.accept(c);
        long far = 1L << 50;
        assertTrue(w.accept(far));
        assertFalse(w.accept(100));
        for (long c = far - 500; c < far; c++) assertTrue(w.accept(c));
        // A jump of exactly the whole ring leaves nothing behind.
        w = new ReplayWindow();
        assertTrue(w.accept(5));
        assertTrue(w.accept(5 + 16 * 64));
        assertTrue(w.accept(5 + 16 * 64 - 1));
    }

    @Test
    void innerUdp() {
        byte[] p = new byte[1500];
        for (int length : new int[] {0, 1, 2, 999, 1416}) {
            for (int i = 0; i < length; i++) p[InnerUdp.HEADERS + i] = (byte) (i * 7);
            int total = InnerUdp.write(p, length, 0xc6336401, 24454, 0xcb007109, 50000);
            assertEquals(length + 28, total);
            // A checksum over data that includes it comes out as all ones.
            assertEquals(0xffff, ones(p, 0, 20, 0));
            assertEquals(0xffff, ones(p, 12, total - 12, 17 + total - 20));
            InnerUdp u = InnerUdp.read(p, 0, total);
            assertEquals(List.of(0xc6336401, 24454, 0xcb007109, 50000, 28, length), List.of(u.fromIp, u.fromPort, u.toIp, u.toPort, u.at, u.length));
        }
        int total = InnerUdp.write(p, 100, 1, 2, 3, 4);
        assertNull(InnerUdp.read(p, 0, total - 1), "cut short");
        int[][] bad = {{0, 0x65}, {0, 0x44}, {0, 0x4f}, {3, 20}, {6, 0x20}, {7, 1}, {9, 6}, {24, 1}, {25, 109}, {25, 7}, {3, 129}};
        for (int[] b : bad) {
            byte[] q = Arrays.copyOf(p, total);
            q[b[0]] = (byte) b[1];
            assertNull(InnerUdp.read(q, 0, total), "byte " + b[0] + " = " + b[1]);
        }
    }

    private static int ones(byte[] p, int at, int n, long sum) {
        for (int i = 0; i < n; i += 2) sum += (p[at + i] & 0xff) << 8 | (i + 1 < n ? p[at + i + 1] & 0xff : 0);
        while (sum > 0xffff) sum = (sum & 0xffff) + (sum >> 16);
        return (int) sum;
    }

    private static byte[] listKey(int seedByte) throws Exception {
        byte[] seed = new byte[32];
        Arrays.fill(seed, (byte) seedByte);
        KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
        g.initialize(java.security.spec.NamedParameterSpec.ED25519, new java.security.SecureRandom() {
            @Override
            public void nextBytes(byte[] b) {
                System.arraycopy(seed, 0, b, 0, b.length);
            }
        });
        byte[] der = g.generateKeyPair().getPublic().getEncoded();
        return Arrays.copyOfRange(der, der.length - 32, der.length);
    }

    @Test
    void popListFixture() throws Exception {
        byte[] signed = fixture("poplist_signed");
        byte[] key = listKey(0x33);
        byte[] other = listKey(0x34);
        PopList l = PopList.open(signed, List.of(other, key));
        assertEquals(3, l.serial());
        PopList.Pop p = l.pops().get(0);
        assertEquals("fra1", p.name());
        assertEquals("fra1.example.net", p.host());
        assertEquals(443, p.port());
        assertArrayEquals(new byte[] {(byte) 192, 0, 2, 1}, p.addrs().get(0));
        assertTrue(p.usable());
        assertEquals("pop-" + p.id(), p.location());

        assertThrows(Bytes.Malformed.class, () -> PopList.open(signed, List.of(other)));
        assertThrows(Bytes.Malformed.class, () -> PopList.open(signed, List.of()));
        for (int i = 0; i < signed.length; i++) {
            byte[] bad = signed.clone();
            bad[i] ^= 4;
            assertThrows(Bytes.Malformed.class, () -> PopList.open(bad, List.of(key, other)));
            byte[] shorter = Arrays.copyOf(signed, i);
            assertThrows(Bytes.Malformed.class, () -> PopList.open(shorter, List.of(key, other)));
        }
    }

    @Test
    void theListInTheJarIsSignedByUs() throws Exception {
        PopList l = PopList.open(Settings.bundledList(), PopList.TRUSTED);
        assertFalse(l.pops().isEmpty());
        assertTrue(l.pops().stream().allMatch(PopList.Pop::usable));
        assertTrue(PopList.TRUSTED.size() <= 2);
        // Shared worlds are offered only where the list says where they are.
        assertNotNull(l.worlds());
        assertEquals("worlds.overlobby.com", l.worlds().gate());
        assertFalse(l.worlds().storage().isEmpty());
    }

    /** A signed body is trusted, but reading it must be total all the same. */
    @Test
    void brokenListsAndFramesOnlyFailOneWay() throws Exception {
        byte[] body = Arrays.copyOf(fixture("poplist_signed"), fixture("poplist_signed").length - 64);
        Random r = new Random(1);
        for (int n = 0; n < 20_000; n++) {
            byte[] b = Arrays.copyOf(body, 1 + r.nextInt(body.length));
            for (int i = r.nextInt(4); i >= 0; i--) b[r.nextInt(b.length)] = (byte) r.nextInt();
            try {
                PopList.read(b);
            } catch (Bytes.Malformed e) {
                // As it should.
            }
            byte[] packet = new byte[r.nextInt(80)];
            r.nextBytes(packet);
            if (packet.length > 0) packet[0] = 0x45;
            InnerUdp.read(packet, 0, packet.length);
            Envelope.pong(packet, packet.length);
        }
    }

    @Test
    void json() throws Exception {
        Object v = Json.parse(" {\"a\":[1,-2.5e1,true,null,{}],\"b\":\"x\\u00e9\\n\\\"\"} ");
        assertEquals("x\u00e9\n\"", ((Map<?, ?>) v).get("b"));
        assertEquals(Arrays.asList(1.0, -25.0, true, null, Map.of()), ((Map<?, ?>) v).get("a"));
        for (String bad : List.of("", "{", "[1,", "{\"a\"}", "\"", "\"\\x\"", "\"\\u12", "nul", "1 2", "[".repeat(100_000), "{\"a\":1,}", "\"\n\"", "-")) {
            assertThrows(Bytes.Malformed.class, () -> Json.parse(bad), bad);
        }
        assertEquals("{\"k\":\"a\\\"\\\\\\u000a\u00e9\"}", Json.encode(Map.of("k", "a\"\\\n\u00e9")));
    }

    @Test
    void textFromOutside() {
        assertEquals("Frank", Text.clean(" Fr\u00a7a\u202en\u0000k\n", 64));
        assertEquals("abc", Text.clean("abcdef", 3));
        assertEquals("a-b.example.net:25565", Text.address("a-b.example.net:25565"));
        for (String bad : List.of("", "a b", "a/b", "-x", "x:", "x:123456", "\u00a7cx", "x\n")) assertEquals("", Text.address(bad));
        assertEquals("1.10.0", Text.newer("1.10.0", "1.9.3"));
        assertEquals("1.0.1", Text.newer("1.0.1", "1.0.0+mc26.4"));
        for (String[] p : new String[][] {{"1.0.0", "1.0.0"}, {"1.0", "1.0.0"}, {"0.9", "1.0"}, {"", "1.0"}, {"2.0", "dev"}, {"x", "1"}}) {
            assertEquals("", Text.newer(p[0], p[1]));
        }
    }

    @Test
    void sharedSecretsThatMeanNothingAreRefused() throws Exception {
        Keys.Pair p = Keys.Pair.random();
        assertThrows(java.security.GeneralSecurityException.class, () -> p.shared(new byte[32]));
        byte[] one = new byte[32];
        one[0] = 1;
        assertThrows(java.security.GeneralSecurityException.class, () -> p.shared(one));
        assertThrows(java.security.GeneralSecurityException.class, () -> p.shared(new byte[31]));
        Keys.Pair q = Keys.Pair.random();
        assertArrayEquals(p.shared(q.publicKey()), q.shared(p.publicKey()));
        assertFalse(p.toString().contains(HexFormat.of().formatHex(p.secret())));
    }

    @Test
    void signaturesOfTheJdk() throws Exception {
        KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(k.getPrivate());
        s.update(new byte[] {1, 2, 3});
        byte[] sig = s.sign();
        byte[] der = k.getPublic().getEncoded();
        byte[] raw = Arrays.copyOfRange(der, der.length - 32, der.length);
        assertTrue(Keys.signed(raw, sig, new byte[] {1}, new byte[] {2, 3}));
        assertFalse(Keys.signed(raw, sig, new byte[] {1, 2, 4}));
        assertFalse(Keys.signed(new byte[32], new byte[64], new byte[0]));
        assertFalse(Keys.signed(raw, new byte[3], new byte[0]));
        assertEquals(32, Base64.getDecoder().decode(Base64.getEncoder().encode(raw)).length);
    }
}
