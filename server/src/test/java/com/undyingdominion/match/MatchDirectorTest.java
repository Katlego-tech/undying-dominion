package com.undyingdominion.match;

import com.undyingdominion.game.Command;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Unit;
import com.undyingdominion.match.MatchDirector.Ending;
import com.undyingdominion.match.MatchDirector.Phase;
import com.undyingdominion.match.MatchDirector.Verdict;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.world.GameMap;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scoring, rise and winner rules of docs/design/matches.md §3 and §5, each as a table of
 * situations in and outcomes out. The flows over a real server are MatchAcceptanceTest's.
 */
class MatchDirectorTest {

    private static final MatchRules RULES = MatchRules.of(10);

    // ------------------------------------------------------------------ rules and score

    @Test
    void aMatchIsTimedAndScoredByTheRulesOfTheDoc() {
        MatchRules rules = MatchRules.of(7);
        assertEquals(new MatchRules(7, 3, 20, 2, 1, 5, 1, 4), rules);
    }

    @Test
    void teamsAreASettingOfTheRules() {
        assertEquals(new MatchRules(7, 3, 20, 2, 1, 5, 1, 4, 1, 4), MatchRules.of(7), "no teams, four banners");
        assertEquals(new MatchRules(7, 3, 20, 2, 1, 5, 1, 4, 3, 4), MatchRules.of(7, 3));
        assertFalse(MatchRules.of(7).teams());
        assertTrue(MatchRules.of(7, 2).teams());
        assertEquals(List.of("Dusk", "Moss", "Blood", "Tide"), Team.ALL.stream().map(Team::name).toList());
    }

    @Test
    void theEnginesTeamColoursAreTheTeams() {
        assertEquals(Team.ALL.stream().map(Team::color).toList(), GameEngine.TEAM_COLORS,
                "GameEngine colours players by team without depending on the match package");
    }

    @Test
    void readinessStartsTwoOrMoreTeamsWithinOneOfEachOther() {
        assertFalse(MatchDirector.fairTeams(Map.of()), "nobody");
        assertFalse(MatchDirector.fairTeams(Map.of(1, 2)), "one team alone");
        assertTrue(MatchDirector.fairTeams(Map.of(1, 2, 2, 2)), "two against two");
        assertTrue(MatchDirector.fairTeams(Map.of(1, 2, 2, 1)), "two against one");
        assertTrue(MatchDirector.fairTeams(Map.of(1, 1, 2, 1, 3, 1)), "three teams of one");
        assertFalse(MatchDirector.fairTeams(Map.of(1, 3, 4, 1)), "three against one waits for the host");
        assertFalse(MatchDirector.fairTeams(Map.of(1, 2, 2, 2, 3, 4)), "uneven by two anywhere");
    }

    @Test
    void aJoinerGoesToTheSmallestTeamTiesToTheLowest() {
        MatchRules rules = MatchRules.of(10, 2);
        Map<Integer, Integer> teams = new HashMap<>();
        assertEquals(1, MatchDirector.smallestTeam(rules, teams));
        teams.put(1, 1);
        teams.put(2, 2);
        assertEquals(3, MatchDirector.smallestTeam(rules, teams), "Blood before a second Dusk");
        teams.put(3, 3);
        teams.put(4, 4);
        teams.put(5, 1);
        teams.put(6, 3);
        assertEquals(2, MatchDirector.smallestTeam(rules, teams));
    }

    private record Scoring(int kills, int commanderKills, int score) {}

    @Test
    void aCommanderIsWorthFiveAndAnyOtherUnitOne() {
        List<Scoring> table = List.of(
                new Scoring(0, 0, 0),
                new Scoring(1, 0, 1),
                new Scoring(1, 1, 5),
                new Scoring(3, 1, 7),
                new Scoring(2, 2, 10),
                new Scoring(5, 0, 5),
                new Scoring(6, 1, 10));
        for (Scoring row : table) {
            assertEquals(row.score(), RULES.score(row.kills(), row.commanderKills()), row.toString());
        }
    }

    private record Rises(int risen, int fallen, int left) {}

