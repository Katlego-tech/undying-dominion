package com.undyingdominion.story;

import java.time.Instant;

/**
 * One clear of a chapter: how long it took in tenths of a second of game time, and who was playing,
 * in seat order, joined by {@code ", "}.
 */
public record BestTime(String campaign, String chapterId, long tenths, String players, Instant setAt) {
}
