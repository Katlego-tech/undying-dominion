package com.undyingdominion.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * A* over the tile grid with eight-way movement. Diagonal steps may not cut the corner of
 * an unwalkable tile. Swamp tiles cost more, so paths skirt bogs when there is a way round.
 * Climbers may also route along ramparts; flyers cross every in-bounds tile at cost 1 with no
 * corner rule.
 */
public class Pathfinder {

    private static final int[][] STEPS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    /** How many nodes a search looks at unless told otherwise: a full route's cap, and a detour's outside a horde. */
    public static final int DEFAULT_LIMIT = 4000;

    private final GameMap map;
    private final int maxExpanded;
    /** Nodes expanded by every search since this finder was made (docs/design/sight-and-scale.md §3). */
    private long expanded;

    public Pathfinder(GameMap map) {
        this(map, DEFAULT_LIMIT);
    }

    public Pathfinder(GameMap map, int maxExpanded) {
        this.map = map;
        this.maxExpanded = maxExpanded;
    }

    /**
     * Finds a route from {@code start} to {@code goal}, excluding {@code start} itself.
     *
     * @param occupied extra tiles to avoid (other units). The goal is never treated as occupied,
     *                 so a unit can path towards an enemy standing on it.
     * @return the steps to take. If the goal cannot be reached, the route to the closest tile
     *         that can. Empty if no progress is possible.
     */
    public List<Position> findPath(Position start, Position goal, Predicate<Position> occupied) {
        return findPath(start, goal, occupied, Movement.GROUND, p -> 0);
    }

    /**
     * As {@link #findPath(Position, Position, Predicate)}, for a movement kind, with an extra
     * cost added for stepping onto each tile (0 = none, never negative); a diagonal never cuts the corner of a tile that costs extra.
     */
    public List<Position> findPath(Position start, Position goal, Predicate<Position> occupied,
                                   Movement movement, ToIntFunction<Position> extraCost) {
        return findPath(start, goal, occupied, movement, extraCost, p -> false);
    }

    /**
     * As above, with tiles {@code walls} closes as a wall is closed: never stepped on, the goal included,
     * and never cut past at a corner (a standing structure, for a walker). A tile with an extra cost is
     * gone through, never cut past at a corner either (a structure the walker breaks).
     */
    public List<Position> findPath(Position start, Position goal, Predicate<Position> occupied,
                                   Movement movement, ToIntFunction<Position> extraCost, Predicate<Position> walls) {
        return findPath(start, goal, occupied, movement, extraCost, walls, maxExpanded);
    }

    /** As above, looking at most {@code limit} nodes for this call instead of the finder's own cap (a horde's short detour). */
    public List<Position> findPath(Position start, Position goal, Predicate<Position> occupied, Movement movement,
                                   ToIntFunction<Position> extraCost, Predicate<Position> walls, int limit) {
        if (start.equals(goal)) return List.of();

        int w = map.getWidth(), h = map.getHeight();
        int[] cost = new int[w * h];
        int[] parent = new int[w * h];
        boolean[] closed = new boolean[w * h];
        Arrays.fill(cost, Integer.MAX_VALUE);
        Arrays.fill(parent, -1);

        int startIdx = index(start);
        cost[startIdx] = 0;
        PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> a[1] != b[1] ? Integer.compare(a[1], b[1]) : Integer.compare(a[2], b[2]));
        open.add(new int[]{startIdx, heuristic(start, goal), heuristic(start, goal)});

        int best = startIdx;
        int bestH = heuristic(start, goal);
        int looked = 0;

        while (!open.isEmpty() && looked < limit) {
            int[] node = open.poll();
            int idx = node[0];
            if (closed[idx]) continue;
            closed[idx] = true;
            looked++;
            expanded++;

            Position here = position(idx);
            if (here.equals(goal)) {
                best = idx;
                break;
            }
            int hHere = heuristic(here, goal);
            if (hHere < bestH) {
                bestH = hHere;
                best = idx;
            }

            for (int[] step : STEPS) {
                Position next = here.offset(step[0], step[1]);
                if (!passable(next, goal, occupied, movement) || walls.test(next)) continue;
                if (movement != Movement.FLIES && step[0] != 0 && step[1] != 0
                        && (!stands(here.x() + step[0], here.y(), movement) || !stands(here.x(), here.y() + step[1], movement)
                            || standsInTheWay(new Position(here.x() + step[0], here.y()), walls, extraCost)
                            || standsInTheWay(new Position(here.x(), here.y() + step[1]), walls, extraCost))) {
                    continue;
                }
                int nextIdx = index(next);
                if (closed[nextIdx]) continue;
                int stepCost = movement == Movement.FLIES ? 1 : map.terrainAt(next).moveCostMultiplier;
                int extra = extraCost.applyAsInt(next);
                // A negative cost would break A*'s estimate and let a route loop (structures-and-flight.md: never negative).
                if (extra < 0) throw new IllegalArgumentException("extra cost at " + next + " is negative: " + extra);
                int nextCost = cost[idx] + stepCost + extra;
                if (nextCost < cost[nextIdx]) {
                    cost[nextIdx] = nextCost;
                    parent[nextIdx] = idx;
                    int hNext = heuristic(next, goal);
                    open.add(new int[]{nextIdx, nextCost + hNext, hNext});
                }
            }
        }

        if (best == startIdx) return List.of();
        Deque<Position> path = new ArrayDeque<>();
        for (int idx = best; idx != startIdx; idx = parent[idx]) {
            path.addFirst(position(idx));
        }
        return new ArrayList<>(path);
    }

    /** Nodes expanded by every search since this finder was made. */
    public long expanded() {
        return expanded;
    }

    /** A tile a diagonal step may not cut the corner of: one {@code walls} closes, or one that costs extra to go through. */
    private static boolean standsInTheWay(Position p, Predicate<Position> walls, ToIntFunction<Position> extraCost) {
        return walls.test(p) || extraCost.applyAsInt(p) > 0;
    }

    private boolean passable(Position p, Position goal, Predicate<Position> occupied, Movement movement) {
        if (!stands(p.x(), p.y(), movement)) return false;
        return p.equals(goal) || !occupied.test(p);
    }

    /** In bounds, and terrain this movement kind may stand on. */
    private boolean stands(int x, int y, Movement movement) {
        return map.inBounds(x, y) && movement.canStand(map.terrainAt(x, y));
    }

    private static int heuristic(Position a, Position b) {
        return a.distanceTo(b);
    }

    private int index(Position p) {
        return p.y() * map.getWidth() + p.x();
    }

    private Position position(int idx) {
        return new Position(idx % map.getWidth(), idx / map.getWidth());
    }
}
