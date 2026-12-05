package com.undyingdominion.story;

import com.undyingdominion.TestSocket;
import com.undyingdominion.game.Unit;
import com.undyingdominion.net.GameServer;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A campaign played over a real WebSocket: briefing, objective in the state, victory, next chapter. */
class StoryAcceptanceTest {

    private GameServer server;
    private TestSocket socket;

    @AfterEach
    void stop() {
        if (socket != null) socket.abort();
        if (server != null) server.stop();
    }

    @Test
    void aChapterIsBriefedWonAndFollowedByTheNext() throws Exception {
        StoryDirector director = new StoryDirector(Campaign.load(ChapterRunTest.folder()), new Random(4))
                .secondsBetweenChapters(1);
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);

        socket = TestSocket.join(server.port(), "Vesper");

        JSONObject welcome = socket.awaitType("welcome");
        assertEquals(20, welcome.getJSONObject("map").getInt("width"));
        assertTrue(welcome.getJSONObject("unitTypes").getJSONObject("TEST_WARDEN").getBoolean("boss"));

        JSONObject briefing = socket.awaitType("story");
        assertEquals("briefing", briefing.getString("kind"));
        assertEquals("The Yard", briefing.getString("title"));

        JSONObject state = socket.awaitType("state", m -> m.has("story"));
        assertEquals("Defeat the warden", state.getJSONObject("story").getString("objective"));
        JSONObject goal = state.getJSONObject("story").getJSONObject("goal");
        assertEquals("KILL_BOSS", goal.getString("kind"));
        assertEquals(0, goal.getInt("done"));
        assertEquals(1, goal.getInt("of"));
        assertFalse(state.getJSONObject("story").has("timeLeft"), "the yard has no time limit, so no clock");
        assertFalse(state.getJSONObject("story").has("timeLimit"));
        socket.send("{\"command\":\"summon\",\"unit\":\"SKELETON_WARRIOR\"}");
        socket.awaitType("state", m -> m.getJSONObject("you").getInt("legion") == 1);

