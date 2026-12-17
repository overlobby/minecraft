package com.overlobby.plugin;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.bukkit.Server;

/**
 * Tells the server where a player really comes from, before it looks. It has no call for that, so
 * this finds what it needs by type: names differ between versions, and Spigot changes them.
 */
final class Addresses {
    private static final String NAME = "overlobby";

    private final Object game;
    private final Function<InetSocketAddress, Optional<InetSocketAddress>> player;
    private final List<Channel> doors = new ArrayList<>();
    /** Where the server keeps its list of open ports. The list itself may be replaced by another plugin. */
    private final List<Place> places = new ArrayList<>();

    private record Place(Object part, Field field) {}

    /** @param player who is behind a connection from this address of this computer, if it is ours */
    Addresses(Server server, Function<InetSocketAddress, Optional<InetSocketAddress>> player) throws ReflectiveOperationException {
        this.player = player;
        game = server.getClass().getMethod("getServer").invoke(server);
        for (Object part : values(game)) {
            if (part == null || !part.getClass().getName().startsWith("net.minecraft.server.network.")) continue;
            for (Field field : fields(part)) {
                if (!listening(field.get(part)).isEmpty()) places.add(new Place(part, field));
            }
        }
        look();
        if (doors.isEmpty()) throw new NoSuchFieldException("the server's port");
    }

    /**
     * Geyser adds a door of its own for its players, and a new one when it is reloaded. Cheap enough
     * for every tick, so that nobody gets through one before we see it.
     */
    void look() throws IllegalAccessException {
        doors.removeIf(door -> !door.isOpen());
        for (Place place : places) {
            for (ChannelFuture listening : listening(place.field.get(place.part))) {
                Channel door = listening.channel();
                if (doors.contains(door)) continue;
                door.pipeline().addFirst(NAME, new Arrivals(player));
                doors.add(door);
            }
        }
    }

    void close() {
        for (Channel door : doors) {
            if (door.pipeline().get(NAME) != null) door.pipeline().remove(NAME);
        }
        doors.clear();
    }

    /** The open ports in what may be the list of them. */
    private static List<ChannelFuture> listening(Object value) {
        List<ChannelFuture> found = new ArrayList<>(2);
        if (value instanceof List<?> list) {
            synchronized (list) {
                for (Object one : list) if (one instanceof ChannelFuture future) found.add(future);
            }
        }
        return found;
    }

    private static List<Object> values(Object of) throws IllegalAccessException {
        List<Object> values = new ArrayList<>();
        for (Field field : fields(of)) values.add(field.get(of));
        return values;
    }

    private static List<Field> fields(Object of) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> type = of.getClass(); type != null && type.getName().startsWith("net.minecraft."); type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields;
    }

    /** Sees each new connection before the game does. */
    @ChannelHandler.Sharable
    private static final class Arrivals extends ChannelInboundHandlerAdapter {
        private final Function<InetSocketAddress, Optional<InetSocketAddress>> player;

        Arrivals(Function<InetSocketAddress, Optional<InetSocketAddress>> player) {
            this.player = player;
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (message instanceof Channel arrived
                    && arrived.remoteAddress() instanceof InetSocketAddress from
                    && from.getAddress().isLoopbackAddress()) {
                player.apply(from).ifPresent(real -> arrived.pipeline().addFirst(NAME, new Arrival(real)));
            }
            context.fireChannelRead(message);
        }
    }

    private static final class Arrival extends ChannelInboundHandlerAdapter {
        private final InetSocketAddress real;

        Arrival(InetSocketAddress real) {
            this.real = real;
        }

        @Override
        public void channelActive(ChannelHandlerContext context) throws Exception {
            // The game notes the address it sees here. Nothing was read yet.
            context.fireChannelActive();
            SocketAddress seen = context.channel().remoteAddress();
            Object connection = context.pipeline().get("packet_handler");
            if (connection != null) {
                for (Class<?> type = connection.getClass(); type != Object.class; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (field.getType() != SocketAddress.class || Modifier.isStatic(field.getModifiers())) continue;
                        field.setAccessible(true);
                        if (seen.equals(field.get(connection))) field.set(connection, real);
                    }
                }
            }
            context.pipeline().remove(this);
        }
    }
}
