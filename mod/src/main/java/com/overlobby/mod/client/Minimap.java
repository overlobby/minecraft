package com.overlobby.mod.client;

import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.mod.SharedWorld;
import com.overlobby.shared.WorldFolders;
import com.overlobby.shared.Waypoints;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Brings the player's own waypoints in Xaero's Minimap along when a shared world changes hands
 * ({@link Waypoints} says why). Asked by name, as it may not be there. Its files are read off the game's
 * thread; they change only through the minimap itself, on the game's.
 */
final class Minimap {
    private static final String MODULES = "xaero.hud.minimap.BuiltInHudModules";
    private static final int EVERY_TICKS = 20;

    /** A map of the minimap, while a shared world is played on it. */
    private static final class Map {
        final String world;
        final Object map;
        final Path file;
        /** The minimap's folder for the same world the other way round. */
        final String other;
        // Below: only on the thread for files, but for "ready".
        Waypoints kept;
        FileTime read;
        /** It has what the last place had: from now on, what it has counts. */
        volatile boolean ready;
        volatile boolean failed;

        Map(String world, Object map, Path file, String other) {
            this.world = world;
            this.map = map;
            this.file = file;
            this.other = other;
        }
    }

    /** The world played now, and the minimap's folders for it: as it is played, and the other way. */
    private record Playing(String world, String folder, String other) {}

    private static boolean off;
    private static Map at;
    private static int ticks;

    private Minimap() {}

    /** On every tick of the game. */
    static void tick() {
        if (off || at == null && Ui.game().level == null || ticks++ % EVERY_TICKS != 0) return;
        try {
            Map next = now();
            Map was = at;
            if (was != null && (next == null || was.map != next.map || !was.world.equals(next.world) || !was.file.equals(next.file))) {
                // What was changed there last.
                look(was);
                was = null;
            }
            if (was == null) at = next;
            if (at != null) look(at);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            off("read", e);
        }
    }

    /** The map in use; null: no shared world, no minimap, or it doesn't know yet which map this is. */
    private static Map now() throws ReflectiveOperationException {
        if (Ui.game().level == null) return null;
        Playing p = playing();
        if (p == null) return null;
        Object worlds = worlds();
        Object map = worlds == null ? null : call(worlds, "getAutoWorld");
        if (map == null) return null;
        if (at != null && at.map == map && at.world.equals(p.world())) return at;
        Path file = (Path) call(io(), "getWorldFile", map);
        // Another folder than expected: one map for all servers (a setting of the minimap), or not this world's yet.
        Path folder = file.getParent().getParent();
        if (folder == null || !folder.getFileName().toString().equalsIgnoreCase(p.folder())) return null;
        return new Map(p.world(), map, file, p.other());
    }

    private static Playing playing() {
        IntegratedServer server = Ui.game().getSingleplayerServer();
        if (server != null) {
            if (!SharedWorld.hosts(server)) return null;
            String id = Local.worldsIfMade().status().world();
            if (id.isEmpty()) return null;
            String save = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
            String address = "";
            for (World w : Local.worldsIfMade().list()) if (w.id().equals(id)) address = w.address();
            return new Playing(id, Waypoints.folderOfSave(save), address.isEmpty() ? "" : Waypoints.folderOfAddress(address));
        }
        String address = Joined.address();
        World w = address.isEmpty() ? null : Local.worldsIfMade().memberAt(address);
        return w == null || !w.shared() ? null : new Playing(w.id(), Waypoints.folderOfAddress(address), "");
    }

    private static void look(Map m) {
        if (m.failed) return;
        Path saves = Ui.game().getLevelSource().getBaseDir();
        Local.files().execute(() -> {
            try {
                if (m.kept == null) {
                    arrive(m, saves);
                } else if (m.ready) {
                    FileTime time = Files.exists(m.file) ? Files.getLastModifiedTime(m.file) : null;
                    if (time == null || time.equals(m.read)) return;
                    try {
                        m.kept.stay(m.file, Waypoints.read(m.file));
                        m.read = time;
                    } catch (IOException e) {
                        // The minimap is writing it: the next look reads it.
                    }
                }
            } catch (IOException | RuntimeException e) {
                failed(m, e);
            }
        });
    }

