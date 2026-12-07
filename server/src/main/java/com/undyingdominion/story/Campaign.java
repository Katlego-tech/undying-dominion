package com.undyingdominion.story;

import com.undyingdominion.game.Ability;
import com.undyingdominion.game.Commander;
import com.undyingdominion.game.Element;
import com.undyingdominion.game.Player;
import com.undyingdominion.game.Roster;
import com.undyingdominion.game.Skill;
import com.undyingdominion.game.Status;
import com.undyingdominion.game.Unit;
import com.undyingdominion.game.UnitType;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.MapConfig;
import com.undyingdominion.world.Movement;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A story told as a sequence of chapters, each a map with its own creatures, waves, events and goal.
 * Loaded from a folder holding {@code campaign.json} and the map files it names. See the README for
 * the format. {@code next} is the arc that follows the last chapter (docs/design/modes.md §12.1), loaded
 * with it, or null when it names none or the one it names won't load.
 */
public record Campaign(String title, List<Chapter> chapters, Path folder, Campaign next) {

    private static final Logger log = LoggerFactory.getLogger(Campaign.class);

    /** A campaign with no arc after it. */
    public Campaign(String title, List<Chapter> chapters, Path folder) {
        this(title, chapters, folder, null);
    }

    /**
     * One playable chapter of the story. {@code startLevel} and {@code unlocked} are resolved forward as
     * the campaign loads (docs/design/chapter-start.md §3): the highest {@code start.level} of this
     * chapter and every one before it, and every {@code start.unlock} so far plus every earlier
     * chapter's trigger unlocks.
     */
    public record Chapter(String id, String title, String source, String mapFile, int[] startArea,
                          int startingSoul, List<String> briefing, Objective objective, List<Spawn> spawns,
                          List<Trigger> triggers, List<String> victory, int timeLimitSeconds,
                          int startLevel, List<String> unlocked, boolean record, List<Pickup> pickups,
                          List<Objective> then, List<Rival> rivals, boolean horde) {

        public Chapter {
            unlocked = List.copyOf(unlocked);
            pickups = List.copyOf(pickups);
            then = List.copyOf(then);
            rivals = List.copyOf(rivals);
        }

        /** A chapter without horde pathing (docs/design/sight-and-scale.md §3): every chapter's shape before it. */
        public Chapter(String id, String title, String source, String mapFile, int[] startArea, int startingSoul,
                       List<String> briefing, Objective objective, List<Spawn> spawns, List<Trigger> triggers,
                       List<String> victory, int timeLimitSeconds, int startLevel, List<String> unlocked,
                       boolean record, List<Pickup> pickups, List<Objective> then, List<Rival> rivals) {
            this(id, title, source, mapFile, startArea, startingSoul, briefing, objective, spawns, triggers,
                    victory, timeLimitSeconds, startLevel, unlocked, record, pickups, then, rivals, false);
        }

        /**
         * A chapter of one objective and no rival teams (docs/design/allies.md §6): every chapter's shape
         * before chains and rivals.
         */
        public Chapter(String id, String title, String source, String mapFile, int[] startArea, int startingSoul,
                       List<String> briefing, Objective objective, List<Spawn> spawns, List<Trigger> triggers,
                       List<String> victory, int timeLimitSeconds, int startLevel, List<String> unlocked,
                       boolean record, List<Pickup> pickups) {
            this(id, title, source, mapFile, startArea, startingSoul, briefing, objective, spawns, triggers,
                    victory, timeLimitSeconds, startLevel, unlocked, record, pickups, List.of(), List.of());
        }

        /** A chapter that keeps no best time and has no pickups. */
        public Chapter(String id, String title, String source, String mapFile, int[] startArea, int startingSoul,
                       List<String> briefing, Objective objective, List<Spawn> spawns, List<Trigger> triggers,
                       List<String> victory, int timeLimitSeconds, int startLevel, List<String> unlocked) {
            this(id, title, source, mapFile, startArea, startingSoul, briefing, objective, spawns, triggers,
                    victory, timeLimitSeconds, startLevel, unlocked, false, List.of());
        }

        /** Today's shape, for tests: startLevel 1, unlocked nothing. */
        public Chapter(String id, String title, String source, String mapFile, int[] startArea, int startingSoul,
                       List<String> briefing, Objective objective, List<Spawn> spawns, List<Trigger> triggers,
                       List<String> victory, int timeLimitSeconds) {
            this(id, title, source, mapFile, startArea, startingSoul, briefing, objective, spawns, triggers,
                    victory, timeLimitSeconds, 1, List.of());
        }

        private Chapter resolved(int level, List<String> learned) {
            return new Chapter(id, title, source, mapFile, startArea, startingSoul, briefing, objective, spawns,
                    triggers, victory, timeLimitSeconds, level, learned, record, pickups, then, rivals, horde);
        }
    }

