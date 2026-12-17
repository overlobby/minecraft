package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The one thread that does all the networking, for every player. What it owns is touched by no other
 * thread, so nothing here needs a lock. Work that may wait (files, names, the API) goes elsewhere.
 */
final class Loop implements Runnable {
    /** Something with a channel. */
    interface Ready {
        void ready() throws IOException;

        /** An error got out of {@link #ready}. */
        void failed(Throwable t);
    }

    static final class Timer implements Comparable<Timer> {
        private final long at;
        private final Runnable task;
        private boolean cancelled;

        private Timer(long at, Runnable task) {
            this.at = at;
            this.task = task;
        }

        void cancel() {
            cancelled = true;
        }

        @Override
        public int compareTo(Timer o) {
            return Long.compare(at, o.at);
        }
    }

    /** Room for one TLS record. */
    static final int BUFFER = 17 * 1024;
    private static final int BUFFERS_KEPT = 32;

    private final Selector selector;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final PriorityQueue<Timer> timers = new PriorityQueue<>();
    private final ArrayDeque<ByteBuffer> buffers = new ArrayDeque<>();
    private final Overlobby.Log log;
    private final Thread thread;
    private volatile boolean stopped;

    /** Tests let time run faster. */
    static volatile int speed = 1;

    Loop(String name, Overlobby.Log log) throws IOException {
        this.log = log;
        selector = Selector.open();
        thread = new Thread(this, name);
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    /** Milliseconds that never jump. */
    static long now() {
        return System.nanoTime() / (1_000_000 / speed);
    }

    void join(long atMostMs) throws InterruptedException {
        thread.join(atMostMs);
    }

    boolean here() {
        return Thread.currentThread() == thread;
    }

    void execute(Runnable task) {
        tasks.add(task);
        selector.wakeup();
    }

    Timer after(long ms, Runnable task) {
        Timer t = new Timer(now() + ms, task);
        timers.add(t);
        return t;
    }

    SelectionKey register(SelectableChannel c, int ops, Ready r) throws IOException {
        c.configureBlocking(false);
        return c.register(selector, ops, r);
    }

    /** An empty buffer of at least this size; give it back with {@link #release}. */
    ByteBuffer buffer(int size) {
        ByteBuffer b = size > BUFFER ? null : buffers.poll();
        return b != null ? b : ByteBuffer.allocate(Math.max(size, BUFFER));
    }

    void release(ByteBuffer b) {
        if (b.capacity() == BUFFER && buffers.size() < BUFFERS_KEPT) buffers.push(b.clear());
    }

    /** Ends the thread and closes every channel registered here. */
    void stop() {
        stopped = true;
        selector.wakeup();
    }

    @Override
    public void run() {
        try {
            while (!stopped) {
                Timer t;
                while ((t = timers.peek()) != null && (t.cancelled || t.at <= now())) {
                    timers.poll();
                    if (!t.cancelled) guarded(t.task);
                }
                // Only as many as there are now, so that they cannot keep the network waiting.
                for (int n = tasks.size(); n > 0; n--) guarded(tasks.poll());
                // The tasks may have set a nearer one.
                t = timers.peek();
                if (!tasks.isEmpty() || stopped) selector.selectNow(this::handle);
                else if (t == null) selector.select(this::handle);
                else selector.select(this::handle, Math.max(1, (t.at - now()) / speed));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("The connection thread stopped: " + e.getClass().getSimpleName());
        } finally {
            for (SelectionKey k : selector.keys()) close(k.channel());
            close(selector);
        }
    }

    private void handle(SelectionKey k) {
        Ready r = (Ready) k.attachment();
        try {
            if (k.isValid()) r.ready();
        } catch (IOException | RuntimeException | Error e) {
            guarded(() -> r.failed(e));
        }
    }

    /** One broken connection must not end the others. */
    private void guarded(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException | Error e) {
            // The message could hold an address.
            StackTraceElement[] at = e.getStackTrace();
            log.warn("Unexpected " + e.getClass().getSimpleName() + (at.length > 0 ? " at " + at[0] : ""));
        }
    }

    static void close(AutoCloseable c) {
        try {
            if (c != null) c.close();
        } catch (Exception e) {
            // It is gone either way.
        }
    }
}
