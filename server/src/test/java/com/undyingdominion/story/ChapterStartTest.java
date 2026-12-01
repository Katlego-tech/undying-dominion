package com.undyingdominion.story;

import com.undyingdominion.game.Command;
import com.undyingdominion.game.EngineState;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.PlayerState;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.world.Position;
import com.undyingdominion.story.Campaign.Chapter;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    // ------------------------------------------------------------------ the level floor

    @Test
    void aFreshNecromancerBeginsAtTheChaptersLevel() throws IOException {
        Chapter gate = campaign.chapters().get(0);
        GameEngine engine = engineFor(gate);
        new ChapterRun(gate, engine, new Random(2));
        Player vesper = join(engine, "Vesper");

        assertEquals(10, vesper.getLevel());
        assertEquals(4500, vesper.getXp(), "the xp at which level 10 is reached");
        assertEquals(28, vesper.legionCap());
        assertEquals(325, vesper.soulMax());
        assertEquals(140 + engine.getRules().soulRegenPerSecond(), vesper.getSoul(),
                "the chapter's soul, untouched by the lift, and the first tick's regen");
        assertEquals(GameEngine.ExplodeStage.SPLIT, engine.explodeStage(vesper));
        assertFalse(vesper.takeNotices().stream().anyMatch(n -> n.contains("level")), "the lift sends no notice");
    }

    @Test
    void aNecromancerCarriedInBelowTheFloorGetsTheChaptersSoul() throws IOException {
        Chapter crypt = campaign.chapters().get(1);
        GameEngine engine = engineFor(crypt);
        new ChapterRun(crypt, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper", KitFixture.necromancer()));
        engine.submit(new Command.Restore(id, 1, 40, 3, 0, List.of(), List.of()));
        engine.tick();

        Player vesper = engine.getPlayer(id);
        assertEquals(10, vesper.getLevel());
        assertEquals(160 + engine.getRules().soulRegenPerSecond(), vesper.getSoul(),
                "the chapter's 160, which is over level 1's cap of 100, and the first tick's regen");
    }

    @Test
    void aStrongerNecromancerKeepsTheirLevel() throws IOException {
        Chapter floorOfFour = withLevel(campaign.chapters().get(0), 4);
        GameEngine engine = engineFor(floorOfFour);
        new ChapterRun(floorOfFour, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper", KitFixture.necromancer()));
        engine.submit(new Command.Restore(id, 7, 3100, 40, 2, List.of(), List.of()));
        engine.tick();

        Player vesper = engine.getPlayer(id);
        assertEquals(7, vesper.getLevel());
        assertEquals(3100, vesper.getXp());
        assertEquals(40, vesper.getKills());
    }

    @Test
    void aCarriedLegionRisesUnderTheLiftedCap() throws IOException {
        Chapter gate = campaign.chapters().get(0);
        GameEngine engine = engineFor(gate);
        new ChapterRun(gate, engine, new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper", KitFixture.necromancer()));
        engine.submit(new Command.Restore(id, 1, 40, 3, 0,
                Collections.nCopies(14, UnitType.SKELETON_WARRIOR), List.of()));
        engine.tick();

        Player vesper = engine.getPlayer(id);
        assertEquals(10, vesper.getLevel(), "lifted from 1");
        assertEquals(4500, vesper.getXp());
        assertEquals(14, engine.legionSizeOf(vesper), "14 is over level 1's cap of 10, and all of them came");
    }

    @Test
    void aRebuiltWorldLiftsASavedPlayerBelowTheFloorAndKeepsOneAbove() throws IOException {
        Chapter gate = campaign.chapters().get(0);
        EngineState saved = new EngineState(50, 3, 1, 1, 1, List.of(1, 1, 3, 3), List.of(
                new PlayerState(1, "Low", "#fff", null, -1, 90, 300, 3, 0, 0, List.of()),
                new PlayerState(2, "High", "#fff", null, -1, 90, 4600, 10, 0, 0, List.of())), List.of(), List.of(), List.of());
        GameEngine engine = GameEngine.rebuild(campaign.loadMap(withLevel(gate, 6)),
                StoryDirector.rulesFor(withLevel(gate, 6)), new Random(2), saved);

        assertEquals(6, engine.getPlayer(1).getLevel());
        assertEquals(Player.xpAtLevel(6), engine.getPlayer(1).getXp());
        assertEquals(10, engine.getPlayer(2).getLevel());
        assertEquals(4600, engine.getPlayer(2).getXp());
    }

    @Test
    void xpAtLevelIsWhereAddingXpWouldHaveReachedIt() {
        for (int level = 1; level <= Player.MAX_LEVEL; level++) {
            Player player = new Player(1, "P", "#fff", 0);
            player.addXp(Player.xpAtLevel(level));
            assertEquals(level, player.getLevel(), "level " + level);
            if (level > 1) {
                Player short1 = new Player(1, "P", "#fff", 0);
                short1.addXp(Player.xpAtLevel(level) - 1);
                assertEquals(level - 1, short1.getLevel(), "one xp short of " + level);
            }
        }
        Player player = new Player(1, "P", "#fff", 0);
        assertTrue(player.raiseTo(5));
        assertFalse(player.raiseTo(5), "already there");
        assertFalse(player.raiseTo(3), "the floor never lowers");
        assertEquals(5, player.getLevel());
    }

    // ------------------------------------------------------------------ what's learned

    @Test
    void aLockedSummonIsRefusedUntilLearned() throws IOException {
        Chapter gate = campaign.chapters().get(0);
        GameEngine engine = engineFor(gate);
        new ChapterRun(gate, engine, new Random(2));
        Player vesper = join(engine, "Vesper");
        vesper.takeNotices();
        assertTrue(engine.isLocked(vesper, "LICH"));
        int soul = vesper.getSoul();

        engine.submit(new Command.Summon(vesper.getId(), UnitType.LICH));
        engine.submit(new Command.Summon(vesper.getId(), UnitType.SKELETON_WARRIOR));
        engine.tick();
        assertTrue(vesper.takeNotices().contains("Lich is not learned yet."));
        assertEquals(1, engine.legionSizeOf(vesper), "only the warrior answered");
        assertEquals(soul - UnitType.SKELETON_WARRIOR.summonCost, vesper.getSoul() - regenSince(engine, 1),
                "the refused Lich spent nothing");

        engine.learn("LICH", false);
        assertFalse(engine.isLocked(vesper, "LICH"));
        engine.submit(new Command.Summon(vesper.getId(), UnitType.LICH));
        engine.tick();
        assertEquals(2, engine.legionSizeOf(vesper), "learned, the Lich comes");
    }

    @Test
    void aLockedAbilityIsRefusedUntilLearned() throws IOException {
        Chapter gate = campaign.chapters().get(0);
        GameEngine engine = engineFor(gate);
        new ChapterRun(gate, engine, new Random(2));
        Player vesper = join(engine, "Vesper");
        vesper.takeNotices();
        int soul = vesper.getSoul();

        engine.submit(new Command.Cast(vesper.getId(), KitFixture.SKILL, null, null));
        engine.tick();
        assertTrue(vesper.takeNotices().contains("Grave Shield is not learned yet."));
        assertEquals(0, vesper.cooldownLeft(KitFixture.SKILL, engine.getTick()), "its cooldown didn't start");
        assertEquals(soul, vesper.getSoul() - regenSince(engine, 1), "nothing was spent");

        engine.learn(KitFixture.SKILL, false);
        engine.submit(new Command.Cast(vesper.getId(), KitFixture.SKILL, null, null));
        engine.tick();
        assertTrue(vesper.cooldownLeft(KitFixture.SKILL, engine.getTick()) > 0, "learned, it's cast");
    }

    @Test
    void aStartUnlockIsKeptByEveryLaterChapter() throws IOException {
        for (int index : new int[] {1, 2}) {
            Chapter chapter = campaign.chapters().get(index);
            GameEngine engine = engineFor(chapter);
            new ChapterRun(chapter, engine, new Random(2));
            Player vesper = join(engine, "Vesper");
            assertFalse(engine.isLocked(vesper, KitFixture.SKILL), chapter.id());
            assertFalse(vesper.takeNotices().stream().anyMatch(n -> n.startsWith("You learned")),
                    chapter.id() + ": a start unlock is learned without a notice");
        }
        Chapter vault = campaign.chapters().get(2);
        GameEngine engine = engineFor(vault);
        new ChapterRun(vault, engine, new Random(2));
        Player vesper = join(engine, "Vesper");
        assertEquals(List.of(), engine.lockedFor(vesper), "the crypt's trigger taught the Lich for every later chapter");

        Chapter gate = campaign.chapters().get(0);
        GameEngine first = engineFor(gate);
        new ChapterRun(gate, first, new Random(2));
        assertEquals(List.of("LICH", KitFixture.SKILL), first.lockedFor(join(first, "Rook")), "roster order");
    }

    @Test
    void aTriggerTeachesMidChapterWithOneNotice() throws IOException {
        Chapter crypt = campaign.chapters().get(1);
        GameEngine engine = engineFor(crypt);
        ChapterRun run = new ChapterRun(crypt, engine, new Random(2));
        Player vesper = join(engine, "Vesper");
        assertTrue(engine.isLocked(vesper, "LICH"));

        List<String> heard = new java.util.ArrayList<>(vesper.takeNotices());
        for (int i = 0; i < 40; i++) {
            run.update();
            engine.tick();
            heard.addAll(vesper.takeNotices());
        }
        assertEquals(1, heard.stream().filter("You learned Lich."::equals).count(), heard.toString());
        assertFalse(heard.contains("You learned Grave Shield."), "taught at the start, so never told");
        assertFalse(engine.isLocked(vesper, "LICH"));
        assertEquals(List.of("The bones remember a spell."), run.takeLines());

        engine.learn("LICH", true);
        engine.tick();
        assertFalse(vesper.takeNotices().contains("You learned Lich."), "already learned: no second notice");
    }

    @Test
    void aSecondNecromancerJoiningMidChapterGetsTheFloorAndWhatTheWorldHasLearned() throws IOException {
        Chapter crypt = campaign.chapters().get(1);
        GameEngine engine = engineFor(crypt);
        ChapterRun run = new ChapterRun(crypt, engine, new Random(2));
        join(engine, "Vesper");
        for (int i = 0; i < 25; i++) {
            run.update();
            engine.tick();
        }
        assertTrue(engine.hasLearned("LICH"), "the trigger fired before the second necromancer came");

        Player rook = join(engine, "Rook");
        assertEquals(10, rook.getLevel());
        assertEquals(4500, rook.getXp());
        assertEquals(List.of(), engine.lockedFor(rook), "the world's learned parts are theirs at once");
        assertFalse(rook.takeNotices().stream().anyMatch(n -> n.startsWith("You learned")),
                "learned before they came, so nothing to announce");
    }

    @Test
    void theNecromancersOwnActionsAreRefusedWhileLockedAndWorkOnceLearned() throws IOException {
        GameEngine engine = new GameEngine(campaign.loadMap(campaign.chapters().get(0)),
                com.undyingdominion.game.GameRules.defaults().maxNeutrals(0), new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vesper", KitFixture.necromancerLocking("raise", "explode", "fuse")));
        engine.tick();
        Player vesper = engine.getPlayer(id);
        vesper.takeNotices();
        int soul = vesper.getSoul();

        int gone = 999;
        engine.submit(new Command.Raise(id, gone));
        engine.submit(new Command.Explode(id, gone));
        engine.submit(new Command.Collect(id, gone));
        engine.submit(new Command.Fuse(id, List.of()));
        engine.tick();
        assertEquals(List.of("Raise is not learned yet.", "Corpse Explosion is not learned yet.",
                "Corpse Explosion is not learned yet.", "Fuse is not learned yet."), vesper.takeNotices(),
                "collecting a corpse only serves Corpse Explosion, so its lock covers it");
        assertTrue(vesper.getSoul() >= soul, "nothing spent");

        for (String name : List.of("raise", "explode", "fuse")) engine.learn(name, false);
        engine.submit(new Command.Raise(id, gone));
        engine.submit(new Command.Explode(id, gone));
        engine.submit(new Command.Collect(id, gone));
        engine.submit(new Command.Fuse(id, List.of()));
        engine.tick();
        List<String> heard = vesper.takeNotices();
        assertFalse(heard.stream().anyMatch(n -> n.endsWith("is not learned yet.")), heard.toString());
        assertEquals(4, heard.size(), "each went on to its own checks: " + heard);

        Unit necromancer = engine.getUnit(vesper.getNecromancerId());
        Position at = necromancer.getPosition();
        Position spot = java.util.stream.IntStream.rangeClosed(-2, 2).boxed()
                .flatMap(dx -> java.util.stream.IntStream.rangeClosed(-2, 2).mapToObj(dy -> new Position(at.x() + dx, at.y() + dy)))
                .filter(p -> engine.getMap().inBounds(p.x(), p.y()) && engine.isFree(p)).findFirst().orElseThrow();
        Unit wolf = engine.spawn(UnitType.WOLF, Unit.NEUTRAL, spot);
        wolf.takeDamage(1000, necromancer.getId());
        engine.tick();
        int corpse = engine.getCorpses().iterator().next().id();
        engine.submit(new Command.Raise(id, corpse));
        engine.tick();
        assertEquals(1, engine.raisedSizeOf(vesper), "learned, Raise raises");
    }

    @Test
    void aKitThatLocksNothingActsAsBefore() throws IOException {
        GameEngine engine = new GameEngine(campaign.loadMap(campaign.chapters().get(0)),
                com.undyingdominion.game.GameRules.defaults().maxNeutrals(0), new Random(2));
        Player vesper = join(engine, "Vesper");
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Rook"));
        engine.tick();
        Player rook = engine.getPlayer(id);
        rook.takeNotices();
        engine.submit(new Command.Raise(id, 999));
        engine.submit(new Command.Summon(id, UnitType.LICH));
        engine.tick();
        List<String> heard = rook.takeNotices();
        assertFalse(heard.stream().anyMatch(n -> n.endsWith("is not learned yet.")), heard.toString());
        assertEquals(List.of("SKELETON_MAGE", "bone-armor", "corpse-throw", "slow-curse"), engine.lockedFor(rook), "only what Arc 1 never teaches");
        assertEquals(1, engine.legionSizeOf(rook), "the shipped necromancer summons the Lich");
        assertTrue(engine.isLocked(vesper, "LICH"), "while the kit fixture's necromancer still has it locked");
    }

    @Test
    void theCurseIsLockedUntilTaught() throws IOException {
        GameEngine engine = new GameEngine(campaign.loadMap(campaign.chapters().get(0)),
                com.undyingdominion.game.GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100),
                new Random(2));
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Rook"));
        engine.tick();
        Player rook = engine.getPlayer(id);
        rook.takeNotices();
        Position tile = engine.getUnit(rook.getNecromancerId()).getPosition().offset(3, 0);
        assertTrue(engine.isLocked(rook, "slow-curse"), "the shipped necromancer begins without it");

        engine.submit(new Command.Cast(id, "slow-curse", null, tile));
        engine.tick();
        assertEquals(List.of("Slow Curse is not learned yet."), rook.takeNotices());
        assertEquals(100, rook.getSoul(), "nothing was spent");
        assertEquals(0, rook.cooldownLeft("slow-curse", engine.getTick()), "its cooldown didn't start");

        engine.learn("slow-curse", true);
        assertEquals(List.of("You learned Slow Curse."), rook.takeNotices());
        engine.submit(new Command.Cast(id, "slow-curse", null, tile));
        engine.tick();
        assertEquals(70, rook.getSoul(), "taught, it's cast for 30 soul");
        assertTrue(rook.cooldownLeft("slow-curse", engine.getTick()) > 0);
    }

    @Test
    void aRestartedChapterRelearnsOnlyWhenItsTriggerFires() throws IOException {
        Chapter crypt = campaign.chapters().get(1);
        GameEngine lost = engineFor(crypt);
        ChapterRun first = new ChapterRun(crypt, lost, new Random(2));
        join(lost, "Vesper");
        for (int i = 0; i < 60 && first.update() == ChapterRun.Outcome.PLAYING; i++) lost.tick();
        assertEquals(ChapterRun.Outcome.LOST, first.outcome(), "the crypt's five seconds ran out");
        assertTrue(lost.hasLearned("LICH"));

        GameEngine again = engineFor(crypt);
        ChapterRun second = new ChapterRun(crypt, again, new Random(2));
        Player vesper = join(again, "Vesper");
        assertTrue(again.isLocked(vesper, "LICH"), "a new world starts from the chapter's own start state");
        assertFalse(again.isLocked(vesper, KitFixture.SKILL));
        for (int i = 0; i < 25; i++) {
            second.update();
            again.tick();
        }
        assertFalse(again.isLocked(vesper, "LICH"), "relearned when the trigger fired again");
    }

    // ------------------------------------------------------------------ helpers

    static GameEngine engineFor(Chapter chapter) throws IOException {
        return new GameEngine(campaign.loadMap(chapter), StoryDirector.rulesFor(chapter), new Random(2));
    }

    /** Soul regained over the last {@code ticks} ticks: a second's worth each time a whole second began. */
    private static int regenSince(GameEngine engine, int ticks) {
        int per = engine.getRules().ticksPerSecond();
        int seconds = 0;
        for (long t = engine.getTick() - ticks; t < engine.getTick(); t++) if (t % per == 0) seconds++;
        return seconds * engine.getRules().soulRegenPerSecond();
    }

    /** Joins the kit's necromancer and lets the join land. */
    static Player join(GameEngine engine, String name) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, name, KitFixture.necromancer()));
        engine.tick();
        return engine.getPlayer(id);
    }

    private static Chapter withLevel(Chapter c, int level) {
        return new Chapter(c.id(), c.title(), c.source(), c.mapFile(), c.startArea(), c.startingSoul(), c.briefing(),
                c.objective(), c.spawns(), c.triggers(), c.victory(), c.timeLimitSeconds(), level, c.unlocked());
    }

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
