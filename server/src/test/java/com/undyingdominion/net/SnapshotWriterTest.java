package com.undyingdominion.net;

import com.undyingdominion.game.Command;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.StatusEffect;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.KitFixture;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Obstacle;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotWriterTest {

    /** A single walkable tile at [25,6] sealed inside a ring of ruins, so nothing outside can see into it. */
    private static final Position POCKET = new Position(25, 6);
    private static final GameMap MAP = new GameMap(30, 12, List.of(
            new Obstacle(24, 5, 26, 5, Terrain.RUINS),
            new Obstacle(24, 7, 26, 7, Terrain.RUINS),
            new Obstacle(24, 6, 24, 6, Terrain.RUINS),
            new Obstacle(26, 6, 26, 6, Terrain.RUINS)));

    @Test
    void aPlayerIsNeverToldAboutWhatIsUnderTheirFog() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Unit hidden = engine.spawn(UnitType.LICH, 2, POCKET);
        Player vesper = join(engine, "Vesper");
        join(engine, "Corvin");

        JSONObject state = new JSONObject(SnapshotWriter.state(engine, vesper, SnapshotWriter.scoreboard(engine)));

        JSONArray units = state.getJSONArray("units");
        boolean sawHidden = false;
        boolean sawOwnNecromancer = false;
        for (int i = 0; i < units.length(); i++) {
            JSONObject unit = units.getJSONObject(i);
            if (unit.getInt("id") == hidden.getId()) sawHidden = true;
            if (unit.getInt("id") == vesper.getNecromancerId()) sawOwnNecromancer = true;
        }
        assertFalse(sawHidden);
        assertTrue(sawOwnNecromancer);
        assertEquals((30 * 12 + 7) / 8, Base64.getDecoder().decode(state.getString("fog")).length);
    }

    @Test
    void noticesAreDeliveredOnce() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = join(engine, "Vesper");

        JSONObject first = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray()));
        JSONObject second = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray()));

        assertEquals(1, first.getJSONObject("you").getJSONArray("notices").length());
        assertEquals(0, second.getJSONObject("you").getJSONArray("notices").length());
    }

    @Test
    void youListsWhatTheNecromancerHasNotLearned() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper", KitFixture.necromancer()));
        engine.tick();
        Player vesper = engine.getPlayer(id);
        Player rook = join(engine, "Rook");

        JSONObject you = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray())).getJSONObject("you");
        assertEquals(List.of("LICH", KitFixture.SKILL), you.getJSONArray("locked").toList(), "roster order");
        assertEquals(List.of("SKELETON_MAGE", "bone-armor", "corpse-throw"), new JSONObject(SnapshotWriter.state(engine, rook, new JSONArray()))
                .getJSONObject("you").getJSONArray("locked").toList(), "the shipped necromancer locks only what Arc 2 teaches");

        engine.learn("LICH", true);
        engine.learn(KitFixture.SKILL, true);
        you = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray())).getJSONObject("you");
        assertEquals(List.of(), you.getJSONArray("locked").toList(), "[] once learned");
        assertTrue(you.getJSONArray("notices").toList().containsAll(List.of("You learned Lich.", "You learned Grave Shield.")));
    }

    @Test
    void unitTypesDescribeElements() throws Exception {
        Campaign.load(Path.of(SnapshotWriterTest.class.getResource("/campaigns/elements/campaign.json").toURI()).getParent());

        JSONObject types = SnapshotWriter.unitTypes();
        JSONObject sprite = types.getJSONObject("EMBER_SPRITE");
        assertEquals("FIRE", sprite.getString("element"));
        assertEquals(List.of("FIRE"), sprite.getJSONArray("immune").toList());
        assertEquals(List.of(), sprite.getJSONArray("resist").toList());
        assertEquals(List.of(), sprite.getJSONArray("variants").toList());
        assertEquals(-1, sprite.getInt("raiseCost"), "it leaves no corpse");
        assertEquals(List.of("PHYSICAL"), types.getJSONObject("TIDE_WARDEN").getJSONArray("resist").toList());

        JSONObject mage = types.getJSONObject("SKELETON_MAGE");
        assertEquals(List.of("SKELETON_MAGE_FIRE", "SKELETON_MAGE_LIGHTNING", "SKELETON_MAGE_ICE", "SKELETON_MAGE_WIND"),
                mage.getJSONArray("variants").toList());
        assertEquals(List.of("FIRE", "ICE", "LIGHTNING", "WIND"), mage.getJSONArray("resist").toList());
        assertEquals("ICE", types.getJSONObject("SKELETON_MAGE_ICE").getString("element"));

        JSONObject warrior = types.getJSONObject("SKELETON_WARRIOR");
        assertEquals("PHYSICAL", warrior.getString("element"));
        assertEquals(List.of(), warrior.getJSONArray("immune").toList());
        assertEquals(List.of(), warrior.getJSONArray("resist").toList());
    }

    @Test
    void intangibleIsShownToEveryone() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = join(engine, "Vesper");
        Player corvin = join(engine, "Corvin");
        Unit theirs = besides(engine, engine.getUnit(vesper.getNecromancerId()), corvin);
        theirs.apply(new StatusEffect(Status.INTANGIBLE, 0, engine.getTick() + 62, theirs.getId()));
        theirs.apply(new StatusEffect(Status.EMPOWERED, 150, engine.getTick() + 62, theirs.getId()));

        JSONObject seen = unitIn(new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray())), theirs.getId());

        JSONArray statuses = seen.getJSONArray("statuses");
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < statuses.length(); i++) ids.add(statuses.getJSONObject(i).getString("id"));
        assertEquals(List.of("intangible"), ids, "intangible is shown on an enemy; empowered stays hidden");
    }

    /** One of the other player's warriors, put next to this unit so it's in plain sight. */
    private static Unit besides(GameEngine engine, Unit unit, Player owner) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                Position at = unit.getPosition().offset(dx, dy);
                try {
                    return engine.spawn(UnitType.SKELETON_WARRIOR, owner.getId(), at);
                } catch (IllegalArgumentException taken) {
                    // try the next tile
                }
            }
        }
        throw new AssertionError("no room beside " + unit.getPosition());
    }

    private static JSONObject unitIn(JSONObject state, int id) {
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) {
            if (units.getJSONObject(i).getInt("id") == id) return units.getJSONObject(i);
        }
        throw new AssertionError("unit " + id + " not in the snapshot");
    }

    private static Player join(GameEngine engine, String name) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name));
        engine.tick();
        return engine.getPlayer(id);
    }
}
