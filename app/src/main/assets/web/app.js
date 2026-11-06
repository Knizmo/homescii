// homescii: the gallery, piece page, widget editor and GIF import, in the ascii.rest style.
// window.HS is the phone (Bridge.kt); window.HSevent receives its events.

import { mount } from "/lib/mount.js";
import { loadPiece, generateClip, summary, atSpeed, CATEGORY_ORDER } from "/web/engine.js";
import { loadClip, ClipPlayer } from "/web/cells.js";

const HS = window.HS;
const app = document.getElementById("app");
const ctx = HS ? JSON.parse(HS.context()) : { mode: "browse", widgetId: -1, pin: false };

const DEFAULTS = { clips: [], current: 0, rotate: 0, bg: "card", opacity: 85, rounded: true, quality: "balanced" };
const SPEEDS = [["¼×", 0.25], ["½×", 0.5], ["1×", 1], ["1.5×", 1.5], ["2×", 2], ["3×", 3]];
const ROTATE = [["off", 0], ["5m", 5], ["15m", 15], ["30m", 30], ["1h", 60], ["3h", 180], ["6h", 360], ["24h", 1440]];

const S = {
  pieces: [], // summaries, in gallery order
  byId: new Map(),
  tiles: new Map(),
  live: false,
  cat: "all",
  q: "",
  shown: 0,
  draft: null, // the widget being edited: config + metas of its clips
  pick: null, // { widgetId, index, depth }: choosing a piece for a widget
  depth: 0,
  browseEl: null,
  browseScroll: 0,
  viewEl: null,
  cleanup: null,
};

// ---------- small helpers ----------

function h(tag, props, ...kids) {
  const el = document.createElement(tag);
  if (props) {
    for (const [k, v] of Object.entries(props)) {
      if (v == null || v === false) continue;
      if (k === "class") el.className = v;
      else if (k.startsWith("on") && typeof v === "function") el.addEventListener(k.slice(2), v);
      else if (k === "style") el.style.cssText = v;
      else if (k in el) el[k] = v;
      else el.setAttribute(k, v);
    }
  }
  for (const kid of kids.flat()) if (kid != null && kid !== false) el.append(kid instanceof Node ? kid : String(kid));
  return el;
}
const btn = (label, onclick, cls = "b") => h("button", { class: cls, type: "button", onclick }, label);
const safeJSON = (s) => {
  try {
    return JSON.parse(s);
  } catch {
    return null;
  }
};
function bar(f, label) {
  const n = 16;
  const k = Math.round(Math.max(0, Math.min(1, f)) * n);
  return `${label} [${"█".repeat(k)}${"░".repeat(n - k)}] ${Math.round(f * 100)}%`;
}
function seg(options, value, set) {
  const el = h("div", { class: "seg" });
  const draw = () =>
    el.replaceChildren(
      ...options.map(([label, v]) =>
        h("button", { type: "button", class: v === value ? "on" : "", onclick: () => { value = v; set(v); draw(); } }, label),
      ),
    );
  draw();
  return el;
}
const setting = (label, control) => h("div", { class: "setting" }, h("span", null, label), control);

let toastTimer = 0;
function toast(msg, ms = 2800) {
  const t = document.getElementById("toast");
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.hidden = true), ms);
}

// Events from the phone.
const handlers = {};
window.HSevent = (type, payload) => {
  for (const f of [...(handlers[type] || [])]) f(payload);
};
function on(type, f) {
  (handlers[type] ||= new Set()).add(f);
  return () => handlers[type].delete(f);
}

// ---------- navigation ----------

function go(hash) {
  S.depth++;
  history.pushState({ d: S.depth }, "", hash);
  render();
}
function replace(hash) {
  history.replaceState({ d: S.depth }, "", hash);
  render();
}
/** Back to the page that was open at `depth`, or straight to `hash` when that isn't in the history. */
function backTo(depth, hash) {
  if (depth != null && S.depth > depth) history.go(depth - S.depth);
  else replace(hash);
}
window.addEventListener("popstate", (e) => {
  S.depth = (e.state && e.state.d) || 0;
  render();
});
// Android's back button asks this first; false lets the app close.
window.hsBack = () => {
  if (S.depth > 0) {
    history.back();
    return true;
  }
  if (S.pick && ctx.mode !== "configure") {
    S.pick = null;
    render();
    return true;
  }
  return false;
};
const backLink = () => btn("← back", () => window.hsBack() || replace("#/"), "b quiet back");

