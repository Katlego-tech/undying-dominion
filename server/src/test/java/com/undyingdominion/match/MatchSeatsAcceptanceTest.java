package com.undyingdominion.match;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Seats in a match, beyond MatchAcceptanceTest's rows (docs/design/matches.md §11): a seat dropped
 * past its grace is out and can't join again while the match runs, and a pick sent in the paused
 * lobby shows in the standings and is the commander fielded.
 */
class MatchSeatsAcceptanceTest {

    private static final String ARENA = "classpath:/maps/arena.properties";

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong(System.nanoTime());
    private Dominion dominion;
    private final List<TestSocket> sockets = new ArrayList<>();

    @AfterEach
    void stop() {
        sockets.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    @Test
    void aSeatDroppedPastItsGraceIsOutAndCannotJoinAgainWhileTheMatchRuns() throws SQLException {
        dominion = raise();
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        TestSocket ilsa = joinAs("Ilsa", "SEER");
        awaitMatch(vesper, "three seated", m -> m.getJSONArray("standings").length() == 3);
        List.of(vesper, corvin, ilsa).forEach(socket -> ready(socket, true));
        awaitMatch(vesper, "the match", m -> m.getString("phase").equals("running"));

        ilsa.abort();
        awaitMatch(vesper, "Ilsa away", m -> standing(m, "Ilsa").getBoolean("away"));
        clock.addAndGet(Duration.ofSeconds(31).toNanos());

        JSONObject gone = awaitMatch(vesper, "Ilsa out", m -> !standing(m, "Ilsa").getBoolean("in"));
        assertEquals("running", gone.getJSONObject("match").getString("phase"), "two players are still in");
        assertEquals(3, gone.getJSONObject("match").getJSONArray("standings").length(), "the leaver keeps her line");

        TestSocket again = joinAs("Ilsa", "SEER");
        assertEquals("A match is under way. Join when it ends", again.awaitType("error").getString("message"));

        dominion.server().runOnLoop(() -> dominion.server().disconnect(corvin.playerId(), "Purged by the Dominion's keeper"));
        JSONObject over = vesper.awaitNotice("Vesper is the last one standing.");
        assertEquals("over", over.getJSONObject("match").getString("phase"));

        List<String> recorded = recordedStandings();
        assertEquals(1, recorded.size());
        JSONArray standings = new JSONArray(recorded.getFirst());
        assertEquals(3, standings.length(), "every player who played is recorded");
        for (int i = 0; i < standings.length(); i++) {
            JSONObject row = standings.getJSONObject(i);
            assertEquals(row.getString("name").equals("Vesper"), row.getBoolean("in"), row.toString());
        }
    }

    @Test
    void aPickInThePausedLobbyShowsInTheStandingsAndIsTheCommanderFielded() {
        dominion = raise();
        TestSocket vesper = join("Vesper");
        JSONObject before = awaitMatch(vesper, "the lobby", m -> m.getString("phase").equals("lobby"));
        assertTrue(standing(before.getJSONObject("match"), "Vesper").isNull("commander"));

        vesper.send(new JSONObject().put("command", "pick").put("commander", "SEER"));
        JSONObject picked = awaitMatch(vesper, "the pick in the standings",
                m -> "SEER".equals(standing(m, "Vesper").optString("commander", null)));
        assertEquals("lobby", picked.getJSONObject("paused").getString("reason"), "the lobby is still paused");

        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(vesper, "both seated", m -> m.getJSONArray("standings").length() == 2);
        vesper.drain();
        ready(vesper, true);
        ready(corvin, true);

        assertEquals("SEER", vesper.awaitType("welcome").getJSONObject("commander").getString("id"));
        JSONObject running = awaitMatch(vesper, "the match", m -> m.getString("phase").equals("running"));
        assertEquals("SEER", standing(running.getJSONObject("match"), "Vesper").getString("commander"));
        assertEquals("SEER", running.getJSONObject("you").getString("commander"));
    }

    // ------------------------------------------------------------------ helpers

    private Dominion raise() {
        String[] args = {"-p", "0", "--no-beacon", "--seed", "7", "-m", ARENA,
                "--db", dir.resolve("matches.db").toString(), "--match", "1"};
        try {
            return Dominion.raise(ServerOptions.parse(args), clock::get);
        } catch (IllegalArgumentException | IOException e) {
            return fail("the server would not start: " + e.getMessage());
        }
    }

    private TestSocket join(String name) {
        TestSocket socket = TestSocket.join(dominion.server().port(), name);
        sockets.add(socket);
        return socket;
    }

    private TestSocket joinAs(String name, String commander) {
        TestSocket socket = TestSocket.open(dominion.server().port());
        sockets.add(socket);
        socket.send(new JSONObject().put("command", "join").put("name", name).put("commander", commander));
        return socket;
    }

    private static void ready(TestSocket socket, boolean ready) {
        socket.send(new JSONObject().put("command", "ready").put("ready", ready));
    }

    private static JSONObject awaitMatch(TestSocket socket, String what, Predicate<JSONObject> match) {
        return socket.await(what, m -> TestSocket.isState(m) && m.has("match") && match.test(m.getJSONObject("match")));
    }

    private static JSONObject standing(JSONObject match, String name) {
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).getString("name").equals(name)) return standings.getJSONObject(i);
        }
        return fail(name + " is not in the standings: " + standings);
    }

    private List<String> recordedStandings() throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("matches.db"));
             ResultSet result = connection.createStatement().executeQuery("SELECT standings FROM match_results ORDER BY id")) {
            while (result.next()) rows.add(result.getString("standings"));
        }
        assertFalse(rows.isEmpty(), "no match was recorded");
        return rows;
    }
}
