package com.undyingdominion;

import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.PlayerState;
import com.undyingdominion.game.Roster;
import com.undyingdominion.match.MatchDirector;
import com.undyingdominion.match.MatchRules;
import com.undyingdominion.net.Beacon;
import com.undyingdominion.net.Gateway;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.persistence.SaveService;
import com.undyingdominion.persistence.SaveDao;
import com.undyingdominion.persistence.SqliteMatchDao;
import com.undyingdominion.persistence.SqliteBestTimes;
import com.undyingdominion.persistence.SqliteSaveDao;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.StoryDirector;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.MapConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.function.LongSupplier;

/**
 * One running world: the server hosting it, the saves it can make and, for a campaign, the director
 * telling its story. {@code story} is null in a free-for-all. {@code beacon} is null with {@code --no-beacon}.
 * {@code hub} is set on a plain start, where {@code server} is the free-for-all among every mode
 * (docs/design/modes.md); it is null on a single-mode server. {@code match} is set with {@code --match}
 * (docs/design/matches.md), and null otherwise; a hub's own match world is the hub's ({@link Hub#matchWorld}).
 */
public record Dominion(GameServer server, StoryDirector story, SaveService saves, Beacon beacon, Hub hub,
                       MatchDirector match) {

    private static final Logger log = LoggerFactory.getLogger(Dominion.class);

    /** Loads the map or campaign, builds the engine and opens the server. Throws if the port cannot be taken. */
    public static Dominion raise(ServerOptions options) throws IOException {
        return raise(options, System::nanoTime);
    }

    /** As above, timing rejoin grace periods by {@code nanoClock}, so tests can move time on. */
    public static Dominion raise(ServerOptions options, LongSupplier nanoClock) throws IOException {
        Random random = options.seed() == null ? new Random() : new Random(options.seed());
        SaveDao dao = new SqliteSaveDao(Path.of(options.database()));
        GameEngine engine;
        StoryDirector story = null;
        MatchDirector match = null;
        SaveService.Resumed resumed = null;
        if (options.resume() != null) {
            resumed = SaveService.resume(dao, options.resume());
            story = resumed.director();
            engine = story.firstEngine();
        } else if (options.campaignFolder() != null) {
            story = new StoryDirector(Campaign.load(Path.of(options.campaignFolder())), random);
            engine = story.firstEngine();
        } else if (options.matchMinutes() > 0) {
            match = new MatchDirector(MapConfig.load(options.mapLocation()), MatchRules.of(options.matchMinutes(), options.teams()),
                    new SqliteMatchDao(Path.of(options.database())), mapName(options.mapLocation()), random);
            engine = match.firstEngine();
        } else {
            GameMap map = MapConfig.load(options.mapLocation());
            // Nobody in a free-for-all can raise the dead, so they leave no corpses.
            GameRules rules = GameRules.defaults().corpses(false);
            if (!options.wildCreatures()) rules.maxNeutrals(0);
            engine = new GameEngine(map, rules, random);
        }

        GameServer server = new GameServer(engine, options.maxPlayers(), Duration.ofSeconds(options.graceSeconds()), nanoClock);
        if (story == null) server.offerCommanders(Roster.builtIn());
        else server.mode("campaign");
        if (match != null) server.mode("match");
        if (resumed != null) holdSeatFor(server, resumed);
        if (match != null) match.attach(server);
        // A hub's own match world (docs/design/modes.md §11.2), on the default map, its lobby paused till players gather.
        MatchDirector hubMatch = null;
        GameServer matchWorld = null;
        if (options.hub() && options.hubMatchMinutes() > 0) {
            Random matchRandom = options.seed() == null ? new Random() : new Random(options.seed() + 1);
            hubMatch = new MatchDirector(MapConfig.load(ServerOptions.DEFAULT_MAP), MatchRules.of(options.hubMatchMinutes()),
                    new SqliteMatchDao(Path.of(options.database())), mapName(ServerOptions.DEFAULT_MAP), matchRandom);
            matchWorld = new GameServer(hubMatch.firstEngine(), options.maxPlayers(), Duration.ofSeconds(options.graceSeconds()),
                    nanoClock).mode("match");
            matchWorld.offerCommanders(Roster.builtIn());
            // Directed before it is served or steps, so no join, step or GET /modes finds it without its director.
            hubMatch.attach(matchWorld);
        }
        Hub hub = options.hub()
                ? new Hub(server, matchWorld, hubMatch, Hub.campaignIn(options.hubCampaignFolder()), dao, options.maxCampaigns(),
                        Duration.ofSeconds(options.graceSeconds()), nanoClock)
                : null;
        try {
            if (hub == null) {
                server.start(options.port());
            } else {
                Gateway gateway = new Gateway(hub);
                gateway.start(options.port());
                server.servedBy(gateway);
                server.startLoop();
                if (matchWorld != null) {
                    matchWorld.servedBy(gateway);
                    matchWorld.startLoop();
                }
            }
        } catch (RuntimeException e) {
            if (hub != null) hub.close();
            server.stop();
            throw e;
        }
        if (story != null) {
            // A campaign's best times live in the save database, beside the saves.
            story.setBestTimes(new SqliteBestTimes(Path.of(options.database())));
            story.attach(server);
        }
        SaveService saves = new SaveService(server, story, dao);
        server.setSaveHandler((playerId, name, force) -> saves.save(name, force, message -> {
            Player player = server.engine().getPlayer(playerId);
            if (player != null) player.notice(message);
        }));
        if (story != null) {
            // Each new chapter is saved once its players have been joined into the new world.
            story.onChapterBegins(chapter -> server.runAfterStep(() -> saves.autosave(message ->
                    server.engine().getPlayers().forEach(player -> player.notice(message)))));
        }
        Path logs = Logs.dir();
        log.info("Starting: port {}, mode {}, db {}, logs {}", server.port(), modeName(options),
                Path.of(options.database()).toAbsolutePath().normalize(), logs == null ? "none" : logs);
        return new Dominion(server, story, saves, announce(options, server, hub), hub, match);
    }

    /** The mode the start-up line names: {@code hub}, {@code campaign}, {@code match} or {@code free-for-all}. */
    static String modeName(ServerOptions options) {
        if (options.hub()) return "hub";
        if (options.campaignFolder() != null || options.resume() != null) return "campaign";
        return options.matchMinutes() > 0 ? "match" : "free-for-all";
    }

    /** A map's name from where it was loaded: {@code arena} for {@code classpath:/maps/arena.properties}. */
    static String mapName(String location) {
        String file = location.substring(Math.max(location.lastIndexOf('/'), location.lastIndexOf(':')) + 1);
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }

    /** What the LAN beacon says now, naming the host {@code host}. */
    public String beaconPayload(String host) {
        return beaconPayload(host, server, hub);
    }

    /** A hub offers its modes and counts every world; a single-mode server names its one mode and counts its own seats. */
    private static String beaconPayload(String host, GameServer server, Hub hub) {
        return hub == null
                ? Beacon.payload(host, server.port(), List.of(server.mode()), server.joinedCount(), server.capacity())
                : Beacon.payload(host, server.port(), hub.beaconModes(), hub.players(), hub.capacity());
    }

    /** Starts the LAN beacon the Android app listens for, unless it's turned off. A refused socket costs only the beacon. */
    private static Beacon announce(ServerOptions options, GameServer server, Hub hub) {
        if (!options.beacon()) return null;
        String host = hostName();
        try {
            return Beacon.start(options.beaconPort(), Beacon::targets, () -> beaconPayload(host, server, hub));
        } catch (SocketException e) {
            log.warn("No LAN beacon: {}. Players can still type the address.", e.getMessage());
            return null;
        }
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "Dominion";
        }
    }

    /** Keeps the saved player's seat for the first join, and greets them once they have taken it. */
    static void holdSeatFor(GameServer server, SaveService.Resumed resumed) {
        PlayerState saved = resumed.save().engine().players().getFirst();
        server.holdSeat(saved.id(), saved.name());
        String greeting = "Resumed \"" + resumed.save().name() + "\": chapter " + resumed.director().chapterNumber()
                + ", " + resumed.director().current().title() + ". You are " + saved.name() + ". Press P to carry on.";
        server.addJoinListener(playerId -> {
            if (playerId != saved.id()) return;
            server.runOnLoop(() -> {
                Player player = server.engine().getPlayer(playerId);
                if (player != null) player.notice(greeting);
            });
        });
    }

    /** The current world. In a campaign it changes from chapter to chapter. */
    public GameEngine engine() {
        return server.engine();
    }

    public GameMap map() {
        return server.engine().getMap();
    }

    public void close() {
        if (beacon != null) beacon.close();
        if (hub != null) hub.close();
        server.stop();
        server.awaitStopped();
        if (saves != null) saves.finishWrites();
        log.info("Stopped");
    }
}
