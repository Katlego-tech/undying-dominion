package com.undyingdominion.persistence;

import com.undyingdominion.game.Command;
import com.undyingdominion.game.Element;
import com.undyingdominion.game.EngineState;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.PlayerState;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.StatusEffect;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.story.ChapterRunState;
import com.undyingdominion.story.StoryDirector;
import com.undyingdominion.story.StoryState;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The invariants of docs/design/persistence.md §3: what is captured comes back exactly, and plays on identically. */
class SaveGameRoundTripTest {

    @TempDir
    Path dir;

    private Campaign campaign;
    private Chapter yard;
    private Random random;
    private GameEngine engine;
    private ChapterRun run;

    /** A chapter a few seconds in: a player with a legion on the march, creatures placed, corpses likely. */
    @BeforeEach
    void playTheYardForAWhile() throws Exception {
        campaign = Campaign.load(Path.of(getClass().getResource("/campaigns/trial/campaign.json").toURI()).getParent());
        yard = campaign.chapters().get(0);
        random = new Random(4);
        engine = new GameEngine(campaign.loadMap(yard), rules(yard), random);
        run = new ChapterRun(yard, engine, random);

        int playerId = engine.allocatePlayerId();
        engine.submit(new Command.Join(playerId, "Vesper"));
        play(1);
        for (int i = 0; i < 3; i++) engine.submit(new Command.Summon(playerId, UnitType.SKELETON_WARRIOR));
        play(1);
        List<Integer> legion = engine.getUnits().stream()
                .filter(u -> u.getOwnerId() == playerId).map(u -> u.getId()).toList();
        engine.submit(new Command.Move(playerId, legion, new Position(14, 5), true));
        play(60);
    }

