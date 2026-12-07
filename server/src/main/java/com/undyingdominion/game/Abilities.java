package com.undyingdominion.game;

import com.undyingdominion.world.Elevation;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Casting: the checks a cast must pass, then each of the ability's effects in order. Kept apart from
 * {@link GameEngine} so the engine stays readable; it runs on the loop thread with the engine's state.
 * A cast that fails a check spends nothing, and the player hears why (docs/design/characters.md §6).
 * A creature's skill goes through {@link #castBy}: the same checks without energy or notices, and the
 * same resolution, with its cooldown kept on the unit (docs/design/creature-skills.md §3).
 */
final class Abilities {

    private final GameEngine engine;

    Abilities(GameEngine engine) {
        this.engine = engine;
    }

    void cast(Player player, Command.Cast cast) {
        Ability ability = player.commander().ability(cast.abilityId());
        // The server checks the kit before queueing a cast; a rise as someone else can come between.
        // A passive with no slot (Corpse Throw) is never cast.
        if (ability == null || ability.slot() == null) return;
        String label = ability.label();
        if (engine.isLocked(player, ability.id())) {
            player.notice(label + " is not learned yet.");
            return;
        }
        Unit caster = engine.commanderOf(player);
        if (caster == null) {
            player.notice("The fallen cannot use " + label + ".");
            return;
        }
        if (caster.has(Status.STUNNED)) {
            player.notice("You are stunned.");
            return;
        }
        if (caster.has(Status.SILENCED)) {
            player.notice("You are silenced.");
            return;
        }
        // A rooted unit can't move, and a dash is a move (Katlego, 2026-10-24; characters.md §3 statuses).
        if (caster.has(Status.ROOTED) && ability.effects().stream().anyMatch(e -> e instanceof Effect.Dash)) {
            player.notice("You are rooted.");
            return;
        }
        long tick = engine.getTick();
        long left = player.cooldownLeft(ability.id(), tick);
        if (left > 0) {
            int perSecond = engine.getRules().ticksPerSecond();
            player.notice(label + " is ready in " + (left + perSecond - 1) / perSecond + "s.");
            return;
        }
        if (player.getSoul() < ability.cost()) {
            player.notice("Not enough " + player.commander().energy() + " for " + label + ".");
            return;
        }

        Unit target = null;
        Position tile = caster.getPosition();
        switch (ability.target()) {
            case SELF, AROUND_SELF -> { }
            case TILE, LINE -> {
                tile = cast.tile();
                if (tile == null || !engine.getMap().inBounds(tile)) return;
                if (ability.target() == Ability.Target.LINE && tile.equals(caster.getPosition())) {
                    player.notice(label + " needs a tile away from you.");
                    return;
                }
                if (!inRange(player, ability, caster, tile)) return;
            }
            case ENEMY, ENEMY_COMMANDER, ALLY -> {
                target = cast.targetId() == null ? null : engine.getUnit(cast.targetId());
                if (target == null || !target.isAlive()) {
                    player.notice("That target is gone.");
                    return;
                }
                // Stepping in front of someone needs someone else: a dash can't land on its own caster.
                boolean dashesToSelf = target == caster && ability.effects().stream().anyMatch(e -> e instanceof Effect.Dash);
                if (!fits(ability.target(), caster, target) || dashesToSelf) {
                    player.notice(label + " needs " + switch (ability.target()) {
                        case ALLY -> "an ally";
                        case ENEMY_COMMANDER -> "an enemy commander";
                        default -> "an enemy";
                    } + ".");
                    return;
                }
                if (!reaches(ability, caster, target)) {
                    player.notice(label + " can't reach the " + target.getType().label + ".");
                    return;
                }
                tile = target.getPosition();
                if (!inRange(player, ability, caster, tile)) return;
                boolean inSight = engine.sightOf(player).shows(target)
                        && (caster.getPosition().distanceTo(tile) <= 1 || engine.lineOfSight(caster, target));
                if (!inSight) {
                    player.notice("You can't see that target.");
                    return;
                }
            }
            case CORPSE, SELECTION -> {
                return;  // the necromancer's raise, fuse and explode keep their own commands
            }
        }

        player.spendSoul(ability.cost());
        player.startCooldown(ability.id(), tick + ability.cooldownTicks());
        boolean wasStealthed = caster.has(Status.STEALTHED);
        caster.remove(Status.STEALTHED);  // casting gives the caster away
        engine.event(GameEvent.cast(caster, ability, target, tile));

        Resolution r = new Resolution(player, ability, caster, target, tile, wasStealthed);
        for (Effect effect : ability.effects()) r.resolve(effect);
    }

