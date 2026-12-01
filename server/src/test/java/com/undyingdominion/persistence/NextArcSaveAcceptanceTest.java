package com.undyingdominion.persistence;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.Unit;
import com.undyingdominion.story.Campaign;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * After the swap to the next arc, a save is the next arc's: its folder, title and fingerprint, so
 * resuming it resumes the next arc (docs/design/modes.md §12.2). A single-mode {@code --campaign} server.
 */
class NextArcSaveAcceptanceTest {

    @TempDir
    Path dir;

    private Dominion dominion;
    private final List<TestSocket> clients = new ArrayList<>();

    @AfterEach
    void stop() {
        clients.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    @Test
    void savesAfterTheSwapNameTheNextArcAndResumeIntoIt() throws Exception {
        Path arcs = copyTheArcs();
        String db = dir.resolve("saves.db").toString();
        dominion = raise("-p", "0", "--campaign", arcs.resolve("first").toString(), "--db", db, "--seed", "4");
        TestSocket vesper = join("Vesper");
        vesper.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        dominion.server().runOnLoop(() -> dominion.story().jumpTo(2));
        vesper.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        dominion.server().runOnLoop(() -> dominion.server().engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("ARC_WARDEN"))
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
        vesper.awaitType("story", m -> m.getString("kind").equals("finale"));

        vesper.send("{\"command\":\"next-arc\"}");

        vesper.awaitNotice("Autosaved: chapter 1, The Road.");
        SaveGame autosave = new SqliteSaveDao(Path.of(db)).read(SaveService.AUTOSAVE).orElseThrow();
        Campaign second = Campaign.load(arcs.resolve("second"));
        assertEquals(arcs.resolve("second").toAbsolutePath().normalize(), Path.of(autosave.campaignFolder()).normalize());
        assertEquals("A Second Arc", autosave.campaignTitle());
        assertEquals(CampaignFingerprint.of(second), autosave.fingerprint());

        vesper.send("{\"command\":\"save\",\"name\":\"road\"}");
        vesper.awaitNotice("Saved \"road\": chapter 1, The Road.");
        vesper.abort();
        dominion.close();
        dominion = raise("-p", "0", "--resume", "road", "--db", db);

        TestSocket back = join("Someone");
        back.awaitNotice("Resumed \"road\": chapter 1, The Road. You are Vesper. Press P to carry on.");
        JSONObject state = back.awaitState(m -> m.has("story"));
        assertEquals("A Second Arc", state.getJSONObject("story").getString("campaign"));
    }

    @Test
    void aCampaignsNextLineLeavesItsFingerprintAsItWas() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/trial/campaign.json").toURI()).getParent();
        Path trial = dir.resolve("trial");
        Files.createDirectories(trial.resolve("maps"));
        for (String file : List.of("campaign.json", "maps/yard.properties", "maps/hall.properties")) {
            Files.copy(source.resolve(file), trial.resolve(file));
        }
        String before = CampaignFingerprint.of(Campaign.load(trial));

        String json = Files.readString(trial.resolve("campaign.json"));
        Files.writeString(trial.resolve("campaign.json"),
                json.replace("\"title\": \"A Trial Campaign\",", "\"title\": \"A Trial Campaign\",\n  \"next\": \"../arc2\","));

        assertEquals(before, CampaignFingerprint.of(Campaign.load(trial)),
                "naming the arc that follows changes nothing a save rebuilds onto, so saves made before it still resume");
    }

    /** Both arcs of the {@code campaigns/arcs} fixture, side by side in {@code dir/arcs}. */
    private Path copyTheArcs() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/arcs/first/campaign.json").toURI()).getParent().getParent();
        Path arcs = dir.resolve("arcs");
        for (String file : List.of("first/campaign.json", "first/maps/yard.properties",
                "second/campaign.json", "second/maps/yard.properties", "second/maps/hall.properties")) {
            Files.createDirectories(arcs.resolve(file).getParent());
            Files.copy(source.resolve(file), arcs.resolve(file));
        }
        return arcs;
    }

    private Dominion raise(String... args) throws Exception {
        return Dominion.raise(ServerOptions.parse(args));
    }

    private TestSocket join(String name) {
        TestSocket socket = TestSocket.join(dominion.server().port(), name);
        clients.add(socket);
        return socket;
    }
}
