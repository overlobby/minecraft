package com.overlobby.mod;

//? if >=1.21 {
import com.overlobby.core.JsonReader;
import com.overlobby.core.Worlds.ModList;
import com.overlobby.shared.WorldChannel;
import com.overlobby.shared.Words;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.server.MinecraftServer;
//? if >=1.21.11 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}

/**
 * The host's mods, told to a friend who was let in, before a loader compares them (PROTOCOL 15.1): a friend
 * refused for a mod they lack can then be shown which. It is a question of the game's login, which every game
 * answers, also one without our mod: that it doesn't know it.
 */
public final class HostMods {
    //? if >=1.21.11 {
    private static final Identifier ID = Identifier.fromNamespaceAndPath(WorldChannel.NAMESPACE, "mods");
    //?} else {
    /*private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(WorldChannel.NAMESPACE, "mods");
    *///?}
    /** The number of our question. Loaders count theirs from 0. */
    public static final int QUESTION = 0x4F564C42;

    private HostMods() {}

    /** The question, on either side. */
    public record Question(byte[] bytes) implements CustomQueryPayload {
        //? if >=1.21.11 {
        @Override
        public Identifier id() {
            return ID;
        }
        //?} else {
        /*@Override
        public ResourceLocation id() {
            return ID;
        }
        *///?}

        @Override
        public void write(FriendlyByteBuf out) {
            out.writeBytes(bytes);
        }
    }

    /** What this game reads of a question; null: none of ours. */
    public static Question read(Object id, FriendlyByteBuf in) {
        int n = in.readableBytes();
        if (!ID.equals(id) || n > WorldChannel.MAX_HOST_MODS) return null;
        byte[] bytes = new byte[n];
        in.readBytes(bytes);
        return new Question(bytes);
    }

    /** Asks somebody who was let in; true: their answer is ours to take. Never ends their connection. */
    public static boolean tell(MinecraftServer server, Connection connection) {
        // Without the hook that takes the answer, the game would end the connection for it.
        if (connection.isMemoryConnection() || !Gate.isOnline(server) || !Hooks.has("answeredMods")) return false;
        ModList mods = Local.mods();
        if (mods == null) return false;
        byte[] message = WorldChannel.hostMods(Words.clean(server.getWorldData().getLevelName(), 64), JsonReader.text(mods));
        if (message == null) return false;
        connection.send(new ClientboundCustomQueryPacket(QUESTION, new Question(message)));
        return true;
    }
}
//?} else {
/*/^* Shared worlds, and what the loaders compare so late, are of 1.21 and newer. ^/
final class HostMods {
    private HostMods() {}
}
*///?}
