package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.Role;
import com.overlobby.shared.Friends.Friend;
import com.overlobby.shared.FriendsLayout.Box;
import com.overlobby.shared.FriendsLayout.Crowd;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FriendsTest {
    private static final Person ANNA = person("Anna");
    private static final Person BEN = person("Ben");
    private static final Person CARA = person("Cara");

    private static Person person(String name) {
        return new Person(UUID.nameUUIDFromBytes(name.getBytes()), name);
    }

    private static Member member(Person p, int order) {
        return new Member("m-" + p.name(), p.name(), order == 0 ? Role.OWNER : Role.TRUSTED, order, List.of(p.id()));
    }

    private static List<String> names(List<Friend> of) {
        return of.stream().map(Friend::name).toList();
    }

    @Test
    void notSharedOnlyTheHostCanOpenIt() {
        Friends f = Friends.of(ANNA, List.of(BEN, CARA), List.of(), "", List.of());
        assertEquals(List.of("Ben", "Cara"), names(f.join()));
        assertEquals(List.of("Anna"), names(f.share()));
        assertTrue(f.share().get(0).hosting() && f.share().get(0).me());
    }

    @Test
    void whoHostsIsFirstThenWhoPlays() {
        // Ben hosts Anna's world; Dex plays, Anna and Kit are away.
        Person kit = person("Kit");
        Person dex = person("Dex");
        List<Member> members = List.of(member(dex, 3), member(ANNA, 0), member(kit, 2), member(BEN, 1));
        Friends f = Friends.of(BEN, List.of(CARA, dex), members, "m-Ben", List.of("m-Dex"));
        assertEquals(List.of("Ben", "Dex", "Anna", "Kit"), names(f.share()));
        assertEquals(List.of("Cara"), names(f.join()));
        assertTrue(f.share().get(1).here());
        assertFalse(f.share().get(2).here());
    }

    @Test
    void anUnknownAccountIsNotOnBothSides() {
        Member twice = new Member("m-Ben", "Benjamin", Role.TRUSTED, 1, List.of(BEN.id(), CARA.id()));
        Friends f = Friends.of(ANNA, List.of(BEN, CARA), List.of(member(ANNA, 0), twice), "", List.of());
        assertTrue(f.join().isEmpty());
        assertEquals(List.of("Anna", "Ben"), names(f.share()));

        // No account known: only the core's word that they are here.
        Member unknown = new Member("m-Kai", "Kai", Role.TRUSTED, 2);
        Friend kai = Friends.of(ANNA, List.of(), List.of(member(ANNA, 0), unknown), "m-Anna", List.of("m-Kai")).share().get(1);
        assertNull(kai.id());
        assertTrue(kai.here());
    }

    @Test
    void nothingOverlapsOnAnyScreen() {
        for (int width = 320; width <= 960; width += 7) {
            for (int height = 240; height <= 540; height += 7) {
                for (boolean row : new boolean[] {false, true}) {
                    FriendsLayout l = FriendsLayout.of(width, height, row, true, false);
                    assertTrue(l.join().x() >= 6 && l.share().right() <= width - 6);
                    assertTrue(l.join().right() < l.share().x());
                    assertTrue(l.join().y() >= 32);
                    assertTrue(l.join().bottom() < l.row() && l.row() <= l.bottom());
                    assertTrue(l.bottom() + 20 <= height);
                    for (int waiting = 0; waiting <= 5; waiting++) {
                        Box people = l.join().people(l.join().narrow() ? 2 : 1);
                        int shown = FriendsLayout.waitingShown(people, waiting);
                        assertTrue(waiting == 0 || shown > 0);
                        Box rest = people.below(shown * FriendsLayout.waitingHeight(people));
                        for (int n = 1; n <= 40; n++) fits(rest, Crowd.of(rest, n), n);
                        int missed = FriendsLayout.missedShown(people, shown, 10, 0);
                        assertTrue((shown + missed) * FriendsLayout.waitingHeight(people) <= people.height());
                        // Who got no answer never takes the place of those who play.
                        for (int n = 1; n <= 12; n++) {
                            missed = FriendsLayout.missedShown(people, shown, 10, n);
                            assertTrue(missed == 0 || Crowd.of(people.below((shown + missed) * FriendsLayout.waitingHeight(people)), n).pages() > 0);
                        }
                    }
                }
            }
        }
    }

    @Test
    void oneBoxUntilThereAreCoHosts() {
        for (int width = 320; width <= 960; width += 7) {
            for (int height = 240; height <= 540; height += 7) {
                for (boolean row : new boolean[] {false, true}) {
                    for (boolean asks : new boolean[] {false, true}) {
                        FriendsLayout l = FriendsLayout.of(width, height, row, false, asks);
                        assertNull(l.share());
                        assertTrue(l.join().x() >= 6 && l.join().right() <= width - 6 && l.join().y() >= 32);
                        assertTrue(l.join().bottom() < (l.offer() != null ? l.offer().y() : l.row()));
                        // The game's own window has room, but not with a guest's row too.
                        assertEquals(asks && (!row || height >= 264), l.offer() != null);
                        if (l.offer() != null) {
                            assertTrue(l.offer().bottom() < l.row());
                            // Under the question, and under the line after it.
                            assertTrue(l.offer().button() >= l.offer().y() + (l.roomyOffer() ? 30 : 18));
                        }
                        assertTrue(l.row() <= l.bottom() && l.bottom() + 20 <= height);
                        // Whoever plays still shows.
                        Box people = l.join().people(1);
                        for (int n = 1; n <= 8; n++) {
                            assertTrue(Crowd.of(people, n).pages() > 0);
                            fits(people, Crowd.of(people, n), n);
                        }
                    }
                }
            }
        }
    }

    private static void fits(Box in, Crowd crowd, int count) {
        if (crowd.pages() == 0) return;
        assertTrue(crowd.pages() * crowd.perPage() >= count);
        List<Box> cells = new ArrayList<>();
        for (int i = 0; i < Math.min(count, crowd.perPage()); i++) cells.add(crowd.cell(i));
        for (Box c : cells) {
            assertTrue(c.x() >= in.x() && c.right() <= in.right() && c.y() >= in.y() && c.bottom() <= in.bottom(), in + " " + c);
            if (crowd.pages() > 1) assertTrue(c.bottom() <= crowd.pager());
            for (Box o : cells) {
                assertTrue(c == o || c.right() <= o.x() || o.right() <= c.x() || c.bottom() <= o.y() || o.bottom() <= c.y());
            }
        }
        if (crowd.pages() > 1) assertTrue(crowd.pager() + 13 <= in.bottom());
    }

    @Test
    void headsUpToSixThenPagesOfEight() {
        Box wide = FriendsLayout.of(480, 270, true, true, false).join().people(1);
        assertTrue(Crowd.of(wide, 6).heads());
        assertEquals(3, Crowd.of(wide, 6).columns());
        // Without a guest's row there is room for more.
        Box more = FriendsLayout.of(480, 270, false, true, false).join().people(1);
        Crowd many = Crowd.of(more, 20);
        assertFalse(many.heads());
        assertEquals(8, many.perPage());
        assertEquals(3, many.pages());
        assertEquals(1, Crowd.of(more, 7).pages());

        Box small = FriendsLayout.of(320, 240, true, true, false).join().people(2);
        assertTrue(Crowd.of(small, 2).heads());
        assertEquals(1, Crowd.of(small, 7).columns());
        assertTrue(Crowd.of(small, 7).perPage() >= 2);
    }

    @Test
    void longPlayIsOneSitting() {
        LongPlay play = new LongPlay();
        long minute = 60_000;
        assertNull(play.look(List.of(BEN), 0));
        assertNull(play.look(List.of(BEN, CARA), 10 * minute));
        assertEquals(BEN, play.look(List.of(CARA, BEN), 30 * minute));
        // Left and came back: from the start.
        assertEquals(CARA, play.look(List.of(CARA), 31 * minute));
        assertNull(play.look(List.of(BEN), 32 * minute));
    }

    @Test
    void aSuggestionIsRememberedWithTheRest(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("settings.properties");
        Settings settings = new Settings(file, Runnable::run, false);
        settings.ask(true);
        assertFalse(settings.suggested("play /saves/Our base"));
        settings.suggest("play /saves/Our base");
        assertFalse(Files.readString(file).contains("Our base"));
        Settings again = new Settings(file, Runnable::run, false);
        assertTrue(again.suggested("play /saves/Our base"));
        assertFalse(again.suggested("leave /saves/Our base"));
        assertTrue(again.ask());
    }

    @Test
    void aWorldGoesOnlineAgainUntilTheHostGoesOffline(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("settings.properties");
        Settings settings = new Settings(file, Runnable::run, false);
        settings.suggest("play /saves/Our base");
        assertFalse(settings.online("/saves/Our base 1"));
        settings.online("/saves/Our base 1", true);
        assertFalse(Files.readString(file).contains("Our base"));
        Settings again = new Settings(file, Runnable::run, false);
        assertTrue(again.online("/saves/Our base 1"));
        assertFalse(again.online("/saves/Our base 2"));
        again.online("/saves/Our base 1", false);
        Settings last = new Settings(file, Runnable::run, false);
        assertFalse(last.online("/saves/Our base 1"));
        assertTrue(last.suggested("play /saves/Our base"));
    }
}
