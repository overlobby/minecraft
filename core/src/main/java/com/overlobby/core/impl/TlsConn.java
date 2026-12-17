package com.overlobby.core.impl;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;

/**
 * A TLS connection on the {@link Loop}. Holds a buffer only while bytes wait in it, so a quiet
 * connection costs no more than its sockets and keys.
 */
final class TlsConn implements Loop.Ready {
    interface Listener {
        /** The other side proved its name; now {@link TlsConn#write} works. */
        void opened();

        /** What is left in {@code data} is kept, and nothing more is read until {@link TlsConn#resume}. */
        void received(ByteBuffer data);

        /** The other side sends no more. Writing may still work: {@link TlsConn#canWrite}. */
        void ended();

        /** Everything written is with the system. */
        void drained();

        /** It broke. Not called after {@link TlsConn#close}. */
        void broken(Throwable why);
    }

    private static final ByteBuffer NOTHING = ByteBuffer.allocate(0);

    private final Loop loop;
    private final Executor slow;
    private final Listener listener;
    private final SSLEngine engine;
    private final String alpn;
    private final SocketChannel channel;
    private final SelectionKey key;

    /** Encrypted bytes that came in and are not a whole record yet; ready to be added to. */
    private ByteBuffer netIn;
    /** Encrypted bytes that wait to go out; ready to be taken from. */
    private ByteBuffer netOut;
    /** What the listener did not take. */
    private ByteBuffer held;
    private boolean open;
    private boolean busy;
    private boolean working;
    private boolean again;
    private boolean inputEnded;
    private boolean outputEnding;
    private boolean outputEnded;
    private boolean closed;

