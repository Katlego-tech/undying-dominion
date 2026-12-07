import {
  game, selectedUnits, myNecromancer, playsNecromancer, label, aimedAbility, blastOf, explodeStage, colorOf,
  toLayout, layoutRect, viewport, elites,
} from './state.js';
import * as cmd from './commands.js';
import {
  SLOTS, SLOT_KEYS, familyOf, statusName, describePassive, describe,
} from './kits.js';
import {
  openRiseAs, risingAs, openLobbyPick, closeRiseAs,
} from './picker.js';
import { record } from './log.js';

const $ = (id) => document.getElementById(id);

const MODE_HINTS = {
  'attack-move': 'Attack-move: click where to march. Right-click or Esc cancels.',
  raise: 'Raise the dead: click a corpse inside the dashed square. Shift-click to keep raising.',
  explode: 'Corpse Explosion: click a corpse inside the dashed square. Esc cancels.',
};
const TOUCH_MODE_HINTS = {
  'attack-move': 'Attack-move: tap where to march. Tap here to cancel.',
  raise: 'Raise the dead: tap a corpse inside the dashed square. Tap here to cancel.',
  explode: 'Corpse Explosion: tap a corpse inside the dashed square. Tap here to cancel.',
  squad: 'Squad: tap a summon. Tap here to cancel.',
  'same-kind': 'Same kind: tap a summon. Tap here to cancel.',
};
const touch = () => document.body.classList.contains('touch');
/** Whether a mode belongs to a button: Corpse Explosion stays lit through its picker and target steps. */
const inMode = (mode, id) => mode === id || !!mode?.startsWith(`${id}-`);
const NEEDS = { TILE: 'a tile', ENEMY: 'an enemy', ALLY: 'an ally', ENEMY_COMMANDER: 'an enemy commander' };

/** The hint while aiming an ability, by what it needs. */
function castHint(ability) {
  const what = NEEDS[ability.target];
  return touch()
    ? `${ability.label}: tap ${what} in the square. Tap here to cancel.`
    : `${ability.label}: click ${what} inside the dashed square. Esc cancels.`;
}

let summonOrder = [];
let lastScoreboard = '';

/** What the commander's retinue lists, by type name; null from a server that sends no commander. */
function retinue() {
  const list = game.commander?.retinue;
  return list ? new Set(list.map((unit) => (typeof unit === 'string' ? unit : unit.name))) : null;
}

/**
 * What the campaign hasn't taught yet (you.locked), left out of the panel until it is. Before the first
 * state, the kit's own locked list. As a key, to tell when the panel needs building again.
 */
function lockedNow() {
  return game.you?.locked ?? game.commander?.locked ?? [];
}
let lockedBuiltFor = '';

/**
 * The necromancer's own kit abilities with a tile in the row after Fuse king, and their keys: Bone Armor
 * (elements.md §6) and the Slow Curse (pickups-records-curse.md §6), each hidden while locked.
 */
const KIT_TILES = ['bone-armor', 'slow-curse'];
const KIT_TILE_KEYS = { 'bone-armor': 'V', 'slow-curse': 'Z' };
/** One of the commander's kit abilities by id, or null if the kit has none. */
const kitAbilityById = (id) => game.commander?.abilities?.find((a) => a.id === id) ?? null;

/** The commander's summonable unit types, cheapest first. Their hotkeys are 1, 2, 3... in this order. */
function summonable() {
  const answers = retinue();
  const locked = new Set(lockedNow());
  return Object.entries(game.unitTypes)
    .filter(([type, t]) => t.summonCost >= 0 && (!answers || answers.has(type)) && !locked.has(type))
    .sort((a, b) => a[1].summonCost - b[1].summonCost)
    .map(([type]) => type);
}

export function summonHotkey(key) {
  const index = Number.parseInt(key, 10) - 1;
  return Number.isInteger(index) && index >= 0 ? summonOrder[index] ?? null : null;
}

function button(label, key, onClick, extra = '') {
  const el = document.createElement('button');
  el.type = 'button';
  el.className = 'cmd';
  el.innerHTML = `<span class="key">${key}</span><span>${label}</span>${extra}`;
  el.addEventListener('click', onClick);
  return el;
}

export function initHud() {
  lockedBuiltFor = lockedNow().join(',');
  summonOrder = summonable();
  const summons = $('summon-buttons');
  summons.replaceChildren(...summonOrder.map((type, i) => {
    const el = button(label(type), i + 1, () => cmd.summon(type),
      `<span class="cost">${game.unitTypes[type].summonCost} ${(game.commander?.energy ?? 'Soul').toLowerCase()}</span>`);
    el.dataset.type = type;
    return el;
  }));

  // Raising, Corpse Explosion and fusing are the necromancer's; nothing else can use them.
  const necromancy = playsNecromancer() ? [
    ['raise', 'Raise dead', 'R', cmd.beginRaise],
    ['explode', 'Corpse Explosion', 'X', cmd.beginExplode, `<span class="cost">${game.rules.explodeSoulCost} soul</span>`],
    ['collect', 'Collect', 'B', cmd.beginCollect],
    ['fuse', 'Fuse king', 'F', cmd.fuse, `<span class="cost">${game.rules.fuseSoulCost} soul</span>`],
    ...KIT_TILES.map((id) => kitAbilityById(id)).filter(Boolean).map((a) => [a.id, a.label, KIT_TILE_KEYS[a.id],
      () => cmd.useAbilityById(a.id), `<span class="cost">${a.cost} soul</span><span class="secs"></span>`]),
  ] : [];
  const locked = new Set(lockedNow());
  const abilities = [
    ['attack-move', 'Attack-move', 'C', cmd.beginAttackMove],
    // Collect only serves Corpse Explosion, so it goes with it.
    ...necromancy.filter(([id]) => !locked.has(id === 'collect' ? 'explode' : id)),
    ['mend', 'Mend', 'M', cmd.mend],
    ['trap', 'Lay trap', 'T', cmd.layTrap],
    ['gather', 'Gather', 'G', () => cmd.gather(true)],
    ['stop', 'Stop', 'H', cmd.stop],
    ['dismiss', 'Dismiss', 'Del', cmd.dismiss],
  ];
  $('ability-buttons').replaceChildren(...abilities.map(([id, text, key, action, extra = '']) => {
    const el = button(text, key, action, extra);
    el.dataset.ability = id;
    return el;
  }));

  buildKitBar();
  buildTouchButtons();

  const necromancer = playsNecromancer();
  document.querySelector('#soul-panel .label').textContent = game.commander?.energy ?? 'Soul';
  $('t-energy').textContent = game.commander?.energy ?? 'Soul';
  document.querySelector('#scores h2').textContent = necromancer ? 'Necromancers' : 'Commanders';

  $('hud').hidden = false;
}

export function updateHud() {
  const you = game.you;
  if (!you) return;
  // Something learned (or a new chapter's kit): build the panel again, so it takes its place by cost.
  if ((you.locked ?? []).join(',') !== lockedBuiltFor) initHud();
  const me = game.players.find((p) => p.id === game.playerId);

  $('my-name').textContent = game.name;
  $('my-color').style.color = me?.color ?? '#fff';
  $('my-color').style.background = me?.color ?? '#fff';
  $('my-level').textContent = you.level;
  const previousLevelXp = 50 * (you.level - 1) * you.level;
  const span = Math.max(1, you.xpNext - previousLevelXp);
  const xpPercent = Math.min(100, ((you.xp - previousLevelXp) / span) * 100);
  $('xp-fill').style.width = `${xpPercent}%`;
  $('xp-text').textContent = you.level >= 10 ? `${you.xp} xp · max level` : `${you.xp} / ${you.xpNext} xp`;

  $('soul-value').textContent = you.soul;
  $('soul-max').textContent = `/${you.soulMax}`;
  $('soul-fill').style.width = `${(you.soul / you.soulMax) * 100}%`;
  $('legion-value').textContent = you.legion;
  $('legion-cap').textContent = you.legionCap;
  $('legion-raised').textContent = you.raised ? `+${you.raised} raised` : '';

  const alive = you.necromancerId != null;
  const legionFull = you.legion >= you.legionCap;
  for (const el of $('summon-buttons').children) {
    const cost = game.unitTypes[el.dataset.type].summonCost;
    el.disabled = !alive || legionFull || you.soul < cost;
  }

  const selected = selectedUnits();
  const warriors = selected.filter((u) => u.type === 'SKELETON_WARRIOR').length;
  const enabled = {
    'attack-move': selected.length > 0,
    raise: alive,
    explode: alive && you.soul >= game.rules.explodeSoulCost,
    collect: alive,
    fuse: warriors >= game.rules.fuseCount && you.soul >= game.rules.fuseSoulCost,
    mend: selected.some((u) => u.modeEndsIn == null && u.hp < game.unitTypes[u.type].maxHp),
    trap: selected.some((u) => game.unitTypes[u.type].laysTraps && u.modeEndsIn == null),
    gather: alive && you.legion > 0,
    stop: selected.length > 0,
    dismiss: selected.some((u) => u.id !== you.necromancerId),
  };
  for (const id of KIT_TILES) {
    const a = kitAbilityById(id);
    // Cooling stays pressable: a press says how long is left, as the kit tiles do.
    if (a) enabled[id] = alive && ((you.cooldowns?.[id] ?? 0) > 0 || you.soul >= a.cost);
  }
  for (const el of $('ability-buttons').children) {
    el.disabled = !enabled[el.dataset.ability];
    el.classList.toggle('active', inMode(game.mode, el.dataset.ability) || game.mode === `cast:${el.dataset.ability}`);
  }
  updateKitTiles(alive);

  $('selection').innerHTML = describeSelection(selected);
  updateMatch();
  updateScoreboard();
  updateObjective();
  updateTouchStatus(you, you.level >= 10 ? 100 : xpPercent);
  updateTracker();
  updateWho(selected);

  updateKitBar(alive);
  updateTouchButtons();
  updateStatuses();
  updateOssuary();

  $('fallen').hidden = alive || !!game.paused || risingAs();
  // In a match the first fall uses the one rise, so the fall you rise from is always the last.
  $('fallen-lead').hidden = !!game.match;
  $('fallen-last').hidden = !game.match;
  showPause();
  if (!alive) {
    $('respawn-in').textContent = Math.ceil(you.respawnIn / (1000 / game.tickMs));
    updateRising();
  }
}

