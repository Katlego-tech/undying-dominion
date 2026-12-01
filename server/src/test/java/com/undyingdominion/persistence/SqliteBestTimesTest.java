package com.undyingdominion.persistence;

import com.undyingdominion.story.BestTime;
import com.undyingdominion.story.BestTimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteBestTimesTest {

    private static final String TITLE = "A Trial Campaign";

    @TempDir
    Path dir;

    @Test
    void aChapterNeverClearedHasNoBest() {
        assertEquals(OptionalLong.empty(), new SqliteBestTimes(dir.resolve("saves.db")).best(TITLE, "maze"));
    }

    @Test
    void onlyAFasterClearReplacesTheBest() throws Exception {
        Path file = dir.resolve("saves.db");
        BestTimes times = new SqliteBestTimes(file);

        assertTrue(times.offer(clear("maze", 2521, "Ash", "2026-11-30T09:00:00Z")), "the first clear is the best");
        assertEquals(OptionalLong.of(2521), times.best(TITLE, "maze"));

        assertTrue(times.offer(clear("maze", 2384, "Ash, Vesper", "2026-11-30T10:00:00Z")), "faster replaces");
        assertEquals(OptionalLong.of(2384), times.best(TITLE, "maze"));

        assertFalse(times.offer(clear("maze", 2600, "Vesper", "2026-11-30T11:00:00Z")), "slower is kept out");
        assertFalse(times.offer(clear("maze", 2384, "Vesper", "2026-11-30T12:00:00Z")), "a tie is not a new best");
        assertEquals(OptionalLong.of(2384), times.best(TITLE, "maze"));
        assertEquals("Ash, Vesper|2026-11-30T10:00:00Z", holderOf(file, "maze"),
                "the faster clear's players and time are kept with it");
    }

    @Test
    void eachCampaignAndChapterKeepsItsOwnBest() {
        BestTimes times = new SqliteBestTimes(dir.resolve("saves.db"));
        times.offer(clear("maze", 2521, "Ash", "2026-11-30T09:00:00Z"));
        times.offer(clear("hive", 3100, "Ash", "2026-11-30T09:00:00Z"));
        times.offer(new BestTime("Another Campaign", "maze", 900, "Ash", Instant.parse("2026-11-30T09:00:00Z")));

        assertEquals(OptionalLong.of(2521), times.best(TITLE, "maze"));
        assertEquals(OptionalLong.of(3100), times.best(TITLE, "hive"));
        assertEquals(OptionalLong.of(900), times.best("Another Campaign", "maze"));
    }

    @Test
    void bestsOutliveTheConnectionThatWroteThem() {
        Path file = dir.resolve("saves.db");
        new SqliteBestTimes(file).offer(clear("maze", 2521, "Ash", "2026-11-30T09:00:00Z"));

        assertEquals(OptionalLong.of(2521), new SqliteBestTimes(file).best(TITLE, "maze"));
    }

    @Test
    void anOldDatabaseGainsTheTable() throws Exception {
        Path file = dir.resolve("saves.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file); Statement s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE saves (
                        name           TEXT    PRIMARY KEY,
                        campaign_title TEXT    NOT NULL,
                        chapter        INTEGER NOT NULL,
                        format         INTEGER NOT NULL,
                        saved_at       TEXT    NOT NULL,
                        state          TEXT    NOT NULL
                    )""");
            s.executeUpdate("INSERT INTO saves VALUES ('crypt', 'A Trial Campaign', 2, 1, '2026-10-18T09:00:00Z', '{}')");
        }
        BestTimes times = new SqliteBestTimes(file);

        assertEquals(OptionalLong.empty(), times.best(TITLE, "maze"));
        assertTrue(times.offer(clear("maze", 2521, "Ash", "2026-11-30T09:00:00Z")));
        assertEquals(OptionalLong.of(2521), times.best(TITLE, "maze"));
        assertEquals(1, new SqliteSaveDao(file).list().size(), "the old save is still there");
        assertEquals("crypt", new SqliteSaveDao(file).list().get(0).name());
    }

    @Test
    void anUnusableDatabaseFailsLoudly() {
        BestTimes times = new SqliteBestTimes(dir.resolve("no/such/folder/saves.db"));
        assertThrows(SaveStoreException.class, () -> times.best(TITLE, "maze"));
        assertThrows(SaveStoreException.class, () -> times.offer(clear("maze", 2521, "Ash", "2026-11-30T09:00:00Z")));
    }

    private static BestTime clear(String chapterId, long tenths, String players, String setAt) {
        return new BestTime(TITLE, chapterId, tenths, players, Instant.parse(setAt));
    }

    private static String holderOf(Path file, String chapterId) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
             PreparedStatement select = c.prepareStatement(
                     "SELECT players, set_at FROM best_times WHERE campaign_title = ? AND chapter_id = ?")) {
            select.setString(1, TITLE);
            select.setString(2, chapterId);
            try (ResultSet row = select.executeQuery()) {
                assertTrue(row.next());
                return row.getString("players") + "|" + row.getString("set_at");
            }
        }
    }
}
