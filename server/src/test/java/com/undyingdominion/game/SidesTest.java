package com.undyingdominion.game;

import com.undyingdominion.net.SnapshotWriter;
import com.undyingdominion.world.GameMap;
import com.undyingdominion.world.Position;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docs/design/teams.md §3 "Sides": in a world where players 1 and 2 are on one team and player 3 is
 * alone, nothing a team-mate does lowers the other's hp, help reaches team-mates, and each player
 * still commands only their own units. Player 3 is the control: every case also hits or refuses them,
 * so a passing case can't be one where the effect simply did nothing.
 */
class SidesTest {

    private static final int TEAM = 1;

    private final Roster roster = Roster.builtIn();
    private GameEngine engine;

    @BeforeEach
    void setUp() {
        GameRules rules = GameRules.defaults().maxNeutrals(0).soulRegenPerSecond(0).startingSoul(100).corpses(false);
        engine = new GameEngine(new GameMap(30, 30, List.of()), rules, new Random(7));
    }

    // #1
    @Test
    void withNoTeamsEveryPlayerIsAlone() {
        Sides sides = new Sides();
        assertEquals(0, sides.teamOf(1));
        assertTrue(sides.friendly(1, 1), "you are friendly to yourself");
        assertFalse(sides.friendly(1, 2));
        assertTrue(sides.friendly(Unit.NEUTRAL, Unit.NEUTRAL), "the wild share one owner");
        assertFalse(sides.friendly(1, Unit.NEUTRAL));
        assertEquals(Set.of(), sides.mates(1));

        sides.assign(1, 2);
        sides.assign(3, 2);
        sides.assign(4, 3);
        assertTrue(sides.friendly(1, 3) && sides.friendly(3, 1), "team-mates, both ways");
        assertFalse(sides.friendly(1, 4), "another team");
        assertFalse(sides.friendly(1, 2), "never assigned");
        assertEquals(0, sides.teamOf(Unit.NEUTRAL), "nobody ≤ 0 has a team");
        assertEquals(Set.of(3), sides.mates(1));
        assertEquals(Set.of(), sides.mates(2));
        assertThrows(IllegalArgumentException.class, () -> sides.assign(5, 0));
        assertThrows(IllegalArgumentException.class, () -> sides.assign(5, 5));
        assertThrows(IllegalArgumentException.class, () -> sides.assign(Unit.NEUTRAL, 1));

        // An engine starts with nobody on a team: a Fireball hits player 2 and Mending Light can't reach them.
        Player maren = join("Maren", "ELEMENTALIST", 0, 5, 5);
        Player ilse = join("Ilse", "GROVE_ELDER", 0, 5, 12);
        assertEquals(0, engine.sides().teamOf(ilse.getId()));
        Unit ward = engine.spawn(UnitType.GRAVE_WARDEN, ilse.getId(), new Position(10, 5));
        cast(maren, "fireball", null, new Position(10, 5));
        assertTrue(ward.getHp() < 40, "an unteamed player's unit is an enemy");

        unit(maren).takeDamage(30, ilse.getId());
        int soul = ilse.getSoul();
        int hp = unit(maren).getHp();
        cast(ilse, "mending-light", unit(maren));
        assertEquals(hp, unit(maren).getHp(), "Mending Light is for your own side");
        assertEquals(soul, ilse.getSoul(), "and a refused cast costs nothing");
    }

    // #2
    @Test
    void teamMatesNeverHitEachOther() {
        Player aldo = join("Aldo", "BULWARK", TEAM, 5, 5);
        Player bryn = join("Bryn", "SEER", TEAM, 6, 5);
        Player cato = join("Cato", "SEER", 0, 27, 27);

        // An attack order on a team-mate's commander is a move to it, as on your own unit.
        engine.submit(new Command.Attack(aldo.getId(), List.of(unit(aldo).getId()), unit(bryn).getId()));
        engine.tick();
        assertNotEquals(Unit.Order.ATTACK, unit(aldo).getOrder());

        // Kill credit: a team-mate's last hit is a guard, not a reward.
        Unit felled = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(5, 25));
        int kills = aldo.getKills();
        int soul = aldo.getSoul();
        felled.takeDamage(100, aldo.getId());
        engine.tick();
        assertEquals(kills, aldo.getKills(), "no kill for felling a team-mate's unit");
        assertEquals(soul, aldo.getSoul(), "and no soul");