function routeParts() {
  const raw = (location.hash || "#/").slice(1);
  const [path, qs] = raw.split("?");
  return { parts: path.split("/").filter(Boolean), q: new URLSearchParams(qs || "") };
}

function render() {
  if (S.cleanup) {
    try { S.cleanup(); } catch {}
    S.cleanup = null;
  }
  S.viewEl?.remove();
  S.viewEl = null;
  const { parts, q } = routeParts();
  const [a, b] = parts;
  if (!a) return showBrowse();
  if (S.browseEl && !S.browseEl.hidden) {
    S.browseScroll = window.scrollY;
    S.browseEl.hidden = true;
  }
  document.querySelector(".boot")?.remove();
  const el = h("div", { class: "view" });
  app.append(el);
  S.viewEl = el;
  window.scrollTo(0, 0);
  switch (a) {
    case "piece": return viewPiece(el, b, q);
    case "widget": return viewWidget(el, Number(b));
    case "configure": return startConfigure(Number(b));
    case "widgets": return viewWidgets(el);
    case "import": return viewImport(el);
    case "about": return viewAbout(el);
    default: return replace("#/");
  }
}

function rerender() {
  const y = window.scrollY;
  render();
  requestAnimationFrame(() => window.scrollTo(0, y));
}

// ---------- the widget being edited ----------

function loadDraft(id) {
  if (S.draft && S.draft.id === id) return S.draft;
  const cfg = HS ? safeJSON(HS.widget(id)) : null;
  S.draft = { ...DEFAULTS, ...(cfg || {}), id, clips: [...((cfg && cfg.clips) || [])], metas: new Map() };
  return S.draft;
}

function clipMeta(id) {
  const d = S.draft;
  if (d && d.metas.has(id)) return d.metas.get(id);
  const m = safeJSON(HS.clip(id));
  if (m && d) d.metas.set(id, m);
  return m;
}

function startPick(widgetId, index, hash) {
  S.pick = { widgetId, index, depth: S.depth };
  go(hash);
}

function addToDraft(clip, index) {
  const d = S.draft;
  if (!d) return;
  d.metas.set(clip.id, clip);
  if (index >= 0 && index < d.clips.length) d.clips[index] = clip.id;
  else {
    d.clips.push(clip.id);
    if (d.clips.length === 2 && !d.rotate) d.rotate = 30;
  }
  const p = S.pick;
  S.pick = null;
  backTo(p ? p.depth : null, `#/widget/${d.id}`);
}

function startConfigure(id) {
  const d = loadDraft(id);
  if (d.clips.length) return replace(`#/widget/${id}`);
  S.pick = { widgetId: id, index: -1, depth: null };
  replace("#/");
}

// ---------- gallery ----------

function showBrowse() {
  if (ctx.mode === "configure" && !S.pick && !(S.draft && S.draft.clips.length)) {
    S.pick = { widgetId: ctx.widgetId, index: -1, depth: null };
  }
  if (!S.browseEl) buildBrowse();
  S.browseEl.hidden = false;
  updateBanner();
  requestAnimationFrame(() => window.scrollTo(0, S.browseScroll));
}

function buildBrowse() {
  document.querySelector(".boot")?.remove();
  const el = h("div", { class: "view browse" });
  const top = h(
    "div",
    { class: "top" },
    h("h1", null, "homescii"),
    h("div", { class: "links" }, btn("widgets", () => go("#/widgets")), btn("gif", () => go("#/import")), btn("?", () => go("#/about"))),
  );
  S.bannerEl = h("div");
  const input = h("input", {
    type: "search",
    placeholder: "search pieces",
    autocomplete: "off",
    oninput: (e) => {
      S.q = e.target.value.trim().toLowerCase();
      applyFilter();
    },
  });
  S.chipsEl = h("div", { class: "chips" });
  S.countEl = h("p", { class: "count" }, "loading pieces…");
  S.gridEl = h("div", { class: "grid" });
  el.append(
    top,
    h("p", { class: "lede" }, "animated ascii art for your home screen"),
    S.bannerEl,
    h("label", { class: "search" }, h("span", null, "/"), input),
    S.chipsEl,
    S.countEl,
    S.gridEl,
  );
  app.append(el);
  S.browseEl = el;
  S.io = new IntersectionObserver(
    (entries) => {
      for (const e of entries) if (e.isIntersecting) mountTile(e.target._tile);
    },
    { rootMargin: "400px 0px" },
  );
  loadCatalog();
}

