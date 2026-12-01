package com.undyingdominion.game;

import com.undyingdominion.world.Position;

import java.util.List;

/**
 * Every field of a {@link Unit}, paths and cooldowns included, so a rebuilt world plays on exactly as
 * the original would have. {@code type} is the unit type's name. {@code statuses}, {@code shield} and
 * {@code shieldUntilTick} are what abilities have left on it (docs/design/elements.md §6 Save format).
 */
public record UnitState(int id, String type, int ownerId, boolean raised, Position position,
                        int facingX, int facingY, int hp, Unit.Order order, Position destination,
                        Integer targetId, boolean autoTarget, long modeEndsTick, List<Position> path,
                        Position pathGoal, long pathComputedTick, int blockedTicks, long moveReadyTick,
                        long attackReadyTick, long nextWanderTick, int lastHitByOwner, boolean hasBeenHit,
                        long expiresAtTick, List<StatusEffect> statuses, int shield, long shieldUntilTick) {

    public UnitState {
        statuses = List.copyOf(statuses);
    }

    /** A unit from before statuses and shields were saved: it carried none. */
    public UnitState(int id, String type, int ownerId, boolean raised, Position position,
                     int facingX, int facingY, int hp, Unit.Order order, Position destination,
                     Integer targetId, boolean autoTarget, long modeEndsTick, List<Position> path,
                     Position pathGoal, long pathComputedTick, int blockedTicks, long moveReadyTick,
                     long attackReadyTick, long nextWanderTick, int lastHitByOwner, boolean hasBeenHit,
                     long expiresAtTick) {
        this(id, type, ownerId, raised, position, facingX, facingY, hp, order, destination, targetId, autoTarget,
                modeEndsTick, path, pathGoal, pathComputedTick, blockedTicks, moveReadyTick, attackReadyTick,
                nextWanderTick, lastHitByOwner, hasBeenHit, expiresAtTick, List.of(), 0, 0);
    }
}
