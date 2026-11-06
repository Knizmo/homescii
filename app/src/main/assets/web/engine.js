// Runs ascii.rest pieces: loads their modules (live from ascii.rest, cached, or built in) and
// turns one into a clip, the frames a widget loops through.

export const CATEGORY_ORDER = [
  "scenes", "data", "nature", "space", "creatures", "shapes", "physics", "generative",
  "effects", "objects", "ui", "type", "logos", "companies", "distros",
];

/** Most frames a second a widget plays, and the longest stretch of a piece kept. */
export const WIDGET_FPS = 15;
export const CLIP_SECONDS = 6;

const modules = new Map();

export function loadPiece(id) {
  if (!modules.has(id)) {
    const p = import(`/piece/${id}.js`).then((mod) => {
      if (!mod || !mod.meta || typeof mod.default !== "function") throw new Error(`${id} isn't a piece`);
      return mod;
    });
    p.catch(() => modules.delete(id));
    modules.set(id, p);
  }
  return modules.get(id);
}

/** The listing a gallery needs from a piece's meta. */
export function summary(id, meta) {
  return {
    id,
    name: meta.name || id,
    category: meta.category || "objects",
    note: meta.note || "",
    cols: meta.cols,
    rows: meta.rows,
    fps: meta.fps || 0,
    cell: meta.cell || 2,
    colour: !!(meta.palette && meta.palette.length),
    clock: !!meta.clock,
    loop: meta.loop || 0,
    options: meta.options || {},
  };
}

/** A piece played faster or slower, for previews. */
export function atSpeed(mod, speed) {
  if (!speed || speed === 1) return mod;
  return {
    meta: mod.meta,
    default: (o) => {
      const f = mod.default(o);
      return (t, env) => f(t * speed, env);
    },
  };
}

function b64(bytes) {
  let s = "";
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

const tick = () => new Promise((r) => setTimeout(r, 0));

/**
 * Draws a piece's frames and hands them to the phone, which saves them as a clip.
 * A piece that repeats exactly (meta.loop) is kept for one whole period, so its loop is seamless;
 * any other is kept for six seconds, and the widget finds the best place to cut it.
 * Data pieces start at a random moment, so each widget shows different readings.
 */
export async function generateClip(HS, id, options = {}, speed = 1, onProgress = () => {}) {
  const mod = await loadPiece(id);
  const meta = mod.meta;
  if (meta.clock) throw new Error("this piece follows the real clock, so it can't loop on a widget");
  const opts = { ...(meta.options || {}), ...options };
  const frame = mod.default(opts);
  const native = meta.fps || 0;
  let fps = native ? Math.min(native, WIDGET_FPS) : 0;
  let count = 1;
  let dt = 0;
  let exact = false;
  if (fps) {
    const period = meta.loop ? meta.loop / speed : 0;
    if (period && period <= 12) {
      count = Math.max(2, Math.round(period * fps));
      dt = meta.loop / count;
      fps = count / period;
      exact = true;
    } else {
      count = Math.round(CLIP_SECONDS * fps);
      dt = speed / fps;
    }
  }
  const t0 = !native ? meta.still ?? 0 : meta.category === "data" && !exact ? Math.floor(Math.random() * 90) : 0;
  const cols = meta.cols;
  const rows = meta.rows;
  const palette = meta.palette && meta.palette.length ? [...meta.palette] : null;
  const color = palette ? new Uint8Array(cols * rows) : undefined;
  const clipMeta = {
    piece: id,
    name: meta.name || id,
    category: meta.category,
    note: meta.note || "",
    cols,
    rows,
    cell: meta.cell || 2,
    fps,
    exact,
    palette,
    ground: meta.ground || null,
    options: opts,
    speed,
    source: "ascii.rest",
  };
  const clipId = HS.clipBegin(JSON.stringify(clipMeta));
  for (let k = 0; k < count; k++) {
    if (color) color.fill(0);
    const text = frame(t0 + k * dt, { paper: false, color });
    HS.clipFrame(clipId, String(text), color ? b64(color) : "");
    if (k % 4 === 3) {
      onProgress((k + 1) / count);
      await tick();
    }
  }
  onProgress(1);
  const saved = HS.clipEnd(clipId);
  if (!saved || saved === "null") throw new Error("couldn't save the frames");
  return JSON.parse(saved);
}
