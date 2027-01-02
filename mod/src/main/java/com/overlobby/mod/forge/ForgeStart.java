package com.overlobby.mod.forge;

import com.overlobby.mod.LoaderMods;
import com.overlobby.mod.Local;
import com.overlobby.mod.Mod;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.network.NetworkConstants;

@net.minecraftforge.fml.common.Mod("overlobby")
public final class ForgeStart {
    public ForgeStart() {
        // Friends don't have this mod, and that is fine.
        ModLoadingContext.get().registerExtensionPoint(
                IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(
                        () -> NetworkConstants.IGNORESERVERONLY, (version, fromServer) -> true));
        Mod.start("forge");
        Local.loader(() -> LoaderMods.of("net.minecraftforge.fml.ModList"), () -> LoaderMods.of("net.minecraftforge.fml.ModList"), () -> LoaderMods.version(
                "net.minecraftforge.versions.forge.ForgeVersion getVersion"));
    }
}
