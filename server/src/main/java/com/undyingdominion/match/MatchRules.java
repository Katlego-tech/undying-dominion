package com.undyingdominion.match;

/**
 * How a match is played (docs/design/matches.md §3): its length, the sudden-death cap, how long the
 * results stay up, who may start one, the rises each commander has, what a kill scores, and how long
 * the final-blow highlight lasts; and, for teams (docs/design/teams.md §3), the team size and the
 * number of teams. A {@code teamSize} of 1 is every commander for themselves.
 */
public record MatchRules(int minutes, int suddenDeathMinutes, int resultsSeconds, int minPlayers,
                         int rises, int commanderPoints, int unitPoints, int highlightSeconds,
                         int teamSize, int teamCount) {

    /** The rules without teams: {@code teamSize} 1, {@code teamCount} 4. */
    public MatchRules(int minutes, int suddenDeathMinutes, int resultsSeconds, int minPlayers,
                      int rises, int commanderPoints, int unitPoints, int highlightSeconds) {
        this(minutes, suddenDeathMinutes, resultsSeconds, minPlayers, rises, commanderPoints, unitPoints,
                highlightSeconds, 1, Team.ALL.size());
    }

    /** A match of this many minutes, everything else as the doc sets it. */
    public static MatchRules of(int minutes) {
        return of(minutes, 1);
    }

    /** A match of this many minutes in teams of {@code teamSize} (1 to 4); 1 plays without teams. */
    public static MatchRules of(int minutes, int teamSize) {
        return new MatchRules(minutes, 3, 20, 2, 1, 5, 1, 4, teamSize, Team.ALL.size());
    }

    /** Whether players play in teams: a team size of 2 or more. */
    public boolean teams() {
        return teamSize >= 2;
    }

    /** {@code kills} counts every enemy unit destroyed, commanders included. */
    public int score(int kills, int commanderKills) {
        return commanderKills * commanderPoints + (kills - commanderKills) * unitPoints;
    }
}
