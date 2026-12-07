package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docs/design/teams.md §5 "Where a commander starts and rises", on an open 30 × 30 map, over many
 * seeds so no case can pass by a lucky random tile: beside the lowest-id living team-mate's commander,
 * else 6 clear of every hostile commander. Enemies stand at (8, 8) and (21, 21), so a tile picked with
 * no regard for them lands within 6 of one about a quarter of the time.
 */
class TeamSpawnTest {

    private static final int SEEDS = 30;
    private static final Position ENEMY_A = new Position(8, 8);
    private static final Position ENEMY_B = new Position(21, 21);

    private final Roster roster = Roster.builtIn();
    private GameEngine engine;
    /** Where each player's commander first stood, from its SUMMON. */
    private final Map<Integer, Position> risenAt = new HashMap<>();

    @Test
    void aCommanderWithNoTeamMateStartsSixClearOfEveryHostileCommander() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            world(seed);
            Player alone = join("Vesper", 1);
            assertClearOfEnemies(alone, risenAt.get(alone.getId()), seed);
        }
    }

    @Test
    void aCommanderWhoseTeamMateIsDownRisesSixClearOfEveryHostileCommander() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            world(seed);
            Player first = join("Vesper", 1);
            Player second = join("Ilse", 1);
            engine.commanderOf(first).takeDamage(1_000_000, 0);
            engine.tick();
            first.setRespawnAtTick(-1);  // down for good: the fall set its rise, so it's cleared after
            engine.commanderOf(second).takeDamage(1_000_000, 0);
            engine.tick();
            assertClearOfEnemies(second, rise(second), seed);
        }
    }

    @Test
    void aCommanderStartsBesideTheLowestIdLivingTeamMate() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            world(seed);
            Player lowest = join("Vesper", 1);
            engine.place(engine.commanderOf(lowest), new Position(2, 27));
            Player next = join("Ilse", 1);
            engine.place(engine.commanderOf(next), new Position(27, 2));
            Player third = join("Brann", 1);
            assertTrue(risenAt.get(third.getId()).distanceTo(new Position(2, 27)) <= 3,
                    "seed " + seed + ": beside Vesper, the lowest id, not Ilse: " + risenAt.get(third.getId()));

            engine.commanderOf(lowest).takeDamage(1_000_000, 0);
            engine.tick();
            lowest.setRespawnAtTick(-1);
            engine.commanderOf(third).takeDamage(1_000_000, 0);
            engine.tick();
            Position risen = rise(third);
            assertTrue(risen.distanceTo(new Position(27, 2)) <= 3, "seed " + seed + ": with Vesper down, beside Ilse: " + risen);
        }
    }

    @Test
    void aTeamMateWithNoRoomAroundThemLeavesTheRuleOfSixClear() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            world(seed);
            Player mate = join("Vesper", 1);
            Position centre = new Position(4, 24);
            engine.place(engine.commanderOf(mate), centre);
            for (int dy = -3; dy <= 3; dy++) {
                for (int dx = -3; dx <= 3; dx++) {
                    Position tile = centre.offset(dx, dy);
                    if (!engine.isFree(tile)) continue;
                    engine.spawn(UnitType.SKELETON_WARRIOR, mate.getId(), tile)
                            .apply(new StatusEffect(Status.ROOTED, 100, Long.MAX_VALUE, 0));
                }
            }
            Player boxedOut = join("Ilse", 1);
            Position at = risenAt.get(boxedOut.getId());
            assertTrue(at.distanceTo(centre) > 3, "seed " + seed + ": no room beside Vesper");
            assertClearOfEnemies(boxedOut, at, seed);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** A fresh world with two hostile commanders, on team 2, standing at the two enemy tiles. */
    private void world(int seed) {
        GameRules rules = GameRules.defaults().maxNeutrals(0).corpses(false);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(seed));
        engine.place(engine.commanderOf(join("Corvin", 2)), ENEMY_A);
        engine.place(engine.commanderOf(join("Wren", 2)), ENEMY_B);
    }

    private Player join(String name, int team) {
        int id = engine.allocatePlayerId();
        engine.sides().assign(id, team);
        engine.submit(new Command.Join(id, name, roster.get("BULWARK")));
        engine.tick();
        Player player = engine.getPlayer(id);
        risenAt.put(id, summonedAt(player));
        assertNotNull(engine.commanderOf(player), name + " is on the field");
        engine.commanderOf(player).apply(new StatusEffect(Status.ROOTED, 100, Long.MAX_VALUE, 0));
        return player;
    }

    /** Ticks until the player's commander rises again, and returns the tile it rose on. */
    private Position rise(Player player) {
        for (int i = 0; i < engine.getRules().respawnTicks() + 10; i++) {
            engine.tick();
            if (engine.commanderOf(player) != null) return summonedAt(player);
        }
        throw new AssertionError(player.getName() + " never rose");
    }

    /** Where the player's commander rose this tick: its SUMMON, before it took a step. */
    private Position summonedAt(Player player) {
        Unit commander = engine.commanderOf(player);
        assertNotNull(commander, player.getName() + " is on the field");
        return engine.getEvents().stream()
                .filter(e -> e.kind() == GameEvent.Kind.SUMMON && e.a() == commander.getId())
                .map(e -> new Position(e.x(), e.y())).findFirst()
                .orElseThrow(() -> new AssertionError(player.getName() + " rose with no SUMMON this tick"));
    }

    private void assertClearOfEnemies(Player player, Position at, int seed) {
        assertTrue(at.distanceTo(ENEMY_A) >= 6 && at.distanceTo(ENEMY_B) >= 6,
                "seed " + seed + ": " + player.getName() + " at " + at + " is within 6 of an enemy commander");
    }

}
