package com.overlobby.mod.client;

import com.overlobby.mod.WorldSide;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.Connection;
//? if >=26.4 {
import com.overlobby.mod.Game;
import com.overlobby.mod.mixin.client.MinecraftAccess;
import java.net.SocketAddress;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.network.ServerConnectionDetails;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
//?}

/**
 * The host plays their world from another computer: this game steps out of it and shows
 * {@link AwayPage}, and its server runs on. All of it on the game's thread.
 */
public final class Away {
    private Away() {}

    /**
     * Leaves the world without stopping it. The server saves the player as they go, and lets the other
     * computer in after that.
     */
    static void stepOut(WorldSide world) {
        //? if >=26.4 {
        Minecraft game = Ui.game();
        ClientPacketListener player = game.getConnection();
        if (WorldSide.current() != world || game.getSingleplayerServer() != world.server() || player == null) return;
        // The world is being shared with friends who host in turn: that needs its host here.
        if (ShareSwitch.gettingReady() || !world.isStepOutWanted()) return;
        world.stepsOut();
        // Closed first, so that nothing still on its way reaches a game without a world.
        player.getConnection().disconnect(Game.text(""));
        game.clearClientLevel(new AwayPage(world));
        //?}
    }

    /** Back into the world on this computer. The server puts the other one out first. */
    static void comeBack(WorldSide world) {
        //? if >=26.4 {
        Minecraft game = Ui.game();
        if (WorldSide.current() != world || game.getSingleplayerServer() != world.server() || game.level != null) return;
        // As the game does it once a world is loaded.
        LevelLoadTracker loading = new LevelLoadTracker();
        Ui.show(new LevelLoadingScreen(loading, LevelLoadingScreen.Reason.OTHER));
        SocketAddress here = world.server().getConnection().startMemoryChannel();
        Connection connection = Connection.connectToLocalServer(here);
        connection.initiateServerboundPlayConnection(ServerConnectionDetails.local(here),
                new ClientHandshakePacketListenerImpl(connection, game, null, null, false, null, status -> {}, loading, null));
        connection.send(new ServerboundHelloPacket(game.getUser().getName(), game.getUser().getProfileId()));
        ((MinecraftAccess) game).overlobby$pending(connection);
        //?}
    }

    /** This game was put out of its own world while the host plays elsewhere: true if the world runs on. */
    public static boolean stays(Connection connection) {
        WorldSide world = WorldSide.current();
        if (world == null || !world.isAway() || !connection.isMemoryConnection()) return false;
        //? if >=26.4 {
        ((MinecraftAccess) Ui.game()).overlobby$pending(null);
        Ui.game().clearClientLevel(new AwayPage(world));
        //?}
        return true;
    }

    /** The page stays as long as the host is away: without it nobody would know that the world runs. */
    static void tick(WorldSide world) {
        if (world != null && world.isAway() && Ui.game().level == null && Ui.shown() instanceof TitleScreen) {
            Ui.show(new AwayPage(world));
        }
    }
}
