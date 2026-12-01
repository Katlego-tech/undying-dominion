package com.undyingdominion.game;

import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Damage elements, immunity, resistance and INTANGIBLE (docs/design/elements.md §3, §4, §10 #1–#11). The
 * creatures here are registered test types that stand still and never strike back, so every number is
 * the one hit under test.
 */
class ElementsTest {

    private static final UnitType FIRE_PROOF = UnitType.register(target("ELEMENTS_TEST_FIRE_PROOF", "Ember Mote")
            .immune(Element.FIRE).build());
    private static final UnitType FIRE_RESISTANT = UnitType.register(target("ELEMENTS_TEST_FIRE_RESISTANT", "Ash Mote")
            .resist(Element.FIRE).build());
    private static final UnitType HARD = UnitType.register(target("ELEMENTS_TEST_HARD", "Stone Mote")
            .resist(Element.PHYSICAL).build());
    private static final UnitType PLAIN = UnitType.register(target("ELEMENTS_TEST_PLAIN", "Clay Mote").build());

    private static final UnitType FIRE_STRIKER = UnitType.register(striker("ELEMENTS_TEST_FIRE_STRIKER", Element.FIRE, 0));
    private static final UnitType BLADE = UnitType.register(striker("ELEMENTS_TEST_BLADE", Element.PHYSICAL, 0));
    private static final UnitType FIRE_SPLASHER = UnitType.register(striker("ELEMENTS_TEST_FIRE_SPLASHER", Element.FIRE, 1));

    private GameEngine engine;
    private Player player;

    private static UnitType.Builder target(String name, String label) {
        return UnitType.builder(name, label).stats(200, 0, 0, 10, 4).senses(0, 4).stationary(true);
    }

    /** Strikes for 20 once every 10 s, so a test sees exactly one blow. */
    private static UnitType striker(String name, Element element, int splash) {
        return UnitType.builder(name, name).stats(100, 20, 1, 100, 4).senses(0, 4).element(element).splash(splash)
                .neutral(false).chasesWhenIdle(false).build();
    }

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(7));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vel"));
        engine.tick();
        player = engine.getPlayer(id);
        engine.place(engine.commanderOf(player), new Position(2, 2));
        engine.commanderOf(player).orderIdle();
        player.takeNotices();
    }

    @Test
    void anImmuneCreatureTakesNothingFromThatElement() {
        Unit mote = wild(FIRE_PROOF, 10, 10);
        strike(own(FIRE_STRIKER, 9, 10), mote);
        assertEquals(200, mote.getHp(), "a fire strike on a fire-immune creature");

        strike(own(BLADE, 11, 10), mote);
        assertEquals(180, mote.getHp(), "a physical strike lands in full");
    }

    @Test
    void aResistantCreatureTakesHalfRoundedDown() {
        Unit mote = wild(HARD, 10, 10);
        mote.takeDamage(15, Element.PHYSICAL, player.getId());
        assertEquals(193, mote.getHp(), "15 becomes 7");

        mote.takeDamage(15, Element.FIRE, player.getId());
        assertEquals(178, mote.getHp(), "it resists only physical");
    }

    @Test
    void anImmuneHitLeavesTheShieldWhole() {
        Unit mote = wild(FIRE_PROOF, 10, 10);
        mote.shield(50, engine.getTick() + 100);

        mote.takeDamage(30, Element.FIRE, player.getId());
        assertEquals(50, mote.getShield());
        assertEquals(200, mote.getHp());

        mote.takeDamage(30, Element.PHYSICAL, player.getId());
        assertEquals(20, mote.getShield(), "a physical hit wears it as before");
    }

    @Test
    void resistanceComesBeforeWardAndExposed() {
        Unit mote = wild(FIRE_RESISTANT, 10, 10);
        engine.applyStatus(mote, Status.WARD, 50, engine.getTick() + 100, mote);

        mote.takeDamage(40, Element.FIRE, player.getId());

        assertEquals(190, mote.getHp(), "40 fire, half resisted, then half warded");
    }

    @Test
    void exposedCannotOpenAnImmunity() {
        Unit mote = wild(FIRE_PROOF, 10, 10);
        engine.applyStatus(mote, Status.EXPOSED, 50, engine.getTick() + 100, null);

        mote.takeDamage(40, Element.FIRE, player.getId());
        assertEquals(200, mote.getHp());

        mote.takeDamage(40, Element.PHYSICAL, player.getId());
        assertEquals(140, mote.getHp(), "exposure still opens what isn't immune");
    }

    @Test
    void intangibleStopsOnlyPhysicalForItsTime() {
        Unit mote = wild(PLAIN, 10, 10);
        engine.applyStatus(mote, Status.INTANGIBLE, 0, engine.getTick() + 20, null);
        assertTrue(mote.has(Status.INTANGIBLE));
        assertEquals(0, mote.percentTaken(Element.PHYSICAL));
        assertEquals(100, mote.percentTaken(Element.FIRE));

        strike(own(BLADE, 9, 10), mote);
        assertEquals(200, mote.getHp(), "a blade passes through");
        mote.takeDamage(10, Element.FIRE, player.getId());
        assertEquals(190, mote.getHp(), "fire doesn't");

        pass(20);
        assertTrue(!mote.has(Status.INTANGIBLE), "it ends on its tick");
        mote.takeDamage(10, Element.PHYSICAL, player.getId());
        assertEquals(180, mote.getHp());
    }

    @Test
    void cleanseLeavesIntangible() {
        Unit mote = wild(PLAIN, 10, 10);
        engine.applyStatus(mote, Status.INTANGIBLE, 0, engine.getTick() + 50, null);
        engine.applyStatus(mote, Status.SLOW, 30, engine.getTick() + 50, null);
        assertTrue(!Status.INTANGIBLE.isControl());

        mote.cleanse();

        assertTrue(mote.has(Status.INTANGIBLE));
        assertTrue(!mote.has(Status.SLOW));
    }

    @Test
    void burningIsFireDamage() {
        Unit proof = wild(FIRE_PROOF, 10, 10);
        Unit plain = wild(PLAIN, 14, 10);
        Unit source = engine.commanderOf(player);
        engine.applyStatus(proof, Status.BURNING, 5, engine.getTick() + 100, source);
        engine.applyStatus(plain, Status.BURNING, 5, engine.getTick() + 100, source);

        pass(10);

        assertEquals(200, proof.getHp(), "a fire-immune creature doesn't burn");
        assertEquals(195, plain.getHp());
    }

    @Test
    void splashCarriesTheElementToEachNeighbour() {
        Unit struck = wild(PLAIN, 10, 10);
        Unit proof = wild(FIRE_PROOF, 11, 10);
        Unit resistant = wild(FIRE_RESISTANT, 10, 11);
        Unit hard = wild(HARD, 11, 11);

        strike(own(FIRE_SPLASHER, 9, 10), struck);

        assertEquals(180, struck.getHp());
        assertEquals(200, proof.getHp(), "immune to the fire splash");
        assertEquals(195, resistant.getHp(), "half of the half");
        assertEquals(190, hard.getHp(), "its resistance is to physical, not fire");
        assertTrue(player.takeNotices().stream().noneMatch(n -> n.contains("immune")),
                "a splash on an immune neighbour tells nobody");
    }

    @Test
    void corpseExplosionIsPhysical() {
        Unit intangible = wild(PLAIN, 9, 8);
        Unit proof = wild(FIRE_PROOF, 8, 9);
        Unit hard = wild(HARD, 7, 8);
        engine.applyStatus(intangible, Status.INTANGIBLE, 0, engine.getTick() + 100, null);
        player.restoreOssuary(List.of(UnitType.KNIGHT));
        int blast = engine.blastOf(player, UnitType.KNIGHT);

        engine.submit(new Command.Explode(player.getId(), null, 0, new Position(8, 8), List.of()));
        engine.tick();

        assertEquals(200, intangible.getHp(), "an intangible creature shrugs the blast off");
        assertEquals(200 - blast, proof.getHp(), "fire immunity doesn't help");
        assertEquals(200 - blast / 2, hard.getHp(), "a physical resister takes half");
    }

    @Test
    void theFirstImmuneHitIsToldOnce() {
        Unit mote = wild(FIRE_PROOF, 10, 10);
        Unit striker = own(FIRE_STRIKER, 9, 10);
        strike(striker, mote);
        assertEquals(List.of("Ember Mote is immune to fire damage."), immunityNotices());

        pass(100);
        strike(striker, mote);
        strike(own(FIRE_STRIKER, 10, 11), wild(FIRE_PROOF, 10, 12));
        assertEquals(List.of(), immunityNotices(), "never again for that type and element");

        Unit ghost = wild(PLAIN, 20, 20);
        engine.applyStatus(ghost, Status.INTANGIBLE, 0, engine.getTick() + 500, null);
        strike(own(BLADE, 19, 20), ghost);
        assertEquals(List.of("Clay Mote is immune to physical damage."), immunityNotices());
    }

    // ------------------------------------------------------------------ helpers

    private Unit wild(UnitType type, int x, int y) {
        return engine.spawn(type, Unit.NEUTRAL, new Position(x, y));
    }

    private Unit own(UnitType type, int x, int y) {
        Unit unit = engine.spawn(type, player.getId(), new Position(x, y));
        unit.orderIdle();
        return unit;
    }

    /** Orders one blow and waits for it to land; the striker's long cooldown keeps it to one. */
    private void strike(Unit attacker, Unit target) {
        engine.submit(new Command.Attack(player.getId(), List.of(attacker.getId()), target.getId()));
        for (int i = 0; i < 20; i++) {
            engine.tick();
            if (engine.getEvents().stream().anyMatch(e -> e.kind() == GameEvent.Kind.ATTACK && e.a() == attacker.getId())) {
                engine.submit(new Command.Stop(player.getId(), List.of(attacker.getId())));
                engine.tick();
                return;
            }
        }
        throw new AssertionError(attacker.getType() + " never struck");
    }

    private List<String> immunityNotices() {
        return player.takeNotices().stream().filter(n -> n.contains("is immune to")).toList();
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }
}
