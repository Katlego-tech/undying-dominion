package com.undyingdominion.match;

/**
 * One player's line in a match's results: their score, every enemy unit destroyed, the commanders among
 * them, whether they're still in, and their team (0 with no teams, docs/design/teams.md §6).
 */
public record Standing(String name, int score, int kills, int commanderKills, boolean in, int team) {

    /** A line in a match without teams. */
    public Standing(String name, int score, int kills, int commanderKills, boolean in) {
        this(name, score, kills, commanderKills, in, 0);
    }
}
