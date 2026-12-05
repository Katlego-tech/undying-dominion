package com.undyingdominion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerOptionsTest {

    @Test
    void everythingHasADefault() {
        ServerOptions options = ServerOptions.parse(new String[0]);

        assertEquals(ServerOptions.DEFAULT_PORT, options.port());
        assertEquals(ServerOptions.DEFAULT_MAP, options.mapLocation());
        assertEquals(ServerOptions.DEFAULT_MAX_PLAYERS, options.maxPlayers());
        assertNull(options.seed());
        assertTrue(options.wildCreatures());
        assertTrue(options.dashboard());
        assertEquals(ServerOptions.DEFAULT_DB, options.database());
    }

    @Test
    void readsEveryFlag() {
        ServerOptions options = ServerOptions.parse(
                new String[]{"-p", "6000", "-m", "maps/arena.properties", "-mc", "4", "--seed", "42", "--no-wild", "--plain"});

        assertEquals(6000, options.port());
        assertEquals("maps/arena.properties", options.mapLocation());
        assertEquals(4, options.maxPlayers());
        assertEquals(42L, options.seed());
        assertFalse(options.wildCreatures());
        assertFalse(options.dashboard());
    }

    @Test
    void readsWhereSavesAreKept() {
        assertEquals("/tmp/elsewhere.db", ServerOptions.parse(new String[]{"--db", "/tmp/elsewhere.db"}).database());
        assertThrows(IllegalArgumentException.class, () -> ServerOptions.parse(new String[]{"--db"}));
    }

    @Test
    void rejectsAnUnknownFlag() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ServerOptions.parse(new String[]{"-s", "2"}));
        assertEquals("Unknown option: -s", e.getMessage());
    }

    @Test
    void rejectsAPortOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> ServerOptions.parse(new String[]{"-p", "70000"}));
        assertThrows(IllegalArgumentException.class, () -> ServerOptions.parse(new String[]{"-p"}));
    }

    @Test
    void aMatchDominionIsSingleModeOnItsMap() {
        ServerOptions match = ServerOptions.parse(new String[]{"--match", "10"});
        assertEquals(10, match.matchMinutes());
        assertEquals(ServerOptions.DEFAULT_MAP, match.mapLocation(), "on the default map when none is given");
        assertFalse(match.hub(), "a match Dominion is not a hub");
        assertEquals(0, ServerOptions.parse(new String[0]).matchMinutes(), "no matches unless asked for");
        assertEquals(0, match.hubMatchMinutes(), "a single-mode server has no hub match world");
    }

    @Test
    void aPlainStartRunsTenMinuteMatchesUnlessToldOtherwise() {
        assertEquals(10, ServerOptions.parse(new String[0]).hubMatchMinutes());
        assertEquals(1, ServerOptions.parse(new String[]{"--match-minutes", "1"}).hubMatchMinutes());
        assertEquals(60, ServerOptions.parse(new String[]{"--match-minutes", "60"}).hubMatchMinutes());
        ServerOptions off = ServerOptions.parse(new String[]{"--match-minutes", "0"});
        assertEquals(0, off.hubMatchMinutes(), "0 leaves the match world out");
        assertTrue(off.hub(), "still a hub");
        assertEquals(0, off.matchMinutes(), "and not a match server");
    }

    @Test
    void matchMinutesOutOfRangeIsRefused() {
        for (String raw : new String[]{"61", "-1", "ten"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ServerOptions.parse(new String[]{"--match-minutes", raw}), raw);
            assertEquals("--match-minutes takes 0 to 60 minutes", e.getMessage());
        }
    }

    @Test
    void matchMinutesIsOnlyForAPlainStart() {
        String[][] singleMode = {
                {"--match", "5", "--match-minutes", "3"},
                {"--match-minutes", "3", "--campaign", "story/arc1"},
                {"--match-minutes", "3", "--resume", "Lin-auto"},
                {"--match-minutes", "3", "-m", "maps/arena.properties"},
        };
        for (String[] args : singleMode) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ServerOptions.parse(args), String.join(" ", args));
            assertEquals("--match-minutes is for a plain start, which runs every mode", e.getMessage());
        }
    }

    @Test
    void teamsTakeOneToFourWithAMatch() {
        assertEquals(1, ServerOptions.parse(new String[]{"--match", "10"}).teams(), "no teams unless asked for");
        assertEquals(1, ServerOptions.parse(new String[0]).teams());
        for (int size = 1; size <= 4; size++) {
            assertEquals(size, ServerOptions.parse(new String[]{"--match", "10", "--teams", String.valueOf(size)}).teams());
        }
        for (String bad : new String[]{"0", "5", "two", "-1"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> ServerOptions.parse(new String[]{"--match", "10", "--teams", bad}), bad);
            assertEquals("--teams takes 1 to 4", e.getMessage());
        }
        IllegalArgumentException alone = assertThrows(IllegalArgumentException.class,
                () -> ServerOptions.parse(new String[]{"--teams", "2"}));
        assertEquals("--teams needs --match", alone.getMessage());
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> ServerOptions.parse(new String[]{"--match", "10", "--teams"}));
        assertEquals("Missing value for option: --teams", missing.getMessage());
    }
}
