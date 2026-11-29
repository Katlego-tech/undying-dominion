package com.undyingdominion.match;

import com.undyingdominion.TestSocket;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Roster;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.StatusEffect;
import com.undyingdominion.game.Unit;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.persistence.MatchDao;
import com.undyingdominion.persistence.SaveStoreException;
import com.undyingdominion.world.MapConfig;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Whole matches, one after another, and the endings MatchAcceptanceTest doesn't reach
 * (docs/design/matches.md §5, §11). The director is built here with short results and no rises,
 * so one fall puts a commander out and a match is back in the lobby within seconds.
 */
class MatchCyclesAcceptanceTest {

    private static final String ARENA = "classpath:/maps/arena.properties";
    /** One-minute matches and sudden death, no rises, a second each of highlight and results. */
    private static final MatchRules QUICK = new MatchRules(1, 1, 1, 2, 0, 5, 1, 1);

    private GameServer server;
    private MatchDirector director;
    private final List<MatchResult> recorded = Collections.synchronizedList(new ArrayList<>());
    private final List<TestSocket> sockets = new ArrayList<>();

    @AfterEach
    void stop() {
        sockets.forEach(TestSocket::abort);
        if (server != null) server.stop();
    }

    // ------------------------------------------------------------------ one match after another

    @Test
    void aPlayerWhoNeverPickedStillHasNoPickAfterAMatchAndOneWhoPickedKeepsTheirs() {
        raise(keeping());
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket ilsa = join("Ilsa");
        awaitMatch(vesper, "both seated", m -> m.getJSONArray("standings").length() == 2);
        hostStart();
        JSONObject running = awaitMatch(vesper, "the match", m -> m.getString("phase").equals("running"));
        assertFalse(standing(running.getJSONObject("match"), "Ilsa").isNull("commander"), "the kit she was given is fielded");

        fell(ilsa.playerId(), vesper.playerId());
        awaitLongNotice(ilsa, "Back to the lobby. Ready up for the next match.", 10);
        ilsa.drain();
        ready(ilsa, true);

        assertEquals("Pick a commander first", ilsa.awaitType("error").getString("message"));
        JSONObject lobby = awaitMatch(ilsa, "the lobby", m -> m.getString("phase").equals("lobby"));
        assertTrue(standing(lobby.getJSONObject("match"), "Ilsa").isNull("commander"), "still no pick: " + lobby);
        assertEquals("HEXER", standing(lobby.getJSONObject("match"), "Vesper").getString("commander"));
        assertFalse(standing(lobby.getJSONObject("match"), "Ilsa").getBoolean("ready"));
    }

    @Test
    void readinessIsClearedForTheMatchAndASecondMatchStartsClean() {
        raise(keeping());
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(vesper, "both seated", m -> m.getJSONArray("standings").length() == 2);
        ready(vesper, true);
        ready(corvin, true);
        JSONObject running = awaitMatch(vesper, "the match", m -> m.getString("phase").equals("running"));
        assertNobodyReady(running);

        destroySummons(corvin.playerId(), vesper.playerId(), 2);
        fell(corvin.playerId(), vesper.playerId());
        JSONObject over = awaitMatch(vesper, "the results", m -> m.getString("phase").equals("over"));
        assertNobodyReady(over);
        awaitLongNotice(vesper, "Back to the lobby. Ready up for the next match.", 10);

        ready(vesper, true);
        ready(corvin, true);
        JSONObject again = awaitMatch(corvin, "the second match", m -> m.getString("phase").equals("running"));
        JSONObject match = again.getJSONObject("match");
        assertNobodyReady(again);
        for (String name : List.of("Vesper", "Corvin")) {
            JSONObject row = standing(match, name);
            assertTrue(row.getBoolean("in"), name + " starts in");
            assertEquals(0, row.getInt("score"), name + " starts on 0");
            assertEquals(0, row.getInt("kills"));
            assertEquals(0, row.getInt("commanderKills"));
        }
        assertFalse(match.getJSONObject("you").getBoolean("out"));
        assertEquals(0, match.getJSONArray("contenders").length());
        assertTrue(match.isNull("winner"));
        assertTrue(match.isNull("finalBlow"));
        assertEquals(1, again.getJSONObject("you").getInt("level"), "a fresh world");
    }

