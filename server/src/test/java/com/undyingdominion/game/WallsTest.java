package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wall defenders (docs/design/structures-and-flight.md §3 "Wall defenders", §5 "A climber's elevation", §10
 * #19 to #21): climbers on the keep fixture's rampart (x 32 to 33, y 0 to 5, two tiles thick) shoot from the
 * wall, and come down only to chase a hostile within their {@code descend}.
 */
class WallsTest {

    /** A ground target that never moves or strikes. */
    private static final UnitType DUMMY = UnitType.register(UnitType.builder("WALLS_TEST_DUMMY", "Straw Dummy")
            .stats(40, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    /** A melee climber that comes down for a hostile within 8. */
    private static final UnitType BRAWLER = UnitType.register(UnitType.builder("WALLS_TEST_BRAWLER", "Wall Brawler")
            .stats(300, 15, 1, 10, 4).senses(9, 9).movement(com.undyingdominion.world.Movement.CLIMBS).descendRange(8).build());

    private static GameMap keep;
    private static UnitType archer;
    private static UnitType warden;

    private GameEngine engine;

    @BeforeAll
    static void load() throws Exception {
        Path folder = Path.of(WallsTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        Campaign campaign = Campaign.load(folder);
        keep = campaign.loadMap(campaign.chapters().get(0));
        archer = UnitType.valueOf("KEEP_WALL_ARCHER");
        warden = UnitType.valueOf("KEEP_WALL_WARDEN");
    }

    @BeforeEach
    void setUp() {
        engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0), new Random(5));
    }

    // #19
    @Test
    void wallDefendersComeDownWhenLured() {
        int id = joinId();
        Player player = engine.getPlayer(id);
        Position post = new Position(33, 2);
        Unit defender = engine.spawn(archer, Unit.NEUTRAL, post);

        // A ground melee unit below can't touch it.
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(34, 2));
        engine.submit(new Command.Attack(id, List.of(warrior.getId()), defender.getId()));
        engine.tick();
        assertTrue(player.takeNotices().contains("Your melee units can't reach the Wall Archer."));
        // It shoots what it sees: the warrior below.
        for (int i = 0; i < 30; i++) engine.tick();
        assertTrue(warrior.getHp() < UnitType.SKELETON_WARRIOR.maxHp, "it shoots from the wall");
        assertEquals(archer.maxHp, defender.getHp(), "and the melee below can't strike it");
        assertEquals(post, defender.getPosition(), "it stays up: the warrior is in range");
        warrior.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();

        // A hostile 9 tiles off, inside its aggro but past its descend of 8: it holds the wall.
        Unit far = engine.spawn(DUMMY, id, new Position(33, 11));
        for (int i = 0; i < 60; i++) {
            engine.tick();
            assertTrue(onWall(defender), "it holds for a hostile beyond its descend: " + defender.getPosition());
        }
        assertEquals(DUMMY.maxHp, far.getHp(), "out of its range, untouched");
        far.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();

        // A hostile 8 tiles off, past its range of 3: it comes down to chase and shoot it.
        Unit near = engine.spawn(DUMMY, id, new Position(33, 10));
        for (int i = 0; i < 80 && near.isAlive(); i++) engine.tick();
        assertFalse(onWall(defender), "it came down: " + defender.getPosition());
        assertFalse(near.isAlive(), "and killed it");

        // A wild one that has come down stays down: it never walks back to its post.
        for (int i = 0; i < 200; i++) {
            engine.tick();
            assertFalse(defender.getPosition().equals(post), "a wild climber has no post to go back to");
        }
    }

    @Test
    void anAllyDefenderWalksBackToItsPost() {
        int id = joinId();
        Position post = new Position(33, 2);
        Unit defender = engine.spawn(archer, Unit.ALLY, post);
        defender.setStance(Unit.Stance.HOLD);
        engine.tick();
        Unit lure = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(33, 10));
        boolean cameDown = false;
        for (int i = 0; i < 80 && lure.isAlive(); i++) {
            engine.tick();
            cameDown |= !onWall(defender);
        }
        assertTrue(cameDown, "it came down for a hostile within its descend");
        assertFalse(lure.isAlive());
        for (int i = 0; i < 120 && defender.getPosition().distanceTo(post) > 1; i++) engine.tick();
        assertTrue(defender.getPosition().distanceTo(post) <= 1 && onWall(defender),
                "and walked back up to its post, as a guard does (within a tile): " + defender.getPosition());
    }

    // #20
    @Test
    void aDefenderThatNeverComesDown() {
        int id = joinId();
        Position post = new Position(33, 2);
        Unit wild = engine.spawn(warden, Unit.NEUTRAL, post);
        // A hostile inside its aggro of 9 but past its range of 6.
        Unit lure = engine.spawn(DUMMY, id, new Position(33, 9));
        for (int i = 0; i < 120; i++) {
            engine.tick();
            assertEquals(post, wild.getPosition(), "descend 0: it never leaves the wall");
        }
        assertEquals(DUMMY.maxHp, lure.getHp());
        lure.takeDamage(10_000, Unit.NEUTRAL);

        // In range it shoots from where it stands.
        Unit close = engine.spawn(DUMMY, id, new Position(33, 8));
        for (int i = 0; i < 60 && close.isAlive(); i++) engine.tick();
        assertFalse(close.isAlive(), "it shoots what's in range");
        assertEquals(post, wild.getPosition());
    }

    @Test
    void aPlayersClimberComesDownWhenOrdered() {
        // descend binds the wild, allies and rivals; a player's own climber goes where it's ordered.
        int id = joinId();
        Unit own = engine.spawn(warden, id, new Position(33, 2));
        Unit foe = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(33, 12));
        engine.submit(new Command.Attack(id, List.of(own.getId()), foe.getId()));
        for (int i = 0; i < 80 && foe.isAlive(); i++) engine.tick();
        assertFalse(onWall(own), "it came down: " + own.getPosition());
        assertFalse(foe.isAlive());
    }

    // #21
    @Test
    void aDefenderOnTheWallCanBeSeenAndShot() {
        int id = joinId();
        Player player = engine.getPlayer(id);
        // On the wall's far (east) edge, two rampart tiles from the ground archer to the west.
        Unit defender = engine.spawn(warden, Unit.NEUTRAL, new Position(33, 3));
        Unit shooter = engine.spawn(UnitType.SKELETON_ARCHER, id, new Position(30, 3));
        assertTrue(engine.lineOfSight(shooter, defender), "sight at the wall's height passes over the rampart");
        assertTrue(engine.sightOf(player).shows(defender), "the defender shows in the archer's view");

        engine.submit(new Command.Attack(id, List.of(shooter.getId()), defender.getId()));
        List<GameEvent> blows = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == shooter.getId()).forEach(blows::add);
        }
        assertFalse(blows.isEmpty(), "the ground archer shoots it");
        assertTrue(defender.getHp() < warden.maxHp);
    }

    @Test
    void aWildDefenderNeverWandersOffTheWall() {
        // No hostile anywhere: nothing lures it, so nothing takes it off the rampart, over several seeds.
        for (int seed = 1; seed <= 6; seed++) {
            engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0), new Random(seed));
            Unit idle = engine.spawn(warden, Unit.NEUTRAL, new Position(33, 2));
            Unit lured = engine.spawn(archer, Unit.NEUTRAL, new Position(32, 4));
            for (int i = 0; i < 400; i++) {
                engine.tick();
                assertTrue(onWall(idle), "seed " + seed + ": descend 0 stays on the wall: " + idle.getPosition());
                assertTrue(onWall(lured), "seed " + seed + ": with nothing to chase, so does descend 8: " + lured.getPosition());
            }
        }
    }

    @Test
    void anAllyOnTheWallDoesNotFollowOrRoamOffIt() {
        joinId();  // a leader far off in the start corner
        Unit follower = engine.spawn(warden, Unit.ALLY, new Position(33, 2));
        for (int i = 0; i < 200; i++) {
            engine.tick();
            assertTrue(onWall(follower), "FOLLOW keeps to the wall: " + follower.getPosition());
        }
        for (int seed = 1; seed <= 4; seed++) {
            engine = new GameEngine(keep, GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0), new Random(seed));
            Unit roamer = engine.spawn(warden, Unit.ALLY, new Position(33, 2));
            roamer.setStance(Unit.Stance.ROAM);
            for (int i = 0; i < 400; i++) {
                engine.tick();
                assertTrue(onWall(roamer), "seed " + seed + ": ROAM keeps to the wall: " + roamer.getPosition());
            }
        }
    }

    @Test
    void aMeleeDefenderComesDownForAGroundHostile() {
        Unit brawler = engine.spawn(BRAWLER, Unit.ALLY, new Position(33, 2));
        brawler.setStance(Unit.Stance.HOLD);
        Unit foe = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(33, 7));
        List<GameEvent> blows = new java.util.ArrayList<>();
        for (int i = 0; i < 60 && blows.isEmpty(); i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == brawler.getId()).forEach(blows::add);
        }
        assertFalse(onWall(brawler), "it came down: " + brawler.getPosition());
        assertFalse(blows.isEmpty(), "and strikes the hostile it reaches once down");
        assertTrue(foe.getHp() < DUMMY.maxHp);
    }

    @Test
    void anAllyDefenderEndsBackOnTheWall() {
        Position post = new Position(33, 2);
        Unit defender = engine.spawn(archer, Unit.ALLY, post);
        defender.setStance(Unit.Stance.HOLD);
        engine.tick();
        Unit lure = engine.spawn(DUMMY, Unit.NEUTRAL, new Position(38, 2));  // from the east, past its range of 3
        boolean cameDown = false;
        for (int i = 0; i < 80 && lure.isAlive(); i++) {
            engine.tick();
            cameDown |= !onWall(defender);
        }
        assertTrue(cameDown);
        assertFalse(lure.isAlive());
        for (int i = 0; i < 120; i++) engine.tick();
        assertTrue(onWall(defender) && defender.getPosition().distanceTo(post) <= 1,
                "back on the rampart by its post, not on the ground beside it: " + defender.getPosition());
    }

    @Test
    void aPushDoesNotThrowADefenderOffTheWall() {
        Player pyre = join("Pyre", "WARD_MAGE");
        Unit mage = engine.commanderOf(pyre);
        engine.place(mage, new Position(31, 2));
        Unit defender = engine.spawn(warden, Unit.NEUTRAL, new Position(32, 2));
        pyre.setSoul(100);
        engine.submit(new Command.Cast(pyre.getId(), "fire-ring", null, null));
        engine.tick();
        assertTrue(defender.getHp() < warden.maxHp, "the ring reached it");
        assertTrue(onWall(defender), "pushed along the wall or stopped, never off it: " + defender.getPosition());
    }

    @Test
    void aDefenderDashesOffTheWallOnlyWithinItsDescend() {
        // descend 0: its dash at a ground hostile 5 tiles off never takes it off the wall.
        int id = joinId();
        Unit leaper = engine.spawn(UnitType.valueOf("KEEP_WALL_LEAPER"), Unit.NEUTRAL, new Position(33, 2));
        engine.spawn(DUMMY, id, new Position(38, 2));
        for (int i = 0; i < 100; i++) {
            engine.tick();
            assertTrue(onWall(leaper), "descend 0 never dashes down: " + leaper.getPosition());
        }

        // Nor does a dash over terrain: it lands on the rampart or not at all.
        setUp();
        id = joinId();
        Unit vaulter = engine.spawn(UnitType.valueOf("KEEP_WALL_VAULTER"), Unit.NEUTRAL, new Position(33, 2));
        engine.spawn(DUMMY, id, new Position(38, 2));
        for (int i = 0; i < 100; i++) {
            engine.tick();
            assertTrue(onWall(vaulter), "an over-terrain dash lands on the wall or nowhere: " + vaulter.getPosition());
        }

        // descend 8: it may dash down at a hostile within 8, as a chase would come down.
        setUp();
        id = joinId();
        Unit pouncer = engine.spawn(UnitType.valueOf("KEEP_WALL_POUNCER"), Unit.NEUTRAL, new Position(33, 2));
        engine.spawn(DUMMY, id, new Position(38, 2));
        boolean dashedDown = false;
        for (int i = 0; i < 100 && !dashedDown; i++) {
            Position before = pouncer.getPosition();
            engine.tick();
            dashedDown = before.distanceTo(pouncer.getPosition()) > 1 && !onWall(pouncer);
        }
        assertTrue(dashedDown, "it dashed down off the wall: " + pouncer.getPosition());
    }

    private boolean onWall(Unit unit) {
        return keep.terrainAt(unit.getPosition()) == Terrain.RAMPART;
    }

    /** Joins a player as a roster commander in the start corner. */
    private Player join(String name, String commander) {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name, Roster.builtIn().get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        player.takeNotices();
        return player;
    }

    /** Joins a player as the shipped necromancer in the start corner, far from the wall, and returns its id. */
    private int joinId() {
        engine.setStartArea(1, 17, 2, 18);
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        engine.getPlayer(id).takeNotices();
        return id;
    }
}
