package com.undyingdominion.match;

import com.undyingdominion.game.Commander;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameEvent;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Unit;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.net.ProtocolParser;
import com.undyingdominion.net.SeatTable;
import com.undyingdominion.net.SnapshotWriter;
import com.undyingdominion.persistence.MatchDao;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Runs matches on a Dominion started with {@code --match} (docs/design/matches.md): a lobby where
 * players gather and ready up, a timed match on a fresh world where every enemy unit destroyed
 * scores and each commander rises once, sudden death for a tie at the top, the results, and back to
 * the lobby.
 *
 * <p>Everything here runs on the game loop thread: from the tick listener (a match world advancing),
 * the step listener (counting the lobby and the results, which are paused), or tasks run on the loop.
 * Only {@link #phase}, {@link #headline} and {@link #modeEntry} are read from other threads.
 */
public final class MatchDirector {

    public enum Phase { LOBBY, RUNNING, SUDDEN_DEATH, OVER }

    /** What a moment in a match decides (§5, "Deciding the winner"). */
    enum Ending { PLAYING, LAST_STANDING, ON_SCORE, SUDDEN_DEATH, DRAW }

    /** A decision: the winner's name for a win; the contenders, or the players drawn, in standings order. */
    record Verdict(Ending ending, String winner, List<String> players) {}

    /** By score, then those still in, then by name (§6, {@code standings}). */
    static final Comparator<Standing> STANDINGS_ORDER = Comparator.comparingInt(Standing::score).reversed()
            .thenComparing(standing -> !standing.in())
            .thenComparing(Standing::name, String.CASE_INSENSITIVE_ORDER);

    /** Teams, each judged as one standing: by score, then those still in, then by number (teams.md §6, {@code teams}). */
    static final Comparator<Standing> TEAMS_ORDER = Comparator.comparingInt(Standing::score).reversed()
            .thenComparing(standing -> !standing.in())
            .thenComparingInt(Standing::team);

    static final String JOINS_CLOSED = "A match is under way. Join when it ends";
    static final String ALREADY_BEGUN = "The match has already begun";
    static final String PICK_FIRST = "Pick a commander first";
    static final String TOO_FEW = "A match needs at least 2 commanders";
    static final String TOO_FEW_TEAMS = "A match needs at least 2 teams";
    static final String UNDER_WAY = "A match is already under way";
    static final int RESULTS_LISTED = 10;
    static final String BACK_TO_LOBBY = "Back to the lobby. Ready up for the next match.";
    static final String TEAM_FULL = "That team is full";
    static final String TEAMS_OFF = "Teams are off in this match";
    static final String EVERY_TEAM_FULL = "Every team is full";

    private static final Logger log = LoggerFactory.getLogger(MatchDirector.class);

    /** A player's line while the match is on: their standing and the commander shown beside it. */
    private record Line(int id, Standing standing, String commander) {}

    /** A commander on the field at the end of the last tick, to tell where it fell. */
    private record Fielded(int unitId, Position at) {}

    private final GameMap homeMap;
    private final MatchRules rules;
    private final MatchDao results;
    private final String host;
    private final Random random;
    /** Set once by {@link #attach}, before the world's loop or any Gateway runs, and read from every thread. */
    private volatile GameServer server;

    private volatile Phase phase = Phase.LOBBY;
    private volatile String headline = "";
    /** A phase and its {@code endsIn}, published together each step with the headline. */
    private record Clock(Phase phase, Integer endsIn) {}

    /** The clock as of the last step, for {@link #modeEntry}, so its phase and endsIn always agree. */
    private volatile Clock published = new Clock(Phase.LOBBY, null);
    /** When the match or sudden-death clock runs out, in the match world's ticks. */
    private long phaseEndsAtTick = -1;
    private long startedAtTick;
    /** The results, and the highlight within them, counted in loop steps, since the world is paused. */
    private int overSteps;
    private int highlightSteps;
    private final Set<Integer> ready = new HashSet<>();
    private final Set<Integer> out = new HashSet<>();
    private final Set<Integer> contenders = new LinkedHashSet<>();
    private String winner;
    /** The winning team's number, with teams; null without, or on a draw. */
    private Integer winnerTeam;
    private boolean draw;
    private FinalBlow finalBlow;
    /** The win, told once the highlight has played. */
    private String announcement;
    /** Players who left the match, kept as they stood when they went. */
    private final Map<Integer, Line> leavers = new LinkedHashMap<>();
    private final Map<Integer, Integer> fallsSeen = new HashMap<>();
    private final Map<Integer, Fielded> fielded = new HashMap<>();
    /** Who was seated as the match began, by id, for a leaver whose join into it hadn't landed. */
    private final Map<Integer, Line> starting = new HashMap<>();
    /** Each seated player's team, 1 to {@code teamCount}, with teams on (docs/design/teams.md §4); empty without. */
    private final Map<Integer, Integer> teams = new HashMap<>();
    /** The teams told out this match, so each is told once. */
    private final Set<Integer> teamsOut = new HashSet<>();

    /** {@code host} names this Dominion in the results: its {@code --map} file's name. */
    public MatchDirector(GameMap homeMap, MatchRules rules, MatchDao results, String host, Random random) {
        this.homeMap = homeMap;
        this.rules = rules;
        this.results = results;
        this.host = host;
        this.random = random;
    }

    /** The lobby world, before any server exists. */
    public GameEngine firstEngine() {
        return lobbyWorld();
    }

    /**
     * Starts directing a world: the tick and step listeners, the match status, ready, the join gate. Called
     * before the world's loop starts and before a Gateway serves it, so no join, step or {@code GET /modes}
     * ever finds the world undirected.
     */
    public void attach(GameServer server) {
        if (server.isLooping()) {
            throw new IllegalStateException("A match director is attached before its world's loop starts");
        }
        this.server = server;
        server.setMatch(this::status);
        server.setReadyHandler(this::ready);
        server.setTeamHandler(this::team);
        server.setJoinGate(this::joinRefusal);
        // On the loop, in join order, so each joiner finds the teams as the joins before them left them.
        if (rules.teams()) server.addJoinListener(playerId -> server.runOnLoop(() -> assign(playerId)));
        // Out, and no team-mate still fighting: with teams of one, every player out (teams.md §5).
        server.setSeesAll(id -> isOut(id) && !teamIn(teamOf(id)));
        server.setMatchPause(() -> switch (phase) {
            case LOBBY -> "lobby";
            case OVER -> "over";
            case RUNNING, SUDDEN_DEATH -> null;
        });
        server.setMatchStart(this::start);
        server.setMatchResults(this::results);
        server.addTickListener(this::update);
        server.addStepListener(this::step);
        // The listener runs before the player's Leave is queued, so the task still finds them in the world.
        server.addLeaveListener(playerId -> server.runOnLoop(() -> left(playerId)));
        publishHeadline();
        log.info("Matches of {} on {}: the lobby is open", minutes(rules.minutes()), host);
    }

    /** A player readies up, or stands down, in the lobby. Loop thread, once their join has landed. */
    public void ready(int playerId, boolean ready) {
        Player player = server.engine().getPlayer(playerId);
        if (player == null) return;
        if (phase != Phase.LOBBY) {
            log.info("{} was refused ready: {}", player.getName(), ALREADY_BEGUN);
            server.sendTo(playerId, SnapshotWriter.error(ALREADY_BEGUN));
        } else if (ready && !player.hasPicked()) {
            log.info("{} was refused ready: {}", player.getName(), PICK_FIRST);
            server.sendTo(playerId, SnapshotWriter.error(PICK_FIRST));
        } else if (ready) {
            this.ready.add(playerId);
        } else {
            this.ready.remove(playerId);
        }
    }

    /**
     * A player moves to another team in the lobby (docs/design/teams.md §4), which clears their ready.
     * Loop thread, once their join has landed; a refusal is sent to them as {@code ready}'s are.
     */
    public void team(int playerId, int team) {
        Player player = server.engine().getPlayer(playerId);
        if (player == null) return;
        String refusal = !rules.teams() ? TEAMS_OFF
                : phase != Phase.LOBBY ? ALREADY_BEGUN
                : team < 1 || team > rules.teamCount() ? ProtocolParser.BAD_ARGUMENTS
                : teams.getOrDefault(playerId, 0) == team ? null
                : membersOf(team) >= rules.teamSize() ? TEAM_FULL
                : null;
        if (refusal != null) {
            log.info("{} was refused team: {}", player.getName(), refusal);
            server.sendTo(playerId, SnapshotWriter.error(refusal));
            return;
        }
        if (teams.getOrDefault(playerId, 0) == team) return;
        teams.put(playerId, team);
        ready.remove(playerId);
        log.info("{} moved to Team {}", player.getName(), Team.of(team).name());
    }

    /** The player's team, 1 to {@code teamCount}; 0 with no teams, or before their join is assigned one. */
    public int teamOf(int playerId) {
        return teams.getOrDefault(playerId, 0);
    }

    /** The host's {@code start}: begins the match from the lobby, ready or not. Loop thread; returns the console line. */
    public String start() {
        if (phase != Phase.LOBBY) return UNDER_WAY;
        if (seated() < rules.minPlayers()) return TOO_FEW;
        // The host may start uneven teams (teams.md §4), never one team alone.
        if (rules.teams() && teamSizes().size() < 2) return TOO_FEW_TEAMS;
        return begin();
    }

    public Phase phase() {
        return phase;
    }

    /**
     * The host's {@code results}: the last {@value #RESULTS_LISTED} recorded matches, oldest first so the
     * newest is the last printed (the dashboard's log pane shows the tail), each with when (with its zone),
     * map, length and winner (or draw), then every standing. Reads only the store, so it is
     * safe from any thread; GameServer runs it off the loop.
     */
    public String results() {
        List<MatchResult> recent;
        try {
            recent = results.recent(RESULTS_LISTED);
        } catch (RuntimeException e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return "The results could not be read: " + why;
        }
        if (recent.isEmpty()) return "No matches recorded.";
        DateTimeFormatter when = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault());
        StringBuilder text = new StringBuilder();
        for (MatchResult result : recent.reversed()) {
            if (!text.isEmpty()) text.append('\n');
            text.append(when.format(result.playedAt())).append(" · ").append(result.map()).append(" · ")
                    .append(result.seconds() / 60).append(':').append(String.format("%02d", result.seconds() % 60));
            // A team match says its team size after the length, and each standing its team (teams.md §6).
            boolean teams = result.teamSize() >= 2;
            if (teams) text.append(" · teams of ").append(result.teamSize());
            text.append(" · ").append(result.winner() == null ? "drawn" : result.winner() + " won");
            for (Standing s : teams ? byTeam(result.standings()) : result.standings()) {
                text.append("\n    ").append(s.name());
                if (teams && s.team() >= 1 && s.team() <= Team.ALL.size()) text.append(" · ").append(Team.of(s.team()).name());
                text.append(" · ").append(s.score())
                        .append(" · ").append(count(s.kills(), "kill"))
                        .append(" · ").append(count(s.commanderKills(), "commander"))
                        .append(" · ").append(s.in() ? "in" : "out");
            }
        }
        return text.toString();
    }

    /**
     * A team match's standings grouped by team: the teams in the order the state lists them (score, then
     * those with a member in, then number), each team's members in standings order.
     */
    static List<Standing> byTeam(List<Standing> standings) {
        Map<Integer, Integer> scores = new HashMap<>();
        Set<Integer> in = new HashSet<>();
        for (Standing s : standings) {
            scores.merge(s.team(), s.score(), Integer::sum);
            if (s.in()) in.add(s.team());
        }
        Comparator<Standing> teamOrder = Comparator.comparingInt((Standing s) -> scores.get(s.team())).reversed()
                .thenComparing(s -> !in.contains(s.team()))
                .thenComparingInt(Standing::team);
        return standings.stream().sorted(teamOrder.thenComparing(STANDINGS_ORDER)).toList();
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    /** Whether the player is out of this match, and so watches the whole map. Loop thread. */
    public boolean isOut(int playerId) {
        return out.contains(playerId);
    }

    /**
     * {@code Match · {phase} · {m:ss} · {leader} {score}}, for the dashboard; with teams the leader is the
     * leading team, {@code Team Dusk 12}. Safe from any thread.
     */
    public String headline() {
        return headline;
    }

    /**
     * This match world's entry in a hub's {@code GET /modes} (docs/design/modes.md §11.4): open exactly when
     * a join would be accepted, and otherwise the error that join would get. Safe from any thread.
     *
     * <p>The phase and {@code endsIn} here are the ones published at the end of the last loop step, so they
     * always agree with each other, but the phase can trail the live one by a step (0.1 s) when it has just
     * changed. The join gate reads the live phase, so a join made in that step can get an answer the entry
     * didn't predict; the title screen shows the server's refusal and fetches the entry again.
     */
    public JSONObject modeEntry() {
        Clock now = published;
        return modeEntry(now.phase(), rules.minutes(), server.joinedCount(), server.capacity(), now.endsIn());
    }

    static JSONObject modeEntry(Phase phase, int minutes, long players, int max, Integer endsIn) {
        String reason = phase != Phase.LOBBY ? JOINS_CLOSED : players >= max ? SeatTable.NO_SPACE : null;
        JSONObject entry = new JSONObject().put("id", "match").put("open", reason == null);
        if (reason != null) entry.put("reason", reason);
        return entry.put("phase", label(phase)).put("minutes", minutes).put("players", players).put("max", max)
                .put("endsIn", endsIn == null ? JSONObject.NULL : endsIn);
    }

    /** The join gate: closed while a match runs, and, with teams, once every team is full. Any thread. */
    private String joinRefusal() {
        if (phase != Phase.LOBBY) return JOINS_CLOSED;
        if (rules.teams() && server.joinedCount() >= (long) rules.teamSize() * rules.teamCount()) return EVERY_TEAM_FULL;
        return null;
    }

    /** The team a joiner is put on: the one with the fewest players, ties to the lowest number (§4). */
    static int smallestTeam(MatchRules rules, Map<Integer, Integer> teams) {
        int smallest = 1;
        int fewest = Integer.MAX_VALUE;
        for (int team = 1; team <= rules.teamCount(); team++) {
            int members = 0;
            for (int on : teams.values()) if (on == team) members++;
            if (members < fewest) {
                smallest = team;
                fewest = members;
            }
        }
        return smallest;
    }

    // ------------------------------------------------------------------ the rules, as tested in MatchDirectorTest

    /** Rises a player still has: one at the start, none once they have fallen, risen, or had it used up. */
    static int risesLeft(MatchRules rules, int risen, int fallen) {
        return Math.max(0, rules.rises() - Math.max(risen, fallen));
    }

    /** Whether a fall just now was the last: the commander is down and no rise is coming. */
    static boolean fallsOut(Player player) {
        return player.getNecromancerId() == null && player.getRespawnAtTick() < 0;
    }

    /** {@code A}, {@code A and B}, {@code A, B and C}. */
    static String names(List<String> names) {
        if (names.size() <= 1) return String.join("", names);
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    /** What the standings decide in this phase, in the order of §5. */
    static Verdict judge(Phase phase, List<Standing> standings, Set<String> contenders, boolean timeUp) {
        return judge(phase, standings, contenders, timeUp, STANDINGS_ORDER);
    }

    /** As above, over standings in this order: players', or teams' each judged as one (teams.md §5, "read as team"). */
    static Verdict judge(Phase phase, List<Standing> standings, Set<String> contenders, boolean timeUp,
                         Comparator<Standing> ordering) {
        List<Standing> order = standings.stream().sorted(ordering).toList();
        List<Standing> in = order.stream().filter(Standing::in).toList();
        if (phase == Phase.SUDDEN_DEATH) {
            List<Standing> fighting = in.stream().filter(s -> contenders.contains(s.name())).toList();
            if (fighting.size() == 1) return won(Ending.LAST_STANDING, fighting.getFirst());
            if (fighting.isEmpty()) return new Verdict(Ending.DRAW, null,
                    namesOf(order.stream().filter(s -> contenders.contains(s.name())).toList()));
            return timeUp ? new Verdict(Ending.DRAW, null, namesOf(fighting)) : new Verdict(Ending.PLAYING, null, List.of());
        }
        if (in.size() == 1) return won(Ending.LAST_STANDING, in.getFirst());
        if (!in.isEmpty() && !timeUp) return new Verdict(Ending.PLAYING, null, List.of());
        int top = order.isEmpty() ? 0 : order.getFirst().score();
        List<Standing> tied = order.stream().filter(s -> s.score() == top).toList();
        if (tied.size() == 1) return won(Ending.ON_SCORE, tied.getFirst());
        List<Standing> tiedIn = tied.stream().filter(Standing::in).toList();
        if (tiedIn.size() >= 2) return new Verdict(Ending.SUDDEN_DEATH, null, namesOf(tiedIn));
        if (tiedIn.size() == 1) return won(Ending.ON_SCORE, tiedIn.getFirst());
        return new Verdict(Ending.DRAW, null, namesOf(tied));
    }

    private static Verdict won(Ending ending, Standing winner) {
        return new Verdict(ending, winner.name(), List.of());
    }

    private static List<String> namesOf(List<Standing> standings) {
        return standings.stream().map(Standing::name).toList();
    }

    // ------------------------------------------------------------------ game loop thread

    /** After every tick of a match world: falls, then whatever they or the clock decide. */
    private void update(GameEngine engine) {
        if (phase == Phase.RUNNING || phase == Phase.SUDDEN_DEATH) {
            FinalBlow lastOut = null;
            for (Player player : engine.getPlayers()) {
                int seen = fallsSeen.getOrDefault(player.getId(), 0);
                for (int fall = seen + 1; fall <= player.getDeaths(); fall++) {
                    FinalBlow blow = fell(engine, player, fall == player.getDeaths() && fallsOut(player));
                    if (blow != null) lastOut = blow;
                }
                fallsSeen.put(player.getId(), player.getDeaths());
            }
            remember(engine);
            decide(engine, lastOut);
        }
    }

    /** Once per loop step, paused or not: the lobby starts when everyone's ready, the results count down. */
    private void step() {
        if (phase == Phase.LOBBY && everyoneReady()) {
            begin();
        } else if (phase == Phase.OVER) {
            if (highlightSteps > 0 && --highlightSteps == 0 && announcement != null) {
                announce(announcement);
                announcement = null;
            }
            if (--overSteps <= 0) toLobby();
        }
        publishHeadline();
    }

    private String begin() {
        int players = seated();
        GameEngine next = new GameEngine(homeMap, matchWorldRules(), random);
        if (rules.teams()) {
            // Before the swap: the joins it queues read each player's team for their colour and start. Every
            // seat it joins, including one whose join hasn't landed here yet: that one is assigned now, by the
            // join rule (§4), since its own assignment would come once the lobby has closed.
            for (int id : server.seatedIds()) {
                assign(id);
                if (teams.containsKey(id)) next.sides().assign(id, teams.get(id));
            }
        }
        int teamsPlaying = teamSizes().size();
        phase = Phase.RUNNING;
        ready.clear();
        clearMatch();
        // Until the joins into the match world land, a leaver is only in the lobby world.
        for (Player player : server.engine().getPlayers()) {
            Commander fielding = player.nextCommander() != null ? player.nextCommander() : player.commander();
            starting.put(player.getId(), new Line(player.getId(), new Standing(player.getName(), 0, 0, 0, false,
                    teamOf(player.getId())),
                    fielding.id()));
        }
        startedAtTick = next.getTick();
        phaseEndsAtTick = startedAtTick + (long) rules.minutes() * 60 * next.getRules().ticksPerSecond();
        server.replaceEngine(next, false);
        String begins = "The match begins: " + minutes(rules.minutes())
                + (rules.teams() ? ", " + teamsPlaying + " teams" : "") + ". Each commander rises once.";
        // The players' joins into the match world land with the next tick; tell them once they have.
        server.runAfterStep(() -> announce(begins));
        log.info("The match begins: {} players, {}", players, minutes(rules.minutes()));
        return begins;
    }

    /**
     * A commander fell. Returns the final blow when the fall put the player out, or null. Players
     * already out (everyone but the contenders in sudden death) fall without a word.
     */
    private FinalBlow fell(GameEngine engine, Player player, boolean last) {
        if (out.contains(player.getId())) return null;
        Fielded was = fielded.get(player.getId());
        GameEvent death = was == null ? null : engine.getEvents().stream()
                .filter(e -> e.kind() == GameEvent.Kind.DEATH && e.a() == was.unitId()).findFirst().orElse(null);
        int byPlayerId = death == null ? 0 : death.b();
        Position at = death != null ? new Position(death.x(), death.y()) : was != null ? was.at() : new Position(0, 0);
        return fell(player.getId(), byPlayerId, at.x(), at.y(), last);
    }

    private FinalBlow fell(int playerId, int byPlayerId, int x, int y, boolean last) {
        GameEngine engine = server.engine();
        String name = engine.getPlayer(playerId).getName();
        if (!last) {
            announce(name + " has fallen. One rise left.");
            return null;
        }
        out.add(playerId);
        announce(name + " has fallen and is out.");
        Player by = byPlayerId == 0 ? null : engine.getPlayer(byPlayerId);
        log.info("{} is out of the match{}", name, by == null ? "" : ", felled by " + by.getName());
        // With teams, only the fall that puts a whole team out can be the final blow.
        if (rules.teams()) {
            String teamLine = teamOut(playerId);
            if (teamLine == null) return null;
            announce(teamLine);
        }
        return new FinalBlow(name, by == null ? null : by.getName(), x, y, engine.getTick());
    }

    /**
     * With teams, the line telling that the player's going out just put their team out: {@code Team Moss is out.},
     * once per team per match; null when the team is still in, was already told out, or there are no teams.
     */
    private String teamOut(int playerId) {
        int team = teamOf(playerId);
        if (team == 0 || teamIn(team) || !teamsOut.add(team)) return null;
        log.info("Team {} is out of the match", Team.of(team).name());
        return "Team " + Team.of(team).name() + " is out.";
    }

    /** Whether any member of the team is still in this match. False for team 0 (no teams). Loop thread. */
    private boolean teamIn(int team) {
        if (team == 0) return false;
        // Every member the match began with, by the director's own record, so a join into the match world
        // that hasn't landed yet still counts; a leaver stays in it, out.
        for (Map.Entry<Integer, Integer> member : teams.entrySet()) {
            if (member.getValue() == team && !out.contains(member.getKey())) return true;
        }
        return false;
    }

    /** Whether the match goes on, goes to sudden death or is over. {@code lastOut} is this tick's final fall, if any. */
    private void decide(GameEngine engine, FinalBlow lastOut) {
        boolean timeUp = phaseEndsAtTick >= 0 && engine.getTick() >= phaseEndsAtTick;
        List<Line> lines = lines();
        // With teams, each team is judged as one standing, "player" read as "team" (teams.md §5).
        List<Standing> sides = rules.teams() ? teamStandings(lines) : lines.stream().map(Line::standing).toList();
        Set<String> contenderNames = new HashSet<>();
        for (Line line : lines) if (contenders.contains(line.id())) contenderNames.add(sideName(line.standing()));
        Verdict verdict = judge(phase, sides, contenderNames, timeUp, rules.teams() ? TEAMS_ORDER : STANDINGS_ORDER);
        String standing = rules.teams() ? "last team standing" : "last one standing";
        switch (verdict.ending()) {
            case PLAYING -> { }
            case SUDDEN_DEATH -> suddenDeath(stillIn(lines, verdict.players()), verdict.players(),
                    scoreOf(sides, verdict.players().getFirst()), standing);
            case LAST_STANDING -> finish(verdict.winner(), lastOut, verdict.winner() + " is the " + standing + ".");
            case ON_SCORE -> finish(verdict.winner(), null,
                    verdict.winner() + " wins the match with " + scoreOf(sides, verdict.winner()) + ".");
            case DRAW -> finish(null, null, "The match is drawn between " + names(verdict.players()) + ".");
        }
    }

    /** Each team that began with members as one standing: {@code Team Dusk}, the members' sum, in while any member is. */
    private static List<Standing> teamStandings(List<Line> lines) {
        Map<Integer, Standing> byTeam = new LinkedHashMap<>();
        for (Line line : lines) {
            Standing member = line.standing();
            Standing was = byTeam.get(member.team());
            byTeam.put(member.team(), was == null
                    ? new Standing("Team " + Team.of(member.team()).name(), member.score(), member.kills(),
                            member.commanderKills(), member.in(), member.team())
                    : new Standing(was.name(), was.score() + member.score(), was.kills() + member.kills(),
                            was.commanderKills() + member.commanderKills(), was.in() || member.in(), was.team()));
        }
        return new ArrayList<>(byTeam.values());
    }

    /** The name a standing is judged under: its team's with teams, else the player's own. */
    private String sideName(Standing standing) {
        return rules.teams() ? "Team " + Team.of(standing.team()).name() : standing.name();
    }

    /** The players still in on the named sides: the tied players, or the tied teams' members still in. */
    private List<Integer> stillIn(List<Line> lines, List<String> sides) {
        List<Integer> ids = new ArrayList<>();
        for (String side : sides) {
            for (Line line : lines) {
                if (line.standing().in() && sideName(line.standing()).equals(side)) ids.add(line.id());
            }
        }
        return ids;
    }

    /**
     * Time is up with the top score shared: only these play on, with no rises; everyone else is out.
     * {@code sides} are the tied players, or teams, level on {@code level}.
     */
    private void suddenDeath(List<Integer> tied, List<String> sides, int level, String standing) {
        GameEngine engine = server.engine();
        phase = Phase.SUDDEN_DEATH;
        contenders.clear();
        contenders.addAll(tied);
        phaseEndsAtTick = engine.getTick() + (long) rules.suddenDeathMinutes() * 60 * engine.getRules().ticksPerSecond();
        for (Player player : engine.getPlayers()) {
            player.useUpRises(rules.rises());
            if (contenders.contains(player.getId()) || out.contains(player.getId())) continue;
            out.add(player.getId());
            player.setRespawnAtTick(-1);
            for (Unit unit : engine.getUnits()) {
                if (unit.getOwnerId() == player.getId()) unit.collapse();
            }
        }
        announce("Time. " + names(sides) + " are level on " + level + ". Sudden death: no rises, " + standing + " wins.");
        log.info("Sudden death between {}", names(sides));
    }

    /** The match is over: recorded at once, the win told now or, after a final blow, once the highlight has played. */
    private void finish(String winner, FinalBlow blow, String notice) {
        GameEngine engine = server.engine();
        int perSecond = engine.getRules().ticksPerSecond();
        List<Line> lines = lines();
        phase = Phase.OVER;
        this.winner = winner;
        this.winnerTeam = null;
        if (rules.teams()) for (Team team : Team.ALL) if (("Team " + team.name()).equals(winner)) winnerTeam = team.number();
        this.draw = winner == null;
        this.finalBlow = blow;
        highlightSteps = blow == null ? 0 : rules.highlightSeconds() * perSecond;
        overSteps = highlightSteps + rules.resultsSeconds() * perSecond;
        if (highlightSteps > 0) announcement = notice;
        else announce(notice);
        log.info(notice);

        MatchResult result = new MatchResult(host, host, Instant.now(),
                (int) ((engine.getTick() - startedAtTick) / perSecond), winner,
                lines.stream().map(Line::standing).toList(), rules.teamSize());
        try {
            results.record(result);
        } catch (RuntimeException e) {
            log.warn("Could not record the match: {}", e.getMessage());
        }
    }

    /** A fresh lobby world, readiness reset, and everyone told. */
    private void toLobby() {
        phase = Phase.LOBBY;
        ready.clear();
        // Teams are kept for the next match; only those who left lose theirs.
        Set<Integer> staying = new HashSet<>();
        for (Player player : server.engine().getPlayers()) if (!leavers.containsKey(player.getId())) staying.add(player.getId());
        teams.keySet().retainAll(staying);
        clearMatch();
        server.replaceEngine(lobbyWorld(), false);
        server.runAfterStep(() -> announce(BACK_TO_LOBBY));
        log.info("Back to the lobby");
    }

    /** A joiner's team, once their seat is taken: in the lobby only, as the match fixes teams (§3). Loop thread. */
    private void assign(int playerId) {
        if (phase != Phase.LOBBY || teams.containsKey(playerId) || !server.isSeated(playerId)) return;
        int team = smallestTeam(rules, teams);
        teams.put(playerId, team);
        log.info("Player {} is on Team {}", playerId, Team.of(team).name());
    }

    /** The number of players on each team that has any, by team number. */
    private Map<Integer, Integer> teamSizes() {
        Map<Integer, Integer> sizes = new HashMap<>();
        for (int id : server.seatedIds()) {
            int team = teamOf(id);
            if (team != 0 && !leavers.containsKey(id)) sizes.merge(team, 1, Integer::sum);
        }
        return sizes;
    }

    /** Whether readiness alone may start these teams (§4): at least two with players, sizes within one. */
    static boolean fairTeams(Map<Integer, Integer> sizes) {
        if (sizes.size() < 2) return false;
        int least = sizes.values().stream().mapToInt(Integer::intValue).min().orElse(0);
        int most = sizes.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        return most - least <= 1;
    }

    private int membersOf(int team) {
        int members = 0;
        for (int on : teams.values()) if (on == team) members++;
        return members;
    }

    /** A seat gone for good. In a match, leaving counts as being out, and they keep the line they had. */
    private void left(int playerId) {
        ready.remove(playerId);
        if (phase == Phase.LOBBY) {
            teams.remove(playerId);
            return;
        }
        if (leavers.containsKey(playerId)) return;
        Player player = server.engine().getPlayer(playerId);
        if (player == null) {
            // The step the match began: their join into the match world hasn't landed, nor anyone's,
            // so they're kept as they started and this step's tick decides what their going means.
            Line started = starting.get(playerId);
            if (started == null || phase == Phase.OVER) return;
            boolean newlyOut = out.add(playerId);
            leavers.put(playerId, started);
            String teamLine = newlyOut ? teamOut(playerId) : null;
            // Told once the joins have landed, so the players are there to hear it, ahead of this tick's verdict.
            if (teamLine != null) server.runAfterStep(() -> announce(teamLine));
            return;
        }
        if (phase == Phase.OVER) {
            leavers.put(playerId, lineOf(player));
            return;
        }
        // Only a player still in can put their team out by going: one already out, or swept out by sudden
        // death (which tells no team line, teams.md §5), leaves without a word.
        boolean newlyOut = out.add(playerId);
        leavers.put(playerId, lineOf(player));
        String teamLine = newlyOut ? teamOut(playerId) : null;
        if (teamLine != null) announce(teamLine);
        decide(server.engine(), null);
    }

    private void clearMatch() {
        out.clear();
        teamsOut.clear();
        contenders.clear();
        leavers.clear();
        starting.clear();
        fallsSeen.clear();
        fielded.clear();
        winner = null;
        winnerTeam = null;
        draw = false;
        finalBlow = null;
        announcement = null;
        overSteps = 0;
        highlightSteps = 0;
    }

    /** Every commander on the field now, so a fall next tick can be placed. */
    private void remember(GameEngine engine) {
        fielded.clear();
        for (Player player : engine.getPlayers()) {
            Integer id = player.getNecromancerId();
            Unit commander = id == null ? null : engine.getUnit(id);
            if (commander != null) fielded.put(player.getId(), new Fielded(commander.getId(), commander.getPosition()));
        }
    }

    private boolean everyoneReady() {
        if (ready.isEmpty() || seated() < rules.minPlayers()) return false;
        if (rules.teams() && !fairTeams(teamSizes())) return false;
        for (Player player : server.engine().getPlayers()) {
            if (!server.isAway(player.getId()) && !ready.contains(player.getId())) return false;
        }
        return true;
    }

    private int seated() {
        int seated = 0;
        for (Player player : server.engine().getPlayers()) if (!leavers.containsKey(player.getId())) seated++;
        return seated;
    }

    private void announce(String notice) {
        for (Player player : server.engine().getPlayers()) player.notice(notice);
    }

    // ------------------------------------------------------------------ what players see

    /** The {@code match} object in this player's state (§6). */
    private JSONObject status(int playerId) {
        GameEngine engine = server.engine();
        Player me = engine.getPlayer(playerId);
        if (me == null) return null;
        List<Line> lines = lines();
        List<TeamLine> teamLines = teamLines(lines);
        List<Integer> teamOrder = teamLines.stream().map(t -> t.team().number()).toList();
        if (rules.teams()) {
            lines.sort(Comparator.comparingInt((Line line) -> {
                int at = teamOrder.indexOf(line.standing().team());
                return at < 0 ? teamOrder.size() : at;
            }).thenComparing(Line::standing, STANDINGS_ORDER));
        }
        JSONArray teamsJson = new JSONArray();
        for (TeamLine t : teamLines) {
            JSONArray members = new JSONArray();
            for (Line line : lines) if (line.standing().team() == t.team().number()) members.put(line.id());
            teamsJson.put(new JSONObject()
                    .put("team", t.team().number())
                    .put("name", t.team().name())
                    .put("color", t.team().color())
                    .put("score", t.score())
                    .put("in", t.in())
                    .put("members", members));
        }
        JSONArray standings = new JSONArray();
        for (Line line : lines) {
            Standing s = line.standing();
            standings.put(new JSONObject()
                    .put("id", line.id())
                    .put("name", s.name())
                    .put("team", s.team())
                    .put("score", s.score())
                    .put("kills", s.kills())
                    .put("commanderKills", s.commanderKills())
                    .put("in", s.in())
                    .put("ready", ready.contains(line.id()))
                    .put("away", !leavers.containsKey(line.id()) && server.isAway(line.id()))
                    .put("commander", line.commander() == null ? JSONObject.NULL : line.commander()));
        }
        JSONArray fighting = new JSONArray();
        if (phase == Phase.SUDDEN_DEATH) for (int id : contenders) if (!out.contains(id)) fighting.put(id);
        boolean over = phase == Phase.OVER;
        Integer endsIn = endsIn(engine);
        return new JSONObject()
                .put("phase", label(phase))
                .put("endsIn", endsIn == null ? JSONObject.NULL : endsIn)
                .put("minutes", rules.minutes())
                .put("teamSize", rules.teamSize())
                .put("you", new JSONObject()
                        .put("score", rules.score(me.getKills(), me.getCommanderKills()))
                        .put("risesLeft", risesLeft(rules, me.getRises(), me.getDeaths()))
                        .put("out", out.contains(playerId))
                        .put("ready", ready.contains(playerId))
                        .put("team", teamOf(playerId)))
                .put("teams", teamsJson)
                .put("standings", standings)
                .put("contenders", fighting)
                .put("winner", over && winner != null ? winner : JSONObject.NULL)
                .put("winnerTeam", over && winnerTeam != null ? winnerTeam : JSONObject.NULL)
                .put("draw", over && draw)
                .put("finalBlow", over && finalBlow != null ? blowJson(finalBlow) : JSONObject.NULL)
                .put("highlightFor", over ? seconds(highlightSteps, engine.getRules().ticksPerSecond()) : 0);
    }

    /** A team's line in the state: its score (the members' sum, leavers included) and whether any member is in. */
    private record TeamLine(Team team, int score, boolean in) {}

    /**
     * The {@code teams} in the state (teams.md §6): all four in the lobby, empty ones included; in a match,
     * those with members. By score, then those in, then number. None without teams.
     */
    private List<TeamLine> teamLines(List<Line> lines) {
        List<TeamLine> teamLines = new ArrayList<>();
        if (!rules.teams()) return teamLines;
        for (int number = 1; number <= rules.teamCount(); number++) {
            int score = 0;
            boolean in = false;
            boolean members = false;
            for (Line line : lines) {
                if (line.standing().team() != number) continue;
                members = true;
                score += line.standing().score();
                in |= line.standing().in();
            }
            if (members || phase == Phase.LOBBY) teamLines.add(new TeamLine(Team.of(number), score, in));
        }
        teamLines.sort(Comparator.comparingInt(TeamLine::score).reversed()
                .thenComparing(t -> !t.in())
                .thenComparingInt(t -> t.team().number()));
        return teamLines;
    }

    /** Whole seconds left in the phase; null in the lobby. */
    private Integer endsIn(GameEngine engine) {
        int perSecond = engine.getRules().ticksPerSecond();
        return switch (phase) {
            case LOBBY -> null;
            case RUNNING, SUDDEN_DEATH -> seconds(phaseEndsAtTick - engine.getTick(), perSecond);
            case OVER -> seconds(overSteps, perSecond);
        };
    }

    /** Every player's line, leavers included, in standings order. */
    private List<Line> lines() {
        List<Line> lines = new ArrayList<>();
        for (Player player : server.engine().getPlayers()) {
            if (!leavers.containsKey(player.getId())) lines.add(lineOf(player));
        }
        lines.addAll(leavers.values());
        lines.sort(Comparator.comparing(Line::standing, STANDINGS_ORDER));
        return lines;
    }

    private Line lineOf(Player player) {
        int score = rules.score(player.getKills(), player.getCommanderKills());
        Standing standing = new Standing(player.getName(), score, player.getKills(), player.getCommanderKills(),
                !out.contains(player.getId()), teamOf(player.getId()));
        return new Line(player.getId(), standing, commanderShown(player));
    }

    /**
     * In the lobby, no commander until one is picked, then the one picked for the match. Once a match
     * begins, the one fielded: the random kit the host's start left a player who never picked.
     */
    private String commanderShown(Player player) {
        if (phase != Phase.LOBBY) return player.commander().id();
        if (!player.hasPicked()) return null;
        return player.nextCommander() != null ? player.nextCommander().id() : player.commander().id();
    }

    private void publishHeadline() {
        GameEngine engine = server.engine();
        Integer endsIn = endsIn(engine);
        published = new Clock(phase, endsIn);
        int clock = endsIn == null ? rules.minutes() * 60 : endsIn;
        StringBuilder line = new StringBuilder("Match · ").append(label(phase))
                .append(" · ").append(clock / 60).append(':').append(String.format("%02d", clock % 60));
        List<Line> lines = lines();
        if (rules.teams()) {
            // The leading team among those with players: none until someone is seated, as without teams.
            Set<Integer> playing = new HashSet<>();
            for (Line seated : lines) playing.add(seated.standing().team());
            teamLines(lines).stream().filter(t -> playing.contains(t.team().number())).findFirst().ifPresent(leader ->
                    line.append(" · Team ").append(leader.team().name()).append(' ').append(leader.score()));
        } else if (!lines.isEmpty()) {
            Standing leader = lines.getFirst().standing();
            line.append(" · ").append(leader.name()).append(' ').append(leader.score());
        }
        headline = line.toString();
    }

    private GameRules matchWorldRules() {
        return GameRules.defaults().rises(rules.rises()).maxNeutrals(0).corpses(false);
    }

    /** The home map, paused, with rises unlimited as in any world but a match's. */
    private GameEngine lobbyWorld() {
        return new GameEngine(homeMap, GameRules.defaults().maxNeutrals(0).corpses(false), random);
    }

    private static JSONObject blowJson(FinalBlow blow) {
        return new JSONObject()
                .put("victim", blow.victim())
                .put("by", blow.by() == null ? JSONObject.NULL : blow.by())
                .put("x", blow.x())
                .put("y", blow.y())
                .put("tick", blow.tick());
    }

    private static int scoreOf(List<Standing> standings, String name) {
        for (Standing standing : standings) if (standing.name().equals(name)) return standing.score();
        return 0;
    }

    /** Ticks or steps as whole seconds, rounded up, so a clock reads 4 until it has truly run out. */
    private static int seconds(long count, int perSecond) {
        return (int) Math.max(0, (count + perSecond - 1) / perSecond);
    }

    private static String label(Phase phase) {
        return switch (phase) {
            case LOBBY -> "lobby";
            case RUNNING -> "running";
            case SUDDEN_DEATH -> "sudden-death";
            case OVER -> "over";
        };
    }

    private static String minutes(int minutes) {
        return minutes == 1 ? "1 minute" : minutes + " minutes";
    }
}
