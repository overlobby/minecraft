package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SavedPlayersTest {
    @TempDir
    Path dir;

    private static final UUID ANNA = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID BEN = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final UUID NOBODY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private void player(Path world, UUID id, long modified) throws Exception {
        Path f = world.resolve("players/data/" + id + ".dat");
        Files.createDirectories(f.getParent());
        Files.write(f, new byte[] {1});
        Files.setLastModifiedTime(f, FileTime.fromMillis(modified));
    }

    @Test
    void thePlayersTheSaveHasThatThisGameKnowsPlayedLastFirst() throws Exception {
        Path world = dir.resolve("world");
        player(world, ANNA, 1_000_000);
        player(world, BEN, 2_000_000);
        player(world, NOBODY, 3_000_000);
        Files.writeString(world.resolve("players/data/notes.dat"), "not a player");
        Path cache = dir.resolve("usercache.json");
        Files.writeString(cache, "[{\"name\":\"Anna\",\"uuid\":\"" + ANNA + "\",\"expiresOn\":\"2027-01-01 00:00:00 +0000\"},"
                + "{\"name\":\"Ben\\u00a7c\",\"uuid\":\"" + BEN + "\"},{\"name\":\"x\",\"uuid\":\"no\"}]");
        List<SavedPlayers.Saved> got = SavedPlayers.of(world, LevelDat.Layout.SINGLEPLAYER_UUID, cache, 12);
        assertEquals(List.of(BEN, ANNA), got.stream().map(SavedPlayers.Saved::id).toList(), "one this game never saw has no name");
        assertEquals("Anna", got.get(1).name());
        assertTrue(!got.get(0).name().contains("\u00a7"), got.get(0).name());
        assertEquals(1, SavedPlayers.of(world, LevelDat.Layout.SINGLEPLAYER_UUID, cache, 1).size());
        assertEquals(List.of(), SavedPlayers.of(world, LevelDat.Layout.PLAYER_TAG, cache, 12), "another version's folder");
    }

    @Test
    void nothingWithoutACacheOrWithABrokenOne() throws Exception {
        Path world = dir.resolve("world");
        player(world, ANNA, 1_000_000);
        assertEquals(List.of(), SavedPlayers.of(world, LevelDat.Layout.SINGLEPLAYER_UUID, dir.resolve("none.json"), 12));
        Path cache = dir.resolve("usercache.json");
        Files.writeString(cache, "[{\"name\":");
        assertEquals(List.of(), SavedPlayers.of(world, LevelDat.Layout.SINGLEPLAYER_UUID, cache, 12));
        Files.writeString(cache, "{}");
        assertEquals(List.of(), SavedPlayers.of(world, LevelDat.Layout.SINGLEPLAYER_UUID, cache, 12));
    }
}
