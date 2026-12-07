package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * One 2v2 balance duel (docs/design/teams.md §9 "The 2v2 balance check"): two teams of two commanders,
 * each under its own {@link DuelBrain}, on an open 36×36 map with no wild creatures and no corpses,
 * scored as a team match. Each commander rises once; a team is out when both its commanders are out,
 * and the last team in wins. Otherwise, after five game-minutes, the higher team score wins (5 for
 * each enemy commander killed, 1 for any other enemy unit), and level scores go to what each team has
 * left, {@link Duel#value} summed over its two players.
 *
 * <p>It also measures {@code healed} (teams.md §9): the hp a team's heals restored to the team-mate's
 * units, not the healer's own. In a tick with one or more {@code CAST}s of an ability with a heal
 * effect, each unit of the caster's team-mate that a cast reached (its target, or within its radius of
 * the cast tile) counts its hp gained over that tick, <em>once</em>, however many casts reached it.
 * The gain is net for the tick: a regen tick in it counts, damage taken in it is taken off, and a unit
 * that lost hp counts nothing. Ticks with no heal cast count nothing, so regen and shields alone are
 * never {@code healed}. Teams are read from the duel's own player lists, not the engine's sides.
 */
public final class TeamDuel {

    /** Four commanders and their retinues need more room than {@link Duel#SIZE}. */
    public static final int SIZE = 36;
    public static final int LIMIT_TICKS = Duel.LIMIT_TICKS;
    public static final int RISES = Duel.RISES;
    public static final int TEAM_A = 1;
    public static final int TEAM_B = 2;

    /**
     * {@code winner} is 0 for team A, 1 for team B, -1 for a dead even finish. {@code ended} is true
     * when a team was put out before the clock ran down. {@code healedA} and {@code healedB} are the hp
     * each team's heals gave the team-mate's units.
     */
    public record Result(int winner, boolean ended, long ticks, int pointsA, int pointsB, int healedA, int healedB) {}

    /**
     * Called after every tick with the engine, every unit on the field before the tick (by id, those
     * that died in it included) and what each one's hp was then. For tests.
     */
    @FunctionalInterface
    public interface Watcher {
        void afterTick(GameEngine engine, Map<Integer, Unit> unitsBefore, Map<Integer, Integer> hpBefore);
    }

    private TeamDuel() {
    }

    /** Fights team A ({@code a1}, {@code a2}) against team B ({@code b1}, {@code b2}). */
    public static Result fight(Commander a1, Commander a2, Commander b1, Commander b2, long seed) {
        return fight(a1, a2, b1, b2, seed, (engine, units, hp) -> { });
    }

    /**
     * As {@link #fight(Commander, Commander, Commander, Commander, long)}, calling {@code watcher}
     * after every tick of the fight. The seed picks where each team starts, a few tiles in from
     * opposite edges, and odd seeds swap the edges; the second of each team joins beside the first
     * by the engine's own spawn (teams.md §5).
     */
    public static Result fight(Commander a1, Commander a2, Commander b1, Commander b2, long seed, Watcher watcher) {
        GameRules rules = GameRules.defaults().maxNeutrals(0).corpses(false).rises(RISES);
        GameEngine engine = new GameEngine(new GameMap(SIZE, SIZE, List.of()), rules, new Random(seed));
        Random starts = new Random(seed * 31 + 7);
        boolean swap = seed % 2 != 0;

        Player firstA = join(engine, "A1", a1, TEAM_A);
        place(engine, firstA, start(starts, swap));
        Player secondA = join(engine, "A2", a2, TEAM_A);
        Player firstB = join(engine, "B1", b1, TEAM_B);
        place(engine, firstB, start(starts, !swap));
        Player secondB = join(engine, "B2", b2, TEAM_B);

        List<Player> teamA = List.of(firstA, secondA), teamB = List.of(firstB, secondB);
        List<DuelBrain> brains = List.of(
                new DuelBrain(engine, firstA, teamB), new DuelBrain(engine, secondA, teamB),
                new DuelBrain(engine, firstB, teamA), new DuelBrain(engine, secondB, teamA));

        Map<Integer, Integer> teamOf = Map.of(firstA.getId(), TEAM_A, secondA.getId(), TEAM_A,
                firstB.getId(), TEAM_B, secondB.getId(), TEAM_B);
        int[] healed = new int[3];
        while (engine.getTick() < LIMIT_TICKS) {
            Map<Integer, Unit> unitsBefore = new HashMap<>();
            Map<Integer, Integer> before = new HashMap<>();
            for (Unit unit : engine.getUnits()) {
                unitsBefore.put(unit.getId(), unit);
                before.put(unit.getId(), unit.getHp());
            }
            for (DuelBrain brain : brains) brain.act();
            engine.tick();
            countHeals(engine, before, teamOf, healed);
            watcher.afterTick(engine, unitsBefore, before);
            boolean aOut = out(teamA), bOut = out(teamB);
            if (aOut || bOut) {
                int winner = aOut && bOut ? -1 : aOut ? 1 : 0;
                return new Result(winner, true, engine.getTick(), score(teamA), score(teamB), healed[TEAM_A], healed[TEAM_B]);
            }
        }
        int pointsA = score(teamA), pointsB = score(teamB);
        int winner = pointsA != pointsB ? (pointsA > pointsB ? 0 : 1) : tiebreak(engine, teamA, teamB);
        return new Result(winner, false, engine.getTick(), pointsA, pointsB, healed[TEAM_A], healed[TEAM_B]);
    }

