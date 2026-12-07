package com.undyingdominion.story;

import com.undyingdominion.TestSocket;
import com.undyingdominion.game.Command;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.Campaign.Objective;
import com.undyingdominion.story.Campaign.Spawn;
import com.undyingdominion.story.Campaign.StatusBuff;
import com.undyingdominion.story.Campaign.Trigger;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** docs/design/allies.md §10, the story half: a chapter's sides and objectives, on the party fixture. */
class ObjectivesTest {

    @TempDir
    Path dir;

    // #19
    @Test
    void badPartiesAreRefusedWhenLoading() throws Exception {
        // The fixture as written: sides and stances read as drawn, FOLLOW for an ally that names none.
        List<Spawn> spawns = Campaign.load(folder()).chapters().get(0).spawns();
        assertEquals(Spawn.Side.ALLY, spawns.get(0).side());
        assertEquals(Unit.Stance.FOLLOW, spawns.get(0).stance());
        assertEquals(Unit.Stance.WAIT, spawns.get(1).stance());
        assertEquals(Spawn.Side.WILD, spawns.get(2).side(), "a spawn that says nothing is wild");
        assertEquals(null, spawns.get(2).stance());

        // A rival spawn names its team; it is placed on that team's side, in the rival stance, marching on
        // its team's goal. A rival with no goal named has none.
        assertEquals(List.of(), Campaign.load(folder()).chapters().get(0).rivals(), "no rivals when unsaid");
        Campaign rivals = loadChanged(c -> c.put("rivals", twoTeams()).getJSONArray("spawns").put(new JSONObject()
                .put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("team", 1)
                .put("at", new JSONArray().put(new JSONArray().put(20).put(5)))));
        Chapter chapter = rivals.chapters().get(0);
        assertEquals(List.of(new Campaign.Rival("The Grey Lances", "PARTY_LORD"), new Campaign.Rival("The Red Hounds", null)),
                chapter.rivals());
        Spawn rival = chapter.spawns().get(3);
        assertEquals(Spawn.Side.RIVAL, rival.side());
        assertEquals(1, rival.team());
        assertEquals(null, rival.stance());
        assertEquals(0, spawns.get(0).team(), "team is 0 when unsaid");
        GameEngine engine = new GameEngine(rivals.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(chapter, engine, new Random(2));
        Unit placed = engine.getUnits().stream().filter(u -> u.getPosition().equals(new Position(20, 5))).findFirst().orElseThrow();
        assertEquals(Unit.rivalOwner(1), placed.getOwnerId());
        assertEquals(Unit.Stance.RIVAL, placed.getStance());
        assertEquals(null, placed.getGoal(), "team 1 names no goal");
        Campaign first = loadChanged(c -> c.put("rivals", twoTeams()).getJSONArray("spawns").put(new JSONObject()
                .put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("at", new JSONArray().put(new JSONArray().put(20).put(5)))));
        engine = new GameEngine(first.loadMap(first.chapters().get(0)), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(first.chapters().get(0), engine, new Random(2));
        placed = engine.getUnits().stream().filter(u -> u.getPosition().equals(new Position(20, 5))).findFirst().orElseThrow();
        assertEquals(Unit.rivalOwner(0), placed.getOwnerId(), "team 0 when unsaid");
        assertEquals("PARTY_LORD", placed.getGoal(), "team 0 marches on the lord");

        // A rival's team must be one of the chapter's rivals: none past the end, none negative, none at all
        // when the chapter has no rivals.
        assertRefused("party: spawn 2: no rival team 2", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", 2));
        assertRefused("party: spawn 2: no rival team -1", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", -1));
        assertRefused("party: spawn 2: no rival team -2", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", -2));
        assertRefused("party: spawn 2: no rival team 0", c -> spawn(c, 2).put("side", "RIVAL"));
        assertRefused("No unit type PARTY_NOBODY", c -> c.put("rivals", new JSONArray()
                .put(new JSONObject().put("label", "The Lost").put("goal", "PARTY_NOBODY"))));
        assertRefused("party: trigger 0: spawn 0: no rival team 5", c -> c.put("rivals", twoTeams()).put("triggers", new JSONArray()
                .put(new JSONObject().put("when", "AT_SECOND").put("seconds", 5).put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("team", 5)
                                .put("at", new JSONArray().put(new JSONArray().put(9).put(9))))))));

        assertRefused("party: spawn 0: no side FRIEND", c -> spawn(c, 0).put("side", "FRIEND"));
        assertRefused("party: spawn 1: no stance GUARD", c -> spawn(c, 1).put("stance", "GUARD"));
        assertRefused("party: spawn 1: no stance SAFE", c -> spawn(c, 1).put("stance", "SAFE"));
        assertRefused("party: spawn 2: stance WAIT is for allies", c -> spawn(c, 2).put("stance", "WAIT"));
        assertRefused("party: spawn 2: stance FOLLOW is for allies",
                c -> spawn(c, 2).put("side", "RIVAL").put("stance", "FOLLOW"));
        assertRefused("party: trigger 0: spawn 0: stance HOLD is for allies", c -> c.put("triggers", new JSONArray()
                .put(new JSONObject().put("when", "AT_SECOND").put("seconds", 5).put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_GNAWER").put("stance", "HOLD")
                                .put("at", new JSONArray().put(new JSONArray().put(9).put(9))))))));
    }

    // #15
    @Test
    void aChainMovesOnStepByStep() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter chain = campaign.chapters().get(2);
        assertEquals(List.of(), campaign.chapters().get(0).then(), "no chain when unsaid");
        assertEquals(2, chain.then().size());
        Objective first = chain.objective();
        assertEquals(List.of("Two are down."), first.say());
        assertEquals(Objective.By.ANYONE, first.by(), "anyone's kills count when unsaid");
        assertEquals(0, first.timeLimitSeconds());
        assertEquals(null, first.area());
        assertEquals(20, chain.then().get(1).timeLimitSeconds());
        assertEquals(List.of(), chain.then().get(1).say());
        Trigger done = chain.triggers().get(0);
        assertEquals(Trigger.When.OBJECTIVE_DONE, done.when());
        assertEquals(1, done.objective());
        assertEquals(new StatusBuff(Status.MIGHT, 30, 60), done.buff());
        assertEquals(null, chain.triggers().get(1).buff());

        GameEngine engine = new GameEngine(campaign.loadMap(chain), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chain, engine, new Random(2));
        int vesper = join(engine);
        assertEquals(1, run.step());
        assertEquals(3, run.steps());
        assertEquals("Fell two stumps", run.current().text());

        // Six seconds in the first stage: longer than the second stage's five.
        play(engine, run, 60);
        fell(engine, 1, vesper);
        play(engine, run, 1);
        assertEquals(1, run.step());
        assertEquals("1 / 2 slain", run.progress());
        fell(engine, 1, vesper);
        play(engine, run, 1);

        // Stage 2: its trigger fired, its clock restarted.
        assertEquals(2, run.step(), "two stumps fell: the chain moves on");
        assertEquals("Hold the field", run.current().text());
        assertEquals(List.of("More stumps rise."), run.takeLines(), "the OBJECTIVE_DONE trigger speaks");
        assertTrue(engine.getUnits().stream().anyMatch(u -> u.getPosition().equals(new Position(26, 10))), "and brings its stump");
        assertEquals("5s to hold out", run.progress(), "the stage's clock starts at its start");
        play(engine, run, 49);
        assertEquals(2, run.step(), "not yet five seconds of this stage");
        play(engine, run, 1);

        // Stage 3: its count restarted.
        assertEquals(3, run.step());
        assertEquals(List.of("The last of them."), run.takeLines(), "objective 2's trigger fires as it is done");
        assertEquals("0 / 1 slain", run.progress(), "the stage's count starts at its start");
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "the two kills before don't count for it");
        fell(engine, 1, vesper);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "the last is met: the chapter is won");
        assertEquals(3, run.kills());

        aBossStageTheLastTriggerAndTheChaptersClock();

        // Over the wire: each stage's end says the finished one's say, the next text, and where the chain is.
        StoryDirector director = new StoryDirector(campaign, new Random(4));
        GameServer server = new GameServer(director.firstEngine(), 4);
        TestSocket socket = null;
        try {
            server.start(0);
            director.attach(server);
            socket = TestSocket.join(server.port(), "Vesper");
            socket.awaitType("welcome");
            server.runOnLoop(() -> director.jumpTo(3));
            JSONObject story = socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 3).getJSONObject("story");
            assertEquals(1, story.getInt("step"));
            assertEquals(3, story.getInt("steps"));
            assertEquals("Fell two stumps", story.getString("objective"));
            server.runOnLoop(() -> server.engine().getUnits().stream()
                    .filter(u -> u.getType().name().equals("PARTY_STUMP")).limit(2)
                    .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
            JSONObject message = socket.awaitType("story", m -> m.getString("kind").equals("objective"));
            assertEquals(List.of("Two are down."), message.getJSONArray("lines").toList());
            assertEquals("Hold the field", message.getString("objective"), "the next stage's text");
            assertEquals(2, message.getInt("step"));
            assertEquals(3, message.getInt("steps"));
            assertEquals("The Chain", message.getString("title"));
            JSONObject said = socket.awaitType("story", m -> m.getString("kind").equals("say"));
            assertEquals(List.of("More stumps rise."), said.getJSONArray("lines").toList());
            story = socket.awaitState(m -> m.getJSONObject("story").getInt("step") == 2).getJSONObject("story");
            assertEquals("Hold the field", story.getString("objective"));
            assertEquals(3, story.getInt("steps"));
        } finally {
            if (socket != null) socket.abort();
            server.stop();
        }
    }

    /**
     * A chain of two KILL_BOSS stages, the second's boss brought at second 30, in a chapter of 40 seconds:
     * the first boss's sighting doesn't meet the second stage, the last objective's trigger fires in the
     * update that wins, and the chapter's own clock still runs through the chain. Its objective's {@code by}
     * and {@code area} read as given.
     */
    private void aBossStageTheLastTriggerAndTheChaptersClock() throws Exception {
        Campaign campaign = loadChanged(c -> c
                .put("timeLimitSeconds", 40)
                .put("objective", new JSONObject().put("kind", "KILL_BOSS").put("unit", "PARTY_LORD").put("text", "Fell the lord")
                        .put("by", "PLAYERS").put("area", new JSONArray().put(1).put(2).put(3).put(4)))
                .put("then", new JSONArray().put(new JSONObject().put("kind", "KILL_BOSS").put("unit", "PARTY_HOUND")
                        .put("text", "Fell the hound")))
                .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_LORD")
                        .put("at", new JSONArray().put(new JSONArray().put(15).put(10)))))
                .put("triggers", new JSONArray()
                        .put(new JSONObject().put("when", "AT_SECOND").put("seconds", 30).put("spawns", new JSONArray()
                                .put(new JSONObject().put("unit", "PARTY_HOUND")
                                        .put("at", new JSONArray().put(new JSONArray().put(25).put(15))))))
                        .put(new JSONObject().put("when", "OBJECTIVE_DONE").put("objective", 2)
                                .put("say", new JSONArray().put("The hound is down.")))));
        Chapter chapter = campaign.chapters().get(0);
        assertEquals(Objective.By.PLAYERS, chapter.objective().by());
        assertEquals(List.of(1, 2, 3, 4), java.util.Arrays.stream(chapter.objective().area()).boxed().toList());

        // Won: the lord falls, the second stage waits for its own boss, then the hound falls.
        GameEngine engine = new GameEngine(campaign.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chapter, engine, new Random(2));
        int vesper = join(engine);
        play(engine, run, 5);
        fellAll(engine, "PARTY_LORD", vesper);
        play(engine, run, 1);
        assertEquals(2, run.step());
        play(engine, run, 50);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "the first boss's sighting doesn't meet the second stage");
        assertTrue(run.progress().startsWith("Not yet found"), run.progress());
        while (engine.getUnits().stream().noneMatch(u -> u.getType().name().equals("PARTY_HOUND"))) play(engine, run, 1);
        run.takeLines();
        play(engine, run, 5);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        fellAll(engine, "PARTY_HOUND", vesper);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome());
        assertEquals(List.of("The hound is down."), run.takeLines(), "the last objective's trigger fires in the winning update");

        // Lost: the chapter's 40 seconds run on through the chain.
        engine = new GameEngine(campaign.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        vesper = join(engine);
        play(engine, run, 1);
        fellAll(engine, "PARTY_LORD", vesper);
        play(engine, run, 1);
        assertEquals(2, run.step());
        while (run.outcome() == ChapterRun.Outcome.PLAYING && run.elapsedSeconds() < 41) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "the chapter's own limit still applies");
        assertEquals(40, run.elapsedSeconds());
        assertEquals(2, run.step());
    }

    // #16
    @Test
    void aStageTimeLimitStartsWithTheStage() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter chain = campaign.chapters().get(2);
        GameEngine engine = new GameEngine(campaign.loadMap(chain), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chain, engine, new Random(2));
        int vesper = join(engine);

        // 25 seconds in the first stage, then the second's five: 30 in all, past the last stage's 20.
        play(engine, run, 250);
        fell(engine, 2, vesper);
        play(engine, run, 1);
        play(engine, run, 50);
        assertEquals(3, run.step());
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "its 20 seconds start with it");
        play(engine, run, 199);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "20 seconds of the stage: time has run out");
    }

    // #18
    @Test
    void aBuffReachesTheirSideOnly() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter chain = campaign.chapters().get(2);
        GameEngine engine = new GameEngine(campaign.loadMap(chain), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chain, engine, new Random(2));
        int vesper = join(engine);
        int maren = join(engine);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper, new Position(4, 4));
        Unit marens = engine.spawn(UnitType.SKELETON_WARRIOR, maren, new Position(5, 5));
        Unit knight = engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.ALLY).findFirst().orElseThrow();
        Unit rival = engine.spawn(UnitType.valueOf("PARTY_LANCE"), Unit.rivalOwner(0), new Position(27, 18), Unit.Stance.RIVAL, null);
        List<Unit> stumps = engine.getUnits().stream().filter(u -> u.getType().name().equals("PARTY_STUMP")).toList();
        play(engine, run, 1);
        assertFalse(knight.has(Status.MIGHT), "no buff before its trigger");

        fell(engine, 2, vesper);
        play(engine, run, 1);
        assertEquals(2, run.step());
        long until = engine.getTick() + 60L * engine.getRules().ticksPerSecond();
        for (Unit friend : List.of(commander(engine, vesper), warrior, commander(engine, maren), marens, knight)) {
            assertEquals(30, friend.magnitude(Status.MIGHT), friend.getType().label + " is buffed");
            assertTrue(Math.abs(friend.status(Status.MIGHT).untilTick() - until) <= 1, "for 60 seconds");
        }
        assertFalse(rival.has(Status.MIGHT), "a rival isn't");
        for (Unit stump : stumps) {
            if (stump.isAlive()) assertFalse(stump.has(Status.MIGHT), "nor the wild");
        }
        Unit risen = engine.getUnits().stream().filter(u -> u.getPosition().equals(new Position(26, 10))).findFirst().orElseThrow();
        assertFalse(risen.has(Status.MIGHT), "nor what the trigger itself brings");
    }

    // ------------------------------------------------------------------ helpers

    /** Joins a player and lets them rise; returns their id. */
    private static int join(GameEngine engine) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Player " + id));
        engine.tick();
        return id;
    }

    /** Fells every living unit of a type by the player's hand; they fall at the next tick. */
    private static void fellAll(GameEngine engine, String type, int playerId) {
        engine.getUnits().stream().filter(u -> u.isAlive() && u.getType().name().equals(type))
                .forEach(u -> u.takeDamage(10_000, playerId));
    }

    private static Unit commander(GameEngine engine, int playerId) {
        return engine.getUnit(engine.getPlayer(playerId).getNecromancerId());
    }

    /** Ticks the engine and then the chapter, {@code ticks} times. */
    private static void play(GameEngine engine, ChapterRun run, int ticks) {
        for (int i = 0; i < ticks; i++) {
            engine.tick();
            run.update();
        }
    }

    /** Fells {@code n} living stumps, lowest id first, by the player's hand; they fall at the next tick. */
    private static void fell(GameEngine engine, int n, int playerId) {
        engine.getUnits().stream().filter(u -> u.isAlive() && u.getType().name().equals("PARTY_STUMP"))
                .sorted(java.util.Comparator.comparingInt(Unit::getId)).limit(n)
                .forEach(u -> u.takeDamage(10_000, playerId));
    }

    static Path folder() throws URISyntaxException {
        return Path.of(ObjectivesTest.class.getResource("/campaigns/party/campaign.json").toURI()).getParent();
    }

    /** Two rival teams: the lances, who want the lord, and the hounds, who name no goal. */
    private static JSONArray twoTeams() {
        return new JSONArray().put(new JSONObject().put("label", "The Grey Lances").put("goal", "PARTY_LORD"))
                .put(new JSONObject().put("label", "The Red Hounds"));
    }

    private static JSONObject spawn(JSONObject chapter, int index) {
        return chapter.getJSONArray("spawns").getJSONObject(index);
    }

    /** Loads a copy of the party fixture with its chapter changed by {@code breakIt}, and expects the message. */
    private void assertRefused(String message, Consumer<JSONObject> breakIt) throws IOException, URISyntaxException {
        Path copy = changedCopy(breakIt);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(copy));
        assertEquals(message, e.getMessage());
    }

    /** Loads a copy of the party fixture with its chapter changed by {@code change}. */
    private Campaign loadChanged(Consumer<JSONObject> change) throws IOException, URISyntaxException {
        return Campaign.load(changedCopy(change));
    }

    private Path changedCopy(Consumer<JSONObject> change) throws IOException, URISyntaxException {
        Path copy = Files.createTempDirectory(dir, "party");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(folder().resolve("maps/party.properties"), copy.resolve("maps/party.properties"));
        JSONObject json = new JSONObject(Files.readString(folder().resolve("campaign.json")));
        change.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        return copy;
    }
}
