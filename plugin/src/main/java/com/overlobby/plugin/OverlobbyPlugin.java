package com.overlobby.plugin;

import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.Log;
import com.overlobby.core.Overlobby.Setup;
import com.overlobby.shared.Person;
import com.overlobby.shared.ServerSide;
import com.overlobby.shared.Settings;
import com.overlobby.shared.Sharing;
import com.overlobby.shared.VoicePort;
import com.overlobby.shared.Words;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.BanList;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** The plugin for Paper and Spigot servers. Everything it says and does is in {@link ServerSide}. */
public final class OverlobbyPlugin extends JavaPlugin implements Listener, ServerSide.Game {
    private static final Pattern VERSION = Pattern.compile("^\\d+(\\.\\d+)+");

    private ServerSide side;
    private Sharing sharing;
    private Addresses addresses;

    @Override
    public void onEnable() {
        Path folder = getDataFolder().toPath().toAbsolutePath();
        Executor disk = Sharing.disk();
        Settings settings = new Settings(folder.resolve("overlobby.properties"), disk, true);
        side = new ServerSide(this, settings);
        // The first tick: the server listens, and all plugins are there.
        getServer().getScheduler().runTask(this, () -> start(folder.resolve("data"), settings, disk));
        getServer().getPluginManager().registerEvents(this, this);
        if (getServer().getPluginManager().getPlugin("voicechat") != null) Voice.register(getServer());
    }

    private void start(Path data, Settings settings, Executor disk) {
        sharing = new Sharing(setup(data), settings, disk, side::changed);
        VoicePort.use(sharing);
        try {
            addresses = new Addresses(getServer(), sharing::player);
        } catch (ReflectiveOperationException | RuntimeException e) {
            getLogger().warning(Words.get("server.no_addresses"));
        }
        side.start(sharing, getServer().getPort(), getServer().getIp(), getServer().getOnlineMode(), true);
        BanList bans = getServer().getBanList(BanList.Type.IP);
        getServer().getScheduler().runTaskTimer(
                this, () -> side.letEveryoneBackIn(bans::isBanned, bans::pardon), 0, 5 * 20);
        getServer().getScheduler().runTaskTimer(this, this::lookForDoors, 0, 1);
    }

    private void lookForDoors() {
        try {
            if (addresses != null) addresses.look();
        } catch (IllegalAccessException | RuntimeException e) {
            // It worked at the start, so this is one that Geyser is just closing.
        }
    }

    private Setup setup(Path data) {
        Matcher version = VERSION.matcher(getServer().getBukkitVersion());
        return new Setup(Kind.SERVER, data, getDescription().getVersion(), version.find() ? version.group() : "",
                "paper", new Log() {
                    @Override
                    public void info(String message) {
                        getLogger().info(message);
                    }

                    @Override
                    public void warn(String message) {
                        getLogger().warning(message);
                    }
                });
    }

    @Override
    public void onDisable() {
        VoicePort.use(null);
        if (addresses != null) addresses.close();
        addresses = null;
        // This plugin's classes are gone after this, and "/reload" needs the files free.
        if (sharing != null) sharing.stop(3_000);
        sharing = null;
    }

    /** Runs after Minecraft confirmed the account. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(AsyncPlayerPreLoginEvent event) {
        Sharing with = sharing;
        if (with != null && with.people().isBlocked(event.getUniqueId())) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, Words.get("join.blocked"));
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] words) {
        if (sharing == null) return false;
        // Answers may come later, on another thread.
        side.command(words, line -> onServer(() -> sender.sendMessage(line)));
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (stops(event.getMessage(), event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent event) {
        if (stops(event.getCommand(), event.getSender())) event.setCancelled(true);
    }

    private boolean stops(String command, CommandSender sender) {
        if (sharing == null || !sharing.isShared() || !ServerSide.bansEveryone(command, this::addressOf)) return false;
        sender.sendMessage(Words.get("server.ban_ip"));
        return true;
    }

    private Optional<InetAddress> addressOf(String name) {
        Player player = getServer().getPlayerExact(name);
        return player == null || player.getAddress() == null
                ? Optional.empty()
                : Optional.ofNullable(player.getAddress().getAddress());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] words) {
        return sharing == null ? List.of() : side.complete(words);
    }

    private void onServer(Runnable what) {
        if (getServer().isPrimaryThread()) what.run();
        else if (isEnabled()) getServer().getScheduler().runTask(this, what);
    }

    @Override
    public void print(String line) {
        getLogger().info(line);
    }

    @Override
    public Optional<Person> online(String name) {
        Player player = getServer().getPlayerExact(name);
        return player == null ? Optional.empty() : Optional.of(new Person(player.getUniqueId(), player.getName()));
    }

    @Override
    public void kick(UUID id, String key) {
        onServer(() -> {
            Player player = getServer().getPlayer(id);
            if (player != null) player.kickPlayer(Words.in(player.getLocale(), key));
        });
    }
}