// ---------------------------------------------------------------- a commander's kit

/**
 * The R / F / X tiles and the passive, in the command panel (on touch the Skill button has them). The
 * necromancer's tiles are in the ability row instead; its bar lists the learned skills that are never
 * cast, as Corpse Throw (creature-skills.md §12 decision 5: no slot or key, a passive the HUD lists).
 */
function buildKitBar() {
  const bar = $('kit-bar');
  const kit = game.commander;
  if (playsNecromancer()) {
    const locked = new Set(lockedNow());
    const learned = (kit?.abilities ?? []).filter((a) => !a.slot && !locked.has(a.id));
    bar.hidden = learned.length === 0;
    bar.setAttribute('aria-label', 'Learned skills');
    bar.replaceChildren(...learned.map((a) => passiveTile('learned', a.label, describe(a, kit, game.unitTypes))));
    if (!bar.hidden) $('command').insertBefore(bar, $('summon-buttons'));
    return;
  }
  bar.setAttribute('aria-label', 'Abilities');
  const abilities = SLOTS.map((slot) => kit.abilities?.find((a) => a.slot === slot)).filter(Boolean);
  bar.hidden = abilities.length === 0;
  if (bar.hidden) return;
  const energy = kit.energy.toLowerCase();
  bar.replaceChildren(...abilities.map((a) => {
    const el = document.createElement('button');
    el.type = 'button';
    el.className = `ability ${a.slot.toLowerCase()}${a.label.length > 12 ? ' long' : ''}`;
    el.dataset.ability = a.id;
    el.innerHTML = `<span class="key">${SLOT_KEYS[a.slot]}</span><span class="slot">${a.slot.toLowerCase()}</span><span class="ability-label"></span>
      <span class="cost">${a.cost} ${energy}${a.range ? `<span class="range"> · ${a.range} tiles</span>` : ''}</span>
      <span class="why"></span><span class="secs"></span>`;
    el.querySelector('.ability-label').textContent = a.label;
    el.addEventListener('click', () => cmd.useAbility(a.slot));
    return el;
  }));
  if (kit.passive) bar.append(passiveTile('passive', kit.passive.label, describePassive(kit.passive)));
  $('command').insertBefore(bar, $('summon-buttons'));
}

/** A dashed tile that is read, not pressed: a kit's passive, or a learned skill that is never cast. */
function passiveTile(slot, text, line) {
  const el = document.createElement('div');
  el.className = 'ability passive';
  el.title = line;
  el.innerHTML = '<span class="slot"></span><span class="ability-label"></span><span class="cost"></span>';
  el.querySelector('.slot').textContent = slot;
  el.querySelector('.ability-label').textContent = text;
  el.querySelector('.cost').textContent = line;
  return el;
}

/** Each tile: ready, cooling (a shutter the height of the time left), blocked with its reason, or aiming. */
function updateKitBar(alive) {
  const bar = $('kit-bar');
  if (bar.hidden) return;
  const you = game.you;
  const silenced = myNecromancer()?.statuses?.some((s) => s.id === 'silenced');
  const rooted = myNecromancer()?.statuses?.some((s) => s.id === 'rooted');
  const energy = game.commander.energy.toLowerCase();
  for (const el of bar.querySelectorAll('button.ability')) {
    const a = game.commander.abilities.find((x) => x.id === el.dataset.ability);
    const left = you.cooldowns?.[a.id] ?? 0;
    let why = '';
    if (!alive) why = 'Fallen';
    else if (silenced) why = 'Silenced';
    else if (rooted && cmd.dashes(a)) why = 'Rooted';
    else if (left <= 0 && you.soul < a.cost) why = `Needs ${a.cost} ${energy}`;
    const cooling = !why && left > 0;
    el.classList.toggle('cooling', cooling);
    el.classList.toggle('blocked', !!why);
    el.classList.toggle('aiming', game.mode === `cast:${a.id}`);
    el.style.setProperty('--left', cooling ? Math.min(1, left / a.cooldown) : 0);
    el.querySelector('.why').textContent = why;
    el.querySelector('.secs').textContent = cooling ? Math.ceil(left) : '';
    el.setAttribute('aria-disabled', String(!!why || cooling));
  }
}

/** The row's kit tiles (Bone Armor): the kit tiles' cooldown, a shutter the height of the time left and its whole seconds. */
function updateKitTiles(alive) {
  for (const id of KIT_TILES) {
    const el = $('ability-buttons').querySelector(`[data-ability="${id}"]`);
    if (!el) continue;
    const a = kitAbilityById(id);
    const left = game.you.cooldowns?.[id] ?? 0;
    const cooling = alive && left > 0;
    el.classList.toggle('cooling', cooling);
    el.style.setProperty('--left', cooling ? Math.min(1, left / a.cooldown) : 0);
    el.querySelector('.secs').textContent = cooling ? Math.ceil(left) : '';
    el.setAttribute('aria-disabled', String(el.disabled || cooling));
  }
}

/** Your commander's statuses: in the command panel, and on touch under the three bars. */
function updateStatuses() {
  const statuses = myNecromancer()?.statuses ?? [];
  const box = $('my-statuses');
  const key = statuses.map((s) => `${s.id}${Math.ceil(s.for)}`).join();
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  // On touch the same chips sit in one row under the three bars, only while there is one (§9.1).
  $('t-statuses').hidden = statuses.length === 0;
  $('t-statuses').replaceChildren(...statuses.map(statusChip));
  box.replaceChildren(...statuses.map(statusChip));
}

/** A chip for one status on your own commander: its family colour, name and whole seconds. */
function statusChip(s) {
  const id = s.id.toUpperCase();
  const chip = document.createElement('span');
  chip.className = `status-chip ${familyOf(id)}`;
  chip.append(`${statusName(id)} `);
  const secs = document.createElement('span');
  secs.textContent = `${Math.ceil(s.for)}s`;
  chip.append(secs);
  return chip;
}

/** While fallen in the free-for-all: who you'll rise as, and the button to pick another. */
function updateRising() {
  // A match fields the commander picked in the lobby: no picking another on a fall (mockups/matches-last-rise.png).
  const offered = Object.keys(game.kits).length > 0 && !game.match;
  $('rise-as').hidden = !offered;
  const next = game.you.next ? game.kits[game.you.next] : null;
  $('rising').hidden = !next;
  if (next) $('rising').textContent = `You will rise as ${next.name}, ${next.title}`;
  $('rise-as').textContent = next ? 'Pick another' : 'Rise as…';
}

export function initRiseAs() {
  $('rise-as').addEventListener('click', () => {
    openRiseAs(game.commander, Math.ceil(game.you.respawnIn / (1000 / game.tickMs)));
  });
}

function describeSelection(selected) {
  if (selected.length === 0) {
    if (!myNecromancer() || touch()) return 'Nothing selected';
    return `Nothing selected · <b>Q</b> selects your legion, <b>E</b> your ${playsNecromancer() ? 'necromancer' : 'commander'}`;
  }
  if (selected.length === 1) {
    const u = selected[0];
    const max = game.unitTypes[u.type].maxHp;
    return `<b>${u.raised ? 'Raised ' : ''}${label(u.type)}</b> · ${u.hp}/${max} hp · ${u.order.toLowerCase().replace('_', '-')}`;
  }
  const counts = new Map();
  for (const u of selected) counts.set(u.type, (counts.get(u.type) ?? 0) + 1);
  return [...counts].map(([type, n]) => `<b>${n}</b> ${label(type)}`).join(' · ');
}

function updateScoreboard() {
  if (game.match) {
    matchScoreboard(game.match);
    return;
  }
  const rows = [...game.players].sort((a, b) => b.kills - a.kills || a.deaths - b.deaths);
  const key = JSON.stringify(rows);
  if (key === lastScoreboard) return;
  lastScoreboard = key;
  $('score-list').replaceChildren(...rows.map((p) => {
    const li = document.createElement('li');
    li.className = `${p.id === game.playerId ? 'me' : ''} ${p.alive ? '' : 'fallen'} ${p.away ? 'away' : ''}`;
    const swatch = document.createElement('span');
    swatch.className = 'swatch';
    swatch.style.background = p.color;
    swatch.style.color = p.color;
    const who = document.createElement('span');
    who.className = 'who';
    who.textContent = `${p.name} · ${p.level}`;
    const kd = document.createElement('span');
    kd.className = 'kd';
    kd.textContent = `${p.kills} / ${p.deaths}`;
    li.append(swatch, who);
    if (p.away) {
      const away = document.createElement('span');
      away.className = 'away-tag';
      away.textContent = 'away';
      away.title = 'Connection lost. Their place is kept for a while.';
      li.append(away);
    }
    li.append(kd);
    return li;
  }));
}

/** A notice, or a refusal when {@code refused}: in the notices list, or on touch as an announcement. */
export function notice(text, refused = false) {
  if (touch()) {
    announce(text, { refused });
    return;
  }
  const box = $('notices');
  const el = document.createElement('div');
  el.className = 'notice';
  el.textContent = text;
  box.append(el);
  while (box.children.length > 5) box.firstElementChild.remove();
  setTimeout(() => el.classList.add('fade'), 4500);
  setTimeout(() => el.remove(), 5200);
}

