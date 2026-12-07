package com.undyingdominion.story;

import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameEvent;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.Campaign.Objective;
import com.undyingdominion.story.Campaign.Pickup;
import com.undyingdominion.story.Campaign.Spawn;
import com.undyingdominion.story.Campaign.StatusBuff;
import com.undyingdominion.story.Campaign.Trigger;
import com.undyingdominion.world.Position;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;

/**
 * One chapter being played: places its creatures, fires its triggers, and judges its objective.
 * Lives on the game loop thread, beside the engine it drives.
 */
public class ChapterRun {

    public enum Outcome { PLAYING, WON, LOST }

    /** How close the objective is, as numbers for the phone's tracker: {@code done} of {@code of}. */
    public record Goal(Objective.Kind kind, long done, long of) {}

    /** An untaken pickup where it lies, as {@code state.story.pickups} lists it. */
    public record PickupAt(String id, String label, int x, int y) {}

    private static final int START_CLEARANCE = 6;

    /** The defeat line when a clock runs out, the chapter's or a stage's (allies.md §6 Messages). */
    public static final String OUT_OF_TIME = "Time has run out. The chapter begins again.";
    private static final String BEGINS_AGAIN = ". The chapter begins again.";

    private final Chapter chapter;
    private final GameEngine engine;
    private final Random random;
    private final int ticksPerSecond;
    private final long startTick;

    /** Every creature the chapter brought, so their deaths can be counted. */
    private final Set<Integer> creatures = new HashSet<>();
    private final Set<Trigger> fired = new HashSet<>();
    /** Types that have been on the field this chapter, so "all of them are dead" means something. */
    private final Set<String> seenTypes = new HashSet<>();
    private final List<String> pendingLines = new ArrayList<>();
    /** The pickups taken in this world, as indices into the chapter's pickups, one per tile in file order. */
    private final Set<Integer> taken = new HashSet<>();
    /** The kinds of pickup taken at least once, which is what a {@code PICKUP} trigger waits for. */
    private final Set<String> pickedKinds = new HashSet<>();
    private int kills;
    private boolean bossSeen;
    /**
     * The stage of the chain (docs/design/allies.md §3): the current objective (0 the chapter's first, then
     * {@code then}'s in turn), the tick it began, the kills since, and how many it needs; -1 until resolved.
     */
    private int objectiveIndex;
    private long stageStartTick;
    private int stageKills;
    private int stageTarget = -1;
    /**
     * Every unit on the field as last seen, by id, so a death read from the events (after the engine has
     * removed the dead) still knows whose and what it was. Rebuilt from the field, so it isn't saved.
     */
    private final Map<Integer, Unit> known = new HashMap<>();
    /** Why the chapter was lost, the defeat line; null while it hasn't been (allies.md §6 {@code lossReason}). */
    private String lossReason;
    /** How few creatures must remain before a clearing chapter shows where they are. */
    public static final int STRAGGLERS_SHOWN = 5;
    private Outcome outcome = Outcome.PLAYING;
    /** The tick the chapter was won on, or -1 while it hasn't been. */
    private long wonAtTick = -1;

    public ChapterRun(Chapter chapter, GameEngine engine, Random random) {
        this.chapter = chapter;
        this.engine = engine;
        this.random = random;
        this.ticksPerSecond = engine.getRules().ticksPerSecond();
        this.startTick = engine.getTick();
        this.stageStartTick = startTick;
        for (String name : chapter.unlocked()) engine.learn(name, false);
        int[] start = chapter.startArea();
        engine.setStartArea(start[0], start[1], start[2], start[3]);
        placeAll(chapter.spawns());
        resolveTarget();
        remember();
    }

