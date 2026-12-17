package com.overlobby.core.impl;

import com.overlobby.core.Overlobby.Problem;
import java.io.EOFException;
import java.net.SocketException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import javax.net.ssl.SSLException;

/** Tells "you are offline" from "we are down" and "your clock is wrong" by what came back lately. */
final class Health {
    private static final long RECENT = 15_000;

    private long heard = Long.MIN_VALUE / 2;
    private boolean clock;

    /** Something out there answered. */
    void heard() {
        heard = Loop.now();
    }

    /** A certificate was accepted, so the clock is about right. */
    void trusted() {
        heard();
        clock = false;
    }

    void failed(Throwable why) {
        int depth = 0;
        for (Throwable t = why; t != null && depth < 10; t = t.getCause(), depth++) {
            if (t instanceof CertificateExpiredException || t instanceof CertificateNotYetValidException
                    || t instanceof CertPathValidatorException c
                            && (c.getReason() == CertPathValidatorException.BasicReason.EXPIRED
                                    || c.getReason() == CertPathValidatorException.BasicReason.NOT_YET_VALID)) {
                clock = true;
            }
            // Somebody spoke TLS, hung up, or said that nobody listens there.
            String m = String.valueOf(t.getMessage());
            if (t instanceof SSLException || t instanceof Api.Refused || t instanceof Bytes.Malformed || t instanceof EOFException
                    || t instanceof SocketException && (m.contains("refused") || m.contains("reset"))) {
                heard();
            }
        }
    }

    Problem problem() {
        if (clock) return Problem.BAD_CLOCK;
        return Loop.now() - heard > RECENT ? Problem.NO_INTERNET : Problem.SERVICE_DOWN;
    }
}
