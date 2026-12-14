// mcnet Live-Karte – ohne Bibliotheken. Kacheln: /map/tile/<server>/<dim>/<zoom>/<x>_<z>.png
// Zoom 0 = 1 Region (512 Blöcke) pro 512-px-Kachel, Zoom -k = 2^k Regionen pro Kachel.
'use strict';

// Texte aus /i18n.js?set=pub (lang/<sprache>.properties, Schlüssel pub.*)
const I18N = window.MCNET_I18N || { lang: 'de', texts: {} };
const tx = (key, vars) => {
  let s = I18N.texts[key];
  if (s == null) return key;
  if (vars) s = s.replace(/\{(\w+)\}/g, (m, k) => (k in vars ? String(vars[k]) : m));
  return s;
};
document.documentElement.lang = I18N.lang;
document.querySelectorAll('[data-i18n]').forEach(e => { e.textContent = tx(e.dataset.i18n); });
document.querySelectorAll('[data-i18n-placeholder]').forEach(e => { e.placeholder = tx(e.dataset.i18nPlaceholder); });
document.querySelectorAll('[data-i18n-aria-label]').forEach(e => { e.setAttribute('aria-label', tx(e.dataset.i18nAriaLabel)); });

const TILE = 512;
const MIN_L = -5;
const MAX_L = 3;
const $ = id => document.getElementById(id);
const view = $('map');
const tilesEl = $('tiles');
const markersEl = $('markers');

const S = {
  servers: [], server: null, dim: 'overworld',
  cx: 0, cz: 0, L: -1,            // Mitte (Blöcke) und Zoomstufe: 2^L Pixel pro Block
  regions: new Map(),             // "x,z" → Version
  levels: [],                     // pro Zoom (0..-5): Map "tx,tz" → Version
  players: [], follow: null, centered: false, info: null,
};
const imgs = new Map();           // "zoom/x/z" → <img>

const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const hue = name => { let h = 0; for (const c of name) h = (h * 31 + c.charCodeAt(0)) >>> 0; return h % 360; };

async function api(path) {
  const r = await fetch(path, { cache: 'no-store' });
  if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || r.statusText);
  return r.json();
}

// ------------------------------------------------------------------ Zustand & Adresse

function readHash() {
  const p = decodeURIComponent(location.hash.slice(1)).split('/');
  const out = {};
  if (p[0]) out.server = p[0];
  if (p[1]) out.dim = p[1];
  if (p.length >= 4 && isFinite(+p[2]) && isFinite(+p[3])) { out.cx = +p[2]; out.cz = +p[3]; }
  if (p[4] && isFinite(+p[4])) out.L = Math.max(MIN_L, Math.min(MAX_L, Math.round(+p[4])));
  return out;
}

let hashTimer = 0;
function writeHash() {
  clearTimeout(hashTimer);
  hashTimer = setTimeout(() => {
    if (!S.server) return;
    history.replaceState(null, '', '#' + [S.server, S.dim, Math.round(S.cx), Math.round(S.cz), S.L].join('/'));
  }, 300);
}

// ------------------------------------------------------------------ Daten

async function loadServers() {
  const d = await api('/map/api/servers');
  S.servers = d.servers;
  const sel = $('server');
  sel.replaceChildren(...S.servers.map(s => {
    const o = document.createElement('option');
    o.value = s.name;
    o.textContent = s.name + (s.players ? tx('pub.online', { players: s.players }) : s.running ? '' : tx('pub.schlaeft'));
    return o;
  }));
  if (!S.servers.length) {
    notice(tx('pub.noch_hat_kein_server_live'));
    return false;
  }
  if (!S.servers.some(s => s.name === S.server)) S.server = S.servers[0].name;
  sel.value = S.server;
  renderDims();
  return true;
}

function current() { return S.servers.find(s => s.name === S.server); }

function renderDims() {
  const s = current();
  const dims = s ? s.dims : [];
  if (dims.length && !dims.some(d => d.id === S.dim)) S.dim = dims[0].id;
  $('dims').replaceChildren(...dims.map(d => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = d.label;
    b.className = d.id === S.dim ? 'on' : '';
    b.setAttribute('role', 'tab');
    b.onclick = () => switchDim(d.id);
    return b;
  }));
  $('dims').classList.toggle('hidden', dims.length < 2);
}