export function showModeHint(mode) {
  const hint = $('mode-hint');
  hint.hidden = !mode;
  const aimed = aimedAbility();
  hint.textContent = aimed ? castHint(aimed) : (touch() ? TOUCH_MODE_HINTS : MODE_HINTS)[mode] ?? '';
  hint.classList.toggle('ember', !!mode?.startsWith('explode'));
  const inHand = mode === 'explode-target' || mode === 'explode-drop';
  if (inHand) explodeHint(hint, mode);
  $('corpse-picker').hidden = !(mode === 'explode' && game.you?.ossuary?.length);
  const docked = placeCorpseDock(inHand);
  // Just above the command panel, however tall the kit makes it, and above the corpse dock while it
  // shows; touch layouts place it themselves.
  hint.style.bottom = touch() ? '' : `${$('command').offsetHeight + 28 + (docked ? 44 : 0)}px`;
  for (const el of $('ability-buttons').children) {
    el.classList.toggle('active', inMode(mode, el.dataset.ability) || mode === `cast:${el.dataset.ability}`);
  }
  for (const el of $('kit-bar').querySelectorAll('button.ability')) {
    el.classList.toggle('aiming', mode === `cast:${el.dataset.ability}`);
  }
  updateTouchButtons();
}

// ---------------------------------------------------------------- Corpse Explosion and the ossuary

let ossuaryKey = '';

/** The ossuary's count in the soul panel, and the picker's cards, strongest first, when it changes. */
function updateOssuary() {
  const you = game.you;
  $('ossuary-row').hidden = !you.ossuary;
  if (!you.ossuary) return;
  $('ossuary-value').textContent = you.ossuary.length;
  $('ossuary-cap').textContent = you.ossuaryCap;
  const key = `${you.explodeStage}|${you.ossuary.map((c) => c.type).join()}`;
  if (key === ossuaryKey) return;
  ossuaryKey = key;
  const stage = you.explodeStage ?? 'BURST';
  $('corpse-stage').textContent = stage.charAt(0) + stage.slice(1).toLowerCase();
  $('corpse-picker-hint').textContent = `Choose a stored corpse, or ${touch() ? 'tap' : 'click'} one on the field`;
  const order = you.ossuary.map((c, i) => ({ ...c, i })).sort((a, b) => b.blast - a.blast);
  const first = cmd.weakestStored();
  $('corpse-cards').replaceChildren(...order.map((c, rank) => {
    const t = game.unitTypes[c.type] ?? { label: c.type, maxHp: '?' };
    const card = document.createElement('button');
    card.type = 'button';
    card.className = `corpse-card${rank === 0 ? ' strongest' : ''}${c.i === first ? ' default' : ''}`;
    card.innerHTML = '<span class="who"></span><span class="lv"></span><span class="blast"><small>dmg</small></span>';
    card.querySelector('.who').textContent = t.label;
    card.querySelector('.lv').textContent = `${t.level ? `Lv ${t.level} · ` : ''}${t.maxHp} hp`;
    card.querySelector('.blast').prepend(String(c.blast));
    // The one X puts in hand, so the player sees the default (corpse-explosion.md §6.2).
    if (c.i === first) {
      const caption = document.createElement('span');
      caption.className = 'first';
      caption.textContent = 'in hand first';
      card.querySelector('.blast').append(caption);
    }
    card.addEventListener('click', () => cmd.pickStored(c.i));
    return card;
  }));
  if (game.mode === 'explode') $('corpse-picker').hidden = you.ossuary.length === 0;
}

/** The target step's hint, one line: the corpse in hand, what to do, how many are marked, and the way back. */
function explodeHint(hint, mode) {
  const hand = game.explodeHand;
  if (!hand) return;
  const type = hand.stored != null ? game.you.ossuary[hand.stored]?.type : hand.type;
  const blast = blastOf(type);
  const what = `${label(type)} corpse · ${blast}`;
  const tap = touch() ? 'tap' : 'click';
  const back = touch() ? 'the skull chooses another' : 'Esc or the skull to choose another';
  if (mode === 'explode-drop') {
    hint.textContent = `${what} · ${tap} a tile inside the dashed square to drop it · ${back}`;
    return;
  }
  const reach = game.rules.explodeTargetRange ?? 10;
  if (explodeStage() === 'DIRECTED') {
    hint.textContent = `${what} · ${tap} an enemy within ${reach} tiles · ${back}`;
    return;
  }
  const max = game.rules.explodeSplitMax ?? 3;
  const marked = hand.marks.length;
  hint.textContent = marked
    ? `${what} · ${marked} of ${max} marked · ${Math.floor(blast / marked)} each${touch() ? '' : ' · X or Enter'}`
    : `${what} · ${tap} up to ${max} enemies within ${reach} tiles · ${back}`;
}

/**
 * The corpse dock (corpse-explosion.md §6.3): shown only while a corpse is in hand, Detonate only at
 * Split with a mark. On touch it takes the Legion selector's place, left of the action buttons; on
 * desktop it is a row over the command panel's right end. Returns whether it shows.
 */
function placeCorpseDock(inHand) {
  const dock = $('corpse-dock');
  dock.hidden = !inHand;
  document.body.classList.toggle('corpse-in-hand', inHand);
  $('dock-detonate').hidden = !(inHand && explodeStage() === 'SPLIT' && game.explodeHand?.marks.length > 0);
  if (!inHand || touch()) {
    dock.style.right = '';
    dock.style.bottom = '';
    return inHand;
  }
  const command = $('command');
  if (!command.offsetParent) return true;  // the panel is hidden: the dock keeps its stylesheet place
  // The panel is centred with translateX(-50%): its right edge is half its width past its offsetLeft.
  const rightEdge = command.offsetLeft + command.offsetWidth / 2;
  dock.style.right = `${command.offsetParent.clientWidth - rightEdge}px`;
  dock.style.bottom = `${command.offsetHeight + 16 + 8}px`;
  return true;
}

/** Shows the free-look pill while the camera has stopped following the necromancer. */
export function showCameraHint(freeLook) {
  $('camera-hint').hidden = !freeLook;
}

// ---------------------------------------------------------------- pause

/**
 * Shows the pause screen when a player or the host stopped the world. A story pause has its own card,
 * and a match's lobby and results have their own panels.
 */
function showPause() {
  const paused = game.paused;
  const shown = !!paused && !['story', 'lobby', 'over'].includes(paused.reason);
  $('paused').hidden = !shown;
  document.body.classList.toggle('paused', shown);
  // The server only lets a lone player in a campaign save, so the form only shows then.
  $('save-form').hidden = !shown || !game.story || game.players.length !== 1;
  // Only the host stops a match, and only the host's console sets it going again (matches.md §12 #6).
  $('resume-button').hidden = !!game.match;
  document.querySelector('#paused .paused-hint').hidden = !!game.match;
  const goals = shown && touch() && !!game.story?.goal;
  $('paused').classList.toggle('has-goals', goals);
  $('paused-goals').hidden = !goals;
  $('paused-x').hidden = !!game.match;
  if (!shown) return;
  const alone = game.players.length === 1 && paused.reason !== 'host';
  // On touch the objectives say where you are; the line is kept for who stopped a shared world.
  $('paused-by').textContent = goals && alone ? '' : paused.reason === 'host'
    ? 'The keeper of the Dominion has stopped the world.'
    : game.players.length === 1 ? 'The world waits for you.'
      : `${paused.by === game.name ? 'You' : paused.by} stopped the world for everyone.`;
  if (goals) updatePausedGoals(game.story);
}

export function initPause() {
  $('pause-button').addEventListener('click', cmd.togglePause);
  $('t-pause').addEventListener('click', cmd.togglePause);
  $('paused-x').addEventListener('click', cmd.togglePause);
  // The other popups' X does what their own close or cancel does (controls.md §9.6).
  $('corpse-x').addEventListener('click', cmd.explodeBack);
  // The corpse dock: the skull opens the picker with the hand cleared, as Esc; Detonate fires, as X or Enter.
  $('dock-skull').addEventListener('click', cmd.explodeBack);
  $('dock-detonate').addEventListener('click', cmd.detonate);
  $('rise-x').addEventListener('click', closeRiseAs);
  $('leave-x').addEventListener('click', () => closeLeaveConfirm(true));
  // A thumb lost to another app or tab lets go of its button without firing it (§9.3).
  window.addEventListener('blur', cancelPresses);
  document.addEventListener('visibilitychange', () => { if (document.hidden) cancelPresses(); });
  $('resume-button').addEventListener('click', cmd.togglePause);
  $('save-form').addEventListener('submit', (e) => {
    e.preventDefault();
    $('save-replace').hidden = true;
    cmd.saveGame($('save-name').value, false);
  });
  $('save-replace').addEventListener('click', () => {
    $('save-replace').hidden = true;
    cmd.saveGame($('save-name').value, true);
  });
}

/** The server's replies to a save, word for word (docs/design/persistence.md §6). */
const SAVE_REPLIES = ['Saved "', 'A save called "', 'Saving only works', 'Save names are', 'The save could not'];

/** Shows a save reply under the form too, since the pause screen covers the notices. */
export function saveReply(text) {
  if (!SAVE_REPLIES.some((start) => text.startsWith(start))) return;
  const taken = text.startsWith('A save called "');
  const status = $('save-status');
  // The Replace button is the way to force it, so only the first sentence is needed here.
  status.textContent = taken ? text.slice(0, text.indexOf('. ') + 1) : text;
  status.classList.toggle('refused', !text.startsWith('Saved "'));
  $('save-replace').hidden = !taken;
}

// ---------------------------------------------------------------- the story

