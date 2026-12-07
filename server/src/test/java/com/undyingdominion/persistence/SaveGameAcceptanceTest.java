package com.undyingdominion.persistence;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.Command;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.world.Position;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.story.KitFixture;
import com.undyingdominion.story.StoryDirector;
import com.undyingdominion.story.StoryState;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Saving a solo campaign and resuming it in a fresh server, played over real WebSockets through the
 * real startup path (docs/design/persistence.md §9).
 */
class SaveGameAcceptanceTest {

    @TempDir
    Path dir;

    private Path campaign;
    private String db;
    private Dominion dominion;
    private final List<TestSocket> clients = new ArrayList<>();

    @BeforeEach
    void copyTheTrialCampaign() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/trial/campaign.json").toURI()).getParent();
        campaign = dir.resolve("trial");
        Files.createDirectories(campaign.resolve("maps"));
        Files.copy(source.resolve("campaign.json"), campaign.resolve("campaign.json"));
        Files.copy(source.resolve("maps/yard.properties"), campaign.resolve("maps/yard.properties"));
        Files.copy(source.resolve("maps/hall.properties"), campaign.resolve("maps/hall.properties"));
        db = dir.resolve("saves.db").toString();
    }

    @AfterEach
    void stop() {
        clients.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    @Test
    void closingTheDominionWaitsForASaveStillBeingWritten() throws Exception {
        for (int round = 0; round < 20; round++) {
            String roundDb = dir.resolve("close-" + round + ".db").toString();
            dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", roundDb, "--seed", "4");
            TestSocket vesper = join("Vesper");
            vesper.await("the welcome", m -> m.getString("type").equals("welcome"));

            dominion.server().runOnLoop(() -> dominion.story().jumpTo(2));
            vesper.await("chapter 2", m -> isState(m) && m.getJSONObject("story").getInt("chapter") == 2);
            dominion.close();

            assertTrue(new SqliteSaveDao(Path.of(roundDb)).read(SaveService.AUTOSAVE).isPresent(),
                    "round " + round + ": the autosave begun as chapter 2 started is on disk once close returns");
            assertFalse(Files.exists(Path.of(roundDb + "-journal")), "round " + round + ": no write is left half done");
            vesper.abort();
            dominion = null;
        }
    }

    @Test
    void aSavedSoloCampaignResumesExactlyWhereItStopped() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int playerId = vesper.await("the welcome", m -> m.getString("type").equals("welcome")).getInt("playerId");
        vesper.send("{\"command\":\"summon\",\"unit\":\"SKELETON_WARRIOR\"}");
        vesper.await("a summoned skeleton", m -> isState(m) && m.getJSONObject("you").getInt("legion") == 1);
        vesper.await("two seconds of play", m -> isState(m) && m.getLong("tick") >= 20);

        vesper.send("{\"command\":\"pause\"}");
        vesper.await("the world paused", m -> isState(m) && m.has("paused"));
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        JSONObject before = vesper.awaitNotice("Saved \"crypt\": chapter 1, The Yard.");

        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "crypt", "--db", db);

        TestSocket someone = join("Someone");
        JSONObject welcome = someone.await("the welcome", m -> m.getString("type").equals("welcome"));
        assertEquals("Vesper", welcome.getString("name"), "the saved necromancer's name is kept");
        assertEquals(playerId, welcome.getInt("playerId"), "the saved player's id is reused");

        JSONObject after = someone.awaitNotice(
                "Resumed \"crypt\": chapter 1, The Yard. You are Vesper. Press P to carry on.");
        assertEquals("player", after.getJSONObject("paused").getString("reason"), "the world waits for the player");
        assertEquals("Vesper", after.getJSONObject("paused").getString("by"));

        assertEquals(before.getLong("tick"), after.getLong("tick"));
        for (String field : List.of("soul", "level", "xp", "legion")) {
            assertEquals(before.getJSONObject("you").getInt(field), after.getJSONObject("you").getInt(field), field);
        }
        assertEquals(project(before.getJSONArray("units"), "id", "type", "owner", "x", "y", "hp", "order"),
                project(after.getJSONArray("units"), "id", "type", "owner", "x", "y", "hp", "order"));
        assertEquals(project(before.getJSONArray("corpses"), "id", "type", "x", "y"),
                project(after.getJSONArray("corpses"), "id", "type", "x", "y"));
        assertEquals(project(before.getJSONArray("traps"), "id", "owner", "x", "y"),
                project(after.getJSONArray("traps"), "id", "owner", "x", "y"));
        assertEquals(before.getJSONObject("story").getString("progress"),
                after.getJSONObject("story").getString("progress"));
    }

    @Test
    void aSummonedMageResumesAsTheSameMage() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/elements/campaign.json").toURI()).getParent();
        Path elements = dir.resolve("elements");
        Files.createDirectories(elements.resolve("maps"));
        Files.copy(source.resolve("campaign.json"), elements.resolve("campaign.json"));
        Files.copy(source.resolve("maps/field.properties"), elements.resolve("maps/field.properties"));
        dominion = raise("-p", "0", "--campaign", elements.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.awaitNotice("You learned Skeleton Mage.");
        vesper.send("{\"command\":\"summon\",\"unit\":\"SKELETON_MAGE\"}");
        JSONObject summoned = vesper.await("a summoned mage", m -> isState(m) && m.getJSONObject("you").getInt("legion") == 1);
        String mage = mageIn(summoned.getJSONArray("units"));

        vesper.send("{\"command\":\"pause\"}");
        vesper.await("the world paused", m -> isState(m) && m.has("paused"));
        vesper.send("{\"command\":\"save\",\"name\":\"mage\"}");
        vesper.awaitNotice("Saved \"mage\": chapter 1, The Embers.");
        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "mage", "--db", db);

        TestSocket someone = join("Someone");
        JSONObject after = someone.awaitNotice(
                "Resumed \"mage\": chapter 1, The Embers. You are Vesper. Press P to carry on.");
        assertEquals(mage, mageIn(after.getJSONArray("units")), "the same element after the resume");
    }

    @Test
    void boneArmorsShieldAndCooldownSurviveAResume() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/elements/campaign.json").toURI()).getParent();
        Path elements = dir.resolve("armored");
        Files.createDirectories(elements.resolve("maps"));
        Files.copy(source.resolve("maps/field.properties"), elements.resolve("maps/field.properties"));
        JSONObject json = new JSONObject(Files.readString(source.resolve("campaign.json")));
        json.getJSONArray("chapters").getJSONObject(0).getJSONObject("start").put("unlock", new JSONArray().put("bone-armor"));
        Files.writeString(elements.resolve("campaign.json"), json.toString(2));

        dominion = raise("-p", "0", "--campaign", elements.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int necromancerId = vesper.await("a risen necromancer", m -> isState(m) && !m.getJSONObject("you").isNull("necromancerId"))
                .getJSONObject("you").getInt("necromancerId");
        vesper.send("{\"command\":\"cast\",\"ability\":\"bone-armor\"}");
        vesper.await("Bone Armor cooling", m -> isState(m) && m.getJSONObject("you").getJSONObject("cooldowns").getDouble("bone-armor") > 0);

        vesper.send("{\"command\":\"pause\"}");
        vesper.await("the world paused", m -> isState(m) && m.has("paused"));
        vesper.send("{\"command\":\"save\",\"name\":\"armor\"}");
        JSONObject before = vesper.awaitNotice("Saved \"armor\": chapter 1, The Embers.");
        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "armor", "--db", db);

        TestSocket someone = join("Someone");
        JSONObject after = someone.awaitNotice(
                "Resumed \"armor\": chapter 1, The Embers. You are Vesper. Press P to carry on.");
        assertEquals(before.getLong("tick"), after.getLong("tick"));
        assertEquals(80, unitIn(before, necromancerId).getInt("shield"), "the shield was up when saved");
        assertEquals(80, unitIn(after, necromancerId).getInt("shield"), "and is up after the resume");
        assertEquals(before.getJSONObject("you").getJSONObject("cooldowns").getDouble("bone-armor"),
                after.getJSONObject("you").getJSONObject("cooldowns").getDouble("bone-armor"), "the same time left to wait");
        assertTrue(after.getJSONObject("you").getJSONObject("cooldowns").getDouble("bone-armor") > 25);
    }

    private static JSONObject unitIn(JSONObject state, int id) {
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) {
            if (units.getJSONObject(i).getInt("id") == id) return units.getJSONObject(i);
        }
        return fail("unit " + id + " is not in the snapshot");
    }

    /** The one mage's type in a snapshot's units. */
    private static String mageIn(JSONArray units) {
        List<String> mages = new ArrayList<>();
        for (int i = 0; i < units.length(); i++) {
            String type = units.getJSONObject(i).getString("type");
            if (type.startsWith("SKELETON_MAGE_")) mages.add(type);
        }
        assertEquals(1, mages.size(), mages.toString());
        return mages.get(0);
    }

    @Test
    void eachChapterBeginsWithAnAutosaveThatResumes() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int playerId = vesper.awaitType("welcome").getInt("playerId");
        vesper.awaitState(m -> true);

        dominion.server().runOnLoop(() -> dominion.story().jumpTo(2));
        vesper.awaitNotice("Autosaved: chapter 2, The Hall.");
        vesper.abort();
        dominion.close();

        dominion = raise("-p", "0", "--resume", "autosave", "--db", db);
        TestSocket back = join("Anyone");
        JSONObject welcome = back.awaitType("welcome");
        assertEquals("Vesper", welcome.getString("name"));
        assertEquals(playerId, welcome.getInt("playerId"));
        assertEquals(2, back.awaitState(m -> m.has("story")).getJSONObject("story").getInt("chapter"));
    }

    @Test
    void theAutosaveNameIsReservedForTheAutosave() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"autosave\"}");
        vesper.awaitNotice("That name is kept for the autosave. Choose another");
        assertTrue(dominion.saves().list().isEmpty());
    }

    @Test
    void thereIsNoAutosaveWithTwoPlayers() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        TestSocket corvin = join("Corvin");
        corvin.awaitType("welcome");
        vesper.awaitState(m -> true);

        dominion.server().runOnLoop(() -> dominion.story().jumpTo(2));
        vesper.awaitState(m -> m.has("story") && m.getJSONObject("story").getInt("chapter") == 2);
        vesper.collect(1_000);

        assertTrue(dominion.saves().list().isEmpty(), "saving is for a solo campaign, and so is autosaving");
    }

    @Test
    void savingAFreeForAllIsRefused() throws Exception {
        dominion = raise("-p", "0", "--db", db, "--seed", "4", "--no-wild");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("Saving only works in a story campaign");
    }

    @Test
    void savingWithTwoPlayersIsRefused() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        TestSocket corvin = join("Corvin");
        corvin.await("the welcome", m -> m.getString("type").equals("welcome"));
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("Saving only works with one player in the world");
    }

    @Test
    void aTakenNameIsRefusedUntilSavedAgainWithForce() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("Saved \"crypt\": chapter 1, The Yard.");

        vesper.send("{\"command\":\"summon\",\"unit\":\"SKELETON_WARRIOR\"}");
        vesper.await("a summoned skeleton", m -> isState(m) && m.getJSONObject("you").getInt("legion") == 1);
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("A save called \"crypt\" already exists. Save again with force to replace it");
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\",\"force\":true}");
        vesper.awaitNotice("Saved \"crypt\": chapter 1, The Yard.");

        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "crypt", "--db", db);
        TestSocket back = join("Vesper");
        back.await("the newer save, with its skeleton",
                m -> isState(m) && m.getJSONObject("you").getInt("legion") == 1);
    }

    @Test
    void anUnsupportedSaveNameIsRefused() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"../x\"}");
        vesper.awaitNotice("Save names are 1 to 32 letters, digits, - or _");
    }

    @Test
    void resumingAnUnknownSaveRefusesToStart() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--resume", "nosuch", "--db", db})));
        assertEquals("No save called \"nosuch\"", refused.getMessage());
    }

    @Test
    void resumingASaveWhoseCampaignChangedRefusesToStart() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("Saved \"crypt\": chapter 1, The Yard.");
        vesper.abort();
        dominion.close();
        dominion = null;

        Files.writeString(campaign.resolve("campaign.json"), Files.readString(campaign.resolve("campaign.json")) + "\n");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--resume", "crypt", "--db", db})));
        assertEquals("The campaign has changed since this save was made", refused.getMessage());
    }

    @Test
    void aResumedChapterStillHasItsLevelFloor() throws Exception {
        Path kit = copyTheKitCampaignWithoutUnlocks();
        dominion = raise("-p", "0", "--campaign", kit.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        JSONObject you = vesper.await("a state", SaveGameAcceptanceTest::isState).getJSONObject("you");
        assertEquals(10, you.getInt("level"), "the chapter's floor");
        assertEquals(4500, you.getInt("xp"));
        assertTrue(you.getInt("soul") >= 140, "the chapter's soul, untouched by the lift");
        vesper.send("{\"command\":\"save\",\"name\":\"floor\"}");
        vesper.awaitNotice("Saved \"floor\": chapter 1, The Gate.");
        vesper.abort();
        dominion.close();

        dominion = raise("-p", "0", "--resume", "floor", "--db", db);
        TestSocket back = join("Anyone");
        JSONObject after = back.await("a state", SaveGameAcceptanceTest::isState).getJSONObject("you");
        assertEquals(10, after.getInt("level"));
        assertEquals(4500, after.getInt("xp"));
        assertEquals(28, after.getInt("legionCap"));
    }

    @Test
    void aSaveFromACampaignWithoutStartStateResumesAtItsOwnLevel() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int playerId = vesper.awaitType("welcome").getInt("playerId");
        vesper.awaitState(m -> true);
        dominion.server().runOnLoop(() -> dominion.server().engine().getPlayer(playerId).restoreProgress(6, 2200, 30, 1));
        vesper.await("level 6", m -> isState(m) && m.getJSONObject("you").getInt("level") == 6);
        vesper.send("{\"command\":\"save\",\"name\":\"older\"}");
        vesper.awaitNotice("Saved \"older\": chapter 1, The Yard.");
        vesper.abort();
        dominion.close();

        dominion = raise("-p", "0", "--resume", "older", "--db", db);
        TestSocket back = join("Anyone");
        JSONObject after = back.await("a state", SaveGameAcceptanceTest::isState).getJSONObject("you");
        assertEquals(6, after.getInt("level"), "no floor: neither lifted nor lowered");
        assertEquals(2200, after.getInt("xp"));
    }

    @Test
    void aResumedChapterKeepsWhatItsTriggersTaught() throws Exception {
        Campaign kit = KitFixture.campaign();
        Campaign.Chapter crypt = kit.chapters().get(1);
        Random random = new Random(4);
        GameEngine engine = new GameEngine(kit.loadMap(crypt),
                GameRules.defaults().maxNeutrals(0).startingSoul(crypt.startingSoul()).startLevel(crypt.startLevel()), random);
        ChapterRun run = new ChapterRun(crypt, engine, random);
        engine.submit(new Command.Join(engine.allocatePlayerId(), "Vesper", KitFixture.necromancer()));
        SaveGame early = null;
        for (int i = 0; i < 30; i++) {
            run.update();
            engine.tick();
            if (i == 5) early = saved(kit, random, run, engine);
        }
        assertTrue(engine.hasLearned("LICH"), "the crypt's trigger fired at two seconds");
        SaveGame late = saved(kit, random, run, engine);

        GameEngine resumed = StoryDirector.resume(kit, RandomState.restore(late.random()), late.story(), late.engine()).firstEngine();
        assertTrue(resumed.hasLearned("LICH"), "taught by a trigger the save records as fired");
        assertTrue(resumed.hasLearned(KitFixture.SKILL), "the chapter's start unlock");
        assertEquals(10, resumed.getPlayer(1).getLevel());

        StoryDirector before = StoryDirector.resume(kit, RandomState.restore(early.random()), early.story(), early.engine());
        assertFalse(before.firstEngine().hasLearned("LICH"), "saved before the trigger: still to be taught");
        assertTrue(before.firstEngine().hasLearned(KitFixture.SKILL));
    }

    /** A save of the crypt as it stands, through the codec, so only what a save holds comes back. */
    private static SaveGame saved(Campaign kit, Random random, ChapterRun run, GameEngine engine) {
        SaveGame save = new SaveGame(SaveGame.FORMAT, "kit", Instant.EPOCH, kit.folder().toString(), kit.title(), "test",
                RandomState.of(random), new StoryState(1, -1, 0, run.capture()), engine.capture());
        return SaveGameCodec.fromJson(SaveGameCodec.toJson(save));
    }

    @Test
    void resumingASaveWhoseCampaignNoLongerLoadsSaysWhy() throws Exception {
        dominion = raise("-p", "0", "--campaign", campaign.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.send("{\"command\":\"save\",\"name\":\"crypt\"}");
        vesper.awaitNotice("Saved \"crypt\": chapter 1, The Yard.");
        vesper.abort();
        dominion.close();
        dominion = null;

        Path json = campaign.resolve("campaign.json");
        Files.writeString(json, Files.readString(json).replace("\"soul\": 90}", "\"soul\": 90, \"level\": 11}"));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--resume", "crypt", "--db", db})));
        assertEquals("The campaign for this save no longer loads: yard: start.level must be 1 to 10, got 11",
                refused.getMessage());
    }

    @Test
    void resumeCannotBeCombinedWithACampaignOrAMap() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ServerOptions.parse(new String[] {"--resume", "crypt", "--campaign", campaign.toString()}));
        assertEquals("--resume takes its world from the save; drop --campaign and --map", refused.getMessage());
    }

    // #24 (structures-and-flight.md §10): a keep saved mid-siege resumes with the same layers, cover and routes.
    @Test
    void aKeepResumesWithItsGatesAndFlyers() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        Path keep = dir.resolve("keep");
        Files.createDirectories(keep.resolve("maps"));
        Files.copy(source.resolve("campaign.json"), keep.resolve("campaign.json"));
        Files.copy(source.resolve("maps/keep.properties"), keep.resolve("maps/keep.properties"));
        dominion = raise("-p", "0", "--campaign", keep.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int playerId = vesper.await("the welcome", m -> m.getString("type").equals("welcome")).getInt("playerId");
        vesper.await("the chapter running", m -> isState(m) && m.has("story"));

        // The siege: a gate tile already struck, Vesper's flyer taking off over the gate, a climber on the rampart,
        // and a hound whose way east runs through the gate.
        onLoop(() -> {
            GameEngine engine = dominion.engine();
            Unit gate = engine.getUnits().stream().filter(u -> u.getType().name().equals("KEEP_GATE")).findFirst().orElseThrow();
            gate.takeDamage(150, playerId);
            engine.spawn(UnitType.valueOf("SKY_WATCHER"), playerId, new Position(30, 9)).orderMove(new Position(16, 2), false);
            engine.spawn(UnitType.valueOf("KEEP_WALL_WARDEN"), playerId, new Position(33, 0));
            engine.spawn(UnitType.valueOf("KEEP_HOUND"), playerId, new Position(28, 10)).orderMove(new Position(34, 10), false);
            // A ground archer and a wild hound either side of the gate: the gate's cover is all that keeps them apart.
            engine.spawn(UnitType.valueOf("KEEP_WALL_WARDEN"), playerId, new Position(26, 9));
            engine.spawn(UnitType.valueOf("KEEP_HOUND"), Unit.NEUTRAL, new Position(33, 9));
        });
        long from = vesper.await("the siege under way", m -> isState(m) && m.getJSONArray("units").length() > 0).getLong("tick");
        vesper.await("two seconds of siege", m -> isState(m) && m.getLong("tick") >= from + 20);
        vesper.send("{\"command\":\"pause\"}");
        vesper.await("the world paused", m -> isState(m) && m.has("paused"));
        vesper.send("{\"command\":\"save\",\"name\":\"siege\"}");
        vesper.awaitNotice("Saved \"siege\": chapter 1, The Keep.");

        List<String> before = new ArrayList<>(), played = new ArrayList<>();
        onLoop(() -> {
            before.addAll(layersAndCover(dominion.engine(), playerId));
            played.addAll(playOn(dominion.engine()));
        });
        assertTrue(before.stream().anyMatch(l -> l.contains("KEEP_GATE") && l.contains("hp=250")), "the struck gate tile is in the save");

        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "siege", "--db", db);
        TestSocket someone = join("Someone");
        someone.awaitNotice("Resumed \"siege\": chapter 1, The Keep. You are Vesper. Press P to carry on.");

        List<String> after = new ArrayList<>(), replayed = new ArrayList<>();
        onLoop(() -> {
            after.addAll(layersAndCover(dominion.engine(), playerId));
            replayed.addAll(playOn(dominion.engine()));
        });
        assertEquals(before, after, "the same units, layers and cover");
        assertEquals(played, replayed, "and the same routes from there");
    }

    // #20 (allies.md §10): a party saved mid-chain resumes with the same stage, allies, stances and rivals.
    @Test
    void aChainWithAlliesResumes() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
        Path party = dir.resolve("party");
        Files.createDirectories(party.resolve("maps"));
        Files.copy(source.resolve("campaign.json"), party.resolve("campaign.json"));
        Files.copy(source.resolve("maps/party.properties"), party.resolve("maps/party.properties"));
        dominion = raise("-p", "0", "--campaign", party.toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        int playerId = vesper.await("the welcome", m -> m.getString("type").equals("welcome")).getInt("playerId");
        vesper.await("the chapter running", m -> isState(m) && m.has("story"));
        onLoop(() -> dominion.story().jumpTo(3));
        vesper.await("The Chain", m -> isState(m) && m.getJSONObject("story").getInt("chapter") == 3);

        // The chain's HOLD knight, a seer still waiting to join, and a rival marching on the stumps; then the
        // first stage's two stumps fall, so the chain stands on its second step.
        onLoop(() -> {
            GameEngine engine = dominion.engine();
            engine.spawn(UnitType.valueOf("PARTY_SEER"), Unit.ALLY, new Position(22, 15), Unit.Stance.WAIT, null);
            engine.spawn(UnitType.valueOf("PARTY_LANCE"), Unit.rivalOwner(0), new Position(28, 18), Unit.Stance.RIVAL,
                    "PARTY_STUMP");
            engine.getUnits().stream().filter(u -> u.getType().name().equals("PARTY_STUMP")).limit(2)
                    .forEach(u -> u.takeDamage(10_000, playerId));
        });
        long from = vesper.await("the second step", m -> isState(m) && m.getJSONObject("story").getInt("step") == 2)
                .getLong("tick");
        vesper.await("a second into it", m -> isState(m) && m.getLong("tick") >= from + 10);
        vesper.send("{\"command\":\"pause\"}");
        vesper.await("the world paused", m -> isState(m) && m.has("paused"));
        vesper.send("{\"command\":\"save\",\"name\":\"party\"}");
        JSONObject before = vesper.awaitNotice("Saved \"party\": chapter 3, The Chain.");

        List<String> saved = new ArrayList<>(), played = new ArrayList<>();
        StoryState[] stage = new StoryState[2];
        onLoop(() -> {
            stage[0] = dominion.story().capture();
            saved.addAll(sides(dominion.engine()));
            played.addAll(playOn(dominion.engine()));
            played.addAll(sides(dominion.engine()));
        });
        assertEquals(1, stage[0].run().objectiveIndex(), "saved on the chain's second stage");
        assertTrue(saved.stream().anyMatch(u -> u.contains("PARTY_KNIGHT owner=-1") && u.contains("stance=HOLD")), saved.toString());
        assertTrue(saved.stream().anyMatch(u -> u.contains("PARTY_SEER owner=-1") && u.contains("stance=WAIT")), saved.toString());
        assertTrue(saved.stream().anyMatch(u -> u.contains("PARTY_LANCE owner=-2") && u.contains("stance=RIVAL")
                && u.contains("goal=PARTY_STUMP")), saved.toString());

        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "party", "--db", db);
        TestSocket someone = join("Someone");
        JSONObject after = someone.awaitNotice("Resumed \"party\": chapter 3, The Chain. You are Vesper. Press P to carry on.");

        List<String> resumed = new ArrayList<>(), replayed = new ArrayList<>();
        onLoop(() -> {
            stage[1] = dominion.story().capture();
            resumed.addAll(sides(dominion.engine()));
            replayed.addAll(playOn(dominion.engine()));
            replayed.addAll(sides(dominion.engine()));
        });
        assertEquals(stage[0], stage[1], "the same stage, its start, kills and target");
        assertEquals(saved, resumed, "the same allies and rivals, stances and goals");
        assertEquals(played, replayed, "and they play on as they would have");
        JSONObject story = after.getJSONObject("story");
        assertEquals(2, story.getInt("step"));
        assertEquals(3, story.getInt("steps"));
        assertEquals(before.getJSONObject("story").getString("progress"), story.getString("progress"));
        assertEquals(project(before.getJSONArray("units"), "id", "type", "owner", "x", "y", "hp"),
                project(after.getJSONArray("units"), "id", "type", "owner", "x", "y", "hp"));
    }

    /** Every unit with its side's mind: owner, stance and goal, besides where it stands. */
    private static List<String> sides(GameEngine engine) {
        return engine.getUnits().stream().sorted(java.util.Comparator.comparingInt(Unit::getId))
                .map(u -> u.getId() + " " + u.getType().name() + " owner=" + u.getOwnerId() + " stance=" + u.getStance()
                        + " goal=" + u.getGoal() + " at=" + u.getPosition() + " hp=" + u.getHp())
                .toList();
    }

    /** Every unit, then each tile: who may stand there on the ground, on the wall and in the air, and whether Vesper sees it. */
    private static List<String> layersAndCover(GameEngine engine, int playerId) {
        List<String> out = new ArrayList<>(units(engine));
        UnitType flyer = UnitType.valueOf("SKY_WATCHER"), walker = UnitType.valueOf("KEEP_HOUND"),
                climber = UnitType.valueOf("KEEP_WALL_WARDEN");
        com.undyingdominion.game.Visibility sight = engine.sightOf(engine.getPlayer(playerId));
        for (int y = 0; y < engine.getMap().getHeight(); y++) {
            StringBuilder row = new StringBuilder();
            for (int x = 0; x < engine.getMap().getWidth(); x++) {
                Position p = new Position(x, y);
                row.append(engine.canStand(walker, p) ? 'g' : '.').append(engine.canStand(climber, p) ? 'c' : '.')
                        .append(engine.canStand(flyer, p) ? 'a' : '.').append(sight.sees(p) ? 's' : '.').append(' ');
            }
            out.add(row.toString());
        }
        return out;
    }

    /** Eight seconds more of the world, then where everything is. */
    private static List<String> playOn(GameEngine engine) {
        for (int i = 0; i < 80; i++) engine.tick();
        return units(engine);
    }

    private static List<String> units(GameEngine engine) {
        return engine.getUnits().stream().sorted(java.util.Comparator.comparingInt(Unit::getId))
                .map(u -> u.getId() + " " + u.getType().name() + " owner=" + u.getOwnerId() + " at=" + u.getPosition()
                        + " hp=" + u.getHp() + " alive=" + u.isAlive() + " order=" + u.getOrder())
                .toList();
    }

    private void onLoop(Runnable work) throws Exception {
        java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            try {
                work.run();
                done.complete(null);
            } catch (RuntimeException | AssertionError e) {
                done.completeExceptionally(e);
            }
        });
        done.get(8, java.util.concurrent.TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------ helpers

    /** The kit fixture without its unlocks, which the shipped roster has nothing locked to teach. */
    private Path copyTheKitCampaignWithoutUnlocks() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/kit/campaign.json").toURI()).getParent();
        Path kit = dir.resolve("kit");
        Files.createDirectories(kit.resolve("maps"));
        Files.copy(source.resolve("maps/yard.properties"), kit.resolve("maps/yard.properties"));
        Files.copy(source.resolve("maps/hall.properties"), kit.resolve("maps/hall.properties"));
        JSONObject json = new JSONObject(Files.readString(source.resolve("campaign.json")));
        JSONArray chapters = json.getJSONArray("chapters");
        for (int i = 0; i < chapters.length(); i++) {
            JSONObject chapter = chapters.getJSONObject(i);
            chapter.getJSONObject("start").remove("unlock");
            JSONArray triggers = chapter.optJSONArray("triggers", new JSONArray());
            for (int t = 0; t < triggers.length(); t++) triggers.getJSONObject(t).remove("unlock");
        }
        Files.writeString(kit.resolve("campaign.json"), json.toString(2));
        return kit;
    }

    /** Starts a Dominion the way Main does. An option it doesn't know yet fails the test, not errors it. */
    private static Dominion raise(String... args) throws IOException {
        try {
            return Dominion.raise(ServerOptions.parse(args));
        } catch (IllegalArgumentException e) {
            return fail("the server would not start: " + e.getMessage());
        }
    }

    private TestSocket join(String name) {
        TestSocket client = TestSocket.join(dominion.server().port(), name);
        clients.add(client);
        return client;
    }

    private static boolean isState(JSONObject message) {
        return message.getString("type").equals("state");
    }

    /** The named fields of every element, as text, so two snapshots compare field for field. */
    private static List<String> project(JSONArray items, String... fields) {
        List<String> projected = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            StringBuilder line = new StringBuilder();
            for (String field : fields) line.append(field).append('=').append(item.opt(field)).append(' ');
            projected.add(line.toString().trim());
        }
        return projected;
    }
}
