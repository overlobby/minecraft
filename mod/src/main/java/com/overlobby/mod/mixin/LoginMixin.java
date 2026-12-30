package com.overlobby.mod.mixin;

import com.mojang.authlib.GameProfile;
import com.overlobby.core.Overlobby.Stage;
import com.overlobby.mod.Confirms;
import com.overlobby.mod.Game;
import com.overlobby.mod.Gate;
import com.overlobby.mod.Left;
import com.overlobby.shared.Door.Answer;
//? if >=1.20.2
import com.overlobby.shared.Tries.Why;
//? if >=26.4
import com.overlobby.mod.WorldSide;
//? if >=1.21 {
import com.overlobby.mod.HostMods;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket;
//?}
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
//? if >=26.4
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The game calls this every tick once the account is confirmed, until it succeeds. Leaving early
 * therefore holds the player, with nothing to undo later.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
abstract class LoginMixin implements Confirms {
    @Shadow @Final MinecraftServer server;

    //? if >=1.20.2 {
    @Shadow @Final Connection connection;
    @Shadow String requestedUsername;
    //?} else {
    /*@Shadow @Final public Connection connection;
    @Shadow GameProfile gameProfile;
    *///?}

    @Shadow private int tick;

    /** Our side has decided about them, and told them. */
    @Unique private boolean overlobby$asked;

    /** What it said last, unless they may enter. */
    @Unique private Answer overlobby$answer;

    @Shadow public abstract void disconnect(Component why);

    @Override
    public void overlobby$isReal(GameProfile profile) {
        Gate.isReal(connection, Game.id(profile));
    }

    //? if >=26.4 {
    /** The game lets anyone in as the host who has the name. Over the internet Minecraft is asked about them too. */
    @Redirect(method = "handleHello", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;getSingleplayerProfile()Lcom/mojang/authlib/GameProfile;"), require = 0)
    private GameProfile overlobby$askOwner(MinecraftServer server) {
        return WorldSide.asks(server, connection) ? null : server.getSingleplayerProfile();
    }
    //?}

    // Before 1.19 the host's name is checked like any other, and from 1.20.2 on nothing is said before
    // the door is asked.
    //? if >=1.19 && <1.20.2 {
    /*@Inject(method = "tick", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$start(CallbackInfo info) {
        Answer answer = Gate.mayStart(server, connection, gameProfile);
        if (answer == Answer.ENTER) return;
        overlobby$asked = true;
        overlobby$answer = answer;
        info.cancel();
        disconnect(Game.text(answer.text()));
    }
    *///?}

    //? if >=1.20.2 {
    @Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$door(GameProfile profile, CallbackInfo info) {
    //?} else {
    /*@Inject(method = "handleAcceptedLogin", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$door(CallbackInfo info) {
        GameProfile profile = gameProfile;
    *///?}
        overlobby$asked = true;
        Answer answer = Gate.mayEnter(server, connection, profile);
        overlobby$answer = answer == Answer.ENTER ? null : answer;
        if (answer == Answer.ENTER) return;
        info.cancel();
        // The game's own limit for logging in counts ticks from the start. Ours ends earlier.
        if (answer == Answer.WAIT) tick = 0;
        else disconnect(Game.text(answer.text()));
    }

    //? if >=1.21 {
    /** They were asked about our question ({@link HostMods}). */
    @Unique private boolean overlobby$told;

    /** Past every check of the login: just before the game says so. */
    @Inject(method = "finishLoginAndWaitForClient", at = @At("HEAD"), require = 0)
    private void overlobby$tellMods(CallbackInfo info) {
        overlobby$told = HostMods.tell(server, connection);
    }

    /** The game ends the connection for any answer, as it asks nothing itself. */
    @Inject(method = "handleCustomQueryPacket", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$answeredMods(ServerboundCustomQueryAnswerPacket packet, CallbackInfo info) {
        if (!overlobby$told || packet.transactionId() != HostMods.QUESTION) return;
        overlobby$told = false;
        info.cancel();
    }
    //?}

    /** A friend's own Minecraft leaves here without a word when it can't confirm its account. */
    //? if >=1.21 {
    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$left(DisconnectionDetails details, CallbackInfo info) {
        Component why = details.reason();
    //?} else {
    /*@Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void overlobby$left(Component why, CallbackInfo info) {
    *///?}
        if (overlobby$answer != null) Left.left(server, connection, overlobby$answer);
        //? if >=1.20.2 {
        else Left.left(server, connection, Stage.LOGIN, why);
        //?} else {
        /*else Left.left(server, connection, Gate.atMods(gameProfile) ? Stage.MODS : Stage.LOGIN, why);
        *///?}
        if (overlobby$asked) return;
        //? if >=1.20.2 {
        if (requestedUsername != null) Gate.failed(server, connection, requestedUsername, Why.ACCOUNT);
        //?} else {
        /*Gate.leftLogin(server, connection, gameProfile);
        *///?}
    }
}
