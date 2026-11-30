package com.undyingdominion.net;

import com.undyingdominion.Dominion;
import com.undyingdominion.Logs;
import com.undyingdominion.ServerOptions;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.undyingdominion.LogFilesTest.awaitLine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code POST /log} (docs/design/logging.md §6, §9): what a browser reports lands in client.log, one line per entry. */
class ClientLogAcceptanceTest {

    /** {@code 2026-11-30T17:40:12.345+02:00 INFO  127.0.0.1 k3f9x2 Katlego ws-open {…}}. */
    private static final String CLIENT_LINE =
            "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(Z|[+-]\\d\\d:\\d\\d) (INFO |ERROR) 127\\.0\\.0\\.1 [a-z0-9]{6,16} \\S+ [a-z0-9-]+( .*)?";

    @TempDir
    Path dir;

    private final HttpClient http = HttpClient.newHttpClient();
    private Dominion dominion;
    private Path clientLog;

    @AfterEach
    void stop() {
        if (dominion != null) dominion.close();
        Logs.stop();
    }

    @Test
    void aPostedEntryIsOneLineInClientLogAndNowhereElse() throws Exception {
        raise(true);
        PrintStream real = System.err;
        ByteArrayOutputStream console = new ByteArrayOutputStream();
        System.setErr(new PrintStream(console, true, StandardCharsets.UTF_8));
        int answer;
        try {
            answer = post(body("k3f9x2", "Katlego", entry("info", "ws-open", new JSONObject().put("w", 120))));
        } finally {
            System.setErr(real);
        }
        assertEquals(204, answer);

        String line = awaitLine(clientLog, l -> l.contains(" ws-open"));
        assertTrue(line.matches(CLIENT_LINE), line);
        assertTrue(line.contains(" INFO  127.0.0.1 k3f9x2 Katlego ws-open {\"w\":120}"), line);
        assertFalse(line.contains(" at="), "the entry's own time is close to the server's: " + line);
        assertFalse(console.toString(StandardCharsets.UTF_8).contains("ws-open"), "a client's entry never reaches the console");
        assertFalse(Files.readString(dir.resolve("logs/server.log")).contains("ws-open"), "nor server.log");
    }

    @Test
    void aLineBreakInDataOrTheNameDoesNotSplitTheLine() throws Exception {
        raise(true);
        String forged = "\n2026-11-30T17:40:12.345+02:00 ERROR 10.0.0.9 forged0 Mallory error {}";
        JSONObject data = new JSONObject().put("message", "first\nsecond\r\nthird\u2028fourth\u0085fifth\u0000" + forged);
        assertEquals(204, post(body("k3f9x2", null, entry("error", "error", data))));
        assertEquals(204, post(body("k3f9x2", "Kat\r\nlego\u2029" + forged, entry("info", "joined", null))));

        awaitLine(clientLog, l -> l.contains(" joined"));
        List<String> lines = Files.readAllLines(clientLog);
        assertEquals(2, lines.size(), String.join("\n", lines));
        lines.forEach(line -> assertTrue(line.matches(CLIENT_LINE), line));
        assertTrue(lines.getFirst().contains(" ERROR 127.0.0.1 k3f9x2 - error {\"message\":\"first"), "no name yet is a dash: " + lines.getFirst());
        assertTrue(lines.get(1).contains(" k3f9x2 Kat__lego_"), "a name is one field, its breaks and spaces gone: " + lines.get(1));
    }

    @Test
    void anEntryFromAClockOffByMoreThanTwoSecondsCarriesItsOwnTime() throws Exception {
        raise(true);
        JSONObject entry = entry("info", "page-load", null).put("t", System.currentTimeMillis() - 60_000);
        assertEquals(204, post(body("k3f9x2", "Katlego", entry)));

        String line = awaitLine(clientLog, l -> l.contains(" page-load"));
        assertTrue(line.matches(".* page-load at=\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(Z|[+-]\\d\\d:\\d\\d)"), line);
    }

