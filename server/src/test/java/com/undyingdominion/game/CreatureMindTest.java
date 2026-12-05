package com.undyingdominion.game;

import com.undyingdominion.persistence.RandomState;
import com.undyingdominion.persistence.SaveGame;
import com.undyingdominion.persistence.SaveGameCodec;
import com.undyingdominion.story.Campaign;
import com.undyingdominion.story.ChapterRun;
import com.undyingdominion.story.ChapterRunState;
import com.undyingdominion.story.StoryState;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Obstacle;
import com.undyingdominion.world.Position;
import com.undyingdominion.world.Terrain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Creatures casting their skills (docs/design/creature-skills.md §3 "How the mind chooses", §10). The
 * creatures come from the fixture campaign {@code campaigns/skills}; what they fight are the player's
 * training posts, which stand still, never strike and are never pushed, so every cast is the mind's.
 */
class CreatureMindTest {

    /** A player's target dummy: stationary, harmless, and hard to kill. */
    private static final UnitType POST = UnitType.register(UnitType.builder("MIND_TEST_POST", "Training Post")
            .stats(5000, 0, 0, 10, 4).senses(0, 4).stationary(true).neutral(false).build());

    private static UnitType tortoise;
    private static UnitType wraith;
    private static UnitType witch;
    private static UnitType eye;
    private static UnitType wailer;
    private static UnitType warden;

    private GameEngine engine;
    private Player vel;

    @BeforeAll
    static void loadTheFixture() throws Exception {
        Campaign.load(folder());
        tortoise = UnitType.valueOf("SHELL_TORTOISE");
        wraith = UnitType.valueOf("GLOOM_WRAITH");
        witch = UnitType.valueOf("PYRE_WITCH");
        eye = UnitType.valueOf("RIFT_EYE");
        wailer = UnitType.valueOf("GRAVE_WAILER");
        warden = UnitType.valueOf("PRISM_WARDEN");
    }

    static Path folder() throws Exception {
        return Path.of(CreatureMindTest.class.getResource("/campaigns/skills/campaign.json").toURI()).getParent();
    }

    @BeforeEach
    void setUp() {
        engine = newEngine(7);
        vel = join(engine);
    }

    private static GameEngine newEngine(long seed) {
        return newEngine(seed, new GameMap(30, 30, List.of()));
    }

    private static GameEngine newEngine(long seed, GameMap map) {
        return new GameEngine(map, rules(), new Random(seed));
    }

    private static GameRules rules() {
        return GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
    }

    /** A player whose necromancer stands in the far corner, out of every fight. */
    private static Player join(GameEngine engine) {
        int id = engine.allocatePlayerId();
        engine.submit(new Command.Join(id, "Vel"));
        engine.tick();
        Player player = engine.getPlayer(id);
        engine.place(engine.commanderOf(player), new Position(1, 28));
        engine.commanderOf(player).orderIdle();
        return player;
    }