        server.runOnLoop(() -> server.engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("TEST_WARDEN"))
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));

        JSONObject victory = socket.awaitType("story", m -> m.getString("kind").equals("victory"));
        assertEquals("The yard is quiet.", victory.getJSONArray("lines").getString(0));

        JSONObject nextWelcome = socket.awaitType("welcome");
        assertEquals(16, nextWelcome.getJSONObject("map").getInt("width"), "the second chapter's map");
        assertEquals(welcome.getInt("playerId"), nextWelcome.getInt("playerId"), "the same player carried over");
        JSONObject nextBriefing = socket.awaitType("story");
        assertEquals("The Hall", nextBriefing.getString("title"));
        JSONObject nextState = socket.awaitState(m -> m.getJSONObject("story").getString("title").equals("The Hall"));
        assertEquals(1, nextState.getJSONObject("you").getInt("legion"), "the summoned skeleton came along");
    }

    @Test
    void twoChapterJumpsInOneStepKeepTheLegionAndTheLevel() throws Exception {
        StoryDirector director = new StoryDirector(Campaign.load(ChapterRunTest.folder()), new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitType("state", m -> m.has("story"));
        socket.send("{\"command\":\"summon\",\"unit\":\"SKELETON_WARRIOR\"}");
        int level = socket.awaitType("state", m -> m.getJSONObject("you").getInt("legion") == 1)
                .getJSONObject("you").getInt("level");

        // The host's console can send two chapter commands that land on the same step.
        server.runOnLoop(() -> {
            director.jumpTo(2);
            director.jumpTo(1);
        });

        JSONObject back = socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 1
                && !m.getJSONObject("you").isNull("necromancerId") && socket.collect(0).isEmpty());
        assertEquals(1, back.getJSONObject("you").getInt("legion"), "the skeleton came through both jumps");
        assertEquals(level, back.getJSONObject("you").getInt("level"));
    }

    @Test
    void aJumpToALaterChapterAppliesEverythingTaughtBefore() throws Exception {
        StoryDirector director = new StoryDirector(KitFixture.campaign(), new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitType("state", m -> m.has("story"));
        assertFalse(server.engine().hasLearned("LICH"));

        server.runOnLoop(() -> director.jumpTo(3));

        JSONObject vault = socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 3
                && !m.getJSONObject("you").isNull("necromancerId"));
        assertEquals(10, vault.getJSONObject("you").getInt("level"), "chapter 1's floor, carried to chapter 3");
        assertEquals(4500, vault.getJSONObject("you").getInt("xp"));
        assertTrue(server.engine().hasLearned(KitFixture.SKILL), "chapter 2's start unlock");
        assertTrue(server.engine().hasLearned("LICH"), "chapter 2's trigger unlock, though that trigger never fired here");
    }

    @Test
    void aRejoinNeitherLiftsAgainNorRetellsWhatWasLearned() throws Exception {
        StoryDirector director = new StoryDirector(KitFixture.campaign(), new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        JSONObject welcome = socket.awaitType("welcome");
        int id = welcome.getInt("playerId");
        socket.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        // Played with the kit fixture's necromancer, which has the Lich locked; then taught it, as a trigger does.
        server.runOnLoop(() -> {
            server.engine().getPlayer(id).pick(KitFixture.necromancer());
            server.engine().getPlayer(id).rise();
        });
        socket.awaitState(m -> m.getJSONObject("you").getJSONArray("locked").toList().contains("LICH"));
        server.runOnLoop(() -> server.engine().learn("LICH", true));
        JSONObject before = socket.awaitNotice("You learned Lich.");
        com.undyingdominion.game.Player player = server.engine().getPlayer(id);

        socket.abort();
        socket = TestSocket.rejoin(server.port(), welcome.getString("token"));
        assertEquals(id, socket.awaitType("welcome").getInt("playerId"));
        JSONObject after = socket.awaitState(m -> true);
        java.util.List<JSONObject> later = socket.collect(1500);

        assertTrue(player == server.engine().getPlayer(id), "the rejoin claimed the same player; nothing joined anew");
        for (String field : java.util.List.of("level", "xp", "legionCap")) {
            assertEquals(before.getJSONObject("you").getInt(field), after.getJSONObject("you").getInt(field), field);
        }
        assertEquals(java.util.List.of(KitFixture.SKILL), after.getJSONObject("you").getJSONArray("locked").toList(),
                "the Lich stays learned; Grave Shield is taught only from the crypt on");
        java.util.List<JSONObject> all = new java.util.ArrayList<>(later);
        all.add(after);
        assertFalse(all.stream().filter(m -> m.getString("type").equals("state"))
                        .anyMatch(m -> m.getJSONObject("you").getJSONArray("notices").toList().contains("You learned Lich.")),
                "what was learned isn't announced again");
    }

    @Test
    void pickupsShowThroughTheFog() throws Exception {
        StoryDirector director = new StoryDirector(Campaign.load(ChapterRunTest.dunesFolder()), new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        TestSocket rook = TestSocket.join(server.port(), "Rook");
        try {
            JSONObject state = socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
            JSONObject rookState = rook.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
            String all = "[{\"id\":\"DUSK_BERRY\",\"label\":\"Dusk Berry\",\"x\":5,\"y\":2},"
                    + "{\"id\":\"DUSK_BERRY\",\"label\":\"Dusk Berry\",\"x\":7,\"y\":6},"
                    + "{\"id\":\"DUSK_BERRY\",\"label\":\"Dusk Berry\",\"x\":14,\"y\":8}]";
            assertEquals(new org.json.JSONArray(all).toString(), state.getJSONObject("story").getJSONArray("pickups").toString());
            assertEquals(new org.json.JSONArray(all).toString(), rookState.getJSONObject("story").getJSONArray("pickups").toString(),
                    "every player sees every berry");
            assertFalse(state.getJSONArray("units").toString().contains("SAND_MATRIARCH"),
                    "the far side of the dunes is fogged, yet its berry at 14,8 is listed");

            int commander = state.getJSONObject("you").getInt("necromancerId");
            socket.send(new JSONObject().put("command", "move").put("units", new org.json.JSONArray().put(commander))
                    .put("x", 5).put("y", 2).toString());
            socket.awaitNotice("The Dusk Berry restores 40 soul energy.");
            JSONObject after = rook.awaitState(m -> m.getJSONObject("story").getJSONArray("pickups").length() == 2);
            assertEquals(7, after.getJSONObject("story").getJSONArray("pickups").getJSONObject(0).getInt("x"),
                    "the taken berry is gone for everyone");
        } finally {
            rook.abort();
        }
    }

    @Test
    void aResumedCampaignSaysWhichChapterItResumesAt() throws Exception {
        Campaign campaign = Campaign.load(ChapterRunTest.folder());
        assertEquals("Campaign \"" + campaign.title() + "\" begins with chapter 1: The Yard",
                new StoryDirector(campaign, new Random(4)).openingLine());

        StoryDirector director = new StoryDirector(campaign, new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        server.runOnLoop(() -> director.jumpTo(2));
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitState(m -> m.has("story") && m.getJSONObject("story").getInt("chapter") == 2);
        StoryDirector resumed = StoryDirector.resume(campaign, new Random(4), director.capture(), server.engine().capture());
        assertEquals("Campaign \"" + campaign.title() + "\" resumes at chapter 2: The Hall", resumed.openingLine());
    }
}
