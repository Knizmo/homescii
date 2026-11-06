// Plays a saved clip (frames the phone stored) on a canvas, drawn the way the widget draws it:
// each glyph centred in its cell at cell width / 0.6, block elements as exact rectangles.

const QUADS = [4, 8, 1, 13, 9, 7, 11, 2, 6, 14];

export async function loadClip(id) {
  const [meta, buf] = await Promise.all([
    fetch(`/clip/${id}/meta.json`).then((r) => (r.ok ? r.json() : null)),
    fetch(`/clip/${id}/frames.bin`).then((r) => (r.ok ? r.arrayBuffer() : null)),
  ]);
  if (!meta || !buf) throw new Error("clip not found");
  const v = new DataView(buf);
  const magic = String.fromCharCode(v.getUint8(0), v.getUint8(1), v.getUint8(2), v.getUint8(3));
  if (magic !== "HSC1") throw new Error("bad clip");
  const cols = v.getInt32(4);
  const rows = v.getInt32(8);
  const hasColor = v.getUint8(12) === 1;
  const n = cols * rows;
  const per = n * 2 + (hasColor ? n : 0);
  const count = Math.floor((buf.byteLength - 13) / per);
  const frames = [];
  for (let f = 0; f < count; f++) {
    const o = 13 + f * per;
    const codes = new Uint16Array(n);
    for (let i = 0; i < n; i++) codes[i] = v.getUint16(o + 2 * i);
    const colors = hasColor ? new Uint8Array(buf, o + 2 * n, n) : null;
    frames.push({ codes, colors });
  }
  return { meta, cols, rows, frames };
}

export function drawCells(ctx, W, H, cols, rows, codes, colors, palette, ink, ground) {
  const cw = W / cols;
  const ch = H / rows;
  if (ground) {
    ctx.fillStyle = ground;
    ctx.fillRect(0, 0, W, H);
  } else ctx.clearRect(0, 0, W, H);
  ctx.font = `${cw / 0.6}px JBM, monospace`;
  ctx.textBaseline = "middle";
  ctx.textAlign = "left";
  const xs = new Int32Array(cols + 1).map((_, i) => Math.round(i * cw));
  const colorOf = (i) => (palette ? palette[colors ? colors[i] : 0] || palette[0] : ink);
  for (let r = 0; r < rows; r++) {
    const y0 = Math.round(r * ch);
    const y1 = Math.round((r + 1) * ch);
    if (y1 <= y0) continue;
    const mid = (y0 + y1) / 2;
    ctx.save();
    ctx.beginPath();
    ctx.rect(0, y0, W, y1 - y0);
    ctx.clip();
    let run = "";
    let runStart = -1;
    let runColor = "";
    const flush = () => {
      if (run) {
        ctx.fillStyle = runColor;
        ctx.fillText(run, xs[runStart], mid);
      }
      run = "";
      runStart = -1;
    };
    for (let c = 0; c < cols; c++) {
      const i = r * cols + c;
      const code = codes[i];
      if (code === 32) {
        flush();
        continue;
      }
      const color = colorOf(i);
      if (code >= 0x2580 && code <= 0x259f) {
        flush();
        block(ctx, code, xs[c], y0, xs[c + 1], y1, color);
        continue;
      }
      if (runStart >= 0 && color !== runColor) flush();
      if (runStart < 0) {
        runStart = c;
        runColor = color;
      }
      run += String.fromCharCode(code);
    }
    flush();
    ctx.restore();
  }
}

function block(ctx, code, x0, y0, x1, y1, color) {
  const w = x1 - x0;
  const h = y1 - y0;
  const xm = Math.round((x0 + x1) / 2);
  const ym = Math.round((y0 + y1) / 2);
  const rect = (a, b, c, d, alpha = 1) => {
    ctx.globalAlpha = alpha;
    ctx.fillStyle = color;
    ctx.fillRect(a, b, c - a, d - b);
    ctx.globalAlpha = 1;
  };
  if (code === 0x2580) rect(x0, y0, x1, ym);
  else if (code >= 0x2581 && code <= 0x2587) rect(x0, Math.round(y1 - (h * (code - 0x2580)) / 8), x1, y1);
  else if (code === 0x2588) rect(x0, y0, x1, y1);
  else if (code >= 0x2589 && code <= 0x258f) rect(x0, y0, Math.round(x0 + (w * (0x2590 - code)) / 8), y1);
  else if (code === 0x2590) rect(xm, y0, x1, y1);
  else if (code === 0x2591) rect(x0, y0, x1, y1, 0.25);
  else if (code === 0x2592) rect(x0, y0, x1, y1, 0.5);
  else if (code === 0x2593) rect(x0, y0, x1, y1, 0.75);
  else if (code === 0x2594) rect(x0, y0, x1, Math.round(y0 + h / 8));
  else if (code === 0x2595) rect(Math.round(x1 - w / 8), y0, x1, y1);
  else {
    const q = QUADS[code - 0x2596];
    if (q & 1) rect(x0, y0, xm, ym);
    if (q & 2) rect(xm, y0, x1, ym);
    if (q & 4) rect(x0, ym, xm, y1);
    if (q & 8) rect(xm, ym, x1, y1);
  }
}

/** A looping canvas for a saved clip; plays only while on screen. */
export class ClipPlayer {
  constructor(holder, clip, { maxHeight = 0, ink = "#e6e6e6", transparent = false } = {}) {
    this.holder = holder;
    this.clip = clip;
    this.ink = ink;
    this.transparent = transparent;
    this.canvas = document.createElement("canvas");
    this.canvas.className = "clip";
    holder.appendChild(this.canvas);
    this.k = 0;
    this.timer = 0;
    this.visible = false;
    this.maxHeight = maxHeight;
    this.size();
    this.io = new IntersectionObserver((e) => {
      this.visible = e[e.length - 1].isIntersecting;
      this.run();
    });
    this.io.observe(this.canvas);
    this.draw();
  }

  size() {
    const { meta, cols, rows } = this.clip;
    const cell = meta.cell || 2;
    const aspect = cols / (rows * cell);
    let w = this.holder.clientWidth || 300;
    if (this.maxHeight && w / aspect > this.maxHeight) w = this.maxHeight * aspect;
    const h = w / aspect;
    const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    this.canvas.style.width = `${w}px`;
    this.canvas.style.height = `${h}px`;
    this.canvas.width = Math.round(w * dpr);
    this.canvas.height = Math.round(h * dpr);
  }

  draw() {
    const { meta, cols, rows, frames } = this.clip;
    const f = frames[this.k % frames.length];
    const palette = meta.palette && meta.palette.length ? meta.palette : null;
    const ground = palette && !this.transparent ? meta.ground || "#000" : null;
    const ctx = this.canvas.getContext("2d");
    drawCells(ctx, this.canvas.width, this.canvas.height, cols, rows, f.codes, f.colors, palette, this.ink, ground);
  }

  run() {
    const { meta, frames } = this.clip;
    const go = this.visible && frames.length > 1 && meta.fps > 0;
    if (go && !this.timer) {
      this.timer = setInterval(() => {
        this.k = (this.k + 1) % frames.length;
        this.draw();
      }, 1000 / meta.fps);
    } else if (!go && this.timer) {
      clearInterval(this.timer);
      this.timer = 0;
    }
  }

  stop() {
    this.io.disconnect();
    clearInterval(this.timer);
    this.timer = 0;
  }
}
