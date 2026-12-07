package com.undyingdominion.match;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameEvent;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Team matches over real sockets (docs/design/teams.md §9, rows 10 to 22): {@code --match} with
 * {@code --teams}, on the arena map.
 */
class TeamMatchAcceptanceTest {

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

    /** #10: joins go to the smallest team; {@code team} moves and clears ready; a full team and no teams refuse. */
    @Test
    void playersAreAssignedAndMoveBetweenTeams() {
        dominion = raise("--match", "10", "--teams", "2");
        TestSocket vesper = joinAs("Vesper", "HEXER");
        TestSocket corvin = joinAs("Corvin", "BULWARK");
        TestSocket ilse = joinAs("Ilse", "SEER");
        JSONObject lobby = awaitMatch(ilse, "three seated, each on a team", m -> seated(m) == 3 && everyoneOnATeam(m));

        JSONObject match = lobby.getJSONObject("match");
        assertEquals(2, match.getInt("teamSize"));
        assertEquals(1, standing(match, "Vesper").getInt("team"), "the first to Dusk");
        assertEquals(2, standing(match, "Corvin").getInt("team"), "the second to Moss");
        assertEquals(3, standing(match, "Ilse").getInt("team"), "the third to Blood, the smallest team, not Dusk");
        assertEquals(3, match.getJSONObject("you").getInt("team"));
        JSONArray teams = match.getJSONArray("teams");
        assertEquals(4, teams.length(), "four banners in the lobby, empty ones included");
        assertEquals(List.of("Dusk", "Moss", "Blood", "Tide"), teamNames(teams));
        JSONObject tide = team(match, 4);
        assertEquals("#22d3ee", tide.getString("color"));
        assertEquals(0, tide.getJSONArray("members").length());
        assertEquals(List.of(ilse.playerId()), team(match, 3).getJSONArray("members").toList());

        ready(ilse, true);
        awaitMatch(ilse, "Ilse ready", m -> standing(m, "Ilse").getBoolean("ready"));
        ilse.send(team(2));
        JSONObject moved = awaitMatch(vesper, "Ilse on Moss", m -> standing(m, "Ilse").getInt("team") == 2);
        JSONObject after = moved.getJSONObject("match");
        assertFalse(standing(after, "Ilse").getBoolean("ready"), "moving clears ready");
        assertEquals("lobby", after.getString("phase"));
        assertEquals(2, team(after, 2).getJSONArray("members").length());
        assertEquals(0, team(after, 3).getJSONArray("members").length());
        assertEquals(List.of(2, 2), teamsOf(after, "Corvin", "Ilse"), "standings sorted by team: Moss together");

        TestSocket brann = joinAs("Brann", "SHADE");
        awaitMatch(brann, "Brann on Blood", m -> seated(m) == 4 && standing(m, "Brann").getInt("team") == 3);
        brann.drain();
        brann.send(team(2));
        assertEquals("That team is full", brann.awaitType("error").getString("message"));
        brann.send(new JSONObject().put("command", "team").put("team", 5));
        assertEquals("Could not parse arguments", brann.awaitType("error").getString("message"));
        brann.send(new JSONObject().put("command", "team"));
        assertEquals("Could not parse arguments", brann.awaitType("error").getString("message"));
        brann.send(team(1));
        awaitMatch(vesper, "Brann on Dusk", m -> standing(m, "Brann").getInt("team") == 1);

        stop();
        sockets.clear();
        dominion = raise("--match", "10");
        TestSocket solo = joinAs("Solo", "HEXER");
        JSONObject alone = awaitMatch(solo, "seated", m -> seated(m) == 1).getJSONObject("match");
        assertEquals(1, alone.getInt("teamSize"));
        assertEquals(0, alone.getJSONArray("teams").length(), "no teams, no banners");
        assertEquals(0, alone.getJSONObject("you").getInt("team"));
        assertEquals(0, standing(alone, "Solo").getInt("team"));
        solo.send(team(1));
        assertEquals("Teams are off in this match", solo.awaitType("error").getString("message"));
    }

    /** #11: with every team full, a join is refused and the socket stays open to try again. */
    @Test
    void aFullMatchRefusesJoins() {
        dominion = raise("--match", "10", "--teams", "2", "-mc", "16");
        List<TestSocket> eight = new ArrayList<>();
        for (int i = 1; i <= 8; i++) eight.add(joinAs("Player" + i, "HEXER"));
        awaitMatch(eight.getFirst(), "eight seated", m -> seated(m) == 8 && everyoneOnATeam(m));

        TestSocket ninth = TestSocket.open(dominion.server().port());
        sockets.add(ninth);
        ninth.send(new JSONObject().put("command", "join").put("name", "Ninth"));
        assertEquals("Every team is full", ninth.awaitType("error").getString("message"));

        eight.getFirst().send(new JSONObject().put("command", "leave"));
        awaitMatch(eight.get(1), "seven seated", m -> seated(m) == 7);
        ninth.send(new JSONObject().put("command", "join").put("name", "Ninth"));
        ninth.awaitType("welcome");
        JSONObject seated = awaitMatch(ninth, "the ninth on Dusk", m -> seated(m) == 8 && everyoneOnATeam(m));
        assertEquals(1, seated.getJSONObject("match").getJSONObject("you").getInt("team"), "the seat freed on Dusk");
    }

