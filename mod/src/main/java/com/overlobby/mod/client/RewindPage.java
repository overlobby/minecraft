package com.overlobby.mod.client;

import com.overlobby.core.Worlds.Answer;
import com.overlobby.core.Worlds.Mark;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldPlayers;
import com.overlobby.mod.WorldPlayers.InGame;
import com.overlobby.shared.SavedPlayers;
import com.overlobby.shared.Times;
import com.overlobby.shared.Words;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Rewind: pick a save, then the whole world or one player, then who. Cancel on every step; nothing
 * happens before the last.
 */
final class RewindPage extends Page {
    /** Saves within this many hours are named by how long ago they were. */
    private static final long RECENT_S = 6 * 3600;

    private final String id;
    private volatile List<Mark> marks;
    private volatile boolean failed;
    /** The players the world has a file of, by name; read from the files once. */
    private volatile List<SavedPlayers.Saved> saved = List.of();
    private Mark picked;
    private boolean onePlayer;

    RewindPage(String id, String name, Screen back) {
        super(null, back, Words.get("rewind.title", Words.clean(name, 64)));
        this.id = id;
        Local.worlds().marks(id, a -> Ui.game().execute(() -> {
            marks = a.ok() && a.value() != null ? a.value() : List.of();
            failed = !a.ok();
        }));
        IntegratedServer server = Ui.game().getSingleplayerServer();
        if (server != null) {
            Path world = server.getWorldPath(LevelResource.ROOT);
            Path cache = Ui.game().gameDirectory.toPath().resolve("usercache.json");
            Local.files().execute(() -> {
                List<SavedPlayers.Saved> found = SavedPlayers.of(world, Hosting.LAYOUT, cache, MAX_PLAYERS);
                Ui.game().execute(() -> saved = found);
            });
        }
    }

    /** As many as the page has room for. */
    private static final int MAX_PLAYERS = 12;

    @Override
    Object contents() {
        return Arrays.asList(marks, failed, picked, onePlayer, page, WorldPlayers.inGame(), saved);
    }

    @Override
    int titleY() {
        return picked == null ? 12 : -1;
    }

    @Override
    public void onClose() {
        // Cancel goes a step back, and from the first step back to the page before.
        if (onePlayer) {
            onePlayer = false;
            rebuild();
        } else if (picked != null) {
            picked = null;
            rebuild();
        } else {
            super.onClose();
        }
    }

    @Override
    void build(int left) {
        if (picked == null) {
            pick(left);
        } else if (!onePlayer) {
            what(left);
        } else {
            who(left);
        }
    }

    /** One line of the list of saves: a day's heading, or a row of its saves. */
    private record Line(String heading, List<Mark> saves, int per, boolean today) {}

