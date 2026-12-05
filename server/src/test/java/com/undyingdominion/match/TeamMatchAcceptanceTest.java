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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    // ------------------------------------------------------------------ helpers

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
