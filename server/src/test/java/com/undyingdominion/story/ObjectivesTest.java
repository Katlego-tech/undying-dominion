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

        // RESCUE and DEFEND name what they need; objectives count from 1, the chapter's first, as triggers name them.
        JSONObject rescue = new JSONObject().put("kind", "RESCUE").put("unit", "PARTY_KNIGHT")
                .put("area", new JSONArray().put(1).put(1).put(8).put(8)).put("text", "Bring them home");
        JSONObject defend = new JSONObject().put("kind", "DEFEND").put("unit", "PARTY_KNIGHT").put("seconds", 10).put("text", "Hold");
        assertEquals(Objective.Kind.RESCUE, loadChanged(c -> c.put("objective", new JSONObject(rescue.toString())))
                .chapters().get(0).objective().kind(), "a whole RESCUE loads");
        assertEquals(Objective.Kind.DEFEND, loadChanged(c -> c.put("objective", new JSONObject(defend.toString())))
                .chapters().get(0).objective().kind(), "a whole DEFEND loads");
        assertRefused("party: objective 1: RESCUE needs area", c -> c.put("objective", without(rescue, "area")));
        assertRefused("party: objective 1: RESCUE needs unit", c -> c.put("objective", without(rescue, "unit")));
        // An area is four whole numbers, x1 ≤ x2 and y1 ≤ y2, on the map (30 × 20): else it could never be met.
        for (Object area : List.of(new JSONArray().put(1).put(1), new JSONArray().put(1).put(1).put(8).put(8).put(9),
                new JSONArray().put(1).put("a").put(8).put(8), "here",
                new JSONArray().put(8).put(1).put(1).put(8), new JSONArray().put(1).put(8).put(8).put(1),
                new JSONArray().put(-1).put(1).put(8).put(8), new JSONArray().put(1).put(1).put(30).put(8),
                new JSONArray().put(1).put(1).put(8).put(20))) {
            assertRefused("party: objective 2: RESCUE needs area", c -> c.put("then", new JSONArray()
                    .put(new JSONObject(rescue.toString()).put("area", area))));
        }
        assertEquals(List.of(0, 0, 29, 19), java.util.Arrays.stream(loadChanged(c -> c.put("objective",
                new JSONObject(rescue.toString()).put("area", new JSONArray().put(0).put(0).put(29).put(19))))
                .chapters().get(0).objective().area()).boxed().toList(), "the whole map is an area");
        assertRefused("party: objective 2: DEFEND needs unit",
                c -> c.put("then", new JSONArray().put(without(defend, "unit"))));
        assertRefused("party: objective 3: DEFEND needs seconds",
                c -> c.put("then", new JSONArray().put(new JSONObject(rescue.toString())).put(without(defend, "seconds"))));

        // An OBJECTIVE_DONE trigger names one of the chapter's objectives.
        JSONObject done = new JSONObject().put("when", "OBJECTIVE_DONE").put("say", new JSONArray().put("Done."));
        assertRefused("party: trigger 0: no objective 0", c -> c.put("triggers", new JSONArray().put(new JSONObject(done.toString()))));
        assertRefused("party: trigger 1: no objective 2", c -> c.put("triggers", new JSONArray()
                .put(new JSONObject(done.toString()).put("objective", 1)).put(new JSONObject(done.toString()).put("objective", 2))));
        assertRefused("party: trigger 0: no objective 3", c -> c.put("then", new JSONArray().put(new JSONObject(defend.toString())))
                .put("triggers", new JSONArray().put(new JSONObject(done.toString()).put("objective", 3))));
        assertRefused("party: trigger 0: no objective -1", c -> c.put("triggers", new JSONArray()
                .put(new JSONObject(done.toString()).put("objective", -1))));
        assertEquals(2, loadChanged(c -> c.put("then", new JSONArray().put(new JSONObject(defend.toString())))
                .put("triggers", new JSONArray().put(new JSONObject(done.toString()).put("objective", 2))))
                .chapters().get(0).triggers().get(0).objective(), "the last objective is one to name");
    }

    /** A copy of {@code o} without {@code field}. */
    private static JSONObject without(JSONObject o, String field) {
        JSONObject copy = new JSONObject(o.toString());
        copy.remove(field);
        return copy;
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
        assertEquals("Step 1 of 3 · 1 / 2 slain", run.progress());
        fell(engine, 1, vesper);
        play(engine, run, 1);

        // Stage 2: its trigger fired, its clock restarted.
        assertEquals(2, run.step(), "two stumps fell: the chain moves on");
        assertEquals("Hold the field", run.current().text());
        assertEquals(List.of("More stumps rise."), run.takeLines(), "the OBJECTIVE_DONE trigger speaks");
        assertTrue(engine.getUnits().stream().anyMatch(u -> u.getPosition().equals(new Position(26, 10))), "and brings its stump");
        assertEquals("Step 2 of 3 · 5s to hold out", run.progress(), "the stage's clock starts at its start");
        play(engine, run, 49);
        assertEquals(2, run.step(), "not yet five seconds of this stage");
        play(engine, run, 1);

        // Stage 3: its count restarted.
        assertEquals(3, run.step());
        assertEquals(List.of("The last of them."), run.takeLines(), "objective 2's trigger fires as it is done");
        assertEquals("Step 3 of 3 · 0 / 1 slain · 20s left", run.progress(), "the stage's count starts at its start");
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
        assertTrue(run.progress().startsWith("Step 2 of 2 · Not yet found"), run.progress());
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
        assertEquals("Time has run out. The chapter begins again.", run.lossReason());

        // An ordinary chapter of one objective that runs out of time says the same, as it always has.
        Campaign timed = loadChanged(c -> c.put("timeLimitSeconds", 2));
        Chapter party = timed.chapters().get(0);
        engine = new GameEngine(timed.loadMap(party), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(party, engine, new Random(2));
        join(engine);
        assertEquals(null, run.lossReason(), "nothing lost yet");
        while (run.outcome() == ChapterRun.Outcome.PLAYING && run.elapsedSeconds() < 3) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome());
        assertEquals("Time has run out. The chapter begins again.", run.lossReason());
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

    // #5
    @Test
    void killCountByPlayersCountsOnlyPlayers() throws Exception {
        // Four stumps and a gnawer, far from everyone; a kill count of two, by the players only.
        Consumer<JSONObject> field = c -> c.put("spawns", new JSONArray()
                .put(new JSONObject().put("unit", "PARTY_STUMP").put("at", new JSONArray()
                        .put(new JSONArray().put(20).put(10)).put(new JSONArray().put(22).put(10))
                        .put(new JSONArray().put(24).put(10)).put(new JSONArray().put(26).put(10))))
                .put(new JSONObject().put("unit", "PARTY_GNAWER").put("at", new JSONArray().put(new JSONArray().put(26).put(17)))));
        Campaign byPlayers = loadChanged(field.andThen(c -> c.put("objective", new JSONObject()
                .put("kind", "KILL_COUNT").put("count", 2).put("by", "PLAYERS").put("text", "Fell two yourselves"))));
        Chapter chapter = byPlayers.chapters().get(0);
        GameEngine engine = new GameEngine(byPlayers.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chapter, engine, new Random(2));
        int vesper = join(engine);
        play(engine, run, 1);
        assertEquals("0 / 2 slain", run.progress(), "one objective: no step prefix");

        fell(engine, 1, Unit.ALLY);
        play(engine, run, 1);
        fell(engine, 1, Unit.rivalOwner(0));
        play(engine, run, 1);
        assertEquals("0 / 2 slain", run.progress(), "an ally's kill and a rival's don't count for the players");
        assertEquals(2, run.kills(), "they are still the chapter's deaths");
        fell(engine, 1, vesper);
        play(engine, run, 1);
        assertEquals("1 / 2 slain", run.progress());
        fellAll(engine, "PARTY_GNAWER", vesper);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "two by a player's hand");

        // Anyone's, when unsaid: an ally's kill counts.
        Campaign byAnyone = loadChanged(field.andThen(c -> c.put("objective", new JSONObject()
                .put("kind", "KILL_COUNT").put("count", 2).put("text", "Fell two"))));
        chapter = byAnyone.chapters().get(0);
        engine = new GameEngine(byAnyone.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        fell(engine, 1, Unit.ALLY);
        play(engine, run, 1);
        assertEquals("1 / 2 slain", run.progress(), "anyone's kills count when unsaid");
        fell(engine, 1, Unit.rivalOwner(0));
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome());

        // Of a type, when it names one: a stump is no gnawer.
        Campaign ofGnawers = loadChanged(field.andThen(c -> c.put("objective", new JSONObject()
                .put("kind", "KILL_COUNT").put("unit", "PARTY_GNAWER").put("count", 1).put("text", "Fell the gnawer"))));
        chapter = ofGnawers.chapters().get(0);
        engine = new GameEngine(ofGnawers.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        vesper = join(engine);
        fell(engine, 2, vesper);
        play(engine, run, 1);
        assertEquals("0 / 1 slain", run.progress(), "stumps aren't gnawers");
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        fellAll(engine, "PARTY_GNAWER", Unit.ALLY);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "the gnawer, by anyone");
    }

    // #12
    @Test
    void aRescueIsWonInTheAreaAndLostOnADeath() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter rescue = campaign.chapters().get(3);
        assertEquals(Objective.Kind.RESCUE, rescue.objective().kind());

        // Won: both knights join, follow the necromancer home, and are safe in the area.
        GameEngine engine = new GameEngine(campaign.loadMap(rescue), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(rescue, engine, new Random(2));
        int vesper = join(engine);
        List<Unit> knights = knights(engine);
        play(engine, run, 1);
        assertEquals("0 / 2 brought to safety", run.progress());
        walk(engine, run, vesper, new Position(21, 10));
        for (int i = 0; i < 300 && knights.stream().anyMatch(k -> k.getStance() == Unit.Stance.WAIT); i++) play(engine, run, 1);
        for (Unit knight : knights) assertEquals(Unit.Stance.FOLLOW, knight.getStance(), "both join");
        walk(engine, run, vesper, new Position(2, 2));
        for (int i = 0; i < 600 && run.outcome() == ChapterRun.Outcome.PLAYING; i++) {
            play(engine, run, 1);
            long safe = knights.stream().filter(k -> k.getStance() == Unit.Stance.SAFE).count();
            if (safe == 1 && run.outcome() == ChapterRun.Outcome.PLAYING) assertEquals("1 / 2 brought to safety", run.progress());
        }
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "both stand in the area");
        for (Unit knight : knights) {
            assertEquals(Unit.Stance.SAFE, knight.getStance());
            assertTrue(inside(knight, 1, 1, 8, 8), "in the area: " + knight.getPosition());
        }
        assertEquals("2 / 2 brought to safety", run.progress());
        assertEquals(null, run.lossReason(), "a won chapter has no loss reason");

        // Lost: one is safe in the area, but it dies there before the other comes: safe is in place, not untouchable.
        Campaign apart = loadChanged(c -> c.put("objective", new JSONObject()
                .put("kind", "RESCUE").put("unit", "PARTY_KNIGHT").put("area", new JSONArray().put(1).put(1).put(8).put(8))
                .put("text", "Bring the knights home"))
                .put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY").put("at", new JSONArray().put(new JSONArray().put(6).put(6))))
                        .put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY").put("stance", "WAIT")
                                .put("at", new JSONArray().put(new JSONArray().put(22).put(12))))));
        Chapter chapter = apart.chapters().get(0);
        engine = new GameEngine(apart.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        knights = knights(engine);
        play(engine, run, 1);
        assertEquals(Unit.Stance.SAFE, knights.get(0).getStance(), "a follower in the area is safe");
        assertEquals(Unit.Stance.WAIT, knights.get(1).getStance());
        assertEquals("1 / 2 brought to safety", run.progress());
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "one of two");
        knights.get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "fewer than two live");
        assertEquals("Kestrel has fallen. The chapter begins again.", run.lossReason());

        // A WAIT ally in the area isn't brought to safety: it has to join first.
        Campaign waiting = loadChanged(c -> c.put("objective", new JSONObject().put("kind", "RESCUE")
                .put("unit", "PARTY_KNIGHT").put("area", new JSONArray().put(18).put(10).put(24).put(14)).put("text", "Fetch them"))
                .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                        .put("stance", "WAIT").put("at", new JSONArray().put(new JSONArray().put(20).put(12))))));
        chapter = waiting.chapters().get(0);
        engine = new GameEngine(waiting.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        play(engine, run, 20);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "it waits; it isn't rescued yet");
        assertEquals(Unit.Stance.WAIT, knights(engine).get(0).getStance());

        // With a count: one of the two is enough, so one may fall.
        Campaign one = loadChanged(c -> c.put("objective", new JSONObject().put("kind", "RESCUE").put("unit", "PARTY_KNIGHT")
                .put("count", 1).put("area", new JSONArray().put(1).put(1).put(8).put(8)).put("text", "Bring one home"))
                .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                        .put("at", new JSONArray().put(new JSONArray().put(20).put(12)).put(new JSONArray().put(22).put(12))))));
        chapter = one.chapters().get(0);
        engine = new GameEngine(one.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        knights = knights(engine);
        play(engine, run, 1);
        assertEquals("0 / 1 brought to safety", run.progress());
        knights.get(1).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "one still lives, and one is all it needs");
        for (int i = 0; i < 600 && run.outcome() == ChapterRun.Outcome.PLAYING; i++) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "it follows the necromancer home");

        // Before its allies come, a rescue is neither met nor lost: none yet is not 0 of 0. Here they come at second 3.
        Campaign later = loadChanged(c -> c.put("objective", new JSONObject().put("kind", "RESCUE").put("unit", "PARTY_KNIGHT")
                        .put("area", new JSONArray().put(1).put(1).put(8).put(8)).put("text", "Bring them home"))
                .put("spawns", new JSONArray())
                .put("triggers", new JSONArray().put(new JSONObject().put("when", "AT_SECOND").put("seconds", 3)
                        .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                                .put("stance", "WAIT").put("at", new JSONArray().put(new JSONArray().put(20).put(12))
                                        .put(new JSONArray().put(22).put(12))))))));
        chapter = later.chapters().get(0);
        engine = new GameEngine(later.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        play(engine, run, 20);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "no one to rescue yet is no rescue");
        while (knights(engine).isEmpty()) play(engine, run, 1);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        assertEquals("0 / 2 brought to safety", run.progress(), "it counts the two that came");
        knights(engine).get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "and once they have come, a death loses");

        // A chain's RESCUE counts the allies its stage's OBJECTIVE_DONE trigger brings, beside those already there.
        Campaign chained = loadChanged(c -> c
                .put("objective", new JSONObject().put("kind", "SURVIVE").put("seconds", 1).put("text", "Wait"))
                .put("then", new JSONArray().put(new JSONObject().put("kind", "RESCUE").put("unit", "PARTY_KNIGHT")
                        .put("area", new JSONArray().put(1).put(1).put(8).put(8)).put("text", "Bring them home")))
                .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                        .put("stance", "WAIT").put("at", new JSONArray().put(new JSONArray().put(20).put(12)))))
                .put("triggers", new JSONArray().put(new JSONObject().put("when", "OBJECTIVE_DONE").put("objective", 1)
                        .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                                .put("stance", "WAIT").put("at", new JSONArray().put(new JSONArray().put(22).put(12))))))));
        chapter = chained.chapters().get(0);
        engine = new GameEngine(chained.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        while (run.step() == 1) play(engine, run, 1);
        assertEquals("Step 2 of 2 · 0 / 2 brought to safety", run.progress(), "the one there and the one its trigger brought");

        // Over the wire: the defeat names the fallen.
        assertDefeat(4, engine2 -> knights(engine2).get(1).takeDamage(10_000, Unit.NEUTRAL),
                "Kestrel has fallen. The chapter begins again.");
    }

    // #13
    @Test
    void aDefenceHoldsOrFalls() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter gate = campaign.chapters().get(4);

        // Held: ten seconds pass with Kestrel standing.
        GameEngine engine = new GameEngine(campaign.loadMap(gate), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(gate, engine, new Random(2));
        join(engine);
        Unit kestrel = knights(engine).get(0);
        play(engine, run, 1);
        assertEquals("Kestrel 300 / 300 · 10s to hold", run.progress());
        kestrel.takeDamage(120, Unit.NEUTRAL);
        play(engine, run, 10);
        assertEquals("Kestrel 180 / 300 · 9s to hold", run.progress());
        while (run.elapsedSeconds() < 9) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        while (run.elapsedSeconds() < 10) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "ten seconds with one alive");

        // Fallen: the last of them dies, and the chapter is lost at once.
        engine = new GameEngine(campaign.loadMap(gate), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(gate, engine, new Random(2));
        join(engine);
        play(engine, run, 30);
        knights(engine).get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "none alive");
        assertEquals("Kestrel has fallen. The chapter begins again.", run.lossReason());

        // Two to defend: one may fall and the stage still holds.
        Campaign two = loadChanged(c -> c.put("objective", new JSONObject().put("kind", "DEFEND").put("unit", "PARTY_KNIGHT")
                .put("seconds", 3).put("text", "Keep one standing"))
                .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY").put("stance", "HOLD")
                        .put("at", new JSONArray().put(new JSONArray().put(15).put(10)).put(new JSONArray().put(17).put(10))))));
        Chapter chapter = two.chapters().get(0);
        engine = new GameEngine(two.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        play(engine, run, 1);
        assertEquals("Kestrel 600 / 600 · 3s to hold", run.progress(), "hp summed over the living");
        knights(engine).get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        assertEquals("Kestrel 300 / 300 · 3s to hold", run.progress());
        while (run.elapsedSeconds() < 3) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome());

        // Before the one to defend arrives (at second 2), the stage is neither lost nor held; then it is judged.
        Campaign later = loadChanged(c -> c.put("objective", new JSONObject().put("kind", "DEFEND").put("unit", "PARTY_KNIGHT")
                        .put("seconds", 5).put("text", "Keep Kestrel standing"))
                .put("spawns", new JSONArray())
                .put("triggers", new JSONArray().put(new JSONObject().put("when", "AT_SECOND").put("seconds", 2)
                        .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                                .put("stance", "HOLD").put("at", new JSONArray().put(new JSONArray().put(15).put(10))))))));
        chapter = later.chapters().get(0);
        engine = new GameEngine(later.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "no one to defend yet is no loss");
        while (knights(engine).isEmpty()) play(engine, run, 1);
        while (run.elapsedSeconds() < 4) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        knights(engine).get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "once it has stood, its fall loses");
        assertEquals("Kestrel has fallen. The chapter begins again.", run.lossReason());
    }

    // #18 (structures-and-flight.md)
    @Test
    void aGateDefenceHoldsOrFalls() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter breach = campaign.chapters().get(5);

        // Held: the line shows the weakest tile of the type's max, not a sum; five seconds standing win it.
        GameEngine engine = new GameEngine(campaign.loadMap(breach), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(breach, engine, new Random(2));
        join(engine);
        List<Unit> tiles = gate(engine);
        assertEquals(3, tiles.size());
        play(engine, run, 1);
        assertEquals("Gatehouse 400 / 400 · 5s to hold", run.progress());
        tiles.get(1).takeDamage(150, Unit.NEUTRAL);
        tiles.get(2).takeDamage(40, Unit.NEUTRAL);
        play(engine, run, 10);
        assertEquals("Gatehouse 250 / 400 · 4s to hold", run.progress(), "the lowest standing tile, of one tile's max");
        while (run.elapsedSeconds() < 4) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());
        while (run.elapsedSeconds() < 5) play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "five seconds with the gate standing");

        // Fallen: one tile breaks, the gate falls whole, and the chapter is lost that tick.
        engine = new GameEngine(campaign.loadMap(breach), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(breach, engine, new Random(2));
        join(engine);
        play(engine, run, 20);
        gate(engine).get(2).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertTrue(gate(engine).isEmpty(), "a gate falls whole");
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "none of it stands");
        assertEquals("Gatehouse has fallen. The chapter begins again.", run.lossReason());

        // A wild gate of the same type is not the one defended: its hp isn't shown and its standing doesn't hold.
        Campaign wild = loadChanged(c -> c.put("objective", defend("PARTY_GATE", 5))
                .put("spawns", new JSONArray().put(gateAt("ALLY", 20, 4, 3)).put(gateAt(null, 10, 14, 1))));
        Chapter chapter = wild.chapters().get(0);
        engine = new GameEngine(wild.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        Unit wildTile = engine.getUnits().stream()
                .filter(u -> u.getOwnerId() == Unit.NEUTRAL && u.getType().name().equals("PARTY_GATE")).findFirst().orElseThrow();
        wildTile.takeDamage(300, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals("Gatehouse 400 / 400 · 5s to hold", run.progress(), "the wild gate's tile isn't the weakest");
        gate(engine).get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertTrue(wildTile.isAlive());
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "a wild gate standing holds nothing");

        // Two allied gates of one type: one falls and the other still holds, its weakest tile now shown.
        Campaign two = loadChanged(c -> c.put("objective", defend("PARTY_GATE", 5))
                .put("spawns", new JSONArray().put(gateAt("ALLY", 20, 4, 3)).put(gateAt("ALLY", 10, 4, 3))));
        chapter = two.chapters().get(0);
        engine = new GameEngine(two.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        List<Unit> east = gate(engine).stream().filter(u -> u.getPosition().x() == 20).toList();
        List<Unit> west = gate(engine).stream().filter(u -> u.getPosition().x() == 10).toList();
        east.get(1).takeDamage(300, Unit.NEUTRAL);
        west.get(2).takeDamage(30, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals("Gatehouse 100 / 400 · 5s to hold", run.progress());
        east.get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertTrue(east.stream().noneMatch(Unit::isAlive), "the east gate falls whole");
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "the west gate still stands");
        assertEquals("Gatehouse 370 / 400 · 5s to hold", run.progress(), "the standing gate's weakest tile");
        west.get(0).takeDamage(10_000, Unit.NEUTRAL);
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "both down");
        assertEquals("Gatehouse has fallen. The chapter begins again.", run.lossReason());
    }

    // #18, #13: the hold counts from when what's defended first stands, through a save mid-wait or mid-hold
    @Test
    void aLateDefenceIsHeldForItsFullSecondsFromArrival() throws Exception {
        for (String type : List.of("PARTY_GATE", "PARTY_KNIGHT")) {
            String waiting = type.equals("PARTY_GATE") ? "Gatehouse 0 / 400 · 5s to hold" : "Kestrel 0 / 0 · 5s to hold";
            JSONObject arrives = type.equals("PARTY_GATE") ? gateAt("ALLY", 20, 4, 3)
                    : new JSONObject().put("unit", type).put("side", "ALLY").put("stance", "HOLD")
                            .put("at", new JSONArray().put(new JSONArray().put(15).put(10)));
            Campaign late = loadChanged(c -> c.put("objective", defend(type, 5)).put("spawns", new JSONArray())
                    .put("triggers", new JSONArray().put(new JSONObject().put("when", "AT_SECOND").put("seconds", 8)
                            .put("spawns", new JSONArray().put(arrives)))));
            Chapter chapter = late.chapters().get(0);
            for (String save : List.of("none", "mid-wait", "mid-hold")) {
                GameEngine engine = new GameEngine(late.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
                ChapterRun run = new ChapterRun(chapter, engine, new Random(2));
                join(engine);
                int tps = engine.getRules().ticksPerSecond();
                while (run.elapsedSeconds() < 3) play(engine, run, 1);
                assertEquals(waiting, run.progress(), type + ": the full hold shows while waiting");
                if (save.equals("mid-wait")) {
                    engine = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(2), engine.capture());
                    run = ChapterRun.rebuild(chapter, engine, new Random(2), run.capture());
                }
                while (engine.getUnits().stream().noneMatch(u -> u.getOwnerId() == Unit.ALLY)) play(engine, run, 1);
                long arrived = engine.getTick();
                assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), type + " " + save + ": not won on arrival");
                if (save.equals("mid-hold")) {
                    play(engine, run, 2 * tps);
                    engine = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(2), engine.capture());
                    run = ChapterRun.rebuild(chapter, engine, new Random(2), run.capture());
                    assertTrue(run.progress().endsWith(" · 3s to hold"), type + " " + save + ": " + run.progress());
                }
                while (run.outcome() == ChapterRun.Outcome.PLAYING) play(engine, run, 1);
                assertEquals(ChapterRun.Outcome.WON, run.outcome(), type + " " + save);
                assertEquals(arrived + 5L * tps, engine.getTick(), type + " " + save + ": held five seconds from arrival");
            }
        }
    }

    private static JSONObject defend(String type, int seconds) {
        return new JSONObject().put("kind", "DEFEND").put("unit", type).put("seconds", seconds).put("text", "Hold it");
    }

    /** A gate {@code tall} tiles down from x, y; wild when {@code side} is null. */
    private static JSONObject gateAt(String side, int x, int y, int tall) {
        JSONArray at = new JSONArray();
        for (int i = 0; i < tall; i++) at.put(new JSONArray().put(x).put(y + i));
        JSONObject spawn = new JSONObject().put("unit", "PARTY_GATE").put("at", at);
        if (side != null) spawn.put("side", side).put("stance", "HOLD");
        return spawn;
    }

    // #14
    @Test
    void aRivalThatTakesTheBossLosesTheChapter() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter race = campaign.chapters().get(1);
        for (int team = 0; team < 2; team++) {
            GameEngine engine = new GameEngine(campaign.loadMap(race), GameRules.defaults().maxNeutrals(0), new Random(2));
            ChapterRun run = new ChapterRun(race, engine, new Random(2));
            join(engine);
            while (engine.getUnits().stream().noneMatch(u -> u.getType().name().equals("PARTY_LORD"))) play(engine, run, 1);
            play(engine, run, 1);
            fellAll(engine, "PARTY_LORD", Unit.rivalOwner(team));
            play(engine, run, 1);
            assertEquals(ChapterRun.Outcome.LOST, run.outcome(), "team " + team + " took the boss");
            assertEquals((team == 0 ? "The Grey Lances" : "The Red Hounds") + " took the Barrow Lord. The chapter begins again.",
                    run.lossReason());
        }

        // A player's blow, or an ally's, takes it for the party.
        for (int owner : new int[] {0, Unit.ALLY}) {
            GameEngine engine = new GameEngine(campaign.loadMap(race), GameRules.defaults().maxNeutrals(0), new Random(2));
            ChapterRun run = new ChapterRun(race, engine, new Random(2));
            int vesper = join(engine);
            while (engine.getUnits().stream().noneMatch(u -> u.getType().name().equals("PARTY_LORD"))) play(engine, run, 1);
            play(engine, run, 1);
            fellAll(engine, "PARTY_LORD", owner == 0 ? vesper : owner);
            play(engine, run, 1);
            assertEquals(ChapterRun.Outcome.WON, run.outcome(), "felled by " + (owner == 0 ? "a player" : "an ally"));
        }

        // A rival killing something else is no loss.
        GameEngine engine = new GameEngine(campaign.loadMap(race), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(race, engine, new Random(2));
        join(engine);
        while (engine.getUnits().stream().noneMatch(u -> u.getType().name().equals("PARTY_GNAWER"))) play(engine, run, 1);
        play(engine, run, 1);
        fellAll(engine, "PARTY_GNAWER", Unit.rivalOwner(0));
        play(engine, run, 1);
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "the gnawers aren't the boss");

        // A lord of the players' own (a raised one) that a rival fells is no boss taken: only a wild one is.
        engine = new GameEngine(campaign.loadMap(race), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(race, engine, new Random(2));
        int vesper = join(engine);
        Unit raised = engine.spawn(UnitType.valueOf("PARTY_LORD"), vesper, new Position(25, 3));
        play(engine, run, 1);
        raised.takeDamage(10_000, Unit.rivalOwner(0));
        play(engine, run, 1);
        assertFalse(raised.isAlive());
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome(), "the players' own lord isn't the boss");

        // Resumed from a save, the first update after it still knows the boss a rival fells.
        engine = new GameEngine(campaign.loadMap(race), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(race, engine, new Random(2));
        join(engine);
        while (engine.getUnits().stream().noneMatch(u -> u.getType().name().equals("PARTY_LORD"))) play(engine, run, 1);
        play(engine, run, 1);
        ChapterRun resumed = ChapterRun.rebuild(race, engine, new Random(2), run.capture());
        fellAll(engine, "PARTY_LORD", Unit.rivalOwner(0));
        play(engine, resumed, 1);
        assertEquals(ChapterRun.Outcome.LOST, resumed.outcome());
        assertEquals("The Grey Lances took the Barrow Lord. The chapter begins again.", resumed.lossReason());

        // Over the wire: the defeat names the team and the boss.
        assertDefeat(2, engine2 -> engine2.getUnits().stream().filter(u -> u.getType().name().equals("PARTY_LORD"))
                        .forEach(u -> u.takeDamage(10_000, Unit.rivalOwner(1))),
                "The Red Hounds took the Barrow Lord. The chapter begins again.",
                engine2 -> engine2.spawn(UnitType.valueOf("PARTY_LORD"), Unit.NEUTRAL, new Position(16, 7)));
    }

    // #17
    @Test
    void progressReadsAsDrawn() throws Exception {
        Campaign campaign = Campaign.load(folder());
        Chapter chain = campaign.chapters().get(2);
        GameEngine engine = new GameEngine(campaign.loadMap(chain), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chain, engine, new Random(2));
        int vesper = join(engine);
        play(engine, run, 1);
        assertEquals("Step 1 of 3 · 0 / 2 slain", run.progress(), "a chain is prefixed");
        fell(engine, 2, vesper);
        play(engine, run, 1);
        assertEquals("Step 2 of 3 · 5s to hold out", run.progress(), "others as today, prefixed");
        play(engine, run, 50);
        assertEquals("Step 3 of 3 · 0 / 1 slain · 20s left", run.progress(), "the stage's own limit, from its start");
        play(engine, run, 30);
        assertEquals("Step 3 of 3 · 0 / 1 slain · 17s left", run.progress());

        // The chapter's limit shows instead when it's sooner; the stage's when it is.
        Campaign limited = loadChanged(c -> c.put("timeLimitSeconds", 30)
                .put("objective", new JSONObject().put("kind", "SURVIVE").put("seconds", 2).put("text", "Wait"))
                .put("then", new JSONArray()
                        .put(new JSONObject().put("kind", "SURVIVE").put("seconds", 2).put("timeLimitSeconds", 20).put("text", "Wait again"))
                        .put(new JSONObject().put("kind", "SURVIVE").put("seconds", 60).put("timeLimitSeconds", 29)
                                .put("text", "Wait longer"))));
        Chapter chapter = limited.chapters().get(0);
        engine = new GameEngine(limited.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(chapter, engine, new Random(2));
        join(engine);
        play(engine, run, 1);
        assertEquals("Step 1 of 3 · 2s to hold out · 30s left", run.progress(), "the chapter's limit, the only one");
        while (run.step() == 1) play(engine, run, 1);
        assertEquals("Step 2 of 3 · 2s to hold out · 20s left", run.progress(), "the stage's 20 is sooner than the chapter's 28");
        while (run.step() == 2) play(engine, run, 1);
        assertEquals("Step 3 of 3 · 60s to hold out · 26s left", run.progress(), "the chapter's 26 is sooner than the stage's 29");

        // One objective: no prefix, and the chapter's limit as today.
        Chapter party = campaign.chapters().get(0);
        engine = new GameEngine(campaign.loadMap(party), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(party, engine, new Random(2));
        join(engine);
        play(engine, run, 1);
        assertEquals("2 creatures remain", run.progress());

        // RESCUE and DEFEND, as their tests show them, and as numbers for the tracker.
        Chapter rescue = campaign.chapters().get(3);
        engine = new GameEngine(campaign.loadMap(rescue), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(rescue, engine, new Random(2));
        join(engine);
        play(engine, run, 1);
        assertEquals("0 / 2 brought to safety", run.progress());
        assertEquals(new ChapterRun.Goal(Objective.Kind.RESCUE, 0, 2), run.goal());
        Chapter gate = campaign.chapters().get(4);
        engine = new GameEngine(campaign.loadMap(gate), GameRules.defaults().maxNeutrals(0), new Random(2));
        run = new ChapterRun(gate, engine, new Random(2));
        join(engine);
        play(engine, run, 20);
        assertEquals("Kestrel 300 / 300 · 8s to hold", run.progress());
        assertEquals(new ChapterRun.Goal(Objective.Kind.DEFEND, 2, 10), run.goal());
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Plays chapter {@code chapterNumber} on a server, does {@code before} on its engine (then lets a tick
     * pass) and {@code blow}, and expects the defeat with {@code line} as its only line.
     */
    @SafeVarargs
    private static void assertDefeat(int chapterNumber, Consumer<GameEngine> blow, String line, Consumer<GameEngine>... before)
            throws Exception {
        StoryDirector director = new StoryDirector(Campaign.load(folder()), new Random(4));
        GameServer server = new GameServer(director.firstEngine(), 4);
        TestSocket socket = null;
        try {
            server.start(0);
            director.attach(server);
            socket = TestSocket.join(server.port(), "Vesper");
            socket.awaitType("welcome");
            server.runOnLoop(() -> director.jumpTo(chapterNumber));
            socket.awaitState(m -> m.getJSONObject("story").getInt("chapter") == chapterNumber);
            for (Consumer<GameEngine> step : before) {
                server.runOnLoop(() -> step.accept(server.engine()));
                long tick = socket.awaitState(m -> true).getLong("tick");
                socket.awaitState(m -> m.getLong("tick") > tick + 1);
            }
            server.runOnLoop(() -> blow.accept(server.engine()));
            JSONObject defeat = socket.awaitType("story", m -> m.getString("kind").equals("defeat"));
            assertEquals(List.of(line), defeat.getJSONArray("lines").toList());
        } finally {
            if (socket != null) socket.abort();
            server.stop();
        }
    }

    /** Walks the player's commander to {@code to}. */
    private static void walk(GameEngine engine, ChapterRun run, int playerId, Position to) {
        engine.submit(new Command.Move(playerId, List.of(engine.getPlayer(playerId).getNecromancerId()), to, false));
    }

    /** The allies on the field, lowest id first. */
    private static List<Unit> knights(GameEngine engine) {
        return engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.ALLY)
                .sorted(java.util.Comparator.comparingInt(Unit::getId)).toList();
    }

    /** The standing tiles of allied gates, lowest id first. */
    private static List<Unit> gate(GameEngine engine) {
        return engine.getUnits().stream()
                .filter(u -> u.isAlive() && u.getOwnerId() == Unit.ALLY && u.getType().name().equals("PARTY_GATE"))
                .sorted(java.util.Comparator.comparingInt(Unit::getId)).toList();
    }

    private static boolean inside(Unit unit, int x1, int y1, int x2, int y2) {
        Position p = unit.getPosition();
        return p.x() >= x1 && p.x() <= x2 && p.y() >= y1 && p.y() <= y2;
    }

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
