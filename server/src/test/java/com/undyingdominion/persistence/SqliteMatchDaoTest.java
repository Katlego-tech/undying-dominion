package com.undyingdominion.persistence;

import com.undyingdominion.match.MatchResult;
import com.undyingdominion.match.Standing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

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

    private static MatchResult result(String playedAt, String winner) {
        return new MatchResult("arena", "arena", Instant.parse(playedAt), 74, winner, List.of(
                new Standing("Vesper", 10, 2, 2, true),
                new Standing("Corvin", 2, 2, 0, false)));
    }
}
