package com.undyingdominion.story;

import com.undyingdominion.game.EngineState;
import com.undyingdominion.game.GameEngine;
import com.undyingdominion.game.GameRules;
import com.undyingdominion.game.Player;
import com.undyingdominion.net.GameServer;
import com.undyingdominion.story.Campaign.Chapter;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

/**
 * Plays a campaign on a server: one chapter at a time, telling the story as it goes. Briefs players as
 * they arrive, passes on what the chapter's triggers say, and when a chapter is won, moves everyone
 * on to the next map. A chapter that is lost starts again. When the last chapter is won and the campaign
 * names a next arc, a player's {@code next-arc} swaps that arc in and begins its first chapter
 * (docs/design/modes.md §12).
 */
public class StoryDirector {

    private static final Logger log = LoggerFactory.getLogger(StoryDirector.class);
    private int secondsBetweenChapters = 10;
    private static final int SECONDS_BEFORE_RETRY = 6;

    /** Refusals of {@code next-arc}, as the player reads them (docs/design/modes.md §12.2). */
    public static final String NO_NEXT_ARC = "There is no next arc";
    public static final String ARC_NOT_FINISHED = "The arc isn't finished";

    /** The arc being played: the one started with, until {@link #nextArc} moves on. Written on the loop thread. */
    private volatile Campaign campaign;
    private final Random random;
    private GameServer server;

    private volatile int index;
    private ChapterRun run;
    private long moveOnAtTick = -1;
    private int moveOnTo;
    /** The engine rebuilt from a save, handed out by {@link #firstEngine()} instead of a fresh one. */
    private GameEngine resumed;

    private final List<IntConsumer> chapterListeners = new CopyOnWriteArrayList<>();

    /** Where best times are kept, or null to keep none. Read and written off the loop. */
    private volatile BestTimes bestTimes;
    /** The current chapter's best before this run, in tenths, once read: null when it has none. Loop thread. */
    private Long bestBefore;
    /** Whether the read of {@link #bestBefore} has come back. Without it the victory shows no best. Loop thread. */
    private boolean bestRead;
    /** Counts the reads begun, so a read that comes back after its chapter has been left is dropped. Loop thread. */
    private int bestReads;
    /** The won chapter's time fields, {@code time}, {@code best}, {@code newBest}, for a player who joins the finale late. */
    private JSONObject clearTime;

    public StoryDirector(Campaign campaign, Random random) {
        this.campaign = campaign;
        this.random = random;
    }

