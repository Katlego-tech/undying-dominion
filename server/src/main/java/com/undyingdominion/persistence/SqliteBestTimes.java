package com.undyingdominion.persistence;

import com.undyingdominion.story.BestTime;
import com.undyingdominion.story.BestTimes;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.OptionalLong;

/**
 * Best times in the save database, in a table beside {@code saves} that an existing file gains the
 * first time it is opened. Each call opens its own connection, so this is safe from any thread, and
 * an offer is one upsert that keeps whichever time is faster.
 */
public final class SqliteBestTimes implements BestTimes {

    private static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS best_times (
                campaign_title TEXT    NOT NULL,
                chapter_id     TEXT    NOT NULL,
                tenths         INTEGER NOT NULL,
                players        TEXT    NOT NULL,
                set_at         TEXT    NOT NULL,
                PRIMARY KEY (campaign_title, chapter_id)
            )""";

    private static final String OFFER = """
            INSERT INTO best_times VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (campaign_title, chapter_id) DO UPDATE
            SET tenths = excluded.tenths, players = excluded.players, set_at = excluded.set_at
            WHERE excluded.tenths < best_times.tenths""";

    private final String url;

    public SqliteBestTimes(Path database) {
        this.url = "jdbc:sqlite:" + database;
    }

    @Override
    public OptionalLong best(String campaign, String chapterId) {
        try (Connection connection = open();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT tenths FROM best_times WHERE campaign_title = ? AND chapter_id = ?")) {
            select.setString(1, campaign);
            select.setString(2, chapterId);
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? OptionalLong.of(row.getLong("tenths")) : OptionalLong.empty();
            }
        } catch (SQLException e) {
            throw new SaveStoreException(e.getMessage(), e);
        }
    }

    @Override
    public boolean offer(BestTime time) {
        try (Connection connection = open(); PreparedStatement upsert = connection.prepareStatement(OFFER)) {
            upsert.setString(1, time.campaign());
            upsert.setString(2, time.chapterId());
            upsert.setLong(3, time.tenths());
            upsert.setString(4, time.players());
            upsert.setString(5, time.setAt().toString());
            return upsert.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new SaveStoreException(e.getMessage(), e);
        }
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
