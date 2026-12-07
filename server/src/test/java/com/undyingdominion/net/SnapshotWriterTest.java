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
        assertEquals(List.of("SKELETON_MAGE", "bone-armor", "corpse-throw", "slow-curse"), new JSONObject(SnapshotWriter.state(engine, rook, new JSONArray()))
                .getJSONObject("you").getJSONArray("locked").toList(), "the shipped necromancer locks only what Arc 2 teaches");

        engine.learn("LICH", true);
        engine.learn(KitFixture.SKILL, true);
        you = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray())).getJSONObject("you");
        assertEquals(List.of(), you.getJSONArray("locked").toList(), "[] once learned");
        assertTrue(you.getJSONArray("notices").toList().containsAll(List.of("You learned Lich.", "You learned Grave Shield.")));
    }

    @Test
    void youSaysHowFarAStoredCorpseCanBeThrown() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Player rook = join(engine, "Rook");

        JSONObject you = new JSONObject(SnapshotWriter.state(engine, rook, new JSONArray())).getJSONObject("you");
        assertEquals(GameRules.defaults().raiseRange(), you.getInt("throwRange"), "raise range while corpse-throw is locked");

        engine.learn("corpse-throw", false);
        you = new JSONObject(SnapshotWriter.state(engine, rook, new JSONArray())).getJSONObject("you");
        assertEquals(14, you.getInt("throwRange"), "Corpse Throw's range once learned");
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

    // #26 (structures-and-flight.md §6 Protocol)
    @Test
    void unitTypesDescribeMovementAndStructures() throws Exception {
        Campaign keep = Campaign.load(Path.of(SnapshotWriterTest.class.getResource("/campaigns/keep/campaign.json").toURI()).getParent());
        com.undyingdominion.game.Roster.builtIn();

        JSONObject types = SnapshotWriter.unitTypes();
        assertMoves(types, "SKY_WATCHER", "FLIES", "NONE", false);
        assertMoves(types, "KEEP_WALL_ARCHER", "CLIMBS", "NONE", false);
        assertMoves(types, "KEEP_GATE", "GROUND", "GATE", true);
        assertMoves(types, "KEEP_BRAMBLE", "GROUND", "BARRIER", false);
        assertMoves(types, "SKELETON_WARRIOR", "GROUND", "NONE", false);
        assertMoves(types, "DAWN_RIDER", "GROUND", "NONE", false);
        assertEquals("STRUCTURE", types.getJSONObject("KEEP_GATE").getString("look"), "a structure is drawn as one");
        assertEquals("DEMON", types.getJSONObject("SKY_WATCHER").getString("look"));

        JSONArray obstacles = SnapshotWriter.mapJson(keep.loadMap(keep.chapters().get(0))).getJSONArray("obstacles");
        boolean rampart = false;
        for (int i = 0; i < obstacles.length(); i++) {
            JSONObject o = obstacles.getJSONObject(i);
            if (o.getString("terrain").equals("RAMPART")) {
                rampart = true;
                assertEquals(List.of(32, 0, 33, 5), List.of(o.getInt("x1"), o.getInt("y1"), o.getInt("x2"), o.getInt("y2")));
            }
        }
        assertTrue(rampart, "the map sends its rampart: " + obstacles);
    }

    private static void assertMoves(JSONObject types, String name, String movement, String structure, boolean blocksSight) {
        JSONObject type = types.getJSONObject(name);
        assertEquals(movement, type.getString("movement"), name);
        assertEquals(structure, type.getString("structure"), name);
        assertEquals(blocksSight, type.getBoolean("blocksSight"), name);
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

    /**
     * allies.md §6 Protocol: an ally's units carry owner −1 and a rival team's −2 − team, and a DEATH's b
     * is the owner of the killing blow: an ally's −1, a rival's −2 − team, a player's id.
     */
    @Test
    void alliesRivalsAndTheirKillingBlowsAreSent() {
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = join(engine, "Vesper");
        Unit necromancer = engine.getUnit(vesper.getNecromancerId());
        Unit ally = near(engine, necromancer, UnitType.KNIGHT, Unit.ALLY, Unit.Stance.HOLD, null);
        Unit rival = near(engine, necromancer, UnitType.KNIGHT, Unit.rivalOwner(1), Unit.Stance.RIVAL, "LICH");
        Unit byAlly = near(engine, necromancer, UnitType.WOLF, Unit.NEUTRAL, null, null);
        Unit byRival = near(engine, necromancer, UnitType.WOLF, Unit.NEUTRAL, null, null);
        Unit byVesper = near(engine, necromancer, UnitType.WOLF, Unit.NEUTRAL, null, null);
        byAlly.takeDamage(10_000, Unit.ALLY);
        byRival.takeDamage(10_000, Unit.rivalOwner(1));
        byVesper.takeDamage(10_000, vesper.getId());
        engine.tick();

        JSONObject state = new JSONObject(SnapshotWriter.state(engine, vesper, new JSONArray()));
        assertEquals(-1, unitIn(state, ally.getId()).getInt("owner"));
        assertEquals(-3, unitIn(state, rival.getId()).getInt("owner"), "rival team 1");
        JSONArray events = state.getJSONArray("events");
        java.util.Map<Integer, Integer> blows = new java.util.HashMap<>();
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            if (e.getString("kind").equals("DEATH")) blows.put(e.getInt("a"), e.getInt("b"));
        }
        assertEquals(-1, blows.get(byAlly.getId()), "an ally's blow");
        assertEquals(-3, blows.get(byRival.getId()), "rival team 1's blow");
        assertEquals(vesper.getId(), blows.get(byVesper.getId()), "a player's blow");
    }

    /** A unit of this owner on the first free tile within two of {@code unit}, so it's in plain sight. */
    private static Unit near(GameEngine engine, Unit unit, UnitType type, int owner, Unit.Stance stance, String goal) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                Position at = unit.getPosition().offset(dx, dy);
                if (!engine.getMap().inBounds(at.x(), at.y()) || !engine.isFree(at)) continue;
                return engine.spawn(type, owner, at, stance, goal);
            }
        }
        throw new AssertionError("no room near " + unit.getPosition());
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

    @Test
    void creatureSkillsAreDescribed() throws Exception {
        Campaign.load(Path.of(SnapshotWriterTest.class.getResource("/campaigns/skills/campaign.json").toURI()).getParent());

        JSONObject types = SnapshotWriter.unitTypes();
        JSONObject tortoise = types.getJSONObject("SHELL_TORTOISE");
        assertTrue(tortoise.getBoolean("controlImmune"));
        JSONArray skills = tortoise.getJSONArray("skills");
        assertEquals(3, skills.length());
        assertEquals(new JSONObject().put("id", "shell").put("label", "Shell").put("target", "SELF").put("range", 0).put("radius", 0)
                .toMap(), skills.getJSONObject(0).toMap());
        assertEquals(new JSONObject().put("id", "tail-sweep").put("label", "Tail Sweep").put("target", "AROUND_SELF")
                .put("range", 0).put("radius", 2).toMap(), skills.getJSONObject(1).toMap());
        assertEquals(new JSONObject().put("id", "bite").put("label", "Bite").put("target", "ENEMY").put("range", 1).put("radius", 0)
                .toMap(), skills.getJSONObject(2).toMap(), "cooldowns and numbers stay on the server");
        assertEquals("LINE", types.getJSONObject("RIFT_EYE").getJSONArray("skills").getJSONObject(0).getString("target"));
        assertFalse(types.getJSONObject("MARSH_IMP").getBoolean("controlImmune"));
        assertEquals(0, types.getJSONObject("MARSH_IMP").getJSONArray("skills").length());
        assertFalse(types.getJSONObject("SKELETON_WARRIOR").getBoolean("controlImmune"));

        // Stunned and charmed show on anyone's units, to everyone who sees them.
        GameEngine engine = new GameEngine(MAP, GameRules.defaults().maxNeutrals(0), new Random(3));
        Player vesper = join(engine, "Vesper");
        Player corvin = join(engine, "Corvin");
        Position near = engine.getUnit(corvin.getNecromancerId()).getPosition();
        Unit stunned = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), near.offset(1, 0));
        Unit charmed = engine.spawn(UnitType.SKELETON_WARRIOR, vesper.getId(), near.offset(0, 1));
        long tick = engine.getTick();
        stunned.apply(new StatusEffect(Status.STUNNED, 0, tick + 30, corvin.getNecromancerId()));
        charmed.apply(new StatusEffect(Status.CHARMED, 0, tick + 60, corvin.getNecromancerId()));

        JSONArray units = new JSONObject(SnapshotWriter.state(engine, corvin, new JSONArray())).getJSONArray("units");
        List<String> seen = new java.util.ArrayList<>();
        for (int i = 0; i < units.length(); i++) {
            JSONObject u = units.getJSONObject(i);
            if (u.getInt("id") != stunned.getId() && u.getInt("id") != charmed.getId()) continue;
            for (Object st : u.getJSONArray("statuses")) seen.add(((JSONObject) st).getString("id"));
        }
        assertEquals(List.of("stunned", "charmed"), seen);
    }

    private static Player join(GameEngine engine, String name) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name));
        engine.tick();
        return engine.getPlayer(id);
    }
}
