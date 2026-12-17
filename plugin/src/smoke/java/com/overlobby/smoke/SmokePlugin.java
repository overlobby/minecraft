package com.overlobby.smoke;

import com.overlobby.shared.Sharing;
import org.bukkit.plugin.java.JavaPlugin;

/** Enabled after the plugin and before the first tick, when that makes its core. */
public final class SmokePlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        Sharing.factory = FakeCore::new;
    }
}
