package com.undyingdominion.tui;

import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.screen.TerminalScreen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;
import com.googlecode.lanterna.terminal.Terminal;
import com.googlecode.lanterna.terminal.ansi.UnixLikeTerminal;
import com.undyingdominion.Dominion;
import com.undyingdominion.Hub;
import com.undyingdominion.ServerOptions;
import com.undyingdominion.game.Player;
import com.undyingdominion.match.MatchDirector;
import com.undyingdominion.net.AdminConsole;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.story.StoryDirector;
import org.json.JSONObject;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Runs a Dominion with the full-screen dashboard in the terminal that started it. */
public final class ServerTui {

    private static final long FRAME_MILLIS = 100;

    private ServerTui() {
    }

    public static void run(ServerOptions options) throws IOException, InterruptedException {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        InputStream realIn = System.in;
        LogBuffer log = new LogBuffer(500);

        Terminal terminal = new DefaultTerminalFactory(realOut, realIn, StandardCharsets.UTF_8)
                .setForceTextTerminal(true)
                .setUnixTerminalCtrlCBehaviour(UnixLikeTerminal.CtrlCBehaviour.TRAP)
                .createTerminal();
        Screen screen = new TerminalScreen(terminal);

        // From here on, logging lands in the dashboard instead of on top of it.
        PrintStream captured = log.stream();
        System.setOut(captured);
        System.setErr(captured);

        Dominion dominion;
        try {
            dominion = Dominion.raise(options);
        } catch (IOException | RuntimeException e) {
            System.setOut(realOut);
            System.setErr(realErr);
            realErr.println("Could not raise the Dominion: " + e.getMessage());
            log.tail(5).forEach(realErr::println);
            System.exit(1);
            return;
        }

        GameServer server = dominion.server();
        Hub hub = dominion.hub();
        int port = server.port();
        AtomicReference<Boolean> running = new AtomicReference<>(true);

        // On a hub every world gets its own snapshot and console, made when the world is first seen;
        // the dashboard draws and acts on whichever one [ and ] have chosen (docs/design/modes.md §7).
        Supplier<List<GameServer>> worlds = () -> worldsOf(dominion);
        Map<GameServer, AtomicReference<WorldSnapshot>> snapshots = new ConcurrentHashMap<>();
        Map<GameServer, AdminConsole> consoles = new HashMap<>();
        WorldWatch<GameServer> watch = new WorldWatch<>();
        Function<GameServer, AtomicReference<WorldSnapshot>> snapshotOf = world ->
                snapshots.computeIfAbsent(world, w -> watchWorld(dominion, w));
        Function<GameServer, AdminConsole> consoleOf = world -> consoles.computeIfAbsent(world, w ->
                consoleFor(dominion, w, captured, () -> running.set(false)));
        Supplier<String> lanUrl = inviteLink(ServerTui::lanAddress, port, System::nanoTime);

        Dashboard[] holder = new Dashboard[1];
        Dashboard dashboard = new Dashboard(dominion.map(), mapName(options), port, options.maxPlayers(), lanUrl, log,
                new Dashboard.Actions() {
                    @Override
                    public void purge(int playerId, String name) {
                        // Ids repeat across worlds; if the drawn world closed under the prompt, the name won't match.
                        GameServer world = watch.current(worlds.get());
                        world.runOnLoop(() -> {
                            Player player = world.engine().getPlayer(playerId);
                            if (player != null && player.getName().equals(name)) {
                                world.disconnect(playerId, "Purged by the Dominion's keeper");
                            } else {
                                log.add(name + " is no longer in the world drawn; nobody was purged.");
                            }
                        });
                    }

                    @Override
                    public void openInBrowser() {
                        holder[0].flash(openBrowser("http://localhost:" + port));
                    }

                    @Override
                    public void command(String line) {
                        consoleOf.apply(watch.current(worlds.get())).handle(line);
                    }

                    @Override
                    public void quit() {
                        running.set(false);
                    }

                    @Override
                    public void cycleWorld(int delta) {
                        GameServer world = watch.cycle(worlds.get(), delta);
                        holder[0].flash("Watching " + worldLabel(world.mode(), snapshotOf.apply(world).get().players()) + ".");
                    }
                });
        holder[0] = dashboard;
        String invite = lanUrl.get();
        log.add("The Dominion is open on port " + port + ". Players join at http://localhost:" + port
                + (invite == null ? "" : " or " + invite));

        screen.startScreen();
        screen.setCursorPosition(null);
        Set<String> failedFrames = new HashSet<>();
        try {
            while (running.get()) {
                KeyStroke key;
                while ((key = screen.pollInput()) != null) {
                    dashboard.handle(key);
                }
                List<GameServer> all = worlds.get();
                snapshots.keySet().retainAll(all);
                consoles.keySet().retainAll(all);
                GameServer drawn = watch.current(all);
                if (hub != null) {
                    dashboard.setWorlds(all.stream().map(w -> worldLabel(w.mode(), snapshotOf.apply(w).get().players())).toList(),
                            all.indexOf(drawn));
                }
                dashboard.setSnapshot(snapshotOf.apply(drawn).get());
                dashboard.setCapacity(drawn.capacity());
                dashboard.setPaused(pauseLabel(drawn.pause()));
                // Read each frame, not from the snapshot: the lobby and results are paused, and a paused world doesn't tick.
                dashboard.setHeadline(headlineOf(dominion, drawn));
                // A drawing bug skips the frame; a terminal that's gone (IOException) closes the Dominion as before.
                drawSafely(() -> {
                    try {
                        screen.doResizeIfNecessary();
                        dashboard.draw(screen);
                        screen.refresh();
                    } catch (IOException e) {
                        running.set(false);
                    }
                }, log::add, failedFrames);
                Thread.sleep(FRAME_MILLIS);
            }
        } finally {
            screen.stopScreen();
            System.setOut(realOut);
            System.setErr(realErr);
            dominion.close();
            realOut.println("The Dominion is closed.");
        }
        System.exit(0);
    }

