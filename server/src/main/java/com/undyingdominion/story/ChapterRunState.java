package com.undyingdominion.story;

import java.util.List;

/**
 * A chapter's progress, as saved: which creatures it brought, which triggers have fired (as indices
 * into the chapter's triggers), what it has seen and counted, whether it is over, and which pickups have
 * been taken (as indices into the chapter's pickups, one per tile, in file order). The stage of a chain
 * (docs/design/allies.md §6 Save format): which objective is current, the tick it began, the kills since,
 * and how many it needs ({@code -1}: resolved again at the next update).
 */
public record ChapterRunState(long startTick, List<Integer> creatures, List<Integer> firedTriggers,
                              List<String> seenTypes, List<String> pendingLines, int kills,
                              boolean bossSeen, ChapterRun.Outcome outcome, List<Integer> takenPickups,
                              int objectiveIndex, long stageStartTick, int stageKills, int stageTarget) {

    public ChapterRunState {
        takenPickups = List.copyOf(takenPickups);
    }

    /**
     * A run saved before chains: its first objective, begun at the chapter's start, every kill its own,
     * and its target resolved again. That is exactly a one-objective chapter from today.
     */
    public ChapterRunState(long startTick, List<Integer> creatures, List<Integer> firedTriggers,
                           List<String> seenTypes, List<String> pendingLines, int kills,
                           boolean bossSeen, ChapterRun.Outcome outcome, List<Integer> takenPickups) {
        this(startTick, creatures, firedTriggers, seenTypes, pendingLines, kills, bossSeen, outcome, takenPickups,
                0, startTick, kills, -1);
    }

    /** A chapter with no pickups taken. */
    public ChapterRunState(long startTick, List<Integer> creatures, List<Integer> firedTriggers,
                           List<String> seenTypes, List<String> pendingLines, int kills,
                           boolean bossSeen, ChapterRun.Outcome outcome) {
        this(startTick, creatures, firedTriggers, seenTypes, pendingLines, kills, bossSeen, outcome, List.of());
    }
}
