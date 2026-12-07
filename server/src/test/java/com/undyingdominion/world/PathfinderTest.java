package com.undyingdominion.world;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PathfinderTest {

    /** A 10 x 10 map split by a wall at x = 5, open only at the bottom row. */
    private final GameMap walled = new GameMap(10, 10, List.of(new Obstacle(5, 0, 5, 8, Terrain.RUINS)));

    @Test
    void routesAroundAWallThroughItsGap() {
        Position start = new Position(2, 2);
        Position goal = new Position(8, 2);

        List<Position> path = new Pathfinder(walled).findPath(start, goal, p -> false);

        assertEquals(goal, path.get(path.size() - 1));
        assertTrue(path.contains(new Position(5, 9)), "the only way through is the gap at [5,9]");
        assertContinuousAndWalkable(walled, start, path);
    }

    @Test
    void neverCutsTheCornerOfAnObstacle() {
        GameMap map = new GameMap(5, 5, List.of(new Obstacle(2, 1, 2, 1, Terrain.RUINS)));
        List<Position> path = new Pathfinder(map).findPath(new Position(1, 1), new Position(3, 0), p -> false);

        Position previous = new Position(1, 1);
        for (Position step : path) {
            int dx = step.x() - previous.x();
            int dy = step.y() - previous.y();
            if (dx != 0 && dy != 0) {
                assertTrue(map.isWalkable(previous.x() + dx, previous.y()) && map.isWalkable(previous.x(), previous.y() + dy),
                        "diagonal step " + previous + " -> " + step + " slips past a corner");
            }
            previous = step;
        }
    }

    @Test
    void expandedCountsNodes() {
        GameMap map = new GameMap(10, 10, List.of(
                new Obstacle(6, 3, 8, 3, Terrain.RUINS),
                new Obstacle(6, 5, 8, 5, Terrain.RUINS),
                new Obstacle(6, 4, 6, 4, Terrain.RUINS),
                new Obstacle(8, 4, 8, 4, Terrain.RUINS)));
        Pathfinder finder = new Pathfinder(map);
        assertEquals(0, finder.expanded());

        finder.findPath(new Position(1, 4), new Position(7, 4), p -> false);
        assertEquals(100 - 8 - 1, finder.expanded(), "a walled-in goal: every reachable tile is looked at once");

        finder.findPath(new Position(1, 4), new Position(7, 4), p -> false);
        assertEquals(2 * (100 - 8 - 1), finder.expanded(), "counted since the finder was made");
    }

    @Test
    void aLimitCapsOneSearchAndTheFindersOwnCapTheRest() {
        GameMap map = new GameMap(100, 100, List.of(new Obstacle(50, 0, 50, 99, Terrain.RUINS)));
        Pathfinder finder = new Pathfinder(map);
        Position start = new Position(10, 50);
        Position across = new Position(90, 50);

        finder.findPath(start, across, p -> false, Movement.GROUND, p -> 0, p -> false, 300);
        assertEquals(300, finder.expanded(), "a short detour looks 300 nodes");

        finder.findPath(start, across, p -> false, Movement.GROUND, p -> 0, p -> false);
        assertEquals(300 + 4000, finder.expanded(), "a full route search keeps its 4,000 cap");
    }

    @Test
    void walksAsCloseAsPossibleWhenTheGoalIsWalledIn() {
        GameMap map = new GameMap(10, 10, List.of(
                new Obstacle(6, 3, 8, 3, Terrain.RUINS),
                new Obstacle(6, 5, 8, 5, Terrain.RUINS),
                new Obstacle(6, 4, 6, 4, Terrain.RUINS),
                new Obstacle(8, 4, 8, 4, Terrain.RUINS)));
        Position start = new Position(1, 4);

        List<Position> path = new Pathfinder(map).findPath(start, new Position(7, 4), p -> false);

        assertFalse(path.isEmpty());
        Position end = path.get(path.size() - 1);
        assertEquals(2, end.distanceTo(new Position(7, 4)), "stops at a nearest reachable tile, outside the walls");
        assertContinuousAndWalkable(map, start, path);
    }

    @Test
    void goesAroundSwampWhenTheDetourIsCheaper() {
        GameMap map = new GameMap(9, 5, List.of(new Obstacle(4, 1, 4, 3, Terrain.SWAMP)));
        List<Position> path = new Pathfinder(map).findPath(new Position(2, 2), new Position(6, 2), p -> false);

        assertTrue(path.stream().noneMatch(p -> map.terrainAt(p) == Terrain.SWAMP));
    }

    @Test
    void treatsOccupiedTilesAsBlockedExceptTheGoal() {
        GameMap open = new GameMap(5, 3, List.of());
        Position blocker = new Position(2, 1);
        List<Position> path = new Pathfinder(open).findPath(new Position(0, 1), new Position(4, 1), blocker::equals);

        assertFalse(path.contains(blocker));
        assertEquals(new Position(4, 1), path.get(path.size() - 1));

        List<Position> toBlocker = new Pathfinder(open).findPath(new Position(0, 1), blocker, blocker::equals);
        assertEquals(blocker, toBlocker.get(toBlocker.size() - 1));
    }

    @Test
    void movementKindsAndExtraCost() {
        // A ruin wall with no gap, an abyss beyond it, and a rampart walk along row 0.
        GameMap map = new GameMap(9, 5, List.of(
                new Obstacle(3, 1, 3, 4, Terrain.RUINS),
                new Obstacle(5, 0, 5, 4, Terrain.ABYSS),
                new Obstacle(0, 0, 8, 0, Terrain.RAMPART)));
        Pathfinder pathfinder = new Pathfinder(map);
        Position start = new Position(1, 2), goal = new Position(7, 2);

        // On foot there is no way: as close as it can, as today, and the 3-arg form is GROUND with no extra cost.
        List<Position> walk = pathfinder.findPath(start, goal, p -> false);
        assertEquals(walk, pathfinder.findPath(start, goal, p -> false, Movement.GROUND, p -> 0));
        assertTrue(walk.isEmpty() || walk.get(walk.size() - 1).x() < 3);

        // A flyer goes straight over the ruins and the abyss, one tile per step.
        List<Position> flight = pathfinder.findPath(start, goal, p -> false, Movement.FLIES, p -> 0);
        assertEquals(6, flight.size());
        assertEquals(goal, flight.get(flight.size() - 1));
        assertTrue(flight.stream().allMatch(p -> p.y() == 2));

        // A climber walks the wall top over both.
        List<Position> climb = pathfinder.findPath(start, goal, p -> false, Movement.CLIMBS, p -> 0);
        assertEquals(goal, climb.get(climb.size() - 1));
        assertTrue(climb.contains(new Position(4, 0)), "crosses on the rampart");
        assertTrue(climb.stream().allMatch(p -> Movement.CLIMBS.canStand(map.terrainAt(p))));
        Position previous = start;
        for (Position step : climb) {
            assertEquals(1, previous.distanceTo(step));
            previous = step;
        }

        // An extra cost on a tile moves a route round it when round is cheaper.
        GameMap open = new GameMap(7, 3, List.of());
        List<Position> round = new Pathfinder(open).findPath(new Position(0, 1), new Position(6, 1), p -> false,
                Movement.GROUND, p -> p.x() == 3 && p.y() < 2 ? 5 : 0);
        assertTrue(round.contains(new Position(3, 2)), "goes through the one cheap tile of column 3");
        assertEquals(6, round.size());
        assertEquals(new Position(6, 1), round.get(round.size() - 1));
        // ...and keeps it when the way round costs more than the tile.
        GameMap corridor = new GameMap(7, 1, List.of());
        List<Position> through = new Pathfinder(corridor).findPath(new Position(0, 0), new Position(6, 0), p -> false,
                Movement.GROUND, p -> p.x() == 3 ? 10 : 0);
        assertEquals(6, through.size());
    }

    @Test
    void aDiagonalNeverCutsTheCornerOfACostlyTile() {
        // Two costly tiles joined at a corner (a structure run a walker breaks): no slipping between them.
        GameMap open = new GameMap(5, 5, List.of());
        Position a = new Position(2, 1), b = new Position(1, 2);
        List<Position> path = new Pathfinder(open).findPath(new Position(1, 1), new Position(2, 2), p -> false,
                Movement.GROUND, p -> p.equals(a) || p.equals(b) ? 10 : 0);
        assertTrue(path.size() > 1, "not the one diagonal step: " + path);
        assertTrue(!path.contains(a) && !path.contains(b), "round, as round is cheaper: " + path);
        assertEquals(new Position(2, 2), path.get(path.size() - 1));
        // A flyer has no corner rule.
        assertEquals(1, new Pathfinder(open).findPath(new Position(1, 1), new Position(2, 2), p -> false,
                Movement.FLIES, p -> p.equals(a) || p.equals(b) ? 10 : 0).size());
    }

    private static void assertContinuousAndWalkable(GameMap map, Position start, List<Position> path) {
        Position previous = start;
        for (Position step : path) {
            assertTrue(map.isWalkable(step), step + " is not walkable");
            assertEquals(1, previous.distanceTo(step), "jump from " + previous + " to " + step);
            previous = step;
        }
    }
}
