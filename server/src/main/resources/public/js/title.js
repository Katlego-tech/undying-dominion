// The title screen on a hub (docs/design/modes.md, mockups/modes-*.png): the name once, then
// Campaign, Free-for-all or Match. A single-mode server has no title screen; main.js goes straight
// to its join form.

const $ = (id) => document.getElementById(id);

const MARKS = {
  campaign: 'M5 3h9a5 5 0 0 1 5 5v13H8a3 3 0 0 1-3-3zm2 2v13a1 1 0 0 0 1 1h9V8a3 3 0 0 0-3-3zm2 3h6v2H9zm0 4h6v2H9z',
  'free-for-all': 'M4 3l7 7-1.5 1.5L3 5V3zm16 0v2l-6.5 6.5L12 10l7-7zM8 13l3 3-4 4-2 1-1-1 1-2zm8 0l3 4 1 2-1 1-2-1-4-4z',
  match: 'M7 3h10v3a5 5 0 0 1-4 4.9V14h3v3H8v-3h3v-3.1A5 5 0 0 1 7 6zM4 4h2v2a3 3 0 0 0 1 2.2L5.6 9.6A5 5 0 0 1 4 6zm16 0v2a5 5 0 0 1-1.6 3.6L17 8.2A3 3 0 0 0 18 6V4zM6 19h12v2H6z',
};

/** What the server offers, or null for a single-mode server (or one too old to say). */
export async function loadModes() {
  try {
    const response = await fetch('/modes');
    if (!response.ok) return null;
    const { modes } = await response.json();
    return Array.isArray(modes) && modes.length > 1 ? modes : null;
  } catch {
    return null;
  }
}

/** "5 hours ago", "yesterday", "3 days ago". */
function ago(iso) {
  const minutes = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 60000));
  if (minutes < 2) return 'just now';
  if (minutes < 60) return `${minutes} minutes ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 24) return `${hours} hour${hours === 1 ? '' : 's'} ago`;
  const days = Math.round(hours / 24);
  return days === 1 ? 'yesterday' : `${days} days ago`;
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text != null) node.textContent = text;
  return node;
}

function mark(id) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('class', 'mark');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', MARKS[id]);
  svg.append(path);
  return svg;
}

/** How often the title screen asks the server again (docs/design/modes.md §11.5). */
const REFRESH_MS = 5000;

/** "10 minutes", "1 minute". */
const minutesText = (n) => `${n} minute${n === 1 ? '' : 's'}`;
const clock = (seconds) => `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;

/** The live title screen's timers and its refresh, while it shows. */
let live = null;

/** What the Match tile shows for its entry in /modes (modes.md §11.4, §11.5, §11.14), copy verbatim. */
function matchState(m, left) {
  if (m.open) {
    return { open: true, line: 'Every kill scores. Each commander rises once.', meta: `${minutesText(m.minutes)} · ${m.players} in the lobby` };
  }
  switch (m.phase) {
    case 'lobby':
      return { badge: 'Full', line: 'No more space in this world.', meta: `${minutesText(m.minutes)} · ${m.players} in the lobby` };
    case 'running':
      return { badge: 'Under way', line: 'A match is under way. Join when it ends.', meta: `${m.players} playing · ${clock(left)} left` };
    case 'sudden-death':
      return { badge: 'Under way', line: 'A match is under way. Join when it ends.', meta: `${m.players} playing · sudden death` };
    case 'over':
      return { badge: 'Results', line: 'The results are in.', meta: `The lobby opens in ${left}s` };
    default:
      // No match world on this server: the reason is the one a join would get.
      return { line: `${m.reason ?? 'Matches are off on this server'}.` };
  }
}

/**
 * Shows the title screen. {@code onFreeForAll(name)} goes on to the commander picker;
 * {@code onCampaign(name, save)} joins a campaign, new ({@code save} null) or continued;
 * {@code onMatch(name)} joins the match lobby. While it shows, it asks /modes again every 5 s and
 * the Match tile's clock counts down each second between.
 */