    /**
     * A rival team (docs/design/allies.md §3): its {@code label}, as the defeat line names it, and the unit
     * type it marches on, or null for a team that only roams. Its units are owned by {@code Unit.rivalOwner(i)},
     * {@code i} its index in the chapter's {@code rivals}.
     */
    public record Rival(String label, String goal) {}

    /**
     * Map items of one kind, one on each tile of {@code at}, taken by a commander that stands on one: the
     * player gets {@code soul} and the commander {@code heal}, each capped (docs/design/pickups-records-curse.md §3).
     */
    public record Pickup(String id, String label, int soul, int heal, List<int[]> at) {

        public Pickup {
            at = List.copyOf(at);
        }

        /** What the player hears on taking one: {@code The {label} restores {soul} soul energy and {heal} life.} */
        public String notice() {
            String restores = soul > 0 && heal > 0 ? soul + " soul energy and " + heal + " life"
                    : soul > 0 ? soul + " soul energy" : heal + " life";
            return "The " + label + " restores " + restores + ".";
        }
    }

    /**
     * What has to happen for a stage of the chapter to be done: its {@code objective}, then each of its
     * {@code then} in turn (docs/design/allies.md §3). {@code timeLimitSeconds} (0 for none) and the kind's
     * seconds and count are the stage's own, from its start; {@code say} is spoken when it is met and the
     * chain moves on. {@code area} is where a RESCUE's allies are safe; {@code by} {@code PLAYERS} counts only
     * the players' kills toward a KILL_COUNT, whose {@code unitType}, when given, counts only that type.
     */
    public record Objective(Kind kind, String text, String unitType, int count, int seconds, int[] area,
                            By by, int timeLimitSeconds, List<String> say) {
        public enum Kind { CLEAR_ALL, KILL_BOSS, KILL_COUNT, SURVIVE, RESCUE, DEFEND }
        public enum By { ANYONE, PLAYERS }

        public Objective {
            say = List.copyOf(say);
        }

        /** An objective as every campaign wrote them before chains: no area, anyone's kills, no limit of its own, nothing said. */
        public Objective(Kind kind, String text, String unitType, int count, int seconds) {
            this(kind, text, unitType, count, seconds, null, By.ANYONE, 0, List.of());
        }
    }

    /** A trigger's buff (docs/design/allies.md §6): a status at a magnitude, for some seconds, on the players' side. */
    public record StatusBuff(Status status, int magnitude, int seconds) {}

    /**
     * Creatures placed at the start, or later by a trigger: at fixed tiles, or scattered across an area.
     * {@code side} says whose they are (docs/design/allies.md §6): the wild's, the allies' with the ally
     * mind's {@code stance} (FOLLOW when none is given), or rival team {@code team}'s. The stance is null
     * for anyone but an ally.
     */
    public record Spawn(String unitType, int count, int[] area, List<int[]> at, Side side, Unit.Stance stance, int team) {
        public enum Side { WILD, ALLY, RIVAL }

        /** A wild spawn, as every campaign wrote them before allies. */
        public Spawn(String unitType, int count, int[] area, List<int[]> at) {
            this(unitType, count, area, at, Side.WILD, null, 0);
        }
    }