    @Test
    void oneRiseIsLeftUntilTheFirstFallAndNoneAfter() {
        List<Rises> table = List.of(
                new Rises(0, 0, 1),   // at the start
                new Rises(0, 1, 0),   // down, the one rise still to come
                new Rises(1, 1, 0),   // risen once
                new Rises(1, 2, 0),   // out
                new Rises(1, 0, 0));  // sudden death used the rise up
        for (Rises row : table) {
            assertEquals(row.left(), MatchDirector.risesLeft(RULES, row.risen(), row.fallen()), row.toString());
        }
    }

    @Test
    void theFirstFallLeavesAPlayerInAndTheSecondPutsThemOut() {
        GameEngine engine = new GameEngine(new GameMap(20, 20, List.of()),
                GameRules.defaults().maxNeutrals(0).corpses(false).rises(1), new Random(3));
        Player vesper = join(engine, "Vesper");
        Player corvin = join(engine, "Corvin");

        fell(engine, vesper, corvin);
        assertFalse(MatchDirector.fallsOut(vesper), "a rise is still to come");
        for (int i = 0; i < engine.getRules().respawnTicks(); i++) engine.tick();
        fell(engine, vesper, corvin);
        assertTrue(MatchDirector.fallsOut(vesper), "the second fall is final");

        fell(engine, corvin, vesper);
        assertFalse(MatchDirector.fallsOut(corvin));
        Player ilsa = join(engine, "Ilsa");
        ilsa.useUpRises(engine.getRules().rises());
        fell(engine, ilsa, corvin);
        assertTrue(MatchDirector.fallsOut(ilsa), "in sudden death the first fall is final");
    }

    // ------------------------------------------------------------------ standings

    @Test
    void standingsGoByScoreThenWhoIsStillInThenName() {
        List<Standing> shuffled = List.of(
                new Standing("Ilsa", 3, 3, 0, false),
                new Standing("Vesper", 5, 1, 1, true),
                new Standing("Corvin", 3, 3, 0, true),
                new Standing("Bram", 3, 3, 0, true),
                new Standing("Ash", 9, 5, 1, false));
        List<String> order = new ArrayList<>();
        for (Standing standing : shuffled.stream().sorted(MatchDirector.STANDINGS_ORDER).toList()) order.add(standing.name());
        assertEquals(List.of("Ash", "Vesper", "Bram", "Corvin", "Ilsa"), order);
    }

    private record Names(List<String> names, String read) {}

    @Test
    void namesReadWithCommasAndAnAnd() {
        List<Names> table = List.of(
                new Names(List.of("Vesper"), "Vesper"),
                new Names(List.of("Corvin", "Vesper"), "Corvin and Vesper"),
                new Names(List.of("Vesper", "Corvin", "Ilsa"), "Vesper, Corvin and Ilsa"),
                new Names(List.of("A", "B", "C", "D"), "A, B, C and D"));
        for (Names row : table) assertEquals(row.read(), MatchDirector.names(row.names()), row.toString());
    }

    // ------------------------------------------------------------------ deciding the winner

    /** A moment in a match: the phase, every player's standing, the contenders, whether time is up; and what it decides. */
    private record Moment(String situation, Phase phase, List<Standing> standings, Set<String> contenders, boolean timeUp,
                          Ending ending, String winner, List<String> players) {}

    private static Standing in(String name, int score) {
        return new Standing(name, score, score, 0, true);
    }

    private static Standing out(String name, int score) {
        return new Standing(name, score, score, 0, false);
    }

    @Test
    void teamsAreJudgedAsOneInTheirOwnOrder() {
        List<Standing> teams = List.of(new Standing("Team Blood", 6, 0, 0, true, 3),
                new Standing("Team Dusk", 6, 0, 0, true, 1), new Standing("Team Moss", 2, 0, 0, true, 2));
        Verdict tied = MatchDirector.judge(Phase.RUNNING, teams, Set.of(), true, MatchDirector.TEAMS_ORDER);
        assertEquals(Ending.SUDDEN_DEATH, tied.ending());
        assertEquals(List.of("Team Dusk", "Team Blood"), tied.players(), "level teams by number, not by name");

        Verdict standing = MatchDirector.judge(Phase.SUDDEN_DEATH,
                List.of(new Standing("Team Dusk", 6, 0, 0, false, 1), new Standing("Team Blood", 6, 0, 0, true, 3)),
                Set.of("Team Dusk", "Team Blood"), false, MatchDirector.TEAMS_ORDER);
        assertEquals(new Verdict(Ending.LAST_STANDING, "Team Blood", List.of()), standing);
    }

