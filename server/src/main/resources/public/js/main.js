import {
  game, loadMap, renderPos, myNecromancer, resetWorld, applyOrientation, lockLandscape, viewport, inApp, APP_FINDER,
  takesNothingFrom, castAbility, rayEnd,
} from './state.js';
import { createRenderer, TILE } from './render.js';
import { createInput } from './input.js';
import {
  initHud, updateHud, notice, saveReply, showStory, initStory, initFinale, initPause, initRiseAs, initMatch, matchNotice, lobbyError, offerLeave,
} from './hud.js';
import {
  initPicker, showPicker, chosenKit, closeRiseAs, risingAs,
} from './picker.js';
import { pick, setMode } from './commands.js';
import {
  loadModes, showTitle, titleError, hideTitle,
} from './title.js';
import { record, startLogging } from './log.js';

startLogging();

const $ = (id) => document.getElementById(id);

const canvas = $('world');
const minimap = $('minimap');
const renderer = createRenderer(canvas, minimap);
const input = createInput(canvas, minimap, renderer);

let socket = null;
let joined = false;
let rejoining = null;
let followedNecromancer = null;
/** On a hub (docs/design/modes.md): the title screen comes first, and joins say their mode. */
let hub = false;
/** Leave to title was pressed: the socket's close goes back to the title, not to "severed". */
let leaving = false;
/** A join was sent and neither a welcome nor a refusal has come back yet. */
let joinPending = false;
const modesLoaded = loadModes().then((modes) => {
  hub = !!modes;
  return modes;
});

// The seat's token, kept per tab so a refresh takes the same necromancer back (docs/design/reconnect.md).
const SESSION_KEY = 'undying-dominion.session';

function storedSession() {
  try {
    const session = JSON.parse(sessionStorage.getItem(SESSION_KEY));
    return session && typeof session.token === 'string' && typeof session.name === 'string' ? session : null;
  } catch {
    return null;
  }
}

function storeSession(token, name) {
  try {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify({ token, name }));
  } catch {
    // Storage blocked: the game plays on, and a refresh shows the join screen.
  }
}

function forgetSession() {
  try {
    sessionStorage.removeItem(SESSION_KEY);
  } catch {
    // Nothing was stored.
  }
}

applyOrientation();
renderer.resize();
window.addEventListener('resize', () => {
  applyOrientation();
  renderer.resize();
  input.clampCamera();
});

// ---------------------------------------------------------------- joining

// The free-for-all's join form shows the kits before there's a socket; a campaign's stays a name box.
fetch('/roster')
  .then((response) => (response.ok ? response.json() : { roster: [] }))
  .then(({ roster, unitTypes }) => {
    if (initPicker(roster, unitTypes) && !rejoining && !joined) showPicker();
  })
  .catch(() => {});

$('join-form').addEventListener('submit', (e) => {
  e.preventDefault();
  if (risingAs()) {
    pick(chosenKit());
    closeRiseAs();
    // Picked from the match lobby: back to its buttons, to ready up.
    if (game.match?.phase === 'lobby') $('ready-button').focus();
    return;
  }
  const name = $('name').value.trim();
  // Disabled while a join is on its way, so a second press can't open a second seat.
  if (!name || $('join-button').disabled) return;
  $('join-error').textContent = '';
  $('join-button').disabled = true;
  game.name = name;
  lockLandscape();

  const commander = chosenKit();
  const join = commander ? { command: 'join', name, commander } : { command: 'join', name };
  if (hub) join.mode = 'free-for-all';
  sendJoin(join);
});

/**
 * Sends a join on the open socket, or on a new one when there is none or the old one is closing
 * (the server lets a refused join's socket go once idle). Until it is answered, it is pending.
 */
function sendJoin(join) {
  joinPending = true;
  if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(join));
  else connect(join);
}

window.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && risingAs()) closeRiseAs();
});

// After a severed connection: the browser reloads; the app goes back to its finder.
$('return-button').addEventListener('click', () => {
  if (inApp) location.href = APP_FINDER;
  else location.reload();
});

/** The app's Back button: closes the rise-as picker or an aiming mode, as Esc would. Returns whether it did. */
window.appBack = () => {
  if (risingAs()) {
    closeRiseAs();
    return true;
  }
  if (game.mode) {
    setMode(null);
    return true;
  }
  return false;
};

function rejoin(session) {
  rejoining = session;
  $('rejoin-name').textContent = session.name;
  $('join-form').classList.add('rejoining');
  connect({ command: 'rejoin', token: session.token });
}

