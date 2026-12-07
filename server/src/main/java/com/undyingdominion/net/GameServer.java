package com.undyingdominion.net;

import com.undyingdominion.Logs;
import com.undyingdominion.game.Ability;
import com.undyingdominion.game.Command;
import com.undyingdominion.game.Commander;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Roster;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Hosts one Dominion: runs the game loop, serves the browser client, and speaks the WebSocket
 * protocol to players and bots.
 *
 * <p>The engine is only ever touched from the loop thread. Network threads hand it commands through
 * its queue, and anything else that needs the engine (the admin console) is run on the loop with
 * {@link #runOnLoop}.
 */
public class GameServer {

    private static final Logger log = LoggerFactory.getLogger(GameServer.class);

    /** How long an away player's place is kept unless the server is told otherwise. */
    public static final Duration DEFAULT_GRACE = Duration.ofSeconds(30);
    private volatile GameEngine engine;
    private volatile JSONObject story;

    private final Map<String, ClientConnection> connections = new ConcurrentHashMap<>();
    /** Every joined player's place, connected or away. Its lock also covers swapping the engine. */
    private final SeatTable seats;
    private final Queue<Runnable> loopTasks = new ConcurrentLinkedQueue<>();
    /** Run after the step's tick (or admit), when joins queued alongside them have been applied. */
    private final Queue<Runnable> afterStepTasks = new ConcurrentLinkedQueue<>();
    private final AtomicReference<String> worldJson = new AtomicReference<>("{}");
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "game-loop"));

    private final List<Consumer<GameEngine>> tickListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> stepListeners = new CopyOnWriteArrayList<>();
    private final List<IntConsumer> joinListeners = new CopyOnWriteArrayList<>();
    private final List<IntConsumer> leaveListeners = new CopyOnWriteArrayList<>();
    private volatile double lastTickMillis;
    /** A step slower than this is logged (docs/design/logging.md §6), at most once per {@link #SLOW_STEP_QUIET_NANOS}. */
    static final long SLOW_STEP_MILLIS = 100;
    private static final long SLOW_STEP_QUIET_NANOS = 10_000_000_000L;
    /** When a slow step was last logged, by {@link System#nanoTime}; loop thread only. */
    private long slowStepLoggedAt;
    private boolean slowStepLogged;
    /** The longest a command, a reason or a cause from a client is kept in a log line. */
    private static final int LOGGED_TEXT = 120;

    /** Who paused the world: a player's id, {@link #HOST}, or null while it runs. Loop thread only. */
    private Integer pausedBy;
    private String pausedByName;
    /** Players with a story card open. A lone player reading pauses the world. Loop thread only. */
    private final Set<Integer> reading = new HashSet<>();
    private volatile JSONObject pause;
    private static final int HOST = -1;
    private volatile SaveHandler saveHandler;
    /** A campaign's move on to its next arc: null when it moved on, else the refusal. Null outside a campaign. */
    private volatile Supplier<String> nextArcHandler;
    /** The refusal of {@code next-arc} in a world with no story to continue (docs/design/modes.md §12.2). */
    static final String NO_NEXT_ARC = "There is no next arc";
    /** True while a resumed game waits for its first join. */
    private volatile boolean held;
    /** What the last engine swap queued for each player, for a second swap before it lands. Under the seats lock. */
    private Map<Integer, Command.Restore> carried = Map.of();
    /** The commanders players pick from, or null where everyone is the necromancer, as in a campaign. */
    private volatile Roster roster;
    private final Random picks = new Random();

    /** A player's {@code pause} on a match server, in every phase; the host's console pause still works. */
    static final String NO_PAUSE_IN_MATCH = "A match can't be paused";
    /** A player's {@code resume} on a match server, so only the host's console lifts the host's pause. */
    static final String NO_RESUME_IN_MATCH = "A match can't be resumed";

    /** A match Dominion's hooks (docs/design/matches.md §6, §11); all null elsewhere. */

    private volatile IntFunction<JSONObject> match;
    private volatile BiConsumer<Integer, Boolean> readyHandler;
    private volatile BiConsumer<Integer, Integer> teamHandler;
    private volatile Supplier<String> joinGate;
    private volatile boolean looping;
    private volatile IntPredicate seesAll;
    private volatile Supplier<String> matchPause;
    private volatile Supplier<String> matchStart;
    private volatile Supplier<String> matchResults;
    /** Each player's latest {@code ready}, until the loop applies it once their join has landed. */
    private final Map<Integer, Boolean> pendingReady = new ConcurrentHashMap<>();

    /** What to do when a player asks to save. Called on the game loop thread. */
    @FunctionalInterface
    public interface SaveHandler {
        void save(int playerId, String name, boolean force);
    }

    /** The Gateway this world opened for itself with {@link #start}; null when a hub serves it. */
    private Gateway gateway;
    private volatile String mode = "free-for-all";

    public GameServer(GameEngine engine, int maxPlayers) {
        this(engine, maxPlayers, DEFAULT_GRACE);
    }

    /** {@code grace} is how long a dropped player's place is kept for them to rejoin. Zero removes them on drop. */
    public GameServer(GameEngine engine, int maxPlayers, Duration grace) {
        this(engine, maxPlayers, grace, System::nanoTime);
    }

    /** As above, timing the grace by {@code nanoClock} instead of {@link System#nanoTime}, as tests do. */
    public GameServer(GameEngine engine, int maxPlayers, Duration grace, LongSupplier nanoClock) {
        this.engine = engine;
        this.seats = new SeatTable(maxPlayers, grace, nanoClock, this::left);
    }

    /**
     * Opens this world alone on {@code port}: a Gateway with one world, as a single-mode server has
     * always been. A hub starts its worlds with {@link #startLoop} and serves them from one Gateway.
     */
    public void start(int port) {
        Gateway own = Gateway.single(this);
        own.start(port);
        gateway = own;
        startLoop();
    }

    /** The mode this world plays: {@code free-for-all} or {@code campaign} (docs/design/modes.md). */
    public String mode() {
        return mode;
    }

    public GameServer mode(String mode) {
        this.mode = mode;
        return this;
    }

    /** A hub's Gateway serving this world among others, so {@link #port} answers. */
    public void servedBy(Gateway shared) {
        gateway = shared;
    }

    /** How many players this world seats. */
    public int capacity() {
        return seats.capacity();
    }

    /** This world's entry in {@code GET /modes}: what it is and how full. */
    public JSONObject modeEntry() {
        return new JSONObject().put("id", mode).put("open", true).put("players", seats.size()).put("max", seats.capacity());
    }

    /** Starts the tick loop. The world then plays whether or not a Gateway serves it. */
    public void startLoop() {
        looping = true;
        worldJson.set(describeWorld());
        long period = 1000L / engine.getRules().ticksPerSecond();
        // Every line the loop writes names its world (docs/design/logging.md §6); the loop is one thread, set once.
        String world = mode;
        loop.execute(() -> Logs.world(world));
        loop.scheduleAtFixedRate(this::step, period, period, TimeUnit.MILLISECONDS);
    }

    /** Whether {@link #startLoop} has run: from then on the world steps on its own thread. */
    public boolean isLooping() {
        return looping;
    }

    public int port() {
        return gateway.port();
    }

    /** The world's layout without anyone in it, for {@code GET /api/world}. */
    String worldJson() {
        return worldJson.get();
    }

    /** Whether a rejoin with this token belongs here. */
    boolean knowsToken(String token) {
        return seats.knows(token);
    }

    /**
     * Calls {@code listener} on the game loop thread after every tick. It may read the engine but
     * must be quick, since the next tick waits for it.
     */
    public void addTickListener(Consumer<GameEngine> listener) {
        tickListeners.add(listener);
    }

    /**
     * Calls {@code listener} on the game loop thread once per loop step, paused or not, after the tick
     * listeners when the world ticked. It must be quick, like a tick listener.
     */
    public void addStepListener(Runnable listener) {
        stepListeners.add(listener);
    }

    /**
     * Calls {@code listener} with a player's id when their seat goes for good (left, purged, or away past
     * their grace), on whichever thread removed it. Work on the engine goes through {@link #runOnLoop}.
     */
    public void addLeaveListener(IntConsumer listener) {
        leaveListeners.add(listener);
    }

    /** Calls {@code listener} with a player's id right after they join and are sent the welcome. */
    public void addJoinListener(IntConsumer listener) {
        joinListeners.add(listener);
    }

    /** The world currently being played. Changes when a campaign moves on to its next chapter. */
    public GameEngine engine() {
        return engine;
    }

    /**
     * Keeps a resumed game's player for whoever joins first, and holds the world still until then. On
     * that join they become the saved player, name and all, and the world waits for them to resume it.
     * Call before {@link #start}.
     */
    public void holdSeat(int playerId, String name) {
        seats.hold(playerId, name);
        held = true;
    }

    /**
     * Lets players field a commander from {@code roster}: chosen on join, or at random without one,
     * and changed with {@code pick} for their next rise. Without it every player is the necromancer.
     * Call before {@link #start}.
     */
    public void offerCommanders(Roster roster) {
        this.roster = roster;
    }

    /** Who answers players' save requests. Without one, save is an unsupported command. */
    public void setSaveHandler(SaveHandler handler) {
        this.saveHandler = handler;
    }

    /** Who answers a player's {@code next-arc}, on the loop: null when it moved on, else the refusal. */
    public void setNextArcHandler(Supplier<String> handler) {
        this.nextArcHandler = handler;
    }

    /** Story progress included in every player's state, or null outside a campaign. */
    public void setStory(JSONObject story) {
        this.story = story;
    }

    /** The {@code match} object in each player's state, built on the loop as it is sent; null (or a null object) for none. */
    public void setMatch(IntFunction<JSONObject> status) {
        this.match = status;
    }

    /** Who answers {@code ready}, on the loop thread once the player's join has landed. Without one, ready is unsupported. */
    public void setReadyHandler(BiConsumer<Integer, Boolean> handler) {
        this.readyHandler = handler;
    }

    /**
     * Who answers {@code team} (docs/design/teams.md §6), on the loop thread once the player's join has landed,
     * with the team number asked for. Without one, team is unsupported.
     */
    public void setTeamHandler(BiConsumer<Integer, Integer> handler) {
        this.teamHandler = handler;
    }

    /** Asked before every new join, on the socket's thread: null lets it in, anything else is the error the player is sent. */
    public void setJoinGate(Supplier<String> refusal) {
        this.joinGate = refusal;
    }

    /** Players whose state has no fog: every tile visible and every unit listed. Asked on the loop thread. */
    public void setSeesAll(IntPredicate seesAll) {
        this.seesAll = seesAll;
    }

    /** A match's own pause reason ({@code lobby}, {@code over}), or null; asked on the loop thread each step. */
    public void setMatchPause(Supplier<String> reason) {
        this.matchPause = reason;
    }

    /** What the host's {@code start} does, on the loop thread, giving the console line to print. */
    public void setMatchStart(Supplier<String> start) {
        this.matchStart = start;
    }

    /**
     * Starts a match from the host's console, on the loop, handing the line to print to {@code reply}.
     * False, and nothing done, where this world runs no matches.
     */
    public boolean startMatch(Consumer<String> reply) {
        Supplier<String> start = matchStart;
        if (start == null) return false;
        runOnLoop(() -> reply.accept(start.get()));
        return true;
    }

    /** What the host's {@code results} prints: the recent matches, read from the store off the loop thread. */
    public void setMatchResults(Supplier<String> results) {
        this.matchResults = results;
    }

    /**
     * Reads the recent matches for the host's console and hands the text to {@code reply}, on a thread
     * of its own so neither the loop nor the dashboard waits on the database. False, and nothing done,
     * where this world runs no matches.
     */
    public boolean matchResults(Consumer<String> reply) {
        Supplier<String> results = matchResults;
        if (results == null) return false;
        Thread.ofVirtual().name("match-results").start(() -> reply.accept(results.get()));
        return true;
    }

    /** Sends to a player's live socket. A player who is away misses it. */
    public void sendTo(int playerId, String json) {
        Seat seat = seats.get(playerId);
        ClientConnection connection = seat == null ? null : seat.connection();
        if (connection != null) connection.send(json);
    }

    public void broadcast(String json) {
        for (Seat seat : seats.all()) {
            ClientConnection connection = seat.connection();
            if (connection != null) connection.send(json);
        }
    }

    /**
     * Swaps in a new world, as a campaign does between chapters. Every seat, connected or away, is
     * joined into it with the level, experience and record it had. Those connected are sent a fresh
     * welcome for the new map; an away player gets it when they rejoin.
     * Must be called on the game loop thread, for example from a tick listener.
     */
    public void replaceEngine(GameEngine next) {
        replaceEngine(next, true);
    }

    /**
     * As above; with {@code carryProgress} false, every seat joins the new world fresh, as a match does:
     * level 1, no record and no legion, fielding the commander they picked for next if they did.
     */
    public void replaceEngine(GameEngine next, boolean carryProgress) {
        GameEngine previous = engine;
        Map<Integer, Command.Restore> carrying = new HashMap<>();
        seats.withLock(() -> {
            int highestId = seats.all().stream().mapToInt(seat -> seat.playerId).max().orElse(0);
            next.reservePlayerIds(Math.max(highestId + 1, previous.peekNextPlayerId()));
            engine = next;
            for (Seat seat : seats.all()) {
                int id = seat.playerId;
                Player before = previous.getPlayer(id);
                // A fresh world fields what the player picked for next, if they picked.
                if (!carryProgress && before != null && before.nextCommander() != null) seat.commander = before.nextCommander();
                // A commander handed out at random stays unpicked in the new world (matches.md §11 row 5).
                if (before != null) seat.picked = before.hasPicked() || before.nextCommander() != null;
                next.submit(new Command.Join(id, seat.name, seat.commander, false, seat.picked));
                if (carryProgress) {
                    // A second swap in the same step finds the previous world's joins still queued, so
                    // what they were carrying is carried on rather than lost.
                    Command.Restore restore = before != null
                            ? new Command.Restore(id, before.getLevel(), before.getXp(), before.getKills(),
                                    before.getDeaths(), previous.legionOf(id), previous.raisedOf(id), List.copyOf(before.ossuary()))
                            : carried.get(id);
                    if (restore != null) {
                        next.submit(restore);
                        carrying.put(id, restore);
                    }
                }
                ClientConnection connection = seat.connection();
                if (connection != null) connection.send(welcome(seat, next, roster));
            }
            carried = carrying;
        });
        worldJson.set(describeWorld());
    }

    /** How long the last tick took, including sending every player's state. */
    public double lastTickMillis() {
        return lastTickMillis;
    }

    /** Stops the world for everyone, from the host's console or dashboard. */
    public void pauseByHost() {
        runOnLoop(() -> pause(HOST, "the host"));
    }

    /** Sets the world running again, however it was paused by hand. */
    public void resume() {
        runOnLoop(this::lift);
    }

    /** Why the world is stopped, as sent to players: {@code {by, reason}}; or null while it runs. */
    public JSONObject pause() {
        return pause;
    }

    /**
     * Runs a task on the game loop thread after a step's tick (or admit), when commands queued before
     * it, such as joins into a new chapter's world, have been applied. A task queued during a step's
     * tick listeners runs after the next step's.
     */
    public void runAfterStep(Runnable task) {
        afterStepTasks.add(task);
    }

    /** Runs a task on the game loop thread before the next tick. */
    public void runOnLoop(Runnable task) {
        loopTasks.add(task);
    }

    public void stop() {
        loop.shutdownNow();
        for (ClientConnection connection : connections.values()) {
            connection.close(1001, "The Dominion has fallen silent");
        }
        if (gateway != null) gateway.stop();
    }

    /**
     * After {@link #stop}, from any thread but the loop's: waits a moment for the step in progress to
     * end, so whatever it began (a save, say) has begun before the caller goes on to wait for it.
     */
    public void awaitStopped() {
        try {
            loop.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Ends a player's session from the server side, e.g. the console's purge. Their seat goes at once, away or not. */
    public void disconnect(int playerId, String reason) {
        if (!seats.remove(playerId)) engine.submit(new Command.Leave(playerId));
        for (ClientConnection connection : connections.values()) {
            if (Integer.valueOf(playerId).equals(connection.getPlayerId())) {
                connection.send(SnapshotWriter.error(reason));
                connection.close(1000, reason);
            }
        }
    }

    // ------------------------------------------------------------------ network threads

    /** A socket the Gateway has routed here. Its messages and its close follow. */
    void attach(ClientConnection connection) {
        connections.put(connection.id(), connection);
    }

    /** A socket that never took a seat here, moving to another world. It stays open. */
    void detach(ClientConnection connection) {
        connections.remove(connection.id());
    }

    void onMessage(ClientConnection connection, String raw) {
        if (!connections.containsKey(connection.id())) return;
        JSONObject message;
        try {
            message = ProtocolParser.read(raw);
        } catch (ProtocolException e) {
            if (throttle.allow("Connection " + connection.id(), log)) {
                String cause = e.getMessage() == null ? "not a JSON object" : oneLine(e.getMessage());
                log.warn("Unreadable message from {}: {}", connection.id(), cause);
            }
            connection.send(SnapshotWriter.error(e.getMessage()));
            return;
        }
        // As ProtocolParser.commandName reads it, so the refusal below can name it; an empty one is refused there.
        String command = message.optString("command", "").trim().toLowerCase();
        try {
            ProtocolParser.commandName(message);
            Integer playerId = connection.getPlayerId();
            if (playerId != null && !seats.isSeated(playerId, connection)) return;  // stale: its seat moved to another socket

            if (playerId == null) {
                if ("join".equals(command)) join(connection, message.optString("name", null), message.opt("commander"));
                else if ("rejoin".equals(command)) rejoin(connection, message.opt("token"));
                else throw new ProtocolException("Join the Dominion first");
            } else if ("join".equals(command) || "rejoin".equals(command)) {
                throw new ProtocolException("You have already joined");
            } else if ("pick".equals(command)) {
                engine.submit(new Command.Pick(playerId, pickable(message.opt("commander"))));
            } else if ("cast".equals(command)) {
                Command.Cast cast = (Command.Cast) ProtocolParser.parse(message, playerId);
                // The kit is the engine's to know, so the check runs on the loop, just before the tick.
                runOnLoop(() -> {
                    Player player = engine.getPlayer(playerId);
                    if (player == null) return;
                    if (castable(player.commander(), cast)) {
                        engine.submit(cast);
                    } else {
                        refused(connection, command, ProtocolParser.BAD_ARGUMENTS);
                        connection.send(SnapshotWriter.error(ProtocolParser.BAD_ARGUMENTS));
                    }
                });
            } else if ("pause".equals(command)) {
                // A match is everyone's clock: only the host's console stops it (matches.md §12 #6).
                if (match != null) throw new ProtocolException(NO_PAUSE_IN_MATCH);
                runOnLoop(() -> pause(playerId, connection.getName()));
            } else if ("resume".equals(command)) {
                if (match != null) throw new ProtocolException(NO_RESUME_IN_MATCH);
                runOnLoop(this::lift);
            } else if ("save".equals(command) && saveHandler != null) {
                SaveHandler handler = saveHandler;
                String name = message.optString("name", null);
                boolean force = message.optBoolean("force", false);
                afterStepTasks.add(() -> handler.save(playerId, name, force));
            } else if ("next-arc".equals(command)) {
                Supplier<String> handler = nextArcHandler;
                if (handler == null) throw new ProtocolException(NO_NEXT_ARC);
                runOnLoop(() -> {
                    String refusal = handler.get();
                    if (refusal != null) {
                        refused(connection, command, refusal);
                        connection.send(SnapshotWriter.error(refusal));
                    }
                });
            } else if ("leave".equals(command)) {
                // Leave to title: the seat goes now, not after the rejoin grace (docs/design/modes.md).
                if (seats.remove(playerId)) log.info("{} left for the title screen", connection.getName());
                connection.close(1000, "Left the Dominion");
            } else if ("ready".equals(command) && readyHandler != null) {
                if (!(message.opt("ready") instanceof Boolean ready)) throw new ProtocolException(ProtocolParser.BAD_ARGUMENTS);
                BiConsumer<Integer, Boolean> handler = readyHandler;
                // Only the latest word counts: an earlier ready still waiting on the join can't land after it.
                pendingReady.put(playerId, ready);
                whenAdmitted(playerId, () -> {
                    Boolean latest = pendingReady.remove(playerId);
                    if (latest != null) handler.accept(playerId, latest);
                });
            } else if ("team".equals(command) && teamHandler != null) {
                if (!(message.opt("team") instanceof Integer team)) throw new ProtocolException(ProtocolParser.BAD_ARGUMENTS);
                BiConsumer<Integer, Integer> handler = teamHandler;
                whenAdmitted(playerId, () -> handler.accept(playerId, team));
            } else if ("reading".equals(command)) {
                boolean open = message.optBoolean("open", false);
                runOnLoop(() -> {
                    if (open) reading.add(playerId);
                    else reading.remove(playerId);
                });
            } else {
                engine.submit(ProtocolParser.parse(message, playerId));
            }
        } catch (ProtocolException e) {
            refused(connection, command, e.getMessage());
            connection.send(SnapshotWriter.error(e.getMessage()));
        }
    }

    /**
     * Logs that {@code connection} was refused {@code command}, {@code reason} being what the player is sent
     * (docs/design/logging.md §6). Both can hold what the client typed, so they are kept to one short line.
     */
    private static final LogThrottle throttle = new LogThrottle();

    static void refused(ClientConnection connection, String command, String reason) {
        if (!throttle.allow("Connection " + connection.id(), log)) return;
        String who = connection.getName() != null ? connection.getName() : "Connection " + connection.id();
        log.info("{} was refused {}: {}", who, command.isEmpty() ? "a message with no command" : oneLine(command),
                oneLine(reason));
    }

    /** Client text made safe for a log line: no control characters or line breaks, and not too long. */
    static String oneLine(String text) {
        String clean = ClientLog.clean(text);
        return clean.length() <= LOGGED_TEXT ? clean : clean.substring(0, LOGGED_TEXT) + "…";
    }

    private void join(ClientConnection connection, String requestedName, Object requestedCommander)
            throws ProtocolException {
        Supplier<String> set = joinGate;
        Supplier<String> gate = set == null ? () -> null : set;
        // Asked here to refuse early, and again under the seat lock, where the world can't swap mid-join.
        String refusal = gate.get();
        if (refusal != null) throw new ProtocolException(refusal);
        String name = ProtocolParser.validName(requestedName);
        Roster roster = this.roster;
        Commander commander = null;
        boolean random = false;
        if (roster != null && (requestedCommander == null || requestedCommander == JSONObject.NULL)) {
            commander = roster.random(picks);
            random = true;
        } else if (roster != null) {
            commander = pickable(requestedCommander);
        }
        Commander fielded = commander;
        boolean randomPick = random;
        // Under the table's lock, like a chapter change: the welcome and the Join go to the same world.
        SeatTable.Joined joined = seats.join(connection, name, () -> engine.allocatePlayerId(), gate, seat -> {
            seat.commander = fielded;
            seat.picked = fielded != null && !randomPick;
            connection.send(welcome(seat, engine, roster));
            engine.submit(new Command.Join(seat.playerId, seat.name, fielded, randomPick));
        });
        if (joined == null) return;
        Seat seat = joined.seat();
        if (joined.wasHeld()) {
            // The hold becomes the player's own pause in one step, so no tick slips in between.
            runOnLoop(() -> {
                pause(seat.playerId, seat.name);
                held = false;
            });
        }
        log.info("{} joined the Dominion", seat.name);
        for (IntConsumer listener : joinListeners) {
            listener.accept(seat.playerId);
        }
    }

    /** Takes back an existing seat by its token. Join listeners are not told: the player never left. */
    private void rejoin(ClientConnection connection, Object token) throws ProtocolException {
        if (!(token instanceof String presented)) throw new ProtocolException(ProtocolParser.BAD_ARGUMENTS);
        SeatTable.Rejoined rejoined = seats.rejoin(connection, presented,
                seat -> connection.send(welcome(seat, engine, roster)));
        if (rejoined == null) return;
        if (rejoined.replaced() != null) rejoined.replaced().close(1000, "Taken up in another window");
        log.info("{} rejoined the Dominion", rejoined.seat().name);
    }

    void onClose(ClientConnection connection) {
        if (connections.remove(connection.id()) == null) return;
        connection.stop();
        if (!seats.drop(connection)) return;  // never joined, taken over by another socket, or a seat already removed
        int playerId = connection.getPlayerId();
        runOnLoop(() -> reading.remove(playerId));
        log.info("{} lost their connection; holding their place for {}s", connection.getName(), seats.graceSeconds());
    }

    /** A seat is gone, however it went: the player leaves the world and lets go of what they held on the loop. */
    private void left(Seat seat) {
        // Listeners first, and the Leave queued behind their loop tasks, so whatever they run on the loop
        // (a campaign's autosave) still finds the player, whichever thread removed the seat and when.
        for (IntConsumer listener : leaveListeners) listener.accept(seat.playerId);
        if (leaveListeners.isEmpty()) engine.submit(new Command.Leave(seat.playerId));
        else runOnLoop(() -> engine.submit(new Command.Leave(seat.playerId)));
        runOnLoop(() -> released(seat.playerId));
        log.info("{} left the Dominion", seat.name);
    }

    /** The pickable kits and the unit types they name; nothing in a campaign, where the form is a name box. */
    String rosterJson() {
        Roster roster = this.roster;
        return roster == null
                ? new JSONObject().put("roster", new JSONArray()).put("unitTypes", new JSONObject()).toString()
                : new JSONObject().put("roster", roster.pvpKits()).put("unitTypes", SnapshotWriter.unitTypes()).toString();
    }

    private static String welcome(Seat seat, GameEngine engine, Roster roster) {
        Roster kits = Roster.builtIn();
        Commander commander = seat.commander != null ? seat.commander : kits.necromancer();
        return SnapshotWriter.welcome(seat.playerId, seat.name, seat.token, engine.getMap(), engine.getRules(),
                kits.kit(commander), roster == null ? new JSONArray() : roster.pvpKits());
    }

    /** The commander a {@code pick} or {@code join} names, if this world lets the player field it. */
    private Commander pickable(Object requested) throws ProtocolException {
        Roster roster = this.roster;
        if (roster == null) throw new ProtocolException("The campaign is played as the Necromancer");
        if (!(requested instanceof String id)) throw new ProtocolException(ProtocolParser.BAD_ARGUMENTS);
        Commander commander = roster.get(id.trim().toUpperCase());
        if (commander == null) throw new ProtocolException("No commander called " + id);
        if (commander.campaignOnly()) throw new ProtocolException("The Necromancer walks only in the campaign");
        return commander;
    }

    /** Whether the ability is in the kit and the cast names what its target kind needs. */
    private static boolean castable(Commander commander, Command.Cast cast) {
        Ability ability = commander.ability(cast.abilityId());
        if (ability == null || ability.slot() == null) return false;  // a passive is never cast
        return switch (ability.target()) {
            case SELF, AROUND_SELF -> true;
            case ENEMY, ENEMY_COMMANDER, ALLY -> cast.targetId() != null;
            case TILE, LINE -> cast.tile() != null;
            case CORPSE, SELECTION -> false;
        };
    }

    // ------------------------------------------------------------------ game loop thread

    private void step() {
        long started = System.nanoTime();
        try {
            // Expired first, so what a removed player held is released by the tasks drained below.
            seats.expire();
            Runnable task;
            while ((task = loopTasks.poll()) != null) {
                task.run();
            }

            GameEngine engine = this.engine;
            pause = currentPause();
            if (pause == null) engine.tick();
            else engine.admit();
            while ((task = afterStepTasks.poll()) != null) {
                task.run();
            }

            JSONArray scoreboard = SnapshotWriter.scoreboard(engine, this::isAway);
            IntFunction<JSONObject> match = this.match;
            IntPredicate seesAll = this.seesAll;
            for (Seat seat : seats.all()) {
                Player player = engine.getPlayer(seat.playerId);
                if (player == null) continue;
                if (roster != null) {
                    seat.commander = player.commander();
                    seat.picked = player.hasPicked();
                }
                ClientConnection connection = seat.connection();
                if (connection == null || !connection.isOpen()) continue;
                connection.offerState(SnapshotWriter.state(engine, player, scoreboard, story, pause,
                        match == null ? null : match.apply(seat.playerId),
                        seesAll != null && seesAll.test(seat.playerId)));
            }

            if (engine.getTick() % engine.getRules().ticksPerSecond() == 0) {
                worldJson.set(describeWorld());
            }
            lastTickMillis = (System.nanoTime() - started) / 1_000_000.0;
            if (pause == null) {
                for (Consumer<GameEngine> listener : tickListeners) {
                    listener.accept(engine);
                }
            }
            for (Runnable listener : stepListeners) {
                listener.run();
            }
            slowStep(engine.getTick(), started, System.nanoTime());
        } catch (Throwable t) {
            // A scheduled task that throws is never run again, so the loop must not let anything out.
            log.error("Tick {} failed", engine.getTick(), t);
        }
    }

    /** Logs a step that took over {@link #SLOW_STEP_MILLIS}, at most once every ten seconds for this world. */
    private void slowStep(long tick, long started, long ended) {
        long millis = (ended - started) / 1_000_000;
        if (millis <= SLOW_STEP_MILLIS) return;
        if (slowStepLogged && ended - slowStepLoggedAt < SLOW_STEP_QUIET_NANOS) return;
        slowStepLogged = true;
        slowStepLoggedAt = ended;
        log.warn("Slow tick {}: {} ms", tick, millis);
    }

    /**
     * Runs {@code task} on the loop once the player's join has landed in the world, after a step's
     * admit or tick; a join that arrived after this step's admit waits for the next one.
     */
    private void whenAdmitted(int playerId, Runnable task) {
        runAfterStep(() -> {
            if (engine.getPlayer(playerId) != null) task.run();
            else runOnLoop(() -> runAfterStep(() -> {
                if (engine.getPlayer(playerId) != null) task.run();
            }));
        });
    }

    /** What a removed player held on the loop: an open story card, and the pause if it was theirs. */
    private void released(int playerId) {
        reading.remove(playerId);
        pendingReady.remove(playerId);
        if (Integer.valueOf(playerId).equals(pausedBy)) lift();
    }

    private void pause(int by, String name) {
        if (pausedBy != null) return;
        pausedBy = by;
        pausedByName = name;
        log.info("The Dominion is paused by {}", name);
    }

    private void lift() {
        if (pausedBy == null) return;
        log.info("The Dominion resumes");
        pausedBy = null;
        pausedByName = null;
    }

    private JSONObject currentPause() {
        if (held) {
            return new JSONObject().put("by", JSONObject.NULL).put("reason", "resume");
        }
        if (pausedBy != null) {
            return new JSONObject().put("by", pausedByName).put("reason", pausedBy == HOST ? "host" : "player");
        }
        if (seats.everyoneAway()) {
            return new JSONObject().put("by", JSONObject.NULL).put("reason", "away");
        }
        Supplier<String> matchPause = this.matchPause;
        String matchReason = matchPause == null ? null : matchPause.get();
        if (matchReason != null) {
            return new JSONObject().put("by", JSONObject.NULL).put("reason", matchReason);
        }
        if (!reading.isEmpty() && joinedCount() == 1) {
            return new JSONObject().put("by", JSONObject.NULL).put("reason", "story");
        }
        return null;
    }

    /**
     * The player id of every seat, connected or away, lowest first: every player a {@link #replaceEngine}
     * joins into the new world, including a seat whose join hasn't landed in this one yet. Any thread.
     */
    public List<Integer> seatedIds() {
        return seats.all().stream().map(seat -> seat.playerId).sorted().toList();
    }

    /** Whether this player still holds a seat, connected or away. Any thread. */
    public boolean isSeated(int playerId) {
        return seats.get(playerId) != null;
    }

    /** Whether this player's connection has dropped while their place is kept for them. */
    public boolean isAway(int playerId) {
        Seat seat = seats.get(playerId);
        return seat != null && seat.isAway();
    }

    /** Players who have joined, connected or away, as opposed to sockets still at the name screen. */
    public long joinedCount() {
        return seats.size();
    }

    private String describeWorld() {
        return SnapshotWriter.mapJson(engine.getMap())
                .put("tick", engine.getTick())
                .put("players", SnapshotWriter.scoreboard(engine, this::isAway))
                .toString();
    }
}
