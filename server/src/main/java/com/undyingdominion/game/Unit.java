package com.undyingdominion.game;

import com.undyingdominion.world.Position;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** One body on the battlefield: a necromancer, a member of a legion, or a wild creature. */
public class Unit {

    /**
     * What the unit is doing. MEND and SET_TRAP are Robot Worlds' REPAIR and SETMINE modes:
     * the unit is rooted until the mode ends.
     */
    public enum Order { IDLE, MOVE, ATTACK_MOVE, ATTACK, MEND, SET_TRAP }

    /** Owner id of wild creatures. Player ids start at 1. */
    public static final int NEUTRAL = 0;

    /** Owner id of the allies: one side for the whole party, friendly to every player (docs/design/allies.md §3). */
    public static final int ALLY = -1;

    /** Owner id of rival team {@code team}, an index into the chapter's rivals: −2, −3, … */
    public static int rivalOwner(int team) { return -2 - team; }

    /**
     * How an AI-run unit of a side carries itself (allies.md §3 "The ally mind"): an ally's stance, or
     * {@code RIVAL} for a rival team's unit. A wild unit's stance is null.
     */
    public enum Stance { FOLLOW, HOLD, ROAM, WAIT, SAFE, RIVAL }

    private final int id;
    private final UnitType type;
    private final int ownerId;
    /** Raised from a corpse rather than summoned; a raised wolf is an undead wolf. */
    private final boolean raised;

    private Position position;
    /** The way the unit last stepped. Like a launched robot, it starts facing north. */
    private int facingX = 0, facingY = -1;
    private int hp;

    private Order order = Order.IDLE;
    private Position destination;
    private Integer targetId;
    /** True when the current target was picked by the unit itself rather than ordered. */
    private boolean autoTarget;
    private long modeEndsTick;

    private final Deque<Position> path = new ArrayDeque<>();
    private Position pathGoal;
    private long pathComputedTick = Long.MIN_VALUE;
    private int blockedTicks;

    private long moveReadyTick;
    private long attackReadyTick;
    private long nextWanderTick;
    /** When a raised unit returns to the dead; {@link #NO_EXPIRY} for one that doesn't, or hasn't been timed yet. */
    private long expiresAtTick = NO_EXPIRY;
    public static final long NO_EXPIRY = -1;

    private int lastHitByOwner = NEUTRAL;
    private boolean hasBeenHit;

    /** What abilities and passives have left on the unit, saved with it. */
    private final Map<Status, StatusEffect> statuses = new EnumMap<>(Status.class);
    private int shield;
    private long shieldUntilTick;
    /** The one element that wears the shield away; any other is stopped whole. Null for a plain shield. */
    private Element shieldBreaks;
    /**
     * The owner of the unit that charmed this one, read while CHARMED is on it. Not saved: the status is,
     * with its source, and the engine sets this again from the source when it rebuilds a world.
     */
    private int charmOwner;
    /**
     * When each of a creature's skills is next ready, by ability id: absent means ready, and
     * {@code Long.MAX_VALUE} a {@code once} skill already used. Null until the first cast, as most units never cast.
     */
    private Map<String, Long> skillReadyAt;
    /** The ally mind's stance, or a rival's; null for everyone else. */
    private Stance stance;
    /** A rival's goal: the unit type it marches on, or null. */
    private String goal;

    public Unit(int id, UnitType type, int ownerId, Position position, boolean raised) {
        this.id = id;
        this.type = type;
        this.ownerId = ownerId;
        this.position = position;
        this.raised = raised;
        this.hp = type.maxHp;
        this.charmOwner = ownerId;
    }

    public boolean isAlive() { return hp > 0; }

    /**
     * Hostile unless the two allegiances are friendly in this world's sides: the same owner, or two
     * players on one team. Wild creatures share one owner.
     */
    public boolean isHostileTo(Unit other, Sides sides) {
        return !sides.friendly(allegiance(), other.allegiance());
    }

    /** The side the unit fights for: its charmer's owner while CHARMED, else its owner. */
    public int allegiance() {
        return has(Status.CHARMED) ? charmOwner : ownerId;
    }

    /** Whose side a charm turns the unit to; the engine sets it whenever it applies CHARMED. */
    void charmedBy(int owner) {
        charmOwner = owner;
    }

