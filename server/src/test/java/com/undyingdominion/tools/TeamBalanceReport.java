package com.undyingdominion.tools;

import com.undyingdominion.game.Ability;
import com.undyingdominion.game.Commander;
import com.undyingdominion.game.Duel;
import com.undyingdominion.game.Effect;
import com.undyingdominion.game.GameEvent;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.Roster;
import com.undyingdominion.game.TeamDuel;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

/**
 * The full 2v2 balance run (docs/design/teams.md §9 "TeamBalanceReport"), outside the gate. Every pair
 * of two PvP commanders is a team: C(19, 2) = 171. Each team plays 40 opponent teams drawn from a
 * fixed seed, never one sharing a commander with it, twice with the edges swapped: 13 680 team duels
 * under {@link com.undyingdominion.game.DuelBrain}. target/team-balance.md gets each team's win rate,
 * each commander's team rate beside its 1v1 rate, the hp each healer team's heals gave the partner,
 * and the heal ablation: each healer's duels fought again with a copy of its kit whose heals are 0.
 * Each of the five bands prints PASS or FAIL. Run it with {@code mvn test -Pbalance}.
 *
 * <p>A team's win rate counts every duel it fought, the ones it drew and the ones it was drawn for.
 * A draw counts half to each side.
 */
@Tag("balance")
class TeamBalanceReport {

    static final int OPPONENTS = 40;
    /** The fixed seed the opponent teams are drawn from. */
    static final long DRAW_SEED = 37;
    static final List<String> HEALERS = List.of("GROVE_ELDER", "SPRING_ELDER", "LIGHTWARD");

    /** One team duel: team {@code a} (by index) against team {@code b}, on {@code seed}. */
    private record Match(int a, int b, long seed) {}

    @Test
    void writeTheTeamMatrix() throws IOException {
        long started = System.nanoTime();
        List<Commander> roster = Roster.builtIn().pvp();
        int n = roster.size();
        List<int[]> teams = new ArrayList<>();
        for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) teams.add(new int[] {i, j});

        List<Match> matches = draw(teams);
        TeamDuel.Result[] results = fightAll(roster, teams, matches);
        double matrixSeconds = (System.nanoTime() - started) / 1e9;

        int t = teams.size();
        double[] teamWins = new double[t];
        int[] teamPlayed = new int[t];
        long[] teamHealed = new long[t];
        for (int k = 0; k < matches.size(); k++) {
            Match m = matches.get(k);
            TeamDuel.Result r = results[k];
            double a = r.winner() == 0 ? 1 : r.winner() == -1 ? 0.5 : 0;
            teamWins[m.a()] += a;
            teamWins[m.b()] += 1 - a;
            teamPlayed[m.a()]++;
            teamPlayed[m.b()]++;
            teamHealed[m.a()] += r.healedA();
            teamHealed[m.b()] += r.healedB();
        }
        double[] teamRate = new double[t];
        for (int k = 0; k < t; k++) teamRate[k] = teamWins[k] / teamPlayed[k];
        double[] commanderRate = commanderRates(n, teams, teamRate);
        double[] soloRate = soloRates(roster);

        // The ablation: each healer's duels again, with its heals at 0 on a copy of its kit.
        List<Integer> healers = HEALERS.stream().map(id -> indexOf(roster, id)).toList();
        double[] ablated = new double[n];
        double[] zeroedCasts = new double[n], zeroedEnergy = new double[n];
        for (int h : healers) {
            List<Commander> copy = new ArrayList<>(roster);
            copy.set(h, withoutHeals(roster.get(h)));
            List<Integer> involved = IntStream.range(0, matches.size())
                    .filter(k -> has(teams.get(matches.get(k).a()), h) || has(teams.get(matches.get(k).b()), h)).boxed().toList();
            int[] casts = new int[involved.size()], energy = new int[involved.size()];
            TeamDuel.Result[] again = fightAll(copy, teams, involved.stream().map(matches::get).toList(),
                    x -> zeroedHealCounter(roster.get(h).id(), casts, energy, x));
            zeroedCasts[h] = (double) IntStream.of(casts).sum() / involved.size();
            zeroedEnergy[h] = (double) IntStream.of(energy).sum() / involved.size();
            double[] wins = new double[t];
            int[] played = new int[t];
            for (int x = 0; x < involved.size(); x++) {
                Match m = matches.get(involved.get(x));
                double a = again[x].winner() == 0 ? 1 : again[x].winner() == -1 ? 0.5 : 0;
                wins[m.a()] += a;
                wins[m.b()] += 1 - a;
                played[m.a()]++;
                played[m.b()]++;
            }
            double sum = 0;
            int count = 0;
            for (int k = 0; k < t; k++) {
                if (!has(teams.get(k), h)) continue;
                sum += wins[k] / played[k];
                count++;
            }
            ablated[h] = sum / count;
        }
        double seconds = (System.nanoTime() - started) / 1e9;

