package com.overlobby.mod.neoforge;

import com.overlobby.mod.LoaderMods;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;

@net.neoforged.fml.common.Mod("overlobby")
public final class NeoForgeStart {
    public NeoForgeStart() {
        Mod.start("neoforge");
        Local.loader(() -> LoaderMods.of("net.neoforged.fml.ModList"), () -> LoaderMods.of("net.neoforged.fml.ModList"), () -> LoaderMods.version(
                "net.neoforged.fml.loading.FMLLoader versionInfo neoForgeVersion",
                "net.neoforged.fml.loading.FMLLoader getCurrent getVersionInfo neoForgeVersion"));
    }
}
