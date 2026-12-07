package com.undyingdominion.story;

import com.undyingdominion.game.Ability;
import com.undyingdominion.game.Command;
import com.undyingdominion.game.Effect;
import com.undyingdominion.game.Element;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Skill;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.Campaign.Objective;
import com.undyingdominion.story.Campaign.Spawn;
import com.undyingdominion.story.Campaign.Trigger;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChapterRunTest {

    private static Campaign campaign;

    @BeforeAll
    static void load() throws IOException, URISyntaxException {
        campaign = Campaign.load(folder());
    }

    static Path folder() throws URISyntaxException {
        return Path.of(ChapterRunTest.class.getResource("/campaigns/trial/campaign.json").toURI()).getParent();
    }

    private static GameEngine engineFor(Chapter chapter) throws IOException {
        return new GameEngine(campaign.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
    }

    @Test
    void loadsChaptersAndRegistersTheirCreatures() {
        assertEquals("A Trial Campaign", campaign.title());
        assertEquals(2, campaign.chapters().size());
        UnitType warden = UnitType.valueOf("TEST_WARDEN");
        assertTrue(warden.boss);
        assertEquals(5, warden.level);
        assertTrue(UnitType.valueOf("TEST_SAPLING").stationary);
    }

    @Test
    void placesTheChaptersCreaturesAndRaisesNecromancersInTheStartArea() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        new ChapterRun(yard, engine, new Random(2));
        engine.submit(new Command.Join(engine.allocatePlayerId(), "Vesper"));
        engine.tick();

        assertEquals(6, engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).count());
        Position necromancer = engine.getUnit(engine.getPlayer(1).getNecromancerId()).getPosition();
        assertTrue(necromancer.x() <= 3 && necromancer.y() <= 3, "rose at " + necromancer);
    }

    @Test
    void aCampaignWithoutStartStateIsUnchanged() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = new GameEngine(campaign.loadMap(yard), StoryDirector.rulesFor(yard), new Random(2));
        new ChapterRun(yard, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.submit(new Command.Restore(id, 3, 700, 5, 0, List.of(UnitType.SKELETON_WARRIOR), List.of()));
        int fresh = engine.allocatePlayerId();
        engine.submit(new Command.Join(fresh, "Rook"));
        engine.tick();

        assertEquals(1, engine.getRules().startLevel());
        assertEquals(3, engine.getPlayer(id).getLevel(), "carried at its own level");
        assertEquals(700, engine.getPlayer(id).getXp());
        assertEquals(1, engine.getPlayer(fresh).getLevel());
        assertEquals(0, engine.getPlayer(fresh).getXp());
        assertEquals(90 + engine.getRules().soulRegenPerSecond(), engine.getPlayer(fresh).getSoul(), "the chapter's soul and a tick's regen");
        assertEquals(List.of("SKELETON_MAGE", "bone-armor", "corpse-throw", "slow-curse"), engine.lockedFor(engine.getPlayer(fresh)),
                "every summon and skill as before, and the Skeleton Mage, Bone Armor and Corpse Throw wait to be taught");
    }

    @Test
    void triggersFireOnceAndTheBossWinsTheChapter() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        ChapterRun run = new ChapterRun(yard, engine, new Random(2));

        engine.getUnits().stream().filter(u -> u.getType().name().equals("TEST_RAT")).toList()
                .forEach(u -> u.takeDamage(1000, 9));
        for (int i = 0; i < 12; i++) {
            engine.tick();
            run.update();
        }
        assertEquals(List.of("The rats are gone."), run.takeLines());
        assertEquals(1, engine.getUnits().stream().filter(u -> u.getType().name().equals("TEST_RAT")).count(),
                "the trigger brought one more rat, and only once");

        Unit warden = engine.getUnits().stream().filter(u -> u.getType().name().equals("TEST_WARDEN")).findFirst().orElseThrow();
        warden.takeDamage(150, 9);
        engine.tick();
        run.update();
        assertEquals(List.of("The warden staggers."), run.takeLines());
        assertEquals(ChapterRun.Outcome.PLAYING, run.outcome());

        warden.takeDamage(1000, 9);
        engine.tick();
        assertEquals(ChapterRun.Outcome.WON, run.update());
    }

    @Test
    void aClearedTriggerWaitsForItsCreatureToAppear() throws IOException {
        Chapter hall = campaign.chapters().get(1);
        Chapter waiting = new Chapter("w", "W", "", hall.mapFile(), hall.startArea(), 80, List.of(),
                new Campaign.Objective(Campaign.Objective.Kind.SURVIVE, "Hold", null, 0, 60), List.of(),
                List.of(new Campaign.Trigger(Campaign.Trigger.When.TYPE_CLEARED, 0, "TEST_WARDEN", 0, List.of(),
                        List.of("The warden is dead."))), List.of(), 0);
        GameEngine engine = engineFor(hall);
        ChapterRun run = new ChapterRun(waiting, engine, new Random(2));
        for (int i = 0; i < 30; i++) {
            engine.tick();
            run.update();
        }
        assertTrue(run.takeLines().isEmpty(), "no warden has appeared, so none has died");
    }

    @Test
    void stationaryCreaturesNeverMove() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        new ChapterRun(yard, engine, new Random(2));
        Unit sapling = engine.getUnits().stream().filter(u -> u.getType().stationary).findFirst().orElseThrow();
        engine.spawn(UnitType.SKELETON_WARRIOR, 1, new Position(12, 7));

        for (int i = 0; i < 100; i++) engine.tick();

        assertEquals(new Position(15, 7), sapling.getPosition());
    }

    @Test
    void survivingLongEnoughWinsAndRunningOutOfTimeLoses() throws IOException {
        Chapter hall = campaign.chapters().get(1);
        GameEngine engine = engineFor(hall);
        ChapterRun run = new ChapterRun(hall, engine, new Random(2));
        for (int i = 0; i < 29; i++) {
            engine.tick();
            assertEquals(ChapterRun.Outcome.PLAYING, run.update());
        }
        engine.tick();
        assertEquals(ChapterRun.Outcome.WON, run.update());

        Chapter timed = new Chapter("timed", "Timed", "", hall.mapFile(), hall.startArea(), 80, List.of(),
                new Campaign.Objective(Campaign.Objective.Kind.SURVIVE, "Hold", null, 0, 60), List.of(), List.of(),
                List.of(), 1);
        GameEngine second = engineFor(hall);
        ChapterRun lost = new ChapterRun(timed, second, new Random(2));
        for (int i = 0; i < 10; i++) second.tick();
        assertEquals(ChapterRun.Outcome.LOST, lost.update());
    }

    @Test
    void aCreaturePlacedInsideAWallIsRejectedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("maps"));
        Files.copy(folder().resolve("maps/yard.properties"), dir.resolve("maps/yard.properties"));
        Files.writeString(dir.resolve("campaign.json"), """
                {"title": "Broken", "chapters": [{"id": "x", "title": "X", "map": "maps/yard.properties",
                  "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"},
                  "spawns": [{"unit": "WOLF", "at": [[9, 0]]}]}]}
                """);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(dir));
        assertTrue(e.getMessage().contains("unwalkable"));
    }

    @Test
    void aHordeChapterPathsUnderTheNodeBudget(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("maps"));
        Files.copy(folder().resolve("maps/yard.properties"), dir.resolve("maps/yard.properties"));
        Files.writeString(dir.resolve("campaign.json"), """
                {"title": "Horde", "chapters": [
                  {"id": "siege", "title": "S", "map": "maps/yard.properties", "horde": true,
                   "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}},
                  {"id": "after", "title": "A", "map": "maps/yard.properties",
                   "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}}]}
                """);
        Campaign horde = Campaign.load(dir);

        GameRules siege = StoryDirector.rulesFor(horde.chapters().get(0));
        assertEquals(60_000, siege.pathNodesPerTick());
        assertEquals(300, siege.detourSearchLimit());
        GameRules after = StoryDirector.rulesFor(horde.chapters().get(1));
        assertEquals(0, after.pathNodesPerTick(), "a chapter without horde searches as today");
        assertEquals(4000, after.detourSearchLimit());
    }

    @Test
    void theLastFewCreaturesOfAClearingChapterAreShownAndNoSooner() throws IOException {
        Chapter clearing = clearing(List.of());
        GameEngine engine = engineFor(clearing);
        ChapterRun run = new ChapterRun(clearing, engine, new Random(2));
        engine.tick();
        run.update();
        List<Unit> rats = engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).toList();
        assertEquals(8, rats.size());
        assertTrue(run.stragglers().isEmpty(), "eight left: still a hunt");

        rats.subList(0, 3).forEach(u -> u.takeDamage(1000, 9));
        engine.tick();
        run.update();

        List<Position> expected = rats.subList(3, 8).stream().map(Unit::getPosition).sorted(BY_TILE).toList();
        assertEquals(expected, run.stragglers().stream().sorted(BY_TILE).toList(), "five left: shown where they are");
    }

    @Test
    void stragglersStayHiddenWhileTimedWavesAreStillToCome() throws IOException {
        Trigger wave = new Trigger(Trigger.When.AT_SECOND, 60, null, 0,
                List.of(new Spawn("TEST_RAT", 2, new int[] {11, 1, 18, 10}, List.of())), List.of());
        Chapter clearing = clearing(List.of(wave));
        GameEngine engine = engineFor(clearing);
        ChapterRun run = new ChapterRun(clearing, engine, new Random(2));
        engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).limit(4).forEach(u -> u.takeDamage(1000, 9));
        engine.tick();
        run.update();

        assertTrue(run.stragglers().isEmpty(), "four left, but a wave is still coming");
    }

    @Test
    void onlyAClearingChapterShowsStragglers() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        ChapterRun run = new ChapterRun(yard, engine, new Random(2));
        engine.tick();
        run.update();

        assertTrue(engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).count() <= 6);
        assertTrue(run.stragglers().isEmpty(), "a boss chapter is about the boss, not the stragglers");
    }

    @Test
    void aBossRaisedIntoALegionDoesNotKeepTheChapterFromBeingWon() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        ChapterRun run = new ChapterRun(yard, engine, new Random(2));
        engine.submit(new Command.Join(engine.allocatePlayerId(), "Vesper"));
        engine.tick();
        run.update();

        // The player raises a warden of their own, as raising the fallen boss would give them.
        engine.spawn(UnitType.valueOf("TEST_WARDEN"), 1, new Position(2, 5));
        engine.getUnits().stream()
                .filter(u -> u.getType().name().equals("TEST_WARDEN") && u.getOwnerId() == Unit.NEUTRAL)
                .forEach(u -> u.takeDamage(10_000, 1));
        for (int i = 0; i < 3; i++) {
            engine.tick();
            run.update();
        }

        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "only the enemy's boss counts");
    }

    // ------------------------------------------------------------------ elements (docs/design/elements.md §6)

    static Path elementsFolder() throws URISyntaxException {
        return Path.of(ChapterRunTest.class.getResource("/campaigns/elements/campaign.json").toURI()).getParent();
    }

    @Test
    void creaturesLoadTheirElements() throws Exception {
        Campaign.load(elementsFolder());

        UnitType sprite = UnitType.valueOf("EMBER_SPRITE");
        assertEquals(Element.FIRE, sprite.element);
        assertEquals(Set.of(Element.FIRE), sprite.immune);
        assertEquals(Set.of(), sprite.resist);
        assertEquals(0, sprite.percentTaken(Element.FIRE));
        assertEquals(100, sprite.percentTaken(Element.PHYSICAL));
        assertFalse(sprite.isRaisable());

        UnitType warden = UnitType.valueOf("TIDE_WARDEN");
        assertEquals(Element.ICE, warden.element);
        assertEquals(Set.of(Element.PHYSICAL), warden.resist);
        assertEquals(50, warden.percentTaken(Element.PHYSICAL));

        UnitType rat = UnitType.valueOf("TEST_RAT");
        assertEquals(Element.PHYSICAL, rat.element, "a creature that names no element is physical");
        assertEquals(Set.of(), rat.immune);
        assertEquals(Set.of(), rat.resist);
    }

    @Test
    void aBadElementIsRefusedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertRefusedCreature(dir, "\"element\": \"MAGMA\"", "campaign.json: creature BAD_MOTE: unknown element MAGMA");
        assertRefusedCreature(dir, "\"immune\": [\"FIRE\", \"STEAM\"]", "campaign.json: creature BAD_MOTE: unknown element STEAM");
        assertRefusedCreature(dir, "\"immune\": [\"FIRE\"], \"resist\": [\"ICE\", \"FIRE\"]",
                "campaign.json: creature BAD_MOTE: FIRE is both immune and resisted");
    }

    @Test
    void aStructureThatOmitsDamageLoadsStrikingNothing(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        for (String kind : List.of("GATE", "BARRIER")) {
            Path folder = dir.resolve(kind);
            Files.createDirectories(folder.resolve("maps"));
            Files.copy(folder().resolve("maps/yard.properties"), folder.resolve("maps/yard.properties"));
            Files.writeString(folder.resolve("campaign.json"), """
                    {"title": "Quiet", "creatures": {"QUIET_%s": {"label": "Quiet Wall", "hp": 10, "structure": "%s"}},
                     "chapters": [{"id": "x", "title": "X", "map": "maps/yard.properties",
                      "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}}]}
                    """.formatted(kind, kind));
            Campaign.load(folder);
            assertEquals(0, UnitType.valueOf("QUIET_" + kind).damage, kind + " with no damage strikes for 0");
        }
    }

    /** Review of #85, item 2: a structure that can never be seen would block tiles and sight unseen. */
    @Test
    void aStealthedStructureIsRefusedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertRefusedCreature(dir, "\"structure\": \"GATE\", \"stealthed\": true",
                "campaign.json: creature BAD_MOTE: a structure can't be stealthed");
    }

    private static void assertRefusedCreature(Path dir, String fields, String message) throws Exception {
        Files.createDirectories(dir.resolve("maps"));
        Files.copy(folder().resolve("maps/yard.properties"), dir.resolve("maps/yard.properties"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(dir.resolve("campaign.json"), """
                {"title": "Broken", "creatures": {"BAD_MOTE": {"label": "Bad Mote", "hp": 10, %s}},
                 "chapters": [{"id": "x", "title": "X", "map": "maps/yard.properties",
                  "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}}]}
                """.formatted(fields));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(dir));
        assertEquals(message, e.getMessage());
    }

    // ------------------------------------------------------------------ creature skills (docs/design/creature-skills.md §6)

    static Path skillsFolder() throws URISyntaxException {
        return Path.of(ChapterRunTest.class.getResource("/campaigns/skills/campaign.json").toURI()).getParent();
    }

    @Test
    void creatureSkillsLoad() throws Exception {
        Campaign.load(skillsFolder());

        UnitType tortoise = UnitType.valueOf("SHELL_TORTOISE");
        assertTrue(tortoise.controlImmune);
        assertEquals(List.of("shell", "tail-sweep", "bite"), tortoise.skills.stream().map(s -> s.ability().id()).toList(),
                "in file order");

        Skill shell = tortoise.skills.get(0);
        assertEquals(Skill.When.HP_BELOW, shell.when());
        assertEquals(50, shell.percent());
        assertTrue(shell.once(), "HP_BELOW is always once");
        assertEquals(Ability.Target.SELF, shell.ability().target());
        assertEquals(List.of(new Effect.Apply(Status.WARD, 100, 100, 0, null),
                        new Effect.Apply(Status.ROOTED, 0, 100, 0, Ability.Affects.CASTER)),
                shell.ability().effects());

        Skill sweep = tortoise.skills.get(1);
        assertEquals(Skill.When.READY, sweep.when(), "READY unless it says otherwise");
        assertFalse(sweep.once());
        assertEquals(120, sweep.ability().cooldownTicks());
        assertEquals(2, sweep.ability().radius());
        assertEquals(Ability.Affects.ENEMIES, sweep.ability().affects());
        assertEquals(0, sweep.ability().cost(), "a creature pays nothing");

        Skill bite = tortoise.skills.get(2);
        assertEquals(1, bite.ability().range());
        assertEquals(List.of(), bite.prefer());

        assertEquals(List.of(), UnitType.valueOf("MARSH_IMP").skills, "a creature with none has none");
        assertFalse(UnitType.valueOf("MARSH_IMP").controlImmune);
    }

    @Test
    void aBadSkillIsRefusedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertRefusedCreature(dir, """
                "skills": [{"id": "gnaw", "label": "Gnaw", "target": "ENEMY", "cooldown": 3, "range": 1,
                            "effects": [{"kind": "damage", "amount": 5}]},
                           {"id": "feast", "label": "Feast", "target": "CORPSE", "cooldown": 3,
                            "effects": [{"kind": "heal", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[1]: target CORPSE is the necromancer's only");
        assertRefusedCreature(dir, """
                "skills": [{"id": "pick", "label": "Pick", "target": "SELECTION", "cooldown": 3,
                            "effects": [{"kind": "heal", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0]: target SELECTION is the necromancer's only");
        assertRefusedCreature(dir, """
                "skills": [{"id": "flee", "label": "Flee", "target": "SELF", "cooldown": 0, "use": {"when": "HP_BELOW"},
                            "effects": [{"kind": "heal", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].use: HP_BELOW needs a percent from 1 to 99");
        assertRefusedCreature(dir, """
                "skills": [{"id": "flee", "label": "Flee", "target": "SELF", "cooldown": 0,
                            "use": {"when": "HP_BELOW", "percent": 100},
                            "effects": [{"kind": "heal", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].use: HP_BELOW needs a percent from 1 to 99");
        assertRefusedCreature(dir, """
                "skills": [{"id": "hunt", "label": "Hunt", "target": "ENEMY", "cooldown": 3, "range": 4,
                            "use": {"prefer": ["SKELETON_MAGE", "BONE_DRAGON"]},
                            "effects": [{"kind": "damage", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].use.prefer: unknown unit BONE_DRAGON");
        assertRefusedCreature(dir, """
                "skills": [{"id": "hex", "label": "Hex", "target": "ENEMY", "cooldown": 3, "range": 4,
                            "effects": [{"kind": "damage", "amount": 5}, {"kind": "status", "status": "SEAL", "seconds": 2}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].effects[1]: unknown status SEAL");
        assertRefusedCreature(dir, """
                "skills": [{"id": "hex", "label": "Hex", "target": "ENEMY", "range": 4,
                            "effects": [{"kind": "damage", "amount": 5}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0]: missing cooldown");
        assertRefusedCreature(dir, """
                "skills": [{"id": "ring", "label": "Ring", "target": "SELF", "cooldown": 0,
                            "effects": [{"kind": "shield", "amount": 50, "seconds": 10, "breaks": "SHADOW"}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].effects[0]: unknown element SHADOW");
        assertRefusedCreature(dir, """
                "skills": [{"id": "wail", "label": "Wail", "target": "SELF", "cooldown": 5,
                            "effects": [{"kind": "scatterCorpses", "radius": -1}]}]""",
                "campaign.json: creature BAD_MOTE.skills[0].effects[0]: radius must be 0 or more");
    }

    @Test
    void aSkillMaySummonACreatureDeclaredAfterIt(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("maps"));
        Files.copy(folder().resolve("maps/yard.properties"), dir.resolve("maps/yard.properties"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(dir.resolve("campaign.json"), """
                {"title": "Brood", "creatures": {
                  "ANT_QUEEN": {"label": "Ant Queen", "hp": 400, "skills": [
                    {"id": "brood", "label": "Brood", "target": "SELF", "cooldown": 20,
                     "use": {"prefer": ["ANT_DRONE"]},
                     "effects": [{"kind": "summon", "unit": "ANT_DRONE", "count": 2}]}]},
                  "ANT_DRONE": {"label": "Ant Drone", "hp": 20}},
                 "chapters": [{"id": "x", "title": "X", "map": "maps/yard.properties",
                  "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}}]}
                """);

        Campaign.load(dir);

        Effect.Summon brood = (Effect.Summon) UnitType.valueOf("ANT_QUEEN").skills.get(0).ability().effects().get(0);
        assertEquals("ANT_DRONE", brood.unit().name());
    }

    @Test
    void aCreatureThatLeavesNoCorpseCannotBeRaisedCollectedOrExploded() throws Exception {
        Campaign elements = Campaign.load(elementsFolder());
        Chapter embers = elements.chapters().get(0);
        GameEngine engine = new GameEngine(elements.loadMap(embers), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(embers, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        Player vesper = engine.getPlayer(id);
        vesper.setSoul(200);
        assertTrue(engine.getRules().corpses());

        Unit sprite = only(engine, "EMBER_SPRITE");
        Unit warden = only(engine, "TIDE_WARDEN");
        sprite.takeDamage(10_000, id);
        warden.takeDamage(10_000, id);
        engine.tick();

        assertFalse(sprite.isAlive());
        assertTrue(engine.getCorpses().stream().noneMatch(c -> c.type() == sprite.getType()), "the sprite leaves nothing");
        assertEquals(1, engine.getCorpses().stream().filter(c -> c.type() == warden.getType()).count(),
                "a creature that can be raised leaves a corpse, as before");

        // Raise, collect and explode each name a corpse on the field, and the sprite left none to name.
        assertEquals(List.of(), vesper.ossuary());
    }

    private static Unit only(GameEngine engine, String type) {
        List<Unit> found = engine.getUnits().stream().filter(u -> u.getType().name().equals(type)).toList();
        assertEquals(1, found.size(), type);
        return found.get(0);
    }

    // ------------------------------------------------------------------ the goal as numbers (controls.md §9.4)

    @Test
    void aClearingGoalCountsTheSlainAndGrowsWhenAWaveLands() throws IOException {
        Trigger wave = new Trigger(Trigger.When.AT_SECOND, 1, null, 0,
                List.of(new Spawn("TEST_RAT", 2, new int[] {11, 1, 18, 10}, List.of())), List.of());
        Chapter clearing = clearing(List.of(wave));
        GameEngine engine = engineFor(clearing);
        ChapterRun run = new ChapterRun(clearing, engine, new Random(2));
        assertEquals(new ChapterRun.Goal(Objective.Kind.CLEAR_ALL, 0, 8), run.goal());

        engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).limit(3).forEach(u -> u.takeDamage(1000, 9));
        engine.tick();
        run.update();
        assertEquals(new ChapterRun.Goal(Objective.Kind.CLEAR_ALL, 3, 8), run.goal(), "three slain of eight");

        for (int i = 0; i < 10; i++) {
            engine.tick();
            run.update();
        }
        assertEquals(new ChapterRun.Goal(Objective.Kind.CLEAR_ALL, 3, 10), run.goal(), "the wave's two rats join the count");
    }

    @Test
    void aKillCountGoalStopsAtItsCount() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        Chapter cull = new Chapter("cull", "The Cull", "A test", yard.mapFile(), yard.startArea(), 90, List.of(),
                new Objective(Objective.Kind.KILL_COUNT, "Slay two rats", null, 2, 0),
                List.of(new Spawn("TEST_RAT", 5, new int[] {11, 1, 18, 10}, List.of())), List.of(), List.of(), 0);
        GameEngine engine = engineFor(cull);
        ChapterRun run = new ChapterRun(cull, engine, new Random(2));
        assertEquals(new ChapterRun.Goal(Objective.Kind.KILL_COUNT, 0, 2), run.goal());

        engine.getUnits().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).limit(3).forEach(u -> u.takeDamage(1000, 9));
        engine.tick();
        run.update();
        assertEquals(new ChapterRun.Goal(Objective.Kind.KILL_COUNT, 2, 2), run.goal(), "three slain, but the goal is two");
    }

    @Test
    void aBossGoalIsNoneOfOneUntilTheBossIsSlain() throws IOException {
        Chapter yard = campaign.chapters().get(0);
        GameEngine engine = engineFor(yard);
        ChapterRun run = new ChapterRun(yard, engine, new Random(2));
        engine.tick();
        run.update();
        assertEquals(new ChapterRun.Goal(Objective.Kind.KILL_BOSS, 0, 1), run.goal());

        engine.getUnits().stream().filter(u -> u.getType().name().equals("TEST_WARDEN")).forEach(u -> u.takeDamage(10_000, 9));
        engine.tick();
        run.update();
        assertEquals(new ChapterRun.Goal(Objective.Kind.KILL_BOSS, 1, 1), run.goal());
    }

    @Test
    void aSurvivalGoalCountsTheSecondsHeld() throws IOException {
        Chapter hall = campaign.chapters().get(1);
        GameEngine engine = engineFor(hall);
        ChapterRun run = new ChapterRun(hall, engine, new Random(2));
        assertEquals(new ChapterRun.Goal(Objective.Kind.SURVIVE, 0, 3), run.goal());
        for (int i = 0; i < 10; i++) {
            engine.tick();
            run.update();
        }
        assertEquals(new ChapterRun.Goal(Objective.Kind.SURVIVE, 1, 3), run.goal(), "one second held of three");
        for (int i = 0; i < 40; i++) engine.tick();
        assertEquals(new ChapterRun.Goal(Objective.Kind.SURVIVE, 3, 3), run.goal(), "never more than the goal");
    }

    @Test
    void theClockIsCountedOnlyWhenTheChapterHasATimeLimit() throws IOException {
        Chapter hall = campaign.chapters().get(1);
        GameEngine engine = engineFor(hall);
        ChapterRun untimed = new ChapterRun(hall, engine, new Random(2));
        assertEquals(java.util.OptionalInt.empty(), untimed.timeLeft());

        Chapter timed = new Chapter("timed", "Timed", "", hall.mapFile(), hall.startArea(), 80, List.of(),
                new Objective(Objective.Kind.SURVIVE, "Hold", null, 0, 600), List.of(), List.of(), List.of(), 90);
        GameEngine second = engineFor(hall);
        ChapterRun run = new ChapterRun(timed, second, new Random(2));
        assertEquals(java.util.OptionalInt.of(90), run.timeLeft());
        for (int i = 0; i < 25; i++) second.tick();
        assertEquals(java.util.OptionalInt.of(88), run.timeLeft(), "two whole seconds gone");
    }

    @Test
    void theStoryStatusCarriesTheGoalAndTheClockOnlyWithATimeLimit() throws IOException {
        Chapter hall = campaign.chapters().get(1);
        Chapter timed = new Chapter("timed", "Timed", "", hall.mapFile(), hall.startArea(), 80, List.of(),
                new Objective(Objective.Kind.SURVIVE, "Hold", null, 0, 600), List.of(), List.of(), List.of(), 90);
        org.json.JSONObject story = StoryDirector.putGoal(new org.json.JSONObject(),
                new ChapterRun(timed, engineFor(hall), new Random(2)));
        org.json.JSONObject goal = story.getJSONObject("goal");
        assertEquals("SURVIVE", goal.getString("kind"));
        assertEquals(0, goal.getInt("done"));
        assertEquals(600, goal.getInt("of"));
        assertEquals(90, story.getInt("timeLeft"));
        assertEquals(90, story.getInt("timeLimit"));

        org.json.JSONObject untimed = StoryDirector.putGoal(new org.json.JSONObject(),
                new ChapterRun(hall, engineFor(hall), new Random(2)));
        assertTrue(untimed.has("goal"));
        assertTrue(!untimed.has("timeLeft") && !untimed.has("timeLimit"), "no limit, no clock");
    }

    // ------------------------------------------------------------------ pickups (docs/design/pickups-records-curse.md §3)

    static Path dunesFolder() throws URISyntaxException {
        return Path.of(ChapterRunTest.class.getResource("/campaigns/dunes/campaign.json").toURI()).getParent();
    }

    private static final String BERRY = "The Dusk Berry restores 40 soul energy.";

    @Test
    void aCommanderTakesAPickup() throws Exception {
        Chapter dunes = Campaign.load(dunesFolder()).chapters().get(0);
        GameEngine engine = new GameEngine(Campaign.load(dunesFolder()).loadMap(dunes), StoryDirector.rulesFor(dunes), new Random(2));
        ChapterRun run = new ChapterRun(dunes, engine, new Random(2));
        Player vesper = joinVesper(engine, run);

        // A skeleton standing on a berry leaves it.
        Unit skeleton = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(14, 8));
        engine.tick();
        int soul = vesper.getSoul();
        run.update();
        assertEquals(soul, vesper.getSoul(), "a skeleton takes nothing");
        assertFalse(vesper.takeNotices().contains(BERRY));
        skeleton.takeDamage(10_000, Unit.NEUTRAL);

        walkOnto(engine, run, vesper, 5, 2);
        vesper.setSoul(20);
        run.update();
        assertEquals(60, vesper.getSoul(), "the berry's soul");
        assertEquals(1, vesper.takeNotices().stream().filter(BERRY::equals).count());
        for (int i = 0; i < 5; i++) {
            engine.tick();
            run.update();
        }
        assertFalse(vesper.takeNotices().contains(BERRY), "taken once: standing on its tile takes nothing more");

        vesper.setSoul(vesper.soulMax() - 10);
        walkOnto(engine, run, vesper, 7, 6);
        run.update();
        assertEquals(vesper.soulMax(), vesper.getSoul(), "capped at the pool");
        assertTrue(vesper.takeNotices().contains(BERRY), "the notice names what the berry gives, not what fitted");

        // Life, and both at once, on the yard with test pickups.
        Chapter yard = campaign.chapters().get(0);
        Chapter salves = withPickups(yard, List.of(
                new Campaign.Pickup("TEST_SALVE", "Test Salve", 0, 30, List.of(new int[] {5, 2})),
                new Campaign.Pickup("TEST_TONIC", "Test Tonic", 15, 500, List.of(new int[] {6, 4}))));
        GameEngine second = new GameEngine(campaign.loadMap(salves), StoryDirector.rulesFor(salves), new Random(2));
        ChapterRun salveRun = new ChapterRun(salves, second, new Random(2));
        Player rook = joinVesper(second, salveRun);
        Unit commander = second.getUnit(rook.getNecromancerId());
        commander.takeDamage(50, Unit.NEUTRAL);
        walkOnto(second, salveRun, rook, 5, 2);
        int hp = commander.getHp();
        soul = rook.getSoul();
        salveRun.update();
        assertEquals(hp + 30, commander.getHp());
        assertEquals(soul, rook.getSoul(), "a salve restores no soul");
        assertTrue(rook.takeNotices().contains("The Test Salve restores 30 life."));

        walkOnto(second, salveRun, rook, 6, 4);
        rook.setSoul(20);
        soul = rook.getSoul();
        salveRun.update();
        assertEquals(commander.getType().maxHp, commander.getHp(), "healed up to full, never past it");
        assertEquals(soul + 15, rook.getSoul());
        assertTrue(rook.takeNotices().contains("The Test Tonic restores 15 soul energy and 500 life."));
    }

    @Test
    void theFirstPickupFiresItsTrigger() throws Exception {
        Campaign dunesCampaign = Campaign.load(dunesFolder());
        Chapter dunes = dunesCampaign.chapters().get(0);
        GameEngine engine = new GameEngine(dunesCampaign.loadMap(dunes), StoryDirector.rulesFor(dunes), new Random(2));
        ChapterRun run = new ChapterRun(dunes, engine, new Random(2));
        Player vesper = joinVesper(engine, run);
        assertTrue(engine.isLocked(vesper, "SKELETON_MAGE"));
        assertTrue(run.takeLines().isEmpty());

        walkOnto(engine, run, vesper, 5, 2);
        run.update();
        engine.tick();
        run.update();
        assertEquals(List.of(BERRY, "You learned Skeleton Mage."), vesper.takeNotices(), "the berry, then what it taught");
        assertFalse(engine.isLocked(vesper, "SKELETON_MAGE"));
        assertEquals(List.of("Something in the fruit wakes a colder art."), run.takeLines());

        walkOnto(engine, run, vesper, 7, 6);
        run.update();
        engine.tick();
        run.update();
        assertEquals(List.of(BERRY), vesper.takeNotices(), "the second berry teaches nothing more");
        assertTrue(run.takeLines().isEmpty(), "the trigger fired once");
    }

    @Test
    void aRestartedChapterHasItsPickupsBack() throws Exception {
        Campaign dunesCampaign = Campaign.load(dunesFolder());
        Chapter dunes = dunesCampaign.chapters().get(0);
        GameEngine lost = new GameEngine(dunesCampaign.loadMap(dunes), StoryDirector.rulesFor(dunes), new Random(2));
        ChapterRun first = new ChapterRun(dunes, lost, new Random(2));
        Player vesper = joinVesper(lost, first);
        walkOnto(lost, first, vesper, 5, 2);
        first.update();
        assertTrue(vesper.takeNotices().contains(BERRY));

        GameEngine again = new GameEngine(dunesCampaign.loadMap(dunes), StoryDirector.rulesFor(dunes), new Random(2));
        ChapterRun second = new ChapterRun(dunes, again, new Random(2));
        Player rook = joinVesper(again, second);
        assertTrue(again.isLocked(rook, "SKELETON_MAGE"), "a new world, untaught");
        walkOnto(again, second, rook, 5, 2);
        rook.setSoul(20);
        second.update();
        assertEquals(60, rook.getSoul(), "the same berry, there again");
        assertTrue(rook.takeNotices().contains(BERRY));
        assertEquals(List.of("Something in the fruit wakes a colder art."), second.takeLines(), "and it teaches again");
    }

    @Test
    void badPickupsAreRefusedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertRefusedDunes(dir, "dunes: pickup 0: needs an id", p -> p.remove("id"));
        assertRefusedDunes(dir, "dunes: pickup 0: needs a label", p -> p.remove("label"));
        assertRefusedDunes(dir, "dunes: pickup 0: needs at least one tile in at", p -> p.remove("at"));
        assertRefusedDunes(dir, "dunes: pickup 0: needs at least one tile in at", p -> p.put("at", new org.json.JSONArray()));
        assertRefusedDunes(dir, "dunes: pickup 0: needs soul or heal", p -> p.remove("soul"));
        assertRefusedDunes(dir, "dunes: pickup 0: soul must be 0 or more", p -> p.put("soul", -5));
        assertRefusedDunes(dir, "dunes: pickup 0: heal must be 0 or more", p -> p.put("heal", -5));
        assertRefusedDunes(dir, "dunes: pickup 0: id must be UPPER_SNAKE", p -> p.put("id", "dusk-berry"));
        assertRefusedDunes(dir, "dunes: pickup 0: each tile in at must be [x, y]",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[3]")));
        assertRefusedDunes(dir, "dunes: pickup 0: each tile in at must be [x, y]",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[3, 4, 5]")));
        assertRefusedDunes(dir, "dunes: pickup 0: each tile in at must be [x, y]", p -> p.getJSONArray("at").put(7));
        assertRefusedDunes(dir, "dunes: pickup 0: each tile in at must be [x, y]",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[\"a\", 4]")));
        assertRefusedDunes(dir, "dunes: pickup DUSK_BERRY at 10,2: not walkable",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[10, 2]")));
        assertRefusedDunes(dir, "dunes: pickup DUSK_BERRY at 30,2: not walkable",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[30, 2]")));
        assertRefusedDunes(dir, "dunes: pickup DUSK_BERRY at 7,6: another pickup is there",
                p -> p.getJSONArray("at").put(new org.json.JSONArray("[7, 6]")));
        assertRefusedDunesChapter(dir, "dunes: trigger 0: no pickup UNKNOWN_PICKUP",
                c -> c.getJSONArray("triggers").getJSONObject(0).put("pickup", "UNKNOWN_PICKUP"));
        assertRefusedDunesChapter(dir, "dunes: trigger 0: PICKUP needs a pickup",
                c -> c.getJSONArray("triggers").getJSONObject(0).remove("pickup"));
    }

    private static void assertRefusedDunes(Path dir, String message,
                                           java.util.function.Consumer<org.json.JSONObject> breakPickup) throws Exception {
        assertRefusedDunesChapter(dir, message, c -> breakPickup.accept(c.getJSONArray("pickups").getJSONObject(0)));
    }

    private static void assertRefusedDunesChapter(Path dir, String message,
                                                  java.util.function.Consumer<org.json.JSONObject> breakChapter) throws Exception {
        Path copy = Files.createTempDirectory(dir, "dunes");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(dunesFolder().resolve("maps/dunes.properties"), copy.resolve("maps/dunes.properties"));
        org.json.JSONObject json = new org.json.JSONObject(Files.readString(dunesFolder().resolve("campaign.json")));
        breakChapter.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(copy));
        assertEquals(message, e.getMessage());
    }

    // ------------------------------------------------------------------ flyers (docs/design/structures-and-flight.md §6)

    static Path keepFolder() throws URISyntaxException {
        return Path.of(ChapterRunTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent();
    }

    @Test
    void theKeepPlacesAFlyerOverTheAbyss() throws Exception {
        Campaign keep = Campaign.load(keepFolder());
        Chapter chapter = keep.chapters().get(0);
        assertEquals(com.undyingdominion.world.Movement.FLIES, UnitType.valueOf("SKY_WATCHER").movement);
        assertEquals(com.undyingdominion.world.Movement.GROUND, UnitType.valueOf("KEEP_HOUND").movement);
        GameEngine engine = new GameEngine(keep.loadMap(chapter), StoryDirector.rulesFor(chapter), new Random(2));
        new ChapterRun(chapter, engine, new Random(2));

        Set<Position> watchers = new java.util.HashSet<>();
        for (Unit unit : engine.getUnits()) {
            if (unit.getType().name().equals("SKY_WATCHER")) watchers.add(unit.getPosition());
        }
        assertEquals(Set.of(new Position(5, 17), new Position(16, 17)), watchers, "one over ground, one over the abyss");
    }

    @Test
    void aBadStructureOrFlyerIsRefusedWhenLoading(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertRefusedCreature(dir, "\"movement\": \"SWIMS\"", "campaign.json: creature BAD_MOTE: unknown movement SWIMS");
        assertRefusedCreature(dir, "\"movement\": \"flies\"", "campaign.json: creature BAD_MOTE: unknown movement flies");
        assertRefusedCreature(dir, "\"damage\": 0, \"structure\": \"TOWER\"",
                "campaign.json: creature BAD_MOTE: unknown structure TOWER");
        assertRefusedCreature(dir, "\"damage\": 4, \"structure\": \"GATE\"",
                "campaign.json: creature BAD_MOTE: a structure doesn't strike");
        assertRefusedCreature(dir, "\"damage\": 1, \"structure\": \"BARRIER\"",
                "campaign.json: creature BAD_MOTE: a structure doesn't strike");
        assertRefusedCreature(dir, "\"damage\": -3, \"structure\": \"GATE\"",
                "campaign.json: creature BAD_MOTE: a structure doesn't strike");
        assertRefusedCreature(dir, "\"descend\": 8", "campaign.json: creature BAD_MOTE: descend is for climbers");
        assertRefusedCreature(dir, "\"movement\": \"FLIES\", \"descend\": 0",
                "campaign.json: creature BAD_MOTE: descend is for climbers");
        assertRefusedCreature(dir, "\"movement\": \"CLIMBS\", \"descend\": -1",
                "campaign.json: creature BAD_MOTE: descend must be 0 or more");
        assertRefusedCreature(dir, "\"blocksSight\": false",
                "campaign.json: creature BAD_MOTE: blocksSight is for structures");
        assertRefusedKeep(dir, "keep: KEEP_GATE placed on an unwalkable tile 8,3",
                c -> c.getJSONArray("spawns").getJSONObject(2).put("at", new org.json.JSONArray("[[8, 3]]")));
        assertRefusedKeep(dir, "keep: KEEP_HOUND placed on an unwalkable tile 16,17",
                c -> c.getJSONArray("spawns").getJSONObject(1).put("at", new org.json.JSONArray("[[16, 17]]")));
        assertRefusedKeep(dir, "keep: SKY_WATCHER placed on an unwalkable tile 40,3",
                c -> c.getJSONArray("spawns").getJSONObject(0).put("at", new org.json.JSONArray("[[40, 3]]")));
    }

    @Test
    void aClimbersDescendLoads() throws Exception {
        Campaign.load(keepFolder());
        assertEquals(8, UnitType.valueOf("KEEP_WALL_ARCHER").descendRange, "descend 8");
        assertEquals(0, UnitType.valueOf("KEEP_WALL_WARDEN").descendRange, "left out: 0, never comes down");
        assertEquals(0, UnitType.valueOf("KEEP_HOUND").descendRange);
    }

    // #17
    @Test
    void structuresAreNotCreaturesInTheCount() throws Exception {
        Campaign keep = Campaign.load(keepFolder());
        Chapter base = keep.chapters().get(0);
        UnitType gate = UnitType.valueOf("KEEP_GATE");
        assertTrue(gate.isStructure());
        assertEquals(UnitType.Structure.GATE, gate.structure);
        assertTrue(gate.blocksSight, "a structure blocks sight unless it says not");
        assertFalse(UnitType.valueOf("KEEP_BRAMBLE").blocksSight);
        assertEquals(-1, gate.raiseCost);
        assertEquals(0, gate.soulValue);
        assertEquals(0, gate.xpValue);
        assertTrue(gate.stationary);
        assertTrue(gate.controlImmune);
        assertEquals(UnitType.Look.STRUCTURE, gate.look);

        // Only the hound to clear, with the gate standing; and a line when the gate falls.
        Chapter clearing = new Chapter("hold", "Hold", "A test", base.mapFile(), base.startArea(), 80, List.of(),
                new Objective(Objective.Kind.CLEAR_ALL, "Clear the keep", null, 0, 0),
                List.of(base.spawns().get(1), base.spawns().get(2)),
                List.of(new Trigger(Trigger.When.TYPE_CLEARED, 0, "KEEP_GATE", 0, List.of(), List.of("The gate is down."))),
                List.of(), 0);
        GameEngine engine = new GameEngine(keep.loadMap(base), StoryDirector.rulesFor(base), new Random(2));
        ChapterRun run = new ChapterRun(clearing, engine, new Random(2));
        List<Unit> gates = engine.getUnits().stream().filter(u -> u.getType() == gate).toList();
        assertEquals(4, gates.size());
        assertEquals(ChapterRun.Outcome.PLAYING, run.update());
        Unit hound = engine.getUnits().stream().filter(u -> u.getType().name().equals("KEEP_HOUND")).findFirst().orElseThrow();
        assertEquals("1 creatures remain", run.progress(), "the gate isn't a creature to clear");
        List<Position> stragglers = runStragglersAfterASecond(engine, run);
        assertEquals(List.of(hound.getPosition()), stragglers, "nor a straggler");

        gates.get(0).takeDamage(10_000, 9);
        engine.tick();
        run.update();
        assertEquals(List.of("The gate is down."), run.takeLines(), "TYPE_CLEARED sees the gate fall");
        assertEquals(0, run.kills(), "a structure isn't a kill");

        hound.takeDamage(10_000, 9);
        engine.tick();
        assertEquals(ChapterRun.Outcome.WON, run.update());
        assertEquals(1, run.kills());
    }

    /** Lets a second pass, so a clearing chapter shows its stragglers, and returns them. */
    private static List<Position> runStragglersAfterASecond(GameEngine engine, ChapterRun run) {
        for (int i = 0; i < engine.getRules().ticksPerSecond(); i++) {
            engine.tick();
            run.update();
        }
        return run.stragglers();
    }

    @Test
    void aCreatureMarkedStructureNoneIsAnOrdinaryCreature(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("maps"));
        Files.copy(folder().resolve("maps/yard.properties"), dir.resolve("maps/yard.properties"));
        Files.writeString(dir.resolve("campaign.json"), """
                {"title": "Plain", "creatures": {"PLAIN_MOTE": {"label": "Plain Mote", "hp": 10, "structure": "NONE"}},
                 "chapters": [{"id": "x", "title": "X", "map": "maps/yard.properties",
                  "start": {"area": [1, 1, 2, 2]}, "objective": {"kind": "SURVIVE", "seconds": 5, "text": "t"}}]}
                """);
        Campaign.load(dir);
        UnitType mote = UnitType.valueOf("PLAIN_MOTE");
        assertFalse(mote.isStructure());
        assertEquals(8, mote.damage, "a creature's defaults");
        assertEquals(15, mote.raiseCost);
        assertEquals(UnitType.Look.BEAST, mote.look);
        assertFalse(mote.blocksSight);
    }

    private static void assertRefusedKeep(Path dir, String message,
                                          java.util.function.Consumer<org.json.JSONObject> breakChapter) throws Exception {
        Path copy = Files.createTempDirectory(dir, "keep");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(keepFolder().resolve("maps/keep.properties"), copy.resolve("maps/keep.properties"));
        org.json.JSONObject json = new org.json.JSONObject(Files.readString(keepFolder().resolve("campaign.json")));
        breakChapter.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(copy));
        assertEquals(message, e.getMessage());
    }

    /** Joins a player as the shipped necromancer, lets them rise, and starts the chapter's clock with them in it. */
    private static Player joinVesper(GameEngine engine, ChapterRun run) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        run.update();
        engine.getPlayer(id).takeNotices();
        return engine.getPlayer(id);
    }

    /**
     * Walks the player's commander onto a tile, updating the run after every tick but the last, so the
     * caller sees what the update on arrival does.
     */
    private static void walkOnto(GameEngine engine, ChapterRun run, Player player, int x, int y) {
        Position tile = new Position(x, y);
        Unit commander = engine.getUnit(player.getNecromancerId());
        engine.submit(new Command.Move(player.getId(), List.of(commander.getId()), tile, false));
        for (int i = 0; i < 400; i++) {
            engine.tick();
            if (commander.getPosition().equals(tile)) return;
            run.update();
        }
        throw new AssertionError("the commander never reached " + tile + "; it stands at " + commander.getPosition());
    }

    private static Chapter withPickups(Chapter c, List<Campaign.Pickup> pickups) {
        return new Chapter(c.id(), c.title(), c.source(), c.mapFile(), c.startArea(), c.startingSoul(), c.briefing(),
                c.objective(), List.of(), List.of(), c.victory(), c.timeLimitSeconds(), c.startLevel(), c.unlocked(),
                false, pickups);
    }

    private static final java.util.Comparator<Position> BY_TILE =
            java.util.Comparator.comparingInt(Position::y).thenComparingInt(Position::x);

    /** The yard's map with eight rats to clear, and whatever triggers the test needs. */
    private static Chapter clearing(List<Trigger> triggers) {
        Chapter yard = campaign.chapters().get(0);
        return new Chapter("clearing", "The Clearing", "A test", yard.mapFile(), yard.startArea(), 90, List.of(),
                new Objective(Objective.Kind.CLEAR_ALL, "Clear the yard", null, 0, 0),
                List.of(new Spawn("TEST_RAT", 8, new int[] {11, 1, 18, 10}, List.of())), triggers, List.of(), 0);
    }
}
