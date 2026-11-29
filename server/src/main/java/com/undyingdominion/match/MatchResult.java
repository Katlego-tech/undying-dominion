package com.undyingdominion.match;

import java.time.Instant;
import java.util.List;

/** A match as recorded: where, when, how long, the winner ({@code null} for a draw) and every player's standing. */
public record MatchResult(String host, String map, Instant playedAt, int seconds, String winner, List<Standing> standings) {

    public MatchResult {
        standings = List.copyOf(standings);
    }
}
