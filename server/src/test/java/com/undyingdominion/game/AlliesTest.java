package com.undyingdominion.game;

import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Obstacle;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    /** Stands still and never strikes, and falls in a few blows: something for an ally to fight. */
    private static final UnitType PREY = UnitType.register(UnitType.builder("ALLIES_TEST_PREY", "Straw Foe")
            .stats(40, 0, 0, 10, 4).senses(0, 4).stationary(true).build());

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

    // #7
    @Test
    void stancesBehaveAsDrawn() {
        Player vesper = join("Vesper", "NECROMANCER", 3, 3);
        Unit necromancer = engine.commanderOf(vesper);

        // FOLLOW: it closes to within 4 tiles of the nearest commander, and stops there.
        Unit follower = engine.spawn(knight, Unit.ALLY, new Position(12, 3), Unit.Stance.FOLLOW, null);
        pass(60);
        assertEquals(4, follower.getPosition().distanceTo(necromancer.getPosition()), "it closes to 4 tiles, no nearer");
        Position settled = follower.getPosition();
        pass(30);
        assertEquals(settled, follower.getPosition(), "within 4 it stays put");

        // It follows where the commander goes.
        engine.place(necromancer, new Position(3, 22));
        necromancer.orderIdle();
        pass(120);
        assertTrue(follower.getPosition().distanceTo(necromancer.getPosition()) <= 4, "it follows: " + follower.getPosition());

        // It fights an enemy near the leader, and not one far from it.
        Unit near = engine.spawn(PREY, Unit.NEUTRAL, new Position(follower.getPosition().x() + 1, follower.getPosition().y()));
        Unit far = engine.spawn(PREY, Unit.NEUTRAL, new Position(26, 26));
        pass(100);
        assertFalse(near.isAlive(), "the enemy beside the leader is slain");
        assertTrue(far.isAlive() && far.getHp() == PREY.maxHp, "one far from the leader is left alone");

        // The nearer of two commanders leads; with none alive it holds where it stands.
        Player maren = join("Maren", "ELEMENTALIST", 26, 3);
        engine.place(follower, new Position(20, 3));
        pass(60);
        assertTrue(follower.getPosition().distanceTo(engine.commanderOf(maren).getPosition()) <= 4, "it follows the nearer one");
        engine.commanderOf(maren).takeDamage(10_000, Unit.NEUTRAL);
        necromancer.takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        Position left = follower.getPosition();
        pass(40);
        assertEquals(left, follower.getPosition(), "with no leader alive it holds where it stands");

        // HOLD guards its post: it fights what comes within reach of it, then walks back.
        Unit holder = engine.spawn(knight, Unit.ALLY, new Position(15, 15), Unit.Stance.HOLD, null);
        Unit prey = engine.spawn(PREY, Unit.NEUTRAL, new Position(18, 15));
        pass(100);
        assertFalse(prey.isAlive(), "it fights within its aggro of its post");
        assertTrue(holder.getPosition().distanceTo(new Position(15, 15)) <= 1, "and returns to its post");

        // ROAM hunts as the wild do: anything in its aggro, from wherever it is.
        Unit roamer = engine.spawn(knight, Unit.ALLY, new Position(10, 26), Unit.Stance.ROAM, null);
        Unit quarry = engine.spawn(PREY, Unit.NEUTRAL, new Position(15, 26));
        pass(100);
        assertFalse(quarry.isAlive(), "the roamer hunts");
        assertTrue(roamer.isAlive());

        setUp();
        aFollowerFightsByItsLeadersTile();
        setUp();
        theLowestPlayerIdLeadsATie();
        setUp();
        aRoamerWanders();
        setUp();
        aSafeAllyStaysWhereItWasMadeSafe();
        setUp();
        withNoLeaderItHoldsAsAHolderDoes();
        engine = new GameEngine(new GameMap(30, 30, List.of(new Obstacle(10, 0, 10, 29, Terrain.RUINS))),
                GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true), new Random(7));
        aFollowerThatCantReachItsLeaderGuardsWhereItIs();
    }

    /** It fights what is within its aggro of the leader's tile, not of its own: a foe past the leader's reach is left. */
    private void aFollowerFightsByItsLeadersTile() {
        Player vesper = join("Vesper", "NECROMANCER", 3, 15);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(7, 15), Unit.Stance.FOLLOW, null);
        Unit beyond = engine.spawn(PREY, Unit.NEUTRAL, new Position(11, 15));  // 4 from the ally, 8 from the leader
        pass(60);
        assertEquals(PREY.maxHp, beyond.getHp(), "a foe within its own aggro but not the leader's is left alone");
        assertEquals(new Position(7, 15), ally.getPosition(), "and it stays by its leader");
        Unit beside = engine.spawn(PREY, Unit.NEUTRAL, new Position(5, 16));
        pass(60);
        assertFalse(beside.isAlive(), "a foe by the leader is slain");
        assertTrue(engine.commanderOf(vesper).isAlive());
    }

    /** Two commanders at one distance: the lower player id leads. */
    private void theLowestPlayerIdLeadsATie() {
        join("Vesper", "NECROMANCER", 3, 10);
        join("Maren", "ELEMENTALIST", 23, 10);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(13, 10), Unit.Stance.FOLLOW, null);
        pass(60);
        assertTrue(ally.getPosition().x() <= 7, "it follows player 1, the lower id: " + ally.getPosition());
    }

    /** ROAM is the wild's rule: with nothing to fight it wanders off where it stood. */
    private void aRoamerWanders() {
        join("Vesper", "NECROMANCER", 3, 3);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(20, 20), Unit.Stance.ROAM, null);
        boolean moved = false;
        for (int i = 0; i < 300 && !moved; i++) {
            engine.tick();
            moved = !ally.getPosition().equals(new Position(20, 20));
        }
        assertTrue(moved, "a roamer wanders");
    }

    /** Made SAFE beside a leader who then walks on, it stays on its own tile. */
    private void aSafeAllyStaysWhereItWasMadeSafe() {
        Player vesper = join("Vesper", "NECROMANCER", 3, 3);
        Unit necromancer = engine.commanderOf(vesper);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(7, 3), Unit.Stance.FOLLOW, null);
        pass(10);
        assertEquals(new Position(7, 3), ally.getPosition(), "4 tiles off, it follows from where it is");
        ally.setStance(Unit.Stance.SAFE);
        engine.place(necromancer, new Position(3, 25));
        pass(80);
        assertEquals(new Position(7, 3), ally.getPosition(), "a SAFE ally stays there");
    }

    /** No commander anywhere: a follower holds where it stands, as a holder does, and doesn't hunt from kill to kill. */
    private void withNoLeaderItHoldsAsAHolderDoes() {
        Unit follower = engine.spawn(knight, Unit.ALLY, new Position(2, 5), Unit.Stance.FOLLOW, null);
        Unit holder = engine.spawn(knight, Unit.ALLY, new Position(2, 20), Unit.Stance.HOLD, null);
        List<Unit> prey = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            prey.add(engine.spawn(PREY, Unit.NEUTRAL, new Position(2 + 4 * i, 5)));
            prey.add(engine.spawn(PREY, Unit.NEUTRAL, new Position(2 + 4 * i, 20)));
        }
        pass(400);
        long followerKills = prey.stream().filter(p -> p.getPosition().y() == 5 && !p.isAlive()).count();
        long holderKills = prey.stream().filter(p -> p.getPosition().y() == 20 && !p.isAlive()).count();
        assertEquals(1, holderKills, "a holder fights only what comes near its post");
        assertEquals(holderKills, followerKills, "a leaderless follower fights exactly as much");
        assertTrue(follower.getPosition().distanceTo(new Position(2, 5)) <= 1, "and stays where it stood: " + follower.getPosition());
        assertTrue(holder.isAlive());
    }

    /**
     * A follower walled off from its leader guards its own tile instead: it strikes back at what attacks it,
     * and while stuck it doesn't search for a way every few ticks.
     */
    private void aFollowerThatCantReachItsLeaderGuardsWhereItIs() {
        join("Vesper", "NECROMANCER", 3, 15);
        Unit ally = engine.spawn(knight, Unit.ALLY, new Position(16, 15), Unit.Stance.FOLLOW, null);
        pass(20);
        java.util.Set<Long> searches = new java.util.HashSet<>();
        for (int i = 0; i < 60; i++) {
            engine.tick();
            searches.add(ally.getPathComputedTick());
        }
        assertTrue(searches.size() <= 4, "stuck, it searches seldom: " + searches.size() + " times in 60 ticks");

        Unit biter = engine.spawn(gnawer, Unit.NEUTRAL, new Position(ally.getPosition().x() + 1, ally.getPosition().y()));
        boolean struck = false;
        for (int i = 0; i < 100 && !struck; i++) {
            engine.tick();
            struck = engine.getEvents().stream()
                    .anyMatch(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == ally.getId() && e.b() == biter.getId());
        }
        assertTrue(struck, "it strikes back at what attacks it");
    }

    // #8
    @Test
    void aWaitingAllyJoins() {
        Player vesper = join("Vesper", "NECROMANCER", 3, 3);
        Player maren = join("Maren", "ELEMENTALIST", 3, 27);
        Unit necromancer = engine.commanderOf(vesper);
        // A fallen commander beside it is no one to join.
        Player fallen = join("Corvin", "NECROMANCER", 13, 5);
        engine.commanderOf(fallen).takeDamage(10_000, Unit.NEUTRAL);
        engine.tick();
        Unit kestrel = engine.spawn(knight, Unit.ALLY, new Position(12, 3), Unit.Stance.WAIT, null);
        pass(20);
        assertEquals(Unit.Stance.WAIT, kestrel.getStance(), "a dead commander is no one to join");
        vesper.takeNotices();
        maren.takeNotices();

        engine.place(necromancer, new Position(8, 3));
        necromancer.orderIdle();
        pass(40);
        assertEquals(Unit.Stance.WAIT, kestrel.getStance(), "4 tiles off is not close enough");
        assertEquals(new Position(12, 3), kestrel.getPosition(), "a waiting ally holds");
        assertFalse(vesper.takeNotices().contains("Kestrel joins you."));

        engine.place(necromancer, new Position(9, 3));
        engine.tick();
        assertEquals(Unit.Stance.FOLLOW, kestrel.getStance(), "within 3 it joins");
        assertEquals(List.of("Kestrel joins you."), vesper.takeNotices());
        assertEquals(List.of("Kestrel joins you."), maren.takeNotices(), "every player hears it");

        // Then it follows within 4 tiles and fights what the necromancer fights.
        engine.place(necromancer, new Position(3, 20));
        pass(120);
        assertTrue(kestrel.getPosition().distanceTo(necromancer.getPosition()) <= 4, "it follows: " + kestrel.getPosition());
        Unit foe = engine.spawn(PREY, Unit.NEUTRAL, new Position(necromancer.getPosition().x() + 2, necromancer.getPosition().y()));
        pass(100);
        assertFalse(foe.isAlive(), "it fights beside the necromancer");
        assertTrue(vesper.takeNotices().stream().noneMatch(n -> n.endsWith("joins you.")), "it joins once");
    }

    // #9
    @Test
    void alliesUseTheirSkills() {
        join("Vesper", "NECROMANCER", 3, 3);
        Unit wren = engine.spawn(seer, Unit.ALLY, new Position(15, 15), Unit.Stance.HOLD, null);
        Unit grazed = engine.spawn(knight, Unit.ALLY, new Position(17, 15), Unit.Stance.HOLD, null);
        Unit wounded = engine.spawn(knight, Unit.ALLY, new Position(15, 18), Unit.Stance.HOLD, null);
        grazed.takeDamage(50, Unit.NEUTRAL);
        wounded.takeDamage(200, Unit.NEUTRAL);
        engine.spawn(PREY, Unit.NEUTRAL, new Position(15, 20));  // a fight in sight: a creature casts only in one

        engine.tick();

        GameEvent cast = engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.CAST).findFirst().orElseThrow();
        assertEquals(wren.getId(), cast.a(), "the healer casts");
        assertEquals("party-mend", cast.ability());
        assertEquals(wounded.getId(), cast.b(), "on the most wounded ally");
        assertEquals(knight.maxHp - 200 + 30, wounded.getHp());
    }

    // #10
    @Test
    void rivalsMarchOnTheirGoal() throws Exception {
        // The race: two rival teams in the south corners, and the lord they both want, who comes at second 10
        // with gnawers between him and the lances.
        Chapter chapter = party.chapters().get(1);
        assertEquals(List.of(new Campaign.Rival("The Grey Lances", "PARTY_LORD"), new Campaign.Rival("The Red Hounds", "PARTY_LORD")),
                chapter.rivals());
        engine = new GameEngine(party.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        ChapterRun run = new ChapterRun(chapter, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        UnitType lance = UnitType.valueOf("PARTY_LANCE");
        UnitType hound = UnitType.valueOf("PARTY_HOUND");
        UnitType lord = UnitType.valueOf("PARTY_LORD");
        List<Unit> lances = engine.getUnits().stream().filter(u -> u.getType() == lance).toList();
        List<Unit> hounds = engine.getUnits().stream().filter(u -> u.getType() == hound).toList();
        assertEquals(3, lances.size());
        for (Unit unit : lances) {
            assertEquals(Unit.rivalOwner(0), unit.getOwnerId());
            assertEquals(Unit.Stance.RIVAL, unit.getStance());
            assertEquals("PARTY_LORD", unit.getGoal(), "a rival marches on its team's goal");
        }
        assertEquals(Unit.rivalOwner(1), hounds.get(0).getOwnerId());
        Set<Integer> lanceIds = lances.stream().map(Unit::getId).collect(Collectors.toSet());
        Set<Integer> houndIds = hounds.stream().map(Unit::getId).collect(Collectors.toSet());
        Map<Integer, Position> started = new HashMap<>();
        for (Unit unit : engine.getUnits()) started.put(unit.getId(), unit.getPosition());

        // Before the lord exists, they roam.
        while (engine.getUnits().stream().noneMatch(u -> u.getType() == lord)) {
            run.update();
            engine.tick();
        }
        assertTrue(engine.getTick() >= 100, "the lord comes at second 10");
        assertTrue(lances.stream().anyMatch(u -> !u.getPosition().equals(started.get(u.getId())))
                        || hounds.stream().anyMatch(u -> !u.getPosition().equals(started.get(u.getId()))),
                "with no goal in the world they roam");
        Unit boss = engine.getUnits().stream().filter(u -> u.getType() == lord).findFirst().orElseThrow();
        Set<Integer> gnawers = engine.getUnits().stream().filter(u -> u.getType() == gnawer).map(Unit::getId)
                .collect(Collectors.toSet());
        assertEquals(2, gnawers.size(), "the lord's gnawers stand between the lances and him");

        // Then both teams march on it, cutting through the gnawers and fighting each other on the way.
        List<GameEvent> attacks = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            run.update();
            engine.tick();
            engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).forEach(attacks::add);
        }
        assertTrue(attacks.stream().anyMatch(e -> lanceIds.contains(e.a()) && gnawers.contains(e.b())),
                "the lances cut through the creatures in their way");
        assertTrue(attacks.stream().anyMatch(e -> lanceIds.contains(e.a()) && houndIds.contains(e.b())
                        || houndIds.contains(e.a()) && lanceIds.contains(e.b())),
                "the two teams fight each other");
        assertTrue(attacks.stream().anyMatch(e -> lanceIds.contains(e.a()) && e.b() == boss.getId()), "the lances reach the lord");
        assertTrue(attacks.stream().anyMatch(e -> houndIds.contains(e.a()) && e.b() == boss.getId()), "so do the hounds");

        setUp();
        theNearestGoalDrawsThemAndATieGoesToTheLowestId();
        setUp();
        aRivalStillFightsWhatIsInItsAggroFirst();
        setUp();
        itAimsOnATwentyTickBeat();
        engine = new GameEngine(new GameMap(30, 30, List.of(
                new Obstacle(13, 13, 17, 13, Terrain.ABYSS), new Obstacle(13, 17, 17, 17, Terrain.ABYSS),
                new Obstacle(13, 14, 13, 16, Terrain.ABYSS), new Obstacle(17, 14, 17, 16, Terrain.ABYSS))),
                GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true), new Random(7));
        aFoeItCannotReachDoesNotStopTheMarch();
    }

    /**
     * A foe it can see but has no way to (ringed by the rift) is let go, and the march goes on round it.
     * Only a rival lets go: the wild and the allies keep today's rule.
     */
    private void aFoeItCannotReachDoesNotStopTheMarch() {
        Unit lord = engine.spawn(UnitType.valueOf("PARTY_LORD"), Unit.NEUTRAL, new Position(2, 15));
        Unit islander = engine.spawn(PREY, Unit.NEUTRAL, new Position(15, 15));
        Unit beyond = engine.spawn(PREY, Unit.NEUTRAL, new Position(9, 14));  // past the ring, on its way
        Unit rival = engine.spawn(knight, Unit.rivalOwner(0), new Position(27, 15), Unit.Stance.RIVAL, "PARTY_LORD");
        boolean struck = false;
        for (int i = 0; i < 800 && !struck; i++) {
            engine.tick();
            struck = engine.getEvents().stream()
                    .anyMatch(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == rival.getId() && e.b() == lord.getId());
        }
        assertTrue(struck, "past the ringed foe, it reaches the lord: " + rival.getPosition());
        assertEquals(PREY.maxHp, islander.getHp(), "the foe on the island is out of its reach");
        assertTrue(beyond.getHp() < PREY.maxHp, "and past it the march fights again on the way");
    }

    /**
     * Ticks until the next unit spawned is one tick past its beat: its beat is {@code (tick + id) % 20 == 0}.
     * A post in the far corner takes an id first, so the next one is known.
     */
    private void alignToTheNextUnitsBeat() {
        Unit marker = engine.spawn(POST, Unit.ALLY, new Position(29, 29));
        int next = marker.getId() + 1;
        while ((engine.getTick() + next) % GameEngine.MARCH_TICKS != 1) engine.tick();
    }

    /**
     * An idle rival with its goal in the world waits for its beat, then attack-moves to the goal's tile. The
     * beat is staggered by id, so two rivals don't search on one tick.
     */
    private void itAimsOnATwentyTickBeat() {
        Unit lord = engine.spawn(UnitType.valueOf("PARTY_LORD"), Unit.NEUTRAL, new Position(25, 15));
        alignToTheNextUnitsBeat();
        Unit rival = engine.spawn(knight, Unit.rivalOwner(0), new Position(5, 15), Unit.Stance.RIVAL, "PARTY_LORD");
        Unit next = engine.spawn(knight, Unit.rivalOwner(0), new Position(5, 20), Unit.Stance.RIVAL, "PARTY_LORD");
        long[] aimed = {-1, -1};
        for (int i = 0; i < GameEngine.MARCH_TICKS - 2; i++) {
            engine.tick();
            if (aimed[1] < 0 && next.getOrder() == Unit.Order.ATTACK_MOVE) aimed[1] = engine.getTick();
        }
        assertEquals(Unit.Order.IDLE, rival.getOrder(), "between beats it waits");
        assertEquals(new Position(5, 15), rival.getPosition());
        for (int i = 0; i < 2; i++) {
            engine.tick();
            if (aimed[0] < 0 && rival.getOrder() == Unit.Order.ATTACK_MOVE) aimed[0] = engine.getTick();
            if (aimed[1] < 0 && next.getOrder() == Unit.Order.ATTACK_MOVE) aimed[1] = engine.getTick();
        }
        assertEquals(Unit.Order.ATTACK_MOVE, rival.getOrder(), "on the beat it attack-moves");
        assertEquals(aimed[0] - 1, aimed[1], "the next id's beat is a tick sooner: the beats are staggered");
        pass(GameEngine.MARCH_TICKS * 2);
        assertTrue(rival.getPosition().x() > 5, "toward the lord: " + rival.getPosition());
        assertTrue(lord.isAlive());
    }

    /** Two of the goal at one distance: the lower id. A nearer one: that one. Each well outside its aggro. */
    private void theNearestGoalDrawsThemAndATieGoesToTheLowestId() {
        UnitType lord = UnitType.valueOf("PARTY_LORD");
        Unit west = engine.spawn(lord, Unit.NEUTRAL, new Position(3, 15));
        Unit east = engine.spawn(lord, Unit.NEUTRAL, new Position(27, 15));
        Unit rival = engine.spawn(gnawer, Unit.rivalOwner(0), new Position(15, 15), Unit.Stance.RIVAL, "PARTY_LORD");
        pass(80);
        assertTrue(rival.getPosition().x() < 12, "a tie goes to the lower id, the west lord: " + rival.getPosition());
        assertTrue(west.isAlive() && east.isAlive());

        Unit near = engine.spawn(lord, Unit.NEUTRAL, new Position(27, 25));
        Unit other = engine.spawn(gnawer, Unit.rivalOwner(1), new Position(22, 25), Unit.Stance.RIVAL, "PARTY_LORD");
        pass(80);
        assertTrue(other.getPosition().x() > 23, "the nearest of the goal draws it: " + other.getPosition());
        assertTrue(near.isAlive());

        // With no goal named, a rival roams as the wild do.
        Unit aimless = engine.spawn(gnawer, Unit.rivalOwner(0), new Position(15, 5), Unit.Stance.RIVAL, null);
        boolean moved = false;
        for (int i = 0; i < 300 && !moved; i++) {
            engine.tick();
            moved = !aimless.getPosition().equals(new Position(15, 5));
        }
        assertTrue(moved, "a rival with no goal roams");
    }

    /** A foe in its aggro comes before the march, beat or no beat: the rival fights it at once, then marches on. */
    private void aRivalStillFightsWhatIsInItsAggroFirst() {
        UnitType lord = UnitType.valueOf("PARTY_LORD");
        engine.spawn(lord, Unit.NEUTRAL, new Position(27, 15));
        alignToTheNextUnitsBeat();
        Unit rival = engine.spawn(knight, Unit.rivalOwner(0), new Position(5, 15), Unit.Stance.RIVAL, "PARTY_LORD");
        Unit straw = engine.spawn(PREY, Unit.NEUTRAL, new Position(5, 17));  // behind it, in its aggro
        pass(GameEngine.MARCH_TICKS - 4);
        assertTrue(straw.getHp() < PREY.maxHp, "the foe in its aggro is fought before the next beat");
        pass(100);
        assertFalse(straw.isAlive(), "and slain");
        pass(200);
        assertTrue(rival.getPosition().x() > 20, "then it marches on: " + rival.getPosition());
    }

    // #11
    @Test
    void alliesReplayFromASeedAndASave() {
        List<String> first = march(5, -1);
        assertEquals(first, march(5, -1), "two runs from one seed act alike");
        assertTrue(first.stream().anyMatch(l -> l.contains("joins")), "the waiting ally joins in the run: " + first);
        assertTrue(first.stream().anyMatch(l -> l.startsWith("200:") && l.contains("RIVAL")), "the rivals are in the run");
        assertEquals(first, march(5, 150), "saved mid-run and resumed, the allies and rivals act alike");
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Allies of every stance and two rival teams among wandering wild creatures, the necromancer walking past
     * the waiting one at tick 100, and the rivals' goal arriving at 160, after the save; every tick, each
     * ally's and rival's tile and every blow and cast, as lines. At {@code saveAt}
     * (-1 for never) the world goes through a save and plays on from what it reads back.
     */
    private List<String> march(long seed, int saveAt) {
        Random random = new Random(seed);
        GameEngine world = new GameEngine(new GameMap(30, 30, List.of()),
                GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).corpses(true), random);
        world.setStartArea(2, 2, 2, 2);
        int id = world.allocatePlayerId();
        world.submit(new Command.Join(id, "Vesper"));
        world.tick();
        List<Integer> watched = new ArrayList<>();
        watched.add(world.spawn(knight, Unit.ALLY, new Position(8, 2), Unit.Stance.FOLLOW, null).getId());
        watched.add(world.spawn(knight, Unit.ALLY, new Position(20, 20), Unit.Stance.ROAM, null).getId());
        watched.add(world.spawn(knight, Unit.ALLY, new Position(10, 12), Unit.Stance.WAIT, null).getId());
        watched.add(world.spawn(seer, Unit.ALLY, new Position(6, 6), Unit.Stance.HOLD, null).getId());
        for (int i = 0; i < 4; i++) world.spawn(gnawer, Unit.NEUTRAL, new Position(14 + 3 * i, 8 + 4 * i));
        // Two rival teams, one marching on a goal that comes later (roaming till then), one with none.
        watched.add(world.spawn(knight, Unit.rivalOwner(0), new Position(26, 3), Unit.Stance.RIVAL, "PARTY_LORD").getId());
        watched.add(world.spawn(gnawer, Unit.rivalOwner(0), new Position(27, 4), Unit.Stance.RIVAL, "PARTY_LORD").getId());
        watched.add(world.spawn(gnawer, Unit.rivalOwner(1), new Position(3, 26), Unit.Stance.RIVAL, null).getId());
        List<String> lines = new ArrayList<>();
        for (int t = 0; t < 400; t++) {
            if (t == saveAt) world = CreatureMindTest.throughASave(world, random);
            if (t == 100) {
                Unit necromancer = world.commanderOf(world.getPlayer(id));
                world.submit(new Command.Move(id, List.of(necromancer.getId()), new Position(10, 14), false));
            }
            if (t == 160) world.spawn(UnitType.valueOf("PARTY_LORD"), Unit.NEUTRAL, new Position(15, 25));
            world.tick();
            for (int ally : watched) {
                Unit unit = world.getUnit(ally);
                lines.add(t + ":" + ally + (unit == null ? ":gone" : ":" + unit.getPosition() + ":" + unit.getStance()));
            }
            for (GameEvent e : world.getEvents()) {
                if (e.kind() == GameEvent.Kind.ATTACK || e.kind() == GameEvent.Kind.CAST) lines.add(t + ":" + e);
            }
            for (String notice : world.getPlayer(id).takeNotices()) lines.add(t + ":" + notice);
        }
        return lines;
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }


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