function updateBanner() {
  if (!S.bannerEl) return;
  S.bannerEl.replaceChildren();
  if (!S.pick) return;
  const configuringEmpty = ctx.mode === "configure" && !(S.draft && S.draft.clips.length);
  S.bannerEl.append(
    h(
      "div",
      { class: "banner" },
      h("span", null, S.pick.index >= 0 ? "pick a replacement piece" : configuringEmpty ? "pick the art for your new widget" : `pick a piece for widget #${S.pick.widgetId}`),
      configuringEmpty ? null : btn("cancel", cancelPick, "b quiet"),
    ),
  );
}

function cancelPick() {
  const p = S.pick;
  S.pick = null;
  if (p) backTo(p.depth, `#/widget/${p.widgetId}`);
  else updateBanner();
}

async function pool(items, n, f) {
  let i = 0;
  await Promise.all(Array.from({ length: n }, async () => {
    while (i < items.length) await f(items[i++]);
  }));
}

async function loadCatalog() {
  const bundled = await fetch("/lib/index.json").then((r) => r.json()).catch(() => []);
  for (const m of bundled) S.byId.set(m.id, m);
  setPieces(bundled.map((m) => m.id));
  S.countEl.textContent = `${S.pieces.length} pieces · checking ascii.rest for new ones…`;
  try {
    const cat = await fetch("/catalog.json").then((r) => r.json());
    S.live = !!cat.live;
    const names = (cat.names || []).filter((n) => /^[a-z0-9][a-z0-9-]*$/.test(n));
    const missing = names.filter((n) => !S.byId.has(n));
    await pool(missing, 6, async (n) => {
      try {
        const mod = await loadPiece(n);
        S.byId.set(n, summary(n, mod.meta));
      } catch {}
    });
    const all = [...new Set([...names, ...bundled.map((m) => m.id)])].filter((n) => S.byId.has(n));
    setPieces(all);
  } catch {}
  updateCount();
}

function setPieces(ids) {
  const order = (c) => {
    const i = CATEGORY_ORDER.indexOf(c);
    return i < 0 ? 99 : i;
  };
  S.pieces = ids
    .map((id) => S.byId.get(id))
    .filter(Boolean)
    .sort((a, b) => order(a.category) - order(b.category) || a.name.localeCompare(b.name));
  const frag = document.createDocumentFragment();
  for (const p of S.pieces) {
    let t = S.tiles.get(p.id);
    if (!t) {
      t = makeTile(p);
      S.tiles.set(p.id, t);
    }
    frag.append(t.el);
  }
  S.gridEl.append(frag);
  buildChips();
  applyFilter();
}

function makeTile(p) {
  const art = h("div", { class: "art" });
  const el = h(
    "div",
    { class: "tile", onclick: () => go(`#/piece/${p.id}`) },
    art,
    h("div", { class: "name" }, p.name),
    h("div", { class: "note" }, p.note),
  );
  const t = { el, art, p, mounted: false, stop: null };
  el._tile = t;
  S.io.observe(el);
  return t;
}

/** The element ascii.rest's mount() draws into, sized to fit w x h: a canvas for coloured pieces, a <pre> for the rest. */
function artElement(meta, w, hMax) {
  const colour = !!(meta.palette && meta.palette.length);
  const cell = colour ? meta.cell || 2 : 2;
  const aspect = meta.cols / (meta.rows * cell);
  let aw = Math.max(20, w);
  if (hMax && aw / aspect > hMax) aw = hMax * aspect;
  if (colour) {
    const c = h("canvas");
    c.style.width = `${Math.floor(aw)}px`;
    return c;
  }
  const pre = h("pre", { class: "ascii" });
  pre.style.fontSize = `${aw / (meta.cols * 0.6)}px`;
  return pre;
}