        String reading = howToRead(roster, teams, matches, results, teamPlayed, teamHealed, healers, commanderRate,
                ablated, zeroedCasts, zeroedEnergy);
        String md = write(roster, teams, matches.size(), teamRate, teamPlayed, teamHealed, commanderRate, soloRate,
                healers, ablated, matrixSeconds, seconds, reading);
        Path out = Path.of("target", "team-balance.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, md);
        System.out.println(md);
    }

    /**
     * For each team in order, 40 opponent teams with no commander in common, drawn without repeats
     * from one fixed seed; each opponent twice, an odd seed then an even one, so the edges swap.
     */
    private static List<Match> draw(List<int[]> teams) {
        Random random = new Random(DRAW_SEED);
        List<Match> matches = new ArrayList<>();
        long seed = 1;
        for (int k = 0; k < teams.size(); k++) {
            List<Integer> open = new ArrayList<>();
            for (int o = 0; o < teams.size(); o++) {
                if (!shares(teams.get(k), teams.get(o))) open.add(o);
            }
            Collections.shuffle(open, random);
            for (int o : open.subList(0, OPPONENTS)) {
                matches.add(new Match(k, o, seed++));
                matches.add(new Match(k, o, seed++));
            }
        }
        return matches;
    }

    private static TeamDuel.Result[] fightAll(List<Commander> roster, List<int[]> teams, List<Match> matches) {
        return fightAll(roster, teams, matches, k -> (engine, units, hp) -> { });
    }

    /** Every match in parallel; {@code watchers} gives the k-th duel its watcher. */
    private static TeamDuel.Result[] fightAll(List<Commander> roster, List<int[]> teams, List<Match> matches,
                                              IntFunction<TeamDuel.Watcher> watchers) {
        TeamDuel.Result[] results = new TeamDuel.Result[matches.size()];
        IntStream.range(0, matches.size()).parallel().forEach(k -> {
            Match m = matches.get(k);
            int[] a = teams.get(m.a()), b = teams.get(m.b());
            results[k] = TeamDuel.fight(roster.get(a[0]), roster.get(a[1]), roster.get(b[0]), roster.get(b[1]), m.seed(),
                    watchers.apply(k));
        });
        return results;
    }

    /**
     * Counts, into slot {@code k}, the casts of a healing ability by the ablated healer and the energy
     * they cost: in the ablation the heal does nothing, but the brain still casts it.
     */
    private static TeamDuel.Watcher zeroedHealCounter(String healer, int[] casts, int[] energy, int k) {
        return (engine, units, hp) -> {
            for (GameEvent event : engine.getEvents()) {
                if (event.kind() != GameEvent.Kind.CAST) continue;
                Unit caster = units.get(event.a());
                Player player = caster == null ? null : engine.getPlayer(caster.getOwnerId());
                if (player == null || !player.commander().id().equals(healer)) continue;
                Ability ability = player.commander().ability(event.ability());
                if (ability == null || ability.effects().stream().noneMatch(e -> e instanceof Effect.Heal)) continue;
                casts[k]++;
                energy[k] += ability.cost();
            }
        };
    }