    @Test
    void aResultThatCannotBeRecordedStillEndsTheMatchAndOpensTheLobby() {
        raise(new MatchDao() {
            @Override public void record(MatchResult result) {
                throw new SaveStoreException("The disk is full", new IOException("no space"));
            }
            @Override public List<MatchResult> recent(int limit) {
                return List.of();
            }
        });
        Pair match = begin();

        fell(match.corvin.playerId(), match.vesper.playerId());

        JSONObject over = match.vesper.awaitNotice("Vesper is the last one standing.");
        assertEquals("over", over.getJSONObject("match").getString("phase"));
        JSONObject lobby = awaitLongNotice(match.vesper, "Back to the lobby. Ready up for the next match.", 10);
        assertEquals("lobby", lobby.getJSONObject("match").getString("phase"));
    }

    // ------------------------------------------------------------------ endings

    @Test
    void aContenderWhoLeavesSuddenDeathLeavesTheOtherTheWin() {
        raise(keeping());
        Pair match = begin();
        runOutTheClock();
        awaitMatch(match.vesper, "sudden death", m -> m.getString("phase").equals("sudden-death"));

        server.runOnLoop(() -> server.disconnect(match.corvin.playerId(), "Purged by the Dominion's keeper"));

        JSONObject over = match.vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertEquals("Vesper", result.getString("winner"));
        assertTrue(result.isNull("finalBlow"), "leaving is not a fall");
        assertFalse(standing(result, "Corvin").getBoolean("in"));
        assertEquals(2, recordedStandings().size(), "the leaver is recorded");
    }