async function loadRegions() {
  if (!S.server) return;
  let d;
  try { d = await api(`/map/api/regions?server=${encodeURIComponent(S.server)}&dim=${encodeURIComponent(S.dim)}`); }
  catch (e) { notice(esc(e.message)); return; }
  S.regions = new Map(d.regions.map(([x, z, v]) => [x + ',' + z, v]));
  S.levels = [];
  for (let k = 0; k <= -MIN_L; k++) {
    const n = 1 << k, m = new Map();
    for (const [key, v] of S.regions) {
      const [x, z] = key.split(',').map(Number);
      const tk = Math.floor(x / n) + ',' + Math.floor(z / n);
      m.set(tk, Math.max(m.get(tk) ?? -1, v));
    }
    S.levels.push(m);
  }
  S.info = d;
  if (!S.regions.size) notice(tx('pub.in_dieser_dimension_gibt_es'));
  else if (d.legacy) notice(tx('pub.teile_dieser_welt_sind_im'));
  else if (d.sleeping) notice(tx('pub.server_knoten_schlaeft_du_siehst'));
  else notice(null);
  if (!S.centered) centerDefault();
  render();
}

async function loadPlayers() {
  if (!S.server) return;
  try { S.players = (await api(`/map/api/players?server=${encodeURIComponent(S.server)}`)).players; }
  catch { S.players = []; }
  if (S.follow) {
    const p = S.players.find(x => x.name === S.follow);
    if (p && p.dim === S.dim) { S.cx = p.x; S.cz = p.z; writeHash(); }
    else if (p && p.dim !== S.dim && S.servers.length) switchDim(p.dim, true);
  }
  renderPlayers();
  render();
}

function centerDefault() {
  S.centered = true;
  const here = S.players.filter(p => p.dim === S.dim);
  if (here.length) { S.cx = here[0].x; S.cz = here[0].z; return; }
  if (S.regions.has('0,0') || S.regions.has('-1,-1') || !S.regions.size) { S.cx = 0; S.cz = 0; return; }
  // sonst die Mitte der vorhandenen Regionen
  let sx = 0, sz = 0;
  for (const k of S.regions.keys()) { const [x, z] = k.split(',').map(Number); sx += x; sz += z; }
  S.cx = (sx / S.regions.size) * TILE + TILE / 2;
  S.cz = (sz / S.regions.size) * TILE + TILE / 2;
}

function switchDim(id, keepFollow) {
  if (id === S.dim) return;
  S.dim = id;
  if (!keepFollow) S.follow = null;
  clearTiles();
  S.regions = new Map(); S.levels = []; S.centered = keepFollow || false;
  renderDims();
  loadRegions();
  writeHash();
}

function switchServer(name) {
  S.server = name; S.follow = null; S.centered = false;
  clearTiles();
  renderDims();
  loadRegions(); loadPlayers();
  writeHash();
}

// ------------------------------------------------------------------ Zeichnen

function clearTiles() { tilesEl.replaceChildren(); imgs.clear(); }

let frame = 0;
function render() {
  if (frame) return;
  frame = requestAnimationFrame(() => { frame = 0; draw(); });
}

