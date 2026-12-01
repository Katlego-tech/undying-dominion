package com.undyingdominion.story;

import java.util.OptionalLong;

/**
 * The fastest clear of each chapter, kept per campaign title and chapter id. This is the story's view
 * of the table, so {@code story/} never depends on {@code persistence/}. Both calls touch the disk, so
 * callers make them off the game loop; a store that can't be read or written throws an unchecked
 * exception.
 */
public interface BestTimes {

    /** The best clear of this chapter, in tenths of a second, or empty if it has never been won. */
    OptionalLong best(String campaign, String chapterId);

    /** Keeps the faster of this and the stored one; true if this one is now the best. One statement. */
    boolean offer(BestTime time);
}