/** Back to the form after a rejoin that didn't take, with the name filled in and why it failed. */
function stopRejoining(reason) {
  $('join-form').classList.remove('rejoining');
  $('name').value = rejoining.name;
  rejoining = null;
  $('join-error').textContent = reason;
  $('join-button').disabled = false;
  $('join-button').focus();
  showPicker();
  startTitle(reason);
}

/**
 * On a hub, the title screen, with {@code reason} if a rejoin just failed; on a single-mode server,
 * nothing: its join form is already up.
 */
function startTitle(reason) {
  modesLoaded.then((modes) => {
    if (!modes || joined || rejoining) return;
    showTitle(modes, {
      onFreeForAll(name) {
        hideTitle();
        $('name').value = name;
        $('join').hidden = false;
        showPicker();
      },
      onCampaign(name, save) {
        joinFromTitle({ command: 'join', name, mode: 'campaign', ...(save ? { save } : {}) });
      },
      // Straight to the lobby, which has its own pick (modes.md §11.3): the join carries no commander.
      onMatch(name) {
        joinFromTitle({ command: 'join', name, mode: 'match' });
      },
    });
    if (reason) titleError(reason);
  });
}

/**
 * A join straight from the title screen. A refused one leaves the socket open, so the next goes on it;
 * a press while the first socket is still opening is dropped, so one press can't open two seats.
 */
function joinFromTitle(join) {
  if (socket?.readyState === WebSocket.CONNECTING) return;
  game.name = join.name;
  lockLandscape();
  sendJoin(join);
}

/** Why a join didn't take, where the player is looking: the title screen or the join form. */
function joinRefused(text) {
  joinPending = false;
  if (!$('title').hidden) titleError(text);
  else $('join-error').textContent = text;
  $('join-button').disabled = false;
}

/**
 * Leave to title: the seat goes at once, and a campaign world saves and closes behind it; in a match
 * the player is out for good (modes.md §11.6). The token is forgotten, so the reload shows the title.
 */
function leaveToTitle() {
  leaving = true;
  forgetSession();
  game.send({ command: 'leave' });
  setTimeout(() => location.reload(), 1500);
}
$('leave-title').addEventListener('click', leaveToTitle);

function connect(first) {
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  const ws = new WebSocket(`${scheme}://${location.host}/ws`);
  socket = ws;
  game.send = (message) => {
    if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(message));
  };
  ws.addEventListener('open', () => {
    record('ws-open');
    ws.send(JSON.stringify(first));
  });
  ws.addEventListener('message', (e) => handle(JSON.parse(e.data)));
  ws.addEventListener('close', (e) => {
    record('ws-close', { code: e.code, reason: e.reason });
    // A socket already replaced by a newer one has nothing left to say.
    if (ws !== socket) return;
    if (leaving) {
      location.reload();
    } else if (joined) {
      $('lost-reason').textContent = e.reason || 'The Dominion is unreachable.';
      $('lost').hidden = false;
    } else if (rejoining) {
      // The session is kept, so a later refresh tries again.
      stopRejoining('Could not reach the Dominion. Is the server running?');
    } else if (joinPending) {
      joinRefused('Could not reach the Dominion. Is the server running?');
    }
    // Otherwise it is a refused join's socket, closed by the server once idle: the refusal already
    // shown stands, and the next join opens a new socket.
  });
}

function handle(message) {
  switch (message.type) {
    case 'welcome': return welcome(message);
    case 'story': return showStory(message);
    case 'state': return applyState(message, performance.now());
    case 'error':
      record('refused', { text: message.message });
      if (joined) {
        if (!lobbyError(message.message)) notice(message.message, true);
      } else if (rejoining) {
        forgetSession();
        stopRejoining(message.message);
      } else {
        joinRefused(message.message);
      }
      return undefined;
    default: return undefined;
  }
}

