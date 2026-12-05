package com.undyingdominion.match;

import java.util.List;

/**
 * One of a team match's four banners (docs/design/teams.md §3): its number (1 to 4), name and colour.
 * The colours are the player colours with gold skipped; GameEngine's {@code TEAM_COLORS} is held to
 * them by a test.
 */
public record Team(int number, String name, String color) {

    /** Dusk, Moss, Blood and Tide, numbered 1 to 4. */
    public static final List<Team> ALL = List.of(
            new Team(1, "Dusk", "#a78bfa"),
            new Team(2, "Moss", "#4ade80"),
            new Team(3, "Blood", "#f87171"),
            new Team(4, "Tide", "#22d3ee"));

    /** The team with this number, 1 to 4. */
    public static Team of(int number) {
        return ALL.get(number - 1);
    }
}
