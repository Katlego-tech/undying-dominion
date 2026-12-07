package com.undyingdominion.game;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who is friendly to whom in one world (docs/design/teams.md §3 "Sides"). One per engine, because a
 * player's team is a fact about this world: an owner id alone can't say that players 1 and 3 are
 * team-mates.
 *
 * <p>With no {@link #assign} call and no {@link Unit#ALLY} units every owner is alone and
 * {@link #friendly} is {@code a == b}, so the free-for-all and a campaign without allies play exactly
 * as they did before teams.
 */
public final class Sides {

    /** The highest team number: Dusk, Moss, Blood and Tide. */
    private static final int TEAMS = 4;

    private final Map<Integer, Integer> teams = new ConcurrentHashMap<>();

    /** Puts a player on a team, 1 to 4. Called on the loop thread, before the player's join. */
    public void assign(int playerId, int team) {
        if (playerId <= 0) throw new IllegalArgumentException("Only a player has a team, not owner " + playerId + ".");
        if (team < 1 || team > TEAMS) throw new IllegalArgumentException("A team is 1 to " + TEAMS + ", not " + team + ".");
        teams.put(playerId, team);
    }

    /** The owner's team: 0 when never assigned, and for every owner ≤ 0 (the wild, allies, rivals). */
    public int teamOf(int ownerId) {
        return ownerId <= 0 ? 0 : teams.getOrDefault(ownerId, 0);
    }

    /**
     * Whether two owners are on one side: the same owner (rule 1), two players on one team (rule 2),
     * or the allies and any player (rule 3, docs/design/allies.md §3). Not transitive: two players can
     * both be friends with the allies and still be enemies, so it's a relation, not a side number.
     */
    public boolean friendly(int ownerA, int ownerB) {
        if (ownerA == ownerB) return true;
        if (ownerA == Unit.ALLY && ownerB > 0 || ownerA > 0 && ownerB == Unit.ALLY) return true;
        return ownerA > 0 && ownerB > 0 && teamOf(ownerA) != 0 && teamOf(ownerA) == teamOf(ownerB);
    }

    /** The other players on this player's team, in id order; empty with no team. */
    public Set<Integer> mates(int playerId) {
        int team = teamOf(playerId);
        if (team == 0) return Set.of();
        Set<Integer> mates = new TreeSet<>();
        teams.forEach((id, t) -> {
            if (t == team && id != playerId) mates.add(id);
        });
        return Collections.unmodifiableSet(mates);
    }
}
