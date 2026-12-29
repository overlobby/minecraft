package com.overlobby.mod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
//? if >=1.21 {
import com.overlobby.mod.HostOnly;
import java.util.Map;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?}

/** What Fabric's API tells a friend of the host's mods, without what is the host's alone. */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.registry.sync.RegistrySyncManager", remap = false)
abstract class EntriesFabricMixin {
    //? if >=1.21 {
    @Inject(method = "createAndPopulateRegistryMap", at = @At("RETURN"), cancellable = true, require = 0)
    private static void overlobby$fabricEntries(CallbackInfoReturnable<Map<Object, Map<?, Integer>>> info) {
        Map<Object, Map<?, Integer>> all = info.getReturnValue();
        HostOnly.fabric(all);
        // Fabric's word for nothing to tell.
        if (all != null && all.isEmpty()) info.setReturnValue(null);
    }
    //?}
}
