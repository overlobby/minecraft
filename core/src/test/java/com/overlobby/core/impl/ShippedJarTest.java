package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.overlobby.core.Overlobby;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The jar as it is shipped, without anything of the tests around it. */
class ShippedJarTest {
    private static final List<String> NAMES = List.of("api", "poplist", "poplistKeys", "trust", "udpPort");

    @Test
    void testSettingsDoNotExistThere() throws Exception {
        URL jar = Path.of(System.getProperty("shippedJar")).toUri().toURL();
        // None of these can even be read, so using one would fail.
        for (String n : NAMES) System.setProperty("overlobby.test." + n, "http://127.0.0.1/nonsense");
        try (URLClassLoader shipped = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader())) {
            assertNull(shipped.getResource("overlobby-test.marker"));
            Class<?> settings = shipped.loadClass(Settings.class.getName());
            Class<?> log = shipped.loadClass(Overlobby.Log.class.getName());
            Method load = settings.getDeclaredMethod("load", log);
            load.setAccessible(true);
            Object s = load.invoke(null, Proxy.newProxyInstance(shipped, new Class<?>[] {log}, (p, m, a) -> {
                throw new AssertionError("it says " + a[0]);
            }));
            assertEquals(URI.create("https://api.overlobby.com/agent/v1/mod"), get(s, "api"));
            assertEquals(false, get(s, "test"));
            assertEquals(7844, get(s, "udpPort"));
        } finally {
            for (String n : NAMES) System.clearProperty("overlobby.test." + n);
        }
        assertNotNull(Settings.class.getClassLoader().getResource("overlobby-test.marker"), "but in tests");
    }

    private static Object get(Object record, String name) throws Exception {
        Method m = record.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(record);
    }
}
