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
