package com.undyingdominion.game;

import java.util.List;
import java.util.Map;

/**
 * A necromancer's resources, progression and score, as saved. {@code cooldowns} maps each ability id to
 * the tick it's ready again. Undelivered notices are not kept.
 */
public record PlayerState(int id, String name, String color, Integer necromancerId, long respawnAtTick,
                          int soul, int xp, int level, int kills, int deaths, List<UnitType> ossuary,
                          Map<String, Long> cooldowns) {

    public PlayerState {
        cooldowns = Map.copyOf(cooldowns);
    }

    /** A player from before cooldowns were saved: none were running. */
    public PlayerState(int id, String name, String color, Integer necromancerId, long respawnAtTick,
                       int soul, int xp, int level, int kills, int deaths, List<UnitType> ossuary) {
        this(id, name, color, necromancerId, respawnAtTick, soul, xp, level, kills, deaths, ossuary, Map.of());
    }

    /** A player from before the ossuary: they carried no corpses. */
    public PlayerState(int id, String name, String color, Integer necromancerId, long respawnAtTick,
                       int soul, int xp, int level, int kills, int deaths) {
        this(id, name, color, necromancerId, respawnAtTick, soul, xp, level, kills, deaths, List.of());
    }
}
