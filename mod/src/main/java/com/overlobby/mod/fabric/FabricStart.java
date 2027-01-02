package com.overlobby.mod.fabric;

import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import com.overlobby.shared.ModFiles;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModEnvironment;
import net.fabricmc.loader.api.metadata.ModOrigin;

public final class FabricStart implements ModInitializer {
    @Override
    public void onInitialize() {
        Mod.start("fabric");
        Local.loader(() -> mods(false), () -> mods(true), () -> FabricLoader.getInstance().getModContainer("fabricloader")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown"));
    }

    /**
     * Mods in a file of their own. One inside another comes with that one's file. Fabric says which
     * run only on the player's side: those are left out, unless {@code players}.
     */
    private static List<ModFiles.Found> mods(boolean players) {
        List<ModFiles.Found> out = new ArrayList<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            var meta = mod.getMetadata();
            if (!players && meta.getEnvironment() == ModEnvironment.CLIENT || "builtin".equals(meta.getType())) continue;
            Path file = null;
            if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH && mod.getOrigin().getPaths().size() == 1) {
                file = mod.getOrigin().getPaths().get(0);
            }
            out.add(new ModFiles.Found(meta.getId(), meta.getName(), meta.getVersion().getFriendlyString(), file));
        }
        return out;
    }
}
