package com.overlobby.mod.client;

import com.overlobby.core.WorldHooks.Closing;
import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.Ended;
import com.overlobby.core.Worlds.Phase;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Status;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Game;
import com.overlobby.mod.Local;
import com.overlobby.mod.SharedWorld;
import com.overlobby.shared.SaveLines;
import com.overlobby.shared.Times;
import com.overlobby.shared.Words;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.resources.language.I18n;

/**
 * Shared worlds on the player's side: follows the core's status, and says what happened, by page or in
 * the chat. Sharing the world open here is {@link ShareSwitch}'s, who can host {@link Hosts}', and the
 * game's list of worlds {@link WorldList}'s. On the game's thread.
 */
public final class SharedScreens {
    private static boolean started;
    private static boolean watching;
    private static boolean wasSignedIn;
    private static Status seen = Status.IDLE;
    private static String saidKept = "";
    /** Who hosts was looked at since the game started, for the note on the title screen. */
    private static boolean lookedWhoHosts;

    private SharedScreens() {}

    /** Before anything makes the core: it gets our hooks as it is made. */
    static void start() {
        if (started) return;
        started = true;
        Local.hooks(new Hosting());
        Local.lookUp();
        WorldList.reloadFolders();
    }

    /** Follows the core's status; makes the core. */
    static void watch() {
        if (watching) return;
        watching = true;
        Local.use();
        Worlds worlds = Local.worlds();
        worlds.refresh(me());
        worlds.onStatus(status -> Ui.game().execute(() -> changed(status)));
        worlds.onList(list -> Ui.game().execute(WorldList::changed));
        Local.mods();
    }

    static UUID me() {
        //? if >=1.20 {
        return Ui.game().getUser().getProfileId();
        //?} else {
        /*return Game.id(Ui.game().getUser().getGameProfile());
        *///?}
    }

    /** On every tick of the game. */
    static void tick() {
        start();
        Words.language(Ui.game().options.languageCode);
        // Who used shared worlds here, or is signed in, sees the list at once; anyone else's game goes
        // online when asked.
        boolean signed = Local.signedIn();
        if (!watching && (Local.used() || signed)) watch();
        else if (signed && !wasSignedIn && watching) Local.worlds().refresh(me());
        if (signed && !wasSignedIn) Hosts.signedIn();
        wasSignedIn = signed;
        Hosting.tick();
        Joined.tick();
        Refused.tick();
        Minimap.tick();
        Hosts.takeAccepted();
        Hosts.askAgain();
        ShareSwitch.tick();
        if (!lookedWhoHosts) sayWhoHosts();
    }

    /** "Ben is hosting", "Our base": once, on the title screen the game starts with. */
    private static void sayWhoHosts() {
        // In a world, or past the list that shows it: too late to be news.
        if (Ui.game().level != null || Ui.shown() instanceof SelectWorldScreen) {
            lookedWhoHosts = true;
            return;
        }
        if (!(Ui.shown() instanceof TitleScreen) || Ui.loading()) return;
        List<World> worlds = Local.worldsIfMade().list().stream().filter(World::shared).toList();
        // The gate tells of each world by itself: the first that somebody hosts is enough.
        lookedWhoHosts = !worlds.isEmpty() && worlds.stream().allMatch(World::hostKnown);
        String me = Ui.game().getUser().getName();
        for (World w : worlds) {
            // This account may host it from another computer.
            if (w.hostedBy().isEmpty() || w.hostedBy().equals(me)) continue;
            lookedWhoHosts = true;
            Ui.toast(new NoteToast(Words.get("list.playing", Words.clean(w.hostedBy(), 32)), Words.clean(w.name(), 64)));
            return;
        }
    }

