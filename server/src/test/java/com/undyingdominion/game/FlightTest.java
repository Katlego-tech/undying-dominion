package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Flyers (docs/design/structures-and-flight.md §3, §10): the air layer, flight over any terrain, and where
 * a fallen flyer's corpse lands. Built on the keep fixture, whose map has full-height bands of ruins (x 8),
 * abyss (x 14 to 18), forest (x 22) and swamp (x 26, 27) on open ground.
 */
class FlightTest {

    /** A flyer that never moves or strikes, to fill tiles of the air layer. */
    private static final UnitType KITE = UnitType.register(UnitType.builder("FLIGHT_TEST_KITE", "Tethered Kite")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).movement(Movement.FLIES).build());
    /** The same on the ground. */
    private static final UnitType POST = UnitType.register(UnitType.builder("FLIGHT_TEST_POST", "Training Post")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    private static GameMap keep;
    private static UnitType watcher;
    private static UnitType hound;

    private GameEngine engine;

    @BeforeAll
    static void load() throws Exception {
        Path folder = Path.of(FlightTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        Campaign campaign = Campaign.load(folder);
        keep = campaign.loadMap(campaign.chapters().get(0));
        watcher = UnitType.valueOf("SKY_WATCHER");
        hound = UnitType.valueOf("KEEP_HOUND");
    }

    @BeforeEach
    void setUp() {
        engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true),
                new Random(3));
    }

    // #1
    @Test
    void aFlyerCrossesAnyTerrain() {
        assertEquals(Movement.FLIES, watcher.movement);
        Unit flyer = engine.spawn(watcher, Unit.NEUTRAL, new Position(2, 10));
        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(2, 12));
        Position goal = new Position(38, 10);
        flyer.orderMove(goal, false);
        walker.orderMove(new Position(38, 12), false);

        List<Position> route = new ArrayList<>();
        List<Long> stepTicks = new ArrayList<>();
        for (int i = 0; i < 400 && !flyer.getPosition().equals(goal); i++) {
            Position before = flyer.getPosition();
            engine.tick();
            if (!flyer.getPosition().equals(before)) {
                route.add(flyer.getPosition());
                stepTicks.add(engine.getTick());
            }
        }

        assertEquals(goal, flyer.getPosition());
        assertEquals(36, route.size(), "straight across: one step per column, no way round anything");
        Set<Terrain> crossed = route.stream().map(keep::terrainAt).collect(Collectors.toSet());
        assertTrue(crossed.containsAll(Set.of(Terrain.RUINS, Terrain.ABYSS, Terrain.FOREST, Terrain.SWAMP)),
                "crossed " + crossed);
        for (int i = 1; i < stepTicks.size(); i++) {
            assertEquals(watcher.moveCooldown, stepTicks.get(i) - stepTicks.get(i - 1),
                    "one tile per move cooldown, swamp no slower, into " + route.get(i));
        }
        assertTrue(walker.getPosition().x() < 8, "the hound walks; the ruins stop it at " + walker.getPosition());
    }

    // #2
    @Test
    void airAndGroundAreSeparateLayers() {
        // A wall of kites in the air at x 4 with one gap at (4, 3), and a wall of posts on the ground at x 11.
        for (int y = 0; y < keep.getHeight(); y++) {
            if (y != 3) engine.spawn(KITE, Unit.NEUTRAL, new Position(4, y));
            engine.spawn(POST, Unit.NEUTRAL, new Position(11, y));
        }
        Position shared = new Position(4, 0);
        Unit below = engine.spawn(POST, Unit.NEUTRAL, shared);
        assertEquals(shared, below.getPosition(), "a ground unit stands under a flyer");
        IllegalArgumentException twice = assertThrows(IllegalArgumentException.class,
                () -> engine.spawn(KITE, Unit.NEUTRAL, shared));
        assertEquals("Cannot place a unit at " + shared, twice.getMessage(), "two flyers can't share a tile");
        assertThrows(IllegalArgumentException.class, () -> engine.spawn(POST, Unit.NEUTRAL, shared));
        assertFalse(engine.canStand(watcher, shared));
        assertTrue(engine.canStand(watcher, new Position(16, 10)), "a flyer may stand over the abyss");
        assertFalse(engine.canStand(hound, new Position(16, 10)));
        assertTrue(engine.canStand(hound, new Position(4, 10)), "the kite above doesn't take the ground");
        assertTrue(engine.canStand(watcher, new Position(11, 10)), "the post below doesn't take the air");

        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(2, 12));
        Unit overPosts = engine.spawn(watcher, Unit.NEUTRAL, new Position(9, 10));
        Unit throughKites = engine.spawn(watcher, Unit.NEUTRAL, new Position(2, 10));
        walker.orderMove(new Position(6, 12), false);
        overPosts.orderMove(new Position(13, 10), false);
        throughKites.orderMove(new Position(6, 10), false);

        Position walkerGoal = new Position(6, 12), overGoal = new Position(13, 10), throughGoal = new Position(6, 10);
        List<Position> walkerPath = new ArrayList<>(List.of(walker.getPosition()));
        List<Position> overPath = new ArrayList<>(List.of(overPosts.getPosition()));
        List<Position> kitePath = new ArrayList<>(List.of(throughKites.getPosition()));
        for (int i = 0; i < 300; i++) {
            engine.tick();
            follow(walker, walkerGoal, walkerPath);
            follow(overPosts, overGoal, overPath);
            follow(throughKites, throughGoal, kitePath);
        }
        int walkerSteps = walkerPath.size() - 1;
        int overSteps = overPath.size() - 1;

        assertEquals(4, walkerSteps, "the hound walks under the kites as if they weren't there");
        assertEquals(4, overSteps, "the flyer passes over the posts as if they weren't there");
        assertEquals(throughGoal, kitePath.get(kitePath.size() - 1), "the flyer among the kites gets there");
        assertTrue(kitePath.contains(new Position(4, 3)), "a flyer goes round flyers, through the gap: " + kitePath);
    }

    /**
     * Adds each new tile the unit steps onto (the list starts where it stood), until it first reaches the
     * goal: a wild unit wanders once it's idle.
     */
    private static void follow(Unit unit, Position goal, List<Position> path) {
        if (path.contains(goal)) return;
        if (!unit.getPosition().equals(path.get(path.size() - 1))) path.add(unit.getPosition());
    }

    // #6
    @Test
    void aFlyerSpringsNoTrap() {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        Unit warden = engine.spawn(UnitType.GRAVE_WARDEN, id, new Position(5, 2));
        engine.submit(new Command.SetTrap(id, List.of(warden.getId())));
        for (int i = 0; i <= engine.getRules().trapSetTicks() + 1; i++) engine.tick();
        Position trapAt = new Position(5, 2);
        assertEquals(1, engine.getTraps().size());
        assertEquals(trapAt, engine.getTraps().iterator().next().position());
        assertNotEquals(trapAt, warden.getPosition(), "the warden stepped off it");

        Unit flyer = engine.spawn(watcher, Unit.NEUTRAL, new Position(5, 4));
        flyer.orderMove(trapAt, false);
        for (int i = 0; i < 30 && !flyer.getPosition().equals(trapAt); i++) engine.tick();
        engine.tick();

        assertEquals(trapAt, flyer.getPosition());
        assertEquals(watcher.maxHp, flyer.getHp(), "a flyer passes over a trap");
        assertEquals(1, engine.getTraps().size(), "and leaves it set");

        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(4, 4));
        walker.orderMove(trapAt, false);
        for (int i = 0; i < 30 && !walker.getPosition().equals(trapAt); i++) engine.tick();
        assertEquals(trapAt, walker.getPosition(), "a walker shares the flyer's tile");
        assertTrue(engine.getTraps().isEmpty(), "and springs the trap the flyer didn't");
        assertEquals(hound.maxHp - engine.getRules().trapDamage(), walker.getHp());
    }

    // #8
    @Test
    void aFallenFlyersCorpseLandsOnGround() {
        Unit overGround = engine.spawn(watcher, Unit.NEUTRAL, new Position(11, 10));
        Unit overTheEdge = engine.spawn(watcher, Unit.NEUTRAL, new Position(14, 10));
        Unit overTheRift = engine.spawn(watcher, Unit.NEUTRAL, new Position(16, 10));
        Unit overTheRuins = engine.spawn(watcher, Unit.NEUTRAL, new Position(8, 4));
        for (Unit flyer : List.of(overGround, overTheEdge, overTheRift, overTheRuins)) flyer.takeDamage(1000, Unit.NEUTRAL);
        engine.tick();

        assertEquals(4, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.DEATH).count());
        Set<Position> corpses = engine.getCorpses().stream().map(Corpse::position).collect(Collectors.toSet());
        assertEquals(Set.of(new Position(11, 10), new Position(13, 9), new Position(7, 3)), corpses,
                "on its own tile over ground; else the first walkable tile of the nearest ring within 2; "
                        + "none from the middle of the rift");
    }
}
