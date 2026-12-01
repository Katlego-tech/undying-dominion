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