async function mountTile(t) {
  if (!t || t.mounted) return;
  t.mounted = true;
  S.io.unobserve(t.el);
  try {
    const mod = await loadPiece(t.p.id);
    const meta = mod.meta;
    const box = t.art.getBoundingClientRect();
    const el = artElement(meta, box.width - 16, box.height - 16);
    t.art.append(el);
    const heavy = meta.cols * meta.rows > 6000;
    const fps = meta.fps ? Math.min(meta.fps, heavy ? 5 : 12) : 0;
    t.stop = mount(el, mod, { fps, motion: true });
  } catch {
    t.art.append(h("span", { class: "dim small" }, "offline"));
  }
}

function buildChips() {
  const present = new Set(S.pieces.map((p) => p.category));
  const cats = ["all", ...CATEGORY_ORDER.filter((c) => present.has(c)), ...[...present].filter((c) => !CATEGORY_ORDER.includes(c))];
  S.chipsEl.replaceChildren(
    ...cats.map((c) =>
      h("button", { type: "button", class: "chip" + (S.cat === c ? " on" : ""), onclick: () => { S.cat = c; buildChips(); applyFilter(); } }, c),
    ),
  );
}

function applyFilter() {
  let n = 0;
  const q = S.q;
  for (const p of S.pieces) {
    const t = S.tiles.get(p.id);
    const show =
      (S.cat === "all" || p.category === S.cat) &&
      (!q || p.id.includes(q) || p.name.includes(q) || p.note.includes(q) || p.category.includes(q));
    t.el.hidden = !show;
    if (show) n++;
  }
  S.shown = n;
  updateCount();
}

function updateCount() {
  if (!S.countEl) return;
  const src = S.live ? "live from ascii.rest" : "built-in copy";
  S.countEl.textContent = S.shown === S.pieces.length ? `${S.pieces.length} pieces · ${src}` : `${S.shown} of ${S.pieces.length} pieces · ${src}`;
}

// ---------- one piece ----------

function clampNumber(def, n) {
  const lim = Math.abs(def) * 50 + 100;
  return Math.max(-lim, Math.min(lim, n));
}

function optionField(key, def, val, set) {
  const f = h("div", { class: "field" });
  const label = h("label", null, key.replace(/([a-z])([A-Z])/g, "$1 $2").toLowerCase());
  const err = h("div", { class: "err" });
  if (typeof def === "boolean") {
    f.append(label, seg([["on", true], ["off", false]], !!val, set));
    return f;
  }
  let input;
  if (typeof def === "number") {
    input = h("input", { type: "number", inputMode: "decimal", step: "any", value: String(val) });
    input.oninput = () => {
      const n = parseFloat(input.value);
      if (Number.isFinite(n)) {
        err.textContent = "";
        set(clampNumber(def, n));
      } else err.textContent = "a number, please";
    };
  } else if (typeof def === "string") {
    const multi = def.includes("\n") || String(val).includes("\n");
    input = h(multi ? "textarea" : "input", { value: String(val ?? "") });
    input.oninput = () => set(input.value);
  } else if (Array.isArray(def) && def.every((x) => typeof x === "string")) {
    input = h("textarea", { value: (Array.isArray(val) ? val : def).join("\n") });
    input.oninput = () => set(input.value.split("\n").map((s) => s.trim()).filter(Boolean));
    f.append(label, input, h("div", { class: "dim small" }, "one per line"));
    return f;
  } else {
    input = h("textarea", { value: JSON.stringify(val, null, 1) });
    input.oninput = () => {
      try {
        set(JSON.parse(input.value));
        err.textContent = "";
      } catch {
        err.textContent = "not valid JSON yet";
      }
    };
  }
  f.append(label, input, err);
  return f;
}

