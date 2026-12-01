package com.undyingdominion.world;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameMapTest {

    @Test
    void ruinsBlockSightButAbyssAndSwampDoNot() {
        GameMap map = new GameMap(9, 3, List.of(
                new Obstacle(2, 0, 2, 0, Terrain.RUINS),
                new Obstacle(2, 1, 2, 1, Terrain.ABYSS),
                new Obstacle(2, 2, 2, 2, Terrain.SWAMP)));

        assertFalse(map.hasLineOfSight(new Position(0, 0), new Position(5, 0)));
        assertTrue(map.hasLineOfSight(new Position(0, 1), new Position(5, 1)));
        assertTrue(map.hasLineOfSight(new Position(0, 2), new Position(5, 2)));
    }

    @Test
    void theBlockingTileItselfCanBeSeen() {
        GameMap map = new GameMap(5, 1, List.of(new Obstacle(3, 0, 3, 0, Terrain.RUINS)));
        assertTrue(map.hasLineOfSight(new Position(0, 0), new Position(3, 0)));
    }

    @Test
    void outsideTheMapIsNeverWalkable() {
        GameMap map = new GameMap(3, 3, List.of());
        assertFalse(map.isWalkable(-1, 0));
        assertFalse(map.isWalkable(3, 3));
        assertTrue(map.isWalkable(2, 2));
    }

    @Test
    void readsTheRobotWorldsObstacleFormat() {
        Properties props = new Properties();
        props.setProperty("map.width", "20");
        props.setProperty("map.height", "10");
        props.setProperty("obstacle.ruins.1", "2, 3, 4, 5");
        props.setProperty("obstacle.abyss.1", "10,1,10,1");

        GameMap map = MapConfig.fromProperties(props);

        assertEquals(20, map.getWidth());
        assertEquals(Terrain.RUINS, map.terrainAt(3, 4));
        assertEquals(Terrain.ABYSS, map.terrainAt(10, 1));
        assertEquals(Terrain.GROUND, map.terrainAt(0, 0));
    }

    @Test
    void rejectsAnObstacleWithoutFourCoordinates() {
        Properties props = new Properties();
        props.setProperty("map.width", "5");
        props.setProperty("map.height", "5");
        props.setProperty("obstacle.ruins.1", "1,1");

        assertThrows(IllegalArgumentException.class, () -> MapConfig.fromProperties(props));
    }

    @Test
    void theDefaultMapHasAtLeastOneObstacleAndOnePit() throws IOException {
        GameMap map = MapConfig.load("classpath:/maps/default.properties");

        assertTrue(map.getObstacles().stream().anyMatch(o -> o.terrain() == Terrain.RUINS));
        assertTrue(map.getObstacles().stream().anyMatch(o -> o.terrain() == Terrain.ABYSS));
    }

    @Test
    void rampartLoads() {
        Properties props = new Properties();
        props.setProperty("map.width", "12");
        props.setProperty("map.height", "7");
        props.setProperty("obstacle.rampart.1", "0,3,11,3");
        props.setProperty("obstacle.ruins.1", "5,0,5,1");

        GameMap map = MapConfig.fromProperties(props);

        assertEquals(Terrain.RAMPART, map.terrainAt(4, 3));
        assertFalse(map.isWalkable(4, 3));
        assertTrue(Terrain.RAMPART.blocksSight);
        assertEquals(1, Terrain.RAMPART.moveCostMultiplier);
        assertEquals(Terrain.FOREST.ordinal() + 1, Terrain.RAMPART.ordinal());

        // Who may stand on a wall top, and how high they are while there.
        assertTrue(Movement.GROUND.canStand(Terrain.GROUND));
        assertFalse(Movement.GROUND.canStand(Terrain.RAMPART));
        assertFalse(Movement.GROUND.canStand(Terrain.ABYSS));
        assertTrue(Movement.CLIMBS.canStand(Terrain.RAMPART));
        assertTrue(Movement.CLIMBS.canStand(Terrain.SWAMP));
        assertFalse(Movement.CLIMBS.canStand(Terrain.RUINS));
        for (Terrain terrain : Terrain.values()) {
            assertTrue(Movement.FLIES.canStand(terrain), terrain.name());
            assertEquals(Elevation.AIR, Elevation.of(Movement.FLIES, terrain));
            assertEquals(Elevation.GROUND, Elevation.of(Movement.GROUND, terrain));
        }
        assertEquals(Elevation.WALL, Elevation.of(Movement.CLIMBS, Terrain.RAMPART));
        assertEquals(Elevation.GROUND, Elevation.of(Movement.CLIMBS, Terrain.GROUND));

        // From the ground, the wall blocks sight as ruins do; the two-argument form is GROUND with no cover.
        Position below = new Position(2, 1), beyond = new Position(2, 5);
        assertFalse(map.hasLineOfSight(below, beyond));
        assertFalse(map.hasLineOfSight(below, beyond, Elevation.GROUND, Cover.NONE));
        // From the wall top you look along the wall, but ruins still block.
        Position wallA = new Position(0, 3), wallB = new Position(11, 3);
        assertFalse(map.hasLineOfSight(wallA, wallB, Elevation.GROUND, Cover.NONE));
        assertTrue(map.hasLineOfSight(wallA, wallB, Elevation.WALL, Cover.NONE));
        assertTrue(map.hasLineOfSight(below, beyond, Elevation.WALL, Cover.NONE));
        assertFalse(map.hasLineOfSight(new Position(3, 0), new Position(7, 0), Elevation.WALL, Cover.NONE));
        // From the air nothing blocks.
        assertTrue(map.hasLineOfSight(new Position(3, 0), new Position(7, 0), Elevation.AIR, Cover.NONE));
    }

    @Test
    void coverBlocksGroundSightOnly() {
        GameMap map = new GameMap(7, 1, List.of());
        Cover cover = new Cover(7, 1);
        Position a = new Position(0, 0), b = new Position(6, 0);
        assertTrue(map.hasLineOfSight(a, b, Elevation.GROUND, cover));

        cover.block(new Position(3, 0));
        assertTrue(cover.blocks(3, 0));
        assertFalse(cover.blocks(-1, 0));
        assertFalse(map.hasLineOfSight(a, b, Elevation.GROUND, cover));
        assertTrue(map.hasLineOfSight(a, b, Elevation.WALL, cover));
        assertTrue(map.hasLineOfSight(a, b, Elevation.AIR, cover));
        assertTrue(map.hasLineOfSight(a, new Position(3, 0), Elevation.GROUND, cover), "the covered tile itself is seen");

        cover.clear(new Position(3, 0));
        assertTrue(map.hasLineOfSight(a, b, Elevation.GROUND, cover));
        assertFalse(Cover.NONE.blocks(0, 0));
    }
}
