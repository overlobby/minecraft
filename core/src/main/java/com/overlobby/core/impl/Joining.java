package com.overlobby.core.impl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.util.ArrayDeque;
import java.util.function.Consumer;

/**
 * A player who logs in over the control connection and plays over a plain one (PROTOCOL 3.1). The
 * game gets nothing from the plain one before it said something after it was given the last bytes of
 * the login: by then it decrypts what it gets, or has sent the player away and reads nothing more.
 */
final class Joining extends Player implements Link.Login {
    /** Of login bytes from the player. */
    static final int MAX_FROM_PLAYER = 32 * 1024;

    // Why a login ended, for LOGIN_END.
    static final int TOO_MUCH = 1;
    static final int TOO_SLOW = 2;
    static final int GAME_ENDED = 3;
    static final int NO_PLAIN = 4;
    static final int LINK_BUSY = 5;
    static final int SPOKE_LATE = 6;

    private static final long LOGIN_WITHIN = 30_000;
    /** Longer than the game itself waits. */
    private static final long ANSWER_WITHIN = 60_000;

    private final Link link;
    private final byte[] id;
    /** From the location and not yet taken by the game. */
    private final ArrayDeque<ByteBuffer> toGame = new ArrayDeque<>();
    private Loop.Timer limit;
    private int fromPop;
    private int fromGame;
    private final int mostFromGame;
    private boolean gameOpen;
    private boolean plainOpen;
    private boolean lastCame;
    private boolean answered;

    /**
     * @param head         the first bytes of the plain connection
     * @param mostFromGame login bytes. The game says little before it encrypts, but it asks nobody to encrypt
     *                     who has the name of a world's own host, and Forge sends its registries before anyone
     *                     is let in.
     */
    Joining(Loop loop, InetSocketAddress to, InetSocketAddress from, Faces faces, Link link, byte[] id, byte[] head,
            int mostFromGame, Consumer<Player> gone) throws IOException {
        super(loop, to, from, faces, false, link::dialPlain, head, reason -> link.openFailed(id, reason), gone);
        this.link = link;
        this.id = id;
        this.mostFromGame = mostFromGame;
        limit = loop.after(LOGIN_WITHIN, () -> end(TOO_SLOW));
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

    private void end(int why) {
        if (closed || joined) return;
        link.loginEnd(id, why);
        close();
    }

    private void plainFailed() {
        if (closed) return;
        end(NO_PLAIN);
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
        if (fromPop > MAX_FROM_PLAYER || last && !plainOpen) {
            end(fromPop > MAX_FROM_PLAYER ? TOO_MUCH : NO_PLAIN);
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
                end(SPOKE_LATE);
                return;
            }
            while (!toGame.isEmpty()) {
                game.write(toGame.peek());
                if (toGame.peek().hasRemaining()) break;
                toGame.poll();
            }
        } catch (IOException e) {
            end(GAME_ENDED);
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
            if (n < 0) end(GAME_ENDED);
            else if (fromGame > mostFromGame) end(TOO_MUCH);
            else if (!link.login(id, b.flip())) end(LINK_BUSY);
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
        // Only to see that the player left: the game may hold them for long without a word.
        pop.resume();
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
        end(GAME_ENDED);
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
        end(NO_PLAIN);
        close();
    }

    @Override
    public void received(ByteBuffer data) {
        // Left where it is until resume(). A player's game sends nothing before it has the answer.
        if (answered) super.received(data);
    }

    @Override
    public void ended() {
        if (answered) super.ended();
        else close();
    }

    @Override
    void finish() {
        // The game went without a word: there is nothing for the player to answer.
        if (!closed && !answered && gameEnded && pop.outputDone()) close();
        else super.finish();
    }
}
