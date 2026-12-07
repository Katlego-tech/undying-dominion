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
        // A structure never acts, whatever skills its data gives it (structures-and-flight.md §3).
        if (unit.getType().skills.isEmpty() || unit.getType().isStructure()
                || unit.has(Status.STUNNED) || unit.has(Status.SILENCED)) {
            return false;
        }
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
            if (other.isAlive() && !other.getType().isStructure() && unit.isHostileTo(other, engine.sides())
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
            case ENEMY -> (aimedUnit = enemy(unit, skill, ability.range(), false)) != null;
            case ENEMY_COMMANDER -> (aimedUnit = enemy(unit, skill, ability.range(), true)) != null;
            case ALLY -> (aimedUnit = mostWounded(unit, ability.range())) != null;
            case TILE, LINE -> {
                // A line, or a tile with no area, is aimed as at an enemy; an area at its thickest cluster.
                Unit at = ability.target() == Ability.Target.TILE && ability.radius() > 0
                        ? thickest(unit, skill, ability.range(), ability.radius())
                        : enemy(unit, skill, ability.range(), false);
                if (at == null) yield false;
                aimedTile = at.getPosition();
                yield true;
            }
            case CORPSE, SELECTION -> false;
        };
    }

    /**
     * Among sensed hostiles within range and in sight (commanders only, if asked): the nearest of the
     * skill's preferred types if any is there, else its current target if it's one of them, else the
     * nearest; ties to the lowest id.
     */
    private Unit enemy(Unit unit, Skill skill, int range, boolean commandersOnly) {
        Integer current = commandersOnly ? null : unit.getTargetId();
        boolean prefers = !skill.prefer().isEmpty();
        Unit preferred = null, targeted = null, nearest = null;
        for (Unit other : engine.getUnits()) {
            if (!reachable(unit, other, range) || !unit.isHostileTo(other, engine.sides())) continue;
            if (!abilities.reaches(skill.ability(), unit, other)) continue;  // a blow at range 1: the melee rule
            if (commandersOnly && !other.getType().isCommander()) continue;
            if (prefers && skill.prefers(other.getType()) && nearer(unit, other, preferred)) preferred = other;
            if (current != null && other.getId() == current) targeted = other;
            if (nearer(unit, other, nearest)) nearest = other;
        }
        return preferred != null ? preferred : targeted != null ? targeted : nearest;
    }

    /**
     * The hostile within range whose {@code radius} square holds the most hostiles, preferred types
     * counting double; ties to the lowest id.
     */
    private Unit thickest(Unit unit, Skill skill, int range, int radius) {
        boolean prefers = !skill.prefer().isEmpty();
        Unit best = null;
        int bestCount = 0;
        for (Unit centre : engine.getUnits()) {
            if (!reachable(unit, centre, range) || !unit.isHostileTo(centre, engine.sides())) continue;
            int count = 0;
            for (Unit other : engine.getUnits()) {
                if (!other.isAlive() || other.getType().isStructure() || !unit.isHostileTo(other, engine.sides())
                        || other.getPosition().distanceTo(centre.getPosition()) > radius || !engine.senses(unit, other)) {
                    continue;
                }
                count += prefers && skill.prefers(other.getType()) ? 2 : 1;
            }
            if (count > bestCount || count == bestCount && best != null && centre.getId() < best.getId()) {
                best = centre;
                bestCount = count;
            }
        }
        return best;
    }

    /** Whether {@code other} is nearer to the unit than {@code than} (or ties it with a lower id, or there's none yet). */
    private static boolean nearer(Unit unit, Unit other, Unit than) {
        if (than == null) return true;
        int d = unit.getPosition().distanceTo(other.getPosition());
        int best = unit.getPosition().distanceTo(than.getPosition());
        return d < best || d == best && other.getId() < than.getId();
    }

    /** The most wounded of its own side within range, by share of health, below full; ties to the lowest id. */
    private Unit mostWounded(Unit unit, int range) {
        Unit best = null;
        for (Unit other : engine.getUnits()) {
            if (!reachable(unit, other, range) || !engine.sides().friendly(unit.allegiance(), other.allegiance())) continue;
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

    /**
     * Alive, within range, sensed, and in sight (next to it always is), as {@link Abilities#castBy} checks.
     * Never a structure: a skill aims only at creatures and commanders (structures-and-flight.md §3).
     */
    private boolean reachable(Unit unit, Unit other, int range) {
        if (!other.isAlive() || other.getType().isStructure()) return false;
        Position from = unit.getPosition(), to = other.getPosition();
        int distance = from.distanceTo(to);
        if (distance > range || !engine.senses(unit, other)) return false;
        return distance <= 1 || engine.lineOfSight(unit, other);
    }
}
