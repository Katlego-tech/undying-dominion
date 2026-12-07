package com.undyingdominion.game;

import com.undyingdominion.world.Position;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every field of a {@link Unit}, paths and cooldowns included, so a rebuilt world plays on exactly as
 * the original would have. {@code type} is the unit type's name. {@code statuses}, {@code shield} and
 * {@code shieldUntilTick} are what abilities have left on it (docs/design/elements.md §6 Save format).
 * {@code skillReadyAt} is when each of a creature's skills is next ready, by ability id, and
 * {@code shieldBreaks} the element name its ring yields to, or null (docs/design/creature-skills.md §6).
 * {@code stance} and {@code goal} are an ally's or a rival's (docs/design/allies.md §6 Save format), null
 * for every other unit.
 */
public record UnitState(int id, String type, int ownerId, boolean raised, Position position,
                        int facingX, int facingY, int hp, Unit.Order order, Position destination,
                        Integer targetId, boolean autoTarget, long modeEndsTick, List<Position> path,
                        Position pathGoal, long pathComputedTick, int blockedTicks, long moveReadyTick,
                        long attackReadyTick, long nextWanderTick, int lastHitByOwner, boolean hasBeenHit,
                        long expiresAtTick, List<StatusEffect> statuses, int shield, long shieldUntilTick,
                        Map<String, Long> skillReadyAt, String shieldBreaks, Unit.Stance stance, String goal) {

    public UnitState {
        statuses = List.copyOf(statuses);
        skillReadyAt = skillReadyAt == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(skillReadyAt));
    }

    /** A unit from before allies were saved: no stance, no goal. */
    public UnitState(int id, String type, int ownerId, boolean raised, Position position,
                     int facingX, int facingY, int hp, Unit.Order order, Position destination,
                     Integer targetId, boolean autoTarget, long modeEndsTick, List<Position> path,
                     Position pathGoal, long pathComputedTick, int blockedTicks, long moveReadyTick,
                     long attackReadyTick, long nextWanderTick, int lastHitByOwner, boolean hasBeenHit,
                     long expiresAtTick, List<StatusEffect> statuses, int shield, long shieldUntilTick,
                     Map<String, Long> skillReadyAt, String shieldBreaks) {
        this(id, type, ownerId, raised, position, facingX, facingY, hp, order, destination, targetId, autoTarget,
                modeEndsTick, path, pathGoal, pathComputedTick, blockedTicks, moveReadyTick, attackReadyTick,
                nextWanderTick, lastHitByOwner, hasBeenHit, expiresAtTick, statuses, shield, shieldUntilTick,
                skillReadyAt, shieldBreaks, null, null);
    }

    /** A unit from before creature skills were saved: nothing had cast, nothing wore a ring. */
    public UnitState(int id, String type, int ownerId, boolean raised, Position position,
                     int facingX, int facingY, int hp, Unit.Order order, Position destination,
                     Integer targetId, boolean autoTarget, long modeEndsTick, List<Position> path,
                     Position pathGoal, long pathComputedTick, int blockedTicks, long moveReadyTick,
                     long attackReadyTick, long nextWanderTick, int lastHitByOwner, boolean hasBeenHit,
                     long expiresAtTick, List<StatusEffect> statuses, int shield, long shieldUntilTick) {
        this(id, type, ownerId, raised, position, facingX, facingY, hp, order, destination, targetId, autoTarget,
                modeEndsTick, path, pathGoal, pathComputedTick, blockedTicks, moveReadyTick, attackReadyTick,
                nextWanderTick, lastHitByOwner, hasBeenHit, expiresAtTick, statuses, shield, shieldUntilTick, Map.of(), null,
                null, null);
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
                nextWanderTick, lastHitByOwner, hasBeenHit, expiresAtTick, List.of(), 0, 0, Map.of(), null, null, null);
    }
}
