package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static com.overlobby.core.fake.FakeNet.until;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.fake.FakeNet;
import com.overlobby.core.fake.FakePop;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class VoiceTest {
    private static final int PUBLIC_PORT = 24454;
    private static final int PUBLIC_IP = 0xc6336407;
    private static final int PLAYER_IP = 0xcb007109;

    @TempDir
    Path folder;

    private DatagramSocket voiceMod;
    private FakeNet net;
    private FakePop pop;
    private Overlobby o;

    @BeforeEach
    void start() throws Exception {
        voiceMod = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        voiceMod.setSoTimeout(5_000);
        net = new FakeNet(folder, "fra");
        net.sharedBefore();
        pop = net.pops.get(0);
        pop.udpSession = true;
        pop.games = FakePop.games(1, "cozy-otter-4821.example.net", 1, PUBLIC_PORT);
        o = net.core();
    }

    @AfterEach
    void stop() throws Exception {
        try {
            end();
        } finally {
            Loop.speed = 1;
        }
    }

    private void end() throws Exception {
        net.close();
        voiceMod.close();
        until(2, "ended all threads", () -> WholeCore.threads().isEmpty());
        assertFalse(String.join("\n", net.log).matches("(?s).*(\\d+\\.){3}\\d+.*"), net.log.toString());
    }

    private void share() throws Exception {
        o.beside(Overlobby.VOICE, new Overlobby.Local(null, at(voiceMod)));
        o.open(1);
        await(o, 10, "voice works", s -> s.phase() == Phase.OPEN && voice(s));
    }

    /** An IPv4/UDP packet, made here and not by the code under test. */
    static byte[] inner(int fromIp, int fromPort, int toPort, String text) {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(28 + t.length);
        b.put((byte) 0x45).put((byte) 0).putShort((short) b.capacity()).putInt(0x4000).put((byte) 60).put((byte) 17).putShort((short) 0);
        b.putInt(fromIp).putInt(PUBLIC_IP).putShort((short) fromPort).putShort((short) toPort).putShort((short) (8 + t.length)).putShort((short) 0).put(t);
        return b.array();
    }

    private static boolean voice(Overlobby.State s) {
        return s.extra(Overlobby.VOICE).filter(Overlobby.Extra::working).isPresent();
    }

    private static InetSocketAddress at(DatagramSocket s) {
        return new InetSocketAddress(s.getLocalAddress(), s.getLocalPort());
    }

    private DatagramPacket heard() throws Exception {
        DatagramPacket d = new DatagramPacket(new byte[2000], 2000);
        voiceMod.receive(d);
        return d;
    }

    private static String text(DatagramPacket d) {
        return new String(d.getData(), 0, d.getLength(), StandardCharsets.UTF_8);
    }

    private void silence() throws Exception {
        voiceMod.setSoTimeout(300);
        assertThrows(SocketTimeoutException.class, this::heard);
        voiceMod.setSoTimeout(5_000);
    }

    @Test
    void voiceGoesBothWays() throws Exception {
        share();
        assertEquals("cozy-otter-4821.example.net:24454", o.state().extra(Overlobby.VOICE).orElseThrow().address());
        assertTrue(net.api.calls.contains("POST /extras"));
        FakePop.Udp s = pop.last().session;
        byte[] k = pop.keepalives.take();
        assertEquals(24, k.length);

        byte[] sent = s.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "hello"));
        DatagramPacket first = heard();
        assertEquals("hello", text(first));
        assertTrue(first.getAddress().isLoopbackAddress());
        s.toAgent(inner(PLAYER_IP, 50001, PUBLIC_PORT, "other"));
        DatagramPacket second = heard();
        assertNotEquals(first.getPort(), second.getPort(), "one socket per player");

        voiceMod.send(new DatagramPacket("answer".getBytes(), 6, first.getSocketAddress()));
        byte[] back = pop.fromAgent.poll(5, TimeUnit.SECONDS);
        assertEquals(34, back.length);
        ByteBuffer b = ByteBuffer.wrap(back);
        assertEquals(0x45, back[0]);
        assertEquals(0x4000, b.getShort(6));
        assertEquals(64, back[8]);
        assertEquals(PUBLIC_IP, b.getInt(12));
        assertEquals(PLAYER_IP, b.getInt(16));
        assertEquals(PUBLIC_PORT, b.getShort(20) & 0xffff);
        assertEquals(50000, b.getShort(22) & 0xffff);
        assertArrayEquals("answer".getBytes(), Arrays.copyOfRange(back, 28, 34));
        // Larger than the inner MTU of 1400: dropped. Exactly as large: not.
        voiceMod.send(new DatagramPacket(new byte[1373], 1373, first.getSocketAddress()));
        voiceMod.send(new DatagramPacket(new byte[1372], 1372, first.getSocketAddress()));
        assertEquals(1400, pop.fromAgent.poll(5, TimeUnit.SECONDS).length);

        // Replayed, forged, for another port, or no UDP at all: nothing arrives.
        s.raw(sent);
        byte[] forged = sent.clone();
        forged[19] += 100;
        s.raw(forged);
        s.toAgent(inner(PLAYER_IP, 50000, 25565, "wrong port"));
        byte[] tcp = inner(PLAYER_IP, 50000, PUBLIC_PORT, "tcp");
        tcp[9] = 6;
        s.toAgent(tcp);
        s.toAgent(new byte[0]);
        s.toAgent(new byte[] {0x45});
        s.raw(new byte[3]);
        s.raw(new byte[1600]);
        silence();
        s.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "still works"));
        assertEquals("still works", text(heard()));

        // Addresses nobody answers keep no one out, and end no one's talk.
        for (int i = 0; i < 2 * UdpRelay.MAX_PLAYERS; i++) {
            s.toAgent(inner(PLAYER_IP, 2_000 + i, PUBLIC_PORT, "flood " + i));
            assertEquals("flood " + i, text(heard()));
        }
        s.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "same socket"));
        assertEquals(first.getPort(), heard().getPort());

        // The voice mod is gone, then back on another port.
        o.beside(Overlobby.VOICE, null);
        await(o, 5, "off", x -> !voice(x));
        s.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "nobody"));
        silence();
    }

    @Test
    void aSilentSessionIsReplaced() throws Exception {
        Loop.speed = 4;
        share();
        FakePop.Udp old = pop.last().session;
        pop.silentAcks = true;
        await(o, 8, "stopped", s -> !voice(s));
        assertEquals(Phase.OPEN, o.state().phase(), "the game goes on without UDP");
        pop.frame(0x0e);
        pop.silentAcks = false;
        await(o, 8, "works again", s -> voice(s));
        FakePop.Udp now = pop.last().session;
        assertNotEquals(old, now);
        old.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "old session"));
        silence();
        now.toAgent(inner(PLAYER_IP, 50000, PUBLIC_PORT, "new session"));
        assertEquals("new session", text(heard()));
        assertNull(pop.frames.stream().filter(f -> f.type() == 0x0e).findAny().orElse(null), "asked once, not all the time");
    }

    /** The location proved its name, but the list says where packets may go. */
    @Test
    void anAddressOutsideTheListGetsNothing() throws Exception {
        try (DatagramSocket victim = new DatagramSocket(pop.udp.getLocalPort(), InetAddress.getByName("127.0.0.77"))) {
            pop.claimedUdpAddr = victim.getLocalAddress();
            o.beside(Overlobby.VOICE, new Overlobby.Local(null, at(voiceMod)));
            o.open(1);
            await(o, 10, "open", s -> s.phase() == Phase.OPEN);
            victim.setSoTimeout(1_500);
            assertThrows(SocketTimeoutException.class, () -> victim.receive(new DatagramPacket(new byte[100], 100)));
            assertFalse(voice(o.state()));
        }
    }

    @Test
    void atMost256PlayersAndNoneForEver() throws Exception {
        Loop loop = new Loop("test loop", new Overlobby.Log() {
            @Override
            public void info(String m) {}

            @Override
            public void warn(String m) {
                net.log.add(m);
            }
        });
        loop.start();
        UdpRelay relay = new UdpRelay(loop, new Faces(), 500);
        CompletableFuture<Integer> filled = new CompletableFuture<>();
        loop.execute(() -> {
            for (int i = 0; i < 400; i++) {
                byte[] p = inner(PLAYER_IP, 1000 + i, PUBLIC_PORT, "x");
                relay.in(null, p, InnerUdp.read(p, 0, p.length), "voice", at(voiceMod), false);
            }
            filled.complete(relay.players());
        });
        assertEquals(256, filled.get(20, TimeUnit.SECONDS));
        until(20, "emptied", () -> {
            CompletableFuture<Integer> left = new CompletableFuture<>();
            loop.execute(() -> left.complete(relay.players()));
            return left.get(20, TimeUnit.SECONDS) == 0;
        });
        loop.stop();
    }
}
