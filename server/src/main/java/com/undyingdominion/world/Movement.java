package com.undyingdominion.world;

/** How a unit gets about: which tiles it may stand on and route over. */
public enum Movement {
    /** Walks: walkable terrain only. Every unit before flight and walls. */
    GROUND,
    /** Walks, and climbs onto wall tops ({@link Terrain#RAMPART}). */
    CLIMBS,
    /** Flies: any in-bounds tile, whatever its terrain. */
    FLIES;

    /** Whether a unit that moves this way may stand on {@code terrain}. */
    public boolean canStand(Terrain terrain) {
        return switch (this) {
            case GROUND -> terrain.walkable;
            case CLIMBS -> terrain.walkable || terrain == Terrain.RAMPART;
            case FLIES -> true;
        };
    }
}
