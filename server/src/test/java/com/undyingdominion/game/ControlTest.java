package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two control statuses Arc 2 adds, STUNNED and CHARMED, and who shrugs them off
 * (docs/design/creature-skills.md §3 "What the new statuses do", §10 #11–#15).
 */
class ControlTest {

    /** Stands still, never strikes back, and soaks blows, so a test sees exactly what hit it. */
    private static final UnitType POST = UnitType.register(UnitType.builder("CONTROL_TEST_POST", "Training Post")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).build());
    /** A wild creature that only charms and stuns in these tests; it never strikes or moves. */
    private static final UnitType CHARMER = UnitType.register(UnitType.builder("CONTROL_TEST_CHARMER", "Lamenting Shade")
            .stats(300, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    private static UnitType tortoise;

    private final Roster roster = Roster.builtIn();
    private GameEngine engine;

    @BeforeAll
    static void loadTheFixture() throws Exception {
        Path folder = Path.of(ControlTest.class.getResource("/campaigns/skills/campaign.json").toURI()).getParent();
        Campaign.load(folder);
        tortoise = UnitType.valueOf("SHELL_TORTOISE");
    }

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(7));
    }

    @Test
    void aStunnedUnitDoesNothingUntilItEnds() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit walker = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(5, 10));
        Unit fighter = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 20));
        Unit post = engine.spawn(POST, Unit.NEUTRAL, new Position(11, 20));
        engine.submit(new Command.Move(vel.getId(), List.of(walker.getId()), new Position(15, 10), false));
        engine.submit(new Command.Attack(vel.getId(), List.of(fighter.getId()), post.getId()));
        engine.tick();
        Position walkerAt = walker.getPosition();

        engine.applyStatus(walker, Status.STUNNED, 0, engine.getTick() + 30, charmer);
        engine.applyStatus(fighter, Status.STUNNED, 0, engine.getTick() + 30, charmer);
        int postHp = post.getHp();
        pass(29);

        assertEquals(walkerAt, walker.getPosition(), "a stunned unit doesn't move");
        assertEquals(Unit.Order.MOVE, walker.getOrder(), "its order is kept");
        assertEquals(postHp, post.getHp(), "a stunned unit doesn't strike");
        assertEquals(Unit.Order.ATTACK, fighter.getOrder());

        pass(20);
        assertFalse(walker.has(Status.STUNNED));
        assertTrue(walker.getPosition().x() > walkerAt.x(), "it walks on once the stun ends");
        assertTrue(post.getHp() < postHp, "and the other strikes its target");
    }

    @Test
    void aStunnedCommanderCannotCast() {
        Player morrow = join("Morrow", "HEXER", 5, 5);
        Player pell = join("Pell", "SEER", 10, 5);
        engine.applyStatus(unit(morrow), Status.STUNNED, 0, engine.getTick() + 30, unit(pell));
        engine.applyStatus(unit(morrow), Status.SILENCED, 0, engine.getTick() + 30, unit(pell));
        int hp = unit(pell).getHp();

        engine.submit(new Command.Cast(morrow.getId(), "hexfire", unit(pell).getId(), null));
        engine.tick();

        List<String> notices = morrow.takeNotices();
        assertTrue(notices.contains("You are stunned."), notices.toString());
        assertFalse(notices.contains("You are silenced."), "the stun is named first");
        assertEquals(hp, unit(pell).getHp());
        assertEquals(100, morrow.getSoul(), "a refused cast spends nothing");
        assertEquals(0, morrow.cooldownLeft("hexfire", engine.getTick()));
    }

    @Test
    void aStunnedNecromancerMayStillSummon() {
        Player vel = join("Vel", "NECROMANCER", 5, 5);
        engine.applyStatus(unit(vel), Status.STUNNED, 0, engine.getTick() + 30, null);
        int legion = engine.legionSizeOf(vel);

        engine.submit(new Command.Summon(vel.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();

        assertEquals(legion + 1, engine.legionSizeOf(vel), "the will isn't the body");
    }

    @Test
    void aCharmedUnitFightsForTheCharmer() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit turned = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 10));
        Unit friend = engine.spawn(UnitType.GRAVE_WARDEN, vel.getId(), new Position(12, 10));
        assertFalse(turned.isHostileTo(friend));

        engine.applyStatus(turned, Status.CHARMED, 0, engine.getTick() + 60, charmer);

        assertTrue(turned.has(Status.CHARMED));
        assertEquals(Unit.NEUTRAL, turned.allegiance(), "it fights for the charmer's side");
        assertEquals(vel.getId(), turned.getOwnerId(), "but it is still the player's");
        assertTrue(turned.isHostileTo(friend));
        assertTrue(friend.isHostileTo(turned));
        assertFalse(turned.isHostileTo(charmer));

        engine.submit(new Command.Move(vel.getId(), List.of(turned.getId()), new Position(2, 20), false));
        int friendHp = friend.getHp();
        pass(40);
        assertTrue(friend.getHp() < friendHp, "it turns on its own side");
        assertTrue(turned.getPosition().distanceTo(new Position(2, 20)) > 5, "and the order to walk away is ignored");

        pass(30);
        assertFalse(turned.has(Status.CHARMED), "the charm runs out");
        assertEquals(vel.getId(), turned.allegiance());
        assertFalse(turned.isHostileTo(friend));
        int after = friend.getHp();
        pass(20);
        assertEquals(after, friend.getHp(), "it leaves its own side alone again");
    }

    @Test
    void aCharmEndsWhenTheCharmerDies() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit turned = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 10));
        engine.applyStatus(turned, Status.CHARMED, 0, engine.getTick() + 600, charmer);

        charmer.takeDamage(10_000, vel.getId());
        pass(2);

        assertFalse(turned.has(Status.CHARMED));
        assertEquals(vel.getId(), turned.allegiance());
    }

    @Test
    void someUnitsCannotBeControlled() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit commander = unit(vel);
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(20, 20));
        Unit stout = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 10));
        engine.applyStatus(stout, Status.UNSTOPPABLE, 0, engine.getTick() + 100, stout);

        engine.applyStatus(commander, Status.CHARMED, 0, engine.getTick() + 60, charmer);
        assertFalse(commander.has(Status.CHARMED), "a commander is never charmed");
        engine.applyStatus(commander, Status.STUNNED, 0, engine.getTick() + 30, charmer);
        assertTrue(commander.has(Status.STUNNED), "but can be stunned");

        assertTrue(tortoise.controlImmune);
        engine.applyStatus(boss, Status.STUNNED, 0, engine.getTick() + 30, commander);
        engine.applyStatus(boss, Status.CHARMED, 0, engine.getTick() + 30, commander);
        engine.applyStatus(boss, Status.ROOTED, 0, engine.getTick() + 30, commander);
        assertFalse(boss.has(Status.STUNNED));
        assertFalse(boss.has(Status.CHARMED));
        assertFalse(boss.has(Status.ROOTED), "control of any kind");
        engine.applyStatus(boss, Status.ROOTED, 0, engine.getTick() + 30, boss);
        assertTrue(boss.has(Status.ROOTED), "its own skills may still root it, as the shell does");

        engine.applyStatus(stout, Status.CHARMED, 0, engine.getTick() + 30, charmer);
        engine.applyStatus(stout, Status.STUNNED, 0, engine.getTick() + 30, charmer);
        assertFalse(stout.has(Status.CHARMED));
        assertFalse(stout.has(Status.STUNNED));
        assertFalse(UnitType.SKELETON_WARRIOR.controlImmune, "control immunity is opt-in");
    }

    @Test
    void aCleanseBreaksCharmAndStun() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit turned = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 10));
        engine.applyStatus(turned, Status.CHARMED, 0, engine.getTick() + 600, charmer);
        engine.applyStatus(turned, Status.STUNNED, 0, engine.getTick() + 600, charmer);
        assertTrue(Status.CHARMED.isControl());
        assertTrue(Status.STUNNED.isControl());

        turned.cleanse();

        assertFalse(turned.has(Status.CHARMED));
        assertFalse(turned.has(Status.STUNNED));
        assertEquals(vel.getId(), turned.allegiance());
    }

    @Test
    void aCharmedUnitCannotBeCommanded() {
        Player vel = join("Vel", "NECROMANCER", 2, 2);
        Unit charmer = engine.spawn(CHARMER, Unit.NEUTRAL, new Position(28, 28));
        Unit turned = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(10, 10));
        engine.applyStatus(turned, Status.CHARMED, 0, engine.getTick() + 600, charmer);

        engine.submit(new Command.Move(vel.getId(), List.of(turned.getId()), new Position(20, 10), false));
        engine.tick();

        assertEquals(Unit.Order.IDLE, turned.getOrder(), "the move never reached it");
    }

    private Player join(String name, String commander, int x, int y) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name, roster.get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        Unit unit = unit(player);
        engine.place(unit, new Position(x, y));
        unit.orderIdle();
        player.takeNotices();
        return player;
    }

    private Unit unit(Player player) {
        return engine.commanderOf(player);
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }
}
