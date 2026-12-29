package com.overlobby.core.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * One measurement of all locations: ten pings each, spread over the round. Takes the time in and
 * gives packets out; it has no socket. A Pong is not authenticated, so it only influences the order.
 */
final class Round {
    static final int PINGS = 10;
    private static final long SPACING = 100;
    private static final long WAIT = 1000;

    /** Lower is better. */
    record Score(int rttMs, int lossPercent, boolean draining) {
        /** One lost ping of ten is chance and adds 5 ms; losing half of them adds 125. */
        long value() {
            return rttMs + (long) lossPercent * lossPercent / 20 + (draining ? Links.LAST : 0);
        }
    }

    record Ping(int candidate, byte[] packet) {}

    private record Plan(long at, int candidate) {}

    private record Sent(int candidate, long at) {}

    private final int[] ids;
    private final List<Plan> plan = new ArrayList<>();
    private final Map<Long, Sent> waiting = new HashMap<>();
    private final List<List<Integer>> samples = new ArrayList<>();
    private final int[] sent;
    private final boolean[] draining;
    private final long lastSend;
    private int next;

    Round(long now, int[] popIds) {
        ids = popIds.clone();
        sent = new int[ids.length];
        draining = new boolean[ids.length];
        for (int c = 0; c < ids.length; c++) samples.add(new ArrayList<>());
        for (int i = 0; i < PINGS; i++) {
            for (int c = 0; c < ids.length; c++) plan.add(new Plan(now + i * SPACING + c * SPACING / ids.length, c));
        }
        lastSend = plan.isEmpty() ? now : plan.get(plan.size() - 1).at;
    }

    /** The pings due by now. */
    List<Ping> poll(long now, LongSupplier random) {
        List<Ping> out = new ArrayList<>();
        for (; next < plan.size() && plan.get(next).at <= now; next++) {
            int c = plan.get(next).candidate;
            long nonce = random.getAsLong();
            waiting.put(nonce, new Sent(c, now));
            sent[c]++;
            out.add(new Ping(c, Envelope.ping(nonce)));
        }
        return out;
    }

    /** Whether the packet answers one of our pings. */
    boolean received(long now, byte[] packet, int len) {
        Envelope.Pong p = Envelope.pong(packet, len);
        Sent s = p == null ? null : waiting.get(p.nonce());
        if (s == null || ids[s.candidate] != p.pop()) return false;
        waiting.remove(p.nonce());
        samples.get(s.candidate).add((int) Math.min(Math.max(now - s.at, 0), Integer.MAX_VALUE));
        draining[s.candidate] |= p.draining();
        return true;
    }

    long nextWakeup() {
        return next < plan.size() ? plan.get(next).at : lastSend + WAIT;
    }

    boolean done(long now) {
        return next >= plan.size() && (waiting.isEmpty() || now >= lastSend + WAIT);
    }

    /** Per candidate; null when nothing came back. */
    Score[] scores() {
        Score[] out = new Score[ids.length];
        Arrays.setAll(out, c -> {
            List<Integer> v = new ArrayList<>(samples.get(c));
            if (v.isEmpty()) return null;
            Collections.sort(v);
            return new Score(v.get(v.size() / 2), (sent[c] - v.size()) * 100 / Math.max(sent[c], 1), draining[c]);
        });
        return out;
    }
}