    @Test
    void twoFinalFallsInOneTickAreDecidedOnScore() {
        raise(keeping());
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();
        destroySummons(corvinId, vesperId, 1);
        awaitMatch(match.vesper, "Vesper's point", m -> standing(m, "Vesper").getInt("score") == 1);

        fellBoth(vesperId, corvinId);

        JSONObject over = match.vesper.awaitNotice("Vesper wins the match with 6.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("Vesper", result.getString("winner"));
        assertTrue(result.isNull("finalBlow"), "a match decided on score has no final blow");
        assertFalse(standing(result, "Vesper").getBoolean("in"));
        assertFalse(standing(result, "Corvin").getBoolean("in"));
    }

    @Test
    void twoFinalFallsInOneTickOnLevelScoresAreADraw() {
        raise(keeping());
        Pair match = begin();

        fellBoth(match.vesper.playerId(), match.corvin.playerId());

        JSONObject over = match.vesper.awaitNotice("The match is drawn between Corvin and Vesper.");
        JSONObject result = over.getJSONObject("match");
        assertTrue(result.getBoolean("draw"));
        assertTrue(result.isNull("winner"));
        assertNull(recorded.getFirst().winner(), "a draw records no winner");
    }

    @Test
    void theLastFallInTheTickTheClockRunsOutIsTheLastOneStandingWithTheBlow() {
        raise(keeping());
        Pair match = begin();
        int vesperId = match.vesper.playerId();
        int corvinId = match.corvin.playerId();

        Position tile = onLoop(() -> {
            GameEngine engine = server.engine();
            wardAll(engine);
            long timeUp = (long) QUICK.minutes() * 60 * engine.getRules().ticksPerSecond();
            if (engine.getTick() >= timeUp - 1) return fail("the clock ran out before the test could reach it");
            while (engine.getTick() < timeUp - 1) engine.tick();
            // The blow lands now and is reaped by the loop's next tick: the one the clock runs out in.
            Unit commander = engine.getUnit(engine.getPlayer(corvinId).getNecromancerId());
            commander.remove(Status.WARD);
            commander.takeDamage(1_000_000, vesperId);
            return commander.getPosition();
        });

        JSONObject over = match.vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("Vesper", result.getString("winner"));
        assertEquals("over", result.getString("phase"));
        JSONObject blow = result.getJSONObject("finalBlow");
        assertEquals("Corvin", blow.getString("victim"));
        assertEquals("Vesper", blow.getString("by"));
        assertEquals(tile.x(), blow.getInt("x"));
        assertEquals(tile.y(), blow.getInt("y"));
    }

    @Test
    void aPlayerWhoLeavesInTheStepTheMatchBeginsIsRecordedAsOut() {
        raise(keeping());
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(vesper, "both seated", m -> m.getJSONArray("standings").length() == 2);
        int corvinId = corvin.playerId();

        // The match begins and Corvin goes before the joins into the match world have landed.
        server.runOnLoop(() -> {
            director.start();
            server.disconnect(corvinId, "Purged by the Dominion's keeper");
        });

        JSONObject over = vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject gone = standing(over.getJSONObject("match"), "Corvin");
        assertFalse(gone.getBoolean("in"));
        assertEquals(0, gone.getInt("score"));
        List<Standing> rows = recordedStandings();
        assertEquals(2, rows.size(), "the leaver is recorded: " + rows);
        Standing row = rows.stream().filter(s -> s.name().equals("Corvin")).findFirst().orElseThrow();
        assertFalse(row.in());
        assertEquals(0, row.score());
    }

    // ------------------------------------------------------------------ helpers

    private record Pair(TestSocket vesper, TestSocket corvin) {}

    /** A store that keeps each result in {@link #recorded}. */
    private MatchDao keeping() {
        return new MatchDao() {
            @Override public void record(MatchResult result) {
                recorded.add(result);
            }
            @Override public List<MatchResult> recent(int limit) {
                return List.copyOf(recorded);
            }
        };
    }

    private void raise(MatchDao results) {
        try {
            director = new MatchDirector(MapConfig.load(ARENA), QUICK, results, "arena", new Random(7));
        } catch (IOException e) {
            fail("the map would not load: " + e);
        }
        server = new GameServer(director.firstEngine(), 8, Duration.ofSeconds(30));
        server.offerCommanders(Roster.builtIn());
        server.mode("match");
        server.start(0);
        director.attach(server);
    }

    private Pair begin() {
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        awaitMatch(corvin, "both seated", m -> m.getJSONArray("standings").length() == 2);
        ready(vesper, true);
        ready(corvin, true);
        for (TestSocket socket : List.of(vesper, corvin)) {
            awaitMatch(socket, "the match to begin", m -> m.getString("phase").equals("running"));
            socket.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        }
        return new Pair(vesper, corvin);
    }

    private void hostStart() {
        CompletableFuture<String> line = new CompletableFuture<>();
        assertTrue(server.startMatch(line::complete));
        try {
            assertTrue(line.get(8, TimeUnit.SECONDS).startsWith("The match begins"));
        } catch (Exception e) {
            fail("the host could not start the match: " + e);
        }
    }

    private TestSocket join(String name) {
        TestSocket socket = TestSocket.join(server.port(), name);
        sockets.add(socket);
        socket.awaitType("welcome");
        return socket;
    }

    private TestSocket joinAs(String name, String commander) {
        TestSocket socket = TestSocket.open(server.port());
        sockets.add(socket);
        socket.send(new JSONObject().put("command", "join").put("name", name).put("commander", commander));
        socket.awaitType("welcome");
        return socket;
    }

    private static void ready(TestSocket socket, boolean ready) {
        socket.send(new JSONObject().put("command", "ready").put("ready", ready));
    }

    private <T> T onLoop(Supplier<T> work) {
        CompletableFuture<T> done = new CompletableFuture<>();
        server.runOnLoop(() -> {
            try {
                done.complete(work.get());
            } catch (RuntimeException | AssertionError e) {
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

    /** Fells this player's commander, the blow credited to {@code byPlayerId}, and returns the tile. */
    private Position fell(int playerId, int byPlayerId) {
        return onLoop(() -> {
            GameEngine engine = server.engine();
            Unit commander = engine.getUnit(engine.getPlayer(playerId).getNecromancerId());
            commander.remove(Status.WARD);
            commander.takeDamage(1_000_000, byPlayerId);
            return commander.getPosition();
        });
    }

    /** Both commanders take a killing blow from the other, so both fall in the loop's next tick. */
    private void fellBoth(int vesperId, int corvinId) {
        runOnLoop(() -> {
            GameEngine engine = server.engine();
            engine.getUnit(engine.getPlayer(vesperId).getNecromancerId()).takeDamage(1_000_000, corvinId);
            engine.getUnit(engine.getPlayer(corvinId).getNecromancerId()).takeDamage(1_000_000, vesperId);
        });
    }

    private void destroySummons(int ownerId, int byPlayerId, int count) {
        runOnLoop(() -> {
            GameEngine engine = server.engine();
            Player owner = engine.getPlayer(ownerId);
            int spawned = 0;
            for (int y = 0; y < engine.getMap().getHeight() && spawned < count; y++) {
                for (int x = 0; x < engine.getMap().getWidth() && spawned < count; x++) {
                    Position tile = new Position(x, y);
                    if (!engine.isFree(tile)) continue;
                    engine.spawn(owner.commander().retinue().getFirst(), ownerId, tile).takeDamage(1_000_000, byPlayerId);
                    spawned++;
                }
            }
        });
    }

    private static void wardAll(GameEngine engine) {
        for (Player player : engine.getPlayers()) {
            if (player.getNecromancerId() == null) continue;
            engine.getUnit(player.getNecromancerId()).apply(new StatusEffect(Status.WARD, 100, Long.MAX_VALUE, 0));
        }
    }

    /** Runs the match clock out in one go, every commander warded, so the next tick finds time up. */
    private void runOutTheClock() {
        runOnLoop(() -> {
            GameEngine engine = server.engine();
            wardAll(engine);
            long timeUp = (long) QUICK.minutes() * 60 * engine.getRules().ticksPerSecond();
            while (engine.getTick() < timeUp) engine.tick();
        });
    }

    private List<Standing> recordedStandings() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (recorded.isEmpty() && System.nanoTime() < deadline) Thread.onSpinWait();
        assertFalse(recorded.isEmpty(), "no match was recorded");
        return recorded.getFirst().standings();
    }

    private static void assertNobodyReady(JSONObject state) {
        JSONObject match = state.getJSONObject("match");
        assertFalse(match.getJSONObject("you").getBoolean("ready"), "you.ready in " + match.getString("phase"));
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            assertFalse(standings.getJSONObject(i).getBoolean("ready"),
                    "ready in " + match.getString("phase") + ": " + standings.getJSONObject(i));
        }
    }

    private static JSONObject awaitMatch(TestSocket socket, String what, Predicate<JSONObject> match) {
        return socket.await(what, m -> TestSocket.isState(m) && m.has("match") && match.test(m.getJSONObject("match")));
    }

    private static JSONObject awaitLongNotice(TestSocket socket, String notice, int seconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            for (JSONObject message : socket.collect(200)) {
                if (TestSocket.isState(message)
                        && message.getJSONObject("you").getJSONArray("notices").toList().contains(notice)) return message;
            }
        }
        return fail("waited " + seconds + " seconds for the notice: " + notice);
    }

    private static JSONObject standing(JSONObject match, String name) {
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).getString("name").equals(name)) return standings.getJSONObject(i);
        }
        return fail(name + " is not in the standings: " + standings);
    }
}