    @Test
    void theWinnerIsDecidedInTheOrderOfTheDoc() {
        List<Moment> table = List.of(
                new Moment("two in, the clock running", Phase.RUNNING,
                        List.of(in("Vesper", 5), in("Corvin", 2)), Set.of(), false,
                        Ending.PLAYING, null, List.of()),
                new Moment("one left in beats a higher score held by someone out", Phase.RUNNING,
                        List.of(out("Corvin", 9), in("Vesper", 1)), Set.of(), false,
                        Ending.LAST_STANDING, "Vesper", List.of()),
                new Moment("one left in at time up is still last standing", Phase.RUNNING,
                        List.of(out("Corvin", 9), in("Vesper", 1), out("Ilsa", 0)), Set.of(), true,
                        Ending.LAST_STANDING, "Vesper", List.of()),
                new Moment("time up, one alone on the top score", Phase.RUNNING,
                        List.of(in("Vesper", 5), in("Corvin", 3)), Set.of(), true,
                        Ending.ON_SCORE, "Vesper", List.of()),
                new Moment("time up, the top score held alone by a player who is out", Phase.RUNNING,
                        List.of(out("Ilsa", 8), in("Vesper", 5), in("Corvin", 3)), Set.of(), true,
                        Ending.ON_SCORE, "Ilsa", List.of()),
                new Moment("time up, the top shared by two still in", Phase.RUNNING,
                        List.of(in("Vesper", 4), in("Corvin", 4), in("Ilsa", 1)), Set.of(), true,
                        Ending.SUDDEN_DEATH, null, List.of("Corvin", "Vesper")),
                new Moment("time up, the top shared by three, two still in", Phase.RUNNING,
                        List.of(in("Vesper", 4), out("Bram", 4), in("Corvin", 4)), Set.of(), true,
                        Ending.SUDDEN_DEATH, null, List.of("Corvin", "Vesper")),
                new Moment("time up, the top shared but only one of them in", Phase.RUNNING,
                        List.of(in("Vesper", 4), out("Corvin", 4), in("Ilsa", 1)), Set.of(), true,
                        Ending.ON_SCORE, "Vesper", List.of()),
                new Moment("time up, the top shared and none of them in", Phase.RUNNING,
                        List.of(out("Vesper", 4), out("Corvin", 4), in("Ilsa", 1), in("Bram", 0)), Set.of(), true,
                        Ending.DRAW, null, List.of("Corvin", "Vesper")),
                new Moment("everyone out at once: the score decides", Phase.RUNNING,
                        List.of(out("Vesper", 5), out("Corvin", 3)), Set.of(), false,
                        Ending.ON_SCORE, "Vesper", List.of()),
                new Moment("everyone out at once, level: a draw", Phase.RUNNING,
                        List.of(out("Vesper", 3), out("Corvin", 3)), Set.of(), false,
                        Ending.DRAW, null, List.of("Corvin", "Vesper")),
                new Moment("sudden death, both contenders in", Phase.SUDDEN_DEATH,
                        List.of(in("Vesper", 4), in("Corvin", 4), out("Ilsa", 1)), Set.of("Vesper", "Corvin"), false,
                        Ending.PLAYING, null, List.of()),
                new Moment("sudden death, one contender left in", Phase.SUDDEN_DEATH,
                        List.of(in("Vesper", 4), out("Corvin", 4), out("Ilsa", 1)), Set.of("Vesper", "Corvin"), false,
                        Ending.LAST_STANDING, "Vesper", List.of()),
                new Moment("sudden death is decided by who is in, not by score", Phase.SUDDEN_DEATH,
                        List.of(out("Vesper", 9), in("Corvin", 4), out("Ilsa", 1)), Set.of("Vesper", "Corvin"), false,
                        Ending.LAST_STANDING, "Corvin", List.of()),
                new Moment("sudden death runs out: a draw between the contenders still in", Phase.SUDDEN_DEATH,
                        List.of(in("Vesper", 4), in("Corvin", 4), in("Bram", 4), out("Ilsa", 4)),
                        Set.of("Vesper", "Corvin", "Bram", "Ilsa"), true,
                        Ending.DRAW, null, List.of("Bram", "Corvin", "Vesper")),
                new Moment("sudden death, the last contenders out at once: a draw between them", Phase.SUDDEN_DEATH,
                        List.of(out("Vesper", 4), out("Corvin", 4), out("Ilsa", 1)), Set.of("Vesper", "Corvin"), false,
                        Ending.DRAW, null, List.of("Corvin", "Vesper")));
        for (Moment row : table) {
            Verdict verdict = MatchDirector.judge(row.phase(), row.standings(), row.contenders(), row.timeUp());
            assertEquals(row.ending(), verdict.ending(), row.situation());
            assertEquals(row.winner(), verdict.winner(), row.situation());
            assertEquals(row.players(), verdict.players(), row.situation());
        }
    }

