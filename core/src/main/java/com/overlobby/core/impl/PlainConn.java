package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;

/**
 * A connection without TLS, for a player whose game encrypts by itself (PROTOCOL 3.1). Reads nothing
 * before the first {@link #resume}: until then what comes in stays with the system.
 */
final class PlainConn implements NetConn, Loop.Ready {
    private final Loop loop;
    private final Listener listener;
    private final SocketChannel channel;
    private final SelectionKey key;

    /** What the listener did not take. */
    private ByteBuffer held;
    private boolean open;
    private boolean reading;
    private boolean full;
    private boolean inputEnded;
    private boolean outputEnded;
    private boolean closed;

    PlainConn(Loop loop, InetSocketAddress to, Listener l) throws IOException {
        this.loop = loop;
        listener = l;
        channel = SocketChannel.open();
        try {
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            channel.setOption(StandardSocketOptions.SO_KEEPALIVE, true);
            channel.configureBlocking(false);
            boolean now = channel.connect(to);
            key = loop.register(channel, now ? 0 : SelectionKey.OP_CONNECT, this);
            // Never calls the listener from in here.
            if (now) loop.execute(this::begin);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    @Override
    public boolean canWrite() {
        return open && !full && canSend();
    }

    @Override
    public boolean canSend() {
        return !outputEnded && !closed;
    }

    @Override
    public void write(ByteBuffer data) {
        if (!canWrite()) return;
        try {
            channel.write(data);
        } catch (IOException e) {
            failed(e);
            return;
        }
        full = data.hasRemaining();
        interest();
    }

    @Override
    public void endOutput() {
        if (!canSend()) return;
        outputEnded = true;
        try {
            channel.shutdownOutput();
        } catch (IOException e) {
            failed(e);
        }
    }

    @Override
    public void resume() {
        if (closed) return;
        reading = true;
        if (held != null) give();
        interest();
    }

    @Override
    public boolean outputDone() {
        return outputEnded;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        Loop.close(channel);
        if (held != null) loop.release(held);
        held = null;
    }

    @Override
    public void failed(Throwable t) {
        if (closed) return;
        close();
        listener.broken(t);
    }

    private void begin() {
        if (closed) return;
        open = true;
        listener.opened();
        interest();
    }

    @Override
    public void ready() throws IOException {
        if (key.isConnectable()) {
            if (!channel.finishConnect()) return;
            key.interestOps(0);
            begin();
            return;
        }
        if (key.isWritable() && full) {
            full = false;
            listener.drained();
        }
        if (!closed && key.isReadable() && wantsInput()) read();
        interest();
    }

    private void read() throws IOException {
        ByteBuffer b = loop.buffer(Loop.BUFFER);
        int n;
        try {
            n = channel.read(b);
        } catch (IOException e) {
            loop.release(b);
            throw e;
        }
        held = b.flip();
        if (n >= 0) {
            give();
            return;
        }
        loop.release(b);
        held = null;
        inputEnded = true;
        listener.ended();
    }

    /** Offers the listener what came in, or what it left last time. */
    private void give() {
        ByteBuffer b = held;
        // Not close()'s to give back while the listener has it.
        held = null;
        listener.received(b);
        if (b.hasRemaining() && !closed) held = b;
        else loop.release(b);
    }

    private boolean wantsInput() {
        return open && reading && !inputEnded && held == null;
    }

    private void interest() {
        if (closed || !open || !key.isValid()) return;
        key.interestOps((wantsInput() ? SelectionKey.OP_READ : 0) | (full ? SelectionKey.OP_WRITE : 0));
    }
}
