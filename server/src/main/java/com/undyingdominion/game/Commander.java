package com.undyingdominion.game;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A character a player fields: their own unit, an energy pool named for them, a retinue they summon
 * or call, three abilities and a passive. All of it is data from {@code commanders/roster.json}.
 *
 * <p>{@code units} are the types only an ability places, such as a decoy; they can't be summoned.
 *
 * <p>{@code locked} names summons (unit type names) and abilities (ids) a campaign must teach before
 * they can be used, in roster order (docs/design/chapter-start.md). Only a campaign commander has any.
 */
public record Commander(String id, String name, String title, Role role, String blurb, UnitType unit,
                        String energy, String verb, List<UnitType> retinue, List<UnitType> units,
                        List<Ability> abilities, Passive passive, boolean campaignOnly,
                        Set<String> locked) {

    public enum Role { SUMMONER, CASTER, FRONT_LINE, FIGHTER, ASSASSIN, SUPPORT, NECROMANCER }

    public Commander {
        retinue = List.copyOf(retinue);
        units = List.copyOf(units);
        abilities = List.copyOf(abilities);
        locked = Collections.unmodifiableSet(new LinkedHashSet<>(locked));
    }

    /** A kit with nothing locked. */
    public Commander(String id, String name, String title, Role role, String blurb, UnitType unit,
                     String energy, String verb, List<UnitType> retinue, List<UnitType> units,
                     List<Ability> abilities, Passive passive, boolean campaignOnly) {
        this(id, name, title, role, blurb, unit, energy, verb, retinue, units, abilities, passive, campaignOnly, Set.of());
    }

    /** The ability with this id, or null if the kit has none. */
    public Ability ability(String id) {
        for (Ability ability : abilities) {
            if (ability.id().equals(id)) return ability;
        }
        return null;
    }
}