const STORY_KICKERS = {
  briefing: (m) => `${m.campaign} · Chapter ${m.chapter} of ${m.chapters}`,
  victory: (m) => `Chapter ${m.chapter} complete · the story continues in a moment`,
  defeat: (m) => `Chapter ${m.chapter} · failed`,
};

/** Seconds as m:ss, rounded down: 252.1 is 4:12 (pickups-records-curse.md §6 Protocol). */
export function minutesSeconds(seconds) {
  const whole = Math.floor(seconds);
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, '0')}`;
}

/**
 * The line under a record chapter's victory lines (§6 Protocol), verbatim; null when the message has no
 * time (a chapter without `record`). A best of null with newBest false is a best that couldn't be read.
 */
export function clearTimeLine(message) {
  if (typeof message.time !== 'number') return null;
  const time = minutesSeconds(message.time);
  if (message.newBest) return `Cleared in ${time}. A new best.`;
  if (typeof message.best === 'number') return `Cleared in ${time}. Best: ${minutesSeconds(message.best)}.`;
  return `Cleared in ${time}.`;
}

/** Fills (or hides) a card's time line: a timer mark, then the line; a new best wears the soul colour. */
function showClearTime(el, message) {
  const line = clearTimeLine(message);
  el.hidden = !line;
  el.classList.toggle('new-best', !!message.newBest);
  if (!line) return;
  const mark = document.createElement('i');
  mark.className = 'ph ph-timer';
  mark.setAttribute('aria-hidden', 'true');
  el.replaceChildren(mark, line);
}

let sayTimer = null;
/** The kind of the story card last opened: closing a briefing shows the objective in words on touch. */
let storyKind = null;

/** Shows a story message from the server: a full card, or for "say" a banner over the battlefield. */
export function showStory(message) {
  // A kind with no card of its own (the chain's `objective`, until T065i draws its banner) is let pass:
  // opening the card would stop a lone player's world.
  if (!(message.kind in STORY_KICKERS) && message.kind !== 'say' && message.kind !== 'finale') return;
  if (message.kind !== 'say') record('story', { kind: message.kind, chapter: message.chapter });
  if (message.kind === 'say' && touch()) {
    announce(message.lines.join(' '));
    return;
  }
  if (message.kind === 'say') {
    const box = $('say');
    box.textContent = message.lines.join(' ');
    box.hidden = false;
    clearTimeout(sayTimer);
    sayTimer = setTimeout(() => { box.hidden = true; }, 5500 + message.lines.join(' ').length * 35);
    return;
  }
  if (message.kind === 'finale') {
    showFinale(message);
    return;
  }
  $('story-kicker').textContent = (STORY_KICKERS[message.kind] ?? (() => ''))(message);
  $('story-title').textContent = message.kind === 'finale' ? message.campaign : message.title;
  $('story-source').textContent = message.source;
  $('story-lines').replaceChildren(...message.lines.map((line) => {
    const p = document.createElement('p');
    p.textContent = line;
    return p;
  }));
  $('story-objective').textContent = message.kind === 'briefing' ? `Objective: ${message.objective}` : '';
  showClearTime($('story-time'), message);
  $('story-close').textContent = message.kind === 'briefing' ? 'Begin' : 'Continue';
  $('story').hidden = false;
  storyKind = message.kind;
  const box = document.querySelector('.story-box');
  box.classList.toggle('scrolls', box.scrollHeight > box.clientHeight);
  document.body.classList.add('reading');
  game.send({ command: 'reading', open: true });
}

export function initStory() {
  const close = () => {
    if ($('story').hidden) return;
    $('story').hidden = true;
    document.body.classList.remove('reading');
    game.send({ command: 'reading', open: false });
    // On touch the objective is shown once in words as the chapter begins (controls.md §9.4).
    if (storyKind === 'briefing') showIntro();
  };
  $('story-close').addEventListener('click', close);
  $('story-x').addEventListener('click', close);
  $('t-intro').addEventListener('click', foldIntro);
  $('t-tracker').addEventListener('click', () => {
    const story = game.story;
    if (story?.arcWon) reopenFinale();
    else if (story) announce(goalProgress(story), { lead: story.outcome === 'WON' ? 'Chapter complete' : story.objective });
  });
  window.addEventListener('keydown', (e) => {
    if (!$('story').hidden && (e.key === 'Enter' || e.key === 'Escape' || e.key === ' ')) {
      e.preventDefault();
      close();
    }
  });
}

// ---------------------------------------------------------------- the finale (modes.md §12)

/** "Arc 2" out of "…, Arc 2: Summer Capital"; a title that names no arc number is shown whole. */
function arcName(title) {
  return title.match(/\bArc \d+/)?.[0] ?? title;
}

/** The last finale shown, so the card can open again; and whether this page has shown one yet. */
let lastFinale = null;
let finaleShown = false;

/**
 * Opens the finale card again while the arc stands won: the last one shown, or, after a reload or a
 * reconnect, one built from the story status (its victory lines are not in the status).
 */
function reopenFinale() {
  const story = game.story;
  if (!story?.arcWon || !$('finale').hidden) return;
  const same = lastFinale && lastFinale.campaign === story.campaign;
  showFinale(same ? lastFinale : {
    campaign: story.campaign, chapters: story.chapters, lines: [], next: story.next ?? null,
  });
}

/** Shows the arc's end: its last victory lines, then the next arc and the way on, when there is one. */
function showFinale(message) {
  lastFinale = message;
  finaleShown = true;
  const next = message.next ?? null;
  $('finale-kicker').textContent = `${arcName(message.campaign)} complete · ${message.chapters} of ${message.chapters} chapters`;
  $('finale-lines').replaceChildren(...message.lines.map((line) => {
    const p = document.createElement('p');
    p.textContent = line;
    return p;
  }));
  showClearTime($('finale-time'), message);
  $('finale-next').hidden = !next;
  $('finale-go').hidden = !next;
  if (next) {
    const about = [`${next.chapters} chapter${next.chapters === 1 ? '' : 's'}`];
    if (next.startLevel) about.unshift(`Starts at level ${next.startLevel}`);
    $('finale-next-title').textContent = arcName(next.title);
    $('finale-next-title').title = next.title;
    $('finale-next-about').textContent = about.join(' · ');
    $('finale-go-label').textContent = `Continue to ${arcName(next.title)}`;
  }
  // Only a hub has a title screen to go back to (modes.md §11.6).
  $('finale-leave').hidden = !leaveOffered;
  $('finale').hidden = false;
  storyKind = 'finale';
  document.body.classList.add('reading');
  game.send({ command: 'reading', open: true });
  (next ? $('finale-go') : $('finale-x')).focus({ preventScroll: true });
}

/** Closes the finale: the X leaves the player in the won world, where pause still has Leave to title. */
function closeFinale() {
  if ($('finale').hidden) return;
  $('finale').hidden = true;
  document.body.classList.remove('reading');
  game.send({ command: 'reading', open: false });
}

/** {@code onLeave} is Back to title, as Leave to title in the pause menu. */
export function initFinale(onLeave) {
  $('finale-x').addEventListener('click', closeFinale);
  $('objective-next').addEventListener('click', reopenFinale);
  $('finale-go').addEventListener('click', () => {
    // The next arc's first chapter opens with its own briefing.
    cmd.nextArc();
    closeFinale();
  });
  $('finale-leave').addEventListener('click', onLeave);
  window.addEventListener('keydown', (e) => {
    if (!$('finale').hidden && e.key === 'Escape') {
      e.preventDefault();
      closeFinale();
    }
  });
}

function updateObjective() {
  const story = game.story;
  $('objective').hidden = !story;
  if (!story) return;
  $('objective-chapter').textContent = `Chapter ${story.chapter}/${story.chapters} · ${story.title}`;
  $('objective-text').textContent = story.arcWon ? 'Arc complete' : story.outcome === 'WON' ? 'Chapter complete' : story.objective;
  $('objective-next').hidden = !story.arcWon;
  // A won arc found on arrival (a reload, a reconnect) opens its finale once, as winning it did.
  if (story.arcWon && !finaleShown && $('story').hidden) reopenFinale();
  const marked = story.stragglers?.length ? ' · marked on the minimap' : '';
  $('objective-progress').textContent = story.progress + marked;
}

// ---------------------------------------------------------------- the phone HUD (controls.md §9)

const ANNOUNCE_MS = 3300;
const MAX_ANNOUNCEMENTS = 2;
const INTRO_MS = 4000;

/**
 * One announcement under the tracker (§9.6): at most two at once, each fading after 3 s. A refusal
 * is red. {@code lead}, when given, is the bold part before the text.
 */
function announce(text, { refused = false, lead = null } = {}) {
  const box = $('t-toasts');
  const el = document.createElement('div');
  el.className = `t-toast${refused ? ' bad' : ''}`;
  if (lead) {
    const b = document.createElement('b');
    b.textContent = lead;
    el.append(b);
    if (text) el.append(` · ${text}`);
  } else {
    el.textContent = text;
  }
  box.append(el);
  while (box.children.length > MAX_ANNOUNCEMENTS) box.firstElementChild.remove();
  setTimeout(() => el.remove(), ANNOUNCE_MS);
}

/** Top left: the level ring, and the soul, legion and ossuary bars (§9.1). */
function updateTouchStatus(you, xpPercent) {
  $('t-lvl').style.setProperty('--xp-pct', `${Math.max(0, xpPercent)}%`);
  $('t-lvl').setAttribute('aria-label', `Level ${you.level}`);
  $('t-level').textContent = you.level;
  $('t-soul').textContent = you.soul;
  $('t-soul-fill').style.width = `${Math.min(100, (you.soul / Math.max(1, you.soulMax)) * 100)}%`;
  $('t-legion').textContent = `${you.legion}/${you.legionCap}`;
  $('t-legion-fill').style.width = `${Math.min(100, (you.legion / Math.max(1, you.legionCap)) * 100)}%`;
  $('t-ossuary').hidden = !you.ossuary;
  if (!you.ossuary) return;
  const pips = $('t-pips');
  if (pips.children.length !== you.ossuaryCap) {
    pips.replaceChildren(...Array.from({ length: you.ossuaryCap }, () => document.createElement('span')));
  }
  [...pips.children].forEach((pip, i) => pip.classList.toggle('on', i < you.ossuary.length));
  $('t-ossuary-num').textContent = `${you.ossuary.length}/${you.ossuaryCap}`;
}

/** A length of time in words, as the objective gives it: "24 minutes", "45 seconds" or "1:30". */
function duration(seconds) {
  if (seconds < 60) return `${seconds} seconds`;
  if (seconds % 60 === 0) return `${seconds / 60} minute${seconds === 60 ? '' : 's'}`;
  return clock(seconds);
}

/** The goal's count and time in words, for the chapter-start card: "77 monsters · 24 minutes". */
function goalWords(story) {
  const { goal } = story;
  const words = {
    CLEAR_ALL: `${goal.of} monster${goal.of === 1 ? '' : 's'}`,
    KILL_COUNT: `${goal.of} to slay`,
    KILL_BOSS: '1 boss',
    SURVIVE: `hold ${duration(goal.of)}`,
  }[goal.kind] ?? '';
  return story.timeLimit ? `${words} · ${duration(story.timeLimit)}` : words;
}

/** How far along the goal is in words, for the tracker's announcement: "12 of 77 down". */
function goalProgress(story) {
  const { goal } = story;
  if (!goal || story.outcome === 'WON') return '';
  const words = {
    CLEAR_ALL: `${goal.done} of ${goal.of} down`,
    KILL_COUNT: `${goal.done} of ${goal.of} slain`,
    KILL_BOSS: goal.done ? 'slain' : 'not yet slain',
    SURVIVE: `${clock(goal.of - goal.done)} to hold`,
  }[goal.kind] ?? '';
  return story.timeLeft != null ? `${words} · ${clock(story.timeLeft)} left` : words;
}

/**
 * Top centre: a ring and done/of, and the clock when the chapter has one. Surviving shows only the
 * clock; a won chapter a tick and "Chapter complete" (§9.4).
 */
function updateTracker() {
  const story = game.story;
  const tracker = $('t-tracker');
  tracker.hidden = !story?.goal;
  if (tracker.hidden) return;
  const { goal } = story;
  const won = story.outcome === 'WON';
  const survive = goal.kind === 'SURVIVE';
  $('t-done').hidden = !won;
  $('t-ring').hidden = won;
  $('t-ring').style.setProperty('--pct', `${goal.of ? Math.min(100, (goal.done / goal.of) * 100) : 0}%`);
  const frac = $('t-frac');
  if (won) {
    frac.textContent = story.arcWon ? 'Arc complete' : 'Chapter complete';
  } else if (survive) {
    frac.textContent = '';
  } else {
    const of = document.createElement('small');
    of.textContent = `/${goal.of}`;
    frac.replaceChildren(String(goal.done), of);
  }
  const time = won ? null : survive ? goal.of - goal.done : story.timeLeft;
  $('t-clock').hidden = time == null;
  $('t-clock').textContent = time == null ? '' : clock(Math.max(0, time));
  tracker.setAttribute('aria-label', story.arcWon ? 'Arc complete. Tap to see what comes next.' : won ? 'Chapter complete'
    : `Objective: ${goalProgress(story)}. Tap to read it again.`);
}

let introTimer = 0;

/** The objective once in words as a chapter begins, for 4 s or until tapped, then into the tracker (§9.4). */
function showIntro() {
  const story = game.story;
  if (!touch() || !story?.goal) return;
  $('t-intro-ch').textContent = `Chapter ${story.chapter} of ${story.chapters}`;
  $('t-intro-title').textContent = story.title;
  $('t-intro-text').textContent = story.objective;
  $('t-intro-goal').textContent = goalWords(story);
  const intro = $('t-intro');
  intro.classList.remove('folding');
  intro.hidden = false;
  clearTimeout(introTimer);
  introTimer = setTimeout(foldIntro, INTRO_MS);
}

function foldIntro() {
  const intro = $('t-intro');
  if (intro.hidden || intro.classList.contains('folding')) return;
  clearTimeout(introTimer);
  intro.classList.add('folding');
  introTimer = setTimeout(() => {
    intro.hidden = true;
    intro.classList.remove('folding');
  }, 350);
}

const GROUP_WHO = {
  legion: ['ph-users-three', 'Legion'],
  all: ['ph-users-three', 'All'],
  squad: ['ph-users-four', 'Squad'],
  'same-kind': ['ph-copy', 'Same kind'],
};

/**
 * Bottom centre: one line saying who is selected (§9.1): "Legion 8 summons, 3 marked kept apart",
 * "Squad 5 summons", "Necromancer", "Nothing selected".
 */
function updateWho(selected) {
  const box = $('t-who');
  const necromancer = myNecromancer();
  const summons = selected.filter((u) => u.id !== necromancer?.id);
  const count = `${summons.length} summon${summons.length === 1 ? '' : 's'}`;
  const group = GROUP_WHO[groupKind()];
  let icon = 'ph-users-three';
  let lead = '';
  let rest = '';
  if (selected.length === 0) {
    rest = 'Nothing selected';
  } else if (group && summons.length) {
    [icon, lead] = group;
    const marked = elites().size;
    rest = groupKind() === 'legion' && marked ? `${count}, ${marked} marked kept apart` : count;
  } else if (summons.length === 0) {
    icon = 'ph-user';
    lead = playsNecromancer() ? 'Necromancer' : 'Commander';
  } else if (selected.length === 1) {
    const u = selected[0];
    lead = `${u.raised ? 'Raised ' : ''}${label(u.type)}`;
    rest = `${u.hp}/${game.unitTypes[u.type].maxHp} hp`;
  } else {
    lead = 'Selected';
    rest = count;
  }
  const key = `${icon}|${lead}|${rest}`;
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  const i = document.createElement('i');
  i.className = `ph-fill ${icon}`;
  i.setAttribute('aria-hidden', 'true');
  const parts = [i];
  if (lead) {
    const b = document.createElement('b');
    b.textContent = lead;
    parts.push(b);
  }
  if (rest) parts.push(rest);
  box.replaceChildren(...parts);
}

/** The pause screen's objectives in full: one row per measure, with its icon, name, done/of and bar (§9.4). */
function updatePausedGoals(story) {
  const { goal } = story;
  $('paused-chapter').textContent = `Paused · Chapter ${story.chapter} of ${story.chapters}`;
  $('paused-title').textContent = story.title;
  $('paused-why').textContent = story.outcome === 'WON' ? 'Chapter complete' : story.objective;
  const BLOOD = '#f87171';
  const SOUL = '#5eead4';
  const own = {
    CLEAR_ALL: { icon: 'ph-skull', color: BLOOD, what: 'Monsters cleared', done: goal.done, of: goal.of },
    KILL_COUNT: { icon: 'ph-skull', color: BLOOD, what: 'Slain', done: goal.done, of: goal.of },
    KILL_BOSS: { icon: 'ph-crown-simple', color: BLOOD, what: 'Boss slain', done: goal.done, of: goal.of },
    SURVIVE: { icon: 'ph-hourglass', color: SOUL, what: 'Held', done: clock(goal.done), of: clock(goal.of) },
  }[goal.kind];
  // A kind with no row of its own yet (RESCUE, DEFEND: their rows are T065i's) shows none: the objective's
  // text above still says what to do, and the clock's row stays.
  const rows = own ? [{ ...own, part: goal.of ? goal.done / goal.of : 0 }] : [];
  if (story.timeLimit) {
    rows.push({ icon: 'ph-timer', color: SOUL, what: 'Time left', done: clock(story.timeLeft ?? 0),
      of: clock(story.timeLimit), part: (story.timeLeft ?? 0) / story.timeLimit });
  }
  const list = $('paused-list');
  const key = JSON.stringify(rows);
  if (list.dataset.key === key) return;
  list.dataset.key = key;
  list.replaceChildren(...rows.map((row) => {
    const li = document.createElement('li');
    li.innerHTML = '<i aria-hidden="true"></i><span class="what"></span><span class="count"><small></small></span><span class="track"><span></span></span>';
    li.querySelector('i').className = `ph-fill ${row.icon}`;
    li.querySelector('i').style.color = row.color;
    li.querySelector('.what').textContent = row.what;
    li.querySelector('.count').prepend(String(row.done));
    li.querySelector('.count small').textContent = `/${row.of}`;
    const bar = li.querySelector('.track span');
    bar.style.width = `${Math.min(100, Math.max(0, row.part * 100))}%`;
    bar.style.background = row.color;
    return li;
  }));
}

// ---------------------------------------------------------------- touch: four buttons and the selector (§9.3)

const HOLD_MS = 220;   // a press held this long opens the ring
const DEADZONE = 22;   // the finger moves this far from where it pressed before a side is picked
const DIRS = ['up', 'down', 'left', 'right'];
/**
 * Summon's slots (§9.3): each of the necromancer's four types has its own, kept even while the chapter
 * hasn't taught it (an empty petal), and its icon goes with it. Any other type a commander can summon
 * fills the slots left free, cheapest first, the tap first.
 */
const SUMMON_HOME = {
  SKELETON_WARRIOR: { at: 'tap', icon: 'ph-ghost' },
  LICH: { at: 'up', icon: 'ph-magic-wand' },
  SKELETON_ARCHER: { at: 'left', icon: 'ph-arrow-up-right' },
  GRAVE_WARDEN: { at: 'right', icon: 'ph-shield' },
  SKELETON_MAGE: { at: 'down', icon: 'ph-star-four' },
};
const SUMMON_FREE = ['tap', 'right', 'left', 'up', 'down'];
const SUMMON_ICON = 'ph-ghost';
const RING_MARGIN = 6;

/** The presses in progress, by button, so a lost window can let go of all of them. */
const presses = new Set();

/**
 * The four buttons' five slots each, from what this player has now (§9.3). A slot is {label, icon,
 * cost, act, mode | ability}; null is an empty petal that does nothing. Every act is the old tray's.
 */
function touchButtons() {
  const necromancer = playsNecromancer();
  const locked = new Set(lockedNow());
  const knows = (id) => necromancer && !locked.has(id);
  const energy = (game.commander?.energy ?? 'Soul').toLowerCase();
  const kitAbility = (slot, icon) => {
    const a = game.commander?.abilities?.find((x) => x.slot === slot);
    return a ? { label: a.label, icon, cost: `${a.cost} ${energy}`, ability: a, act: () => cmd.useAbility(slot) } : null;
  };
  const kitTile = (id, icon) => {
    const a = kitAbilityById(id);
    return a && knows(a.id) ? { label: a.label, icon, cost: `${a.cost} ${energy}`, ability: a,
      act: () => cmd.useAbilityById(a.id) } : null;
  };
  const summon = { tap: null, up: null, down: null, left: null, right: null };
  const slotFor = (type, icon) => ({ label: label(type), icon, cost: `${game.unitTypes[type].summonCost} ${energy}`,
    act: () => cmd.summon(type) });
  // The four home types this commander answers to hold their slots, taught yet or not.
  const answers = retinue();
  const taken = new Set();
  for (const [type, home] of Object.entries(SUMMON_HOME)) {
    if (game.unitTypes[type]?.summonCost >= 0 && (!answers || answers.has(type))) taken.add(home.at);
  }
  for (const type of summonOrder) {
    const home = SUMMON_HOME[type];
    if (home) {
      summon[home.at] = slotFor(type, home.icon);
    } else {
      const at = SUMMON_FREE.find((slot) => !taken.has(slot));
      if (!at) continue;
      taken.add(at);
      summon[at] = slotFor(type, SUMMON_ICON);
    }
  }
  return [
    { id: 'raise', name: 'Raise', icon: 'ph-skull', pos: 'top',
      tap: knows('raise') ? { label: 'Raise dead', mode: 'raise', act: cmd.beginRaise } : null,
      up: knows('explode') ? { label: 'Corpse Explosion', icon: 'ph-fire', cost: `${game.rules.explodeSoulCost} soul`,
        mode: 'explode', act: cmd.beginExplode } : null,
      // Collect only serves Corpse Explosion, so it goes with it.
      left: knows('explode') ? { label: 'Collect', icon: 'ph-hand-grabbing', act: cmd.beginCollect } : null,
      right: knows('fuse') ? { label: 'Fuse king', icon: 'ph-crown-simple', cost: `${game.rules.fuseSoulCost} soul`,
        act: cmd.fuse } : null,
      down: null },
    { id: 'summon', name: 'Summon', icon: 'ph-ghost', pos: 'left', ...summon },
    { id: 'order', name: 'Order', icon: 'ph-sword', pos: 'right',
      tap: { label: 'Attack-move', mode: 'attack-move', act: cmd.beginAttackMove },
      up: { label: 'Gather', icon: 'ph-arrows-in', act: () => cmd.gather(true) },
      left: { label: 'Dismiss', icon: 'ph-trash', act: cmd.dismiss },
      right: null,
      down: { label: 'Stop', icon: 'ph-hand-palm', act: cmd.stop } },
    // A campaign's necromancer mends; a match's commander uses its kit (§9.3).
    { id: 'skill', name: 'Skill', icon: 'ph-sparkle', pos: 'bottom',
      tap: necromancer ? { label: 'Mend', act: cmd.mend } : kitAbility('BASIC', 'ph-sparkle'),
      // The necromancer's Bone Armor, once taught, is the up petal (controls.md §9, elements.md §6).
      up: necromancer ? kitTile('bone-armor', 'ph-shield-chevron') : kitAbility('SIGNATURE', 'ph-lightning'),
      // The Slow Curse, once taught, is the left petal, the kit's UTILITY slot (pickups-records-curse.md §6).
      left: necromancer ? kitTile('slow-curse', 'ph-spiral') : kitAbility('UTILITY', 'ph-wind'),
      right: { label: 'Lay trap', icon: 'ph-warning-diamond', act: cmd.layTrap },
      down: null },
  ];
}

/** The Legion selector's slots (§9.3, §9.5). */
function selectorSlots() {
  return {
    id: 'select', name: 'Legion', icon: 'ph-users-three', pos: null,
    tap: { label: 'Legion', act: cmd.selectLegion },
    up: { label: playsNecromancer() ? 'Necromancer' : 'Commander', icon: 'ph-user', act: cmd.selectNecromancer },
    left: { label: 'Squad', icon: 'ph-users-four', mode: 'squad', act: cmd.beginSquad },
    right: { label: 'Same kind', icon: 'ph-copy', mode: 'same-kind', act: cmd.beginSameKind },
    down: { label: 'Clear', icon: 'ph-x-circle', act: cmd.clearSelection },
  };
}

const slotsOf = (b) => [b.tap, ...DIRS.map((dir) => b[dir])];

/** Builds the diamond and the selector; a button with nothing to do at all is left out. */
function buildTouchButtons() {
  cancelPresses();
  $('t-actions').replaceChildren(...touchButtons().filter((b) => slotsOf(b).some(Boolean)).map((b) => {
    const wrap = document.createElement('div');
    wrap.className = 't-act';
    wrap.dataset.pos = b.pos;
    wrap.append(touchButton(b));
    return wrap;
  }));
  $('t-selector').replaceChildren(touchButton(selectorSlots()));
}

function touchButton(b) {
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = 't-btn';
  btn.dataset.id = b.id;
  const icon = document.createElement('i');
  icon.className = `${b.id === 'select' ? 'ph-fill' : 'ph'} ${b.icon}`;
  icon.setAttribute('aria-hidden', 'true');
  const name = document.createElement('span');
  name.className = 'name';
  // Summon's tap shows its cost under the icon (§9.3).
  name.textContent = b.id === 'summon' && b.tap ? b.tap.cost : b.name;
  btn.append(icon, name);
  btn.setAttribute('aria-label', `${b.name}: tap for ${b.tap?.label ?? 'nothing'}, hold and drag for more`);
  btn.slots = b;
  holdAndDrag(btn, b);
  return btn;
}

/** Which side a drag of (dx, dy) from the press picks: the dominant axis, past the dead zone. */
function sideOf(dx, dy) {
  if (Math.hypot(dx, dy) < DEADZONE) return null;
  if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? 'right' : 'left';
  return dy > 0 ? 'down' : 'up';
}

/**
 * Tap or hold and drag (§9.3): released before 220 ms fires the middle; held, the ring opens, and a
 * release with a side lit fires that side (an empty side, or none lit, does nothing). A cancel does nothing.
 */
function holdAndDrag(btn, b) {
  let press = null;
  const close = () => {
    if (!press) return;
    clearTimeout(press.timer);
    press.ring?.remove();
    btn.classList.remove('pressed');
    presses.delete(close);
    press = null;
  };
  btn.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    if (press) return;
    btn.setPointerCapture(e.pointerId);
    const p = toLayout(e.clientX, e.clientY);
    press = { id: e.pointerId, x: p.x, y: p.y, picked: null, ring: null };
    presses.add(close);
    btn.classList.add('pressed');
    press.timer = setTimeout(() => {
      press.ring = openRing(btn, b);
      navigator.vibrate?.(12);
    }, HOLD_MS);
  });
  btn.addEventListener('pointermove', (e) => {
    if (!press?.ring || e.pointerId !== press.id) return;
    const p = toLayout(e.clientX, e.clientY);
    const side = sideOf(p.x - press.x, p.y - press.y);
    if (side === press.picked) return;
    press.picked = side;
    for (const petal of press.ring.querySelectorAll('.t-petal')) petal.classList.toggle('on', petal.dataset.dir === side);
  });
  btn.addEventListener('pointerup', (e) => {
    if (e.pointerId !== press?.id) return;
    const { ring, picked } = press;
    close();
    const slot = ring ? (picked ? b[picked] : null) : b.tap;
    slot?.act();
  });
  btn.addEventListener('pointercancel', (e) => { if (e.pointerId === press?.id) close(); });
  btn.addEventListener('contextmenu', (e) => e.preventDefault());
  // A keyboard's Enter or Space is a tap.
  btn.addEventListener('click', (e) => { if (e.detail === 0) b.tap?.act(); });
}

function cancelPresses() {
  for (const close of [...presses]) close();
}

/** The ring of four labelled petals round the button, moved inwards as a whole to stay on screen. */
function openRing(btn, b) {
  const ring = document.createElement('div');
  ring.className = 't-ring';
  const hub = document.createElement('div');
  hub.className = 'hub';
  const name = document.createElement('div');
  name.className = 'label';
  name.textContent = b.id === 'select' ? btn.querySelector('.name').textContent : b.name;
  ring.append(hub, name);
  for (const dir of DIRS) {
    const slot = b[dir];
    const petal = document.createElement('div');
    petal.className = `t-petal${slot ? '' : ' empty'}`;
    petal.dataset.dir = dir;
    if (slot) {
      if (slot.icon) {
        const i = document.createElement('i');
        i.className = `ph ${slot.icon}`;
        i.setAttribute('aria-hidden', 'true');
        petal.append(i);
      }
      const text = document.createElement('span');
      text.textContent = slot.label;
      petal.append(text);
      if (slot.cost) {
        const cost = document.createElement('small');
        cost.textContent = slot.cost;
        petal.append(cost);
      }
      if (slot.ability) petal.dataset.ability = slot.ability.id;
    } else {
      petal.textContent = 'empty';
    }
    ring.append(petal);
  }
  const r = layoutRect(btn);
  let x = r.left + r.width / 2;
  let y = r.top + r.height / 2;
  ring.style.left = `${x}px`;
  ring.style.top = `${y}px`;
  $('hud').append(ring);
  // Measure the petals and the label where they fell, and shift the whole ring back inside the screen.
  const page = viewport();
  const boxes = [...ring.children].map((el) => layoutRect(el));
  const left = Math.min(...boxes.map((box) => box.left));
  const top = Math.min(...boxes.map((box) => box.top));
  const right = Math.max(...boxes.map((box) => box.left + box.width));
  const bottom = Math.max(...boxes.map((box) => box.top + box.height));
  x += Math.max(0, RING_MARGIN - left) - Math.max(0, right - (page.width - RING_MARGIN));
  y += Math.max(0, RING_MARGIN - top) - Math.max(0, bottom - (page.height - RING_MARGIN));
  ring.style.left = `${x}px`;
  ring.style.top = `${y}px`;
  updateCooling(ring.querySelectorAll('.t-petal[data-ability]'));
  return ring;
}

/** How much of an ability's cooldown is left, as a fraction, or 0 when it is ready. */
function cooldownLeft(id) {
  const a = game.commander?.abilities?.find((x) => x.id === id);
  const left = game.you?.cooldowns?.[id] ?? 0;
  return a && left > 0 ? Math.min(1, left / a.cooldown) : 0;
}

function updateCooling(elements) {
  for (const el of elements) {
    const part = cooldownLeft(el.dataset.ability);
    el.classList.toggle('cooling', part > 0);
    el.style.setProperty('--cd', `${part * 100}%`);
  }
}

/** Each frame's state on the buttons: lit while one of its modes is on, and a kit ability's cooldown shade. */
function updateTouchButtons() {
  for (const btn of document.querySelectorAll('#t-actions .t-btn')) {
    const b = btn.slots;
    btn.classList.toggle('lit', slotsOf(b).some((slot) => slot
      && ((slot.mode && inMode(game.mode, slot.mode)) || (slot.ability && game.mode === `cast:${slot.ability.id}`))));
    if (b.tap?.ability) btn.dataset.ability = b.tap.ability.id;
  }
  updateCooling(document.querySelectorAll('#t-actions .t-btn[data-ability], .t-ring .t-petal[data-ability]'));
  const selector = document.querySelector('#t-selector .t-btn .name');
  // The last group chosen, until a selection by hand or Clear replaces it.
  if (selector) selector.textContent = SELECTOR_NAMES[game.mode] ?? SELECTOR_NAMES[game.selectedAs?.kind] ?? 'Legion';
}

/** The selector's label: the current choice (§9.5). */
const SELECTOR_NAMES = {
  legion: 'Legion',
  all: 'All',
  squad: 'Squad',
  'same-kind': 'Same kind',
  get necromancer() { return playsNecromancer() ? 'Necro' : 'Commander'; },
};

/** How the current selection was chosen as a group, while it is still exactly that group; else null. */
function groupKind() {
  const as = game.selectedAs;
  if (!as || as.ids.size !== game.selection.size) return null;
  for (const id of game.selection) if (!as.ids.has(id)) return null;
  return as.kind;
}

// ---------------------------------------------------------------- a match

// docs/design/matches.md §6 Client as amended by §12, drawn in mockups/matches-*.png: the lobby, the
// match bar over the standings, the last-rise card (above), the out banner, the final-blow highlight
// and the results, all read from state.match.

/** MatchRules.minPlayers: the server refuses to start with fewer, and doesn't send the number. */
const MIN_PLAYERS = 2;
const CHECK = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12.5l4.5 4.5L19 7.5"/></svg>';
const AWAY_TITLE = 'Connection lost. Their place is kept for a while.';

let seatsKey = '';
let resultsKey = '';
let wasOut = false;
/** The draw notice, word for word, so the results name the players the server drew. */
let drawnNotice = null;

const clock = (seconds) => `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
const ordinal = (n) => `${n}${['th', 'st', 'nd', 'rd'][(n % 100 > 10 && n % 100 < 14) || n % 10 > 3 ? 0 : n % 10]}`;
const names = (list) => (list.length < 2 ? list.join('') : `${list.slice(0, -1).join(', ')} and ${list.at(-1)}`);