    /**
     * A cast by a unit no player is steering: the checks without energy or notices, then the same
     * resolution. The cooldown starts on the unit. Returns false, having spent nothing, when a check fails.
     */
    boolean castBy(Unit caster, Ability ability, Unit target, Position tile) {
        if (!caster.isAlive() || caster.has(Status.STUNNED) || caster.has(Status.SILENCED)) return false;
        if (caster.has(Status.ROOTED) && ability.effects().stream().anyMatch(e -> e instanceof Effect.Dash)) return false;
        long tick = engine.getTick();
        if (!caster.skillReady(ability.id(), tick)) return false;
        Position from = caster.getPosition();
        switch (ability.target()) {
            case SELF, AROUND_SELF -> {
                target = null;
                tile = from;
            }
            case TILE, LINE -> {
                target = null;
                if (tile == null || !engine.getMap().inBounds(tile) || from.distanceTo(tile) > ability.range()) return false;
                if (ability.target() == Ability.Target.LINE && tile.equals(from)) return false;
            }
            case ENEMY, ENEMY_COMMANDER, ALLY -> {
                if (target == null || !target.isAlive() || !fits(ability.target(), caster, target)) return false;
                if (!reaches(ability, caster, target)) return false;
                tile = target.getPosition();
                if (from.distanceTo(tile) > ability.range() || !engine.senses(caster, target)) return false;
                if (from.distanceTo(tile) > 1 && !engine.lineOfSight(caster, target)) return false;
            }
            case CORPSE, SELECTION -> {
                return false;
            }
        }

        caster.startSkillCooldown(ability.id(), tick + ability.cooldownTicks());
        boolean wasStealthed = caster.has(Status.STEALTHED);
        caster.remove(Status.STEALTHED);
        engine.event(GameEvent.cast(caster, ability, target, tile));
        Resolution r = new Resolution(null, ability, caster, target, tile, wasStealthed);
        for (Effect effect : ability.effects()) r.resolve(effect);
        return true;
    }

    private boolean fits(Ability.Target kind, Unit caster, Unit target) {
        Sides sides = engine.sides();
        return switch (kind) {
            case ALLY -> sides.friendly(caster.allegiance(), target.allegiance());
            case ENEMY -> caster.isHostileTo(target, sides);
            case ENEMY_COMMANDER -> caster.isHostileTo(target, sides) && target.getType().isCommander();
            default -> false;
        };
    }

    /**
     * The melee rule for a single-target strike (structures-and-flight.md §3): an ability on an enemy with
     * range 1 or less is a blow, and reaches only what the caster could strike. Areas reach every elevation.
     */
    boolean reaches(Ability ability, Unit caster, Unit target) {
        boolean blow = ability.range() <= 1
                && (ability.target() == Ability.Target.ENEMY || ability.target() == Ability.Target.ENEMY_COMMANDER);
        return !blow || engine.canReach(caster, target);
    }

    private static boolean inRange(Player player, Ability ability, Unit caster, Position tile) {
        if (caster.getPosition().distanceTo(tile) <= ability.range()) return true;
        player.notice("Too far for " + ability.label() + ". Move within " + ability.range() + " tiles.");
        return false;
    }

    /**
     * One cast's effects, in order, sharing where the area is centred and what the cast placed. The
     * player is null for a creature's skill: nobody hears a notice, nothing counts against a legion cap.
     */
    private final class Resolution {
        private final Player player;
        private final Ability ability;
        private final Unit caster;
        private final Unit target;
        private final boolean wasStealthed;
        /** Areas centre here: the target tile, or the caster, wherever a dash left it. */
        private Position centre;
        private Unit summoned;

        Resolution(Player player, Ability ability, Unit caster, Unit target, Position tile, boolean wasStealthed) {
            this.player = player;
            this.ability = ability;
            this.caster = caster;
            this.target = target;
            this.wasStealthed = wasStealthed;
            boolean aimed = ability.target() == Ability.Target.TILE || ability.target() == Ability.Target.LINE;
            this.centre = aimed || target != null ? tile : caster.getPosition();
        }