    /** The headline names a leading team only once a team has players, as the solo lobby names a leader once one is seated. */
    @Test
    void anEmptyLobbysHeadlineNamesNoTeam() {
        dominion = raise("--match", "1", "--teams", "2");
        awaitHeadline("Match · lobby · 1:00");
        TestSocket vesper = seat("Vesper", "HEXER");
        awaitMatch(vesper, "Vesper on Dusk", m -> seated(m) == 1 && everyoneOnATeam(m));
        awaitHeadline("Match · lobby · 1:00 · Team Dusk 0");
        seat("Corvin", "BULWARK").send(team(1));
        awaitMatch(vesper, "Corvin on Dusk", m -> seated(m) == 2 && standing(m, "Corvin").getInt("team") == 1);
        awaitHeadline("Match · lobby · 1:00 · Team Dusk 0");
    }

    /** #12: one team, all ready, never starts; the host's {@code start} says why. */
    @Test
    void aMatchNeedsTwoTeams() {
        dominion = raise("--match", "1", "--teams", "2");
        StringBuilderConsole console = console();
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        awaitMatch(corvin, "both seated, on Dusk and Moss", m -> seated(m) == 2 && everyoneOnATeam(m));
        corvin.send(team(1));
        awaitMatch(vesper, "Corvin on Dusk", m -> seated(m) == 2 && standing(m, "Corvin").getInt("team") == 1);

        ready(vesper, true);
        ready(corvin, true);
        awaitMatch(vesper, "both ready", m -> standing(m, "Vesper").getBoolean("ready") && standing(m, "Corvin").getBoolean("ready"));
        for (JSONObject state : states(vesper.collect(1500))) {
            assertEquals("lobby", state.getJSONObject("match").getString("phase"), "one team alone never starts a match");
        }

        console.handle("start");
        console.awaitLine("A match needs at least 2 teams");
        for (JSONObject state : states(vesper.collect(500))) {
            assertEquals("lobby", state.getJSONObject("match").getString("phase"));
        }
    }

    /** #13: three against one, all ready, waits; the host's {@code start} begins it. */
    @Test
    void unevenTeamsNeedTheHost() {
        dominion = raise("--match", "1", "--teams", "3");
        StringBuilderConsole console = console();
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        TestSocket ilse = seat("Ilse", "SEER");
        TestSocket brann = seat("Brann", "SHADE");
        awaitMatch(brann, "four seated, on four teams", m -> seated(m) == 4 && everyoneOnATeam(m));
        corvin.send(team(1));
        ilse.send(team(1));
        awaitMatch(vesper, "three on Dusk", m -> seated(m) == 4 && team(m, 1).getJSONArray("members").length() == 3);

        List.of(vesper, corvin, ilse, brann).forEach(socket -> ready(socket, true));
        awaitMatch(vesper, "all four ready", m -> {
            JSONArray standings = m.getJSONArray("standings");
            for (int i = 0; i < standings.length(); i++) if (!standings.getJSONObject(i).getBoolean("ready")) return false;
            return true;
        });
        for (JSONObject state : states(vesper.collect(1500))) {
            assertEquals("lobby", state.getJSONObject("match").getString("phase"), "three against one waits for the host");
        }

        console.handle("start");
        JSONObject begun = brann.awaitNotice("The match begins: 1 minute, 2 teams. Each commander rises once.");
        assertEquals("running", begun.getJSONObject("match").getString("phase"));
    }

    /** #14: two teams of two begin together, with the notice, in their teams' colours, team-mates side by side. */
    @Test
    void teamsBeginTogether() {
        dominion = raise("--match", "1", "--teams", "2");
        Map<Integer, Position> risenAt = watchCommandersRise();
        Four four = beginTwoAgainstTwo();

        for (TestSocket socket : four.all()) {
            JSONObject begun = noticed(socket, "The match begins: 1 minute, 2 teams. Each commander rises once.");
            JSONObject match = begun.getJSONObject("match");
            assertEquals("running", match.getString("phase"));
            assertEquals(2, match.getInt("teamSize"));
            assertEquals(List.of(1, 2), sorted(teamNumbers(match.getJSONArray("teams"))), "the teams that began with members");
            assertEquals(socket == four.vesper || socket == four.ilse ? 1 : 2, match.getJSONObject("you").getInt("team"));
            assertEquals(List.of(1, 1), teamsOf(match, "Vesper", "Ilse"));
            assertEquals(List.of(2, 2), teamsOf(match, "Corvin", "Brann"));
            JSONArray players = begun.getJSONArray("players");
            for (int i = 0; i < players.length(); i++) {
                JSONObject player = players.getJSONObject(i);
                int on = standing(match, player.getString("name")).getInt("team");
                assertEquals(Team.of(on).color(), player.getString("color"), player.getString("name") + " in the team's colour");
            }
        }

        awaitRisen(risenAt, four.ids());
        assertTrue(risenAt.get(four.vesper.playerId()).distanceTo(risenAt.get(four.ilse.playerId())) <= 3,
                "Dusk starts together: " + risenAt);
        assertTrue(risenAt.get(four.corvin.playerId()).distanceTo(risenAt.get(four.brann.playerId())) <= 3,
                "Moss starts together: " + risenAt);
    }

