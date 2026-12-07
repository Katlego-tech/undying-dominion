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
              standings  TEXT    NOT NULL       -- JSON array of {name, score, kills, commanderKills, in}; with teams,
                                                -- {"teamSize": n, "rows": [{name, team, score, kills, commanderKills, in}]}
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
            insert.setString(6, standingsJson(result));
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
                            standings(rows.getString("standings")), teamSize(rows.getString("standings"))));
                }
                return results;
            }
        } catch (SQLException e) {
            throw new SaveStoreException(e.getMessage(), e);
        }
    }

    /**
     * Without teams, the plain array matches.md wrote, so a database stays as it was; with teams
     * (docs/design/teams.md §6, Persistence), an object holding the team size and rows that carry each team.
     */
    private static String standingsJson(MatchResult result) {
        boolean teams = result.teamSize() >= 2;
        JSONArray rows = new JSONArray();
        for (Standing s : result.standings()) {
            JSONObject row = new JSONObject().put("name", s.name());
            if (teams) row.put("team", s.team());
            rows.put(row.put("score", s.score()).put("kills", s.kills())
                    .put("commanderKills", s.commanderKills()).put("in", s.in()));
        }
        return teams ? new JSONObject().put("teamSize", result.teamSize()).put("rows", rows).toString() : rows.toString();
    }

    /** Reads either shape: the plain array (no teams, and every row written before teams) or the teams object. */
    private static List<Standing> standings(String json) {
        boolean teams = isTeams(json);
        JSONArray rows = teams ? new JSONObject(json).getJSONArray("rows") : new JSONArray(json);
        List<Standing> standings = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            standings.add(new Standing(row.getString("name"), row.getInt("score"), row.getInt("kills"),
                    row.getInt("commanderKills"), row.getBoolean("in"), teams ? row.getInt("team") : 0));
        }
        return standings;
    }

    private static int teamSize(String json) {
        return isTeams(json) ? new JSONObject(json).getInt("teamSize") : 1;
    }

    private static boolean isTeams(String json) {
        return json.stripLeading().startsWith("{");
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