    private static void changed(Status now) {
        Status was = seen;
        seen = now;
        Phase phase = now.phase();
        if (!now.keptCopy().isEmpty() && !now.keptCopy().equals(saidKept)) {
            saidKept = now.keptCopy();
            Ui.chat(Game.text(Words.get("world.kept", Words.clean(now.keptCopy(), 80))));
            WorldList.reloadFolders();
        }
        if (now.save().failing() && !was.save().failing() && phase == Phase.HOSTING) {
            Ui.chat(Game.text(failing(now)));
        }
        if (SaveLines.nearLimit(now.save()) && !SaveLines.nearLimit(was.save()) && phase == Phase.HOSTING) {
            Ui.chat(Game.text(SaveLines.nearLimitLine(now.save())));
        }
        if (now.unreachable() && !was.unreachable()) Ui.chat(Game.text(Words.get("host.unreachable")));
        boolean over = phase == Phase.IDLE || phase == Phase.ENDED;
        // A world fetched for nothing (cancelled, say) is back in the list as it was.
        if (over && !was.phase().equals(phase)) WorldList.changed();
        ShareSwitch.changed(was, now);
        // Turning sharing on for the world open here: the Friends screen shows how it goes.
        boolean quiet = ShareSwitch.turning() && now.question() == null;
        // Only as it begins: once the world loads, the game's own screens show that.
        boolean starting = (phase != was.phase() && (phase == Phase.PREPARING || phase == Phase.WAITING))
                || (now.question() != null && was.question() == null);
        if (starting && !quiet && !(Ui.shown() instanceof HostingPage)) {
            Ui.show(new HostingPage(Ui.shown()));
        } else if ((phase == Phase.LEAVING || phase == Phase.HANDING_OVER) && !(Ui.shown() instanceof LeavingPage)) {
            Ui.show(new LeavingPage());
        } else if (phase == Phase.ENDED && was.phase() != Phase.ENDED && !quiet) {
            endedPage(now);
        }
    }

    /** What the person sees when the world ended for them, if anything. */
    private static void endedPage(Status now) {
        boolean inWorld = Ui.game().level != null;
        World w = world(now.world());
        if (now.ended() == Ended.MODS_DIFFER && now.mods() != null && w != null && !inWorld) {
            Ui.show(ModsDifferPage.of(w, now.mods(), Ui.worldList()));
            return;
        }
        // Sharing was turned off from this game, which keeps the world open as any other.
        if (now.ended() == Ended.NOT_SHARED && inWorld && (ShareSwitch.turnedOff(now.world()) || w != null && w.role() == Role.OWNER)) return;
        // This game follows the world to its next host: the waiting page says so, and joins.
        boolean moved = now.ended() == Ended.HANDED_OVER || now.ended() == Ended.HOSTED_ELSEWHERE;
        if (moved && Ui.shown() instanceof MovingPage) return;
        // Someone opened it just before: this game joins them.
        if (now.ended() == Ended.HOSTED_ELSEWHERE && w != null && !inWorld) {
            Ui.show(new MovingPage(Ui.server(Words.clean(w.name(), 64), w.address()), now.hostName(), hostingNow(now.hostName())));
            return;
        }
        String text = ended(now);
        if (!text.isEmpty()) Ui.show(new NoticePage(text, inWorld ? null : Ui.worldList()));
    }

    static Status status() {
        return seen;
    }

    /** What the person reads when the world ended for them; empty for nothing to say. */
    static String ended(Status s) {
        String name = Words.clean(s.hostName(), 32);
        return switch (s.ended()) {
            case NONE, QUIT, DECLINED -> "";
            case HANDED_OVER, HOSTED_ELSEWHERE -> hostingNow(s.hostName());
            case UNSURE -> name.isEmpty() ? Words.get("ended.unsure.nobody") : Words.get("ended.unsure", name);
            case FILES_DELETED -> name.isEmpty() ? Words.get("ended.files_deleted.nobody") : Words.get("ended.files_deleted", name);
            case TOO_LARGE -> s.save().limit() > 0 ? Words.get("ended.too_large.limit", Words.size(s.save().limit())) : Words.get("ended.too_large");
            default -> Words.get("ended." + s.ended().name().toLowerCase(Locale.ROOT));
        };
    }

    /** "Anna is hosting now.", or that someone is when the name is not known. */
    private static String hostingNow(String name) {
        String clean = Words.clean(name, 32);
        return clean.isEmpty() ? Words.get("ended.hosted_elsewhere.nobody") : Words.get("ended.hosted_elsewhere", clean);
    }

    static String failing(Status s) {
        String reason = s.save().reason();
        return switch (reason) {
            case "too_large" -> s.save().limit() > 0 ? Words.get("save.failing.too_large.limit", Words.size(s.save().limit()))
                    : Words.get("save.failing.too_large");
            case "offline", "budget", "disk" -> Words.get("save.failing." + reason);
            case "unreadable" -> {
                // The first is the one: "region/r.0.0.mca (can't be read)".
                String file = s.leftOut().isEmpty() ? "" : s.leftOut().get(0);
                int why = file.lastIndexOf(" (");
                yield why <= 0 ? Words.get("save.failing") : Words.get("save.failing.unreadable", Words.clean(file.substring(0, why), 64));
            }
            default -> Words.get("save.failing");
        };
    }

