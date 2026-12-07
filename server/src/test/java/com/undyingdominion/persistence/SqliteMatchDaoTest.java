package com.undyingdominion.persistence;

import com.undyingdominion.match.MatchResult;
import com.undyingdominion.match.Standing;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code match_results} (docs/design/matches.md §6), in the same file as the saves. */
class SqliteMatchDaoTest {

    @TempDir
    Path dir;

    @Test
    void aRecordedMatchReadsBackEqualAndADrawHasNoWinner() {
        MatchDao dao = new SqliteMatchDao(dir.resolve("dominion.db"));
        MatchResult won = result("2026-11-29T09:00:00Z", "Vesper");
        MatchResult drawn = result("2026-11-29T09:20:00Z", null);

        dao.record(won);
        dao.record(drawn);

        assertEquals(List.of(drawn, won), dao.recent(10), "newest first");
        assertEquals(List.of(drawn), dao.recent(1));
    }

    @Test
    void resultsAndSavesShareOneFile() {
        Path file = dir.resolve("dominion.db");
        new SqliteMatchDao(file).record(result("2026-11-29T09:00:00Z", "Vesper"));

        SaveDao saves = new SqliteSaveDao(file);
        assertTrue(saves.list().isEmpty(), "the saves table is untouched");
        assertEquals(1, new SqliteMatchDao(file).recent(10).size());
    }

    /** #24: a row written before teams still reads; a team match's standings are the object, read back with their teams. */
    @Test
    void readsSoloAndTeamStandings() throws SQLException {
        Path file = dir.resolve("dominion.db");
        MatchDao dao = new SqliteMatchDao(file);
        MatchResult solo = result("2026-11-29T09:00:00Z", "Vesper");
        dao.record(solo);
        MatchResult teams = new MatchResult("arena", "arena", Instant.parse("2026-11-29T10:00:00Z"), 312, "Team Dusk", List.of(
                new Standing("Vesper", 7, 3, 1, true, 1), new Standing("Brann", 5, 1, 1, false, 1),
                new Standing("Corvin", 4, 4, 0, false, 2), new Standing("Ilse", 2, 2, 0, false, 2)), 2);
        dao.record(teams);

        assertEquals(List.of(teams, solo), dao.recent(10));
        List<String> stored = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             ResultSet rows = connection.createStatement().executeQuery("SELECT standings FROM match_results ORDER BY id")) {
            while (rows.next()) stored.add(rows.getString(1));
        }
        assertTrue(stored.get(0).startsWith("["), "without teams, the plain array as before: " + stored.get(0));
        assertEquals(Set.of("name", "score", "kills", "commanderKills", "in"),
                new JSONArray(stored.get(0)).getJSONObject(0).keySet(), "and its rows as before, with no team");
        JSONObject object = new JSONObject(stored.get(1));
        assertEquals(2, object.getInt("teamSize"));
        JSONObject first = object.getJSONArray("rows").getJSONObject(0);
        assertEquals(Set.of("name", "team", "score", "kills", "commanderKills", "in"), first.keySet());
        assertEquals(1, first.getInt("team"));
    }

    @Test
    void aDatabaseWrittenBeforeTeamsReads() throws SQLException {
        Path file = dir.resolve("old.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file)) {
            connection.createStatement().execute("""
                    CREATE TABLE match_results (id INTEGER PRIMARY KEY AUTOINCREMENT, host TEXT NOT NULL, map TEXT NOT NULL,
                    played_at TEXT NOT NULL, seconds INTEGER NOT NULL, winner TEXT, standings TEXT NOT NULL)""");
            connection.createStatement().execute("INSERT INTO match_results (host, map, played_at, seconds, winner, standings) "
                    + "VALUES ('arena', 'arena', '2026-11-29T09:00:00Z', 74, 'Vesper', "
                    + "'[{\"name\":\"Vesper\",\"score\":10,\"kills\":2,\"commanderKills\":2,\"in\":true},"
                    + "{\"name\":\"Corvin\",\"score\":2,\"kills\":2,\"commanderKills\":0,\"in\":false}]')");
        }
        assertEquals(List.of(result("2026-11-29T09:00:00Z", "Vesper")), new SqliteMatchDao(file).recent(10));
    }

    private static MatchResult result(String playedAt, String winner) {
        return new MatchResult("arena", "arena", Instant.parse(playedAt), 74, winner, List.of(
                new Standing("Vesper", 10, 2, 2, true),
                new Standing("Corvin", 2, 2, 0, false)));
    }
}
