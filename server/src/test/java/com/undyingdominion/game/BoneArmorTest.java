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
 * Bone Armor (docs/design/elements.md §4 "Casting Bone Armor", §6 roster.json, §10 #19–#20): the shipped
 * necromancer's shield skill, cast through the ordinary cast flow once a chapter teaches it.
 */
class BoneArmorTest {

    private GameEngine engine;
    private Player vesper;

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(7));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper"));
        engine.tick();
        vesper = engine.getPlayer(id);
        engine.place(necromancer(), new Position(5, 5));
        necromancer().orderIdle();
        vesper.takeNotices();
    }

    @Test
    void theKitCarriesBoneArmorAsDrawn() {
        Ability armor = Roster.builtIn().necromancer().ability("bone-armor");
        assertEquals("Bone Armor", armor.label());
        assertEquals(Ability.Slot.UTILITY, armor.slot());
        assertEquals(Ability.Target.SELF, armor.target());
        assertEquals(25, armor.cost());
        assertEquals(300, armor.cooldownTicks());
        assertEquals(List.of(new Effect.Shield(80, 120, null)), armor.effects());
        assertTrue(Roster.builtIn().necromancer().locked().contains("bone-armor"));
    }

    @Test
    void boneArmorShieldsTheNecromancer() {
        engine.learn("bone-armor", false);
        int hp = necromancer().getHp();

        cast();

        assertEquals(80, necromancer().getShield());
        assertEquals(75, vesper.getSoul(), "25 soul");
        assertEquals(299, vesper.cooldownLeft("bone-armor", engine.getTick()), "30 s from the cast, a tick ago");
        assertEquals(1, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.CAST).count(), "the client flashes it");

        necromancer().takeDamage(30, Element.PHYSICAL, Unit.NEUTRAL);
        assertEquals(50, necromancer().getShield(), "it soaks the blow");
        assertEquals(hp, necromancer().getHp());

        pass(118);
        assertEquals(50, necromancer().getShield(), "still up just before 12 s");
        pass(2);
        assertEquals(0, necromancer().getShield(), "gone after 12 s");
    }

    @Test
    void boneArmorIsRefusedAsEveryCastIs() {
        cast();
        assertTrue(vesper.takeNotices().contains("Bone Armor is not learned yet."));
        assertEquals(100, vesper.getSoul());
        assertEquals(0, necromancer().getShield());

        engine.learn("bone-armor", false);
        cast();
        assertEquals(75, vesper.getSoul());
        necromancer().takeDamage(80, Element.PHYSICAL, Unit.NEUTRAL);

        cast();
        assertTrue(vesper.takeNotices().contains("Bone Armor is ready in 30s."));
        assertEquals(75, vesper.getSoul(), "on cooldown it spends nothing");
        assertEquals(0, necromancer().getShield());

        pass(300);
        vesper.setSoul(10);
        cast();
        assertTrue(vesper.takeNotices().contains("Not enough Soul for Bone Armor."));
        assertEquals(10, vesper.getSoul());
        assertEquals(0, vesper.cooldownLeft("bone-armor", engine.getTick()), "no cooldown started");

        vesper.setSoul(100);
        engine.applyStatus(necromancer(), Status.SILENCED, 0, engine.getTick() + 30, null);
        cast();
        assertTrue(vesper.takeNotices().contains("You are silenced."));
        assertEquals(100, vesper.getSoul());
        assertEquals(0, necromancer().getShield());
    }

    private Unit necromancer() {
        return engine.commanderOf(vesper);
    }

    private void cast() {
        engine.submit(new Command.Cast(vesper.getId(), "bone-armor", null, null));
        engine.tick();
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }
}