/** "Morrow, the Hexer" for a commander id, or empty for none or an unknown one. */
function kitLine(id) {
  const kit = id ? game.kits[id] : null;
  return kit ? `${kit.name}, ${kit.title}` : '';
}

function swatch(playerId) {
  const el = document.createElement('span');
  el.className = 'swatch';
  const color = colorOf(playerId);
  el.style.background = color;
  el.style.color = color;
  return el;
}

/** Hears the match's notices that the results need: the draw is named by the server. */
export function matchNotice(text) {
  if (text.startsWith('The match is drawn between ')) drawnNotice = text;
}

/** Where an error goes in the lobby: under its buttons. Returns whether it was shown there. */
export function lobbyError(text) {
  if (game.match?.phase !== 'lobby') return false;
  $('lobby-error').textContent = text;
  return true;
}

/**
 * Wires the lobby's buttons and the ways out of a match (modes.md §11.6): Leave to title in the lobby
 * and on the results calls {@code onLeave} at once; the match bar's Leave asks first. main.js shows
 * the Leave buttons on a hub only.
 */
export function initMatch(onLeave) {
  $('lobby-leave').addEventListener('click', onLeave);
  $('results-leave').addEventListener('click', onLeave);
  $('mb-leave').addEventListener('click', openLeaveConfirm);
  // The field's keys (Space centres the camera) mustn't take the press from the button.
  $('mb-leave').addEventListener('keydown', (e) => {
    if (e.key === ' ' || e.key === 'Enter') e.stopPropagation();
  });
  $('leave-stay').addEventListener('click', () => closeLeaveConfirm(true));
  $('leave-go').addEventListener('click', () => {
    closeLeaveConfirm(false);
    onLeave();
  });
  // A press on the scrim keeps the focus on the buttons.
  $('leave-confirm').addEventListener('mousedown', (e) => {
    if (!e.target.closest('button')) e.preventDefault();
  });
  $('ready-button').addEventListener('click', () => {
    const m = game.match;
    if (m?.phase !== 'lobby') return;
    $('lobby-error').textContent = '';
    game.send({ command: 'ready', ready: !m.you.ready });
  });
  $('pick-button').addEventListener('click', () => {
    const m = game.match;
    if (m?.phase !== 'lobby') return;
    $('lobby-error').textContent = '';
    // A new pick is a new choice to make: you stand down until you ready again.
    if (m.you.ready) game.send({ command: 'ready', ready: false });
    openLobbyPick(m.standings.find((row) => row.id === game.playerId)?.commander ?? game.commander?.id);
  });
}