    /**
     * Something that happens once during a chapter: after some seconds, when a boss is wounded below a
     * share of its life, when every creature of a type has fallen, or when the first pickup of a kind is
     * taken, or when objective {@code objective} (1 for the chapter's first) is done. It can bring more
     * creatures, teach, show a line of story, and {@code buff} the players' side (null for no buff).
     */
    public record Trigger(When when, int seconds, String unitType, int percent, List<Spawn> spawns, List<String> say,
                          List<String> unlock, String pickup, int objective, StatusBuff buff) {
        public enum When { AT_SECOND, BOSS_HP_BELOW, TYPE_CLEARED, PICKUP, OBJECTIVE_DONE }

        public Trigger {
            unlock = List.copyOf(unlock);
        }

        /** A trigger that waits on no objective and buffs no one. */
        public Trigger(When when, int seconds, String unitType, int percent, List<Spawn> spawns, List<String> say,
                       List<String> unlock, String pickup) {
            this(when, seconds, unitType, percent, spawns, say, unlock, pickup, 0, null);
        }

        /** A trigger that names no pickup. */
        public Trigger(When when, int seconds, String unitType, int percent, List<Spawn> spawns, List<String> say,
                       List<String> unlock) {
            this(when, seconds, unitType, percent, spawns, say, unlock, null);
        }

        /** A trigger that teaches nothing. */
        public Trigger(When when, int seconds, String unitType, int percent, List<Spawn> spawns, List<String> say) {
            this(when, seconds, unitType, percent, spawns, say, List.of());
        }
    }

    /** Loads a campaign played with the shipped roster. */
    public static Campaign load(Path folder) throws IOException {
        return load(folder, Roster.builtIn());
    }

    /** Loads a campaign whose {@code unlock} names are checked against {@code roster}'s campaign commanders. */
    public static Campaign load(Path folder, Roster roster) throws IOException {
        return load(folder, roster, new LinkedHashSet<>());
    }

    /** {@code earlier} holds the folders of the arcs that lead here, so a {@code next} pointing back is cut off. */
    private static Campaign load(Path folder, Roster roster, Set<Path> earlier) throws IOException {
        earlier.add(folder.toAbsolutePath().normalize());
        Path file = folder.resolve("campaign.json");
        JSONObject json = new JSONObject(Files.readString(file));

        JSONObject creatures = json.optJSONObject("creatures", new JSONObject());
        for (String name : creatures.keySet()) {
            UnitType.register(creature(name, creatures.getJSONObject(name), List.of()));
        }
        // Skills are read once every creature is known, so a skill's prefer and summon can name any of them.
        for (String name : creatures.keySet()) {
            JSONObject c = creatures.getJSONObject(name);
            if (c.has("skills")) UnitType.register(creature(name, c, skills(name, c)));
        }

        List<Chapter> chapters = new ArrayList<>();
        JSONArray list = json.getJSONArray("chapters");
        for (int i = 0; i < list.length(); i++) {
            chapters.add(chapter(list.getJSONObject(i)));
        }
        chapters = resolveStartState(chapters, lockable(roster));
        Campaign campaign = new Campaign(json.getString("title"), List.copyOf(chapters), folder);
        campaign.validate();
        String next = json.optString("next", "");
        return next.isBlank() ? campaign
                : new Campaign(campaign.title(), campaign.chapters(), folder, nextArc(folder, next, roster, earlier));
    }

    /**
     * The arc {@code next} names, relative to {@code folder}; or null, with one warning, when it isn't
     * there, won't load, or leads back to an arc before it. A broken next never stops this arc loading.
     */
    private static Campaign nextArc(Path folder, String next, Roster roster, Set<Path> earlier) {
        Path target = folder.resolve(next).normalize();
        if (earlier.contains(target.toAbsolutePath().normalize())) {
            log.warn("{}: the next arc {} leads back to an earlier arc; this arc ends the story", folder, next);
            return null;
        }
        if (!Files.isRegularFile(target.resolve("campaign.json"))) {
            log.warn("{}: the next arc {} has no campaign.json; this arc ends the story", folder, next);
            return null;
        }
        try {
            return load(target, roster, earlier);
        } catch (IOException | RuntimeException e) {
            log.warn("{}: the next arc {} would not load ({}); this arc ends the story", folder, next, e.getMessage());
            return null;
        }
    }

    public GameMap loadMap(Chapter chapter) throws IOException {
        return MapConfig.load(folder.resolve(chapter.mapFile()).toString());
    }

