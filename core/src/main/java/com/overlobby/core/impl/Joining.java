package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.util.ArrayDeque;
import java.util.function.Consumer;

/**
 * A player who logs in over the control connection and plays over a plain one (PROTOCOL 3.1). The
 * plain one is not read before the game said something after it was given the last bytes of the
 * login: by then it decrypts what it gets, or has sent the player away and reads nothing more.
 */
final class Joining extends Player implements Link.Login {
    /** Of login bytes, each way. */
    static final int MAX_LOGIN = 32 * 1024;

    private static final long LOGIN_WITHIN = 30_000;
    /** Longer than the game itself waits. Until it answers, nobody would notice that the player left. */
    private static final long ANSWER_WITHIN = 60_000;

    private final Link link;
    private final byte[] id;
    /** From the location and not yet taken by the game. */
    private final ArrayDeque<ByteBuffer> toGame = new ArrayDeque<>();
    private Loop.Timer limit;
    private int fromPop;
    private int fromGame;
    private boolean gameOpen;
    private boolean plainOpen;
    private boolean lastCame;
    private boolean answered;

    /** @param head the first bytes of the plain connection */
    Joining(Loop loop, InetSocketAddress to, InetSocketAddress from, Faces faces, Link link, byte[] id, byte[] head,
            Consumer<Player> gone) throws IOException {
        super(loop, to, from, faces, false, link::dialPlain, head, reason -> link.openFailed(id, reason), gone);
        this.link = link;
        this.id = id;
        limit = loop.after(LOGIN_WITHIN, this::end);
    }

    /** Makes the plain connection, while the one to the game is being made. */
    void start() {
        link.began(id, this);
        try {
            pop = dial.dial(this);
        } catch (IOException | RuntimeException e) {
            plainFailed();
        }
    }

    private void end() {
        if (closed || joined) return;
        link.loginEnd(id);
        close();
    }

    private void plainFailed() {
        if (closed) return;
        end();
        link.plainFailed();
    }

    @Override
    void late() {
        if (closed || joined) return;
        if (!plainOpen) plainFailed();
        else if (!gameOpen) super.late();
    }

    @Override
    public void close() {
        if (closed) return;
        link.over(id);
        limit.cancel();
        super.close();
    }

    // The login.

    @Override
    public void login(byte[] data, boolean last) {
        if (closed || lastCame) return;
        fromPop += data.length;
        // The last bytes come only once the location has the plain connection.
        if (fromPop > MAX_LOGIN || last && !plainOpen) {
            end();
            return;
        }
        lastCame = last;
        if (data.length > 0) toGame.add(ByteBuffer.wrap(data));
        feed();
    }

    @Override
    void connected() {
        gameOpen = true;
        feed();
    }

    private void feed() {
        if (closed || !gameOpen) return;
        try {
            // What the game says before it has the last bytes is not encrypted, but the player decrypts
            // by now and could not read it: the login can't go on.
            if (lastCame && hear()) {
                end();
                return;
            }
            while (!toGame.isEmpty()) {
                game.write(toGame.peek());
                if (toGame.peek().hasRemaining()) break;
                toGame.poll();
            }
        } catch (IOException e) {
            end();
            return;
        }
        if (lastCame && toGame.isEmpty()) switchOver();
        else key.interestOps((lastCame ? 0 : SelectionKey.OP_READ) | (toGame.isEmpty() ? 0 : SelectionKey.OP_WRITE));
    }

    /** Passes on what the game says in the login. @return whether it said anything, or ended */
    private boolean hear() throws IOException {
        ByteBuffer b = loop.buffer(Loop.BUFFER);
        try {
            int n = game.read(b);
            fromGame += Math.max(n, 0);
            if (n < 0 || fromGame > MAX_LOGIN || !link.login(id, b.flip())) end();
            return n != 0;
        } finally {
            loop.release(b);
        }
    }

    private void switchOver() {
        joined = true;
        link.over(id);
        limit.cancel();
        limit = loop.after(ANSWER_WITHIN, this::close);
        interest();
    }

    @Override
    void gameSent() {
        if (answered) return;
        answered = true;
        limit.cancel();
        pop.resume();
    }

    // The two connections.

    @Override
    public void ready() throws IOException {
        if (joined || key.isConnectable()) {
            super.ready();
            return;
        }
        if (key.isReadable() && !lastCame) hear();
        if (!closed && key.isWritable()) feed();
    }

    @Override
    public void failed(Throwable t) {
        end();
        close();
    }

    @Override
    public void opened() {
        plainOpen = true;
        link.plainWorked();
        greet();
    }

    @Override
    public void broken(Throwable why) {
        if (!plainOpen) plainFailed();
        end();
        close();
    }

    @Override
    void finish() {
        // Without an answer the other side is never read, so its end would not be seen.
        if (!closed && !answered && gameEnded && pop.outputDone()) close();
        else super.finish();
    }
}