function draw() {
  const w = view.clientWidth, h = view.clientHeight;
  const ppb = 2 ** S.L;
  const tz = Math.min(0, S.L);
  const level = S.levels[-tz];
  const bpt = TILE * 2 ** -tz;               // Blöcke pro Kachel
  const px = bpt * ppb;                      // Pixel pro Kachel auf dem Bildschirm
  const left = S.cx - w / 2 / ppb, top = S.cz - h / 2 / ppb;
  tilesEl.classList.toggle('pixel', S.L > 0);
  const want = new Set();
  if (level) {
    for (let tx = Math.floor(left / bpt); tx <= Math.floor((left + w / ppb) / bpt); tx++) {
      for (let tzz = Math.floor(top / bpt); tzz <= Math.floor((top + h / ppb) / bpt); tzz++) {
        const v = level.get(tx + ',' + tzz);
        if (v === undefined) continue;
        const key = tz + '/' + tx + '/' + tzz;
        want.add(key);
        let img = imgs.get(key);
        const src = `/map/tile/${encodeURIComponent(S.server)}/${encodeURIComponent(S.dim)}/${tz}/${tx}_${tzz}.png?v=${v}`;
        if (!img) {
          img = new Image();
          img.alt = '';
          img.decoding = 'async';
          img.className = 'loading';
          img.dataset.tries = '0';
          img.onload = () => img.classList.remove('loading');
          img.onerror = () => {
            // 503 = wird gerade gemalt: später nochmal
            const n = +img.dataset.tries + 1;
            img.dataset.tries = String(n);
            if (n <= 40 && imgs.get(key) === img) setTimeout(() => { if (imgs.get(key) === img) img.src = img.dataset.src + '&t=' + n; }, 1500 + n * 250);
          };
          imgs.set(key, img);
          tilesEl.appendChild(img);
        }
        if (img.dataset.src !== src) { img.dataset.src = src; img.src = src; }
        img.style.left = Math.round((tx * bpt - left) * ppb) + 'px';
        img.style.top = Math.round((tzz * bpt - top) * ppb) + 'px';
        img.style.width = img.style.height = Math.ceil(px) + 'px';
      }
    }
  }
  for (const [key, img] of imgs) {
    if (!want.has(key)) { img.remove(); imgs.delete(key); }
  }
  // Spieler
  const here = S.players.filter(p => p.dim === S.dim);
  markersEl.replaceChildren(...here.map(p => {
    const m = document.createElement('div');
    m.className = 'marker' + (S.follow === p.name ? ' followed' : ''); // i18n-ignore
    m.style.left = Math.round((p.x - left) * ppb) + 'px';
    m.style.top = Math.round((p.z - top) * ppb) + 'px';
    const dot = document.createElement('div');
    dot.className = 'dot';
    dot.style.background = `hsl(${hue(p.name)} 60% 45%)`;
    dot.textContent = p.name.replace(/^\./, '')[0]?.toUpperCase() || '?';
    const n = document.createElement('span');
    n.className = 'name';
    n.textContent = p.name;
    m.append(dot, n);
    m.title = `${p.name} · x ${Math.round(p.x)} · y ${p.y} · z ${Math.round(p.z)}`;
    m.onclick = e => { e.stopPropagation(); follow(p.name); };
    return m;
  }));
}

function renderPlayers() {
  const s = current();
  $('pcount').textContent = String(S.players.length);
  const dimLabel = id => (s?.dims.find(d => d.id === id)?.label) || id.replace(/^.*~/, '');
  const list = $('players');
  if (!S.players.length) {
    list.innerHTML = tx('pub.gerade_ist_niemand_auf_diesem');
    return;
  }
  list.replaceChildren(...S.players.map(p => {
    const r = document.createElement('div');
    r.className = 'row';
    const dot = document.createElement('span');
    dot.className = 'dot';
    dot.style.background = `hsl(${hue(p.name)} 60% 45%)`;
    const b = document.createElement('b');
    b.textContent = p.name;
    const where = document.createElement('span');
    where.className = 'where';
    where.textContent = p.dim === S.dim ? Math.round(p.x) + ' / ' + Math.round(p.z) : dimLabel(p.dim);
    r.append(dot, b, where);
    r.onclick = () => follow(p.name);
    return r;
  }));
}

function follow(name) {
  const p = S.players.find(x => x.name === name);
  if (!p) return;
  S.follow = S.follow === name ? null : name;
  if (S.follow) {
    if (p.dim !== S.dim && current()?.dims.some(d => d.id === p.dim)) switchDim(p.dim, true);
    S.cx = p.x; S.cz = p.z;
    if (S.L < 0) S.L = 0;
  }
  writeHash();
  render();
}

function notice(html) {
  const n = $('notice');
  n.classList.toggle('hidden', !html);
  if (html) n.innerHTML = html;
}

// ------------------------------------------------------------------ Bedienung

function zoomAt(delta, mx, my) {
  const L = Math.max(MIN_L, Math.min(MAX_L, S.L + delta));
  if (L === S.L) return;
  const w = view.clientWidth, h = view.clientHeight;
  if (mx === undefined) { mx = w / 2; my = h / 2; }
  const before = 2 ** S.L, after = 2 ** L;
  const bx = S.cx + (mx - w / 2) / before, bz = S.cz + (my - h / 2) / before;
  S.cx = bx - (mx - w / 2) / after;
  S.cz = bz - (my - h / 2) / after;
  S.L = L;
  writeHash();
  render();
}

