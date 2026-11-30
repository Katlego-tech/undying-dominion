package com.undyingdominion.net;

import com.undyingdominion.Dominion;
import com.undyingdominion.Logs;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.undyingdominion.LogFilesTest.FILE_LINE;
import static com.undyingdominion.LogFilesTest.awaitLine;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server's own new lines (docs/design/logging.md §6): refusals, the host's commands, connections, slow steps. */
class ServerLogLinesTest {

    @TempDir
    Path dir;

    private Dominion dominion;
    private TestSocket socket;
    private Path serverLog;

    @BeforeEach
    void start() throws IOException {
        Logs.start(dir.resolve("logs"));
        serverLog = dir.resolve("logs/server.log");
        dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "-m", ServerOptions.DEFAULT_MAP, "--no-wild",
                "--no-beacon", "--grace", "0", "--db", dir.resolve("saves.db").toString()}));
    }

    @AfterEach
    void stop() {
        if (socket != null) socket.abort();
        if (dominion != null) dominion.close();
        Logs.stop();
    }

    @Test
    void aRefusedCommandLeavesItsLineWithTheReasonThePlayerWasSent() throws IOException {
        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");
        socket.send(new JSONObject().put("command", "pick").put("commander", "NOBODY"));
        String sent = socket.awaitType("error").getString("message");

        String line = awaitLine(serverLog, l -> l.contains("Corvin was refused pick: "));
        assertTrue(line.endsWith("Corvin was refused pick: " + sent), line);
        assertTrue(line.contains(" INFO  [free-for-all] GameServer - "), line);
    }

    @Test
    void aJoinRefusedBeforeASeatIsNamedByItsConnection() throws IOException {
        socket = TestSocket.join(dominion.server().port(), "no\nnewlines allowed here at all");
        socket.awaitType("error");

        String line = awaitLine(serverLog, l -> l.contains(" was refused join: "));
        assertTrue(line.matches(FILE_LINE), line);
        assertTrue(line.contains("GameServer - Connection "), line);
    }

    @Test
    void aClientCannotForgeALineThroughTheCommandItSends() throws IOException {
        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");
        socket.send(new JSONObject().put("command", "bogus\n2026-11-30T17:40:12.345+02:00 ERROR [-] Forged - pwned"));
        socket.awaitType("error");

        String line = awaitLine(serverLog, l -> l.contains("Corvin was refused bogus"));
        assertTrue(line.contains("bogus 2026-11-30t17:40:12.345+02:00 error [-] forged - pwned"), "kept on its line, as read: " + line);
        assertTrue(Files.readAllLines(serverLog).stream().noneMatch(l -> l.startsWith("2026-11-30T17:40:12.345+02:00 ERROR")),
                "the forged text never starts a line of its own");
    }

    @Test
    void aMessageThatIsNotJsonIsAWarning() throws IOException {
        socket = TestSocket.open(dominion.server().port());
        socket.send("this is not json");
        String sent = socket.awaitType("error").getString("message");

        String line = awaitLine(serverLog, l -> l.contains("Unreadable message from "));
        assertTrue(line.contains(" WARN  "), line);
        assertTrue(line.endsWith(": " + GameServer.oneLine(sent)), "the line carries the cause: " + line);
    }

    @Test
    void oneConnectionLoopingBadCommandsCannotFloodTheLog() throws IOException, InterruptedException {
        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");
        for (int i = 0; i < 1000; i++) {
            socket.send(new JSONObject().put("command", "pick").put("commander", "NOBODY"));
        }
        TestSocket other = TestSocket.join(dominion.server().port(), "Mara");
        try {
            other.awaitType("welcome");
            other.send(new JSONObject().put("command", "pick").put("commander", "NOBODY"));
            awaitLine(serverLog, l -> l.contains("Mara was refused pick: "));
            Thread.sleep(500);  // let the rest of the flood be read
            long corvin = Files.readAllLines(serverLog).stream().filter(l -> l.contains("Corvin was refused pick: ")).count();
            assertTrue(corvin >= 1 && corvin <= 21, "refusal lines for one connection: " + corvin);
        } finally {
            other.abort();
        }
    }

    @Test
    void aConsoleCommandLeavesItsLine() throws IOException {
        AdminConsole console = new AdminConsole(dominion.server(), InputStream.nullInputStream(),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), () -> { });
        console.handle("players");

        awaitLine(serverLog, l -> l.endsWith("AdminConsole - Host: players"));
    }

    @Test
    void connectionsOpeningAndClosingAreLogged() throws IOException {
        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");
        String opened = awaitLine(serverLog, l -> l.contains("Gateway - Connection ") && l.contains(" opened from "));
        assertTrue(opened.endsWith(" opened from 127.0.0.1"), opened);
        String session = opened.substring(opened.indexOf("Connection ") + 11, opened.indexOf(" opened"));

        socket.send(new JSONObject().put("command", "leave"));
        socket.awaitClose();
        String closed = awaitLine(serverLog, l -> l.contains("Connection " + session + " closed ("));
        assertTrue(closed.contains("[free-for-all]"), "the close names the world the socket was in: " + closed);
    }

    @Test
    void aSlowStepIsWarnedOfAtMostOnceInTenSeconds() throws IOException, InterruptedException {
        dominion.server().addStepListener(() -> {
            try {
                Thread.sleep(GameServer.SLOW_STEP_MILLIS + 30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        awaitLine(serverLog, l -> l.contains("GameServer - Slow tick "));
        Thread.sleep(1_000);  // several more slow steps

        List<String> slow = Files.readAllLines(serverLog).stream().filter(l -> l.contains("Slow tick")).toList();
        assertEquals(1, slow.size(), String.join("\n", slow));
        assertTrue(slow.getFirst().matches(".* WARN  \\[free-for-all] GameServer - Slow tick \\d+: \\d+ ms"), slow.getFirst());
    }

    @Test
    void aThreadThatDiesUncaughtIsLoggedWithItsStackTrace() throws IOException, InterruptedException {
        Thread doomed = new Thread(() -> {
            throw new IllegalStateException("the bone gave way");
        }, "doomed-thread");
        doomed.start();
        doomed.join();

        String line = awaitLine(serverLog, l -> l.endsWith("Logs - Uncaught on doomed-thread"));
        assertTrue(line.contains(" ERROR "), line);
        awaitLine(serverLog, l -> l.contains("IllegalStateException: the bone gave way"));
    }

    @Test
    void theConsoleLineKeepsItsShortShapeAndFollowsSystemErr() {
        PrintStream real = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            LoggerFactory.getLogger(ServerLogLinesTest.class).info("to the console");
        } finally {
            System.setErr(real);
        }
        String console = captured.toString(StandardCharsets.UTF_8);
        assertTrue(console.matches("\\d\\d:\\d\\d:\\d\\d INFO ServerLogLinesTest - to the console\\R"), console);
        assertFalse(console.contains("["), "no world bracket on the console");
    }
}
