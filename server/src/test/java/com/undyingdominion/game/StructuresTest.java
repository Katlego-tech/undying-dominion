package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structures (docs/design/structures-and-flight.md §3, §5, §10): inert units that block sight, fall as a
 * run, and are struck only on purpose. Built on the keep fixture's gate (four tiles, sight-blocking) and
 * bramble (a barrier that doesn't block sight), on the open ground east of the swamp (x 28 to 31, 34 to 39).
 */
class StructuresTest {

    /** A ground unit that never moves or strikes. */
    private static final UnitType POST = UnitType.register(UnitType.builder("STRUCTURES_TEST_POST", "Training Post")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    /** A ground unit that walks but never strikes. */
    private static final UnitType QUIET = UnitType.register(UnitType.builder("STRUCTURES_TEST_QUIET", "Quiet Walker")
            .stats(500, 0, 0, 10, 4).senses(0, 4).build());

    /** A melee unit that climbs ramparts. */
    private static final UnitType CLIMBER = UnitType.register(UnitType.builder("STRUCTURES_TEST_CLIMBER", "Wall Brawler")
            .stats(500, 9, 1, 10, 4).senses(0, 4).movement(com.undyingdominion.world.Movement.CLIMBS).build());

    private static GameMap keep;
    private static UnitType gate;
    private static UnitType bramble;

    private final Roster roster = Roster.builtIn();
    private GameEngine engine;

    @BeforeAll
    static void load() throws Exception {
        Path folder = Path.of(StructuresTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        Campaign campaign = Campaign.load(folder);
        keep = campaign.loadMap(campaign.chapters().get(0));
        gate = UnitType.valueOf("KEEP_GATE");
        bramble = UnitType.valueOf("KEEP_BRAMBLE");
    }

    @BeforeEach
    void setUp() {
        engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true),
                new Random(3));
    }

    // #11
    @Test
    void aStructureIsInert() {
        Player lumen = join("Lumen", "LIGHTWARD");
        Unit paladin = engine.commanderOf(lumen);
        engine.place(paladin, new Position(30, 12));
        Unit own = engine.spawn(gate, lumen.getId(), new Position(30, 13));
        Unit wild = engine.spawn(gate, Unit.NEUTRAL, new Position(36, 2));
        Position at = wild.getPosition();

        List<GameEvent> acts = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.a() == wild.getId() && e.kind() != GameEvent.Kind.DEATH).forEach(acts::add);
        }
        assertTrue(acts.isEmpty(), "it never acts: " + acts);
        assertEquals(at, wild.getPosition());

        engine.applyStatus(wild, Status.SLOW, 50, engine.getTick() + 50, null);
        engine.applyStatus(wild, Status.STUNNED, 0, engine.getTick() + 50, paladin);
        engine.applyStatus(wild, Status.CHARMED, 0, engine.getTick() + 50, paladin);
        engine.applyStatus(own, Status.EMPOWERED, 150, engine.getTick() + 50, paladin);
        assertTrue(wild.statuses().isEmpty(), "no status takes");
        assertTrue(own.statuses().isEmpty(), "not even its own side's");

        own.takeDamage(100, Unit.NEUTRAL);
        lumen.setSoul(100);
        engine.submit(new Command.Cast(lumen.getId(), "sanctuary", null, null));
        engine.tick();
        engine.submit(new Command.Cast(lumen.getId(), "holy-shield", own.getId(), null));
        engine.tick();
        assertEquals(gate.maxHp - 100, own.getHp(), "no heal");
        assertEquals(0, own.getShield(), "no shield");
        assertTrue(own.statuses().isEmpty(), "and no ward");

        wild.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        assertEquals(1, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.DEATH && e.a() == wild.getId()).count());
        assertTrue(engine.getCorpses().isEmpty(), "and leaves no corpse");
    }

    // #14
    @Test
    void aRunOfStructureFallsTogether() {
        List<Unit> run = new ArrayList<>();
        for (int y = 8; y <= 11; y++) run.add(engine.spawn(gate, Unit.NEUTRAL, new Position(30, y)));
        run.add(engine.spawn(gate, Unit.NEUTRAL, new Position(31, 12)));  // joined at a corner
        Unit apart = engine.spawn(gate, Unit.NEUTRAL, new Position(30, 14));
        Unit otherType = engine.spawn(bramble, Unit.NEUTRAL, new Position(31, 10));
        int id = joinId();
        Unit otherOwner = engine.spawn(gate, id, new Position(29, 8));

        run.get(1).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();

        List<Integer> deaths = engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.DEATH).map(GameEvent::a).toList();
        assertEquals(run.stream().map(Unit::getId).sorted().toList(), deaths.stream().sorted().toList(), "one DEATH per tile of the run");
        for (Unit tile : run) assertNull(engine.getUnit(tile.getId()), "gone: " + tile.getPosition());
        assertTrue(apart.isAlive(), "a tile not joined to it stands");
        assertTrue(otherType.isAlive(), "a structure of another type stands");
        assertTrue(otherOwner.isAlive(), "a structure of another owner stands");
        assertTrue(engine.getCorpses().isEmpty());
    }

    // #15
    @Test
    void coverBlocksSightUntilItFalls() {
        List<Unit> run = new ArrayList<>();
        for (int y = 8; y <= 11; y++) run.add(engine.spawn(gate, Unit.NEUTRAL, new Position(30, y)));
        engine.spawn(bramble, Unit.NEUTRAL, new Position(36, 8));
        engine.spawn(bramble, Unit.NEUTRAL, new Position(36, 9));
        int id = joinId();
        Player player = engine.getPlayer(id);
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, id, new Position(28, 9));
        Unit beyond = engine.spawn(UnitType.valueOf("KEEP_BRAWLER"), Unit.NEUTRAL, new Position(32, 9));
        Unit post = engine.spawn(UnitType.SKELETON_ARCHER, id, new Position(38, 18));

        assertFalse(engine.lineOfSight(archer, beyond), "a standing gate blocks ground sight");
        assertFalse(engine.sightOf(player).sees(32, 9));
        assertFalse(engine.sightOf(player).shows(beyond));
        engine.place(post, new Position(34, 9));
        assertTrue(engine.sightOf(player).sees(38, 9), "the bramble doesn't block sight");

        run.get(0).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        assertTrue(engine.lineOfSight(archer, beyond), "a fallen one doesn't");
        assertTrue(engine.sightOf(player).sees(32, 9));
    }

    // #16
    @Test
    void structuresAreStruckOnlyOnPurpose() {
        int id = joinId();
        Player player = engine.getPlayer(id);
        Unit wild = engine.spawn(gate, Unit.NEUTRAL, new Position(30, 9));
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(29, 9));
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, id, new Position(28, 12));
        Unit own = engine.spawn(gate, id, new Position(36, 9));
        Unit hound = engine.spawn(UnitType.valueOf("KEEP_HOUND"), Unit.NEUTRAL, new Position(37, 9));

        for (int i = 0; i < 60; i++) engine.tick();
        assertEquals(gate.maxHp, wild.getHp(), "idle units leave a hostile structure alone");
        assertEquals(gate.maxHp, own.getHp(), "and the wild leave the player's");
        assertNull(warrior.getTargetId());
        assertTrue(hound.isAlive());

        engine.submit(new Command.Attack(id, List.of(warrior.getId(), archer.getId()), wild.getId()));
        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK && e.b() == wild.getId()).forEach(attacks::add);
        }
        assertTrue(attacks.stream().anyMatch(e -> e.a() == warrior.getId()), "an attack order strikes it");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == archer.getId()));
        assertTrue(wild.getHp() < gate.maxHp);
        assertTrue(player.takeNotices().stream().noneMatch(n -> n.contains("can't reach")));
    }

    // #12
    @Test
    void theWayThroughAGateIsBrokenOpen() {
        int id = joinId();
        Position from = new Position(32, 10), goal = new Position(37, 10);

        // Round through a gap 9 tiles longer (under the breach cost of 10): it walks round and never strikes the gate.
        List<Unit> gapped = wall(gate, Unit.NEUTRAL, 34, 16);
        Unit walker = engine.spawn(UnitType.SKELETON_WARRIOR, id, from);
        engine.submit(new Command.Move(id, List.of(walker.getId()), goal, false));
        List<GameEvent> blows = marchUntil(walker, goal, 80);
        assertEquals(goal, walker.getPosition(), "it gets there");
        assertTrue(blows.isEmpty(), "round, not through: " + blows);
        assertTrue(gapped.stream().allMatch(t -> t.getHp() == gate.maxHp));

        // Round through a gap 11 tiles longer: it walks to the gate, strikes it and keeps its order.
        setUp();
        id = joinId();
        List<Unit> whole = wall(gate, Unit.NEUTRAL, 34, 17);
        Unit breaker = engine.spawn(UnitType.SKELETON_WARRIOR, id, from);
        engine.submit(new Command.Move(id, List.of(breaker.getId()), goal, false));
        blows = marchUntil(breaker, goal, 40);
        assertFalse(blows.isEmpty(), "it strikes the gate in its way");
        assertTrue(blows.stream().allMatch(e -> e.a() == breaker.getId()));
        assertEquals(33, breaker.getPosition().x(), "from beside it");
        assertEquals(Unit.Order.MOVE, breaker.getOrder(), "and keeps its order");

        // While it strikes it keeps its route: no new search each tick.
        long planned = breaker.getPathComputedTick();
        List<GameEvent> more = marchUntil(breaker, goal, 30);
        assertTrue(more.size() >= 2, "it goes on striking: " + more);
        assertEquals(planned, breaker.getPathComputedTick(), "the route isn't searched again while it strikes");

        // Once the gate falls, the gap is plain ground and it walks on to its goal.
        Unit struck = engine.getUnit(blows.get(0).b());
        struck.takeDamage(struck.getHp() - 1, Unit.NEUTRAL);
        marchUntil(breaker, goal, 80);
        assertTrue(whole.stream().filter(t -> t.getPosition().y() < 17).noneMatch(Unit::isAlive), "the run it struck fell");
        assertTrue(whole.stream().filter(t -> t.getPosition().y() > 17).allMatch(Unit::isAlive), "the run past the gap stands");
        assertEquals(goal, breaker.getPosition());
    }

    @Test
    void theBreachCostIsTheRules() {
        // With a breach cost of 2, a way round three tiles longer is dearer than breaking through.
        engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).breachCost(2),
                new Random(3));
        int id = joinId();
        wall(gate, Unit.NEUTRAL, 34, 14);
        Unit walker = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(32, 10));
        engine.submit(new Command.Move(id, List.of(walker.getId()), new Position(37, 10), false));
        assertFalse(marchUntil(walker, new Position(37, 10), 40).isEmpty(), "it breaks through");
        assertEquals(10, GameRules.defaults().breachCost());
    }

    @Test
    void aUnitBreaksOnlyWhatItCanReach() {
        // A melee climber on the rampart can't reach a gate on the ground, so the gate is closed to its route.
        int id = joinId();
        List<Unit> tiles = wall(gate, Unit.NEUTRAL, 34, -1);
        Unit climber = engine.spawn(CLIMBER, id, new Position(33, 3));
        engine.submit(new Command.Move(id, List.of(climber.getId()), new Position(37, 3), false));
        List<GameEvent> blows = marchUntil(climber, new Position(37, 3), 100);
        assertTrue(blows.isEmpty(), "it never strikes: " + blows);
        assertEquals(Unit.Order.IDLE, climber.getOrder(), "it gives up, as at a wall, instead of hanging on the order");
        assertTrue(tiles.stream().allMatch(t -> t.getHp() == gate.maxHp));
    }

    // #13
    @Test
    void aGateLetsItsOwnSideThrough() {
        int id = joinId();
        Position goal = new Position(37, 10);
        List<Unit> own = wall(gate, id, 34, -1);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(32, 10));
        engine.submit(new Command.Move(id, List.of(warrior.getId()), goal, false));
        assertTrue(marchUntil(warrior, goal, 40).isEmpty(), "never strikes its own gate");
        assertEquals(goal, warrior.getPosition(), "it walks straight through");
        assertTrue(own.stream().allMatch(t -> t.getHp() == gate.maxHp));

        // An ally is friendly to the player, so the player's gate lets it through too (allies.md §3).
        Unit ally = engine.spawn(UnitType.SKELETON_WARRIOR, Unit.ALLY, new Position(32, 12));
        ally.orderMove(new Position(37, 12), false);
        assertTrue(marchUntil(ally, new Position(37, 12), 40).isEmpty(), "an ally never strikes an allied gate");
        assertEquals(new Position(37, 12), ally.getPosition(), "it walks straight through");

        // A hostile gate is closed to the route of a unit that can't strike it: it walks the long way round.
        setUp();
        id = joinId();
        wall(gate, Unit.NEUTRAL, 34, 19);
        Unit quiet = engine.spawn(QUIET, id, new Position(32, 12));
        engine.submit(new Command.Move(id, List.of(quiet.getId()), new Position(37, 12), false));
        for (int i = 0; i < 150 && !quiet.getPosition().equals(new Position(37, 12)); i++) {
            engine.tick();
            assertTrue(quiet.getPosition().x() != 34 || quiet.getPosition().y() == 19, "never in the gate: " + quiet.getPosition());
        }
        assertEquals(new Position(37, 12), quiet.getPosition(), "round through the gap");

        // The player's own barrier is closed to its own side, which walks round; a flyer passes straight over.
        setUp();
        id = joinId();
        wall(bramble, id, 34, 19);
        Unit warden = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(32, 10));
        Unit flyer = engine.spawn(UnitType.valueOf("SKY_WATCHER"), id, new Position(32, 12));
        engine.submit(new Command.Move(id, List.of(warden.getId()), goal, false));
        engine.submit(new Command.Move(id, List.of(flyer.getId()), new Position(37, 12), false));
        List<GameEvent> blows = new ArrayList<>();
        boolean flewOver = false;
        for (int i = 0; i < 150 && !warden.getPosition().equals(goal); i++) {
            blows.addAll(marchUntil(warden, goal, 1));
            assertTrue(warden.getPosition().x() != 34 || warden.getPosition().y() == 19, "never in its barrier: " + warden.getPosition());
            flewOver |= flyer.getPosition().x() == 34 && flyer.getPosition().y() < 19;
        }
        assertEquals(goal, warden.getPosition(), "round through the gap");
        assertTrue(flewOver, "a flyer passes over the barrier");
        assertEquals(new Position(37, 12), flyer.getPosition());
        assertTrue(blows.isEmpty(), "and nobody breaks their own barrier");
    }

    @Test
    void aStructureWithSkillsNeverCasts() {
        int id = joinId();
        Unit ward = engine.spawn(UnitType.valueOf("KEEP_WARD_GATE"), Unit.NEUTRAL, new Position(30, 9));
        Unit near = engine.spawn(POST, id, new Position(31, 10));
        for (int i = 0; i < 40; i++) {
            engine.tick();
            assertTrue(engine.getEvents().stream().noneMatch(e -> e.a() == ward.getId()), "a structure's skills never fire");
        }
        assertEquals(POST.maxHp, near.getHp());
    }

    @Test
    void creatureSkillsNeverAimAtStructures() {
        int id = joinId();
        // A wounded wild gate beside a wild healer: never the most wounded ally.
        Unit mender = engine.spawn(UnitType.valueOf("KEEP_MENDER"), Unit.NEUTRAL, new Position(34, 10));
        Unit wild = engine.spawn(gate, Unit.NEUTRAL, new Position(30, 10));
        wild.takeDamage(200, Unit.NEUTRAL);
        Unit foe = engine.spawn(POST, id, new Position(36, 12));  // puts the healer in combat
        for (int i = 0; i < 30; i++) {
            engine.tick();
            assertTrue(engine.getEvents().stream().noneMatch(e -> e.kind() == GameEvent.Kind.CAST && e.b() == wild.getId()),
                    "the healer never picks the gate");
        }
        assertEquals(gate.maxHp - 200, wild.getHp(), "the healer leaves the gate alone");
        Unit hound = engine.spawn(UnitType.valueOf("KEEP_HOUND"), Unit.NEUTRAL, new Position(34, 12));
        hound.takeDamage(40, id);
        int hp = hound.getHp();
        for (int i = 0; i < 40 && hound.getHp() == hp; i++) engine.tick();
        assertTrue(hound.getHp() > hp, "and mends a wounded creature");
        assertTrue(mender.isAlive());

        // A wild beam with only a player's gate in range: no combat, nothing aimed at.
        foe.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        Unit beacon = engine.spawn(UnitType.valueOf("KEEP_BEACON"), Unit.NEUTRAL, new Position(38, 2));
        Unit own = engine.spawn(gate, id, new Position(38, 5));
        for (int i = 0; i < 20; i++) {
            engine.tick();
            assertTrue(engine.getEvents().stream().noneMatch(e -> e.kind() == GameEvent.Kind.CAST && e.a() == beacon.getId()),
                    "a structure is never a skill's target");
        }
        assertEquals(gate.maxHp, own.getHp());
    }

    @Test
    void aWalkerCannotSlipBetweenADiagonalRun() {
        int id = joinId();
        engine.spawn(gate, Unit.NEUTRAL, new Position(30, 8));
        engine.spawn(gate, Unit.NEUTRAL, new Position(31, 9));
        Unit walker = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(31, 8));
        Position goal = new Position(30, 9);
        engine.submit(new Command.Move(id, List.of(walker.getId()), goal, false));
        Position first = null;
        for (int i = 0; i < 60 && !walker.getPosition().equals(goal); i++) {
            engine.tick();
            if (first == null && !walker.getPosition().equals(new Position(31, 8))) first = walker.getPosition();
        }
        assertEquals(goal, walker.getPosition(), "it gets there");
        assertTrue(first != null && !first.equals(goal), "the long way round, not through the joined corner: " + first);
    }

    @Test
    void theRunsFallIsCreditedToWhoeverFelledIt() {
        int id = joinId();
        List<Unit> run = new ArrayList<>();
        for (int y = 8; y <= 11; y++) run.add(engine.spawn(gate, Unit.NEUTRAL, new Position(30, y)));
        run.get(3).takeDamage(10_000, id);
        engine.tick();
        List<GameEvent> deaths = engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.DEATH).toList();
        assertEquals(4, deaths.size());
        assertTrue(deaths.stream().allMatch(e -> e.b() == id), "every tile is credited to the player: " + deaths);
    }

    @Test
    void coverIsRestoredOnResume() {
        for (int y = 8; y <= 11; y++) engine.spawn(gate, Unit.NEUTRAL, new Position(30, y));
        Unit west = engine.spawn(POST, Unit.NEUTRAL, new Position(28, 9));
        Unit east = engine.spawn(POST, Unit.NEUTRAL, new Position(32, 9));
        GameEngine resumed = GameEngine.rebuild(keep, engine.getRules(), new Random(3), engine.capture());
        assertFalse(resumed.lineOfSight(resumed.getUnit(west.getId()), resumed.getUnit(east.getId())),
                "the gate blocks sight after a resume");
        assertFalse(resumed.canStand(UnitType.SKELETON_WARRIOR, new Position(30, 9)), "and its tile is taken");
    }

    @Test
    void aBeamStopsAtAStandingGate() {
        int id = joinId();
        for (int y = 8; y <= 11; y++) engine.spawn(gate, Unit.NEUTRAL, new Position(30, y));
        engine.spawn(UnitType.valueOf("KEEP_BEACON"), Unit.NEUTRAL, new Position(36, 10));
        Unit front = engine.spawn(POST, id, new Position(33, 10));
        Unit behind = engine.spawn(POST, id, new Position(28, 10));
        for (int i = 0; i < 5 && front.getHp() == POST.maxHp; i++) engine.tick();
        assertTrue(front.getHp() < POST.maxHp, "the beam hits what's before the gate");
        assertEquals(POST.maxHp, behind.getHp(), "and stops at the gate");
    }

    @Test
    void aPushLeavesAStructureWhereItStands() {
        Player pyre = join("Pyre", "WARD_MAGE");
        Unit mage = engine.commanderOf(pyre);
        engine.place(mage, new Position(30, 12));
        Unit wild = engine.spawn(gate, Unit.NEUTRAL, new Position(30, 11));
        pyre.setSoul(100);
        engine.submit(new Command.Cast(pyre.getId(), "fire-ring", null, null));
        engine.tick();
        assertTrue(wild.getHp() < gate.maxHp, "the ring's blast reaches it");
        assertEquals(new Position(30, 11), wild.getPosition(), "the push doesn't move it");
    }

    /** A column of structure tiles at {@code x} down the whole map, leaving a gap at {@code gapY} (-1 for none). */
    private List<Unit> wall(UnitType type, int ownerId, int x, int gapY) {
        List<Unit> tiles = new ArrayList<>();
        for (int y = 0; y < keep.getHeight(); y++) {
            if (y != gapY) tiles.add(engine.spawn(type, ownerId, new Position(x, y)));
        }
        return tiles;
    }

    /** Ticks until the unit stands on the goal, or for at most {@code ticks}; returns every blow struck at a structure. */
    private List<GameEvent> marchUntil(Unit unit, Position goal, int ticks) {
        List<GameEvent> blows = new ArrayList<>();
        for (int i = 0; i < ticks && !unit.getPosition().equals(goal); i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK)
                    .filter(e -> engine.getUnit(e.b()) == null || engine.getUnit(e.b()).getType().isStructure())
                    .forEach(blows::add);
        }
        return blows;
    }

    /** Joins a player as a roster commander in the start corner, far from the structures. */
    private Player join(String name, String commander) {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name, roster.get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        player.takeNotices();
        return player;
    }

    /** Joins a player as the shipped necromancer in the start corner, and returns its id. */
    private int joinId() {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        engine.getPlayer(id).takeNotices();
        return id;
    }
}