    @Test
    void captureRebuildCaptureIsEqual() {
        EngineState captured = engine.capture();
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), captured);
        assertEquals(captured, rebuilt.capture());
    }

    @Test
    void aRebuiltEnginePlaysOnExactlyLikeTheOriginal() {
        EngineState captured = engine.capture();
        Random copy = RandomState.restore(RandomState.of(random));
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), copy, captured);
        ChapterRun rebuiltRun = ChapterRun.rebuild(yard, rebuilt, copy, run.capture());

        for (int i = 0; i < 200; i++) {
            engine.tick();
            run.update();
            rebuilt.tick();
            rebuiltRun.update();
        }
        assertNotEquals(captured.tick(), engine.capture().tick(), "the world moved on");
        assertEquals(engine.capture(), rebuilt.capture());
        assertEquals(run.capture(), rebuiltRun.capture());
    }

    @Test
    void aRebuiltChapterPlacesNoCreaturesAgain() {
        int before = engine.getUnits().size();
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), engine.capture());
        ChapterRun.rebuild(yard, rebuilt, new Random(), run.capture());
        assertEquals(before, rebuilt.getUnits().size());
    }

    @Test
    void soulIsRestoredAfterTheLevelThatCapsIt() {
        PlayerState strong = new PlayerState(7, "Vesper", "#a78bfa", null, -1, 180, 1500, 5, 9, 2);
        EngineState captured = engine.capture();
        EngineState withStrong = new EngineState(captured.tick(), 8, captured.nextUnitId(), captured.nextCorpseId(),
                captured.nextTrapId(), captured.startArea(), List.of(strong), List.of(), List.of(), List.of());

        Player restored = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), withStrong).getPlayer(7);
        assertEquals(5, restored.getLevel());
        assertEquals(180, restored.getSoul(), "a level-1 cap of 100 must not clip it");
    }

    @Test
    void theOssuaryIsSavedAndASaveFromBeforeItLoadsWithNone() {
        PlayerState carrying = new PlayerState(7, "Vesper", "#a78bfa", null, -1, 80, 0, 1, 0, 0,
                List.of(UnitType.WOLF, UnitType.KNIGHT));
        EngineState captured = engine.capture();
        EngineState withCorpses = new EngineState(captured.tick(), 8, captured.nextUnitId(), captured.nextCorpseId(),
                captured.nextTrapId(), captured.startArea(), List.of(carrying), List.of(), List.of(), List.of());
        SaveGame save = new SaveGame(SaveGame.FORMAT, "crypt", Instant.parse("2026-10-23T09:00:00Z"),
                "/somewhere/trial", campaign.title(), "9f2c", RandomState.of(random),
                new StoryState(0, -1, 0, run.capture()), withCorpses);

        String json = SaveGameCodec.toJson(save);
        assertEquals(save, SaveGameCodec.fromJson(json));
        assertEquals(List.of(UnitType.WOLF, UnitType.KNIGHT),
                GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), withCorpses).getPlayer(7).ossuary());

        String before = json.replaceAll(",?\"ossuary\":\\[[^\\]]*\\]", "");
        assertEquals(List.of(), SaveGameCodec.fromJson(before).engine().players().getFirst().ossuary(),
                "a save from before the ossuary carried no corpses");
    }

    @Test
    void hordeWaitsRoundTripAndASaveWithoutThemHasNone() {
        EngineState captured = engine.capture();
        assertTrue(captured.pathWaits().isEmpty(), "a world without horde never waits");
        assertFalse(SaveGameCodec.toJson(save(captured)).contains("pathWaits"), "and its save says nothing of it");

        int id = captured.units().getFirst().id();
        EngineState waiting = new EngineState(captured.tick(), captured.nextPlayerId(), captured.nextUnitId(),
                captured.nextCorpseId(), captured.nextTrapId(), captured.startArea(), captured.players(),
                captured.units(), captured.corpses(), captured.traps(), Map.of(id, captured.tick() - 4));
        SaveGame save = save(waiting);
        String json = SaveGameCodec.toJson(save);
        assertEquals(save, SaveGameCodec.fromJson(json));
        assertEquals(waiting, GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), waiting).capture());

        JSONObject before = new JSONObject(json);
        before.getJSONObject("engine").remove("pathWaits");
        assertEquals(Map.of(), SaveGameCodec.fromJson(before.toString()).engine().pathWaits(),
                "a save from before horde pathing has nobody waiting");
    }

    @Test
    void statusesShieldAndCooldownsRoundTrip() {
        Player vesper = engine.getPlayer(1);
        Unit necromancer = engine.getUnit(vesper.getNecromancerId());
        long now = engine.getTick();
        necromancer.apply(new StatusEffect(Status.INTANGIBLE, 0, now + 62, necromancer.getId()));
        necromancer.apply(new StatusEffect(Status.MIGHT, 20, now + 30, necromancer.getId()));
        necromancer.shield(80, now + 120);
        vesper.startCooldown("bone-armor", now + 300);

        SaveGame save = save(engine.capture());
        SaveGame loaded = SaveGameCodec.fromJson(SaveGameCodec.toJson(save));
        assertEquals(save, loaded);

        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), loaded.engine());
        Unit back = rebuilt.getUnit(necromancer.getId());
        assertEquals(new StatusEffect(Status.INTANGIBLE, 0, now + 62, necromancer.getId()), back.status(Status.INTANGIBLE));
        assertEquals(20, back.magnitude(Status.MIGHT));
        assertEquals(80, back.getShield());
        assertEquals(necromancer.capture(), back.capture(), "the same end ticks");
        assertEquals(300, rebuilt.getPlayer(1).cooldownLeft("bone-armor", now));

        for (int i = 0; i < 130; i++) rebuilt.tick();
        assertFalse(back.has(Status.INTANGIBLE), "it still runs out on its tick");
        assertEquals(0, back.getShield(), "and so does the shield");
    }

    @Test
    void aSaveWithoutThemLoadsWithNone() {
        Player vesper = engine.getPlayer(1);
        Unit necromancer = engine.getUnit(vesper.getNecromancerId());
        necromancer.apply(new StatusEffect(Status.INTANGIBLE, 0, engine.getTick() + 62, necromancer.getId()));
        necromancer.shield(80, engine.getTick() + 120);
        vesper.startCooldown("bone-armor", engine.getTick() + 300);

        JSONObject json = new JSONObject(SaveGameCodec.toJson(save(engine.capture())));
        JSONObject world = json.getJSONObject("engine");
        for (Object u : world.getJSONArray("units")) {
            ((JSONObject) u).remove("statuses");
            ((JSONObject) u).remove("shield");
            ((JSONObject) u).remove("shieldUntilTick");
        }
        for (Object p : world.getJSONArray("players")) ((JSONObject) p).remove("cooldowns");
        String before = json.toString();
        assertFalse(before.contains("statuses") || before.contains("shield") || before.contains("cooldowns"), before);

        EngineState old = SaveGameCodec.fromJson(before).engine();
        old.units().forEach(u -> {
            assertEquals(List.of(), u.statuses());
            assertEquals(0, u.shield());
            assertEquals(0, u.shieldUntilTick());
        });
        old.players().forEach(p -> assertEquals(Map.of(), p.cooldowns()));
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), old);
        assertEquals(0, rebuilt.getUnit(necromancer.getId()).getShield());
        assertEquals(0, rebuilt.getPlayer(1).cooldownLeft("bone-armor", engine.getTick()));
    }

    @Test
    void skillCooldownsRoundTrip() throws Exception {
        Campaign.load(Path.of(getClass().getResource("/campaigns/skills/campaign.json").toURI()).getParent());
        long now = engine.getTick();
        Unit boss = engine.spawn(UnitType.valueOf("SHELL_TORTOISE"), Unit.NEUTRAL, new Position(1, 11));
        boss.startSkillCooldown("shell", Long.MAX_VALUE);
        boss.startSkillCooldown("tail-sweep", now + 85);
        Unit warden = engine.spawn(UnitType.valueOf("PRISM_WARDEN"), Unit.NEUTRAL, new Position(4, 11));
        warden.startSkillCooldown("fire-ring", Long.MAX_VALUE);
        warden.shield(400, now + 6000, Element.ICE);

        String json = SaveGameCodec.toJson(save(engine.capture()));
        assertTrue(json.contains("\"skillReadyAt\":{") && json.contains("\"shieldBreaks\":\"ICE\""), json);
        SaveGame loaded = SaveGameCodec.fromJson(json);
        assertEquals(save(engine.capture()), loaded);

        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), loaded.engine());
        Unit back = rebuilt.getUnit(boss.getId());
        assertEquals(Map.of("shell", Long.MAX_VALUE, "tail-sweep", now + 85), back.skillReadyAt());
        assertFalse(back.skillReady("shell", now + 100_000), "a spent skill stays spent");
        assertFalse(back.skillReady("tail-sweep", now + 84));
        assertTrue(back.skillReady("tail-sweep", now + 85));
        assertTrue(back.skillReady("bite", now), "one never cast is ready");
        Unit ring = rebuilt.getUnit(warden.getId());
        assertEquals(warden.capture(), ring.capture(), "every field, the ring's element included");
        assertEquals(Element.ICE, ring.getShieldBreaks());
        assertEquals(400, ring.getShield());
        int hp = ring.getHp();
        ring.takeDamage(100, Element.FIRE, 1);
        assertEquals(400, ring.getShield(), "the ring still stops fire whole");
        assertEquals(hp, ring.getHp());

        // A save from before skills were kept: nothing had cast, nothing wore a ring.
        JSONObject old = new JSONObject(json);
        for (Object u : old.getJSONObject("engine").getJSONArray("units")) {
            ((JSONObject) u).remove("skillReadyAt");
            ((JSONObject) u).remove("shieldBreaks");
        }
        EngineState before = SaveGameCodec.fromJson(old.toString()).engine();
        before.units().forEach(u -> {
            assertEquals(Map.of(), u.skillReadyAt());
            assertEquals(null, u.shieldBreaks());
        });
        Unit fresh = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), before).getUnit(boss.getId());
        assertTrue(fresh.skillReady("shell", now));
        assertEquals(Map.of(), fresh.skillReadyAt());
    }

    /** allies.md §6 Save format, #20: an ally's stance and a rival's goal come back; a save without them loads with none. */
    @Test
    void alliesAndRivalsKeepTheirStanceAndGoal() {
        Unit ally = engine.spawn(UnitType.KNIGHT, Unit.ALLY, new Position(1, 9), Unit.Stance.WAIT, null);
        Unit rival = engine.spawn(UnitType.KNIGHT, Unit.rivalOwner(1), new Position(2, 9), Unit.Stance.RIVAL, "TEST_WARDEN");

        String json = SaveGameCodec.toJson(save(engine.capture()));
        assertTrue(json.contains("\"stance\":\"WAIT\"") && json.contains("\"goal\":\"TEST_WARDEN\""), json);
        SaveGame loaded = SaveGameCodec.fromJson(json);
        assertEquals(save(engine.capture()), loaded);
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), new Random(), loaded.engine());
        assertEquals(Unit.ALLY, rebuilt.getUnit(ally.getId()).getOwnerId());
        assertEquals(Unit.Stance.WAIT, rebuilt.getUnit(ally.getId()).getStance());
        assertEquals(null, rebuilt.getUnit(ally.getId()).getGoal());
        assertEquals(Unit.rivalOwner(1), rebuilt.getUnit(rival.getId()).getOwnerId());
        assertEquals(Unit.Stance.RIVAL, rebuilt.getUnit(rival.getId()).getStance());
        assertEquals("TEST_WARDEN", rebuilt.getUnit(rival.getId()).getGoal());

        JSONObject old = new JSONObject(json);
        for (Object u : old.getJSONObject("engine").getJSONArray("units")) {
            ((JSONObject) u).remove("stance");
            ((JSONObject) u).remove("goal");
        }
        SaveGameCodec.fromJson(old.toString()).engine().units().forEach(u -> {
            assertEquals(null, u.stance(), "a save from before allies has no stance");
            assertEquals(null, u.goal());
        });
    }

    /**
     * allies.md §6 Save format, #20: a run saved on the second stage of a chain keeps its stage, the tick the
     * stage began, its kills and its target, and the rebuilt run plays on to the third stage as the original.
     */
    @Test
    void aChainsStageRoundTripsAndPlaysOn() throws Exception {
        Campaign party = Campaign.load(Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent());
        Chapter chain = party.chapters().get(2);
        Random chainRandom = new Random(4);
        GameEngine world = new GameEngine(party.loadMap(chain), rules(chain), chainRandom);
        ChapterRun chainRun = new ChapterRun(chain, world, chainRandom);
        int id = world.allocatePlayerId();
        world.submit(new Command.Join(id, "Vesper"));
        world.tick();
        chainRun.update();
        world.getUnits().stream().filter(u -> u.getType().name().equals("PARTY_STUMP")).limit(2)
                .forEach(u -> u.takeDamage(10_000, id));
        for (int i = 0; i < 12; i++) {
            world.tick();
            chainRun.update();
        }
        ChapterRunState state = chainRun.capture();
        assertEquals(1, state.objectiveIndex(), "on the chain's second stage");
        assertTrue(state.stageStartTick() > state.startTick(), "the stage began after the chapter");
        assertEquals(2, state.kills());
        assertEquals(0, state.stageKills(), "no kill since the stage began");
        assertEquals(0, state.stageTarget(), "a SURVIVE's target is resolved: nothing to count");

        SaveGame save = new SaveGame(SaveGame.FORMAT, "chain", Instant.parse("2026-12-07T09:00:00Z"), "/somewhere/party",
                party.title(), "9f2c", RandomState.of(chainRandom), new StoryState(2, -1, 0, state), world.capture());
        String json = SaveGameCodec.toJson(save);
        JSONObject runJson = new JSONObject(json).getJSONObject("story").getJSONObject("run");
        assertEquals(1, runJson.getInt("objectiveIndex"));
        assertEquals(state.stageStartTick(), runJson.getLong("stageStartTick"));
        assertEquals(0, runJson.getInt("stageKills"));
        assertEquals(0, runJson.getInt("stageTarget"));
        SaveGame loaded = SaveGameCodec.fromJson(json);
        assertEquals(save, loaded);

        Random copy = RandomState.restore(loaded.random());
        GameEngine rebuilt = GameEngine.rebuild(world.getMap(), world.getRules(), copy, loaded.engine());
        ChapterRun resumed = ChapterRun.rebuild(chain, rebuilt, copy, loaded.story().run());
        assertEquals(chainRun.progress(), resumed.progress());
        for (int i = 0; i < 80; i++) {
            world.tick();
            chainRun.update();
            rebuilt.tick();
            resumed.update();
        }
        assertEquals(3, chainRun.step(), "the original moved on to the third stage");
        assertEquals(world.capture(), rebuilt.capture());
        assertEquals(chainRun.capture(), resumed.capture());
        assertEquals(chainRun.progress(), resumed.progress());
    }

    /**
     * allies.md §6 Save format: a run saved before chains has none of the four fields, and loads as a
     * one-objective chapter from today: its first objective, begun at the chapter's start, every kill its own,
     * its target resolved again at the first update. It plays on exactly as the run it was saved from.
     */
    @Test
    void aRunFromBeforeChainsResumesAsItsOnlyStage() {
        JSONObject old = new JSONObject(SaveGameCodec.toJson(save(engine.capture())));
        JSONObject oldRun = old.getJSONObject("story").getJSONObject("run");
        for (String field : List.of("objectiveIndex", "stageStartTick", "stageKills", "stageTarget")) oldRun.remove(field);
        ChapterRunState original = run.capture();
        oldRun.put("startTick", 3).put("kills", 2);

        ChapterRunState loaded = SaveGameCodec.fromJson(old.toString()).story().run();
        assertEquals(0, loaded.objectiveIndex());
        assertEquals(3, loaded.stageStartTick(), "the stage began when the chapter did");
        assertEquals(2, loaded.stageKills(), "every kill is the stage's");
        assertEquals(-1, loaded.stageTarget(), "resolved again at the first update");

        oldRun.put("startTick", original.startTick()).put("kills", original.kills());
        ChapterRunState asSaved = SaveGameCodec.fromJson(old.toString()).story().run();
        Random copy = RandomState.restore(RandomState.of(random));
        GameEngine rebuilt = GameEngine.rebuild(engine.getMap(), engine.getRules(), copy, engine.capture());
        ChapterRun resumed = ChapterRun.rebuild(yard, rebuilt, copy, asSaved);
        assertEquals(1, resumed.step());
        assertEquals(1, resumed.steps());
        for (int i = 0; i < 200; i++) {
            engine.tick();
            run.update();
            rebuilt.tick();
            resumed.update();
        }
        assertEquals(engine.capture(), rebuilt.capture());
        assertEquals(run.capture(), resumed.capture(), "the same stage, kills and target as the run never saved");
        assertEquals(run.progress(), resumed.progress());
    }

    /** #20: an ally brought to safety is saved SAFE, and resumes SAFE where it stands while the other still waits. */
    @Test
    void aSafeAllyResumesSafeInPlace() throws Exception {
        Campaign party = partyWith(c -> c.put("objective", new JSONObject().put("kind", "RESCUE").put("unit", "PARTY_KNIGHT")
                        .put("area", new JSONArray().put(1).put(1).put(8).put(8)).put("text", "Bring the knights home"))
                .put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY").put("at", new JSONArray().put(new JSONArray().put(6).put(6))))
                        .put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY").put("stance", "WAIT")
                                .put("at", new JSONArray().put(new JSONArray().put(22).put(12))))));
        Played played = play(party, 10);
        Unit safe = played.world.getUnits().stream().filter(u -> u.getStance() == Unit.Stance.SAFE).findFirst().orElseThrow();
        assertEquals("1 / 2 brought to safety", played.run.progress());

        Played resumed = played.resume(SaveGameCodec.toJson(played.save()));
        Unit back = resumed.world.getUnit(safe.getId());
        assertEquals(Unit.Stance.SAFE, back.getStance(), "still safe");
        assertEquals(safe.getPosition(), back.getPosition(), "where it stood");
        assertEquals("1 / 2 brought to safety", resumed.run.progress());
        played.playOnBesides(resumed, 60);
        assertEquals(safe.getPosition(), resumed.world.getUnit(safe.getId()).getPosition(), "and it holds its place");
    }

    /** #20: a save taken while a DEFEND waits for its allies (stageTarget −1) resumes waiting, and holds from their arrival. */
    @Test
    void aDefenceSavedWhileWaitingHoldsFromArrival() throws Exception {
        Campaign party = partyWith(c -> c.put("objective", new JSONObject().put("kind", "DEFEND").put("unit", "PARTY_KNIGHT")
                        .put("seconds", 5).put("text", "Hold it"))
                .put("spawns", new JSONArray())
                .put("triggers", new JSONArray().put(new JSONObject().put("when", "AT_SECOND").put("seconds", 8)
                        .put("spawns", new JSONArray().put(new JSONObject().put("unit", "PARTY_KNIGHT").put("side", "ALLY")
                                .put("stance", "HOLD").put("at", new JSONArray().put(new JSONArray().put(15).put(10))))))));
        Played played = play(party, 30);
        assertEquals(-1, played.run.capture().stageTarget(), "still waiting for its allies");
        String json = SaveGameCodec.toJson(played.save());
        assertEquals(-1, new JSONObject(json).getJSONObject("story").getJSONObject("run").getInt("stageTarget"));

        Played resumed = played.resume(json);
        int tps = resumed.world.getRules().ticksPerSecond();
        for (int i = 0; i < 20 * tps && resumed.world.getUnits().stream().noneMatch(u -> u.getOwnerId() == Unit.ALLY); i++) {
            resumed.tick();
        }
        assertEquals(ChapterRun.Outcome.PLAYING, resumed.run.outcome(), "neither met nor lost while it waited");
        assertTrue(resumed.world.getUnits().stream().anyMatch(u -> u.getOwnerId() == Unit.ALLY), "the allies came");
        long arrived = resumed.world.getTick();
        for (int i = 0; i < 20 * tps && resumed.run.outcome() == ChapterRun.Outcome.PLAYING; i++) resumed.tick();
        assertEquals(ChapterRun.Outcome.WON, resumed.run.outcome());
        assertEquals(arrived + 5L * tps, resumed.world.getTick(), "held five seconds from the allies' arrival");
    }

    /** #20: an old-shape save (none of the four run fields) of a chapter with allies resumes as the run it was saved from. */
    @Test
    void anOldSaveWithAlliesResumes() throws Exception {
        Played played = play(Campaign.load(partyFolder()), 60);
        ChapterRunState state = played.run.capture();
        assertTrue(state.kills() > 0, "the field has seen kills: " + state);
        JSONObject old = new JSONObject(SaveGameCodec.toJson(played.save()));
        for (String field : List.of("objectiveIndex", "stageStartTick", "stageKills", "stageTarget")) {
            old.getJSONObject("story").getJSONObject("run").remove(field);
        }

        Played resumed = played.resume(old.toString());
        ChapterRunState loaded = resumed.run.capture();
        assertEquals(0, loaded.objectiveIndex());
        assertEquals(state.startTick(), loaded.stageStartTick(), "its one stage begun at the chapter's start");
        assertEquals(state.kills(), loaded.stageKills(), "with every kill its own");
        assertEquals(-1, loaded.stageTarget(), "its target resolved again at the next update");
        assertTrue(resumed.world.getUnits().stream().anyMatch(u -> u.getOwnerId() == Unit.ALLY && u.getStance() != null));
        played.playOnBesides(resumed, 100);
    }

    /**
     * sight-and-scale.md §10 #4: a stealthed creature resumes exactly as saved. {@code rebuild} doesn't
     * create units afresh, so the stalker still hidden stays hidden and the one that struck stays seen.
     */
    @Test
    void stealthRoundTrips() throws Exception {
        Campaign party = partyWith(c -> c.getJSONArray("spawns")
                .put(new JSONObject().put("unit", "VEIL_STALKER").put("at", new JSONArray().put(new JSONArray().put(23).put(15))))
                .put(new JSONObject().put("unit", "VEIL_STALKER").put("at", new JSONArray().put(new JSONArray().put(28).put(2)))));
        Played played = play(party, 80);
        List<Unit> stalkers = played.world.getUnits().stream().filter(u -> u.getType().name().equals("VEIL_STALKER")).toList();
        assertEquals(2, stalkers.size());
        Unit seen = stalkers.get(0).getId() < stalkers.get(1).getId() ? stalkers.get(0) : stalkers.get(1);  // placed first
        Unit hidden = seen == stalkers.get(0) ? stalkers.get(1) : stalkers.get(0);
        assertFalse(seen.has(Status.STEALTHED), "the stalker beside Wren has struck: " + seen.capture());
        assertEquals(new StatusEffect(Status.STEALTHED, 0, Long.MAX_VALUE, hidden.getId()), hidden.status(Status.STEALTHED));
        Player vesper = played.world.getPlayers().iterator().next();

        Played resumed = played.resume(SaveGameCodec.toJson(played.save()));
        Unit seenBack = resumed.world.getUnit(seen.getId());
        Unit hiddenBack = resumed.world.getUnit(hidden.getId());
        assertFalse(seenBack.has(Status.STEALTHED), "still seen");
        assertEquals(hidden.status(Status.STEALTHED), hiddenBack.status(Status.STEALTHED), "still hidden, as saved");
        assertFalse(played.world.sightOf(vesper).shows(hidden), "hidden from the player before the save");
        assertFalse(resumed.world.sightOf(resumed.world.getPlayer(vesper.getId())).shows(hiddenBack), "and after");
        assertEquals(played.world.capture(), resumed.world.capture());
        played.playOnBesides(resumed, 60);
    }

    /** A world and its chapter run, played from a seed; {@code resume} rebuilds both from a save's JSON. */
    private record Played(Campaign campaign, Chapter chapter, GameEngine world, ChapterRun run, Random random) {
        void tick() {
            world.tick();
            run.update();
        }

        SaveGame save() {
            return new SaveGame(SaveGame.FORMAT, "party", Instant.parse("2026-12-07T09:00:00Z"), "/somewhere/party",
                    campaign.title(), "9f2c", RandomState.of(random), new StoryState(0, -1, 0, run.capture()), world.capture());
        }

        Played resume(String json) {
            SaveGame loaded = SaveGameCodec.fromJson(json);
            Random copy = RandomState.restore(loaded.random());
            GameEngine rebuilt = GameEngine.rebuild(world.getMap(), world.getRules(), copy, loaded.engine());
            return new Played(campaign, chapter, rebuilt, ChapterRun.rebuild(chapter, rebuilt, copy, loaded.story().run()), copy);
        }

        /** Plays this and {@code other} on side by side, and checks they stay the same. */
        void playOnBesides(Played other, int ticks) {
            for (int i = 0; i < ticks; i++) {
                tick();
                other.tick();
            }
            assertEquals(world.capture(), other.world.capture());
            assertEquals(run.capture(), other.run.capture());
        }
    }

    /** The party fixture's first chapter, with a player joined, played {@code ticks} ticks. */
    private static Played play(Campaign party, int ticks) throws Exception {
        Chapter chapter = party.chapters().get(0);
        Random random = new Random(4);
        GameEngine world = new GameEngine(party.loadMap(chapter), rules(chapter), random);
        Played played = new Played(party, chapter, world, new ChapterRun(chapter, world, random), random);
        world.submit(new Command.Join(world.allocatePlayerId(), "Vesper"));
        for (int i = 0; i < ticks; i++) played.tick();
        return played;
    }

    private Path partyFolder() throws Exception {
        return Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
    }

    /** The party fixture copied, its first chapter changed. */
    private Campaign partyWith(java.util.function.Consumer<JSONObject> change) throws Exception {
        Path copy = Files.createTempDirectory(dir, "party");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(partyFolder().resolve("maps/party.properties"), copy.resolve("maps/party.properties"));
        JSONObject json = new JSONObject(Files.readString(partyFolder().resolve("campaign.json")));
        change.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        return Campaign.load(copy);
    }

    private SaveGame save(EngineState state) {
        return new SaveGame(SaveGame.FORMAT, "crypt", Instant.parse("2026-11-29T09:00:00Z"),
                "/somewhere/trial", campaign.title(), "9f2c", RandomState.of(random),
                new StoryState(0, -1, 0, run.capture()), state);
    }

    @Test
    void aStoryDirectorResumesFromItsCapture() {
        StoryDirector director = new StoryDirector(campaign, random);
        director.firstEngine();
        StoryState story = director.capture();

        StoryDirector resumed = StoryDirector.resume(campaign, new Random(), story, engine.capture());
        assertEquals(story, resumed.capture());
        assertEquals(engine.capture(), resumed.firstEngine().capture());
    }

    @Test
    void theJsonFormKeepsEveryField() {
        ChapterRunState chapter = run.capture();
        SaveGame save = new SaveGame(SaveGame.FORMAT, "crypt", Instant.parse("2026-10-18T09:12:44Z"),
                "/somewhere/trial", campaign.title(), "9f2c", RandomState.of(random),
                new StoryState(0, -1, 0, chapter), engine.capture());

        assertEquals(save, SaveGameCodec.fromJson(SaveGameCodec.toJson(save)));
    }

    @Test
    void takenPickupsRoundTrip() throws Exception {
        Campaign dunesCampaign = Campaign.load(Path.of(getClass().getResource("/campaigns/dunes/campaign.json").toURI()).getParent());
        Chapter dunes = dunesCampaign.chapters().get(0);
        Random dunesRandom = new Random(4);
        GameEngine world = new GameEngine(dunesCampaign.loadMap(dunes), rules(dunes), dunesRandom);
        ChapterRun dunesRun = new ChapterRun(dunes, world, dunesRandom);
        int id = world.allocatePlayerId();
        world.submit(new Command.Join(id, "Vesper"));
        world.tick();
        dunesRun.update();
        assertEquals(List.of(), dunesRun.capture().takenPickups());
        Unit commander = world.getUnit(world.getPlayer(id).getNecromancerId());
        world.submit(new Command.Move(id, List.of(commander.getId()), new Position(7, 6), false));
        for (int i = 0; i < 400 && !commander.getPosition().equals(new Position(7, 6)); i++) {
            world.tick();
            dunesRun.update();
        }
        world.getPlayer(id).takeNotices();
        assertEquals(List.of("Something in the fruit wakes a colder art."), dunesRun.takeLines());
        ChapterRunState state = dunesRun.capture();
        assertEquals(List.of(1), state.takenPickups(), "the second berry, by its index");

        SaveGame save = new SaveGame(SaveGame.FORMAT, "dunes", Instant.parse("2026-12-05T09:00:00Z"), "/somewhere/dunes",
                dunesCampaign.title(), "9f2c", RandomState.of(dunesRandom), new StoryState(0, -1, 0, state), world.capture());
        String json = SaveGameCodec.toJson(save);
        assertTrue(json.contains("\"takenPickups\":[1]"), json);
        SaveGame loaded = SaveGameCodec.fromJson(json);
        assertEquals(save, loaded);

        GameEngine rebuilt = GameEngine.rebuild(world.getMap(), world.getRules(), new Random(), loaded.engine());
        ChapterRun resumed = ChapterRun.rebuild(dunes, rebuilt, new Random(), loaded.story().run());
        assertEquals(List.of(new ChapterRun.PickupAt("DUSK_BERRY", "Dusk Berry", 5, 2),
                new ChapterRun.PickupAt("DUSK_BERRY", "Dusk Berry", 14, 8)), resumed.remainingPickups());
        rebuilt.tick();
        resumed.update();
        assertFalse(rebuilt.getPlayer(id).takeNotices().contains("The Dusk Berry restores 40 soul energy."),
                "standing on the taken berry's tile after the resume takes nothing");
        assertTrue(resumed.takeLines().isEmpty(), "the trigger had fired before the save, so it says nothing again");
        assertEquals(List.of(1), resumed.capture().takenPickups());

        // A save from before pickups, or with none taken, has no field: none taken.
        assertFalse(SaveGameCodec.toJson(new SaveGame(SaveGame.FORMAT, "crypt", Instant.parse("2026-11-29T09:00:00Z"),
                "/somewhere/trial", campaign.title(), "9f2c", RandomState.of(random),
                new StoryState(0, -1, 0, run.capture()), engine.capture())).contains("takenPickups"));
        JSONObject old = new JSONObject(json);
        old.getJSONObject("story").getJSONObject("run").remove("takenPickups");
        assertEquals(List.of(), SaveGameCodec.fromJson(old.toString()).story().run().takenPickups());
    }

    @Test
    void aSerialisedRandomCarriesOnFromTheSamePoint() {
        Random copy = RandomState.restore(RandomState.of(random));
        for (int i = 0; i < 10; i++) assertEquals(random.nextLong(), copy.nextLong());
    }

    private void play(int ticks) {
        for (int i = 0; i < ticks; i++) {
            engine.tick();
            run.update();
        }
    }

    private static GameRules rules(Chapter chapter) {
        return GameRules.defaults().maxNeutrals(0).startingSoul(chapter.startingSoul());
    }
}
