// Every order the player can give, used by the keyboard, the mouse and the command bar alike.

import {
  game, selectedUnits, myNecromancer, corpseNear, isMine, unitNear, canTarget, aimedAbility, explodeStage,
  mySummons, isElite,
} from './state.js';
import { notice, showModeHint } from './hud.js';
import { needsTarget } from './kits.js';

function selectedIds() {
  return selectedUnits().map((u) => u.id);
}

function marker(x, y, hostile) {
  game.effects.push({ kind: 'marker', x, y, hostile, t0: performance.now(), duration: 450 });
}

export function setMode(mode) {
  // The corpse in hand belongs to Corpse Explosion's steps; any other mode lets it go.
  if (!mode?.startsWith('explode')) game.explodeHand = null;
  game.mode = mode;
  showModeHint(mode);
}

export function summon(type) {
  game.send({ command: 'summon', unit: type });
}

export function moveTo(x, y, attackMove) {
  const units = selectedIds();
  if (units.length === 0) return;
  game.send({ command: 'move', units, x, y, attackMove });
  marker(x, y, attackMove);
}

/** Steers the necromancer toward a nearby tile without touching the selection or drawing a marker. */
export function walkTo(x, y) {
  const necromancer = myNecromancer();
  if (necromancer) game.send({ command: 'move', units: [necromancer.id], x, y, attackMove: false });
}

export function halt() {
  const necromancer = myNecromancer();
  if (necromancer) game.send({ command: 'stop', units: [necromancer.id] });
}

export function attack(target) {
  const units = selectedIds();
  if (units.length === 0) return;
  game.send({ command: 'attack', units, target: target.id });
  marker(target.x, target.y, true);
}

export function stop() {
  const units = selectedIds();
  if (units.length) game.send({ command: 'stop', units });
}

/**
 * Marches the selected legion members to the necromancer, or the whole legion when none are
 * selected. Returns whether anyone was sent.
 */
export function gather(showMarker) {
  const necromancer = myNecromancer();
  if (!necromancer) {
    if (showMarker) notice('There is no necromancer to gather to.', true);
    return false;
  }
  let units = selectedUnits().filter((u) => u.id !== necromancer.id);
  if (units.length === 0) {
    units = [...game.units.values()].filter((u) => isMine(u) && u.id !== necromancer.id);
  }
  if (units.length === 0) {
    if (showMarker) notice('You have no legion to gather.', true);
    return false;
  }
  game.send({ command: 'move', units: units.map((u) => u.id), x: necromancer.x, y: necromancer.y, attackMove: false });
  if (showMarker) marker(necromancer.x, necromancer.y, false);
  return true;
}

/** Pauses the world for everyone, or resumes it if a player or the host paused it. */
export function togglePause() {
  // A player can't pause a match, in any phase (docs/design/matches.md §12 #6).
  if (game.match) return;
  if (!game.paused) game.send({ command: 'pause' });
  else if (!['story', 'lobby', 'over'].includes(game.paused.reason)) game.send({ command: 'resume' });
}

/** Saves a solo campaign under a name; with force, replaces a save of that name. */
export function saveGame(name, force) {
  game.send({ command: 'save', name, force });
}

/** On the finale: carry on into the arc that follows (docs/design/modes.md §12.2). */
export function nextArc() {
  game.send({ command: 'next-arc' });
}

export function fuse() {
  const units = selectedUnits().filter((u) => u.type === 'SKELETON_WARRIOR').map((u) => u.id);
  if (units.length < game.rules.fuseCount) {
    notice(`Select at least ${game.rules.fuseCount} Skeleton Warriors to fuse.`, true);
    return;
  }
  game.send({ command: 'fuse', units });
}

const DISMISS_CONFIRM_MS = 3000;
let dismissArmed = null;  // {ids, until}: the first press, waiting for the second

/**
 * Lets the selected legion members go, freeing their slots. The first press asks, and a second within
 * three seconds, on the same selection, does it. The necromancer is never in the list.
 */
