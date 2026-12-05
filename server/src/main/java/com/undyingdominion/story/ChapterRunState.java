package com.undyingdominion.story;

import java.util.List;

/**
 * A chapter's progress, as saved: which creatures it brought, which triggers have fired (as indices
 * into the chapter's triggers), what it has seen and counted, whether it is over, and which pickups have
 * been taken (as indices into the chapter's pickups, one per tile, in file order).
 */
public record ChapterRunState(long startTick, List<Integer> creatures, List<Integer> firedTriggers,
                              List<String> seenTypes, List<String> pendingLines, int kills,
                              boolean bossSeen, ChapterRun.Outcome outcome, List<Integer> takenPickups) {

    public ChapterRunState {
        takenPickups = List.copyOf(takenPickups);
    }

    /** A chapter with no pickups taken. */
    public ChapterRunState(long startTick, List<Integer> creatures, List<Integer> firedTriggers,
                           List<String> seenTypes, List<String> pendingLines, int kills,
                           boolean bossSeen, ChapterRun.Outcome outcome) {
        this(startTick, creatures, firedTriggers, seenTypes, pendingLines, kills, bossSeen, outcome, List.of());
    }
}
