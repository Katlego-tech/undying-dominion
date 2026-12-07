package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameEngineTest {

    private static final int SIZE = 30;

    /** A wild creature created stealthed (docs/design/sight-and-scale.md §3) whose corpse can be raised. */
    private static final UnitType STALKER = UnitType.register(UnitType.builder("GAME_ENGINE_TEST_STALKER", "Veil Stalker")
            .stats(180, 5, 1, 10, 4).senses(6, 6).costs(-1, 15).startsStealthed(true).build());

    private GameEngine engine;
    private Player vesper;

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100);
        engine = new GameEngine(new GameMap(SIZE, SIZE, List.of()), rules, new Random(7));
        vesper = join("Vesper");
    }

    // ------------------------------------------------------------------ joining and summoning

    @Test
    void joiningRaisesANecromancerWithStartingSoul() {
        Unit necromancer = necromancerOf(vesper);

        assertNotNull(necromancer);
        assertEquals(UnitType.NECROMANCER, necromancer.getType());
        assertEquals(100, vesper.getSoul());
        assertEquals(0, engine.legionSizeOf(vesper));
    }

    @Test
    void summoningSpendsSoulAndPlacesTheSkeletonBesideTheNecromancer() {
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();

        List<Unit> warriors = owned(vesper, UnitType.SKELETON_WARRIOR);
        assertEquals(1, warriors.size());
        assertEquals(80, vesper.getSoul());
        assertTrue(warriors.get(0).getPosition().distanceTo(necromancerOf(vesper).getPosition()) <= 2);
    }

    @Test
    void dismissingFreesTheLegionSlotsAndLeavesNoCorpse() {
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();
        List<Unit> warriors = owned(vesper, UnitType.SKELETON_WARRIOR);
        assertEquals(2, engine.legionSizeOf(vesper));
        int soul = vesper.getSoul();
        vesper.takeNotices();

        engine.submit(new Command.Dismiss(vesper.getId(), List.of(warriors.get(0).getId())));
        engine.tick();

        assertEquals(1, engine.legionSizeOf(vesper), "the slot is free");
        assertNull(engine.getUnit(warriors.get(0).getId()));
        assertTrue(engine.getCorpses().isEmpty(), "a dismissed unit crumbles to nothing");
        assertEquals(soul, vesper.getSoul(), "no refund");
        assertEquals(0, vesper.getKills(), "and nobody is credited");
        assertTrue(vesper.takeNotices().contains("Dismissed 1 from your legion."));
    }

    @Test
    void dismissingSparesTheNecromancerAndOtherPlayersUnits() {
        Player corvin = join("Corvin");
        engine.submit(new Command.Summon(corvin.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();
        Unit theirs = owned(corvin, UnitType.SKELETON_WARRIOR).get(0);
        Unit mine = necromancerOf(vesper);

        engine.submit(new Command.Dismiss(vesper.getId(), List.of(mine.getId(), theirs.getId())));
        engine.tick();

        assertNotNull(engine.getUnit(mine.getId()), "a necromancer can't dismiss itself");
        assertNotNull(engine.getUnit(theirs.getId()), "nor anyone else's legion");
    }

    @Test
    void dismissingWorksOnUnitsThatAreMending() {
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();
        Unit warrior = owned(vesper, UnitType.SKELETON_WARRIOR).get(0);
        warrior.takeDamage(10, 0);
        engine.submit(new Command.Mend(vesper.getId(), List.of(warrior.getId())));
        engine.tick();
        assertTrue(warrior.isRooted());

        engine.submit(new Command.Dismiss(vesper.getId(), List.of(warrior.getId())));
        engine.tick();

        assertEquals(0, engine.legionSizeOf(vesper), "a rooted unit, like a tree that can't move, can still be let go");
    }

    // ------------------------------------------------------------------ guarding a post

    /** An owner that never joined: its wardens stand still and can't fight back, so they make clean targets. */
    private static final int DUMMIES = 99;

    @Test
    void anIdleUnitFightsNearItsPostThenWalksBack() {
        Position post = guardColumn(20);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), post);
        Unit dummy = engine.spawn(UnitType.GRAVE_WARDEN, DUMMIES, post.offset(0, -4));

        runUntil(() -> !dummy.isAlive(), 400);
        assertTrue(warrior.getPosition().distanceTo(post) >= 2, "it went out to fight");
        runUntil(() -> warrior.getPosition().distanceTo(post) <= 1, 300);

        assertTrue(warrior.getPosition().distanceTo(post) <= 1, "and came back to its post, now at " + warrior.getPosition());
    }

    @Test
    void anIdleUnitDoesNotChainFromFightToFightAwayFromItsPost() {
        Position post = guardColumn(20);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), post);
        Unit near = engine.spawn(UnitType.GRAVE_WARDEN, DUMMIES, post.offset(0, -4));
        // Within the warrior's reach of where the first fight ends, but beyond its reach of the post.
        Unit far = engine.spawn(UnitType.GRAVE_WARDEN, DUMMIES, post.offset(0, -8));

        runUntil(() -> !near.isAlive(), 400);
        for (int i = 0; i < 300; i++) engine.tick();

        assertTrue(far.isAlive(), "it didn't chase on to the next enemy");
        assertTrue(warrior.getPosition().distanceTo(post) <= 1, "it went home instead, now at " + warrior.getPosition());
    }

    @Test
    void stoppingAUnitMakesWhereItStandsItsPost() {
        Position start = guardColumn(20);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), start);
        Position there = start.offset(0, -6);
        engine.submit(new Command.Move(vesper.getId(), List.of(warrior.getId()), there, false));
        runUntil(() -> warrior.getPosition().equals(there), 200);

        Unit dummy = engine.spawn(UnitType.GRAVE_WARDEN, DUMMIES, there.offset(0, -3));
        runUntil(() -> !dummy.isAlive(), 400);
        runUntil(() -> warrior.getPosition().distanceTo(there) <= 1, 300);

        assertTrue(warrior.getPosition().distanceTo(there) <= 1, "it guards where it was sent, not where it was summoned");
    }

    /** A tile in a column well away from Vesper's necromancer, so it stays out of the fight. */
    private Position guardColumn(int y) {
        return new Position(necromancerOf(vesper).getPosition().x() < SIZE / 2 ? SIZE - 4 : 3, y);
    }

    private void runUntil(java.util.function.BooleanSupplier done, int maxTicks) {
        for (int i = 0; i < maxTicks && !done.getAsBoolean(); i++) engine.tick();
    }

    @Test
    void summoningWithoutEnoughSoulIsRefused() {
        vesper.setSoul(10);
        vesper.takeNotices();

        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_ARCHER));
        engine.tick();

        assertTrue(owned(vesper, UnitType.SKELETON_ARCHER).isEmpty());
        assertEquals(10, vesper.getSoul());
        assertTrue(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("Not enough soul energy")));
    }

    @Test
    void theLegionCannotOutgrowItsCap() {
        Position necromancer = necromancerOf(vesper).getPosition();
        for (int i = 0; i < vesper.legionCap(); i++) {
            spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 4 + i % 5, 4 + i / 5);
        }
        vesper.takeNotices();

        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();

        assertEquals(vesper.legionCap(), engine.legionSizeOf(vesper));
        assertTrue(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("Your legion is full")));
    }

    // ------------------------------------------------------------------ the dead

    @Test
    void killingAWildCreatureLeavesACorpseAndPaysSoulAndXp() {
        vesper.setSoul(50);
        Position necromancer = necromancerOf(vesper).getPosition();
        spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 6, 0);
        Unit wolf = spawnNear(UnitType.WOLF, Unit.NEUTRAL, necromancer, 7, 0);
        Position wolfAt = wolf.getPosition();

        tickUntil(() -> engine.getUnit(wolf.getId()) == null, 300);

        Corpse corpse = engine.getCorpses().iterator().next();
        assertEquals(UnitType.WOLF, corpse.type());
        assertEquals(wolfAt, corpse.position());
        assertEquals(1, vesper.getKills());
        assertEquals(UnitType.WOLF.xpValue, vesper.getXp());
        assertEquals(50 + UnitType.WOLF.soulValue, vesper.getSoul());
    }

    @Test
    void raisingACorpseNearTheNecromancerAddsItToTheLegion() {
        Corpse corpse = corpseOfWolfAt(2);
        vesper.setSoul(50);

        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();

        List<Unit> wolves = owned(vesper, UnitType.WOLF);
        assertEquals(1, wolves.size());
        assertTrue(wolves.get(0).isRaised());
        assertEquals(50 - UnitType.WOLF.raiseCost, vesper.getSoul());
        assertTrue(engine.getCorpses().isEmpty());
    }

    /** sight-and-scale.md §10 #3: raising goes through the same creation, so a stalker rises stealthed. */
    @Test
    void aRaisedStalkerRisesHidden() {
        Player corvin = join("Corvin");
        Corpse corpse = corpseOf(STALKER, 2, 0);
        vesper.setSoul(50);

        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();

        Unit stalker = owned(vesper, STALKER).get(0);
        assertTrue(stalker.isRaised());
        assertEquals(new StatusEffect(Status.STEALTHED, 0, Long.MAX_VALUE, stalker.getId()), stalker.status(Status.STEALTHED));
        Position watch = stalker.getPosition().offset(stalker.getPosition().x() < SIZE / 2 ? 3 : -3, 0);
        engine.spawn(UnitType.SKELETON_WARRIOR, corvin.getId(), watch);
        assertTrue(engine.sightOf(corvin).sees(stalker.getPosition()), "Corvin's skeleton sees its tile");
        assertFalse(engine.sightOf(corvin).shows(stalker), "but not the risen stalker");
        assertTrue(engine.sightOf(vesper).shows(stalker), "which its own player always sees");
    }

    @Test
    void aCorpseTooFarFromTheNecromancerCannotBeRaised() {
        Corpse corpse = corpseOfWolfAt(engine.getRules().raiseRange() + 2);
        vesper.takeNotices();

        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();

        assertTrue(owned(vesper, UnitType.WOLF).isEmpty());
        assertTrue(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("Too far away")));
    }

    @Test
    void corpsesStayUntilSomeoneUsesThem() {
        Corpse corpse = corpseOfWolfAt(3);

        for (int i = 0; i < 3_000; i++) engine.tick();  // five minutes

        assertEquals(List.of(corpse), List.copyOf(engine.getCorpses()), "the dead wait for a necromancer");
    }

    @Test
    void pastTheCapTheOldestCorpsesCrumbleFirst() {
        engine.getRules().maxCorpses(3);
        List<Integer> kept = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Unit wolf = spawnNear(UnitType.WOLF, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), 3 + i, 3);
            wolf.takeDamage(10_000, vesper.getId());
            engine.tick();
            kept.add(engine.getCorpses().stream().mapToInt(Corpse::id).max().orElseThrow());
        }

        assertEquals(kept.subList(2, 5), engine.getCorpses().stream().map(Corpse::id).toList(), "the newest three remain");
    }

    @Test
    void raisedUnitsTakeNoLegionSpace() {
        Position necromancer = necromancerOf(vesper).getPosition();
        for (int i = 0; i < vesper.legionCap(); i++) {
            spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 4 + i % 5, 4 + i / 5);
        }
        Corpse corpse = corpseOfWolfAt(2);
        vesper.setSoul(50);

        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();

        assertEquals(1, owned(vesper, UnitType.WOLF).size(), "raised even with every summoning slot taken");
        assertEquals(vesper.legionCap(), engine.legionSizeOf(vesper), "the cap counts what was summoned");
        assertEquals(1, engine.raisedSizeOf(vesper));
    }

    @Test
    void aRaisedUnitReturnsToTheDeadWhenItsTimeRunsOut() {
        engine.getRules().raisedSeconds(1, 0);
        Corpse corpse = corpseOfWolfAt(2);
        vesper.setSoul(50);
        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();
        assertEquals(1, engine.raisedSizeOf(vesper));
        vesper.takeNotices();

        for (int i = 0; i < engine.getRules().ticksPerSecond() + 1; i++) engine.tick();

        assertEquals(0, engine.raisedSizeOf(vesper), "its time is up");
        assertTrue(engine.getCorpses().isEmpty(), "it returns to the dead without leaving a second corpse");
        assertTrue(vesper.takeNotices().contains("Your raised " + UnitType.WOLF.label + " returns to the dead."));
    }

    @Test
    void theStrongerTheNecromancerTheLongerTheRaisedLast() {
        engine.getRules().raisedSeconds(120, 30);
        vesper.restoreProgress(4, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(2);
        vesper.setSoul(50);
        engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        engine.tick();

        Unit wolf = owned(vesper, UnitType.WOLF).get(0);
        long expected = (120 + 30 * 4) * engine.getRules().ticksPerSecond();
        assertEquals(expected, wolf.getExpiresAtTick() - (engine.getTick() - 1), "two minutes, and thirty seconds a level");
    }

    @Test
    void unitsWalkStraightAcrossCorpses() {
        Corpse corpse = corpseOfWolfAt(3);
        Position past = corpse.position().offset(1, 0);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), corpse.position().offset(-1, 0));
        engine.submit(new Command.Move(vesper.getId(), List.of(warrior.getId()), past, false));

        tickUntil(() -> warrior.getPosition().equals(past), 100);

        assertEquals(past, warrior.getPosition(), "the dead don't block the living");
    }

    @Test
    void raisedUnitsCarryIntoTheNextWorldBeyondTheCap() {
        GameRules rules = GameRules.defaults().maxNeutrals(0);
        GameEngine next = new GameEngine(new GameMap(SIZE, SIZE, List.of()), rules, new Random(7));
        next.submit(new Command.Join(vesper.getId(), "Vesper"));
        List<UnitType> summoned = java.util.Collections.nCopies(vesper.legionCap(), UnitType.SKELETON_WARRIOR);
        next.submit(new Command.Restore(vesper.getId(), 1, 0, 0, 0, summoned, List.of(UnitType.WOLF, UnitType.WOLF)));
        next.tick();

        Player there = next.getPlayer(vesper.getId());
        assertEquals(there.legionCap(), next.legionSizeOf(there));
        assertEquals(2, next.raisedSizeOf(there), "the raised come along, and stay raised");
        assertTrue(next.getUnits().stream().filter(u -> u.getType() == UnitType.WOLF).allMatch(Unit::isRaised));
    }

    @Test
    void fiveWarriorsStandingTogetherFuseIntoASkeletonKing() {
        Position necromancer = necromancerOf(vesper).getPosition();
        List<Integer> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 4 + i % 3, 4 + i / 3).getId());
        }

        engine.submit(new Command.Fuse(vesper.getId(), ids));
        engine.tick();

        assertTrue(owned(vesper, UnitType.SKELETON_WARRIOR).isEmpty());
        assertEquals(1, owned(vesper, UnitType.SKELETON_KING).size());
        assertEquals(100 - engine.getRules().fuseSoulCost(), vesper.getSoul());
    }

    @Test
    void raisedWarriorsCannotBeFusedIntoAPermanentKing() {
        Position necromancer = necromancerOf(vesper).getPosition();
        for (int i = 0; i < 5; i++) {
            spawnNear(UnitType.SKELETON_WARRIOR, 99, necromancer, 2 + i % 3, 2 + i / 3).takeDamage(10_000, vesper.getId());
        }
        engine.tick();
        vesper.setSoul(200);
        for (Corpse corpse : List.copyOf(engine.getCorpses())) {
            engine.submit(new Command.Raise(vesper.getId(), corpse.id()));
        }
        engine.tick();
        List<Integer> raised = owned(vesper, UnitType.SKELETON_WARRIOR).stream().map(Unit::getId).toList();
        assertEquals(5, raised.size());
        vesper.takeNotices();

        engine.submit(new Command.Fuse(vesper.getId(), raised));
        engine.tick();

        assertTrue(owned(vesper, UnitType.SKELETON_KING).isEmpty(), "a king would be permanent and counted, escaping both limits");
        assertEquals(5, engine.raisedSizeOf(vesper));
        assertTrue(vesper.takeNotices().contains("Only summoned Skeleton Warriors can be fused. The raised are held only for a while."));
    }

    @Test
    void fourWarriorsAreNotEnoughToFuse() {
        Position necromancer = necromancerOf(vesper).getPosition();
        List<Integer> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ids.add(spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 4 + i, 4).getId());
        }
        vesper.takeNotices();

        engine.submit(new Command.Fuse(vesper.getId(), ids));
        engine.tick();

        assertEquals(4, owned(vesper, UnitType.SKELETON_WARRIOR).size());
        assertTrue(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("Select at least 5")));
    }

    @Test
    void whenTheNecromancerFallsItsLegionCrumblesAndItRisesAgainLater() {
        Player corvin = join("Corvin");
        Position necromancer = necromancerOf(vesper).getPosition();
        spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancer, 1, 1);
        spawnNear(UnitType.SKELETON_ARCHER, vesper.getId(), necromancer, 1, 2);

        necromancerOf(vesper).takeDamage(10_000, corvin.getId());
        engine.tick();

        assertNull(vesper.getNecromancerId());
        assertEquals(0, engine.legionSizeOf(vesper));
        assertEquals(1, vesper.getDeaths());
        assertEquals(1, corvin.getKills(), "only the necromancer counts; its collapsing legion pays nobody");
        assertEquals(2, engine.getCorpses().size(), "the legion leaves corpses for anyone to raise");

        for (int i = 0; i < engine.getRules().respawnTicks(); i++) engine.tick();
        assertNotNull(necromancerOf(vesper));
    }

    // ------------------------------------------------------------------ rises and commander kills (docs/design/matches.md §3)

    @Test
    void risesAreUnlimitedByDefault() {
        assertEquals(-1, GameRules.defaults().rises());
        Player corvin = join("Corvin");

        for (int fall = 1; fall <= 3; fall++) {
            fellAndWait(vesper, corvin);
            assertNotNull(necromancerOf(vesper), "rises again after fall " + fall);
            assertEquals(fall, vesper.getRises());
        }
    }

    @Test
    void withOneRiseACommanderComesBackOnceAndNeverTwice() {
        engine = new GameEngine(new GameMap(SIZE, SIZE, List.of()),
                GameRules.defaults().maxNeutrals(0).rises(1), new Random(7));
        vesper = join("Vesper");
        Player corvin = join("Corvin");
        assertEquals(0, vesper.getRises(), "joining the world is not a rise");

        fellAndWait(vesper, corvin);
        assertNotNull(necromancerOf(vesper), "the first fall leaves a rise to come");
        assertEquals(1, vesper.getRises());

        fellAndWait(vesper, corvin);
        assertNull(necromancerOf(vesper), "the second fall is final");
        assertEquals(-1, vesper.getRespawnAtTick());
        assertEquals(1, vesper.getRises());
        assertEquals(2, vesper.getDeaths());

        for (int i = 0; i < engine.getRules().respawnTicks() * 3; i++) engine.tick();
        assertNull(necromancerOf(vesper), "stays down however long the world runs");
    }

    @Test
    void usingUpTheRisesMakesTheNextFallFinal() {
        engine = new GameEngine(new GameMap(SIZE, SIZE, List.of()),
                GameRules.defaults().maxNeutrals(0).rises(1), new Random(7));
        vesper = join("Vesper");
        Player corvin = join("Corvin");

        vesper.useUpRises(engine.getRules().rises());
        fellAndWait(vesper, corvin);

        assertNull(necromancerOf(vesper));
        assertEquals(-1, vesper.getRespawnAtTick());
        assertEquals(1, vesper.getRises());
    }

    @Test
    void withNoRisesTheFirstFallIsFinal() {
        engine = new GameEngine(new GameMap(SIZE, SIZE, List.of()),
                GameRules.defaults().maxNeutrals(0).rises(0), new Random(7));
        vesper = join("Vesper");
        Player corvin = join("Corvin");

        fellAndWait(vesper, corvin);

        assertNull(necromancerOf(vesper));
        assertEquals(-1, vesper.getRespawnAtTick());
        assertEquals(0, vesper.getRises());
    }

    @Test
    void aFirstSpawnPutOffForWantOfRoomIsNotARise() {
        engine = new GameEngine(new GameMap(1, 1, List.of()),
                GameRules.defaults().maxNeutrals(0).corpses(false).rises(1), new Random(7));
        Unit squatter = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(0, 0));
        vesper = join("Vesper");
        assertNull(necromancerOf(vesper), "the only tile is taken");

        squatter.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        engine.tick();
        assertNotNull(necromancerOf(vesper), "the commander spawns once the tile is free");
        assertEquals(0, vesper.getRises(), "a first spawn is not a rise");

        necromancerOf(vesper).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        assertNull(necromancerOf(vesper));
        for (int i = 0; i < engine.getRules().respawnTicks(); i++) engine.tick();

        assertNotNull(necromancerOf(vesper), "the first fall still leaves its rise");
        assertEquals(1, vesper.getRises());
    }

    @Test
    void aDeathNamesThePlayerCreditedWithTheKillAndNobodyForTheRest() {
        Player corvin = join("Corvin");
        Unit wolf = spawnNear(UnitType.WOLF, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), 3, 0);
        Unit warrior = spawnNear(UnitType.SKELETON_WARRIOR, corvin.getId(), necromancerOf(corvin).getPosition(), 2, 0);
        Unit commander = necromancerOf(corvin);

        wolf.takeDamage(10_000, vesper.getId());
        warrior.takeDamage(10_000, corvin.getId());
        commander.takeDamage(10_000, vesper.getId());
        engine.tick();

        assertEquals(vesper.getId(), deathOf(wolf).b(), "a wild creature's killer");
        assertEquals(vesper.getId(), deathOf(commander).b(), "a commander's killer");
        assertEquals(0, deathOf(warrior).b(), "a unit felled by its own side is nobody's kill");
    }

    @Test
    void aCollapsingLegionNamesNobodyButOneSlainInTheSameTickIsStillTheKillersKill() {
        Player corvin = join("Corvin");
        Unit slain = spawnNear(UnitType.SKELETON_WARRIOR, corvin.getId(), necromancerOf(corvin).getPosition(), 2, 0);
        Unit standing = spawnNear(UnitType.SKELETON_WARRIOR, corvin.getId(), necromancerOf(corvin).getPosition(), 3, 0);
        Unit commander = necromancerOf(corvin);

        slain.takeDamage(10_000, vesper.getId());
        commander.takeDamage(10_000, vesper.getId());
        engine.tick();

        assertEquals(vesper.getId(), deathOf(slain).b());
        assertEquals(0, deathOf(standing).b(), "the collapse pays nobody");
        assertEquals(2, vesper.getKills(), "the commander and the warrior slain beside it");
        assertEquals(1, vesper.getCommanderKills());
    }

    @Test
    void aJoinThatNamesACommanderOrAPickCountsAsPickedAndARandomJoinDoesNot() {
        Roster roster = Roster.builtIn();
        int chosen = engine.allocatePlayerId();
        engine.submit(new Command.Join(chosen, "Chosen", roster.get("HEXER")));
        int given = engine.allocatePlayerId();
        engine.submit(new Command.Join(given, "Given", roster.get("SEER"), true));
        engine.tick();

        assertTrue(engine.getPlayer(chosen).hasPicked());
        assertFalse(engine.getPlayer(given).hasPicked());

        engine.submit(new Command.Pick(given, roster.get("BULWARK")));
        engine.admit();
        assertTrue(engine.getPlayer(given).hasPicked(), "a pick lands even while the world is paused");
        assertEquals("BULWARK", engine.getPlayer(given).nextCommander().id());
        assertEquals("SEER", engine.getPlayer(given).commander().id(), "it only chooses the next commander");
    }

    @Test
    void aCommanderFellByItsOwnerOrAWildCreatureIsNoCommanderKill() {
        Player corvin = join("Corvin");

        necromancerOf(vesper).takeDamage(10_000, vesper.getId());
        engine.tick();
        necromancerOf(corvin).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();

        assertNull(necromancerOf(vesper));
        assertNull(necromancerOf(corvin));
        assertEquals(0, vesper.getCommanderKills());
        assertEquals(0, corvin.getCommanderKills());
    }

    @Test
    void onlyACommanderVictimCountsAsACommanderKill() {
        Player corvin = join("Corvin");
        Unit warrior = spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancerOf(vesper).getPosition(), 2, 2);

        warrior.takeDamage(10_000, corvin.getId());
        engine.tick();
        assertEquals(1, corvin.getKills());
        assertEquals(0, corvin.getCommanderKills(), "a retinue unit is not a commander");

        necromancerOf(vesper).takeDamage(10_000, corvin.getId());
        engine.tick();
        assertEquals(2, corvin.getKills());
        assertEquals(1, corvin.getCommanderKills());
        assertEquals(0, vesper.getCommanderKills());
    }

    @Test
    void anyCommanderFromTheRosterCountsNotOnlyTheNecromancer() {
        Commander kit = Roster.builtIn().pvp().stream()
                .filter(c -> c.role() != Commander.Role.NECROMANCER).findFirst().orElseThrow();
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Corvin", kit, false));
        engine.tick();
        Player corvin = engine.getPlayer(id);
        assertTrue(necromancerOf(corvin).getType().isCommander());
        assertFalse(necromancerOf(corvin).getType() == UnitType.NECROMANCER);

        necromancerOf(corvin).takeDamage(10_000, vesper.getId());
        engine.tick();

        assertEquals(1, vesper.getCommanderKills());
    }

    @Test
    void aWildCreatureIsNoCommanderKill() {
        corpseOfWolfAt(3);

        assertEquals(1, vesper.getKills());
        assertEquals(0, vesper.getCommanderKills());
    }

    @Test
    void corpseExplosionHurtsEveryEnemyAroundTheCorpse() {
        Corpse corpse = corpseOfWolfAt(3);
        Unit near = engine.spawn(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position().offset(1, 0));
        Unit far = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 6, 4);
        // On the far side of the corpse from the knight, out of its reach this tick.
        Unit own = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), corpse.position().offset(-1, 0));
        vesper.setSoul(50);

        engine.submit(new Command.Explode(vesper.getId(), corpse.id()));
        engine.tick();

        int blast = UnitType.WOLF.maxHp * engine.getRules().explodeDamagePercent() / 100;
        assertTrue(engine.getCorpses().isEmpty());
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
        assertTrue(near.getHp() <= UnitType.KNIGHT.maxHp - blast, "the knight beside it was caught");
        assertEquals(UnitType.KNIGHT.maxHp, far.getHp());
        assertEquals(UnitType.SKELETON_WARRIOR.maxHp, own.getHp(), "your own units are spared");
    }

    @Test
    void aCorpseTooFarAwayCannotBeDetonated() {
        Corpse corpse = corpseOfWolfAt(engine.getRules().raiseRange() + engine.getRules().explodeWalkSlack() + 1);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), corpse.id()));
        engine.tick();

        assertEquals(1, engine.getCorpses().size());
        assertTrue(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("Too far away")));
    }

    // ------------------------------------------------------------------ Corpse Explosion grows (docs/design/corpse-explosion.md)

    @Test
    void atDirectedTheCorpseStrikesOnlyTheChosenEnemy() {
        vesper.restoreProgress(6, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        Unit beside = engine.spawn(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position().offset(0, 1));
        Unit chosen = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 5, 3);
        vesper.setSoul(50);

        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, List.of(chosen.getId())));
        engine.tick();

        // Knights and the necromancer trade blows in the same tick, so the blast is the bound, not the total.
        int blast = UnitType.WOLF.maxHp * engine.getRules().explodeTargetPercent() / 100;
        assertTrue(chosen.getHp() <= UnitType.KNIGHT.maxHp - blast, "the chosen enemy takes the whole blast");
        assertTrue(beside.getHp() > UnitType.KNIGHT.maxHp - blast, "standing by the corpse no longer means being hit");
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
        assertTrue(engine.getCorpses().isEmpty());
    }

    @Test
    void atDirectedACorpseWithNoTargetOrOneOutOfReachIsKept() {
        vesper.restoreProgress(6, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        int reach = engine.getRules().explodeTargetRange();
        Unit far = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), reach + engine.getRules().explodeWalkSlack() + 1, 0);
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, List.of()));
        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, List.of(far.getId())));
        engine.tick();

        assertEquals(List.of("Choose who the corpse explodes at.",
                "Too far from the corpse. Targets must be within " + reach + " tiles of it."), vesper.takeNotices());
        assertEquals(1, engine.getCorpses().size());
        assertEquals(50, vesper.getSoul(), "nothing is spent on a refused blast");
    }

    @Test
    void atSplitTheBlastIsSharedBetweenUpToThreeEnemies() {
        vesper.restoreProgress(9, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        List<Unit> knights = List.of(spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 1),
                spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 3),
                spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 5),
                spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 7));
        vesper.setSoul(50);
        vesper.takeNotices();

        List<Integer> four = knights.stream().map(Unit::getId).toList();
        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, four));
        engine.tick();
        assertEquals(List.of("Corpse Explosion can strike 3 at once."), vesper.takeNotices());

        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, four.subList(0, 2)));
        engine.tick();
        int share = UnitType.WOLF.maxHp * engine.getRules().explodeSplitPercent() / 100 / 2;
        assertTrue(knights.get(0).getHp() <= UnitType.KNIGHT.maxHp - share);
        assertTrue(knights.get(1).getHp() <= UnitType.KNIGHT.maxHp - share);
        assertTrue(knights.get(2).getHp() > UnitType.KNIGHT.maxHp - share, "an unmarked enemy is spared");
    }

    // ------------------------------------------------------------------ reach forgives walking (corpse-explosion.md §7)

    @Test
    void atDirectedATargetTwoTilesPastReachIsStruckAndThreeIsRefused() {
        vesper.restoreProgress(6, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        int reach = engine.getRules().explodeTargetRange();
        int slack = engine.getRules().explodeWalkSlack();
        assertEquals(2, slack);
        Unit inSlack = seenKnightAt(corpse.position(), 0, reach + slack);
        Unit past = seenKnightAt(corpse.position(), 6, reach + slack + 1);
        assertEquals(reach + slack, corpse.position().distanceTo(inSlack.getPosition()));
        assertEquals(reach + slack + 1, corpse.position().distanceTo(past.getPosition()));
        vesper.setSoul(50);
        vesper.takeNotices();

        // Both in one tick, before anyone walks: the first is refused and keeps the corpse for the second.
        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, List.of(past.getId())));
        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, List.of(inSlack.getId())));
        engine.tick();
        assertEquals(List.of("Too far from the corpse. Targets must be within " + reach + " tiles of it."), vesper.takeNotices());
        assertTrue(past.getHp() > UnitType.KNIGHT.maxHp - UnitType.WOLF.maxHp * engine.getRules().explodeTargetPercent() / 100,
                "three tiles past reach is refused");
        int blast = UnitType.WOLF.maxHp * engine.getRules().explodeTargetPercent() / 100;
        assertTrue(inSlack.getHp() <= UnitType.KNIGHT.maxHp - blast, "the slack forgives two tiles of walking");
        assertTrue(engine.getCorpses().isEmpty());
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
    }

    @Test
    void aFieldCorpseTwoTilesPastRaisingRangeExplodes() {
        Corpse corpse = corpseOfWolfAt(engine.getRules().raiseRange() + engine.getRules().explodeWalkSlack());
        assertEquals(engine.getRules().raiseRange() + engine.getRules().explodeWalkSlack(),
                necromancerOf(vesper).getPosition().distanceTo(corpse.position()));
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), corpse.id()));
        engine.tick();

        assertTrue(engine.getCorpses().isEmpty(), vesper.takeNotices().toString());
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
    }

    @Test
    void aDropTileTwoTilesPastThrowRangeIsAccepted() {
        vesper.restoreOssuary(List.of(UnitType.WOLF));
        Position at = necromancerOf(vesper).getPosition();
        int sx = at.x() < SIZE / 2 ? 1 : -1;
        Position spot = at.offset(sx * (engine.explodeThrowRange(vesper) + engine.getRules().explodeWalkSlack()), 0);
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), null, 0, spot, List.of()));
        engine.tick();

        assertTrue(vesper.ossuary().isEmpty(), vesper.takeNotices().toString());
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
    }

    @Test
    void atSplitAMarkOutOfReachIsSkippedAndTheRestShareTheBlast() {
        vesper.restoreProgress(9, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        int reach = engine.getRules().explodeTargetRange();
        Unit first = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 1);
        Unit second = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, corpse.position(), 4, 3);
        Unit drifted = seenKnightAt(corpse.position(), 0, reach + engine.getRules().explodeWalkSlack() + 1);
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null,
                List.of(first.getId(), drifted.getId(), second.getId())));
        engine.tick();

        int share = UnitType.WOLF.maxHp * engine.getRules().explodeSplitPercent() / 100 / 2;
        assertEquals(List.of("1 of 3 marks were out of reach."), vesper.takeNotices());
        assertTrue(first.getHp() <= UnitType.KNIGHT.maxHp - share, "the blast is shared between the two in reach");
        assertTrue(second.getHp() <= UnitType.KNIGHT.maxHp - share);
        // A share, not the whole blast (the necromancer's own swing may land on one of them in the same tick).
        assertTrue(first.getHp() > UnitType.KNIGHT.maxHp - 2 * share, "each takes a share, not the whole blast");
        assertTrue(second.getHp() > UnitType.KNIGHT.maxHp - 2 * share, "each takes a share, not the whole blast");
        assertTrue(drifted.getHp() > UnitType.KNIGHT.maxHp - share, "the drifted mark is spared");
        assertTrue(engine.getCorpses().isEmpty());
        assertEquals(50 - engine.getRules().explodeSoulCost(), vesper.getSoul());
    }

    @Test
    void atSplitWithEveryMarkOutOfReachTheBlastIsRefusedAndNothingSpent() {
        vesper.restoreProgress(9, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(3);
        int reach = engine.getRules().explodeTargetRange();
        int past = reach + engine.getRules().explodeWalkSlack() + 1;
        List<Integer> marks = List.of(seenKnightAt(corpse.position(), 0, past).getId(),
                seenKnightAt(corpse.position(), 5, past).getId(),
                seenKnightAt(corpse.position(), 10, past).getId());
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), corpse.id(), null, null, marks));
        engine.tick();

        assertEquals(List.of("None of the marked enemies is in reach. Targets must be within " + reach + " tiles."),
                vesper.takeNotices());
        assertEquals(1, engine.getCorpses().size(), "the corpse is kept");
        assertEquals(50, vesper.getSoul(), "no soul is spent");
    }

    @Test
    void theOssuaryCollectsCorpsesUpToItsCapacityAndBurstsOneOnATile() {
        int cap = vesper.ossuaryCap();
        assertEquals(3, cap, "three at level 1");
        vesper.takeNotices();
        for (int i = 0; i < cap + 1; i++) {
            Corpse corpse = corpseOfWolfAt(2);
            engine.submit(new Command.Collect(vesper.getId(), corpse.id()));
            engine.tick();
        }
        assertEquals(cap, vesper.ossuary().size());
        assertEquals(1, engine.getCorpses().size(), "the last one stays on the field");
        List<String> notices = vesper.takeNotices();
        assertTrue(notices.contains("Collected: " + UnitType.WOLF.label + ". Its blast: "
                + Math.max(10, UnitType.WOLF.maxHp * engine.getRules().explodeDamagePercent() / 100) + "."), notices.toString());
        assertTrue(notices.contains("Nothing here is stronger than your weakest corpse, " + UnitType.WOLF.label + " ("
                + engine.blastOf(vesper, UnitType.WOLF) + ")."), notices.toString());

        Position spot = necromancerOf(vesper).getPosition().offset(3, 0);
        Unit near = engine.spawn(UnitType.KNIGHT, Unit.NEUTRAL, spot.offset(1, 0));
        vesper.setSoul(50);
        engine.submit(new Command.Explode(vesper.getId(), null, 0, spot, List.of()));
        engine.tick();

        int blast = UnitType.WOLF.maxHp * engine.getRules().explodeDamagePercent() / 100;
        assertTrue(near.getHp() <= UnitType.KNIGHT.maxHp - blast, "a stored corpse bursts where it's dropped");
        assertEquals(cap - 1, vesper.ossuary().size());
    }

    // ------------------------------------------------------------------ one-press collect (corpse-explosion.md §6.1)

    @Test
    void collectWithNoCorpseGivenTakesTheStrongestInReach() {
        corpseOf(UnitType.WOLF, 1, 0);
        Corpse knight = corpseOf(UnitType.KNIGHT, 4, 0);
        corpseOf(UnitType.SKELETON_KING, engine.getRules().raiseRange() + 2, 0);
        vesper.takeNotices();

        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();

        assertEquals(List.of(UnitType.KNIGHT), vesper.ossuary());
        assertFalse(engine.getCorpses().contains(knight));
        assertEquals(2, engine.getCorpses().size());
        assertEquals(List.of("Collected: " + UnitType.KNIGHT.label + ". Its blast: "
                + engine.blastOf(vesper, UnitType.KNIGHT) + "."), vesper.takeNotices());
    }

    @Test
    void amongEqualCorpsesCollectTakesTheNearestThenTheLowestId() {
        Corpse far = corpseOf(UnitType.KNIGHT, 4, 0);
        Corpse near = corpseOf(UnitType.KNIGHT, 2, 0);
        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();
        assertFalse(engine.getCorpses().contains(near), "the nearest of two equals");
        assertTrue(engine.getCorpses().contains(far));

        Corpse second = corpseOf(UnitType.KNIGHT, 4, 2);
        assertTrue(far.id() < second.id());
        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();
        assertFalse(engine.getCorpses().contains(far), "at the same distance, the lower id");
        assertTrue(engine.getCorpses().contains(second));
    }

    @Test
    void aFullOssuaryThrowsOutItsWeakestForAStrongerCorpse() {
        engine.getRules().corpseDecayTicks(200);
        vesper.restoreOssuary(List.of(UnitType.WOLF, UnitType.KNIGHT, UnitType.WOLF));
        Corpse knight = corpseOf(UnitType.KNIGHT, 2, 0);
        vesper.takeNotices();

        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();

        assertEquals(List.of(UnitType.KNIGHT, UnitType.WOLF, UnitType.KNIGHT), vesper.ossuary(),
                "the first-collected of the two weakest goes; the new one is appended");
        assertFalse(engine.getCorpses().contains(knight));
        assertEquals(1, engine.getCorpses().size());
        Corpse dropped = engine.getCorpses().iterator().next();
        assertEquals(UnitType.WOLF, dropped.type());
        assertEquals(necromancerOf(vesper).getPosition(), dropped.position(), "it lands on the necromancer's tile");
        assertEquals(engine.getTick() - 1 + 200, dropped.decaysAtTick(), "with a full decay timer, as a fresh death");
        assertEquals(List.of("Collected: " + UnitType.KNIGHT.label + ". Its blast: " + engine.blastOf(vesper, UnitType.KNIGHT)
                + ". Dropped: " + UnitType.WOLF.label + "."), vesper.takeNotices());
    }

    @Test
    void aFullOssuaryKeepsItsCorpsesWhenNothingInReachIsStronger() {
        vesper.restoreOssuary(List.of(UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT));
        Corpse knight = corpseOf(UnitType.KNIGHT, 2, 0);
        vesper.takeNotices();

        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();

        assertEquals(List.of(UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT), vesper.ossuary());
        assertEquals(List.of(knight), List.copyOf(engine.getCorpses()), "equal counts as not stronger");
        assertEquals(List.of("Nothing here is stronger than your weakest corpse, " + UnitType.KNIGHT.label + " ("
                + engine.blastOf(vesper, UnitType.KNIGHT) + ")."), vesper.takeNotices());
    }

    @Test
    void aGivenCorpseIsTheOneTakenUnderTheSameFullOssuaryRule() {
        Corpse wolf = corpseOf(UnitType.WOLF, 3, 0);
        Corpse knight = corpseOf(UnitType.KNIGHT, 2, 0);
        engine.submit(new Command.Collect(vesper.getId(), wolf.id()));
        engine.tick();
        assertEquals(List.of(UnitType.WOLF), vesper.ossuary(), "the given one, though a stronger lies nearer");

        vesper.restoreOssuary(List.of(UnitType.KNIGHT, UnitType.WOLF, UnitType.KNIGHT));
        Corpse another = corpseOf(UnitType.WOLF, 3, 2);
        vesper.takeNotices();
        engine.submit(new Command.Collect(vesper.getId(), another.id()));
        engine.tick();
        assertEquals(List.of(UnitType.KNIGHT, UnitType.WOLF, UnitType.KNIGHT), vesper.ossuary());
        assertEquals(List.of("Nothing here is stronger than your weakest corpse, " + UnitType.WOLF.label + " ("
                + engine.blastOf(vesper, UnitType.WOLF) + ")."), vesper.takeNotices());

        engine.submit(new Command.Collect(vesper.getId(), knight.id()));
        engine.tick();
        assertEquals(List.of(UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT), vesper.ossuary());
        assertTrue(engine.getCorpses().stream().anyMatch(c -> c.type() == UnitType.WOLF
                && c.position().equals(necromancerOf(vesper).getPosition())), "the wolf thrown out lies at her feet");
    }

    @Test
    void collectWithNoCorpseInReachSaysSo() {
        corpseOf(UnitType.KNIGHT, engine.getRules().raiseRange() + 2, 0);
        vesper.takeNotices();

        engine.submit(new Command.Collect(vesper.getId(), null));
        engine.tick();

        assertTrue(vesper.ossuary().isEmpty());
        assertEquals(List.of("There is no corpse within " + engine.getRules().raiseRange() + " tiles."), vesper.takeNotices());
    }

    @Test
    void aStoredCorpseStrikesFromTheNecromancerAtDirected() {
        vesper.restoreProgress(6, 0, 0, 0);
        Corpse corpse = corpseOfWolfAt(2);
        engine.submit(new Command.Collect(vesper.getId(), corpse.id()));
        engine.tick();
        Unit chosen = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), 8, 2);
        vesper.setSoul(50);

        engine.submit(new Command.Explode(vesper.getId(), null, 0, null, List.of(chosen.getId())));
        engine.tick();

        assertTrue(chosen.getHp() <= UnitType.KNIGHT.maxHp - UnitType.WOLF.maxHp * engine.getRules().explodeTargetPercent() / 100);
        assertTrue(vesper.ossuary().isEmpty());
    }

    @Test
    void aStoredCorpseIsRefusedWhenItsSlotNoLongerHoldsTheOneChosen() {
        vesper.restoreProgress(6, 0, 0, 0);
        vesper.restoreOssuary(List.of(UnitType.WOLF, UnitType.KNIGHT));
        Unit chosen = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), 6, 2);
        vesper.setSoul(50);
        vesper.takeNotices();

        engine.submit(new Command.Explode(vesper.getId(), null, 0, null, List.of(chosen.getId()), UnitType.KNIGHT.name()));
        engine.tick();

        assertEquals(List.of("That corpse has already gone."), vesper.takeNotices());
        assertEquals(2, vesper.ossuary().size(), "nothing spent: the wolf in slot 0 isn't the knight they picked");
        assertEquals(50, vesper.getSoul());
    }

    @Test
    void theOssuaryGrowsWithLevelAndTheStageChangesAreAnnounced() {
        vesper.restoreProgress(9, 0, 0, 0);
        assertEquals(7, vesper.ossuaryCap());
        vesper.restoreProgress(5, 0, 0, 0);
        assertEquals(5, vesper.ossuaryCap());
        assertEquals(GameEngine.ExplodeStage.BURST, engine.explodeStage(vesper));
        vesper.restoreProgress(6, 0, 0, 0);
        assertEquals(GameEngine.ExplodeStage.DIRECTED, engine.explodeStage(vesper));
    }

    // ------------------------------------------------------------------ mend, from Robot Worlds' repair

    @Test
    void mendingRootsTheUnitThenRestoresItFully() {
        Unit warrior = spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancerOf(vesper).getPosition(), 4, 4);
        warrior.takeDamage(35, Unit.NEUTRAL);

        engine.submit(new Command.Mend(vesper.getId(), List.of(warrior.getId())));
        engine.tick();
        Position rootedAt = warrior.getPosition();
        engine.submit(new Command.Move(vesper.getId(), List.of(warrior.getId()), rootedAt.offset(3, 0), false));
        for (int i = 1; i < engine.getRules().mendTicks(); i++) engine.tick();

        assertEquals(Unit.Order.MEND, warrior.getOrder(), "a mending unit ignores orders until it is done");
        assertEquals(rootedAt, warrior.getPosition());
        assertEquals(25, warrior.getHp());

        engine.tick();
        assertEquals(Unit.Order.IDLE, warrior.getOrder());
        assertEquals(UnitType.SKELETON_WARRIOR.maxHp, warrior.getHp());
    }

    // ------------------------------------------------------------------ traps, from Robot Worlds' mines

    @Test
    void aWardenLaysATrapThenStepsForwardOffIt() {
        Unit warden = spawnNear(UnitType.GRAVE_WARDEN, vesper.getId(), necromancerOf(vesper).getPosition(), 5, 5);
        Position laidAt = warden.getPosition();

        layTrapAndWait(warden);

        Trap trap = engine.getTraps().iterator().next();
        assertEquals(laidAt, trap.position());
        assertEquals(laidAt.offset(0, -1), warden.getPosition(), "a launched unit faces north, so it steps north");
        assertEquals(UnitType.GRAVE_WARDEN.maxHp, warden.getHp());
    }

    @Test
    void aWardenThatCannotStepForwardSpringsItsOwnTrap() {
        Unit warden = spawnNear(UnitType.GRAVE_WARDEN, vesper.getId(), necromancerOf(vesper).getPosition(), 5, 5);
        Position laidAt = warden.getPosition();
        engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), laidAt.offset(0, -1));

        layTrapAndWait(warden);

        assertTrue(engine.getTraps().isEmpty());
        assertEquals(laidAt, warden.getPosition());
        assertEquals(UnitType.GRAVE_WARDEN.maxHp - engine.getRules().trapDamage(), warden.getHp());
    }

    @Test
    void aUnitLayingATrapTakesDoubleDamage() {
        Unit warden = spawnNear(UnitType.GRAVE_WARDEN, vesper.getId(), necromancerOf(vesper).getPosition(), 5, 5);
        engine.submit(new Command.SetTrap(vesper.getId(), List.of(warden.getId())));
        engine.tick();

        warden.takeDamage(10, Unit.NEUTRAL);

        assertEquals(UnitType.GRAVE_WARDEN.maxHp - 20, warden.getHp());
    }

    @Test
    void anEnemyThatWalksOntoATrapTakesItsDamage() {
        Unit warden = spawnNear(UnitType.GRAVE_WARDEN, vesper.getId(), necromancerOf(vesper).getPosition(), 5, 5);
        Position trapAt = warden.getPosition();
        layTrapAndWait(warden);

        Player corvin = join("Corvin");
        Unit intruder = spawnNear(UnitType.SKELETON_WARRIOR, corvin.getId(), trapAt, 3, 0);
        engine.submit(new Command.Move(corvin.getId(), List.of(intruder.getId()), trapAt, false));
        tickUntil(() -> intruder.getPosition().equals(trapAt), 100);
        engine.tick();

        assertTrue(engine.getTraps().isEmpty());
        assertEquals(UnitType.SKELETON_WARRIOR.maxHp - engine.getRules().trapDamage(), intruder.getHp());
    }

    @Test
    void onlyGraveWardensCanLayTraps() {
        Unit warrior = spawnNear(UnitType.SKELETON_WARRIOR, vesper.getId(), necromancerOf(vesper).getPosition(), 4, 4);
        vesper.takeNotices();

        engine.submit(new Command.SetTrap(vesper.getId(), List.of(warrior.getId())));
        engine.tick();

        assertEquals(Unit.Order.IDLE, warrior.getOrder());
        assertTrue(vesper.takeNotices().contains("Only Grave Wardens can lay traps."));
    }

    // ------------------------------------------------------------------ helpers

    private Player join(String name) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name));
        engine.tick();
        return engine.getPlayer(id);
    }

    /** Fells the player's commander at the killer's hand, then waits out a respawn. */
    private void fellAndWait(Player victim, Player killer) {
        necromancerOf(victim).takeDamage(10_000, killer.getId());
        engine.tick();
        assertNull(necromancerOf(victim));
        for (int i = 0; i < engine.getRules().respawnTicks(); i++) engine.tick();
    }

    private GameEvent deathOf(Unit unit) {
        return engine.getEvents().stream()
                .filter(e -> e.kind() == GameEvent.Kind.DEATH && e.a() == unit.getId())
                .findFirst().orElseThrow(() -> new AssertionError("no DEATH event for unit " + unit.getId()));
    }

    private Unit necromancerOf(Player player) {
        Integer id = player.getNecromancerId();
        return id == null ? null : engine.getUnit(id);
    }

    private List<Unit> owned(Player player, UnitType type) {
        return engine.getUnits().stream()
                .filter(u -> u.getOwnerId() == player.getId() && u.getType() == type)
                .toList();
    }

    /**
     * Spawns a unit offset from {@code origin}, leaning towards the middle of the map so it never
     * falls off an edge, and sliding along if the tile is taken.
     */
    private Unit spawnNear(UnitType type, int owner, Position origin, int dx, int dy) {
        int sx = origin.x() < SIZE / 2 ? 1 : -1;
        int sy = origin.y() < SIZE / 2 ? 1 : -1;
        for (int slide = 0; slide < SIZE; slide++) {
            Position p = new Position(origin.x() + sx * (dx + slide), origin.y() + sy * dy);
            boolean taken = engine.getUnits().stream().anyMatch(u -> u.getPosition().equals(p));
            if (!taken && engine.getMap().inBounds(p)) return engine.spawn(type, owner, p);
        }
        throw new IllegalStateException("No room near " + origin);
    }

    /**
     * A wild knight at this offset from {@code origin}, with one of the player's skeletons two tiles
     * beyond it so the player sees it: reach, not sight, is what the test measures.
     */
    private Unit seenKnightAt(Position origin, int dx, int dy) {
        Unit knight = spawnNear(UnitType.KNIGHT, Unit.NEUTRAL, origin, dx, dy);
        int sy = origin.y() < SIZE / 2 ? 1 : -1;
        Position eye = knight.getPosition().offset(0, sy * 2);
        if (!engine.getMap().inBounds(eye)) eye = knight.getPosition().offset(2, 0);
        engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), eye);
        return knight;
    }

    /** Fells a wild unit of this type at an offset from the necromancer and returns its new corpse. */
    private Corpse corpseOf(UnitType type, int dx, int dy) {
        java.util.Set<Integer> before = new java.util.HashSet<>();
        engine.getCorpses().forEach(c -> before.add(c.id()));
        Unit unit = spawnNear(type, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), dx, dy);
        unit.takeDamage(10_000, vesper.getId());
        engine.tick();
        return engine.getCorpses().stream().filter(c -> !before.contains(c.id())).findFirst().orElseThrow();
    }

    private Corpse corpseOfWolfAt(int distance) {
        Unit wolf = spawnNear(UnitType.WOLF, Unit.NEUTRAL, necromancerOf(vesper).getPosition(), distance, 0);
        wolf.takeDamage(10_000, vesper.getId());
        engine.tick();
        assertFalse(engine.getCorpses().isEmpty());
        return engine.getCorpses().iterator().next();
    }

    private void layTrapAndWait(Unit warden) {
        engine.submit(new Command.SetTrap(vesper.getId(), List.of(warden.getId())));
        for (int i = 0; i <= engine.getRules().trapSetTicks(); i++) engine.tick();
    }

    private void tickUntil(java.util.function.BooleanSupplier done, int limit) {
        for (int i = 0; i < limit && !done.getAsBoolean(); i++) engine.tick();
        assertTrue(done.getAsBoolean(), "condition not reached in " + limit + " ticks");
    }

    // ------------------------------------------------------------------ horde pathing (docs/design/sight-and-scale.md §3)

    /** A wild post that never moves: the hounds' own side, so it blocks their way and they never fight it. */
    private static final UnitType HORDE_POST = UnitType.register(UnitType.builder("ENGINE_TEST_HORDE_POST", "Post")
            .stats(5000, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    @Test
    void hordeRulesSetANodeBudgetAndShortDetours() {
        assertEquals(0, GameRules.defaults().pathNodesPerTick(), "no limit unless a chapter asks");
        assertEquals(4000, GameRules.defaults().detourSearchLimit(), "today's search cap");
        assertEquals(60_000, GameRules.defaults().horde().pathNodesPerTick());
        assertEquals(300, GameRules.defaults().horde().detourSearchLimit());
    }

    @Test
    void aHordeOfHoundsAtAGapNeverSpendsMoreThanTheNodeBudget() {
        List<Long> nodes = crowdAtAGap(GameRules.defaults().maxNeutrals(0).horde(), 7);

        long most = nodes.stream().mapToLong(Long::longValue).max().orElseThrow();
        assertTrue(most <= 64_000, "a tick expanded " + most + " nodes");
        assertTrue(most >= 60_000, "the budget was reached, so some hounds waited: " + most);
        assertEquals(nodes, crowdAtAGap(GameRules.defaults().maxNeutrals(0).horde(), 7),
                "who waits is the same from one seed");
        // 100 hounds ask, and at least 15 searches of at most 4,000 nodes start in every tick, the longest-waiting
        // first: no hound is refused more than ceil(100 / 15) + 1 = 8 ticks in a row.
        assertTrue(longestCrowdWait <= 8, "a hound waited " + longestCrowdWait + " ticks in a row");
    }

    @Test
    void withoutHordeTheSameCrowdSearchesAsBefore() {
        List<Long> nodes = crowdAtAGap(GameRules.defaults().maxNeutrals(0), 7);

        assertEquals(100 * 4000L, nodes.get(0), "every hound searches at once, each to today's cap");
    }

    @Test
    void aHordeDetourLooksOnlyAShortWay() {
        assertEquals(300, mostNodesInATickForABlockedHound(GameRules.defaults().maxNeutrals(0).horde()));
        assertEquals(4000, mostNodesInATickForABlockedHound(GameRules.defaults().maxNeutrals(0)), "today's detour");
    }

    /**
     * 100 hounds attack-moving from the north of a 100 x 60 field on a tile walled in south of a ruins line,
     * whose 4-tile gap is held by posts: every full route search runs to its cap, and the crowd at the gap
     * detours round itself. The nodes expanded in each of 60 ticks.
     */
    private static List<Long> crowdAtAGap(GameRules rules, long seed) {
        GameMap map = new GameMap(100, 60, List.of(
                new com.undyingdominion.world.Obstacle(0, 30, 47, 30, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(52, 30, 99, 30, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(48, 48, 52, 48, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(48, 52, 52, 52, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(48, 49, 48, 51, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(52, 49, 52, 51, com.undyingdominion.world.Terrain.RUINS)));
        GameEngine world = new GameEngine(map, rules, new Random(seed));
        for (int x = 48; x <= 51; x++) world.spawn(HORDE_POST, Unit.NEUTRAL, new Position(x, 30));
        Position walledIn = new Position(50, 50);
        for (int i = 0; i < 100; i++) {
            world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(25 + i % 50, 20 + i / 50 * 2)).orderMove(walledIn, true);
        }
        List<Long> nodes = new java.util.ArrayList<>();
        longestCrowdWait = 0;
        for (int t = 0; t < 60; t++) {
            world.tick();
            nodes.add(world.nodesThisTick());
            longestCrowdWait = Math.max(longestCrowdWait, longestWait(world));
            for (int id : world.pathWaits().keySet()) {
                Unit waiting = world.getUnit(id);
                assertEquals(Unit.Order.ATTACK_MOVE, waiting.getOrder(), "a refused hound keeps its order");
                assertEquals(walledIn, waiting.getDestination());
            }
        }
        return nodes;
    }

    /** The most ticks in a row the last {@link #crowdAtAGap} run refused one hound a search. */
    private static long longestCrowdWait;

    /** How many ticks in a row the unit refused longest has been refused, as the tick ends. */
    private static long longestWait(GameEngine world) {
        return world.pathWaits().values().stream().mapToLong(since -> world.getTick() - since).max().orElse(0);
    }

    /**
     * One hound ordered south across a 100 x 60 field through a line of posts that spans it: its route runs
     * straight at the posts, and once it has waited there its detour finds no way round. The most nodes a tick.
     */
    private static long mostNodesInATickForABlockedHound(GameRules rules) {
        GameEngine world = new GameEngine(new GameMap(100, 60, List.of()), rules, new Random(7));
        for (int x = 0; x < 100; x++) world.spawn(HORDE_POST, Unit.NEUTRAL, new Position(x, 50));
        world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(50, 46)).orderMove(new Position(50, 55), false);
        long most = 0;
        for (int t = 0; t < 30; t++) {
            world.tick();
            most = Math.max(most, world.nodesThisTick());
        }
        return most;
    }

    @Test
    void anOverBudgetUnitFollowsTheRouteItHas() {
        GameEngine world = spentHordeWorld();
        Unit walker = world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(10, 20));
        walker.setPath(List.of(new Position(11, 20), new Position(12, 20)), new Position(12, 20), -10);
        long nodes = world.nodesThisTick();

        assertTrue(world.stepToward(walker, new Position(30, 20), false), "its goal moved and its route is due a search");

        assertEquals(new Position(11, 20), walker.getPosition(), "refused, it walks on along the route it has");
        assertEquals(nodes, world.nodesThisTick(), "and searches nothing");
        assertTrue(world.pathWaits().containsKey(walker.getId()), "it asks again next tick");
    }

    @Test
    void anOverBudgetBlockedUnitWaitsForItsDetour() {
        GameEngine world = spentHordeWorld();
        world.spawn(HORDE_POST, Unit.NEUTRAL, new Position(11, 20));
        Unit walker = world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(10, 20));
        Position goal = new Position(30, 20);
        walker.orderMove(goal, false);
        walker.setPath(List.of(new Position(11, 20), new Position(12, 20)), goal, world.getTick());
        for (int i = 0; i < 3; i++) walker.incrementBlocked();
        long nodes = world.nodesThisTick();

        assertTrue(world.stepToward(walker, goal, false));

        assertEquals(nodes, world.nodesThisTick(), "no detour starts once the budget is spent");
        assertEquals(new Position(11, 20), walker.path().peekFirst(), "it keeps its route");
        assertEquals(new Position(10, 20), walker.getPosition());
        assertEquals(Unit.Order.MOVE, walker.getOrder(), "and its order");
        assertTrue(world.pathWaits().containsKey(walker.getId()));
    }

    /** A horde world whose last tick spent the whole budget: 20 hounds each searched for a walled-in tile. */
    private static GameEngine spentHordeWorld() {
        GameEngine world = new GameEngine(boxedField(), GameRules.defaults().maxNeutrals(0).horde(), new Random(7));
        for (int i = 0; i < 20; i++) {
            world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(10 + i, 5)).orderMove(new Position(50, 50), true);
        }
        world.tick();
        assertTrue(world.nodesThisTick() >= 60_000, "the budget is spent: " + world.nodesThisTick());
        return world;
    }

    /** A 100 x 60 field with a ruins box round [50, 50]: a tile no ground unit reaches. */
    private static GameMap boxedField() {
        return new GameMap(100, 60, List.of(
                new com.undyingdominion.world.Obstacle(48, 48, 52, 48, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(48, 52, 52, 52, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(48, 49, 48, 51, com.undyingdominion.world.Terrain.RUINS),
                new com.undyingdominion.world.Obstacle(52, 49, 52, 51, com.undyingdominion.world.Terrain.RUINS)));
    }

    /**
     * Units that can never reach what they chase ask for a search every 3 ticks, far more than the budget: 346
     * units, at most 4,000 nodes a search, so at least 15 searches start in every tick. Served the
     * longest-waiting first, no unit is refused more than ceil(346 / 15) + 1 = 25 ticks in a row.
     */
    @Test
    void aSaturatedHordeServesTheLongestWaitingFirst() {
        Saturation s = saturation(new Random(11));
        List<Long> nodes = new java.util.ArrayList<>();

        long longest = play(s.world(), 150, nodes);

        assertTrue(nodes.stream().allMatch(n -> n <= 64_000), "a tick passed 64,000 nodes: " + nodes);
        assertTrue(nodes.stream().filter(n -> n >= 60_000).count() >= 140, "the budget is saturated: " + nodes);
        assertTrue(longest <= 25, "a unit waited " + longest + " ticks in a row");

        // A skeleton raised now is the last unit in the world, and its player sends it across open ground.
        Unit late = s.world().spawn(UnitType.SKELETON_WARRIOR, s.player().getId(), new Position(5, 50));
        s.world().submit(new Command.Move(s.player().getId(), List.of(late.getId()), new Position(15, 50), false));
        int ticks = 0;
        while (late.getPosition().equals(new Position(5, 50)) && ticks < 100) {
            s.world().tick();
            ticks++;
        }
        assertTrue(ticks <= LATE_STEP_TICKS, "the late skeleton took its first step after " + ticks + " ticks");
    }

    @Test
    void aSaturatedHordeReplaysFromASeedAndFromASave() {
        Saturation first = saturation(new Random(11));
        List<Long> firstNodes = new java.util.ArrayList<>();
        play(first.world(), 150, firstNodes);

        Saturation again = saturation(new Random(11));
        List<Long> againNodes = new java.util.ArrayList<>();
        play(again.world(), 150, againNodes);
        assertEquals(firstNodes, againNodes, "the same searches, tick by tick, from one seed");
        assertEquals(first.world().capture(), again.world().capture());

        Saturation saved = saturation(new Random(11));
        List<Long> resumedNodes = new java.util.ArrayList<>();
        play(saved.world(), 75, resumedNodes);
        EngineState state = saved.world().capture();
        assertFalse(state.pathWaits().isEmpty(), "saved with units waiting");
        Random random = com.undyingdominion.persistence.RandomState.restore(
                com.undyingdominion.persistence.RandomState.of(saved.random()));
        GameEngine resumed = GameEngine.rebuild(saved.world().getMap(), saved.world().getRules(), random, state);
        play(resumed, 75, resumedNodes);
        assertEquals(firstNodes, resumedNodes, "the same searches, tick by tick, after a resume");
        assertEquals(first.world().capture(), resumed.capture());
    }

    /**
     * About a second: the late skeleton's first step under the saturated budget (11 ticks as built). It queues
     * behind everyone already waiting, so its worst case is the same 25 ticks as anyone's.
     */
    private static final int LATE_STEP_TICKS = 12;

    private record Saturation(GameEngine world, Random random, Player player) {}

    /**
     * The review's saturation: on a 100 x 60 field, 300 wild wolves above an abyss line at y = 40 and 45 of a
     * player's skeletons below it, each in the other's aggro across it, so every one of them chases a foe it
     * can't reach; the player's necromancer rises far off in a corner.
     */
    private static Saturation saturation(Random random) {
        GameMap map = new GameMap(100, 60, List.of(
                new com.undyingdominion.world.Obstacle(0, 40, 99, 40, com.undyingdominion.world.Terrain.ABYSS)));
        GameEngine world = new GameEngine(map, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).horde(), random);
        world.setStartArea(90, 55, 95, 58);
        int id = world.allocatePlayerId();
        world.submit(new Command.Join(id, "Vesper"));
        world.tick();
        for (int i = 0; i < 300; i++) world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(i % 100, 39 - i / 100));
        for (int i = 0; i < 45; i++) world.spawn(UnitType.SKELETON_WARRIOR, id, new Position(5 + 2 * i, 42));
        return new Saturation(world, random, world.getPlayer(id));
    }

    /** Plays some ticks, adding each tick's nodes; the most ticks in a row any unit was refused. */
    private static long play(GameEngine world, int ticks, List<Long> nodes) {
        long longest = 0;
        for (int t = 0; t < ticks; t++) {
            world.tick();
            nodes.add(world.nodesThisTick());
            longest = Math.max(longest, longestWait(world));
        }
        return longest;
    }
}
