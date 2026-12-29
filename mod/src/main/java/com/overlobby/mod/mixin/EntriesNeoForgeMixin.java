package com.overlobby.mod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
//? if >=1.21 {
import com.overlobby.mod.HostOnly;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
//?}

/** What NeoForge tells a friend of the host's mods, without what is the host's alone. */
@Pseudo
@Mixin(targets = "net.neoforged.neoforge.network.configuration.SyncRegistries", remap = false)
abstract class EntriesNeoForgeMixin {
    //? if >=1.21 {
    @ModifyVariable(method = "run", at = @At("HEAD"), argsOnly = true, require = 0)
    private Consumer<Object> overlobby$neoForgeEntries(Consumer<Object> sender) {
        return HostOnly.neoForge(sender);
    }
    //?}
}
