package com.overlobby.mod;

import com.overlobby.core.Overlobby.Stage;
import com.overlobby.shared.Door.Answer;
import com.overlobby.shared.Sharing;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
//? if >=1.19 {
import net.minecraft.network.chat.contents.TranslatableContents;
//?} else {
/*import net.minecraft.network.chat.TranslatableComponent;
*///?}
import net.minecraft.server.MinecraftServer;

/**
 * Tells our locations why somebody's connection ended before they really played (LEFT, PROTOCOL 2). Only
 * the name of the game's text: the text itself may say who somebody is, or be the host's own words.
 */
public final class Left {
    /** In the world for this long, they got in. */
    private static final int PLAYS_TICKS = 30 * 20;

    private Left() {}

    /** The game parted with them, or they with the game. Any thread. */
    public static void left(MinecraftServer server, Connection connection, Stage at, Component why) {
        tell(server, connection, at, name(why));
    }

    /** Our own door had answered them. */
    public static void left(MinecraftServer server, Connection connection, Answer answer) {
        tell(server, connection, Stage.LOGIN, answer.reason());
    }

    public static void leftWorld(MinecraftServer server, Connection connection, int ticks, Component why) {
        if (ticks < PLAYS_TICKS) left(server, connection, Stage.WORLD, why);
    }

    /** @param text the name of a text of the game, or empty */
    public static void tell(MinecraftServer server, Connection connection, Stage at, String text) {
        Sharing sharing = Gate.sharing(server);
        if (sharing == null || connection.isMemoryConnection()) return;
        SocketAddress seen = (Object) connection instanceof Seen real ? real.overlobby$seen() : null;
        if (seen == null) seen = connection.getRemoteAddress();
        if (seen instanceof InetSocketAddress address) sharing.left(address, at, text);
    }

    private static String name(Component why) {
        if (why == null) return "";
        String name = key(why);
        // Loaders put their texts after a heading of their own.
        for (Component part : why.getSiblings()) if (name.isEmpty()) name = key(part);
        return name;
    }

    private static String key(Component text) {
        //? if >=1.19 {
        return text.getContents() instanceof TranslatableContents words ? words.getKey() : "";
        //?} else {
        /*return text instanceof TranslatableComponent words ? words.getKey() : "";
        *///?}
    }
}
