package com.undyingdominion.world;

/** How high a unit stands. Derived from how it moves and the tile under it, never saved. */
public enum Elevation {
    GROUND,
    /** On a wall top. */
    WALL,
    /** In flight. */
    AIR;

    /** A flyer is in the air; a climber on a rampart is on the wall; everyone else is on the ground. */
    public static Elevation of(Movement movement, Terrain under) {
        if (movement == Movement.FLIES) return AIR;
        if (movement == Movement.CLIMBS && under == Terrain.RAMPART) return WALL;
        return GROUND;
    }
}
