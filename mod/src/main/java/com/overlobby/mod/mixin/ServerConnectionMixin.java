package com.overlobby.mod.mixin;

import com.overlobby.mod.Channel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
//? if >=1.20.2 {
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
//?} else {
/*import net.minecraft.server.network.ServerGamePacketListenerImpl;
*///?}

/**
 * A player's connection, below the listener's own {@code send}: see {@link Channel}. If this is kept
 * out, the listener is no {@link Channel.Wire}, and the host sends nothing on our channel.
 */
//? if >=1.20.2 {
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ServerConnectionMixin implements Channel.Wire {
    @Shadow @Final protected Connection connection;
//?} elif >=1.20 {
/*@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerConnectionMixin implements Channel.Wire {
    @Shadow @Final private Connection connection;
*///?} else {
/*@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerConnectionMixin implements Channel.Wire {
    @Shadow @Final public Connection connection;
*///?}

    @Override
    public Connection overlobby$wire() {
        return connection;
    }
}
