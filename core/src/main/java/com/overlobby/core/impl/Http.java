package com.overlobby.core.impl;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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

    record Answer(int status, byte[] body) {}

    private final Sockets sockets;
    private volatile boolean closed;

    Http(SSLContext tls) {
        sockets = new Sockets(tls.getSocketFactory());
    }

    /** @param token null: none; {@code body} null: GET */
    Answer request(URI uri, String token, String body, int maxAnswer) throws IOException {
        if (closed) throw new IOException("closed");
        URL url = uri.toURL();
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        if (c instanceof HttpsURLConnection s) {
            s.setSSLSocketFactory(sockets);
            // Asked only when the name does not match. Another mod may have put in one that says yes.
            s.setHostnameVerifier((host, session) -> false);
        }
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(CONNECT_WITHIN);
        c.setReadTimeout(READ_WITHIN);
        c.setRequestProperty("User-Agent", "overlobby-minecraft");
        // Without it Java keeps the connection, and a thread to end it later.
        c.setRequestProperty("Connection", "close");
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(b);
                }
            }
            int status = c.getResponseCode();
            try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                byte[] answer = in == null ? new byte[0] : in.readNBytes(maxAnswer + 1);
                if (answer.length > maxAnswer) throw new IOException("answer too long");
                return new Answer(status, answer);
            }
        } finally {
            c.disconnect();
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
