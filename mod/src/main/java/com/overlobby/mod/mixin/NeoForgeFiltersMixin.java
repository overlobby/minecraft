package com.overlobby.mod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
//? if >=26.4 {
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}

/**
 * NeoForge puts its filters on a player's connection from two threads at once, and drops the player when
 * they meet ("Network Protocol Error"). One at a time, so that friends get in.
 */
//? if >=26.4 {
@Pseudo
@Mixin(targets = "net.neoforged.neoforge.network.filters.NetworkFilters", remap = false)
abstract class NeoForgeFiltersMixin {
    /** Set while this thread runs the real method. */
    @Unique private static final ThreadLocal<Boolean> overlobby$ours = ThreadLocal.withInitial(() -> false);

    @Shadow
    public static void injectIfNecessary(Connection connection) {}

    @Inject(method = "injectIfNecessary", at = @At("HEAD"), cancellable = true, require = 0)
    private static void overlobby$filters(Connection connection, CallbackInfo info) {
        if (overlobby$ours.get()) return;
        info.cancel();
        synchronized (connection) {
            overlobby$ours.set(true);
            try {
                injectIfNecessary(connection);
            } finally {
                overlobby$ours.set(false);
            }
        }
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.neoforged.neoforge.network.filters.NetworkFilters")
abstract class NeoForgeFiltersMixin {}
*///?}