    /** A team is out when both its commanders are: each has fallen once more than it may rise. */
    private static boolean out(List<Player> team) {
        return team.stream().allMatch(p -> p.getDeaths() > RISES);
    }

    /** The team score: 5 for each enemy commander a player killed, 1 for every other kill. */
    static int score(List<Player> team) {
        int score = 0;
        for (Player player : team) {
            int commanders = player.getCommanderKills();
            score += Duel.COMMANDER_POINTS * commanders + Duel.UNIT_POINTS * (player.getKills() - commanders);
        }
        return score;
    }

    private static int tiebreak(GameEngine engine, List<Player> teamA, List<Player> teamB) {
        double a = 0, b = 0;
        for (Player player : teamA) a += Duel.value(engine, player);
        for (Player player : teamB) b += Duel.value(engine, player);
        return a > b ? 0 : b > a ? 1 : -1;
    }

    /**
     * Adds this tick's heals that crossed to a team-mate: every unit of a caster's team-mate that a
     * healing cast reached this tick, counted once with its hp gained over the tick.
     */
    private static void countHeals(GameEngine engine, Map<Integer, Integer> before, Map<Integer, Integer> teamOf,
                                   int[] healed) {
        Map<Integer, Integer> reached = new HashMap<>();  // unit id -> the healing team
        for (GameEvent event : engine.getEvents()) {
            if (event.kind() != GameEvent.Kind.CAST) continue;
            Unit caster = engine.getUnit(event.a());
            if (caster == null) continue;
            Player player = engine.getPlayer(caster.getOwnerId());
            if (player == null) continue;
            Ability ability = player.commander().ability(event.ability());
            if (ability == null || ability.effects().stream().noneMatch(e -> e instanceof Effect.Heal)) continue;
            int team = teamOf.getOrDefault(player.getId(), 0);
            if (team == 0) continue;
            Position tile = new Position(event.x2(), event.y2());
            for (Unit unit : engine.getUnits()) {
                int owner = unit.getOwnerId();
                if (owner == player.getId() || teamOf.getOrDefault(owner, 0) != team) continue;
                boolean hit = unit.getId() == event.b()
                        || event.b() == 0 && unit.getPosition().distanceTo(tile) <= event.radius();
                if (hit) reached.put(unit.getId(), team);
            }
        }
        reached.forEach((id, team) -> {
            Unit unit = engine.getUnit(id);
            Integer was = before.get(id);
            if (unit != null && was != null && unit.isAlive() && unit.getHp() > was) healed[team] += unit.getHp() - was;
        });
    }

    /** A tile 3 to 7 in from the west or east edge, anywhere down the map but its last 3 rows. */
    private static Position start(Random random, boolean east) {
        int in = 3 + random.nextInt(5);
        return new Position(east ? SIZE - 1 - in : in, 3 + random.nextInt(SIZE - 6));
    }

    private static Player join(GameEngine engine, String name, Commander commander, int team) {
        int id = engine.allocatePlayerId();
        engine.sides().assign(id, team);
        engine.submit(new Command.Join(id, name, commander));
        engine.tick();
        return engine.getPlayer(id);
    }

    private static void place(GameEngine engine, Player player, Position at) {
        Unit unit = engine.commanderOf(player);
        Position spot = engine.freeTileNear(at, 3, unit.getType());
        engine.place(unit, spot);
        unit.orderIdle();
    }
}