        // A Lich splashes round its target: Cato's warden beside the target is hit, Bryn's is not.
        Unit lich = engine.spawn(UnitType.LICH, aldo.getId(), new Position(9, 20));
        Unit target = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(12, 20));
        Unit catoBeside = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(12, 21));
        Unit brynBeside = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(13, 20));
        Unit brynNear = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(9, 21));
        engine.submit(new Command.Attack(aldo.getId(), List.of(lich.getId()), target.getId()));
        pass(60);

        assertTrue(target.getHp() < 40 && catoBeside.getHp() < 40, "the target and the enemy beside it are hit");
        assertEquals(40, brynBeside.getHp(), "a team-mate's unit beside the target is never splashed");
        assertEquals(40, brynNear.getHp(), "nor picked as a target, though it stands beside the Lich");
        assertEquals(unit(bryn).getType().maxHp, unit(bryn).getHp(), "the Bulwark never struck Bryn");
        assertEquals(unit(aldo).getType().maxHp, unit(aldo).getHp());
    }

    // #3
    @Test
    void areasAndDashesSpareTeamMates() {
        Player maren = join("Maren", "ELEMENTALIST", TEAM, 5, 5);
        Player liora = join("Liora", "FLAME_DANCER", TEAM, 5, 15);
        Player cato = join("Cato", "SEER", 0, 27, 27);

        // Fireball: radius 1 round (10, 5).
        Unit lioraWard = engine.spawn(UnitType.GRAVE_WARDEN, liora.getId(), new Position(10, 5));
        Unit catoWard = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(10, 6));
        cast(maren, "fireball", null, new Position(10, 5));
        assertEquals(40, lioraWard.getHp(), "Fireball spares a team-mate's unit at its centre");
        assertTrue(catoWard.getHp() < 40, "and hits the enemy beside it");

        // Frost Ring: radius 2 round Maren, damage and a slow, for enemies only.
        Unit lioraFrost = engine.spawn(UnitType.GRAVE_WARDEN, liora.getId(), new Position(6, 6));
        Unit catoFrost = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(4, 6));
        cast(maren, "frost-ring");
        assertTrue(catoFrost.getHp() < 40 && catoFrost.has(Status.SLOW), "Frost Ring hits and slows the enemy");
        assertEquals(40, lioraFrost.getHp(), "and spares a team-mate's unit in the same ring");
        assertFalse(lioraFrost.has(Status.SLOW));

        // Iron Stance: the Bulwark taunts every enemy within 3, never a team-mate's unit.
        Player aldo = join("Aldo", "BULWARK", TEAM, 20, 5);
        Unit lioraTaunted = engine.spawn(UnitType.SKELETON_WARRIOR, liora.getId(), new Position(22, 5));
        Unit catoTaunted = engine.spawn(UnitType.SKELETON_WARRIOR, cato.getId(), new Position(20, 7));
        cast(aldo, "iron-stance");
        assertTrue(catoTaunted.has(Status.TAUNTED), "Iron Stance taunts the enemy");
        assertFalse(lioraTaunted.has(Status.TAUNTED), "but not a team-mate's unit");

        // Flame Waltz: cuts what it passes beside and burns round the landing at (9, 15).
        Unit marenPassed = engine.spawn(UnitType.GRAVE_WARDEN, maren.getId(), new Position(7, 16));
        Unit catoPassed = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(7, 14));
        Unit marenLanding = engine.spawn(UnitType.GRAVE_WARDEN, maren.getId(), new Position(10, 16));
        Unit catoLanding = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(10, 14));
        cast(liora, "flame-waltz", null, new Position(9, 15));
        assertEquals(new Position(9, 15), unit(liora).getPosition());
        assertTrue(catoPassed.getHp() < 40, "the enemy passed is cut");
        assertTrue(catoLanding.has(Status.BURNING), "the enemy at the landing burns");
        assertEquals(40, marenPassed.getHp(), "a dash past a team-mate's unit hurts nobody");
        assertFalse(marenLanding.has(Status.BURNING), "and the landing's fire doesn't touch them");
        pass(60);
        assertEquals(40, marenLanding.getHp(), "no burn, no strike, nothing lowers a team-mate's hp");
        assertEquals(40, marenPassed.getHp());
    }

    // #4
    @Test
    void allyAbilitiesReachTeamMates() {
        Player ilse = join("Ilse", "GROVE_ELDER", TEAM, 5, 5);
        Player morrow = join("Morrow", "HEXER", TEAM, 8, 5);
        Player cato = join("Cato", "SEER", 0, 8, 9);

        unit(cato).takeDamage(30, morrow.getId());
        int soul = ilse.getSoul();
        int catoHp = unit(cato).getHp();
        cast(ilse, "mending-light", unit(cato));
        assertEquals(soul, ilse.getSoul(), "Mending Light can't be aimed at an enemy");
        assertTrue(unit(cato).getHp() <= catoHp, "and heals nothing");

        unit(morrow).takeDamage(30, cato.getId());
        int morrowHp = unit(morrow).getHp();
        cast(ilse, "mending-light", unit(morrow));
        assertTrue(unit(morrow).getHp() > morrowHp, "Mending Light heals a team-mate's commander");
        assertTrue(ilse.getSoul() < soul);

        int morrowSoul = morrow.getSoul();
        int ilseHp = unit(ilse).getHp();
        cast(morrow, "hexfire", unit(ilse));
        assertEquals(morrowSoul, morrow.getSoul(), "Hexfire can't be aimed at a team-mate");
        assertEquals(ilseHp, unit(ilse).getHp());
        cast(morrow, "hexfire", unit(cato));
        assertTrue(morrow.getSoul() < morrowSoul, "but at the enemy, yes");
    }

    // #5
    @Test
    void healsBuffsAndAurasReachTeamMates() {
        Player wen = join("Wen", "SPRING_ELDER", TEAM, 5, 5);
        Player hale = join("Hale", "LIGHTWARD", TEAM, 7, 5);
        Player cato = join("Cato", "SEER", 0, 27, 27);
        Unit haleWard = engine.spawn(UnitType.GRAVE_WARDEN, hale.getId(), new Position(6, 7));
        Unit catoWard = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(4, 7));
        Unit wenWard = engine.spawn(UnitType.GRAVE_WARDEN, wen.getId(), new Position(8, 7));
        unit(hale).takeDamage(40, Unit.NEUTRAL);
        haleWard.takeDamage(20, Unit.NEUTRAL);
        catoWard.takeDamage(20, Unit.NEUTRAL);
        int haleHp = unit(hale).getHp();

        cast(wen, "wellspring");

        assertTrue(unit(hale).getHp() > haleHp, "Wellspring heals a team-mate's commander");
        assertTrue(haleWard.getHp() > 20, "and a team-mate's retinue");
        assertTrue(catoWard.getHp() <= 20, "but not an enemy in the same ring");

        // Hale's Holy Aura (REGEN, radius 3) is refreshed each second on his and Wen's units, not on Cato's.
        pass(engine.getRules().ticksPerSecond());
        assertTrue(wenWard.has(Status.REGEN), "an aura reaches a team-mate's units");
        assertTrue(haleWard.has(Status.REGEN));
        assertFalse(catoWard.has(Status.REGEN), "and stops at the enemy");

        // Shield Wall: a ward on every friendly unit within 3 of the Grove Knight, the enemy's left bare.
        Player tor = join("Tor", "GROVE_KNIGHT", TEAM, 20, 20);
        Unit haleShielded = engine.spawn(UnitType.GRAVE_WARDEN, hale.getId(), new Position(21, 21));
        Unit catoBare = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(19, 21));
        cast(tor, "shield-wall");
        assertTrue(haleShielded.has(Status.WARD), "Shield Wall wards a team-mate's unit");
        assertFalse(catoBare.has(Status.WARD), "not an enemy's");
    }

    // #6
    @Test
    void trapsSpareTeamMates() {
        Player vel = join("Vel", "SEER", TEAM, 2, 2);
        Player bryn = join("Bryn", "SEER", TEAM, 2, 27);
        Player cato = join("Cato", "SEER", 0, 27, 27);
        Unit warden = engine.spawn(UnitType.GRAVE_WARDEN, vel.getId(), new Position(15, 15));
        engine.submit(new Command.SetTrap(vel.getId(), List.of(warden.getId())));
        pass(engine.getRules().trapSetTicks() + 2);
        assertEquals(1, engine.getTraps().size());
        Position trapAt = engine.getTraps().iterator().next().position();

        Unit brynWard = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(20, 20));
        engine.place(brynWard, trapAt);
        assertEquals(40, brynWard.getHp(), "a team-mate walks over your trap unharmed");
        assertEquals(1, engine.getTraps().size(), "and it stays laid");

        engine.place(brynWard, new Position(20, 20));
        Unit catoWard = engine.spawn(UnitType.GRAVE_WARDEN, cato.getId(), new Position(21, 21));
        engine.place(catoWard, trapAt);
        assertEquals(40 - engine.getRules().trapDamage(), catoWard.getHp(), "an enemy springs it");
        assertTrue(engine.getTraps().isEmpty());
    }

    // #7
    @Test
    void teamMatesShareSight() {
        Player vel = join("Vel", "SEER", TEAM, 3, 3);
        Player umbra = join("Umbra", "SHADE", TEAM, 25, 25);
        Player cato = join("Cato", "SHADE", 0, 25, 3);

        // A team-mate's units are your eyes: Vel sees round Umbra, across the map; Cato, alone, doesn't.
        Position byUmbra = new Position(24, 24);
        assertTrue(engine.sightOf(vel).sees(byUmbra), "a team-mate's units uncover tiles for you");
        assertFalse(engine.sightOf(cato).sees(byUmbra), "not for an enemy");

        // Vel's Foresight is Umbra's too.
        Position foreseen = new Position(13, 13);
        assertFalse(engine.sightOf(umbra).sees(foreseen), "nobody on the team sees it yet");
        cast(vel, "foresight", null, foreseen);
        assertTrue(engine.sightOf(umbra).sees(foreseen), "a team-mate's reveal uncovers tiles for you");
        assertFalse(engine.sightOf(cato).sees(foreseen));

        // A stealthed team-mate stays on your screen; an enemy beside it but not next to it loses it.
        Unit catoSkeleton = engine.spawn(UnitType.SKELETON_WARRIOR, cato.getId(), new Position(21, 25));
        cast(umbra, "stealth");
        assertTrue(unit(umbra).has(Status.STEALTHED));
        assertTrue(engine.sightOf(cato).sees(unit(umbra).getPosition()), "Cato's skeleton sees the tile");
        assertFalse(engine.sightOf(cato).shows(unit(umbra)), "stealth hides Umbra from the enemy");
        assertTrue(engine.sightOf(vel).shows(unit(umbra)), "and never from a team-mate");
        engine.place(catoSkeleton, new Position(2, 27));

        // Umbra's Shadow Sight (radius 4) uncovers a stealthed enemy for Vel, whose Seer can't see through stealth.
        engine.place(unit(cato), new Position(25, 22));
        cast(cato, "stealth");
        assertTrue(unit(cato).has(Status.STEALTHED));
        assertTrue(engine.sightOf(umbra).shows(unit(cato)), "Umbra's Shadow Sight finds Cato");
        assertTrue(engine.sightOf(vel).shows(unit(cato)), "and finds him for the whole team");
    }

    // #8
    @Test
    void teamMatesSeeEachOthersTrapsAndStatuses() {
        Player vel = join("Vel", "SEER", TEAM, 2, 2);
        Player bryn = join("Bryn", "SEER", TEAM, 2, 27);
        Player cato = join("Cato", "SEER", 0, 27, 2);
        Unit warden = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(15, 15));
        engine.submit(new Command.SetTrap(bryn.getId(), List.of(warden.getId())));
        pass(engine.getRules().trapSetTicks() + 2);
        assertEquals(1, engine.getTraps().size());
        Trap trap = engine.getTraps().iterator().next();
        engine.place(warden, new Position(20, 25));
        Unit catoEye = engine.spawn(UnitType.SKELETON_WARRIOR, cato.getId(), new Position(20, 21));
        engine.applyStatus(warden, Status.REGEN, 5, engine.getTick() + 100, warden);

        JSONObject velState = state(vel);
        JSONObject catoState = state(cato);
        assertTrue(traps(velState).contains(trap.id()), "a team-mate's trap is known to you");
        assertFalse(traps(catoState).contains(trap.id()), "not to an enemy who hasn't found it");
        assertTrue(statusesOf(velState, warden).contains("regen"), "you see a team-mate's Regen");
        assertTrue(catoEye.isAlive());
        assertEquals(List.of(), statusesOf(catoState, warden), "an enemy sees the unit but not its Regen");
    }

    // #9
    @Test
    void teamMatesCantCommandEachOther() {
        Player aldo = join("Aldo", "BULWARK", TEAM, 5, 5);
        Player bryn = join("Bryn", "SEER", TEAM, 10, 10);
        Unit brynWard = engine.spawn(UnitType.GRAVE_WARDEN, bryn.getId(), new Position(12, 10));
        Position commanderAt = unit(bryn).getPosition();

        engine.submit(new Command.Move(aldo.getId(), List.of(unit(bryn).getId(), brynWard.getId()), new Position(20, 20), false));
        engine.submit(new Command.SetTrap(aldo.getId(), List.of(brynWard.getId())));
        pass(20);

        assertEquals(commanderAt, unit(bryn).getPosition(), "you can't order a team-mate's commander");
        assertEquals(new Position(12, 10), brynWard.getPosition(), "or their retinue");
        assertEquals(Unit.Order.IDLE, brynWard.getOrder());
    }

    // ------------------------------------------------------------------ helpers

    /** Joins a player on {@code team} (0 for none), with their commander put at (x, y). */
    private Player join(String name, String commander, int team, int x, int y) {
        int id = engine.allocatePlayerId();
        if (team != 0) engine.sides().assign(id, team);
        engine.submit(new Command.Join(id, name, roster.get(commander)));
        engine.tick();
        Player player = engine.getPlayer(id);
        Unit unit = unit(player);
        Position at = new Position(x, y);
        Unit there = engine.getUnits().stream().filter(u -> u.getPosition().equals(at) && u != unit).findFirst().orElse(null);
        if (there != null) engine.place(there, new Position(29, 29 - id));
        engine.place(unit, at);
        unit.orderIdle();
        player.takeNotices();
        return player;
    }

    private Unit unit(Player player) {
        return engine.commanderOf(player);
    }

    private void cast(Player player, String ability) {
        cast(player, ability, null, null);
    }

    private void cast(Player player, String ability, Unit target) {
        cast(player, ability, target, null);
    }

    private void cast(Player player, String ability, Unit target, Position tile) {
        engine.submit(new Command.Cast(player.getId(), ability, target == null ? null : target.getId(), tile));
        engine.tick();
    }

    private JSONObject state(Player player) {
        return new JSONObject(SnapshotWriter.state(engine, player, SnapshotWriter.scoreboard(engine)));
    }

    private static List<Integer> traps(JSONObject state) {
        JSONArray traps = state.getJSONArray("traps");
        return java.util.stream.IntStream.range(0, traps.length()).mapToObj(i -> traps.getJSONObject(i).getInt("id")).toList();
    }

    /** The status ids listed on {@code unit} in this state; fails when the unit isn't listed at all. */
    private static List<String> statusesOf(JSONObject state, Unit unit) {
        JSONArray units = state.getJSONArray("units");
        for (int i = 0; i < units.length(); i++) {
            JSONObject json = units.getJSONObject(i);
            if (json.getInt("id") != unit.getId()) continue;
            JSONArray statuses = json.getJSONArray("statuses");
            return java.util.stream.IntStream.range(0, statuses.length()).mapToObj(j -> statuses.getJSONObject(j).getString("id")).toList();
        }
        throw new AssertionError("unit " + unit.getId() + " is not in the state");
    }

    private void pass(int ticks) {
        for (int i = 0; i < ticks; i++) engine.tick();
    }
}
