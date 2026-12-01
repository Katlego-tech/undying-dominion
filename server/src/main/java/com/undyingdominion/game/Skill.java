package com.undyingdominion.game;

import java.util.List;

/**
 * A creature's skill: a roster.json ability, and when the creature's mind uses it
 * (docs/design/creature-skills.md §3, §6). {@code percent} is the health share for {@code HP_BELOW},
 * {@code once} spends the skill for good on its first cast (always so for {@code HP_BELOW}), and
 * {@code prefer} names the unit types it aims at first.
 */
public record Skill(Ability ability, When when, int percent, boolean once, List<String> prefer) {

    /** READY: whenever it's off cooldown. HP_BELOW: once health falls below {@code percent}. NO_SHIELD: while no shield stands. */
    public enum When { READY, HP_BELOW, NO_SHIELD }

    public Skill {
        prefer = List.copyOf(prefer);
    }

    /** Whether the skill aims at this type first: it's named in {@code prefer}, or is a variant of a summon entry named there. */
    public boolean prefers(UnitType type) {
        for (String name : prefer) {
            if (name.equals(type.name())) return true;
            for (UnitType variant : UnitType.valueOf(name).variants) {
                if (variant.name().equals(type.name())) return true;
            }
        }
        return false;
    }
}
