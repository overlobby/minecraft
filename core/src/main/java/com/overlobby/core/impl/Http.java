package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;

/**
 * Small HTTPS requests; they wait, so never on the {@link Loop}. Not {@code java.net.http}: in Java
 * 17 its threads stay until the garbage collector finds the client, and {@link #close} must end
 * everything at once.
 */
final class Http implements AutoCloseable {
    private static final int CONNECT_WITHIN = 8_000;
    private static final int READ_WITHIN = 10_000;
    /** A pack goes up or comes down in one request. */
    private static final int FILE_READ_WITHIN = 60_000;

    record Answer(int status, byte[] body) {}

    private final Sockets sockets;
    private volatile boolean closed;

    Http(SSLContext tls) {
        sockets = new Sockets(tls.getSocketFactory());
    }

    /** A GET, or with {@code body} a POST of JSON; {@code token} null: none. */
    Answer request(URI uri, String token, String body, int maxAnswer) throws IOException {
        Map<String, String> headers = token == null ? Map.of() : Map.of("Authorization", "Bearer " + token);
        byte[] b = body == null ? null : body.getBytes(StandardCharsets.UTF_8);
        return send(uri, new Request(body == null ? "GET" : "POST", headers, b, null, 0), maxAnswer, null, 0);
    }

    /** What to send besides the method: headers in the order given, and a body from bytes or a file. */
    record Request(String method, Map<String, String> headers, byte[] body, Path file, long length) {}

    /**
     * Any request. The answer's body is at most {@code maxAnswer} bytes; with {@code to} a good answer's body
     * goes into that file instead, at most {@code maxToFile} bytes, and the answer's body is empty.
     */
    Answer send(URI uri, Request r, int maxAnswer, Path to, long maxToFile) throws IOException {
        if (closed) throw new IOException("closed");
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        if (c instanceof HttpsURLConnection s) {
            s.setSSLSocketFactory(sockets);
            // Asked only when the name does not match. Another mod may have put in one that says yes.
            s.setHostnameVerifier((host, session) -> false);
        }
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(CONNECT_WITHIN);
        c.setReadTimeout(r.file != null || to != null ? FILE_READ_WITHIN : READ_WITHIN);
        c.setRequestProperty("User-Agent", "overlobby-minecraft");
        // Without it Java keeps the connection, and a thread to end it later.
        c.setRequestProperty("Connection", "close");
        try {
            c.setRequestMethod(r.method);
            boolean typed = false;
            for (Map.Entry<String, String> h : r.headers.entrySet()) {
                // The JDK sets these itself, from the length it is given.
                if (h.getKey().equalsIgnoreCase("content-length") || h.getKey().equalsIgnoreCase("host")) continue;
                typed |= h.getKey().equalsIgnoreCase("content-type");
                c.setRequestProperty(h.getKey(), h.getValue());
            }
            if (r.body != null || r.file != null) {
                if (!typed) c.setRequestProperty("Content-Type", r.body != null ? "application/json" : "application/octet-stream");
                c.setDoOutput(true);
                // Streamed: a body the JDK holds is sent again by itself when the connection ends before an
                // answer, and the gate's callers count an answer that was lost as one (a point that landed, a
                // rollback). The JDK then keeps no body of a 401, only its status: Gate asks why with a GET.
                c.setFixedLengthStreamingMode(r.body != null ? r.body.length : r.length);
                try (OutputStream out = c.getOutputStream()) {
                    if (r.body != null) out.write(r.body);
                    else copy(r.file, r.length, out);
                }
            }
            int status = c.getResponseCode();
            try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                if (in == null) return new Answer(status, new byte[0]);
                if (to != null && status < 300) {
                    try (OutputStream out = Files.newOutputStream(to)) {
                        byte[] buf = new byte[1 << 16];
                        long total = 0;
                        for (int n; (n = in.read(buf)) >= 0; ) {
                            total += n;
                            if (total > maxToFile) throw new IOException("answer too long");
                            out.write(buf, 0, n);
                        }
                    }
                    return new Answer(status, new byte[0]);
                }
                byte[] answer = in.readNBytes(maxAnswer + 1);
                if (answer.length > maxAnswer) throw new IOException("answer too long");
                return new Answer(status, answer);
            }
        } finally {
            c.disconnect();
        }
    }

    /** The first {@code length} bytes of the file. */
    private static void copy(Path file, long length, OutputStream out) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            long left = length;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new IOException("the file is shorter than it was");
                out.write(buf, 0, n);
                left -= n;
            }
        }
    }

    /** Ends the requests that are running, too. */
    @Override
    public void close() {
        closed = true;
        sockets.closeAll();
    }

    /** Remembers the open sockets, because a waiting request can be ended only through its socket. */
    private final class Sockets extends SSLSocketFactory {
        private final SSLSocketFactory tls;
        private final Set<Socket> open = ConcurrentHashMap.newKeySet();

        Sockets(SSLSocketFactory tls) {
            this.tls = tls;
        }

        private Socket keep(Socket s) throws IOException {
            open.removeIf(Socket::isClosed);
            open.add(s);
            if (closed) {
                s.close();
                throw new IOException("closed");
            }
            return s;
        }

        void closeAll() {
            for (Socket s : open) Loop.close(s);
        }

        @Override
        public Socket createSocket() throws IOException {
            return keep(tls.createSocket());
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return keep(tls.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return keep(tls.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress from, int fromPort) throws IOException {
            return keep(tls.createSocket(host, port, from, fromPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return keep(tls.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress from, int fromPort) throws IOException {
            return keep(tls.createSocket(host, port, from, fromPort));
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return tls.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return tls.getSupportedCipherSuites();
        }
    }
}
