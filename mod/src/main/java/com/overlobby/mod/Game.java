package com.overlobby.mod;

import com.mojang.authlib.GameProfile;
import java.net.URI;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
//? if <1.19
/*import net.minecraft.network.chat.TextComponent;*/
//? if >=1.21.9
import net.minecraft.server.players.NameAndId;
//? if >=1.21.11
import net.minecraft.server.permissions.Permissions;

/** The same question to every version of the game. For both sides; {@code client.Ui} has the rest. */
public final class Game {
    private Game() {}

    /** Plain text: never a key of a language file, and never formatting from outside. */
    public static MutableComponent text(String text) {
        //? if >=1.19 {
        return Component.literal(text);
        //?} else {
        /*return new TextComponent(text);
        *///?}
    }

    /** Green text that is copied when clicked. {@code hint} says so when the mouse is on it. */
    public static MutableComponent copyable(String text, String hint) {
        return text(text).withStyle(style -> style
                .withColor(ChatFormatting.GREEN)
                //? if >=1.21.5 {
                .withClickEvent(new ClickEvent.CopyToClipboard(text))
                .withHoverEvent(new HoverEvent.ShowText(text(hint))));
                //?} else {
                /*.withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, text(hint))));
                *///?}
    }

    public static UUID id(GameProfile profile) {
        //? if >=1.21.9 {
        return profile.id();
        //?} else {
        /*return profile.getId();
        *///?}
    }

    public static String name(GameProfile profile) {
        //? if >=1.21.9 {
        return profile.name();
        //?} else {
        /*return profile.getName();
        *///?}
    }

    /** Whether this is the one who plays the world on this computer. */
    static boolean isOwner(MinecraftServer server, UUID id, String name) {
        //? if >=1.21.9 {
        return server.isSingleplayerOwner(new NameAndId(id, name));
        //?} else {
        /*return server.isSingleplayerOwner(new GameProfile(id, name));
        *///?}
    }

    static boolean isOwner(MinecraftServer server, ServerPlayer player) {
        GameProfile profile = player.getGameProfile();
        return isOwner(server, id(profile), name(profile));
    }

    static int ping(ServerPlayer player) {
        //? if >=1.20.2 {
        return player.connection.latency();
        //?} else {
        /*return player.latency;
        *///?}
    }

    static boolean hasCommands(ServerPlayer player) {
        //? if >=1.21.11 {
        return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        //?} else {
        /*return player.hasPermissions(2);
        *///?}
    }

    static void kick(ServerPlayer player, String why) {
        player.connection.disconnect(text(why));
    }

    static URI web(String page) {
        return URI.create("https://overlobby.com" + page);
    }
}