    /** #15: a fallen commander rises within 3 of its living team-mate. */
    @Test
    void aRiseIsBesideATeamMate() {
        dominion = raise("--match", "1", "--teams", "2");
        Four four = beginTwoAgainstTwo();
        int vesperId = four.vesper.playerId();
        int ilseId = four.ilse.playerId();
        // Ilse waits in a corner, so a rise that landed anywhere would only rarely land beside her by chance.
        wardEveryCommander();
        int ilseCommander = onLoop(() -> commanderOf(ilseId).getId());
        four.ilse.send(new JSONObject().put("command", "move").put("units", new JSONArray().put(ilseCommander))
                .put("x", 1).put("y", 1).put("attackMove", false));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (onLoop(() -> commanderOf(ilseId).getPosition().distanceTo(new Position(1, 1))) > 1) {
            if (System.nanoTime() > deadline) fail("Ilse never reached the corner");
            sleep(100);
        }
        Position ilseAt = onLoop(() -> {
            Unit ilse = commanderOf(ilseId);
            ilse.apply(new StatusEffect(Status.ROOTED, 100, Long.MAX_VALUE, 0));
            ilse.apply(new StatusEffect(Status.WARD, 100, Long.MAX_VALUE, 0));
            return ilse.getPosition();
        });
        Map<Integer, Position> risenAt = watchCommandersRise();

        fell(vesperId, four.corvin.playerId());
        four.vesper.awaitNotice("Vesper has fallen. One rise left.");
        awaitRisen(risenAt, List.of(vesperId));
        assertTrue(risenAt.get(vesperId).distanceTo(ilseAt) <= 3,
                "Vesper rises beside Ilse at " + ilseAt + ", not at " + risenAt.get(vesperId));
    }

    /** #16: an out player whose team-mate fights on sees with the team; once the team is out, the whole map. */
    @Test
    void anOutPlayerSeesWithTheTeam() {
        dominion = raise("--match", "1", "--teams", "2");
        List<TestSocket> fifth = new ArrayList<>();
        Four four = beginTwoAgainstTwo(fifth);
        wardEveryCommander();

        putOut(four.vesper, "Vesper", four.corvin.playerId());
        JSONObject watching = awaitMatch(four.vesper, "Vesper out", m -> m.getJSONObject("you").getBoolean("out"));
        assertTrue(team(watching.getJSONObject("match"), 1).getBoolean("in"), "Dusk is in while Ilse is");
        assertEquals("running", watching.getJSONObject("match").getString("phase"));
        JSONObject sharing = four.vesper.awaitState(m -> m.getLong("tick") > watching.getLong("tick") + 3);
        assertFalse(everyTileVisible(sharing), "an out player whose team is in sees only what the team sees");
        Integer ilseCommander = onLoop(() -> dominion.engine().getPlayer(four.ilse.playerId()).getNecromancerId());
        assertNotNull(unit(sharing, ilseCommander), "the team's sight: Ilse's commander and what it sees");

        putOut(four.ilse, "Ilse", four.corvin.playerId());
        JSONObject teamOut = four.vesper.awaitNotice("Team Dusk is out.");
        assertEquals("running", teamOut.getJSONObject("match").getString("phase"), "Moss and Blood fight on");
        JSONObject later = four.vesper.awaitState(m -> m.getLong("tick") > teamOut.getLong("tick") + 3);
        assertTrue(everyTileVisible(later), "once the team is out, the whole map");
    }

