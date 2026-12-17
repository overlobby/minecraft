package com.overlobby.mod.mixin;

import com.overlobby.mod.Game;
import com.overlobby.mod.Gate;
import com.overlobby.shared.Words;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.status.ClientboundStatusResponsePacket;
import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.server.network.ServerStatusPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Anyone can ask for the server list answer, so it leaves out who plays, the world and its picture. */
@Mixin(ServerStatusPacketListenerImpl.class)
abstract class StatusMixin {
    @Shadow @Final private Connection connection;

    /** The packet, not how it is made: some loaders make it in another way. */
    @ModifyArg(
            method = "handleStatusRequest",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;)V"),
            require = 0)
    private Packet<?> overlobby$status(Packet<?> packet) {
        if (!(packet instanceof ClientboundStatusResponsePacket answer) || !Gate.hidesDetails(connection)) return packet;
        //? if >=1.19.4 {
        return new ClientboundStatusResponsePacket(overlobby$without(answer.status()));
        //?} else {
        /*return new ClientboundStatusResponsePacket(overlobby$without(answer.getStatus()));
        *///?}
    }

    @Unique
    private static ServerStatus overlobby$without(ServerStatus status) {
        //? if >=26.4 {
        return new ServerStatus(
                Game.text(Words.get("join.motd")),
                status.players().map(players -> new ServerStatus.Players(players.max(), players.online(), List.of())),
                status.version(),
                Optional.empty(),
                status.enforcesSecureChat(),
                Optional.empty());
        //?} elif forge && >=1.19.4 {
        /*return new ServerStatus(
                Game.text(Words.get("join.motd")),
                status.players().map(players -> new ServerStatus.Players(players.max(), players.online(), List.of())),
                status.version(),
                Optional.empty(),
                status.enforcesSecureChat(),
                status.forgeData());
        *///?} elif >=1.19.4 {
        /*return new ServerStatus(
                Game.text(Words.get("join.motd")),
                status.players().map(players -> new ServerStatus.Players(players.max(), players.online(), List.of())),
                status.version(),
                Optional.empty(),
                status.enforcesSecureChat());
        *///?} else {
        /*ServerStatus clean = new ServerStatus();
        clean.setDescription(Game.text(Words.get("join.motd")));
        clean.setVersion(status.getVersion());
        if (status.getPlayers() != null) {
            clean.setPlayers(new ServerStatus.Players(
                    status.getPlayers().getMaxPlayers(), status.getPlayers().getNumPlayers()));
        }
        return clean;
        *///?}
    }
}
