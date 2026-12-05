import {
  game, unitNear, isMine, myNecromancer, playsNecromancer, renderPos, isWalkable, toLayout, layoutRect,
  mySummons, isElite,
} from './state.js';
import { TILE } from './render.js';
import * as cmd from './commands.js';
import { summonHotkey, showCameraHint, notice } from './hud.js';

const PAN_SPEED = 900;     // screen pixels per second
const MIN_ZOOM = 0.55;
const MAX_ZOOM = 2.2;
const FOLLOW_INSET = 0.25; // the camera follows once the necromancer is this close to an edge
const WALK_KEYS = { w: [0, -1], a: [-1, 0], s: [0, 1], d: [1, 0] };

/** A part of the necromancer's kit the campaign hasn't taught yet (state.you.locked). */
const unlearned = (id) => (game.you?.locked ?? []).includes(id);
const TAP_SLOP = 10;       // screen pixels a finger may wander and still count as a tap
const HOLD_MS = 350;       // press this long without moving to box-select instead of pan
const DOUBLE_TAP_MS = 300;
const STICK_DEAD_ZONE = 14;
const STICK_REACH = 32;    // the knob stops this far from where the thumb landed
const WALK_ZONE_TOP = 52;  // the floating stick's half starts under the top strip (mockup hud-src walk-zone)

