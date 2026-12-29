package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WaypointsTest {
    private static final String WORLD = "0a1b2c3d4e5f60718293a4b5c6d7e8f9";
    private static final String HOUSE = at("House", 10);
    private static final String CAVE = at("Cave", 20);
    private static final String FARM = at("Farm", 30);

    @TempDir Path game;
    private Path joined;
    private Path hosted;

    private static String at(String name, int x) {
        return "waypoint:" + name + ":H:" + x + ":64:5:3:false:0:gui.xaero_default:false:0:0:false";
    }

    @BeforeEach
    void folders() throws IOException {
        Files.createDirectories(game.resolve("saves"));
        Path map = game.resolve("xaero/minimap");
        joined = map.resolve(Waypoints.folderOfAddress("cozy-otter-4821.play.example.com:25565")).resolve("dim%0/mw0,4,0_1.txt");
        hosted = map.resolve(Waypoints.folderOfSave("Our_base [2]")).resolve("dim%0/waypoints.txt");
        Files.createDirectories(joined.getParent());
        Files.createDirectories(hosted.getParent());
    }

    /** As the game does: a new one each time, since the game may have been closed in between. */
    private List<String> play(Path at, String other) throws IOException {
        Waypoints w = new Waypoints(game.resolve("saves"), WORLD);
        List<String> result = w.arrive(at, Files.exists(at) ? Waypoints.read(at) : List.of(), other);
        Files.write(at, result);
        w.stay(at, result);
        return result;
    }

    private void leaveWith(Path at, String... waypoints) throws IOException {
        Files.write(at, List.of(waypoints));
        new Waypoints(game.resolve("saves"), WORLD).stay(at, List.of(waypoints));
    }

    @Test
    void theyFollowTheWorldBothWays() throws IOException {
        play(joined, "");
        leaveWith(joined, HOUSE, CAVE);
        assertEquals(List.of(HOUSE, CAVE), play(hosted, ""));
        // While hosting: one deleted, one new.
        leaveWith(hosted, HOUSE, FARM);
        assertEquals(List.of(HOUSE, FARM), play(joined, ""));
        leaveWith(joined);
        assertEquals(List.of(), play(hosted, ""));
    }

    @Test
    void whatWasThereBeforeIsKept() throws IOException {
        Files.write(joined, List.of("#", "sets:gui.xaero_default:Other", HOUSE));
        Files.write(hosted, List.of(CAVE, HOUSE.replace(":3:", ":4:")));
        // The first time this version runs is a hand-over: the other folder was never seen.
        assertEquals(List.of(HOUSE, CAVE), play(hosted, joined.getParent().getParent().getFileName().toString()));
        assertEquals(List.of(HOUSE, CAVE), play(joined, ""));
    }

    @Test
    void severalMapsOfOneAddressAreNotGuessedAt() throws IOException {
        Files.write(joined, List.of(HOUSE));
        Files.write(joined.resolveSibling("mw9,4,9_1.txt"), List.of(CAVE));
        assertEquals(List.of(), play(hosted, joined.getParent().getParent().getFileName().toString()));
    }

    @Test
    void whatChangedWithoutThisModCounts() throws IOException {
        play(joined, "");
        leaveWith(joined, HOUSE, CAVE);
        play(hosted, "");
        String red = HOUSE.replace(":3:", ":4:");
        Files.write(joined, List.of(red, FARM));
        // The cave is only missing, which may not be the player's doing.
        assertEquals(List.of(red, CAVE, FARM), play(joined, ""));
    }

    @Test
    void theyOutliveTheSave() throws IOException {
        leaveWith(joined, HOUSE);
        play(hosted, "");
        // The save is deleted, and the minimap's file with it; then the world is downloaded again.
        Files.delete(hosted);
        assertEquals(List.of(HOUSE), play(hosted, ""));
        assertEquals(List.of(HOUSE), play(joined, ""));
    }

    @Test
    void worldsWithOneAddressByTurnsStayApart() throws IOException {
        leaveWith(joined, HOUSE);
        Waypoints second = new Waypoints(game.resolve("saves"), "f".repeat(32));
        assertEquals(List.of(), second.arrive(joined, Waypoints.read(joined), ""));
        Files.write(joined, List.of(CAVE));
        second.stay(joined, List.of(CAVE));
        assertEquals(List.of(HOUSE), play(joined, ""));
    }

    @Test
    void oneLatestDeath() throws IOException {
        String death = at("gui.xaero_deathpoint", 1).replace(":false:0:", ":false:1:");
        leaveWith(joined, death);
        Files.write(hosted, List.of(death.replace(":1:64:", ":2:64:")));
        assertEquals(List.of(death), play(hosted, ""));
    }

    @Test
    void dimensionsStayApart() throws IOException {
        leaveWith(joined, HOUSE);
        Path nether = hosted.getParent().resolveSibling("dim%-1").resolve("waypoints.txt");
        Files.createDirectories(nether.getParent());
        assertEquals(List.of(), play(nether, ""));
        assertEquals(List.of(HOUSE), play(hosted, ""));
    }

    @Test
    void namesAsTheMinimapWritesThem() {
        assertEquals("Our%us%base %lb%2%rb%", Waypoints.folderOfSave("Our_base [2]"));
        assertEquals("Multiplayer_a.example.com", Waypoints.folderOfAddress("a.example.com.:25565"));
        assertThrows(IOException.class, () -> new Waypoints(game, "../x"));
    }
}