async function viewPiece(el, id, q) {
  const editClip = q.get("clip");
  const editIndex = q.has("i") ? Number(q.get("i")) : -1;
  el.append(backLink());
  let mod;
  try {
    mod = await loadPiece(id);
  } catch {
    el.append(h("p", { class: "warn" }, "couldn't load this piece. check your connection and try again."));
    return;
  }
  if (S.viewEl !== el) return;
  const meta = mod.meta;
  const p = summary(id, meta);
  let options = { ...(meta.options || {}) };
  let speed = 1;
  if (editClip) {
    const cm = clipMeta(editClip);
    if (cm) {
      options = { ...options, ...(cm.options || {}) };
      speed = cm.speed || 1;
    }
  }

  const facts = [p.category, `${p.cols}×${p.rows}`, p.fps ? `${p.fps} fps` : "still", p.colour ? `${meta.palette.length} colours` : "one ink"];
  if (meta.loop) facts.push(`loops every ${meta.loop}s`);
  el.append(h("h1", null, p.name), h("p", { class: "muted" }, p.note), h("p", { class: "meta small" }, facts.join("   ")));

  const stage = h("div", { class: "stage" });
  el.append(stage);
  let stop = null;
  const show = () => {
    if (stop) stop();
    stage.replaceChildren();
    const w = stage.clientWidth - 28;
    const art = artElement(meta, w, Math.min(window.innerHeight * 0.48, 440));
    stage.append(art);
    try {
      stop = mount(art, atSpeed(mod, speed), { ...options, motion: true });
    } catch (e) {
      stage.replaceChildren(h("p", { class: "warn" }, "these settings break the piece: " + e.message));
      stop = null;
    }
  };
  let pending = 0;
  const showSoon = () => {
    clearTimeout(pending);
    pending = setTimeout(show, 350);
  };
  requestAnimationFrame(show);
  S.cleanup = () => {
    clearTimeout(pending);
    if (stop) stop();
  };

  if (p.fps) {
    el.append(h("h2", null, "speed"), seg(SPEEDS, speed, (v) => { speed = v; show(); }));
  }
  const keys = Object.keys(meta.options || {}).filter((k) => meta.options[k] !== null);
  if (keys.length && !meta.clock) {
    el.append(h("h2", null, "text & labels"));
    for (const k of keys) el.append(optionField(k, meta.options[k], options[k], (v) => { options[k] = v; showSoon(); }));
  }

  const status = h("div", { class: "progress" });
  const actions = h("div", { class: "actions" });
  el.append(actions, status);
  if (meta.clock) {
    actions.append(h("p", { class: "warn" }, "this piece follows the real clock, so it can't be a looping widget."));
    return;
  }

  let busy = false;
  const make = async (after) => {
    if (busy) return;
    busy = true;
    actions.querySelectorAll("button").forEach((b) => (b.disabled = true));
    try {
      const clip = await generateClip(HS, id, options, speed, (f) => (status.textContent = bar(f, "drawing frames")));
      status.textContent = "";
      await after(clip);
    } catch (e) {
      status.textContent = "";
      toast((e && e.message) || "something went wrong");
    } finally {
      busy = false;
      actions.querySelectorAll("button").forEach((b) => (b.disabled = false));
    }
  };

  if (S.pick) {
    actions.append(btn(editIndex >= 0 ? "update" : "use this", () => make((clip) => addToDraft(clip, S.pick ? S.pick.index : -1)), "b big"));
  } else {
    actions.append(btn("add to home screen", () => make((clip) => pinNew(clip, status)), "b big"));
    const ws = safeJSON(HS.widgets()) || [];
    if (ws.length) actions.append(btn("add to a widget", () => chooseWidget(actions, ws, (wid) => make((clip) => addToWidget(wid, clip)))));
  }
}

function pinNew(clip, status) {
  const cfg = { ...DEFAULTS, clips: [clip.id] };
  const r = HS.pin(JSON.stringify(cfg));
  if (r === "ok") {
    status.replaceChildren(
      h("div", { class: "box" }, h("p", null, "your phone will ask where to put it."), h("p", { class: "muted" }, "once it's on your home screen, tap it any time to change it, add more pieces, or set the background.")),
    );
  } else {
    status.replaceChildren(
      h(
        "div",
        { class: "box" },
        h("p", null, "your home screen doesn't let apps place widgets themselves."),
        h("p", { class: "muted" }, "long-press an empty spot on your home screen → widgets → homescii, drag it in, and pick this piece."),
      ),
    );
  }
}

function chooseWidget(container, ws, then) {
  container.querySelector(".chooser")?.remove();
  container.append(
    h(
      "div",
      { class: "chooser box", style: "flex-basis:100%" },
      h("p", { class: "muted" }, "add it to which widget?"),
      h("div", { class: "links" }, ws.map((w) => btn(`#${w.id}${w.clip ? " · " + w.clip.name : ""}`, () => then(w.id)))),
    ),
  );
}