    /** A chapter carrying on from a capture. Its creatures are already on the field, so nothing is placed. */
    private ChapterRun(Chapter chapter, GameEngine engine, Random random, ChapterRunState state) {
        this.chapter = chapter;
        this.engine = engine;
        this.random = random;
        this.ticksPerSecond = engine.getRules().ticksPerSecond();
        this.startTick = state.startTick();
        creatures.addAll(state.creatures());
        for (int index : state.firedTriggers()) fired.add(chapter.triggers().get(index));
        // What's learned isn't saved: it's the chapter's start state and what its fired triggers taught.
        for (String name : chapter.unlocked()) engine.learn(name, false);
        for (Trigger trigger : fired) {
            for (String name : trigger.unlock()) engine.learn(name, false);
        }
        seenTypes.addAll(state.seenTypes());
        pendingLines.addAll(state.pendingLines());
        taken.addAll(state.takenPickups());
        int index = 0;
        for (Pickup pickup : chapter.pickups()) {
            for (int i = 0; i < pickup.at().size(); i++, index++) {
                if (taken.contains(index)) pickedKinds.add(pickup.id());
            }
        }
        kills = state.kills();
        bossSeen = state.bossSeen();
        outcome = state.outcome();
        objectiveIndex = state.objectiveIndex();
        stageStartTick = state.stageStartTick();
        stageKills = state.stageKills();
        stageTarget = state.stageTarget();
        remember();
    }

    public static ChapterRun rebuild(Chapter chapter, GameEngine engine, Random random, ChapterRunState state) {
        return new ChapterRun(chapter, engine, random, state);
    }

    /** The chapter's progress. Sets become sorted lists, so equal progress captures equal. */
    public ChapterRunState capture() {
        List<Integer> firedTriggers = new ArrayList<>();
        List<Trigger> triggers = chapter.triggers();
        for (int i = 0; i < triggers.size(); i++) {
            if (fired.contains(triggers.get(i))) firedTriggers.add(i);
        }
        return new ChapterRunState(startTick, creatures.stream().sorted().toList(), List.copyOf(firedTriggers),
                seenTypes.stream().sorted().toList(), List.copyOf(pendingLines), kills, bossSeen, outcome,
                taken.stream().sorted().toList(), objectiveIndex, stageStartTick, stageKills, stageTarget);
    }

    /** Fixed placements go down first, so scattered creatures never take a boss's tile. */
    private void placeAll(List<Spawn> spawns) {
        for (Spawn spawn : spawns) placeFixed(spawn);
        for (Spawn spawn : spawns) placeScattered(spawn);
    }

    /** Called after every engine tick. */
    public Outcome update() {
        if (outcome != Outcome.PLAYING) return outcome;

        Objective current = current();
        String fallen = null;   // the first of the stage's allies to fall this update, by label
        String takenBy = null;  // the rival team that took the stage's boss
        for (GameEvent event : engine.getEvents()) {
            if (event.kind() != GameEvent.Kind.DEATH) continue;
            Unit dead = known.get(event.a());
            if (creatures.remove(event.a())) {
                kills++;
                if (countsForStage(current, dead, event.b())) stageKills++;
            }
            if (dead == null) continue;
            if (fallen == null && guards(current) && dead.getOwnerId() == Unit.ALLY && ofTypes(dead, current.unitType())) {
                fallen = dead.getType().label;
            }
            // Only a wild boss is the boss, as aliveOfType counts it: a raised one is the players' own.
            if (takenBy == null && current.kind() == Objective.Kind.KILL_BOSS && dead.getOwnerId() == Unit.NEUTRAL
                    && ofTypes(dead, current.unitType())) {
                int team = Unit.rivalOwner(0) - event.b();  // b = -2 - team for a rival's blow
                if (team >= 0 && team < chapter.rivals().size()) {
                    takenBy = chapter.rivals().get(team).label() + " took the " + dead.getType().label;
                }
            }
        }
        for (Unit unit : engine.getUnits()) {
            if (unit.isAlive()) seenTypes.add(unit.getType().name());
        }
        takePickups();
        fireDueTriggers();
        // Unresolved: a save from before chains, or a RESCUE or DEFEND whose allies haven't come yet.
        if (stageTarget < 0) resolveTarget();
        if (current.kind() == Objective.Kind.RESCUE) bringToSafety(current);
        // Until one of its allies has stood on the field, a RESCUE or DEFEND is neither met nor lost.
        boolean awaited = guards(current) && stageTarget < 0;

        if (takenBy != null) {
            lose(takenBy + BEGINS_AGAIN);
        } else if (!awaited && stageLost(current)) {
            lose((fallen != null ? fallen : firstLabel(current.unitType())) + " has fallen" + BEGINS_AGAIN);
        } else if (!awaited && objectiveMet()) {
            if (objectiveIndex == chapter.then().size()) {
                outcome = Outcome.WON;
                wonAtTick = engine.getTick();
            } else {
                nextStage();
            }
            fireDueTriggers();  // OBJECTIVE_DONE for the one just met, in the same update
            // Resolved once the stage's opening triggers have fired, so a RESCUE counts the allies they bring.
            if (outcome == Outcome.PLAYING) resolveTarget();
        } else if (chapter.timeLimitSeconds() > 0 && elapsedSeconds() >= chapter.timeLimitSeconds()
                || current.timeLimitSeconds() > 0 && stageSeconds() >= current.timeLimitSeconds()) {
            lose(OUT_OF_TIME);
        }
        remember();
        return outcome;
    }