    /** Fails fast on a typo, rather than in the middle of a game. */
    private void validate() throws IOException {
        for (Chapter chapter : chapters) {
            GameMap map = loadMap(chapter);
            for (Spawn spawn : allSpawns(chapter)) {
                Movement movement = UnitType.valueOf(spawn.unitType()).movement;
                for (int[] p : spawn.at()) {
                    if (!map.inBounds(p[0], p[1]) || !movement.canStand(map.terrainAt(p[0], p[1]))) {
                        throw new IllegalArgumentException(chapter.id() + ": " + spawn.unitType()
                                + " placed on an unwalkable tile " + p[0] + "," + p[1]);
                    }
                }
            }
            for (Rival rival : chapter.rivals()) {
                if (rival.goal() != null) UnitType.valueOf(rival.goal());
            }
            List<Objective> objectives = objectives(chapter);
            for (int i = 0; i < objectives.size(); i++) {
                Objective objective = objectives.get(i);
                if (objective.unitType() != null) {
                    for (String name : objective.unitType().split(",")) UnitType.valueOf(name);
                }
                // A RESCUE's area lies on the map, or it could never be met (its shape was checked as it loaded).
                int[] area = objective.area();
                if (objective.kind() == Objective.Kind.RESCUE && !map.inBounds(area[2], area[3])) {
                    throw new IllegalArgumentException(chapter.id() + ": objective " + (i + 1) + ": RESCUE needs area");
                }
            }
            checkPickupTiles(chapter, map);
        }
    }

    /** Each pickup on a walkable tile of the map, and never two on one tile. */
    private static void checkPickupTiles(Chapter chapter, GameMap map) {
        Set<String> used = new HashSet<>();
        for (Pickup pickup : chapter.pickups()) {
            for (int[] p : pickup.at()) {
                String where = chapter.id() + ": pickup " + pickup.id() + " at " + p[0] + "," + p[1] + ": ";
                if (!map.inBounds(p[0], p[1]) || !map.isWalkable(p[0], p[1])) {
                    throw new IllegalArgumentException(where + "not walkable");
                }
                if (!used.add(p[0] + "," + p[1])) throw new IllegalArgumentException(where + "another pickup is there");
            }
        }
    }

    /**
     * Carries each chapter's level floor and unlocks forward. Before this, a chapter's {@code startLevel}
     * is its own {@code start.level} (0 when it states none) and its {@code unlocked} its own {@code start.unlock}.
     */
    private static List<Chapter> resolveStartState(List<Chapter> stated, Set<String> lockable) {
        List<Chapter> resolved = new ArrayList<>();
        int level = 1;
        Set<String> learned = new LinkedHashSet<>();
        Set<String> taughtByTriggers = new LinkedHashSet<>();
        for (Chapter chapter : stated) {
            List<String> named = new ArrayList<>(chapter.unlocked());
            chapter.triggers().forEach(t -> named.addAll(t.unlock()));
            for (String name : named) {
                if (!lockable.contains(name)) {
                    throw new IllegalArgumentException(chapter.id() + ": unlock " + name + " is not a locked summon or skill");
                }
            }
            level = Math.max(level, chapter.startLevel());
            learned.addAll(taughtByTriggers);
            learned.addAll(chapter.unlocked());
            resolved.add(chapter.resolved(level, List.copyOf(learned)));
            chapter.triggers().forEach(t -> taughtByTriggers.addAll(t.unlock()));
        }
        return resolved;
    }

    /** Every name a campaign commander locks, which is all an {@code unlock} may name. */
    private static Set<String> lockable(Roster roster) {
        Set<String> names = new LinkedHashSet<>();
        for (Commander commander : roster.all()) {
            if (commander.campaignOnly()) names.addAll(commander.locked());
        }
        return names;
    }

    /** A chapter's objectives in order: its {@code objective}, then its {@code then}. */
    static List<Objective> objectives(Chapter chapter) {
        List<Objective> all = new ArrayList<>();
        all.add(chapter.objective());
        all.addAll(chapter.then());
        return all;
    }

    static List<Spawn> allSpawns(Chapter chapter) {
        List<Spawn> all = new ArrayList<>(chapter.spawns());
        for (Trigger trigger : chapter.triggers()) all.addAll(trigger.spawns());
        return all;
    }

    // ------------------------------------------------------------------ parsing