    @Test
    void dataIsCutAtFiveHundredCharacters() throws Exception {
        raise(true);
        assertEquals(204, post(body("k3f9x2", "Katlego", entry("info", "story", new JSONObject().put("x", "y".repeat(2000))))));

        String line = awaitLine(clientLog, l -> l.contains(" story "));
        assertEquals(500, line.substring(line.indexOf(" story ") + 7).length(), line);
    }

    @Test
    void seventeenKilobytesIsTooLarge() throws Exception {
        raise(true);
        String big = body("k3f9x2", "Katlego", entry("info", "story", new JSONObject().put("x", "y".repeat(17 * 1024))));
        assertEquals(413, post(big));
        assertFalse(Files.exists(clientLog) && Files.readString(clientLog).contains(" story "));
    }

    @Test
    void theSixtyFirstPostInAMinuteIsRefused() throws Exception {
        raise(true);
        String body = body("k3f9x2", "Katlego", entry("info", "ws-open", null));
        for (int i = 1; i <= 60; i++) assertEquals(204, post(body), "post " + i);
        assertEquals(429, post(body));
    }

    @Test
    void theWrongShapeIsABadRequest() throws Exception {
        raise(true);
        JSONObject fine = entry("info", "ws-open", null);
        assertEquals(400, post("not json at all"));
        assertEquals(400, post("[]"));
        assertEquals(400, post(body("K3F9X2", "Katlego", fine)), "the session is lower case");
        assertEquals(400, post(body("k3f9", "Katlego", fine)), "the session is 6 to 16 long");
        assertEquals(400, post(new JSONObject().put("session", "k3f9x2").toString()), "no entries");
        assertEquals(400, post(body("k3f9x2", "Katlego", entry("warn", "ws-open", null))), "level is info or error");
        assertEquals(400, post(body("k3f9x2", "Katlego", entry("info", "Ws Open", null))), "event is [a-z0-9-]");
        assertEquals(400, post(body("k3f9x2", "Katlego", entry("info", "e".repeat(41), null))), "event is at most 40");
        assertEquals(400, post(body("k3f9x2", "Katlego", fine.put("t", "soon"))), "t is a number");
        JSONObject many = new JSONObject().put("session", "k3f9x2").put("entries", new JSONArray());
        for (int i = 0; i < 51; i++) many.getJSONArray("entries").put(entry("info", "ws-open", null));
        assertEquals(400, post(many.toString()), "at most 50 entries");
        assertFalse(Files.exists(clientLog) && !Files.readString(clientLog).isEmpty(), "nothing of a bad post is written");
    }

    @Test
    void withNoLogFolderAPostIsAcceptedAndDropped() throws Exception {
        raise(false);
        assertEquals(204, post(body("k3f9x2", "Katlego", entry("info", "ws-open", null))));
        assertEquals(204, post("not json at all"));
        try (var files = Files.walk(dir)) {
            assertEquals(List.of(), files.filter(p -> p.toString().endsWith(".log")).toList());
        }
    }

    private void raise(boolean files) throws IOException {
        Logs.start(files ? dir.resolve("logs") : null);
        clientLog = dir.resolve("logs/client.log");
        dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "-m", ServerOptions.DEFAULT_MAP, "--no-wild",
                "--no-beacon", "--db", dir.resolve("saves.db").toString()}));
    }

    private int post(String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + dominion.server().port() + "/log"))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static String body(String session, String name, JSONObject... entries) {
        JSONObject body = new JSONObject().put("session", session).put("entries", new JSONArray(List.of(entries)));
        if (name != null) body.put("name", name);
        return body.toString();
    }

    private static JSONObject entry(String level, String event, JSONObject data) {
        JSONObject entry = new JSONObject().put("t", System.currentTimeMillis()).put("level", level).put("event", event);
        if (data != null) entry.put("data", data);
        return entry;
    }
}
