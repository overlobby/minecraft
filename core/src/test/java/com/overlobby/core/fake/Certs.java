package com.overlobby.core.fake;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** A certificate authority of our own and what it signed, made once per build with the JDK's keytool. */
public final class Certs {
    private static final Path DIR = Path.of("build", "test-certs");
    private static final char[] PASSWORD = "changeit".toCharArray();

    private Certs() {}

    /** The root to trust, as a PEM file. */
    public static synchronized Path root() throws Exception {
        return alone(Certs::makeRoot);
    }

    private static Path makeRoot() throws Exception {
        Path pem = DIR.resolve("ca.pem");
        if (Files.exists(pem)) return pem;
        keytool("-genkeypair", "-alias", "k", "-keystore", store("ca"), "-dname", "CN=Test CA", "-keyalg", "EC", "-ext", "bc:c", "-validity", "3650");
        keytool("-exportcert", "-rfc", "-alias", "k", "-keystore", store("ca"), "-file", pem.toString());
        return pem;
    }

    /** For this host name, valid from {@code start} days from now. */
    public static synchronized SSLContext server(String name, String host, int start, int days) throws Exception {
        return alone(() -> make(name, host, start, days));
    }

    private static SSLContext make(String name, String host, int start, int days) throws Exception {
        Path p12 = Path.of(store(name));
        if (!Files.exists(p12)) {
            makeRoot();
            String csr = DIR.resolve(name + ".csr").toString();
            String crt = DIR.resolve(name + ".crt").toString();
            keytool("-genkeypair", "-alias", "k", "-keystore", store(name), "-dname", "CN=" + host, "-keyalg", "EC");
            keytool("-certreq", "-alias", "k", "-keystore", store(name), "-file", csr);
            keytool("-gencert", "-alias", "k", "-keystore", store("ca"), "-infile", csr, "-outfile", crt, "-rfc",
                    "-ext", "san=dns:" + host, "-startdate", (start < 0 ? "" : "+") + start + "d", "-validity", "" + days);
            keytool("-importcert", "-noprompt", "-alias", "ca", "-keystore", store(name), "-file", makeRoot().toString());
            keytool("-importcert", "-noprompt", "-alias", "k", "-keystore", store(name), "-file", crt);
        }
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(p12)) {
            ks.load(in, PASSWORD);
        }
        KeyManagerFactory f = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        f.init(ks, PASSWORD);
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(f.getKeyManagers(), null, null);
        return c;
    }

    public static SSLContext localhost() throws Exception {
        return server("localhost", "localhost", -1, 3650);
    }

    private static String store(String name) {
        return DIR.resolve(name + ".p12").toString();
    }

    /** Tests run in two programs at once. */
    private static <T> T alone(Callable<T> task) throws Exception {
        Files.createDirectories(DIR);
        try (FileChannel c = FileChannel.open(DIR.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            c.lock();
            return task.call();
        }
    }

    private static void keytool(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        cmd.addAll(List.of(args));
        cmd.addAll(List.of("-storepass", new String(PASSWORD), "-storetype", "PKCS12"));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IOException("keytool: " + out);
    }
}
