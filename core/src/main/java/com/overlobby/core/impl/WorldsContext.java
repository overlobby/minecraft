package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import com.overlobby.core.WorldHooks;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What every part of shared worlds uses: the core's log and threads, its links, the game's hooks, and the
 * gate and the API once the core has read its files. Any thread.
 */
final class WorldsContext {
    final Overlobby.Log log;
    /** The core's pool, for the small calls. */
    final Executor work;
    /** The core's thread for listeners and callbacks. */
    final Executor events;
    /** Where shared worlds keep their files on this computer. */
    final Path dir;
    final SharedWorlds.Links links;
    final Supplier<PopList> list;
    /** Known once the core has read its files. */
    volatile Keys.Pair identity;
    volatile Http http;
    volatile Api api;
    volatile Settings settings;
    /** Set once by the game. */
    volatile WorldHooks hooks;
    /** The Minecraft account the game is signed in with; null until it said. */
    volatile UUID minecraft;
    private Gate gate;
    private PopList.WorldHosts gateFor;

    WorldsContext(Overlobby.Log log, Executor work, Executor events, Path dir, SharedWorlds.Links links, Supplier<PopList> list) {
        this.log = log;
        this.work = work;
        this.events = events;
        this.dir = dir;
        this.links = links;
        this.list = list;
    }

    /** What the core read from its files; until then nothing is available. */
    void started(Keys.Pair identity, Http http, Api api, Settings settings) {
        this.identity = identity;
        this.http = http;
        this.settings = settings;
        this.api = api;
    }

    /** This computer's key as the lock names it, in base64. */
    String ownKey() {
        return Base64.getEncoder().encodeToString(identity.publicKey());
    }

    /** The gate of the signed list now. */
    Gate gate() throws IOException {
        PopList l = list.get();
        PopList.WorldHosts w = l == null ? null : l.worlds();
        if (w == null) throw new IOException("no gate in the list");
        synchronized (this) {
            if (gate == null || gateFor != w) {
                gate = new Gate(http, w, identity);
                gateFor = w;
            }
            return gate;
        }
    }

    /** Calls a listener or a callback on the core's thread for them. */
    <T> void tell(Consumer<T> l, T v) {
        events.execute(() -> {
            try {
                l.accept(v);
            } catch (RuntimeException e) {
                log.warn("A listener failed: " + e.getClass().getSimpleName());
            }
        });
    }

    /** Monotonic ms. */
    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Unix ms. */
    static long wall() {
        return System.currentTimeMillis();
    }
}
