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
        for (String field : java.util.List.of("time", "best", "newBest")) {
            assertFalse(victory.has(field), "the yard keeps no best time, so its victory carries no " + field);
        }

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

    // ------------------------------------------------------------------ best times (docs/design/pickups-records-curse.md §3)

    @Test
    void aRecordChapterShowsItsTime(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        Recording times = new Recording(new com.undyingdominion.persistence.SqliteBestTimes(dir.resolve("saves.db")));
        Campaign campaign = Campaign.load(ChapterRunTest.dunesFolder());
        StoryDirector director = new StoryDirector(campaign, new Random(4));
        director.setBestTimes(times);
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        awaitBestHandedBack(times);

        long won = slayTheMatriarch() + 1;
        JSONObject first = socket.awaitType("story", m -> m.getString("kind").equals("finale"));
        double firstTime = won * 10 / server.engine().getRules().ticksPerSecond() / 10.0;
        assertEquals(firstTime, first.getDouble("time"), 1e-9, "game time, in tenths of a second");
        assertTrue(first.isNull("best"), "the first clear has no best before it");
        assertTrue(first.getBoolean("newBest"));
        BestTime offered = times.awaitOffer();
        assertEquals(new BestTime("A Dunes Campaign", "dunes", Math.round(firstTime * 10), "Vesper", offered.setAt()), offered);

        // Again, slower: the best read at the start is the first clear, and it stands.
        server.runOnLoop(() -> director.jumpTo(1));
        awaitBestHandedBack(times);
        socket.awaitState(m -> m.getJSONObject("story").getString("outcome").equals("PLAYING")
                && m.getInt("tick") > won + 5);
        slayTheMatriarch();
        JSONObject second = socket.awaitType("story", m -> m.getString("kind").equals("finale"));
        assertTrue(second.getDouble("time") > firstTime);
        assertEquals(firstTime, second.getDouble("best"), 1e-9);
        assertFalse(second.getBoolean("newBest"));
        times.awaitOffer();
        assertEquals(java.util.OptionalLong.of(Math.round(firstTime * 10)), times.best("A Dunes Campaign", "dunes"),
                "the slower clear left the best alone");
    }

    @Test
    void aPauseAndASaveDoNotChangeTheTime(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        Recording times = new Recording(new com.undyingdominion.persistence.SqliteBestTimes(dir.resolve("saves.db")));
        Campaign campaign = Campaign.load(ChapterRunTest.dunesFolder());
        StoryDirector director = new StoryDirector(campaign, new Random(4));
        director.setBestTimes(times);
        server = new GameServer(director.firstEngine(), 4);
        server.start(0);
        director.attach(server);
        long began = System.nanoTime();
        socket = TestSocket.join(server.port(), "Vesper");
        socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        awaitBestHandedBack(times);

        server.pauseByHost();
        socket.awaitState(m -> m.has("paused"));
        socket.collect(1500);
        server.resume();
        socket.awaitState(m -> !m.has("paused"));
        long won = slayTheMatriarch() + 1;
        JSONObject finale = socket.awaitType("story", m -> m.getString("kind").equals("finale"));
        double seconds = (System.nanoTime() - began) / 1e9;
        assertEquals(won * 10 / server.engine().getRules().ticksPerSecond() / 10.0, finale.getDouble("time"), 1e-9,
                "the ticks the chapter ran, and nothing for the pause");
        assertTrue(finale.getDouble("time") < seconds - 1.0, finale.getDouble("time") + " s against " + seconds + " s of clock");
        times.awaitOffer();

        // Saved some way in, resumed on a new server, won there: timed from the saved start.
        server.runOnLoop(() -> director.jumpTo(1));
        awaitBestHandedBack(times);
        socket.awaitState(m -> m.getJSONObject("story").getString("outcome").equals("PLAYING") && m.getInt("tick") >= 30);
        java.util.concurrent.CompletableFuture<StoryState> story = new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<com.undyingdominion.game.EngineState> world = new java.util.concurrent.CompletableFuture<>();
        server.runOnLoop(() -> {
            story.complete(director.capture());
            world.complete(server.engine().capture());
        });
        long savedAt = world.get().tick();
        socket.abort();
        server.stop();

        StoryDirector resumed = StoryDirector.resume(campaign, new Random(4), story.get(), world.get());
        resumed.setBestTimes(times);
        server = new GameServer(resumed.firstEngine(), 4);
        server.start(0);
        resumed.attach(server);
        socket = TestSocket.join(server.port(), "Rook");
        socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        awaitBestHandedBack(times);
        long resumedWon = slayTheMatriarch() + 1;
        JSONObject again = socket.awaitType("story", m -> m.getString("kind").equals("finale"));
        assertEquals(resumedWon * 10 / server.engine().getRules().ticksPerSecond() / 10.0, again.getDouble("time"), 1e-9,
                "from the saved start tick, not from the resume");
        assertTrue(again.getDouble("time") * server.engine().getRules().ticksPerSecond() > savedAt,
                "the ticks played before the save count");
    }

    @Test
    void aBrokenBestTimesTableDoesNotStopPlay(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(StoryDirector.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logged = new ch.qos.logback.core.read.ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            BestTimes broken = new com.undyingdominion.persistence.SqliteBestTimes(dir.resolve("no/such/folder/saves.db"));
            StoryDirector director = new StoryDirector(Campaign.load(ChapterRunTest.dunesFolder()), new Random(4));
            director.setBestTimes(broken);
            server = new GameServer(director.firstEngine(), 4);
            server.start(0);
            director.attach(server);
            socket = TestSocket.join(server.port(), "Vesper");
            socket.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
            awaitLogged(logged, "Best time not read: ");

            slayTheMatriarch();
            JSONObject finale = socket.awaitType("story", m -> m.getString("kind").equals("finale"));
            assertTrue(finale.has("time"), "the time is still shown");
            assertTrue(finale.isNull("best"), "with no best");
            assertFalse(finale.getBoolean("newBest"), "and no claim to one, as nothing could be read");
            awaitLogged(logged, "Best time not written: ");

            server.runOnLoop(() -> director.jumpTo(1));
            JSONObject state = socket.awaitState(m -> m.getJSONObject("story").getString("outcome").equals("PLAYING"));
            assertEquals(3, state.getJSONObject("story").getJSONArray("pickups").length(), "play goes on");
        } finally {
            logger.detachAppender(logged);
        }
    }

    private static void awaitLogged(ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logged,
                                    String prefix) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            synchronized (logged.list) {
                for (ch.qos.logback.classic.spi.ILoggingEvent event : logged.list) {
                    if (event.getLevel() == ch.qos.logback.classic.Level.WARN && event.getFormattedMessage().startsWith(prefix)
                            && event.getFormattedMessage().length() > prefix.length()) {
                        return;
                    }
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no warning starting " + prefix + " in " + logged.list);
    }

    /**
     * Waits until the director has the best it read: the read's thread has queued its hand-back, and a
     * loop task queued after it has run, so the hand-back ran first.
     */
    private void awaitBestHandedBack(Recording times) throws Exception {
        times.awaitRead();
        java.util.concurrent.CompletableFuture<Void> behind = new java.util.concurrent.CompletableFuture<>();
        server.runOnLoop(() -> behind.complete(null));
        behind.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Kills the sand matriarch on the loop; returns the tick it fell before, so the win is the next one. */
    private long slayTheMatriarch() throws Exception {
        java.util.concurrent.CompletableFuture<Long> tick = new java.util.concurrent.CompletableFuture<>();
        server.runOnLoop(() -> {
            server.engine().getUnits().stream()
                    .filter(u -> u.getType().name().equals("SAND_MATRIARCH") && u.isAlive())
                    .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1));
            tick.complete(server.engine().getTick());
        });
        return tick.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** The real table, telling the test when a read or an offer has been made. */
    private static final class Recording implements BestTimes {
        private final BestTimes table;
        /** The threads that read the best, so a test can wait for each to finish handing its result back. */
        private final java.util.concurrent.BlockingQueue<Thread> reads = new java.util.concurrent.LinkedBlockingQueue<>();
        private final java.util.concurrent.BlockingQueue<BestTime> offers = new java.util.concurrent.LinkedBlockingQueue<>();

        Recording(BestTimes table) {
            this.table = table;
        }

        @Override
        public java.util.OptionalLong best(String campaign, String chapterId) {
            java.util.OptionalLong best = table.best(campaign, chapterId);
            reads.add(Thread.currentThread());
            return best;
        }

        @Override
        public boolean offer(BestTime time) {
            boolean kept = table.offer(time);
            offers.add(time);
            return kept;
        }

        /** Waits for the next read's thread to end, which it does only after queuing its hand-back on the loop. */
        void awaitRead() throws InterruptedException {
            Thread reader = reads.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(reader != null, "the best was never read");
            reader.join(5_000);
            assertFalse(reader.isAlive(), "the read never handed its result back");
        }

        BestTime awaitOffer() throws InterruptedException {
            BestTime time = offers.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(time != null, "no time was offered");
            return time;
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
