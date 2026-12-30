package com.overlobby.mod.mixin;

import com.overlobby.core.Overlobby.Stage;
import com.overlobby.mod.Gate;
import com.overlobby.mod.Left;
import com.overlobby.shared.Tries.Why;
import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerHandshakePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.20.2 {
import net.minecraft.network.protocol.handshake.ClientIntent;
//?} else {
/*import net.minecraft.network.ConnectionProtocol;
*///?}

/** Somebody with another version of Minecraft, or on Forge without its mods, is sent away at once. */
@Mixin(ServerHandshakePacketListenerImpl.class)
abstract class HandshakeMixin {
    @Shadow @Final private MinecraftServer server;
    @Shadow @Final private Connection connection;

    /** Afterwards, as another mod may let other versions in. */
    @Inject(method = "handleIntention", at = @At("RETURN"), require = 0)
    private void overlobby$intention(ClientIntentionPacket packet, CallbackInfo info) {
        //? if >=1.20.2 {
        boolean joins = packet.intention() == ClientIntent.LOGIN;
        int version = packet.protocolVersion();
        //?} else {
        /*boolean joins = packet.getIntention() == ConnectionProtocol.LOGIN;
        int version = packet.getProtocolVersion();
        *///?}
        if (!joins || connection.isConnected()) return;
        boolean same = version == SharedConstants.getProtocolVersion();
        Gate.failed(server, connection, null, same ? Why.MODS : Why.VERSION);
        // Minecraft names another text for an older game: one name is enough here.
        Left.tell(server, connection, Stage.HANDSHAKE, same ? "" : "multiplayer.disconnect.incompatible");
    }
}