    /** How saving goes, in one line: the words, and whether something is wrong. */
    record Line(String text, boolean wrong) {}

    /** For the line above the boxes of the Friends screen. */
    static Line saveLine() {
        String failure = ShareSwitch.failure();
        if (!failure.isEmpty()) return new Line(failure, true);
        Status s = seen;
        Phase p = s.phase();
        long total = s.progress().total();
        // The first upload, as soon as it goes: before the world is open to friends, too.
        if (s.save().savedAt() <= 0 && total > 0 && p != Phase.PREPARING) {
            return new Line(Words.get("save.uploading", (int) (s.progress().done() * 100 / total)), false);
        }
        if (ShareSwitch.turning() || p == Phase.PREPARING || p == Phase.WAITING || p == Phase.LOADING && s.save().savedAt() <= 0) {
            return new Line(Words.get("save.ready"), false);
        }
        if (s.save().failing()) {
            return new Line(s.save().behindS() > 0 ? Words.get("save.behind", Times.span(s.save().behindS())) : failing(s), true);
        }
        if (s.save().savedAt() <= 0) return new Line(Words.get("save.never"), false);
        return new Line(Times.saved(s.save().savedAt(), System.currentTimeMillis()), false);
    }

    /** The page after the hosted world closed. */
    static Screen afterClosing(Closing why, String name) {
        Status s = Local.worldsIfMade().status();
        return switch (why) {
            case MOVED, HOSTED_ELSEWHERE -> {
                // The world goes on at the next host: this game joins it there.
                World w = world(s.world());
                if (w == null) yield new NoticePage(hostingNow(name), Ui.worldList());
                ServerData at = Ui.server(Words.clean(w.name(), 64), w.address());
                // This game was the host: another player took the world over, and has it open.
                yield why == Closing.HOSTED_ELSEWHERE ? new MovingPage(at, name, hostingNow(name)) : new MovingPage(at, name, false);
            }
            case RELOAD, RESTORE -> new HostingPage(Ui.title());
            case QUIT -> Ui.title();
            case NOT_SHARED -> new NoticePage(Words.get("ended.not_shared"), Ui.worldList());
            default -> new NoticePage(ended(s).isEmpty() ? Words.get("ended.failed") : ended(s), Ui.worldList());
        };
    }

    static World world(String id) {
        for (World w : Local.worldsIfMade().list()) if (w.id().equals(id)) return w;
        return null;
    }

    /** The world this game hosts now, or null. */
    static World hosted() {
        if (SharedWorld.hosted() == null) return null;
        Status s = Local.worldsIfMade().status();
        return s.phase() == Phase.IDLE || s.phase() == Phase.ENDED ? null : world(s.world());
    }

    /** Why shared worlds can't be had here, in words; empty when they can. */
    static String why(Worlds.Availability a) {
        return switch (a.why()) {
            case MISSING_HOOKS -> Words.get("unavailable.missing_hooks", String.join(", ", a.missing().stream()
                    .map(h -> Words.get("hook." + h.name().toLowerCase(Locale.ROOT))).toList()));
            case NONE -> "";
            default -> Words.get("unavailable." + a.why().name().toLowerCase(Locale.ROOT));
        };
    }

    /**
     * In the pause menu of a shared world this game hosts, the game's button that leaves the world: it
     * would close the world before its last save is sent. Null when there is none to replace.
     */
    public static AbstractWidget pauseQuit(List<? extends GuiEventListener> widgets) {
        if (hosted() == null) return null;
        // The game's own button by its words; else the lowest, where the game puts it.
        String quit = I18n.get("menu.returnToMenu");
        String disconnect = I18n.get("menu.disconnect");
        AbstractWidget lowest = null;
        AbstractWidget games = null;
        for (GuiEventListener one : widgets) {
            if (!(one instanceof Button button)) continue;
            String text = button.getMessage().getString();
            if (games == null && (text.equals(quit) || text.equals(disconnect))) games = button;
            if (lowest == null || Ui.y(button) > Ui.y(lowest)) lowest = button;
        }
        return games != null ? games : lowest;
    }

    /** "Save and quit" in the place of the game's button, waiting for the world's last save. */
    public static Button pauseLeave(AbstractWidget quit) {
        return Ui.button(Ui.x(quit), Ui.y(quit), quit.getWidth(), Words.get("leave.button"), "", () -> {
            Local.worlds().quit();
            Ui.show(new LeavingPage());
        });
    }
}