    /**
     * The "How to read this" section: three limits of the measurement, each with the numbers this run
     * measured, so a tuning task reads the bands for what they are.
     */
    private static String howToRead(List<Commander> roster, List<int[]> teams, List<Match> matches,
                                     TeamDuel.Result[] results, int[] teamPlayed, long[] teamHealed,
                                     List<Integer> healers, double[] commanderRate, double[] ablated,
                                     double[] zeroedCasts, double[] zeroedEnergy) {
        StringBuilder md = new StringBuilder("## How to read this\n\n");

        // 1. The drawing team is always team A, which joins first.
        double aWins = 0, aEast = 0, aWest = 0;
        int east = 0, west = 0;
        int[] asA = new int[teams.size()];
        for (int k = 0; k < matches.size(); k++) {
            Match m = matches.get(k);
            double a = results[k].winner() == 0 ? 1 : results[k].winner() == -1 ? 0.5 : 0;
            aWins += a;
            asA[m.a()]++;
            if (m.seed() % 2 != 0) {  // TeamDuel swaps the edges on odd seeds: team A starts east
                aEast += a;
                east++;
            } else {
                aWest += a;
                west++;
            }
        }
        double edge = aWins / matches.size() - 0.5;
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int k = 0; k < teams.size(); k++) {
            double bias = pct(edge * (asA[k] - (teamPlayed[k] - asA[k])) / teamPlayed[k]);
            low = Math.min(low, bias);
            high = Math.max(high, bias);
        }
        md.append(String.format(Locale.ROOT, "1. **Team A joins first, and the drawing team is always team A.** Team A won "
                        + "%.1f %% of the %d duels: %.1f %% starting on the east edge, %.1f %% on the west. The edge swap "
                        + "cancels the edge, not the order. Each team is team A in %d duels and team B in %d to %d, so its "
                        + "win rate carries a bias of %+.1f to %+.1f points from this alone.%n",
                pct(aWins / matches.size()), matches.size(), pct(aEast / east), pct(aWest / west),
                OPPONENTS * 2, IntStream.range(0, teams.size()).map(k -> teamPlayed[k] - asA[k]).min().orElse(0),
                IntStream.range(0, teams.size()).map(k -> teamPlayed[k] - asA[k]).max().orElse(0), low, high));

        // 2. Only heal effects are measured.
        md.append("2. **`healed` and the heal ablation see only `heal` effects.** Shields and regeneration are not "
                + "counted in band 5 and are left in place by the ablation (band 4). What each healer's kit has besides heals:\n");
        for (int h : healers) {
            Commander kit = roster.get(h);
            List<String> other = new ArrayList<>();
            for (Ability ability : kit.abilities()) {
                for (Effect effect : ability.effects()) {
                    if (effect instanceof Effect.Shield) other.add(ability.label() + " (shield)");
                    if (effect instanceof Effect.Apply a && a.status() == Status.REGEN) other.add(ability.label() + " (regen)");
                }
            }
            if (kit.passive() != null && kit.passive().status() == Status.REGEN) other.add(kit.passive().label() + " (regen passive)");
            long healed = 0, played = 0;
            for (int k = 0; k < teams.size(); k++) {
                if (!has(teams.get(k), h)) continue;
                healed += teamHealed[k];
                played += teamPlayed[k];
            }
            md.append(String.format(Locale.ROOT, "   - %s: %s. Its teams' `healed` is %.0f hp a duel; its ablation drop is %.1f points.%n",
                    kit.id(), other.isEmpty() ? "nothing" : String.join(", ", other), (double) healed / played,
                    pct(commanderRate[h]) - pct(ablated[h])));
        }