export function dismiss() {
  const necromancer = myNecromancer();
  const units = selectedUnits().filter((u) => u.id !== necromancer?.id).map((u) => u.id);
  if (units.length === 0) {
    notice('Select the legion members to dismiss.', true);
    return;
  }
  const key = units.slice().sort((a, b) => a - b).join(',');
  const now = performance.now();
  if (dismissArmed && dismissArmed.key === key && now < dismissArmed.until) {
    dismissArmed = null;
    game.send({ command: 'dismiss', units });
    for (const id of units) game.selection.delete(id);
    return;
  }
  dismissArmed = { key, until: now + DISMISS_CONFIRM_MS };
  const again = document.body.classList.contains('touch') ? 'Choose Dismiss again' : 'Press Delete again';
  notice(`${again} to dismiss ${units.length === 1 ? 'it' : `these ${units.length}`}. They crumble for good.`);
}

export function mend() {
  const units = selectedIds();
  if (units.length) game.send({ command: 'mend', units });
}

export function layTrap() {
  const units = selectedUnits().filter((u) => game.unitTypes[u.type]?.laysTraps).map((u) => u.id);
  if (units.length === 0) {
    notice('Select a Grave Warden to lay a trap.', true);
    return;
  }
  game.send({ command: 'trap', units });
}

/** Raises the corpse on or next to this tile. Returns whether there was one to raise. */
export function raiseAt(x, y) {
  const corpse = corpseNear(x, y);
  if (!corpse) {
    notice('There is no corpse there.', true);
    return false;
  }
  game.send({ command: 'raise', corpse: corpse.id });
  return true;
}

// ---------------------------------------------------------------- Corpse Explosion (docs/design/corpse-explosion.md)

/**
 * X: the weakest stored corpse in hand, straight to its target step; with an empty ossuary, the step of
 * picking a corpse on the field. The skull or Esc opens the picker for any other (corpse-explosion.md §6.2).
 * X again closes it.
 */
export function beginExplode() {
  if (!myNecromancer()) {
    notice('The dead cannot detonate the dead.', true);
    return;
  }
  if (game.mode === 'explode-target' && explodeStage() === 'SPLIT' && game.explodeHand?.marks.length) {
    detonate();
    return;
  }
  game.explodeHand = null;
  if (game.mode?.startsWith('explode')) {
    setMode(null);
    return;
  }
  const weakest = weakestStored();
  if (weakest < 0) setMode('explode');
  else pickStored(weakest);
}

/** The ossuary index X takes first: the lowest blast, ties to the lowest index; -1 when it is empty. */
export function weakestStored() {
  const ossuary = game.you?.ossuary ?? [];
  let weakest = -1;
  ossuary.forEach((c, i) => { if (weakest < 0 || c.blast < ossuary[weakest].blast) weakest = i; });
  return weakest;
}

/** A stored corpse chosen in the picker: at Burst it's dropped on a tile; later, it strikes from you. */
export function pickStored(index) {
  game.explodeHand = { stored: index, type: game.you?.ossuary?.[index]?.type, from: null, marks: [] };
  setMode(explodeStage() === 'BURST' ? 'explode-drop' : 'explode-target');
}

/** A corpse on the field, picked while choosing. At Burst it goes off where it lies. Returns whether one was there. */
export function explodeAt(x, y) {
  const corpse = corpseNear(x, y);
  if (!corpse) {
    notice('There is no corpse there.', true);
    return false;
  }
  if (explodeStage() === 'BURST') {
    game.send({ command: 'explode', corpse: corpse.id });
    game.explodeHand = null;
    setMode(null);
  } else {
    game.explodeHand = { corpse: corpse.id, type: corpse.type, from: { x: corpse.x, y: corpse.y }, marks: [] };
    setMode('explode-target');
  }
  return true;
}

/** Burst with a stored corpse: drop it on this tile. */
export function dropAt(x, y) {
  const hand = game.explodeHand;
  if (!hand) return;
  game.send({ command: 'explode', stored: hand.stored, type: hand.type, x, y });
  game.explodeHand = null;
  setMode(null);
}

