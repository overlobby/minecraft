package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BrowserLinkTest {
    private static HttpURLConnection get(URI page) throws IOException {
        HttpURLConnection c = (HttpURLConnection) page.toURL().openConnection();
        c.setInstanceFollowRedirects(false);
        return c;
    }

    @Test
    void leadsTheBrowserOnOnce() throws Exception {
        URI link = URI.create("https://overlobby.com/link#SECRET");
        CompletableFuture<URI> given = new CompletableFuture<>();
        BrowserLink.open(link, given::complete, () -> {});
        URI local = given.get(5, TimeUnit.SECONDS);
        assertEquals("127.0.0.1", local.getHost());
        assertEquals(-1, local.toString().indexOf("SECRET"));
        // A connection that breaks off doesn't end the wait.
        try (Socket broken = new Socket(local.getHost(), local.getPort())) {
            broken.setSoLinger(true, 0);
        }
        assertEquals(404, get(local.resolve("/favicon.ico")).getResponseCode());
        HttpURLConnection answer = get(local);
        assertEquals(302, answer.getResponseCode());
        assertEquals(link.toString(), answer.getHeaderField("Location"));
        Thread.sleep(200);
        assertThrows(IOException.class, () -> get(local).getResponseCode());
    }
}
