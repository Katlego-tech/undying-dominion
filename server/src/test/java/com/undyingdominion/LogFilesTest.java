package com.undyingdominion;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The server keeps its log on disk where {@code --log-dir} says, and nowhere with {@code none} (docs/design/logging.md §9). */
public class LogFilesTest {

    /** {@code 2026-11-30T17:40:12.345+02:00 INFO  [world] Logger - message}, as §6 draws it. */
    public static final String FILE_LINE = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(Z|[+-]\\d\\d:\\d\\d) [A-Z]{4,5} {1,2}\\[[a-z-]+] \\w+ - .*";

    @TempDir
    Path dir;

    private Dominion dominion;
    private TestSocket socket;

    @AfterEach
    void stop() {
        if (socket != null) socket.abort();
        if (dominion != null) dominion.close();
        Logs.stop();
    }

    @Test
    void aDominionStartedWithALogFolderWritesServerLogWithEachLinesWorldInBrackets() throws IOException {
        Path logs = dir.resolve("logs");
        ServerOptions options = options("--log-dir", logs.toString());
        Logs.start(options.logDir());
        dominion = Dominion.raise(options);

        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");

        Path file = logs.resolve("server.log");
        String joined = awaitLine(file, line -> line.contains("GameServer - Corvin joined the Dominion"));
        assertTrue(joined.matches(FILE_LINE), joined);
        assertTrue(joined.contains(" INFO  [free-for-all] GameServer - "), "the world the join landed in: " + joined);
        String starting = awaitLine(file, line -> line.contains("Dominion - Starting: "));
        assertTrue(starting.contains("[-]"), "start-up happens outside any world: " + starting);
        assertTrue(starting.contains("mode free-for-all") && starting.contains("logs " + logs.toAbsolutePath()), starting);
        awaitLine(file, line -> line.contains("Logs - Logs: " + logs.toAbsolutePath()));

        dominion.close();
        dominion = null;
        awaitLine(file, line -> line.endsWith("Dominion - Stopped"));
    }

    @Test
    void logDirNoneWritesNoFilesAtAll() throws IOException {
        ServerOptions options = options("--log-dir", "none");
        assertNull(options.logDir());
        Logs.start(options.logDir());
        assertNull(Logs.dir());
        dominion = Dominion.raise(options);

        socket = TestSocket.join(dominion.server().port(), "Corvin");
        socket.awaitType("welcome");
        dominion.close();
        dominion = null;

        try (Stream<Path> files = Files.walk(dir)) {
            List<Path> logs = files.filter(p -> p.toString().endsWith(".log")).toList();
            assertEquals(List.of(), logs);
        }
    }

    @Test
    void theDefaultFolderIsLogsBesideTheServer() {
        assertEquals(Path.of("logs"), ServerOptions.parse(new String[0]).logDir());
        assertEquals(Path.of("/data/logs"), ServerOptions.parse(new String[] {"--log-dir", "/data/logs"}).logDir());
    }

    @Test
    void startedAgainTheFilesMoveAndTheOldFolderIsLetGo() throws IOException {
        Path first = dir.resolve("first");
        Path second = dir.resolve("second");
        Logs.start(first);
        Logs.start(second);
        org.slf4j.LoggerFactory.getLogger(LogFilesTest.class).info("after the move");

        awaitLine(second.resolve("server.log"), line -> line.endsWith("LogFilesTest - after the move"));
        assertFalse(Files.readString(first.resolve("server.log")).contains("after the move"));
    }

    private ServerOptions options(String... logArgs) {
        String[] base = {"-p", "0", "-m", ServerOptions.DEFAULT_MAP, "--no-wild", "--no-beacon", "--grace", "0",
                "--db", dir.resolve("saves.db").toString()};
        String[] args = Stream.concat(Stream.of(base), Stream.of(logArgs)).toArray(String[]::new);
        return ServerOptions.parse(args);
    }

    /** The first line of {@code file} that matches, waiting up to five seconds for it to be written. */
    public static String awaitLine(Path file, Predicate<String> match) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (match.test(line)) return line;
                }
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return fail("no matching line in " + file + ":\n" + (Files.exists(file) ? Files.readString(file) : "(no file)"));
    }
}
