package com.undyingdominion.net;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.StatusEffect;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the protocol spec served at /asyncapi.json true to the server, both ways: every command it
 * documents is understood by a real server, and every field a real server sends is documented,
 * with every documented required field present.
 */
class ProtocolSpecTest {

    private static final Set<String> NOT_UNDERSTOOD =
            Set.of("Unsupported command", "Could not parse arguments", "Join the Dominion first");

    @TempDir
    Path dir;

    private final JSONObject spec = loadSpec();
    private final JSONObject messages = spec.getJSONObject("components").getJSONObject("messages");
    private Dominion dominion;
    private final List<TestSocket> sockets = new ArrayList<>();
    private final Set<String> undocumented = new TreeSet<>();

    @AfterEach
    void stop() {
        sockets.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    @Test
    void everyDocumentedCommandIsUnderstood() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--db", db(), "--no-wild", "--seed", "4"}));
        TestSocket player = socket(example("join"));
        player.awaitType("welcome");

        for (String name : clientMessages()) {
            if (name.equals("join")) continue;
            if (name.equals("ready") || name.equals("team")) continue;  // match servers only: everythingAMatchSendsIsDocumented
            if (name.equals("leave")) {
                // Leaving ends the socket, so it is tried by a player of its own.
                TestSocket leaver = socket(example("join").put("name", "Leaver"));
                leaver.awaitType("welcome");
                leaver.send(example(name));
                assertEquals("Left the Dominion", leaver.awaitClose(), "the documented leave is understood");
                continue;
            }
            TestSocket socket = name.equals("rejoin") ? socket(example(name)) : player;
            if (socket == player) player.send(example(name));
            for (JSONObject reply : socket.collect(300)) {
                if (reply.getString("type").equals("error")) {
                    assertFalse(NOT_UNDERSTOOD.contains(reply.getString("message")),
                            "the server doesn't understand the documented " + name + ": " + reply);
                }
            }
        }
    }

    @Test
    void everythingAFreeForAllSendsIsDocumented() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--db", db(), "--seed", "4"}));
        TestSocket player = socket(example("join"));
        player.send(new JSONObject().put("command", "summon").put("unit", "SHIELDBEARER"));  // the example joins as the Bulwark
        player.awaitState(m -> m.getJSONArray("units").length() > 1);
        player.send(new JSONObject().put("command", "pause"));
        player.awaitState(m -> m.has("paused"));
        player.send(new JSONObject().put("command", "join").put("name", "Again"));
        player.awaitType("error");
        player.collect(300);