        // 3. The ablated brain still casts the zeroed heal.
        md.append("3. **In the ablation the brain still casts the zeroed heal**, spending energy and the cooldown on "
                + "nothing, so the drop measures \"a healer whose heals do nothing\" and overstates healing's share of the "
                + "team rate. Per ablated duel:\n");
        for (int h : healers) {
            md.append(String.format(Locale.ROOT, "   - %s: %.1f zeroed heal casts, %.0f energy.%n",
                    roster.get(h).id(), zeroedCasts[h], zeroedEnergy[h]));
        }
        return md.append('\n').toString();
    }

    /** Each commander's team rate: the mean of the rates of the 18 teams it's in. */
    private static double[] commanderRates(int n, List<int[]> teams, double[] teamRate) {
        double[] sum = new double[n];
        int[] count = new int[n];
        for (int k = 0; k < teams.size(); k++) {
            for (int c : teams.get(k)) {
                sum[c] += teamRate[k];
                count[c]++;
            }
        }
        double[] rate = new double[n];
        for (int c = 0; c < n; c++) rate[c] = sum[c] / count[c];
        return rate;
    }

    /** Each commander's 1v1 rate, as BalanceReport works it out: every pairing over its seeds. */
    private static double[] soloRates(List<Commander> roster) {
        int n = roster.size();
        double[][] wins = new double[n][n];
        IntStream.range(0, n * n).parallel().filter(p -> p / n < p % n).forEach(p -> {
            int i = p / n, j = p % n;
            double a = 0;
            for (int seed = 1; seed <= BalanceReport.SEEDS; seed++) {
                int winner = Duel.fight(roster.get(i), roster.get(j), seed).winner();
                a += winner == 0 ? 1 : winner == -1 ? 0.5 : 0;
            }
            wins[i][j] = a / BalanceReport.SEEDS;
            wins[j][i] = 1 - a / BalanceReport.SEEDS;
        });
        double[] rate = new double[n];
        for (int i = 0; i < n; i++) {
            double sum = 0;
            for (int j = 0; j < n; j++) if (j != i) sum += wins[i][j];
            rate[i] = sum / (n - 1);
        }
        return rate;
    }

    /** A test-only copy of the kit with every heal set to 0; everything else, costs and cooldowns too, as it was. */
    static Commander withoutHeals(Commander kit) {
        List<Ability> abilities = kit.abilities().stream().map(a -> new Ability(a.id(), a.label(), a.slot(), a.target(),
                a.cost(), a.cooldownTicks(), a.range(), a.radius(), a.affects(),
                a.effects().stream().map(e -> e instanceof Effect.Heal h ? (Effect) new Effect.Heal(0, h.affects()) : e).toList()))
                .toList();
        return new Commander(kit.id(), kit.name(), kit.title(), kit.role(), kit.blurb(), kit.unit(), kit.energy(), kit.verb(),
                kit.retinue(), kit.units(), abilities, kit.passive(), kit.campaignOnly(), kit.locked());
    }

    private static String write(List<Commander> roster, List<int[]> teams, int duels, double[] teamRate, int[] teamPlayed,
                                long[] teamHealed, double[] commanderRate, double[] soloRate, List<Integer> healers,
                                double[] ablated, double matrixSeconds, double seconds, String reading) {
        int n = roster.size();
        StringBuilder md = new StringBuilder("# Team balance report\n\n");
        md.append(String.format(Locale.ROOT, "%d teams, each against %d opponent teams (drawn from seed %d, no shared commander), "
                        + "twice with the edges swapped: %d team duels under DuelBrain on an open %d×%d map, "
                        + "plus each healer's duels again for the heal ablation. The %d duels took %.1f s; with the 1v1 rates "
                        + "and the ablation, %.1f s in all.%n%n",
                teams.size(), OPPONENTS, DRAW_SEED, duels, TeamDuel.SIZE, TeamDuel.SIZE, duels, matrixSeconds, seconds));

        md.append(reading);

        // The five bands.
        List<String> offCommanders = new ArrayList<>(), offHealers = new ArrayList<>(), offTeams = new ArrayList<>(),
                offAblation = new ArrayList<>(), offHealed = new ArrayList<>();
        for (int c = 0; c < n; c++) {
            if (commanderRate[c] < 0.40 || commanderRate[c] > 0.60) offCommanders.add(roster.get(c).id());
        }
        for (int h : healers) {
            if (commanderRate[h] < 0.48 || commanderRate[h] < soloRate[h]) offHealers.add(roster.get(h).id());
            if (pct(commanderRate[h]) - pct(ablated[h]) < 8) offAblation.add(roster.get(h).id());
        }
        int healerTeams = 0;
        for (int k = 0; k < teams.size(); k++) {
            if (teamRate[k] < 0.25 || teamRate[k] > 0.75) offTeams.add(name(roster, teams.get(k)));
            if (healerTeam(teams.get(k), healers)) {
                healerTeams++;
                if ((double) teamHealed[k] / teamPlayed[k] < 150) offHealed.add(name(roster, teams.get(k)));
            }
        }
        md.append("## Bands\n\n");
        band(md, "every commander's team rate 40–60 %", offCommanders, n);
        band(md, "every healer's team rate ≥ 48 % and ≥ its 1v1 rate", offHealers, healers.size());
        band(md, "every team's win rate 25–75 %", offTeams, teams.size());
        band(md, "heal ablation: each healer's team rate ≥ 8 points lower with heals at 0", offAblation, healers.size());
        band(md, "healed per healer team, mean per duel ≥ 150 hp", offHealed, healerTeams);

        md.append("\n## Commanders\n\n| Commander | Role | Team rate | 1v1 rate | 40–60 % |\n|---|---|---|---|---|\n");
        for (int c = 0; c < n; c++) {
            boolean ok = commanderRate[c] >= 0.40 && commanderRate[c] <= 0.60;
            md.append(String.format(Locale.ROOT, "| %s | %s | %.1f %% | %.1f %% | %s |%n", roster.get(c).id(), roster.get(c).role(),
                    pct(commanderRate[c]), pct(soloRate[c]), ok ? "PASS" : "FAIL"));
        }

        md.append("\n## Healers\n\n| Healer | Team rate | 1v1 rate | ≥ 48 % and ≥ 1v1 | Heals at 0 | Drop | ≥ 8 points |\n|---|---|---|---|---|---|---|\n");
        for (int h : healers) {
            boolean rateOk = commanderRate[h] >= 0.48 && commanderRate[h] >= soloRate[h];
            double drop = pct(commanderRate[h]) - pct(ablated[h]);
            md.append(String.format(Locale.ROOT, "| %s | %.1f %% | %.1f %% | %s | %.1f %% | %.1f | %s |%n", roster.get(h).id(),
                    pct(commanderRate[h]), pct(soloRate[h]), rateOk ? "PASS" : "FAIL", pct(ablated[h]), drop,
                    drop >= 8 ? "PASS" : "FAIL"));
        }

        md.append("\n## Healed per healer team\n\nThe hp the team's heals gave the partner's units, mean per duel.\n\n"
                + "| Team | Duels | Healed per duel | ≥ 150 hp |\n|---|---|---|---|\n");
        for (int k = 0; k < teams.size(); k++) {
            if (!healerTeam(teams.get(k), healers)) continue;
            double mean = (double) teamHealed[k] / teamPlayed[k];
            md.append(String.format(Locale.ROOT, "| %s | %d | %.0f | %s |%n", name(roster, teams.get(k)), teamPlayed[k], mean,
                    mean >= 150 ? "PASS" : "FAIL"));
        }

        md.append("\n## Teams\n\n| Team | Duels | Win rate | 25–75 % |\n|---|---|---|---|\n");
        for (int k = 0; k < teams.size(); k++) {
            boolean ok = teamRate[k] >= 0.25 && teamRate[k] <= 0.75;
            md.append(String.format(Locale.ROOT, "| %s | %d | %.1f %% | %s |%n", name(roster, teams.get(k)), teamPlayed[k],
                    pct(teamRate[k]), ok ? "PASS" : "FAIL"));
        }
        return md.toString();
    }

    private static void band(StringBuilder md, String check, List<String> off, int of) {
        md.append(String.format(Locale.ROOT, "- %s: %s", check, off.isEmpty() ? "PASS" : "FAIL"))
                .append(off.isEmpty() ? String.format(Locale.ROOT, " (%d of %d)%n", of, of)
                        : String.format(Locale.ROOT, " (%d of %d outside: %s)%n", off.size(), of, String.join(", ", off)));
    }

    private static double pct(double rate) {
        return rate * 100;
    }

    private static boolean healerTeam(int[] team, List<Integer> healers) {
        return healers.contains(team[0]) || healers.contains(team[1]);
    }

    private static boolean has(int[] team, int commander) {
        return team[0] == commander || team[1] == commander;
    }

    private static boolean shares(int[] a, int[] b) {
        return a[0] == b[0] || a[0] == b[1] || a[1] == b[0] || a[1] == b[1];
    }

    private static int indexOf(List<Commander> roster, String id) {
        for (int i = 0; i < roster.size(); i++) if (roster.get(i).id().equals(id)) return i;
        throw new IllegalStateException("no " + id + " in the roster");
    }

    private static String name(List<Commander> roster, int[] team) {
        return roster.get(team[0]).id() + " + " + roster.get(team[1]).id();
    }
}