        void resolve(Effect effect) {
            long tick = engine.getTick();
            switch (effect) {
                case Effect.Damage d -> {
                    int amount = wasStealthed ? d.amount() + d.amount() * d.stealthBonus() / 100 : d.amount();
                    for (Unit u : recipients(d)) engine.abilityDamage(caster, u, amount, d.element());
                }
                // A structure is never repaired or shielded (structures-and-flight.md §3).
                case Effect.Heal h -> recipients(h).stream().filter(u -> !u.getType().isStructure()).forEach(u -> u.heal(h.amount()));
                case Effect.Shield s -> recipients(s).stream().filter(u -> !u.getType().isStructure())
                        .forEach(u -> u.shield(s.amount(), tick + s.ticks(), s.breaks()));
                case Effect.Apply a -> {
                    for (Unit u : recipients(a)) {
                        if (a.afterTicks() > 0) {
                            engine.schedule(u, a.status(), a.magnitude(), a.ticks(), tick + a.afterTicks(), caster);
                        } else {
                            engine.applyStatus(u, a.status(), a.magnitude(), tick + a.ticks(), caster);
                        }
                    }
                }
                case Effect.Taunt t -> {
                    Unit taunter = t.towardSummoned() ? summoned : caster;
                    if (taunter == null) return;
                    for (Unit u : recipients(t)) engine.applyStatus(u, Status.TAUNTED, 0, tick + t.ticks(), taunter);
                }
                case Effect.Dash d -> dash(d);
                case Effect.Push p -> recipients(p).forEach(u -> push(u, p.tiles()));
                case Effect.Summon s -> summon(s);
                case Effect.Cleanse c -> recipients(c).forEach(Unit::cleanse);
                case Effect.ScatterCorpses sc -> engine.scatterCorpses(caster.getPosition(), sc.radius());
                case Effect.ResetCooldowns ignored -> {
                    if (player == null) {
                        caster.resetSkillCooldowns(ability.id(), tick);
                        return;
                    }
                    for (Ability other : player.commander().abilities()) {
                        if (!other.id().equals(ability.id())) player.clearCooldown(other.id());
                    }
                }
                case Effect.Reveal r -> {
                    // What a reveal shows is a player's sight; a creature has none to share.
                    if (player != null) {
                        engine.addReveal(new Visibility.Reveal(player.getId(), centre, ability.radius(), tick + r.ticks()));
                    }
                }
                case Effect.Native ignored -> { }
            }
        }

        private List<Unit> recipients(Effect effect) {
            Ability.Affects affects = effect.affects() != null ? effect.affects() : ability.affects();
            List<Unit> out = new ArrayList<>();
            if (ability.target() == Ability.Target.LINE && (affects == Ability.Affects.TARGET || affects == Ability.Affects.ENEMIES)) {
                // A beam is a blast, not a blow: it reaches the ground and the air alike.
                for (Position p : ray(caster.getPosition(), centre, ability.range())) {
                    for (Unit u : engine.unitsAt(p)) {
                        if (u.isAlive() && caster.isHostileTo(u, engine.sides())) out.add(u);
                    }
                }
                return out;
            }
            switch (affects) {
                case CASTER -> out.add(caster);
                case TARGET -> {
                    if (target != null) out.add(target);
                    else if (ability.target() == Ability.Target.SELF || ability.target() == Ability.Target.AROUND_SELF) out.add(caster);
                }
                case ENEMIES, OWN -> {
                    for (Unit u : engine.getUnits()) {
                        if (!u.isAlive() || u.getPosition().distanceTo(centre) > ability.radius()) continue;
                        if ((affects == Ability.Affects.OWN) == engine.sides().friendly(caster.allegiance(), u.allegiance())) out.add(u);
                    }
                }
            }
            out.removeIf(u -> !u.isAlive());
            return out;
        }

        /**
         * Along the path, at most {@code tiles} steps, in one tick, hitting each enemy passed beside
         * once. Over terrain it flies straight and lands on the nearest free tile. A flyer's dash is always
         * over terrain, and lands on the nearest tile free in the air (structures-and-flight.md §3).
         */
        private void dash(Effect.Dash d) {
            Position from = caster.getPosition();
            Position goal = target != null ? target.getPosition() : centre;
            Position landing;
            List<Position> passed = new ArrayList<>();
            // A defender held on the wall dashes along the rampart only, unless at a hostile within its descend,
            // which it may dash down to as a chase would come down (structures-and-flight.md §3 "Wall defenders").
            boolean kept = engine.heldOnWall(caster) && (target == null || !caster.isHostileTo(target, engine.sides())
                    || from.distanceTo(target.getPosition()) > caster.getType().descendRange);
            if (d.overTerrain() || caster.getType().movement == Movement.FLIES) {
                Position end = from;
                for (Position p : line(from, goal)) {
                    if (passed.size() >= d.tiles()) break;
                    passed.add(p);
                    end = p;
                }
                landing = end.equals(from) ? null : engine.landingNear(end, 2, caster.getType());
                if (kept && landing != null && engine.getMap().terrainAt(landing) != Terrain.RAMPART) landing = null;
            } else {
                landing = from;
                for (Position step : engine.pathFor(caster, goal)) {
                    if (passed.size() >= d.tiles() || !engine.isFree(step, caster.getType())) break;
                    if (kept && engine.getMap().terrainAt(step) != Terrain.RAMPART) break;
                    passed.add(step);
                    landing = step;
                }
                if (landing.equals(from) && from.distanceTo(goal) > 1) landing = null;
            }
            if (landing == null) {
                if (player != null) player.notice("No room to land.");
                return;
            }
            if (!landing.equals(from)) engine.place(caster, landing);
            caster.clearPath();  // the old route starts where it took off; walking on plans afresh
            caster.setPost(landing);  // an idle commander holds where it landed, not where it started
            centre = caster.getPosition();
            if (d.damage() <= 0) return;
            Set<Unit> hit = new LinkedHashSet<>();  // in the order they were passed, so a run repeats exactly
            for (Position p : passed) {
                for (Unit u : engine.getUnits()) {
                    if (u.isAlive() && caster.isHostileTo(u, engine.sides()) && u.getPosition().distanceTo(p) <= 1) hit.add(u);
                }
            }
            for (Unit u : hit) engine.abilityDamage(caster, u, d.damage(), Element.PHYSICAL);
        }