function addToWidget(wid, clip) {
  const d = loadDraft(wid);
  d.metas.set(clip.id, clip);
  d.clips.push(clip.id);
  if (d.clips.length === 2 && !d.rotate) d.rotate = 30;
  go(`#/widget/${wid}`);
  toast("added to the playlist. [save to widget] to apply.");
}

// ---------- a widget's settings ----------

function viewWidget(el, id) {
  if (!Number.isFinite(id) || id < 0) return replace("#/");
  const d = loadDraft(id);
  const configuring = ctx.mode === "configure" && ctx.widgetId === id;
  const players = [];
  S.cleanup = () => players.forEach((p) => p.stop());
  if (S.depth > 0) el.append(backLink());
  else el.append(btn("all pieces", () => go("#/"), "b quiet back"));
  el.append(h("h1", null, configuring ? "your new widget" : `widget #${id}`));

  // How it will look.
  const current = d.clips.length ? d.clips[Math.min(d.current, d.clips.length - 1)] : null;
  if (current) {
    const cm = clipMeta(current);
    const colour = cm && cm.palette && cm.palette.length;
    const card = colour ? cm.ground || "#000000" : "#1e1f24";
    const look = h("div", { class: "wprev" });
    const inner = h("div", { class: "wprev-in" });
    look.append(inner);
    look.style.background = d.bg === "card" ? hexAlpha(card, d.opacity / 100) : "transparent";
    look.style.borderRadius = d.bg === "card" && d.rounded ? "22px" : "0";
    look.style.padding = d.bg === "card" ? "10px" : "0";
    el.append(h("p", { class: "dim small", style: "margin-top:10px" }, "preview"), look);
    loadClip(current)
      .then((c) => { if (S.viewEl === el) players.push(new ClipPlayer(inner, c, { maxHeight: 220, transparent: d.bg !== "card" })); })
      .catch(() => inner.append(h("p", { class: "warn" }, "this piece is missing")));
  }

  el.append(h("h2", null, d.clips.length > 1 ? `playlist · ${d.clips.length} pieces` : "art"));
  if (!d.clips.length) el.append(h("p", { class: "muted" }, "nothing yet: add a piece or a gif."));
  const list = h("div", { class: "list" });
  el.append(list);
  d.clips.forEach((cid, i) => {
    const m = clipMeta(cid);
    const thumb = h("div", { class: "thumb" });
    const thumbIn = h("div", { style: "width:100%" });
    thumb.append(thumbIn);
    const bits = [];
    if (m) bits.push(m.source === "image" ? "your gif" : m.category);
    if (m && m.speed && m.speed !== 1) bits.push(`${m.speed}×`);
    const links = h(
      "div",
      { class: "links" },
      m && m.piece ? btn("edit", () => startPick(id, i, `#/piece/${m.piece}?clip=${cid}&i=${i}`)) : null,
      i > 0 ? btn("↑", () => { [d.clips[i - 1], d.clips[i]] = [d.clips[i], d.clips[i - 1]]; d.current = 0; rerender(); }) : null,
      btn("✕", () => { d.clips.splice(i, 1); d.current = 0; rerender(); }, "b quiet"),
    );
    list.append(h("div", { class: "item" }, thumb, h("div", { class: "what" }, h("div", { class: "title" }, m ? m.name : "missing piece"), h("div", { class: "dim small" }, bits.join(" · ")), links)));
    if (m) {
      loadClip(cid)
        .then((c) => { if (S.viewEl === el) players.push(new ClipPlayer(thumbIn, c, { maxHeight: 70 })); })
        .catch(() => thumbIn.append(h("span", { class: "dim small" }, "?")));
    }
  });
  el.append(h("div", { class: "links" }, btn("+ piece", () => startPick(id, -1, "#/")), btn("+ gif", () => startPick(id, -1, "#/import"))));

  el.append(h("h2", null, "look"));
  if (d.clips.length > 1) el.append(setting("switch every", seg(ROTATE, d.rotate, (v) => (d.rotate = v))));
  el.append(setting("background", seg([["card", "card"], ["none", "none"]], d.bg, (v) => { d.bg = v; rerender(); })));
  if (d.bg === "card") {
    const label = h("span", null, `opacity ${d.opacity}%`);
    const range = h("input", { type: "range", min: "0", max: "100", step: "5", value: String(d.opacity) });
    range.oninput = () => (label.textContent = `opacity ${range.value}%`);
    range.onchange = () => { d.opacity = Number(range.value); rerender(); };
    el.append(h("div", { class: "setting" }, label, range));
    el.append(setting("corners", seg([["rounded", true], ["square", false]], d.rounded, (v) => { d.rounded = v; rerender(); })));
  }
  const qNote = h("div", { class: "dim small" });
  const qText = { sharp: "crispest picture, shortest loop", balanced: "a sharp picture and a few seconds of loop", long: "longest loop, a little softer" };
  qNote.textContent = qText[d.quality] || "";
  el.append(setting("loop", seg([["sharp", "sharp"], ["balanced", "balanced"], ["long", "long"]], d.quality, (v) => { d.quality = v; qNote.textContent = qText[v]; })));
  el.append(h("div", { class: "setting" }, h("span"), qNote));

  const status = h("p", { class: "muted" });
  el.append(h("div", { class: "actions" }, btn(configuring ? "put it on my home screen" : "save to widget", save, "b big")), status);

  function save() {
    if (!d.clips.length) return toast("add a piece first");
    const cfg = {
      clips: d.clips,
      current: Math.min(d.current, d.clips.length - 1),
      rotate: d.clips.length > 1 ? d.rotate : 0,
      bg: d.bg,
      opacity: d.opacity,
      rounded: d.rounded,
      quality: d.quality,
    };
    status.textContent = "drawing your widget…";
    let done = false;
    const off = on("saved", (p) => {
      if (!p || p.id !== id) return;
      off();
      done = true;
      status.textContent = "done.";
      if (configuring) HS.finishConfigure(id);
      else toast("saved. look at your home screen.");
    });
    const r = HS.saveWidget(id, JSON.stringify(cfg));
    if (r !== "ok") {
      off();
      status.textContent = r;
      return;
    }
    if (configuring) setTimeout(() => { if (!done) HS.finishConfigure(id); }, 25000);
  }
}