/** Whether this server has a title screen to leave to: a hub (modes.md §11.6). main.js says. */
let leaveOffered = false;

/** Offers the match bar's Leave (on a hub), shown while the match runs or is in sudden death. */
export function offerLeave(offered) {
  leaveOffered = offered;
  $('finale-leave').hidden = !offered;
  const phase = game.match?.phase;
  $('mb-leave').hidden = !offered || !(phase === 'running' || phase === 'sudden-death');
}

/** The game behind the confirm: inert while it is open, so its controls can't be reached. */
const BEHIND_CONFIRM = ['hud', 'world'];

/**
 * While the confirm is open, every key is the dialog's (caught on the way down, before the field's
 * own keys hear it): Tab moves between its two buttons, even from outside it, and Escape is Stay.
 */
function confirmKeys(e) {
  e.stopPropagation();
  if (e.key === 'Escape') {
    e.preventDefault();
    closeLeaveConfirm(true);
  } else if (e.key === 'Tab') {
    e.preventDefault();
    (document.activeElement === $('leave-stay') ? $('leave-go') : $('leave-stay')).focus();
  }
}

/** The match bar's Leave: asks first, with Stay focused (modes.md §11.14). The match runs on behind. */
function openLeaveConfirm() {
  if (!$('leave-confirm').hidden) return;
  $('leave-confirm').hidden = false;
  $('mb-leave').setAttribute('aria-expanded', 'true');
  for (const id of BEHIND_CONFIRM) $(id).inert = true;
  window.addEventListener('keydown', confirmKeys, true);
  $('leave-stay').focus();
}

