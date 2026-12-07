package com.undyingdominion.match;

import java.time.Instant;
import java.util.List;

/**
 * A match as recorded: where, when, how long, the winner ({@code null} for a draw; {@code Team Dusk} with
 * teams), every player's standing, and the team size it was played in (1 without teams, teams.md §6).
 */
public record MatchResult(String host, String map, Instant playedAt, int seconds, String winner, List<Standing> standings,
                          int teamSize) {

    public MatchResult {
        standings = List.copyOf(standings);
    }

    /** A match played without teams. */
    public MatchResult(String host, String map, Instant playedAt, int seconds, String winner, List<Standing> standings) {
        this(host, map, playedAt, seconds, winner, standings, 1);
    }
}
