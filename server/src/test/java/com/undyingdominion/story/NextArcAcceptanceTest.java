package com.undyingdominion.story;

import com.undyingdominion.TestSocket;
import com.undyingdominion.game.Unit;
import com.undyingdominion.net.GameServer;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** After the last chapter, on to the next arc (docs/design/modes.md §12.2), played over a real WebSocket. */
class NextArcAcceptanceTest {

    private GameServer server;
    private TestSocket socket;

    @AfterEach
    void stop() {
        if (socket != null) socket.abort();
        if (server != null) server.stop();
    }

    @Test
    void theFinaleNamesTheNextArc() throws Exception {
        StoryDirector director = play(Campaign.load(CampaignNextTest.arc("first")));
        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);

        JSONObject finale = winTheChapter();

        assertEquals("A First Arc", finale.getString("campaign"));
        assertEquals("The first arc is over.", finale.getJSONArray("lines").getString(1));
        JSONObject next = finale.getJSONObject("next");
        assertEquals("A Second Arc", next.getString("title"));
        assertEquals(2, next.getInt("chapters"));
        assertEquals(4, next.getInt("startLevel"));
    }

    @Test
    void aFinaleWithNoNextArcNamesNone() throws Exception {
        StoryDirector director = play(Campaign.load(ChapterRunTest.folder()));
        server.runOnLoop(() -> director.jumpTo(2));  // the hall: hold for three seconds

        JSONObject finale = socket.awaitType("story", m -> m.getString("kind").equals("finale"));

        assertFalse(finale.has("next"), "nothing follows the trial campaign: " + finale);
    }

    @Test
    void nextArcIsRefusedUntilTheLastChapterIsWon() throws Exception {
        StoryDirector director = play(Campaign.load(CampaignNextTest.arc("first")));

        socket.send("{\"command\":\"next-arc\"}");
        assertEquals("The arc isn't finished", socket.awaitType("error").getString("message"), "in the first chapter");

        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        socket.send("{\"command\":\"next-arc\"}");
        assertEquals("The arc isn't finished", socket.awaitType("error").getString("message"),
                "in the last chapter, before it is won");
        assertEquals("A First Arc", director.campaign().title());
    }

    @Test
    void nextArcIsRefusedWhenNothingFollows() throws Exception {
        StoryDirector director = play(Campaign.load(ChapterRunTest.folder()));
        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitType("story", m -> m.getString("kind").equals("finale"));

        socket.send("{\"command\":\"next-arc\"}");

        assertEquals("There is no next arc", socket.awaitType("error").getString("message"));
    }

    @Test
    void continuingPlaysTheNextArcsFirstChapterAtItsStartLevelWithTheLegionCarried() throws Exception {
        StoryDirector director = play(Campaign.load(CampaignNextTest.arc("first")));
        int playerId = socket.playerId();
        socket.send("{\"command\":\"summon\",\"unit\":\"SKELETON_WARRIOR\"}");
        socket.awaitState(m -> m.getJSONObject("you").getInt("legion") == 1);
        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        winTheChapter();

        socket.send("{\"command\":\"next-arc\"}");

        JSONObject welcome = socket.awaitType("welcome");
        assertEquals(10, welcome.getJSONObject("map").getInt("height"), "the second arc's first map, the hall");
        assertEquals(playerId, welcome.getInt("playerId"), "the same player carried over");
        JSONObject briefing = socket.awaitType("story");
        assertEquals("briefing", briefing.getString("kind"));
        assertEquals("A Second Arc", briefing.getString("campaign"));
        assertEquals(1, briefing.getInt("chapter"));
        assertEquals("The Road", briefing.getString("title"));
        JSONObject state = socket.awaitState(m -> m.getJSONObject("story").getString("campaign").equals("A Second Arc")
                && !m.getJSONObject("you").isNull("necromancerId"));
        assertEquals(1, state.getJSONObject("story").getInt("chapter"));
        assertEquals(2, state.getJSONObject("story").getInt("chapters"));
        assertTrue(state.getJSONObject("you").getInt("level") >= 4, "the second arc starts at level 4: " + state.getJSONObject("you"));
        assertEquals(1, state.getJSONObject("you").getInt("legion"), "the summoned skeleton came along");
        assertEquals("A Second Arc", director.campaign().title());
    }

    @Test
    void aPlayerWhoJoinsAWonLastChapterIsShownTheFinale() throws Exception {
        StoryDirector director = play(Campaign.load(CampaignNextTest.arc("first")));
        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        winTheChapter();

        TestSocket late = TestSocket.join(server.port(), "Ilse");
        try {
            assertEquals("briefing", late.awaitType("story").getString("kind"));
            JSONObject finale = late.awaitType("story");
            assertEquals("finale", finale.getString("kind"), "a won arc offers its way on to whoever arrives");
            assertEquals("A Second Arc", finale.getJSONObject("next").getString("title"));
        } finally {
            late.abort();
        }
    }

    @Test
    void theStatusSaysTheArcIsWonSoAClosedFinaleCanOpenAgain() throws Exception {
        StoryDirector director = play(Campaign.load(CampaignNextTest.arc("first")));
        JSONObject playing = socket.awaitState(m -> m.has("story")).getJSONObject("story");
        assertFalse(playing.has("arcWon"), "nothing is won yet: " + playing);
        server.runOnLoop(() -> director.jumpTo(2));
        socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        winTheChapter();

        JSONObject won = socket.awaitState(m -> m.getJSONObject("story").optBoolean("arcWon")).getJSONObject("story");

        assertEquals("A Second Arc", won.getJSONObject("next").getString("title"));
        socket.send("{\"command\":\"next-arc\"}");
        JSONObject after = socket.awaitState(m -> m.getJSONObject("story").getString("campaign").equals("A Second Arc"))
                .getJSONObject("story");
        assertFalse(after.has("arcWon"), "the next arc has only begun: " + after);
    }

    private StoryDirector play(Campaign campaign) throws Exception {
        StoryDirector director = new StoryDirector(campaign, new Random(4));
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        return director;
    }

    /** Fells the chapter's warden and returns the finale that follows. */
    private JSONObject winTheChapter() {
        server.runOnLoop(() -> server.engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("ARC_WARDEN"))
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
        return socket.awaitType("story", m -> m.getString("kind").equals("finale"));
    }
}