        List<JSONObject> received = player.history();
        assertTrue(received.stream().anyMatch(m -> m.getString("type").equals("welcome")), "the welcome is checked too");
        checkAll(received);
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void everythingACampaignSendsIsDocumented() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", trialCampaign().toString()}));
        TestSocket player = socket(example("join"));
        player.awaitType("story");
        player.awaitState(m -> m.has("story"));
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void creatureSkillsAndControlAreDocumented() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", skillsCampaign().toString()}));
        TestSocket player = socket(example("join"));
        JSONObject welcome = player.awaitType("welcome");
        JSONObject tortoise = welcome.getJSONObject("unitTypes").getJSONObject("SHELL_TORTOISE");
        assertTrue(tortoise.getBoolean("controlImmune"));
        assertEquals(3, tortoise.getJSONArray("skills").length());
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));

        int[] boss = new int[1];
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            int owner = player.playerId();
            Unit shell = engine.getUnits().stream().filter(u -> u.getType().name().equals("SHELL_TORTOISE")).findFirst().orElseThrow();
            boss[0] = shell.getId();
            Position at = shell.getPosition();
            engine.spawn(UnitType.SKELETON_WARRIOR, owner, at.offset(1, 0));
            Unit dazed = engine.spawn(UnitType.SKELETON_WARRIOR, owner, at.offset(-4, 3));
            Unit turned = engine.spawn(UnitType.SKELETON_WARRIOR, owner, at.offset(-4, 4));
            long tick = engine.getTick();
            dazed.apply(new StatusEffect(Status.STUNNED, 0, tick + 600, shell.getId()));
            turned.apply(new StatusEffect(Status.CHARMED, 0, tick + 600, shell.getId()));
        });
        player.awaitState(m -> {
            for (Object e : m.getJSONArray("events")) {
                JSONObject event = (JSONObject) e;
                if (event.getString("kind").equals("CAST") && event.getInt("a") == boss[0]) return true;
            }
            return false;
        });
        JSONObject state = player.awaitState(m -> m.getJSONArray("units").toString().contains("\"charmed\""));
        assertTrue(state.getJSONArray("units").toString().contains("\"stunned\""));
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    // #26 (structures-and-flight.md §6 Protocol): a keep's rampart, gates and flyers, as a bot reads them.
    @Test
    void aKeepsRampartStructuresAndFlyersAreDocumented() throws Exception {
        Path keep = Path.of(getClass().getResource("/campaigns/keep/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", keep.toString()}));
        TestSocket player = socket(example("join"));
        JSONObject welcome = player.awaitType("welcome");
        assertTrue(welcome.getJSONObject("map").getJSONArray("obstacles").toString().contains("\"RAMPART\""));
        JSONObject gate = welcome.getJSONObject("unitTypes").getJSONObject("KEEP_GATE");
        assertEquals("GATE", gate.getString("structure"));
        assertEquals("STRUCTURE", gate.getString("look"));
        assertEquals("FLIES", welcome.getJSONObject("unitTypes").getJSONObject("SKY_WATCHER").getString("movement"));
        player.awaitState(m -> m.has("story"));
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
        JSONObject unitType = messages.getJSONObject("welcome").getJSONObject("payload").getJSONObject("properties")
                .getJSONObject("unitTypes").getJSONObject("additionalProperties").getJSONObject("properties");
        for (String field : List.of("movement", "structure", "blocksSight")) {
            assertTrue(unitType.getJSONObject(field).has("description"), "unitTypes." + field + " says what it means");
        }
        assertTrue(unitType.getJSONObject("look").getString("description").contains("STRUCTURE"));
    }

    @Test
    void pickupsAreDocumented() throws Exception {
        Path dunes = Path.of(getClass().getResource("/campaigns/dunes/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", dunes.toString()}));
        TestSocket player = socket(example("join"));
        JSONObject state = player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        assertEquals(3, state.getJSONObject("story").getJSONArray("pickups").length());
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void bestTimesAreDocumented() throws Exception {
        Path dunes = Path.of(getClass().getResource("/campaigns/dunes/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", dunes.toString()}));
        TestSocket player = socket(example("join"));
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        player.collect(500);
        runOnLoop(() -> dominion.engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("SAND_MATRIARCH"))
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
        JSONObject finale = player.awaitType("story", m -> m.getString("kind").equals("finale"));
        assertTrue(finale.has("time"));
        assertTrue(finale.isNull("best"));
        assertTrue(finale.getBoolean("newBest"), "the server's database was read: an empty table, so a first best");
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void aChainsObjectiveMessageIsDocumented() throws Exception {
        Path party = Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", party.toString()}));
        TestSocket player = socket(example("join"));
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        runOnLoop(() -> dominion.story().jumpTo(3));
        player.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 3);
        runOnLoop(() -> dominion.engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("PARTY_STUMP")).limit(2)
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
        JSONObject objective = player.awaitType("story", m -> m.getString("kind").equals("objective"));
        assertEquals(2, objective.getInt("step"));
        player.awaitState(m -> m.getJSONObject("story").getInt("step") == 2);
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void rescueAndDefendGoalsAreDocumented() throws Exception {
        Path party = Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", party.toString()}));
        TestSocket player = socket(example("join"));
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        for (String kind : List.of("RESCUE", "DEFEND")) {
            int chapter = kind.equals("RESCUE") ? 4 : 5;
            runOnLoop(() -> dominion.story().jumpTo(chapter));
            JSONObject story = player.awaitState(m -> m.getJSONObject("story").getInt("chapter") == chapter
                    && m.getJSONObject("story").getJSONObject("goal").getString("kind").equals(kind)).getJSONObject("story");
            assertEquals(1, story.getInt("steps"));
        }
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    /** #22 (allies.md §6 Protocol): an ally's owner −1, a rival team's −2 − team, and a rival's killing blow in DEATH's b. */
    @Test
    void alliesRivalsAndTheirBlowsAreDocumented() throws Exception {
        Path party = Path.of(getClass().getResource("/campaigns/party/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", party.toString()}));
        TestSocket player = socket(example("join"));
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            Position at = engine.getUnit(engine.getPlayers().iterator().next().getNecromancerId()).getPosition();
            List<Position> free = new ArrayList<>();
            for (int dx = 1; dx <= 4 && free.size() < 2; dx++) {
                if (engine.isFree(at.offset(dx, 2))) free.add(at.offset(dx, 2));
            }
            engine.spawn(UnitType.valueOf("PARTY_LANCE"), Unit.rivalOwner(0), free.get(0), Unit.Stance.RIVAL, "PARTY_LORD");
            engine.spawn(UnitType.valueOf("PARTY_GNAWER"), Unit.NEUTRAL, free.get(1)).takeDamage(10_000, Unit.rivalOwner(0));
        });
        JSONObject seen = player.awaitState(m -> owners(m).contains(Unit.ALLY) && owners(m).contains(Unit.rivalOwner(0)));
        assertEquals(0, seen.getJSONObject("story").getJSONArray("rivals").length(), "a chapter with no rivals sends []");
        runOnLoop(() -> dominion.story().jumpTo(2));
        JSONObject race = player.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2).getJSONObject("story");
        assertEquals(List.of(java.util.Map.of("owner", -2, "label", "The Grey Lances"),
                java.util.Map.of("owner", -3, "label", "The Red Hounds")), race.getJSONArray("rivals").toList(),
                "each of the chapter's rivals, in order, by owner and label");
        player.collect(300);
        boolean rivalsBlow = false;
        for (JSONObject m : player.history()) {
            if (!m.getString("type").equals("state")) continue;
            for (Object e : m.getJSONArray("events")) {
                JSONObject event = (JSONObject) e;
                rivalsBlow |= event.getString("kind").equals("DEATH") && event.getInt("b") == Unit.rivalOwner(0);
            }
        }
        assertTrue(rivalsBlow, "a DEATH whose b is rival team 0's");

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
        JSONObject state = messages.getJSONObject("state").getJSONObject("payload").getJSONObject("properties");
        String owner = state.getJSONObject("units").getJSONObject("items").getJSONObject("properties")
                .getJSONObject("owner").getString("description");
        assertTrue(owner.contains("-1 for an ally") && owner.contains("-2 - team"), owner);
        String events = state.getJSONObject("events").getJSONObject("items").getString("description");
        assertTrue(events.contains("DEATH: unit a at x,y, killed by a blow from owner b"), events);
    }

    private static Set<Integer> owners(JSONObject state) {
        Set<Integer> owners = new TreeSet<>();
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) owners.add(units.getJSONObject(i).getInt("owner"));
        return owners;
    }

    @Test
    void theFinaleAndTheNextArcAreDocumented() throws Exception {
        Path first = Path.of(getClass().getResource("/campaigns/arcs/first/campaign.json").toURI()).getParent();
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "--campaign", first.toString()}));
        TestSocket player = socket(example("join"));
        player.awaitState(m -> m.has("story") && !m.getJSONObject("you").isNull("necromancerId"));
        player.send(example("next-arc"));
        assertEquals("The arc isn't finished", player.awaitType("error").getString("message"));
        runOnLoop(() -> dominion.story().jumpTo(2));
        player.awaitState(m -> m.getJSONObject("story").getInt("chapter") == 2);
        runOnLoop(() -> dominion.engine().getUnits().stream()
                .filter(u -> u.getType().name().equals("ARC_WARDEN"))
                .forEach(u -> u.takeDamage(10_000, Unit.NEUTRAL + 1)));
        assertTrue(player.awaitType("story", m -> m.getString("kind").equals("finale")).has("next"));
        player.send(example("next-arc"));
        player.awaitState(m -> m.getJSONObject("story").getString("campaign").equals("A Second Arc"));
        player.collect(300);

        checkAll(player.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void everythingAMatchSendsIsDocumented() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "-m", "classpath:/maps/arena.properties", "--match", "1"}));
        TestSocket unpicked = socket(new JSONObject().put("command", "join").put("name", "Ilsa"));
        unpicked.awaitState(m -> m.has("match"));
        unpicked.send(example("ready"));
        assertEquals("Pick a commander first", unpicked.awaitType("error").getString("message"),
                "the documented ready is understood");
        unpicked.send(example("team"));
        assertEquals("Teams are off in this match", unpicked.awaitType("error").getString("message"),
                "the documented team is understood");
        unpicked.send(example("leave"));
        unpicked.awaitClose();

        TestSocket vesper = socket(example("join").put("name", "Vesper").put("commander", "HEXER"));
        TestSocket corvin = socket(example("join").put("name", "Corvin"));
        vesper.awaitState(m -> m.getJSONObject("match").getJSONArray("standings").length() == 2
                && m.getJSONObject("paused").getString("reason").equals("lobby"));
        vesper.send(example("ready"));
        corvin.send(example("ready"));
        corvin.awaitState(m -> m.getJSONObject("match").getString("phase").equals("running")
                && !m.getJSONObject("you").isNull("necromancerId"));
        corvin.send(example("ready"));
        assertEquals("The match has already begun", corvin.awaitType("error").getString("message"));
        TestSocket late = socket(new JSONObject().put("command", "join").put("name", "Late"));
        assertEquals("A match is under way. Join when it ends", late.awaitType("error").getString("message"));

        // Corvin falls, rises once, and falls for good: the final blow, Corvin out and watching, the results.
        fellCommander(corvin.playerId(), vesper.playerId());
        corvin.awaitNotice("Corvin has fallen. One rise left.");
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            for (int i = 0; i < engine.getRules().respawnTicks() + 10; i++) engine.tick();
        });
        corvin.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        fellCommander(corvin.playerId(), vesper.playerId());
        JSONObject over = vesper.awaitState(m -> m.getJSONObject("match").getString("phase").equals("over")
                && !m.getJSONObject("match").isNull("finalBlow"));
        assertEquals("over", over.getJSONObject("paused").getString("reason"));
        corvin.awaitState(m -> m.getJSONObject("match").getJSONObject("you").getBoolean("out"));
        vesper.collect(300);

        for (TestSocket socket : List.of(unpicked, vesper, corvin, late)) checkAll(socket.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    @Test
    void everythingATeamMatchSendsIsDocumented() throws Exception {
        dominion = Dominion.raise(ServerOptions.parse(new String[] {
                "-p", "0", "--db", db(), "--seed", "4", "-m", "classpath:/maps/arena.properties", "--match", "1", "--teams", "2"}));
        TestSocket vesper = socket(example("join").put("name", "Vesper").put("commander", "HEXER"));
        vesper.awaitType("welcome");
        TestSocket corvin = socket(example("join").put("name", "Corvin").put("commander", "BULWARK"));
        corvin.awaitType("welcome");
        corvin.awaitState(m -> m.getJSONObject("match").getJSONArray("standings").length() == 2
                && m.getJSONObject("match").getJSONObject("you").getInt("team") == 2);
        TestSocket ilsa = socket(example("join").put("name", "Ilsa").put("commander", "SEER"));
        ilsa.awaitState(m -> m.getJSONObject("match").getJSONObject("you").getInt("team") == 3);
        ilsa.send(example("team"));
        ilsa.awaitState(m -> m.getJSONObject("match").getJSONObject("you").getInt("team") == 2);
        vesper.send(example("team"));
        assertEquals("That team is full", vesper.awaitType("error").getString("message"));

        for (TestSocket socket : List.of(vesper, corvin, ilsa)) socket.send(example("ready"));
        corvin.awaitState(m -> m.getJSONObject("match").getString("phase").equals("running")
                && !m.getJSONObject("you").isNull("necromancerId"));
        vesper.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        // Vesper, alone on Dusk, falls twice: Dusk is out and Moss is the last team standing.
        fellCommander(vesper.playerId(), corvin.playerId());
        vesper.awaitNotice("Vesper has fallen. One rise left.");
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            for (int i = 0; i < engine.getRules().respawnTicks() + 10; i++) engine.tick();
        });
        vesper.awaitState(m -> !m.getJSONObject("you").isNull("necromancerId"));
        fellCommander(vesper.playerId(), corvin.playerId());
        JSONObject over = ilsa.awaitState(m -> m.getJSONObject("match").getString("phase").equals("over")
                && !m.getJSONObject("match").isNull("winnerTeam"));
        assertEquals("Team Moss", over.getJSONObject("match").getString("winner"));
        vesper.collect(300);

        for (TestSocket socket : List.of(vesper, corvin, ilsa)) checkAll(socket.history());
        assertTrue(undocumented.isEmpty(), "sent by the server but not in asyncapi.json: " + undocumented);
    }

    // ------------------------------------------------------------------ checking against the schema

    private void checkAll(List<JSONObject> received) {
        assertFalse(received.isEmpty());
        for (JSONObject message : received) {
            String type = message.getString("type");
            assertTrue(serverMessages().contains(type), "an undocumented message type: " + type);
            check(message, messages.getJSONObject(type).getJSONObject("payload"), type);
        }
    }

    /** Walks a value against its schema: its type, const and enum, and every field, noting any the schema doesn't name. */
    private void check(Object value, JSONObject schema, String path) {
        if (schema.has("$ref")) schema = resolve(schema.getString("$ref"));
        if (schema.has("const")) assertEquals(schema.get("const"), value, path + " is not its const");
        if (schema.has("enum")) {
            assertTrue(schema.getJSONArray("enum").toList().contains(value), path + " = " + value + " is not in its enum");
        }
        if (schema.has("type")) {
            Object type = schema.get("type");
            List<Object> allowed = type instanceof JSONArray types ? types.toList() : List.of(type);
            assertTrue(allowed.contains(jsonType(value)), path + " is " + jsonType(value) + ", the spec says " + type);
        }
        if (value instanceof JSONObject object) {
            JSONObject properties = schema.optJSONObject("properties");
            JSONObject additional = schema.optJSONObject("additionalProperties");
            JSONArray required = schema.optJSONArray("required");
            if (required != null) {
                for (int i = 0; i < required.length(); i++) {
                    assertTrue(object.has(required.getString(i)), path + "." + required.getString(i) + " is required but missing");
                }
            }
            for (String key : object.keySet()) {
                JSONObject field = properties != null ? properties.optJSONObject(key) : null;
                if (field == null) field = additional;
                if (field == null) undocumented.add(path + "." + key);
                else check(object.get(key), field, path + "." + key);
            }
        } else if (value instanceof JSONArray array && schema.has("items")) {
            for (int i = 0; i < array.length(); i++) check(array.get(i), schema.getJSONObject("items"), path + "[]");
        }
    }

    /** A local reference such as {@code #/components/schemas/kit}. */
    private JSONObject resolve(String ref) {
        JSONObject at = spec;
        for (String part : ref.substring(2).split("/")) at = at.getJSONObject(part);
        return at;
    }

    private static String jsonType(Object value) {
        if (value == JSONObject.NULL) return "null";
        if (value instanceof JSONObject) return "object";
        if (value instanceof JSONArray) return "array";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof Integer || value instanceof Long) return "integer";
        if (value instanceof Number) return "number";
        return "string";
    }

    // ------------------------------------------------------------------ the spec

    private List<String> clientMessages() {
        return operationMessages("send");
    }

    private List<String> serverMessages() {
        return operationMessages("receive");
    }

    private List<String> operationMessages(String action) {
        List<String> names = new ArrayList<>();
        JSONObject operations = spec.getJSONObject("operations");
        for (String key : operations.keySet()) {
            JSONObject operation = operations.getJSONObject(key);
            if (!operation.getString("action").equals(action)) continue;
            String ref = operation.getJSONArray("messages").getJSONObject(0).getString("$ref");
            names.add(ref.substring(ref.lastIndexOf('/') + 1));
        }
        assertFalse(names.isEmpty(), "no " + action + " operations in the spec");
        return names;
    }

    private JSONObject example(String message) {
        return messages.getJSONObject(message).getJSONArray("examples").getJSONObject(0).getJSONObject("payload");
    }

    private static JSONObject loadSpec() {
        try (InputStream in = ProtocolSpecTest.class.getResourceAsStream("/public/asyncapi.json")) {
            JSONObject spec = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("3.0.0", spec.getString("asyncapi"));
            return spec;
        } catch (Exception e) {
            throw new AssertionError("asyncapi.json could not be read", e);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Fells this player's commander on the loop, the blow credited to {@code byPlayerId}. */
    private void fellCommander(int playerId, int byPlayerId) throws Exception {
        runOnLoop(() -> {
            GameEngine engine = dominion.engine();
            Unit commander = engine.getUnit(engine.getPlayer(playerId).getNecromancerId());
            commander.takeDamage(1_000_000, byPlayerId);
        });
    }

    private void runOnLoop(Runnable work) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        dominion.server().runOnLoop(() -> {
            try {
                work.run();
                done.complete(null);
            } catch (RuntimeException e) {
                done.completeExceptionally(e);
            }
        });
        done.get(8, TimeUnit.SECONDS);
    }

    private TestSocket socket(JSONObject first) {
        TestSocket socket = TestSocket.open(dominion.server().port());
        sockets.add(socket);
        socket.send(first);
        return socket;
    }

    private String db() {
        return dir.resolve("saves.db").toString();
    }

    private Path skillsCampaign() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/skills/campaign.json").toURI()).getParent();
        Path campaign = dir.resolve("skills");
        Files.createDirectories(campaign.resolve("maps"));
        for (String file : List.of("campaign.json", "maps/den.properties")) {
            Files.copy(source.resolve(file), campaign.resolve(file));
        }
        return campaign;
    }

    private Path trialCampaign() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/trial/campaign.json").toURI()).getParent();
        Path campaign = dir.resolve("trial");
        Files.createDirectories(campaign.resolve("maps"));
        for (String file : List.of("campaign.json", "maps/yard.properties", "maps/hall.properties")) {
            Files.copy(source.resolve(file), campaign.resolve(file));
        }
        return campaign;
    }
}