/**
 * The target step: at Directed the enemy here takes the blast at once; at Split it's marked (or
 * unmarked), and the blast goes off when the last mark is placed or on Detonate.
 */
export function markAt(x, y, sx, sy) {
  const hand = game.explodeHand;
  if (!hand) return;
  // Aim assist (controls.md §10): the enemy nearest where the pointer is, drawn or real.
  const unit = unitNear(sx, sy, (u) => !isMine(u));
  if (!unit || isMine(unit)) {
    notice('Choose who the corpse explodes at.', true);
    return;
  }
  if (explodeStage() === 'DIRECTED') {
    hand.marks = [unit.id];
    detonate();
    return;
  }
  const at = hand.marks.indexOf(unit.id);
  if (at >= 0) hand.marks.splice(at, 1);
  else hand.marks.push(unit.id);
  if (hand.marks.length >= (game.rules.explodeSplitMax ?? 3)) detonate();
  else setMode('explode-target');
}

/** Sends the corpse in hand at the marked enemies. */
export function detonate() {
  const hand = game.explodeHand;
  if (!hand || hand.marks.length === 0) {
    notice('Choose who the corpse explodes at.', true);
    return;
  }
  const which = hand.stored != null ? { stored: hand.stored, type: hand.type } : { corpse: hand.corpse };
  game.send({ command: 'explode', ...which, targets: hand.marks });
  game.explodeHand = null;
  setMode(null);
}

/** Esc or a right-click: back one step, from the target to the picker, then closed. */
export function explodeBack() {
  if (game.mode === 'explode-target' || game.mode === 'explode-drop') {
    game.explodeHand = null;
    setMode('explode');
  } else {
    game.explodeHand = null;
    setMode(null);
  }
}

/**
 * B: one press. The server takes the strongest corpse within raising range, and with the ossuary full
 * throws out the weakest held for it (corpse-explosion.md §6.1).
 */
export function beginCollect() {
  if (!myNecromancer()) {
    notice('The dead cannot carry the dead.', true);
    return;
  }
  game.send({ command: 'collect' });
}

export function beginAttackMove() {
  if (game.selection.size === 0) {
    notice('Select units first.', true);
    return;
  }
  setMode('attack-move');
}

export function beginRaise() {
  if (!myNecromancer()) {
    notice('The dead cannot raise the dead.', true);
    return;
  }
  setMode(game.mode === 'raise' ? null : 'raise');
}

/** Replaces the selection with these units, remembering it was chosen as this group (for the who line). */
function selectGroup(kind, units) {
  game.selection.clear();
  for (const unit of units) game.selection.add(unit.id);
  game.selectedAs = { kind, ids: new Set(game.selection) };
}

/**
 * The legion, leaving its three marked summons out (controls.md §9.5). Chosen again while the
 * legion is still the selection, it takes every summon, the marked three included.
 */
export function selectLegion() {
  const as = game.selectedAs;
  const legionHeld = as?.kind === 'legion' && as.ids.size === game.selection.size
    && [...game.selection].every((id) => as.ids.has(id));
  if (legionHeld) selectGroup('all', mySummons());
  else selectGroup('legion', mySummons().filter((u) => !isElite(u)));
}

/** Squad and Same kind wait for a tap on a summon; choosing one again leaves it. */
export function beginSquad() {
  setMode(game.mode === 'squad' ? null : 'squad');
}

export function beginSameKind() {
  setMode(game.mode === 'same-kind' ? null : 'same-kind');
}

const SQUAD_SIZE = 4;  // the summon tapped and this many nearest

/**
 * A summon tapped in Squad: it and its 4 nearest unmarked summons (§9.5). A marked one tapped here
 * leads its squad too; the other two marked summons are never pulled in.
 */
