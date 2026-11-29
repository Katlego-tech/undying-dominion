package com.undyingdominion.match;

/** Where the match was won by a fall: who fell, who landed it ({@code null} for nobody), the tile and the tick. */
public record FinalBlow(String victim, String by, int x, int y, long tick) {}