    private void lose(String reason) {
        outcome = Outcome.LOST;
        lossReason = reason;
    }

    /** Notes every unit on the field, so the next update's deaths can be told apart. */
    private void remember() {
        known.clear();
        for (Unit unit : engine.getUnits()) known.put(unit.getId(), unit);
    }

    /**
     * Whether a death counts toward the stage: always, but a KILL_COUNT counts only its {@code unit}'s, when
     * it names one, and with {@code by PLAYERS} only a player's killing blow ({@code b > 0}) (allies.md §6).
     */
    private static boolean countsForStage(Objective objective, Unit dead, int killer) {
        if (objective.kind() != Objective.Kind.KILL_COUNT) return true;
        if (objective.unitType() != null && (dead == null || !ofTypes(dead, objective.unitType()))) return false;
        return objective.by() != Objective.By.PLAYERS || killer > 0;
    }

    /** A stage whose allies the players must keep alive: a RESCUE's, or a DEFEND's. */
    private static boolean guards(Objective objective) {
        return objective.kind() == Objective.Kind.RESCUE || objective.kind() == Objective.Kind.DEFEND;
    }

    /** A RESCUE is lost when fewer of its allies live than it needs; a DEFEND when none of them does. */
    private boolean stageLost(Objective objective) {
        return switch (objective.kind()) {
            case RESCUE -> alliesOf(objective.unitType()).size() < stageTarget;
            case DEFEND -> alliesOf(objective.unitType()).isEmpty();
            default -> false;
        };
    }

    /** A following ally of the RESCUE's that stands in its area is safe there: it holds its place (allies.md §5). */
    private void bringToSafety(Objective objective) {
        for (Unit ally : alliesOf(objective.unitType())) {
            if (ally.getStance() == Unit.Stance.FOLLOW && inArea(ally, objective.area())) ally.setStance(Unit.Stance.SAFE);
        }
    }

    /** How many of a RESCUE's allies are safe in its area. */
    private int safeInArea(Objective objective) {
        return (int) alliesOf(objective.unitType()).stream()
                .filter(u -> u.getStance() == Unit.Stance.SAFE && inArea(u, objective.area())).count();
    }

    /** The chain moves on (allies.md §4): the next objective, its clock and count from now; its target once its triggers fire. */
    private void nextStage() {
        objectiveIndex++;
        stageStartTick = engine.getTick();
        stageKills = 0;
        bossSeen = false;
        stageTarget = -1;
    }

    /**
     * Resolves an unresolved stage's target. A DEFEND's hold counts from the tick its allies first stand, not
     * from the stage's start, so its clock restarts then: a save taken while waiting keeps the target -1 and
     * restarts it on arrival, and one taken mid-hold keeps the arrival tick, with no state of its own.
     */
    private void resolveTarget() {
        stageTarget = target(current());
        if (stageTarget >= 0 && current().kind() == Objective.Kind.DEFEND) stageStartTick = engine.getTick();
    }

