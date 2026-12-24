package com.overlobby.mod.mixin.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The connection the game looks after until it is in a world. */
@Mixin(Minecraft.class)
public interface MinecraftAccess {
    @Accessor("pendingConnection")
    void overlobby$pending(Connection connection);
}
