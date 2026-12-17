package com.overlobby.shared;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.function.Consumer;

/**
 * Opens a link that nobody else may see. The game passes links to other programs as an argument, and
 * writes those that fail to its log. So it gets an address on this computer that works once and leads
 * the browser on.
 */
public final class BrowserLink {
    private static final int WAIT_MS = 30_000;
    private static final int MAX_REQUEST = 4096;

    private BrowserLink() {}

    /**
     * @param opener    opens an address in the browser
     * @param notOpened called if no browser came
     */
    public static void open(URI link, Consumer<URI> opener, Runnable notOpened) {
        Thread thread = new Thread(() -> {
            if (!lead(link, opener)) notOpened.run();
        }, "Overlobby sign-in");
        thread.setDaemon(true);
        thread.start();
    }

    private static boolean lead(URI link, Consumer<URI> opener) {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        String path = "/" + HexFormat.of().formatHex(random);
        try (ServerSocket door = new ServerSocket(0, 8, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
            opener.accept(URI.create("http://127.0.0.1:" + door.getLocalPort() + path));
            long end = System.nanoTime() + WAIT_MS * 1_000_000L;
            while (true) {
                long left = (end - System.nanoTime()) / 1_000_000;
                if (left <= 0) return false;
                door.setSoTimeout((int) left);
                Socket came;
                try {
                    came = door.accept();
                } catch (SocketTimeoutException e) {
                    return false;
                }
                try (Socket browser = came) {
                    browser.setSoTimeout(2_000);
                    boolean ours = asksFor(browser.getInputStream(), path);
                    String answer = ours
                            ? "HTTP/1.1 302 Found\r\nLocation: " + link + "\r\nReferrer-Policy: no-referrer\r\n"
                            : "HTTP/1.1 404 Not Found\r\n";
                    browser.getOutputStream().write((answer
                            + "Cache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    if (ours) return true;
                } catch (IOException e) {
                    // Not every connection is the browser's. The next one may be.
                }
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Reads all of the request: closing with some of it unread would cost the browser our answer. */
    private static boolean asksFor(InputStream in, String path) throws IOException {
        byte[] request = new byte[MAX_REQUEST];
        int length = 0;
        String text = "";
        while (length < request.length && !text.contains("\r\n\r\n")) {
            int n = in.read(request, length, request.length - length);
            if (n < 0) break;
            length += n;
            text = new String(request, 0, length, StandardCharsets.ISO_8859_1);
        }
        String[] first = text.split(" ", 3);
        return first.length == 3 && first[0].equals("GET")
                && MessageDigest.isEqual(first[1].getBytes(StandardCharsets.ISO_8859_1), path.getBytes(StandardCharsets.ISO_8859_1));
    }
}