function hexAlpha(hex, a) {
  const m = /^#?([0-9a-f]{6})$/i.exec(hex || "");
  const n = m ? parseInt(m[1], 16) : 0x1e1f24;
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${a})`;
}

// ---------- your widgets ----------

function viewWidgets(el) {
  const players = [];
  S.cleanup = () => players.forEach((p) => p.stop());
  el.append(backLink(), h("h1", null, "your widgets"));
  const ws = safeJSON(HS.widgets()) || [];
  if (!ws.length) el.append(h("p", { class: "muted" }, "none on your home screen yet."));
  const list = h("div", { class: "list" });
  el.append(list);
  for (const w of ws) {
    const thumb = h("div", { class: "thumb" });
    const thumbIn = h("div", { style: "width:100%" });
    thumb.append(thumbIn);
    const n = w.config ? w.config.clips.length : 0;
    const bits = [n ? `${n} piece${n > 1 ? "s" : ""}` : "empty"];
    if (w.config && n > 1 && w.config.rotate) bits.push(`switches every ${fmtMinutes(w.config.rotate)}`);
    list.append(
      h(
        "div",
        { class: "item", onclick: () => go(`#/widget/${w.id}`) },
        thumb,
        h("div", { class: "what" }, h("div", { class: "title" }, `#${w.id} · ${w.clip ? w.clip.name : "no art"}`), h("div", { class: "dim small" }, bits.join(" · ")), h("div", { class: "links" }, btn("edit", () => {}))),
      ),
    );
    if (w.clip) loadClip(w.clip.id).then((c) => { if (S.viewEl === el) players.push(new ClipPlayer(thumbIn, c, { maxHeight: 70 })); }).catch(() => {});
  }
  el.append(
    h("h2", null, "add one"),
    h("p", { class: "muted" }, ctx.pin ? "open any piece and tap [add to home screen]. or long-press your home screen → widgets → homescii." : "long-press an empty spot on your home screen → widgets → homescii, and drag it in."),
    btn("browse pieces", () => go("#/")),
    h("h2", null, "if a playlist stops switching"),
    h("p", { class: "muted" }, "ColorOS can freeze apps it thinks are idle. in settings → apps → homescii, allow auto launch and background activity, and set battery use to unrestricted."),
    btn("open app settings", () => HS.openAppSettings()),
  );
}

function fmtMinutes(m) {
  return m >= 60 ? `${m / 60}h` : `${m}m`;
}

