package com.undyingdominion.game;

import com.undyingdominion.world.Position;

/**
 * Chooses a creature's skill each tick, before it moves (docs/design/creature-skills.md §3 "How the mind
 * chooses"). It draws nothing from {@code Random}: skills are tried in file order, targets follow fixed
 * rules, and ties go to the lowest unit id, so a seed or a resumed save casts the same skills on the
 * same ticks. It allocates nothing on the way, as it runs for every creature with skills every tick.
 */
final class CreatureMind {

    private final GameEngine engine;
    private final Abilities abilities;

    /** What {@link #aim} found: the unit aimed at (null for none) and the tile. */
    private Unit aimedUnit;
    private Position aimedTile;

    CreatureMind(GameEngine engine, Abilities abilities) {
        this.engine = engine;
        this.abilities = abilities;
    }

    /** Casts the first skill that is ready, whose condition holds and that finds a target; true if one was cast. */
    boolean consider(Unit unit) {
        if (unit.getType().skills.isEmpty() || unit.has(Status.STUNNED) || unit.has(Status.SILENCED)) return false;
        long tick = engine.getTick();
        int combat = UNKNOWN;
        for (Skill skill : unit.getType().skills) {
            Ability ability = skill.ability();
            if (!unit.skillReady(ability.id(), tick) || !holds(skill, unit)) continue;
            if (skill.when() != Skill.When.NO_SHIELD) {
                if (combat == UNKNOWN) combat = inCombat(unit) ? YES : NO;
                if (combat == NO) continue;  // out of combat only rings go up
            }
            if (!aim(unit, skill)) continue;
            if (abilities.castBy(unit, ability, aimedUnit, aimedTile)) {
                if (skill.once()) unit.startSkillCooldown(ability.id(), Long.MAX_VALUE);
                return true;
            }
        }
        return false;
    }

    private static final int UNKNOWN = 0, YES = 1, NO = 2;

    /** The skill's condition, apart from its cooldown. */
    private static boolean holds(Skill skill, Unit unit) {
        return switch (skill.when()) {
            case READY -> true;
            case HP_BELOW -> (long) unit.getHp() * 100 < (long) unit.getType().maxHp * skill.percent();
            case NO_SHIELD -> unit.getShield() == 0;
        };
    }

    /** In combat: a hostile it senses within its aggro range. */
    private boolean inCombat(Unit unit) {
        int aggro = unit.getType().aggroRange;
        for (Unit other : engine.getUnits()) {
            if (other.isAlive() && unit.isHostileTo(other)
                    && unit.getPosition().distanceTo(other.getPosition()) <= aggro && engine.senses(unit, other)) {
                return true;
            }
        }
        return false;
    }

    /** Picks the skill's target by its kind (the targets table); false if there's none to be had. */
    private boolean aim(Unit unit, Skill skill) {
        Ability ability = skill.ability();
        aimedUnit = null;
        aimedTile = unit.getPosition();
        return switch (ability.target()) {
            case SELF, AROUND_SELF -> true;
            case ENEMY -> (aimedUnit = enemy(unit, ability.range(), false)) != null;
            case ENEMY_COMMANDER -> (aimedUnit = enemy(unit, ability.range(), true)) != null;
            case ALLY -> (aimedUnit = mostWounded(unit, ability.range())) != null;
            case TILE, CORPSE, SELECTION -> false;
        };
    }

    /**
     * Among sensed hostiles within range and in sight (commanders only, if asked): its current target if
     * it's one of them, else the nearest, ties to the lowest id.
     */
    private Unit enemy(Unit unit, int range, boolean commandersOnly) {
        Integer current = unit.getTargetId();
        Unit nearest = null;
        int nearestDistance = Integer.MAX_VALUE;
        for (Unit other : engine.getUnits()) {
            if (!reachable(unit, other, range) || !unit.isHostileTo(other)) continue;
            if (commandersOnly && !other.getType().isCommander()) continue;
            if (!commandersOnly && current != null && other.getId() == current) return other;
            int distance = unit.getPosition().distanceTo(other.getPosition());
            if (distance < nearestDistance || distance == nearestDistance && other.getId() < nearest.getId()) {
                nearest = other;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    /** The most wounded of its own side within range, by share of health, below full; ties to the lowest id. */
    private Unit mostWounded(Unit unit, int range) {
        Unit best = null;
        for (Unit other : engine.getUnits()) {
            if (!reachable(unit, other, range) || other.allegiance() != unit.allegiance()) continue;
            int max = other.getType().maxHp;
            if (other.getHp() >= max) continue;
            if (best == null) {
                best = other;
                continue;
            }
            long share = (long) other.getHp() * best.getType().maxHp;
            long bestShare = (long) best.getHp() * max;
            if (share < bestShare || share == bestShare && other.getId() < best.getId()) best = other;
        }
        return best;
    }

    /** Alive, within range, sensed, and in sight (next to it always is), as {@link Abilities#castBy} checks. */
    private boolean reachable(Unit unit, Unit other, int range) {
        if (!other.isAlive()) return false;
        Position from = unit.getPosition(), to = other.getPosition();
        int distance = from.distanceTo(to);
        if (distance > range || !engine.senses(unit, other)) return false;
        return distance <= 1 || engine.getMap().hasLineOfSight(from, to);
    }
}
