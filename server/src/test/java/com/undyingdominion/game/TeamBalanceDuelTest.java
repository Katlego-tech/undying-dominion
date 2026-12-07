package com.undyingdominion.game;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The 2v2 balance smoke test in the gate (docs/design/teams.md §9 "The 2v2 balance check"): the team
 * harness works, and healers count. The full 171-team matrix is TeamBalanceReport's job.
 */
class TeamBalanceDuelTest {

    private static final int SEEDS = 3;
    private static final List<String> HEALERS = List.of("GROVE_ELDER", "SPRING_ELDER", "LIGHTWARD");
    private static final List<String> PARTNERS = List.of("BULWARK", "BERSERKER");
    private static final List<String> REFERENCE = List.of("HEXER", "SEER");

    private final Roster roster = Roster.builtIn();

    /**
     * Four fixed 2v2s × 3 seeds: each finishes inside 5 game-minutes (a team is put out before the
     * clock), and no hp is ever lost to a team-mate. Who is a team-mate comes from the duel's own
     * line-up (players A1, A2 against B1, B2), not from the engine's sides, so a harness that forgot to
     * put the players on teams fails here.
     */
    @Test
    void itRunsAndNoHpIsLostToATeamMate() {
        List<List<String>> duels = List.of(
                List.of("SPRING_ELDER", "BULWARK", "HEXER", "BERSERKER"),
                List.of("GROVE_ELDER", "BERSERKER", "HEXER", "SEER"),
                List.of("LIGHTWARD", "ELEMENTALIST", "WARLORD", "KNIFE"),
                List.of("SHADE", "PYRE_CHAMPION", "DAWN_RIDER", "WARD_MAGE"));
        List<String> friendlyHarm = new ArrayList<>();
        for (List<String> ids : duels) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                String label = ids + " seed " + seed;
                TeamDuel.Result result = fight(ids, seed, (engine, units, hp) -> checkNoFriendlyHarm(engine, units, hp, label, friendlyHarm));
                System.out.println("  " + label + ": " + result);
                assertTrue(result.ended(), label + " didn't finish inside 5 game-minutes: " + result);
            }
        }
        assertEquals(List.of(), friendlyHarm, "hp lost to a team-mate");
    }

    /** In SPRING_ELDER + BULWARK against HEXER + BERSERKER, the Spring Elder's heals reach the Bulwark's side on every seed. */
    @Test
    void healsCrossToTheTeamMate() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            TeamDuel.Result result = fight(List.of("SPRING_ELDER", "BULWARK", "HEXER", "BERSERKER"), seed, (e, u, h) -> { });
            System.out.println("  SPRING_ELDER + BULWARK vs HEXER + BERSERKER seed " + seed + ": " + result);
            assertTrue(result.healedA() > 0, "no heal crossed to the team-mate on seed " + seed + ": " + result);
        }
    }

    /** Each healer, with the Bulwark and then the Berserker, against HEXER + SEER, 3 seeds each: it wins at least one of its 6. */
    @Test
    void everyHealerWinsATeamDuel() {
        List<String> shutOut = new ArrayList<>();
        for (String healer : HEALERS) {
            int wins = 0;
            StringBuilder line = new StringBuilder(String.format("%-13s", healer));
            for (String partner : PARTNERS) {
                line.append("  + ").append(partner, 0, 4).append(' ');
                for (int seed = 1; seed <= SEEDS; seed++) {
                    TeamDuel.Result result = fight(List.of(healer, partner, REFERENCE.get(0), REFERENCE.get(1)), seed, (e, u, h) -> { });
                    if (result.winner() == 0) wins++;
                    line.append(result.winner() == 0 ? 'W' : result.winner() == 1 ? 'L' : 'D');
                }
            }
            System.out.println("  " + line + "  " + wins + "/" + PARTNERS.size() * SEEDS + " vs HEXER + SEER");
            if (wins == 0) shutOut.add(healer);
        }
        assertEquals(List.of(), shutOut, "healers that won none of their 6 against HEXER + SEER");
    }

    private TeamDuel.Result fight(List<String> ids, long seed, TeamDuel.Watcher watcher) {
        return TeamDuel.fight(roster.get(ids.get(0)), roster.get(ids.get(1)), roster.get(ids.get(2)), roster.get(ids.get(3)),
                seed, watcher);
    }

    /**
     * Every {@code ATTACK} this tick has an attacker and target on different teams, and every unit that
     * lost hp this tick was last hit by the other team (a unit that crumbles with its commander has no
     * hitter). A side is the team letter of the owning player's name in the line-up: A or B.
     */
    private static void checkNoFriendlyHarm(GameEngine engine, Map<Integer, Unit> units, Map<Integer, Integer> before,
                                            String label, List<String> harm) {
        for (GameEvent event : engine.getEvents()) {
            if (event.kind() != GameEvent.Kind.ATTACK) continue;
            Unit attacker = units.get(event.a()), target = units.get(event.b());
            if (attacker != null && target != null && side(engine, attacker.allegiance()) == side(engine, target.allegiance())) {
                harm.add(label + " tick " + engine.getTick() + ": " + attacker.getType() + " struck " + target.getType());
            }
        }
        for (Unit unit : units.values()) {
            Integer was = before.get(unit.getId());
            if (was == null || unit.getHp() >= was) continue;
            int by = unit.getLastHitByOwner();
            if (by != Unit.NEUTRAL && side(engine, by) == side(engine, unit.allegiance())) {
                harm.add(label + " tick " + engine.getTick() + ": " + unit.getType() + " of " + unit.getOwnerId()
                        + " lost " + (was - unit.getHp()) + " hp to owner " + by);
            }
        }
    }

    /** The owner's team in the line-up, 'A' or 'B', from its player name (A1, A2, B1, B2). */
    private static char side(GameEngine engine, int ownerId) {
        Player player = engine.getPlayer(ownerId);
        if (player == null) throw new AssertionError("owner " + ownerId + " isn't one of the four players");
        return player.getName().charAt(0);
    }
}