    /** #17: the second Moss fall puts Moss out and ends the match for Dusk, with a final blow, and it's recorded. */
    @Test
    void theLastTeamStandingWins() throws SQLException {
        dominion = raise("--match", "1", "--teams", "2");
        Four four = beginTwoAgainstTwo();
        wardEveryCommander();
        int vesperId = four.vesper.playerId();

        putOut(four.corvin, "Corvin", vesperId);
        JSONObject oneOut = awaitMatch(four.vesper, "Corvin out", m -> !standing(m, "Corvin").getBoolean("in"));
        assertTrue(team(oneOut.getJSONObject("match"), 2).getBoolean("in"), "Moss is in while Brann is");
        assertEquals("running", oneOut.getJSONObject("match").getString("phase"));

        Position tile = putOut(four.brann, "Brann", vesperId);
        JSONObject moss = four.vesper.awaitNotice("Team Moss is out.");
        assertTrue(moss.getJSONObject("you").getJSONArray("notices").toList().indexOf("Brann has fallen and is out.")
                < moss.getJSONObject("you").getJSONArray("notices").toList().indexOf("Team Moss is out."),
                "the player's line, then the team's");
        JSONObject over = awaitMatch(four.ilse, "the match to end", m -> m.getString("phase").equals("over"));
        JSONObject result = over.getJSONObject("match");
        assertEquals("Team Dusk", result.getString("winner"));
        assertEquals(1, result.getInt("winnerTeam"));
        assertFalse(result.getBoolean("draw"));
        JSONObject blow = result.getJSONObject("finalBlow");
        assertEquals("Brann", blow.getString("victim"));
        assertEquals("Vesper", blow.getString("by"));
        assertEquals(tile.x(), blow.getInt("x"));
        assertEquals(tile.y(), blow.getInt("y"));
        assertFalse(team(result, 2).getBoolean("in"));
        assertTrue(team(result, 1).getBoolean("in"));
        awaitLongNotice(four.ilse, "Team Dusk is the last team standing.", 10);

        List<String[]> rows = recorded();
        assertEquals(1, rows.size());
        assertEquals("Team Dusk", rows.getFirst()[0]);
        JSONObject standings = new JSONObject(rows.getFirst()[1]);
        assertEquals(2, standings.getInt("teamSize"), "a team match's standings are the object");
        assertEquals(4, standings.getJSONArray("rows").length());
        for (int i = 0; i < 4; i++) {
            JSONObject row = standings.getJSONArray("rows").getJSONObject(i);
            assertEquals(row.getString("name").matches("Vesper|Ilse") ? 1 : 2, row.getInt("team"), row.toString());
        }
    }

