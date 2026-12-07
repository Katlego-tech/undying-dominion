package com.undyingdominion.game;

import com.undyingdominion.net.SnapshotWriter;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Obstacle;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisibilityTest {

    /** A flyer that sees 6 tiles. */
    private static final UnitType GULL = UnitType.register(UnitType.builder("VISIBILITY_TEST_GULL", "Gull")
            .stats(50, 0, 0, 10, 4).senses(0, 6).movement(Movement.FLIES).build());

    /** A climber that sees 6 tiles. */
    private static final UnitType CLIMBER = UnitType.register(UnitType.builder("VISIBILITY_TEST_CLIMBER", "Climber")
            .stats(50, 0, 0, 10, 4).senses(0, 6).movement(Movement.CLIMBS).build());

    /** A wild creature created stealthed (docs/design/sight-and-scale.md §3), with a light blow so its victim lives. */
    private static final UnitType STALKER = UnitType.register(UnitType.builder("VISIBILITY_TEST_STALKER", "Veil Stalker")
            .stats(180, 5, 1, 10, 4).senses(6, 6).startsStealthed(true).build());

    /** A stealthed creature rooted in place that shoots 4 tiles. */
    private static final UnitType SNIPER = UnitType.register(UnitType.builder("VISIBILITY_TEST_SNIPER", "Veil Sniper")
            .stats(180, 5, 4, 10, 4).senses(6, 6).stationary(true).startsStealthed(true).build());

    /** A stealthed creature rooted in place that can't strike, with a 5-tile bolt it casts as a skill. */
    private static final UnitType HEXER = UnitType.register(UnitType.builder("VISIBILITY_TEST_HEXER", "Veil Hexer")
            .stats(180, 0, 0, 10, 4).senses(6, 6).stationary(true).startsStealthed(true)
            .skills(List.of(new Skill(new Ability("visibility-test-bolt", "Bolt", null, Ability.Target.ENEMY, 0, 30, 5, 0,
                    Ability.Affects.TARGET, List.of(new Effect.Damage(5, 0, Ability.Affects.TARGET, Element.PHYSICAL))),
                    Skill.When.READY, 0, false, List.of()))).build());

    /** A wall of ruins at x = 10 across the whole height. */
    private final GameMap map = new GameMap(20, 10, List.of(new Obstacle(10, 0, 10, 9, Terrain.RUINS)));

    private Unit unit(int id, UnitType type, int owner, int x, int y) {
        return new Unit(id, type, owner, new Position(x, y), false);
    }

    @Test
    void seesAsFarAsItsVisionRangeAndNoFurther() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 2, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);

        int range = UnitType.SKELETON_WARRIOR.visionRange;
        assertTrue(sight.sees(2 + range, 5));
        assertFalse(sight.sees(2 + range + 1, 5));
    }

    @Test
    void ruinsBlockSightButCanThemselvesBeSeen() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 8, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);

        assertTrue(sight.sees(10, 5), "the wall itself is visible");
        assertFalse(sight.sees(11, 5), "nothing behind it is");
    }

    @Test
    void onlyThePlayersOwnUnitsGiveSight() {
        Unit enemy = unit(1, UnitType.SKELETON_WARRIOR, 2, 2, 5);
        Visibility sight = Visibility.of(map, List.of(enemy), 1);

        assertFalse(sight.sees(2, 5));
    }

    @Test
    void enemyTrapsAreOnlyNoticedWithinAQuarterOfVision() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 2, 5);
        Visibility sight = Visibility.of(map, List.of(warrior), 1);
        int detection = UnitType.SKELETON_WARRIOR.visionRange / 4;

        assertTrue(sight.knowsTrap(new Trap(1, 2, new Position(2 + detection, 5)), 1));
        assertFalse(sight.knowsTrap(new Trap(2, 2, new Position(2 + detection + 1, 5)), 1));
        assertTrue(sight.knowsTrap(new Trap(3, 1, new Position(18, 9)), 1), "your own traps are always known");
    }

    @Test
    void packsOneBitPerTile() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 0, 0);
        byte[] bits = Visibility.of(map, List.of(warrior), 1).toBits();

        assertEquals((20 * 10 + 7) / 8, bits.length);
        assertEquals(1, bits[0] & 1, "the unit's own tile is visible");
    }

    @Test
    void aFlyingEyeSeesOverRuins() {
        Unit gull = unit(1, GULL, 1, 8, 5);
        Unit warrior = unit(2, UnitType.SKELETON_WARRIOR, 1, 8, 5);

        assertTrue(Visibility.of(map, List.of(gull), 1).sees(12, 5), "from the air, over the wall");
        assertFalse(Visibility.of(map, List.of(warrior), 1).sees(12, 5));
    }

    @Test
    void aFlyerBehindRuinsIsShownWithinVisionRange() {
        Unit warrior = unit(1, UnitType.SKELETON_WARRIOR, 1, 8, 5);
        Unit near = unit(2, GULL, 2, 12, 5);
        Unit walker = unit(3, UnitType.SKELETON_WARRIOR, 2, 12, 6);
        Unit far = unit(4, GULL, 2, 8 + UnitType.SKELETON_WARRIOR.visionRange + 1, 5);
        Visibility sight = Visibility.of(map, List.of(warrior, near, walker, far), 1);

        assertFalse(sight.sees(12, 5), "its tile is behind the ruins");
        assertTrue(sight.shows(near), "a flyer is seen against the sky");
        assertFalse(sight.shows(walker), "a walker behind the ruins isn't");
        assertFalse(sight.shows(far), "beyond vision range nothing is");
    }

    @Test
    void aUnitOnTheWallIsSeenOverIt() {
        // A wall top two thick at x 10, 11: ground sight stops at it, sight along or over it doesn't.
        GameMap walled = new GameMap(20, 10, List.of(new Obstacle(10, 0, 11, 9, Terrain.RAMPART)));
        Unit archer = unit(1, UnitType.SKELETON_WARRIOR, 1, 13, 5);
        Unit defender = unit(2, CLIMBER, 2, 10, 5);
        Unit behind = unit(3, UnitType.SKELETON_WARRIOR, 2, 9, 5);
        Visibility sight = Visibility.of(walled, List.of(archer, defender, behind), 1);

        assertFalse(sight.sees(10, 5), "the far wall tile is hidden from the ground");
        assertTrue(sight.shows(defender), "but a defender on it is seen");
        assertFalse(sight.shows(behind), "and what's behind the wall isn't");

        Visibility fromTheWall = Visibility.of(walled, List.of(unit(4, CLIMBER, 1, 10, 5)), 1);
        assertTrue(fromTheWall.sees(14, 5), "a defender sees out over the wall");
        assertFalse(Visibility.of(walled, List.of(unit(5, UnitType.SKELETON_WARRIOR, 1, 9, 5)), 1).sees(14, 5));
    }

    // ------------------------------------------------------------------ stealthed creatures (sight-and-scale.md §10)

    /** #1 */
    @Test
    void aStealthedCreatureIsHiddenUntilDetected() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(2, 2));
        Player corvin = joinAt(engine, "Corvin", new Position(27, 17));
        Unit stalker = engine.spawn(STALKER, Unit.NEUTRAL, new Position(15, 10));
        Unit eye = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(11, 10));
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), new Position(18, 10));

        assertEquals(new StatusEffect(Status.STEALTHED, 0, Long.MAX_VALUE, stalker.getId()), stalker.status(Status.STEALTHED),
                "created stealthed, for good, by itself");
        for (Player player : List.of(vesper, corvin)) {
            assertTrue(engine.sightOf(player).sees(stalker.getPosition()), "its tile is in " + player.getName() + "'s sight");
            assertFalse(unitIds(engine, player).contains(stalker.getId()), "but it isn't in " + player.getName() + "'s units");
        }

        engine.place(eye, new Position(14, 10));
        assertTrue(unitIds(engine, vesper).contains(stalker.getId()), "a skeleton beside it finds it");
        assertFalse(unitIds(engine, corvin).contains(stalker.getId()), "for its own player only");

        Unit corvinsCommander = engine.getUnit(corvin.getNecromancerId());
        engine.place(corvinsCommander, new Position(18, 12));
        assertTrue(Visibility.of(engine.getMap(), engine.getUnits(), corvin.getId(), 3, List.of()).shows(stalker),
                "a commander that sees through stealth finds it within its radius");
        assertFalse(Visibility.of(engine.getMap(), engine.getUnits(), corvin.getId(), 2, List.of()).shows(stalker),
                "and not beyond");
        Visibility.Reveal reveal = new Visibility.Reveal(corvin.getId(), new Position(16, 10), 1, Long.MAX_VALUE);
        assertTrue(Visibility.of(engine.getMap(), engine.getUnits(), corvin.getId(), 0, List.of(reveal)).shows(stalker),
                "a reveal over it finds it");
        assertTrue(stalker.has(Status.STEALTHED), "being found doesn't end its stealth");
    }

    /** #2 */
    @Test
    void aStealthedCreatureShowsOnceItStrikes() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(2, 2));
        Player corvin = joinAt(engine, "Corvin", new Position(27, 17));
        Unit stalker = engine.spawn(STALKER, Unit.NEUTRAL, new Position(15, 10));
        Unit victim = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(14, 10));
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), new Position(18, 10));
        assertFalse(unitIds(engine, corvin).contains(stalker.getId()));

        for (int i = 0; i < 40 && victim.getHp() == victim.getType().maxHp; i++) engine.tick();
        assertTrue(victim.getHp() < victim.getType().maxHp, "it struck");
        assertFalse(stalker.has(Status.STEALTHED), "and striking ended its stealth");
        assertTrue(unitIds(engine, corvin).contains(stalker.getId()), "so a player with no unit beside it sees it");

        for (int i = 0; i < 30; i++) engine.tick();
        assertFalse(stalker.has(Status.STEALTHED), "it doesn't come back on its own");
    }

    /** Review of #85, item 3: a ranged strike ends the stealth too. */
    @Test
    void aStealthedCreatureShowsOnceItShoots() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(2, 2));
        Unit sniper = engine.spawn(SNIPER, Unit.NEUTRAL, new Position(15, 10));
        Unit victim = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(12, 10));

        for (int i = 0; i < 40 && victim.getHp() == victim.getType().maxHp; i++) engine.tick();
        assertTrue(victim.getHp() < victim.getType().maxHp, "it shot from 3 tiles");
        assertEquals(new Position(15, 10), sniper.getPosition(), "without moving");
        assertFalse(sniper.has(Status.STEALTHED), "and shooting ended its stealth");
        assertTrue(unitIds(engine, vesper).contains(sniper.getId()));
    }

    /** Review of #85, item 3: a creature's cast ends the stealth (Abilities.castBy). */
    @Test
    void aStealthedCreatureShowsOnceItCasts() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(2, 2));
        Unit hexer = engine.spawn(HEXER, Unit.NEUTRAL, new Position(15, 10));
        Unit victim = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(11, 10));

        for (int i = 0; i < 40 && victim.getHp() == victim.getType().maxHp; i++) engine.tick();
        assertTrue(victim.getHp() < victim.getType().maxHp, "its bolt struck from 4 tiles");
        assertTrue(engine.getEvents().stream().anyMatch(e -> e.kind() == GameEvent.Kind.CAST && e.a() == hexer.getId()));
        assertFalse(hexer.has(Status.STEALTHED), "and casting ended its stealth");
    }

    // ------------------------------------------------------------------ events don't give a hidden creature away (review of #85, item 1)

    @Test
    void aRaiseIsntSentToAPlayerWhoCantSeeTheRisenStalker() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(5, 10));
        Player corvin = joinAt(engine, "Corvin", new Position(27, 17));
        Unit wild = engine.spawn(STALKER, Unit.NEUTRAL, new Position(7, 10));
        wild.takeDamage(10_000, vesper.getId());
        engine.tick();
        Corpse corpse = engine.getCorpses().iterator().next();
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), new Position(11, 10));
        vesper.setSoul(100);

        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();
        Unit risen = engine.getUnits().stream().filter(u -> u.getType() == STALKER).findFirst().orElseThrow();
        assertTrue(risen.has(Status.STEALTHED));
        assertTrue(engine.sightOf(corvin).sees(risen.getPosition()), "Corvin sees the tile");
        assertFalse(unitIds(engine, corvin).contains(risen.getId()), "but not the stalker");
        assertFalse(eventIds(engine, corvin, "RAISE").contains(risen.getId()), "nor the raise that would give it away");
        assertTrue(eventIds(engine, vesper, "RAISE").contains(risen.getId()), "which its own player still gets");
    }

    @Test
    void aSummonIsntSentToAPlayerWhoCantSeeTheStalker() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(5, 10));
        Player corvin = joinAt(engine, "Corvin", new Position(27, 17));
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), new Position(11, 10));
        engine.tick();

        Unit summoned = engine.summonFree(STALKER, vesper, new Position(7, 10), 0);
        assertTrue(engine.sightOf(corvin).sees(summoned.getPosition()), "Corvin sees the tile");
        assertFalse(eventIds(engine, corvin, "SUMMON").contains(summoned.getId()), "but not the summon");
        assertTrue(eventIds(engine, vesper, "SUMMON").contains(summoned.getId()), "which its own player still gets");
    }

    @Test
    void anExpiryIsntSentToAPlayerWhoCouldntSeeTheStalker() {
        GameEngine engine = new GameEngine(new GameMap(30, 20, List.of()), GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = joinAt(engine, "Vesper", new Position(5, 10));
        Player corvin = joinAt(engine, "Corvin", new Position(27, 17));
        Unit wild = engine.spawn(STALKER, Unit.NEUTRAL, new Position(7, 10));
        wild.takeDamage(10_000, vesper.getId());
        engine.tick();
        vesper.setSoul(100);
        engine.submit(new Command.Raise(vesper.getId(), engine.getCorpses().iterator().next().id()));
        engine.tick();
        Unit risen = engine.getUnits().stream().filter(u -> u.getType() == STALKER).findFirst().orElseThrow();
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), risen.getPosition().offset(4, 0));
        risen.setExpiresAtTick(engine.getTick() + 1);

        for (int i = 0; i < 3 && engine.getUnit(risen.getId()) != null; i++) engine.tick();
        assertNull(engine.getUnit(risen.getId()), "it returned to the dead");
        assertTrue(engine.sightOf(corvin).sees(risen.getPosition()), "on a tile Corvin sees");
        assertFalse(eventIds(engine, corvin, "DEATH").contains(risen.getId()), "but Corvin isn't told");
        assertTrue(eventIds(engine, vesper, "DEATH").contains(risen.getId()), "its own player is");
    }

    /** The {@code a} of every event of this kind in a player's state. */
    private static List<Integer> eventIds(GameEngine engine, Player player, String kind) {
        JSONArray events = new JSONObject(SnapshotWriter.state(engine, player, SnapshotWriter.scoreboard(engine))).getJSONArray("events");
        return IntStream.range(0, events.length()).mapToObj(events::getJSONObject)
                .filter(e -> e.getString("kind").equals(kind)).map(e -> e.getInt("a")).toList();
    }

    private static Player joinAt(GameEngine engine, String name, Position at) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name));
        engine.tick();
        Player player = engine.getPlayer(id);
        engine.place(engine.getUnit(player.getNecromancerId()), at);
        return player;
    }

    /** The ids in a player's {@code state.units}. */
    private static List<Integer> unitIds(GameEngine engine, Player player) {
        JSONArray units = new JSONObject(SnapshotWriter.state(engine, player, SnapshotWriter.scoreboard(engine))).getJSONArray("units");
        return IntStream.range(0, units.length()).mapToObj(i -> units.getJSONObject(i).getInt("id")).toList();
    }
}