/** Closes the confirm; on Stay the focus goes back to the Leave that opened it. */
function closeLeaveConfirm(refocus) {
  if ($('leave-confirm').hidden) return;
  $('leave-confirm').hidden = true;
  $('mb-leave').setAttribute('aria-expanded', 'false');
  for (const id of BEHIND_CONFIRM) $(id).inert = false;
  window.removeEventListener('keydown', confirmKeys, true);
  if (refocus && !$('mb-leave').hidden) $('mb-leave').focus();
}

/** The match phase last recorded for client.log. */
let loggedPhase = null;

function updateMatch() {
  const m = game.match;
  const phase = m?.phase ?? null;
  if (phase !== loggedPhase) {
    loggedPhase = phase;
    if (phase) record('match', { phase });
  }
  const playing = phase === 'running' || phase === 'sudden-death';
  const out = playing && m.you.out;
  const highlighting = phase === 'over' && !!m.finalBlow && m.highlightFor > 0;
  const results = phase === 'over' && !highlighting;
  const body = document.body.classList;
  body.toggle('match', !!m);
  body.toggle('lobby', phase === 'lobby');
  body.toggle('out', out);
  body.toggle('over', phase === 'over');
  body.toggle('results', results);
  $('lobby').hidden = phase !== 'lobby';
  // The bar stays through the highlight, faded with the HUD and stopped where the match ended (as drawn).
  $('match-bar').hidden = !playing && !highlighting;
  $('out-banner').hidden = !out;
  $('highlight').hidden = !highlighting;
  $('hud').classList.toggle('faded', highlighting);
  $('results').hidden = !results;
  // The bar's Leave is for a match under way; the highlight has none, and the results their own.
  $('mb-leave').hidden = !leaveOffered || !playing;
  // The match ended under the confirm: there is nothing left to leave mid-match.
  if (!playing) closeLeaveConfirm(false);
  document.querySelector('#scores h2').textContent = m || !playsNecromancer() ? 'Commanders' : 'Necromancers';
  // Pick another's picker belongs to the lobby: the match beginning closes it.
  if (phase !== 'lobby' && $('join').classList.contains('lobby-pick')) closeRiseAs();

  // Out for good: nothing to follow, so the camera is the player's to move.
  if (out && !wasOut) game.camera.follow = false;
  wasOut = out;
  if (phase !== 'over') {
    drawnNotice = null;
    resultsKey = '';
  }
  if (phase !== 'lobby') $('lobby-error').textContent = '';

  if (phase === 'lobby') updateLobby(m);
  if (playing) updateBar(m);
  // The standings sit just under the bar, however tall sudden death's contenders make it.
  const bar = $('match-bar');
  $('scores').style.top = bar.hidden ? '' : `${bar.offsetTop + bar.offsetHeight + 14}px`;
  if (highlighting) updateHighlight(m);
  if (results) updateResults(m);
}