    /** Whole seconds a DEFEND has held: 0 until its allies first stand. */
    private int heldSeconds() {
        return stageTarget < 0 ? 0 : stageSeconds();
    }

    /**
     * How many a stage needs, resolved as it starts: a kill count's count; a RESCUE's {@code count}, or when it
     * gives none, how many of its allies live; a DEFEND's living allies; 0 for a kind that counts nothing. A
     * RESCUE or DEFEND with none of its allies on the field yet stays unresolved (-1), and is resolved again at
     * each update until they come, so the saved {@code stageTarget} carries the wait.
     */
    private int target(Objective objective) {
        return switch (objective.kind()) {
            case KILL_COUNT -> objective.count();
            case RESCUE -> {
                int living = alliesOf(objective.unitType()).size();
                yield living == 0 ? -1 : objective.count() > 0 ? objective.count() : living;
            }
            case DEFEND -> alliesOf(objective.unitType()).isEmpty() ? -1 : alliesOf(objective.unitType()).size();
            default -> 0;
        };
    }

    /** Fires every trigger now due that hasn't fired: its spawns, unlocks, lines and buff. */
    private void fireDueTriggers() {
        for (Trigger trigger : chapter.triggers()) {
            if (!fired.contains(trigger) && due(trigger)) {
                fired.add(trigger);
                placeAll(trigger.spawns());
                for (String name : trigger.unlock()) engine.learn(name, true);
                pendingLines.addAll(trigger.say());
                StatusBuff buff = trigger.buff();
                if (buff != null) engine.buffFriends(buff.status(), buff.magnitude(), buff.seconds() * ticksPerSecond);
            }
        }
    }

    /** The objective being played: the chapter's {@code objective} at stage 1, then each of {@code then}. */
    public Objective current() {
        return objectiveIndex == 0 ? chapter.objective() : chapter.then().get(objectiveIndex - 1);
    }

    /** The current stage, from 1; 1 in a chapter of one objective. */
    public int step() {
        return objectiveIndex + 1;
    }

    /** How many stages the chapter has: its objective and its {@code then}. */
    public int steps() {
        return 1 + chapter.then().size();
    }

    /** Whole seconds since the current stage began. */
    private int stageSeconds() {
        return (int) ((engine.getTick() - stageStartTick) / ticksPerSecond);
    }

    /** How many objectives are done: every one before the current, and the last once the chapter is won. */
    private int objectivesDone() {
        return objectiveIndex + (outcome == Outcome.WON ? 1 : 0);
    }

    private boolean due(Trigger trigger) {
        return switch (trigger.when()) {
            case AT_SECOND -> elapsedSeconds() >= trigger.seconds();
            case BOSS_HP_BELOW -> engine.getUnits().stream()
                    .anyMatch(u -> u.getOwnerId() == Unit.NEUTRAL && u.getType().name().equals(trigger.unitType())
                            && u.getHp() * 100 < u.getType().maxHp * trigger.percent());
            case TYPE_CLEARED -> seenTypes.contains(trigger.unitType()) && aliveOfType(trigger.unitType()) == 0;
            case PICKUP -> pickedKinds.contains(trigger.pickup());
            case OBJECTIVE_DONE -> objectivesDone() >= trigger.objective();
        };
    }

    /**
     * Each player's living commander, players in id order, takes an untaken pickup on its tile: the
     * player gets its soul and the commander its life, each capped, and hears the notice. Skeletons
     * walk over pickups and leave them.
     */
    private void takePickups() {
        if (chapter.pickups().isEmpty()) return;
        List<Player> players = engine.getPlayers().stream().sorted(Comparator.comparingInt(Player::getId)).toList();
        for (Player player : players) {
            Integer commanderId = player.getNecromancerId();
            Unit commander = commanderId == null ? null : engine.getUnit(commanderId);
            if (commander == null || !commander.isAlive()) continue;
            Position at = commander.getPosition();
            int index = 0;
            for (Pickup pickup : chapter.pickups()) {
                for (int[] tile : pickup.at()) {
                    if (tile[0] == at.x() && tile[1] == at.y() && taken.add(index)) {
                        player.addSoul(pickup.soul());
                        commander.heal(pickup.heal());
                        player.notice(pickup.notice());
                        pickedKinds.add(pickup.id());
                    }
                    index++;
                }
            }
        }
    }