    private static UnitType creature(String name, JSONObject c, List<Skill> skills) {
        checkElements(name, c);
        UnitType.Structure structure = structure(name, c.optString("structure", "NONE"));
        boolean built = structure != UnitType.Structure.NONE;
        int damage = c.optInt("damage", built ? 0 : 8);  // a structure strikes nothing unless it says otherwise, which is refused
        if (built && damage != 0) {
            throw new IllegalArgumentException("campaign.json: creature " + name + ": a structure doesn't strike");
        }
        if (!built && c.has("blocksSight")) {
            throw new IllegalArgumentException("campaign.json: creature " + name + ": blocksSight is for structures");
        }
        if (built && c.optBoolean("stealthed", false)) {
            throw new IllegalArgumentException("campaign.json: creature " + name + ": a structure can't be stealthed");
        }
        Movement movement = movement(name, c.optString("movement", "GROUND"));
        if (c.has("descend") && movement != Movement.CLIMBS) {
            throw new IllegalArgumentException("campaign.json: creature " + name + ": descend is for climbers");
        }
        int descend = c.optInt("descend", 0);
        if (descend < 0) throw new IllegalArgumentException("campaign.json: creature " + name + ": descend must be 0 or more");
        // A structure: unraisable, worth nothing unless it says so, still, beyond control, drawn as a block.
        return UnitType.builder(name, c.getString("label"))
                .stats(c.getInt("hp"), damage, c.optInt("range", 1),
                        c.optInt("attackCooldown", 10), c.optInt("moveCooldown", 4))
                .senses(c.optInt("aggro", 5), c.optInt("vision", 6))
                .costs(-1, built ? -1 : c.optInt("raise", 15))
                .rewards(c.optInt("soul", built ? 0 : 8), c.optInt("xp", built ? 0 : 10))
                .splash(c.optInt("splash", 0))
                .look(UnitType.Look.valueOf(c.optString("look", built ? "STRUCTURE" : "BEAST")))
                .level(c.optInt("level", 0))
                .boss(c.optBoolean("boss", false))
                .stationary(built || c.optBoolean("stationary", false))
                .controlImmune(built || c.optBoolean("controlImmune", false))
                .structure(structure)
                .blocksSight(built && c.optBoolean("blocksSight", true))
                .element(element(name, c.optString("element", "PHYSICAL")))
                .immune(elements(name, c.optJSONArray("immune")))
                .resist(elements(name, c.optJSONArray("resist")))
                .skills(skills)
                .movement(movement)
                .descendRange(descend)
                .startsStealthed(c.optBoolean("stealthed", false))
                .build();
    }

    /** Whether a creature is a structure, or the load stops: {@code campaign.json: creature {NAME}: unknown structure {value}}. */
    private static UnitType.Structure structure(String creature, String value) {
        try {
            return UnitType.Structure.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("campaign.json: creature " + creature + ": unknown structure " + value);
        }
    }

    /** How a creature moves, or the load stops: {@code campaign.json: creature {NAME}: unknown movement {value}}. */
    private static Movement movement(String creature, String value) {
        try {
            return Movement.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("campaign.json: creature " + creature + ": unknown movement " + value);
        }
    }

