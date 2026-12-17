package com.overlobby.smoke;

public final class FabricSmoke implements net.fabricmc.api.ModInitializer {
    @Override
    public void onInitialize() {
        Smoke.start();
    }
}