    /** The saves, by day, in pages of whole lines: every save can be reached. */
    private void pick(int left) {
        int bottom = height - 28;
        centred(bottom, Words.get("cancel"), this::onClose);
        List<Mark> all = marks;
        if (all == null || all.isEmpty() || failed) {
            if (failed) wrong(40, Words.get("failed"), Ui.TEXT);
            else if (all != null) lines(40, Words.get("rewind.none"), Ui.GREY, Ui.TEXT);
            return;
        }
        ZoneId zone = ZoneId.systemDefault();
        long nowS = System.currentTimeMillis() / 1000;
        LocalDate today = Instant.ofEpochSecond(nowS).atZone(zone).toLocalDate();
        Map<LocalDate, List<Mark>> days = new LinkedHashMap<>();
        for (Mark m : all) days.computeIfAbsent(Instant.ofEpochSecond(m.at()).atZone(zone).toLocalDate(), d -> new ArrayList<>()).add(m);
        List<Line> lines = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Mark>> day : days.entrySet()) {
            boolean isToday = day.getKey().equals(today);
            // "Before a rewind" needs the room of two columns.
            boolean wide = isToday || day.getValue().stream().anyMatch(RewindPage::beforeRewind);
            int per = wide ? 2 : 3;
            lines.add(new Line(capital(dayName(day.getKey(), today)), List.of(), per, isToday));
            List<Mark> ms = day.getValue();
            for (int i = 0; i < ms.size(); i += per) lines.add(new Line("", ms.subList(i, Math.min(ms.size(), i + per)), per, isToday));
        }
        // Pages: as many lines as fit above the page button; a page never ends on a heading.
        int room = bottom - ROW - 4 - 28;
        List<List<Line>> pages = new ArrayList<>();
        List<Line> current = new ArrayList<>();
        int used = 0;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            int need = line.saves().isEmpty() ? 12 : ROW;
            int next = line.saves().isEmpty() && i + 1 < lines.size() ? need + ROW : need;
            if (!current.isEmpty() && used + next > room) {
                pages.add(current);
                current = new ArrayList<>();
                used = 0;
                // A day that goes on: its heading again.
                if (!line.saves().isEmpty()) {
                    current.add(headingOf(lines, i));
                    used += 12;
                }
            }
            current.add(line);
            used += need;
        }
        if (!current.isEmpty()) pages.add(current);
        page = Math.min(page, pages.size() - 1);
        int y = 28;
        for (Line line : pages.get(page)) {
            if (line.saves().isEmpty()) {
                int at = y;
                draw(draw -> draw.text(line.heading(), left, at, Ui.GREY));
                y += 12;
                continue;
            }
            int per = line.per();
            int w = (WIDTH - (per - 1) * 10) / per;
            for (int i = 0; i < line.saves().size(); i++) {
                Mark m = line.saves().get(i);
                int x = left + i * (w + 10);
                // The last column takes what dividing left over, so that rows end where the others do.
                int bw = i == per - 1 ? WIDTH - (per - 1) * (w + 10) : w;
                button(x, y, bw, fit(label(m, line.today(), nowS), bw - 8), () -> {
                    picked = m;
                    rebuild();
                });
            }
            y += ROW;
        }
        if (pages.size() > 1) pager(left, bottom - ROW - 4, WIDTH, pages.size() - 1);
    }

    private static Line headingOf(List<Line> lines, int i) {
        for (int j = i; j >= 0; j--) if (lines.get(j).saves().isEmpty()) return lines.get(j);
        return lines.get(0);
    }

    /** The save made just before a rewind: going back to it undoes that rewind. */
    private static boolean beforeRewind(Mark m) {
        return m.kind().equals("rollback");
    }

    private static String dayName(LocalDate day, LocalDate today) {
        if (day.equals(today)) return Words.get("rewind.today");
        if (day.equals(today.minusDays(1))) return Words.get("rewind.yesterday");
        if (day.isAfter(today.minusDays(7))) return day.getDayOfWeek().getDisplayName(TextStyle.FULL, Words.locale());
        return Times.day(day);
    }

    /** Many languages write their weekdays small. */
    private static String capital(String text) {
        return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    /** "10 minutes ago" for a recent save today, else its time. */
    private static String label(Mark m, boolean today, long nowS) {
        if (beforeRewind(m)) return Words.get("rewind.before");
        long ago = nowS - m.at();
        if (today && ago >= 0 && ago < RECENT_S) {
            if (ago < 60) return Words.get("rewind.now");
            // "an hour ago" begins a button: "An hour ago".
            return capital(Words.get("rewind.ago", Times.span(ago)));
        }
        return Times.clock(m.at(), m.at() * 1000, ZoneId.systemDefault());
    }

    /** The save's time in a question: "17:00" today, "yesterday 22:00" or "Tuesday 21:00" before. */
    private static String when(Mark m) {
        if (beforeRewind(m)) return Words.get("rewind.before.inside") + ", " + clockOf(m);
        return clockOf(m);
    }

    private static String clockOf(Mark m) {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime at = Instant.ofEpochSecond(m.at()).atZone(zone);
        LocalDate today = LocalDate.now(zone);
        String clock = Times.clock(m.at(), m.at() * 1000, zone);
        if (at.toLocalDate().equals(today)) return clock;
        String day = dayName(at.toLocalDate(), today);
        return (at.toLocalDate().equals(today.minusDays(1)) ? day.toLowerCase(Locale.ROOT) : day) + " " + clock;
    }

    /** The whole world, or one player. */
    private void what(int left) {
        int y = height / 2 - 34;
        Mark m = picked;
        String question = Words.get("rewind.back_to", when(m));
        draw(draw -> draw.centered(question, width / 2, y, Ui.WHITE));
        pair(left, y + 16, Words.get("rewind.everything"), () -> {
            Local.worlds().rollback(m.seq(), RewindPage::told);
            Ui.show(null);
        }, Words.get("rewind.one_player"), () -> {
            onePlayer = true;
            rebuild();
        });
        int below = lines(y + 46, Words.get("rewind.everything.line"), Ui.GREY, Ui.TEXT);
        centred(below + 10, Words.get("cancel"), this::onClose);
    }

    /** Why it did not rewind, once the core knows: on its own page, over whatever shows now. */
    private static void told(Answer<Boolean> a) {
        if (a.ok()) return;
        String key = switch (a.code()) {
            case "busy" -> "rewind.busy";
            case "no_mark" -> "rewind.gone";
            case "not_saved" -> "rewind.not_saved";
            case "not_hosting" -> "rewind.not_hosting";
            default -> "failed";
        };
        Ui.game().execute(() -> Ui.show(new NoticePage(Words.get(key), Ui.shown())));
    }

    /** Who goes back: the players in the world now, then those the world has saved, played last first. */
    private void who(int left) {
        List<InGame> players = new ArrayList<>(WorldPlayers.inGame());
        for (SavedPlayers.Saved p : saved) {
            if (players.size() >= MAX_PLAYERS) break;
            if (players.stream().noneMatch(x -> x.id().equals(p.id()))) players.add(new InGame(p.id(), p.name()));
        }
        int per = 3;
        int rows = Math.max(1, Math.min((players.size() + per - 1) / per, 4));
        int y = height / 2 - 34 - (rows - 1) * ROW / 2;
        Mark m = picked;
        String question = Words.get("rewind.who", when(m));
        draw(draw -> draw.centered(question, width / 2, y, Ui.WHITE));
        int w = (WIDTH - (per - 1) * 10) / per;
        int shown = Math.min(players.size(), rows * per);
        // A short last row stays in the middle.
        for (int i = 0; i < shown; i++) {
            InGame p = players.get(i);
            int inRow = Math.min(per, shown - i / per * per);
            int x = width / 2 - (inRow * w + (inRow - 1) * 10) / 2 + (i % per) * (w + 10);
            String name = Words.clean(p.name(), 32);
            button(x, y + 16 + (i / per) * ROW, w, fit(name, w - 8), () -> {
                pressedAs("a player");
                Local.worlds().restorePlayer(p.id(), m.seq(), RewindPage::told);
                Ui.show(null);
            });
        }
        int below = lines(y + 16 + rows * ROW + 6, Words.get("rewind.player.line"), Ui.AMBER, Ui.TEXT);
        centred(below + 10, Words.get("cancel"), this::onClose);
    }
}
