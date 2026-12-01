package com.undyingdominion.game;

import com.undyingdominion.persistence.RandomState;
import com.undyingdominion.persistence.SaveGame;
import com.undyingdominion.persistence.SaveGameCodec;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.story.StoryDirector;
import com.undyingdominion.story.StoryState;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Skeleton Mage (docs/design/elements.md §4 "Summoning a mage", §6 "The Skeleton Mage", §10 #14–#18):
 * one summon entry that places a fire, lightning, ice or wind mage, picked by the world's seeded random.
 */
class SkeletonMageTest {

    private static final List<UnitType> MAGES = List.of(UnitType.SKELETON_MAGE_FIRE, UnitType.SKELETON_MAGE_LIGHTNING,
            UnitType.SKELETON_MAGE_ICE, UnitType.SKELETON_MAGE_WIND);
    private static final List<Element> FOUR = List.of(Element.FIRE, Element.ICE, Element.LIGHTNING, Element.WIND);

    /** Stands still and never strikes back, so the only damage is the mage's. */
    private static final UnitType DUMMY = UnitType.register(UnitType.builder("MAGE_TEST_DUMMY", "Straw Man")
            .stats(200, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    @Test
    void theTableIsBuiltAsDrawn() {
        UnitType entry = UnitType.SKELETON_MAGE;
        assertEquals("Skeleton Mage", entry.label);
        assertEquals(60, entry.summonCost, "three warriors");
        assertEquals(3 * UnitType.SKELETON_WARRIOR.summonCost, entry.summonCost);
        assertFalse(entry.isRaisable());
        assertEquals(MAGES, entry.variants);
        for (UnitType mage : MAGES) {
            assertEquals(-1, mage.summonCost, mage + " is never summoned itself");
            assertEquals(36, mage.raiseCost);
            assertEquals(45, mage.maxHp);
            assertEquals(5, mage.range);
            assertEquals(15, mage.attackCooldown);
            assertEquals(4, mage.moveCooldown);
            assertEquals(6, mage.aggroRange);
            assertEquals(7, mage.visionRange);
            assertEquals(15, mage.soulValue);
            assertEquals(18, mage.xpValue);
            assertEquals(UnitType.Look.UNDEAD, mage.look);
            assertFalse(mage.chasesWhenIdle);
            assertFalse(mage.neutral);
            assertTrue(mage.variants.isEmpty());
        }
        assertEquals(List.of("Fire Mage", "Lightning Mage", "Ice Mage", "Wind Mage"), MAGES.stream().map(m -> m.label).toList());
        assertEquals(List.of(Element.FIRE, Element.LIGHTNING, Element.ICE, Element.WIND), MAGES.stream().map(m -> m.element).toList());
        assertEquals(List.of(16, 16, 11, 11), MAGES.stream().map(m -> m.damage).toList());
        assertEquals(List.of(0, 0, 1, 1), MAGES.stream().map(m -> m.splashRadius).toList());

        List<UnitType> registered = UnitType.values().stream().filter(t -> t.name().startsWith("SKELETON_MAGE")).toList();
        assertEquals(List.of(UnitType.SKELETON_MAGE_FIRE, UnitType.SKELETON_MAGE_LIGHTNING, UnitType.SKELETON_MAGE_ICE,
                UnitType.SKELETON_MAGE_WIND, UnitType.SKELETON_MAGE), registered, "registered in that order");
    }

    @Test
    void aMageCosts60AndItsElementFollowsTheSeed() {
        Set<UnitType> seen = new HashSet<>();
        for (long seed = 1; seed <= 12; seed++) {
            UnitType first = summonOneWith(seed);
            assertEquals(first, summonOneWith(seed), "the same seed places the same mage");
            assertTrue(MAGES.contains(first), first + " is one of the four");
            seen.add(first);
        }
        assertTrue(seen.size() > 1, "different seeds place different mages: " + seen);
    }

    /** A fresh world on this seed, the Mage taught, one summoned: what was placed, after checking the price. */
    private UnitType summonOneWith(long seed) {
        GameEngine engine = engine(seed);
        Player vesper = join(engine);
        engine.learn("SKELETON_MAGE", false);
        int soul = vesper.getSoul();

        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_MAGE));
        engine.tick();

        assertEquals(soul - 60, vesper.getSoul());
        List<Unit> legion = legion(engine, vesper);
        assertEquals(1, legion.size());
        GameEvent summoned = engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.SUMMON).findFirst().orElseThrow();
        assertEquals(legion.get(0).getId(), summoned.a(), "the SUMMON event names the placed mage");
        return legion.get(0).getType();
    }

    @Test
    void fireAndLightningHitOneIceAndWindHitAnArea() {
        for (UnitType mage : MAGES) {
            GameEngine engine = engine(7);
            Player vesper = join(engine);
            Unit target = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(15, 15));
            Unit beside = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(16, 15));
            Unit caster = engine.spawn(mage, vesper.getId(), new Position(12, 15));

            strike(engine, vesper, caster, target);

            assertEquals(200 - mage.damage, target.getHp(), mage + " on its target");
            int splash = mage.splashRadius > 0 ? mage.damage / 2 : 0;
            assertEquals(200 - splash, beside.getHp(), mage + " beside its target");
        }
        assertEquals(195, 200 - UnitType.SKELETON_MAGE_ICE.damage / 2, "ice and wind splash for 5");
    }

    @Test
    void magesResistTheFourElements() {
        for (UnitType type : List.of(UnitType.SKELETON_MAGE, UnitType.SKELETON_MAGE_FIRE, UnitType.SKELETON_MAGE_LIGHTNING,
                UnitType.SKELETON_MAGE_ICE, UnitType.SKELETON_MAGE_WIND)) {
            for (Element e : FOUR) assertEquals(50, type.percentTaken(e), type + " " + e);
            assertEquals(100, type.percentTaken(Element.PHYSICAL), type + " physical");
            assertEquals(100, type.percentTaken(Element.HOLY), type + " holy");
            assertTrue(type.immune.isEmpty());
        }
        GameEngine engine = engine(7);
        Player vesper = join(engine);
        Unit mage = engine.spawn(UnitType.SKELETON_MAGE_ICE, vesper.getId(), new Position(15, 15));
        mage.takeDamage(20, Element.FIRE, Unit.NEUTRAL);
        assertEquals(35, mage.getHp(), "20 fire is 10");
        mage.takeDamage(20, Element.PHYSICAL, Unit.NEUTRAL);
        assertEquals(15, mage.getHp(), "20 physical is 20");
    }

    @Test
    void aMageIsLockedUntilAChapterTeachesIt() throws Exception {
        Campaign campaign = Campaign.load(elementsFolder());
        Campaign.Chapter embers = campaign.chapters().get(0);
        GameEngine engine = new GameEngine(campaign.loadMap(embers), rules(embers), new Random(4));
        ChapterRun run = new ChapterRun(embers, engine, new Random(4));
        Player vesper = joinRun(engine, run);
        int soul = vesper.getSoul();

        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_MAGE));
        step(engine, run, 1);
        assertTrue(vesper.takeNotices().contains("Skeleton Mage is not learned yet."));
        assertEquals(soul, vesper.getSoul(), "a refused summon spends nothing");
        assertEquals(0, legion(engine, vesper).size());

        step(engine, run, 12);
        assertTrue(vesper.takeNotices().contains("You learned Skeleton Mage."), "the chapter's trigger at one second");
        soul = vesper.getSoul();
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_MAGE));
        step(engine, run, 1);
        assertEquals(soul - 60, vesper.getSoul());
        assertEquals(1, legion(engine, vesper).size());
        assertTrue(MAGES.contains(legion(engine, vesper).get(0).getType()));
    }

    @Test
    void aMageKeepsItsElementAcrossChaptersAndSaves() throws Exception {
        Campaign campaign = Campaign.load(elementsFolder());
        Campaign.Chapter embers = campaign.chapters().get(0);
        Random random = new Random(4);
        GameEngine engine = new GameEngine(campaign.loadMap(embers), rules(embers), random);
        ChapterRun run = new ChapterRun(embers, engine, random);
        Player vesper = joinRun(engine, run);
        step(engine, run, 12);
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_MAGE));
        step(engine, run, 1);
        UnitType mage = legion(engine, vesper).get(0).getType();
        assertTrue(MAGES.contains(mage));
        assertEquals(List.of(mage), engine.legionOf(vesper.getId()), "the legion carries the mage, not the entry");

        // Into the next chapter, as the server carries a legion on.
        Campaign.Chapter tide = campaign.chapters().get(1);
        GameEngine next = new GameEngine(campaign.loadMap(tide), rules(tide), random);
        ChapterRun nextRun = new ChapterRun(tide, next, random);
        int id = vesper.getId();
        next.reservePlayerIds(id);
        next.submit(new Command.Join(id, "Vesper"));
        next.submit(new Command.Restore(id, vesper.getLevel(), vesper.getXp(), vesper.getKills(), vesper.getDeaths(),
                engine.legionOf(id), engine.raisedOf(id)));
        step(next, nextRun, 1);
        Player carried = next.getPlayer(id);
        assertEquals(List.of(mage), legion(next, carried).stream().map(Unit::getType).toList(), "the same mage in the next chapter");
        Unit there = legion(next, carried).get(0);

        // Through a save, by the codec, so only what a save holds comes back.
        SaveGame save = new SaveGame(SaveGame.FORMAT, "mage", Instant.EPOCH, campaign.folder().toString(), campaign.title(),
                "test", RandomState.of(random), new StoryState(1, -1, 0, nextRun.capture()), next.capture());
        SaveGame loaded = SaveGameCodec.fromJson(SaveGameCodec.toJson(save));
        GameEngine resumed = StoryDirector.resume(campaign, RandomState.restore(loaded.random()), loaded.story(), loaded.engine())
                .firstEngine();
        assertEquals(mage, resumed.getUnit(there.getId()).getType(), "and after a save and resume");
        assertEquals(mage.element, resumed.getUnit(there.getId()).getType().element);
    }

    // ------------------------------------------------------------------ helpers

    private static Path elementsFolder() throws Exception {
        return Path.of(SkeletonMageTest.class.getResource("/campaigns/elements/campaign.json").toURI()).getParent();
    }

    private static GameRules rules(Campaign.Chapter chapter) {
        return GameRules.defaults().maxNeutrals(0).startingSoul(chapter.startingSoul()).startLevel(chapter.startLevel());
    }

    private static GameEngine engine(long seed) {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        return new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(seed));
    }

    /** The shipped necromancer, put in a corner out of everyone's way. */
    private static Player join(GameEngine engine) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        Player player = engine.getPlayer(id);
        Unit necromancer = engine.commanderOf(player);
        engine.place(necromancer, new Position(2, 2));
        necromancer.orderIdle();
        player.takeNotices();
        return player;
    }

    private static Player joinRun(GameEngine engine, ChapterRun run) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        step(engine, run, 1);
        Player player = engine.getPlayer(id);
        player.takeNotices();
        return player;
    }

    private static void step(GameEngine engine, ChapterRun run, int ticks) {
        for (int i = 0; i < ticks; i++) {
            run.update();
            engine.tick();
        }
    }

    private static List<Unit> legion(GameEngine engine, Player player) {
        return engine.getUnits().stream()
                .filter(u -> u.getOwnerId() == player.getId() && u.isAlive() && !u.getType().isCommander()).toList();
    }

    /** Orders one blow and waits for it to land, then stops the mage so it strikes once. */
    private static void strike(GameEngine engine, Player player, Unit attacker, Unit target) {
        engine.submit(new Command.Attack(player.getId(), List.of(attacker.getId()), target.getId()));
        for (int i = 0; i < 30; i++) {
            engine.tick();
            if (engine.getEvents().stream().anyMatch(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == attacker.getId())) {
                engine.submit(new Command.Stop(player.getId(), List.of(attacker.getId())));
                engine.tick();
                return;
            }
        }
        throw new AssertionError(attacker.getType() + " never struck");
    }
}
