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
                // A guest's address ends; a shared world's doesn't, and only that one shows its size.
                for (int way = 0; way < 5; way++) {
                    boolean size = way == 4;
                    int guest = size ? 0 : way % 3;
                    for (int lines = 0; lines <= 4; lines++) {
                        for (int waiting = 0; waiting <= 5; waiting++) {
                            for (int playing = 0; playing <= 12; playing += 3) {
                                check(width, height, lines, size, guest, waiting, playing);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void check(int width, int height, int lines, boolean size, int guest, int waiting, int playing) {
        FriendsLayout l = FriendsLayout.of(width, height, lines, FriendsLayout.wanted(waiting, playing), size, 1, guest);
        Box people = l.people();
        assertTrue(l.title() >= 6 && l.title() + 9 < l.lines());
        assertTrue(l.lines() + lines * FriendsLayout.LINE <= people.y());
        assertTrue(people.x() >= 6 && people.right() <= width - 6 && people.bottom() <= l.size());
        assertTrue(l.size() + (size ? FriendsLayout.SIZE : 0) <= l.button());
        assertTrue(l.button() + 20 < l.address() && l.address() + FriendsLayout.LINE <= l.guest());
        assertTrue(l.guest() + guest * FriendsLayout.LINE <= l.bottom() + 2);
        assertTrue(l.bottom() + 20 <= height - 6, width + "x" + height + " " + l);
        int shown = FriendsLayout.waitingShown(people, waiting);
        assertTrue(waiting == 0 || shown > 0);
        // Whoever plays still shows, unless others wait.
        if (waiting == 0 && playing > 0) assertTrue(Crowd.of(people, playing).pages() > 0);
        Box rest = people.below(shown * FriendsLayout.ROW);
        for (int n = 1; n <= 40; n++) fits(rest, Crowd.of(rest, n), n);
        int missed = FriendsLayout.missedShown(people, shown, 10, 0);
        assertTrue((shown + missed) * FriendsLayout.ROW <= people.height());
        // Who got no answer never takes the place of those who play.
        for (int n = 1; n <= 12; n++) {
            missed = FriendsLayout.missedShown(people, shown, 10, n);
            assertTrue(missed == 0 || Crowd.of(people.below((shown + missed) * FriendsLayout.ROW), n).pages() > 0);
        }
    }

    @Test
    void onlyAsTallAsWhatIsInIt() {
        FriendsLayout nobody = FriendsLayout.of(480, 300, 0, FriendsLayout.wanted(0, 0), false, 1, 1);
        FriendsLayout two = FriendsLayout.of(480, 300, 0, FriendsLayout.wanted(0, 2), false, 1, 1);
        assertEquals(0, nobody.people().height());
        assertTrue(nobody.title() > two.title() && nobody.bottom() < two.bottom());
        assertTrue(Math.abs(nobody.title() - (300 - nobody.bottom() - 20)) <= 3, "in the middle");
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
        for (int width : new int[] {320, 480}) {
            Box six = FriendsLayout.of(width, 240, 1, FriendsLayout.wanted(0, 6), false, 1, 1).people();
            assertTrue(Crowd.of(six, 6).heads());
            Box seven = FriendsLayout.of(width, 270, 0, FriendsLayout.wanted(0, 7), false, 1, 1).people();
            assertFalse(Crowd.of(seven, 7).heads());
            assertEquals(1, Crowd.of(seven, 7).pages());
            Box many = FriendsLayout.of(width, 270, 0, FriendsLayout.wanted(0, 20), false, 1, 1).people();
            assertEquals(8, Crowd.of(many, 20).perPage());
            assertEquals(3, Crowd.of(many, 20).pages());
        }
    }

    @Test
    void aWorldGoesOnlineAgainUntilTheHostGoesOffline(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("settings.properties");
        Settings settings = new Settings(file, Runnable::run, false);
        assertFalse(settings.online("/saves/Our base 1"));
        settings.online("/saves/Our base 1", true);
        assertFalse(Files.readString(file).contains("Our base"));
        Settings again = new Settings(file, Runnable::run, false);
        assertTrue(again.online("/saves/Our base 1"));
        assertFalse(again.online("/saves/Our base 2"));
        again.online("/saves/Our base 1", false);
        Settings last = new Settings(file, Runnable::run, false);
        assertFalse(last.online("/saves/Our base 1"));
    }

    @Test
    void theTipIsSeenOnce(@TempDir Path folder) {
        Path file = folder.resolve("settings.properties");
        Settings settings = new Settings(file, Runnable::run, false);
        assertFalse(settings.tipSeen());
        settings.sawTip();
        settings.ask(true);
        Settings again = new Settings(file, Runnable::run, false);
        assertTrue(again.tipSeen());
        assertTrue(again.ask());
    }
}
