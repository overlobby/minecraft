package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Where everything is, and whom to trust. Tests change it with {@code overlobby.test.*} system
 * properties: {@code api} (address), {@code poplist} (file), {@code poplistUrl} (where to ask while
 * no location can be reached), {@code poplistKeys} (base64, with commas), {@code trust} (PEM file of
 * further roots), {@code udpPort}, {@code modrinth} (in place of both of its hosts). They count only where the
 * file {@link #MARKER} is on the class path. The build fails if a shipped jar holds it, so a released
 * mod can be pointed elsewhere only by someone who can add a jar to the game, and who could then
 * replace this class as well.
 */
record Settings(URI api, byte[] list, URI listElsewhere, List<byte[]> listKeys, SSLContext tls, int udpPort, boolean test,
        URI modrinthApi, String modrinthFiles) {
    private static final String MARKER = "overlobby-test.marker";
    private static final String PREFIX = "overlobby.test.";
    private static final int UDP_PORT = 7844;
    /** Old jars ask it for years: it must stay where it is. */
    private static final String LIST_ELSEWHERE = "https://dl.overlobby.com/poplist.signed";
    /** Asked only when a person presses the button to match a world's mods (PROTOCOL 13.7). */
    private static final String MODRINTH = "https://api.modrinth.com";
    private static final String MODRINTH_FILES = "https://cdn.modrinth.com/";

    static Settings load(Overlobby.Log log) throws IOException, GeneralSecurityException {
        String api = property("api");
        String list = property("poplist");
        String listUrl = property("poplistUrl");
        String keys = property("poplistKeys");
        String trust = property("trust");
        String udp = property("udpPort");
        String modrinth = property("modrinth");
        boolean test = api != null || list != null || listUrl != null || keys != null || trust != null || udp != null || modrinth != null;
        if (test) log.warn("Test settings (" + PREFIX + "*) are in use. This is not the real Overlobby.");
        return new Settings(
                URI.create(api != null ? api : "https://api.overlobby.com/agent/v1/mod"),
                list != null ? Files.readAllBytes(Path.of(list)) : bundledList(),
                URI.create(listUrl != null ? listUrl : LIST_ELSEWHERE),
                keys != null
                        ? Arrays.stream(keys.split(",")).map(k -> Base64.getDecoder().decode(k.strip())).toList()
                        : PopList.TRUSTED,
                tls(trust),
                udp != null ? Integer.parseInt(udp) : UDP_PORT,
                test,
                URI.create(modrinth != null ? modrinth : MODRINTH),
                modrinth != null ? modrinth + "/files/" : MODRINTH_FILES);
    }

    private static String property(String name) {
        if (Settings.class.getClassLoader().getResource(MARKER) == null) return null;
        String v = System.getProperty(PREFIX + name);
        return v == null || v.isBlank() ? null : v;
    }

    static byte[] bundledList() throws IOException {
        try (InputStream in = Overlobby.class.getResourceAsStream("poplist.signed")) {
            if (in == null) throw new IOException("the list of locations is missing from the jar");
            return in.readAllBytes();
        }
    }

    /** A context of our own: other mods may have changed the program's default one. */
    private static SSLContext tls(String extraRoots) throws IOException, GeneralSecurityException {
        TrustManager[] trust = managers(null);
        if (extraRoots != null) {
            KeyStore all = KeyStore.getInstance(KeyStore.getDefaultType());
            all.load(null, null);
            List<Certificate> roots = new ArrayList<>();
            for (TrustManager t : trust) {
                if (t instanceof X509TrustManager x) for (X509Certificate c : x.getAcceptedIssuers()) roots.add(c);
            }
            try (InputStream in = Files.newInputStream(Path.of(extraRoots))) {
                roots.addAll(CertificateFactory.getInstance("X.509").generateCertificates(in));
            }
            for (int i = 0; i < roots.size(); i++) all.setCertificateEntry("root" + i, roots.get(i));
            trust = managers(all);
        }
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(null, trust, null);
        // One per machine is enough to make the next player's connection quicker.
        c.getClientSessionContext().setSessionCacheSize(16);
        return c;
    }

    private static TrustManager[] managers(KeyStore roots) throws GeneralSecurityException {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(roots);
        return f.getTrustManagers();
    }

    @Override
    public String toString() {
        return "Settings";
    }
}
