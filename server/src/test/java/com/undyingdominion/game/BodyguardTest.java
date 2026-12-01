package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bodyguards: the legion closes around its master (docs/design/bodyguards.md §4). */
class BodyguardTest {

    /** A wild thing that never moves or strikes; the tests make its blows, so they land exactly when wanted. */
    private static final UnitType RAIDER = UnitType.register(UnitType.builder("BODYGUARD_TEST_RAIDER", "Raider")
            .stats(5000, 0, 0, 10, 4).senses(0, 6).stationary(true).build());

    private static final Position HOME = new Position(20, 20);

    private GameEngine engine;
    private Player vesper;
    private Unit necromancer;

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        engine = new GameEngine(new GameMap(40, 40, List.of()), rules, new Random(7));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        vesper = engine.getPlayer(id);
        necromancer = engine.commanderOf(vesper);
        engine.place(necromancer, HOME);
        necromancer.orderIdle();
    }

    @Test
    void theFiveNearestIdleSummonsAnswerABlowToTheirCommander() {
        Unit[] summons = new Unit[8];
        for (int i = 1; i <= 7; i++) summons[i] = summon(HOME.x() + i, HOME.y());
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(HOME.x() - 1, HOME.y()));

        for (int i = 0; i < 10 && necromancer.getHp() == necromancer.getType().maxHp; i++) engine.tick();
        assertTrue(necromancer.getHp() < necromancer.getType().maxHp, "the wolf struck the necromancer");

        for (int i = 1; i <= 5; i++) {
            Guard duty = engine.guardOf(summons[i].getId());
            assertNotNull(duty, "the summon " + i + " tiles away is called");
            assertEquals(wolf.getId(), duty.attackerId());
            assertEquals(necromancer.getId(), duty.commanderId());
            assertEquals(i - 1, duty.slot(), "slots go to the nearest first");
        }
        assertNull(engine.guardOf(summons[6].getId()), "the sixth is not called");
        assertNull(engine.guardOf(summons[7].getId()), "nor the seventh");
    }

    @Test
    void summonsOnAMoveOrderCharmedStunnedOrOutOfRangeAreNeverCalled() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit mover = summon(HOME.x() + 1, HOME.y());
        engine.submit(new Command.Move(vesper.getId(), List.of(mover.getId()), new Position(HOME.x() + 1, HOME.y() + 15), false));
        engine.tick();
        Unit charmed = summon(HOME.x(), HOME.y() + 6);
        engine.applyStatus(charmed, Status.CHARMED, 0, engine.getTick() + 600, raider);
        Unit stunned = summon(HOME.x() + 2, HOME.y());
        engine.applyStatus(stunned, Status.STUNNED, 0, engine.getTick() + 600, raider);
        Unit far = summon(HOME.x() + engine.getRules().guardRange() + 1, HOME.y());

        for (int i = 0; i < 3; i++) {
            engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
            engine.tick();
        }

        for (Unit unit : List.of(mover, charmed, stunned, far)) {
            assertNull(engine.guardOf(unit.getId()), unit.getId() + " is never called");
        }
        assertEquals(Unit.Order.MOVE, mover.getOrder(), "the player's command wins");
    }

    @Test
    void guardsGetBetweenAnArcherAndTheirCommanderAndFightIt() {
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, Unit.NEUTRAL, new Position(HOME.x() - 6, HOME.y()));
        List<Unit> guards = List.of(summon(HOME.x() + 1, HOME.y()), summon(HOME.x() + 2, HOME.y()),
                summon(HOME.x() + 1, HOME.y() + 1), summon(HOME.x() + 1, HOME.y() - 1), summon(HOME.x() + 2, HOME.y() + 1));
        Set<Integer> gotBetween = new HashSet<>();
        boolean called = false;

        for (int i = 0; i < 200 && archer.isAlive() && gotBetween.size() < guards.size(); i++) {
            engine.tick();
            called |= guards.stream().anyMatch(g -> engine.guardOf(g.getId()) != null);
            int necromancerToArcher = necromancer.getPosition().distanceTo(archer.getPosition());
            for (Unit guard : guards) {
                if (guard.getPosition().distanceTo(archer.getPosition()) < necromancerToArcher) gotBetween.add(guard.getId());
            }
        }

        assertTrue(called, "the archer's arrows called the guards");
        assertEquals(guards.size(), gotBetween.size(), "every guard got nearer the archer than the necromancer is");
        for (int i = 0; i < 100 && archer.isAlive() && archer.getHp() == archer.getType().maxHp; i++) engine.tick();
        assertTrue(!archer.isAlive() || archer.getHp() < archer.getType().maxHp, "and the archer takes their blows");
    }

    @Test
    void whenTheBlowsStopGuardsGoBackToWhatTheyWereDoing() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Position post = new Position(HOME.x() + 8, HOME.y());
        Unit sentry = summon(post.x(), post.y());
        Unit marcher = summon(HOME.x() + 6, HOME.y() + 3);
        Position destination = new Position(HOME.x() + 6, HOME.y() + 18);
        engine.submit(new Command.Move(vesper.getId(), List.of(marcher.getId()), destination, true));
        engine.tick();
        long struck = engine.getTick();
        engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
        assertNotNull(engine.guardOf(sentry.getId()));
        assertNotNull(engine.guardOf(marcher.getId()));

        while (engine.getTick() < struck + engine.getRules().guardTicks()) engine.tick();
        assertNotNull(engine.guardOf(sentry.getId()), "on duty until 5 s have passed");
        assertTrue(sentry.getPosition().distanceTo(post) > 1, "it left its post to screen");
        engine.tick();

        assertNull(engine.guardOf(sentry.getId()), "5 s after the last blow, duty ends");
        assertNull(engine.guardOf(marcher.getId()));
        assertTrue(raider.isAlive());
        assertEquals(Unit.Order.IDLE, sentry.getOrder());
        assertEquals(post, sentry.getPost(), "its order and post were kept");
        assertEquals(Unit.Order.ATTACK_MOVE, marcher.getOrder());
        assertEquals(destination, marcher.getDestination());

        for (int i = 0; i < 80 && sentry.getPosition().distanceTo(post) > 1; i++) engine.tick();
        assertTrue(sentry.getPosition().distanceTo(post) <= 1, "the idle guard walks back to its post");

        raider.takeDamage(100_000, vesper.getId());
        engine.tick();
        int before = marcher.getPosition().distanceTo(destination);
        for (int i = 0; i < 40; i++) engine.tick();
        assertTrue(marcher.getPosition().distanceTo(destination) < before, "the attack-moving one carries on to its destination");
    }

    @Test
    void aSecondAttackerCallsNoOneNewUntilAPlaceFrees() {
        Unit first = raider(HOME.x() - 3, HOME.y());
        Unit second = raider(HOME.x() - 3, HOME.y() + 2);
        Unit third = raider(HOME.x() - 3, HOME.y() - 2);
        List<Unit> four = List.of(summon(HOME.x() + 1, HOME.y()), summon(HOME.x() + 2, HOME.y()),
                summon(HOME.x() + 3, HOME.y()), summon(HOME.x() + 4, HOME.y()));
        engine.abilityDamage(first, necromancer, 1, Element.PHYSICAL);
        for (Unit unit : four) assertEquals(first.getId(), engine.guardOf(unit.getId()).attackerId());

        Unit fifth = summon(HOME.x() + 5, HOME.y());
        Unit sixth = summon(HOME.x() + 6, HOME.y());
        engine.abilityDamage(second, necromancer, 1, Element.PHYSICAL);
        assertEquals(second.getId(), engine.guardOf(fifth.getId()).attackerId(), "one free place, the nearest fills it");
        assertEquals(4, engine.guardOf(fifth.getId()).slot());
        assertNull(engine.guardOf(sixth.getId()));
        for (Unit unit : four) assertEquals(first.getId(), engine.guardOf(unit.getId()).attackerId(), "the others keep theirs");

        engine.abilityDamage(third, necromancer, 1, Element.PHYSICAL);
        assertNull(engine.guardOf(sixth.getId()), "five on duty: a third attacker calls no one new");
        assertEquals(second.getId(), engine.guardOf(fifth.getId()).attackerId());

        second.takeDamage(100_000, vesper.getId());
        engine.tick();
        assertNull(engine.guardOf(fifth.getId()), "its attacker is dead, so its duty ends");
        engine.abilityDamage(third, necromancer, 1, Element.PHYSICAL);
        Unit filled = engine.guardOf(fifth.getId()) != null ? fifth : sixth;
        assertEquals(third.getId(), engine.guardOf(filled.getId()).attackerId(), "the next blow fills that place");
        assertEquals(4, engine.guardOf(filled.getId()).slot());
        for (Unit unit : four) assertEquals(first.getId(), engine.guardOf(unit.getId()).attackerId());
    }

    @Test
    void aGuardCountOfZeroCallsNoOne() {
        engine.getRules().guardCount(0);
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit near = summon(HOME.x() + 1, HOME.y());

        engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
        engine.tick();

        assertNull(engine.guardOf(near.getId()));
    }

    @Test
    void aSaveTakenMidDutyLoadsAndTheUnitsCarryOnWithTheirSavedOrders() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit sentry = summon(HOME.x() + 4, HOME.y());
        Unit marcher = summon(HOME.x() + 3, HOME.y() + 3);
        Position destination = new Position(HOME.x() + 3, HOME.y() + 15);
        engine.submit(new Command.Move(vesper.getId(), List.of(marcher.getId()), destination, true));
        engine.tick();
        engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
        for (int i = 0; i < 5; i++) engine.tick();
        assertNotNull(engine.guardOf(sentry.getId()));

        GameEngine resumed = CreatureMindTest.throughASave(engine, new Random(7));
        resumed.tick();

        assertNull(resumed.guardOf(sentry.getId()), "guard duty is not saved");
        assertNull(resumed.guardOf(marcher.getId()));
        assertEquals(Unit.Order.IDLE, resumed.getUnit(sentry.getId()).getOrder());
        assertEquals(Unit.Order.ATTACK_MOVE, resumed.getUnit(marcher.getId()).getOrder());
        assertEquals(destination, resumed.getUnit(marcher.getId()).getDestination());
    }

    @Test
    void aPlayerOrderEndsGuardDutyAtOnce() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit guard = summon(HOME.x() + 1, HOME.y());
        engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
        assertNotNull(engine.guardOf(guard.getId()));

        engine.submit(new Command.Move(vesper.getId(), List.of(guard.getId()), new Position(HOME.x() + 1, HOME.y() + 8), false));
        engine.tick();

        assertNull(engine.guardOf(guard.getId()));
        assertFalse(guard.getOrder() == Unit.Order.IDLE, "it follows the order it was given");
    }

    @Test
    void aGuardWhoseScreenTileIsTakenStillClosesOnTheAttacker() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit blocker = summon(HOME.x() - 1 - 1, HOME.y());  // on slot 0's screen tile, two out towards the raider
        engine.applyStatus(blocker, Status.STUNNED, 0, engine.getTick() + 600, raider);
        Unit guard = summon(HOME.x() + 1, HOME.y());

        for (int i = 0; i < 60 && guard.getAttackReadyTick() == 0; i++) {
            engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
            engine.tick();
        }

        assertEquals(0, engine.guardOf(guard.getId()).slot());
        assertTrue(guard.getAttackReadyTick() > 0, "the blocked guard closed in and struck the attacker");
        assertTrue(guard.getPosition().distanceTo(raider.getPosition()) <= 1);
    }

    @Test
    void aBlowThatKillsTheCommanderCallsNoOne() {
        Unit raider = raider(HOME.x() - 3, HOME.y());
        Unit near = summon(HOME.x() + 1, HOME.y());
        engine.abilityDamage(raider, necromancer, 100_000, Element.PHYSICAL);
        assertFalse(necromancer.isAlive());
        assertNull(engine.guardOf(near.getId()), "a skill that kills calls no one");
    }

    private Unit summon(int x, int y) {
        Unit unit = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(x, y));
        unit.orderIdle();
        return unit;
    }

    private Unit raider(int x, int y) {
        return engine.spawn(RAIDER, Unit.NEUTRAL, new Position(x, y));
    }
}