    /**
     * A creature's {@code skills}: roster.json ability objects, each with an optional {@code use}
     * (docs/design/creature-skills.md §6). A mistake stops the load, naming the creature and the field.
     */
    private static List<Skill> skills(String creature, JSONObject c) {
        JSONArray list = c.optJSONArray("skills");
        String at = "campaign.json: creature " + creature + ".skills";
        if (list == null) throw new IllegalArgumentException(at + ": is not an array");
        List<Skill> skills = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < list.length(); i++) {
            String path = at + "[" + i + "]";
            JSONObject s = list.optJSONObject(i);
            if (s == null) throw new IllegalArgumentException(path + ": is not an object");
            Ability ability = Roster.ability(s, path);
            if (ability.target() == Ability.Target.CORPSE || ability.target() == Ability.Target.SELECTION) {
                throw new IllegalArgumentException(path + ": target " + ability.target() + " is the necromancer's only");
            }
            if (!ids.add(ability.id())) throw new IllegalArgumentException(path + ": duplicate id " + ability.id());
            skills.add(use(ability, s.optJSONObject("use", new JSONObject()), path + ".use"));
        }
        return List.copyOf(skills);
    }

    /** When a creature casts a skill: {@code when} READY unless it says otherwise; HP_BELOW needs a percent and is always once. */
    private static Skill use(Ability ability, JSONObject use, String path) {
        Skill.When when;
        try {
            when = Skill.When.valueOf(use.optString("when", "READY"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(path + ": unknown when " + use.optString("when"));
        }
        int percent = use.optInt("percent", 0);
        if (when == Skill.When.HP_BELOW && (percent < 1 || percent > 99)) {
            throw new IllegalArgumentException(path + ": HP_BELOW needs a percent from 1 to 99");
        }
        List<String> prefer = strings(use.optJSONArray("prefer"));
        for (String name : prefer) {
            try {
                UnitType.valueOf(name);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(path + ".prefer: unknown unit " + name);
            }
        }
        boolean once = when == Skill.When.HP_BELOW || use.optBoolean("once", false);
        return new Skill(ability, when, percent, once, prefer);
    }

    /** An element named in a creature, or the load stops: {@code campaign.json: creature {NAME}: unknown element {value}}. */
    private static Element element(String creature, String value) {
        try {
            return Element.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("campaign.json: creature " + creature + ": unknown element " + value);
        }
    }

    private static Element[] elements(String creature, JSONArray list) {
        if (list == null) return new Element[0];
        Element[] out = new Element[list.length()];
        for (int i = 0; i < list.length(); i++) out[i] = element(creature, String.valueOf(list.get(i)));
        return out;
    }

    /** {@code immune} and {@code resist} never share an element (docs/design/elements.md §3). */
    private static void checkElements(String creature, JSONObject c) {
        List<Element> immune = List.of(elements(creature, c.optJSONArray("immune")));
        for (Element e : elements(creature, c.optJSONArray("resist"))) {
            if (immune.contains(e)) {
                throw new IllegalArgumentException("campaign.json: creature " + creature + ": " + e + " is both immune and resisted");
            }
        }
    }

    private static Chapter chapter(JSONObject c) {
        String id = c.getString("id");
        List<Pickup> pickups = pickups(id, c.optJSONArray("pickups", new JSONArray()));
        List<Rival> rivals = rivals(c.optJSONArray("rivals", new JSONArray()));
        Objective objective = objective(c.getJSONObject("objective"), id + ": objective 1: ");
        List<Objective> then = then(c, id);
        List<Trigger> triggers = new ArrayList<>();
        JSONArray t = c.optJSONArray("triggers", new JSONArray());
        for (int i = 0; i < t.length(); i++) {
            Trigger trigger = trigger(t.getJSONObject(i), id + ": trigger " + i + ": ", rivals.size());
            if (trigger.when() == Trigger.When.PICKUP) checkPickupNamed(id, i, trigger.pickup(), pickups);
            // OBJECTIVE_DONE names one of the chapter's objectives, from 1: its objective, then each of its then.
            if (trigger.when() == Trigger.When.OBJECTIVE_DONE && (trigger.objective() < 1 || trigger.objective() > 1 + then.size())) {
                throw new IllegalArgumentException(id + ": trigger " + i + ": no objective " + trigger.objective());
            }
            triggers.add(trigger);
        }
        JSONObject start = c.getJSONObject("start");
        int level = start.optInt("level", 0);
        if (start.has("level") && (level < 1 || level > Player.MAX_LEVEL)) {
            throw new IllegalArgumentException(id + ": start.level must be 1 to " + Player.MAX_LEVEL + ", got " + start.get("level"));
        }
        return new Chapter(id, c.getString("title"), c.optString("source", ""),
                c.getString("map"), ints(start.getJSONArray("area")), start.optInt("soul", 80),
                strings(c.optJSONArray("briefing")), objective,
                spawns(c.optJSONArray("spawns"), id + ": ", rivals.size()), List.copyOf(triggers),
                strings(c.optJSONArray("victory")), c.optInt("timeLimitSeconds", 0), level,
                strings(start.optJSONArray("unlock")), c.optBoolean("record", false), pickups, then, rivals,
                c.optBoolean("horde", false));
    }

    /** A chapter's {@code rivals}: each a {@code label} and an optional {@code goal}, a unit type name. */
    private static List<Rival> rivals(JSONArray list) {
        List<Rival> rivals = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.getJSONObject(i);
            rivals.add(new Rival(r.getString("label"), r.has("goal") ? r.getString("goal") : null));
        }
        return List.copyOf(rivals);
    }

    /** A chapter's {@code pickups}; a mistake stops the load as {@code {chapter id}: pickup {i}: {problem}}. */
    private static List<Pickup> pickups(String chapterId, JSONArray list) {
        List<Pickup> pickups = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.getJSONObject(i);
            String at = chapterId + ": pickup " + i + ": ";
            if (!p.has("id")) throw new IllegalArgumentException(at + "needs an id");
            if (!p.getString("id").matches("[A-Z][A-Z0-9_]*")) throw new IllegalArgumentException(at + "id must be UPPER_SNAKE");
            if (!p.has("label")) throw new IllegalArgumentException(at + "needs a label");
            JSONArray tiles = p.optJSONArray("at");
            if (tiles == null || tiles.isEmpty()) throw new IllegalArgumentException(at + "needs at least one tile in at");
            int soul = p.optInt("soul", 0);
            int heal = p.optInt("heal", 0);
            if (soul < 0) throw new IllegalArgumentException(at + "soul must be 0 or more");
            if (heal < 0) throw new IllegalArgumentException(at + "heal must be 0 or more");
            if (soul == 0 && heal == 0) throw new IllegalArgumentException(at + "needs soul or heal");
            List<int[]> placed = new ArrayList<>();
            for (int j = 0; j < tiles.length(); j++) placed.add(tile(tiles.opt(j), at));
            pickups.add(new Pickup(p.getString("id"), p.getString("label"), soul, heal, placed));
        }
        return List.copyOf(pickups);
    }

    /** One tile of a pickup's {@code at}: an array of two whole numbers, or the load stops. */
    private static int[] tile(Object value, String at) {
        if (value instanceof JSONArray xy && xy.length() == 2
                && xy.opt(0) instanceof Integer x && xy.opt(1) instanceof Integer y) {
            return new int[] {x, y};
        }
        throw new IllegalArgumentException(at + "each tile in at must be [x, y]");
    }

    /** A {@code PICKUP} trigger names a pickup of its own chapter: {@code {chapter id}: trigger {i}: no pickup {id}}. */
    private static void checkPickupNamed(String chapterId, int index, String pickup, List<Pickup> pickups) {
        String at = chapterId + ": trigger " + index + ": ";
        if (pickup == null) throw new IllegalArgumentException(at + "PICKUP needs a pickup");
        if (pickups.stream().noneMatch(p -> p.id().equals(pickup))) throw new IllegalArgumentException(at + "no pickup " + pickup);
    }

    /**
     * An objective. {@code where} is {@code "{chapter id}: objective {i}: "}, {@code i} from 1 as a trigger's
     * {@code objective} counts; a RESCUE without {@code unit} or {@code area}, or a DEFEND without {@code unit}
     * or {@code seconds}, stops the load as {@code {where}{KIND} needs {field}} (allies.md §6).
     */
    private static Objective objective(JSONObject o, String where) {
        Objective.Kind kind = Objective.Kind.valueOf(o.getString("kind"));
        List<String> needs = switch (kind) {
            case RESCUE -> List.of("unit", "area");
            case DEFEND -> List.of("unit", "seconds");
            default -> List.of();
        };
        for (String field : needs) {
            if (!o.has(field) || field.equals("seconds") && o.optInt("seconds", 0) <= 0
                    || field.equals("area") && !isArea(o.get("area"))) {
                throw new IllegalArgumentException(where + kind + " needs " + field);
            }
        }
        return new Objective(kind, o.getString("text"),
                o.has("unit") ? o.getString("unit") : null, o.optInt("count", 0), o.optInt("seconds", 0),
                o.has("area") ? ints(o.getJSONArray("area")) : null,
                Objective.By.valueOf(o.optString("by", "ANYONE")), o.optInt("timeLimitSeconds", 0),
                strings(o.optJSONArray("say")));
    }

    /** An area as an objective names it: four whole numbers {@code [x1, y1, x2, y2]}, 0 ≤ x1 ≤ x2 and 0 ≤ y1 ≤ y2. */
    private static boolean isArea(Object value) {
        if (!(value instanceof JSONArray a) || a.length() != 4) return false;
        for (int i = 0; i < 4; i++) {
            if (!(a.opt(i) instanceof Integer n) || n < 0) return false;
        }
        return a.getInt(0) <= a.getInt(2) && a.getInt(1) <= a.getInt(3);
    }

    /** A chapter's {@code then}: the objectives after its first, in order; [] when none. */
    private static List<Objective> then(JSONObject c, String chapterId) {
        JSONArray list = c.optJSONArray("then", new JSONArray());
        List<Objective> then = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            then.add(objective(list.getJSONObject(i), chapterId + ": objective " + (i + 2) + ": "));
        }
        return List.copyOf(then);
    }

    /** A trigger's {@code buff}: {@code {status, magnitude, seconds}}, or null when it has none. */
    private static StatusBuff buff(JSONObject b) {
        if (b == null) return null;
        return new StatusBuff(Status.valueOf(b.getString("status")), b.getInt("magnitude"), b.getInt("seconds"));
    }

    /** A trigger; its spawns' mistakes stop the load as {@code {chapter id}: trigger {t}: spawn {i}: {problem}}. */
    private static Trigger trigger(JSONObject t, String where, int rivals) {
        Trigger.When when = Trigger.When.valueOf(t.getString("when"));
        return new Trigger(when, t.optInt("seconds", 0), t.has("unit") ? t.getString("unit") : null,
                t.optInt("percent", 0), spawns(t.optJSONArray("spawns"), where, rivals), strings(t.optJSONArray("say")),
                strings(t.optJSONArray("unlock")), t.has("pickup") ? t.getString("pickup") : null,
                t.optInt("objective", 0), buff(t.optJSONObject("buff")));
    }

    /**
     * A list of spawns. {@code where} is {@code "{chapter id}: "}, or the trigger's prefix for a trigger's
     * own; a wrong side or stance, or a rival {@code team} that isn't one of the chapter's {@code rivals}
     * (of which there are {@code rivals}), stops the load as {@code {where}spawn {i}: {problem}} (allies.md §6).
     */
    private static List<Spawn> spawns(JSONArray array, String where, int rivals) {
        List<Spawn> spawns = new ArrayList<>();
        if (array == null) return spawns;
        for (int i = 0; i < array.length(); i++) {
            JSONObject s = array.getJSONObject(i);
            String at = where + "spawn " + i + ": ";
            List<int[]> tiles = new ArrayList<>();
            JSONArray points = s.optJSONArray("at");
            if (points != null) {
                for (int j = 0; j < points.length(); j++) tiles.add(ints(points.getJSONArray(j)));
            }
            Spawn.Side side = side(s.optString("side", "WILD"), at);
            Unit.Stance stance = stance(s, side, at);
            int team = s.optInt("team", 0);
            // A negative team would land on another side's owner: team -1 on the allies', -2 on the wild's.
            if (side == Spawn.Side.RIVAL && (team < 0 || team >= rivals)) {
                throw new IllegalArgumentException(at + "no rival team " + team);
            }
            spawns.add(new Spawn(s.getString("unit"), s.optInt("count", tiles.size()),
                    s.has("area") ? ints(s.getJSONArray("area")) : null, List.copyOf(tiles), side, stance, team));
        }
        return List.copyOf(spawns);
    }

    private static Spawn.Side side(String name, String at) {
        for (Spawn.Side side : Spawn.Side.values()) {
            if (side.name().equals(name)) return side;
        }
        throw new IllegalArgumentException(at + "no side " + name);
    }

    /** An ally's stance, FOLLOW when none is given; null for any other side, which may not name one. */
    private static Unit.Stance stance(JSONObject s, Spawn.Side side, String at) {
        if (!s.has("stance")) return side == Spawn.Side.ALLY ? Unit.Stance.FOLLOW : null;
        String name = s.getString("stance");
        Unit.Stance stance = switch (name) {
            case "FOLLOW", "HOLD", "ROAM", "WAIT" -> Unit.Stance.valueOf(name);
            default -> throw new IllegalArgumentException(at + "no stance " + name);
        };
        if (side != Spawn.Side.ALLY) throw new IllegalArgumentException(at + "stance " + name + " is for allies");
        return stance;
    }

    private static int[] ints(JSONArray array) {
        int[] out = new int[array.length()];
        for (int i = 0; i < out.length; i++) out[i] = array.getInt(i);
        return out;
    }

    private static List<String> strings(JSONArray array) {
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) out.add(array.getString(i));
        return List.copyOf(out);
    }
}
