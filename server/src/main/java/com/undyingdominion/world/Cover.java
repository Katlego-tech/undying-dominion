package com.undyingdominion.world;

/**
 * Tiles whose ground sight is blocked by something standing on them (a structure that
 * blocks sight). One per world, never saved: it is rebuilt from the standing structures.
 */
public final class Cover {
    /** Blocks nothing, and cannot be changed. */
    public static final Cover NONE = new Cover(0, 0);

    private final int width;
    private final int height;
    private final boolean[] blocked;

    public Cover(int width, int height) {
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Cover must be at least 0 x 0, got " + width + " x " + height);
        }
        this.width = width;
        this.height = height;
        this.blocked = new boolean[width * height];
    }

    public void block(Position p) {
        set(p, true);
    }

    public void clear(Position p) {
        set(p, false);
    }

    public boolean blocks(int x, int y) {
        return inBounds(x, y) && blocked[y * width + x];
    }

    private void set(Position p, boolean value) {
        if (!inBounds(p.x(), p.y())) {
            throw new IllegalArgumentException("Cover has no tile " + p);
        }
        blocked[p.y() * width + p.x()] = value;
    }

    private boolean inBounds(int x, int y) {
        return x >= 0 && x < width && y >= 0 && y < height;
    }
}