    /**
     * Takes damage and remembers who dealt it, so the kill can be credited. The element comes first: an
     * immune unit takes nothing and a resistant one half, rounded down. A unit setting a trap has its
     * guard down and takes double, as a robot's shields drop while it sets a mine. WARD and EXPOSED
     * change the amount, then a shield soaks up what it can. A shield that only one element breaks stops
     * every other whole.
     */
    public void takeDamage(int amount, Element element, int attackerOwner) {
        int dealt = amount * percentTaken(element) / 100;
        dealt = order == Order.SET_TRAP ? dealt * 2 : dealt;
        dealt = dealt * (100 - magnitude(Status.WARD) + magnitude(Status.EXPOSED)) / 100;
        if (shield > 0 && shieldBreaks != null && element != shieldBreaks) dealt = 0;
        int absorbed = Math.min(shield, Math.max(0, dealt));
        shield -= absorbed;
        if (shield == 0) shieldBreaks = null;
        hp = Math.max(0, hp - Math.max(0, dealt - absorbed));
        lastHitByOwner = attackerOwner;
        hasBeenHit = true;
    }

    /** Falls at once, with the blow that felled its run credited to {@code byOwner}: a structure's collapse. */
    void fall(int byOwner) {
        hp = 0;
        lastHitByOwner = byOwner;
        hasBeenHit = true;
    }

    /** Physical damage. */
    public void takeDamage(int amount, int attackerOwner) {
        takeDamage(amount, Element.PHYSICAL, attackerOwner);
    }

    /** A blow from another unit, which an EVADING unit may dodge. Returns whether it landed. */
    public boolean takeStrike(int amount, Element element, int attackerOwner, Random random) {
        if (has(Status.EVADING) && random.nextInt(100) < magnitude(Status.EVADING)) return false;
        takeDamage(amount, element, attackerOwner);
        return true;
    }

    /** A physical blow. */
    public boolean takeStrike(int amount, int attackerOwner, Random random) {
        return takeStrike(amount, Element.PHYSICAL, attackerOwner, random);
    }

    /** How much of a hit of this element the unit takes, in percent: none of a physical one while INTANGIBLE, else as its type. */
    public int percentTaken(Element element) {
        if (element == Element.PHYSICAL && has(Status.INTANGIBLE)) return 0;
        return type.percentTaken(element);
    }

    /** Restores up to {@code amount}, never above full health. */
    public void heal(int amount) {
        if (isAlive()) hp = Math.min(type.maxHp, hp + amount);
    }

    // --- Statuses ---

    public boolean has(Status status) {
        return statuses.containsKey(status);
    }

    /** The status's strength, or 0 without it. */
    public int magnitude(Status status) {
        StatusEffect effect = statuses.get(status);
        return effect == null ? 0 : effect.magnitude();
    }

    public StatusEffect status(Status status) {
        return statuses.get(status);
    }

    public Collection<StatusEffect> statuses() {
        return statuses.values();
    }

    /**
     * Puts a status on the unit. Statuses don't stack: the stronger one stays, and of two equally
     * strong, the one that lasts longer.
     */
    public void apply(StatusEffect effect) {
        StatusEffect present = statuses.get(effect.status());
        if (present != null && (present.magnitude() > effect.magnitude()
                || present.magnitude() == effect.magnitude() && present.untilTick() >= effect.untilTick())) {
            return;
        }
        statuses.put(effect.status(), effect);
    }

    public void remove(Status status) {
        statuses.remove(status);
    }

    /** Takes off every control status, and BURNING. */
    public void cleanse() {
        statuses.keySet().removeIf(s -> s.isControl() || s == Status.BURNING);
    }

    /** Absorbs the next {@code amount} damage until {@code untilTick}. A smaller shield is replaced, a larger one kept. */
    public void shield(int amount, long untilTick) {
        shield(amount, untilTick, null);
    }

    /** As {@link #shield(int, long)}; with {@code breaks}, only that element wears it and every other is stopped whole. */
    public void shield(int amount, long untilTick, Element breaks) {
        if (amount < shield) return;
        shield = amount;
        shieldUntilTick = untilTick;
        shieldBreaks = amount > 0 ? breaks : null;
    }

