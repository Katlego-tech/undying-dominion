package com.undyingdominion.game;

import com.undyingdominion.world.Pathfinder;

/**
 * Tunable numbers that are not tied to a single unit type. Built once before the engine starts,
 * with fluent setters, e.g. {@code GameRules.defaults().maxNeutrals(0)}.
 */
public final class GameRules {

    private int ticksPerSecond = 10;
    private int startingSoul = 80;
    /** Soul energy regained every second while the necromancer lives. */
    private int soulRegenPerSecond = 2;
    /** How far from the necromancer a corpse can be raised. */
    private int raiseRange = 6;
    private int fuseCount = 5;
    private int fuseSoulCost = 40;
    /** How tightly the warriors must stand together to fuse, in tiles from their centre. */
    private int fuseRadius = 3;
    /** 0: corpses never rot, and only {@link #maxCorpses} limits them. */
    private int corpseDecayTicks = 0;
    /** The most corpses a world keeps; past it the oldest crumble, so states stay small. */
    private int maxCorpses = 400;
    /**
     * How long a raised unit lasts before it returns to the dead: base seconds, plus more for each of
     * the raising necromancer's levels, so a stronger master holds the dead longer.
     */
    private int raisedBaseSeconds = 120;
    private int raisedSecondsPerLevel = 30;
    private int respawnTicks = 60;
    /** Robot Worlds' shield repair time: a mending unit is rooted this long, then fully healed. */
    private int mendTicks = 30;
    /** Robot Worlds' mine set time. */
    private int trapSetTicks = 30;
    /** Robot Worlds' mine took three hits. */
    private int trapDamage = 30;
    private int maxTrapsPerPlayer = 8;
    private int explodeSoulCost = 10;
    /** A corpse blast hurts enemies for this percentage of the dead creature's life. */
    private int explodeDamagePercent = 40;
    private int explodeRadius = 2;
    /** Corpse Explosion grows with the necromancer (docs/design/corpse-explosion.md): a chosen target from this level, */
    private int explodeTargetLevel = 6;
    /** several targets sharing the blast from this one, */
    private int explodeSplitLevel = 9;
    /** each within this many tiles of the corpse; a stored one, of where it was thrown or else the necromancer. */
    private int explodeTargetRange = 10;
    private int explodeTargetPercent = 80;
    private int explodeSplitPercent = 120;
    private int explodeSplitMax = 3;
    /**
     * How far from the necromancer a stored corpse may be thrown (docs/design/creature-skills.md §6);
     * -1 follows {@link #raiseRange}. Learning Corpse Throw lifts it to that ability's range.
     */
    private int explodeThrowRange = -1;
    /**
     * Tiles every Corpse Explosion distance check forgives (docs/design/corpse-explosion.md §7): the server
     * measures from where the necromancer is when the order lands, the client from where it is drawn.
     */
    private int explodeWalkSlack = 2;
    private int maxNeutrals = 14;
    private int neutralSpawnIntervalTicks = 40;
    /** Wild creatures never spawn closer than this to a necromancer. */
    private int neutralSpawnClearance = 8;
    /** Whether the dead leave corpses. Only a campaign has someone to raise them. */
    private boolean corpses = true;
    /** How many times a fallen commander rises again; -1 is unlimited. A match allows one. */
    private int rises = -1;
    /** The level a necromancer is lifted to on entering this world, if below it (docs/design/chapter-start.md). */
    private int startLevel = 1;
    /**
     * Bodyguards (docs/design/bodyguards.md): when a hostile unit hurts a commander, up to this many of
     * its player's nearest units step between them and fight it; 0 turns it off.
     */
    private int guardCount = 5;
    /** How far from the commander a unit may be to be called. */
    private int guardRange = 12;
    /** Guard duty ends this many ticks after the commander was last hurt. */
    private int guardTicks = 50;
    /** Guard duty against an attacker ends once it is this far from the commander. */
    private int guardLeash = 10;
    /** How many tiles longer a way round may be before a unit breaks through a hostile structure instead. */
    private int breachCost = 10;
    /**
     * Horde pathing (docs/design/sight-and-scale.md §3): the path nodes a tick's route searches and detours
     * may start under (0, no limit), and how far one detour round other units looks (today's search cap).
     */
    private int pathNodesPerTick = 0;
    private int detourSearchLimit = Pathfinder.DEFAULT_LIMIT;

    public static GameRules defaults() {
        return new GameRules();
    }

