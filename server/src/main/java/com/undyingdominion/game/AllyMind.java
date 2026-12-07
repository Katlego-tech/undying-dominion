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
     * Fights as a guard does with the leader's tile as its post, else steps toward the leader when more
     * than {@link #FOLLOW_DISTANCE} tiles off. With no leader alive it holds where it stands.
     */
    private void follow(Unit unit, Unit target) {
        Unit leader = leader(unit);
        if (leader == null) {
            if (target == null) unit.setPost(unit.getPosition());
            engine.guard(unit, target);
            return;
        }
        Position post = leader.getPosition();
        unit.setPost(post);
        if (engine.defend(unit, target, post)) return;
        if (unit.getPosition().distanceTo(post) > FOLLOW_DISTANCE) engine.stepToward(unit, post, false);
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