    public int getShield() { return shield; }

    /** The element that breaks the shield standing now, or null for none or a plain one. */
    public Element getShieldBreaks() { return shieldBreaks; }

    /** Lets statuses and the shield run out. */
    public void expire(long tick) {
        if (!statuses.isEmpty()) statuses.values().removeIf(e -> e.untilTick() <= tick);
        if (shield > 0 && shieldUntilTick <= tick) {
            shield = 0;
            shieldBreaks = null;
        }
    }

    // --- A creature's skills ---

    /** Whether the skill is off cooldown and not spent. */
    public boolean skillReady(String id, long tick) {
        if (skillReadyAt == null) return true;
        Long ready = skillReadyAt.get(id);
        return ready == null || tick >= ready;
    }

    /** The skill is next ready at {@code readyTick}; {@code Long.MAX_VALUE} spends it for good. */
    public void startSkillCooldown(String id, long readyTick) {
        if (skillReadyAt == null) skillReadyAt = new LinkedHashMap<>();
        skillReadyAt.put(id, readyTick);
    }

    /** A reset from a creature's own skill: every other skill still cooling is ready now, spent ones stay spent. */
    void resetSkillCooldowns(String exceptId, long tick) {
        if (skillReadyAt == null) return;
        skillReadyAt.replaceAll((id, ready) -> id.equals(exceptId) || ready == Long.MAX_VALUE ? ready : Math.min(ready, tick));
    }

    /** Every skill's ready tick, in the order first cast; empty if it never cast. */
    public Map<String, Long> skillReadyAt() {
        return skillReadyAt == null ? Map.of() : Collections.unmodifiableMap(skillReadyAt);
    }

    /** Drops the unit without crediting anyone, e.g. when its necromancer falls. */
    public void collapse() {
        hp = 0;
        hasBeenHit = false;
    }

    public void healFully() {
        hp = type.maxHp;
    }

    // --- Orders ---

    /** Stops the unit where it stands, which becomes its post (see {@link #getPost}). */
    public void orderIdle() {
        order = Order.IDLE;
        destination = position;
        clearTarget();
        clearPath();
    }

    public void orderMove(Position destination, boolean attackMove) {
        this.order = attackMove ? Order.ATTACK_MOVE : Order.MOVE;
        this.destination = destination;
        clearTarget();
        clearPath();
    }

    public void orderAttack(int targetId) {
        this.order = Order.ATTACK;
        this.destination = null;
        this.targetId = targetId;
        this.autoTarget = false;
        clearPath();
    }

    /** Roots the unit in MEND or SET_TRAP until {@code endsTick}. */
    public void orderMode(Order mode, long endsTick) {
        orderIdle();
        this.order = mode;
        this.modeEndsTick = endsTick;
    }

    public boolean isRooted() {
        return order == Order.MEND || order == Order.SET_TRAP;
    }

    public void acquire(int targetId) {
        this.targetId = targetId;
        this.autoTarget = true;
    }

    public void clearTarget() {
        targetId = null;
        autoTarget = false;
    }

    // --- Movement ---

    /** Moves one tile and turns to face the way it went. */
    public void stepTo(Position next) {
        facingX = Integer.signum(next.x() - position.x());
        facingY = Integer.signum(next.y() - position.y());
        position = next;
    }

    /** The tile directly ahead. */
    public Position ahead() {
        return position.offset(facingX, facingY);
    }

    // --- Pathing ---

    public void setPath(List<Position> steps, Position goal, long tick) {
        path.clear();
        path.addAll(steps);
        pathGoal = goal;
        pathComputedTick = tick;
        blockedTicks = 0;
    }

    public void clearPath() {
        path.clear();
        pathGoal = null;
        blockedTicks = 0;
    }

    public Deque<Position> path() { return path; }

    // --- Saving ---

    public UnitState capture() {
        return new UnitState(id, type.name(), ownerId, raised, position, facingX, facingY, hp, order, destination,
                targetId, autoTarget, modeEndsTick, List.copyOf(path), pathGoal, pathComputedTick, blockedTicks,
                moveReadyTick, attackReadyTick, nextWanderTick, lastHitByOwner, hasBeenHit, expiresAtTick,
                List.copyOf(statuses.values()), shield, shieldUntilTick, skillReadyAt(),
                shieldBreaks == null ? null : shieldBreaks.name(), stance, goal);
    }

