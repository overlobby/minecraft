package com.overlobby.mod;

import com.overlobby.shared.ModFiles;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The mods of Forge and NeoForge, asked by name: their classes differ between versions more than
 * what we ask of them. Neither says reliably which mods run only on the player's side, so all are
 * listed, and the check against a world leaves out those we know.
 */
public final class LoaderMods {
    private LoaderMods() {}

    /** @param modList {@code net.minecraftforge.fml.ModList} or {@code net.neoforged.fml.ModList} */
    public static List<ModFiles.Found> of(String modList) {
        List<?> infos;
        try {
            Object list = Class.forName(modList).getMethod("get").invoke(null);
            infos = (List<?>) list.getClass().getMethod("getMods").invoke(list);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Mod.LOG.warn("The loader didn't say which mods run ({}).", e.getClass().getSimpleName());
            return List.of();
        }
        List<ModFiles.Found> out = new ArrayList<>();
        for (Object info : infos) {
            // One mod the loader can't describe leaves out that one, not the others.
            try {
                out.add(found(info));
            } catch (ReflectiveOperationException | RuntimeException e) {
                Mod.LOG.warn("The loader didn't describe a mod ({}).", e.getClass().getSimpleName());
            }
        }
        return out;
    }

    private static ModFiles.Found found(Object info) throws ReflectiveOperationException {
        String id = String.valueOf(call(info, "getModId"));
        String name = String.valueOf(call(info, "getDisplayName"));
        String version = String.valueOf(call(info, "getVersion"));
        Object file = call(call(info, "getOwningFile"), "getFile");
        Object path = call(file, "getFilePath");
        return new ModFiles.Found(id, name, version, path instanceof Path p ? p : null);
    }

    /**
     * The first of these that answers, such as {@code FMLLoader.versionInfo().neoForgeVersion()}: a class,
     * a static method of it, then methods of what each returns.
     */
    public static String version(String... chains) {
        for (String chain : chains) {
            try {
                String[] parts = chain.split(" ");
                Object at = Class.forName(parts[0]).getMethod(parts[1]).invoke(null);
                for (int i = 2; i < parts.length && at != null; i++) at = at.getClass().getMethod(parts[i]).invoke(at);
                if (at != null) return at.toString();
            } catch (ReflectiveOperationException | RuntimeException e) {
                // The next one.
            }
        }
        return "unknown";
    }

    private static Object call(Object on, String method) throws ReflectiveOperationException {
        if (on == null) return null;
        Method m = on.getClass().getMethod(method);
        m.setAccessible(true);
        return m.invoke(on);
    }
}