    TlsConn(Loop loop, Executor slow, SSLContext tls, InetSocketAddress to, String host, String alpn, Listener l)
            throws IOException {
        this.loop = loop;
        this.slow = slow;
        this.alpn = alpn;
        listener = l;
        engine = tls.createSSLEngine(host, to.getPort());
        engine.setUseClientMode(true);
        SSLParameters p = engine.getSSLParameters();
        p.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
        p.setApplicationProtocols(new String[] {alpn});
        // Without this Java accepts any valid certificate, whatever name is in it.
        p.setEndpointIdentificationAlgorithm("HTTPS");
        engine.setSSLParameters(p);
        channel = SocketChannel.open();
        try {
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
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

    boolean canWrite() {
        return open && netOut == null && !outputEnding && !closed;
    }

    /** Not ended, though it may have to wait. */
    boolean canSend() {
        return !outputEnding && !closed;
    }

    /** Takes what fits; the rest after {@link Listener#drained}. Only while {@link #canWrite}. */
    void write(ByteBuffer data) {
        try {
            while (data.hasRemaining() && canWrite()) {
                wrap(data);
                flush();
            }
            interest();
        } catch (IOException e) {
            fail(e);
        }
    }

    /** No more from this side; the other may go on. Only while nothing waits to go out. */
    void endOutput() {
        if (closed || outputEnding) return;
        outputEnding = true;
        engine.closeOutbound();
        work();
    }

    /** The listener can take the rest. */
    void resume() {
        work();
    }

    /** Everything, the end included, went out. */
    boolean outputDone() {
        return outputEnded && netOut == null;
    }

    void close() {
        if (closed) return;
        closed = true;
        Loop.close(channel);
        if (netIn != null) loop.release(netIn);
        if (netOut != null) loop.release(netOut);
        // While the listener is in `received`, `work` gives this one back.
        if (held != null && !working) loop.release(held);
        netIn = netOut = null;
        if (!working) held = null;
    }

    private void fail(Throwable why) {
        if (closed) return;
        close();
        listener.broken(why);
    }

    @Override
    public void failed(Throwable t) {
        fail(t);
    }

    private void begin() {
        if (closed) return;
        try {
            engine.beginHandshake();
            work();
        } catch (SSLException e) {
            fail(e);
        }
    }

    @Override
    public void ready() throws IOException {
        if (key.isConnectable()) {
            if (!channel.finishConnect()) return;
            key.interestOps(0);
            begin();
            return;
        }
        if (key.isWritable() && netOut != null) {
            flush();
            if (netOut == null && open && !closed) {
                listener.drained();
                if (closed) return;
            }
        }
        if (key.isValid() && key.isReadable() && wantsInput()) {
            if (netIn == null) netIn = loop.buffer(engine.getSession().getPacketBufferSize());
            int n = channel.read(netIn);
            if (netIn.position() == 0) {
                loop.release(netIn);
                netIn = null;
            }
            if (n < 0) {
                // Cut off without a goodbye: could be anyone's doing, so it is no clean end.
                fail(new EOFException("connection ended"));
                return;
            }
        }
        work();
    }

    private boolean wantsInput() {
        return !inputEnded && held == null && !busy;
    }

    private void interest() {
        if (closed || !key.isValid()) return;
        key.interestOps((wantsInput() ? SelectionKey.OP_READ : 0) | (netOut != null ? SelectionKey.OP_WRITE : 0));
    }

    /** Goes on until it needs the network, a slow task or the listener. */
    private void work() {
        again = true;
        // Called from inside a listener: the loop below sees it.
        if (working) return;
        working = true;
        try {
            while (again && !closed) {
                again = false;
                while (!closed && step()) {}
            }
            working = false;
            if (closed && held != null) {
                loop.release(held);
                held = null;
            }
            interest();
        } catch (IOException | RuntimeException e) {
            working = false;
            fail(e);
        }
    }

    private boolean step() throws IOException {
        if (busy) return false;
        switch (engine.getHandshakeStatus()) {
            case NEED_TASK -> {
                // Checking certificates takes milliseconds, which the other players would feel.
                busy = true;
                slow.execute(() -> {
                    for (Runnable r; (r = engine.getDelegatedTask()) != null; ) r.run();
                    loop.execute(() -> {
                        busy = false;
                        if (!closed) work();
                    });
                });
                return false;
            }
            case NEED_WRAP -> {
                if (netOut != null) return false;
                if (!outputEnded) {
                    wrap(NOTHING.duplicate());
                    flush();
                    return true;
                }
            }
            case NOT_HANDSHAKING, FINISHED -> {
                if (!open && !inputEnded) {
                    if (!alpn.equals(engine.getApplicationProtocol())) {
                        throw new SSLHandshakeException("the other side speaks another protocol");
                    }
                    open = true;
                    listener.opened();
                    return true;
                }
            }
            default -> {}
        }
        if (outputEnding && !outputEnded && netOut == null) {
            wrap(NOTHING.duplicate());
            flush();
            return true;
        }
        return give() || unwrap();
    }

    /** Offers the listener what it left last time. */
    private boolean give() {
        if (held == null) return false;
        int before = held.remaining();
        listener.received(held);
        if (held.hasRemaining() && !closed) return held.remaining() < before;
        loop.release(held);
        held = null;
        return true;
    }

    private boolean unwrap() throws IOException {
        if (held != null || netIn == null || inputEnded) return false;
        ByteBuffer app = loop.buffer(engine.getSession().getApplicationBufferSize());
        netIn.flip();
        SSLEngineResult r;
        try {
            r = engine.unwrap(netIn, app);
        } catch (IOException | RuntimeException e) {
            loop.release(app);
            throw e;
        } finally {
            if (netIn.hasRemaining()) {
                netIn.compact();
            } else {
                loop.release(netIn);
                netIn = null;
            }
        }
        if (r.bytesProduced() > 0) held = app.flip();
        else loop.release(app);
        boolean more = held != null && give();
        if (closed) return false;
        if (r.getStatus() == SSLEngineResult.Status.CLOSED && !inputEnded) {
            inputEnded = true;
            if (!open) throw new EOFException("connection ended");
            // Before TLS 1.3 the end of one direction is the end of both.
            if (engine.isOutboundDone() || engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                outputEnding = true;
            }
            listener.ended();
            return true;
        }
        return more || r.bytesConsumed() > 0;
    }

    private void wrap(ByteBuffer data) throws IOException {
        ByteBuffer out = loop.buffer(engine.getSession().getPacketBufferSize());
        try {
            SSLEngineResult r = engine.wrap(data, out);
            if (r.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) throw new SSLException("record too large");
            if (r.getStatus() == SSLEngineResult.Status.CLOSED) {
                outputEnding = true;
                outputEnded = true;
            }
        } catch (IOException | RuntimeException e) {
            loop.release(out);
            throw e;
        }
        netOut = out.flip();
    }

    private void flush() throws IOException {
        if (netOut == null) return;
        if (netOut.hasRemaining()) channel.write(netOut);
        if (netOut.hasRemaining()) return;
        loop.release(netOut);
        netOut = null;
        if (outputEnded) channel.shutdownOutput();
    }
}