    /** Whether the current stage is met, its seconds and kills counted from its start. */
    private boolean objectiveMet() {
        Objective objective = current();
        return switch (objective.kind()) {
            case CLEAR_ALL -> stageSeconds() >= 1 && pendingTimedTriggers() == 0 && wildAlive() == 0;
            case KILL_BOSS -> {
                long alive = aliveOfType(objective.unitType());
                if (alive > 0) bossSeen = true;
                yield bossSeen && alive == 0;
            }
            case KILL_COUNT -> stageKills >= stageTarget;
            case SURVIVE -> stageSeconds() >= objective.seconds();
            case RESCUE -> stageTarget > 0 && safeInArea(objective) >= stageTarget;  // never 0 of 0
            case DEFEND -> heldSeconds() >= objective.seconds();  // with one alive: a stage with none is lost first
        };
    }

    /**
     * A short line for the HUD saying how close the goal is (allies.md §6 Progress): a chain's prefixed with
     * its step, and ending with the seconds left on the sooner of the chapter's clock and the stage's.
     */
    public String progress() {
        Objective objective = current();
        String line = switch (objective.kind()) {
            case CLEAR_ALL -> wildAlive() + " creatures remain";
            case KILL_BOSS -> aliveOfType(objective.unitType()) > 0 ? "The " + label(objective.unitType()) + " lives"
                    : bossSeen ? "Slain" : "Not yet found";
            case KILL_COUNT -> Math.min(stageKills, objective.count()) + " / " + objective.count() + " slain";
            case SURVIVE -> Math.max(0, objective.seconds() - stageSeconds()) + "s to hold out";
            case RESCUE -> {
                int of = stageTarget >= 0 ? stageTarget : objective.count();
                yield Math.min(safeInArea(objective), of) + " / " + of + " brought to safety";
            }
            case DEFEND -> {
                List<Unit> living = alliesOf(objective.unitType());
                UnitType first = UnitType.valueOf(objective.unitType().split(",")[0]);
                // A structure's tiles fall together, so a sum would never reach 0: the weakest tile, of one
                // tile's max, is how near the breach is (structures-and-flight.md §6). Units keep the sum.
                int hp = first.isStructure() ? living.stream().mapToInt(Unit::getHp).min().orElse(0)
                        : living.stream().mapToInt(Unit::getHp).sum();
                int max = first.isStructure() ? first.maxHp : living.stream().mapToInt(u -> u.getType().maxHp).sum();
                yield firstLabel(objective.unitType()) + " " + hp + " / " + max + " · "
                        + Math.max(0, objective.seconds() - heldSeconds()) + "s to hold";
            }
        };
        String step = steps() > 1 ? "Step " + step() + " of " + steps() + " · " : "";
        Integer left = null;
        if (chapter.timeLimitSeconds() > 0) left = chapter.timeLimitSeconds() - elapsedSeconds();
        if (objective.timeLimitSeconds() > 0) {
            int stageLeft = objective.timeLimitSeconds() - stageSeconds();
            left = left == null ? stageLeft : Math.min(left, stageLeft);
        }
        return step + line + (left != null ? " · " + Math.max(0, left) + "s left" : "");
    }

