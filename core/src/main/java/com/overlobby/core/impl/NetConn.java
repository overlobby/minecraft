package com.overlobby.core.impl;

import java.nio.ByteBuffer;

/** A connection to a location on the {@link Loop}. */
interface NetConn {
    interface Listener {
        /** The connection is made (with TLS: the other side proved its name); now {@link #write} works. */
        void opened();

        /** What is left in {@code data} is kept, and nothing more is read until {@link #resume}. */
        void received(ByteBuffer data);

        /** The other side sends no more. Writing may still work: {@link #canWrite}. */
        void ended();

        /** Everything written is with the system. */
        void drained();

        /** It broke. Not called after {@link #close}. */
        void broken(Throwable why);
    }

    boolean canWrite();

    /** Not ended, though it may have to wait. */
    boolean canSend();

    /** Takes what fits; the rest after {@link Listener#drained}. Only while {@link #canWrite}. */
    void write(ByteBuffer data);

    /** No more from this side; the other may go on. Only while nothing waits to go out. */
    void endOutput();

    /** The listener can take the rest. */
    void resume();

    /** Everything, the end included, went out. */
    boolean outputDone();

    void close();
}
