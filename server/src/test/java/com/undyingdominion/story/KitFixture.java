package com.undyingdominion.story;

import com.undyingdominion.game.Commander;
import com.undyingdominion.game.Roster;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * The {@code campaigns/kit} fixture (docs/design/chapter-start.md §10): a level floor in chapter 1, a
 * start unlock and a trigger unlock in chapter 2, and a lower level in chapter 3 that inherits the higher.
 * Played with a necromancer whose kit locks the Lich and a test skill, Grave Shield, which the built-in
 * roster doesn't lock.
 */
public final class KitFixture {

    public static final String SKILL = "grave-shield";

    private KitFixture() {}

    public static Path folder() {
        try {
            return Path.of(KitFixture.class.getResource("/campaigns/kit/campaign.json").toURI()).getParent();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Campaign campaign() throws IOException {
        return Campaign.load(folder(), roster());
    }

    /** The built-in roster's necromancer, with Grave Shield added and the Lich and Grave Shield locked. */
    public static Roster roster() {
        JSONObject necromancer = builtInNecromancer();
        necromancer.getJSONArray("abilities").put(new JSONObject()
                .put("id", SKILL).put("label", "Grave Shield").put("slot", "UTILITY").put("target", "SELF")
                .put("cost", 20).put("cooldown", 30)
                .put("effects", new JSONArray().put(new JSONObject().put("kind", "shield").put("amount", 40).put("seconds", 5))));
        necromancer.put("locked", new JSONArray().put("LICH").put(SKILL));
        return load(new JSONArray().put(necromancer));
    }

    /** The built-in necromancer with these parts of its kit locked, and nothing else changed. */
    public static Commander necromancerLocking(String... names) {
        JSONObject necromancer = builtInNecromancer();
        necromancer.put("locked", new JSONArray(names));
        return load(new JSONArray().put(necromancer)).necromancer();
    }

    public static Commander necromancer() {
        return roster().necromancer();
    }

    public static JSONObject builtInNecromancer() {
        try (InputStream in = KitFixture.class.getResourceAsStream("/commanders/roster.json")) {
            JSONArray raw = new JSONArray(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            for (int i = 0; i < raw.length(); i++) {
                if (raw.getJSONObject(i).getString("id").equals("NECROMANCER")) return raw.getJSONObject(i);
            }
            throw new AssertionError("no NECROMANCER in roster.json");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Roster load(JSONArray array) {
        Roster.builtIn();
        return Roster.load(new ByteArrayInputStream(array.toString().getBytes(StandardCharsets.UTF_8)));
    }
}
