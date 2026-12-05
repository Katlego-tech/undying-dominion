import {
  game, TERRAIN, colorOf, renderPos, isMine, myNecromancer, levelledLabel, label, terrainAt, viewport as pageSize,
  kitOf, aimedAbility, canTarget, blastOf, isElite, unitNear, TILE,
} from './state.js';
import {
  roleOf, familyOf, FAMILY_COLORS, statusName,
} from './kits.js';

export { TILE };

const TAU = Math.PI * 2;
const BONE = '#e8e2d0';
const SOUL = '#5eead4';
const VOID = '#0b0a0e';
const VIOLET = '#a78bfa';

/**
 * The element colours, from style.css's tokens (elements.md §7): read once, with the token values as the
 * fallback where the stylesheet isn't there (a test page). Holy is drawn white, never gold.
 */
const ELEMENT_COLORS = (() => {
  const css = typeof document !== 'undefined' ? getComputedStyle(document.documentElement) : null;
  const token = (name, fallback) => css?.getPropertyValue(name).trim() || fallback;
  return {
    FIRE: token('--el-fire', '#f87171'),
    ICE: token('--el-ice', '#9cc8ff'),
    LIGHTNING: token('--el-lightning', '#e6deff'),
    WIND: token('--el-wind', '#b4f0c4'),
    PHYSICAL: token('--el-physical', '#9d978a'),
    HOLY: token('--el-holy', '#f4f1ea'),
  };
})();
const INTANGIBLE = '#e8e2d0';

/** A unit type's element, PHYSICAL when the server sends none. */
function elementOf(type) {
  return game.unitTypes?.[type]?.element ?? 'PHYSICAL';
}

