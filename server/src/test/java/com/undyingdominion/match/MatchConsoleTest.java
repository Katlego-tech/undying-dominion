package com.undyingdominion.match;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.net.AdminConsole;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.tui.ServerTui;
import com.undyingdominion.persistence.MatchDao;
import com.undyingdominion.persistence.SaveStoreException;
import com.undyingdominion.world.MapConfig;
import com.undyingdominion.world.GameMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The host's console in a match Dominion (docs/design/matches.md §6, "Server options and console"):
 * {@code start} and {@code results}, and what both say where no matches are run; on a hub, typed at
 * any world's console (docs/design/modes.md §11.7).
 */
class MatchConsoleTest {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault());

    private GameMap map;
    private GameServer server;
    private final List<MatchResult> recorded = new ArrayList<>();
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private AdminConsole console;

    @BeforeEach
    void setUp() throws IOException {
        map = MapConfig.load("classpath:/maps/arena.properties");
    }

    @TempDir
    Path dir;

    private Dominion dominion;
    private final List<TestSocket> sockets = new ArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop();
        sockets.forEach(TestSocket::abort);
        if (dominion != null) dominion.close();
    }

    @Test
    void helpListsStartAndResults() {
        matchServer(keeping());
        console.handle("help");
        String help = printed();
        assertTrue(help.contains("  start          start the match from the lobby, ready or not"), help);
        assertTrue(help.contains("  results        list the last 10 matches played here, oldest first"), help);
    }

    @Test
    void resultsWithNothingRecordedSaysSo() {
        matchServer(keeping());
        console.handle("results");
        awaitLine("No matches recorded.");
    }

    @Test
    void resultsListTheLastTenOldestFirstWithTheNewestAtTheBottomAndAWinnerOrADraw() {
        matchServer(keeping());
        Instant first = Instant.parse("2026-11-20T18:00:00Z");
        Instant later = Instant.parse("2026-11-28T10:00:00Z");
        Instant last = Instant.parse("2026-11-29T19:30:00Z");
        recorded.add(new MatchResult("arena", "arena", first, 252, "Vesper", List.of(
                new Standing("Vesper", 10, 2, 2, true), new Standing("Corvin", 3, 3, 0, false))));
        for (int i = 0; i < 10; i++) {
            recorded.add(new MatchResult("arena", "arena", later.plusSeconds(3600L * i), 60, "Ilsa",
                    List.of(new Standing("Ilsa", 1, 1, 0, true))));
        }
        recorded.add(new MatchResult("arena", "arena", last, 780, null, List.of(
                new Standing("Corvin", 5, 1, 1, true), new Standing("Vesper", 5, 5, 0, true))));

        console.handle("results");

        String drawn = WHEN.format(last) + " · arena · 13:00 · drawn";
        awaitLine("    Vesper · 5 · 5 kills · 0 commanders · in");
        String out = printed();
        List<String> lines = out.lines().toList();
        assertEquals(10, lines.stream().filter(l -> l.contains(" · arena · ")).count(), "the last 10 only:\n" + out);
        assertTrue(lines.contains("    Corvin · 5 · 1 kill · 1 commander · in"), out);
        assertTrue(lines.contains("    Vesper · 5 · 5 kills · 0 commanders · in"), out);
        assertTrue(!out.contains(WHEN.format(first)), "the oldest of twelve is not listed:\n" + out);
        assertTrue(!out.contains(WHEN.format(later) + " "), "nor the next oldest:\n" + out);
        List<String> headers = lines.stream().filter(l -> l.contains(" · arena · ")).toList();
        assertEquals(WHEN.format(later.plusSeconds(3600)) + " · arena · 1:00 · Ilsa won", headers.getFirst(),
                "oldest of the ten first:\n" + out);
        assertEquals(drawn, headers.getLast(), "newest at the bottom:\n" + out);
        assertEquals("    Vesper · 5 · 5 kills · 0 commanders · in", lines.getLast(), "its standings end the list:\n" + out);
        assertTrue(lines.contains(WHEN.format(later.plusSeconds(3600L * 9)) + " · arena · 1:00 · Ilsa won"), out);
    }

    @Test
    void aWinIsListedWithEveryStandingInOrOut() {
        matchServer(keeping());
        Instant played = Instant.parse("2026-11-28T18:00:00Z");
        recorded.add(new MatchResult("arena", "arena", played, 252, "Vesper", List.of(
                new Standing("Vesper", 10, 2, 2, true), new Standing("Corvin", 3, 3, 0, false))));

        console.handle("results");

        awaitLine(WHEN.format(played) + " · arena · 4:12 · Vesper won");
        List<String> lines = printed().lines().toList();
        assertTrue(lines.contains("    Vesper · 10 · 2 kills · 2 commanders · in"), printed());
        assertTrue(lines.contains("    Corvin · 3 · 3 kills · 0 commanders · out"), printed());
    }

    @Test
    void aTeamMatchIsListedWithItsTeamsAndEachStandingsTeam() {
        matchServer(keeping());
        Instant played = Instant.parse("2026-11-28T18:00:00Z");
        // Saved in score order, as the standings are, so the teams interleave: Vesper, Corvin, Ilse, Brann.
        recorded.add(new MatchResult("arena", "arena", played, 312, "Team Dusk", List.of(
                new Standing("Vesper", 7, 3, 1, true, 1), new Standing("Corvin", 4, 4, 0, false, 2),
                new Standing("Ilse", 2, 2, 0, false, 2), new Standing("Brann", 1, 1, 0, false, 1)), 2));

        console.handle("results");

        String header = WHEN.format(played) + " · arena · 5:12 · teams of 2 · Team Dusk won";
        awaitLine(header);
        List<String> lines = printed().lines().toList();
        assertEquals(List.of(header,
                "    Vesper · Dusk · 7 · 3 kills · 1 commander · in",
                "    Brann · Dusk · 1 · 1 kill · 0 commanders · out",
                "    Corvin · Moss · 4 · 4 kills · 0 commanders · out",
                "    Ilse · Moss · 2 · 2 kills · 0 commanders · out"),
                lines.subList(lines.indexOf(header), lines.indexOf(header) + 5),
                "grouped by team, Dusk (8) before Moss (6), members by score within each:\n" + printed());
    }

    @Test
    void resultsThatCannotBeReadSaySo() {
        matchServer(new MatchDao() {
            @Override public void record(MatchResult result) { }
            @Override public List<MatchResult> recent(int limit) {
                throw new SaveStoreException("The match results could not be read", new SQLException("locked"));
            }
        });
        console.handle("results");
        awaitLine("The results could not be read: The match results could not be read");
    }

    @Test
    void aReadFailureWithNoMessageNamesWhatFailed() {
        matchServer(new MatchDao() {
            @Override public void record(MatchResult result) { }
            @Override public List<MatchResult> recent(int limit) {
                throw new IllegalStateException();
            }
        });
        console.handle("results");
        awaitLine("The results could not be read: IllegalStateException");
        assertTrue(!printed().contains("null"), printed());
    }

    @Test
    void startWithTooFewSaysHowManyAreNeeded() {
        matchServer(keeping());
        server.startLoop();
        console.handle("start");
        awaitLine("A match needs at least 2 commanders");
    }

    @Test
    void withoutMatchesStartAndResultsSaySo() {
        server = new GameServer(new GameEngine(map, GameRules.defaults(), new Random(7)), 4);
        console = console(server);
        console.handle("start");
        console.handle("results");
        assertEquals(List.of("This Dominion is not running matches.", "This Dominion is not running matches."),
                printed().lines().toList());
    }

    // ------------------------------------------------------------------ on a hub (modes.md §11.7)

    @Test
    void onAHubStartTypedAtTheFreeForAllsConsoleStartsTheMatchAndResultsListIt() {
        hub("1");
        console = console(dominion.server()).withMatchWorld(dominion.hub().matchWorld());
        TestSocket vesper = matchJoin("Vesper");
        TestSocket corvin = matchJoin("Corvin");
        vesper.await("both in the lobby", m -> TestSocket.isState(m) && m.has("match")
                && m.getJSONObject("match").getJSONArray("standings").length() == 2);

        console.handle("start");

        awaitLine("The match begins: 1 minute. Each commander rises once.");
        corvin.await("the match running", m -> TestSocket.isState(m) && m.has("match")
                && m.getJSONObject("match").getString("phase").equals("running"));
        assertEquals(0, dominion.server().joinedCount(), "the free-for-all's own world is untouched");
        vesper.send(new JSONObject().put("command", "leave"));
        corvin.awaitNotice("Corvin is the last one standing.");

        console.handle("results");

        awaitLine("    Corvin · 0 · 0 kills · 0 commanders · in");
        assertTrue(printed().lines().anyMatch(l -> l.matches(".* · default · 0:\\d\\d · Corvin won")), printed());
        assertTrue(printed().lines().anyMatch("    Vesper · 0 · 0 kills · 0 commanders · out"::equals), printed());
    }

    @Test
    void onAHubStartAndResultsReachTheMatchWorldFromACampaignWorldsConsole() throws Exception {
        hub("1", trialCampaign().toString());
        TestSocket lin = TestSocket.open(dominion.server().port());
        sockets.add(lin);
        lin.send(new JSONObject().put("command", "join").put("name", "Lin").put("mode", "campaign"));
        lin.awaitType("welcome");
        GameServer campaignWorld = dominion.hub().campaignWorlds().getFirst();
        console = ServerTui.consoleFor(dominion, campaignWorld, new PrintStream(printed, true, StandardCharsets.UTF_8), () -> { });
        TestSocket vesper = matchJoin("Vesper");
        TestSocket corvin = matchJoin("Corvin");
        vesper.await("both in the lobby", m -> TestSocket.isState(m) && m.has("match")
                && m.getJSONObject("match").getJSONArray("standings").length() == 2);

        console.handle("start");

        awaitLine("The match begins: 1 minute. Each commander rises once.");
        vesper.send(new JSONObject().put("command", "leave"));
        corvin.awaitNotice("Corvin is the last one standing.");
        console.handle("results");
        awaitLine("    Vesper · 0 · 0 kills · 0 commanders · out");
        assertTrue(printed().lines().anyMatch(l -> l.matches(".* · default · 0:\\d\\d · Corvin won")), printed());
    }

    @Test
    void onAHubWithNoMatchWorldStartAndResultsSaySo() {
        hub("0");
        console = console(dominion.server()).withMatchWorld(dominion.hub().matchWorld());
        console.handle("start");
        console.handle("results");
        assertEquals(List.of("This Dominion is not running matches.", "This Dominion is not running matches."),
                printed().lines().toList());
    }

    // ------------------------------------------------------------------ helpers

    private void hub(String matchMinutes) {
        hub(matchMinutes, dir.resolve("none").toString());
    }

    private void hub(String matchMinutes, String campaignFolder) {
        try {
            dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--no-beacon", "--no-wild", "--grace", "0",
                    "--db", dir.resolve("hub.db").toString(), "--campaign-folder", campaignFolder,
                    "--match-minutes", matchMinutes}));
        } catch (IOException e) {
            fail("the hub would not start: " + e.getMessage());
        }
    }

    private Path trialCampaign() throws Exception {
        Path source = Path.of(getClass().getResource("/campaigns/trial/campaign.json").toURI()).getParent();
        Path campaign = dir.resolve("trial");
        java.nio.file.Files.createDirectories(campaign.resolve("maps"));
        for (String file : List.of("campaign.json", "maps/yard.properties", "maps/hall.properties")) {
            java.nio.file.Files.copy(source.resolve(file), campaign.resolve(file));
        }
        return campaign;
    }

    private TestSocket matchJoin(String name) {
        TestSocket socket = TestSocket.open(dominion.server().port());
        sockets.add(socket);
        socket.send(new JSONObject().put("command", "join").put("name", name).put("mode", "match"));
        return socket;
    }

    private void matchServer(MatchDao results) {
        MatchDirector director = new MatchDirector(map, MatchRules.of(1), results, "arena", new Random(7));
        server = new GameServer(director.firstEngine(), 4);
        director.attach(server);
        console = console(server);
    }

    private AdminConsole console(GameServer server) {
        return new AdminConsole(server, InputStream.nullInputStream(), new PrintStream(printed, true, StandardCharsets.UTF_8), () -> { });
    }

    /** Newest first, as {@link MatchDao#recent} promises. */
    private MatchDao keeping() {
        return new MatchDao() {
            @Override public void record(MatchResult result) {
                recorded.add(result);
            }
            @Override public List<MatchResult> recent(int limit) {
                List<MatchResult> newest = new ArrayList<>(recorded).reversed();
                return List.copyOf(newest.subList(0, Math.min(limit, newest.size())));
            }
        };
    }

    private String printed() {
        return printed.toString(StandardCharsets.UTF_8);
    }

    private void awaitLine(String line) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (printed().lines().anyMatch(line::equals)) return;
            Thread.onSpinWait();
        }
        fail("the console never printed: " + line + "\n" + printed());
    }
}
