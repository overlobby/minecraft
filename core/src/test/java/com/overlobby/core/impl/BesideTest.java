package com.overlobby.core.impl;

import static com.overlobby.core.fake.FakeNet.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Local;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.fake.FakePop;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What runs next to the game: votes, live maps and Geyser. */
@Timeout(60)
class BesideTest extends WholeCore {
    private static final int PUBLIC_PORT = 31_000;

    private static ServerSocket listen() throws Exception {
        return new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    }

    private static Local tcp(ServerSocket s) {
        return new Local(new InetSocketAddress(s.getInetAddress(), s.getLocalPort()), null);
    }

    private static int refused(FakePop p) throws Exception {
        return p.frame(0x0b).body()[16];
    }

    @Test
    void onlyWhatWasFoundIsReached() throws Exception {
        net("fra");
        net.sharedBefore();
        net.api.page = "https://cozy.example.com";
        try (ServerSocket votes = listen(); ServerSocket map = listen()) {
            Overlobby o = open();
            o.beside(Overlobby.VOTES, tcp(votes));
            o.beside("bluemap", tcp(map));
            await(o, 10, "online", s -> s.phase() == Phase.OPEN && s.extras().size() == 2);
            assertEquals(List.of(
                    new Overlobby.Extra(Overlobby.VOTES, "cozy-otter-4821.example.net:24454", true),
                    new Overlobby.Extra("bluemap", "https://cozy.example.com", true)), o.state().extras());
            assertEquals(1, net.api.calls.stream().filter(c -> c.equals("POST /extras")).count());
            assertEquals(List.of(Overlobby.VOTES), List.copyOf(net.api.ports.keySet()), "a map only when the host says so");

            FakePop p = net.pops.get(0);
            SSLSocket vote = p.last().visitor(1, Overlobby.VOTES).get(10, TimeUnit.SECONDS);
            try (Socket here = votes.accept()) {
                write(here, "VOTIFIER 2 x\n");
                assertEquals("VOTIFIER 2 x\n", read(vote, 13));
                write(vote, "vote");
                assertEquals("vote", read(here, 4));
                assertTrue(o.player((InetSocketAddress) here.getRemoteSocketAddress()).isEmpty(), "a vote is no player");
            }
            SSLSocket visitor = p.last().visitor(1, "bluemap").get(10, TimeUnit.SECONDS);
            try (Socket here = map.accept()) {
                write(visitor, "GET /");
                assertEquals("GET /", read(here, 5));
            }
            // Never the game instead, or anything else on this computer.
            p.last().visitor(1, "dynmap");
            assertEquals(1, refused(p));
            o.beside(Overlobby.VOTES, null);
            await(o, 5, "gone", s -> !s.extra(Overlobby.VOTES).orElseThrow().working());
            p.last().visitor(1, Overlobby.VOTES);
            assertEquals(1, refused(p));
        }
    }

    @Test
    void aBedrockPlayerHasAnAddressOfTheirOwn() throws Exception {
        net("fra");
        net.sharedBefore();
        net.kind = Overlobby.Kind.SERVER;
        FakePop p = net.pops.get(0);
        p.udpSession = true;
        p.games = FakePop.games(1, "cozy-otter-4821.example.net", 1, Map.of(Overlobby.BEDROCK, PUBLIC_PORT));
        try (ServerSocket joins = listen(); DatagramSocket play = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            play.setSoTimeout(5_000);
            Overlobby o = open();
            o.beside(Overlobby.BEDROCK, new Local(tcp(joins).tcp(), new InetSocketAddress(play.getLocalAddress(), play.getLocalPort())));
            await(o, 10, "online", s -> s.extra(Overlobby.BEDROCK).filter(Overlobby.Extra::working).isPresent());
            assertEquals("cozy-otter-4821.example.net", o.state().extra(Overlobby.BEDROCK).orElseThrow().address());

            p.last().visitor(1, Overlobby.BEDROCK).get(10, TimeUnit.SECONDS);
            InetAddress own;
            try (Socket here = joins.accept()) {
                own = here.getInetAddress();
            }
            assertNotEquals("127.0.0.1", own.getHostAddress());
            // Plays over UDP from the address it joined from, and Geyser passes on no port.
            p.last().session.toAgent(VoiceTest.inner(0xc6336407, 50_000, PUBLIC_PORT, "play"));
            DatagramPacket d = new DatagramPacket(new byte[100], 100);
            play.receive(d);
            assertEquals(own, d.getAddress());
            assertEquals("198.51.100.7", o.player(new InetSocketAddress(own, 0)).orElseThrow().getAddress().getHostAddress());
            p.last().session.toAgent(VoiceTest.inner(0xc6336408, 50_000, PUBLIC_PORT, "other"));
            play.receive(d);
            assertNotEquals(own, d.getAddress());
            assertEquals("198.51.100.8", o.player(new InetSocketAddress(d.getAddress(), 0)).orElseThrow().getAddress().getHostAddress());
        }
    }

    @Test
    void faces() throws Exception {
        long[] now = {0};
        Faces faces = new Faces(() -> now[0]);
        InetSocketAddress to = new InetSocketAddress("127.0.0.1", 1);
        InetAddress first = null;
        for (int i = 0; i <= Faces.MAX; i++) {
            try (var c = java.nio.channels.DatagramChannel.open()) {
                Runnable closed = faces.bind(c, Faces.address(0x0a000000 + i), to);
                InetAddress own = ((InetSocketAddress) c.getLocalAddress()).getAddress();
                if (first == null) first = own;
                assertEquals(Faces.address(0x0a000000 + i), faces.behind(new InetSocketAddress(own, 0)).getAddress());
                closed.run();
            }
        }
        assertNull(faces.behind(new InetSocketAddress(first, 0)), "the oldest went");

        InetAddress player = Faces.address(0x0b000001);
        try (var a = java.nio.channels.DatagramChannel.open(); var b = java.nio.channels.DatagramChannel.open()) {
            Runnable joined = faces.bind(a, player, to);
            Runnable plays = faces.bind(b, player, to);
            InetSocketAddress own = new InetSocketAddress(((InetSocketAddress) a.getLocalAddress()).getAddress(), 0);
            assertEquals(own.getAddress(), ((InetSocketAddress) b.getLocalAddress()).getAddress());
            joined.run();
            now[0] += 10 * Faces.KEEP;
            assertEquals(player, faces.behind(own).getAddress(), "still plays");
            plays.run();
            now[0] += Faces.KEEP;
            assertEquals(player, faces.behind(own).getAddress(), "just left");
            now[0]++;
            assertNull(faces.behind(own), "another program may have it now");
        }
        Runnable left = faces.put(4_000, new InetSocketAddress(player, 1));
        assertEquals(player, faces.behind(new InetSocketAddress("127.0.0.1", 4_000)).getAddress());
        assertNull(faces.behind(new InetSocketAddress("127.0.0.2", 4_000)), "not ours");
        left.run();
        assertNull(faces.behind(new InetSocketAddress("127.0.0.1", 4_000)));
    }
}