    /** #18: a team scores its members' sum; at time the higher team wins on score, with no final blow. */
    @Test
    void teamScoresAreSummed() {
        dominion = raise("--match", "1", "--teams", "2");
        Four four = beginTwoAgainstTwo();
        wardEveryCommander();
        int vesperId = four.vesper.playerId();
        int ilseId = four.ilse.playerId();
        int corvinId = four.corvin.playerId();

        destroySummons(four.brann.playerId(), vesperId, 5);
        destroySummons(four.brann.playerId(), ilseId, 3);
        destroySummons(four.vesper.playerId(), corvinId, 6);
        JSONObject scored = awaitMatch(four.vesper, "the scores", m -> standing(m, "Vesper").getInt("score") == 5
                && standing(m, "Ilse").getInt("score") == 3 && standing(m, "Corvin").getInt("score") == 6);
        JSONObject match = scored.getJSONObject("match");
        assertEquals(8, team(match, 1).getInt("score"), "Dusk: 5 + 3");
        assertEquals(6, team(match, 2).getInt("score"), "Moss: 6 + 0");
        assertEquals(1, match.getJSONArray("teams").getJSONObject(0).getInt("team"), "teams lead with the top score");
        awaitHeadline("Match · running · \\d:\\d\\d · Team Dusk 8");

        runOutTheClock(60);

        JSONObject over = four.corvin.awaitNotice("Team Dusk wins the match with 8.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertEquals("Team Dusk", result.getString("winner"), "the team, though Corvin has the top score of anyone");
        assertEquals(1, result.getInt("winnerTeam"));
        assertTrue(result.isNull("finalBlow"), "a match won on score has no final blow");
    }

    /** #19: two teams level at time go to sudden death; the others collapse; the last contending team wins. */
    @Test
    void suddenDeathIsBetweenTeams() {
        dominion = raise("--match", "1", "--teams", "2");
        List<TestSocket> fifth = new ArrayList<>();
        Four four = beginTwoAgainstTwo(fifth);
        TestSocket wren = fifth.getFirst();
        wardEveryCommander();
        int vesperId = four.vesper.playerId();
        int corvinId = four.corvin.playerId();

        putOut(four.ilse, "Ilse", corvinId);
        destroySummons(wren.playerId(), vesperId, 10);
        awaitMatch(four.vesper, "Dusk and Moss level", m -> team(m, 1).getInt("score") == 10 && team(m, 2).getInt("score") == 10);

        runOutTheClock(60);

        JSONObject sudden = four.vesper.awaitNotice(
                "Time. Team Dusk and Team Moss are level on 10. Sudden death: no rises, last team standing wins.");
        JSONObject status = sudden.getJSONObject("match");
        assertEquals("sudden-death", status.getString("phase"));
        List<Integer> stillIn = new ArrayList<>(List.of(vesperId, corvinId, four.brann.playerId()));
        assertEquals(sorted(stillIn), sorted(status.getJSONArray("contenders").toList().stream().map(id -> (Integer) id).toList()),
                "the contending teams' members still in; not Ilse, who is out, nor Wren");
        assertEquals(0, status.getJSONObject("you").getInt("risesLeft"));
        JSONObject wrenView = awaitMatch(wren, "Wren out", m -> m.getJSONObject("you").getBoolean("out"));
        assertEquals(0, wrenView.getJSONObject("match").getJSONObject("you").getInt("risesLeft"));
        Integer wrenCommander = onLoop(() -> dominion.engine().getPlayer(wren.playerId()).getNecromancerId());
        assertNull(wrenCommander, "Blood's commander collapsed");
        wren.send(new JSONObject().put("command", "leave"));
        wren.awaitClose();

        fell(corvinId, vesperId);
        four.vesper.awaitNotice("Corvin has fallen and is out.");
        fell(four.brann.playerId(), vesperId);
        four.vesper.awaitNotice("Team Moss is out.");
        JSONObject over = awaitMatch(four.vesper, "the match to end", m -> m.getString("phase").equals("over"));
        assertEquals("Team Dusk", over.getJSONObject("match").getString("winner"));
        assertEquals("Brann", over.getJSONObject("match").getJSONObject("finalBlow").getString("victim"));
        awaitLongNotice(four.vesper, "Team Dusk is the last team standing.", 10);
        assertEquals(0, told(four.vesper, "Team Blood is out."),
                "a team swept out by sudden death gets no line, not even when its player then leaves");
    }

    /** #20: sudden death that runs out is a draw between the teams. */
    @Test
    void suddenDeathCanDrawBetweenTeams() {
        dominion = raise("--match", "1", "--teams", "2");
        Four four = beginTwoAgainstTwo();

        runOutTheClock(60);
        four.vesper.awaitNotice("Time. Team Dusk and Team Moss are level on 0. Sudden death: no rises, last team standing wins.");
        runOutTheClock(180);

        JSONObject over = four.corvin.awaitNotice("The match is drawn between Team Dusk and Team Moss.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("over", result.getString("phase"));
        assertTrue(result.getBoolean("draw"));
        assertTrue(result.isNull("winner"));
        assertTrue(result.isNull("winnerTeam"));
        assertTrue(result.isNull("finalBlow"));
    }

    /**
     * #17 with leavers: a team put out by its last member leaving is told once, its score keeps what the
     * leavers scored, and a team left alone in wins with no final blow.
     */
    @Test
    void aLeaverCanPutATeamOutOnce() {
        dominion = raise("--match", "1", "--teams", "2");
        List<TestSocket> fifth = new ArrayList<>();
        Four four = beginTwoAgainstTwo(fifth);
        TestSocket wren = fifth.getFirst();
        wardEveryCommander();

        destroySummons(wren.playerId(), four.corvin.playerId(), 3);
        putOut(four.corvin, "Corvin", four.vesper.playerId());
        awaitMatch(four.vesper, "Corvin out, Moss on 3", m -> !standing(m, "Corvin").getBoolean("in")
                && team(m, 2).getInt("score") == 3);

        leave(four.brann);
        JSONObject mossOut = four.vesper.awaitNotice("Team Moss is out.");
        assertEquals("running", mossOut.getJSONObject("match").getString("phase"), "Dusk and Blood fight on");
        leave(four.corvin);
        four.vesper.collect(300);
        JSONObject left = awaitMatch(four.vesper, "Moss out, both gone", m -> !team(m, 2).getBoolean("in"));
        assertEquals(3, team(left.getJSONObject("match"), 2).getInt("score"), "the leavers' scores stay in the team's sum");

        leave(wren);
        four.vesper.awaitNotice("Team Blood is out.");
        JSONObject result = awaitMatch(four.ilse, "the match to end", m -> m.getString("phase").equals("over")).getJSONObject("match");
        assertEquals("Team Dusk", result.getString("winner"));
        assertEquals(1, result.getInt("winnerTeam"));
        assertTrue(result.isNull("finalBlow"), "leaving is not a fall");
        assertEquals(3, team(result, 2).getInt("score"));
        four.vesper.collect(500);
        assertEquals(1, told(four.vesper, "Team Dusk is the last team standing."));
        assertEquals(1, told(four.vesper, "Team Moss is out."), "Moss is told out once, not again when Corvin leaves");
        assertEquals(1, told(four.vesper, "Team Blood is out."));
    }

    /** A team's only player leaving on the very step the match begins is told out, before the last team standing. */
    @Test
    void aTeamWhoseOnlyPlayerLeavesAsTheMatchBeginsIsOut() throws Exception {
        dominion = raise("--match", "1", "--teams", "2");
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        awaitMatch(vesper, "Vesper on Dusk, Corvin on Moss", m -> seated(m) == 2 && everyoneOnATeam(m));
        int corvinId = corvin.playerId();

        // Hold the loop over the start until Corvin's leave is queued behind it (the director's leave listener
        // runs before this one), so it lands on the same step, before any join into the match world has.
        CountDownLatch gone = new CountDownLatch(1);
        dominion.server().addLeaveListener(id -> {
            if (id == corvinId) gone.countDown();
        });
        CompletableFuture<String> started = new CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            started.complete(dominion.match().start());
            try {
                gone.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertEquals("The match begins: 1 minute, 2 teams. Each commander rises once.", started.get(8, TimeUnit.SECONDS));
        corvin.send(new JSONObject().put("command", "leave"));

        awaitLongNotice(vesper, "Team Moss is out.", 10);
        vesper.collect(1000);
        List<JSONObject> states = states(vesper.history());
        int moss = firstTelling(states, "Team Moss is out.");
        int won = firstTelling(states, "Team Dusk is the last team standing.");
        assertTrue(moss >= 0 && won > moss, "Moss is told out, then Dusk the last team standing: " + moss + ", " + won);
        JSONObject result = states.get(won).getJSONObject("match");
        assertEquals("Team Dusk", result.getString("winner"));
        assertTrue(result.isNull("finalBlow"), "leaving is not a fall");
    }

    private static int firstTelling(List<JSONObject> states, String notice) {
        for (int i = 0; i < states.size(); i++) {
            if (states.get(i).getJSONObject("you").getJSONArray("notices").toList().contains(notice)) return i;
        }
        return -1;
    }

    /** #23's guard from this side: without teams there is never a winning team. */
    @Test
    void withoutTeamsThereIsNoWinnerTeam() {
        dominion = raise("--match", "1");
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        awaitMatch(vesper, "both seated", m -> seated(m) == 2);
        ready(vesper, true);
        ready(corvin, true);
        awaitMatch(vesper, "the match", m -> m.getString("phase").equals("running"));
        leave(corvin);

        JSONObject over = vesper.awaitNotice("Vesper is the last one standing.");
        JSONObject result = over.getJSONObject("match");
        assertEquals("Vesper", result.getString("winner"));
        assertTrue(result.isNull("winnerTeam"), "winnerTeam is null at teamSize 1");
        assertEquals(1, result.getInt("teamSize"));
    }

    /**
     * #14, a seat whose join hasn't landed in the lobby world when the host starts: it is put on the smallest
     * team at once, and the match world plays it on that team, in that colour, as the director shows it.
     */
    @Test
    void aSeatStillJoiningAsTheMatchBeginsPlaysOnItsTeam() throws Exception {
        dominion = raise("--match", "1", "--teams", "2");
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        awaitMatch(corvin, "both seated", m -> seated(m) == 2 && everyoneOnATeam(m));

        // Hold the loop: Ilse's seat is taken and her join queued, but no tick lands it, before the host starts.
        CompletableFuture<String> started = new CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (dominion.server().joinedCount() < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
            started.complete(dominion.match().start());
        });
        TestSocket ilse = joinAs("Ilse", "SEER");
        assertEquals("The match begins: 1 minute, 3 teams. Each commander rises once.", started.get(8, TimeUnit.SECONDS),
                "Ilse counted on Blood, the smallest team");
        int ilseId = ilse.awaitType("welcome").getInt("playerId");

        awaitMatch(ilse, "the match, Ilse on the field", m -> m.getString("phase").equals("running"));
        ilse.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        int[] sides = onLoop(() -> new int[] {dominion.engine().sides().teamOf(ilseId), dominion.match().teamOf(ilseId)});
        assertEquals(3, sides[0], "the match world plays Ilse on Blood");
        assertEquals(3, sides[1], "as the director shows her");
        assertEquals(Team.of(3).color(), onLoop(() -> dominion.engine().getPlayer(ilseId).getColor()));
        JSONObject later = awaitMatch(vesper, "three in the match", m -> seated(m) == 3);
        assertEquals(3, standing(later.getJSONObject("match"), "Ilse").getInt("team"), "still Blood, not assigned again");
    }

    /** #21: after the results the lobby opens with the teams as they were, nobody ready. */
    @Test
    void theLobbyKeepsTheTeams() {
        dominion = raise("--match", "1", "--teams", "2");
        Four four = beginTwoAgainstTwo();

        runOutTheClock(60);
        awaitMatch(four.vesper, "sudden death", m -> m.getString("phase").equals("sudden-death"));
        runOutTheClock(180);
        awaitMatch(four.vesper, "the match to end", m -> m.getString("phase").equals("over"));

        JSONObject lobby = awaitLongNotice(four.vesper, "Back to the lobby. Ready up for the next match.", 30);
        JSONObject match = lobby.getJSONObject("match");
        assertEquals("lobby", match.getString("phase"));
        assertEquals(List.of(1, 1), teamsOf(match, "Vesper", "Ilse"), "Dusk kept");
        assertEquals(List.of(2, 2), teamsOf(match, "Corvin", "Brann"), "Moss kept");
        for (String name : List.of("Vesper", "Ilse", "Corvin", "Brann")) {
            assertFalse(standing(match, name).getBoolean("ready"), "readiness resets in the lobby");
        }
        assertEquals(4, match.getJSONArray("teams").length(), "four banners again");
    }

    // ------------------------------------------------------------------ helpers

    /** Vesper and Ilse on Dusk, Corvin and Brann on Moss: four players readied into a running match. */
    private record Four(TestSocket vesper, TestSocket corvin, TestSocket ilse, TestSocket brann) {
        List<TestSocket> all() {
            return List.of(vesper, corvin, ilse, brann);
        }

        List<Integer> ids() {
            return all().stream().map(TestSocket::playerId).toList();
        }
    }

    private Four beginTwoAgainstTwo() {
        return beginTwoAgainstTwo(null);
    }

    /** As above, with {@code fifth} (if not null) seated last, alone on Blood. */
    private Four beginTwoAgainstTwo(List<TestSocket> fifth) {
        TestSocket vesper = seat("Vesper", "HEXER");
        TestSocket corvin = seat("Corvin", "BULWARK");
        TestSocket ilse = seat("Ilse", "SEER");
        TestSocket brann = seat("Brann", "SHADE");
        awaitMatch(brann, "four seated, on four teams", m -> seated(m) == 4 && everyoneOnATeam(m));
        ilse.send(team(1));
        brann.send(team(2));
        awaitMatch(vesper, "two on Dusk and two on Moss", m -> seated(m) == 4 && standing(m, "Ilse").getInt("team") == 1
                && standing(m, "Brann").getInt("team") == 2);
        Four four = new Four(vesper, corvin, ilse, brann);
        List<TestSocket> everyone = new ArrayList<>(four.all());
        if (fifth != null) {
            TestSocket wren = seat("Wren", "HEXER");
            awaitMatch(wren, "Wren on Blood", m -> seated(m) == 5 && standing(m, "Wren").getInt("team") == 3);
            fifth.add(wren);
            everyone.add(wren);
        }
        everyone.forEach(socket -> ready(socket, true));
        for (TestSocket socket : everyone) {
            awaitMatch(socket, "the match to begin", m -> m.getString("phase").equals("running"));
            socket.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        }
        return four;
    }

    /** Where each player's commander rises next, by player id, read from the engine's own SUMMON as it lands. */
    private Map<Integer, Position> watchCommandersRise() {
        Map<Integer, Position> risenAt = new ConcurrentHashMap<>();
        dominion.server().addTickListener(engine -> {
            for (GameEvent event : engine.getEvents()) {
                if (event.kind() != GameEvent.Kind.SUMMON) continue;
                for (Player player : engine.getPlayers()) {
                    Integer commander = player.getNecromancerId();
                    if (commander != null && commander == event.a()) {
                        risenAt.putIfAbsent(player.getId(), new Position(event.x(), event.y()));
                    }
                }
            }
        });
        return risenAt;
    }

    /** The dashboard's headline, once it matches this pattern. */
    private void awaitHeadline(String pattern) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (dominion.match().headline().matches(pattern)) return;
            sleep(50);
        }
        fail("the headline never read " + pattern + ": " + dominion.match().headline());
    }