function welcome(message) {
  // A second welcome means the campaign has moved on to a new chapter and a new map.
  const nextChapter = joined;
  if (nextChapter) {
    resetWorld();
    followedNecromancer = null;
  }
  joined = true;
  joinPending = false;
  rejoining = null;
  record('joined', { player: message.playerId, world: `${message.map?.width}x${message.map?.height}` });
  storeSession(message.token, message.name);
  game.playerId = message.playerId;
  game.name = message.name;
  game.tickMs = 1000 / message.tickRate;
  game.unitTypes = message.unitTypes;
  game.commander = message.commander ?? null;
  game.kits = Object.fromEntries((message.roster ?? []).map((kit) => [kit.id, kit]));
  initPicker(message.roster, message.unitTypes);
  game.rules = message.rules;
  loadMap(message.map);
  renderer.buildTerrain();
  game.camera.zoom = playZoom();
  initHud();
  if (!nextChapter) {
    initStory();
    initFinale(leaveToTitle);
    initPause();
    initRiseAs();
    initMatch(leaveToTitle);
  }
  $('join').hidden = true;
  hideTitle();
  // A rejoin on page load can be welcomed before /modes answers, so wait for it.
  // Only a hub has a title screen to go back to (modes.md §11.6), so only there are there ways to leave.
  modesLoaded.then(() => {
    for (const id of ['leave-title', 'lobby-leave', 'results-leave']) $(id).hidden = !hub;
    offerLeave(hub);
  });
}

/** Frames roughly thirty tiles across, so the legion is readable on any screen. */
function playZoom() {
  return Math.min(1.8, Math.max(1, viewport().width / (TILE * 30)));
}

const session = storedSession();
if (session) rejoin(session);
else startTitle();

// ---------------------------------------------------------------- world state

const EFFECTS = {
  DEATH: ['death', 650],
  SUMMON: ['rise', 800],
  RAISE: ['rise', 900],
  FUSE: ['fuse', 1000],
  MEND: ['mend', 700],
  TRAP_SET: ['trap-set', 500],
  TRAP_SPRUNG: ['spikes', 600],
  EXPLOSION: ['explosion', 700],
};

function applyState(message, now) {
  const before = game.units;
  game.tick = message.tick;
  game.lastStateAt = now;
  game.you = message.you;
  game.players = message.players;
  game.story = message.story ?? null;
  game.paused = message.paused ?? null;
  game.match = message.match ?? null;

  const units = new Map();
  for (const u of message.units) {
    const known = before.get(u.id);
    if (known) {
      if (known.x !== u.x || known.y !== u.y) {
        const p = renderPos(known, now);
        known.fromX = p.x;
        known.fromY = p.y;
        known.t0 = now;
      }
      Object.assign(known, u, { raised: !!u.raised, modeEndsIn: u.modeEndsIn ?? null });
      units.set(u.id, known);
    } else {
      units.set(u.id, { ...u, raised: !!u.raised, modeEndsIn: u.modeEndsIn ?? null, fromX: u.x, fromY: u.y, t0: now });
    }
  }
  game.units = units;
  for (const id of [...game.selection]) {
    if (!units.has(id)) game.selection.delete(id);
  }
  game.corpses = message.corpses;
  game.traps = message.traps;

  const bits = atob(message.fog);
  const n = game.map.width * game.map.height;
  for (let i = 0; i < n; i++) {
    const seen = (bits.charCodeAt(i >> 3) >> (i & 7)) & 1;
    game.visible[i] = seen;
    if (seen) game.explored[i] = 1;
  }
  game.fogVersion++;

  for (const e of message.events) {
    if (e.kind === 'ATTACK') {
      const attacker = units.get(e.a) ?? before.get(e.a);
      const distance = Math.max(Math.abs(e.x2 - e.x), Math.abs(e.y2 - e.y));
      const travel = distance <= 1 ? 260 : 140 + distance * 45;
      game.effects.push({
        kind: 'attack', x: e.x, y: e.y, x2: e.x2, y2: e.y2, attackerType: attacker?.type, t0: now, duration: travel,
      });
      // Elements (elements.md §6): ice and wind land as a small area; a strike the target can't take says so.
      const element = game.unitTypes[attacker?.type]?.element ?? 'PHYSICAL';
      // The server splashes radius 1 at any range, so an adjacent strike shows it too.
      if (element === 'ICE' || element === 'WIND') {
        game.effects.push({ kind: 'splash', x: e.x2, y: e.y2, element, attackerType: attacker?.type, t0: now + travel * 0.8, duration: 520 });
      }
      const target = units.get(e.b) ?? before.get(e.b);
      if (target && takesNothingFrom(target, element)) {
        game.effects.push({ kind: 'immune', x: e.x2, y: e.y2, element, t0: now + travel * 0.8, duration: 1100 });
      }
    } else if (e.kind === 'CORPSE_STRIKE') {
      // Corpse Explosion grown: a bolt of bone from the corpse to each target, bursting on it.
      game.effects.push({ kind: 'corpse-strike', x: e.x, y: e.y, x2: e.x2, y2: e.y2, t0: now, duration: 520 });
    } else if (e.kind === 'CAST') {
      // A short flash at the caster and a ring of the ability's radius where it lands (T085 makes them more);
      // a creature's cast draws the same (creature-skills.md §6 Protocol: `a` may be a creature).
      game.effects.push({ kind: 'cast-flash', x: e.x, y: e.y, t0: now, duration: 400 });
      const ability = castAbility(units.get(e.a) ?? before.get(e.a), e.ability);
      if (ability?.target === 'LINE') {
        // A LINE is a beam from the caster along its line, out to its range or the first tile that blocks sight.
        const end = rayEnd({ x: e.x, y: e.y }, { x: e.x2, y: e.y2 }, ability.range ?? 0);
        if (end) game.effects.push({ kind: 'ray', x: e.x, y: e.y, x2: end.x, y2: end.y, t0: now, duration: 700 });
      } else if (e.x2 !== e.x || e.y2 !== e.y || e.radius) {
        game.effects.push({ kind: 'cast-ring', x: e.x2, y: e.y2, radius: e.radius ?? 0, t0: now, duration: 600 });
      }
    } else if (e.kind === 'LEVEL_UP') {
      const necromancer = myNecromancer();
      if (e.a === game.playerId && necromancer) {
        game.effects.push({ kind: 'level', x: necromancer.x, y: necromancer.y, t0: now, duration: 1200 });
      }
    } else if (EFFECTS[e.kind]) {
      const [kind, duration] = EFFECTS[e.kind];
      game.effects.push({ kind, x: e.x, y: e.y, radius: e.b, t0: now, duration });
    }
  }
  if (game.effects.length > 400) game.effects.splice(0, game.effects.length - 400);

  for (const text of message.you.notices) {
    notice(text);
    saveReply(text);
    matchNotice(text);
  }

  // Risen as another commander: the kit bar and summons follow the new kit.
  const risenAs = game.kits[message.you.commander];
  if (risenAs && risenAs.id !== game.commander?.id) {
    game.commander = risenAs;
    if (game.mode?.startsWith('cast:')) setMode(null);
    initHud();
  }

  // Find the necromancer on joining, and again each time it rises from death somewhere new.
  const necromancer = myNecromancer();
  if (necromancer && necromancer.id !== followedNecromancer) {
    input.centerOn(necromancer.x, necromancer.y);
    game.camera.follow = true;
    followedNecromancer = necromancer.id;
  }
  updateHud();
}