export function selectSquad(unit) {
  const near = mySummons()
    .filter((u) => u.id !== unit.id && !isElite(u))
    .sort((a, b) => Math.hypot(a.x - unit.x, a.y - unit.y) - Math.hypot(b.x - unit.x, b.y - unit.y) || a.id - b.id)
    .slice(0, SQUAD_SIZE);
  selectGroup('squad', [unit, ...near]);
}

/**
 * A summon tapped in Same kind (or double-tapped): every unmarked summon of its type among {@code shown};
 * a marked one is picked directly, so alone.
 */
export function selectSameKind(unit, shown) {
  if (isElite(unit)) {
    selectGroup('same-kind', [unit]);
    return;
  }
  selectGroup('same-kind', shown.filter((u) => u.type === unit.type && !isElite(u)));
}

/** Clears the selection, and leaves any mode, as Esc does. */
export function clearSelection() {
  if (game.mode) setMode(null);
  game.selection.clear();
  game.selectedAs = null;
}

export function selectNecromancer() {
  const necromancer = myNecromancer();
  if (necromancer) {
    selectGroup('necromancer', [necromancer]);
    return;
  }
  // Fallen: nothing to pick, and the selector keeps the group it last showed.
  game.selection.clear();
}

// ---------------------------------------------------------------- a commander's abilities

const NEEDS = { ENEMY: 'an enemy', ALLY: 'an ally', ENEMY_COMMANDER: 'an enemy commander' };

/** Whether the ability moves its caster: a rooted commander can't cast it. */
export function dashes(ability) {
  return ability.effects?.some((e) => e.kind === 'dash') ?? false;
}

/** Why the commander can't use this ability right now, in the server's own words, or null if it can. */
export function refusal(ability) {
  const you = game.you;
  const commander = myNecromancer();
  if (!commander) return `The fallen cannot use ${ability.label}.`;
  if (commander.statuses?.some((s) => s.id === 'silenced')) return 'You are silenced.';
  if (dashes(ability) && commander.statuses?.some((s) => s.id === 'rooted')) return 'You are rooted.';
  const left = you.cooldowns?.[ability.id] ?? 0;
  if (left > 0) return `${ability.label} is ready in ${Math.ceil(left)}s.`;
  if (you.soul < ability.cost) return `Not enough ${game.commander.energy} for ${ability.label}.`;
  return null;
}

/** R, F or X: casts an ability that needs no target, or takes aim with one that does. */
export function useAbility(slot) {
  castAbility(game.commander?.abilities?.find((a) => a.slot === slot));
}

/** One of the kit's abilities by id (the necromancer's Bone Armor, V), as useAbility does by slot. */
export function useAbilityById(id) {
  castAbility(game.commander?.abilities?.find((a) => a.id === id));
}

function castAbility(ability) {
  if (!ability) return;
  if (game.mode === `cast:${ability.id}`) {
    setMode(null);
    return;
  }
  const why = refusal(ability);
  if (why) {
    notice(why, true);
    return;
  }
  if (needsTarget(ability)) setMode(`cast:${ability.id}`);
  else game.send({ command: 'cast', ability: ability.id });
}

/**
 * Casts the aimed ability at this tile, or at the unit the pointer at screen (sx, sy) catches (controls.md
 * §10). Returns whether it was cast.
 */
export function castAt(tx, ty, sx, sy) {
  const ability = aimedAbility();
  if (!ability) return false;
  if (ability.target === 'TILE') {
    game.send({ command: 'cast', ability: ability.id, x: tx, y: ty });
    marker(tx, ty, true);
    return true;
  }
  const unit = unitNear(sx, sy, (u) => canTarget(ability, u));
  if (!canTarget(ability, unit)) {
    notice(`${ability.label} needs ${NEEDS[ability.target]}.`, true);
    return false;
  }
  game.send({ command: 'cast', ability: ability.id, target: unit.id });
  marker(unit.x, unit.y, ability.target !== 'ALLY');
  return true;
}

/** Picks the commander to rise as next. */
export function pick(id) {
  game.send({ command: 'pick', commander: id });
}
