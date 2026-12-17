package com.overlobby.shared;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.function.Function;

/**
 * Floodgate lets Geyser's players on a server that checks accounts, and tells the server their
 * address as Geyser saw it: one of this computer. This tells Floodgate the real one first. Without
 * its classes, as most servers don't have it.
 */
final class Floodgate {
    private static final String API = "org.geysermc.floodgate.api.";

    private Floodgate() {}

    /**
     * @param player who is behind an address of this computer, if it is ours
     * @return undoes it, or null if there is no Floodgate, or not yet
     */
    static Runnable tell(Function<InetSocketAddress, Optional<InetSocketAddress>> player) {
        try {
            Object handlers = Class.forName(API + "InstanceHolder").getMethod("getHandshakeHandlers").invoke(null);
            if (handlers == null) return null;
            Class<?> handler = Class.forName(API + "handshake.HandshakeHandler");
            Class<?> data = Class.forName(API + "handshake.HandshakeData");
            Method ip = data.getMethod("getIp");
            Method setIp = data.getMethod("setIp", String.class);
            Object ours = Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[] {handler}, (self, method, given) -> switch (method.getName()) {
                case "handle" -> {
                    Optional<String> real = real((String) ip.invoke(given[0]), player);
                    if (real.isPresent()) setIp.invoke(given[0], real.get());
                    yield null;
                }
                case "equals" -> self == given[0];
                case "hashCode" -> System.identityHashCode(self);
                default -> "Overlobby";
            });
            Class<?> all = Class.forName(API + "handshake.HandshakeHandlers");
            Object id = all.getMethod("addHandshakeHandler", handler).invoke(handlers, ours);
            Method remove = all.getMethod("removeHandshakeHandler", int.class);
            return () -> {
                try {
                    remove.invoke(handlers, id);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // Floodgate went first.
                }
            };
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return null;
        }
    }

    private static Optional<String> real(String seen, Function<InetSocketAddress, Optional<InetSocketAddress>> player) throws UnknownHostException {
        // Only written-out addresses: no name is ever looked up.
        if (seen == null || !seen.startsWith("127.")) return Optional.empty();
        return player.apply(new InetSocketAddress(InetAddress.getByName(seen), 0)).map(p -> p.getAddress().getHostAddress());
    }
}
