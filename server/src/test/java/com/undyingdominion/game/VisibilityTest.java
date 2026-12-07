package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Obstacle;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisibilityTest {

    /** A flyer that sees 6 tiles. */
    private static final UnitType GULL = UnitType.register(UnitType.builder("VISIBILITY_TEST_GULL", "Gull")
            .stats(50, 0, 0, 10, 4).senses(0, 6).movement(Movement.FLIES).build());

    /** A climber that sees 6 tiles. */
    private static final UnitType CLIMBER = UnitType.register(UnitType.builder("VISIBILITY_TEST_CLIMBER", "Climber")
            .stats(50, 0, 0, 10, 4).senses(0, 6).movement(Movement.CLIMBS).build());

    /** A wall of ruins at x = 10 across the whole height. */
    private final GameMap map = new GameMap(20, 10, List.of(new Obstacle(10, 0, 10, 9, Terrain.RUINS)));

    private Unit unit(int id, UnitType type, int owner, int x, int y) {
        return new Unit(id, type, owner, new Position(x, y), false);
    }

    @Test
    void seesAsFarAsItsVisionRangeAndNoFurther() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 2, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);

        int range = UnitType.SKELETON_WARRIOR.visionRange;
        assertTrue(sight.sees(2 + range, 5));
        assertFalse(sight.sees(2 + range + 1, 5));
    }

    @Test
    void ruinsBlockSightButCanThemselvesBeSeen() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 8, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);

        assertTrue(sight.sees(10, 5), "the wall itself is visible");
        assertFalse(sight.sees(11, 5), "nothing behind it is");
    }

    @Test
    void onlyThePlayersOwnUnitsGiveSight() {
        Unit enemy = unit(1, UnitType.SKELETON_WARRIOR, 2, 2, 5);
        Visibility sight = Visibility.of(map, List.of(enemy), 1);

        assertFalse(sight.sees(2, 5));
    }

    @Test
    void enemyTrapsAreOnlyNoticedWithinAQuarterOfVision() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 2, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);
        int detection = UnitType.SKELETON_WARRIOR.visionRange / 4;

        assertTrue(sight.knowsTrap(new Trap(1, 2, new Position(2 + detection, 5)), 1));
        assertFalse(sight.knowsTrap(new Trap(2, 2, new Position(2 + detection + 1, 5)), 1));
        assertTrue(sight.knowsTrap(new Trap(3, 1, new Position(18, 9)), 1), "your own traps are always known");
    }

    @Test
    void packsOneBitPerTile() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 0, 0);
        byte[] bits = Visibility.of(map, List.of(warrior), 1).toBits();

        assertEquals((20 * 10 + 7) / 8, bits.length);
        assertEquals(1, bits[0] & 1, "the unit's own tile is visible");
    }

    @Test
    void aFlyingEyeSeesOverRuins() {
        Unit gull = unit(1, GULL, 1, 8, 5);
        Unit warrior = unit(2, UnitType.SKELETON_WARRIOR, 1, 8, 5);

        assertTrue(Visibility.of(map, List.of(gull), 1).sees(12, 5), "from the air, over the wall");
        assertFalse(Visibility.of(map, List.of(warrior), 1).sees(12, 5));
    }

    @Test
    void aFlyerBehindRuinsIsShownWithinVisionRange() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 8, 5);
        Unit near = unit(2, GULL, 2, 12, 5);
        Unit walker = unit(3, UnitType.SKELETON_WARRIOR, 2, 12, 6);
        Unit far = unit(4, GULL, 2, 8 + UnitType.SKELETON_WARRIOR.visionRange + 1, 5);
        Visibility sight = Visibility.of(map, List.of(warrior, near, walker, far), 1);

        assertFalse(sight.sees(12, 5), "its tile is behind the ruins");
        assertTrue(sight.shows(near), "a flyer is seen against the sky");
        assertFalse(sight.shows(walker), "a walker behind the ruins isn't");
        assertFalse(sight.shows(far), "beyond vision range nothing is");
    }

    @Test
    void aUnitOnTheWallIsSeenOverIt() {
        // A wall top two thick at x 10, 11: ground sight stops at it, sight along or over it doesn't.
        GameMap walled = new GameMap(20, 10, List.of(new Obstacle(10, 0, 11, 9, Terrain.RAMPART)));
        Unit archer = unit(1, UnitType.SKELETON_WARRIOR, 1, 13, 5);
        Unit defender = unit(2, CLIMBER, 2, 10, 5);
        Unit behind = unit(3, UnitType.SKELETON_WARRIOR, 2, 9, 5);
        Visibility sight = Visibility.of(walled, List.of(archer, defender, behind), 1);

        assertFalse(sight.sees(10, 5), "the far wall tile is hidden from the ground");
        assertTrue(sight.shows(defender), "but a defender on it is seen");
        assertFalse(sight.shows(behind), "and what's behind the wall isn't");

        Visibility fromTheWall = Visibility.of(walled, List.of(unit(4, CLIMBER, 1, 10, 5)), 1);
        assertTrue(fromTheWall.sees(14, 5), "a defender sees out over the wall");
        assertFalse(Visibility.of(walled, List.of(unit(5, UnitType.SKELETON_WARRIOR, 1, 9, 5)), 1).sees(14, 5));
    }
}
