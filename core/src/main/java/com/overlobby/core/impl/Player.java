package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.function.Consumer;

/**
 * One player: a connection to the location and one to the game, joined. Or a visitor of something
 * next to the game. A side is read only once the other took what was read before, so a
 * slow one slows the other down instead of filling memory.
 */
class Player implements Loop.Ready, NetConn.Listener {
    /** Makes the connection to the location. */
    interface Dial {
        NetConn dial(NetConn.Listener l) throws IOException;
    }

    static final InetAddress LOCALHOST = localhost();
    static final int WORLD_CLOSED = 1;
    static final int BUSY = 2;
    static final int ERROR = 3;

    private static final long JOIN_WITHIN = 5_000;
    private static final long QUIET_HALF = 30_000;

    final Loop loop;
    final Dial dial;
    private final byte[] greeting;
    private final Consumer<Player> gone;
    private final Consumer<Integer> couldNot;
    private final Runnable forget;
    private int lastPort;
    /** Runs when this closes. */
    Runnable whenGone = () -> {};
    final SocketChannel game;
    final SelectionKey key;
    private final Loop.Timer deadline;

    NetConn pop;
    boolean joined;
    /** Read from the game and not yet taken by the location. */
    ByteBuffer toPop;
    /** What the game did not take is kept by {@link #pop}. */
    private boolean gameFull;
    boolean gameEnded;
    private boolean popEnded;
    boolean closed;
    private long lastBytes = Loop.now();

    /**
     * @param to       where the game listens
     * @param from     where the player comes from, null if not told or not to be told on
     * @param faces    tells the game side who is behind a connection
     * @param own      whether the player gets an address of this computer of their own
     * @param greeting the id and proof that go first
     * @param couldNot the reason, if the player never got through
     * @param gone     always, once
     */
    Player(Loop loop, InetSocketAddress to, InetSocketAddress from, Faces faces, boolean own, Dial dial, byte[] greeting,
            Consumer<Integer> couldNot, Consumer<Player> gone)
            throws IOException {
        this.loop = loop;
        this.dial = dial;
        this.greeting = greeting;
        this.couldNot = couldNot;
        this.gone = gone;
        game = SocketChannel.open();
        Runnable undo = () -> {};
        try {
            game.setOption(StandardSocketOptions.TCP_NODELAY, true);
            game.configureBlocking(false);
            if (from != null) {
                // Known before the game can ask.
                if (own) {
                    undo = faces.bind(game, from.getAddress(), to);
                } else {
                    game.bind(new InetSocketAddress(LOCALHOST, 0));
                    undo = faces.put(game.socket().getLocalPort(), from);
                }
            }
            boolean now = game.connect(to);
            key = loop.register(game, now ? 0 : SelectionKey.OP_CONNECT, this);
            if (now) loop.execute(this::connected);
        } catch (IOException | RuntimeException e) {
            undo.run();
            game.close();
            throw e;
        }
        forget = undo;
        deadline = loop.after(JOIN_WITHIN, this::late);
    }

    private static InetAddress localhost() {
        try {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }

    /** The game took the connection. */
    void connected() {
        if (closed) return;
        try {
            pop = dial.dial(this);
        } catch (IOException | RuntimeException e) {
            giveUp(ERROR);
        }
    }

    /** It took too long. */
    void late() {
        giveUp(ERROR);
    }

    private void giveUp(int reason) {
        if (closed || joined) return;
        couldNot.accept(reason);
        close();
    }

    /** The port the game knows them by, also once they are gone; 0 or less before there is one. */
    final int port() {
        return closed ? lastPort : game.socket().getLocalPort();
    }

    public void close() {
        if (closed) return;
        lastPort = port();
        closed = true;
        deadline.cancel();
        // Before the port is free for another.
        forget.run();
        Loop.close(game);
        if (pop != null) pop.close();
        if (toPop != null) loop.release(toPop);
        toPop = null;
        whenGone.run();
        gone.accept(this);
    }

    final void interest() {
        if (closed || !joined || !key.isValid()) return;
        boolean read = !gameEnded && toPop == null && pop.canWrite();
        key.interestOps((read ? SelectionKey.OP_READ : 0) | (gameFull ? SelectionKey.OP_WRITE : 0));
    }

    // The game's side.

    @Override
    public void ready() throws IOException {
        if (key.isConnectable()) {
            try {
                game.finishConnect();
            } catch (IOException e) {
                giveUp(WORLD_CLOSED);
                return;
            }
            key.interestOps(0);
            connected();
            return;
        }
        if (key.isWritable()) {
            gameFull = false;
            pop.resume();
        }
        if (!closed && key.isValid() && key.isReadable() && !gameEnded && toPop == null && pop.canWrite()) {
            ByteBuffer b = loop.buffer(Loop.BUFFER);
            int n;
            try {
                n = game.read(b);
            } catch (IOException e) {
                loop.release(b);
                throw e;
            }
            toPop = b.flip();
            gameEnded = n < 0;
            lastBytes = Loop.now();
            if (n > 0) gameSent();
            push();
        }
        interest();
    }

    @Override
    public void failed(Throwable t) {
        close();
    }

    /** Bytes came from the game, after the two were joined. */
    void gameSent() {}

    /** Passes on what the game sent, then its end. */
    final void push() {
        if (toPop != null) {
            if (toPop.hasRemaining()) pop.write(toPop);
            if (closed || toPop.hasRemaining()) return;
            loop.release(toPop);
            toPop = null;
        }
        if (gameEnded && pop.canWrite()) {
            pop.endOutput();
            halfEnded();
        }
        finish();
    }

    // The location's side.

    @Override
    public void opened() {
        joined = true;
        deadline.cancel();
        greet();
        interest();
    }

    final void greet() {
        ByteBuffer b = ByteBuffer.wrap(greeting);
        pop.write(b);
        // So few bytes into an empty socket always fit; if not, something is wrong with it.
        if (b.hasRemaining()) broken(new IOException("the first bytes did not fit"));
    }

    @Override
    public void received(ByteBuffer data) {
        lastBytes = Loop.now();
        try {
            game.write(data);
        } catch (IOException e) {
            close();
            return;
        }
        gameFull = data.hasRemaining();
        interest();
    }

    @Override
    public void ended() {
        popEnded = true;
        try {
            game.shutdownOutput();
        } catch (IOException e) {
            close();
            return;
        }
        halfEnded();
        finish();
        interest();
    }

    @Override
    public void drained() {
        push();
        interest();
    }

    @Override
    public void broken(Throwable why) {
        giveUp(ERROR);
        close();
    }

    void finish() {
        if (closed || !popEnded) return;
        // Over once the game ended too, or nothing can be sent any more (TLS 1.2 ends both ways at once).
        if (gameEnded && toPop == null && pop.outputDone() || !gameEnded && !pop.canSend()) close();
    }

    /** One side said goodbye. If the other then stays silent it will not come back. */
    private void halfEnded() {
        loop.after(QUIET_HALF, () -> {
            if (closed) return;
            if (Loop.now() - lastBytes >= QUIET_HALF) close();
            else halfEnded();
        });
    }
}
