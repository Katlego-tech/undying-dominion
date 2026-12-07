package com.undyingdominion.game;

import com.undyingdominion.world.Position;

import java.util.Comparator;

/**
 * The ally mind (docs/design/allies.md §3): what an idle {@link Unit#ALLY} unit does, by its stance. Its
 * skills come first, in {@link CreatureMind#consider}, before the engine reaches here. Deterministic: no
 * {@code Random} of its own, and every tie goes to the lowest id.
 */
final class AllyMind {

    /** A follower steps toward its leader once it's further off than this. */
    static final int FOLLOW_DISTANCE = 4;
    /** A waiting ally joins a player commander this close. */
    static final int JOIN_DISTANCE = 3;
    /** How long a follower with no way to its leader waits before it searches again. */
    static final int RETRY_TICKS = 20;

    private final GameEngine engine;

    AllyMind(GameEngine engine) {
        this.engine = engine;
    }

    /** One idle tick of an ally. Its target, if it still has one, is one the engine has just found valid. */
    void act(Unit unit) {
        Unit target = unit.getTargetId() == null ? null : engine.getUnit(unit.getTargetId());
        Unit.Stance stance = unit.getStance() == null ? Unit.Stance.FOLLOW : unit.getStance();
        if (stance == Unit.Stance.WAIT && join(unit)) stance = Unit.Stance.FOLLOW;
        switch (stance) {
            case FOLLOW -> follow(unit, target);
            case ROAM -> engine.roam(unit, target);
            case HOLD, WAIT, SAFE, RIVAL -> engine.guard(unit, target);
        }
    }

    /**
     * Fights as a guard does with the leader's tile as the anchor, else steps toward the leader when more
     * than {@link #FOLLOW_DISTANCE} tiles off. Its own post is kept on its own tile while it follows, so
     * that when it stops following (no leader alive, made SAFE) it holds where it stands, and stays there.
     * With no way to the leader it guards its own tile for the tick, so it still answers what attacks it,
     * and tries the way again only every {@link #RETRY_TICKS}.
     */
    private void follow(Unit unit, Unit target) {
        Unit leader = leader(unit);
        if (leader == null) {
            engine.guard(unit, target);  // HOLD at the post it had when the last leader fell
            return;
        }
        unit.setPost(unit.getPosition());
        Position at = leader.getPosition();
        if (engine.defend(unit, target, at)) return;
        if (unit.getPosition().distanceTo(at) <= FOLLOW_DISTANCE) return;
        if (stuck(unit, at) || !engine.stepToward(unit, at, false)) engine.guard(unit, target);
    }

    /**
     * Whether the last search for a way to {@code goal} came back short (its path is used up and the leader
     * hasn't moved) less than {@link #RETRY_TICKS} ago. Read from the unit's saved path fields, so a save
     * replays it alike.
     */
    private boolean stuck(Unit unit, Position goal) {
        return unit.path().isEmpty() && goal.equals(unit.getPathGoal())
                && engine.getTick() - unit.getPathComputedTick() < RETRY_TICKS;
    }

    /** The nearest living player commander; ties to the lowest player id. Null when none lives. */
    private Unit leader(Unit unit) {
        Unit best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Player player : engine.getPlayers().stream().sorted(Comparator.comparingInt(Player::getId)).toList()) {
            Unit commander = engine.commanderOf(player);
            if (commander == null || !commander.isAlive()) continue;
            int distance = unit.getPosition().distanceTo(commander.getPosition());
            if (distance < bestDistance) {
                best = commander;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** A waiting ally with a player commander within {@link #JOIN_DISTANCE} joins: FOLLOW, and every player hears it. */
    private boolean join(Unit unit) {
        Unit leader = leader(unit);
        if (leader == null || unit.getPosition().distanceTo(leader.getPosition()) > JOIN_DISTANCE) return false;
        unit.setStance(Unit.Stance.FOLLOW);
        for (Player player : engine.getPlayers()) player.notice(unit.getType().label + " joins you.");
        return true;
    }
}