    public int ticksPerSecond()            { return ticksPerSecond; }
    public int startingSoul()              { return startingSoul; }
    public int soulRegenPerSecond()        { return soulRegenPerSecond; }
    public int raiseRange()                { return raiseRange; }
    public int fuseCount()                 { return fuseCount; }
    public int fuseSoulCost()              { return fuseSoulCost; }
    public int fuseRadius()                { return fuseRadius; }
    public int corpseDecayTicks()          { return corpseDecayTicks; }
    public int maxCorpses()                { return maxCorpses; }
    /** Ticks a unit raised by a necromancer of this level lasts. */
    public long raisedTicks(int level)     { return (long) (raisedBaseSeconds + raisedSecondsPerLevel * level) * ticksPerSecond; }
    public int respawnTicks()              { return respawnTicks; }
    public int mendTicks()                 { return mendTicks; }
    public int trapSetTicks()              { return trapSetTicks; }
    public int trapDamage()                { return trapDamage; }
    public int maxTrapsPerPlayer()         { return maxTrapsPerPlayer; }
    public int explodeSoulCost()           { return explodeSoulCost; }
    public int explodeDamagePercent()      { return explodeDamagePercent; }
    public int explodeRadius()             { return explodeRadius; }
    public int explodeTargetLevel()        { return explodeTargetLevel; }
    public int explodeSplitLevel()         { return explodeSplitLevel; }
    public int explodeTargetRange()        { return explodeTargetRange; }
    public int explodeTargetPercent()      { return explodeTargetPercent; }
    public int explodeSplitPercent()       { return explodeSplitPercent; }
    public int explodeSplitMax()           { return explodeSplitMax; }
    public int explodeThrowRange()         { return explodeThrowRange < 0 ? raiseRange : explodeThrowRange; }
    public int explodeWalkSlack()          { return explodeWalkSlack; }
    public int maxNeutrals()               { return maxNeutrals; }
    public int neutralSpawnIntervalTicks() { return neutralSpawnIntervalTicks; }
    public int neutralSpawnClearance()     { return neutralSpawnClearance; }
    public boolean corpses()               { return corpses; }
    public int rises()                     { return rises; }
    public int startLevel()                { return startLevel; }
    public int guardCount()                { return guardCount; }
    public int guardRange()                { return guardRange; }
    public int guardTicks()                { return guardTicks; }
    public int guardLeash()                { return guardLeash; }
    public int breachCost()                { return breachCost; }
    public int pathNodesPerTick()          { return pathNodesPerTick; }
    public int detourSearchLimit()         { return detourSearchLimit; }

    public GameRules startingSoul(int value)       { startingSoul = value; return this; }
    public GameRules soulRegenPerSecond(int value) { soulRegenPerSecond = value; return this; }
    public GameRules raiseRange(int value)         { raiseRange = value; return this; }
    public GameRules explodeThrowRange(int value)  { explodeThrowRange = value; return this; }
    public GameRules explodeWalkSlack(int value)   { explodeWalkSlack = value; return this; }
    public GameRules corpseDecayTicks(int value)   { corpseDecayTicks = value; return this; }
    public GameRules maxCorpses(int value)         { maxCorpses = value; return this; }
    public GameRules raisedSeconds(int base, int perLevel) {
        raisedBaseSeconds = base;
        raisedSecondsPerLevel = perLevel;
        return this;
    }
    public GameRules respawnTicks(int value)       { respawnTicks = value; return this; }
    public GameRules mendTicks(int value)          { mendTicks = value; return this; }
    public GameRules trapSetTicks(int value)       { trapSetTicks = value; return this; }
    public GameRules maxNeutrals(int value)        { maxNeutrals = value; return this; }
    public GameRules corpses(boolean value)        { corpses = value; return this; }
    /** -1 = unlimited (default). */
    public GameRules rises(int rises)              { this.rises = rises; return this; }
    public GameRules startLevel(int value)         { startLevel = value; return this; }
    public GameRules guardCount(int value)         { guardCount = value; return this; }
    public GameRules guardRange(int value)         { guardRange = value; return this; }
    public GameRules guardTicks(int value)         { guardTicks = value; return this; }
    public GameRules guardLeash(int value)         { guardLeash = value; return this; }
    public GameRules breachCost(int value)         { breachCost = value; return this; }
    /** Horde pathing: 60,000 nodes a tick, detours of 300. */
    public GameRules horde() {
        pathNodesPerTick = 60_000;
        detourSearchLimit = 300;
        return this;
    }
}