    /** Every world the dashboard can draw, in the Worlds line's order: on a hub the free-for-all, the match world, the campaigns. */
    static List<GameServer> worldsOf(Dominion dominion) {
        return dominion.hub() == null ? List.of(dominion.server()) : dominion.hub().worlds();
    }

    /**
     * The latest snapshot of {@code world} for the dashboard, kept current from now on. A match world is
     * taken from its steps, since its lobby and results are paused and never tick; every other world from
     * every second tick, with a campaign's chapter.
     */
    static AtomicReference<WorldSnapshot> watchWorld(Dominion dominion, GameServer world) {
        StoryDirector story = world == dominion.server() ? dominion.story()
                : dominion.hub() == null ? null : dominion.hub().storyOf(world);
        AtomicReference<WorldSnapshot> latest = new AtomicReference<>(WorldSnapshot.EMPTY);
        if ("match".equals(world.mode())) {
            int[] steps = {0};
            world.addStepListener(() -> {
                if (steps[0]++ % 2 == 0) latest.set(WorldSnapshot.of(world.engine(), world.lastTickMillis(), null, world::isAway));
            });
        } else {
            world.addTickListener(e -> {
                if (e.getTick() % 2 == 0) latest.set(WorldSnapshot.of(e, world.lastTickMillis(),
                        story == null ? null : story.headline(), world::isAway));
            });
        }
        return latest;
    }

    /**
     * The console the dashboard's {@code :} types into while {@code world} is drawn: its own story and
     * saves and, on a hub, the match world for {@code start} and {@code results} (docs/design/modes.md §11.7).
     */
    public static AdminConsole consoleFor(Dominion dominion, GameServer world, PrintStream out, Runnable onQuit) {
        Hub hub = dominion.hub();
        boolean own = world == dominion.server();
        return new AdminConsole(world, InputStream.nullInputStream(), out, onQuit)
                .withStory(own ? dominion.story() : hub == null ? null : hub.storyOf(world))
                .withSaves(own ? dominion.saves() : hub == null ? null : hub.savesOf(world))
                .withMatchWorld(hub == null ? null : hub.matchWorld());
    }

    /**
     * The header's match headline while {@code drawn} is drawn: a {@code --match} server's always, a hub's
     * only while its match world is the one drawn (as a campaign shows its chapter); null otherwise.
     */
    static String headlineOf(Dominion dominion, GameServer drawn) {
        MatchDirector match = dominion.hub() == null ? dominion.match() : dominion.hub().matchOf(drawn);
        return match == null ? null : match.headline();
    }

