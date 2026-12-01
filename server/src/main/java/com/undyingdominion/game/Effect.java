package com.undyingdominion.game;

/**
 * One thing an ability does, in the order the ability lists them. {@link #affects()} is null when the
 * effect lands on whoever the ability affects.
 */
public sealed interface Effect {

    Ability.Affects affects();

    /**
     * {@code stealthBonus}: extra damage, in percent, when the caster was stealthed as it cast.
     * {@code element}: what the hit is made of; {@code PHYSICAL} unless the roster says otherwise.
     */
    record Damage(int amount, int stealthBonus, Ability.Affects affects, Element element) implements Effect {
        public Damage(int amount, int stealthBonus, Ability.Affects affects) {
            this(amount, stealthBonus, affects, Element.PHYSICAL);
        }
    }

    record Heal(int amount, Ability.Affects affects) implements Effect {}

    /**
     * Absorbs the next {@code amount} damage for {@code ticks}. A new shield replaces a smaller one.
     * {@code breaks}: while it stands, damage of any other element is stopped whole and only this one
     * wears it away (a creature's ring, docs/design/creature-skills.md §6); null for a plain shield.
     */
    record Shield(int amount, int ticks, Ability.Affects affects, Element breaks) implements Effect {
        public Shield(int amount, int ticks, Ability.Affects affects) {
            this(amount, ticks, affects, null);
        }
    }

    /** {@code afterTicks}: applied that long after the cast, as Berserk's weakness is. */
    record Apply(Status status, int magnitude, int ticks, int afterTicks, Ability.Affects affects) implements Effect {}

    /** Points the taunted at the caster, or at the unit the same ability just summoned. */
    record Taunt(int ticks, boolean towardSummoned, Ability.Affects affects) implements Effect {}

    /** Moves the caster; resolves first, so later effects centre on the landing. */
    record Dash(int tiles, int damage, boolean overTerrain) implements Effect {
        @Override
        public Ability.Affects affects() {
            return null;
        }
    }

    record Push(int tiles, Ability.Affects affects) implements Effect {}

    /** {@code ticks} 0: the units stay; otherwise they crumble after that long. */
    record Summon(UnitType unit, int count, int ticks) implements Effect {
        @Override
        public Ability.Affects affects() {
            return null;
        }
    }

    record Cleanse(Ability.Affects affects) implements Effect {}

    /** Removes every corpse on the field within {@code radius} tiles of the caster, 0 for the whole map. Ossuaries keep theirs. */
    record ScatterCorpses(int radius) implements Effect {
        @Override
        public Ability.Affects affects() {
            return null;
        }
    }

    record ResetCooldowns() implements Effect {
        @Override
        public Ability.Affects affects() {
            return null;
        }
    }

    record Reveal(int ticks) implements Effect {
        @Override
        public Ability.Affects affects() {
            return null;
        }
    }

    /**
     * The necromancer's raise, Corpse Explosion and fuse, which keep their own commands and prices, and
     * THROW, Corpse Throw's longer reach for a stored corpse: a passive, never cast.
     */
    record Native(Kind kind) implements Effect {
        public enum Kind { RAISE, DETONATE, FUSE, THROW }

        @Override
        public Ability.Affects affects() {
            return null;
        }
    }
}
