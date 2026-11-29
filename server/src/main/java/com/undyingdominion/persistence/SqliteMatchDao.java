package com.undyingdominion.persistence;

import com.undyingdominion.match.MatchResult;
import com.undyingdominion.match.Standing;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Match results in the same SQLite file as saves, one row per match with the standings as JSON
 * (docs/design/matches.md §6). Each call opens its own connection, as {@link SqliteSaveDao} does.
 */
public final class SqliteMatchDao implements MatchDao {

    private static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS match_results (
              id         INTEGER PRIMARY KEY AUTOINCREMENT,
              host       TEXT    NOT NULL,      -- the hosting Dominion's name: the --map file's name
              map        TEXT    NOT NULL,
              played_at  TEXT    NOT NULL,      -- ISO-8601 UTC
              seconds    INTEGER NOT NULL,
              winner     TEXT,                  -- null for a draw
              standings  TEXT    NOT NULL       -- JSON array of {name, score, kills, commanderKills, in}
            )""";

    private final String url;

    public SqliteMatchDao(Path database) {
        this.url = "jdbc:sqlite:" + database;
    }

    @Override
    public void record(MatchResult result) {
        String sql = "INSERT INTO match_results (host, map, played_at, seconds, winner, standings) VALUES (?, ?, ?, ?, ?, ?)";
        try (Connection connection = open(); PreparedStatement insert = connection.prepareStatement(sql)) {
            insert.setString(1, result.host());
            insert.setString(2, result.map());
            insert.setString(3, result.playedAt().toString());
            insert.setInt(4, result.seconds());
            insert.setString(5, result.winner());
            insert.setString(6, standingsJson(result.standings()));
            insert.executeUpdate();
        } catch (SQLException e) {
            throw new SaveStoreException(e.getMessage(), e);
        }
    }

    @Override
    public List<MatchResult> recent(int limit) {
        try (Connection connection = open();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT host, map, played_at, seconds, winner, standings FROM match_results ORDER BY id DESC LIMIT ?")) {
            select.setInt(1, limit);
            try (ResultSet rows = select.executeQuery()) {
                List<MatchResult> results = new ArrayList<>();
                while (rows.next()) {
                    results.add(new MatchResult(rows.getString("host"), rows.getString("map"),
                            Instant.parse(rows.getString("played_at")), rows.getInt("seconds"), rows.getString("winner"),
                            standings(rows.getString("standings"))));
                }
                return results;
            }
        } catch (SQLException e) {
            throw new SaveStoreException(e.getMessage(), e);
        }
    }

    private static String standingsJson(List<Standing> standings) {
        JSONArray rows = new JSONArray();
        for (Standing s : standings) {
            rows.put(new JSONObject().put("name", s.name()).put("score", s.score()).put("kills", s.kills())
                    .put("commanderKills", s.commanderKills()).put("in", s.in()));
        }
        return rows.toString();
    }

    private static List<Standing> standings(String json) {
        JSONArray rows = new JSONArray(json);
        List<Standing> standings = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            standings.add(new Standing(row.getString("name"), row.getInt("score"), row.getInt("kills"),
                    row.getInt("commanderKills"), row.getBoolean("in")));
        }
        return standings;
    }

    private Connection open() throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        try (Statement statement = connection.createStatement()) {
            statement.execute(SCHEMA);
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }
}