    /**
     * The header's word for why the world is stopped, or null while it runs. Only a player's pause
     * has a name in {@code by}; every other reason is labelled without one, so a pause with no person
     * behind it (a resumed save waiting, everyone away) can never take the dashboard down.
     */
    static String pauseLabel(JSONObject pause) {
        if (pause == null) return null;
        String reason = pause.optString("reason", "");
        return switch (reason) {
            case "host" -> "by you";
            case "player" -> "by " + pause.optString("by", "a player");
            case "story" -> "a player is reading";
            case "resume" -> "waiting for the saved player";
            case "away" -> "everyone is away";
            case "lobby" -> "the match lobby";
            case "over" -> "the match results";
            default -> reason;
        };
    }

    /**
     * A world's name on the dashboard, by its mode: {@code Free-for-all 2} and {@code Match 3} by how many
     * are in them, or {@code Campaign · Lin} after the player in it.
     */
    static String worldLabel(String mode, List<WorldSnapshot.PlayerRow> players) {
        return switch (mode) {
            case "free-for-all" -> "Free-for-all " + players.size();
            case "match" -> "Match " + players.size();
            default -> "Campaign · " + (players.isEmpty() ? "starting" : players.getFirst().name());
        };
    }

    private static String mapName(ServerOptions options) {
        String location = options.mapLocation();
        if (options.campaignFolder() != null) return "Campaign";
        if (location.equals(ServerOptions.DEFAULT_MAP)) return "The Sundered Barrow";
        String file = location.substring(location.lastIndexOf('/') + 1);
        return file.replace(".properties", "");
    }

    private static String openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return "Opened " + url + " in your browser.";
            }
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // fall through to telling the keeper the address
        }
        return "No browser available here. Open " + url + " yourself.";
    }

    /**
     * Draws one frame; a frame that throws is skipped, so one bad snapshot can't close the Dominion.
     * Each kind of failure is logged once. Returns whether the frame drew.
     */
    static boolean drawSafely(Runnable frame, Consumer<String> log, Set<String> logged) {
        try {
            frame.run();
            return true;
        } catch (RuntimeException e) {
            String what = e.toString();
            if (logged.add(what)) log.accept("The dashboard skipped a frame: " + what);
            return false;
        }
    }

    /** How often the invite link is looked up again, so it follows the machine onto a new network. */
    private static final long INVITE_REFRESH_NANOS = 5_000_000_000L;

    /** The link other players open, from {@code address}, looked up again every few seconds. */
    static Supplier<String> inviteLink(Supplier<String> address, int port, LongSupplier nanoClock) {
        return new Supplier<>() {
            private String url;
            private long lookedUpAt;
            private boolean looked;

            @Override
            public synchronized String get() {
                long now = nanoClock.getAsLong();
                if (!looked || now - lookedUpAt >= INVITE_REFRESH_NANOS) {
                    String host = address.get();
                    url = host == null ? null : "http://" + host + ":" + port;
                    lookedUpAt = now;
                    looked = true;
                }
                return url;
            }
        };
    }

    /** Container and virtual-machine bridges, and VPN tunnels: a phone on the same Wi-Fi can't reach them. */
    static boolean invitable(String nicName) {
        return !nicName.matches("(docker|br-|virbr|veth|vmnet|vboxnet|tun|tap|wg|tailscale|utun|ppp).*");
    }

    /**
     * This machine's address on the local network, for inviting players, or null if there is none: the
     * address its default route leaves from, else the first one that isn't a bridge.
     */
    static String lanAddress() {
        // Connecting a UDP socket sends nothing; it only asks which local address the route would use.
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(InetAddress.getByAddress(new byte[] {8, 8, 8, 8}), 53);
            InetAddress local = probe.getLocalAddress();
            NetworkInterface nic = local instanceof Inet4Address ? NetworkInterface.getByInetAddress(local) : null;
            // A full-tunnel VPN owns the default route; its address is no use to a phone, so scan instead.
            if (local.isSiteLocalAddress() && nic != null && invitable(nic.getName())) return local.getHostAddress();
        } catch (IOException | RuntimeException ignored) {
            // no default route; fall back to the interfaces
        }
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual() || !invitable(nic.getName())) continue;
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (SocketException | RuntimeException ignored) {
            // no network information; no invite link
        }
        return null;
    }
}