    static Unit restore(UnitState state) {
        Unit unit = new Unit(state.id(), UnitType.valueOf(state.type()), state.ownerId(), state.position(), state.raised());
        unit.facingX = state.facingX();
        unit.facingY = state.facingY();
        unit.hp = state.hp();
        unit.order = state.order();
        unit.destination = state.destination();
        unit.targetId = state.targetId();
        unit.autoTarget = state.autoTarget();
        unit.modeEndsTick = state.modeEndsTick();
        unit.path.addAll(state.path());
        unit.pathGoal = state.pathGoal();
        unit.pathComputedTick = state.pathComputedTick();
        unit.blockedTicks = state.blockedTicks();
        unit.moveReadyTick = state.moveReadyTick();
        unit.attackReadyTick = state.attackReadyTick();
        unit.nextWanderTick = state.nextWanderTick();
        unit.lastHitByOwner = state.lastHitByOwner();
        unit.hasBeenHit = state.hasBeenHit();
        unit.expiresAtTick = state.expiresAtTick();
        for (StatusEffect effect : state.statuses()) unit.statuses.put(effect.status(), effect);
        unit.shield = state.shield();
        unit.shieldUntilTick = state.shieldUntilTick();
        if (!state.skillReadyAt().isEmpty()) unit.skillReadyAt = new LinkedHashMap<>(state.skillReadyAt());
        unit.shieldBreaks = state.shieldBreaks() == null ? null : Element.valueOf(state.shieldBreaks());
        unit.stance = state.stance();
        unit.goal = state.goal();
        return unit;
    }

    // --- Accessors ---

    public int getId()              { return id; }
    public UnitType getType()       { return type; }
    public int getOwnerId()         { return ownerId; }
    public boolean isRaised()       { return raised; }
    public Position getPosition()   { return position; }
    public int getHp()              { return hp; }
    public Order getOrder()         { return order; }
    public long getModeEndsTick()   { return modeEndsTick; }
    public Position getDestination(){ return destination; }

    /**
     * Where an idle unit was left: it fights what comes near, but only near here, and walks back after.
     * Kept in the destination field, which an idle unit has no other use for, so saves carry it.
     * Null for a unit idle since before posts existed; {@link #setPost} gives it one.
     */
    public Position getPost()       { return order == Order.IDLE ? destination : null; }

    public void setPost(Position post) {
        if (order == Order.IDLE) destination = post;
    }
    public Integer getTargetId()    { return targetId; }
    public boolean isAutoTarget()   { return autoTarget; }
    public Position getPathGoal()   { return pathGoal; }
    public long getPathComputedTick() { return pathComputedTick; }
    public int getBlockedTicks()    { return blockedTicks; }
    public void incrementBlocked()  { blockedTicks++; }
    public void resetBlocked()      { blockedTicks = 0; }
    public long getMoveReadyTick()  { return moveReadyTick; }
    public void setMoveReadyTick(long t)   { moveReadyTick = t; }
    public long getAttackReadyTick(){ return attackReadyTick; }
    public void setAttackReadyTick(long t) { attackReadyTick = t; }
    public long getNextWanderTick() { return nextWanderTick; }
    public long getExpiresAtTick()  { return expiresAtTick; }
    public void setExpiresAtTick(long t)  { expiresAtTick = t; }
    public void setNextWanderTick(long t)  { nextWanderTick = t; }
    /** The ally mind's stance, or {@code RIVAL} for a rival's unit; null for a wild or player's unit. */
    public Stance getStance()       { return stance; }
    /** Sets the stance. Becoming SAFE posts the unit where it stands, so it stays there (allies.md §3). */
    public void setStance(Stance s) {
        if (s == Stance.SAFE && stance != Stance.SAFE) setPost(position);
        stance = s;
    }
    /** A rival's goal, the unit type name it marches on; null for everyone else. */
    public String getGoal()         { return goal; }
    void setGoal(String goal)       { this.goal = goal; }
    /** Owner of whoever struck the killing blow, if the unit died in combat. */
    public int getLastHitByOwner()  { return hasBeenHit ? lastHitByOwner : NEUTRAL; }
}
