package com.overlobby.smoke;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** Waypoints of the world on screen in Xaero's Minimap, through its own classes, saved as its own screens save them. */
final class Pins {
    private Pins() {}

    /** Empty: lists them. {@code add NAME DX DZ [temporary]}, from where the player is; {@code delete NAME}; {@code face NAME}; {@code file}. */
    static String command(String line) {
        String[] words = line.split(" ");
        LocalPlayer me = Minecraft.getInstance().player;
        if (me == null) return "no world";
        try {
            Object module;
            try {
                module = Class.forName("xaero.hud.minimap.BuiltInHudModules").getField("MINIMAP").get(null);
            } catch (ClassNotFoundException e) {
                return "no minimap";
            }
            Object session = call(module, "getCurrentSession");
            Object world = session == null ? null : call(call(session, "getWorldManager"), "getCurrentWorld");
            if (world == null) return "no map yet";
            Object io = call(session, "getWorldManagerIO");
            switch (words[0]) {
                case "" -> {
                    List<String> all = new ArrayList<>();
                    for (Object set : (Iterable<?>) call(world, "getIterableWaypointSets")) {
                        for (Object pin : (Iterable<?>) call(set, "getWaypoints")) {
                            all.add(call(pin, "getName") + "@" + call(pin, "getX") + "," + call(pin, "getY") + "," + call(pin, "getZ"));
                        }
                    }
                    return "pins " + String.join(" ", all);
                }
                case "add" -> {
                    var at = me.blockPosition();
                    Object pin = Class.forName("xaero.common.minimap.waypoints.Waypoint")
                            .getConstructor(int.class, int.class, int.class, String.class, String.class, int.class, int.class, boolean.class)
                            .newInstance(at.getX() + Integer.parseInt(words[2]), at.getY() + 2, at.getZ() + Integer.parseInt(words[3]),
                                    words[1], words[1].substring(0, 1), 3, 0, words.length > 4);
                    call(call(world, "getCurrentWaypointSet"), "add", pin);
                    call(io, "saveWorld", world);
                }
                case "delete" -> {
                    call(call(world, "getCurrentWaypointSet"), "remove", named(world, words[1]));
                    call(io, "saveWorld", world);
                }
                case "face" -> {
                    Object pin = named(world, words[1]);
                    double x = (int) call(pin, "getX") + 0.5 - me.getX();
                    double y = (int) call(pin, "getY") + 0.5 - me.getEyeY();
                    double z = (int) call(pin, "getZ") + 0.5 - me.getZ();
                    me.setYRot((float) Math.toDegrees(Math.atan2(-x, z)));
                    me.setXRot((float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z))));
                }
                case "file" -> {
                    return String.valueOf(call(io, "getWorldFile", world));
                }
                default -> {
                    return "unknown";
                }
            }
            return "ok";
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "error " + e + " " + e.getCause();
        }
    }

    private static Object named(Object world, String name) throws ReflectiveOperationException {
        for (Object pin : (Iterable<?>) call(call(world, "getCurrentWaypointSet"), "getWaypoints")) {
            if (name.equals(call(pin, "getName"))) return pin;
        }
        throw new IllegalArgumentException("no pin " + name);
    }

    private static Object call(Object on, String name, Object... with) throws ReflectiveOperationException {
        for (Method m : on.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != with.length) continue;
            if (with.length == 0 || m.getParameterTypes()[0].isInstance(with[0])) return m.invoke(on, with);
        }
        throw new NoSuchMethodException(name);
    }
}