    // ------------------------------------------------------------------ the hub's GET /modes entry

    /** A moment in the match world, and the {@code match} entry GET /modes gives for it (modes.md §11.4). */
    private record Entry(String situation, Phase phase, long players, Integer endsIn, String json) {}

    @Test
    void theModesEntryFollowsThePhaseAsTheDocWritesIt() {
        List<Entry> table = List.of(
                new Entry("lobby", Phase.LOBBY, 1, null,
                        "{\"id\":\"match\",\"open\":true,\"phase\":\"lobby\",\"minutes\":10,\"players\":1,\"max\":8,\"endsIn\":null}"),
                new Entry("lobby, every seat taken", Phase.LOBBY, 8, null,
                        "{\"id\":\"match\",\"open\":false,\"reason\":\"No more space in this world\",\"phase\":\"lobby\",\"minutes\":10,\"players\":8,\"max\":8,\"endsIn\":null}"),
                new Entry("running", Phase.RUNNING, 3, 412,
                        "{\"id\":\"match\",\"open\":false,\"reason\":\"A match is under way. Join when it ends\",\"phase\":\"running\",\"minutes\":10,\"players\":3,\"max\":8,\"endsIn\":412}"),
                new Entry("sudden-death", Phase.SUDDEN_DEATH, 3, 95,
                        "{\"id\":\"match\",\"open\":false,\"reason\":\"A match is under way. Join when it ends\",\"phase\":\"sudden-death\",\"minutes\":10,\"players\":3,\"max\":8,\"endsIn\":95}"),
                new Entry("over", Phase.OVER, 3, 21,
                        "{\"id\":\"match\",\"open\":false,\"reason\":\"A match is under way. Join when it ends\",\"phase\":\"over\",\"minutes\":10,\"players\":3,\"max\":8,\"endsIn\":21}"));
        for (Entry row : table) {
            JSONObject entry = MatchDirector.modeEntry(row.phase(), RULES.minutes(), row.players(), 8, row.endsIn());
            JSONObject expected = new JSONObject(row.json());
            assertTrue(expected.similar(entry), row.situation() + ": " + entry);
            assertEquals(expected.keySet(), entry.keySet(), row.situation());
        }
    }

    @Test
    void aDirectorBeforeItsWorldStartsGivesTheOpenLobby() {
        MatchDirector director = new MatchDirector(new GameMap(20, 20, List.of()), RULES, null, "default", new Random(3));
        GameServer world = new GameServer(director.firstEngine(), 8).mode("match");
        director.attach(world);
        JSONObject expected = new JSONObject(
                "{\"id\":\"match\",\"open\":true,\"phase\":\"lobby\",\"minutes\":10,\"players\":0,\"max\":8,\"endsIn\":null}");
        assertTrue(expected.similar(director.modeEntry()), director.modeEntry().toString());
    }

    @Test
    void aDirectorIsAttachedBeforeItsWorldRuns() {
        MatchDirector director = new MatchDirector(new GameMap(20, 20, List.of()), RULES, null, "default", new Random(3));
        GameServer world = new GameServer(director.firstEngine(), 8).mode("match");
        world.startLoop();
        try {
            assertThrows(IllegalStateException.class, () -> director.attach(world),
                    "a running world could step, or take a join, before it had a director");
        } finally {
            world.stop();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Player join(GameEngine engine, String name) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name));
        engine.tick();
        return engine.getPlayer(id);
    }

    private static void fell(GameEngine engine, Player victim, Player by) {
        Unit commander = engine.getUnit(victim.getNecromancerId());
        commander.takeDamage(1_000_000, by.getId());
        engine.tick();
    }
}
