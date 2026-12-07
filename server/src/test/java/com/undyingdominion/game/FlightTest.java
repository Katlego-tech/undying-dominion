package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Movement;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Flyers (docs/design/structures-and-flight.md §3, §10): the air layer, flight over any terrain, and where
 * a fallen flyer's corpse lands. Built on the keep fixture, whose map has full-height bands of ruins (x 8),
 * abyss (x 14 to 18), forest (x 22) and swamp (x 26, 27) on open ground.
 */
class FlightTest {

    /** A flyer that never moves or strikes, to fill tiles of the air layer. */
    private static final UnitType KITE = UnitType.register(UnitType.builder("FLIGHT_TEST_KITE", "Tethered Kite")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).movement(Movement.FLIES).build());
    /** The same on the ground. */
    private static final UnitType POST = UnitType.register(UnitType.builder("FLIGHT_TEST_POST", "Training Post")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    /** A climber that never moves or strikes, to stand on the rampart (x 32, 33, y 0 to 5). */
    private static final UnitType SENTRY = UnitType.register(UnitType.builder("FLIGHT_TEST_SENTRY", "Wall Sentry")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).movement(Movement.CLIMBS).build());
    /** A melee climber, and a melee flyer, for the melee rule's table. */
    private static final UnitType CLIMBER = UnitType.register(UnitType.builder("FLIGHT_TEST_CLIMBER", "Wall Climber")
            .stats(100, 8, 1, 10, 4).senses(4, 6).movement(Movement.CLIMBS).build());
    private static final UnitType HAWK = UnitType.register(UnitType.builder("FLIGHT_TEST_HAWK", "Hawk")
            .stats(100, 8, 1, 10, 4).senses(4, 6).movement(Movement.FLIES).build());

    private static GameMap keep;
    private static UnitType watcher;
    private static UnitType hound;

    private GameEngine engine;

    @BeforeAll
    static void load() throws Exception {
        Path folder = Path.of(FlightTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        Campaign campaign = Campaign.load(folder);
        keep = campaign.loadMap(campaign.chapters().get(0));
        watcher = UnitType.valueOf("SKY_WATCHER");
        hound = UnitType.valueOf("KEEP_HOUND");
    }

    @BeforeEach
    void setUp() {
        engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true),
                new Random(3));
    }

    // #1
    @Test
    void aFlyerCrossesAnyTerrain() {
        assertEquals(Movement.FLIES, watcher.movement);
        Unit flyer = engine.spawn(watcher, Unit.NEUTRAL, new Position(2, 10));
        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(2, 12));
        Position goal = new Position(38, 10);
        flyer.orderMove(goal, false);
        walker.orderMove(new Position(38, 12), false);

        List<Position> route = new ArrayList<>();
        List<Long> stepTicks = new ArrayList<>();
        for (int i = 0; i < 400 && !flyer.getPosition().equals(goal); i++) {
            Position before = flyer.getPosition();
            engine.tick();
            if (!flyer.getPosition().equals(before)) {
                route.add(flyer.getPosition());
                stepTicks.add(engine.getTick());
            }
        }

        assertEquals(goal, flyer.getPosition());
        assertEquals(36, route.size(), "straight across: one step per column, no way round anything");
        Set<Terrain> crossed = route.stream().map(keep::terrainAt).collect(Collectors.toSet());
        assertTrue(crossed.containsAll(Set.of(Terrain.RUINS, Terrain.ABYSS, Terrain.FOREST, Terrain.SWAMP)),
                "crossed " + crossed);
        for (int i = 1; i < stepTicks.size(); i++) {
            assertEquals(watcher.moveCooldown, stepTicks.get(i) - stepTicks.get(i - 1),
                    "one tile per move cooldown, swamp no slower, into " + route.get(i));
        }
        assertTrue(walker.getPosition().x() < 8, "the hound walks; the ruins stop it at " + walker.getPosition());
    }

    // #2
    @Test
    void airAndGroundAreSeparateLayers() {
        // A wall of kites in the air at x 4 with one gap at (4, 3), and a wall of posts on the ground at x 11.
        for (int y = 0; y < keep.getHeight(); y++) {
            if (y != 3) engine.spawn(KITE, Unit.NEUTRAL, new Position(4, y));
            engine.spawn(POST, Unit.NEUTRAL, new Position(11, y));
        }
        Position shared = new Position(4, 0);
        Unit below = engine.spawn(POST, Unit.NEUTRAL, shared);
        assertEquals(shared, below.getPosition(), "a ground unit stands under a flyer");
        IllegalArgumentException twice = assertThrows(IllegalArgumentException.class,
                () -> engine.spawn(KITE, Unit.NEUTRAL, shared));
        assertEquals("Cannot place a unit at " + shared, twice.getMessage(), "two flyers can't share a tile");
        assertThrows(IllegalArgumentException.class, () -> engine.spawn(POST, Unit.NEUTRAL, shared));
        assertFalse(engine.canStand(watcher, shared));
        assertTrue(engine.canStand(watcher, new Position(16, 10)), "a flyer may stand over the abyss");
        assertFalse(engine.canStand(hound, new Position(16, 10)));
        assertTrue(engine.canStand(hound, new Position(4, 10)), "the kite above doesn't take the ground");
        assertTrue(engine.canStand(watcher, new Position(11, 10)), "the post below doesn't take the air");

        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(2, 12));
        Unit overPosts = engine.spawn(watcher, Unit.NEUTRAL, new Position(9, 10));
        Unit throughKites = engine.spawn(watcher, Unit.NEUTRAL, new Position(2, 10));
        walker.orderMove(new Position(6, 12), false);
        overPosts.orderMove(new Position(13, 10), false);
        throughKites.orderMove(new Position(6, 10), false);

        Position walkerGoal = new Position(6, 12), overGoal = new Position(13, 10), throughGoal = new Position(6, 10);
        List<Position> walkerPath = new ArrayList<>(List.of(walker.getPosition()));
        List<Position> overPath = new ArrayList<>(List.of(overPosts.getPosition()));
        List<Position> kitePath = new ArrayList<>(List.of(throughKites.getPosition()));
        for (int i = 0; i < 300; i++) {
            engine.tick();
            follow(walker, walkerGoal, walkerPath);
            follow(overPosts, overGoal, overPath);
            follow(throughKites, throughGoal, kitePath);
        }
        int walkerSteps = walkerPath.size() - 1;
        int overSteps = overPath.size() - 1;

        assertEquals(4, walkerSteps, "the hound walks under the kites as if they weren't there");
        assertEquals(4, overSteps, "the flyer passes over the posts as if they weren't there");
        assertEquals(throughGoal, kitePath.get(kitePath.size() - 1), "the flyer among the kites gets there");
        assertTrue(kitePath.contains(new Position(4, 3)), "a flyer goes round flyers, through the gap: " + kitePath);
    }

    /**
     * Adds each new tile the unit steps onto (the list starts where it stood), until it first reaches the
     * goal: a wild unit wanders once it's idle.
     */
    private static void follow(Unit unit, Position goal, List<Position> path) {
        if (path.contains(goal)) return;
        if (!unit.getPosition().equals(path.get(path.size() - 1))) path.add(unit.getPosition());
    }

    // #3
    @Test
    void meleeCannotReachAFlyer() {
        Player vesper = join("Vesper", null);
        Unit kite = engine.spawn(KITE, Unit.NEUTRAL, new Position(5, 5));
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(5, 6));
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, vesper.getId(), new Position(5, 9));
        Unit mage = engine.spawn(UnitType.SKELETON_MAGE, vesper.getId(), new Position(5, 1));
        // The same warrior beside something on the ground, far from everything else.
        Unit post = engine.spawn(POST, Unit.NEUTRAL, new Position(30, 10));
        Unit grounded = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(30, 11));

        assertFalse(engine.canReach(warrior, kite), "melee on the ground doesn't reach the air");
        assertTrue(engine.canReach(archer, kite));
        assertTrue(engine.canReach(mage, kite));
        assertTrue(engine.canReach(grounded, post));

        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).forEach(attacks::add);
        }
        assertTrue(attacks.stream().noneMatch(e -> e.a() == warrior.getId()), "the warrior never strikes");
        assertEquals(null, warrior.getTargetId(), "and never acquires the kite");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == archer.getId() && e.b() == kite.getId()), "the archer shoots it");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == mage.getId() && e.b() == kite.getId()), "the mage shoots it");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == grounded.getId() && e.b() == post.getId()),
                "the same warrior strikes on the ground");

        // Ordered straight at it (no command checks this), it still lands no blow.
        warrior.orderAttack(kite.getId());
        attacks.clear();
        for (int i = 0; i < 30; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).forEach(attacks::add);
        }
        assertTrue(attacks.stream().noneMatch(e -> e.a() == warrior.getId()), "an engaged warrior can't strike it");

        // A range-1 ability: the commander's, refused with the notice and nothing spent; a creature's, never cast.
        Player lumen = join("Lumen", "LIGHTWARD");
        Unit paladin = engine.commanderOf(lumen);
        engine.place(paladin, new Position(30, 2));
        Unit high = engine.spawn(KITE, Unit.NEUTRAL, new Position(31, 2));
        lumen.setSoul(100);
        lumen.takeNotices();
        engine.submit(new Command.Cast(lumen.getId(), "smite", high.getId(), null));
        engine.tick();
        assertTrue(lumen.takeNotices().contains("Smite can't reach the Tethered Kite."));
        assertEquals(100, lumen.getSoul(), "nothing spent");
        assertEquals(KITE.maxHp, high.getHp());

        Unit brawler = engine.spawn(UnitType.valueOf("KEEP_BRAWLER"), Unit.NEUTRAL, new Position(36, 12));
        Unit flyer = engine.spawn(watcher, vesper.getId(), new Position(36, 13));
        List<GameEvent> brawls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.a() == brawler.getId()).forEach(brawls::add);
        }
        assertTrue(brawls.isEmpty(), "the brawler neither mauls nor strikes the flyer: " + brawls);
        assertEquals(watcher.maxHp, flyer.getHp());
    }

    // #4
    @Test
    void anAttackOrderSkipsMeleeThatCannotReach() {
        Player vesper = join("Vesper", null);
        Unit kite = engine.spawn(KITE, Unit.NEUTRAL, new Position(5, 5));
        Unit walking = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(5, 7));
        Unit standing = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(3, 9));
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, vesper.getId(), new Position(5, 9));
        Position away = new Position(2, 12);
        engine.submit(new Command.Move(vesper.getId(), List.of(walking.getId()), away, false));
        engine.tick();
        vesper.takeNotices();

        engine.submit(new Command.Attack(vesper.getId(), List.of(walking.getId(), standing.getId(), archer.getId()), kite.getId()));
        engine.tick();

        assertEquals(Unit.Order.ATTACK, archer.getOrder());
        assertEquals(kite.getId(), archer.getTargetId());
        assertEquals(Unit.Order.MOVE, walking.getOrder(), "it keeps what it was doing");
        assertEquals(away, walking.getDestination());
        assertEquals(Unit.Order.IDLE, standing.getOrder());
        assertEquals(List.of("Your melee units can't reach the Tethered Kite."), vesper.takeNotices(), "told once");

        engine.submit(new Command.Attack(vesper.getId(), List.of(archer.getId()), kite.getId()));
        engine.tick();
        assertTrue(vesper.takeNotices().isEmpty(), "nothing to tell when every unit reaches");
    }

    // #5
    @Test
    void blastsReachTheAir() {
        Player vesper = join("Vesper", null);
        Unit necromancer = engine.commanderOf(vesper);
        engine.place(necromancer, new Position(5, 13));  // out of its aggro (3), in its sight
        Unit kite = engine.spawn(KITE, Unit.NEUTRAL, new Position(5, 9));
        Unit other = engine.spawn(KITE, Unit.NEUTRAL, new Position(6, 9));

        // Burst: a stored corpse thrown under it.
        vesper.setSoul(100);
        vesper.restoreOssuary(List.of(UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT));
        int hp = kite.getHp();
        int blast = engine.blastOf(vesper, UnitType.KNIGHT);
        engine.submit(new Command.Explode(vesper.getId(), null, 0, new Position(5, 9), List.of()));
        engine.tick();
        assertEquals(hp - blast, kite.getHp(), "Burst");

        // Directed: at it.
        vesper.restoreProgress(engine.getRules().explodeTargetLevel(), 0, 0, 0);
        hp = kite.getHp();
        blast = engine.blastOf(vesper, UnitType.KNIGHT);
        engine.submit(new Command.Explode(vesper.getId(), null, 0, null, List.of(kite.getId())));
        engine.tick();
        assertEquals(hp - blast, kite.getHp(), "Directed");

        // Split: shared between two in the air.
        vesper.restoreProgress(engine.getRules().explodeSplitLevel(), 0, 0, 0);
        hp = kite.getHp();
        int otherHp = other.getHp();
        int share = engine.blastOf(vesper, UnitType.KNIGHT) / 2;
        engine.submit(new Command.Explode(vesper.getId(), null, 0, null, List.of(kite.getId(), other.getId())));
        engine.tick();
        assertEquals(hp - share, kite.getHp(), "Split");
        assertEquals(otherHp - share, other.getHp(), "Split");

        // An ability's area, on a tile and around the caster.
        Player pyra = join("Pyra", "ELEMENTALIST");
        Unit elementalist = engine.commanderOf(pyra);
        engine.place(elementalist, new Position(30, 10));
        Unit high = engine.spawn(KITE, Unit.NEUTRAL, new Position(30, 4));  // beyond her aggro (4)
        pyra.setSoul(100);
        engine.submit(new Command.Cast(pyra.getId(), "fireball", null, new Position(30, 4)));
        engine.tick();
        assertTrue(high.getHp() < KITE.maxHp, "a fireball's area");
        Unit close = engine.spawn(KITE, Unit.NEUTRAL, new Position(31, 11));
        engine.submit(new Command.Cast(pyra.getId(), "frost-ring", null, null));
        engine.tick();
        assertTrue(close.getHp() <= KITE.maxHp - 15, "a ring around the caster");

        // A creature's LINE: the beam passes through the air.
        Unit beacon = engine.spawn(UnitType.valueOf("KEEP_BEACON"), Unit.NEUTRAL, new Position(36, 16));
        Unit mine = engine.spawn(KITE, vesper.getId(), new Position(36, 13));
        for (int i = 0; i < 5 && mine.getHp() == KITE.maxHp; i++) engine.tick();
        assertEquals(KITE.maxHp - 50, mine.getHp(), "a LINE reaches every elevation");
        assertTrue(beacon.isAlive());
    }

    // #7
    @Test
    void sightOverWallsGoesBothWays() {
        // A flyer sees over a forest; a ground unit beside it doesn't.
        Unit flyingEye = new Unit(901, watcher, 1, new Position(20, 10), false);
        Unit groundEye = new Unit(902, POST, 1, new Position(20, 10), false);
        Visibility fromTheAir = Visibility.of(keep, List.of(flyingEye), 1);
        Visibility fromTheGround = Visibility.of(keep, List.of(groundEye), 1);
        assertTrue(fromTheAir.sees(24, 10), "over the forest at x 22");
        assertFalse(fromTheGround.sees(24, 10));

        // A ground archer and a wild flyer across the ruins at x 8 see and shoot each other.
        Player vesper = join("Vesper", null);
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, vesper.getId(), new Position(6, 10));
        Unit flyer = engine.spawn(watcher, Unit.NEUTRAL, new Position(10, 10));
        Unit low = engine.spawn(POST, Unit.NEUTRAL, new Position(10, 11));
        assertTrue(engine.lineOfSight(archer, flyer));
        assertTrue(engine.lineOfSight(flyer, archer), "the same line both ways");
        assertFalse(engine.lineOfSight(archer, low), "the ruins hide what's on the ground");

        Visibility sight = engine.sightOf(vesper);
        assertFalse(sight.sees(flyer.getPosition()), "its tile is behind the ruins");
        assertTrue(sight.shows(flyer), "but it's seen against the sky");
        assertFalse(sight.shows(low));

        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).forEach(attacks::add);
        }
        assertTrue(attacks.stream().anyMatch(e -> e.a() == archer.getId() && e.b() == flyer.getId()), "the archer shoots up");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == flyer.getId() && e.b() == archer.getId()), "the flyer shoots back");
        assertTrue(attacks.stream().noneMatch(e -> e.b() == low.getId()), "nobody shoots through the ruins");
    }

    // #3, the melee rule's table (structures-and-flight.md §3)
    @Test
    void theMeleeRuleCoversWallsAndTheAir() {
        Unit groundMelee = engine.spawn(hound, Unit.NEUTRAL, new Position(34, 7));
        Unit groundRanged = engine.spawn(UnitType.SKELETON_ARCHER, Unit.NEUTRAL, new Position(35, 7));
        Unit wallMelee = engine.spawn(CLIMBER, Unit.NEUTRAL, new Position(33, 4));
        Unit wallTarget = engine.spawn(SENTRY, Unit.NEUTRAL, new Position(33, 3));
        Unit belowMelee = engine.spawn(CLIMBER, Unit.NEUTRAL, new Position(34, 4));
        Unit airMelee = engine.spawn(HAWK, Unit.NEUTRAL, new Position(34, 5));
        Unit airTarget = engine.spawn(KITE, Unit.NEUTRAL, new Position(35, 5));

        assertEquals(com.undyingdominion.world.Elevation.WALL, engine.elevation(wallMelee));
        assertEquals(com.undyingdominion.world.Elevation.GROUND, engine.elevation(belowMelee), "a climber off the wall");
        assertFalse(engine.canReach(groundMelee, wallTarget), "melee on the ground: not the wall");
        assertFalse(engine.canReach(belowMelee, wallTarget), "a climber below: not the wall");
        assertTrue(engine.canReach(wallMelee, wallTarget), "melee on the wall: the wall");
        assertFalse(engine.canReach(wallMelee, groundMelee), "melee on the wall: not the ground");
        assertFalse(engine.canReach(wallMelee, airTarget), "melee on the wall: not the air");
        assertTrue(engine.canReach(airMelee, groundMelee), "melee in the air: the ground");
        assertTrue(engine.canReach(airMelee, wallTarget), "melee in the air: the wall");
        assertTrue(engine.canReach(airMelee, airTarget), "melee in the air: the air");
        assertTrue(engine.canReach(groundRanged, wallTarget), "ranged: the wall");
        assertTrue(engine.canReach(groundRanged, airTarget), "ranged: the air");
    }

    // #3, a cleaving blow
    @Test
    void aCleavingBlowSparesTheNeighboursItCannotReach() {
        Player vesper = join("Vesper", null);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(5, 5));
        Unit target = engine.spawn(POST, Unit.NEUTRAL, new Position(6, 5));
        Unit beside = engine.spawn(POST, Unit.NEUTRAL, new Position(7, 5));
        Unit above = engine.spawn(KITE, Unit.NEUTRAL, new Position(7, 6));
        engine.applyStatus(warrior, Status.CLEAVING, 0, engine.getTick() + 600, warrior);
        engine.submit(new Command.Attack(vesper.getId(), List.of(warrior.getId()), target.getId()));
        for (int i = 0; i < 5 && target.getHp() == POST.maxHp; i++) engine.tick();

        assertTrue(target.getHp() < POST.maxHp);
        assertTrue(beside.getHp() < POST.maxHp, "the cleave reaches the ground beside it");
        assertEquals(KITE.maxHp, above.getHp(), "and not the flyer beside it");
    }

    // #3, bodyguards
    @Test
    void onlyUnitsThatReachAFlyerGuardAgainstIt() {
        Player vesper = join("Vesper", null);
        Unit necromancer = engine.commanderOf(vesper);
        engine.place(necromancer, new Position(5, 10));
        necromancer.orderIdle();
        Unit flyer = engine.spawn(KITE, Unit.NEUTRAL, new Position(5, 6));
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(6, 11));
        Unit archer = engine.spawn(UnitType.SKELETON_ARCHER, vesper.getId(), new Position(4, 11));
        Unit wolf = engine.spawn(POST, Unit.NEUTRAL, new Position(7, 12));

        engine.abilityDamage(flyer, necromancer, 1, Element.PHYSICAL);
        engine.tick();

        assertNotNull(engine.guardOf(archer.getId()), "the archer answers the flyer");
        assertEquals(flyer.getId(), engine.guardOf(archer.getId()).attackerId());
        assertEquals(null, engine.guardOf(warrior.getId()), "the warrior can't reach it, so isn't called");
        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == warrior.getId()).forEach(attacks::add);
        }
        assertTrue(attacks.stream().anyMatch(e -> e.b() == wolf.getId()), "it keeps fighting on the ground");

        // A guard whose attacker climbs out of its reach goes off duty.
        engine.place(necromancer, new Position(35, 8));
        Unit guard = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(36, 8));
        Unit raider = engine.spawn(SENTRY, Unit.NEUTRAL, new Position(35, 6));
        engine.abilityDamage(raider, necromancer, 1, Element.PHYSICAL);
        engine.tick();
        assertNotNull(engine.guardOf(guard.getId()), "called against a climber on the ground");
        engine.place(raider, new Position(33, 5));
        engine.tick();
        assertEquals(null, engine.guardOf(guard.getId()), "off duty once it's on the wall");
    }

    // #3, a held target and a taunt
    @Test
    void aMeleeUnitLetsGoOfWhatItCannotReach() {
        Player vesper = join("Vesper", null);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), new Position(34, 7));
        Unit sentry = engine.spawn(SENTRY, Unit.NEUTRAL, new Position(34, 6));
        for (int i = 0; i < 3; i++) engine.tick();
        assertEquals(sentry.getId(), warrior.getTargetId(), "a climber on the ground is fair game");

        engine.place(sentry, new Position(33, 5));
        engine.tick();
        assertEquals(null, warrior.getTargetId(), "once it's on the wall, the warrior lets it go");
        int hp = sentry.getHp();
        for (int i = 0; i < 20; i++) engine.tick();
        assertEquals(hp, sentry.getHp());

        Unit flyer = engine.spawn(KITE, Unit.NEUTRAL, new Position(37, 10));
        Position post = warrior.getPosition();
        engine.applyStatus(warrior, Status.TAUNTED, 0, engine.getTick() + 100, flyer);
        for (int i = 0; i < 30; i++) engine.tick();
        assertEquals(post, warrior.getPosition(), "a taunt from the air can't draw it under the flyer");
    }

    /** Joins a player (as the shipped necromancer, or the roster's commander given) in the start corner. */
    private Player join(String name, String commander) {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(commander == null ? new Command.Join(id, name) : new Command.Join(id, name, Roster.builtIn().get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        player.takeNotices();
        return player;
    }

    // #6
    @Test
    void aFlyerSpringsNoTrap() {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        Unit warden = engine.spawn(UnitType.GRAVE_WARDEN, id, new Position(5, 2));
        engine.submit(new Command.SetTrap(id, List.of(warden.getId())));
        for (int i = 0; i <= engine.getRules().trapSetTicks() + 1; i++) engine.tick();
        Position trapAt = new Position(5, 2);
        assertEquals(1, engine.getTraps().size());
        assertEquals(trapAt, engine.getTraps().iterator().next().position());
        assertNotEquals(trapAt, warden.getPosition(), "the warden stepped off it");

        Unit flyer = engine.spawn(watcher, Unit.NEUTRAL, new Position(5, 4));
        flyer.orderMove(trapAt, false);
        for (int i = 0; i < 30 && !flyer.getPosition().equals(trapAt); i++) engine.tick();
        engine.tick();

        assertEquals(trapAt, flyer.getPosition());
        assertEquals(watcher.maxHp, flyer.getHp(), "a flyer passes over a trap");
        assertEquals(1, engine.getTraps().size(), "and leaves it set");

        Unit walker = engine.spawn(hound, Unit.NEUTRAL, new Position(4, 4));
        walker.orderMove(trapAt, false);
        for (int i = 0; i < 30 && !walker.getPosition().equals(trapAt); i++) engine.tick();
        assertEquals(trapAt, walker.getPosition(), "a walker shares the flyer's tile");
        assertTrue(engine.getTraps().isEmpty(), "and springs the trap the flyer didn't");
        assertEquals(hound.maxHp - engine.getRules().trapDamage(), walker.getHp());
    }

    // #8
    @Test
    void aFallenFlyersCorpseLandsOnGround() {
        Unit overGround = engine.spawn(watcher, Unit.NEUTRAL, new Position(11, 10));
        Unit overTheEdge = engine.spawn(watcher, Unit.NEUTRAL, new Position(14, 10));
        Unit overTheRift = engine.spawn(watcher, Unit.NEUTRAL, new Position(16, 10));
        Unit overTheRuins = engine.spawn(watcher, Unit.NEUTRAL, new Position(8, 4));
        for (Unit flyer : List.of(overGround, overTheEdge, overTheRift, overTheRuins)) flyer.takeDamage(1000, Unit.NEUTRAL);
        engine.tick();

        assertEquals(4, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.DEATH).count());
        Set<Position> corpses = engine.getCorpses().stream().map(Corpse::position).collect(Collectors.toSet());
        assertEquals(Set.of(new Position(11, 10), new Position(13, 9), new Position(7, 3)), corpses,
                "on its own tile over ground; else the first walkable tile of the nearest ring within 2; "
                        + "none from the middle of the rift");
    }

    // #9
    @Test
    void theDawnRiderFlies() {
        Player aurelle = join("Aurelle", "DAWN_RIDER");
        Unit rider = engine.commanderOf(aurelle);
        assertEquals(Movement.FLIES, rider.getType().movement, "her mount flies (characters.md §11)");
        assertEquals(90, rider.getType().maxHp, "and pays for it in hp (150 settled, 90 by the balance report)");
        assertEquals(90, rider.getHp());

        // Radiant Descent flies straight over the ruins at x 8, where a walker's dash has no way through.
        engine.place(rider, new Position(5, 5));
        rider.orderIdle();
        aurelle.setSoul(100);
        assertEquals(Terrain.RUINS, keep.terrainAt(8, 5));
        engine.submit(new Command.Cast(aurelle.getId(), "radiant-descent", null, new Position(11, 5)));
        engine.tick();
        assertEquals(new Position(11, 5), rider.getPosition(), "straight over the ruins: " + aurelle.takeNotices());

        // Walking, she crosses ruins and abyss in a straight line.
        engine.place(rider, new Position(5, 10));
        Position goal = new Position(20, 10);
        engine.submit(new Command.Move(aurelle.getId(), List.of(rider.getId()), goal, false));
        Set<Terrain> crossed = new java.util.HashSet<>();
        for (int i = 0; i < 200 && !rider.getPosition().equals(goal); i++) {
            engine.tick();
            crossed.add(keep.terrainAt(rider.getPosition().x(), rider.getPosition().y()));
        }
        assertEquals(goal, rider.getPosition());
        assertTrue(crossed.containsAll(Set.of(Terrain.RUINS, Terrain.ABYSS)), "crossed " + crossed);

        // A melee retinue beside her can't strike her; a ranged one can.
        Player liora = join("Liora", "FLAME_DANCER");
        Unit duelist = engine.spawn(UnitType.valueOf("ACADEMY_DUELIST"), liora.getId(), new Position(21, 10));
        Unit archer = engine.spawn(UnitType.valueOf("ACADEMY_ARCHER"), liora.getId(), new Position(21, 12));
        assertTrue(duelist.getType().isMelee());
        assertFalse(engine.canReach(duelist, rider), "melee on the ground doesn't reach her");
        assertTrue(engine.canReach(archer, rider));
        duelist.orderAttack(rider.getId());
        List<GameEvent> blows = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK && e.b() == rider.getId())
                    .forEach(blows::add);
        }
        assertTrue(blows.stream().noneMatch(e -> e.a() == duelist.getId()), "the duelist never strikes her");
        assertTrue(blows.stream().anyMatch(e -> e.a() == archer.getId()), "the archer shoots her");
    }
}
