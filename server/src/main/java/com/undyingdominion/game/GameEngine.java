package com.undyingdominion.game;

import com.undyingdominion.game.Unit.Order;
import com.undyingdominion.world.Cover;
import com.undyingdominion.world.Elevation;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Pathfinder;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * The authoritative simulation. Advances one fixed step per {@link #tick()}.
 *
 * <p>Only {@link #submit(Command)} and {@link #allocatePlayerId()} are safe to call from other
 * threads. Everything else belongs to the game loop thread.
 */
public class GameEngine {

    private static final String[] COLORS = {
            "#a78bfa", "#4ade80", "#f87171", "#fbbf24", "#22d3ee", "#f472b6", "#a3e635", "#fb923c"
    };
    /**
     * The team colours, Dusk, Moss, Blood and Tide, indexed {@code team - 1} (docs/design/teams.md §6): the
     * player colours with gold skipped. match.Team holds the same four; a test keeps the two together, since
     * the engine can't depend on the match package.
     */
    public static final List<String> TEAM_COLORS = List.of("#a78bfa", "#4ade80", "#f87171", "#22d3ee");
    private static final UnitType[] NEUTRAL_TYPES = { UnitType.WOLF, UnitType.WOLF, UnitType.KNIGHT };

    private final GameMap map;
    private final GameRules rules;
    private final Random random;
    private final Pathfinder pathfinder;
    /**
     * Path nodes {@link #stepToward}'s route searches and detours have expanded this tick, reset as each tick
     * starts (docs/design/sight-and-scale.md §3); with {@code pathNodesPerTick} set, no search starts at or past it.
     */
    private long nodesThisTick;
    /**
     * Horde pathing: each unit refused a route search or a detour, by id, with the tick it was first refused.
     * They are updated before everyone else, longest-waiting first, so the budget can't starve anyone.
     */
    private final Map<Integer, Long> pathWaits = new HashMap<>();
    /** Whether the unit being updated was refused a search during its update. */
    private boolean refusedThisUpdate;

    private final Queue<Command> inbox = new ConcurrentLinkedQueue<>();
    private final AtomicInteger nextPlayerId = new AtomicInteger(1);
    /** How often an idle rival with nothing to fight re-aims at its goal (allies.md §3). */
    static final int MARCH_TICKS = 20;

    private int nextUnitId = 1;
    private int nextCorpseId = 1;
    private int nextTrapId = 1;
    private long tick;

    private final Map<Integer, Player> players = new LinkedHashMap<>();
    /** Where necromancers rise, or null for anywhere on the map. */
    private int[] startArea;
    private final Map<Integer, Unit> units = new LinkedHashMap<>();
    /** The ground layer: one unit per tile, every unit that doesn't fly. */
    private final Map<Position, Unit> occupancy = new HashMap<>();
    /**
     * The air layer: one flyer per tile (docs/design/structures-and-flight.md §3). A flyer never blocks a
     * ground unit nor a ground unit a flyer. Empty in a world with no flyer, which then plays as before.
     */
    private final Map<Position, Unit> air = new HashMap<>();
    /**
     * The structures' layer: one per tile, apart from the ground layer (structures-and-flight.md §3). A
     * structure is in {@link #units} like any unit; it's kept here instead of {@link #occupancy}.
     */
    private final Map<Position, Unit> structures = new HashMap<>();
    /** Tiles whose ground sight a standing structure blocks: never saved, rebuilt from the structures (§3). */
    private final Cover cover;
    private final Map<Integer, Corpse> corpses = new LinkedHashMap<>();
    /** Guard duty, by guard unit id (docs/design/bodyguards.md §3). Not saved: a resumed world starts with none. */
    private final Map<Integer, Guard> guards = new LinkedHashMap<>();
    /** Insertion order is age order, so the oldest trap of a player is found first. */
    private final Map<Position, Trap> traps = new LinkedHashMap<>();
    private final List<GameEvent> events = new ArrayList<>();
    /**
     * Each unit that died STEALTHED this tick, by id: the players it was shown to as it died, so its DEATH
     * reaches no one it was hidden from (SnapshotWriter, {@link #hiddenFrom}). Cleared with the events.
     */
    private final Map<Integer, Set<Integer>> stealthedDeaths = new HashMap<>();
    /** Areas a player's ability lets them see for a while. */
    private final List<Visibility.Reveal> reveals = new ArrayList<>();
    /** Statuses an ability applies some time after it's cast, such as Berserk's weakness. */
    private final List<Scheduled> scheduled = new ArrayList<>();
    private final Abilities abilities = new Abilities(this);
    /** Who is friendly to whom in this world: empty, so everyone alone, until teams are assigned. */
    private final Sides sides = new Sides();
    /** Chooses and casts the skills of creatures no player commands (docs/design/creature-skills.md §3). */
    private final CreatureMind mind = new CreatureMind(this, abilities);
    private final AllyMind allies = new AllyMind(this);
    /** Each player's sight, worked out at most once a tick, for units deciding whether they notice a stealthed enemy. */
    private final Map<Integer, Visibility> sightThisTick = new HashMap<>();
    /**
     * Locked summons and skills this world has been taught (docs/design/chapter-start.md §3). Per world, not
     * per player, and never saved: a chapter's run teaches them again from the campaign and its fired triggers.
     * Read by the snapshot as well as the loop.
     */
    private final Set<String> learned = ConcurrentHashMap.newKeySet();
    /**
     * Who has been told which type is immune to which element, as "playerId:TYPE:ELEMENT", so each is told
     * once (docs/design/elements.md §6). Per world, never saved.
     */
    private final Set<String> immunityTold = new HashSet<>();

    /** No tile costs more to route over than its terrain: a dash, which breaks no structure. */
    private static final ToIntFunction<Position> NO_EXTRA_COST = p -> 0;

    private record Scheduled(int unitId, Status status, int magnitude, int ticks, long atTick, int sourceUnitId) {}

    public GameEngine(GameMap map, GameRules rules, Random random) {
        this.map = map;
        this.rules = rules;
        this.random = random;
        this.pathfinder = new Pathfinder(map);
        this.cover = new Cover(map.getWidth(), map.getHeight());
    }

    /** Reserves an id for a player who is about to join. Safe from any thread. */
    public int allocatePlayerId() {
        return nextPlayerId.getAndIncrement();
    }

    /** Queues a command for the next tick. Safe from any thread. */
    public void submit(Command command) {
        inbox.add(command);
    }

    /**
     * Lets players in and out of a paused world without advancing it: joins, leaves, restores and
     * picks (which only choose the next commander) are applied now, and every other command waits, in
     * order, for the next tick.
     */
    public void admit() {
        List<Command> waiting = new ArrayList<>();
        Command command;
        while ((command = inbox.poll()) != null) {
            if (command instanceof Command.Join || command instanceof Command.Leave || command instanceof Command.Restore
                    || command instanceof Command.Pick) {
                apply(command);
            } else {
                waiting.add(command);
            }
        }
        inbox.addAll(waiting);
    }

    /** Advances the world by one step. */
    public void tick() {
        events.clear();
        stealthedDeaths.clear();
        sightThisTick.clear();
        nodesThisTick = 0;

        Command command;
        while ((command = inbox.poll()) != null) {
            apply(command);
        }

        respawnCommanders();
        spawnNeutrals();
        regenerateSoul();
        tickStatuses();

        for (Unit unit : visitOrder()) {
            if (!unit.isAlive()) {
                pathWaits.remove(unit.getId());
                continue;
            }
            refusedThisUpdate = false;
            update(unit);
            // A unit that asked for no search, or got one, waits no longer.
            if (!refusedThisUpdate) pathWaits.remove(unit.getId());
        }

        returnTheRaised();
        crumbleTheTimed();
        reapTheDead();
        decayCorpses();
        tick++;
    }

    // ------------------------------------------------------------------ commands

    private void apply(Command command) {
        if (command instanceof Command.Join join) {
            join(join);
            return;
        }
        Player player = players.get(command.playerId());
        if (player == null) return;

        switch (command) {
            case Command.Leave leave -> leave(player);
            case Command.Restore restore -> restore(player, restore);
            case Command.Summon summon -> summon(player, summon.type());
            case Command.Move move -> move(player, move);
            case Command.Attack attack -> attack(player, attack);
            case Command.Stop stop -> commandable(player, stop.unitIds()).forEach(unit -> {
                unit.orderIdle();
                guards.remove(unit.getId());
            });
            case Command.Raise raise -> raise(player, raise.corpseId());
            case Command.Explode explode -> explode(player, explode);
            case Command.Collect collect -> collect(player, collect.corpseId());
            case Command.Fuse fuse -> fuse(player, fuse.unitIds());
            case Command.Mend mend -> mend(player, mend.unitIds());
            case Command.SetTrap setTrap -> setTrap(player, setTrap.unitIds());
            case Command.Dismiss dismiss -> dismiss(player, dismiss.unitIds());
            case Command.Pick pick -> pick(player, pick.commander());
            case Command.Cast cast -> abilities.cast(player, cast);
            case Command.Join ignored -> { }
        }
    }

    private void join(Command.Join join) {
        if (players.containsKey(join.playerId())) return;
        int team = sides.teamOf(join.playerId());
        String color = team != 0 ? TEAM_COLORS.get(team - 1) : COLORS[(join.playerId() - 1) % COLORS.length];
        Commander commander = join.commander() != null ? join.commander() : Roster.builtIn().necromancer();
        Player player = new Player(join.playerId(), join.name(), color, rules.startingSoul(), commander);
        player.setPicked(join.picked());
        player.raiseTo(rules.startLevel());
        players.put(player.getId(), player);
        spawnCommander(player);
        player.notice("Welcome to the Dominion, " + player.getName() + ".");
        if (join.randomPick()) {
            player.notice("You command " + commander.name() + ", " + commander.title() + ". Pick another when you fall.");
        }
    }

    /** Fielded, the pick waits for the next rise; fallen, the player rises as it. */
    private void pick(Player player, Commander commander) {
        player.pick(commander);
        String who = commander.name() + ", " + commander.title() + ".";
        player.notice(commanderOf(player) != null ? "You will rise as " + who : "You rise as " + who);
    }

    private void leave(Player player) {
        players.remove(player.getId());
        traps.values().removeIf(t -> t.ownerId() == player.getId());
        for (Unit unit : units.values()) {
            if (unit.getOwnerId() == player.getId()) unit.collapse();
        }
    }

    private void restore(Player player, Command.Restore restore) {
        // The soul is the chapter's start.soul from the join; restoreProgress caps it at the carried level,
        // so it's set again once the floor has lifted the cap (docs/design/chapter-start.md §3: soul untouched).
        int soul = player.getSoul();
        player.restoreProgress(restore.level(), restore.xp(), restore.kills(), restore.deaths());
        // Lifted before the legion is placed, so the lifted cap lets all of it rise.
        if (player.raiseTo(rules.startLevel())) player.setSoul(soul);
        player.restoreOssuary(restore.ossuary());
        Unit necromancer = commanderOf(player);
        if (necromancer == null) return;
        for (UnitType type : restore.legion()) {
            if (legionSize(player) >= player.legionCap()) break;
            if (!placeNear(necromancer, type, player, false)) break;
        }
        for (UnitType type : restore.raised()) {
            if (!placeNear(necromancer, type, player, true)) break;
        }
    }

    private boolean placeNear(Unit necromancer, UnitType type, Player player, boolean raised) {
        Position spot = freeTileNear(necromancer.getPosition(), 4, type);
        if (spot == null) return false;
        addUnit(type, player.getId(), spot, raised);
        return true;
    }

    /** The types of a player's summoned legion, to carry into another world. */
    public List<UnitType> legionOf(int playerId) {
        return legionTypes(playerId, false);
    }

    /** The types of a player's raised legion, carried apart so they stay raised and outside the cap. */
    public List<UnitType> raisedOf(int playerId) {
        return legionTypes(playerId, true);
    }

    private List<UnitType> legionTypes(int playerId, boolean raised) {
        List<UnitType> legion = new ArrayList<>();
        for (Unit unit : units.values()) {
            if (unit.getOwnerId() == playerId && unit.isAlive() && !unit.getType().isCommander()
                    && unit.isRaised() == raised) {
                legion.add(unit.getType());
            }
        }
        return legion;
    }

    private void summon(Player player, UnitType type) {
        if (!type.isSummonable()) {
            player.notice(type.label + " cannot be summoned.");
            return;
        }
        Commander commander = player.commander();
        if (!commander.retinue().contains(type)) {
            player.notice(type.label + " doesn't answer to " + commander.name() + ".");
            return;
        }
        if (isLocked(player, type.name())) {
            player.notice(type.label + " is not learned yet.");
            return;
        }
        Unit necromancer = commanderOf(player);
        if (necromancer == null) {
            player.notice("The dead cannot summon.");
            return;
        }
        if (necromancer.has(Status.SEALED)) {
            player.notice("You are sealed and cannot " + commander.verb().toLowerCase() + ".");
            return;
        }
        if (legionSize(player) >= player.legionCap()) {
            player.notice("Your legion is full (" + player.legionCap() + ").");
            return;
        }
        if (player.getSoul() < type.summonCost) {
            String energy = commander.role() == Commander.Role.NECROMANCER ? "soul energy" : commander.energy();
            player.notice("Not enough " + energy + " for a " + type.label + ".");
            return;
        }
        Position spot = freeTileNear(necromancer.getPosition(), 2, type);
        if (spot == null) {
            player.notice("No room to summon.");
            return;
        }
        player.spendSoul(type.summonCost);
        Unit unit = addUnit(placed(type), player.getId(), spot, false);
        events.add(GameEvent.at(GameEvent.Kind.SUMMON, unit));
    }

    private void move(Player player, Command.Move move) {
        if (!map.inBounds(move.target())) return;
        List<Unit> movers = commandable(player, move.unitIds());
        if (movers.isEmpty()) return;

        movers.sort(Comparator.comparingInt(u -> u.getPosition().distanceTo(move.target())));
        // A flight goes where it's sent; anything that walks is sent to walkable tiles.
        Movement movement = movers.stream().allMatch(u -> flies(u.getType())) ? Movement.FLIES : Movement.GROUND;
        List<Position> slots = formationSlots(move.target(), movers.size(), movement);
        for (int i = 0; i < movers.size(); i++) {
            Position slot = i < slots.size() ? slots.get(i) : move.target();
            movers.get(i).orderMove(slot, move.attackMove());
            guards.remove(movers.get(i).getId());
        }
    }

    /**
     * An attack order. A melee unit that can't reach the target (another elevation) gets no order and keeps
     * what it was doing; the player is told once (structures-and-flight.md §6 Messages).
     */
    private void attack(Player player, Command.Attack attack) {
        Unit target = units.get(attack.targetId());
        if (target == null || !target.isAlive()) return;
        boolean outOfReach = false;
        for (Unit unit : commandable(player, attack.unitIds())) {
            boolean strikes = unit.isHostileTo(target, sides) && unit.getType().canAttack();
            if (strikes && !canReach(unit, target)) {
                outOfReach = true;
                continue;
            }
            guards.remove(unit.getId());
            if (strikes) {
                unit.orderAttack(target.getId());
            } else {
                unit.orderMove(target.getPosition(), false);
            }
        }
        if (outOfReach) player.notice("Your melee units can't reach the " + target.getType().label + ".");
    }

    private void raise(Player player, int corpseId) {
        if (refusedAsLocked(player, "raise")) return;
        Corpse corpse = corpses.get(corpseId);
        if (corpse == null) {
            player.notice("That corpse has already gone.");
            return;
        }
        Unit necromancer = commanderOf(player);
        if (necromancer == null) {
            player.notice("The dead cannot raise the dead.");
            return;
        }
        if (refusedAsStunned(player)) return;
        if (necromancer.getPosition().distanceTo(corpse.position()) > rules.raiseRange()) {
            player.notice("Too far away to raise. Move within " + rules.raiseRange() + " tiles.");
            return;
        }
        if (player.getSoul() < corpse.type().raiseCost) {
            player.notice("Not enough soul energy to raise a " + corpse.type().label + ".");
            return;
        }
        Position spot = freeTileNear(corpse.position(), 2, corpse.type());
        if (spot == null) {
            player.notice("No room to raise it.");
            return;
        }
        player.spendSoul(corpse.type().raiseCost);
        corpses.remove(corpseId);
        Unit unit = addUnit(corpse.type(), player.getId(), spot, true);
        unit.setExpiresAtTick(tick + rules.raisedTicks(player.getLevel()));
        events.add(GameEvent.at(GameEvent.Kind.RAISE, unit));
    }

    /** How far Corpse Explosion has grown for this player (docs/design/corpse-explosion.md). */
    public enum ExplodeStage { BURST, DIRECTED, SPLIT }

    public ExplodeStage explodeStage(Player player) {
        if (player.getLevel() >= rules.explodeSplitLevel()) return ExplodeStage.SPLIT;
        return player.getLevel() >= rules.explodeTargetLevel() ? ExplodeStage.DIRECTED : ExplodeStage.BURST;
    }

    /** What one corpse of this kind deals at the player's stage: a share of the dead creature's life. */
    public int blastOf(Player player, UnitType corpse) {
        int percent = switch (explodeStage(player)) {
            case BURST -> rules.explodeDamagePercent();
            case DIRECTED -> rules.explodeTargetPercent();
            case SPLIT -> rules.explodeSplitPercent();
        };
        return Math.max(10, corpse.maxHp * percent / 100);
    }

    /**
     * Corpse Explosion. At Burst a corpse (on the field within raising range, or stored and thrown onto a
     * tile the player can see within {@link #explodeThrowRange}) hurts every enemy around it. At Directed
     * it strikes one chosen enemy within reach of the corpse (for a stored one, of the tile it was thrown
     * to, or of the necromancer); at Split it shares a bigger blast between up to a few. Nothing is spent
     * until the blast is sure to go off.
     */
    private void explode(Player player, Command.Explode order) {
        if (refusedAsLocked(player, "explode")) return;
        Unit necromancer = commanderOf(player);
        if (necromancer == null) {
            player.notice("The dead cannot detonate the dead.");
            return;
        }
        if (refusedAsStunned(player)) return;
        ExplodeStage stage = explodeStage(player);
        // Every reach below forgives a little walking: the client aims from where the necromancer is drawn (§7).
        int slack = rules.explodeWalkSlack();
        Corpse corpse = null;
        UnitType type;
        Position from;
        if (order.stored() != null) {
            // The type the player chose must still be in that slot, or the list moved under them.
            if (order.stored() < 0 || order.stored() >= player.ossuary().size()
                    || (order.storedType() != null && !player.ossuary().get(order.stored()).name().equals(order.storedType()))) {
                player.notice("That corpse has already gone.");
                return;
            }
            type = player.ossuary().get(order.stored());
            from = necromancer.getPosition();
            // Burst needs a spot; once aimed, a corpse thrown to one reaches from there, else from the necromancer.
            if (stage == ExplodeStage.BURST || order.tile() != null) {
                if (order.tile() == null || !map.inBounds(order.tile())) {
                    player.notice("Choose where to drop the corpse.");
                    return;
                }
                int reach = explodeThrowRange(player);
                if (from.distanceTo(order.tile()) > reach + slack) {
                    player.notice("Too far away. Move within " + reach + " tiles of the spot.");
                    return;
                }
                if (!sightOf(player).sees(order.tile())) {
                    player.notice("You can't see that spot.");
                    return;
                }
                from = order.tile();
            }
        } else {
            corpse = order.corpseId() == null ? null : corpses.get(order.corpseId());
            if (corpse == null) {
                player.notice("That corpse has already gone.");
                return;
            }
            if (necromancer.getPosition().distanceTo(corpse.position()) > rules.raiseRange() + slack) {
                player.notice("Too far away. Move within " + rules.raiseRange() + " tiles of the corpse.");
                return;
            }
            type = corpse.type();
            from = corpse.position();
        }

        List<Unit> targets = new ArrayList<>();
        if (stage != ExplodeStage.BURST) {
            List<Integer> ids = order.targets() == null ? List.of() : order.targets();
            int most = stage == ExplodeStage.SPLIT ? rules.explodeSplitMax() : 1;
            if (ids.isEmpty()) {
                player.notice("Choose who the corpse explodes at.");
                return;
            }
            if (ids.size() > most) {
                player.notice("Corpse Explosion can strike " + most + " at once.");
                return;
            }
            Visibility sight = sightOf(player);
            List<Integer> marks = ids.stream().distinct().toList();
            for (int id : marks) {
                Unit target = units.get(id);
                String refusal = null;
                if (target == null || !target.isAlive() || !necromancer.isHostileTo(target, sides)) {
                    refusal = "That target is gone.";
                } else if (from.distanceTo(target.getPosition()) > rules.explodeTargetRange() + slack) {
                    refusal = "Too far from the corpse. Targets must be within " + rules.explodeTargetRange() + " tiles of it.";
                } else if (!sight.shows(target)) {
                    refusal = "You can't see that target.";
                }
                if (refusal == null) {
                    targets.add(target);
                } else if (stage == ExplodeStage.DIRECTED) {
                    player.notice(refusal);
                    return;
                }
                // At Split a mark that drifted away, fell or went unseen is skipped; the rest share the blast.
            }
            if (targets.isEmpty()) {
                player.notice("None of the marked enemies is in reach. Targets must be within "
                        + rules.explodeTargetRange() + " tiles.");
                return;
            }
        }
        if (!player.spendSoul(rules.explodeSoulCost())) {
            player.notice("Corpse Explosion needs " + rules.explodeSoulCost() + " soul energy.");
            return;
        }
        if (corpse != null) corpses.remove(corpse.id());
        else player.takeStored(order.stored());
        if (stage == ExplodeStage.SPLIT) {
            int marked = (int) order.targets().stream().distinct().count();
            if (targets.size() < marked) {
                player.notice((marked - targets.size()) + " of " + marked + " marks were out of reach.");
            }
        }

        int blast = blastOf(player, type);
        if (stage == ExplodeStage.BURST) {
            for (Unit unit : units.values()) {
                if (unit.isAlive() && necromancer.isHostileTo(unit, sides)
                        && unit.getPosition().distanceTo(from) <= rules.explodeRadius()) {
                    hit(unit, blast, Element.PHYSICAL, player.getId());
                }
            }
            events.add(new GameEvent(GameEvent.Kind.EXPLOSION, player.getId(), rules.explodeRadius(), from.x(), from.y(), 0, 0));
            return;
        }
        int share = Math.max(1, blast / targets.size());
        events.add(new GameEvent(GameEvent.Kind.EXPLOSION, player.getId(), 0, from.x(), from.y(), 0, 0));
        for (Unit target : targets) {
            Position at = target.getPosition();
            hit(target, share, Element.PHYSICAL, player.getId());
            events.add(new GameEvent(GameEvent.Kind.CORPSE_STRIKE, player.getId(), target.getId(), from.x(), from.y(), at.x(), at.y()));
        }
    }

    /**
     * How far from the necromancer this player may throw a stored corpse: the rule, or Corpse Throw's
     * range once it's learned (docs/design/creature-skills.md §6 "Throwing a corpse").
     */
    public int explodeThrowRange(Player player) {
        int reach = rules.explodeThrowRange();
        Ability corpseThrow = player.commander().ability("corpse-throw");
        if (corpseThrow == null || isLocked(player, corpseThrow.id())) return reach;
        return Math.max(reach, corpseThrow.range());
    }

    /**
     * Takes a corpse within raising range into the ossuary, to detonate later and elsewhere: the one given,
     * or with none given the strongest in reach (highest max HP; ties: the nearest, then the lowest id). A
     * full ossuary throws out its weakest for a stronger one, which falls on the necromancer's tile as a
     * fresh corpse (docs/design/corpse-explosion.md §6.1). Collecting only serves Corpse Explosion, so the
     * explode lock covers it.
     */
    private void collect(Player player, Integer corpseId) {
        if (refusedAsLocked(player, "explode")) return;
        Corpse corpse = corpseId == null ? null : corpses.get(corpseId);
        if (corpseId != null && corpse == null) {
            player.notice("That corpse has already gone.");
            return;
        }
        Unit necromancer = commanderOf(player);
        if (necromancer == null) {
            player.notice("The dead cannot carry the dead.");
            return;
        }
        if (refusedAsStunned(player)) return;
        Position at = necromancer.getPosition();
        if (corpse == null) {
            corpse = corpses.values().stream()
                    .filter(c -> c.position().distanceTo(at) <= rules.raiseRange())
                    .min(Comparator.<Corpse>comparingInt(c -> -c.type().maxHp)
                            .thenComparingInt(c -> c.position().distanceTo(at))
                            .thenComparingInt(Corpse::id))
                    .orElse(null);
            if (corpse == null) {
                player.notice("There is no corpse within " + rules.raiseRange() + " tiles.");
                return;
            }
        } else if (at.distanceTo(corpse.position()) > rules.raiseRange()) {
            player.notice("Too far away. Move within " + rules.raiseRange() + " tiles of the corpse.");
            return;
        }
        UnitType type = corpse.type();
        String collected = "Collected: " + type.label + ". Its blast: " + blastOf(player, type) + ".";
        if (player.store(type)) {
            corpses.remove(corpse.id());
            player.notice(collected);
            return;
        }
        UnitType weakest = player.ossuary().get(player.weakestStored());
        if (type.maxHp <= weakest.maxHp) {
            player.notice("Nothing here is stronger than your weakest corpse, " + weakest.label + " (" + blastOf(player, weakest) + ").");
            return;
        }
        corpses.remove(corpse.id());
        player.swapWeakest(type);
        layCorpse(weakest, at);
        player.notice(collected + " Dropped: " + weakest.label + ".");
    }

    /**
     * Fuses summoned Skeleton Warriors into a Skeleton King. Raised warriors can't take part: the king
     * is summoned and permanent, so fusing the raised would turn units that take no legion room and
     * expire into one that counts and never does.
     */
    private void fuse(Player player, List<Integer> unitIds) {
        if (refusedAsLocked(player, "fuse")) return;
        if (refusedAsStunned(player)) return;
        List<Unit> selected = loyalUnits(player, unitIds).stream()
                .filter(u -> u.getType() == UnitType.SKELETON_WARRIOR && !u.isRooted())
                .toList();
        List<Unit> warriors = selected.stream().filter(u -> !u.isRaised()).toList();
        if (warriors.size() < rules.fuseCount()) {
            player.notice(warriors.size() < selected.size()
                    ? "Only summoned Skeleton Warriors can be fused. The raised are held only for a while."
                    : "Select at least " + rules.fuseCount() + " Skeleton Warriors to fuse.");
            return;
        }
        Position centre = centroid(warriors);
        List<Unit> chosen = warriors.stream()
                .sorted(Comparator.comparingInt(u -> u.getPosition().distanceTo(centre)))
                .limit(rules.fuseCount())
                .toList();
        if (chosen.stream().anyMatch(u -> u.getPosition().distanceTo(centre) > rules.fuseRadius())) {
            player.notice("The warriors must stand together to fuse.");
            return;
        }
        if (player.getSoul() < rules.fuseSoulCost()) {
            player.notice("Fusion needs " + rules.fuseSoulCost() + " soul energy.");
            return;
        }

        player.spendSoul(rules.fuseSoulCost());
        for (Unit warrior : chosen) {
            removeUnit(warrior);
        }
        Position spot = freeTileNear(centre, rules.fuseRadius() + 1, UnitType.SKELETON_KING);
        if (spot == null) spot = chosen.get(0).getPosition();
        Unit king = addUnit(UnitType.SKELETON_KING, player.getId(), spot, false);
        events.add(GameEvent.at(GameEvent.Kind.FUSE, king));
    }

    private void mend(Player player, List<Integer> unitIds) {
        for (Unit unit : loyalUnits(player, unitIds)) {
            if (unit.isRooted() || unit.getHp() >= unit.getType().maxHp) continue;
            unit.orderMode(Order.MEND, tick + rules.mendTicks());
        }
    }

    private void setTrap(Player player, List<Integer> unitIds) {
        boolean anyWarden = false;
        for (Unit unit : loyalUnits(player, unitIds)) {
            if (!unit.getType().laysTraps() || unit.isRooted()) continue;
            anyWarden = true;
            if (traps.containsKey(unit.getPosition())) {
                player.notice("There is already a trap here.");
                continue;
            }
            unit.orderMode(Order.SET_TRAP, tick + rules.trapSetTicks());
        }
        if (!anyWarden) player.notice("Only Grave Wardens can lay traps.");
    }

    /**
     * Lets units go from the legion, rooted or not, so a raised creature that can't move doesn't hold
     * a slot for good. They crumble to nothing: no corpse to raise or explode, no soul back, no kill
     * for anyone. The necromancer can't be dismissed.
     */
    private void dismiss(Player player, List<Integer> unitIds) {
        int dismissed = 0;
        for (Unit unit : loyalUnits(player, unitIds)) {
            if (unit.getType().isCommander()) continue;
            noteStealthedDeath(unit);
            events.add(GameEvent.at(GameEvent.Kind.DEATH, unit));
            removeUnit(unit);
            dismissed++;
        }
        if (dismissed > 0) player.notice("Dismissed " + dismissed + " from your legion.");
    }

    // ------------------------------------------------------------------ world upkeep

    /**
     * Puts the player's commander on the field: the one they picked while down, if any, every ability ready.
     * Beside the lowest-id living team-mate's commander when there is one (docs/design/teams.md §5), else
     * clear of every hostile commander.
     */
    private void spawnCommander(Player player) {
        // The commander they rise as: a pick made while down takes over at the rise.
        UnitType type = (player.nextCommander() != null ? player.nextCommander() : player.commander()).unit();
        Unit mate = firstLivingMate(player);
        Position spot = mate != null ? freeTileNear(mate.getPosition(), 3, type) : null;
        // No team-mate standing, or no room beside them: clear of every hostile commander, as without teams.
        if (spot == null) spot = startArea == null ? randomFreeTile(6, layerOf(type), player.getId()) : randomFreeTileIn(startArea, type);
        if (spot == null) spot = randomFreeTile(0, layerOf(type), player.getId());
        if (spot == null) {
            player.setRespawnAtTick(tick + 1);
            return;
        }
        player.rise();
        Unit commander = addUnit(player.commander().unit(), player.getId(), spot, false);
        player.setNecromancerId(commander.getId());
        player.setRespawnAtTick(-1);
        if (player.isFallen()) {
            player.addRise();
            player.setFallen(false);
        }
        events.add(GameEvent.at(GameEvent.Kind.SUMMON, commander));
        passive(player);
    }

    /** The commander of the player's lowest-id team-mate still on the field, or null. */
    private Unit firstLivingMate(Player player) {
        for (int mateId : sides.mates(player.getId())) {
            Player mate = players.get(mateId);
            Unit commander = mate == null ? null : commanderOf(mate);
            if (commander != null && commander.isAlive()) return commander;
        }
        return null;
    }

    private void respawnCommanders() {
        for (Player player : players.values()) {
            if (player.getNecromancerId() == null && player.getRespawnAtTick() >= 0
                    && tick >= player.getRespawnAtTick()) {
                spawnCommander(player);
            }
        }
    }

    private void spawnNeutrals() {
        if (rules.maxNeutrals() <= 0 || tick % rules.neutralSpawnIntervalTicks() != 0) return;
        long wild = units.values().stream().filter(u -> u.getOwnerId() == Unit.NEUTRAL).count();
        if (wild >= rules.maxNeutrals()) return;

        Position spot = randomFreeTile(rules.neutralSpawnClearance(), occupancy, Unit.NEUTRAL);  // every wild type here walks
        if (spot == null) return;
        UnitType type = NEUTRAL_TYPES[random.nextInt(NEUTRAL_TYPES.length)];
        Unit unit = addUnit(type, Unit.NEUTRAL, spot, false);
        unit.setNextWanderTick(tick + random.nextInt(60));
    }

    private void regenerateSoul() {
        if (tick % rules.ticksPerSecond() != 0) return;
        for (Player player : players.values()) {
            if (player.getNecromancerId() == null) continue;
            player.addSoul(rules.soulRegenPerSecond());
            Passive passive = player.commander().passive();
            if (passive.kind() == Passive.Kind.ENERGY_REGEN) player.addEnergyTenths(passive.magnitude());
        }
    }

    // ------------------------------------------------------------------ statuses

    /**
     * Every tick statuses and shields run out and delayed ones land. Every second auras and self
     * passives are refreshed, REGEN heals and BURNING burns.
     */
    private void tickStatuses() {
        reveals.removeIf(r -> r.untilTick() <= tick);
        for (Unit unit : units.values()) {
            unit.expire(tick);
            if (unit.has(Status.CHARMED)) {
                Unit charmer = units.get(unit.status(Status.CHARMED).sourceUnitId());
                if (charmer == null || !charmer.isAlive()) unit.remove(Status.CHARMED);  // the charm dies with its caster
            }
        }
        if (!scheduled.isEmpty()) {
            List<Scheduled> due = scheduled.stream().filter(s -> s.atTick() <= tick).toList();
            scheduled.removeAll(due);
            for (Scheduled s : due) {
                Unit unit = units.get(s.unitId());
                if (unit != null && unit.isAlive()) {
                    applyStatus(unit, s.status(), s.magnitude(), tick + s.ticks(), units.get(s.sourceUnitId()));
                }
            }
        }
        if (tick % rules.ticksPerSecond() != 0) return;
        for (Player player : players.values()) passive(player);
        for (Unit unit : units.values()) {
            if (!unit.isAlive()) continue;
            if (unit.has(Status.REGEN)) unit.heal(unit.magnitude(Status.REGEN));
            StatusEffect burning = unit.status(Status.BURNING);
            if (burning != null) {
                Unit source = units.get(burning.sourceUnitId());
                hit(unit, burning.magnitude(), Element.FIRE, source == null ? Unit.NEUTRAL : source.getOwnerId());
            }
        }
    }

    /** Refreshes the statuses a commander's passive keeps up: an aura around it, or one on itself. */
    private void passive(Player player) {
        Unit commander = commanderOf(player);
        if (commander == null) return;
        Passive passive = player.commander().passive();
        long until = tick + rules.ticksPerSecond() * 3L / 2;
        if (passive.kind() == Passive.Kind.SELF) {
            applyStatus(commander, passive.status(), passive.magnitude(), until, commander);
        } else if (passive.kind() == Passive.Kind.AURA) {
            for (Unit unit : units.values()) {
                if (unit.isAlive() && sides.friendly(player.getId(), unit.getOwnerId())
                        && unit.getPosition().distanceTo(commander.getPosition()) <= passive.radius()) {
                    applyStatus(unit, passive.status(), passive.magnitude(), until, commander);
                }
            }
        }
    }

    /**
     * Puts a status on a unit, unless it's control from another side on an UNSTOPPABLE unit or a
     * {@code controlImmune} type, a charm on a commander, or the unit's commander passive makes it immune.
     * UNSTOPPABLE also strips such control already there. A charm turns the unit to its charmer's side
     * and drops what it was doing (docs/design/creature-skills.md §3).
     */
    void applyStatus(Unit unit, Status status, int magnitude, long untilTick, Unit source) {
        if (unit.getType().isStructure()) return;  // structures take no status, from any side
        int sourceId = source == null ? 0 : source.getId();
        if (status.isControl() && (unit.has(Status.UNSTOPPABLE) || unit.getType().controlImmune)
                && fromAnotherSide(unit, sourceId)) {
            return;
        }
        if (status == Status.CHARMED && (unit.getType().isCommander() || source == null)) return;
        if (unit.getType().isCommander()) {
            Player owner = players.get(unit.getOwnerId());
            Passive passive = owner == null ? null : owner.commander().passive();
            if (passive != null && passive.kind() == Passive.Kind.IMMUNE && passive.status() == status) return;
        }
        unit.apply(new StatusEffect(status, magnitude, untilTick, sourceId));
        if (status == Status.CHARMED) charm(unit);
        if (status == Status.UNSTOPPABLE) {
            for (StatusEffect present : List.copyOf(unit.statuses())) {
                if (present.status().isControl() && fromAnotherSide(unit, present.sourceUnitId())) unit.remove(present.status());
            }
        }
    }

    /** Turns a charmed unit to the side of whoever's charm it carries, or ends the charm if they're gone. */
    private void charm(Unit unit) {
        Unit charmer = units.get(unit.status(Status.CHARMED).sourceUnitId());
        if (charmer == null || !charmer.isAlive()) {
            unit.remove(Status.CHARMED);
            return;
        }
        unit.charmedBy(charmer.allegiance());
        unit.clearTarget();
        unit.clearPath();
    }

    /** A unit's own side never stops it: Iron Stance roots the Bulwark while he's unstoppable. Team-mates are its side too. */
    private boolean fromAnotherSide(Unit unit, int sourceUnitId) {
        if (sourceUnitId == unit.getId()) return false;
        Unit source = units.get(sourceUnitId);
        return source == null || !sides.friendly(source.getOwnerId(), unit.getOwnerId());
    }

    void schedule(Unit unit, Status status, int magnitude, int ticks, long atTick, Unit source) {
        scheduled.add(new Scheduled(unit.getId(), status, magnitude, ticks, atTick, source.getId()));
    }

    /**
     * What a unit's blow or ability deals before the target's defences: MIGHT and WEAKENED, and a
     * commander's bonus against retinues or commanders.
     */
    private int outgoing(Unit attacker, Unit target, int base) {
        int percent = 100 + attacker.magnitude(Status.MIGHT) - attacker.magnitude(Status.WEAKENED);
        Player owner = players.get(attacker.getOwnerId());
        if (owner != null) {
            Passive passive = owner.commander().passive();
            if (passive.kind() == Passive.Kind.BONUS_VS
                    && (passive.affects() == Ability.Affects.OWN || attacker.getType().isCommander())
                    && ("COMMANDER".equals(passive.against()) ? target.getType().isCommander()
                        : !target.getType().isCommander() && target.getOwnerId() != Unit.NEUTRAL)) {
                percent += passive.magnitude();
            }
        }
        return Math.max(0, base * percent / 100);
    }

    void abilityDamage(Unit caster, Unit target, int amount, Element element) {
        hit(target, outgoing(caster, target, amount), element, caster.allegiance());
        callGuards(target, caster);
    }

    /** Damage from a player's unit, ability, trap or corpse, and the immunity notice if it couldn't hurt. */
    private void hit(Unit target, int amount, Element element, int attackerOwner) {
        tellImmunity(target, element, attackerOwner);
        target.takeDamage(amount, element, attackerOwner);
    }

    /**
     * The first time a player hits a type it can't hurt with an element (immune, or INTANGIBLE against
     * physical), it hears so, once per type and element in this world.
     */
    private void tellImmunity(Unit target, Element element, int attackerOwner) {
        if (target.percentTaken(element) != 0) return;
        Player player = players.get(attackerOwner);
        if (player == null) return;
        UnitType type = target.getType();
        if (immunityTold.add(attackerOwner + ":" + type.name() + ":" + element.name())) {
            player.notice(type.label + " is immune to " + element.name().toLowerCase(Locale.ROOT) + " damage.");
        }
    }

    /** Whether a stealthed unit can be noticed by this one: next to it, or found by its owner's sight. */
    boolean senses(Unit unit, Unit other) {
        if (!other.has(Status.STEALTHED) || unit.getPosition().distanceTo(other.getPosition()) <= 1) return true;
        Player owner = players.get(unit.getOwnerId());
        return owner != null && sightThisTick.computeIfAbsent(owner.getId(), id -> sightOf(owner)).shows(other);
    }

    /** Remembers who a unit dying STEALTHED is shown to right now, before it leaves the field. */
    private void noteStealthedDeath(Unit unit) {
        if (!unit.has(Status.STEALTHED)) return;
        Set<Integer> shownTo = new HashSet<>();
        for (Player player : players.values()) {
            if (sightOf(player).shows(unit)) shownTo.add(player.getId());
        }
        stealthedDeaths.put(unit.getId(), shownTo);
    }

    /**
     * Whether stealth hides the unit {@code unitId} from {@code player}, whose {@code sight} this is: a
     * STEALTHED unit on the field it isn't shown, or one that died STEALTHED this tick while not shown to
     * them. False for every other unit, so an event about it is judged by its tile alone, as before.
     */
    public boolean hiddenFrom(Player player, int unitId, Visibility sight) {
        Unit unit = units.get(unitId);
        if (unit != null) return unit.has(Status.STEALTHED) && !sight.shows(unit);
        Set<Integer> shownTo = stealthedDeaths.get(unitId);
        return shownTo != null && !shownTo.contains(player.getId());
    }

    /** What a player can see this tick, stealth and reveals included, shared with their team-mates. */
    public Visibility sightOf(Player player) {
        return Visibility.of(map, units.values(), player.getId(),
                new Visibility.Sight(sides, this::seesStealthRadius, reveals, cover));
    }

    /** How far an owner's commander sees through stealth: its SEES_STEALTH passive's radius, else 0. */
    private int seesStealthRadius(int ownerId) {
        Player owner = players.get(ownerId);
        if (owner == null) return 0;
        Passive passive = owner.commander().passive();
        return passive.kind() == Passive.Kind.SEES_STEALTH ? passive.radius() : 0;
    }

    /** Removes everything that died this tick, pays out for kills and leaves corpses behind. */
    private void reapTheDead() {
        List<Unit> dead = units.values().stream().filter(u -> !u.isAlive()).toList();
        while (!dead.isEmpty()) {
            // A structure that falls brings its whole run down in the same pass (§3).
            List<Unit> falling = new ArrayList<>(dead);
            for (Unit unit : dead) {
                if (unit.getType().isStructure()) falling.addAll(fallTogether(unit));
            }
            for (Unit unit : falling) {
                removeUnit(unit);
                noteStealthedDeath(unit);
                Position at = unit.getPosition();
                events.add(new GameEvent(GameEvent.Kind.DEATH, unit.getId(), killingBlowOwner(unit), at.x(), at.y(), 0, 0));
                creditKill(unit);

                if (unit.getOwnerId() == Unit.ALLY) {
                    // An ally's death is final, whatever its type: no corpse to raise, and the whole party hears it (allies.md §3).
                    for (Player player : players.values()) player.notice(unit.getType().label + " has fallen.");
                } else if (unit.getType().isCommander()) {
                    commanderFell(unit);
                } else if (unit.getType().isRaisable() && rules.corpses()) {
                    leaveCorpse(unit);
                }
            }
            // A fallen necromancer takes its legion with it, so go round again.
            dead = units.values().stream().filter(u -> !u.isAlive()).toList();
        }
    }

    /**
     * Fells every living structure of the fallen one's type and owner joined to it through 8-way adjacent
     * tiles, credited to whoever felled it; returns them. Structures already down this tick join the run.
     */
    private List<Unit> fallTogether(Unit fallen) {
        List<Unit> felled = new ArrayList<>();
        Set<Position> seen = new HashSet<>(List.of(fallen.getPosition()));
        java.util.ArrayDeque<Position> open = new java.util.ArrayDeque<>(List.of(fallen.getPosition()));
        while (!open.isEmpty()) {
            Position here = open.poll();
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    Position next = here.offset(dx, dy);
                    Unit joined = structures.get(next);
                    if (joined == null || !seen.add(next) || joined.getType() != fallen.getType()
                            || joined.getOwnerId() != fallen.getOwnerId()) {
                        continue;
                    }
                    open.add(next);
                    if (joined.isAlive()) {
                        joined.fall(fallen.getLastHitByOwner());
                        felled.add(joined);
                    }
                }
            }
        }
        return felled;
    }

    /**
     * DEATH's {@code b} (allies.md §3): the owner of the killing blow, a player, the allies, a rival team
     * or the wild, so a chapter can tell a player's kill from a rival's. 0 for no blow, and for a blow
     * from the victim's own side, which is nobody's kill.
     */
    private static int killingBlowOwner(Unit victim) {
        int killer = victim.getLastHitByOwner();
        return killer == victim.getOwnerId() ? Unit.NEUTRAL : killer;
    }

    /** The player a kill is credited to, by the victim's last hit: 0 for nobody, a wild creature, or the victim's own side. */
    private int creditedOwner(Unit victim) {
        int killerId = victim.getLastHitByOwner();
        if (killerId == Unit.NEUTRAL || killerId == victim.getOwnerId() || !players.containsKey(killerId)) return 0;
        return killerId;
    }

    private void creditKill(Unit victim) {
        int killerId = creditedOwner(victim);
        if (killerId == 0 || sides.friendly(killerId, victim.getOwnerId())) return;
        Player killer = players.get(killerId);

        killer.addSoul(victim.getType().soulValue);
        Passive passive = killer.commander().passive();
        if (passive.kind() == Passive.Kind.ENERGY_ON_KILL) killer.addSoul(passive.magnitude());
        killer.addKill();
        ExplodeStage before = explodeStage(killer);
        if (killer.addXp(victim.getType().xpValue)) {
            events.add(GameEvent.levelUp(killer));
            killer.notice("You reached level " + killer.getLevel() + ". Legion cap is now " + killer.legionCap() + ".");
            ExplodeStage after = explodeStage(killer);
            if (after != before && killer.commander().role() == Commander.Role.NECROMANCER) {
                killer.notice(after == ExplodeStage.SPLIT
                        ? "Corpse Explosion grows: one corpse can now strike " + rules.explodeSplitMax() + " enemies."
                        : "Corpse Explosion grows: choose a corpse, then the enemy it strikes.");
            }
        }
        if (victim.getType().isCommander()) {
            killer.addCommanderKill();
            Player victimOwner = players.get(victim.getOwnerId());
            if (victimOwner != null) killer.notice("You slew " + victimOwner.getName() + ".");
        }
    }

    private void commanderFell(Unit commander) {
        Player owner = players.get(commander.getOwnerId());
        if (owner == null) return;
        owner.setNecromancerId(null);
        owner.addDeath();
        owner.setFallen(true);
        owner.setSoul(owner.getSoul() / 2);
        boolean risesLeft = rules.rises() < 0 || owner.getRises() < rules.rises();
        owner.setRespawnAtTick(risesLeft ? tick + rules.respawnTicks() : -1);
        owner.notice("You have fallen. Your legion crumbles to bone.");
        // Only the living crumble: one slain in the same tick as its commander is still its killer's kill.
        for (Unit unit : units.values()) {
            if (unit.getOwnerId() == owner.getId() && unit.isAlive()) unit.collapse();
        }
    }

    /**
     * Raised units last only a while, longer for a stronger necromancer (GameRules#raisedTicks), then
     * return to the dead: no corpse, no credit, as with a dismissal. One without a time yet (from an
     * older save, or carried into a new chapter) is given a full one now.
     */
    private void returnTheRaised() {
        for (Unit unit : new ArrayList<>(units.values())) {
            if (!unit.isRaised() || !unit.isAlive()) continue;
            Player owner = players.get(unit.getOwnerId());
            if (unit.getExpiresAtTick() == Unit.NO_EXPIRY) {
                if (owner != null) unit.setExpiresAtTick(tick + rules.raisedTicks(owner.getLevel()));
                continue;
            }
            if (tick < unit.getExpiresAtTick()) continue;
            noteStealthedDeath(unit);
            events.add(GameEvent.at(GameEvent.Kind.DEATH, unit));
            removeUnit(unit);
            if (owner != null) owner.notice("Your raised " + unit.getType().label + " returns to the dead.");
        }
    }

    /** Units an ability placed for a while, such as a decoy, crumble when their time is up. */
    private void crumbleTheTimed() {
        for (Unit unit : new ArrayList<>(units.values())) {
            if (unit.isRaised() || !unit.isAlive() || unit.getExpiresAtTick() == Unit.NO_EXPIRY) continue;
            if (tick < unit.getExpiresAtTick()) continue;
            noteStealthedDeath(unit);
            events.add(GameEvent.at(GameEvent.Kind.DEATH, unit));
            removeUnit(unit);
        }
    }

    /**
     * The dead stay until raised or exploded. Past the cap the oldest crumble, the map keeping the newest.
     * A corpse lies on the ground: on the unit's tile if that's walkable, else (a flyer over the abyss or the
     * ruins) on the first walkable tile of the nearest ring within 2, else nowhere: it fell into the rift.
     */
    private void leaveCorpse(Unit unit) {
        if (map.isWalkable(unit.getPosition())) {
            layCorpse(unit.getType(), unit.getPosition());
            return;
        }
        for (Position at : rings(unit.getPosition(), 2)) {
            if (map.isWalkable(at)) {
                layCorpse(unit.getType(), at);
                return;
            }
        }
    }

    /** Lays a fresh corpse on the field, with a full decay timer. */
    private void layCorpse(UnitType type, Position at) {
        long decaysAt = rules.corpseDecayTicks() > 0 ? tick + rules.corpseDecayTicks() : Corpse.NEVER;
        Corpse corpse = new Corpse(nextCorpseId++, type, at, decaysAt);
        corpses.put(corpse.id(), corpse);
        while (corpses.size() > rules.maxCorpses()) {
            corpses.remove(corpses.keySet().iterator().next());  // insertion order: the oldest first
        }
    }

    /** Removes every corpse on the field within {@code radius} tiles of {@code from}, 0 for all of them. Ossuaries are not the field. */
    void scatterCorpses(Position from, int radius) {
        corpses.values().removeIf(c -> radius == 0 || c.position().distanceTo(from) <= radius);
    }

    private void decayCorpses() {
        corpses.values().removeIf(c -> c.decaysAtTick() <= tick);
    }

    // ------------------------------------------------------------------ unit behaviour

    private void update(Unit unit) {
        Guard duty = guards.get(unit.getId());
        // Charmed, stunned or rooted, a guard's duty simply ends (bodyguards.md §2).
        if (duty != null && (unit.isRooted() || unit.has(Status.STUNNED) || unit.has(Status.CHARMED))) {
            guards.remove(unit.getId());
            duty = null;
        }
        if (unit.isRooted()) {
            if (tick >= unit.getModeEndsTick()) finishMode(unit);
            return;
        }
        if (unit.has(Status.STUNNED)) return;  // orders are kept, and resume when it ends
        // ≤ NEUTRAL: the wild, and the allies and rivals of docs/design/allies.md. A cast is the unit's tick.
        if (unit.getOwnerId() <= Unit.NEUTRAL && mind.consider(unit)) return;

        StatusEffect taunt = unit.status(Status.TAUNTED);
        if (taunt != null) {
            Unit taunter = units.get(taunt.sourceUnitId());
            if (taunter == null || !taunter.isAlive() || !unit.isHostileTo(taunter, sides) || !inVision(unit, taunter)) {
                unit.remove(Status.TAUNTED);
            } else if (unit.getOrder() != Order.MOVE && unit.getType().canAttack() && canReach(unit, taunter)) {
                // A taunter it can't reach (the melee rule) draws nothing: it can't be made to stand under a flyer.
                engage(unit, taunter, true);
                return;
            }
        }

        Unit target = unit.getTargetId() == null ? null : units.get(unit.getTargetId());
        // A charm beginning or ending can leave a unit aimed at its own side.
        // A target that has gone out of its reach (onto a wall, into the air) is let go, as a lost one is.
        if (target != null && (!target.isAlive() || !unit.isHostileTo(target, sides) || !senses(unit, target)
                || !canReach(unit, target))) {
            target = null;
        }
        if (target != null && unit.isAutoTarget()
                && unit.getPosition().distanceTo(target.getPosition()) > unit.getType().aggroRange + 3) {
            target = null;
        }
        if (target == null && (unit.getTargetId() != null || unit.getOrder() == Order.ATTACK)) {
            if (unit.getOrder() == Order.ATTACK) {
                unit.orderIdle();
            } else {
                unit.clearTarget();
                unit.clearPath();
            }
        }

        // A charmed unit ignores its orders and fights as the wild do, keeping its order for after.
        if (unit.has(Status.CHARMED)) {
            if (target == null) target = acquire(unit);
            if (target != null) engage(unit, target, true);
            return;
        }

        // On guard duty the unit's own order is kept untouched, and waits, as a stun keeps it.
        if (duty != null && guardTick(unit, duty)) return;

        switch (unit.getOrder()) {
            // Idle, four ways (allies.md §6): a player's unit guards, an ally follows its stance, a rival
            // team's unit marches on its goal, and the wild roam.
            case IDLE -> {
                int owner = unit.getOwnerId();
                if (owner > 0) {
                    guard(unit, target);
                } else if (owner == Unit.ALLY) {
                    allies.act(unit);
                } else if (isRival(unit)) {
                    march(unit, target);
                } else {
                    roam(unit, target);
                }
            }
            case MOVE -> {
                // A rival's only plain move is the way round a foe it couldn't reach: on its beat it marches again.
                if (isRival(unit) && onBeat(unit)) {
                    unit.orderIdle();
                    march(unit, null);
                } else {
                    followOrder(unit);
                }
            }
            case ATTACK_MOVE -> {
                if (target == null) target = acquire(unit);
                if (target != null) {
                    if (isRival(unit)) {
                        rivalEngage(unit, target, true);
                    } else {
                        engage(unit, target, true);
                    }
                } else {
                    followOrder(unit);
                }
            }
            case ATTACK -> engage(unit, target, true);
            case MEND, SET_TRAP -> { }
        }
    }

    /**
     * A player's idle unit holds its post. It fights any enemy within its aggro range, but only while
     * that enemy is also within aggro range of the post. When the fight is over it walks back, so a
     * unit with long senses (a raised hunter) can't chain from fight to fight across the map and die
     * alone.
     */
    void guard(Unit unit, Unit target) {
        Position post = unit.getPost();
        if (post == null) {
            post = unit.getPosition();
            unit.setPost(post);
        }
        if (defend(unit, target, post)) return;
        // A climber posted on the wall walks back until it's on the rampart again, not on the ground beside it.
        boolean offItsWall = map.terrainAt(post) == Terrain.RAMPART && unit.getType().movement == Movement.CLIMBS
                && map.terrainAt(unit.getPosition()) != Terrain.RAMPART;
        if ((unit.getPosition().distanceTo(post) > 1 || offItsWall) && !stepToward(unit, post, false)) {
            unit.setPost(unit.getPosition());  // the way back is gone: guard here instead
        }
    }

    /**
     * The fight half of {@link #guard}: an enemy within the unit's aggro range that is also within aggro
     * range of {@code post}, the one it already has if that still holds. Returns whether it fights.
     */
    boolean defend(Unit unit, Unit target, Position post) {
        if (target != null && target.getPosition().distanceTo(post) > unit.getType().aggroRange) {
            unit.clearTarget();
            unit.clearPath();
            target = null;
        }
        if (target == null) target = acquire(unit, post);
        if (target == null) return false;
        engage(unit, target, unit.getType().chasesWhenIdle);
        return true;
    }

    /** The wild's idle rules: the nearest enemy in aggro, chased as its type chases, else a wander. */
    void roam(Unit unit, Unit target) {
        if (target == null) target = acquire(unit);
        if (target != null) {
            engage(unit, target, unit.getType().chasesWhenIdle);
        } else {
            wander(unit);
        }
    }

    /**
     * A rival team's idle tick (allies.md §3 "Rival teams"): it fights what is in its aggro, as the wild do;
     * with nothing there, every {@link #MARCH_TICKS} ticks it attack-moves to the tile of the nearest living
     * unit of its goal type, so it cuts through whatever it meets on the way. With no goal named, or none in
     * the world yet, it roams. Read from the tick and the world alone, so a save replays it alike.
     */
    private void march(Unit unit, Unit target) {
        if (target == null) target = acquire(unit);
        if (target != null) {
            rivalEngage(unit, target, unit.getType().chasesWhenIdle);
            return;
        }
        Unit goal = unit.getGoal() == null ? null : nearestOfType(unit, unit.getGoal());
        if (goal == null) {
            wander(unit);
        } else if (onBeat(unit)) {
            unit.orderMove(goal.getPosition(), true);
        }
    }

    /** A rival team's unit: an owner of −2 or below. */
    private static boolean isRival(Unit unit) {
        return unit.getOwnerId() <= Unit.rivalOwner(0);
    }

    /** A rival's beat, every {@link #MARCH_TICKS} ticks, staggered by id so rivals don't all search on one tick. */
    private boolean onBeat(Unit unit) {
        return (tick + unit.getId()) % MARCH_TICKS == 0;
    }

    /**
     * {@link #engage} for a rival, which lets go of a foe it has no way to: when the chase gives up, it drops
     * the foe and walks on toward its goal with a plain move, which takes no new target, until its next beat
     * (allies.md §3: it marches on, rather than stand forever before a foe across the rift). A rival with no
     * goal keeps the wild's rule.
     */
    private void rivalEngage(Unit unit, Unit target, boolean chase) {
        if (inRange(unit, target) || !chase) {
            engage(unit, target, chase);
            return;
        }
        if (stepToward(unit, target.getPosition(), true)) return;
        Unit goal = unit.getGoal() == null ? null : nearestOfType(unit, unit.getGoal());
        if (goal == null) return;
        unit.clearTarget();
        unit.clearPath();
        unit.orderMove(goal.getPosition(), false);
    }

    /** The living unit of type {@code typeName} nearest to {@code unit}, ties to the lowest id; null when none lives. */
    private Unit nearestOfType(Unit unit, String typeName) {
        Position from = unit.getPosition();
        return units.values().stream()
                .filter(u -> u != unit && u.isAlive() && u.getType().name().equals(typeName))
                .min(Comparator.<Unit>comparingInt(u -> u.getPosition().distanceTo(from)).thenComparingInt(Unit::getId))
                .orElse(null);
    }

    // ------------------------------------------------------------------ bodyguards (docs/design/bodyguards.md)

    /**
     * A hostile unit hurt {@code commander}: guards already on duty for it keep their attackers and wait
     * longer, and the nearest eligible units fill the free places against {@code attacker}. Anything but a
     * player's commander, or a blow from its own side, calls no one.
     */
    private void callGuards(Unit commander, Unit attacker) {
        // A blow that kills the commander calls no one.
        if (rules.guardCount() <= 0 || attacker == null || !commander.isAlive() || !attacker.isHostileTo(commander, sides)) return;
        Player owner = players.get(commander.getOwnerId());
        if (owner == null || owner.getNecromancerId() == null || owner.getNecromancerId() != commander.getId()) return;

        long until = tick + rules.guardTicks();
        Set<Integer> slots = new HashSet<>();
        for (var it = guards.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            Guard duty = entry.getValue();
            if (duty.commanderId() != commander.getId()) continue;
            Unit held = units.get(duty.attackerId());
            if (held == null || !held.isAlive()) {
                it.remove();  // its attacker is gone: no longer on duty, so free to be called again
                continue;
            }
            entry.setValue(new Guard(duty.commanderId(), duty.attackerId(), duty.slot(), until));
            slots.add(duty.slot());
        }
        int free = rules.guardCount() - slots.size();
        if (free <= 0) return;

        Position at = commander.getPosition();
        List<Unit> called = units.values().stream()
                .filter(unit -> !guards.containsKey(unit.getId()) && canGuard(unit, commander, attacker))
                .sorted(Comparator.<Unit>comparingInt(unit -> unit.getPosition().distanceTo(at)).thenComparingInt(Unit::getId))
                .limit(free)
                .toList();
        int slot = 0;
        for (Unit unit : called) {
            while (slots.contains(slot)) slot++;
            slots.add(slot);
            guards.put(unit.getId(), new Guard(commander.getId(), attacker.getId(), slot, until));
        }
    }

    /**
     * Whether a unit can be called to guard: its own side's fighter, free, idle or attack-moving, near, and
     * able to reach the attacker (the melee rule), so a slot goes to a unit that can fight.
     */
    private boolean canGuard(Unit unit, Unit commander, Unit attacker) {
        return unit != commander && unit.isAlive() && unit.getOwnerId() == commander.getOwnerId()
                && unit.getType().canAttack() && canReach(unit, attacker)
                && !unit.has(Status.CHARMED) && !unit.has(Status.STUNNED) && !unit.isRooted()
                && (unit.getOrder() == Order.IDLE || unit.getOrder() == Order.ATTACK_MOVE)
                && unit.getPosition().distanceTo(commander.getPosition()) <= rules.guardRange();
    }

    /**
     * A guard's tick: strike its attacker when it can, else get in front of the commander, else close in.
     * Returns false, its duty ended, when the attacker is dead, no longer hostile or sensed, or out of its reach, or past the
     * leash, the commander is dead, or the commander has been left alone long enough.
     */
    private boolean guardTick(Unit unit, Guard duty) {
        Unit commander = units.get(duty.commanderId());
        Unit attacker = units.get(duty.attackerId());
        if (commander == null || !commander.isAlive() || attacker == null || !attacker.isAlive()
                || !unit.isHostileTo(attacker, sides) || !senses(unit, attacker) || !canReach(unit, attacker)
                || attacker.getPosition().distanceTo(commander.getPosition()) > rules.guardLeash()
                || tick >= duty.untilTick()) {
            guards.remove(unit.getId());
            return false;
        }
        Position foe = attacker.getPosition();
        int distance = unit.getPosition().distanceTo(foe);
        boolean inRange = distance <= unit.getType().range && canReach(unit, attacker)
                && (distance <= 1 || lineOfSight(unit, attacker));
        if (inRange && tick >= unit.getAttackReadyTick()) {
            unit.clearPath();
            strike(unit, attacker);
            return true;
        }
        Position screen = screenTile(commander.getPosition(), foe, duty.slot());
        // A screen that can't be reached (taken, cut off, or the unit can't move) closes on the attacker instead.
        if (distance > screen.distanceTo(foe) && stepToward(unit, screen, false)) return true;
        if (!inRange) stepToward(unit, foe, true);
        return true;  // else hold: in range, waiting on its attack
    }

    /**
     * Where a guard in this slot stands to screen the commander at {@code from} from the attacker at
     * {@code foe}: up to two tiles out along the line between them, then sideways by the slot's offset
     * (0, +1, -1, +2, -2). Off the map or unwalkable, the slot-0 tile, then the attacker's own.
     */
    private Position screenTile(Position from, Position foe, int slot) {
        int d = from.distanceTo(foe);
        if (d <= 1) return foe;
        int dx = foe.x() - from.x();
        int dy = foe.y() - from.y();
        double along = Math.min(2, d - 1) / (double) d;
        double x = from.x() + dx * along;
        double y = from.y() + dy * along;
        int offset = (slot + 1) / 2 * (slot % 2 == 1 ? 1 : -1);
        Position sideways = new Position((int) Math.round(x - dy * offset / (double) d),
                (int) Math.round(y + dx * offset / (double) d));
        if (open(sideways)) return sideways;
        Position straight = new Position((int) Math.round(x), (int) Math.round(y));
        return open(straight) ? straight : foe;
    }

    private boolean open(Position p) {
        return map.inBounds(p) && map.isWalkable(p);
    }

    private void finishMode(Unit unit) {
        if (unit.getOrder() == Order.MEND) {
            unit.healFully();
            unit.orderIdle();
            events.add(GameEvent.at(GameEvent.Kind.MEND, unit));
        } else if (unit.getOrder() == Order.SET_TRAP) {
            unit.orderIdle();
            layTrap(unit);
        }
    }

    /**
     * Lays a trap underfoot and steps forward off it. If the way ahead is blocked, the warden is
     * left standing on its own trap and springs it, just as a robot that could not move off its
     * mine stepped on it.
     */
    private void layTrap(Unit warden) {
        Position here = warden.getPosition();
        if (traps.containsKey(here)) return;

        List<Trap> own = traps.values().stream().filter(t -> t.ownerId() == warden.getOwnerId()).toList();
        if (own.size() >= rules.maxTrapsPerPlayer()) {
            traps.remove(own.get(0).position());
        }
        Trap trap = new Trap(nextTrapId++, warden.getOwnerId(), here);
        traps.put(here, trap);
        events.add(GameEvent.at(GameEvent.Kind.TRAP_SET, warden));

        Position ahead = warden.ahead();
        if (canStand(warden.getType(), ahead)) {
            moveUnit(warden, ahead);
        } else {
            springTrap(warden, trap);
        }
    }

    private void springTrap(Unit victim, Trap trap) {
        traps.remove(trap.position());
        hit(victim, rules.trapDamage(), Element.PHYSICAL, trap.ownerId());
        events.add(GameEvent.at(GameEvent.Kind.TRAP_SPRUNG, victim, trap.position()));
    }

    /** Picks the nearest visible enemy within aggro range, and remembers it as the unit's target. */
    private Unit acquire(Unit unit) {
        return acquire(unit, null);
    }

    /** As above, and when {@code post} is given, only an enemy also within aggro range of it. */
    private Unit acquire(Unit unit, Position post) {
        if (!unit.getType().canAttack()) return null;
        int aggro = unit.getType().aggroRange;
        Unit best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Unit other : units.values()) {
            // A structure is struck only on purpose: an order, a blocked way, an area (§3).
            if (!other.isAlive() || other.getType().isStructure() || !unit.isHostileTo(other, sides)) continue;
            int distance = unit.getPosition().distanceTo(other.getPosition());
            if (distance > aggro || distance >= bestDistance) continue;
            if (post != null && post.distanceTo(other.getPosition()) > aggro) continue;
            if (!(canReach(unit, other) || descendsTo(unit, other)) || !lineOfSight(unit, other)) continue;
            if (!senses(unit, other)) continue;
            best = other;
            bestDistance = distance;
        }
        if (best != null) unit.acquire(best.getId());
        return best;
    }

    private void engage(Unit unit, Unit target, boolean chase) {
        // A wild, ally or rival climber on the wall comes down only for a hostile within its descend (§3 Wall defenders).
        if (chase && heldOnWall(unit) && unit.getPosition().distanceTo(target.getPosition()) > unit.getType().descendRange) {
            chase = false;
        }
        if (inRange(unit, target)) {
            unit.clearPath();
            if (tick >= unit.getAttackReadyTick()) strike(unit, target);
            return;
        }
        if (chase) stepToward(unit, target.getPosition(), true);
    }

    /** Whether the target is within the unit's range, reachable (the melee rule), and in sight unless beside it. */
    private boolean inRange(Unit unit, Unit target) {
        int distance = unit.getPosition().distanceTo(target.getPosition());
        return distance <= unit.getType().range && canReach(unit, target)
                && (distance <= 1 || lineOfSight(unit, target));
    }

    /**
     * One blow, of the attacker type's element. EMPOWERED changes it once, and striking ends stealth.
     * Splash, and CLEAVING within a tile, hit the enemies around the target for half, of the same element:
     * those the attacker could reach (the melee rule).
     */
    private void strike(Unit attacker, Unit target) {
        UnitType type = attacker.getType();
        events.add(GameEvent.attack(attacker, target));
        attacker.remove(Status.STEALTHED);
        int damage = outgoing(attacker, target, type.damage);
        if (attacker.has(Status.EMPOWERED)) {
            damage = damage * attacker.magnitude(Status.EMPOWERED) / 100;
            attacker.remove(Status.EMPOWERED);
        }
        Element element = type.element;
        int side = attacker.allegiance();  // a charmed unit's blows count for its charmer's side
        if (target.takeStrike(damage, element, side, random)) tellImmunity(target, element, side);
        callGuards(target, attacker);

        int around = Math.max(type.splashRadius, attacker.has(Status.CLEAVING) ? 1 : 0);
        if (around > 0) {
            for (Unit other : units.values()) {
                if (other == target || !other.isAlive() || !attacker.isHostileTo(other, sides) || !canReach(attacker, other)) continue;
                if (other.getPosition().distanceTo(target.getPosition()) <= around) {
                    other.takeDamage(damage / 2, element, side);
                    callGuards(other, attacker);
                }
            }
        }
        attacker.setAttackReadyTick(tick + type.attackCooldown);
    }

    private boolean inVision(Unit unit, Unit other) {
        return unit.getPosition().distanceTo(other.getPosition()) <= unit.getType().visionRange
                && lineOfSight(unit, other);
    }

    private void followOrder(Unit unit) {
        Position destination = unit.getDestination();
        if (destination == null || unit.getPosition().equals(destination)) {
            unit.orderIdle();
            return;
        }
        if (!stepToward(unit, destination, false)) {
            unit.orderIdle();
        }
    }

    private void wander(Unit unit) {
        if (unit.getType().stationary || tick < unit.getNextWanderTick()) return;
        unit.setNextWanderTick(tick + 50 + random.nextInt(100));
        Position here = unit.getPosition();
        Position spot = here.offset(random.nextInt(9) - 4, random.nextInt(9) - 4);
        // On walkable ground only, a flyer too, so the wild never drift over the rift. A defender held on the
        // wall routes along the rampart only (stepToward), so a spot below it gets no nearer than the wall's edge.
        if (map.inBounds(spot) && map.isWalkable(spot) && !taken(unit.getType(), spot)) {
            unit.orderMove(spot, true);
        }
    }

    /**
     * Takes at most one step towards {@code goal}. Units route around their own and their team-mates'
     * traps; enemy traps are invisible to the pathfinder, which is the point of them.
     *
     * @return false when the unit has given up: no route exists, or it is next to a goal tile
     *         that someone else is standing on
     */
    boolean stepToward(Unit unit, Position goal, boolean chasing) {
        if (unit.getType().stationary) return false;
        if (tick < unit.getMoveReadyTick() || unit.has(Status.ROOTED)) return true;

        UnitType type = unit.getType();
        Map<Position, Unit> layer = layerOf(type);
        // A flyer springs no trap, so it routes round none.
        Predicate<Position> ownTrap = layer == air ? p -> false : p -> {
            Trap trap = traps.get(p);
            return trap != null && (trap.ownerId() == unit.getOwnerId() || sides.friendly(trap.ownerId(), unit.allegiance()));
        };

        // A defender held on the wall routes along the rampart only; only a chase (engage, within its descend) takes it down.
        Predicate<Position> closed = !chasing && heldOnWall(unit)
                ? closedTo(unit).or(p -> map.terrainAt(p) != Terrain.RAMPART) : closedTo(unit);
        boolean goalMoved = !goal.equals(unit.getPathGoal());
        boolean due = tick - unit.getPathComputedTick() >= 3;
        if (unit.path().isEmpty() ? (goalMoved || due) : (goalMoved && due)) {
            if (searchesLeft()) {
                long before = pathfinder.expanded();
                unit.setPath(pathfinder.findPath(unit.getPosition(), goal, ownTrap, type.movement, breach(unit), closed), goal, tick);
                nodesThisTick += pathfinder.expanded() - before;
            } else {
                // Over a horde's budget the unit keeps its order, walks on along any route it has, and asks again next tick.
                refused(unit);
                if (unit.path().isEmpty()) return true;
            }
        }
        Position next = unit.path().peekFirst();
        if (next == null) return false;

        // The way runs through a structure it breaks: it strikes that instead of moving, and keeps its order
        // and its route, so the route isn't searched again each tick while it strikes.
        Unit standing = structures.get(next);
        if (standing != null && breaks(unit, next)) {
            unit.resetBlocked();
            if (inRange(unit, standing) && tick >= unit.getAttackReadyTick()) strike(unit, standing);
            return true;
        }
        Unit blocker = layer.get(next);
        if (blocker == null && standing != null && !passes(unit, next)) blocker = standing;
        if (blocker != null && blocker != unit) {
            unit.incrementBlocked();
            if (unit.getBlockedTicks() < 3) return true;
            if (!chasing && next.equals(goal)) return false;
            if (!searchesLeft()) {
                refused(unit);
                return true;
            }

            long before = pathfinder.expanded();
            List<Position> detour = pathfinder.findPath(unit.getPosition(), goal, p -> {
                Unit other = layer.get(p);
                return (other != null && other != unit) || ownTrap.test(p);
            }, type.movement, breach(unit), closed, rules.detourSearchLimit());
            nodesThisTick += pathfinder.expanded() - before;
            unit.setPath(detour, goal, tick);
            return !detour.isEmpty() || chasing;
        }

        unit.path().pollFirst();
        unit.resetBlocked();
        moveUnit(unit, next);
        return true;
    }

    /** Whether a route search or a detour may start this tick: always, unless a horde's node budget is spent. */
    private boolean searchesLeft() {
        return rules.pathNodesPerTick() == 0 || nodesThisTick < rules.pathNodesPerTick();
    }

    /**
     * The order units are updated in this tick: insertion order, except that in a horde world the units refused a
     * search on an earlier tick go first, longest-waiting first, ties in insertion order (sight-and-scale.md §3).
     * With nobody waiting, as always without horde, it is insertion order.
     */
    private List<Unit> visitOrder() {
        List<Unit> order = new ArrayList<>(units.values());
        if (pathWaits.isEmpty()) return order;
        pathWaits.keySet().retainAll(units.keySet());
        List<Unit> waiting = new ArrayList<>();
        List<Unit> rest = new ArrayList<>();
        for (Unit unit : order) (pathWaits.containsKey(unit.getId()) ? waiting : rest).add(unit);
        // A stable sort, so equal waits keep insertion order.
        waiting.sort(Comparator.comparingLong(unit -> pathWaits.get(unit.getId())));
        waiting.addAll(rest);
        return waiting;
    }

    /** Notes that a unit was refused a search: it waits from this tick, unless it was already waiting. */
    private void refused(Unit unit) {
        refusedThisUpdate = true;
        pathWaits.putIfAbsent(unit.getId(), tick);
    }

    /** The units waiting for a search, by id, with the tick each was first refused. */
    Map<Integer, Long> pathWaits() {
        return Collections.unmodifiableMap(pathWaits);
    }

    /** Path nodes this tick's route searches and detours have expanded so far (the whole last tick, between ticks). */
    long nodesThisTick() {
        return nodesThisTick;
    }

    /** Moves a unit one tile, charges its move cooldown, and springs any trap it lands on. */
    private void moveUnit(Unit unit, Position next) {
        place(unit, next);
        // A flyer's step costs the same over any terrain.
        long cooldown = flies(unit.getType()) ? unit.getType().moveCooldown
                : (long) unit.getType().moveCooldown * map.terrainAt(next).moveCostMultiplier;
        int pace = 100 - unit.magnitude(Status.HASTE) + unit.magnitude(Status.SLOW);
        unit.setMoveReadyTick(tick + Math.max(1, cooldown * pace / 100));
    }

    /**
     * Puts a unit on a tile at once, as a step or a dash does, springing any trap there on the trap's
     * owner's units (a warden left standing on its own trap) and on the hostile; a team-mate passes over it.
     * A flyer passes over every trap.
     */
    void place(Unit unit, Position next) {
        Map<Position, Unit> layer = layerOf(unit.getType());
        layer.remove(unit.getPosition());
        unit.stepTo(next);
        layer.put(next, unit);
        if (layer == air) return;

        Trap trap = traps.get(next);
        if (trap != null && (trap.ownerId() == unit.getOwnerId() || !sides.friendly(trap.ownerId(), unit.allegiance()))) {
            springTrap(unit, trap);
        }
    }

    // ------------------------------------------------------------------ helpers

    private Unit addUnit(UnitType type, int ownerId, Position position, boolean raised) {
        Unit unit = new Unit(nextUnitId++, type, ownerId, position, raised);
        // A stealthed type is created hidden, however it comes to stand (sight-and-scale.md §3); rebuild
        // doesn't come through here, so a resumed unit keeps exactly the status it was saved with.
        if (type.startsStealthed) unit.apply(new StatusEffect(Status.STEALTHED, 0, Long.MAX_VALUE, unit.getId()));
        units.put(unit.getId(), unit);
        stand(unit);
        return unit;
    }

    /** Puts a unit in its layer, and a structure that blocks sight in the cover. */
    private void stand(Unit unit) {
        layerOf(unit.getType()).put(unit.getPosition(), unit);
        if (unit.getType().isStructure() && unit.getType().blocksSight) cover.block(unit.getPosition());
    }

    private void removeUnit(Unit unit) {
        units.remove(unit.getId());
        guards.remove(unit.getId());
        Map<Position, Unit> layer = layerOf(unit.getType());
        if (layer.get(unit.getPosition()) == unit) {
            layer.remove(unit.getPosition());
            if (layer == structures) cover.clear(unit.getPosition());
        }
    }

    /** The layer a unit of this type stands in: the structures' for a structure, the air for a flyer, else the ground. */
    private Map<Position, Unit> layerOf(UnitType type) {
        if (type.isStructure()) return structures;
        return flies(type) ? air : occupancy;
    }

    /** Whether the tile is taken for a unit of this type: its layer holds someone, or, for a walker, a structure stands there. */
    private boolean taken(UnitType type, Position p) {
        Map<Position, Unit> layer = layerOf(type);
        return layer.containsKey(p) || layer == occupancy && structures.containsKey(p);
    }

    private static boolean flies(UnitType type) {
        return type.movement == Movement.FLIES;
    }

    /** How high the unit stands: from how it moves and the tile under it, never stored. */
    Elevation elevation(Unit unit) {
        return Elevation.of(unit.getType().movement, map.terrainAt(unit.getPosition()));
    }

    /**
     * The melee rule (structures-and-flight.md §3): a melee unit reaches only a target at its own
     * elevation, unless it flies; a ranged unit reaches every elevation, subject to line of sight.
     */
    boolean canReach(Unit attacker, Unit target) {
        if (!attacker.getType().isMelee()) return true;
        Elevation from = elevation(attacker);
        return from == Elevation.AIR || from == elevation(target);
    }

    /**
     * Whether a wild, ally or rival unit is held on the wall (structures-and-flight.md §3 "Wall defenders"):
     * a climber on a rampart leaves it only to chase a hostile within its descend.
     */
    boolean heldOnWall(Unit unit) {
        return unit.getOwnerId() <= Unit.NEUTRAL && elevation(unit) == Elevation.WALL;
    }

    /**
     * Whether a unit on the wall that can't reach a ground target from there would come down to it: it's within
     * the unit's descend, so it reaches it once down. Only a climber with a descend; never anything in the air.
     */
    private boolean descendsTo(Unit unit, Unit target) {
        return elevation(unit) == Elevation.WALL && elevation(target) == Elevation.GROUND
                && unit.getPosition().distanceTo(target.getPosition()) <= unit.getType().descendRange;
    }

    /** Line of sight between two units, at the higher of their elevations, through the world's cover. */
    boolean lineOfSight(Unit a, Unit b) {
        Elevation ea = elevation(a), eb = elevation(b);
        Elevation higher = ea.compareTo(eb) >= 0 ? ea : eb;
        return map.hasLineOfSight(a.getPosition(), b.getPosition(), higher, cover);
    }

    /** The player's commander unit, alive, or null while they're down. */
    Unit commanderOf(Player player) {
        Integer id = player.getNecromancerId();
        if (id == null) return null;
        Unit commander = units.get(id);
        return commander != null && commander.isAlive() ? commander : null;
    }

    /** The unit's guard duty, or null when it has none. */
    Guard guardOf(int unitId) {
        return guards.get(unitId);
    }

    /** The tiles standing structures hide from the ground. */
    Cover cover() {
        return cover;
    }

    /** Whoever stands on the tile, or null. */
    Unit unitAt(Position p) {
        return occupancy.get(p);
    }

    /** Whoever stands on the tile: a structure, then the ground unit, then the flyer over it. */
    List<Unit> unitsAt(Position p) {
        List<Unit> out = new ArrayList<>(2);
        Unit standing = structures.get(p), ground = occupancy.get(p), flyer = air.get(p);
        if (standing != null) out.add(standing);
        if (ground != null) out.add(ground);
        if (flyer != null) out.add(flyer);
        return out;
    }

    void event(GameEvent event) {
        events.add(event);
    }

    void addReveal(Visibility.Reveal reveal) {
        reveals.add(reveal);
    }

    /** A route for a dash, around other units in its layer and, for a walker, round every structure: a dash breaks nothing and stops at a gate. */
    List<Position> pathFor(Unit unit, Position goal) {
        Map<Position, Unit> layer = layerOf(unit.getType());
        return pathfinder.findPath(unit.getPosition(), goal, p -> {
            Unit other = layer.get(p);
            return other != null && other != unit;
        }, unit.getType().movement, NO_EXTRA_COST, layer == occupancy ? structures::containsKey : p -> false);
    }

    /**
     * Whether the unit may walk through the structure tile (structures-and-flight.md §3): a flyer passes
     * both kinds, a unit friendly to it passes a GATE, and nothing else passes. A tile with no structure passes.
     */
    private boolean passes(Unit unit, Position p) {
        Unit s = structures.get(p);
        if (s == null || flies(unit.getType())) return true;
        return s.getType().structure == UnitType.Structure.GATE && !unit.isHostileTo(s, sides);
    }

    /**
     * Whether the unit breaks its way through the structure tile: it's hostile, the unit can strike it and
     * reach it (the melee rule, so a melee climber on a rampart breaks no gate below), and it walks.
     */
    private boolean breaks(Unit unit, Position p) {
        Unit s = structures.get(p);
        return s != null && unit.isHostileTo(s, sides) && unit.getType().canAttack() && !flies(unit.getType())
                && canReach(unit, s);
    }

    /** A route's extra cost: {@link GameRules#breachCost()} on each tile the unit breaks, else none. */
    private ToIntFunction<Position> breach(Unit unit) {
        int cost = rules.breachCost();
        return p -> breaks(unit, p) ? cost : 0;
    }

    /** The tiles closed to the unit's route as walls are: a structure it neither passes nor breaks. */
    private Predicate<Position> closedTo(Unit unit) {
        return p -> structures.containsKey(p) && !passes(unit, p) && !breaks(unit, p);
    }

    /** A unit an ability places for no energy: in the legion, and crumbling after {@code ticks} if that's not 0. */
    Unit summonFree(UnitType type, Player player, Position spot, int ticks) {
        return summonFree(type, player.getId(), spot, ticks);
    }

    /** As above, for any owner: a creature's skill summons with the creature's. */
    Unit summonFree(UnitType type, int ownerId, Position spot, int ticks) {
        Unit unit = addUnit(placed(type), ownerId, spot, false);
        if (ticks > 0) unit.setExpiresAtTick(tick + ticks);
        events.add(GameEvent.at(GameEvent.Kind.SUMMON, unit));
        return unit;
    }

    /**
     * What a summon puts on the field: one of a summon entry's variants, picked with the world's seeded
     * random so a save replays the same pick, or the type itself when it has none.
     */
    private UnitType placed(UnitType type) {
        return type.variants.isEmpty() ? type : type.variants.get(random.nextInt(type.variants.size()));
    }

    /** Summoned legion members: what the legion cap limits. Raised ones don't count against it. */
    private int legionSize(Player player) {
        return countLegion(player, false);
    }

    private int countLegion(Player player, boolean raised) {
        int size = 0;
        for (Unit unit : units.values()) {
            if (unit.getOwnerId() == player.getId() && !unit.getType().isCommander() && unit.isAlive()
                    && unit.isRaised() == raised) {
                size++;
            }
        }
        return size;
    }

    private List<Unit> ownedUnits(Player player, List<Integer> ids) {
        List<Unit> owned = new ArrayList<>();
        for (Integer id : ids) {
            Unit unit = units.get(id);
            if (unit != null && unit.isAlive() && unit.getOwnerId() == player.getId()) owned.add(unit);
        }
        return owned;
    }

    /**
     * Owned units that will take an order. Units that are mending or laying a trap are committed,
     * as a Robot Worlds robot could not move while it repaired or set a mine; a charmed one isn't listening.
     */
    private List<Unit> commandable(Player player, List<Integer> ids) {
        List<Unit> units = loyalUnits(player, ids);
        units.removeIf(Unit::isRooted);
        return units;
    }

    /** Owned units that still answer to their owner: a charmed one isn't listening, to orders, fusing, mending or dismissal. */
    private List<Unit> loyalUnits(Player player, List<Integer> ids) {
        List<Unit> units = ownedUnits(player, ids);
        units.removeIf(u -> u.has(Status.CHARMED));
        return units;
    }

    /** A stunned commander can't raise, detonate, collect or fuse, as it can't cast (creature-skills.md §3). */
    private boolean refusedAsStunned(Player player) {
        Unit commander = commanderOf(player);
        if (commander == null || !commander.has(Status.STUNNED)) return false;
        player.notice("You are stunned.");
        return true;
    }

    private static Position centroid(List<Unit> group) {
        double x = 0, y = 0;
        for (Unit unit : group) {
            x += unit.getPosition().x();
            y += unit.getPosition().y();
        }
        return new Position((int) Math.round(x / group.size()), (int) Math.round(y / group.size()));
    }

    /**
     * The nearest walkable tile within {@code radius} of {@code centre} that is empty in the type's layer,
     * searching ring by ring. Walkable even for a flyer: a summoned or raised flyer rises from the ground.
     */
    Position freeTileNear(Position centre, int radius, UnitType type) {
        for (Position p : rings(centre, radius)) {
            if (map.isWalkable(p) && !taken(type, p)) return p;
        }
        return null;
    }

    /** The nearest tile within {@code radius} of {@code centre} where a unit of this type {@link #canStand}, ring by ring. */
    Position landingNear(Position centre, int radius, UnitType type) {
        for (Position p : rings(centre, radius)) {
            if (canStand(type, p)) return p;
        }
        return null;
    }

    /** Tiles around {@code target} the movement may stand on, nearest first, one per unit in a group move. */
    private List<Position> formationSlots(Position target, int count, Movement movement) {
        List<Position> slots = new ArrayList<>();
        for (Position p : rings(target, 8)) {
            if (movement.canStand(map.terrainAt(p))) slots.add(p);
            if (slots.size() == count) break;
        }
        return slots;
    }

    private List<Position> rings(Position centre, int radius) {
        List<Position> out = new ArrayList<>();
        for (int r = 0; r <= radius; r++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != r) continue;
                    Position p = centre.offset(dx, dy);
                    if (map.inBounds(p)) out.add(p);
                }
            }
        }
        return out;
    }

    /** A random walkable tile, empty in {@code layer}, not trapped, and that far from every commander hostile to {@code ownerId}. */
    private Position randomFreeTile(int clearanceFromNecromancers, Map<Position, Unit> layer, int ownerId) {
        for (int attempt = 0; attempt < 500; attempt++) {
            Position p = new Position(random.nextInt(map.getWidth()), random.nextInt(map.getHeight()));
            if (!map.isWalkable(p) || layer.containsKey(p) || traps.containsKey(p)) continue;
            if (layer == occupancy && structures.containsKey(p)) continue;
            if (clearanceFromNecromancers > 0 && nearAHostileCommander(p, clearanceFromNecromancers, ownerId)) continue;
            return p;
        }
        return null;
    }

    /** A random tile in the area where a unit of this type may rise: walkable ground, free in its layer. */
    private Position randomFreeTileIn(int[] area, UnitType type) {
        for (int attempt = 0; attempt < 300; attempt++) {
            Position p = new Position(area[0] + random.nextInt(area[2] - area[0] + 1),
                    area[1] + random.nextInt(area[3] - area[1] + 1));
            if (map.isWalkable(p) && isFree(p, type)) return p;
        }
        return null;
    }

    private boolean nearAHostileCommander(Position p, int distance, int ownerId) {
        for (Player player : players.values()) {
            if (sides.friendly(ownerId, player.getId())) continue;
            Unit commander = commanderOf(player);
            if (commander != null && commander.getPosition().distanceTo(p) < distance) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ what a campaign has taught

    /**
     * Teaches a locked name (a unit type name or an ability id) to this world. With {@code tell}, each player
     * whose commander had it locked hears "You learned {label}."; a name already learned changes nothing.
     */
    public void learn(String name, boolean tell) {
        if (!learned.add(name) || !tell) return;
        for (Player player : players.values()) {
            Commander commander = player.commander();
            if (commander.locked().contains(name)) player.notice("You learned " + labelOf(commander, name) + ".");
        }
    }

    /**
     * Whether this world has been taught the name, whoever's kit locks it. No game code needs it: the
     * tests use it to read what the world has learned where no player's kit locks the name, as after a
     * resume, whose players are always the shipped necromancer.
     */
    public boolean hasLearned(String name) {
        return learned.contains(name);
    }

    public boolean isLocked(Player player, String name) {
        return player.commander().locked().contains(name) && !learned.contains(name);
    }

    /** The player's commander's locked names not yet learned, in roster order; [] for none. */
    public List<String> lockedFor(Player player) {
        return player.commander().locked().stream().filter(name -> !learned.contains(name)).toList();
    }

    /** The necromancer's own actions are kit abilities, so a lock on one holds on its command too. */
    private boolean refusedAsLocked(Player player, String abilityId) {
        if (!isLocked(player, abilityId)) return false;
        player.notice(labelOf(player.commander(), abilityId) + " is not learned yet.");
        return true;
    }

    private static String labelOf(Commander commander, String name) {
        for (UnitType type : commander.retinue()) {
            if (type.name().equals(name)) return type.label;
        }
        Ability ability = commander.ability(name);
        return ability != null ? ability.label() : name;
    }

    // ------------------------------------------------------------------ saving

    /** Everything needed to rebuild this world, between ticks. Loop thread only. */
    public EngineState capture() {
        return new EngineState(tick, nextPlayerId.get(), nextUnitId, nextCorpseId, nextTrapId,
                startArea == null ? null : List.of(startArea[0], startArea[1], startArea[2], startArea[3]),
                players.values().stream().map(Player::capture).toList(),
                units.values().stream().map(Unit::capture).toList(),
                List.copyOf(corpses.values()),
                List.copyOf(traps.values()),
                pathWaits);
    }

    /** A world carrying on from a capture, on the map and rules it was captured with. */
    public static GameEngine rebuild(GameMap map, GameRules rules, Random random, EngineState state) {
        GameEngine engine = new GameEngine(map, rules, random);
        engine.tick = state.tick();
        engine.nextPlayerId.set(state.nextPlayerId());
        engine.nextUnitId = state.nextUnitId();
        engine.nextCorpseId = state.nextCorpseId();
        engine.nextTrapId = state.nextTrapId();
        List<Integer> area = state.startArea();
        if (area != null) engine.startArea = new int[]{area.get(0), area.get(1), area.get(2), area.get(3)};
        for (PlayerState saved : state.players()) {
            Player player = Player.restore(saved);
            player.raiseTo(rules.startLevel());
            engine.players.put(player.getId(), player);
        }
        // Placed in the order they were created, as addUnit and stepTo would have filled the occupancy.
        for (UnitState saved : state.units()) {
            Unit unit = Unit.restore(saved);
            engine.units.put(unit.getId(), unit);
            engine.stand(unit);
        }
        // The charm's side isn't saved, only its source; nothing else about the unit changes.
        for (Unit unit : engine.units.values()) {
            if (!unit.has(Status.CHARMED)) continue;
            Unit charmer = engine.units.get(unit.status(Status.CHARMED).sourceUnitId());
            if (charmer != null) unit.charmedBy(charmer.allegiance());
        }
        for (Corpse corpse : state.corpses()) engine.corpses.put(corpse.id(), corpse);
        for (Trap trap : state.traps()) engine.traps.put(trap.position(), trap);
        engine.pathWaits.putAll(state.pathWaits());
        return engine;
    }

    // ------------------------------------------------------------------ read access for snapshots and tests

    public long getTick()                 { return tick; }
    public GameMap getMap()               { return map; }
    public GameRules getRules()           { return rules; }
    public Collection<Player> getPlayers(){ return players.values(); }
    public Player getPlayer(int id)       { return players.get(id); }
    public Collection<Unit> getUnits()    { return units.values(); }
    public Unit getUnit(int id)           { return units.get(id); }
    /** This world's teams; nobody is on one unless a team match assigns them. */
    public Sides sides()                  { return sides; }
    public Collection<Corpse> getCorpses(){ return corpses.values(); }
    public Collection<Trap> getTraps()    { return traps.values(); }
    /** What happened during the most recent tick. */
    public List<GameEvent> getEvents()    { return events; }

    /** Summoned legion members, counted against the legion cap. */
    public int legionSizeOf(Player player) {
        return legionSize(player);
    }

    /** Legion members raised from corpses, which take no room under the cap. */
    public int raisedSizeOf(Player player) {
        return countLegion(player, true);
    }

    /** Finds a player by name, ignoring case, as Robot Worlds looked up robots. */
    public Player findPlayer(String name) {
        for (Player player : players.values()) {
            if (player.getName().equalsIgnoreCase(name)) return player;
        }
        return null;
    }

    /** Whether a unit could be placed here: on the map, walkable, empty and not trapped. */
    public boolean isFree(Position p) {
        return map.inBounds(p) && map.isWalkable(p) && !occupancy.containsKey(p) && !structures.containsKey(p) && !traps.containsKey(p);
    }

    /**
     * Whether a unit of this type could be put here: where it {@link #canStand}, and for one that doesn't
     * fly, not trapped. For a ground type, exactly {@link #isFree(Position)}.
     */
    public boolean isFree(Position p, UnitType type) {
        return canStand(type, p) && (flies(type) || !traps.containsKey(p));
    }

    /** Makes necromancers rise inside this rectangle, as a chapter's starting ground. */
    public void setStartArea(int x1, int y1, int x2, int y2) {
        startArea = new int[]{Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2)};
    }

    /** Makes sure ids handed out from now on are at least {@code next}. Safe from any thread. */
    public void reservePlayerIds(int next) {
        nextPlayerId.accumulateAndGet(next, Math::max);
    }

    public int peekNextPlayerId() {
        return nextPlayerId.get();
    }

    /**
     * Whether a unit of this type could stand here now: on the map, on terrain its movement allows (any
     * for a flyer), with its layer empty. Traps aren't its business.
     */
    public boolean canStand(UnitType type, Position p) {
        return map.inBounds(p) && type.movement.canStand(map.terrainAt(p)) && !taken(type, p);
    }

    /** Puts a unit down directly. For tests and scripted scenarios. */
    public Unit spawn(UnitType type, int ownerId, Position position) {
        return spawn(type, ownerId, position, null, null);
    }

    /**
     * Puts a unit down directly with a side's stance and goal (docs/design/allies.md §6): an ally's
     * stance, or a rival's {@code RIVAL} and the unit type it marches on. Null, null for anyone else.
     */
    public Unit spawn(UnitType type, int ownerId, Position position, Unit.Stance stance, String goal) {
        if (!canStand(type, position)) {
            throw new IllegalArgumentException("Cannot place a unit at " + position);
        }
        Unit unit = addUnit(type, ownerId, position, false);
        unit.setStance(stance);
        unit.setGoal(goal);
        return unit;
    }

    /**
     * A trigger's buff (allies.md §6): the status on every living unit friendly to a player, so the
     * players' own units and the allies beside them, for {@code ticks}. Nothing hostile gets it.
     */
    public void buffFriends(Status status, int magnitude, int ticks) {
        for (Unit unit : units.values()) {
            if (!unit.isAlive()) continue;
            boolean friend = players.keySet().stream().anyMatch(id -> sides.friendly(id, unit.allegiance()));
            if (friend) applyStatus(unit, status, magnitude, tick + ticks, null);
        }
    }
}
