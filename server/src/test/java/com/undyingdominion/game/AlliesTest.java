package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docs/design/allies.md §10: allies are one side, {@code ALLY}, friendly to every player and hostile to
 * everyone else; never commanded, never credited, and gone for good when they fall. Built on the party
 * fixture (a knight that follows, a seer that waits, two wild gnawers) and on an open field for the cases
 * that need units put exactly.
 */
class AlliesTest {

    /** Stands still and never strikes, so only what a case does to it changes its life. */
    private static final UnitType POST = UnitType.register(UnitType.builder("ALLIES_TEST_POST", "Training Post")
            .stats(500, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

    private static Campaign party;
    private static UnitType knight;
    private static UnitType seer;
    private static UnitType gnawer;

    private final Roster roster = Roster.builtIn();
    private GameEngine engine;

    @BeforeAll
    static void load() throws Exception {
        Path folder = Path.of(AlliesTest.class.getResource("/campaigns/party/campaign.json").toURI()).getParent();
        party = Campaign.load(folder);
        knight = UnitType.valueOf("PARTY_KNIGHT");
        seer = UnitType.valueOf("PARTY_SEER");
        gnawer = UnitType.valueOf("PARTY_GNAWER");
    }

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(true);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(7));
    }

    // #1
    @Test
    void alliesAndPlayersAreFriends() throws Exception {
        Sides sides = new Sides();
        assertEquals(-1, Unit.ALLY);
        assertEquals(-2, Unit.rivalOwner(0));
        assertEquals(-3, Unit.rivalOwner(1));
        assertTrue(sides.friendly(Unit.ALLY, 1) && sides.friendly(2, Unit.ALLY), "the allies are every player's friends");
        assertTrue(sides.friendly(Unit.ALLY, Unit.ALLY), "and one side");
        assertFalse(sides.friendly(Unit.ALLY, Unit.NEUTRAL), "the wild are their enemies");
        assertFalse(sides.friendly(Unit.ALLY, Unit.rivalOwner(0)), "and so are the rivals");
        assertFalse(sides.friendly(1, 2), "two players stay enemies, both friends of the allies");
        assertFalse(sides.friendly(Unit.rivalOwner(0), Unit.rivalOwner(1)), "two rival teams are enemies");

        // The party fixture: the necromancer rises in the corner, the knight beside it, the gnawers come.
        Chapter chapter = party.chapters().get(0);
        engine = new GameEngine(party.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(chapter, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        Player vesper = engine.getPlayer(id);
        Unit kestrel = only(knight);
        Unit wren = only(seer);
        assertEquals(Unit.ALLY, kestrel.getOwnerId());
        assertEquals(Unit.Stance.FOLLOW, kestrel.getStance(), "an ally with no stance follows");
        assertEquals(Unit.Stance.WAIT, wren.getStance());
        Unit rival = engine.spawn(UnitType.KNIGHT, Unit.rivalOwner(0), new Position(24, 15), Unit.Stance.RIVAL, null);
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, id, new Position(4, 4));
        Set<Integer> gnawers = engine.getUnits().stream().filter(u -> u.getType() == gnawer).map(Unit::getId)
                .collect(Collectors.toSet());
        assertEquals(2, gnawers.size());

        // A player's attack on an ally is a move to it, as one on your own unit is.
        engine.submit(new Command.Attack(id, List.of(warrior.getId()), kestrel.getId()));
        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).forEach(attacks::add);
        }
        Set<Integer> players = Set.of(warrior.getId(), vesper.getNecromancerId());
        Set<Integer> allies = Set.of(kestrel.getId(), wren.getId());
        assertTrue(attacks.stream().anyMatch(e -> e.a() == kestrel.getId() && gnawers.contains(e.b())),
                "the knight fights the wild beside the necromancer");
        assertTrue(attacks.stream().anyMatch(e -> gnawers.contains(e.a()) && allies.contains(e.b())),
                "and the wild strike the allies");
        assertTrue(attacks.stream().anyMatch(e -> e.a() == rival.getId() && e.b() == wren.getId()), "so do the rivals");
        assertTrue(attacks.stream().noneMatch(e -> allies.contains(e.a()) && players.contains(e.b())
                        || players.contains(e.a()) && allies.contains(e.b())),
                "allies and players never strike each other");