const pointers = new Map();
let pinch = 0;
view.addEventListener('pointerdown', e => {
  view.setPointerCapture(e.pointerId);
  pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
  view.classList.add('dragging');
  if (pointers.size === 2) {
    const [a, b] = [...pointers.values()];
    pinch = Math.hypot(a.x - b.x, a.y - b.y);
  }
});
view.addEventListener('pointermove', e => {
  const ppb = 2 ** S.L;
  const r = view.getBoundingClientRect();
  $('coords').textContent = `x ${Math.floor(S.cx + (e.clientX - r.left - r.width / 2) / ppb)} · z ${Math.floor(S.cz + (e.clientY - r.top - r.height / 2) / ppb)}`;
  const p = pointers.get(e.pointerId);
  if (!p) return;
  if (pointers.size === 2) {
    p.x = e.clientX; p.y = e.clientY;
    const [a, b] = [...pointers.values()];
    const d = Math.hypot(a.x - b.x, a.y - b.y);
    if (pinch && (d / pinch > 1.5 || d / pinch < 0.66)) {
      zoomAt(d > pinch ? 1 : -1, (a.x + b.x) / 2 - r.left, (a.y + b.y) / 2 - r.top);
      pinch = d;
    }
    return;
  }
  const dx = e.clientX - p.x, dy = e.clientY - p.y;
  p.x = e.clientX; p.y = e.clientY;
  if (dx || dy) {
    S.cx -= dx / ppb; S.cz -= dy / ppb;
    if (S.follow && (Math.abs(dx) + Math.abs(dy) > 2)) S.follow = null;
    writeHash();
    render();
  }
});
const up = e => {
  pointers.delete(e.pointerId);
  if (pointers.size < 2) pinch = 0;
  if (!pointers.size) view.classList.remove('dragging');
};
view.addEventListener('pointerup', up);
view.addEventListener('pointercancel', up);
let wheelAcc = 0;
view.addEventListener('wheel', e => {
  e.preventDefault();
  wheelAcc += e.deltaY;
  if (Math.abs(wheelAcc) < 60) return;
  const r = view.getBoundingClientRect();
  zoomAt(wheelAcc < 0 ? 1 : -1, e.clientX - r.left, e.clientY - r.top);
  wheelAcc = 0;
}, { passive: false });
view.addEventListener('dblclick', e => {
  const r = view.getBoundingClientRect();
  zoomAt(e.shiftKey ? -1 : 1, e.clientX - r.left, e.clientY - r.top);
});
view.addEventListener('keydown', e => {
  const step = 120 / 2 ** S.L;
  const k = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[e.key];
  if (k) { S.cx += k[0]; S.cz += k[1]; S.follow = null; writeHash(); render(); e.preventDefault(); }
  if (e.key === '+' || e.key === '=') zoomAt(1);
  if (e.key === '-') zoomAt(-1);
});
$('zin').onclick = () => zoomAt(1);
$('zout').onclick = () => zoomAt(-1);
$('server').onchange = e => switchServer(e.target.value);
$('toggle-players').onclick = () => $('players').classList.toggle('hidden');
window.addEventListener('resize', render);
window.addEventListener('hashchange', () => {
  const h = readHash();
  if (h.server && h.server !== S.server && S.servers.some(s => s.name === h.server)) { $('server').value = h.server; switchServer(h.server); }
});

// ------------------------------------------------------------------ Start

(async () => {
  Object.assign(S, readHash());
  if (readHash().cx !== undefined) S.centered = true;
  if (window.innerWidth > 900) $('players').classList.remove('hidden');
  try {
    if (!(await loadServers())) return;
  } catch (e) { notice(tx('pub.karte_nicht_erreichbar', { message: esc(e.message) })); return; }
  await loadPlayers();
  await loadRegions();
  setInterval(loadPlayers, 3000);
  setInterval(loadRegions, 60000);
  setInterval(() => loadServers().catch(() => {}), 60000);
  view.focus();
})();