    @Test
    void aReadySkillIsCastOnItsCooldown() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10));
        Unit post = post(16, 10);
        long start = engine.getTick();

        List<String> casts = casts(boss, 130);

        assertEquals(List.of(
                at(start, "tail-sweep"), at(start + 1, "bite"), at(start + 61, "bite"),
                at(start + 120, "tail-sweep"), at(start + 121, "bite")), casts,
                "Tail Sweep every 12 s, Bite every 6 s, one cast a tick");
        assertTrue(post.getHp() <= 5000 - 30 - 45 - 45 - 30 - 45, "each cast lands");
    }

    @Test
    void aCreatureOutOfCombatHoldsItsSkills() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(26, 4));
        boss.takeDamage(1000, vel.getId());
        Unit post = post(4, 26);

        assertEquals(List.of(), casts(boss, 100), "no enemy within its aggro range: nothing is cast");
        assertTrue(boss.skillReady("shell", engine.getTick()));

        engine.place(post, boss.getPosition().offset(-3, 0));
        long now = engine.getTick();
        assertEquals(List.of(at(now, "shell")), casts(boss, 1), "an enemy in range: the shell goes up");
    }

    @Test
    void aThresholdSkillFiresOnce() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10));
        post(19, 10);
        boss.takeDamage(800, vel.getId());
        assertEquals(List.of(), casts(boss, 5).stream().filter(c -> c.endsWith("shell")).toList(),
                "800 of 1600 is half, not below it");

        boss.takeDamage(10, vel.getId());
        long now = engine.getTick();
        assertEquals(List.of(at(now, "shell")), casts(boss, 1));
        assertEquals(Long.MAX_VALUE, boss.skillReadyAt().get("shell"), "spent for good");

        boss.heal(10_000);
        pass(110);
        boss.takeDamage(1000, vel.getId());
        assertEquals(List.of(), casts(boss, 200).stream().filter(c -> c.endsWith("shell")).toList(), "never again");
    }

    @Test
    void theFirstSkillThatFitsIsCast() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10));
        post(16, 10);
        boss.takeDamage(900, vel.getId());

        long now = engine.getTick();
        assertEquals(List.of(at(now, "shell"), at(now + 1, "tail-sweep"), at(now + 2, "bite")), casts(boss, 3),
                "every one is ready: the shell comes first in the file, then the sweep, then the bite");
    }

    @Test
    void aCastIsTheCreaturesWholeTick() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10));
        post(16, 10);

        engine.tick();

        assertEquals(1, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.CAST).count());
        assertEquals(0, engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.ATTACK).count(),
                "it doesn't strike in the tick it casts");
        assertEquals(0, boss.getAttackReadyTick(), "and its strike cooldown is untouched");
    }

    @Test
    void aStunnedCreatureCastsNothing() {
        Unit boss = engine.spawn(wraith, Unit.NEUTRAL, new Position(15, 10));
        post(17, 10);
        Unit necromancer = engine.commanderOf(vel);
        engine.applyStatus(boss, Status.STUNNED, 0, engine.getTick() + 30, necromancer);

        assertEquals(List.of(), casts(boss, 29));
        assertEquals(1, casts(boss, 5).size(), "it fades once the stun is over");
    }

    @Test
    void theShellTakesNoDamageForTenSeconds() {
        Unit boss = engine.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10));
        Unit post = post(17, 10);
        boss.takeDamage(900, vel.getId());
        engine.tick();
        assertTrue(boss.has(Status.WARD));
        assertEquals(100, boss.magnitude(Status.WARD));
        assertTrue(boss.has(Status.ROOTED), "it pulls into its shell, though it shrugs off others' roots");
        int hp = boss.getHp();
        Position at = boss.getPosition();
        engine.place(post, new Position(20, 10));  // out of its reach, inside its aggro: it would walk to it

        for (int i = 0; i < 98; i++) {
            boss.takeDamage(50, Element.FIRE, vel.getId());
            engine.tick();
        }
        assertEquals(hp, boss.getHp(), "ten seconds of nothing");
        assertEquals(at, boss.getPosition(), "and it doesn't move");

        pass(2);
        assertFalse(boss.has(Status.WARD));
        boss.takeDamage(50, vel.getId());
        assertEquals(hp - 50, boss.getHp());
    }

    @Test
    void fadeCyclesIntangible() {
        Unit shade = engine.spawn(wraith, Unit.NEUTRAL, new Position(15, 10));
        post(17, 10);
        long start = engine.getTick();
        List<Boolean> intangible = new ArrayList<>();
        List<String> casts = new ArrayList<>();
        for (int i = 0; i < 401; i++) {
            engine.tick();
            casts.addAll(castsThisTick(shade));
            intangible.add(shade.has(Status.INTANGIBLE));
        }

        assertEquals(List.of(at(start, "fade"), at(start + 200, "fade"), at(start + 400, "fade")), casts,
                "every 20 s");
        for (int i = 0; i < 401; i++) {
            assertEquals(i % 200 < 80, intangible.get(i), "tick " + i + ": immune to physical for 8 s of every 20");
        }
    }

    @Test
    void preferredTargetsComeFirst() {
        engine.spawn(witch, Unit.NEUTRAL, new Position(15, 10));
        Unit warrior = engine.spawn(UnitType.SKELETON_WARRIOR, vel.getId(), new Position(16, 10));
        Unit mage = engine.spawn(UnitType.SKELETON_MAGE_ICE, vel.getId(), new Position(15, 14));
        assertTrue(witch.skills.get(1).prefers(mage.getType()), "the summon entry SKELETON_MAGE matches its variants");
        assertFalse(witch.skills.get(1).prefers(warrior.getType()));

        engine.tick();
        GameEvent rain = onlyCast();
        assertEquals("fire-rain", rain.ability());
        assertEquals(mage.getPosition(), new Position(rain.x2(), rain.y2()), "the rain falls on the mage, not the nearer warrior");

        engine.tick();
        GameEvent bolt = onlyCast();
        assertEquals("ember-bolt", bolt.ability());
        assertEquals(mage.getId(), bolt.b(), "the bolt flies past the warrior to the mage");

        mage.collapse();
        pass(50);
        GameEvent next = onlyCast();
        assertEquals("ember-bolt", next.ability());
        assertEquals(warrior.getId(), next.b(), "no mage in reach: the nearest will do");
    }

    @Test
    void anAreaSkillLandsOnTheThickestCluster() {
        engine.spawn(witch, Unit.NEUTRAL, new Position(15, 10));
        post(16, 10);
        post(20, 12);
        Unit middle = post(21, 12);
        post(22, 12);

        engine.tick();

        GameEvent rain = onlyCast();
        assertEquals("fire-rain", rain.ability());
        assertEquals(middle.getPosition(), new Position(rain.x2(), rain.y2()), "three under it beat the lone post");
        assertEquals(5000 - 30, middle.getHp());
        assertEquals(5000, engine.unitAt(new Position(16, 10)).getHp(), "the lone post is spared");
    }

    @Test
    void aRayHitsEveryoneOnItsLine() {
        GameEngine world = newEngine(7, new GameMap(30, 30, List.of(new Obstacle(24, 0, 24, 29, Terrain.RUINS))));
        Player player = join(world);
        world.spawn(eye, Unit.NEUTRAL, new Position(5, 10));
        Unit first = world.spawn(POST, player.getId(), new Position(8, 10));
        Unit second = world.spawn(POST, player.getId(), new Position(12, 10));
        Unit third = world.spawn(POST, player.getId(), new Position(20, 10));
        Unit beyond = world.spawn(POST, player.getId(), new Position(26, 10));
        Unit aside = world.spawn(POST, player.getId(), new Position(12, 12));
        Unit wild = world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(16, 10));

        world.tick();

        GameEvent ray = world.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.CAST).findFirst().orElseThrow();
        assertEquals("ray", ray.ability());
        assertEquals(first.getPosition(), new Position(ray.x2(), ray.y2()), "aimed at the nearest");
        assertEquals(5000 - 120, first.getHp());
        assertEquals(5000 - 120, second.getHp());
        assertEquals(5000 - 120, third.getHp(), "everyone on the line");
        assertEquals(5000, beyond.getHp(), "the ruins stop it");
        assertEquals(5000, aside.getHp(), "off the line");
        assertEquals(UnitType.WOLF.maxHp, wild.getHp(), "its own side is untouched");
    }

    @Test
    void aScreamScattersCorpsesButNotTheOssuary() {
        GameEngine world = new GameEngine(new GameMap(30, 30, List.of()),
                GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100), new Random(7));
        Player player = join(world);
        for (Position at : List.of(new Position(2, 2), new Position(27, 3), new Position(14, 12))) {
            world.spawn(UnitType.WOLF, Unit.NEUTRAL, at).collapse();
        }
        world.tick();
        assertEquals(3, world.getCorpses().size(), "three wolves lie on the field");
        assertTrue(player.store(UnitType.WOLF));
        assertTrue(player.store(UnitType.SKELETON_WARRIOR));

        Unit hag = world.spawn(wailer, Unit.NEUTRAL, new Position(15, 10));
        world.spawn(POST, player.getId(), new Position(17, 10));
        for (int i = 0; i < 5; i++) world.tick();
        assertEquals(3, world.getCorpses().size(), "unhurt, it doesn't scream");

        hag.takeDamage(201, player.getId());
        world.tick();

        assertEquals(List.of("scream"), world.getEvents().stream()
                .filter(e -> e.kind() == GameEvent.Kind.CAST).map(GameEvent::ability).toList());
        assertEquals(List.of(), List.copyOf(world.getCorpses()), "every corpse on the field is gone, near or far");
        assertEquals(List.of(UnitType.WOLF, UnitType.SKELETON_WARRIOR), player.ossuary(), "the ossuary's are untouched");
    }

    @Test
    void ringsBreakInTurn() {
        Unit queen = engine.spawn(warden, Unit.NEUTRAL, new Position(15, 10));
        long start = engine.getTick();

        assertEquals(List.of(at(start, "fire-ring")), casts(queen, 1), "out of combat, the first ring goes up at once");
        assertEquals(400, queen.getShield());
        assertEquals(Element.ICE, queen.getShieldBreaks());
        assertEquals(List.of(), casts(queen, 20), "one ring at a time");

        int hp = queen.getHp();
        queen.takeDamage(300, Element.FIRE, vel.getId());
        queen.takeDamage(300, Element.PHYSICAL, vel.getId());
        queen.takeDamage(300, Element.LIGHTNING, vel.getId());
        assertEquals(hp, queen.getHp(), "any other element is stopped whole");
        assertEquals(400, queen.getShield(), "and doesn't wear the ring");

        queen.takeDamage(300, Element.ICE, vel.getId());
        assertEquals(100, queen.getShield(), "ice wears it as a normal shield");
        assertEquals(hp, queen.getHp());
        queen.takeDamage(150, Element.ICE, vel.getId());
        assertEquals(0, queen.getShield());
        assertEquals(hp - 50, queen.getHp(), "what the ring couldn't hold goes through");
        assertEquals(null, queen.getShieldBreaks(), "the ring is broken");

        long now = engine.getTick();
        assertEquals(List.of(at(now, "frost-ring")), casts(queen, 1), "the next ring goes up when the one before breaks");
        assertEquals(Element.FIRE, queen.getShieldBreaks());
        queen.takeDamage(400, Element.ICE, vel.getId());
        assertEquals(400, queen.getShield(), "the frost ring shrugs off ice");
        queen.takeDamage(400, Element.FIRE, vel.getId());

        now = engine.getTick();
        assertEquals(List.of(at(now, "storm-ring")), casts(queen, 1));
        queen.takeDamage(400, Element.WIND, vel.getId());
        now = engine.getTick();
        assertEquals(List.of(at(now, "gale-ring")), casts(queen, 1));
        queen.takeDamage(400, Element.LIGHTNING, vel.getId());

        assertEquals(List.of(), casts(queen, 50), "four rings, each once");
        hp = queen.getHp();
        queen.takeDamage(100, Element.FIRE, vel.getId());
        assertEquals(hp - 100, queen.getHp(), "with every ring broken, fire burns again");
    }

    @Test
    void aLearnedThrowReachesFurther() {
        Ability corpseThrow = Roster.builtIn().necromancer().ability("corpse-throw");
        assertEquals("Corpse Throw", corpseThrow.label());
        assertEquals(null, corpseThrow.slot(), "no slot and no key: it is never cast");
        assertEquals(Ability.Target.SELF, corpseThrow.target());
        assertEquals(0, corpseThrow.cost());
        assertEquals(0, corpseThrow.cooldownTicks());
        assertEquals(List.of(new Effect.Native(Effect.Native.Kind.THROW)), corpseThrow.effects());
        assertTrue(Roster.builtIn().necromancer().locked().contains("corpse-throw"), "a chapter teaches it");

        // A rift down the middle; posts on the far side are the necromancer's eyes there.
        GameEngine world = newEngine(7, new GameMap(40, 30, List.of(new Obstacle(10, 0, 12, 29, Terrain.ABYSS))));
        Player player = join(world);
        Unit necromancer = world.commanderOf(player);
        world.place(necromancer, new Position(4, 15));
        necromancer.orderIdle();
        world.spawn(POST, player.getId(), new Position(18, 15));
        world.spawn(POST, player.getId(), new Position(22, 15));
        player.restoreOssuary(List.of(UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT, UnitType.KNIGHT));
        assertEquals(6, world.getRules().explodeThrowRange(), "by default a corpse is thrown as far as one is raised");
        assertEquals(6, world.explodeThrowRange(player));

        // The reach forgives 2 tiles of walking (corpse-explosion.md §7), so 9 tiles is the first refused.
        assertEquals(List.of("Too far away. Move within 6 tiles of the spot."), drop(world, player, 13, 15));
        assertEquals(List.of(), drop(world, player, 10, 15), "6 tiles, onto the rift's edge");
        assertEquals(new Position(10, 15), lastExplosion(world));
        assertEquals(3, player.ossuary().size());
        Command.Cast cast = new Command.Cast(player.getId(), "corpse-throw", null, null);
        world.submit(cast);
        world.tick();
        assertTrue(world.getEvents().stream().noneMatch(e -> e.kind() == GameEvent.Kind.CAST), "a locked passive is never cast");

        world.learn("corpse-throw", true);
        assertEquals(List.of("You learned Corpse Throw."), player.takeNotices());
        assertEquals(14, world.explodeThrowRange(player));

        assertEquals(List.of(), drop(world, player, 18, 15), "14 tiles, across the rift");
        assertEquals(new Position(18, 15), lastExplosion(world));
        assertEquals(List.of("Too far away. Move within 14 tiles of the spot."), drop(world, player, 21, 15));
        assertEquals(List.of("You can't see that spot."), drop(world, player, 17, 3), "within reach but in the dark");
        assertEquals(2, player.ossuary().size());

        world.submit(cast);
        world.tick();
        assertTrue(world.getEvents().stream().noneMatch(e -> e.kind() == GameEvent.Kind.CAST), "learned, it is still never cast");

        // Once the blast is aimed, a stored corpse thrown to a spot reaches from there.
        player.restoreProgress(6, 0, 0, 0);
        Unit far = world.spawn(UnitType.WOLF, Unit.NEUTRAL, new Position(26, 15));
        assertEquals(List.of("Too far from the corpse. Targets must be within 10 tiles of it."),
                explodeAt(world, player, null, far));
        assertEquals(List.of(), explodeAt(world, player, new Position(17, 15), far));
        assertTrue(far.getHp() < UnitType.WOLF.maxHp || !far.isAlive(), "thrown to 17, the wolf at 26 is in reach");
    }

    /** Drops the first stored corpse on a tile at Burst; the notices it got. */
    private static List<String> drop(GameEngine world, Player player, int x, int y) {
        player.takeNotices();
        player.setSoul(100);
        world.submit(new Command.Explode(player.getId(), null, 0, new Position(x, y), List.of()));
        world.tick();
        return player.takeNotices().stream().filter(n -> !n.startsWith("Corpse Explosion grows")).toList();
    }

    /** Sends the first stored corpse at one target, thrown to {@code tile} or not; the notices it got. */
    private static List<String> explodeAt(GameEngine world, Player player, Position tile, Unit target) {
        player.takeNotices();
        player.setSoul(100);
        world.submit(new Command.Explode(player.getId(), null, 0, tile, List.of(target.getId())));
        world.tick();
        return player.takeNotices().stream().filter(n -> !n.startsWith("Corpse Explosion grows")).toList();
    }

    private static Position lastExplosion(GameEngine world) {
        GameEvent e = world.getEvents().stream().filter(ev -> ev.kind() == GameEvent.Kind.EXPLOSION).reduce((a, b) -> b).orElseThrow();
        return new Position(e.x(), e.y());
    }

    @Test
    void skillsReplayFromASeedAndASave() {
        List<String> first = skirmish(11, -1);
        List<String> second = skirmish(11, -1);

        assertTrue(first.size() > 5, "the boss casts through the fight: " + first);
        assertEquals(first, second, "two runs from one seed cast the same skills on the same ticks");

        List<String> resumed = skirmish(11, 200);
        assertTrue(first.stream().anyMatch(c -> Long.parseLong(c.split(":")[0]) >= 200), "it casts after the save too");
        assertEquals(first, resumed, "saved mid-fight and resumed, it casts the same skills on the same ticks");
    }

    /**
     * The boss against a small legion that fights back, wounded below half at 15 s, for 40 s; every cast
     * as tick:caster:ability. At tick {@code saveAt} (-1 for never) the world is captured and played on
     * from what SaveGameCodec reads back, the generator carried over as a save carries it.
     */
    private static List<String> skirmish(long seed, int saveAt) {
        Random random = new Random(seed);
        GameEngine world = new GameEngine(new GameMap(30, 30, List.of()), rules(), random);
        Player player = join(world);
        int bossId = world.spawn(tortoise, Unit.NEUTRAL, new Position(15, 10)).getId();
        List<Integer> legion = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            legion.add(world.spawn(UnitType.SKELETON_WARRIOR, player.getId(), new Position(10 + i, 14)).getId());
        }
        world.submit(new Command.Attack(player.getId(), legion, bossId));
        world.spawn(POST, player.getId(), new Position(15, 6));  // keeps it in combat once the legion is bone
        List<String> casts = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            if (i == saveAt) world = throughASave(world, random);
            if (i == 150) world.getUnit(bossId).takeDamage(900, player.getId());
            world.tick();
            for (GameEvent e : world.getEvents()) {
                if (e.kind() == GameEvent.Kind.CAST) casts.add(world.getTick() - 1 + ":" + e.a() + ":" + e.ability());
            }
        }
        return casts;
    }

    // ------------------------------------------------------------------ helpers

    /** Writes the world and its generator as a save file would, reads them back and rebuilds the world. */
    static GameEngine throughASave(GameEngine world, Random random) {
        SaveGame save = new SaveGame(SaveGame.FORMAT, "test", Instant.parse("2026-12-01T09:00:00Z"), "/nowhere",
                "A Skills Campaign", "0", RandomState.of(random),
                new StoryState(0, -1, 0, new ChapterRunState(0, List.of(), List.of(), List.of(), List.of(), 0, false,
                        ChapterRun.Outcome.PLAYING)),
                world.capture());
        SaveGame loaded = SaveGameCodec.fromJson(SaveGameCodec.toJson(save));
        return GameEngine.rebuild(world.getMap(), world.getRules(), RandomState.restore(loaded.random()), loaded.engine());
    }

    private Unit post(int x, int y) {
        return engine.spawn(POST, vel.getId(), new Position(x, y));
    }

    /** Runs the world on, returning the creature's casts as "tick:ability", the tick being the one cast in. */
    private List<String> casts(Unit caster, int ticks) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < ticks; i++) {
            engine.tick();
            out.addAll(castsThisTick(caster));
        }
        return out;
    }

    private GameEvent onlyCast() {
        List<GameEvent> casts = engine.getEvents().stream().filter(e -> e.kind() == GameEvent.Kind.CAST).toList();
        assertEquals(1, casts.size(), casts.toString());
        return casts.get(0);
    }

    private List<String> castsThisTick(Unit caster) {
        List<String> out = new ArrayList<>();
        for (GameEvent e : engine.getEvents()) {
            if (e.kind() == GameEvent.Kind.CAST && e.a() == caster.getId()) out.add(at(engine.getTick() - 1, e.ability()));
        }
        return out;
    }

    private static String at(long tick, String ability) {
        return tick + ":" + ability;
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }
}