        // A trigger's buff reaches the players' units and the allies, and nothing else.
        engine.buffFriends(Status.MIGHT, 30, 100);
        assertEquals(30, engine.commanderOf(vesper).magnitude(Status.MIGHT));
        assertEquals(30, warrior.magnitude(Status.MIGHT));
        assertEquals(30, kestrel.magnitude(Status.MIGHT), "the allies are buffed");
        assertFalse(rival.isAlive() && rival.has(Status.MIGHT), "a rival isn't");
        Unit wild = engine.spawn(gnawer, Unit.NEUTRAL, new Position(28, 1));
        engine.buffFriends(Status.MIGHT, 30, 100);
        assertFalse(wild.has(Status.MIGHT), "nor is the wild");
    }

    // #2
    @Test
    void areaDamageSparesAllies() {
        Player vesper = join("Vesper", "NECROMANCER", 5, 5);
        Unit ally = engine.spawn(POST, Unit.ALLY, new Position(9, 5));
        Unit foe = engine.spawn(POST, Unit.NEUTRAL, new Position(9, 6));
        vesper.setSoul(500);

        // Burst: every enemy round the corpse, and not the ally beside it.
        explode(vesper, corpseAt(new Position(8, 5)), List.of());
        assertTrue(foe.getHp() < POST.maxHp, "the burst landed");
        assertEquals(POST.maxHp, ally.getHp(), "Burst spares the ally");

        // Directed: an ally can't be marked.
        vesper.addXp(Player.xpAtLevel(engine.getRules().explodeTargetLevel()));
        assertEquals(GameEngine.ExplodeStage.DIRECTED, engine.explodeStage(vesper));
        Corpse corpse = corpseAt(new Position(8, 5));
        vesper.takeNotices();
        explode(vesper, corpse, List.of(ally.getId()));
        assertEquals(List.of("That target is gone."), vesper.takeNotices(), "an ally is no target");
        assertEquals(POST.maxHp, ally.getHp());

        // Split: a mark on the ally is skipped, the enemy takes the blast.
        vesper.addXp(Player.xpAtLevel(engine.getRules().explodeSplitLevel()));
        assertEquals(GameEngine.ExplodeStage.SPLIT, engine.explodeStage(vesper));
        int foeHp = foe.getHp();
        explode(vesper, corpse, List.of(ally.getId(), foe.getId()));
        assertTrue(foe.getHp() < foeHp, "the marked enemy is struck");
        assertEquals(POST.maxHp, ally.getHp(), "the marked ally is spared");

        // An area ability: a Fireball on both spares the ally.
        Player maren = join("Maren", "ELEMENTALIST", 5, 8);
        foeHp = foe.getHp();
        engine.submit(new Command.Cast(maren.getId(), "fireball", null, new Position(9, 5)));
        engine.tick();
        assertTrue(foe.getHp() < foeHp, "the fireball landed");
        assertEquals(POST.maxHp, ally.getHp(), "and spared the ally");

        // A player's trap never springs on an ally.
        Unit warden = engine.spawn(UnitType.GRAVE_WARDEN, vesper.getId(), new Position(15, 15));
        engine.submit(new Command.SetTrap(vesper.getId(), List.of(warden.getId())));
        for (int i = 0; i < engine.getRules().trapSetTicks() + 2; i++) engine.tick();
        assertEquals(1, engine.getTraps().size());
        Position trapAt = engine.getTraps().iterator().next().position();
        Unit walker = engine.spawn(seer, Unit.ALLY, new Position(20, 20));
        engine.place(walker, trapAt);
        assertEquals(seer.maxHp, walker.getHp(), "an ally walks over the trap unharmed");
        assertEquals(1, engine.getTraps().size(), "and it stays laid");
    }

    // #3
    @Test
    void alliesTakeNoOrders() {
        Player vesper = join("Vesper", "NECROMANCER", 5, 5);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(8, 8), Unit.Stance.HOLD, null);
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(25, 25));
        Position post = ally.getPosition();
        int id = vesper.getId();

        engine.submit(new Command.Move(id, List.of(ally.getId()), new Position(15, 8), false));
        engine.submit(new Command.Attack(id, List.of(ally.getId()), wolf.getId()));
        engine.submit(new Command.Stop(id, List.of(ally.getId())));
        engine.submit(new Command.Dismiss(id, List.of(ally.getId())));
        for (int i = 0; i < 20; i++) engine.tick();

        assertTrue(ally.isAlive(), "a dismissal is ignored");
        assertEquals(Unit.Order.IDLE, ally.getOrder(), "move and attack are ignored");
        assertNull(ally.getTargetId());
        assertEquals(post, ally.getPosition(), "it never left its post");
        assertEquals(Unit.Stance.HOLD, ally.getStance(), "and nothing a player sends moves a stance");
        assertEquals(0, engine.legionSizeOf(vesper), "an ally is not in the legion");
    }

    // #4
    @Test
    void playersShareAlliesSight() {
        Player vesper = join("Vesper", "NECROMANCER", 2, 2);
        Player maren = join("Maren", "ELEMENTALIST", 2, 27);
        Position far = new Position(25, 25);
        assertFalse(engine.sightOf(vesper).sees(far), "nothing of Vesper's sees the far corner");

        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(26, 26));
        Unit wild = engine.spawn(gnawer, Unit.NEUTRAL, new Position(26, 2));
        assertTrue(engine.sightOf(vesper).sees(far), "an ally's eyes are every player's");
        assertTrue(engine.sightOf(maren).sees(far), "both players'");
        assertTrue(engine.sightOf(vesper).shows(ally), "and the ally is always shown");
        assertFalse(engine.sightOf(vesper).sees(new Position(25, 2)), "a wild creature is no eye");
        assertTrue(wild.isAlive());
    }

    // #5
    @Test
    void alliesKillsAreNotCredited() {
        Player vesper = join("Vesper", "NECROMANCER", 2, 2);
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(20, 20));
        int soul = vesper.getSoul();
        int xp = vesper.getXp();

        wolf.takeDamage(10_000, Unit.ALLY);
        engine.tick();

        assertFalse(wolf.isAlive());
        assertEquals(soul, vesper.getSoul(), "no soul for an ally's kill");
        assertEquals(xp, vesper.getXp(), "no xp");
        assertEquals(0, vesper.getKills(), "no kill");
        assertEquals(Unit.ALLY, deathOf(wolf).b(), "DEATH names the allies as the killer");
        assertEquals(1, engine.getCorpses().size(), "a wild creature leaves its corpse, whoever killed it");

        Unit rivalSlain = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(22, 20));
        rivalSlain.takeDamage(10_000, Unit.rivalOwner(1));
        engine.tick();
        assertEquals(Unit.rivalOwner(1), deathOf(rivalSlain).b(), "and a rival team's blow names the team");
        assertEquals(0, vesper.getKills());

        Unit slain = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(24, 20));
        slain.takeDamage(10_000, vesper.getId());
        engine.tick();
        assertEquals(vesper.getId(), deathOf(slain).b(), "a player's blow is the player's");
        assertEquals(1, vesper.getKills());
    }

    // #6
    @Test
    void anAllysDeathIsFinal() throws Exception {
        Player vesper = join("Vesper", "NECROMANCER", 2, 2);
        Player maren = join("Maren", "ELEMENTALIST", 2, 27);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(20, 20));
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(22, 20));

        ally.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();

        assertNull(engine.getUnit(ally.getId()), "the ally is gone");
        assertTrue(engine.getCorpses().isEmpty(), "and leaves no corpse to raise");
        assertTrue(vesper.takeNotices().contains("Kestrel has fallen."), "every player hears it");
        assertTrue(maren.takeNotices().contains("Kestrel has fallen."));
        assertEquals(Unit.NEUTRAL, deathOf(ally).b());

        for (int i = 0; i < 100; i++) engine.tick();
        assertTrue(engine.getUnits().stream().noneMatch(u -> u.getOwnerId() == Unit.ALLY), "an ally doesn't come back");
        assertTrue(wolf.isAlive());

        // An ally of a commander's type is an ally all the same: final, and heard.
        Unit captain = engine.spawn(UnitType.NECROMANCER, Unit.ALLY, new Position(25, 25));
        captain.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        assertTrue(vesper.takeNotices().contains(UnitType.NECROMANCER.label + " has fallen."), "a commander-type ally is heard");
        assertTrue(engine.getCorpses().isEmpty());

        // In a chapter, an ally's death is no kill, and the chapter is won with allies standing.
        Chapter chapter = party.chapters().get(0);
        engine = new GameEngine(party.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chapter, engine, new Random(2));
        engine.submit(new Command.Join(engine.allocatePlayerId(), "Vesper"));
        engine.tick();
        only(seer).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        run.update();
        assertEquals(0, run.kills(), "an ally's death is not a kill");
        for (Unit unit : engine.getUnits()) {
            if (unit.getType() == gnawer) unit.takeDamage(10_000, Unit.ALLY);
        }
        for (int i = 0; i < 20 && run.update() == ChapterRun.Outcome.PLAYING; i++) engine.tick();
        assertEquals(2, run.kills(), "the gnawers count, whoever slew them");
        assertEquals(ChapterRun.Outcome.WON, run.outcome(), "the field is clear with the knight still standing");
        assertTrue(only(knight).isAlive());
    }

    // ------------------------------------------------------------------ helpers

    private Unit only(UnitType type) {
        List<Unit> found = engine.getUnits().stream().filter(u -> u.getType() == type).toList();
        assertEquals(1, found.size(), "one " + type.label);
        return found.get(0);
    }

    /** Kills a wolf on the tile, so its corpse lies there, and returns the corpse. */
    private Corpse corpseAt(Position at) {
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, at);
        wolf.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        return engine.getCorpses().stream().filter(c -> c.position().equals(at)).findFirst().orElseThrow();
    }

    private void explode(Player player, Corpse corpse, List<Integer> targets) {
        engine.submit(new Command.Explode(player.getId(), corpse.id(), null, null, targets, null));
        engine.tick();
    }

    private GameEvent deathOf(Unit unit) {
        return engine.getEvents().stream()
                .filter(e -> e.kind() == GameEvent.Kind.DEATH && e.a() == unit.getId()).findFirst().orElseThrow();
    }

    /** Joins a player as a roster commander, put at (x, y) and left idle there. */
    private Player join(String name, String commander, int x, int y) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name, roster.get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        Unit unit = engine.commanderOf(player);
        Position at = new Position(x, y);
        Unit there = engine.getUnits().stream().filter(u -> u.getPosition().equals(at) && u != unit).findFirst().orElse(null);
        if (there != null) engine.place(there, new Position(29, 29 - id));
        engine.place(unit, at);
        unit.orderIdle();
        player.takeNotices();
        return player;
    }
}