export function createInput(canvas, minimap, renderer) {
  const held = new Set();
  let panning = null;
  let minimapDragging = false;
  let walkTarget = null;   // the tile the necromancer was last steered to, while WASD is held
  let gatheredTo = null;   // the necromancer's tile the legion was last called to, while G is held
  let stick = [0, 0];      // the thumb stick's direction, as WASD would give it

  /** Where a pointer event is on the page: the glass point, turned with the page on an upright phone. */
  function at(e) {
    return toLayout(e.clientX, e.clientY);
  }

  function updatePointer(e) {
    const p = game.pointer;
    const { x: sx, y: sy } = at(e);
    p.sx = sx;
    p.sy = sy;
    p.inside = e.target === canvas;
    const { x, y, zoom } = game.camera;
    p.tx = Math.floor((sx / zoom + x) / TILE);
    p.ty = Math.floor((sy / zoom + y) / TILE);
  }

  function clampCamera() {
    if (!game.map) return;
    const cam = game.camera;
    const { width, height } = renderer.viewport();
    const worldW = game.map.width * TILE;
    const worldH = game.map.height * TILE;
    const viewW = width / cam.zoom;
    const viewH = height / cam.zoom;
    const margin = TILE * 3;
    cam.x = viewW >= worldW + margin * 2 ? (worldW - viewW) / 2 : Math.min(Math.max(cam.x, -margin), worldW - viewW + margin);
    cam.y = viewH >= worldH + margin * 2 ? (worldH - viewH) / 2 : Math.min(Math.max(cam.y, -margin), worldH - viewH + margin);
  }

  function centerOn(tx, ty) {
    const { width, height } = renderer.viewport();
    game.camera.x = (tx + 0.5) * TILE - width / 2 / game.camera.zoom;
    game.camera.y = (ty + 0.5) * TILE - height / 2 / game.camera.zoom;
    clampCamera();
  }

  function setFollow(follow) {
    game.camera.follow = follow;
  }

  function centerOnNecromancer() {
    const necromancer = myNecromancer();
    if (necromancer) centerOn(necromancer.x, necromancer.y);
    setFollow(true);
  }

  /** Nudges the camera just enough to keep the necromancer inside the central box. */
  function follow(now) {
    const necromancer = myNecromancer();
    if (!necromancer) return;
    const cam = game.camera;
    const { width, height } = renderer.viewport();
    const p = renderPos(necromancer, now);
    const sx = ((p.x + 0.5) * TILE - cam.x) * cam.zoom;
    const sy = ((p.y + 0.5) * TILE - cam.y) * cam.zoom;
    const insetX = width * FOLLOW_INSET;
    const insetY = height * FOLLOW_INSET;
    let dx = 0;
    let dy = 0;
    if (sx < insetX) dx = sx - insetX;
    else if (sx > width - insetX) dx = sx - (width - insetX);
    if (sy < insetY) dy = sy - insetY;
    else if (sy > height - insetY) dy = sy - (height - insetY);
    if (dx || dy) {
      cam.x += dx / cam.zoom;
      cam.y += dy / cam.zoom;
      clampCamera();
    }
  }

  // ---------------------------------------------------------------- walking

  function walkDirection() {
    let [dx, dy] = stick;
    for (const [key, [kx, ky]] of Object.entries(WALK_KEYS)) {
      if (held.has(key)) {
        dx += kx;
        dy += ky;
      }
    }
    // The stick and WASD together still make one step per axis.
    return [Math.sign(dx), Math.sign(dy)];
  }

  /** Whether one step of (dx, dy) from (x, y) is legal, diagonals included, as the server sees it. */
  function canStep(x, y, dx, dy) {
    if (!isWalkable(x + dx, y + dy)) return false;
    return !(dx && dy) || (isWalkable(x + dx, y) && isWalkable(x, y + dy));
  }

  /** Steers the necromancer one or two tiles along the held direction, sliding along walls. */
  function walk() {
    const [dx, dy] = walkDirection();
    const necromancer = myNecromancer();
    if (!dx && !dy) {
      if (walkTarget && necromancer) cmd.halt();
      walkTarget = null;
      return;
    }
    if (!necromancer) return;
    setFollow(true);
    const { x, y } = necromancer;
    const steps = [[dx, dy], [dx, 0], [0, dy]].filter(([sx, sy]) => sx || sy);
    const step = steps.find(([sx, sy]) => canStep(x, y, sx, sy));
    if (!step) return;
    const [sx, sy] = step;
    const far = canStep(x + sx, y + sy, sx, sy);
    const tx = x + sx * (far ? 2 : 1);
    const ty = y + sy * (far ? 2 : 1);
    if (walkTarget && walkTarget.x === tx && walkTarget.y === ty) return;
    walkTarget = { x: tx, y: ty };
    cmd.walkTo(tx, ty);
  }

  // ---------------------------------------------------------------- mouse

  canvas.addEventListener('mousedown', (e) => {
    updatePointer(e);
    const { tx, ty, sx, sy } = game.pointer;
    if (e.button === 0) {
      if (game.mode === 'attack-move') {
        cmd.moveTo(tx, ty, true);
        if (!e.shiftKey) cmd.setMode(null);
        return;
      }
      if (game.mode === 'raise') {
        if (cmd.raiseAt(tx, ty) && !e.shiftKey) cmd.setMode(null);
        return;
      }
      if (game.mode === 'explode') {
        cmd.explodeAt(tx, ty);
        return;
      }
      if (game.mode === 'explode-drop') {
        cmd.dropAt(tx, ty);
        return;
      }
      if (game.mode === 'explode-target') {
        cmd.markAt(tx, ty, sx, sy);
        return;
      }
      if (game.mode?.startsWith('cast:')) {
        if (cmd.castAt(tx, ty, sx, sy) && !e.shiftKey) cmd.setMode(null);
        return;
      }
      if (game.mode === 'squad' || game.mode === 'same-kind') {
        pickGroup(tx, ty, sx, sy);
        return;
      }
      game.drag = { sx0: sx, sy0: sy, sx1: sx, sy1: sy, additive: e.shiftKey };
    } else if (e.button === 1) {
      e.preventDefault();
      panning = { sx, sy, x: game.camera.x, y: game.camera.y };
      setFollow(false);
    } else if (e.button === 2) {
      if (game.mode?.startsWith('explode')) {
        cmd.explodeBack();
        return;
      }
      if (game.mode) {
        cmd.setMode(null);
        return;
      }
      if (game.selection.size === 0) return;
      const target = unitNear(sx, sy, (u) => !isMine(u));
      if (target) {
        cmd.attack(target);
      } else {
        cmd.moveTo(tx, ty, false);
      }
    }
  });

  window.addEventListener('mousemove', (e) => {
    updatePointer(e);
    if (game.drag) {
      game.drag.sx1 = game.pointer.sx;
      game.drag.sy1 = game.pointer.sy;
    }
    if (panning) {
      game.camera.x = panning.x - (game.pointer.sx - panning.sx) / game.camera.zoom;
      game.camera.y = panning.y - (game.pointer.sy - panning.sy) / game.camera.zoom;
      clampCamera();
    }
  });
  canvas.addEventListener('mouseleave', () => { game.pointer.inside = false; });

  window.addEventListener('mouseup', (e) => {
    if (e.button === 0 && game.drag) finishDrag(performance.now());
    if (e.button === 1) panning = null;
    minimapDragging = false;
  });

  canvas.addEventListener('contextmenu', (e) => e.preventDefault());

  canvas.addEventListener('dblclick', (e) => {
    updatePointer(e);
    selectSameTypeOnScreen(unitNear(game.pointer.sx, game.pointer.sy, isMine));
  });

  /** Your summons whose tile is on screen. */
  function summonsOnScreen() {
    const { width, height } = renderer.viewport();
    const { x, y, zoom } = game.camera;
    return mySummons().filter((u) => {
      const sx = ((u.x + 0.5) * TILE - x) * zoom;
      const sy = ((u.y + 0.5) * TILE - y) * zoom;
      return sx >= 0 && sy >= 0 && sx <= width && sy <= height;
    });
  }

  /**
   * Squad or Same kind, waiting for a summon (controls.md §9.5): picks the group round the one chosen.
   * The summon on the tapped tile, or failing that the nearest one touching it, so a big or walking
   * summon (a Skeleton King) is easy to hit with a thumb.
   */
  function pickGroup(tx, ty, sx, sy) {
    let unit = unitNear(sx, sy, (u) => isMine(u) && u.id !== game.you?.necromancerId);
    if (!unit) {
      unit = mySummons()
        .filter((u) => Math.max(Math.abs(u.x - tx), Math.abs(u.y - ty)) <= 1)
        .sort((a, b) => Math.hypot(a.x - tx, a.y - ty) - Math.hypot(b.x - tx, b.y - ty) || a.id - b.id)[0];
    }
    if (!unit) {
      notice('Tap one of your summons.', true);
      return;
    }
    if (game.mode === 'squad') cmd.selectSquad(unit);
    else cmd.selectSameKind(unit, summonsOnScreen());
    cmd.setMode(null);
  }

  /** A double-click or double-tap: every unmarked summon of that type on screen (controls.md §9.5). */
  function selectSameTypeOnScreen(unit) {
    if (!unit || !isMine(unit)) return;
    if (unit.id === game.you?.necromancerId) return;
    cmd.selectSameKind(unit, summonsOnScreen());
  }

  canvas.addEventListener('wheel', (e) => {
    e.preventDefault();
    const cam = game.camera;
    const before = { x: e.clientX / cam.zoom + cam.x, y: e.clientY / cam.zoom + cam.y };
    cam.zoom = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, cam.zoom * Math.exp(-e.deltaY * 0.0015)));
    cam.x = before.x - e.clientX / cam.zoom;
    cam.y = before.y - e.clientY / cam.zoom;
    clampCamera();
  }, { passive: false });

  function finishDrag(now) {
    const { sx0, sy0, sx1, sy1, additive } = game.drag;
    game.drag = null;
    // A click, shift-click or box is chosen by hand, not as a named group.
    game.selectedAs = null;
    if (!additive) game.selection.clear();

    if (Math.abs(sx1 - sx0) < 5 && Math.abs(sy1 - sy0) < 5) {
      const unit = unitNear(game.pointer.sx, game.pointer.sy, isMine);
      if (unit) {
        if (additive && game.selection.has(unit.id)) game.selection.delete(unit.id);
        else game.selection.add(unit.id);
      }
      return;
    }
    const { x, y, zoom } = game.camera;
    const left = Math.min(sx0, sx1) / zoom + x;
    const right = Math.max(sx0, sx1) / zoom + x;
    const top = Math.min(sy0, sy1) / zoom + y;
    const bottom = Math.max(sy0, sy1) / zoom + y;
    // A box is a group selection: the three marked summons stay out of it (controls.md §9.5).
    for (const unit of game.units.values()) {
      if (!isMine(unit) || isElite(unit)) continue;
      const p = renderPos(unit, now);
      const cx = (p.x + 0.5) * TILE;
      const cy = (p.y + 0.5) * TILE;
      if (cx >= left && cx <= right && cy >= top && cy <= bottom) game.selection.add(unit.id);
    }
  }

  // ---------------------------------------------------------------- touch

  if (window.matchMedia('(pointer: coarse)').matches) document.body.classList.add('touch');

  const fingers = new Map();  // pointerId → latest {x, y}
  let gesture = null;         // what the fingers on the world are doing
  let lastTap = null;

  /** The tile under a screen point. */
  function tileAt(sx, sy) {
    const { x, y, zoom } = game.camera;
    return { tx: Math.floor((sx / zoom + x) / TILE), ty: Math.floor((sy / zoom + y) / TILE) };
  }

  function beginPinch() {
    const [a, b] = [...fingers.values()];
    const mx = (a.x + b.x) / 2;
    const my = (a.y + b.y) / 2;
    const cam = game.camera;
    gesture = {
      kind: 'pinch',
      distance: Math.max(1, Math.hypot(a.x - b.x, a.y - b.y)),
      zoom: cam.zoom,
      worldX: mx / cam.zoom + cam.x,
      worldY: my / cam.zoom + cam.y,
    };
    setFollow(false);
  }

  canvas.addEventListener('pointerdown', (e) => {
    if (e.pointerType !== 'touch') return;
    e.preventDefault();  // no compatibility mouse events: a tap is not also a click
    document.body.classList.add('touch');
    canvas.setPointerCapture(e.pointerId);
    const p = at(e);
    // A press on the left third may become the floating stick (controls.md §9.2, §11.1), but only while
    // no stick is walking or waiting. Until it moves it is kept apart from the world's fingers, so it is
    // never half of a pinch, and a finger on the right two thirds meanwhile pans or taps on its own.
    if (stickFinger === null && stickPress === null && canWalk()
        && p.x < renderer.viewport().width / 3 && p.y > WALK_ZONE_TOP) {
      stickPress = { id: e.pointerId, x: p.x, y: p.y };
      stickPress.timer = setTimeout(holdStickPress, HOLD_MS);
      return;
    }
    fingers.set(e.pointerId, p);
    if (fingers.size === 2) {
      clearTimeout(gesture?.timer);
      game.drag = null;
      beginPinch();
      return;
    }
    if (fingers.size > 2) return;
    gesture = { kind: 'press', x0: p.x, y0: p.y, camX: game.camera.x, camY: game.camera.y };
    gesture.timer = setTimeout(() => {
      if (gesture?.kind !== 'press') return;
      beginHold();
    }, HOLD_MS);
  });

  /** A press held still: box-select from where it landed (§7). */
  function beginHold() {
    gesture.kind = 'hold';
    game.drag = { sx0: gesture.x0, sy0: gesture.y0, sx1: gesture.x0, sy1: gesture.y0, additive: false };
    navigator.vibrate?.(12);
  }

  /**
   * A stick press held still: it was never a walk, so it becomes the world's press and hold, as
   * anywhere else; if other fingers are already busy on the world, it is let go.
   */
  function holdStickPress() {
    const press = stickPress;
    stickPress = null;
    if (fingers.size > 0) return;
    fingers.set(press.id, { x: press.x, y: press.y });
    gesture = { kind: 'press', x0: press.x, y0: press.y, camX: game.camera.x, camY: game.camera.y };
    beginHold();
  }

  canvas.addEventListener('pointermove', (e) => {
    if (e.pointerType !== 'touch') return;
    if (e.pointerId === stickFinger) {
      steer(at(e));
      return;
    }
    if (e.pointerId === stickPress?.id) {
      // Past the tap's slop it walks: only now does the ring show, where the thumb landed.
      const p = at(e);
      if (Math.hypot(p.x - stickPress.x, p.y - stickPress.y) <= TAP_SLOP) return;
      clearTimeout(stickPress.timer);
      stickFinger = stickPress.id;
      showStick(stickPress.x, stickPress.y);
      stickPress = null;
      steer(p);
      return;
    }
    if (!fingers.has(e.pointerId)) return;
    const p = at(e);
    fingers.set(e.pointerId, p);
    if (!gesture) return;
    const cam = game.camera;
    if (gesture.kind === 'pinch' && fingers.size >= 2) {
      const [a, b] = [...fingers.values()];
      const mx = (a.x + b.x) / 2;
      const my = (a.y + b.y) / 2;
      const distance = Math.max(1, Math.hypot(a.x - b.x, a.y - b.y));
      cam.zoom = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, gesture.zoom * (distance / gesture.distance)));
      cam.x = gesture.worldX - mx / cam.zoom;
      cam.y = gesture.worldY - my / cam.zoom;
      clampCamera();
      return;
    }
    const moved = Math.hypot(p.x - gesture.x0, p.y - gesture.y0) > TAP_SLOP;
    if (gesture.kind === 'press' && moved) {
      clearTimeout(gesture.timer);
      gesture.kind = 'pan';
      setFollow(false);
    }
    if (gesture.kind === 'pan') {
      cam.x = gesture.camX - (p.x - gesture.x0) / cam.zoom;
      cam.y = gesture.camY - (p.y - gesture.y0) / cam.zoom;
      clampCamera();
    } else if (gesture.kind === 'hold' && game.drag) {
      game.drag.sx1 = p.x;
      game.drag.sy1 = p.y;
      game.drag.moved ||= moved;
    }
  });

  function endFinger(e) {
    if (e.pointerType !== 'touch') return;
    if (e.pointerId === stickFinger) {
      release();
      return;
    }
    if (e.pointerId === stickPress?.id) {
      // Lifted without walking: a tap, unless the world's fingers are busy with something else.
      const press = stickPress;
      clearTimeout(press.timer);
      stickPress = null;
      if (e.type !== 'pointercancel' && fingers.size === 0) tap(press.x, press.y);
      return;
    }
    if (!fingers.has(e.pointerId)) return;
    const was = gesture;
    fingers.delete(e.pointerId);
    if (fingers.size > 0) {
      // Lifting one finger of a pinch ends it without the other finger turning into a tap.
      gesture = was?.kind === 'pinch' ? { kind: 'done' } : was;
      return;
    }
    gesture = null;
    if (!was) return;
    clearTimeout(was.timer);
    if (e.type === 'pointercancel') {
      game.drag = null;
      return;
    }
    if (was.kind === 'hold') {
      const dragged = game.drag?.moved;
      if (dragged) {
        // A box that came back to a point picks the unit there, so give finishDrag this finger's tile.
        const p = at(e);
        Object.assign(game.pointer, { sx: p.x, sy: p.y }, tileAt(p.x, p.y));
        finishDrag(performance.now());
      } else {
        game.drag = null;
        const unit = unitNear(was.x0, was.y0, isMine);
        if (unit) {
          game.selectedAs = null;
          if (game.selection.has(unit.id)) game.selection.delete(unit.id);
          else game.selection.add(unit.id);
        }
      }
    } else if (was.kind === 'press') {
      tap(was.x0, was.y0);
    }
  }
  canvas.addEventListener('pointerup', endFinger);
  canvas.addEventListener('pointercancel', endFinger);

  /** A tap on the world: act in a targeting mode, select one of yours, or order the selection. */
  function tap(sx, sy) {
    const { tx, ty } = tileAt(sx, sy);
    const now = performance.now();
    // Aim assist (controls.md §10): with nothing selected only your own can be picked; else the nearest of any.
    const unit = unitNear(sx, sy, game.selection.size ? () => true : isMine);
    const double = lastTap && now - lastTap.at < DOUBLE_TAP_MS && unit && lastTap.unitId === unit.id;
    lastTap = { at: now, unitId: unit?.id ?? null };

    if (game.mode === 'attack-move') {
      cmd.moveTo(tx, ty, true);
      cmd.setMode(null);
      return;
    }
    if (game.mode === 'raise') {
      if (cmd.raiseAt(tx, ty)) cmd.setMode(null);
      return;
    }
    if (game.mode === 'explode') {
      cmd.explodeAt(tx, ty);
      return;
    }
    if (game.mode === 'explode-drop') {
      cmd.dropAt(tx, ty);
      return;
    }
    if (game.mode === 'explode-target') {
      cmd.markAt(tx, ty, sx, sy);
      return;
    }
    if (game.mode?.startsWith('cast:')) {
      if (cmd.castAt(tx, ty, sx, sy)) cmd.setMode(null);
      return;
    }
    if (game.mode === 'squad' || game.mode === 'same-kind') {
      pickGroup(tx, ty, sx, sy);
      return;
    }
    if (unit && isMine(unit)) {
      if (double) {
        selectSameTypeOnScreen(unit);
      } else {
        game.selectedAs = null;
        game.selection.clear();
        game.selection.add(unit.id);
      }
      return;
    }
    if (game.selection.size === 0) return;
    if (unit) cmd.attack(unit);
    else cmd.moveTo(tx, ty, false);
  }

  // The floating stick walks the necromancer the way WASD does (§9.2): it appears under a thumb that
  // lands on the left third, its knob follows up to 32 px, and it goes on release.
  const stickEl = document.getElementById('stick');
  const knob = document.getElementById('stick-knob');
  let stickFinger = null;  // the finger walking the necromancer
  let stickPress = null;   // {id, x, y, timer}: a left-third press that walks once it moves past TAP_SLOP
  let stickAt = null;

  /** The stick walks only while actually playing: not paused, in a lobby, out, or on the results. */
  function canWalk() {
    const body = document.body.classList;
    return !!game.map && !game.paused && !['lobby', 'out', 'over', 'results'].some((c) => body.contains(c));
  }

  /** Lets go of the stick and any press that might have become it. */
  function stopWalking() {
    if (stickPress) clearTimeout(stickPress.timer);
    stickPress = null;
    if (stickFinger !== null) release();
  }

  function showStick(x, y) {
    stickAt = { x, y };
    stickEl.style.left = `${x}px`;
    stickEl.style.top = `${y}px`;
    knob.style.transform = '';
    stickEl.classList.add('on');
  }

  function hideStick() {
    stickEl.classList.remove('on');
    knob.style.transform = '';
  }

  function steer(p) {
    let dx = p.x - stickAt.x;
    let dy = p.y - stickAt.y;
    const length = Math.hypot(dx, dy);
    if (length > STICK_REACH) {
      dx *= STICK_REACH / length;
      dy *= STICK_REACH / length;
    }
    knob.style.transform = `translate(${dx}px, ${dy}px)`;
    if (length < STICK_DEAD_ZONE) {
      stick = [0, 0];
      return;
    }
    // Eight directions: the nearest 45-degree sector.
    const sector = Math.round(Math.atan2(dy, dx) / (Math.PI / 4));
    const angle = sector * (Math.PI / 4);
    stick = [Math.round(Math.cos(angle)), Math.round(Math.sin(angle))];
  }

  function release() {
    stickFinger = null;
    stick = [0, 0];
    hideStick();
  }

  // A thumb lost to another app or tab must not leave the necromancer walking.
  window.addEventListener('blur', stopWalking);
  document.addEventListener('visibilitychange', () => { if (document.hidden) stopWalking(); });

  // On touch the hint is the way out of a mode, or from Corpse Explosion's picker. With a corpse in hand
  // it is only text: the skull and Detonate sit in the corpse dock (corpse-explosion.md §6.3).
  document.getElementById('mode-hint').addEventListener('click', () => {
    if (game.mode === 'explode-drop' || game.mode === 'explode-target') return;
    if (game.mode?.startsWith('explode')) cmd.explodeBack();
    else cmd.setMode(null);
  });
  document.getElementById('camera-hint').addEventListener('click', centerOnNecromancer);

  // ---------------------------------------------------------------- minimap

  function minimapJump(e) {
    const rect = layoutRect(minimap);
    const p = at(e);
    const tx = ((p.x - rect.left) / rect.width) * game.map.width;
    const ty = ((p.y - rect.top) / rect.height) * game.map.height;
    centerOn(tx - 0.5, ty - 0.5);
    setFollow(false);
  }
  minimap.addEventListener('mousedown', (e) => {
    if (!game.map) return;
    if (e.button === 2 && game.selection.size) {
      const rect = layoutRect(minimap);
      const p = at(e);
      cmd.moveTo(
        Math.floor(((p.x - rect.left) / rect.width) * game.map.width),
        Math.floor(((p.y - rect.top) / rect.height) * game.map.height),
        false,
      );
      return;
    }
    minimapDragging = true;
    minimapJump(e);
  });
  minimap.addEventListener('mousemove', (e) => { if (minimapDragging) minimapJump(e); });
  minimap.addEventListener('contextmenu', (e) => e.preventDefault());

  // ---------------------------------------------------------------- keyboard

  window.addEventListener('keydown', (e) => {
    if (e.target instanceof HTMLInputElement || !game.map || document.body.classList.contains('reading')) return;
    // The picker is open over the field ("Rise as another"): its keys are its own.
    if (!document.getElementById('join').hidden) return;
    if (e.ctrlKey || e.altKey || e.metaKey) return;
    const key = e.key.toLowerCase();
    if (key === 'p' && !e.repeat) {
      cmd.togglePause();
      return;
    }
    if (game.paused) return;
    if (key.startsWith('arrow') || Object.hasOwn(WALK_KEYS, key)) {
      held.add(key);
      e.preventDefault();
      return;
    }
    if (e.repeat) return;
    if (key === 'g') {
      const necromancer = myNecromancer();
      if (!cmd.gather(true) || !necromancer) return;
      held.add(key);
      gatheredTo = `${necromancer.x},${necromancer.y}`;
      return;
    }

    const summonType = summonHotkey(key);
    if (summonType) {
      cmd.summon(summonType);
      return;
    }
    switch (key) {
      case 'c': cmd.beginAttackMove(); break;
      // The necromancer's raise, explode and fuse keys are a commander's three abilities, so the hand never moves.
      // A part the campaign hasn't taught yet has no button, so its key does nothing either.
      case 'r': if (!playsNecromancer()) cmd.useAbility('BASIC'); else if (!unlearned('raise')) cmd.beginRaise(); break;
      case 'x': if (!playsNecromancer()) cmd.useAbility('SIGNATURE'); else if (!unlearned('explode')) cmd.beginExplode(); break;
      case 'f': if (!playsNecromancer()) cmd.useAbility('UTILITY'); else if (!unlearned('fuse')) cmd.fuse(); break;
      case 'b': if (playsNecromancer() && !unlearned('explode')) cmd.beginCollect(); break;
      // Bone Armor (elements.md §6): a shield on the necromancer, no target. Hidden, and silent, until taught.
      case 'v': if (playsNecromancer() && !unlearned('bone-armor')) cmd.useAbilityById('bone-armor'); break;
      // The Slow Curse (pickups-records-curse.md §6): aimed at a tile, the radius square under the cursor.
      case 'z': if (playsNecromancer() && !unlearned('slow-curse')) cmd.useAbilityById('slow-curse'); break;
      case 'enter': if (game.mode === 'explode-target') cmd.detonate(); break;
      case 'm': cmd.mend(); break;
      case 't': cmd.layTrap(); break;
      case 'h': cmd.stop(); break;
      case 'delete': cmd.dismiss(); break;
      case 'q': cmd.selectLegion(); break;
      case 'e': cmd.selectNecromancer(); break;
      case ' ': e.preventDefault(); centerOnNecromancer(); break;
      case 'escape':
        if (game.mode?.startsWith('explode')) cmd.explodeBack();
        else if (game.mode) cmd.setMode(null);
        else cmd.clearSelection();
        break;
      default: break;
    }
  });
  window.addEventListener('keyup', (e) => held.delete(e.key.toLowerCase()));
  window.addEventListener('blur', () => held.clear());

  /** While G is held, calls the legion again each time the necromancer reaches a new tile. */
  function gather() {
    const necromancer = myNecromancer();
    if (!held.has('g') || !necromancer) return;
    const tile = `${necromancer.x},${necromancer.y}`;
    if (tile === gatheredTo) return;
    gatheredTo = tile;
    cmd.gather(false);
  }

  /**
   * Called every frame: walks the necromancer for held WASD, gathers the legion for held G, pans
   * for held arrows, and otherwise keeps the necromancer in view while the camera is following.
   */
  function update(dt, now) {
    if (game.paused) {
      // Orders held through a pause would all land at once on resume, so drop them.
      held.clear();
      stopWalking();
      walkTarget = null;
      gatheredTo = null;
      return;
    }
    if (!canWalk()) stopWalking();
    if (game.map) {
      walk();
      gather();
    }

    let dx = 0;
    let dy = 0;
    if (held.has('arrowleft')) dx -= 1;
    if (held.has('arrowright')) dx += 1;
    if (held.has('arrowup')) dy -= 1;
    if (held.has('arrowdown')) dy += 1;
    if (dx || dy) {
      const scale = (PAN_SPEED * dt) / Math.hypot(dx, dy) / game.camera.zoom;
      game.camera.x += dx * scale;
      game.camera.y += dy * scale;
      clampCamera();
      setFollow(false);
    } else if (game.camera.follow) {
      follow(now);
    }
    showCameraHint(!game.camera.follow && !!myNecromancer());
  }

  return { update, centerOn, centerOnNecromancer, clampCamera };
}