    /**
     * The objective as numbers (controls.md §9.4). Clearing: the creatures slain, of slain and still
     * alive, so a wave that lands grows it. A kill count: the kills up to the count. A boss: 1 of 1 once
     * slain. Surviving: the seconds held, of the seconds to hold.
     */
    public Goal goal() {
        Objective objective = current();
        return switch (objective.kind()) {
            case CLEAR_ALL -> new Goal(objective.kind(), stageKills, stageKills + wildAlive());
            case KILL_COUNT -> new Goal(objective.kind(), Math.min(stageKills, objective.count()), objective.count());
            case KILL_BOSS -> new Goal(objective.kind(),
                    bossSeen && aliveOfType(objective.unitType()) == 0 ? 1 : 0, 1);
            case SURVIVE -> new Goal(objective.kind(), Math.min(stageSeconds(), objective.seconds()), objective.seconds());
            case DEFEND -> new Goal(objective.kind(), Math.min(heldSeconds(), objective.seconds()), objective.seconds());
            case RESCUE -> {
                int of = stageTarget >= 0 ? stageTarget : objective.count();
                yield new Goal(objective.kind(), Math.min(safeInArea(objective), of), of);
            }
        };
    }

    /** Whole seconds left on the chapter's clock, or empty when it has no time limit. */
    public OptionalInt timeLeft() {
        int limit = chapter.timeLimitSeconds();
        return limit > 0 ? OptionalInt.of(Math.max(0, limit - elapsedSeconds())) : OptionalInt.empty();
    }

    /**
     * In a chapter won by clearing every creature: where the last few are, once no more than
     * {@link #STRAGGLERS_SHOWN} remain and no timed wave is still to come. Empty otherwise, so the
     * hunt stays a hunt until its last stretch.
     */
    public List<Position> stragglers() {
        if (current().kind() != Objective.Kind.CLEAR_ALL || outcome != Outcome.PLAYING
                || pendingTimedTriggers() > 0 || wildAlive() > STRAGGLERS_SHOWN) {
            return List.of();
        }
        return engine.getUnits().stream()
                .filter(u -> u.isAlive() && u.getOwnerId() == Unit.NEUTRAL && !u.getType().isStructure())
                .map(Unit::getPosition)
                .toList();
    }

    /** The pickups not yet taken in this world, in the chapter's order; [] when none. */
    public List<PickupAt> remainingPickups() {
        List<PickupAt> remaining = new ArrayList<>();
        int index = 0;
        for (Pickup pickup : chapter.pickups()) {
            for (int[] tile : pickup.at()) {
                if (!taken.contains(index)) remaining.add(new PickupAt(pickup.id(), pickup.label(), tile[0], tile[1]));
                index++;
            }
        }
        return remaining;
    }

    /** Story lines released by triggers since the last call. */
    public List<String> takeLines() {
        List<String> lines = List.copyOf(pendingLines);
        pendingLines.clear();
        return lines;
    }

    /**
     * The game ticks from the chapter's start to its win, or -1 while it is being played. A pause doesn't
     * tick the engine, and a resumed save keeps its start, so neither changes it.
     */
    public long clearTicks() {
        return wonAtTick < 0 ? -1 : wonAtTick - startTick;
    }

    public int elapsedSeconds() {
        return (int) ((engine.getTick() - startTick) / ticksPerSecond);
    }

    public Chapter chapter() { return chapter; }
    public Outcome outcome() { return outcome; }
    public int kills() { return kills; }

    /**
     * The defeat line once the chapter is lost (allies.md §6 Messages): the time, a rescued or defended ally
     * fallen, or a rival that took the boss. Null while it isn't lost, and for a run rebuilt from a save
     * already lost, whose defeat was told before the save.
     */
    public String lossReason() { return lossReason; }

    // ------------------------------------------------------------------ helpers

    private void placeFixed(Spawn spawn) {
        UnitType type = UnitType.valueOf(spawn.unitType());
        for (int[] p : spawn.at()) {
            Position position = new Position(p[0], p[1]);
            if (engine.isFree(position, type)) {
                count(place(spawn, type, position));
                seenTypes.add(type.name());
            }
        }
    }

