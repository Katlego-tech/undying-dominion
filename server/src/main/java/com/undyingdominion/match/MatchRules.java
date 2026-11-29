package com.undyingdominion.match;

/**
 * How a match is played (docs/design/matches.md §3): its length, the sudden-death cap, how long the
 * results stay up, who may start one, the rises each commander has, what a kill scores, and how long
 * the final-blow highlight lasts.
 */
public record MatchRules(int minutes, int suddenDeathMinutes, int resultsSeconds, int minPlayers,
                         int rises, int commanderPoints, int unitPoints, int highlightSeconds) {

    /** A match of this many minutes, everything else as the doc sets it. */
    public static MatchRules of(int minutes) {
        return new MatchRules(minutes, 3, 20, 2, 1, 5, 1, 4);
    }

    /** {@code kills} counts every enemy unit destroyed, commanders included. */
    public int score(int kills, int commanderKills) {
        return commanderKills * commanderPoints + (kills - commanderKills) * unitPoints;
    }
}
