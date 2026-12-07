package com.undyingdominion.game;

import java.util.List;
import java.util.Map;

/**
 * Everything a {@link GameEngine} needs to carry on after a restart: its clocks, id counters and
 * every body on the field. The map, rules and random generator come from elsewhere.
 *
 * @param startArea where necromancers rise, {@code [x1, y1, x2, y2]}, or null for anywhere
 * @param traps in the order they were laid, which is the order the engine finds them in
 * @param pathWaits horde pathing: each unit refused a route search, by id, with the tick it was first refused
 *                  (docs/design/sight-and-scale.md §3); empty in a world without {@code horde}
 */
public record EngineState(long tick, int nextPlayerId, int nextUnitId, int nextCorpseId, int nextTrapId,
                          List<Integer> startArea, List<PlayerState> players, List<UnitState> units,
                          List<Corpse> corpses, List<Trap> traps, Map<Integer, Long> pathWaits) {

    public EngineState {
        pathWaits = Map.copyOf(pathWaits);
    }

    /** A world with nobody waiting for a search: every save from before horde pathing. */
    public EngineState(long tick, int nextPlayerId, int nextUnitId, int nextCorpseId, int nextTrapId,
                       List<Integer> startArea, List<PlayerState> players, List<UnitState> units,
                       List<Corpse> corpses, List<Trap> traps) {
        this(tick, nextPlayerId, nextUnitId, nextCorpseId, nextTrapId, startArea, players, units, corpses, traps, Map.of());
    }
}
