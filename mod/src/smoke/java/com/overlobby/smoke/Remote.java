package com.overlobby.smoke;

import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.mod.Hooks;
import com.overlobby.mod.WorldSide;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
//? if >=1.21.9
import net.minecraft.client.input.KeyEvent;
//? if >=1.19.2
import net.minecraft.client.gui.components.MultiLineEditBox;

/** Presses the game's own buttons by their text. One command per connection, one line back. */
final class Remote {
    private Remote() {}

    static void listen(int port) {
        Thread thread = new Thread(() -> {
            try (ServerSocket server = new ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))) {
                while (true) {
                    try (Socket socket = server.accept()) {
                        String line = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
                        String answer;
                        try {
                            answer = CompletableFuture.supplyAsync(() -> run(line), Minecraft.getInstance())
                                    .get(60, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            answer = "error " + e;
                        }
                        new PrintStream(socket.getOutputStream(), true, StandardCharsets.UTF_8).println(answer);
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }, "Smoke remote");
        thread.setDaemon(true);
        thread.start();
    }

    private static Screen screen() {
        //? if >=26.2 {
        return Minecraft.getInstance().gui.screen();
        //?} else {
        /*return Minecraft.getInstance().screen;
        *///?}
    }

    private static void show(Screen screen) {
        //? if >=26.2 {
        Minecraft.getInstance().gui.setScreen(screen);
        //?} else {
        /*Minecraft.getInstance().setScreen(screen);
        *///?}
    }

    private static String run(String line) {
        Minecraft game = Minecraft.getInstance();
        String[] words = line.split(" ", 2);
        String value = words.length > 1 ? words[1] : "";
        switch (words[0]) {
            case "screen" -> {
                return (screen() == null ? "none" : screen().getClass().getSimpleName()) + " | world "
                        + (game.level != null) + " | " + labels();
            }
            case "texts" -> {
                // What a screen without buttons for it says, as why one was put out.
                StringBuilder all = new StringBuilder();
                for (Class<?> type = screen() == null ? null : screen().getClass(); type != null; type = type.getSuperclass()) {
                    for (var field : type.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                        try {
                            field.setAccessible(true);
                            Object one = field.get(screen());
                            if (one instanceof net.minecraft.network.chat.Component text) all.append(text.getString()).append(" | ");
                            //? if >=1.20.5
                            if (one instanceof net.minecraft.network.DisconnectionDetails why) all.append(why.reason().getString()).append(" | ");
                        } catch (ReflectiveOperationException e) {
                            return "error " + e;
                        }
                    }
                }
                return all.toString().replace("\n", " / ");
            }
            case "click" -> {
                // Ours come last: the game may have a button of the same name.
                List<AbstractWidget> all = widgets();
                for (int i = all.size() - 1; i >= 0; i--) {
                    AbstractWidget widget = all.get(i);
                    if (widget instanceof AbstractButton button && widget.active
                            && widget.getMessage().getString().startsWith(value)) {
                        //? if >=1.21.9 {
                        button.onPress(new KeyEvent(0, 0, 0/*? if >=26.4 {*/, false/*?}*/));
                        //?} else {
                        /*button.onPress();
                        *///?}
                        return "ok";
                    }
                }
                return "no button " + value + " in " + labels();
            }
            // The mod's texts only: the game's own stay, so their buttons are found by the same names.
            case "language" -> game.options.languageCode = value;
            case "clipboard" -> {
                return game.keyboardHandler.getClipboard().replace("\n", " / ");
            }
            case "pause" -> show(new PauseScreen(true));
            case "back" -> show(null);
            case "core" -> {
                if (value.startsWith("report")) FakeCore.reportAnswer = value.substring(6).strip();
                else if (value.startsWith("newer")) FakeCore.last.newer(value.substring(6));
                else if (value.startsWith("powered")) FakeCore.last.poweredBy = value.endsWith("true");
                else if (value.startsWith("account")) FakeCore.last.signedIn(value.substring(8));
                else if (value.startsWith("problem"))
                    FakeCore.last.push(Phase.PROBLEM, Problem.valueOf(value.substring(8)));
                else FakeCore.last.push(Phase.valueOf(value), Problem.NONE);
            }
            case "worlds" -> {
                return FakeWorlds.INSTANCE.command(value);
            }
            case "pins" -> {
                return Pins.command(value);
            }
            case "type" -> {
                for (AbstractWidget widget : widgets()) {
                    //? if >=1.19.2 {
                    if (widget instanceof MultiLineEditBox box) {
                        box.setValue(value);
                        return "ok";
                    }
                    //?}
                    if (widget instanceof net.minecraft.client.gui.components.EditBox box) {
                        box.setValue(value);
                        return "ok";
                    }
                }
                return "no box";
            }
            // The page a closed world leaves, and what a page says went wrong, by the text's name.
            case "notice", "say" -> {
                try {
                    String text = com.overlobby.shared.Words.get(value);
                    if (words[0].equals("notice")) {
                        var make = Class.forName("com.overlobby.mod.client.NoticePage").getDeclaredConstructor(String.class, Screen.class);
                        make.setAccessible(true);
                        show((Screen) make.newInstance(text, screen()));
                    } else {
                        var say = screen().getClass().getDeclaredMethod("say", String.class);
                        say.setAccessible(true);
                        say.invoke(screen(), text);
                    }
                } catch (ReflectiveOperationException e) {
                    return "error " + e;
                }
            }
            case "missing" -> {
                // A page that only a server's message opens: made here, as the game would.
                try {
                    var world = FakeWorlds.INSTANCE.worldMods();
                    var ours = com.overlobby.mod.Local.mods();
                    if (world == null || ours == null) return "no mods yet";
                    var check = com.overlobby.core.Worlds.ModCheck.of(world, ours);
                    var make = Class.forName("com.overlobby.mod.client.MissingModsPage")
                            .getDeclaredConstructor(com.overlobby.core.Worlds.ModCheck.class, String.class, boolean.class);
                    make.setAccessible(true);
                    show((Screen) make.newInstance(check, value, false));
                } catch (ReflectiveOperationException e) {
                    return "error " + e;
                }
            }
            case "drop" -> screen().onFilesDrop(List.of(java.nio.file.Path.of(value)));
            case "connect" -> {
                // Joins from the title screen: a game that joins as it starts may draw before it has loaded.
                try {
                    Class<?> ui = Class.forName("com.overlobby.mod.client.Ui");
                    var server = ui.getDeclaredMethod("server", String.class, String.class);
                    server.setAccessible(true);
                    var connect = ui.getDeclaredMethod("connect", Screen.class, net.minecraft.client.multiplayer.ServerData.class);
                    connect.setAccessible(true);
                    connect.invoke(null, screen(), server.invoke(null, "World", value));
                } catch (ReflectiveOperationException e) {
                    return "error " + e;
                }
            }
            case "select" -> {
                // The first world of the game's list, as a click on it would.
                if (screen() == null) return "no screen";
                for (GuiEventListener one : screen().children()) {
                    if (one instanceof WorldSelectionList list) {
                        for (Object entry : list.children()) {
                            if (entry instanceof WorldSelectionList.WorldListEntry world) {
                                list.setSelected(world);
                                return "ok";
                            }
                        }
                    }
                }
                return "no world in " + (screen().children().stream().filter(WorldSelectionList.class::isInstance)
                        .map(l -> ((WorldSelectionList) l).children().stream().map(e -> e.getClass().getSimpleName()).toList().toString())
                        .findFirst().orElse("no list"));
            }
            // Our notes that are on screen or about to be, by their words.
            case "toasts" -> {
                //? if >=26.2 {
                try {
                    var manager = game.gui.toastManager();
                    List<Object> all = new ArrayList<>((java.util.Collection<?>) field(manager, "queued"));
                    for (Object shown : (List<?>) field(manager, "visibleToasts")) all.add(field(shown, "toast"));
                    List<String> said = new ArrayList<>();
                    for (Object one : all) {
                        if (one.getClass().getSimpleName().equals("NoteToast")) said.add(field(one, "first") + " / " + field(one, "second"));
                    }
                    return String.join(" | ", said);
                } catch (ReflectiveOperationException e) {
                    return "error " + e;
                }
                //?} else {
                /*return "error: only from 26.2 on";
                *///?}
            }
            // Whether the game's loading screen covers everything.
            case "loading" -> {
                //? if >=26.2 {
                return String.valueOf(game.gui.overlay() != null);
                //?} else {
                /*return String.valueOf(game.getOverlay() != null);
                *///?}
            }
            // The page of missing mods: the world, what is missing, and what is here.
            case "lines" -> {
                try {
                    return screen().getTitle().getString() + " | " + field(screen(), "mods") + " | ready " + field(screen(), "ready") + " | " + field(screen(), "problem");
                } catch (ReflectiveOperationException e) {
                    return "error " + e;
                }
            }
            case "calls" -> {
                return String.join(" | ", FakeCore.CALLS);
            }
            case "hooks" -> {
                StringBuilder placed = new StringBuilder();
                for (String hook : List.of("door", "commands", "status", "stop", "closing", "loaded", "published", "tick",
                        "clientTick", "keys", "pause", "lan", "openShared", "askOwner", "owner", "ownFile", "came", "went", "stayAway", "place", "answered", "stayWithPack", "worldInfo", "worldList", "signIn", "staySignedOut", "chunkFiles", "effects", "fabricEntries", "neoForgeEntries", "tellMods", "answeredMods", "readMods", "hostMods", "refused")) {
                    placed.append(hook).append('=').append(Hooks.has(hook)).append(' ');
                }
                return placed.toString();
            }
            case "waiting" -> {
                WorldSide world = WorldSide.current();
                return world == null ? "" : world.sharing().door().waiting().toString();
            }
            case "players" -> {
                var server = game.getSingleplayerServer();
                return server == null ? "no server" : String.join(",", server.getPlayerNames());
            }
            // What this player's own game makes of their effects, the thing in their hand and the block under them.
            case "sees" -> {
                //? if >=1.21 {
                if (game.player == null) return "no world";
                StringBuilder seen = new StringBuilder("effects");
                for (var one : game.player.getActiveEffects()) {
                    var effect = one.getEffect().value();
                    var effects = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT;
                    seen.append(' ').append(effects.getKey(effect)).append('=').append(effect.getDisplayName().getString().replace(' ', '_'))
                            .append('#').append(effects.getId(effect));
                }
                var hand = game.player.getMainHandItem();
                return seen + " | hand " + hand.getItem() + "=" + hand.getHoverName().getString() + " | on "
                        + game.level.getBlockState(game.player.blockPosition().below()).getBlock() + " | in "
                        + game.level.dimension() + " | health " + game.player.getHealth();
                //?} else {
                /*return "error: only from 1.21 on";
                *///?}
            }
            // Whether this world checks Minecraft accounts: one that doesn't may not go online.
            case "accounts" -> game.getSingleplayerServer().setUsesAuthentication(value.equals("true"));
            case "published" -> {
                return String.valueOf(game.getSingleplayerServer().isPublished());
            }
            case "person" -> {
                return person(game.getSingleplayerServer(), value);
            }
            case "command" -> {
                //? if >=1.20.5
                game.getConnection().sendCommand(value);
            }
            case "place" -> {
                //? if >=26.4 {
                var list = game.getSingleplayerServer().getPlayerList();
                return String.valueOf(list.canBypassPlayerLimit(
                        new net.minecraft.server.players.NameAndId(java.util.UUID.fromString(value), "Someone")));
                //?}
            }
            case "console" -> {
                var server = game.getSingleplayerServer();
                //? if >=1.19 {
                server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), value));
                //?} else {
                /*server.execute(() -> server.getCommands().performCommand(server.createCommandSourceStack(), value));
                *///?}
            }
            case "quit" -> game.stop();
            default -> {
                return "unknown";
            }
        }
        return "ok";
    }

    private static Object field(Object of, String name) throws ReflectiveOperationException {
        var field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** Where somebody plays from, and what they have. */
    private static String person(net.minecraft.server.MinecraftServer server, String name) {
        var player = server == null ? null : server.getPlayerList().getPlayerByName(name);
        if (player == null) return "nobody";
        StringBuilder has = new StringBuilder();
        //? if >=26.4
        has.append(((com.overlobby.mod.Here) player.connection).overlobby$here() ? "here" : "elsewhere");
        var things = player.getInventory();
        for (int i = 0; i < things.getContainerSize(); i++) {
            var stack = things.getItem(i);
            if (stack.isEmpty()) continue;
            String item = stack.getItem().toString();
            has.append(' ').append(item.substring(item.indexOf(':') + 1)).append('=').append(stack.getCount());
        }
        return has.toString();
    }

    private static String labels() {
        List<String> labels = new ArrayList<>();
        for (AbstractWidget widget : widgets()) {
            labels.add(widget.getMessage().getString() + (widget.active ? "" : " (off)"));
        }
        return String.join(" ; ", labels);
    }

    private static List<AbstractWidget> widgets() {
        List<AbstractWidget> found = new ArrayList<>();
        if (screen() != null) collect(screen(), found, 0);
        return found;
    }

    private static void collect(ContainerEventHandler from, List<AbstractWidget> found, int depth) {
        for (GuiEventListener one : from.children()) {
            if (one instanceof ContainerEventHandler more && depth < 6) collect(more, found, depth + 1);
            else if (one instanceof AbstractWidget widget) found.add(widget);
        }
    }
}