    /** A campaign carrying on from a save, in the chapter it was saved in. */
    public static StoryDirector resume(Campaign campaign, Random random, StoryState story, EngineState engine) {
        StoryDirector director = new StoryDirector(campaign, random);
        Chapter chapter = campaign.chapters().get(story.chapterIndex());
        try {
            director.resumed = GameEngine.rebuild(campaign.loadMap(chapter), rulesFor(chapter), random, engine);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        director.index = story.chapterIndex();
        director.moveOnAtTick = story.moveOnAtTick();
        director.moveOnTo = story.moveOnTo();
        director.run = ChapterRun.rebuild(chapter, director.resumed, random, story.run());
        return director;
    }

    /** Where the campaign has got to. Loop thread only, once attached. */
    public StoryState capture() {
        return new StoryState(index, moveOnAtTick, moveOnTo, run.capture());
    }

    /**
     * Keeps each {@code record} chapter's best time here (docs/design/pickups-records-curse.md §3). Null,
     * the default, keeps none. Call before {@link #attach}.
     */
    public void setBestTimes(BestTimes bestTimes) {
        this.bestTimes = bestTimes;
    }

    /** The engine for the first chapter, before any server exists; or, after {@link #resume}, the rebuilt one. */
    public GameEngine firstEngine() {
        if (resumed != null) return resumed;
        GameEngine engine = engineFor(0);
        run = new ChapterRun(campaign.chapters().get(0), engine, random);
        return engine;
    }

    /** Starts directing once the server is up. */
    public void attach(GameServer server) {
        this.server = server;
        server.addTickListener(engine -> update());
        server.addJoinListener(playerId -> {
            server.sendTo(playerId, message("briefing", current().briefing()));
            // A won arc, resumed or joined late, still offers its way on.
            if (arcWon()) server.sendTo(playerId, withClearTime(messageJson("finale", current().victory())).toString());
        });
        server.setNextArcHandler(this::nextArc);
        readBest();
        publishStatus();
        log.info(openingLine());
    }

    /** The log's first word on the campaign: where it begins, or for a save, where it resumes. */
    public String openingLine() {
        return "Campaign \"" + campaign.title() + "\" "
                + (resumed != null ? "resumes at chapter " + chapterNumber() : "begins with chapter 1") + ": " + current().title();
    }

    public Campaign campaign() { return campaign; }

    /** The generator shared with every chapter's engine, so a save can carry its exact state. */
    public Random random() { return random; }

    /** How long the victory screen stays up before the next chapter. Ten seconds unless changed. */
    public StoryDirector secondsBetweenChapters(int seconds) {
        this.secondsBetweenChapters = seconds;
        return this;
    }

    public Chapter current() {
        return campaign.chapters().get(index);
    }

    public int chapterNumber() {
        return index + 1;
    }

    // ------------------------------------------------------------------ game loop thread

    private void update() {
        GameEngine engine = server.engine();
        if (moveOnAtTick >= 0 && engine.getTick() >= moveOnAtTick) {
            begin(moveOnTo);
            return;
        }

        ChapterRun.Outcome before = run.outcome();
        int stepBefore = run.step();
        ChapterRun.Outcome now = run.update();
        if (run.step() > stepBefore) {
            // A stage of the chain is done (allies.md §6 Protocol): its say, and the next one's text.
            Campaign.Objective finished = Campaign.objectives(current()).get(stepBefore - 1);
            server.broadcast(messageJson("objective", finished.say())
                    .put("step", run.step()).put("steps", run.steps()).toString());
        }
        List<String> lines = run.takeLines();
        if (!lines.isEmpty()) server.broadcast(message("say", lines));

        if (before == ChapterRun.Outcome.PLAYING && now == ChapterRun.Outcome.WON) {
            boolean last = isLastChapter();
            log.info("Chapter {} won: {}", chapterNumber(), current().title());
            JSONObject victory = messageJson(last ? "finale" : "victory", current().victory());
            if (current().record()) {
                long tenths = run.clearTicks() * 10 / engine.getRules().ticksPerSecond();
                clearTime = timeFields(tenths);
                offerBest(engine, tenths);
            }
            server.broadcast(withClearTime(victory).toString());
            if (!last) {
                moveOnTo = index + 1;
                moveOnAtTick = engine.getTick() + (long) secondsBetweenChapters * engine.getRules().ticksPerSecond();
            }
        } else if (before == ChapterRun.Outcome.PLAYING && now == ChapterRun.Outcome.LOST) {
            log.info("Chapter {} lost; starting it again", chapterNumber());
            server.broadcast(message("defeat", List.of(run.lossReason())));
            moveOnTo = index;
            moveOnAtTick = engine.getTick() + (long) SECONDS_BEFORE_RETRY * engine.getRules().ticksPerSecond();
        }
        publishStatus();
    }

    /**
     * A player's Continue on the finale: swaps in the next arc and begins its first chapter, which sets
     * its start level and locks as any chapter start does. Returns null when it moved on, or the refusal.
     * Game loop thread.
     */
    public String nextArc() {
        Campaign next = campaign.next();
        if (next == null) return NO_NEXT_ARC;
        if (!arcWon()) return ARC_NOT_FINISHED;
        log.info("Campaign \"{}\" won; on to \"{}\"", campaign.title(), next.title());
        campaign = next;
        begin(0);
        return null;
    }

    private boolean isLastChapter() {
        return index == campaign.chapters().size() - 1;
    }

    /** The last chapter is won: the finale is showing. */
    private boolean arcWon() {
        return isLastChapter() && run != null && run.outcome() == ChapterRun.Outcome.WON;
    }

    private void begin(int chapterIndex) {
        moveOnAtTick = -1;
        GameEngine next = engineFor(chapterIndex);
        index = chapterIndex;
        run = new ChapterRun(current(), next, random);
        clearTime = null;
        readBest();
        server.replaceEngine(next);
        server.broadcast(message("briefing", current().briefing()));
        publishStatus();
        log.info("Chapter {} begins: {}", chapterNumber(), current().title());
        for (IntConsumer listener : chapterListeners) listener.accept(chapterNumber());
    }

    /**
     * Calls {@code listener} with the chapter's number each time a chapter begins after the first:
     * one won and moved on from, one lost and started again, or one the host jumped to. Game loop
     * thread. The players' joins into the new world are queued, not applied: they land with the next
     * tick or admit, which is why the autosave waits for {@code runAfterStep}.
     */
    public void onChapterBegins(IntConsumer listener) {
        chapterListeners.add(listener);
    }

    private GameEngine engineFor(int chapterIndex) {
        Chapter chapter = campaign.chapters().get(chapterIndex);
        try {
            return new GameEngine(campaign.loadMap(chapter), rulesFor(chapter), random);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static GameRules rulesFor(Chapter chapter) {
        GameRules rules = GameRules.defaults().maxNeutrals(0).startingSoul(chapter.startingSoul()).startLevel(chapter.startLevel());
        // A horde chapter paths under a node budget a tick, with short detours (docs/design/sight-and-scale.md §3).
        return chapter.horde() ? rules.horde() : rules;
    }

    private void publishStatus() {
        server.setStory(putFinale(putGoal(new JSONObject(), run)
                .put("campaign", campaign.title())
                .put("chapter", chapterNumber())
                .put("chapters", campaign.chapters().size())
                .put("title", current().title())
                .put("source", current().source())
                .put("objective", run.current().text())
                .put("step", run.step())
                .put("steps", run.steps())
                // The chapter's rival teams by owner and label (allies.md §6 Protocol); [] when none.
                .put("rivals", new JSONArray(java.util.stream.IntStream.range(0, current().rivals().size())
                        .mapToObj(i -> new JSONObject().put("owner", com.undyingdominion.game.Unit.rivalOwner(i))
                                .put("label", current().rivals().get(i).label())).toList()))
                .put("progress", run.progress())
                .put("outcome", run.outcome().name())
                .put("stragglers", stragglers())
                .put("pickups", pickups())));
    }

    /**
     * The untaken pickups, {@code [{id, label, x, y}]}, the same for every player: they are features of the
     * map, seen through fog as terrain is (docs/design/pickups-records-curse.md §3).
     */
    private JSONArray pickups() {
        JSONArray list = new JSONArray();
        for (ChapterRun.PickupAt p : run.remainingPickups()) {
            list.put(new JSONObject().put("id", p.id()).put("label", p.label()).put("x", p.x()).put("y", p.y()));
        }
        return list;
    }

    /**
     * The status's finale part: {@code arcWon} and the next arc, while the last chapter stands won, so a
     * player who closed the finale card, reloaded or reconnected can open it again (modes.md §12.2).
     */
    private JSONObject putFinale(JSONObject story) {
        if (!arcWon()) return story;
        return story.put("arcWon", true).putOpt("next", nextArcJson(campaign));
    }

    /**
     * Adds the objective as numbers, {@code goal: {kind, done, of}}, and, only when the chapter has a time
     * limit, {@code timeLeft} and {@code timeLimit} in seconds (controls.md §9.4). Returns {@code story}.
     */
    static JSONObject putGoal(JSONObject story, ChapterRun run) {
        ChapterRun.Goal goal = run.goal();
        story.put("goal", new JSONObject().put("kind", goal.kind().name()).put("done", goal.done()).put("of", goal.of()));
        run.timeLeft().ifPresent(left -> story.put("timeLeft", left)
                .put("timeLimit", run.chapter().timeLimitSeconds()));
        return story;
    }

    /** The last few creatures of a clearing chapter, as {@code [[x, y], ...]}, for the minimap. */
    private JSONArray stragglers() {
        JSONArray tiles = new JSONArray();
        for (Position p : run.stragglers()) tiles.put(new JSONArray().put(p.x()).put(p.y()));
        return tiles;
    }

    // ------------------------------------------------------------------ best times

    /**
     * Reads the current chapter's best on a virtual thread, when it keeps one, and hands it back to the
     * loop. Until it lands, and if it fails, the victory shows no best; a failure is logged and ignored.
     */
    private void readBest() {
        bestBefore = null;
        bestRead = false;
        int reading = ++bestReads;
        BestTimes store = bestTimes;
        Chapter chapter = current();
        if (store == null || !chapter.record()) return;
        String title = campaign.title();
        GameServer on = server;
        Thread.ofVirtual().name("best-time-read").start(() -> {
            OptionalLong best;
            try {
                best = store.best(title, chapter.id());
            } catch (RuntimeException e) {
                log.warn("Best time not read: {}", e.getMessage());
                return;
            }
            on.runOnLoop(() -> {
                if (reading != bestReads) return;
                bestBefore = best.isPresent() ? best.getAsLong() : null;
                bestRead = true;
            });
        });
    }

    /**
     * A clear of {@code tenths} as the victory carries it: {@code time} in seconds to one decimal, the
     * {@code best} before it (null for the first, or when it couldn't be read) and {@code newBest}.
     */
    private JSONObject timeFields(long tenths) {
        boolean newBest = bestRead && (bestBefore == null || tenths < bestBefore);
        return new JSONObject()
                .put("time", tenths / 10.0)
                .put("best", bestRead && bestBefore != null ? (Object) (bestBefore / 10.0) : JSONObject.NULL)
                .put("newBest", newBest);
    }

    /** Offers the clear to the table on a virtual thread; it keeps the faster. A failure is logged and ignored. */
    private void offerBest(GameEngine engine, long tenths) {
        BestTimes store = bestTimes;
        if (store == null) return;
        String players = engine.getPlayers().stream()
                .sorted(Comparator.comparingInt(Player::getId))
                .map(Player::getName)
                .collect(Collectors.joining(", "));
        BestTime time = new BestTime(campaign.title(), current().id(), tenths, players, Instant.now());
        Thread.ofVirtual().name("best-time-write").start(() -> {
            try {
                store.offer(time);
            } catch (RuntimeException e) {
                log.warn("Best time not written: {}", e.getMessage());
            }
        });
    }

    /** The message with the won chapter's time fields, when it keeps a best time and has been won here. */
    private JSONObject withClearTime(JSONObject message) {
        if (clearTime != null) {
            for (String key : clearTime.keySet()) message.put(key, clearTime.get(key));
        }
        return message;
    }

    private String message(String kind, List<String> lines) {
        return messageJson(kind, lines).toString();
    }

    private JSONObject messageJson(String kind, List<String> lines) {
        Chapter chapter = current();
        JSONObject message = new JSONObject()
                .put("type", "story")
                .put("kind", kind)
                .put("campaign", campaign.title())
                .put("chapter", chapterNumber())
                .put("chapters", campaign.chapters().size())
                .put("title", chapter.title())
                .put("source", chapter.source())
                .put("objective", (run == null ? chapter.objective() : run.current()).text())
                .put("lines", new JSONArray(lines));
        JSONObject next = nextArcJson(campaign);
        if (kind.equals("finale") && next != null) message.put("next", next);
        return message;
    }

    /** The arc after {@code arc} as the finale shows it, {@code {title, chapters, startLevel?}}; null when none. */
    private static JSONObject nextArcJson(Campaign arc) {
        Campaign next = arc.next();
        if (next == null) return null;
        JSONObject json = new JSONObject().put("title", next.title()).put("chapters", next.chapters().size());
        int startLevel = next.chapters().get(0).startLevel();
        // Resolved forward from 1, so a first chapter that names no level reads 1: no start level to show.
        if (startLevel > 1) json.put("startLevel", startLevel);
        return json;
    }

    /** Jumps straight to a chapter, counting from 1. Must run on the game loop thread. */
    public void jumpTo(int chapterNumber) {
        if (chapterNumber < 1 || chapterNumber > campaign.chapters().size()) {
            throw new IllegalArgumentException("There are chapters 1 to " + campaign.chapters().size());
        }
        begin(chapterNumber - 1);
    }

    /** A one-line summary for the server dashboard. */
    public String headline() {
        ChapterRun current = run;
        return "Chapter " + chapterNumber() + "/" + campaign.chapters().size() + " · " + current().title()
                + " · " + (current == null ? current().objective() : current.current()).text()
                + " · " + (current == null ? "" : current.progress());
    }
}
