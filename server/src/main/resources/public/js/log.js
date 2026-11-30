// What this browser saw, sent to the host's client.log (docs/design/logging.md §3, §4, §6).
// Entries wait in an outbox and go every 10 s, and on pagehide by beacon; an error goes at once with
// the last 50 entries around it. Logging never throws into the game and never shows the player anything.

import { game, inApp } from './state.js';

const RING = 200;
const OUTBOX = 200;
const PER_POST = 50;
const CONTEXT = 50;
const MAX_BYTES = 16 * 1024;
const MAX_DATA = 500;
const SEND_EVERY_MS = 10_000;
/** The server answers these by dropping the post, so sending it again would only be dropped again. */
const DROPPED = new Set([400, 413, 429]);
/** An error sends at once at most this often; any more wait for the timer. */
const PROBLEM_EVERY_MS = 5_000;
/** The same error again within this long is not recorded again (one per frame would fill the ring). */
const REPEAT_MS = 10_000;
const SLOW_FRAME_MS = 250;
const SLOW_REPORT_MS = 60_000;

const ring = [];
let outbox = [];
let sending = false;
let started = false;
let lastProblemAt = -Infinity;
let lastError = { key: null, at: -Infinity };

/** This page's id in client.log: 12 of [a-z0-9]. */
const session = (() => {
  const letters = 'abcdefghijklmnopqrstuvwxyz0123456789';
  try {
    return Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => letters[b % 36]).join('');
  } catch {
    return Array.from({ length: 12 }, () => letters[Math.floor(Math.random() * 36)]).join('');
  }
})();

/** Never lets a logging failure reach the game. */
function quietly(fn) {
  return (...args) => {
    try {
      return fn(...args);
    } catch {
      return undefined;
    }
  };
}

function cut(text, max) {
  const s = String(text ?? '');
  return s.length > max ? s.slice(0, max) : s;
}

/** The data as sent: kept as it is when small, else its JSON cut to 500 characters. */
function fit(data) {
  if (data === undefined) return undefined;
  const json = JSON.stringify(data);
  return json === undefined || json.length <= MAX_DATA ? data : json.slice(0, MAX_DATA);
}

function add(level, event, data) {
  const entry = { t: Date.now(), level, event, ...(data === undefined ? {} : { data: fit(data) }) };
  ring.push(entry);
  if (ring.length > RING) ring.splice(0, ring.length - RING);
  outbox.push(entry);
  if (outbox.length > OUTBOX) outbox.splice(0, outbox.length - OUTBOX);
  return entry;
}

/** The body for as many of {@code entries} as fit in 16 KB (at most 50), and how many that is. */
function pack(entries) {
  let count = Math.min(entries.length, PER_POST);
  while (count > 0) {
    const name = game.name ? { name: game.name } : {};
    const body = JSON.stringify({ session, ...name, entries: entries.slice(0, count) });
    if (new Blob([body]).size <= MAX_BYTES) return { body, count };
    count = Math.floor(count / 2);
  }
  return { body: null, count: 0 };
}

/** Posts {@code entries}; resolves to the entries that should be tried again. */
async function post(entries) {
  const { body, count } = pack(entries);
  // An entry too large to send alone even after its data was cut can't go; it is dropped.
  if (!body) return entries.slice(1);
  try {
    const response = await fetch('/log', {
      method: 'POST', body, keepalive: true, headers: { 'Content-Type': 'application/json' },
    });
    if (response.ok || DROPPED.has(response.status)) return entries.slice(count);
  } catch {
    // Unreachable: kept for the next try.
  }
  return entries;
}

const flush = quietly(async () => {
  if (sending || !outbox.length) return;
  sending = true;
  const taken = outbox;
  outbox = [];
  try {
    const left = await post(taken);
    // Entries recorded while this was on its way go after the ones kept, and the oldest go first.
    outbox = [...left, ...outbox].slice(-OUTBOX);
  } catch {
    outbox = [...taken, ...outbox].slice(-OUTBOX);
  } finally {
    sending = false;
  }
});

/** Records {@code event} with its data, sent with the next batch. */
export const record = quietly((event, data) => {
  add('info', event, data);
});

/** Records {@code event} as an error and sends it at once with the entries before it as context. */
export const problem = quietly((event, data) => {
  add('error', event, data);
  const now = performance.now();
  if (now - lastProblemAt < PROBLEM_EVERY_MS) return;
  lastProblemAt = now;
  // The last 50, this error last. Those still waiting in the outbox go with it; the rest are already
  // in client.log and come again as context.
  const context = ring.slice(-CONTEXT);
  const waiting = new Set(outbox.filter((e) => context.includes(e)));
  outbox = outbox.filter((e) => !waiting.has(e));
  post(context).then(quietly((left) => {
    outbox = [...left.filter((e) => waiting.has(e)), ...outbox].slice(-OUTBOX);
  }), () => {});
});

/** An uncaught error or rejection, unless it repeats the last one within ten seconds. */
const failed = quietly((data) => {
  const key = `${data.message}|${data.source ?? ''}|${data.line ?? ''}`;
  const now = performance.now();
  if (key === lastError.key && now - lastError.at < REPEAT_MS) return;
  lastError = { key, at: now };
  problem('error', data);
});

/** Counts frames over 250 ms, ignoring time the page spent hidden, and reports them once a minute. */
function watchFrames() {
  let last = null;
  let slow = 0;
  let worst = 0;
  document.addEventListener('visibilitychange', () => { last = null; });
  const frame = quietly((now) => {
    if (last !== null && !document.hidden) {
      const took = now - last;
      if (took > SLOW_FRAME_MS) {
        slow += 1;
        worst = Math.max(worst, took);
      }
    }
    last = now;
  });
  const loop = (now) => {
    frame(now);
    requestAnimationFrame(loop);
  };
  requestAnimationFrame(loop);
  setInterval(quietly(() => {
    if (slow) record('slow-frames', { count: slow, worst: Math.round(worst) });
    slow = 0;
    worst = 0;
  }), SLOW_REPORT_MS);
}

/** Starts logging: the page-load entry, the error hooks, the send timer and the beacon on pagehide. */
export const startLogging = quietly(() => {
  if (started) return;
  started = true;
  record('page-load', {
    agent: navigator.userAgent,
    viewport: `${window.innerWidth}x${window.innerHeight}`,
    dpr: window.devicePixelRatio,
    touch: navigator.maxTouchPoints > 0 || 'ontouchstart' in window ? 'yes' : 'no',
    via: inApp ? 'app' : 'browser',
  });
  window.addEventListener('error', (e) => failed({
    message: cut(e.message, MAX_DATA),
    source: cut(e.filename, 200),
    line: e.lineno,
    column: e.colno,
    stack: cut(e.error?.stack, MAX_DATA),
  }));
  window.addEventListener('unhandledrejection', (e) => {
    const reason = e.reason;
    failed({
      message: cut(reason?.message ?? reason, MAX_DATA),
      stack: cut(reason?.stack, MAX_DATA),
    });
  });
  window.addEventListener('pagehide', quietly(() => {
    if (!outbox.length || !navigator.sendBeacon) return;
    const { body, count } = pack(outbox);
    // text/plain, so the beacon needs no preflight anywhere; the server reads the body as JSON.
    if (body && navigator.sendBeacon('/log', new Blob([body], { type: 'text/plain' }))) outbox = outbox.slice(count);
  }));
  setInterval(flush, SEND_EVERY_MS);
  watchFrames();
});