    private static void arrive(Map m, Path saves) throws IOException {
        Waypoints kept = new Waypoints(saves, m.world);
        FileTime time = Files.exists(m.file) ? Files.getLastModifiedTime(m.file) : null;
        List<String> here = time == null ? List.of() : Waypoints.read(m.file);
        String other = m.other;
        if (other.isEmpty()) {
            String save = new WorldFolders(saves).folderOf(m.world);
            if (!save.isEmpty()) other = Waypoints.folderOfSave(save);
        }
        List<String> all = kept.arrive(m.file, here, other);
        m.kept = kept;
        if (all.size() == here.size() && new HashSet<>(all).equals(new HashSet<>(here))) {
            kept.stay(m.file, here);
            m.ready = true;
            return;
        }
        // As it was before we first changed it; the minimap reads only .txt.
        Path backup = m.file.resolveSibling(m.file.getFileName() + ".before-overlobby");
        if (!here.isEmpty() && !Files.exists(backup)) Files.copy(m.file, backup, StandardCopyOption.COPY_ATTRIBUTES);
        Ui.game().execute(() -> bring(m, time, all));
    }

    private static void bring(Map m, FileTime time, List<String> all) {
        // Left already: the next time it is played.
        if (at != m) return;
        try {
            // Changed since it was read, such as by a death: the next look starts anew.
            if (!Objects.equals(time, Files.exists(m.file) ? Files.getLastModifiedTime(m.file) : null)) {
                Local.files().execute(() -> m.kept = null);
                return;
            }
            Object io = io();
            fill(io, m.map, all);
            call(io, "saveWorld", m.map);
            m.ready = true;
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError e) {
            failed(m, e);
        }
    }

    private static void fill(Object io, Object map, List<String> lines) throws ReflectiveOperationException {
        for (Object set : (Iterable<?>) call(map, "getIterableWaypointSets")) {
            // Temporary ones are in no file.
            List<Object> temporary = new ArrayList<>();
            for (Object w : (Iterable<?>) call(set, "getWaypoints")) if ((boolean) call(w, "isTemporary")) temporary.add(w);
            call(set, "clear");
            for (Object w : temporary) call(set, "add", w);
        }
        for (String l : lines) {
            try {
                call(io, "checkWorldFileLine", l.split(":"), map);
            } catch (InvocationTargetException e) {
                // One it can't read is left out, as it does itself with a file.
            }
        }
    }

    /** The minimap's maps; null: no minimap, or it has not started for this world. */
    private static Object worlds() throws ReflectiveOperationException {
        Object session = session();
        return session == null ? null : call(session, "getWorldManager");
    }

    private static Object io() throws ReflectiveOperationException {
        return call(session(), "getWorldManagerIO");
    }

    private static Object session() throws ReflectiveOperationException {
        Object module;
        try {
            module = Class.forName(MODULES).getField("MINIMAP").get(null);
        } catch (ClassNotFoundException e) {
            off = true;
            return null;
        }
        return module == null ? null : call(module, "getCurrentSession");
    }

    /** The public method of this name that takes these. */
    private static Object call(Object on, String name, Object... with) throws ReflectiveOperationException {
        for (var m : on.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != with.length) continue;
            boolean fits = true;
            for (int i = 0; i < with.length; i++) fits &= m.getParameterTypes()[i].isInstance(with[i]);
            if (fits) return m.invoke(on, with);
        }
        throw new NoSuchMethodException(name);
    }

    private static void failed(Map m, Throwable e) {
        m.failed = true;
        warn("brought", e);
    }

    private static void off(String what, Throwable e) {
        off = true;
        warn(what, e);
    }

    private static void warn(String what, Throwable e) {
        Throwable why = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
        Mod.LOG.warn("The minimap's waypoints could not be {} ({}).", what, why.getClass().getSimpleName());
    }
}
