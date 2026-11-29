package com.undyingdominion.story;

import com.undyingdominion.story.Campaign.Chapter;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A chapter's start state, against the {@code campaigns/kit} fixture (docs/design/chapter-start.md §10). */
class ChapterStartTest {

    private static Campaign campaign;

    @TempDir
    Path dir;

    @BeforeAll
    static void load() throws IOException {
        campaign = KitFixture.campaign();
    }

    // ------------------------------------------------------------------ loading

    @Test
    void aChapterWithoutALevelInheritsTheHighestBefore() {
        List<Chapter> chapters = campaign.chapters();
        assertEquals(10, chapters.get(0).startLevel(), "stated");
        assertEquals(10, chapters.get(1).startLevel(), "not stated: the highest before");
        assertEquals(10, chapters.get(2).startLevel(), "a lower level never lowers the floor");

        assertEquals(List.of(), chapters.get(0).unlocked());
        assertEquals(List.of(KitFixture.SKILL), chapters.get(1).unlocked(), "a trigger's unlock isn't the chapter's own");
        assertEquals(List.of(KitFixture.SKILL, "LICH"), chapters.get(2).unlocked(), "everything earlier, in file order");
        assertEquals(List.of("LICH"), chapters.get(1).triggers().get(0).unlock());
    }

    @Test
    void aCampaignWithoutStartStateStartsAtLevelOneWithNothingLearned() throws Exception {
        Campaign trial = Campaign.load(ChapterRunTest.folder());
        for (Chapter chapter : trial.chapters()) {
            assertEquals(1, chapter.startLevel(), chapter.id());
            assertEquals(List.of(), chapter.unlocked(), chapter.id());
            chapter.triggers().forEach(t -> assertEquals(List.of(), t.unlock()));
        }
    }

    @Test
    void aLevelOutsideOneToTenIsRefusedWhenLoading() throws Exception {
        assertRefused("gate: start.level must be 1 to 10, got 0",
                json -> chapter(json, 0).getJSONObject("start").put("level", 0));
        assertRefused("vault: start.level must be 1 to 10, got 11",
                json -> chapter(json, 2).getJSONObject("start").put("level", 11));
    }

    @Test
    void anUnknownUnlockIsRefusedWhenLoading() throws Exception {
        assertRefused("crypt: unlock SKELETON_ARCHER is not a locked summon or skill",
                json -> chapter(json, 1).getJSONObject("start").put("unlock", new JSONArray().put("SKELETON_ARCHER")));
        assertRefused("crypt: unlock GHOST is not a locked summon or skill",
                json -> chapter(json, 1).getJSONArray("triggers").getJSONObject(0).put("unlock", new JSONArray().put("GHOST")));
    }

    @Test
    void theBuiltInRosterLocksNothingSoAnyUnlockIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Campaign.load(KitFixture.folder()));
        assertEquals("crypt: unlock grave-shield is not a locked summon or skill", e.getMessage());
    }

    // ------------------------------------------------------------------ helpers

    private static JSONObject chapter(JSONObject json, int index) {
        return json.getJSONArray("chapters").getJSONObject(index);
    }

    /** Loads a copy of the fixture changed by {@code breakIt}, and expects the message. */
    private void assertRefused(String message, Consumer<JSONObject> breakIt) throws IOException {
        Path copy = Files.createTempDirectory(dir, "kit");
        Files.createDirectories(copy.resolve("maps"));
        for (String map : List.of("maps/yard.properties", "maps/hall.properties")) {
            Files.copy(KitFixture.folder().resolve(map), copy.resolve(map));
        }
        JSONObject json = new JSONObject(Files.readString(KitFixture.folder().resolve("campaign.json")));
        breakIt.accept(json);
        Files.writeString(copy.resolve("campaign.json"), json.toString());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Campaign.load(copy, KitFixture.roster()));
        assertEquals(message, e.getMessage());
    }
}
