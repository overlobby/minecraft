package com.overlobby.mod.fabric;

import com.overlobby.mod.Mod;
import net.fabricmc.api.ModInitializer;

public final class FabricStart implements ModInitializer {
    @Override
    public void onInitialize() {
        Mod.start("fabric");
    }
}
