package com.undyingdominion.match;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.StatusEffect;
import com.undyingdominion.game.Unit;
import com.undyingdominion.net.AdminConsole;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Matches over real WebSockets through the real startup path, on a small open arena with
 * {@code --match 1}. One test per row of docs/design/matches.md §9 (SPEC US3).
 *
 * <p>Falls are dealt on the loop, as the engine deals them, so each test controls who falls to whom.
 * Where a test needs the match clock to run out, it runs the engine's ticks on the loop (a match is
 * timed in ticks, §3), with every commander warded so nothing falls on the way.
 */
class MatchAcceptanceTest {

    private static final String ARENA = "classpath:/maps/arena.properties";

    @TempDir
    Path dir;

    private Dominion dominion;
    private final List<TestSocket> sockets = new ArrayList<>();

    @AfterEach
    void stop() {
        sockets.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    // ------------------------------------------------------------------ Lobby

    @Test
    void theLobbyHoldsTheWorldAndReadyAloneDoesNotStartIt() {
        dominion = raise();
        TestSocket vesper = joinAs("Vesper", "HEXER");

        JSONObject lobby = awaitMatch(vesper, "the lobby", match -> match.getString("phase").equals("lobby"));
        assertEquals("lobby", lobby.getJSONObject("paused").getString("reason"));
        assertTrue(lobby.getJSONObject("paused").isNull("by"));
        assertTrue(lobby.getJSONObject("match").isNull("endsIn"), "no clock in the lobby");
        assertEquals(1, lobby.getJSONObject("match").getInt("minutes"));

        ready(vesper, true);
        JSONObject readied = awaitMatch(vesper, "Vesper ready", match -> standing(match, "Vesper").getBoolean("ready"));
        assertTrue(readied.getJSONObject("match").getJSONObject("you").getBoolean("ready"));
        for (JSONObject state : states(vesper.collect(1500))) {
            assertEquals("lobby", state.getJSONObject("match").getString("phase"), "one player alone never starts a match");
            assertEquals("lobby", state.getJSONObject("paused").getString("reason"));
        }
    }

    @Test
    void readyNeedsAPickAndABooleanAndOnlyCountsInTheLobby() {
        dominion = raise();
        TestSocket vesper = join("Vesper");
        JSONObject lobby = awaitMatch(vesper, "the lobby", match -> match.getString("phase").equals("lobby"));
        assertTrue(standing(lobby.getJSONObject("match"), "Vesper").isNull("commander"), "no commander before a pick");

        ready(vesper, true);
        assertEquals("Pick a commander first", vesper.awaitType("error").getString("message"));
        vesper.send("{\"command\":\"ready\",\"ready\":\"yes\"}");
        assertEquals("Could not parse arguments", vesper.awaitType("error").getString("message"));
        vesper.send("{\"command\":\"ready\"}");
        assertEquals("Could not parse arguments", vesper.awaitType("error").getString("message"));

        vesper.send("{\"command\":\"pick\",\"commander\":\"HEXER\"}");
        awaitMatch(vesper, "the pick in the standings",
                match -> "HEXER".equals(standing(match, "Vesper").optString("commander", null)));
        ready(vesper, true);
        awaitMatch(vesper, "Vesper ready", match -> standing(match, "Vesper").getBoolean("ready"));

        TestSocket corvin = joinAs("Corvin", "BULWARK");
        ready(corvin, true);
        awaitMatch(corvin, "the match", match -> match.getString("phase").equals("running"));
        ready(corvin, false);
        assertEquals("The match has already begun", corvin.awaitType("error").getString("message"));
    }

    @Test
    void everyoneReadyBeginsAFreshMatchAtLevelOneWithOneRiseEach() {
        dominion = raise();
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(corvin, "the lobby", match -> match.getString("phase").equals("lobby"));
        vesper.drain();
        corvin.drain();

        ready(vesper, true);
        ready(corvin, true);

        for (TestSocket socket : List.of(vesper, corvin)) {
            JSONObject welcome = socket.awaitType("welcome");
            assertEquals(socket == vesper ? "HEXER" : "BULWARK", welcome.getJSONObject("commander").getString("id"),
                    "the pick from the lobby is the commander fielded");
            JSONObject begun = socket.awaitNotice("The match begins: 1 minute. Each commander rises once.");
            assertFalse(begun.has("paused"), "a running match is not paused");
            JSONObject match = begun.getJSONObject("match");
            assertEquals("running", match.getString("phase"));
            int endsIn = match.getInt("endsIn");
            assertTrue(endsIn > 50 && endsIn <= 60, "a one-minute clock, got " + endsIn);
            assertEquals(1, match.getJSONObject("you").getInt("risesLeft"));
            assertFalse(match.getJSONObject("you").getBoolean("out"));
            assertEquals(0, match.getJSONObject("you").getInt("score"));
            assertEquals(1, begun.getJSONObject("you").getInt("level"));
            assertEquals(2, match.getJSONArray("standings").length());
            assertEquals(0, match.getJSONArray("contenders").length());
        }
    }

    @Test
    void theHostStartsAMatchWhetherOrNotAnyoneIsReady() {
        dominion = raise();
        StringBuilderConsole console = console();
        TestSocket vesper = joinAs("Vesper", "HEXER");
        awaitMatch(vesper, "the lobby", match -> match.getString("phase").equals("lobby"));

        console.handle("start");
        console.awaitLine("A match needs at least 2 commanders");

        TestSocket corvin = join("Corvin");
        awaitMatch(corvin, "Corvin seated", match -> match.getJSONArray("standings").length() == 2);
        console.handle("start");

        JSONObject begun = corvin.awaitNotice("The match begins: 1 minute. Each commander rises once.");
        assertEquals("running", begun.getJSONObject("match").getString("phase"));
        assertFalse(standing(begun.getJSONObject("match"), "Corvin").isNull("commander"),
                "an unpicked player is given a commander by the host's start");
        awaitMatch(vesper, "the match", match -> match.getString("phase").equals("running"));

        console.handle("start");
        console.awaitLine("A match is already under way");
    }

    // ------------------------------------------------------------------ Running

    @Test
    void aFirstFallLeavesOneRiseAndTheCommanderRisesAgain() {
        dominion = raise();
        Pair match = begin();

        fell(match.vesper.playerId(), match.corvin.playerId());

        match.corvin.awaitNotice("Vesper has fallen. One rise left.");
        JSONObject fallen = match.vesper.awaitNotice("Vesper has fallen. One rise left.");
        assertEquals(0, fallen.getJSONObject("match").getJSONObject("you").getInt("risesLeft"));
        JSONObject risen = awaitLong(match.vesper, "Vesper to rise again", m -> !m.getJSONObject("you").isNull("necromancerId"), 15);
        JSONObject you = risen.getJSONObject("match").getJSONObject("you");
        assertEquals(0, you.getInt("risesLeft"));
        assertFalse(you.getBoolean("out"));
        assertTrue(standing(risen.getJSONObject("match"), "Vesper").getBoolean("in"), "a player with a fall behind them is still in");
        assertEquals("running", risen.getJSONObject("match").getString("phase"));
    }

    @Test
    void aSecondFallPutsAPlayerOutToWatchTheWholeMap() {
        dominion = raise();
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        TestSocket ilsa = joinAs("Ilsa", "SEER");
        List.of(vesper, corvin, ilsa).forEach(socket -> ready(socket, true));
        List.of(vesper, corvin, ilsa).forEach(socket -> awaitRunning(socket));

        fell(vesper.playerId(), corvin.playerId());
        vesper.awaitNotice("Vesper has fallen. One rise left.");
        awaitLong(vesper, "Vesper to rise again", m -> !m.getJSONObject("you").isNull("necromancerId"), 15);
        fell(vesper.playerId(), ilsa.playerId());

        JSONObject out = ilsa.awaitNotice("Vesper has fallen and is out.");
        assertFalse(standing(out.getJSONObject("match"), "Vesper").getBoolean("in"));
        assertEquals("running", out.getJSONObject("match").getString("phase"), "two players are still in");
        JSONObject watching = awaitMatch(vesper, "Vesper out", match -> match.getJSONObject("you").getBoolean("out"));
        assertEquals(0, watching.getJSONObject("match").getJSONObject("you").getInt("risesLeft"));

        wardEveryCommander();
        runTicks(dominion.engine().getRules().respawnTicks() + 10);
        JSONObject later = vesper.awaitState(m -> m.getLong("tick") > watching.getLong("tick") + 60);
        assertTrue(later.getJSONObject("you").isNull("necromancerId"), "no rise after the second fall");
        assertEquals(0, later.getJSONObject("you").getInt("respawnIn"));
        assertEveryTileVisible(later);
        Integer corvinCommander = onLoop(() -> dominion.engine().getPlayer(corvin.playerId()).getNecromancerId());
        Integer ilsaCommander = onLoop(() -> dominion.engine().getPlayer(ilsa.playerId()).getNecromancerId());
        assertNotNull(unit(later, corvinCommander), "an out player sees every unit");
        assertNotNull(unit(later, ilsaCommander), "an out player sees every unit");
    }

    @Test
    void theLastOneStandingWinsWithAFinalBlowAndTheMatchIsRecorded() throws SQLException {
        dominion = raise();
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();

        fell(corvinId, vesperId);
        match.corvin.awaitNotice("Corvin has fallen. One rise left.");
        awaitLong(match.corvin, "Corvin to rise again", m -> !m.getJSONObject("you").isNull("necromancerId"), 15);
        Position tile = fell(corvinId, vesperId);

        match.vesper.awaitNotice("Corvin has fallen and is out.");
        JSONObject over = awaitMatch(match.vesper, "the match to end", m -> m.getString("phase").equals("over"));
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", over.getJSONObject("paused").getString("reason"));
        assertEquals("Vesper", result.getString("winner"));
        assertFalse(result.getBoolean("draw"));
        JSONObject blow = result.getJSONObject("finalBlow");
        assertEquals("Corvin", blow.getString("victim"));
        assertEquals("Vesper", blow.getString("by"));
        assertEquals(tile.x(), blow.getInt("x"));
        assertEquals(tile.y(), blow.getInt("y"));
        assertTrue(blow.getLong("tick") > 0);
        assertEquals(4, result.getInt("highlightFor"), "the highlight starts at four seconds");
        assertEquals(10, result.getJSONObject("you").getInt("score"), "two commander kills");
        match.vesper.awaitNotice("Vesper is the last one standing.");

        JSONObject shown = awaitLong(match.vesper, "the highlight to finish",
                m -> m.has("match") && m.getJSONObject("match").getInt("highlightFor") == 0, 8);
        assertEquals("over", shown.getJSONObject("match").getString("phase"), "the results follow the highlight");
        assertEquals("Vesper", shown.getJSONObject("match").getString("winner"));

        List<String[]> rows = recorded();
        assertEquals(1, rows.size());
        assertEquals("Vesper", rows.getFirst()[0]);
        JSONArray standings = new JSONArray(rows.getFirst()[1]);
        assertEquals("Vesper", standings.getJSONObject(0).getString("name"));
        assertEquals(10, standings.getJSONObject(0).getInt("score"));
        assertEquals(2, standings.getJSONObject(0).getInt("commanderKills"));
        assertFalse(standings.getJSONObject(1).getBoolean("in"));
    }

    @Test
    void whenTimeRunsOutTheHighestScoreWins() {
        dominion = raise();
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();

        fell(corvinId, vesperId);
        destroySummons(vesperId, corvinId, 3);
        awaitLong(match.corvin, "Corvin to rise again", m -> !m.getJSONObject("you").isNull("necromancerId"), 15);
        JSONObject scored = awaitMatch(match.vesper, "both scores",
                m -> standing(m, "Vesper").getInt("score") == 5 && standing(m, "Corvin").getInt("score") == 3);
        assertEquals("Vesper", scored.getJSONObject("match").getJSONArray("standings").getJSONObject(0).getString("name"),
                "standings lead with the top score");

        runOutTheClock(60);

        JSONObject over = match.corvin.awaitNotice("Vesper wins the match with 5.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertEquals("Vesper", result.getString("winner"));
        assertFalse(result.getBoolean("draw"));
        assertTrue(result.isNull("finalBlow"), "a match won on score has no final blow");
        assertEquals(0, result.getInt("highlightFor"));
        assertTrue(standing(result, "Corvin").getBoolean("in"));
    }

    @Test
    void aTieAtTimeGoesToSuddenDeathAndTheLastOneStandingWinsIt() {
        dominion = raise();
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();

        runOutTheClock(60);

        JSONObject sudden = match.vesper.awaitNotice(
                "Time. Corvin and Vesper are level on 0. Sudden death: no rises, last one standing wins.");
        JSONObject status = sudden.getJSONObject("match");
        assertEquals("sudden-death", status.getString("phase"));
        assertEquals(List.of(Math.min(vesperId, corvinId), Math.max(vesperId, corvinId)), sorted(status.getJSONArray("contenders")));
        assertEquals(0, status.getJSONObject("you").getInt("risesLeft"), "no rises in sudden death");
        int endsIn = status.getInt("endsIn");
        assertTrue(endsIn > 170 && endsIn <= 180, "a three-minute sudden-death clock, got " + endsIn);
        JSONObject corvinView = awaitMatch(match.corvin, "sudden death", m -> m.getString("phase").equals("sudden-death"));
        assertEquals(0, corvinView.getJSONObject("match").getJSONObject("you").getInt("risesLeft"));

        Position tile = fell(corvinId, vesperId);

        match.vesper.awaitNotice("Corvin has fallen and is out.");
        JSONObject over = match.vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertEquals("Vesper", result.getString("winner"));
        assertEquals("Corvin", result.getJSONObject("finalBlow").getString("victim"));
        assertEquals(tile.x(), result.getJSONObject("finalBlow").getInt("x"));
        assertEquals(tile.y(), result.getJSONObject("finalBlow").getInt("y"));
    }

    @Test
    void suddenDeathThatRunsOutIsADrawAndIsRecorded() throws SQLException {
        dominion = raise();
        Pair match = begin();

        runOutTheClock(60);
        awaitMatch(match.vesper, "sudden death", m -> m.getString("phase").equals("sudden-death"));
        runOutTheClock(180);

        JSONObject over = match.corvin.awaitNotice("The match is drawn between Corvin and Vesper.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertTrue(result.getBoolean("draw"));
        assertTrue(result.isNull("winner"));
        assertTrue(result.isNull("finalBlow"));

        List<String[]> rows = recorded();
        assertEquals(1, rows.size());
        assertNull(rows.getFirst()[0], "a draw records no winner");
        assertEquals(2, new JSONArray(rows.getFirst()[1]).length(), "every player in the standings");
    }

    @Test
    void afterTheResultsTheLobbyOpensOnAFreshWorld() {
        dominion = raise();
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        fell(match.corvin.playerId(), vesperId);
        awaitMatch(match.vesper, "Vesper's score", m -> standing(m, "Vesper").getInt("score") == 5);
        awaitLong(match.corvin, "Corvin to rise again", m -> !m.getJSONObject("you").isNull("necromancerId"), 15);
        runOutTheClock(60);
        JSONObject over = awaitMatch(match.vesper, "the match to end", m -> m.getString("phase").equals("over"));
        int toLobby = over.getJSONObject("match").getInt("endsIn");
        assertTrue(toLobby > 15 && toLobby <= 20, "twenty seconds of results with no highlight, got " + toLobby);

        JSONObject lobby = awaitLongNotice(match.vesper, "Back to the lobby. Ready up for the next match.", 30);
        JSONObject status = lobby.getJSONObject("match");
        assertEquals("lobby", status.getString("phase"));
        assertEquals("lobby", lobby.getJSONObject("paused").getString("reason"));
        assertTrue(status.isNull("winner"));
        assertTrue(status.isNull("finalBlow"));
        for (String name : List.of("Vesper", "Corvin")) {
            JSONObject row = standing(status, name);
            assertFalse(row.getBoolean("ready"), "readiness resets in the lobby");
            assertEquals(0, row.getInt("score"));
            assertEquals(0, row.getInt("kills"));
            assertTrue(row.getBoolean("in"));
        }
        assertEquals(1, status.getJSONObject("you").getInt("risesLeft"));
        assertEquals(1, lobby.getJSONObject("you").getInt("level"));
    }

    @Test
    void joinsCloseWhileAMatchRunsButARejoinIsAccepted() {
        dominion = raise();
        Pair match = begin();
        String token = match.vesper.history().stream()
                .filter(m -> m.getString("type").equals("welcome")).reduce((first, last) -> last)
                .orElseThrow().getString("token");

        TestSocket ilsa = joinAs("Ilsa", "SEER");
        assertEquals("A match is under way. Join when it ends", ilsa.awaitType("error").getString("message"));
        ilsa.send(new JSONObject().put("command", "join").put("name", "Ilsa").put("commander", "SEER"));
        assertEquals("A match is under way. Join when it ends", ilsa.awaitType("error").getString("message"),
                "the socket stays open");

        match.vesper.abort();
        TestSocket back = TestSocket.rejoin(dominion.server().port(), token);
        sockets.add(back);
        assertEquals(match.vesper.playerId(), back.awaitType("welcome").getInt("playerId"));
        awaitMatch(back, "the running match", m -> m.getString("phase").equals("running"));
    }

    @Test
    void aPlayerWhoLeavesIsOutAndTheLastOneInWinsWithNoFinalBlow() {
        dominion = raise();
        StringBuilderConsole console = console();
        Pair match = begin();

        console.handle("purge Corvin");

        JSONObject over = match.vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertEquals("Vesper", result.getString("winner"));
        assertTrue(result.isNull("finalBlow"), "leaving is not a fall");
        assertEquals(0, result.getInt("highlightFor"));
    }

    @Test
    void scoreWeighsACommanderAsFiveAndACollapsingRetinueAsNothing() {
        dominion = raise();
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();

        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            List<Unit> summons = spawnRetinue(engine, corvinId, 3);
            summons.get(0).takeDamage(1_000_000, vesperId);
            summons.get(1).takeDamage(1_000_000, vesperId);
            Unit commander = engine.getUnit(engine.getPlayer(corvinId).getNecromancerId());
            commander.takeDamage(1_000_000, vesperId);
        });

        JSONObject scored = awaitMatch(match.vesper, "Vesper's kills", m -> standing(m, "Vesper").getInt("kills") >= 3);
        JSONObject row = standing(scored.getJSONObject("match"), "Vesper");
        assertEquals(7, row.getInt("score"), "5 for the commander, 1 for each summon, none for the collapse");
        assertEquals(3, row.getInt("kills"));
        assertEquals(1, row.getInt("commanderKills"));
        assertEquals(7, scored.getJSONObject("match").getJSONObject("you").getInt("score"));
        for (JSONObject state : states(match.vesper.collect(500))) {
            assertEquals(7, standing(state.getJSONObject("match"), "Vesper").getInt("score"), "nothing more for the collapse");
        }
    }

    // ------------------------------------------------------------------ Pause and resume (matches.md §12 #6)

    @Test
    void aPlayersPauseAndResumeAreRefusedInEveryMatchPhaseAndTheHostsStillWork() {
        dominion = raise();
        StringBuilderConsole console = console();
        TestSocket vesper = joinAs("Vesper", "HEXER");
        awaitMatch(vesper, "the lobby", match -> match.getString("phase").equals("lobby"));

        assertPauseRefused(vesper, "lobby");

        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(corvin, "both seated", match -> match.getJSONArray("standings").length() == 2);
        ready(vesper, true);
        ready(corvin, true);
        awaitRunning(vesper);
        assertPauseRefused(vesper, null);

        console.handle("pause");
        JSONObject held = vesper.awaitState(m -> m.has("paused"));
        assertEquals("host", held.getJSONObject("paused").getString("reason"), "the host's console pause still works");
        vesper.drain();
        vesper.send("{\"command\":\"resume\"}");
        assertEquals("A match can't be resumed", vesper.awaitType("error").getString("message"));
        for (JSONObject state : states(vesper.collect(600))) {
            assertEquals("host", state.getJSONObject("paused").getString("reason"), "only the host lifts the host's pause");
        }
        console.handle("resume");
        vesper.awaitState(m -> !m.has("paused"));

        runOutTheClock(60);
        awaitMatch(vesper, "sudden death", match -> match.getString("phase").equals("sudden-death"));
        assertPauseRefused(vesper, null);

        console.handle("purge Corvin");
        vesper.awaitNotice("Vesper is the last one standing.");
        assertPauseRefused(vesper, "over");
    }

    /** A player's pause is answered with the error, and the world stays as it was: paused for {@code reason}, or running. */
    private static void assertPauseRefused(TestSocket socket, String reason) {
        socket.drain();
        socket.send("{\"command\":\"pause\"}");
        assertEquals("A match can't be paused", socket.awaitType("error").getString("message"));
        for (JSONObject state : states(socket.collect(600))) {
            if (reason == null) assertFalse(state.has("paused"), "a player's pause doesn't stop the match");
            else assertEquals(reason, state.getJSONObject("paused").getString("reason"), "the match's own pause stands");
        }
    }

    // ------------------------------------------------------------------ Options

    @Test
    void matchTakesOneToSixtyMinutesOnAMap() {
        for (String minutes : List.of("0", "61", "ten")) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> ServerOptions.parse(new String[] {"--match", minutes}));
            assertEquals("--match takes 1 to 60 minutes", refused.getMessage());
        }
        for (String[] args : List.of(new String[] {"--match", "5", "--campaign", "story/arc1"},
                new String[] {"--resume", "first_save", "--match", "5"})) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> ServerOptions.parse(args));
            assertEquals("--match plays on a map; drop --campaign and --resume", refused.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Two players, Vesper (Hexer) and Corvin (Bulwark), readied into a running match. */
    private record Pair(TestSocket vesper, TestSocket corvin) {}

    private Pair begin() {
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(corvin, "both seated", match -> match.getJSONArray("standings").length() == 2);
        ready(vesper, true);
        ready(corvin, true);
        awaitRunning(vesper);
        awaitRunning(corvin);
        return new Pair(vesper, corvin);
    }

    private static void awaitRunning(TestSocket socket) {
        awaitMatch(socket, "the match to begin", match -> match.getString("phase").equals("running"));
        socket.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
    }

    private Dominion raise(String... extra) {
        List<String> args = new ArrayList<>(List.of("-p", "0", "--no-beacon", "--seed", "7", "-m", ARENA,
                "--db", dir.resolve("matches.db").toString(), "--match", "1"));
        args.addAll(List.of(extra));
        try {
            return Dominion.raise(ServerOptions.parse(args.toArray(String[]::new)));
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

    /** Runs on the game loop between ticks, as the engine's own work does, and returns what it gave. */
    private <T> T onLoop(Supplier<T> work) {
        CompletableFuture<T> done = new CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            try {
                done.complete(work.get());
            } catch (RuntimeException e) {
                done.completeExceptionally(e);
            }
        });
        try {
            return done.get(8, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("the loop did not run the task: " + e);
        }
    }

    private void runOnLoop(Runnable work) {
        onLoop(() -> {
            work.run();
            return null;
        });
    }

    /**
     * Fells this player's commander, the blow credited to {@code byPlayerId}, and returns the tile it
     * fell on. Waits for the commander to be standing first.
     */
    private Position fell(int playerId, int byPlayerId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Position tile = onLoop(() -> {
                GameEngine engine = dominion.engine();
                Integer commanderId = engine.getPlayer(playerId).getNecromancerId();
                if (commanderId == null) return null;
                Unit commander = engine.getUnit(commanderId);
                commander.remove(Status.WARD);
                commander.takeDamage(1_000_000, byPlayerId);
                return commander.getPosition();
            });
            if (tile != null) return tile;
            sleep(100);
        }
        return fail("player " + playerId + "'s commander never stood to be felled");
    }

    /** Summons this many of the owner's first retinue type onto free ground and destroys them, credited to {@code byPlayerId}. */
    private void destroySummons(int ownerId, int byPlayerId, int count) {
        runOnLoop(() -> spawnRetinue(dominion.engine(), ownerId, count).forEach(u -> u.takeDamage(1_000_000, byPlayerId)));
    }

    private static List<Unit> spawnRetinue(GameEngine engine, int ownerId, int count) {
        Player owner = engine.getPlayer(ownerId);
        List<Unit> spawned = new ArrayList<>();
        for (int y = 0; y < engine.getMap().getHeight() && spawned.size() < count; y++) {
            for (int x = 0; x < engine.getMap().getWidth() && spawned.size() < count; x++) {
                Position tile = new Position(x, y);
                if (engine.isFree(tile)) spawned.add(engine.spawn(owner.commander().retinue().getFirst(), ownerId, tile));
            }
        }
        return spawned;
    }

    /** Wards every commander standing, so nothing falls while the clock is run on. */
    private void wardEveryCommander() {
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            for (Player player : engine.getPlayers()) {
                if (player.getNecromancerId() == null) continue;
                engine.getUnit(player.getNecromancerId()).apply(new StatusEffect(Status.WARD, 100, Long.MAX_VALUE, 0));
            }
        });
    }

    /** Runs the engine on by this many ticks in one go, as if that much match time had passed. */
    private void runTicks(int ticks) {
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            for (int i = 0; i < ticks; i++) engine.tick();
        });
    }

    /** Runs the current phase's clock out: {@code seconds} of match time with every commander warded. */
    private void runOutTheClock(int seconds) {
        wardEveryCommander();
        runTicks(seconds * dominion.engine().getRules().ticksPerSecond());
    }

    /** The match results recorded in the database: winner (null for a draw) and the standings JSON. */
    private List<String[]> recorded() throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("matches.db"));
             ResultSet result = connection.createStatement()
                     .executeQuery("SELECT winner, standings FROM match_results ORDER BY id")) {
            while (result.next()) rows.add(new String[] {result.getString("winner"), result.getString("standings")});
        }
        return rows;
    }

    private StringBuilderConsole console() {
        return new StringBuilderConsole(dominion);
    }

    /** The host's console, built as Main builds it, with what it prints kept for the test to read. */
    private static final class StringBuilderConsole {
        private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        private final AdminConsole console;

        StringBuilderConsole(Dominion dominion) {
            console = new AdminConsole(dominion.server(), InputStream.nullInputStream(),
                    new PrintStream(printed, true, StandardCharsets.UTF_8), () -> { })
                    .withStory(dominion.story()).withSaves(dominion.saves());
        }

        void handle(String line) {
            console.handle(line);
        }

        void awaitLine(String line) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (System.nanoTime() < deadline) {
                if (printed.toString(StandardCharsets.UTF_8).lines().anyMatch(line::equals)) return;
                sleep(50);
            }
            fail("the console never printed: " + line + "\n" + printed.toString(StandardCharsets.UTF_8));
        }
    }

    private static JSONObject awaitMatch(TestSocket socket, String what, Predicate<JSONObject> match) {
        return socket.await(what, m -> TestSocket.isState(m) && m.has("match") && match.test(m.getJSONObject("match")));
    }

    /** As {@link TestSocket#awaitState}, for what takes longer than its eight seconds. */
    private static JSONObject awaitLong(TestSocket socket, String what, Predicate<JSONObject> match, int seconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            for (JSONObject message : socket.collect(200)) {
                if (TestSocket.isState(message) && match.test(message)) return message;
            }
        }
        return fail("waited " + seconds + " seconds for " + what);
    }

    private static JSONObject awaitLongNotice(TestSocket socket, String notice, int seconds) {
        return awaitLong(socket, "the notice: " + notice,
                m -> m.getJSONObject("you").getJSONArray("notices").toList().contains(notice), seconds);
    }

    private static List<JSONObject> states(List<JSONObject> messages) {
        return messages.stream().filter(TestSocket::isState).toList();
    }

    private static JSONObject standing(JSONObject match, String name) {
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).getString("name").equals(name)) return standings.getJSONObject(i);
        }
        return fail(name + " is not in the standings: " + standings);
    }

    private static JSONObject unit(JSONObject state, Integer id) {
        if (id == null) return null;
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) {
            if (units.getJSONObject(i).getInt("id") == id) return units.getJSONObject(i);
        }
        return null;
    }

    private void assertEveryTileVisible(JSONObject state) {
        byte[] fog = Base64.getDecoder().decode(state.getString("fog"));
        int tiles = dominion.map().getWidth() * dominion.map().getHeight();
        for (int i = 0; i < tiles; i++) {
            assertTrue((fog[i >> 3] & (1 << (i & 7))) != 0, "an out player has no fog; tile " + i + " is hidden");
        }
    }

    private static List<Integer> sorted(JSONArray ids) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < ids.length(); i++) list.add(ids.getInt(i));
        list.sort(Integer::compare);
        return list;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