// ---------------------------------------------------------------- frame loop

/** The final-blow highlight's camera: where it set off from, while it glides to the last fall. */
let glide = null;
const GLIDE_MS = 1200;
const HIGHLIGHT_ZOOM = 1.6;

/**
 * While a match's highlight runs (docs/design/matches.md §6 Client), every camera glides over about
 * 1.2 s to the tile of the final blow and zooms to 1.6 times the play zoom. With reduced motion it jumps.
 */
function highlightCamera(now) {
  const m = game.match;
  const blow = m?.phase === 'over' && m.highlightFor > 0 ? m.finalBlow : null;
  if (!blow) {
    glide = null;
    return;
  }
  const cam = game.camera;
  const { width, height } = renderer.viewport();
  if (!glide) {
    glide = { t0: now, x: cam.x + width / 2 / cam.zoom, y: cam.y + height / 2 / cam.zoom, zoom: cam.zoom };
    cam.follow = false;
  }
  const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const t = still ? 1 : Math.min(1, (now - glide.t0) / GLIDE_MS);
  const ease = t < 0.5 ? 2 * t * t : 1 - ((-2 * t + 2) ** 2) / 2;
  const zoom = glide.zoom + (playZoom() * HIGHLIGHT_ZOOM - glide.zoom) * ease;
  const x = glide.x + ((blow.x + 0.5) * TILE - glide.x) * ease;
  const y = glide.y + ((blow.y + 0.5) * TILE - glide.y) * ease;
  cam.zoom = zoom;
  cam.x = x - width / 2 / zoom;
  cam.y = y - height / 2 / zoom;
  input.clampCamera();
}

let last = performance.now();
function loop(now) {
  const dt = Math.min(0.05, (now - last) / 1000);
  last = now;
  input.update(dt, now);
  highlightCamera(now);
  renderer.frame(now);
  requestAnimationFrame(loop);
}
requestAnimationFrame(loop);