        /** Straight away from the caster, stopping at anything in the way in its own layer, or where it can't stand. */
        private void push(Unit unit, int tiles) {
            if (unit.getType().stationary || unit == caster) return;
            int dx = Integer.signum(unit.getPosition().x() - caster.getPosition().x());
            int dy = Integer.signum(unit.getPosition().y() - caster.getPosition().y());
            if (dx == 0 && dy == 0) return;
            Position to = unit.getPosition();
            // A climber on the wall is pushed along it or stops: never off it (structures-and-flight.md §4).
            boolean onWall = engine.elevation(unit) == Elevation.WALL;
            for (int i = 0; i < tiles; i++) {
                Position next = to.offset(dx, dy);
                if (!engine.isFree(next, unit.getType())) break;
                if (onWall && engine.getMap().terrainAt(next) != Terrain.RAMPART) break;
                to = next;
            }
            if (to.equals(unit.getPosition())) return;
            engine.place(unit, to);
            unit.clearPath();
        }

        private void summon(Effect.Summon s) {
            if (player == null) {
                summonForCreature(s);
                return;
            }
            if (caster.has(Status.SEALED)) {
                player.notice("You are sealed and cannot " + player.commander().verb().toLowerCase() + ".");
                return;
            }
            int placed = 0;
            for (int i = 0; i < s.count(); i++) {
                if (engine.legionSizeOf(player) >= player.legionCap()) break;
                Position spot = engine.freeTileNear(centre, 3, s.unit());
                if (spot == null) break;
                summoned = engine.summonFree(s.unit(), player, spot, s.ticks());
                placed++;
            }
            int lost = s.count() - placed;
            if (lost > 0) player.notice("Your legion is full: " + lost + " " + s.unit().label + " could not answer.");
        }

        /**
         * A creature's summon: with the caster's owner, at most {@code count}, no cap; those with no room
         * are lost, silently. The type is looked up by name so a creature summoned carries its own skills.
         */
        private void summonForCreature(Effect.Summon s) {
            if (caster.has(Status.SEALED)) return;
            UnitType type = UnitType.valueOf(s.unit().name());
            for (int i = 0; i < s.count(); i++) {
                Position spot = engine.freeTileNear(centre, 3, type);
                if (spot == null) return;
                summoned = engine.summonFree(type, caster.getOwnerId(), spot, s.ticks());
            }
        }
    }

    /**
     * A LINE's tiles: from {@code from} through {@code through} out to {@code range} tiles, walked as
     * {@code GameMap.hasLineOfSight} walks, stopping at the map's edge or the first tile that blocks ground
     * sight, a standing structure's cover included.
     * Aimed at a whole multiple of the step, so the walk passes through the tile aimed at.
     */
    List<Position> ray(Position from, Position through, int range) {
        int dx = through.x() - from.x(), dy = through.y() - from.y();
        int step = Math.max(Math.abs(dx), Math.abs(dy));
        List<Position> out = new ArrayList<>();
        if (step == 0) return out;
        int times = (range + step - 1) / step;
        for (Position p : line(from, from.offset(dx * times, dy * times))) {
            if (from.distanceTo(p) > range || !engine.getMap().inBounds(p) || engine.getMap().terrainAt(p).blocksSight
                    || engine.cover().blocks(p.x(), p.y())) break;
            out.add(p);
        }
        return out;
    }

    /** The tiles from {@code a} to {@code b}, excluding {@code a}, one step at a time. */
    static List<Position> line(Position a, Position b) {
        List<Position> out = new ArrayList<>();
        int dx = Math.abs(b.x() - a.x()), dy = -Math.abs(b.y() - a.y());
        int sx = a.x() < b.x() ? 1 : -1, sy = a.y() < b.y() ? 1 : -1;
        int err = dx + dy, x = a.x(), y = a.y();
        while (x != b.x() || y != b.y()) {
            int e2 = 2 * err;
            if (e2 >= dy) { err += dy; x += sx; }
            if (e2 <= dx) { err += dx; y += sy; }
            out.add(new Position(x, y));
        }
        return out;
    }
}