    private void placeScattered(Spawn spawn) {
        UnitType type = UnitType.valueOf(spawn.unitType());
        if (spawn.area() == null) return;
        int[] a = spawn.area();
        int placed = 0;
        for (int attempt = 0; attempt < spawn.count() * 40 && placed < spawn.count(); attempt++) {
            Position position = new Position(a[0] + random.nextInt(a[2] - a[0] + 1), a[1] + random.nextInt(a[3] - a[1] + 1));
            if (engine.isFree(position, type) && !nearStart(position)) {
                count(place(spawn, type, position));
                seenTypes.add(type.name());
                placed++;
            }
        }
    }

    /**
     * Puts one of the spawn's units down on its side (allies.md §6): a wild creature, an ally with its
     * stance, or a unit of rival team {@code team}, marching on that team's goal.
     */
    private Unit place(Spawn spawn, UnitType type, Position position) {
        return switch (spawn.side()) {
            case WILD -> engine.spawn(type, Unit.NEUTRAL, position);
            case ALLY -> engine.spawn(type, Unit.ALLY, position, spawn.stance(), null);
            case RIVAL -> engine.spawn(type, Unit.rivalOwner(spawn.team()), position, Unit.Stance.RIVAL,
                    chapter.rivals().get(spawn.team()).goal());
        };
    }

    /**
     * A creature counts toward kills and clearing; a structure doesn't (structures-and-flight.md §3),
     * and nor does an ally: its death is the party's loss, not a kill.
     */
    private void count(Unit unit) {
        if (!unit.getType().isStructure() && unit.getOwnerId() != Unit.ALLY) creatures.add(unit.getId());
    }

    /** Scattered creatures keep their distance from where the necromancers rise. */
    private boolean nearStart(Position p) {
        int[] s = chapter.startArea();
        int dx = Math.max(0, Math.max(s[0] - p.x(), p.x() - s[2]));
        int dy = Math.max(0, Math.max(s[1] - p.y(), p.y() - s[3]));
        return Math.max(dx, dy) < START_CLEARANCE;
    }

    /**
     * Living enemy units of a type, or of any of several types written as {@code A,B,C}. A creature a
     * player has raised into their legion is theirs now, so it never keeps a boss "alive".
     */
    private long aliveOfType(String typeNames) {
        Set<String> names = Set.of(typeNames.split(","));
        return engine.getUnits().stream()
                .filter(u -> u.isAlive() && u.getOwnerId() == Unit.NEUTRAL && names.contains(u.getType().name()))
                .count();
    }

    /** The living allies of a type, or of any of several written as {@code A,B}, lowest id first. */
    private List<Unit> alliesOf(String typeNames) {
        Set<String> names = Set.of(typeNames.split(","));
        return engine.getUnits().stream()
                .filter(u -> u.isAlive() && u.getOwnerId() == Unit.ALLY && names.contains(u.getType().name()))
                .sorted(Comparator.comparingInt(Unit::getId))
                .toList();
    }

    private static boolean ofTypes(Unit unit, String typeNames) {
        return typeNames != null && Set.of(typeNames.split(",")).contains(unit.getType().name());
    }

    private static boolean inArea(Unit unit, int[] area) {
        Position p = unit.getPosition();
        return p.x() >= area[0] && p.x() <= area[2] && p.y() >= area[1] && p.y() <= area[3];
    }

    /** The label of the first of the types named, as a defeat or a DEFEND line names its ally. */
    private static String firstLabel(String typeNames) {
        return UnitType.valueOf(typeNames.split(",")[0]).label;
    }

    private long wildAlive() {
        return engine.getUnits().stream()
                .filter(u -> u.isAlive() && u.getOwnerId() == Unit.NEUTRAL && !u.getType().isStructure())
                .count();
    }

    private long pendingTimedTriggers() {
        return chapter.triggers().stream()
                .filter(t -> t.when() == Trigger.When.AT_SECOND && !t.spawns().isEmpty() && !fired.contains(t))
                .count();
    }

    private static String label(String typeNames) {
        String[] names = typeNames.split(",");
        return names.length == 1 ? UnitType.valueOf(names[0]).label : "foes";
    }
}
