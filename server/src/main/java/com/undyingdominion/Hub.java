package com.undyingdominion;

import com.undyingdominion.game.Player;
import com.undyingdominion.match.MatchDirector;
import com.undyingdominion.net.Gateway;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.net.ProtocolException;
import com.undyingdominion.net.ProtocolParser;
import com.undyingdominion.persistence.SaveDao;
import com.undyingdominion.persistence.SaveService;
import com.undyingdominion.persistence.SaveSummary;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.StoryDirector;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Every mode at once (docs/design/modes.md): one free-for-all for everyone, one match world with its
 * lobby (§11), and a private campaign world for each player who starts or continues the story, made on
 * demand, autosaved as {@code {player}-auto} when they leave, and closed. The Gateway asks it where
 * each player belongs.
 */
public final class Hub implements Gateway.Router {

    private static final Logger log = LoggerFactory.getLogger(Hub.class);
    /** A campaign world nobody has joined within this long (a refused join, a closed tab) is closed. */
    private static final long UNCLAIMED_SECONDS = 60;

    /** A running campaign world, and the save it continues (null for a new campaign). */
    private record CampaignWorld(GameServer server, StoryDirector story, SaveService saves, String save) {}

    static final String MATCHES_OFF = "Matches are off on this server";

    private final GameServer freeForAll;
    private final GameServer matchWorld;
    private final MatchDirector match;
    private final Campaign campaign;
    private final SaveDao dao;
    private final int maxCampaigns;
    private final Duration grace;
    private final LongSupplier nanoClock;
    private final List<CampaignWorld> campaigns = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService keeper =
            Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().daemon().name("hub-keeper").unstarted(r));

    /** A hub with no match world. {@code campaign} is null when the server has none to offer. */
    public Hub(GameServer freeForAll, Campaign campaign, SaveDao dao, int maxCampaigns, Duration grace, LongSupplier nanoClock) {
        this(freeForAll, null, null, campaign, dao, maxCampaigns, grace, nanoClock);
    }

    /**
     * {@code matchWorld} and the {@code match} directing it are both set, or both null for a hub with no
     * match world. {@code campaign} is null when the server has none to offer.
     */
    public Hub(GameServer freeForAll, GameServer matchWorld, MatchDirector match, Campaign campaign,
               SaveDao dao, int maxCampaigns, Duration grace, LongSupplier nanoClock) {
        if ((matchWorld == null) != (match == null)) {
            throw new IllegalArgumentException("A match world needs its director, and a director its world");
        }
        this.freeForAll = freeForAll;
        this.matchWorld = matchWorld;
        this.match = match;
        this.campaign = campaign;
        this.dao = dao;
        this.maxCampaigns = maxCampaigns;
        this.grace = grace;
        this.nanoClock = nanoClock;
    }

    /** The campaign in {@code folder}, or null (logged) if there's none there or it won't load. */
    public static Campaign campaignIn(Path folder) {
        if (folder == null || !folder.resolve("campaign.json").toFile().isFile()) return null;
        try {
            return Campaign.load(folder);
        } catch (IOException | RuntimeException e) {
            // An error, not a warning: the host set a campaign up and it's broken. The hub still opens for free-for-all.
            log.error("No campaign on this server: {} would not load ({})", folder, e.getMessage());
            return null;
        }
    }

    @Override
    public GameServer forJoin(JSONObject join) throws ProtocolException {
        String mode = join.optString("mode", "free-for-all").trim().toLowerCase();
        return switch (mode) {
            case "free-for-all" -> freeForAll;
            case "campaign" -> campaignWorld(join.optString("name", ""), join.has("save") ? join.optString("save") : null);
            case "match" -> {
                if (matchWorld == null) throw new ProtocolException(MATCHES_OFF);
                yield matchWorld;
            }
            default -> throw new ProtocolException("There is no " + mode + " here");
        };
    }

    /** A new campaign world for this player, or one continuing {@code save}. */
    private synchronized GameServer campaignWorld(String requestedName, String save) throws ProtocolException {
        if (campaign == null) throw new ProtocolException("No campaign on this server");
        // Checked here, before anything is built, so a refused join leaves no world behind it.
        String name = ProtocolParser.validName(requestedName);
        if (save != null && campaigns.stream().anyMatch(c -> save.equals(c.save()))) {
            throw new ProtocolException("\"" + save + "\" is being played right now.");
        }
        if (campaigns.size() >= maxCampaigns) throw new ProtocolException("All the campaign worlds are taken. Try again soon.");

        StoryDirector story;
        SaveService.Resumed resumed = null;
        if (save != null) {
            try {
                resumed = SaveService.resume(dao, save);
            } catch (IllegalArgumentException e) {
                throw new ProtocolException(e.getMessage());
            }
            if (arcTitled(resumed.save().campaignTitle()) == null) {
                throw new ProtocolException("\"" + save + "\" is from another campaign.");
            }
            story = resumed.director();
        } else {
            story = new StoryDirector(campaign, new Random());
        }
        GameServer world = new GameServer(story.firstEngine(), 1, grace, nanoClock).mode("campaign");
        if (resumed != null) Dominion.holdSeatFor(world, resumed);
        story.attach(world);
        SaveService saves = new SaveService(world, story, dao).autosaveAs(freeAutosaveName(name));
        world.setSaveHandler((playerId, saveName, force) -> saves.save(saveName, force, message -> {
            Player player = world.engine().getPlayer(playerId);
            if (player != null) player.notice(message);
        }));
        story.onChapterBegins(chapter -> world.runAfterStep(() -> saves.autosave(message ->
                world.engine().getPlayers().forEach(player -> player.notice(message)))));
        CampaignWorld entry = new CampaignWorld(world, story, saves, save);
        // Its one player gone for good: save where they were, then close the world.
        world.addLeaveListener(playerId -> world.runOnLoop(() -> saves.saveOnLeaving(() -> close(entry))));
        world.startLoop();
        campaigns.add(entry);
        keeper.schedule(() -> {
            if (campaigns.contains(entry) && entry.server().joinedCount() == 0) close(entry);
        }, UNCLAIMED_SECONDS, TimeUnit.SECONDS);
        log.info("A campaign world opened for {}{}", name, save == null ? "" : " from \"" + save + "\"");
        return world;
    }

    /** {@link #autosaveName}, made distinct from every running world's, so two same-named players never share one. */
    private String freeAutosaveName(String player) {
        String base = autosaveName(player);
        String name = base;
        for (int n = 2; isTaken(name); n++) name = base.substring(0, base.length() - "-auto".length()) + "-" + n + "-auto";
        return name;
    }

    private boolean isTaken(String autosave) {
        return campaigns.stream().anyMatch(c -> c.saves().autosaveName().equalsIgnoreCase(autosave));
    }

    /** {@code {player}-auto}, in the letters a save name allows. */
    static String autosaveName(String player) {
        String safe = player.trim().replaceAll("[^A-Za-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
        if (safe.isEmpty()) safe = "player";
        return (safe.length() > 27 ? safe.substring(0, 27) : safe) + "-auto";
    }

    /** Off the world's own loop: stopping it from inside would interrupt the thread doing the stopping. */
    private void close(CampaignWorld entry) {
        if (!campaigns.remove(entry)) return;
        keeper.execute(() -> {
            entry.server().stop();
            entry.server().awaitStopped();
            entry.saves().finishWrites();
            log.info("A campaign world closed{}", entry.save() == null ? "" : " (\"" + entry.save() + "\")");
        });
    }

    @Override
    public List<GameServer> worlds() {
        List<GameServer> all = new ArrayList<>();
        all.add(freeForAll);
        if (matchWorld != null) all.add(matchWorld);
        for (CampaignWorld c : campaigns) all.add(c.server());
        return all;
    }

    @Override
    public GameServer lobby() {
        return freeForAll;
    }

    /** The modes a player can start here, for the LAN beacon: the free-for-all, the campaign if there is one, the match if there is one. */
    public List<String> beaconModes() {
        List<String> modes = new ArrayList<>(List.of("free-for-all"));
        if (campaign != null) modes.add("campaign");
        if (matchWorld != null) modes.add("match");
        return List.copyOf(modes);
    }

    /** Everyone playing on this server, in every world. */
    public long players() {
        return worlds().stream().mapToLong(GameServer::joinedCount).sum();
    }

    /**
     * How many this server can hold: the free-for-all's seats, with a campaign one player per campaign
     * world, and the match world's seats.
     */
    public int capacity() {
        return freeForAll.capacity() + (campaign == null ? 0 : maxCampaigns) + (matchWorld == null ? 0 : matchWorld.capacity());
    }

    /** The hub's match world, or null when it runs none ({@code --match-minutes 0}). */
    public GameServer matchWorld() {
        return matchWorld;
    }

    /** The director running matches in {@code world}: the match world's, or null for any other world. */
    public MatchDirector matchOf(GameServer world) {
        return world != null && world == matchWorld ? match : null;
    }

    /** The story a campaign world is telling, or null for the free-for-all, the match world or a world that has closed. */
    public StoryDirector storyOf(GameServer world) {
        for (CampaignWorld c : campaigns) if (c.server() == world) return c.story();
        return null;
    }

    /** Where a world's saves go: a campaign world's own, or null for the free-for-all, the match world or a world that has closed. */
    public SaveService savesOf(GameServer world) {
        for (CampaignWorld c : campaigns) if (c.server() == world) return c.saves();
        return null;
    }

    /** The campaign worlds running now, for the dashboard. */
    public List<GameServer> campaignWorlds() {
        return campaigns.stream().map(CampaignWorld::server).toList();
    }

    @Override
    public JSONObject modes() {
        JSONArray modes = new JSONArray().put(freeForAll.modeEntry());
        if (campaign == null) {
            modes.put(new JSONObject().put("id", "campaign").put("open", false).put("reason", "No campaign on this server"));
        } else {
            JSONArray saves = new JSONArray();
            for (SaveSummary s : dao.list()) {
                // A save from a later arc this campaign moved on to is listed too, named from its own arc.
                Campaign arc = arcTitled(s.campaignTitle());
                if (arc == null) continue;
                int chapter = Math.max(1, Math.min(s.chapter(), arc.chapters().size()));
                saves.put(new JSONObject().put("name", s.name()).put("campaign", arc.title()).put("chapter", s.chapter())
                        .put("chapterTitle", arc.chapters().get(chapter - 1).title())
                        .put("savedAt", s.savedAt().toString()));
            }
            modes.put(new JSONObject().put("id", "campaign").put("open", true).put("title", campaign.title())
                    .put("chapters", campaign.chapters().size()).put("playing", campaigns.size()).put("saves", saves));
        }
        modes.put(match == null ? new JSONObject().put("id", "match").put("open", false).put("reason", MATCHES_OFF)
                : match.modeEntry());
        return new JSONObject().put("modes", modes);
    }

    /** This server's campaign or one of the arcs after it, by title; null when none is called that. */
    private Campaign arcTitled(String title) {
        for (Campaign arc = campaign; arc != null; arc = arc.next()) {
            if (arc.title().equals(title)) return arc;
        }
        return null;
    }

    public void close() {
        if (matchWorld != null) matchWorld.stop();
        for (CampaignWorld c : campaigns) {
            c.server().stop();
            c.server().awaitStopped();
            c.saves().finishWrites();
        }
        campaigns.clear();
        finishClosing();
        keeper.shutdownNow();
    }

    /** Lets the keeper finish closing any campaign world it has already begun on, so its last save is whole. */
    private void finishClosing() {
        try {
            keeper.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RejectedExecutionException e) {
            log.warn("A campaign world was still closing as the hub shut down", e);
        }
    }
}