// ---------- your own gifs ----------

function viewImport(el) {
  const players = [];
  el.append(backLink(), h("h1", null, "gif → ascii"));
  el.append(h("p", { class: "muted" }, "turn any gif or picture into dots in colour, like the ascii.rest scenes. it's converted on your phone; nothing is uploaded."));
  S.importCols ||= 120;
  S.importSpeed ||= 1;
  el.append(
    setting("detail", seg([["80", 80], ["120", 120], ["160", 160], ["200", 200]], S.importCols, (v) => (S.importCols = v))),
    h("div", { class: "setting" }, h("span"), h("span", { class: "dim small" }, "columns of dots across")),
    setting("speed", seg(SPEEDS, S.importSpeed, (v) => (S.importSpeed = v))),
  );
  const status = h("div", { class: "progress" });
  const result = h("div");
  el.append(h("div", { class: "actions" }, btn("choose a gif or picture", () => { status.textContent = "opening your files…"; HS.importImage(S.importCols, S.importSpeed); }, "b big")), status, result);

  const offs = [
    on("import-start", () => (status.textContent = bar(0, "converting"))),
    on("import-progress", (p) => (status.textContent = bar(p / 100, "converting"))),
    on("import-cancel", () => (status.textContent = "")),
    on("import-error", (m) => { status.textContent = ""; toast(String(m)); }),
    on("imported", (meta) => { status.textContent = ""; showResult(meta); }),
  ];
  S.cleanup = () => { offs.forEach((f) => f()); players.forEach((p) => p.stop()); };

  function showResult(meta) {
    players.forEach((p) => p.stop());
    players.length = 0;
    const frames = `${meta.count} frame${meta.count > 1 ? "s" : ""}`;
    result.replaceChildren(
      h("h2", null, meta.name),
      h("p", { class: "dim small" }, `${meta.cols}×${meta.rows} · ${frames}${meta.fps ? ` · ${Math.round(meta.fps)} fps` : ""}${meta.exact && meta.count > 1 ? " · whole loop" : ""}`),
    );
    const stage = h("div", { class: "stage" });
    const inner = h("div", { style: "width:100%" });
    stage.append(inner);
    result.append(stage);
    loadClip(meta.id).then((c) => { if (S.viewEl === el) players.push(new ClipPlayer(inner, c, { maxHeight: window.innerHeight * 0.45 })); });
    const actions = h("div", { class: "actions" });
    const st = h("div", { class: "progress" });
    result.append(actions, st);
    if (S.pick) actions.append(btn("use this", () => addToDraft(meta, S.pick ? S.pick.index : -1), "b big"));
    else {
      actions.append(btn("add to home screen", () => pinNew(meta, st), "b big"));
      const ws = safeJSON(HS.widgets()) || [];
      if (ws.length) actions.append(btn("add to a widget", () => chooseWidget(actions, ws, (wid) => addToWidget(wid, meta))));
    }
  }
}

// ---------- about ----------

function viewAbout(el) {
  el.append(
    backLink(),
    h("h1", null, `homescii ${ctx.version || ""}`),
    h("p", { class: "muted" }, "animated ascii art for your home screen."),
    h("h2", null, "how the widgets move"),
    h("p", { class: "muted" }, "each widget plays a short loop that your home screen flips through by itself, so it costs almost no battery and stops whenever the home screen isn't showing. the [loop] setting trades a sharper picture for a longer loop."),
    h("h2", null, "the art"),
    h("p", { class: "muted" }, "every piece comes from ascii.rest by bas3line, MIT licence. new pieces show up here as they're added there; a copy is built in for when you're offline."),
    h("div", { class: "links" }, btn("ascii.rest", () => HS.openUrl("https://ascii.rest")), btn("github", () => HS.openUrl("https://github.com/bas3line/ascii"))),
    h("h2", null, "the font"),
    h("p", { class: "muted" }, "JetBrains Mono, SIL Open Font Licence."),
  );
}

// ---------- start ----------

if (!HS) {
  app.replaceChildren(h("p", { class: "boot muted" }, "open this inside the homescii app."));
} else {
  history.replaceState({ d: 0 }, "", location.hash || "#/");
  Promise.race([document.fonts.load("16px JBM"), new Promise((r) => setTimeout(r, 1500))]).finally(render);
}