    private static void awaitRisen(Map<Integer, Position> risenAt, List<Integer> ids) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (risenAt.keySet().containsAll(ids)) return;
            sleep(50);
        }
        fail("commanders " + ids + " never rose: " + risenAt);
    }

    private Unit commanderOf(int playerId) {
        GameEngine engine = dominion.engine();
        return engine.getUnit(engine.getPlayer(playerId).getNecromancerId());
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

    /** Fells this player's commander, the blow credited to {@code byPlayerId}, once it stands; returns the tile. */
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

    /**
     * Puts a player out: fells their commander, lets it rise, fells it again, each blow by {@code byPlayerId}.
     * Returns the tile of the second fall.
     */
    private Position putOut(TestSocket victim, String name, int byPlayerId) {
        fell(victim.playerId(), byPlayerId);
        victim.awaitNotice(name + " has fallen. One rise left.");
        wardEveryCommander();
        runTicks(dominion.engine().getRules().respawnTicks() + 5);
        victim.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        wardEveryCommander();
        Position tile = fell(victim.playerId(), byPlayerId);
        victim.awaitNotice(name + " has fallen and is out.");
        return tile;
    }

    /** Summons this many of the owner's first retinue type onto free ground and destroys them, credited to {@code byPlayerId}. */
    private void destroySummons(int ownerId, int byPlayerId, int count) {
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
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

    private static void leave(TestSocket socket) {
        socket.send(new JSONObject().put("command", "leave"));
        socket.awaitClose();
    }

    /** How many states told this socket's player this notice, over everything it has had. */
    private static long told(TestSocket socket, String notice) {
        return socket.history().stream()
                .filter(m -> TestSocket.isState(m) && m.getJSONObject("you").getJSONArray("notices").toList().contains(notice))
                .count();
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

    private boolean everyTileVisible(JSONObject state) {
        byte[] fog = Base64.getDecoder().decode(state.getString("fog"));
        int tiles = dominion.map().getWidth() * dominion.map().getHeight();
        for (int i = 0; i < tiles; i++) {
            if ((fog[i >> 3] & (1 << (i & 7))) == 0) return false;
        }
        return true;
    }

    private static JSONObject unit(JSONObject state, Integer id) {
        if (id == null) return null;
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) {
            if (units.getJSONObject(i).getInt("id") == id) return units.getJSONObject(i);
        }
        return null;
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

    /** The state that carried this notice, among everything the socket has had or has still to come. */
    private static JSONObject noticed(TestSocket socket, String notice) {
        return socket.history().stream()
                .filter(m -> TestSocket.isState(m) && m.getJSONObject("you").getJSONArray("notices").toList().contains(notice))
                .findFirst().orElseGet(() -> socket.awaitNotice(notice));
    }

    private static List<JSONObject> states(List<JSONObject> messages) {
        return messages.stream().filter(TestSocket::isState).toList();
    }

    private static List<Integer> teamNumbers(JSONArray teams) {
        List<Integer> numbers = new ArrayList<>();
        for (int i = 0; i < teams.length(); i++) numbers.add(teams.getJSONObject(i).getInt("team"));
        return numbers;
    }

    private static List<Integer> sorted(List<Integer> ids) {
        List<Integer> list = new ArrayList<>(ids);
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

    private Dominion raise(String... match) {
        List<String> args = new ArrayList<>(List.of("-p", "0", "--no-beacon", "--seed", "7", "-m", ARENA,
                "--db", dir.resolve("matches.db").toString()));
        args.addAll(List.of(match));
        try {
            return Dominion.raise(ServerOptions.parse(args.toArray(String[]::new)));
        } catch (IllegalArgumentException | IOException e) {
            return fail("the server would not start: " + e.getMessage());
        }
    }

    private TestSocket joinAs(String name, String commander) {
        TestSocket socket = TestSocket.open(dominion.server().port());
        sockets.add(socket);
        socket.send(new JSONObject().put("command", "join").put("name", name).put("commander", commander));
        return socket;
    }

    /** Joins and waits for the welcome, so players are seated, and put on teams, in the order the test names them. */
    private TestSocket seat(String name, String commander) {
        TestSocket socket = joinAs(name, commander);
        socket.awaitType("welcome");
        return socket;
    }

    private static JSONObject team(int number) {
        return new JSONObject().put("command", "team").put("team", number);
    }

    private static void ready(TestSocket socket, boolean ready) {
        socket.send(new JSONObject().put("command", "ready").put("ready", ready));
    }

    private static JSONObject awaitMatch(TestSocket socket, String what, Predicate<JSONObject> match) {
        return socket.await(what, m -> TestSocket.isState(m) && m.has("match") && match.test(m.getJSONObject("match")));
    }

    private static int seated(JSONObject match) {
        return match.getJSONArray("standings").length();
    }

    private static boolean everyoneOnATeam(JSONObject match) {
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).optInt("team", 0) == 0) return false;
        }
        return true;
    }

    private static JSONObject standing(JSONObject match, String name) {
        JSONArray standings = match.getJSONArray("standings");
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).getString("name").equals(name)) return standings.getJSONObject(i);
        }
        return fail(name + " is not in the standings: " + standings);
    }

    private static JSONObject team(JSONObject match, int number) {
        JSONArray teams = match.getJSONArray("teams");
        for (int i = 0; i < teams.length(); i++) {
            if (teams.getJSONObject(i).getInt("team") == number) return teams.getJSONObject(i);
        }
        return fail("no team " + number + " in " + teams);
    }

    private static List<String> teamNames(JSONArray teams) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < teams.length(); i++) names.add(teams.getJSONObject(i).getString("name"));
        return names;
    }

    /** The named players' teams, checking they sit side by side in the standings. */
    private static List<Integer> teamsOf(JSONObject match, String first, String second) {
        JSONArray standings = match.getJSONArray("standings");
        int at = -1;
        for (int i = 0; i < standings.length(); i++) {
            if (standings.getJSONObject(i).getString("name").equals(first)) at = i;
        }
        assertTrue(at >= 0 && at + 1 < standings.length()
                && standings.getJSONObject(at + 1).getString("name").equals(second)
                || at > 0 && standings.getJSONObject(at - 1).getString("name").equals(second), standings.toString());
        return List.of(standing(match, first).getInt("team"), standing(match, second).getInt("team"));
    }
}
