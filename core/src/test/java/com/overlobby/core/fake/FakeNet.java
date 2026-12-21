package com.overlobby.core.fake;

import com.overlobby.core.Overlobby;
import java.io.ByteArrayOutputStream;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/** Some locations, an API and a signed list of them, with the test settings that lead there. */
public final class FakeNet implements AutoCloseable {
    private static final List<String> PROPERTIES = List.of("api", "poplist", "poplistUrl", "poplistKeys", "trust", "udpPort", "modrinth");

    public final FakeApi api;
    public final List<FakePop> pops = new ArrayList<>();
    public final Path folder;
    public final KeyPair listKey;
    public final List<String> log = new CopyOnWriteArrayList<>();
    private final List<Overlobby> cores = new ArrayList<>();

    /** @param sites one location each; empty: without a site */
    public FakeNet(Path folder, String... sites) throws Exception {
        this.folder = folder;
        api = new FakeApi(Certs.localhost());
        int port;
        try (DatagramSocket s = new DatagramSocket()) {
            port = s.getLocalPort();
        }
        for (int i = 0; i < sites.length; i++) pops.add(new FakePop(i + 1, "Place " + (i + 1), sites[i], port, Certs.localhost()));
        listKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path list = folder.resolve("test-list");
        Files.write(list, signedList(5, pops));
        set("api", api.url());
        set("poplist", list.toString());
        set("poplistUrl", api.url().replace("/agent/v1/mod", "/poplist.signed"));
        set("poplistKeys", key(listKey));
        set("trust", Certs.root().toString());
        set("udpPort", "" + port);
    }

    private static void set(String name, String value) {
        System.setProperty("overlobby.test." + name, value);
    }

    public static String key(KeyPair k) {
        byte[] der = k.getPublic().getEncoded();
        return Base64.getEncoder().encodeToString(Arrays.copyOfRange(der, der.length - 32, der.length));
    }

    /** The extension bytes of the lists made from now on (PROTOCOL 8). */
    public volatile byte[] extensions = new byte[0];

    /** Tag 1: where the gate and storage are, and the gate's keys. */
    public static byte[] worldsTag(String gate, String storage, byte[]... keys) {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        for (String s : List.of(gate, storage)) {
            v.write(s.length());
            v.writeBytes(s.getBytes(StandardCharsets.UTF_8));
        }
        v.write(keys.length);
        for (byte[] k : keys) v.writeBytes(k);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(1);
        b.write(v.size() >> 8);
        b.write(v.size());
        b.writeBytes(v.toByteArray());
        return b.toByteArray();
    }

    /** A list as the operator signs it. */
    public byte[] signedList(long serial, List<FakePop> pops) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes("GSPL".getBytes(StandardCharsets.US_ASCII));
        b.write(1);
        byte[] ext = extensions;
        b.writeBytes(ByteBuffer.allocate(18).putLong(serial).putLong(1).putShort((short) ext.length).array());
        b.writeBytes(ext);
        b.writeBytes(ByteBuffer.allocate(2).putShort((short) pops.size()).array());
        for (FakePop p : pops) {
            ByteArrayOutputStream r = new ByteArrayOutputStream();
            r.write(p.id >> 8);
            r.write(p.id);
            r.write(1);
            byte[] key = new byte[32];
            key[0] = (byte) p.id;
            r.writeBytes(key);
            for (String s : List.of(p.name, "Here", "localhost:" + p.server.getLocalPort())) {
                r.write(s.length());
                r.writeBytes(s.getBytes(StandardCharsets.UTF_8));
            }
            r.write(1);
            r.writeBytes(p.udpAddr.getAddress());
            r.write(0);
            r.write(0);
            if (!p.site.isEmpty()) {
                r.write(p.site.length());
                r.writeBytes(p.site.getBytes(StandardCharsets.UTF_8));
            }
            b.write(r.size() >> 8);
            b.write(r.size());
            b.writeBytes(r.toByteArray());
        }
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(listKey.getPrivate());
        s.update("overlobby-poplist-v1\n".getBytes(StandardCharsets.US_ASCII));
        s.update(b.toByteArray());
        b.writeBytes(s.sign());
        return b.toByteArray();
    }

    public Overlobby.Kind kind = Overlobby.Kind.WORLD;

    public Overlobby core() {
        return core(folder.resolve("home"));
    }

    public Overlobby core(Path home) {
        Overlobby o = Overlobby.create(new Overlobby.Setup(kind, home, "1.2.0", "26.4", "fabric", new Overlobby.Log() {
            @Override
            public void info(String m) {
                log.add(m);
            }

            @Override
            public void warn(String m) {
                log.add("! " + m);
            }
        }));
        cores.add(o);
        return o;
    }

    /** The folder of somebody who shared before. */
    public void sharedBefore() {
        api.status = "guest";
        api.address = "cozy-otter-4821.example.net";
        api.guestUntil = System.currentTimeMillis() / 1000 + 86_400;
    }

    public static Overlobby.State await(Overlobby o, int seconds, String what, Predicate<Overlobby.State> p) throws InterruptedException {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < end) {
            Overlobby.State s = o.state();
            if (p.test(s)) return s;
            Thread.sleep(5);
        }
        throw new AssertionError("never " + what + ": " + o.state());
    }

    public static void until(int seconds, String what, java.util.concurrent.Callable<Boolean> p) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (!p.call()) {
            if (System.nanoTime() > end) throw new AssertionError("never " + what);
            Thread.sleep(5);
        }
    }

    @Override
    public void close() {
        cores.forEach(Overlobby::close);
        pops.forEach(FakePop::close);
        api.close();
        PROPERTIES.forEach(p -> System.clearProperty("overlobby.test." + p));
    }
}
