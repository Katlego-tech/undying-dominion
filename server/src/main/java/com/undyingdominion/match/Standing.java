package com.undyingdominion.match;

/** One player's line in a match's results: their score, every enemy unit destroyed, the commanders among them, and whether they're still in. */
public record Standing(String name, int score, int kills, int commanderKills, boolean in) {}
