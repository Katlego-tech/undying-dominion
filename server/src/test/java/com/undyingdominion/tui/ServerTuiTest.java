package com.undyingdominion.tui;

import com.undyingdominion.Dominion;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.TestSocket;
import com.undyingdominion.net.GameServer;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The dashboard's pause label, for every reason the world can stop (GameServer.currentPause). */
class ServerTuiTest {

    @Test
    void everyPauseReasonHasALabelAndNoneNeedsAName() {
        assertNull(ServerTui.pauseLabel(null));
        assertEquals("by Vesper", ServerTui.pauseLabel(pause("player", "Vesper")));
        assertEquals("by you", ServerTui.pauseLabel(pause("host", "the host")));
        assertEquals("a player is reading", ServerTui.pauseLabel(pause("story", null)));
        assertEquals("waiting for the saved player", ServerTui.pauseLabel(pause("resume", null)));
        assertEquals("everyone is away", ServerTui.pauseLabel(pause("away", null)));
    }

    @Test
    void aMatchsLobbyAndResultsHaveLabels() {
        assertEquals("the match lobby", ServerTui.pauseLabel(pause("lobby", null)));
        assertEquals("the match results", ServerTui.pauseLabel(pause("over", null)));
    }

    @Test
    void anUnknownReasonWithoutANameStillLabelsInsteadOfCrashing() {
        assertEquals("thaw", ServerTui.pauseLabel(pause("thaw", null)));
    }

    @Test
    void containerAndVirtualMachineBridgesAreNeverOfferedAsTheInviteAddress() {
        for (String bridge : List.of("docker0", "br-7ce113a1c528", "virbr0", "veth12ab", "vmnet8", "vboxnet0", "tun0", "wg0", "tailscale0")) {
            assertFalse(ServerTui.invitable(bridge), bridge);
        }
        for (String nic : List.of("wlp1s0", "eth0", "enp3s0", "enx7aa679d12603", "wlan0")) {
            assertTrue(ServerTui.invitable(nic), nic);
        }
    }

    @Test
    void theInviteLinkFollowsTheAddressWhenTheNetworkChanges() {
        ArrayDeque<String> addresses = new ArrayDeque<>(List.of("192.168.26.147", "10.1.1.140"));
        long[] now = {0};
        Supplier<String> link = ServerTui.inviteLink(addresses::poll, 5000, () -> now[0]);

        assertEquals("http://192.168.26.147:5000", link.get());
        now[0] += 1_000_000_000L;
        assertEquals("http://192.168.26.147:5000", link.get(), "looked up again only every few seconds");
        now[0] += 5_000_000_000L;
        assertEquals("http://10.1.1.140:5000", link.get());
        now[0] += 5_000_000_000L;
        assertNull(link.get(), "no network, no link");
    }

    @Test
    void aFrameThatThrowsIsLoggedOnceAndTheNextOneStillDraws() {
        List<String> logged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Runnable broken = () -> { throw new IllegalStateException("a unit off the map"); };

        assertFalse(ServerTui.drawSafely(broken, logged::add, seen));
        assertFalse(ServerTui.drawSafely(broken, logged::add, seen));
        int[] drawn = {0};
        assertTrue(ServerTui.drawSafely(() -> drawn[0]++, logged::add, seen));

        assertEquals(1, drawn[0], "the dashboard carries on");
        assertEquals(List.of("The dashboard skipped a frame: java.lang.IllegalStateException: a unit off the map"), logged,
                "the same failure is logged once, not ten times a second");
    }

    private static JSONObject pause(String reason, String by) {
        return new JSONObject().put("reason", reason).put("by", by == null ? JSONObject.NULL : by);
    }

    @Test
    void aWorldIsLabelledByItsModeAndWhoIsInIt() {
        WorldSnapshot.PlayerRow lin = new WorldSnapshot.PlayerRow(1, "Lin", "#5eead4", 1, 0, 0, 10, 0, 10, 0, 0, 0, true, false);

        WorldSnapshot.PlayerRow vesper = new WorldSnapshot.PlayerRow(2, "Vesper", "#f472b6", 1, 0, 0, 10, 0, 10, 0, 0, 0, true, false);
        WorldSnapshot.PlayerRow corvin = new WorldSnapshot.PlayerRow(3, "Corvin", "#93c5fd", 1, 0, 0, 10, 0, 10, 0, 0, 0, true, false);

        assertEquals("Free-for-all 1", ServerTui.worldLabel("free-for-all", List.of(lin)));
        assertEquals("Free-for-all 0", ServerTui.worldLabel("free-for-all", List.of()));
        assertEquals("Match 3", ServerTui.worldLabel("match", List.of(lin, vesper, corvin)));
        assertEquals("Match 0", ServerTui.worldLabel("match", List.of()), "an empty lobby");
        assertEquals("Campaign · Lin", ServerTui.worldLabel("campaign", List.of(lin)));
        assertEquals("Campaign · starting", ServerTui.worldLabel("campaign", List.of()), "before its player is in");
    }

    @TempDir
    Path dir;

    @Test
    void onAHubTheDashboardWatchesTheMatchWorldsPausedLobbyAndItsHeadline() throws Exception {
        Path campaign = trialCampaign();
        Dominion dominion = Dominion.raise(ServerOptions.parse(new String[] {"-p", "0", "--no-beacon", "--no-wild",
                "--grace", "0", "--db", dir.resolve("hub.db").toString(), "--campaign-folder", campaign.toString(),
                "--match-minutes", "1"}));
        List<TestSocket> sockets = new ArrayList<>();
        try {
            GameServer matchWorld = dominion.hub().matchWorld();
            AtomicReference<WorldSnapshot> lobby = ServerTui.watchWorld(dominion, matchWorld);
            for (String name : List.of("Vesper", "Corvin")) {
                TestSocket socket = TestSocket.open(dominion.server().port());
                sockets.add(socket);
                socket.send(new JSONObject().put("command", "join").put("name", name).put("mode", "match"));
                socket.awaitType("welcome");
            }
            TestSocket lin = TestSocket.open(dominion.server().port());
            sockets.add(lin);
            lin.send(new JSONObject().put("command", "join").put("name", "Lin").put("mode", "campaign"));
            lin.awaitType("welcome");

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (lobby.get().players().size() < 2) {
                if (System.nanoTime() > deadline) fail("the paused lobby's snapshot never listed its players");
                Thread.sleep(25);
            }
            assertEquals("lobby", matchWorld.pause().getString("reason"), "taken while the lobby is paused");
            assertEquals("Match 2", ServerTui.worldLabel(matchWorld.mode(), lobby.get().players()));

            List<GameServer> worlds = ServerTui.worldsOf(dominion);
            assertEquals(List.of("free-for-all", "match", "campaign"), worlds.stream().map(GameServer::mode).toList(),
                    "the Worlds line's order");
            assertTrue(ServerTui.headlineOf(dominion, matchWorld).startsWith("Match · lobby · 1:00 · "),
                    ServerTui.headlineOf(dominion, matchWorld));
            assertNull(ServerTui.headlineOf(dominion, dominion.server()), "no headline while the free-for-all is drawn");
            assertNull(ServerTui.headlineOf(dominion, worlds.get(2)), "nor a campaign world");
        } finally {
            sockets.forEach(TestSocket::abort);
            dominion.close();
        }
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