export function showTitle(modes, { onFreeForAll, onCampaign, onMatch }) {
  stopRefresh();
  const byId = Object.fromEntries(modes.map((m) => [m.id, m]));
  let campaignOpen = false;
  /** When the match entry was fetched, so its clock can count down until the next fetch. */
  let matchAt = performance.now();

  /** The name, or null with the reason shown. */
  const name = () => {
    const value = $('title-name').value.trim();
    if (!value) {
      $('title-error').textContent = 'Enter your name first.';
      $('title-name').focus();
      return null;
    }
    $('title-error').textContent = '';
    return value;
  };

  function campaignTile() {
    const c = byId.campaign;
    const tile = el('div', `mode campaign${campaignOpen ? ' open' : ''}${c.open ? '' : ' closed'}`);
    tile.tabIndex = 0;
    tile.setAttribute('role', 'button');
    tile.setAttribute('aria-expanded', String(campaignOpen));
    tile.append(mark('campaign'), el('h2', null, 'Campaign'));
    if (!c.open) {
      tile.append(el('span', 'sub', c.reason));
      return tile;
    }
    tile.append(el('span', 'sub', `${c.title} · ${c.chapters} chapters`));
    const saves = [...(c.saves ?? [])].sort((a, b) => Date.parse(b.savedAt) - Date.parse(a.savedAt));
    if (!campaignOpen) {
      tile.append(el('span', 'sub', 'The story, alone, chapter by chapter.'),
        el('span', 'meta', saves.length ? `Continue · ${saves.length} save${saves.length === 1 ? '' : 's'} on this server` : 'New campaign'));
      // The list is fetched again on opening: a save written as the player left may be newer than the page.
      const open = async () => {
        const fresh = await loadModes();
        if (fresh) fresh.forEach((m) => { byId[m.id] = m; });
        campaignOpen = true;
        render();
      };
      tile.addEventListener('click', open);
      tile.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); open(); } });
      return tile;
    }
    const list = el('ul', 'saves');
    for (const s of saves) {
      const row = el('button', 'save');
      row.type = 'button';
      row.append(el('b', null, s.name), el('span', 'when', ago(s.savedAt)), el('span', 'where', `Chapter ${s.chapter}: ${s.chapterTitle}`));
      row.addEventListener('click', () => {
        const who = name();
        if (who) onCampaign(who, s.name);
      });
      const item = el('li');
      item.append(row);
      list.append(item);
    }
    const actions = el('div', 'campaign-actions');
    const fresh = el('button', 'new', 'New campaign');
    fresh.type = 'button';
    fresh.addEventListener('click', () => {
      const who = name();
      if (who) onCampaign(who, null);
    });
    actions.append(fresh);
    if (saves.length) tile.append(list);
    tile.append(actions);
    return tile;
  }

  function freeForAllTile() {
    const f = byId['free-for-all'];
    const tile = el('button', 'mode ffa');
    tile.type = 'button';
    tile.append(mark('free-for-all'), el('h2', null, 'Free-for-all'), el('span', 'sub', 'Every commander for themselves.'),
      el('span', 'meta', `${f.players} playing`));
    tile.addEventListener('click', () => {
      const who = name();
      if (who) onFreeForAll(who);
    });
    return tile;
  }

  /** The match's clock now: endsIn as fetched, less the whole seconds since. */
  const matchLeft = () => Math.max(0, (byId.match.endsIn ?? 0) - Math.floor((performance.now() - matchAt) / 1000));

  function matchTile() {
    const state = matchState(byId.match, matchLeft());
    // Open, it is a button like Free-for-all; every other state is shown but can't be pressed.
    const tile = el(state.open ? 'button' : 'div', `mode match ${state.open ? 'live' : 'shut'}`);
    if (state.open) {
      tile.type = 'button';
      tile.addEventListener('click', () => {
        const who = name();
        if (who) onMatch(who);
      });
    } else {
      tile.setAttribute('aria-disabled', 'true');
    }
    tile.append(mark('match'));
    if (state.badge) tile.append(el('span', 'soon', state.badge));
    tile.append(el('h2', null, 'Match'), el('span', 'sub', state.line));
    if (state.meta) tile.append(el('span', 'meta', state.meta));
    return tile;
  }

  /** Draws the tiles, keeping an open Campaign tile as it is and the focus on the tile it was on. */
  function render() {
    const box = $('modes');
    const focused = box.contains(document.activeElement) ? document.activeElement.closest('.mode') : null;
    const focusedMode = focused?.dataset.mode;
    const kept = campaignOpen ? box.querySelector('.mode.campaign.open') : null;
    const tiles = [];
    if (byId.campaign) tiles.push(kept ?? campaignTile());
    if (byId['free-for-all']) tiles.push(freeForAllTile());
    if (byId.match && !campaignOpen) tiles.push(matchTile());
    tiles.forEach((tile) => { tile.dataset.mode ??= ['campaign', 'ffa', 'match'].find((c) => tile.classList.contains(c)); });
    if (kept) {
      // Moving the open tile would drop the focus inside it, so it stays put and only the rest are redrawn.
      [...box.children].filter((tile) => tile !== kept).forEach((tile) => tile.remove());
      box.append(...tiles.filter((tile) => tile !== kept));
    } else {
      box.replaceChildren(...tiles);
    }
    if (focusedMode && focused !== kept) {
      const again = tiles.find((tile) => tile.dataset.mode === focusedMode);
      if (again && again.tabIndex >= 0) again.focus();
    }
  }

  /** Asks the server again; an open Campaign tile keeps the saves it was opened with. */
  async function refresh() {
    const fresh = await loadModes();
    if (!fresh || live?.render !== render) return;
    for (const m of fresh) {
      if (!(m.id === 'campaign' && campaignOpen)) byId[m.id] = m;
    }
    matchAt = performance.now();
    render();
  }

  /** Between fetches, only the Match tile's meta changes: its clock counts down. */
  function tick() {
    const meta = $('modes').querySelector('.mode.match .meta');
    if (!meta || !byId.match) return;
    const text = matchState(byId.match, matchLeft()).meta;
    if (text && meta.textContent !== text) meta.textContent = text;
  }

  render();
  live = {
    render,
    refresh,
    timers: [setInterval(refresh, REFRESH_MS), setInterval(tick, 1000)],
  };
  $('join').hidden = true;
  $('title').hidden = false;
  $('title-name').focus();
}

function stopRefresh() {
  if (!live) return;
  live.timers.forEach(clearInterval);
  live = null;
}

/**
 * Shows why a title-screen join didn't take. The name stays, and the tiles are fetched again at
 * once: a match that began since the last fetch now shows as under way (modes.md §11.5).
 */
export function titleError(text) {
  $('title-error').textContent = text;
  live?.refresh();
}

/** Hides the title screen and stops its refresh. */
export function hideTitle() {
  stopRefresh();
  $('title').hidden = true;
}
