package com.overlobby.mod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.overlobby.core.Overlobby.Kind;
import com.overlobby.shared.Person;
import com.overlobby.shared.ServerSide;
import com.overlobby.shared.Settings;
import com.overlobby.shared.Sharing;
import com.overlobby.shared.VoicePort;
import com.overlobby.shared.Words;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
//? if >=26.4 {
import net.minecraft.commands.arguments.StringArgument;
//?} else {
/*import com.mojang.brigadier.arguments.StringArgumentType;
*///?}
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.IpBanList;
//? if >=1.21.11 {
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
//?}

/** A server without a screen. */
public final class DedicatedSide implements ServerSide.Game {
    private static volatile DedicatedSide current;

    private final MinecraftServer server;
    private final ServerSide side;
    private final Sharing sharing;

    private DedicatedSide(MinecraftServer server) {
        this.server = server;
        // The running folder of a server is its own folder.
        Path folder = Path.of("").toAbsolutePath();
        Executor disk = Sharing.disk();
        Settings settings = new Settings(folder.resolve("config").resolve("overlobby.properties"), disk, true);
        side = new ServerSide(this, settings);
        sharing = new Sharing(Mod.setup(Kind.SERVER, folder.resolve("overlobby")), settings, disk, side::changed);
    }

    /** The server is ready and listens. */
    public static void started(MinecraftServer server) {
        DedicatedSide made = new DedicatedSide(server);
        current = made;
        VoicePort.use(made.sharing);
        made.side.start(made.sharing, server.getPort(), server.getLocalIp(),
                server.usesAuthentication(), Hooks.canCheckLogin());
        IpBanList bans = server.getPlayerList().getIpBans();
        made.side.letEveryoneBackIn(bans::isBanned, bans::remove);
    }

    public static void stopped(MinecraftServer server) {
        DedicatedSide side = current;
        if (side == null || side.server != server) return;
        current = null;
        VoicePort.use(null);
        side.sharing.stop();
    }

    static Sharing sharing(MinecraftServer server) {
        DedicatedSide side = current;
        return side != null && side.server == server ? side.sharing : null;
    }

    /** Who is behind one of our connections from this computer; anyone else is who they say. */
    public static SocketAddress player(SocketAddress seen) {
        DedicatedSide side = current;
        return side != null && seen instanceof InetSocketAddress address && address.getAddress().isLoopbackAddress()
                ? side.sharing.player(address).map(SocketAddress.class::cast).orElse(seen)
                : seen;
    }

    public static void addCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("overlobby")
                //? if >=1.21.11 {
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_ADMIN)))
                //?} else {
                /*.requires(source -> source.hasPermission(3))
                *///?}
                .executes(DedicatedSide::run);
        // The words themselves are suggested by the game. What follows them is read by ServerSide.
        for (String word : ServerSide.COMMANDS) {
            root.then(Commands.literal(word)
                    .executes(DedicatedSide::run)
                    .then(Commands.argument("value", typed()).executes(DedicatedSide::run)));
        }
        dispatcher.register(root);
    }

    private static ArgumentType<String> typed() {
        //? if >=26.4 {
        return StringArgument.greedyString();
        //?} else {
        /*return StringArgumentType.greedyString();
        *///?}
    }

    private static int run(CommandContext<CommandSourceStack> context) {
        DedicatedSide side = current;
        CommandSourceStack source = context.getSource();
        if (side == null) {
            say(source, Words.get("server.usage"));
            return 0;
        }
        // "execute … run overlobby status" has more in front.
        List<String> all = List.of(context.getInput().trim().split("\\s+"));
        int name = Math.max(all.indexOf("overlobby"), all.indexOf("/overlobby"));
        String[] words = all.subList(name + 1, all.size()).toArray(String[]::new);
        // Answers may come later, on another thread.
        side.side.command(words, line -> side.server.execute(() -> say(source, line)));
        return 1;
    }

    /** Whether to stop "/ban-ip": everyone who came through us has that address. */
    public static boolean bansEveryone(CommandSourceStack source, String address) {
        DedicatedSide side = current;
        if (side == null || !side.sharing.isShared() || !ServerSide.isThisComputer(address)) return false;
        say(source, Words.get("server.ban_ip"));
        return true;
    }

    private static void say(CommandSourceStack source, String line) {
        //? if >=1.20 {
        source.sendSuccess(() -> Game.text(line), false);
        //?} else {
        /*source.sendSuccess(Game.text(line), false);
        *///?}
    }

    @Override
    public void print(String line) {
        Mod.LOG.info(line);
    }

    @Override
    public Optional<Person> online(String name) {
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        return player == null
                ? Optional.empty()
                : Optional.of(new Person(player.getUUID(), Game.name(player.getGameProfile())));
    }

    @Override
    public void kick(UUID id, String text) {
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null) Game.kick(player, text);
        });
    }
}