function updateLobby(m) {
  $('lobby-minutes').textContent = `${m.minutes} minute${m.minutes === 1 ? '' : 's'}`;
  const key = JSON.stringify(m.standings.map((r) => [r.id, r.name, r.ready, r.away, r.commander, colorOf(r.id)]));
  if (key !== seatsKey) {
    seatsKey = key;
    $('seats').replaceChildren(...m.standings.map((row) => {
      const li = document.createElement('li');
      li.className = `seat${row.id === game.playerId ? ' me' : ''}${row.away ? ' away' : ''}`;
      const who = document.createElement('span');
      who.className = 'who';
      const name = document.createElement('b');
      name.textContent = row.name;
      const kit = document.createElement('small');
      kit.textContent = kitLine(row.commander) || '—';
      who.append(name, kit);
      const away = document.createElement('span');
      if (row.away) {
        away.className = 'away-tag';
        away.textContent = 'away';
        away.title = AWAY_TITLE;
      }
      const mark = document.createElement('span');
      mark.className = `ready-mark${row.ready ? ' on' : ''}`;
      mark.setAttribute('role', 'img');
      mark.setAttribute('aria-label', row.ready ? 'Ready' : 'Not ready');
      mark.innerHTML = row.ready ? CHECK : '';
      li.append(swatch(row.id), who, away, mark);
      return li;
    }));
  }
  // Everyone connected must be ready, and at least two seated: whichever is further off is the wait.
  const unready = m.standings.filter((row) => !row.away && !row.ready).length;
  const short = Math.max(MIN_PLAYERS - m.standings.length, unready);
  $('lobby-wait').textContent = short > 0 ? `Waiting for ${short} more commander${short === 1 ? '' : 's'}` : '';
  const me = m.standings.find((row) => row.id === game.playerId);
  const button = $('ready-button');
  button.setAttribute('aria-pressed', String(m.you.ready));
  button.textContent = m.you.ready ? 'Not ready' : 'Ready';
  // Ready waits on a pick (matches.md §12 #3); standing down never does.
  button.disabled = !m.you.ready && !me?.commander;
}

function updateBar(m) {
  const sudden = m.phase === 'sudden-death';
  $('match-bar').classList.toggle('sudden', sudden);
  $('mb-clock').textContent = clock(Math.max(0, m.endsIn ?? 0));
  $('mb-clock').setAttribute('aria-label', sudden ? 'Sudden death time left' : 'Time left');
  $('mb-phase').hidden = !sudden;
  const pip = $('mb-pip');
  const risen = m.you.risesLeft <= 0;
  pip.classList.toggle('used', risen);
  pip.title = risen ? 'Your rise is used' : 'One rise left';
  pip.setAttribute('aria-label', pip.title);
  const place = m.standings.findIndex((row) => row.id === game.playerId) + 1;
  $('mb-place').textContent = place > 0 ? ordinal(place) : '—';
  $('mb-score').textContent = m.you.score;
  $('mb-lead').hidden = sudden;
  $('mb-contenders').hidden = !sudden;
  if (sudden) {
    const key = m.contenders.join();
    const box = $('mb-contenders');
    if (box.dataset.key !== key) {
      box.dataset.key = key;
      box.replaceChildren(...m.contenders.map((id) => {
        const el = document.createElement('span');
        el.append(swatch(id), m.standings.find((row) => row.id === id)?.name ?? '');
        return el;
      }));
    }
  } else if (m.standings.length) {
    const lead = m.standings[0];
    const sw = $('mb-lead-swatch');
    sw.style.background = colorOf(lead.id);
    sw.style.color = colorOf(lead.id);
    $('mb-lead-name').textContent = lead.name;
    $('mb-lead-score').textContent = lead.score;
  }
}

/** The standings under the bar: score where the free-for-all shows kills / deaths, out players struck. */
let matchScoreKey = '';
function matchScoreboard(m) {
  const key = JSON.stringify(m.standings.map((r) => [r.id, r.name, r.score, r.in, r.away, colorOf(r.id)]));
  if (key === matchScoreKey) return;
  matchScoreKey = key;
  lastScoreboard = '';
  $('score-list').replaceChildren(...m.standings.map((row) => {
    const li = document.createElement('li');
    li.className = `${row.id === game.playerId ? 'me' : ''} ${row.in ? '' : 'fallen'} ${row.away ? 'away' : ''}`;
    const who = document.createElement('span');
    who.className = 'who';
    who.textContent = row.name;
    li.append(swatch(row.id), who);
    if (row.away) {
      const away = document.createElement('span');
      away.className = 'away-tag';
      away.textContent = 'away';
      away.title = AWAY_TITLE;
      li.append(away);
    }
    const score = document.createElement('span');
    score.className = 'score';
    score.textContent = row.score;
    li.append(score);
    return li;
  }));
}

function updateHighlight(m) {
  const blow = m.finalBlow;
  // Built once per blow, so a screen reader announces the status once.
  const key = `${m.winner}|${blow.by}|${blow.victim}|${blow.tick}`;
  if ($('highlight').dataset.key === key) return;
  $('highlight').dataset.key = key;
  $('highlight-winner').textContent = m.winner ?? '';
  const line = $('highlight-blow');
  const bold = (text) => {
    const b = document.createElement('b');
    b.textContent = text;
    return b;
  };
  if (blow.by) line.replaceChildren(bold(blow.by), ' fells ', bold(blow.victim));
  else line.replaceChildren(bold(blow.victim), ' falls');
}

/** The win notice's words (matches.md §6 Messages), for the results' heading. */
function headline(m) {
  if (m.draw) {
    if (drawnNotice) return drawnNotice;
    // Joined back during the results, after the notice: the players still in, or those level on top.
    const top = m.standings[0]?.score;
    const level = m.standings.filter((row) => row.score === top);
    const drawn = level.some((row) => row.in) ? m.standings.filter((row) => row.in) : level;
    return `The match is drawn between ${names(drawn.map((row) => row.name))}.`;
  }
  const winner = m.standings.find((row) => row.name === m.winner);
  const alone = winner?.in && m.standings.every((row) => row === winner || !row.in);
  return alone ? `${m.winner} is the last one standing.` : `${m.winner} wins the match with ${winner?.score ?? 0}.`;
}

function updateResults(m) {
  $('results-in').textContent = Math.max(0, m.endsIn ?? 0);
  $('results-box').classList.toggle('draw', !!m.draw);
  // The winner's row first, then the rest by score; a draw stays in score order (matches.md §12 #5).
  const rows = m.draw ? m.standings : [
    ...m.standings.filter((row) => row.name === m.winner),
    ...m.standings.filter((row) => row.name !== m.winner),
  ];
  const text = headline(m);
  const key = JSON.stringify([text, rows]);
  if (key === resultsKey) return;
  const first = !resultsKey;
  resultsKey = key;
  $('results-headline').textContent = text;
  $('results-rows').replaceChildren(...rows.map((row) => {
    const tr = document.createElement('tr');
    tr.className = `${row.id === game.playerId ? 'me' : ''}${row.name === m.winner && !m.draw ? ' winner' : ''}`;
    const whoCell = document.createElement('td');
    const who = document.createElement('span');
    who.className = 'who';
    const label = document.createElement('span');
    const name = document.createElement('b');
    name.textContent = row.name;
    const kit = document.createElement('small');
    kit.textContent = kitLine(row.commander);
    label.append(name, kit);
    who.append(swatch(row.id), label);
    whoCell.append(who);
    const cell = (value, className = '') => {
      const td = document.createElement('td');
      if (className) td.className = className;
      td.textContent = value;
      return td;
    };
    tr.append(whoCell, cell(row.score, 'score'), cell(row.kills), cell(row.commanderKills),
      cell(row.in ? 'In' : 'Out', `state ${row.in ? 'in' : 'out'}`));
    return tr;
  }));
  if (first) $('results-box').focus();
}
