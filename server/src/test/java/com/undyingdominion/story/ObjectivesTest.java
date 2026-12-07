package com.undyingdominion.story;

import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Unit;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.story.Campaign.Spawn;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** docs/design/allies.md §10, the story half: a chapter's sides and objectives, on the party fixture. */
class ObjectivesTest {

    @TempDir
    Path dir;

    // #19
    @Test
    void badPartiesAreRefusedWhenLoading() throws Exception {
        // The fixture as written: sides and stances read as drawn, FOLLOW for an ally that names none.
        List<Spawn> spawns = Campaign.load(folder()).chapters().get(0).spawns();
        assertEquals(Spawn.Side.ALLY, spawns.get(0).side());
        assertEquals(Unit.Stance.FOLLOW, spawns.get(0).stance());
        assertEquals(Unit.Stance.WAIT, spawns.get(1).stance());
        assertEquals(Spawn.Side.WILD, spawns.get(2).side(), "a spawn that says nothing is wild");
        assertEquals(null, spawns.get(2).stance());

        // A rival spawn names its team; it is placed on that team's side, in the rival stance, marching on
        // its team's goal. A rival with no goal named has none.
        assertEquals(List.of(), Campaign.load(folder()).chapters().get(0).rivals(), "no rivals when unsaid");
        Campaign rivals = loadChanged(c -> c.put("rivals", twoTeams()).getJSONArray("spawns").put(new JSONObject()
                .put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("team", 1)
                .put("at", new JSONArray().put(new JSONArray().put(20).put(5)))));
        Chapter chapter = rivals.chapters().get(0);
        assertEquals(List.of(new Campaign.Rival("The Grey Lances", "PARTY_LORD"), new Campaign.Rival("The Red Hounds", null)),
                chapter.rivals());
        Spawn rival = chapter.spawns().get(3);
        assertEquals(Spawn.Side.RIVAL, rival.side());
        assertEquals(1, rival.team());
        assertEquals(null, rival.stance());
        assertEquals(0, spawns.get(0).team(), "team is 0 when unsaid");
        GameEngine engine = new GameEngine(rivals.loadMap(chapter), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(chapter, engine, new Random(2));
        Unit placed = engine.getUnits().stream().filter(u -> u.getPosition().equals(new Position(20, 5))).findFirst().orElseThrow();
        assertEquals(Unit.rivalOwner(1), placed.getOwnerId());
        assertEquals(Unit.Stance.RIVAL, placed.getStance());
        assertEquals(null, placed.getGoal(), "team 1 names no goal");
        Campaign first = loadChanged(c -> c.put("rivals", twoTeams()).getJSONArray("spawns").put(new JSONObject()
                .put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("at", new JSONArray().put(new JSONArray().put(20).put(5)))));
        engine = new GameEngine(first.loadMap(first.chapters().get(0)), GameRules.defaults().maxNeutrals(0), new Random(2));
        new ChapterRun(first.chapters().get(0), engine, new Random(2));
        placed = engine.getUnits().stream().filter(u -> u.getPosition().equals(new Position(20, 5))).findFirst().orElseThrow();
        assertEquals(Unit.rivalOwner(0), placed.getOwnerId(), "team 0 when unsaid");
        assertEquals("PARTY_LORD", placed.getGoal(), "team 0 marches on the lord");

        // A rival's team must be one of the chapter's rivals: none past the end, none negative, none at all
        // when the chapter has no rivals.
        assertRefused("party: spawn 2: no rival team 2", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", 2));
        assertRefused("party: spawn 2: no rival team -1", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", -1));
        assertRefused("party: spawn 2: no rival team -2", c -> spawn(c.put("rivals", twoTeams()), 2).put("side", "RIVAL").put("team", -2));
        assertRefused("party: spawn 2: no rival team 0", c -> spawn(c, 2).put("side", "RIVAL"));
        assertRefused("No unit type PARTY_NOBODY", c -> c.put("rivals", new JSONArray()
                .put(new JSONObject().put("label", "The Lost").put("goal", "PARTY_NOBODY"))));
        assertRefused("party: trigger 0: spawn 0: no rival team 5", c -> c.put("rivals", twoTeams()).put("triggers", new JSONArray()
                .put(new JSONObject().put("when", "AT_SECOND").put("seconds", 5).put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_GNAWER").put("side", "RIVAL").put("team", 5)
                                .put("at", new JSONArray().put(new JSONArray().put(9).put(9))))))));

        assertRefused("party: spawn 0: no side FRIEND", c -> spawn(c, 0).put("side", "FRIEND"));
        assertRefused("party: spawn 1: no stance GUARD", c -> spawn(c, 1).put("stance", "GUARD"));
        assertRefused("party: spawn 1: no stance SAFE", c -> spawn(c, 1).put("stance", "SAFE"));
        assertRefused("party: spawn 2: stance WAIT is for allies", c -> spawn(c, 2).put("stance", "WAIT"));
        assertRefused("party: spawn 2: stance FOLLOW is for allies",
                c -> spawn(c, 2).put("side", "RIVAL").put("stance", "FOLLOW"));
        assertRefused("party: trigger 0: spawn 0: stance HOLD is for allies", c -> c.put("triggers", new JSONArray()
                .put(new JSONObject().put("when", "AT_SECOND").put("seconds", 5).put("spawns", new JSONArray()
                        .put(new JSONObject().put("unit", "PARTY_GNAWER").put("stance", "HOLD")
                                .put("at", new JSONArray().put(new JSONArray().put(9).put(9))))))));
    }

    // ------------------------------------------------------------------ helpers

    static Path folder() throws URISyntaxException {
        return Path.of(ObjectivesTest.class.getResource("/campaigns/party/campaign.json").toURI()).getParent();
    }

    /** Two rival teams: the lances, who want the lord, and the hounds, who name no goal. */
    private static JSONArray twoTeams() {
        return new JSONArray().put(new JSONObject().put("label", "The Grey Lances").put("goal", "PARTY_LORD"))
                .put(new JSONObject().put("label", "The Red Hounds"));
    }

    private static JSONObject spawn(JSONObject chapter, int index) {
        return chapter.getJSONArray("spawns").getJSONObject(index);
    }

    /** Loads a copy of the party fixture with its chapter changed by {@code breakIt}, and expects the message. */
    private void assertRefused(String message, Consumer<JSONObject> breakIt) throws IOException, URISyntaxException {
        Path copy = changedCopy(breakIt);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(copy));
        assertEquals(message, e.getMessage());
    }

    /** Loads a copy of the party fixture with its chapter changed by {@code change}. */
    private Campaign loadChanged(Consumer<JSONObject> change) throws IOException, URISyntaxException {
        return Campaign.load(changedCopy(change));
    }

    private Path changedCopy(Consumer<JSONObject> change) throws IOException, URISyntaxException {
        Path copy = Files.createTempDirectory(dir, "party");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(folder().resolve("maps/party.properties"), copy.resolve("maps/party.properties"));
        JSONObject json = new JSONObject(Files.readString(folder().resolve("campaign.json")));
        change.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        return copy;
    }
}
