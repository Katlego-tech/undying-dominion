package com.undyingdominion.story;

import com.undyingdominion.game.Unit;
import com.undyingdominion.story.Campaign.Spawn;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    private static JSONObject spawn(JSONObject chapter, int index) {
        return chapter.getJSONArray("spawns").getJSONObject(index);
    }

    /** Loads a copy of the party fixture with its chapter changed by {@code breakIt}, and expects the message. */
    private void assertRefused(String message, Consumer<JSONObject> breakIt) throws IOException, URISyntaxException {
        Path copy = Files.createTempDirectory(dir, "party");
        Files.createDirectories(copy.resolve("maps"));
        Files.copy(folder().resolve("maps/party.properties"), copy.resolve("maps/party.properties"));
        JSONObject json = new JSONObject(Files.readString(folder().resolve("campaign.json")));
        breakIt.accept(json.getJSONArray("chapters").getJSONObject(0));
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(copy));
        assertEquals(message, e.getMessage());
    }
}