/** #rrggbb as rgba() at this alpha. */
function rgba(hex, alpha) {
  const n = parseInt(hex.slice(1), 16);
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

/** The types some summon places in its stead (the Skeleton Mage's four), drawn as mages; cached per welcome. */
let variantsFor = null;
let variantTypes = new Set();
function isVariant(type) {
  if (variantsFor !== game.unitTypes) {
    variantsFor = game.unitTypes;
    variantTypes = new Set(Object.values(game.unitTypes ?? {}).flatMap((t) => t.variants ?? []));
  }
  return variantTypes.has(type);
}

const MINIMAP_COLORS = {
  [TERRAIN.GROUND]: [30, 27, 36],
  [TERRAIN.RUINS]: [78, 72, 88],
  [TERRAIN.SWAMP]: [30, 52, 42],
  [TERRAIN.ABYSS]: [8, 4, 14],
  [TERRAIN.FOREST]: [18, 40, 26],
};

/** A repeatable 0..1 value per tile, so the terrain looks hand-scattered but never changes. */
function hash(x, y, salt) {
  let n = Math.imul(x, 374761393) + Math.imul(y, 668265263) + Math.imul(salt, 982451653);
  n = Math.imul(n ^ (n >>> 13), 1274126177);
  return ((n ^ (n >>> 16)) >>> 0) / 4294967295;
}

function darken(hex, amount) {
  const n = parseInt(hex.slice(1), 16);
  const r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
  const k = 1 - amount;
  return `rgb(${Math.round(r * k + 11 * amount)}, ${Math.round(g * k + 10 * amount)}, ${Math.round(b * k + 14 * amount)})`;
}

export function createRenderer(canvas, minimap) {
  const ctx = canvas.getContext('2d');
  const mctx = minimap.getContext('2d');
  let dpr = 1;
  let vw = 0;
  let vh = 0;
  let terrainCanvas = null;
  let fogCanvas = null;
  let fogCtx = null;
  let fogImage = null;
  let fogDrawn = -1;
  let minimapBase = null;
  let minimapDrawnAt = 0;

  function resize() {
    dpr = Math.min(window.devicePixelRatio || 1, 2);
    ({ width: vw, height: vh } = pageSize());
    canvas.width = Math.round(vw * dpr);
    canvas.height = Math.round(vh * dpr);
  }

  function viewport() {
    return { width: vw, height: vh };
  }

  // ---------------------------------------------------------------- terrain, baked once

  function buildTerrain() {
    fogDrawn = -1;
    const { width, height } = game.map;
    terrainCanvas = document.createElement('canvas');
    terrainCanvas.width = width * TILE;
    terrainCanvas.height = height * TILE;
    const t = terrainCanvas.getContext('2d');

    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) paintTile(t, x, y, terrainAt(x, y));
    }
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) paintEdges(t, x, y, terrainAt(x, y));
    }

    t.strokeStyle = 'rgba(255, 255, 255, 0.022)';
    t.lineWidth = 1;
    t.beginPath();
    for (let x = 0; x <= width; x++) { t.moveTo(x * TILE + 0.5, 0); t.lineTo(x * TILE + 0.5, height * TILE); }
    for (let y = 0; y <= height; y++) { t.moveTo(0, y * TILE + 0.5); t.lineTo(width * TILE, y * TILE + 0.5); }
    t.stroke();

    fogCanvas = document.createElement('canvas');
    fogCanvas.width = width;
    fogCanvas.height = height;
    fogCtx = fogCanvas.getContext('2d');
    fogImage = fogCtx.createImageData(width, height);
    fogDrawn = -1;

    minimapBase = mctx.createImageData(width, height);
    for (let i = 0; i < width * height; i++) {
      const [r, g, b] = MINIMAP_COLORS[game.map.terrain[i]];
      minimapBase.data.set([r, g, b, 255], i * 4);
    }
  }

  function paintTile(t, x, y, kind) {
    const px = x * TILE;
    const py = y * TILE;
    const r = (salt) => hash(x, y, salt);

    if (kind === TERRAIN.GROUND) {
      t.fillStyle = '#16141b';
      t.fillRect(px, py, TILE, TILE);
      t.fillStyle = `rgba(255, 255, 255, ${0.012 + r(1) * 0.025})`;
      t.fillRect(px, py, TILE, TILE);
      for (let i = 0; i < 4; i++) {
        if (r(10 + i) > 0.5) {
          t.fillStyle = `rgba(232, 226, 208, ${0.03 + r(20 + i) * 0.05})`;
          t.fillRect(px + r(30 + i) * (TILE - 2), py + r(40 + i) * (TILE - 2), 1 + (r(50 + i) > 0.7), 1);
        }
      }
      if (r(60) > 0.84) {
        t.strokeStyle = 'rgba(80, 78, 52, 0.55)';
        t.lineWidth = 1;
        const gx = px + 6 + r(61) * (TILE - 12);
        const gy = py + 8 + r(62) * (TILE - 12);
        t.beginPath();
        t.moveTo(gx, gy); t.lineTo(gx - 2, gy - 5);
        t.moveTo(gx + 1, gy); t.lineTo(gx + 2, gy - 6);
        t.moveTo(gx + 3, gy); t.lineTo(gx + 5, gy - 4);
        t.stroke();
      }
      if (r(70) > 0.975) {
        t.strokeStyle = 'rgba(232, 226, 208, 0.22)';
        t.lineWidth = 1.5;
        const bx = px + 6 + r(71) * (TILE - 12);
        const by = py + 6 + r(72) * (TILE - 12);
        t.beginPath();
        t.moveTo(bx, by); t.lineTo(bx + 6, by + 3);
        t.stroke();
      }
    } else if (kind === TERRAIN.RUINS) {
      t.fillStyle = '#25212b';
      t.fillRect(px, py, TILE, TILE);
      t.fillStyle = r(1) > 0.5 ? '#3a3542' : '#36313e';
      t.fillRect(px + 1, py + 1, TILE - 2, TILE - 2);
      t.fillStyle = '#4a4452';
      t.fillRect(px + 1, py + 1, TILE - 2, 2);
      t.fillRect(px + 1, py + 1, 2, TILE - 2);
      t.fillStyle = '#1c1a21';
      t.fillRect(px + 1, py + TILE - 3, TILE - 2, 2);
      t.fillRect(px + TILE - 3, py + 1, 2, TILE - 2);
      t.strokeStyle = 'rgba(0, 0, 0, 0.28)';
      t.lineWidth = 1;
      t.beginPath();
      t.moveTo(px + 3, py + TILE / 2 + (r(2) - 0.5) * 6);
      t.lineTo(px + TILE - 3, py + TILE / 2 + (r(3) - 0.5) * 6);
      if (r(4) > 0.5) {
        const cx = px + 6 + r(5) * (TILE - 12);
        t.moveTo(cx, py + 4);
        t.lineTo(cx + (r(6) - 0.5) * 8, py + TILE / 2);
      }
      t.stroke();
    } else if (kind === TERRAIN.SWAMP) {
      t.fillStyle = '#121c17';
      t.fillRect(px, py, TILE, TILE);
      t.fillStyle = `rgba(70, 120, 90, ${0.08 + r(1) * 0.07})`;
      t.fillRect(px, py, TILE, TILE);
      t.strokeStyle = 'rgba(150, 200, 165, 0.12)';
      t.lineWidth = 1;
      t.beginPath();
      t.ellipse(px + 6 + r(2) * (TILE - 12), py + 6 + r(3) * (TILE - 12), 4 + r(4) * 4, 1.5 + r(5) * 1.5, 0, 0, TAU);
      t.stroke();
      if (r(6) > 0.72) {
        t.strokeStyle = 'rgba(96, 112, 60, 0.7)';
        const rx = px + 5 + r(7) * (TILE - 10);
        const ry = py + TILE - 5;
        t.beginPath();
        t.moveTo(rx, ry); t.lineTo(rx - 1, ry - 9);
        t.moveTo(rx + 3, ry); t.lineTo(rx + 4, ry - 7);
        t.stroke();
      }
    } else if (kind === TERRAIN.FOREST) {
      t.fillStyle = '#0f1f15';
      t.fillRect(px, py, TILE, TILE);
      const crowns = [[0.3, 0.35, 0.34], [0.7, 0.45, 0.3], [0.45, 0.75, 0.28]];
      for (const [i, [cx, cy, cr]] of crowns.entries()) {
        if (i === 2 && r(5) > 0.6) continue;
        t.fillStyle = r(10 + i) > 0.5 ? '#1d4429' : '#18391f';
        t.beginPath();
        t.arc(px + (cx + (r(20 + i) - 0.5) * 0.15) * TILE, py + cy * TILE, cr * TILE, 0, TAU);
        t.fill();
        t.fillStyle = 'rgba(120, 180, 110, 0.12)';
        t.beginPath();
        t.arc(px + (cx - 0.06) * TILE, py + (cy - 0.06) * TILE, cr * TILE * 0.45, 0, TAU);
        t.fill();
      }
    } else {
      t.fillStyle = '#030205';
      t.fillRect(px, py, TILE, TILE);
      if (r(1) > 0.6) {
        t.fillStyle = `rgba(167, 139, 250, ${0.2 + r(2) * 0.3})`;
        t.fillRect(px + r(3) * TILE, py + r(4) * TILE, 1, 1);
      }
    }
  }

  // Soft edges between terrain kinds: violet light rising from the abyss, shadows cast by ruins.
  function paintEdges(t, x, y, kind) {
    const px = x * TILE;
    const py = y * TILE;
    if (kind === TERRAIN.ABYSS) {
      const sides = [[0, -1], [1, 0], [0, 1], [-1, 0]];
      for (const [dx, dy] of sides) {
        if (terrainAt(x + dx, y + dy) === TERRAIN.ABYSS) continue;
        if (x + dx < 0 || y + dy < 0 || x + dx >= game.map.width || y + dy >= game.map.height) continue;
        const depth = TILE * 0.7;
        const x0 = dx === 1 ? px + TILE : px;
        const y0 = dy === 1 ? py + TILE : py;
        const g = t.createLinearGradient(x0, y0, x0 - dx * depth, y0 - dy * depth);
        g.addColorStop(0, 'rgba(124, 58, 237, 0.42)');
        g.addColorStop(1, 'rgba(124, 58, 237, 0)');
        t.fillStyle = g;
        t.fillRect(px, py, TILE, TILE);
      }
    } else if (kind === TERRAIN.RUINS && terrainAt(x, y + 1) !== TERRAIN.RUINS && y + 1 < game.map.height) {
      const g = t.createLinearGradient(0, py + TILE, 0, py + TILE + TILE * 0.4);
      g.addColorStop(0, 'rgba(0, 0, 0, 0.45)');
      g.addColorStop(1, 'rgba(0, 0, 0, 0)');
      t.fillStyle = g;
      t.fillRect(px, py + TILE, TILE, TILE * 0.4);
    }
  }

  function refreshFog() {
    if (fogDrawn === game.fogVersion) return;
    const data = fogImage.data;
    const n = game.map.width * game.map.height;
    for (let i = 0; i < n; i++) {
      const alpha = game.visible[i] ? 0 : game.explored[i] ? 155 : 250;
      const o = i * 4;
      data[o] = 6; data[o + 1] = 5; data[o + 2] = 10; data[o + 3] = alpha;
    }
    fogCtx.putImageData(fogImage, 0, 0);
    fogDrawn = game.fogVersion;
  }

  // ---------------------------------------------------------------- unit glyphs

  function skull(x, y, s, eyes = VOID) {
    ctx.fillStyle = BONE;
    ctx.beginPath();
    ctx.arc(x, y - s * 0.15, s, Math.PI * 0.85, Math.PI * 2.15);
    ctx.lineTo(x + s * 0.5, y + s * 0.8);
    ctx.lineTo(x - s * 0.5, y + s * 0.8);
    ctx.closePath();
    ctx.fill();
    ctx.fillStyle = eyes;
    ctx.beginPath();
    ctx.ellipse(x - s * 0.38, y - s * 0.05, s * 0.25, s * 0.3, 0, 0, TAU);
    ctx.ellipse(x + s * 0.38, y - s * 0.05, s * 0.25, s * 0.3, 0, 0, TAU);
    ctx.fill();
    ctx.fillStyle = VOID;
    ctx.beginPath();
    ctx.moveTo(x, y + s * 0.25);
    ctx.lineTo(x - s * 0.1, y + s * 0.45);
    ctx.lineTo(x + s * 0.1, y + s * 0.45);
    ctx.fill();
  }

  function line(x1, y1, x2, y2, color, width) {
    ctx.strokeStyle = color;
    ctx.lineWidth = width;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.moveTo(x1, y1);
    ctx.lineTo(x2, y2);
    ctx.stroke();
  }

  const GLYPHS = {
    NECROMANCER(x, y, r, color) {
      ctx.fillStyle = darken(color, 0.35);
      ctx.beginPath();
      ctx.moveTo(x - r * 0.05, y - r * 0.9);
      ctx.quadraticCurveTo(x + r * 0.55, y - r * 0.55, x + r * 0.6, y + r * 0.8);
      ctx.lineTo(x - r * 0.7, y + r * 0.8);
      ctx.quadraticCurveTo(x - r * 0.6, y - r * 0.5, x - r * 0.05, y - r * 0.9);
      ctx.fill();
      ctx.fillStyle = VOID;
      ctx.beginPath();
      ctx.ellipse(x - r * 0.05, y - r * 0.18, r * 0.3, r * 0.36, 0, 0, TAU);
      ctx.fill();
      ctx.fillStyle = SOUL;
      ctx.shadowColor = SOUL;
      ctx.shadowBlur = 6;
      ctx.beginPath();
      ctx.arc(x - r * 0.16, y - r * 0.2, r * 0.07, 0, TAU);
      ctx.arc(x + r * 0.06, y - r * 0.2, r * 0.07, 0, TAU);
      ctx.fill();
      line(x + r * 0.78, y - r * 0.85, x + r * 0.78, y + r * 0.85, '#8b7355', r * 0.11);
      ctx.beginPath();
      ctx.arc(x + r * 0.78, y - r * 0.92, r * 0.17, 0, TAU);
      ctx.fill();
      ctx.shadowBlur = 0;
    },
    SKELETON_WARRIOR(x, y, r) {
      line(x - r * 0.5, y + r * 0.6, x + r * 0.62, y - r * 0.62, '#cbd5e1', r * 0.13);
      line(x - r * 0.42, y + r * 0.22, x - r * 0.1, y + r * 0.54, '#94a3b8', r * 0.11);
      skull(x - r * 0.12, y + r * 0.05, r * 0.42);
    },
    SKELETON_ARCHER(x, y, r) {
      ctx.strokeStyle = '#b08d57';
      ctx.lineWidth = r * 0.12;
      ctx.beginPath();
      ctx.arc(x - r * 0.05, y, r * 0.66, -1.15, 1.15);
      ctx.stroke();
      const ax = x - r * 0.05 + Math.cos(1.15) * r * 0.66;
      const ay = Math.sin(1.15) * r * 0.66;
      line(ax, y - ay, ax, y + ay, 'rgba(232, 226, 208, 0.7)', 1);
      skull(x - r * 0.18, y + r * 0.02, r * 0.38);
    },
    LICH(x, y, r) {
      const g = ctx.createRadialGradient(x, y, r * 0.1, x, y, r * 0.9);
      g.addColorStop(0, '#ddd6fe');
      g.addColorStop(1, '#6d28d9');
      ctx.fillStyle = g;
      ctx.shadowColor = '#a78bfa';
      ctx.shadowBlur = 10;
      ctx.beginPath();
      ctx.moveTo(x, y - r * 0.92);
      ctx.lineTo(x + r * 0.58, y);
      ctx.lineTo(x, y + r * 0.82);
      ctx.lineTo(x - r * 0.58, y);
      ctx.closePath();
      ctx.fill();
      ctx.shadowBlur = 0;
      skull(x, y + r * 0.05, r * 0.3, SOUL);
    },
    GRAVE_WARDEN(x, y, r) {
      line(x + r * 0.6, y - r * 0.7, x - r * 0.1, y + r * 0.45, '#8b7355', r * 0.12);
      ctx.fillStyle = '#9ca3af';
      ctx.beginPath();
      ctx.moveTo(x - r * 0.1, y + r * 0.3);
      ctx.lineTo(x + r * 0.08, y + r * 0.5);
      ctx.lineTo(x - r * 0.25, y + r * 0.85);
      ctx.lineTo(x - r * 0.42, y + r * 0.66);
      ctx.closePath();
      ctx.fill();
      skull(x - r * 0.2, y - r * 0.12, r * 0.36);
    },
    SKELETON_KING(x, y, r) {
      skull(x, y + r * 0.12, r * 0.5);
      ctx.fillStyle = '#fbbf24';
      ctx.shadowColor = '#fbbf24';
      ctx.shadowBlur = 8;
      ctx.beginPath();
      ctx.moveTo(x - r * 0.5, y - r * 0.38);
      ctx.lineTo(x - r * 0.55, y - r * 0.85);
      ctx.lineTo(x - r * 0.25, y - r * 0.6);
      ctx.lineTo(x, y - r * 0.95);
      ctx.lineTo(x + r * 0.25, y - r * 0.6);
      ctx.lineTo(x + r * 0.55, y - r * 0.85);
      ctx.lineTo(x + r * 0.5, y - r * 0.38);
      ctx.closePath();
      ctx.fill();
      ctx.shadowBlur = 0;
    },
    WOLF(x, y, r) {
      ctx.fillStyle = '#8b7d6b';
      ctx.beginPath();
      ctx.moveTo(x - r * 0.5, y - r * 0.75);
      ctx.lineTo(x - r * 0.22, y - r * 0.36);
      ctx.lineTo(x + r * 0.04, y - r * 0.82);
      ctx.lineTo(x + r * 0.2, y - r * 0.3);
      ctx.lineTo(x + r * 0.82, y + r * 0.06);
      ctx.lineTo(x + r * 0.22, y + r * 0.46);
      ctx.lineTo(x - r * 0.56, y + r * 0.42);
      ctx.lineTo(x - r * 0.62, y - r * 0.12);
      ctx.closePath();
      ctx.fill();
      ctx.fillStyle = '#fca5a5';
      ctx.beginPath();
      ctx.arc(x + r * 0.1, y - r * 0.06, r * 0.08, 0, TAU);
      ctx.fill();
    },
    KNIGHT(x, y, r) {
      ctx.fillStyle = '#94a3b8';
      ctx.strokeStyle = '#e2e8f0';
      ctx.lineWidth = r * 0.08;
      ctx.beginPath();
      ctx.moveTo(x - r * 0.55, y - r * 0.6);
      ctx.lineTo(x + r * 0.55, y - r * 0.6);
      ctx.quadraticCurveTo(x + r * 0.58, y + r * 0.3, x, y + r * 0.82);
      ctx.quadraticCurveTo(x - r * 0.58, y + r * 0.3, x - r * 0.55, y - r * 0.6);
      ctx.fill();
      ctx.stroke();
      line(x, y - r * 0.45, x, y + r * 0.5, '#7f1d1d', r * 0.14);
      line(x - r * 0.35, y - r * 0.1, x + r * 0.35, y - r * 0.1, '#7f1d1d', r * 0.14);
    },
  };

  // Creatures from a campaign have no picture of their own; they are drawn by what they look like.
  const LOOKS = {
    BEAST: GLYPHS.WOLF,
    HUMANOID: GLYPHS.KNIGHT,
    UNDEAD: GLYPHS.SKELETON_WARRIOR,
    GOBLIN(x, y, r) {
      ctx.fillStyle = '#65a30d';
      ctx.beginPath();
      ctx.moveTo(x - r * 0.85, y - r * 0.45);
      ctx.lineTo(x - r * 0.35, y - r * 0.2);
      ctx.lineTo(x - r * 0.3, y + r * 0.55);
      ctx.quadraticCurveTo(x, y + r * 0.85, x + r * 0.3, y + r * 0.55);
      ctx.lineTo(x + r * 0.35, y - r * 0.2);
      ctx.lineTo(x + r * 0.85, y - r * 0.45);
      ctx.lineTo(x + r * 0.3, y - r * 0.7);
      ctx.lineTo(x - r * 0.3, y - r * 0.7);
      ctx.closePath();
      ctx.fill();
      ctx.fillStyle = '#fde047';
      ctx.beginPath();
      ctx.arc(x - r * 0.15, y - r * 0.15, r * 0.09, 0, TAU);
      ctx.arc(x + r * 0.15, y - r * 0.15, r * 0.09, 0, TAU);
      ctx.fill();
    },
    PLANT(x, y, r) {
      line(x, y + r * 0.85, x, y - r * 0.1, '#7c5a3a', r * 0.22);
      ctx.fillStyle = '#4d7c0f';
      ctx.beginPath();
      ctx.arc(x, y - r * 0.35, r * 0.55, 0, TAU);
      ctx.fill();
      ctx.strokeStyle = '#a3e635';
      ctx.lineWidth = r * 0.08;
      ctx.beginPath();
      ctx.moveTo(x + r * 0.3, y - r * 0.2);
      ctx.quadraticCurveTo(x + r * 0.95, y - r * 0.1, x + r * 0.8, y + r * 0.6);
      ctx.moveTo(x - r * 0.3, y - r * 0.2);
      ctx.quadraticCurveTo(x - r * 0.95, y - r * 0.1, x - r * 0.8, y + r * 0.6);
      ctx.stroke();
    },
    BEASTMAN(x, y, r) {
      ctx.fillStyle = '#b45309';
      ctx.beginPath();
      ctx.moveTo(x - r * 0.5, y - r * 0.85);
      ctx.lineTo(x - r * 0.25, y - r * 0.45);
      ctx.lineTo(x + r * 0.25, y - r * 0.45);
      ctx.lineTo(x + r * 0.5, y - r * 0.85);
      ctx.lineTo(x + r * 0.55, y + r * 0.2);
      ctx.lineTo(x, y + r * 0.85);
      ctx.lineTo(x - r * 0.55, y + r * 0.2);
      ctx.closePath();
      ctx.fill();
      ctx.fillStyle = '#fef3c7';
      ctx.beginPath();
      ctx.ellipse(x - r * 0.2, y - r * 0.05, r * 0.1, r * 0.06, 0, 0, TAU);
      ctx.ellipse(x + r * 0.2, y - r * 0.05, r * 0.1, r * 0.06, 0, 0, TAU);
      ctx.fill();
    },
    DEMON(x, y, r) {
      ctx.fillStyle = '#881337';
      ctx.shadowColor = '#f43f5e';
      ctx.shadowBlur = 10;
      ctx.beginPath();
      ctx.moveTo(x - r * 0.7, y - r * 0.9);
      ctx.quadraticCurveTo(x - r * 0.45, y - r * 0.35, x - r * 0.15, y - r * 0.5);
      ctx.lineTo(x + r * 0.15, y - r * 0.5);
      ctx.quadraticCurveTo(x + r * 0.45, y - r * 0.35, x + r * 0.7, y - r * 0.9);
      ctx.quadraticCurveTo(x + r * 0.75, y + r * 0.2, x, y + r * 0.85);
      ctx.quadraticCurveTo(x - r * 0.75, y + r * 0.2, x - r * 0.7, y - r * 0.9);
      ctx.fill();
      ctx.shadowBlur = 0;
      ctx.fillStyle = '#fda4af';
      ctx.beginPath();
      ctx.arc(x - r * 0.2, y - r * 0.05, r * 0.09, 0, TAU);
      ctx.arc(x + r * 0.2, y - r * 0.05, r * 0.09, 0, TAU);
      ctx.fill();
    },
  };

  // Role marks as canvas paths, from the same SVG data the picker draws.
  const ROLE_MARKS = new Map();
  function roleMark(role) {
    if (!ROLE_MARKS.has(role)) ROLE_MARKS.set(role, new Path2D(roleOf(role).mark));
    return ROLE_MARKS.get(role);
  }

  function glyphFor(type) {
    return GLYPHS[type] ?? LOOKS[game.unitTypes[type]?.look] ?? GLYPHS.SKELETON_WARRIOR;
  }

  function unitRadius(type) {
    if (game.unitTypes[type]?.boss) return TILE * 0.52;
    if (type === 'SKELETON_KING') return TILE * 0.47;
    if (type === 'NECROMANCER') return TILE * 0.42;
    return TILE * 0.36;
  }

  function drawUnit(unit, now) {
    const p = renderPos(unit, now);
    const cx = (p.x + 0.5) * TILE;
    const cy = (p.y + 0.5) * TILE;
    // Your own necromancer stands out from the legion (controls.md §11.3): bigger, bone, on a violet ring.
    const me = unit.id === game.you?.necromancerId;
    const r = unitRadius(unit.type) * (me ? 1.4 : 1);
    const color = colorOf(unit.owner);
    const selected = game.selection.has(unit.id);
    const stealthed = unit.statuses?.some((s) => s.id === 'stealthed');
    if (stealthed) ctx.globalAlpha = 0.5;

    ctx.fillStyle = 'rgba(0, 0, 0, 0.42)';
    ctx.beginPath();
    ctx.ellipse(cx, cy + r * 0.8, r * 0.9, r * 0.3, 0, 0, TAU);
    ctx.fill();
    if (me) {
      const alpha = ctx.globalAlpha;
      ctx.globalAlpha = alpha * 0.85;
      ctx.strokeStyle = VIOLET;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.ellipse(cx, cy + r * 0.55, r * 1.5, r * 0.65, 0, 0, TAU);
      ctx.stroke();
      ctx.globalAlpha = alpha;
    }

    if (selected) {
      ctx.strokeStyle = SOUL;
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.ellipse(cx, cy + r * 0.55, r * 1.15, r * 0.5, 0, 0, TAU);
      ctx.stroke();
    }
    if (unit.raised) {
      ctx.fillStyle = 'rgba(94, 234, 212, 0.13)';
      ctx.beginPath();
      ctx.arc(cx, cy, r * 1.3, 0, TAU);
      ctx.fill();
      // Its last thirty seconds: a ring that drains as the time runs out.
      const lastSeconds = unit.expiresIn != null ? (unit.expiresIn * game.tickMs) / 1000 : Infinity;
      if (lastSeconds < 30) {
        ctx.strokeStyle = 'rgba(94, 234, 212, 0.75)';
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.arc(cx, cy, r * 1.3, -Math.PI / 2, -Math.PI / 2 + TAU * (lastSeconds / 30));
        ctx.stroke();
      }
    }

    ctx.fillStyle = me ? BONE : darken(color, 0.78);
    ctx.strokeStyle = color;
    ctx.lineWidth = me ? 2.5 : isMine(unit) ? 2 : 1.5;
    ctx.beginPath();
    ctx.arc(cx, cy, r, 0, TAU);
    ctx.fill();
    ctx.stroke();

    const mage = isVariant(unit.type) && elementOf(unit.type) !== 'PHYSICAL' ? elementOf(unit.type) : null;
    if (mage) drawMage(cx, cy, r, mage);
    else glyphFor(unit.type)(cx, cy, r * 0.82, color);

    if (game.unitTypes[unit.type]?.boss) {
      ctx.strokeStyle = '#fbbf24';
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.arc(cx, cy, r + 3, 0, TAU);
      ctx.stroke();
      ctx.font = '600 9px Inter, system-ui, sans-serif';
      const name = levelledLabel(unit.type);
      const w = ctx.measureText(name).width;
      ctx.fillStyle = 'rgba(14, 12, 18, 0.8)';
      ctx.fillRect(cx - w / 2 - 3, cy - r - 22, w + 6, 12);
      ctx.fillStyle = '#fbbf24';
      ctx.fillText(name, cx - w / 2, cy - r - 13);
    }

    if (unit.modeEndsIn != null) {
      const total = unit.order === 'MEND' ? game.rules.mendTicks : game.rules.trapSetTicks;
      const remaining = unit.modeEndsIn - (now - game.lastStateAt) / game.tickMs;
      const done = Math.min(1, Math.max(0, 1 - remaining / total));
      ctx.strokeStyle = unit.order === 'MEND' ? '#4ade80' : '#fbbf24';
      ctx.lineWidth = 2.5;
      ctx.beginPath();
      ctx.arc(cx, cy, r + 4, -Math.PI / 2, -Math.PI / 2 + TAU * done);
      ctx.stroke();
    }

    ctx.globalAlpha = 1;
    if (stealthed) {
      ctx.save();
      ctx.strokeStyle = 'rgba(232, 226, 208, 0.7)';
      ctx.setLineDash([3, 3]);
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.arc(cx, cy, r + 3, 0, TAU);
      ctx.stroke();
      ctx.restore();
    }

    const maxHp = game.unitTypes[unit.type]?.maxHp ?? unit.hp;
    const y0 = cy - r - 7;
    // A shielded unit always shows its health bar, so the shield line has something to lie on.
    if (unit.hp < maxHp || selected || unit.shield > 0) {
      const ratio = unit.hp / maxHp;
      const w = r * 2;
      const x0 = cx - r;
      ctx.fillStyle = 'rgba(0, 0, 0, 0.65)';
      ctx.fillRect(x0 - 1, y0 - 1, w + 2, 5);
      ctx.fillStyle = ratio > 0.6 ? '#4ade80' : ratio > 0.3 ? '#fbbf24' : '#f87171';
      ctx.fillRect(x0, y0, w * ratio, 3);
    }
    if (unit.shield > 0) drawShield(cx, r, y0, unit.shield / maxHp);
    const kit = kitOf(unit);
    if (kit) drawRoleMark(kit, cx, y0 - (unit.shield > 0 ? 16 : 13), color);
    if (isMine(unit) && isElite(unit)) drawEliteMark(cx, y0 - (unit.shield > 0 ? 10 : 7));
    drawPips(unit, cx, cy - r - 1);
  }

  /**
   * A Skeleton Mage (mockups/elements-mages.png): a skull and a staff whose orb glows in its element's
   * colour; round the owner's disc a thin ring of that colour; at its foot a badge with the element's
   * mark, so the four tell apart by shape as well as colour.
   */
  function drawMage(x, y, r, element) {
    const color = ELEMENT_COLORS[element];
    line(x + r * 0.38, y + r * 0.72, x + r * 0.5, y - r * 0.42, '#cbd5e1', r * 0.11);
    ctx.save();
    ctx.fillStyle = color;
    ctx.shadowColor = color;
    ctx.shadowBlur = 7;
    ctx.beginPath();
    ctx.arc(x + r * 0.52, y - r * 0.58, r * 0.2, 0, TAU);
    ctx.fill();
    ctx.restore();
    skull(x - r * 0.14, y + r * 0.1, r * 0.42);
    ctx.strokeStyle = rgba(color, 0.95);
    ctx.lineWidth = 1.6;
    ctx.beginPath();
    ctx.arc(x, y, r + 2.4, 0, TAU);
    ctx.stroke();
    const bx = x + r * 0.8;
    const by = y + r * 0.78;
    ctx.fillStyle = 'rgba(9, 8, 12, 0.92)';
    ctx.strokeStyle = color;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.arc(bx, by, 4.8, 0, TAU);
    ctx.fill();
    ctx.stroke();
    elementMark(element, bx, by, 2.7, color);
  }

  /** An element's small mark centred on (x, y), about 2s across: flame, snowflake, bolt or gust. */
  function elementMark(element, x, y, s, color) {
    ctx.save();
    ctx.fillStyle = color;
    ctx.strokeStyle = color;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    ctx.beginPath();
    if (element === 'FIRE') {
      ctx.moveTo(x, y - s);
      ctx.bezierCurveTo(x + s * 0.9, y - s * 0.1, x + s * 0.8, y + s * 0.9, x, y + s * 0.9);
      ctx.bezierCurveTo(x - s * 0.8, y + s * 0.9, x - s * 0.9, y + s * 0.1, x - s * 0.25, y - s * 0.3);
      ctx.quadraticCurveTo(x - s * 0.1, y + s * 0.1, x + s * 0.05, y + s * 0.05);
      ctx.quadraticCurveTo(x + s * 0.15, y - s * 0.5, x, y - s);
      ctx.fill();
    } else if (element === 'ICE') {
      ctx.lineWidth = s * 0.32;
      for (let i = 0; i < 3; i++) {
        const a = (i / 3) * Math.PI + Math.PI / 2;
        ctx.moveTo(x + Math.cos(a) * s, y + Math.sin(a) * s);
        ctx.lineTo(x - Math.cos(a) * s, y - Math.sin(a) * s);
      }
      ctx.stroke();
    } else if (element === 'LIGHTNING') {
      ctx.moveTo(x + s * 0.3, y - s);
      ctx.lineTo(x - s * 0.55, y + s * 0.12);
      ctx.lineTo(x - s * 0.02, y + s * 0.12);
      ctx.lineTo(x - s * 0.3, y + s);
      ctx.lineTo(x + s * 0.55, y - s * 0.15);
      ctx.lineTo(x + s * 0.02, y - s * 0.15);
      ctx.closePath();
      ctx.fill();
    } else if (element === 'WIND') {
      ctx.lineWidth = s * 0.3;
      ctx.moveTo(x - s, y - s * 0.35);
      ctx.lineTo(x + s * 0.35, y - s * 0.35);
      ctx.arc(x + s * 0.35, y - s * 0.7, s * 0.35, Math.PI / 2, -Math.PI / 2 - 0.6, true);
      ctx.moveTo(x - s, y + s * 0.3);
      ctx.lineTo(x + s * 0.55, y + s * 0.3);
      ctx.arc(x + s * 0.55, y + s * 0.62, s * 0.32, -Math.PI / 2, Math.PI / 2 + 0.6);
      ctx.stroke();
    }
    ctx.restore();
  }

  /** One of the legion's three strongest (controls.md §9.5): a small violet diamond above it. */
  function drawEliteMark(cx, y) {
    ctx.fillStyle = '#c4b5fd';
    ctx.strokeStyle = 'rgba(14, 12, 18, 0.8)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(cx, y - 4);
    ctx.lineTo(cx + 4, y);
    ctx.lineTo(cx, y + 4);
    ctx.lineTo(cx - 4, y);
    ctx.closePath();
    ctx.fill();
    ctx.stroke();
  }

  /** A pale line, lightly glowing, over the health bar's top edge: its length the shield's share of max hp. */
  function drawShield(cx, r, y0, share) {
    ctx.fillStyle = 'rgba(0, 0, 0, 0.65)';
    ctx.fillRect(cx - r - 1, y0 - 5, r * 2 + 2, 4);
    ctx.fillStyle = '#e0f2fe';
    ctx.shadowColor = '#bae6fd';
    ctx.shadowBlur = 6;
    ctx.fillRect(cx - r, y0 - 4, r * 2 * Math.min(1, share), 2);
    ctx.shadowBlur = 0;
  }

  /** A commander's role mark above its health bar, on a dark disc, in its owner's colour. */
  function drawRoleMark(kit, cx, top, color) {
    const s = 11 / 24;
    ctx.save();
    ctx.fillStyle = 'rgba(9, 8, 12, 0.85)';
    ctx.beginPath();
    ctx.arc(cx, top + 5.5, 8, 0, TAU);
    ctx.fill();
    ctx.translate(cx - 5.5, top);
    ctx.scale(s, s);
    ctx.fillStyle = color;
    ctx.fill(roleMark(kit.role), 'evenodd');
    ctx.restore();
  }

  /**
   * One pip per status under the health bar, at most five, coloured by family. Stealth is the dashed ring
   * instead; INTANGIBLE is a hollow bone ring, on every unit (elements.md §6).
   */
  function drawPips(unit, cx, y) {
    // INTANGIBLE first, so the cut to five pips never hides it (elements.md: it shows on every unit).
    const pips = (unit.statuses ?? []).filter((s) => s.id !== 'stealthed')
      .sort((p, q) => (q.id === 'intangible') - (p.id === 'intangible')).slice(0, 5);
    pips.forEach((s, i) => {
      const px = cx - ((pips.length - 1) * 6) / 2 + i * 6;
      ctx.fillStyle = 'rgba(0, 0, 0, 0.8)';
      ctx.beginPath();
      ctx.arc(px, y, 3, 0, TAU);
      ctx.fill();
      const family = familyOf(s.id.toUpperCase());
      if (family === 'intangible') {
        ctx.strokeStyle = INTANGIBLE;
        ctx.lineWidth = 1.2;
        ctx.beginPath();
        ctx.arc(px, y, 2.1, 0, TAU);
        ctx.stroke();
        return;
      }
      ctx.fillStyle = FAMILY_COLORS[family];
      ctx.beginPath();
      ctx.arc(px, y, 2, 0, TAU);
      ctx.fill();
    });
  }

  /**
   * A corpse fades as newer ones pile up after it, so the oldest are ghosts by the time the world's cap
   * crumbles them. {@code newestId} is the newest corpse's id. One the necromancer can raise right now
   * wears a green ring; in a corpse mode, those in reach pulse in the mode's colour.
   */
  function drawCorpse(corpse, now, newestId, inReach, raisable, color) {
    const cx = (corpse.x + 0.5) * TILE;
    const cy = (corpse.y + 0.5) * TILE;
    const age = Math.min(1, (newestId - corpse.id) / (game.rules.maxCorpses ?? 400));
    ctx.globalAlpha = 0.85 - 0.6 * age;
    if (inReach) {
      const pulse = 0.5 + 0.5 * Math.sin(now / 220);
      ctx.fillStyle = `rgba(${color}, ${0.12 + pulse * 0.18})`;
      ctx.beginPath();
      ctx.arc(cx, cy, TILE * 0.45, 0, TAU);
      ctx.fill();
    }
    if (raisable) {
      ctx.globalAlpha = 1;
      ctx.strokeStyle = 'rgba(74, 222, 128, 0.85)';
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.arc(cx, cy, TILE * 0.42, 0, TAU);
      ctx.stroke();
      ctx.globalAlpha = 0.85 - 0.6 * age;
    }
    line(cx - 7, cy - 4, cx + 7, cy + 5, BONE, 2.5);
    line(cx - 7, cy + 5, cx + 7, cy - 4, BONE, 2.5);
    ctx.fillStyle = BONE;
    ctx.beginPath();
    ctx.arc(cx + 1, cy - 7, 3.5, 0, TAU);
    ctx.fill();
    ctx.globalAlpha = 1;
  }

  function withinRaiseRange(corpse, necromancer) {
    return Math.max(Math.abs(corpse.x - necromancer.x), Math.abs(corpse.y - necromancer.y)) <= game.rules.raiseRange;
  }

  /** Whether the necromancer could raise this corpse right now: a raisable kind, in reach, and paid for. */
  function canRaise(corpse, necromancer) {
    const cost = game.unitTypes[corpse.type]?.raiseCost ?? -1;
    return !!necromancer && cost >= 0 && (game.you?.soul ?? 0) >= cost && withinRaiseRange(corpse, necromancer);
  }

  function drawCorpseLabel(corpse, text = `${label(corpse.type)} · ${game.unitTypes[corpse.type].raiseCost}`, color = '#4ade80') {
    tag(corpse.x, corpse.y, text, color);
  }

  /** A small dark tag over a tile, in a colour: corpse costs, blasts, the damage a target would take. */
  function tag(tx, ty, text, color, edge = false) {
    ctx.font = '600 9px Inter, system-ui, sans-serif';
    const w = ctx.measureText(text).width + 8;
    const x = (tx + 0.5) * TILE - w / 2;
    const y = ty * TILE - 12;
    ctx.fillStyle = 'rgba(14, 12, 18, 0.88)';
    ctx.beginPath();
    ctx.roundRect(x, y, w, 12, 3);
    ctx.fill();
    if (edge) {
      ctx.strokeStyle = color;
      ctx.lineWidth = 1;
      ctx.stroke();
    }
    ctx.fillStyle = color;
    ctx.fillText(text, x + 4, y + 9);
  }

  const EMBER = '251, 146, 60';

  /** Corpse Explosion's target step: the reach, who can be hit, who's marked, and what each takes. */
  function drawExplodeTarget(necromancer, now) {
    const hand = game.explodeHand;
    if (!hand) return;
    const from = hand.from ?? renderPos(necromancer, now);
    const reach = game.rules.explodeTargetRange ?? 10;
    ctx.strokeStyle = `rgba(${EMBER}, 0.55)`;
    ctx.setLineDash([6, 6]);
    ctx.lineWidth = 1.5;
    ctx.strokeRect((from.x - reach) * TILE, (from.y - reach) * TILE, (reach * 2 + 1) * TILE, (reach * 2 + 1) * TILE);
    ctx.setLineDash([]);
    ctx.fillStyle = `rgba(${EMBER}, 0.035)`;
    ctx.fillRect((from.x - reach) * TILE, (from.y - reach) * TILE, (reach * 2 + 1) * TILE, (reach * 2 + 1) * TILE);
    const type = hand.stored != null ? game.you?.ossuary?.[hand.stored]?.type : hand.type;
    const blast = type ? blastOf(type) : 0;
    const marks = hand.marks;
    // The unit a click would take (controls.md §10), its ring drawn bright before the click.
    const caught = hoverCaught((u) => !isMine(u), now);
    for (const u of game.units.values()) {
      if (isMine(u) || Math.max(Math.abs(u.x - from.x), Math.abs(u.y - from.y)) > reach) continue;
      const p = renderPos(u, now);
      const cx = (p.x + 0.5) * TILE, cy = (p.y + 0.5) * TILE + TILE * 0.2;
      const marked = marks.indexOf(u.id);
      const hovered = u === caught;
      ctx.strokeStyle = `rgba(${EMBER}, ${marked >= 0 || hovered ? 0.95 : 0.4})`;
      ctx.lineWidth = marked >= 0 || hovered ? 2 : 1.2;
      ctx.setLineDash(marked >= 0 || hovered ? [] : [3, 3]);
      ctx.beginPath();
      ctx.ellipse(cx, cy, TILE * 0.46, TILE * 0.2, 0, 0, TAU);
      ctx.stroke();
      ctx.setLineDash([]);
      if (marked >= 0) {
        ctx.fillStyle = `rgb(${EMBER})`;
        ctx.beginPath();
        ctx.arc(cx + TILE * 0.42, cy - TILE * 0.62, 7, 0, TAU);
        ctx.fill();
        ctx.fillStyle = '#1c0a02';
        ctx.font = '700 10px Inter, system-ui, sans-serif';
        ctx.fillText(String(marked + 1), cx + TILE * 0.42 - 3, cy - TILE * 0.62 + 3.5);
      }
      if (marked >= 0 || hovered) {
        const count = Math.max(1, marks.length + (marked >= 0 ? 0 : 1));
        tag(p.x, p.y - 0.6, `−${Math.floor(blast / count)}`, `rgb(${EMBER})`, true);
      }
    }
  }

  /**
   * Burst with a stored corpse: where it can be dropped (state.you.throwRange: raise range, or Corpse
   * Throw's once learned), and the blast around the tile under the pointer.
   */
  function drawExplodeDrop(necromancer, now) {
    drawRaiseRange(necromancer, now, EMBER, game.you?.throwRange ?? game.rules.raiseRange);
    const { tx, ty, inside } = game.pointer;
    if (!inside) return;
    const r = game.rules.explodeRadius ?? 2;
    ctx.fillStyle = `rgba(${EMBER}, 0.14)`;
    ctx.strokeStyle = `rgba(${EMBER}, 0.85)`;
    ctx.lineWidth = 1.5;
    ctx.fillRect((tx - r) * TILE, (ty - r) * TILE, (r * 2 + 1) * TILE, (r * 2 + 1) * TILE);
    ctx.strokeRect((tx - r) * TILE, (ty - r) * TILE, (r * 2 + 1) * TILE, (r * 2 + 1) * TILE);
  }

  function drawTrap(trap) {
    const cx = (trap.x + 0.5) * TILE;
    const cy = (trap.y + 0.5) * TILE;
    const mine = trap.owner === game.playerId;
    ctx.fillStyle = mine ? 'rgba(232, 226, 208, 0.75)' : 'rgba(248, 113, 113, 0.85)';
    for (let i = -1; i <= 1; i++) {
      ctx.beginPath();
      ctx.moveTo(cx + i * 6 - 3, cy + 6);
      ctx.lineTo(cx + i * 6, cy - 5 + Math.abs(i) * 3);
      ctx.lineTo(cx + i * 6 + 3, cy + 6);
      ctx.fill();
    }
  }

  // ---------------------------------------------------------------- effects

  function drawEffects(now) {
    game.effects = game.effects.filter((e) => now - e.t0 < e.duration);
    for (const e of game.effects) {
      const k = (now - e.t0) / e.duration;
      if (k < 0) continue;   // one that lands when a strike arrives
      const x = (e.x + 0.5) * TILE;
      const y = (e.y + 0.5) * TILE;
      switch (e.kind) {
        case 'attack': drawAttack(e, k); break;
        case 'splash': drawSplash(e, k); break;
        case 'immune': drawImmuneTag(e, k); break;
        case 'death':
          for (let i = 0; i < 7; i++) {
            const a = (i / 7) * TAU + e.x;
            const d = 4 + k * 16;
            ctx.fillStyle = `rgba(232, 226, 208, ${1 - k})`;
            ctx.fillRect(x + Math.cos(a) * d - 1.5, y + Math.sin(a) * d - 1.5 + k * 6, 3, 3);
          }
          break;
        case 'rise':
          ctx.strokeStyle = `rgba(94, 234, 212, ${1 - k})`;
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.ellipse(x, y + 6, 6 + k * 14, (6 + k * 14) * 0.4, 0, 0, TAU);
          ctx.stroke();
          for (let i = 0; i < 5; i++) {
            ctx.fillStyle = `rgba(94, 234, 212, ${(1 - k) * 0.9})`;
            ctx.fillRect(x - 8 + i * 4, y - k * 22 - (i % 2) * 6, 2, 4);
          }
          break;
        case 'fuse':
          ctx.strokeStyle = `rgba(251, 191, 36, ${1 - k})`;
          ctx.lineWidth = 3;
          ctx.beginPath();
          ctx.arc(x, y, 10 + k * 60, 0, TAU);
          ctx.stroke();
          break;
        case 'level':
          ctx.strokeStyle = `rgba(251, 191, 36, ${1 - k})`;
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.arc(x, y, 14 + k * 30, 0, TAU);
          ctx.stroke();
          break;
        case 'mend':
          ctx.fillStyle = `rgba(74, 222, 128, ${1 - k})`;
          ctx.fillRect(x - 1.5, y - 14 - k * 12, 3, 9);
          ctx.fillRect(x - 4.5, y - 11 - k * 12, 9, 3);
          break;
        case 'trap-set':
          ctx.strokeStyle = `rgba(251, 191, 36, ${1 - k})`;
          ctx.lineWidth = 1.5;
          ctx.beginPath();
          ctx.arc(x, y, 4 + k * 10, 0, TAU);
          ctx.stroke();
          break;
        case 'spikes':
          ctx.fillStyle = `rgba(248, 113, 113, ${1 - k})`;
          for (let i = 0; i < 6; i++) {
            const a = (i / 6) * TAU;
            const d = 4 + k * 12;
            ctx.beginPath();
            ctx.moveTo(x + Math.cos(a) * (d + 8), y + Math.sin(a) * (d + 8));
            ctx.lineTo(x + Math.cos(a + 0.25) * d, y + Math.sin(a + 0.25) * d);
            ctx.lineTo(x + Math.cos(a - 0.25) * d, y + Math.sin(a - 0.25) * d);
            ctx.fill();
          }
          break;
        case 'explosion': {
          const radius = (e.radius + 0.5) * TILE;
          const g = ctx.createRadialGradient(x, y, 0, x, y, radius * (0.4 + k));
          g.addColorStop(0, `rgba(254, 215, 170, ${0.9 * (1 - k)})`);
          g.addColorStop(0.5, `rgba(249, 115, 22, ${0.6 * (1 - k)})`);
          g.addColorStop(1, 'rgba(249, 115, 22, 0)');
          ctx.fillStyle = g;
          ctx.beginPath();
          ctx.arc(x, y, radius * (0.4 + k), 0, TAU);
          ctx.fill();
          for (let i = 0; i < 10; i++) {
            const a = (i / 10) * TAU + e.x;
            const d = k * radius * 1.1;
            ctx.fillStyle = `rgba(232, 226, 208, ${1 - k})`;
            ctx.fillRect(x + Math.cos(a) * d - 1.5, y + Math.sin(a) * d - 1.5, 3, 3);
          }
          break;
        }
        case 'corpse-strike': {
          const x2 = (e.x2 + 0.5) * TILE, y2 = (e.y2 + 0.5) * TILE;
          const fly = Math.min(1, k / 0.55);
          const bx = x + (x2 - x) * fly, by = y + (y2 - y) * fly;
          if (fly < 1) {
            ctx.strokeStyle = `rgba(${EMBER}, 0.9)`;
            ctx.lineWidth = 2.5;
            line(x + (x2 - x) * Math.max(0, fly - 0.25), y + (y2 - y) * Math.max(0, fly - 0.25), bx, by, `rgba(${EMBER}, 0.9)`, 2.5);
            ctx.fillStyle = BONE;
            ctx.beginPath();
            ctx.arc(bx, by, 3, 0, TAU);
            ctx.fill();
          } else {
            const b = (k - 0.55) / 0.45;
            const g = ctx.createRadialGradient(x2, y2, 0, x2, y2, TILE * (0.4 + b));
            g.addColorStop(0, `rgba(254, 215, 170, ${0.9 * (1 - b)})`);
            g.addColorStop(1, 'rgba(249, 115, 22, 0)');
            ctx.fillStyle = g;
            ctx.beginPath();
            ctx.arc(x2, y2, TILE * (0.4 + b), 0, TAU);
            ctx.fill();
          }
          break;
        }
        case 'cast-flash':
          ctx.fillStyle = `rgba(232, 226, 208, ${0.5 * (1 - k)})`;
          ctx.beginPath();
          ctx.arc(x, y, TILE * (0.3 + 0.4 * k), 0, TAU);
          ctx.fill();
          break;
        case 'ray': {
          // A LINE skill: a beam out from the caster to the ray's last tile, shot out fast and then fading.
          const x2 = (e.x2 + 0.5) * TILE, y2 = (e.y2 + 0.5) * TILE;
          const reach = Math.min(1, k / 0.2);
          const fade = k < 0.2 ? 1 : 1 - (k - 0.2) / 0.8;
          const bx = x + (x2 - x) * reach, by = y + (y2 - y) * reach;
          line(x, y, bx, by, `rgba(167, 139, 250, ${0.28 * fade})`, TILE * 0.55);
          line(x, y, bx, by, `rgba(167, 139, 250, ${0.75 * fade})`, TILE * 0.22);
          line(x, y, bx, by, `rgba(232, 226, 208, ${0.95 * fade})`, 2);
          ctx.fillStyle = `rgba(232, 226, 208, ${0.9 * fade})`;
          ctx.beginPath();
          ctx.arc(bx, by, 3 + 2 * fade, 0, TAU);
          ctx.fill();
          break;
        }
        case 'cast-ring': {
          const half = (e.radius + 0.5) * TILE;
          ctx.strokeStyle = `rgba(167, 139, 250, ${1 - k})`;
          ctx.lineWidth = 2;
          ctx.strokeRect(x - half * (0.6 + 0.4 * k), y - half * (0.6 + 0.4 * k), half * 2 * (0.6 + 0.4 * k), half * 2 * (0.6 + 0.4 * k));
          break;
        }
        case 'marker':
          ctx.strokeStyle = e.hostile ? `rgba(248, 113, 113, ${1 - k})` : `rgba(94, 234, 212, ${1 - k})`;
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.arc(x, y, 12 * (1 - k) + 3, 0, TAU);
          ctx.stroke();
          break;
        default:
          break;
      }
    }
  }

  function drawAttack(e, k) {
    const x1 = (e.x + 0.5) * TILE;
    const y1 = (e.y + 0.5) * TILE;
    const x2 = (e.x2 + 0.5) * TILE;
    const y2 = (e.y2 + 0.5) * TILE;
    const distance = Math.max(Math.abs(e.x2 - e.x), Math.abs(e.y2 - e.y));

    const element = elementOf(e.attackerType);
    const tint = element === 'PHYSICAL' ? null : ELEMENT_COLORS[element];
    if (distance <= 1) {
      ctx.strokeStyle = tint ? rgba(tint, 0.9 * (1 - k)) : `rgba(255, 255, 255, ${0.9 * (1 - k)})`;
      ctx.lineWidth = 2;
      const angle = Math.atan2(y2 - y1, x2 - x1);
      ctx.beginPath();
      ctx.arc(x2, y2, 9, angle - 1.4 + k * 1.2, angle - 0.2 + k * 1.2);
      ctx.stroke();
      return;
    }
    const px = x1 + (x2 - x1) * k;
    const py = y1 + (y2 - y1) * k;
    if (e.attackerType === 'SKELETON_ARCHER') {
      const len = 9;
      const dx = (x2 - x1) / Math.hypot(x2 - x1, y2 - y1);
      const dy = (y2 - y1) / Math.hypot(x2 - x1, y2 - y1);
      line(px - dx * len, py - dy * len, px, py, BONE, 1.5);
      return;
    }
    if (tint) {
      drawElementStrike(e, element, tint, k);
      return;
    }
    const color = e.attackerType === 'LICH' ? '#a78bfa' : SOUL;
    ctx.fillStyle = color;
    ctx.shadowColor = color;
    ctx.shadowBlur = 12;
    ctx.beginPath();
    ctx.arc(px, py, e.attackerType === 'LICH' ? 5 : 3.5, 0, TAU);
    ctx.fill();
    ctx.shadowBlur = 0;
    if (e.attackerType === 'LICH' && k > 0.75) {
      ctx.strokeStyle = `rgba(167, 139, 250, ${(1 - k) * 3})`;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.arc(x2, y2, TILE * 1.5 * k, 0, TAU);
      ctx.stroke();
    }
  }

  /**
   * A strike by a type with an element, in its colour (mockups/elements-mages.png): fire a bolt with a
   * trail, lightning a jagged arc that joins the two at once, ice a shard and wind three streaks (their
   * area is the splash effect). A mage's strike leaves from its staff's orb.
   */
  function drawElementStrike(e, element, color, k) {
    const r = unitRadius(e.attackerType);
    const staff = isVariant(e.attackerType);
    const from = { x: (e.x + 0.5) * TILE + (staff ? r * 0.52 : 0), y: (e.y + 0.5) * TILE - (staff ? r * 0.58 : 0) };
    const to = { x: (e.x2 + 0.5) * TILE, y: (e.y2 + 0.5) * TILE };
    const len = Math.hypot(to.x - from.x, to.y - from.y) || 1;
    const ux = (to.x - from.x) / len;
    const uy = (to.y - from.y) / len;
    const at = { x: from.x + (to.x - from.x) * k, y: from.y + (to.y - from.y) * k };
    ctx.save();
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    if (element === 'LIGHTNING') {
      // The same jags for the whole strike, from where it started.
      const steps = 7;
      const pts = [from];
      for (let i = 1; i < steps; i++) {
        const j = (i % 2 ? 1 : -1) * (3 + ((i * 37 + e.x * 7 + e.y2 * 3) % 5));
        pts.push({ x: from.x + (to.x - from.x) * (i / steps) - uy * j, y: from.y + (to.y - from.y) * (i / steps) + ux * j });
      }
      pts.push(to);
      const path = () => {
        ctx.beginPath();
        pts.forEach((p, i) => (i ? ctx.lineTo(p.x, p.y) : ctx.moveTo(p.x, p.y)));
      };
      const fade = 1 - k * k;
      ctx.strokeStyle = rgba(color, 0.55 * fade);
      ctx.shadowColor = color;
      ctx.shadowBlur = 12;
      ctx.lineWidth = 4;
      path();
      ctx.stroke();
      ctx.shadowBlur = 0;
      ctx.strokeStyle = `rgba(255, 255, 255, ${fade})`;
      ctx.lineWidth = 1.3;
      path();
      ctx.stroke();
      for (let i = 0; i < 6; i++) {
        const a = (i / 6) * TAU + 0.3;
        line(to.x + Math.cos(a) * 5, to.y + Math.sin(a) * 5, to.x + Math.cos(a) * 10, to.y + Math.sin(a) * 10, rgba(color, 0.9 * fade), 1.4);
      }
    } else if (element === 'ICE') {
      ctx.fillStyle = color;
      ctx.shadowColor = color;
      ctx.shadowBlur = 8;
      ctx.beginPath();
      ctx.moveTo(at.x + ux * 6, at.y + uy * 6);
      ctx.lineTo(at.x - uy * 2.4, at.y + ux * 2.4);
      ctx.lineTo(at.x - ux * 5, at.y - uy * 5);
      ctx.lineTo(at.x + uy * 2.4, at.y - ux * 2.4);
      ctx.closePath();
      ctx.fill();
    } else if (element === 'WIND') {
      for (let i = 0; i < 3; i++) {
        const off = (i - 1) * 5;
        const sx = at.x - uy * off;
        const sy = at.y + ux * off;
        line(sx - ux * 14, sy - uy * 14, sx, sy, rgba(color, 0.7 - Math.abs(i - 1) * 0.25), 1.4);
      }
    } else {
      // Fire, and any other element: a bolt with a tapering trail, as the Lich's orb.
      for (let i = 8; i >= 1; i--) {
        ctx.fillStyle = rgba(color, 0.08 * (9 - i));
        ctx.beginPath();
        ctx.arc(at.x - ux * i * 4, at.y - uy * i * 4, Math.max(0.5, 3.8 - i * 0.35), 0, TAU);
        ctx.fill();
      }
      ctx.fillStyle = color;
      ctx.shadowColor = color;
      ctx.shadowBlur = 14;
      ctx.beginPath();
      ctx.arc(at.x, at.y, 4.2, 0, TAU);
      ctx.fill();
      ctx.shadowBlur = 0;
      ctx.fillStyle = '#fff1f1';
      ctx.beginPath();
      ctx.arc(at.x + ux, at.y + uy, 1.6, 0, TAU);
      ctx.fill();
    }
    // The staff's flash as it lets go.
    if (k < 0.4) {
      const g = ctx.createRadialGradient(from.x, from.y, 0, from.x, from.y, 9);
      g.addColorStop(0, rgba(color, 0.7 * (1 - k / 0.4)));
      g.addColorStop(1, rgba(color, 0));
      ctx.fillStyle = g;
      ctx.beginPath();
      ctx.arc(from.x, from.y, 9, 0, TAU);
      ctx.fill();
    }
    ctx.restore();
  }

  /**
   * Where an ice or wind strike lands: a mage's is its radius-1 splash, drawn round the target as the
   * Lich's is (ice with frost spokes, wind with three curling gusts); anyone else's a small burst.
   */
  function drawSplash(e, k) {
    const color = ELEMENT_COLORS[e.element];
    const x = (e.x + 0.5) * TILE;
    const y = (e.y + 0.5) * TILE;
    const R = isVariant(e.attackerType) ? TILE * 1.45 : TILE * 0.55;
    const fade = 1 - k;
    const grow = Math.min(1, 0.6 + k * 1.6);
    ctx.save();
    ctx.lineCap = 'round';
    ctx.fillStyle = rgba(color, 0.13 * fade);
    ctx.beginPath();
    ctx.arc(x, y, R * grow, 0, TAU);
    ctx.fill();
    ctx.strokeStyle = rgba(color, 0.85 * fade);
    ctx.lineWidth = 1.6;
    ctx.shadowColor = color;
    ctx.shadowBlur = 8;
    if (e.element === 'ICE') {
      ctx.beginPath();
      ctx.arc(x, y, R * grow, 0, TAU);
      ctx.stroke();
      ctx.shadowBlur = 0;
      for (let i = 0; i < 8; i++) {
        const a = (i / 8) * TAU + 0.2;
        const d0 = R * 0.45 * grow;
        const d1 = R * (i % 2 ? 0.78 : 0.95) * grow;
        line(x + Math.cos(a) * d0, y + Math.sin(a) * d0, x + Math.cos(a) * d1, y + Math.sin(a) * d1, rgba(color, 0.85 * fade), 1.6);
      }
    } else {
      for (let i = 0; i < 3; i++) {
        const a = (i / 3) * TAU + 0.4 + k * 1.2;
        ctx.beginPath();
        ctx.arc(x, y, R * (0.5 + i * 0.2) * grow, a, a + 2.1);
        ctx.stroke();
      }
    }
    ctx.restore();
  }

  /** The word an immune target shows under it for a moment, in the strike's colour (mockups/elements-tooltip.png). */
  function drawImmuneTag(e, k) {
    const color = ELEMENT_COLORS[e.element] ?? BONE;
    const x = (e.x + 0.5) * TILE;
    const y = (e.y + 0.5) * TILE + TILE * 0.36 + 4 - k * 4;
    ctx.save();
    ctx.globalAlpha = k > 0.7 ? (1 - k) / 0.3 : 1;
    ctx.font = '600 8px Inter, system-ui, sans-serif';
    const w = ctx.measureText('immune').width + 8;
    ctx.fillStyle = 'rgba(9, 8, 12, 0.88)';
    ctx.strokeStyle = rgba(color, 0.7);
    ctx.lineWidth = 0.8;
    ctx.beginPath();
    ctx.roundRect(x - w / 2, y, w, 11, 3);
    ctx.fill();
    ctx.stroke();
    ctx.fillStyle = color;
    ctx.fillText('immune', x - w / 2 + 4, y + 8.2);
    ctx.restore();
  }

  // ---------------------------------------------------------------- overlays

  function drawRaiseRange(necromancer, now, color = '94, 234, 212', range = game.rules.raiseRange) {
    const p = renderPos(necromancer, now);
    ctx.strokeStyle = `rgba(${color}, 0.55)`;
    ctx.setLineDash([6, 6]);
    ctx.lineWidth = 1.5;
    ctx.strokeRect((p.x - range) * TILE, (p.y - range) * TILE, (range * 2 + 1) * TILE, (range * 2 + 1) * TILE);
    ctx.setLineDash([]);
    ctx.fillStyle = `rgba(${color}, 0.04)`;
    ctx.fillRect((p.x - range) * TILE, (p.y - range) * TILE, (range * 2 + 1) * TILE, (range * 2 + 1) * TILE);
  }

  /**
   * An ability in hand: its range as the dashed square round the commander (Chebyshev tiles); for a
   * tile, the blast as a violet square under the cursor; and a violet floor ring under whoever it would land on.
   */
  function drawTargeting(ability, caster, now) {
    if (ability.range) drawRaiseRange(caster, now, '94, 234, 212', ability.range);
    const { tx, ty, inside } = game.pointer;
    if (!inside) return;
    ctx.save();
    ctx.strokeStyle = 'rgba(167, 139, 250, 0.85)';
    ctx.lineWidth = 1.5;
    if (ability.target === 'TILE') {
      const rad = ability.radius ?? 0;
      ctx.fillStyle = 'rgba(167, 139, 250, 0.14)';
      ctx.fillRect((tx - rad) * TILE, (ty - rad) * TILE, (rad * 2 + 1) * TILE, (rad * 2 + 1) * TILE);
      ctx.strokeRect((tx - rad) * TILE, (ty - rad) * TILE, (rad * 2 + 1) * TILE, (rad * 2 + 1) * TILE);
      ctx.strokeStyle = 'rgba(232, 226, 208, 0.9)';
      ctx.strokeRect(tx * TILE + 2, ty * TILE + 2, TILE - 4, TILE - 4);
      ctx.strokeStyle = 'rgba(167, 139, 250, 0.85)';
      for (const u of game.units.values()) {
        if (isMine(u) || Math.max(Math.abs(u.x - tx), Math.abs(u.y - ty)) > rad) continue;
        floorRing(u, now);
      }
    } else {
      const caught = hoverCaught((u) => canTarget(ability, u), now);
      if (caught) {
        // An enemy caught by aim assist gets the ring drawn brighter (controls.md §10).
        if (ability.target !== 'ALLY') {
          ctx.strokeStyle = 'rgba(196, 181, 253, 1)';
          ctx.lineWidth = 2.4;
        }
        floorRing(caught, now);
      }
    }
    ctx.restore();
  }

  /** The unit a click at the mouse would take: none while the pointer is off the field. */
  function hoverCaught(accept, now) {
    const { sx, sy, inside } = game.pointer;
    return inside ? unitNear(sx, sy, accept, now) : null;
  }

  function floorRing(unit, now) {
    const p = renderPos(unit, now);
    ctx.beginPath();
    ctx.ellipse((p.x + 0.5) * TILE, (p.y + 0.5) * TILE + TILE * 0.2, TILE * 0.42, TILE * 0.18, 0, 0, TAU);
    ctx.stroke();
  }

  /**
   * The chapter's untaken pickups (state.story.pickups), as mockups/pickups-berry.png draws a Dusk Berry:
   * a soul-teal glow on the ground, for what it gives back, and three dusk-violet berries on a sprig.
   */
  function drawPickups(now) {
    const pickups = game.story?.pickups;
    if (!pickups?.length) return;
    const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    for (const p of pickups) {
      const pulse = still ? 0.6 : 0.5 + 0.5 * Math.sin(now / 520 + p.x * 1.7 + p.y);
      drawPickup(p, pulse);
    }
  }

  function drawPickup(p, pulse) {
    const cx = (p.x + 0.5) * TILE;
    const cy = (p.y + 0.5) * TILE;
    const gy = cy + TILE * 0.2;
    ctx.save();
    const glow = ctx.createRadialGradient(cx, gy, 0, cx, gy, TILE * 0.5);
    glow.addColorStop(0, `rgba(94, 234, 212, ${0.26 + 0.14 * pulse})`);
    glow.addColorStop(1, 'rgba(94, 234, 212, 0)');
    ctx.fillStyle = glow;
    ctx.beginPath();
    ctx.ellipse(cx, gy, TILE * 0.5, TILE * 0.26, 0, 0, TAU);
    ctx.fill();
    ctx.strokeStyle = `rgba(94, 234, 212, ${0.35 + 0.25 * pulse})`;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.ellipse(cx, gy, TILE * 0.38, TILE * 0.16, 0, 0, TAU);
    ctx.stroke();
    // The sprig and its leaf.
    ctx.strokeStyle = '#3d6b4c';
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    ctx.moveTo(cx, cy - TILE * 0.06);
    ctx.quadraticCurveTo(cx + TILE * 0.02, cy - TILE * 0.26, cx + TILE * 0.1, cy - TILE * 0.32);
    ctx.stroke();
    ctx.fillStyle = '#5a9468';
    ctx.beginPath();
    ctx.ellipse(cx + TILE * 0.17, cy - TILE * 0.3, TILE * 0.11, TILE * 0.05, -0.5, 0, TAU);
    ctx.fill();
    // Three berries, the back one first.
    for (const [dx, dy] of [[0, -0.1], [-0.12, 0.04], [0.12, 0.05]]) {
      const bx = cx + dx * TILE;
      const by = cy + dy * TILE;
      const r = TILE * 0.13;
      const g = ctx.createRadialGradient(bx - r * 0.35, by - r * 0.4, r * 0.1, bx, by, r);
      g.addColorStop(0, '#c4b5fd');
      g.addColorStop(0.45, '#6d4fc2');
      g.addColorStop(1, '#2b1d52');
      ctx.fillStyle = g;
      ctx.strokeStyle = 'rgba(9, 8, 12, 0.85)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.arc(bx, by, r, 0, TAU);
      ctx.fill();
      ctx.stroke();
      ctx.fillStyle = 'rgba(244, 241, 234, 0.85)';
      ctx.beginPath();
      ctx.arc(bx - r * 0.38, by - r * 0.4, r * 0.2, 0, TAU);
      ctx.fill();
    }
    ctx.restore();
  }

  function drawHoverTile() {
    const { tx, ty, inside } = game.pointer;
    if (!inside || tx < 0 || ty < 0 || tx >= game.map.width || ty >= game.map.height) return;
    ctx.strokeStyle = 'rgba(232, 226, 208, 0.18)';
    ctx.lineWidth = 1;
    ctx.strokeRect(tx * TILE + 0.5, ty * TILE + 0.5, TILE - 1, TILE - 1);
  }

  /** Ticks as m:ss. */
  function clock(ticks) {
    const seconds = Math.ceil(ticks * game.tickMs / 1000);
    return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
  }

  function drawTooltip(now) {
    const { tx, ty, sx, sy, inside } = game.pointer;
    if (!inside || game.drag) return;
    let text = null;
    let rows = [];
    for (const unit of game.units.values()) {
      if (unit.x === tx && unit.y === ty) {
        const maxHp = game.unitTypes[unit.type]?.maxHp ?? unit.hp;
        const owner = unit.owner === 0 ? 'Wild' : game.players.find((p) => p.id === unit.owner)?.name ?? '';
        const timeLeft = unit.expiresIn != null ? ` · ${clock(unit.expiresIn)} left` : '';
        const kit = kitOf(unit);
        const parts = [`${unit.raised ? 'Raised ' : ''}${levelledLabel(unit.type)}${kit ? `, ${kit.title}` : ''} · ${unit.hp}/${maxHp}${timeLeft}`];
        if (unit.shield > 0) parts.push(`shield ${unit.shield}`);
        for (const s of unit.statuses ?? []) parts.push(`${statusName(s.id.toUpperCase())} ${Math.ceil(s.for)}s`);
        if (owner && !isMine(unit)) parts.push(owner);
        text = parts.join(' · ');
        // What it takes nothing or half from (elements.md §6), and what it can do (creature-skills.md §6
        // Protocol: the skills' labels); a row with nothing in it is left out.
        const type = game.unitTypes[unit.type];
        const elements = (list) => list.map((el) => ({ text: el.toLowerCase(), color: ELEMENT_COLORS[el] ?? BONE }));
        rows = [
          ['Immune', elements(type?.immune ?? []), 'takes none'],
          ['Resists', elements(type?.resist ?? []), 'takes half'],
          ['Skills', (type?.skills ?? []).map((sk) => ({ text: sk.label, color: BONE })), ''],
        ].filter(([, list]) => list.length > 0);
        break;
      }
    }
    if (!text) {
      const corpse = game.corpses.find((c) => c.x === tx && c.y === ty);
      if (corpse) {
        const cost = game.unitTypes[corpse.type]?.raiseCost ?? -1;
        const raise = cost < 0 ? "can't be raised" : `raise ${cost} soul`;
        const rots = corpse.decaysIn != null ? ` · ${Math.ceil(corpse.decaysIn / 10)}s` : '';
        text = `${levelledLabel(corpse.type)} corpse · ${raise} · explode ${game.rules.explodeSoulCost}${rots}`;
      }
    }
    // A pickup under the pointer: its label, after a soul-teal dot (mockups/pickups-berry.png).
    let dot = false;
    if (!text) {
      const pickup = game.story?.pickups?.find((p) => p.x === tx && p.y === ty);
      if (pickup) {
        text = pickup.label;
        dot = true;
      }
    }
    if (!text) return;
    const headFont = '500 12px Inter, system-ui, sans-serif';
    const capsFont = '600 9px Inter, system-ui, sans-serif';
    const chipFont = '500 11px Inter, system-ui, sans-serif';
    ctx.font = headFont;
    const indent = dot ? 12 : 0;
    let w = ctx.measureText(text).width + 16 + indent;
    ctx.font = chipFont;
    for (const [, list, note] of rows) {
      const chips = list.reduce((sum, chip) => sum + ctx.measureText(chip.text).width + 22, 0);
      w = Math.max(w, 66 + chips + ctx.measureText(note).width + 8);
    }
    const h = 24 + rows.length * 22 + (rows.length ? 2 : 0);
    const x = Math.min(sx + 14, vw - w - 8);
    const y = Math.max(sy - h - 6, 8);
    ctx.fillStyle = 'rgba(14, 12, 18, 0.92)';
    ctx.strokeStyle = 'rgba(232, 226, 208, 0.14)';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.roundRect(x, y, w, h, 6);
    ctx.fill();
    ctx.stroke();
    ctx.font = headFont;
    if (dot) {
      ctx.fillStyle = SOUL;
      ctx.beginPath();
      ctx.arc(x + 11, y + 12, 3, 0, TAU);
      ctx.fill();
    }
    ctx.fillStyle = BONE;
    ctx.fillText(text, x + 8 + indent, y + 16);
    rows.forEach(([name, list, note], i) => {
      const ry = y + 26 + i * 22;
      ctx.fillStyle = 'rgba(232, 226, 208, 0.08)';
      ctx.fillRect(x + 8, ry - 2, w - 16, 1);
      ctx.font = capsFont;
      ctx.fillStyle = 'rgba(232, 226, 208, 0.55)';
      ctx.fillText(name.toUpperCase(), x + 8, ry + 13);
      ctx.font = chipFont;
      let cx = x + 66;
      for (const { text: word, color } of list) {
        const cw = ctx.measureText(word).width + 18;
        ctx.fillStyle = rgba(color, 0.12);
        ctx.strokeStyle = rgba(color, 0.75);
        ctx.beginPath();
        ctx.roundRect(cx, ry + 2, cw, 16, 8);
        ctx.fill();
        ctx.stroke();
        ctx.fillStyle = color;
        ctx.beginPath();
        ctx.arc(cx + 7, ry + 10, 2.6, 0, TAU);
        ctx.fill();
        ctx.fillText(word, cx + 13, ry + 14);
        cx += cw + 4;
      }
      ctx.fillStyle = 'rgba(232, 226, 208, 0.5)';
      ctx.fillText(note, cx + 4, ry + 14);
    });
  }

  // ---------------------------------------------------------------- frame

  function frame(now) {
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.fillStyle = '#050407';
    ctx.fillRect(0, 0, vw, vh);
    if (!game.map || !terrainCanvas) return;

    const { x: camX, y: camY, zoom } = game.camera;
    ctx.save();
    ctx.scale(zoom, zoom);
    ctx.translate(-camX, -camY);
    ctx.imageSmoothingEnabled = true;
    ctx.drawImage(terrainCanvas, 0, 0);

    const necromancer = myNecromancer();
    const corpseMode = (game.mode === 'raise' || game.mode === 'explode') && necromancer;
    const modeColor = game.mode === 'explode' ? EMBER : '94, 234, 212';
    if (corpseMode) drawRaiseRange(necromancer, now, modeColor);

    const newestId = game.corpses.reduce((max, c) => Math.max(max, c.id), 0);
    for (const corpse of game.corpses) {
      const inReach = corpseMode && withinRaiseRange(corpse, necromancer);
      drawCorpse(corpse, now, newestId, inReach, canRaise(corpse, necromancer), modeColor);
    }
    for (const trap of game.traps) drawTrap(trap);

    const units = [...game.units.values()];
    units.sort((a, b) => renderPos(a, now).y - renderPos(b, now).y);
    for (const unit of units) drawUnit(unit, now);
    // While raising, name each corpse that can be raised, so you know what you'll get. Drawn over the units standing on them.
    if (game.mode === 'raise' && necromancer) {
      for (const corpse of game.corpses) {
        if (canRaise(corpse, necromancer)) drawCorpseLabel(corpse);
      }
    }
    // Choosing a corpse to blow up: each one in reach says what it's worth at your stage.
    if (game.mode === 'explode' && necromancer) {
      for (const corpse of game.corpses) {
        if (!withinRaiseRange(corpse, necromancer)) continue;
        drawCorpseLabel(corpse, `${label(corpse.type)} · ${blastOf(corpse.type)}`, `rgb(${EMBER})`);
      }
    }
    if (game.mode === 'explode-target' && necromancer) drawExplodeTarget(necromancer, now);
    if (game.mode === 'explode-drop' && necromancer) drawExplodeDrop(necromancer, now);

    // An ability in hand is drawn over the units, so its rings show who it would land on.
    const aimed = aimedAbility();
    if (aimed && necromancer) drawTargeting(aimed, necromancer, now);

    drawEffects(now);

    refreshFog();
    ctx.drawImage(fogCanvas, 0, 0, game.map.width * TILE, game.map.height * TILE);
    // Pickups show through the fog, as terrain does (pickups-records-curse.md §3).
    drawPickups(now);
    drawFinalBlow(now);
    drawHoverTile();
    ctx.restore();

    if (game.drag) {
      const { sx0, sy0, sx1, sy1 } = game.drag;
      ctx.fillStyle = 'rgba(94, 234, 212, 0.08)';
      ctx.strokeStyle = 'rgba(94, 234, 212, 0.8)';
      ctx.lineWidth = 1;
      ctx.fillRect(Math.min(sx0, sx1), Math.min(sy0, sy1), Math.abs(sx1 - sx0), Math.abs(sy1 - sy0));
      ctx.strokeRect(Math.min(sx0, sx1) + 0.5, Math.min(sy0, sy1) + 0.5, Math.abs(sx1 - sx0), Math.abs(sy1 - sy0));
    }
    drawTooltip(now);

    if (now - minimapDrawnAt > 200) {
      drawMinimap();
      minimapDrawnAt = now;
    }
  }

  /**
   * A match's final-blow highlight (docs/design/matches.md §6 Client): a gold ring on the tile where the
   * last commander fell, with an echo pulsing out from it; with reduced motion, the ring and a still echo.
   */
  function drawFinalBlow(now) {
    const m = game.match;
    const blow = m?.phase === 'over' && m.highlightFor > 0 ? m.finalBlow : null;
    if (!blow) return;
    const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const pulse = still ? 0.6 : (now % 1200) / 1200;
    const cx = (blow.x + 0.5) * TILE;
    const cy = (blow.y + 0.5) * TILE;
    ctx.save();
    ctx.shadowColor = 'rgba(251, 191, 36, 0.8)';
    ctx.shadowBlur = 12;
    ctx.strokeStyle = 'rgba(251, 191, 36, 0.95)';
    ctx.lineWidth = 2.5;
    ctx.beginPath();
    ctx.arc(cx, cy, TILE * 0.62, 0, Math.PI * 2);
    ctx.stroke();
    ctx.shadowBlur = 0;
    ctx.lineWidth = 1.5;
    ctx.strokeStyle = `rgba(251, 191, 36, ${still ? 0.35 : 0.6 * (1 - pulse)})`;
    ctx.beginPath();
    ctx.arc(cx, cy, TILE * (0.62 + 0.72 * pulse), 0, Math.PI * 2);
    ctx.stroke();
    ctx.restore();
  }

  function drawMinimap() {
    if (!minimapBase) return;
    const { width, height } = game.map;
    const image = new ImageData(new Uint8ClampedArray(minimapBase.data), width, height);
    const d = image.data;
    for (let i = 0; i < width * height; i++) {
      const o = i * 4;
      if (!game.explored[i]) { d[o] = 4; d[o + 1] = 3; d[o + 2] = 6; } else if (!game.visible[i]) {
        d[o] *= 0.45; d[o + 1] *= 0.45; d[o + 2] *= 0.45;
      }
    }
    for (const unit of game.units.values()) {
      const n = parseInt(colorOf(unit.owner).slice(1), 16);
      d.set([(n >> 16) & 255, (n >> 8) & 255, n & 255, 255], (unit.y * width + unit.x) * 4);
    }
    const scratch = new OffscreenCanvas(width, height);
    scratch.getContext('2d').putImageData(image, 0, 0);

    mctx.imageSmoothingEnabled = false;
    mctx.clearRect(0, 0, minimap.width, minimap.height);
    mctx.drawImage(scratch, 0, 0, minimap.width, minimap.height);

    const sx = minimap.width / (width * TILE);
    const sy = minimap.height / (height * TILE);
    const { x, y, zoom } = game.camera;
    mctx.strokeStyle = 'rgba(232, 226, 208, 0.8)';
    mctx.lineWidth = 1;
    mctx.strokeRect(x * sx + 0.5, y * sy + 0.5, (vw / zoom) * sx, (vh / zoom) * sy);
    drawStragglers(minimap.width / width, minimap.height / height);
  }

  /** The last few creatures of a clearing chapter: gold rings on the minimap (red on touch), breathing unless motion is reduced. */
  function drawStragglers(tileW, tileH) {
    const stragglers = game.story?.stragglers;
    if (!stragglers?.length) return;
    const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const pulse = still ? 0 : (Math.sin(performance.now() / 260) + 1) / 2;
    const radius = 5 + pulse * 3;  // pixels, so the rings read the same on any map size
    mctx.lineWidth = 1.5;
    // The phone HUD has no gold (controls.md §9): its marks are the enemy's red.
    const rgb = document.body.classList.contains('touch') ? '248, 113, 113' : '251, 191, 36';
    for (const [tx, ty] of stragglers) {
      const cx = (tx + 0.5) * tileW;
      const cy = (ty + 0.5) * tileH;
      mctx.strokeStyle = `rgba(${rgb}, ${0.95 - pulse * 0.4})`;
      mctx.beginPath();
      mctx.arc(cx, cy, radius, 0, Math.PI * 2);
      mctx.stroke();
      mctx.fillStyle = `rgb(${rgb})`;
      mctx.fillRect(cx - 1.5, cy - 1.5, 3, 3);
    }
  }

  return { resize, viewport, buildTerrain, frame };
}
