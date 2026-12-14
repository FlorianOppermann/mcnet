'use strict';
/* mcnet Dashboard – ohne Framework, ohne externe Abhängigkeiten. */

const PREFIX = '<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> '; // i18n-ignore (Markenname)
const S = { me: null, meta: null, servers: [], host: {}, seq: 0, timers: [], feed: [], feedOpen: false };

// ------------------------------------------------------------------ Sprache

/* Texte kommen aus /i18n.js (lang/<sprache>.properties, Schlüssel dash.*). */
const I18N = window.MCNET_I18N || { lang: 'de', texts: {} };
document.documentElement.lang = I18N.lang;
/** Dezimaltrennzeichen der Sprache (1,5 GB / 1.5 GB). */
const DEC = I18N.lang === 'de' ? ',' : '.';

/** Text zum Schlüssel; Platzhalter {name} aus vars. */
function tx(key, vars) {
  let s = I18N.texts[key];
  if (s == null) return key;
  if (vars) s = s.replace(/\{(\w+)\}/g, (m, k) => (k in vars ? String(vars[k]) : m));
  return s;
}

// ------------------------------------------------------------------ Helfer

function h(tag, attrs, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'value') el.value = v;
    else if (k === 'checked') el.checked = !!v;
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const c of kids.flat()) {
    if (c == null || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

const app = () => document.getElementById('app');

function toast(text, kind) {
  const t = h('div', { class: 'toast ' + (kind || '') }, text instanceof Node ? text : String(text));
  document.getElementById('toasts').append(t);
  setTimeout(() => t.remove(), kind === 'err' ? 8000 : 4500);
}

async function api(path, opts = {}) {
  const init = { method: opts.method || 'GET', credentials: 'same-origin', headers: {} };
  if (init.method !== 'GET') init.headers['X-Mcnet'] = '1';
  if (opts.json !== undefined) {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(opts.json);
  } else if (opts.body !== undefined) {
    init.body = opts.body;
  }
  const r = await fetch(path, init);
  let data = null;
  const ct = r.headers.get('content-type') || '';
  if (ct.includes('json')) data = await r.json();
  if (r.status === 401) { showLogin(); throw new Error(tx('dash.bitte_anmelden')); }
  if (!r.ok) throw new Error((data && data.error) || ('HTTP ' + r.status));
  return data;
}

async function action(name, params) {
  const r = await api('/api/action', { method: 'POST', json: Object.assign({ action: name }, params || {}) });
  setTimeout(pollFeed, 300);
  return r.data;
}

/** /mc-Befehl ausführen; Rückmeldungen erscheinen im Meldungs-Feed. */
async function cmd(...args) {
  try {
    await action('cmd', { args: args.map(String) });
  } catch (e) { toast(e.message, 'err'); }
  setTimeout(pollFeed, 900);
  setTimeout(refreshServers, 1500);
}

function fmtMb(mb) { return mb == null ? '–' : (mb / 1024).toFixed(1).replace('.', DEC) + ' GB'; }
function fmtSize(b) {
  if (b < 1024) return b + ' B';
  if (b < 1048576) return (b / 1024).toFixed(0) + ' KB';
  if (b < 1073741824) return (b / 1048576).toFixed(1).replace('.', DEC) + ' MB';
  return (b / 1073741824).toFixed(2).replace('.', DEC) + ' GB';
}
function stripAnsi(s) { return s.replace(/\x1b\[[0-9;]*[A-Za-z]/g, ''); }
function clearTimers() { S.timers.forEach(clearInterval); S.timers = []; }
function every(ms, fn) { S.timers.push(setInterval(fn, ms)); }

function ask(title, fields, okText) {
  return new Promise(resolve => {
    const inputs = {};
    const d = h('dialog', {},
      h('h3', {}, title),
      ...fields.map(f => {
        let el;
        if (f.type === 'select') el = h('select', {}, f.options.map(o => Array.isArray(o) ? h('option', { value: o[0] }, o[1]) : h('option', { value: o }, o)));
        else if (f.type === 'checkbox') return h('label', { class: 'switch' }, inputs[f.key] = h('input', { type: 'checkbox' }), f.label);
        else el = h('input', { type: f.type || 'text', value: f.value || '', placeholder: f.placeholder || '' });
        inputs[f.key] = el;
        return h('div', {}, h('label', {}, f.label), el);
      }),
      h('div', { class: 'row', style: null }, h('div', { class: 'grow' }),
        h('button', { class: 'btn', onclick: () => { d.close(); resolve(null); } }, tx('dash.abbrechen')),
        h('button', { class: 'btn primary', onclick: () => {
          const v = {};
          for (const [k, el] of Object.entries(inputs)) v[k] = el.type === 'checkbox' ? el.checked : el.value.trim();
          d.close(); resolve(v);
        } }, okText || 'OK')));
    d.addEventListener('close', () => { setTimeout(() => d.remove(), 50); resolve(null); });
    document.body.append(d);
    d.showModal();
    const first = d.querySelector('input,select');
    if (first) first.focus();
  });
}

function confirmBox(text, okText) {
  return ask(text, [], okText || tx('dash.ja')).then(v => v !== null);
}

// ------------------------------------------------------------------ MiniMessage → DOM

const MM_COLORS = ['black', 'dark_blue', 'dark_green', 'dark_aqua', 'dark_red', 'dark_purple', 'gold', 'gray',
  'dark_gray', 'blue', 'green', 'aqua', 'red', 'light_purple', 'yellow', 'white'];
const MM_DECO = { b: 'b', bold: 'b', i: 'i', italic: 'i', em: 'i', u: 'u', underlined: 'u', st: 'st', strikethrough: 'st' };

function splitArgs(s) {
  const out = []; let cur = ''; let q = null;
  for (const ch of s) {
    if (q) { if (ch === q) q = null; else cur += ch; }
    else if (ch === "'" || ch === '"') q = ch;
    else if (ch === ':') { out.push(cur); cur = ''; }
    else cur += ch;
  }
  out.push(cur);
  return out;
}

function mm(text) {
  const root = h('span');
  const stack = [{ name: null, el: root }];
  let buf = '';
  const flush = () => { if (buf) { stack[stack.length - 1].el.append(buf); buf = ''; } };
  let i = 0;
  while (i < text.length) {
    const c = text[i];
    if (c === '\\' && (text[i + 1] === '<' || text[i + 1] === '\\')) { buf += text[i + 1]; i += 2; continue; }
    if (c === '<') {
      let j = i + 1; let q = null;
      while (j < text.length) {
        const cj = text[j];
        if (q) { if (cj === q) q = null; } else if (cj === "'" || cj === '"') q = cj; else if (cj === '>') break;
        j++;
      }
      if (j >= text.length) { buf += c; i++; continue; }
      const inner = text.slice(i + 1, j);
      i = j + 1;
      flush();
      if (inner.startsWith('/')) {
        const name = inner.slice(1).split(':')[0];
        for (let k = stack.length - 1; k > 0; k--) {
          if (stack[k].name === name) { stack.length = k; break; }
        }
        continue;
      }
      const args = splitArgs(inner);
      const name = args[0];
      if (name === 'newline' || name === 'br') { stack[stack.length - 1].el.append(h('br')); continue; }
      let el = null;
      if (MM_COLORS.includes(name)) el = h('span', { class: 'mm-' + name });
      else if (/^#[0-9a-fA-F]{6}$/.test(name)) { el = h('span'); el.style.color = name; }
      else if (name === 'color' && args[1]) { el = h('span', { class: MM_COLORS.includes(args[1]) ? 'mm-' + args[1] : '' }); }
      else if (MM_DECO[name]) el = h('span', { class: 'mm-' + MM_DECO[name] });
      else if (name === 'click') {
        const kind = args[1]; const value = args.slice(2).join(':');
        if (kind === 'open_url' && /^https?:\/\//.test(value)) el = h('a', { href: value, target: '_blank', rel: 'noopener' });
        else el = h('span', { class: 'mm-click', title: value, onclick: () => clickCommand(kind, value) });
      } else if (name === 'hover') {
        el = h('span', { title: (args.slice(2).join(':') || '').replace(/<[^>]*>/g, '') });
      } else {
        el = h('span'); // unbekannt (gradient, reset …) → ignorieren
      }
      stack[stack.length - 1].el.append(el);
      stack.push({ name, el });
      continue;
    }
    buf += c; i++;
  }
  flush();
  return root;
}

function clickCommand(kind, value) {
  if (kind === 'run_command' && value.startsWith('/mc ')) {
    const args = value.slice(4).trim().split(/\s+/);
    if (args[0] === 'join' && args[1]) { location.hash = '#/server/' + args[1]; return; }
    cmd(...args);
  } else if (kind === 'suggest_command' || kind === 'run_command') {
    openFeed(value.startsWith('/mc ') ? value.slice(4) : value.replace(/^\//, ''));
  }
}

// ------------------------------------------------------------------ Login

function showLogin(tab) {
  clearTimers();
  S.me = null;
  const err = h('div', { class: 'err' });
  const name = h('input', { autocomplete: 'username', placeholder: tx('dash.minecraft_name') });
  const pw = h('input', { type: 'password', autocomplete: 'current-password', placeholder: tx('dash.passwort') });
  const code = h('input', { placeholder: tx('dash.z_b_k7qf_9xpm'), autocomplete: 'one-time-code' });
  const pw1 = h('input', { type: 'password', autocomplete: 'new-password', placeholder: tx('dash.mind_8_zeichen') });
  const pw2 = h('input', { type: 'password', autocomplete: 'new-password' });
  const isReg = tab === 'register';
  const loginForm = h('form', { class: isReg ? 'hidden' : '', onsubmit: async e => {
    e.preventDefault(); err.textContent = '';
    try { await api('/api/login', { method: 'POST', json: { name: name.value, password: pw.value } }); start(); }
    catch (ex) { err.textContent = ex.message; }
  } }, h('label', {}, tx('dash.minecraft_name')), name, h('label', {}, tx('dash.passwort')), pw,
    h('div', { class: 'row', style: null }, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.anmelden'))));
  const regForm = h('form', { class: isReg ? '' : 'hidden', onsubmit: async e => {
    e.preventDefault(); err.textContent = '';
    if (pw1.value !== pw2.value) { err.textContent = tx('dash.passwoerter_stimmen_nicht_ueberein'); return; }
    try { await api('/api/register', { method: 'POST', json: { code: code.value, password: pw1.value } }); start(); }
    catch (ex) { err.textContent = ex.message; }
  } }, h('p', { class: 'muted small' }, tx('dash.gib_im_spiel_mc_web'),
      tx('dash.konto_gehoert_dann_zu_deinem')),
    h('label', {}, tx('dash.code_aus_dem_spiel')), code, h('label', {}, tx('dash.neues_passwort')), pw1,
    h('label', {}, tx('dash.passwort_wiederholen')), pw2,
    h('div', { class: 'row' }, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.konto_erstellen'))));
  const t1 = h('button', { class: isReg ? '' : 'on', type: 'button', onclick: () => showLogin('login') }, tx('dash.anmelden'));
  const t2 = h('button', { class: isReg ? 'on' : '', type: 'button', onclick: () => showLogin('register') }, tx('dash.konto_erstellen'));
  app().replaceChildren(h('div', { class: 'login' }, h('div', { class: 'card' },
    h('div', { class: 'logo' }, h('span', { class: 'block' }), 'mcnet'),
    h('div', { class: 'tabs' }, t1, t2), loginForm, regForm, err)));
  (isReg ? code : name).focus();
}

// ------------------------------------------------------------------ Gerüst

function nav(href, label) {
  const on = location.hash === href || (href !== '#/' && location.hash.startsWith(href));
  return h('a', { class: 'nav' + (on || (href === '#/' && (location.hash === '' || location.hash.startsWith('#/server'))) ? ' on' : ''), href }, label);
}

function shell(content) {
  const feed = feedBox();
  app().replaceChildren(h('div', { class: 'shell' },
    h('aside', { class: 'side' },
      h('div', { class: 'logo' }, h('span', { class: 'block' }), 'mcnet'),
      nav('#/', tx('dash.server')), nav('#/create', tx('dash.neuer_server_2')), nav('#/templates', tx('dash.vorlagen')),
      nav('#/stats', tx('dash.statistik')), nav('#/perf', tx('dash.leistung')), nav('#/moderation', tx('dash.moderation')), nav('#/audit', tx('dash.protokoll')),
      h('a', { class: 'nav', href: '/map/', target: '_blank', rel: 'noopener' }, tx('dash.karte')),
      nav('#/packs', tx('dash.pakete')), nav('#/backups', tx('dash.backups')), nav('#/settings', tx('dash.einstellungen')), nav('#/nodes', tx('dash.knoten_2')), nav('#/setup', tx('dash.einrichtung')),
      h('div', { class: 'grow' }),
      h('div', { class: 'me' }, tx('dash.angemeldet_als'), h('b', {}, S.me), h('br'), langPicker(), h('br'),
        h('a', { href: '#', onclick: async e => { e.preventDefault(); await api('/api/logout', { method: 'POST' }); showLogin(); } }, tx('dash.abmelden')))),
    h('main', { class: 'main' }, content)), feed);
}

/** Sprache fürs eigene Dashboard-Konto (leer = wie der Browser). */
function langPicker() {
  const sel = h('select', { class: 'langsel', 'aria-label': tx('dash.language'), onchange: async () => {
    try {
      await api('/api/lang', { method: 'POST', json: { lang: sel.value } });
      location.reload();
    } catch (e) { toast(e.message, 'err'); }
  } });
  const name = l => { try { return new Intl.DisplayNames([l], { type: 'language' }).of(l); } catch (e) { return l; } };
  api('/api/lang').then(r => {
    sel.replaceChildren(h('option', { value: '' }, tx('dash.language_auto')),
      ...r.languages.map(l => h('option', { value: l }, name(l))));
    sel.value = r.chosen || '';
  }).catch(() => { /* ohne Auswahl weiter */ });
  return sel;
}

// ------------------------------------------------------------------ Feed

let feedEls = null;
let unread = 0;
function feedBox() {
  const msgs = h('div', { class: 'msgs' });
  const input = h('input', { placeholder: tx('dash.mc_befehl_z_b_list') });
  const badge = h('span', { class: 'muted small' }, unread ? tx('dash.neu', { unread }) : '/mc');
  const box = h('div', { class: 'feed' + (S.feedOpen ? ' open' : '') },
    h('div', { class: 'head', onclick: () => {
      S.feedOpen = !S.feedOpen; box.classList.toggle('open', S.feedOpen);
      unread = 0; badge.textContent = '/mc'; msgs.scrollTop = msgs.scrollHeight;
    } }, h('span', {}, tx('dash.meldungen_befehle')), badge),
    h('div', { class: 'body' }, msgs, h('form', { onsubmit: e => {
      e.preventDefault();
      const v = input.value.trim().replace(/^\/?mc\s+/, '');
      if (!v) return;
      input.value = '';
      cmd(...v.split(/\s+/));
    } }, input, h('button', { class: 'btn', type: 'submit' }, tx('dash.ausfuehren')))));
  feedEls = { box, msgs, input, badge };
  for (const m of S.feed) msgs.append(h('div', {}, mm(m)));
  msgs.scrollTop = msgs.scrollHeight;
  return box;
}

function openFeed(prefill) {
  S.feedOpen = true;
  unread = 0;
  if (feedEls) {
    feedEls.box.classList.add('open');
    if (prefill != null) { feedEls.input.value = prefill; feedEls.input.focus(); }
  }
}

async function pollFeed() {
  if (!S.me) return;
  try {
    const r = await api('/api/feed?after=' + S.seq);
    for (const m of r.messages) {
      S.seq = Math.max(S.seq, m.seq);
      S.feed.push(m.text.replace(PREFIX, ''));
      if (S.feed.length > 200) S.feed.shift();
      if (feedEls) { feedEls.msgs.append(h('div', {}, mm(m.text.replace(PREFIX, '')))); feedEls.msgs.scrollTop = feedEls.msgs.scrollHeight; }
      const body = m.text.replace(PREFIX, '');
      // Einblendung nur für Erfolg/Fehler – Listen & Infos landen im Meldungsfeld
      if (body.startsWith('<red>')) toast(mm(body), 'err');
      else if (body.startsWith('<green>')) toast(mm(body), 'ok');
      else if (!S.feedOpen) unread++;
    }
    S.seq = Math.max(S.seq, r.seq);
    if (feedEls) feedEls.badge.textContent = unread ? tx('dash.neu', { unread }) : '/mc';
  } catch (e) { /* still */ }
}

// ------------------------------------------------------------------ Daten

async function refreshServers() {
  try {
    const d = await action('servers');
    S.servers = d.servers;
    S.host = d;
    if (S.onServers) S.onServers();
  } catch (e) { /* Login-Wechsel o. Ä. */ }
}

function statusOf(s) { return s.status === 'running' ? tx('dash.laeuft') : s.status === 'starting' ? tx('dash.startet_2')
  : s.status === 'busy' ? tx('dash.beschaeftigt') : tx('dash.schlaeft'); }

// ------------------------------------------------------------------ Seiten

function pageServers() {
  const grid = h('div', { class: 'grid' });
  const summary = h('div', { class: 'row' });
  const banner = h('div');
  const render = () => {
    const host = S.host;
    const nm = host.networkMaintenance;
    banner.replaceChildren(nm ? h('div', { class: 'card highlight row spread' },
      h('div', {}, h('b', {}, tx('dash.wartung')), tx('dash.netzwerk_ist_gesperrt_nur_admins', { untilText: nm.untilText, value: (nm.reason ? ' – ' + nm.reason : '') })),
      h('button', { class: 'btn', onclick: () => cmd('maintenance', 'off') }, tx('dash.wartung_beenden'))) : '');
    const run = S.servers.filter(s => s.status === 'running').length;
    const used = host.hostTotalMb ? host.hostTotalMb - host.hostFreeMb : null;
    const pct = used != null ? Math.round(used / host.hostTotalMb * 100) : 0;
    summary.replaceChildren(
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.spieler_online')), h('b', {}, host.online ?? 0)),
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.server_laufen')), h('b', {}, run + ' / ' + S.servers.length)),
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.ram_hetzner_frei')),
        h('b', {}, fmtMb(host.hostFreeMb)),
        (() => { const b = h('div', { class: 'bar' + (pct > 90 ? ' bad' : pct > 75 ? ' warn' : '') }, h('div')); b.firstChild.style.width = pct + '%'; return b; })()));
    grid.replaceChildren(...S.servers.map(serverCard));
    if (!S.servers.length) grid.append(h('div', { class: 'card muted' }, tx('dash.noch_keine_server'), h('a', { href: '#/create' }, tx('dash.jetzt_einen_erstellen'))));
  };
  S.onServers = render;
  render();
  refreshServers();
  every(5000, refreshServers);
  return [h('div', { class: 'row spread' }, h('div', {}, h('h1', {}, tx('dash.server')), h('div', { class: 'sub' }, tx('dash.alle_server_im_netzwerk'))),
    h('div', { class: 'row' }, h('button', { class: 'btn', onclick: () => { cmd('update'); openFeed(); } }, tx('dash.updates_pruefen')),
      h('a', { class: 'btn primary', href: '#/create' }, tx('dash.neuer_server')))), setupBanner(), banner, summary, h('h2', {}, ''), grid];
}

function serverCard(s) {
  const running = s.status === 'running';
  const pct = s.limitMb ? Math.round(s.memMb / s.limitMb * 100) : 0;
  const bar = h('div', { class: 'bar' + (pct > 90 ? ' bad' : pct > 75 ? ' warn' : '') }, h('div'));
  bar.firstChild.style.width = pct + '%';
  return h('div', { class: 'card server-card' },
    h('div', { class: 'row spread' },
      h('div', { class: 'row' }, h('span', { class: 'dot ' + s.status }), h('h3', {}, h('a', { href: '#/server/' + s.name, class: '' }, s.name))),
      h('div', { class: 'row' },
        s.maintenance ? h('span', { class: 'badge bad', title: tx('dash.wartung_2', { untilText: s.maintenance.untilText, value: (s.maintenance.reason ? ' – ' + s.maintenance.reason : '') }) }, tx('dash.wartung_3')) : null,
        s.livemap ? h('a', { class: 'badge', href: '/map/#' + s.name, target: '_blank', rel: 'noopener', title: tx('dash.live_karte_oeffnen') }, tx('dash.karte_2')) : null,
        s.update ? h('span', { class: 'badge warn', title: s.updateFrom + ' → ' + s.update }, tx('dash.update')) : null,
        s.playerServer ? h('span', { class: 'badge', title: tx('dash.spieler_server_von', { owner: s.owner }) }, s.access === 'private' ? tx('dash.badge_private') : tx('dash.spieler')) : null,
        s.node && s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null,
        s.alwaysOn ? h('span', { class: 'badge on' }, tx('dash.immer_an')) : null,
        s.pregen ? h('span', { class: 'badge warn', title: tx('dash.gesperrt_bis_welt_vorgeneriert_ist') }, tx('dash.badge_pregen')) : null,
        s.directOnly ? h('span', { class: 'badge warn', title: tx('dash.laeuft_ohne_proxy_spieler_verbinden', { direct: s.direct }) }, tx('dash.badge_direct')) : null)),
    h('div', { class: 'meta' },
      typeText(s) + ' · ' + s.ram + ' · ' + statusOf(s)
        + (running ? tx('dash.spieler_2', { players: s.players }) : ''),
      running && s.limitMb ? h('div', { class: 'small' }, 'RAM ' + fmtMb(s.memMb) + ' / ' + fmtMb(s.limitMb) + ' · CPU ' + s.cpu + ' %',
        s.tps != null ? h('span', { class: s.tps < 15 ? 'tps bad' : s.tps < 18 ? 'tps warn' : 'tps' }, ' · TPS ' + String(s.tps).replace('.', DEC)) : null) : null,
      running && s.limitMb ? bar : null,
      s.modded || s.directOnly ? h('div', { class: 'small mono' }, s.direct) : null,
      s.pregen ? h('div', { class: 'small' }, tx('dash.vorgenerierung', { text: s.pregen.text }), pregenBar(s.pregen)) : null),
    h('div', { class: 'actions' },
      running ? h('button', { class: 'btn small', onclick: () => cmd('stop', s.name) }, tx('dash.stoppen'))
        : h('button', { class: 'btn small primary', disabled: s.status !== 'sleeping', onclick: () => cmd('start', s.name) }, tx('dash.starten')),
      running ? h('button', { class: 'btn small', onclick: () => cmd('restart', s.name, '30') }, tx('dash.neustart')) : null,
      h('a', { class: 'btn small', href: '#/server/' + s.name + '/console' }, tx('dash.konsole')),
      h('a', { class: 'btn small', href: '#/server/' + s.name + '/files' }, tx('dash.dateien')),
      h('a', { class: 'btn small', href: '#/server/' + s.name }, tx('dash.mehr'))));
}

/** Fortschrittsbalken der Vorgenerierung (Breite per JS – die CSP verbietet style-Attribute). */
function pregenBar(pg) {
  const bar = h('div', { class: 'bar' }, h('div'));
  bar.firstChild.style.width = Math.min(100, pg.percent || 0) + '%';
  bar.style.marginBottom = '10px';
  return bar;
}

/** "paper 1.21.4", "Modpack …", "Eigene Jar (Vanilla) 26.4" */
function typeText(s) {
  const v = s.versionLabel || s.version;
  if (s.pack) return tx('dash.modpack', { pack: s.pack });
  if (s.software) return tx('dash.eigene_jar', { software: s.software, v });
  return s.type + ' ' + v + (s.experimental ? tx('dash.experimental') : '');
}

// ---------- Server-Detail

function pageServer(name, tab) {
  tab = tab || 'overview';
  const head = h('div');
  const body = h('div');
  const tabs = [['overview', tx('dash.uebersicht')], ['console', tx('dash.konsole')], ['files', tx('dash.dateien')], ['plugins', tx('dash.plugins_mods')], ['rules', tx('dash.rules.tab')], ['perf', tx('dash.leistung')], ['modpack', tx('dash.modpack_2')], ['backups', tx('dash.backups')], ['actions', tx('dash.aktionen')]];
  const renderHead = () => {
    const s = S.servers.find(x => x.name === name);
    if (!s) { head.replaceChildren(h('h1', {}, name), h('div', { class: 'sub' }, tx('dash.laedt_oder_gibt_es_nicht'))); return; }
    const running = s.status === 'running';
    head.replaceChildren(
      h('div', { class: 'row spread' },
        h('div', {}, h('div', { class: 'row' }, h('span', { class: 'dot ' + s.status }), h('h1', {}, s.name),
          s.node && s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null),
          h('div', { class: 'sub' }, typeText(s) + ' · ' + s.ram + ' · ' + statusOf(s)
            + (running ? tx('dash.spieler_2', { players: s.players }) : ''))),
        h('div', { class: 'row' },
          running ? h('button', { class: 'btn', onclick: () => cmd('stop', name) }, tx('dash.stoppen'))
            : h('button', { class: 'btn primary', disabled: s.status !== 'sleeping', onclick: () => cmd('start', name) }, tx('dash.starten')),
          running ? h('button', { class: 'btn', onclick: () => cmd('restart', name, '30') }, tx('dash.neustart_30_s')) : null)),
      h('div', { class: 'tabs' }, tabs.filter(([id]) => id !== 'modpack' || ['fabric', 'neoforge', 'forge'].includes(s.type)).map(([id, label]) =>
        h('button', { class: id === tab ? 'on' : '', onclick: () => { location.hash = '#/server/' + name + '/' + id; } }, label))));
  };
  S.onServers = renderHead;
  renderHead();
  refreshServers();
  every(5000, refreshServers);
  const views = { overview: tabOverview, console: tabConsole, files: tabFiles, plugins: tabPlugins, rules: tabRules, perf: tabPerf, modpack: tabModpack, backups: tabBackups, actions: tabActions };
  body.append(...[].concat((views[tab] || tabOverview)(name)));
  return [head, body];
}

function tabOverview(name) {
  const box = h('div', { class: 'grid' });
  const render = () => {
    const s = S.servers.find(x => x.name === name);
    if (!s) return;
    box.replaceChildren(...[
      s.update ? h('div', { class: 'card highlight' }, h('h3', {}, tx('dash.update_verfuegbar')),
        h('p', { class: 'muted' }, s.updateFrom + ' → ' + s.update + (s.status === 'running' ? tx('dash.server_wird_dafuer_kurz_neu') : '')),
        h('button', { class: 'btn primary', onclick: async () => {
          const msg = s.type === 'modpack' ? tx('dash.modpack_von_auf_aktualisieren_mods', { name, update: s.update })
            : tx('dash.auf_minecraft_aktualisieren_welt_wird', { name, update: s.update });
          if (await confirmBox(msg, tx('dash.aktualisieren'))) { cmd('update', name, 'confirm'); openFeed(); }
        } }, tx('dash.jetzt_aktualisieren'))) : null,
      s.pregen ? h('div', { class: 'card highlight' }, h('h3', {}, tx('dash.welt_wird_vorgeneriert')),
        h('p', { class: 'muted' }, tx('dash.server_ist_gesperrt_bis_alles', { text: s.pregen.text })),
        pregenBar(s.pregen),
        h('button', { class: 'btn small', onclick: async () => { if (await confirmBox(tx('dash.vorgenerierung_von_abbrechen_rest_welt', { name }), tx('dash.abbrechen'))) cmd('pregen', name, 'stop'); } }, tx('dash.abbrechen'))) : null,
      h('div', { class: 'card' }, h('h3', {}, tx('dash.verbinden')),
        h('p', { class: 'muted' }, s.directOnly ? tx('dash.laeuft_ohne_proxy_im_mehrspieler', { software: s.software })
          : s.modded ? tx('dash.mod_server_direkt_verbinden_mit') : tx('dash.in_lobby_ueber_den_kompass')),
        h('div', { class: 'mono' }, s.direct || ('/mc join ' + s.name))),
      h('div', { class: 'card' }, h('h3', {}, tx('dash.immer_an_2')),
        h('p', { class: 'muted' }, tx('dash.kein_schlafmodus_startet_nach_absturz')),
        h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: s.alwaysOn,
          onchange: e => cmd('always', name, e.target.checked ? 'on' : 'off') }), s.alwaysOn ? tx('dash.an') : tx('dash.aus_2'))),
      h('div', { class: 'card' }, h('h3', {}, tx('dash.op_geben')),
        h('p', { class: 'muted' }, tx('dash.nur_wenn_server_laeuft')),
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask(tx('dash.op_auf', { name }), [{ key: 'p', label: tx('dash.spielername') }]);
          if (v && v.p) cmd('op', name, v.p);
        } }, tx('dash.spieler_auswaehlen'))),
      s.playerServer ? h('div', { class: 'card' }, h('h3', {}, tx('dash.spieler_server')),
        h('p', { class: 'muted' }, tx('dash.gehoert', { owner: s.owner, value: (s.access === 'private' ? tx('dash.badge_private') : tx('dash.badge_open')), value2: (s.members && s.members.length ? tx('dash.eingeladen', { join: s.members.join(', ') }) : '') })),
        h('div', { class: 'row' },
          h('button', { class: 'btn small', onclick: () => cmd('access', name, s.access === 'private' ? 'open' : 'private') }, s.access === 'private' ? tx('dash.oeffnen') : tx('dash.privat_machen')),
          h('button', { class: 'btn small', onclick: async () => {
            const v = await ask(tx('dash.spieler_einladen'), [{ key: 'p', label: tx('dash.spielername') }], tx('dash.einladen'));
            if (v && v.p) cmd('access', name, 'add', v.p);
          } }, tx('dash.einladen_2')))) : null,
      h('div', { class: 'card' }, h('h3', {}, tx('dash.details')),
        h('div', { class: 'muted small' }, tx('dash.erstellt_von', { owner: s.owner })),
        s.tps != null ? h('div', { class: 'muted small' }, 'TPS ' + String(s.tps).replace('.', DEC)) : null,
        s.packVersion ? h('div', { class: 'muted small' }, tx('dash.pack_version', { packVersion: s.packVersion })) : null,
        h('div', { class: 'muted small' }, tx('dash.knoten', { value: (s.node === 'local' || !s.node ? 'Hetzner' : s.node) })),
        h('button', { class: 'btn small', onclick: () => cmd('info', name) }, tx('dash.alle_infos_im_feed')))].filter(Boolean));
  };
  const prev = S.onServers;
  S.onServers = () => { prev && prev(); render(); };
  render();
  return box;
}

function tabConsole(name) {
  const out = h('div', { class: 'console' }, tx('dash.lade_log'));
  const input = h('input', { placeholder: tx('dash.befehl_an_den_server_per') });
  let stick = true;
  out.addEventListener('scroll', () => { stick = out.scrollTop + out.clientHeight >= out.scrollHeight - 30; });
  let extra = [];
  const load = async () => {
    try {
      const r = await api('/api/logs?server=' + encodeURIComponent(name) + '&lines=400');
      out.replaceChildren(stripAnsi(r.text), ...extra.map(e => h('div', { class: 'out' }, e)));
      if (stick) out.scrollTop = out.scrollHeight;
    } catch (e) { out.textContent = e.message; }
  };
  load();
  every(3000, load);
  const form = h('form', { class: 'row cmdline', onsubmit: async e => {
    e.preventDefault();
    const c = input.value.trim();
    if (!c) return;
    input.value = '';
    try {
      const r = await api('/api/console', { method: 'POST', json: { server: name, command: c } });
      extra.push('> ' + c + (r.output ? '\n' + stripAnsi(r.output).replace(/§./g, '') : ''));
      if (extra.length > 30) extra = extra.slice(-30);
      stick = true;
      load();
    } catch (ex) { toast(ex.message, 'err'); }
  } }, input, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.senden')));
  return [out, form];
}

const TEXT_EXT = /\.(txt|yml|yaml|json|json5|properties|toml|cfg|conf|ini|log|md|mcmeta|sk|js|snbt|csv|xml|lang|txt)$/i;

function tabFiles(name) {
  const wrap = h('div');
  let path = '';
  const join = (a, b) => (a ? a + '/' : '') + b;
  const load = async () => {
    wrap.replaceChildren(h('div', { class: 'muted' }, tx('dash.lade')));
    let r;
    try { r = await api('/api/files?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(path)); }
    catch (e) { wrap.replaceChildren(h('div', { class: 'err' }, e.message)); return; }
    const parts = path ? path.split('/') : [];
    const crumbs = h('div', { class: 'crumbs' }, h('a', { onclick: () => { path = ''; load(); } }, name));
    parts.forEach((p, i) => crumbs.append(' / ', h('a', { onclick: () => { path = parts.slice(0, i + 1).join('/'); load(); } }, p)));
    const fileInput = h('input', { type: 'file', multiple: true, class: 'hidden', onchange: async () => {
      for (const f of fileInput.files) await upload('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)), f);
      load();
    } });
    const rows = r.files.map(f => h('tr', {},
      h('td', { class: 'name', onclick: () => {
        if (f.dir) { path = join(path, f.name); load(); }
        else if (TEXT_EXT.test(f.name) && f.size < 2 * 1048576) edit(join(path, f.name));
        else location.href = '/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)) + '&download=1';
      } }, (f.dir ? '📁 ' : '📄 ') + f.name),
      h('td', { class: 'num' }, f.dir ? '' : fmtSize(f.size)),
      h('td', { class: 'num' },
        f.dir ? null : h('a', { class: 'btn small', href: '/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)) + '&download=1' }, tx('dash.laden')), ' ',
        h('button', { class: 'btn small danger', onclick: async () => {
          if (!await confirmBox((f.dir ? tx('dash.ordner') : tx('dash.datei')) + f.name + tx('dash.loeschen'), tx('dash.loeschen_2'))) return;
          try { await api('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)), { method: 'DELETE' }); load(); }
          catch (e) { toast(e.message, 'err'); }
        } }, tx('dash.loeschen_2')))));
    wrap.replaceChildren(
      h('div', { class: 'row spread' }, crumbs, h('div', { class: 'row' },
        r.running ? h('span', { class: 'muted small' }, tx('dash.server_laeuft_aenderungen_wirken_nach')) : null,
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask(tx('dash.neue_datei_in', { path }), [{ key: 'n', label: tx('dash.dateiname'), placeholder: tx('dash.z_b_config_yml') }], tx('dash.anlegen'));
          if (v && v.n) { await upload('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, v.n)), new Blob([''])); load(); }
        } }, tx('dash.neue_datei')),
        h('button', { class: 'btn primary', onclick: () => fileInput.click() }, tx('dash.hochladen')), fileInput)),
      h('div', { class: 'card' }, h('table', { class: 'files' }, h('tbody', {}, rows.length ? rows : h('tr', {}, h('td', { class: 'muted' }, tx('dash.leer')))))));
  };
  const edit = async file => {
    let r;
    try { r = await api('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(file)); }
    catch (e) { toast(e.message, 'err'); return; }
    const ta = h('textarea', { class: 'editor', spellcheck: 'false' });
    ta.value = r.text;
    wrap.replaceChildren(h('div', { class: 'row spread' }, h('b', { class: 'mono' }, file), h('div', { class: 'row' },
      h('button', { class: 'btn', onclick: load }, tx('dash.zurueck')),
      h('button', { class: 'btn primary', onclick: async () => {
        try { await upload('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(file), new Blob([ta.value])); toast(tx('dash.gespeichert'), 'ok'); }
        catch (e) { toast(e.message, 'err'); }
      } }, tx('dash.speichern')))), ta);
  };
  load();
  return wrap;
}

/** Upload mit Fortschritt (XHR, weil fetch keinen Upload-Fortschritt kennt). */
function upload(url, blob) {
  return new Promise((resolve, reject) => {
    const bar = h('div', { class: 'progress' }, h('div'));
    const t = h('div', { class: 'toast' }, tx('dash.lade_hoch'), bar);
    if (blob.size > 200000) document.getElementById('toasts').append(t);
    const x = new XMLHttpRequest();
    x.open('PUT', url);
    x.setRequestHeader('X-Mcnet', '1');
    x.upload.onprogress = e => { if (e.lengthComputable) bar.firstChild.style.width = Math.round(e.loaded / e.total * 100) + '%'; };
    x.onload = () => {
      t.remove();
      if (x.status === 401) { showLogin(); reject(new Error(tx('dash.bitte_anmelden'))); return; }
      if (x.status >= 200 && x.status < 300) { let d = null; try { d = JSON.parse(x.responseText); } catch (e) { } resolve(d); }
      else { let m = 'HTTP ' + x.status; try { m = JSON.parse(x.responseText).error || m; } catch (e) { } toast(m, 'err'); reject(new Error(m)); }
    };
    x.onerror = () => { t.remove(); toast(tx('dash.upload_fehlgeschlagen'), 'err'); reject(new Error(tx('dash.upload_fehlgeschlagen'))); };
    x.send(blob);
  });
}

function packCards(name, reloadFiles) {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt_pakete')));
  const load = async () => {
    let d;
    try { d = await api('/api/packs?server=' + encodeURIComponent(name)); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    if (!d.platform) { box.replaceChildren(); return; }
    box.replaceChildren(
      h('div', { class: 'row spread' }, h('h2', {}, tx('dash.pakete')), h('a', { href: '#/packs', class: 'btn small' }, tx('dash.eigene_pakete'))),
      h('div', { class: 'grid' }, d.packs.map(p => h('div', { class: 'card pack' + (p.enabled ? ' on' : '') },
        h('div', { class: 'row spread' }, h('h3', {}, p.name),
          h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: p.enabled, disabled: !p.here.length && !p.enabled, onchange: async e => {
            await cmd('packs', name, e.target.checked ? 'on' : 'off', p.id);
            setTimeout(() => { load(); if (reloadFiles) reloadFiles(); }, 3500);
          } }))),
        h('div', { class: 'muted small' }, p.description),
        h('div', { class: 'chips' }, p.here.length ? p.here.map(x => h('span', { class: 'chip' + (d.installed[x] ? ' ok' : '') }, x))
          : h('span', { class: 'muted small' }, tx('dash.auf_diesem_server_nichts_noetig')))))),
      h('p', { class: 'muted small' }, tx('dash.pakete_holen_beim_start_neueste', { value: (d.running ? tx('dash.aenderungen_wirken_nach_einem_neustart') : '') })));
  };
  load();
  return box;
}

function tabPlugins(name) {
  const wrap = h('div');
  const results = h('div', { class: 'grid' });
  const load = async () => {
    let d;
    try { d = await action('plugins', { server: name }); } catch (e) { wrap.replaceChildren(h('div', { class: 'err' }, e.message)); return; }
    const q = h('input', { placeholder: tx('dash.auf_modrinth_suchen_z_b', { kind: d.kind }) });
    wrap.replaceChildren(
      h('h2', {}, tx('dash.installiert', { length: d.files.length })),
      h('div', { class: 'card' }, h('table', { class: 'files' }, h('tbody', {},
        d.files.length ? d.files.map(f => h('tr', {}, h('td', { class: 'mono' }, f), h('td', { class: 'num' },
          h('button', { class: 'btn small danger', onclick: async () => { await cmd('plugins', name, 'remove', ...f.split(' ')); setTimeout(load, 800); } }, tx('dash.entfernen')))))
          : h('tr', {}, h('td', { class: 'muted' }, tx('dash.noch_nichts_installiert')))))),
      h('p', { class: 'muted small' }, d.running ? tx('dash.aenderungen_wirken_nach_einem_neustart') : ''),
      h('h2', {}, tx('dash.neu_installieren')),
      h('form', { class: 'row', onsubmit: async e => {
        e.preventDefault();
        if (!q.value.trim()) return;
        results.replaceChildren(h('div', { class: 'muted' }, tx('dash.suche')));
        try {
          const r = await action('pluginsearch', { server: name, query: q.value.trim() });
          results.replaceChildren(...(r.hits.length ? r.hits.map(hit => h('div', { class: 'card' },
            h('h3', {}, hit.title), h('div', { class: 'muted small' }, hit.description),
            h('div', { class: 'row spread' }, h('span', { class: 'muted small' }, tx('dash.k_downloads', { value: Math.round(hit.downloads / 1000) })),
              h('button', { class: 'btn small primary', onclick: async () => { await cmd('plugins', name, 'add', hit.slug); setTimeout(load, 4000); } }, tx('dash.installieren')))))
            : [h('div', { class: 'muted' }, tx('dash.nichts_gefunden_fuer_diese_version'))]));
        } catch (ex) { results.replaceChildren(h('div', { class: 'err' }, ex.message)); }
      } }, q, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.suchen'))),
      h('div', {}, ''), results);
  };
  load();
  return [packCards(name, load), wrap];
}

function pagePacks() {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt')));
  const load = async () => {
    let d;
    try { d = await api('/api/packs'); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const editor = (p) => {
      const name = h('input', { value: p ? p.name : '', placeholder: tx('dash.z_b_survival_basis') });
      const desc = h('input', { value: p ? p.description : '', placeholder: tx('dash.wofuer_ist_paket_optional') });
      const slugs = h('textarea', { rows: 4, placeholder: tx('dash.modrinth_namen_oder_links_je') }, p ? p.items.any.join('\n') : '');
      return h('div', { class: 'card form' },
        h('h3', { class: 'wide' }, p ? tx('dash.paket_bearbeiten', { name: p.name }) : tx('dash.eigenes_paket_anlegen')),
        h('div', {}, h('label', {}, tx('dash.name')), name), h('div', {}, h('label', {}, tx('dash.beschreibung')), desc),
        h('div', { class: 'wide' }, h('label', {}, tx('dash.plugins_mods')), slugs),
        h('p', { class: 'wide muted small' }, tx('dash.mcnet_nimmt_je_server_was')),
        h('div', { class: 'wide row' }, h('button', { class: 'btn primary', onclick: async () => {
          try {
            await api('/api/packs', { method: 'POST', json: { id: p ? p.id : null, name: name.value, description: desc.value, slugs: slugs.value.split(/[\n,]+/) } });
            toast(tx('dash.paket_gespeichert'), 'ok'); load();
          } catch (e) { toast(e.message, 'err'); }
        } }, tx('dash.speichern')),
        p ? h('button', { class: 'btn danger', onclick: async () => {
          if (!await confirmBox(tx('dash.paket_loeschen_auf_servern_bleibt', { name: p.name }), tx('dash.loeschen_2'))) return;
          try { await api('/api/packs', { method: 'POST', json: { op: 'delete', id: p.id } }); load(); } catch (e) { toast(e.message, 'err'); }
        } }, tx('dash.loeschen_2')) : null));
    };
    const pf = { plugin: tx('dash.paper_purpur'), fabric: 'Fabric', neoforge: 'NeoForge', forge: 'Forge' };
    box.replaceChildren(
      h('h2', {}, tx('dash.eingebaut')),
      h('div', { class: 'grid' }, d.packs.filter(p => p.builtin).map(p => h('div', { class: 'card' }, h('h3', {}, p.name),
        h('div', { class: 'muted small' }, p.description),
        ...Object.entries(p.items).map(([k, v]) => h('div', { class: 'small' }, h('b', {}, pf[k] + ': '), v.length ? v.join(', ') : '–'))))),
      h('h2', {}, tx('dash.eigene')),
      ...d.packs.filter(p => !p.builtin).map(p => editor(p)),
      editor(null));
  };
  load();
  return [h('h1', {}, tx('dash.pakete')), h('div', { class: 'sub' }, tx('dash.plugin_mod_buendel_man_je')), box];
}

function tabActions(name) {
  const zip = h('input', { type: 'file', accept: '.zip', class: 'hidden', onchange: async () => {
    const f = zip.files[0];
    if (!f || !await confirmBox(tx('dash.welt_in_durch_ersetzen_alte', { name, name2: f.name }), tx('dash.hochladen'))) return;
    try { await upload('/api/world?server=' + encodeURIComponent(name), f); toast(tx('dash.welt_eingesetzt'), 'ok'); } catch (e) { /* Toast kam schon */ }
  } });
  const card = (title, text, btn) => h('div', { class: 'card' }, h('h3', {}, title), h('p', { class: 'muted' }, text), btn);
  const cur = S.servers.find(x => x.name === name) || {};
  return h('div', { class: 'grid' },
    card(tx('dash.live_karte'), cur.livemap ? tx('dash.karte_ist_an_spieler_finden')
      : tx('dash.draufsicht_welt_mit_spielern_in'),
      cur.livemap ? h('div', { class: 'row' },
        h('a', { class: 'btn', href: '/map/#' + name, target: '_blank', rel: 'noopener' }, tx('dash.oeffnen_2')),
        h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'render'); } }, tx('dash.neu_malen')),
        h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'off'); setTimeout(route, 1200); } }, tx('dash.ausschalten')))
        : h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'on'); setTimeout(route, 1200); } }, tx('dash.karte_einschalten'))),
    card(tx('dash.wartung_3'), cur.maintenance ? tx('dash.in_wartung', { untilText: cur.maintenance.untilText, value: (cur.maintenance.reason ? ' – ' + cur.maintenance.reason : '') })
      : tx('dash.nur_admins_und_moderatoren_duerfen'),
      cur.maintenance ? h('button', { class: 'btn', onclick: () => { cmd('maintenance', name, 'off'); setTimeout(route, 1200); } }, tx('dash.wartung_beenden'))
        : h('button', { class: 'btn', onclick: () => maintenanceDialog(name) }, tx('dash.wartung_starten'))),
    card(tx('dash.klonen'), tx('dash.kopie_samt_welt_unter_neuem'), h('button', { class: 'btn', onclick: async () => {
      const v = await ask(tx('dash.kopie_von', { name }), [{ key: 'n', label: tx('dash.name_kopie') }], tx('dash.klonen'));
      if (v && v.n) cmd('clone', name, v.n.toLowerCase());
    } }, tx('dash.klonen_2'))),
    card(tx('dash.als_vorlage_speichern'), tx('dash.typ_version_optionen_plugins_configs'), h('button', { class: 'btn', onclick: async () => {
      const v = await ask(tx('dash.vorlage_aus', { name }), [{ key: 'n', label: tx('dash.name_vorlage'), value: name }, { key: 'w', type: 'checkbox', label: tx('dash.welt_mitspeichern_server_gestoppt') }], tx('dash.speichern'));
      if (v && v.n) cmd('template', 'save', v.n.toLowerCase(), name, ...(v.w ? ['mitwelt'] : []));
    } }, tx('dash.speichern_2'))),
    (S.meta && S.meta.nodes && S.meta.nodes.length > 1) ? card(tx('dash.umziehen'), tx('dash.samt_welt_auf_einen_anderen'), h('button', { class: 'btn', onclick: async () => {
      const cur = (S.servers.find(x => x.name === name) || {}).node || 'local';
      const opts = S.meta.nodes.filter(n => n !== cur);
      const v = await ask(tx('dash.wohin_soll', { name }), [{ key: 'n', label: tx('dash.knoten_2'), type: 'select', options: opts }], tx('dash.umziehen'));
      if (v && v.n) { cmd('move', name, v.n); openFeed(); }
    } }, tx('dash.umziehen_2'))) : null,
    card(tx('dash.welt_hochladen'), tx('dash.zip_mit_level_dat_server'), h('div', {}, h('button', { class: 'btn', onclick: () => zip.click() }, tx('dash.zip_auswaehlen')), zip)),
    card(tx('dash.neue_map_per_link'), tx('dash.direkter_https_link_zu_einer'), h('button', { class: 'btn', onclick: async () => {
      const v = await ask(tx('dash.neue_map_fuer', { name }), [{ key: 'u', label: tx('dash.link'), placeholder: 'https://…/map.zip' }], tx('dash.einsetzen'));
      if (v && v.u) cmd('map', name, v.u);
    } }, tx('dash.link_eingeben'))),
    card(tx('dash.welt_zuruecksetzen'), tx('dash.loescht_welt_map_vorlage_wird'), h('button', { class: 'btn danger', onclick: async () => {
      if (await confirmBox(tx('dash.welt_von_wirklich_zuruecksetzen', { name }), tx('dash.zuruecksetzen'))) cmd('reset', name, 'confirm');
    } }, tx('dash.zuruecksetzen_2'))),
    card(tx('dash.server_loeschen'), tx('dash.container_welt_und_alle_dateien'), h('button', { class: 'btn danger', onclick: async () => {
      const v = await ask(tx('dash.zum_loeschen_den_namen_eingeben', { name }), [{ key: 'n', label: tx('dash.name') }], tx('dash.endgueltig_loeschen'));
      if (v && v.n === name) { cmd('delete', name, 'confirm'); location.hash = '#/'; }
      else if (v) toast(tx('dash.name_stimmt_nicht_nichts_geloescht'), 'err');
    } }, tx('dash.loeschen_3'))));
}

// ---------- Neuer Server

function pageCreate() {
  const m = S.meta || {};
  const f = {};
  const field = (key, label, el, wide) => { f[key] = el; return h('div', { class: wide ? 'wide' : '' }, h('label', {}, label), el); };
  const sel = (opts, val) => {
    const s = h('select', {}, opts.map(o => Array.isArray(o) ? h('option', { value: o[0] }, o[1]) : h('option', { value: o }, o)));
    if (val) s.value = val;
    return s;
  };
  const types = [['paper', tx('dash.paper_plugins')], ['purpur', 'Purpur'], ['vanilla', tx('dash.vanilla_fabric_ohne_mods')], ['fabric', 'Fabric'],
    ['modpack', tx('dash.modpack_curseforge_modrinth')], ['neoforge', 'NeoForge'], ['forge', 'Forge'], ['custom', tx('dash.eigene_server_jar')]];
  const versions = h('datalist', { id: 'versions' }, (m.versions || []).map(v => h('option', { value: v })));
  const err = h('div', { class: 'err' });
  const packBox = h('div', { class: 'form wide' });
  const pregenHint = h('span');
  const packChecks = h('div', { class: 'row wrap' });
  api('/api/packs').then(d => packChecks.replaceChildren(...d.packs.map(p =>
    h('label', { class: 'checkline', title: p.description }, h('input', { type: 'checkbox', value: p.id }), ' ' + p.name)))).catch(() => {});
  const form = h('form', { class: 'form', onsubmit: async e => {
    e.preventDefault(); err.textContent = '';
    const name = f.name.value.trim().toLowerCase();
    if (!/^[a-z0-9][a-z0-9-]{0,23}$/.test(name)) { err.textContent = tx('dash.name_a_z_0_9'); return; }
    const args = ['create', name];
    const tpl = f.template.value;
    if (!tpl || f.type.value !== '') {
      args.push(f.type.value);
      if (f.version.value.trim()) args.push(f.version.value.trim());
    }
    if (tpl) args.push('template=' + tpl);
    const opt = (k, v) => { if (v && String(v).trim()) args.push(k + '=' + String(v).trim()); };
    opt('ram', f.ram.value); opt('mode', f.mode.value); opt('difficulty', f.difficulty.value);
    opt('level', f.level.value); opt('seed', f.seed.value); opt('map', f.map.value);
    if (f.pregen.value.trim()) { opt('pregen', f.pregen.value); if (f.border.checked) opt('border', 'true'); }
    if (f.node.value && f.node.value !== 'local') opt('node', f.node.value);
    const packIds = [...packChecks.querySelectorAll('input:checked')].map(i => i.value);
    if (packIds.length) opt('packs', packIds.join(','));
    if (f.type.value === 'modpack') { opt('pack', f.pack.value); opt('loader', f.loader.value); }
    if (f.type.value === 'neoforge' || f.type.value === 'forge') opt('loaderversion', f.loaderversion.value);
    if (f.type.value === 'paper' && f.experimental.checked) opt('channel', 'experimental');
    if (f.type.value === 'custom') {
      const jar = f.jarUrl.value.trim() || f.jarUpload;
      if (!jar) { err.textContent = tx('dash.bitte_jar_hochladen_oder_einen'); return; }
      opt('jar', jar);
      if (f.jarkind.value) opt('jarkind', f.jarkind.value);
    }
    opt('modrinth', f.modrinth.value);
    for (const x of f.extra.value.trim().split(/\s+/)) if (x.includes('=')) args.push(x);
    await cmd(...args);
    toast(tx('dash.wird_erstellt_fortschritt_unten_in'), 'ok');
    openFeed();
    location.hash = '#/';
  } },
    field('name', tx('dash.name'), h('input', { placeholder: tx('dash.z_b_survival'), required: true })),
    field('type', tx('dash.typ'), sel([['', tx('dash.aus_vorlage')], ...types], 'paper')),
    field('version', tx('dash.minecraft_version'), h('input', { list: 'versions', placeholder: tx('dash.leer_neueste') })),
    field('ram', 'RAM', h('input', { placeholder: m.defaultRam ? tx('dash.standard_max', { defaultRam: m.defaultRam, maxRam: m.maxRam }) : 'z. B. 3G' })),
    field('node', tx('dash.knoten_2'), sel((m.nodes || ['local']).map(n => [n, n === 'local' ? 'Hetzner' : n]), 'local')),
    field('template', tx('dash.vorlage'), sel([['', tx('dash.keine')]])),
    packBox,
    field('mode', tx('dash.spielmodus'), sel([['', tx('dash.standard')], 'survival', 'creative', 'adventure'])),
    field('difficulty', tx('dash.schwierigkeit'), sel([['', tx('dash.standard')], 'peaceful', 'easy', 'normal', 'hard'])),
    field('level', tx('dash.welt'), sel([['', tx('dash.standard')], 'normal', 'flat', 'amplified', 'large_biomes'])),
    field('seed', tx('dash.seed'), h('input', { placeholder: tx('dash.leer_zufaellig') })),
    field('pregen', tx('dash.vorgenerieren_radius_in_bloecken'), h('input', { type: 'number', min: 100, max: 30000, step: 100, placeholder: tx('dash.leer_aus_z_b_2000'),
      oninput: () => { const r = +f.pregen.value; pregenHint.textContent = r >= 100 ? tx('dash.chunks_server_ist_gesperrt_bis', { toLocaleString: Math.round((2 * r / 16) ** 2).toLocaleString(I18N.lang) }) : ''; } })),
    h('div', {}, h('label', {}, ' '), h('label', { class: 'checkline' }, f.border = h('input', { type: 'checkbox' }), tx('dash.weltgrenze_auf_den_radius_setzen'))),
    h('div', { class: 'wide muted small' }, pregenHint),
    h('div', { class: 'wide' }, h('label', {}, tx('dash.plugin_mod_pakete'), h('a', { href: '#/packs', class: 'small' }, tx('dash.verwalten'))), packChecks),
    field('map', tx('dash.map_link_optional'), h('input', { placeholder: 'https://…/map.zip' }), true),
    field('modrinth', tx('dash.modrinth_projekte_optional'), h('input', { placeholder: tx('dash.z_b_lithium_worldedit') }), true),
    field('extra', tx('dash.weitere_optionen_optional'), h('input', { placeholder: tx('dash.z_b_pvp_false_view') }), true),
    h('div', { class: 'wide row' }, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.server_erstellen')), err));
  f.pack = h('input', { placeholder: tx('dash.curseforge_modrinth_oder_link') });
  f.loader = sel(['neoforge', 'forge', 'fabric']);
  f.loaderversion = h('input', { placeholder: tx('dash.optional_z_b_21_1') });
  f.experimental = h('input', { type: 'checkbox' });
  f.jarUrl = h('input', { placeholder: 'https://…/server.jar' });
  f.jarUpload = null;
  f.jarkind = sel([['', tx('dash.automatisch_erkennen')], ['paper', tx('dash.paper_basiert_ueber_netzwerk')],
    ['fabric', tx('dash.fabric_ueber_netzwerk')], ['direct', tx('dash.direktverbindung_eigener_port')]]);
  const jarInfo = h('div', { class: 'muted small' }, tx('dash.paper_purpur_folia_und_fabric'));
  const jarFile = h('input', { type: 'file', accept: '.jar', onchange: async () => {
    const file = jarFile.files[0];
    if (!file) return;
    f.jarUpload = null; f.jarUrl.value = '';
    jarInfo.textContent = tx('dash.lade_hoch_2', { name: file.name });
    try {
      const d = await upload('/api/jar', file);
      f.jarUpload = d.jar;
      jarInfo.textContent = tx('dash.erkannt', { software: d.software, value: (d.version ? ' ' + d.version : ''), kindLabel: d.kindLabel });
      if (d.version && !f.version.value.trim()) f.version.value = d.version;
    } catch (e) { jarInfo.textContent = e.message; jarFile.value = ''; }
  } });
  const updatePack = () => {
    const t = f.type.value;
    packBox.replaceChildren(...[
      t === 'paper' ? h('div', { class: 'wide' }, h('label', { class: 'checkline' }, f.experimental,
        tx('dash.experimental_builds_neue_minecraft_versionen'))) : null,
      t === 'custom' ? h('div', {}, h('label', {}, tx('dash.jar_hochladen')), jarFile) : null,
      t === 'custom' ? h('div', {}, h('label', {}, tx('dash.oder_download_link')), f.jarUrl) : null,
      t === 'custom' ? h('div', {}, h('label', {}, tx('dash.art')), f.jarkind) : null,
      t === 'custom' ? h('div', { class: 'wide' }, jarInfo) : null,
      t === 'modpack' ? h('div', { class: 'wide' }, h('label', {}, tx('dash.modpack_2')), f.pack) : null,
      t === 'modpack' ? h('div', {}, h('label', {}, tx('dash.loader')), f.loader) : null,
      t === 'neoforge' || t === 'forge' ? h('div', {}, h('label', {}, tx('dash.loader_version')), f.loaderversion) : null].filter(Boolean));
  };
  f.type.addEventListener('change', updatePack);
  updatePack();
  action('templates').then(d => {
    for (const t of d.templates) f.template.append(h('option', { value: t.name }, t.name + ' (' + t.type + ' ' + t.version + ')'));
    const pre = new URLSearchParams(location.hash.split('?')[1] || '').get('template');
    if (pre) { f.template.value = pre; f.type.value = ''; }
  }).catch(() => { });
  return [h('h1', {}, tx('dash.neuer_server_2')), h('div', { class: 'sub' }, tx('dash.wird_erstellt_und_gestartet_fortschritt')),
    h('div', { class: 'card' }, form), versions];
}

// ---------- Vorlagen

function pageTemplates() {
  const grid = h('div', { class: 'grid' });
  const load = () => action('templates').then(d => {
    grid.replaceChildren(...(d.templates.length ? d.templates.map(t => h('div', { class: 'card' },
      h('h3', {}, t.name),
      h('div', { class: 'muted' }, t.type + ' ' + t.version + (t.ram ? ' · ' + t.ram : '')),
      h('div', { class: 'muted small' }, t.world ? tx('dash.mit_welt') : t.files ? tx('dash.mit_plugins_configs') : tx('dash.nur_einstellungen'), t.map ? tx('dash.map') : ''),
      h('div', { class: 'row' },
        h('a', { class: 'btn small primary', href: '#/create?template=' + encodeURIComponent(t.name) }, tx('dash.server_daraus')),
        h('button', { class: 'btn small danger', onclick: async () => {
          if (await confirmBox(tx('dash.vorlage_loeschen', { name: t.name }), tx('dash.loeschen_2'))) { await cmd('template', 'delete', t.name); setTimeout(load, 800); }
        } }, tx('dash.loeschen_2')))))
      : [h('div', { class: 'card muted' }, tx('dash.noch_keine_vorlagen_speichern_geht'))]));
  }).catch(e => grid.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  return [h('h1', {}, tx('dash.vorlagen')), h('div', { class: 'sub' }, tx('dash.wiederverwendbare_server_rezepte')), grid];
}

// ---------- Einstellungen

function pageSettings() {
  const wrap = h('div');
  const load = async () => {
    let st, wl, ad;
    try { [st, wl, ad] = await Promise.all([action('settings'), action('whitelist'), action('admins')]); }
    catch (e) { wrap.replaceChildren(h('div', { class: 'err' }, e.message)); return; }
    const f = {};
    const field = (key, label, val, ph) => { f[key] = h('input', { value: val ?? '', placeholder: ph || '' }); return h('div', {}, h('label', {}, label), f[key]); };
    const form = h('form', { class: 'form', onsubmit: async e => {
      e.preventDefault();
      const map = { maxrunning: 'maxrunning', defaultram: 'defaultram', maxram: 'maxram', idle: 'idle', restart: 'restart', address: 'address' };
      for (const [k, setKey] of Object.entries(map)) {
        const v = f[k].value.trim();
        if (v === String(st[k] ?? '')) continue;
        if (k === 'restart') await cmd('set', 'restart', v || 'off');
        else if (k === 'address') await cmd('set', 'address', v || 'reset');
        else if (v) await cmd('set', setKey, v);
      }
      if (f.motd.value.trim() !== (st.motd || '')) await cmd('motd', ...(f.motd.value.trim() ? f.motd.value.trim().split(' ') : ['reset']));
      setTimeout(load, 1200);
    } },
      field('maxrunning', tx('dash.max_gleichzeitig_hetzner'), st.maxrunning),
      field('defaultram', tx('dash.standard_ram'), st.defaultram),
      field('maxram', tx('dash.max_ram_pro_server'), st.maxram),
      field('idle', tx('dash.schlafen_nach_minuten_leer_0'), st.idle),
      field('restart', tx('dash.taeglicher_neustart_hh_mm_leer'), st.restart),
      field('address', tx('dash.adresse_fuer_direktverbindungen'), st.address, 'name.duckdns.org:25566'),
      h('div', { class: 'wide' }, h('label', {}, tx('dash.motd_minimessage')), f.motd = h('input', { value: st.motd || '' })),
      h('div', { class: 'wide row' }, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.speichern'))));
    const wlName = h('input', { placeholder: tx('dash.spielername') });
    const adName = h('input', { placeholder: tx('dash.spielername') });
    wrap.replaceChildren(
      h('div', { class: 'card' }, form),
      h('h2', {}, tx('dash.whitelist')),
      h('div', { class: 'card' },
        h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: wl.enabled, onchange: e => { cmd('whitelist', e.target.checked ? 'on' : 'off'); setTimeout(load, 900); } }),
          tx('dash.whitelist_admins_kommen_immer_rein', { value: (wl.enabled ? 'an' : 'aus') })),
        h('div', { class: 'row' }, ...wl.players.map(p => h('span', { class: 'badge' }, p, ' ',
          h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('whitelist', 'remove', p); setTimeout(load, 900); } }, '×')))),
        h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (wlName.value.trim()) { cmd('whitelist', 'add', wlName.value.trim()); wlName.value = ''; setTimeout(load, 900); } } },
          wlName, h('button', { class: 'btn', type: 'submit' }, tx('dash.hinzufuegen')))),
      h('h2', {}, tx('dash.admins')),
      h('div', { class: 'card' },
        h('div', { class: 'muted small' }, tx('dash.fest_aus_env', { value: (ad.fixed.join(', ') || '–') })),
        h('div', { class: 'row' }, ...ad.extra.map(p => h('span', { class: 'badge' }, p, ' ',
          h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('admins', 'remove', p); setTimeout(load, 900); } }, '×')))),
        h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (adName.value.trim()) { cmd('admins', 'add', adName.value.trim()); adName.value = ''; setTimeout(load, 900); } } },
          adName, h('button', { class: 'btn', type: 'submit' }, tx('dash.admin_hinzufuegen')))),
      h('h2', {}, tx('dash.spieler_server')),
      creatorsCard(load),
      h('h2', {}, tx('dash.dashboard_konten')),
      h('div', { class: 'card' }, h('p', { class: 'muted' }, tx('dash.neue_konten_entstehen_nur_ueber')),
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask(tx('dash.dashboard_konto_loeschen'), [{ key: 'n', label: tx('dash.spielername') }], tx('dash.loeschen_2'));
          if (v && v.n) cmd('web', 'remove', v.n);
        } }, tx('dash.konto_loeschen')), ' ', h('button', { class: 'btn', onclick: () => { cmd('web', 'list'); openFeed(); } }, tx('dash.konten_anzeigen'))));
  };
  load();
  return [h('h1', {}, tx('dash.einstellungen')), h('div', { class: 'sub' }, tx('dash.gelten_sofort_im_ganzen_netzwerk')), wrap];
}

function creatorsCard(reload) {
  const box = h('div', { class: 'card' }, h('div', { class: 'muted' }, tx('dash.laedt')));
  const name = h('input', { placeholder: tx('dash.spielername') });
  const count = h('input', { placeholder: tx('dash.anzahl') });
  const ram = h('input', { placeholder: tx('dash.ram_z_b_3g') });
  // Liste kommt als Meldung von /mc creators – hier nur Formulare
  box.replaceChildren(
    h('p', { class: 'muted' }, tx('dash.freigeschaltete_spieler_duerfen_eigene_server')),
    h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (name.value.trim()) { cmd('creators', 'add', name.value.trim()); name.value = ''; } } },
      name, h('button', { class: 'btn', type: 'submit' }, tx('dash.freischalten')),
      h('button', { class: 'btn danger', type: 'button', onclick: () => { if (name.value.trim()) { cmd('creators', 'remove', name.value.trim()); name.value = ''; } } }, tx('dash.entziehen'))),
    h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (count.value.trim() && ram.value.trim()) cmd('creators', 'limit', count.value.trim(), ram.value.trim()); } },
      count, ram, h('button', { class: 'btn', type: 'submit' }, tx('dash.limit_setzen'))),
    h('button', { class: 'btn small', onclick: () => { cmd('creators'); openFeed(); } }, tx('dash.wer_ist_freigeschaltet')));
  return box;
}

// ---------- Statistik

function pageStats() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, tx('dash.laedt')));
  const days = [tx('dash.mo'), tx('dash.di'), tx('dash.mi'), tx('dash.do'), tx('dash.fr'), tx('dash.sa'), tx('dash.so')];
  const dur = sec => { const hh = Math.floor(sec / 3600); const mm = Math.floor(sec % 3600 / 60); return hh ? tx('dash.h_min', { hh, mm }) : tx('dash.min', { mm }); };
  const barRow = (label, value, max, text) => {
    const b = h('div', { class: 'bar' }, h('div'));
    b.firstChild.style.width = (max ? Math.max(2, Math.round(value / max * 100)) : 0) + '%';
    return h('div', { class: 'statrow' }, h('span', { class: 'label' }, label), b, h('span', { class: 'muted small num' }, text));
  };
  action('stats', { full: true }).then(d => {
    const maxS = d.servers.length ? d.servers[0].seconds : 0;
    const maxHeat = Math.max(0.1, ...d.heat);
    const heat = h('div', { class: 'heat' });
    heat.append(h('span'), ...Array.from({ length: 24 }, (_, i) => h('span', { class: 'hl' }, i % 3 === 0 ? String(i) : '')));
    for (let dd = 0; dd < 7; dd++) {
      heat.append(h('span', { class: 'hl' }, days[dd]));
      for (let hr = 0; hr < 24; hr++) {
        const v = d.heat[dd * 24 + hr];
        const c = h('span', { class: 'cell', title: tx('dash.00_spieler', { value: days[dd], hr, replace: String(v).replace('.', DEC) }) });
        c.style.opacity = v ? (0.15 + 0.85 * v / maxHeat).toFixed(2) : '0.05';
        heat.append(c);
      }
    }
    const maxDay = Math.max(1, ...d.days.map(x => x.peak));
    const daysBox = h('div', { class: 'days' }, ...d.days.map(x => {
      const col = h('div', { class: 'daycol', title: tx('dash.max_gleichzeitig_spieler', { day: x.day, peak: x.peak, players: x.players }) }, h('div'));
      col.firstChild.style.height = Math.max(3, Math.round(x.peak / maxDay * 100)) + '%';
      return col;
    }));
    wrap.replaceChildren(
      h('div', { class: 'row' },
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.spieler_insgesamt')), h('b', {}, d.totalPlayers)),
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.heute_aktiv')), h('b', {}, d.today)),
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, tx('dash.gespielt_insgesamt')), h('b', {}, dur(d.totalSeconds)))),
      h('h2', {}, tx('dash.ranglisten')),
      rankings(barRow),
      h('h2', {}, tx('dash.beliebteste_server')),
      h('div', { class: 'card' }, d.servers.length ? d.servers.map(x => barRow(x.name, x.seconds, maxS, dur(x.seconds))) : h('div', { class: 'muted' }, tx('dash.noch_keine_daten'))),
      h('h2', {}, tx('dash.stosszeiten')),
      h('div', { class: 'card' }, h('p', { class: 'muted small' }, tx('dash.durchschnittlich_gleichzeitig_online_nach_wochentag')), heat),
      h('h2', {}, tx('dash.letzte_30_tage')),
      h('div', { class: 'card' }, h('p', { class: 'muted small' }, tx('dash.hoechste_zahl_gleichzeitig_online_pro')), daysBox));
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  return [h('h1', {}, tx('dash.statistik')), h('div', { class: 'sub' }, tx('dash.wer_spielt_wann_und_wo')), wrap];
}

/** Ranglisten aus den Welten (Kills, Blöcke, Strecke …) – pro Server/Netzwerk, gesamt/Woche, mit Spielerprofil. */
function rankings(barRow) {
  const st = { metric: 'playtime', server: '*', period: 'total' };
  const metricSel = h('select', { class: 'fit' });
  const serverSel = h('select', { class: 'fit' });
  const periodSel = h('select', { class: 'fit' }, h('option', { value: 'total' }, tx('dash.gesamt')), h('option', { value: 'week' }, tx('dash.diese_woche')));
  const playerSel = h('select', { class: 'fit' });
  const board = h('div', {}, h('div', { class: 'muted' }, tx('dash.laedt')));
  const profile = h('div', { class: 'card hidden' });
  const pub = h('div', { class: 'settings-row' });
  const q = (op, params) => api('/api/gamestats?' + new URLSearchParams(Object.assign({ op }, params || {})));
  const load = () => q('top', { metric: st.metric, server: st.server, period: st.period, n: 25 }).then(d => {
    const max = d.rows.length ? d.rows[0].value : 0;
    board.replaceChildren(...(d.rows.length ? d.rows.map((r, i) => {
      const row = barRow((i + 1) + '. ' + r.name, r.value, max, r.text);
      row.classList.add('clickable');
      row.addEventListener('click', () => openPlayer(r.name));
      return row;
    }) : [h('div', { class: 'muted' }, tx('dash.noch_keine_daten'))]));
  }).catch(e => board.replaceChildren(h('div', { class: 'err' }, e.message)));
  const openPlayer = name => {
    profile.classList.remove('hidden');
    profile.replaceChildren(h('div', { class: 'muted' }, tx('dash.laedt')));
    q('player', { name }).then(p => {
      const cols = p.metrics.filter(m => m.total > 0);
      profile.replaceChildren(
        h('div', { class: 'row between' }, h('h3', {}, p.name), h('button', { class: 'btn small', onclick: () => profile.classList.add('hidden') }, tx('dash.schliessen'))),
        h('div', { class: 'statgrid' }, ...cols.map(m => h('div', { class: 'card stat' },
          h('span', { class: 'muted small' }, m.label + (m.rank ? tx('dash.platz', { rank: m.rank }) : '')), h('b', {}, m.totalText),
          m.week > 0 ? h('span', { class: 'muted small' }, tx('dash.diese_woche_2', { weekText: m.weekText })) : null))),
        p.servers.length ? h('div', { class: 'tablecard' }, h('table', { class: 'perf statsrv' },
          h('thead', {}, h('tr', {}, h('th', {}, tx('dash.server')), ...cols.map(m => h('th', {}, m.label)))),
          h('tbody', {}, ...p.servers.map(x => h('tr', {}, h('td', {}, x.server), ...cols.map(m => h('td', { class: 'right' }, x.values[m.id]))))))) : null);
    }).catch(e => profile.replaceChildren(h('div', { class: 'err' }, e.message)));
  };
  const renderPub = m => {
    const cb = h('input', { type: 'checkbox' });
    cb.checked = !!m.public;
    cb.addEventListener('change', () => api('/api/gamestats', { method: 'POST', json: { public: cb.checked } })
      .then(r => { toast(tx('dash.oeffentliche_statistik_seite', { value: (r.public ? 'an' : 'aus') })); m.public = r.public; renderPub(m); })
      .catch(e => toast(e.message, 'err')));
    pub.replaceChildren(h('label', { class: 'checkline' }, cb, tx('dash.oeffentliche_seite_fuer_alle_mit')),
      m.publicUrl && m.public ? h('a', { href: m.publicUrl, target: '_blank', rel: 'noopener' }, m.publicUrl)
        : h('span', { class: 'muted small' }, m.publicUrl ? tx('dash.aus_2') : tx('dash.braucht_live_karte_karten_port')),
      h('span', { class: 'muted small' }, m.lastScan ? tx('dash.welten_gelesen', { toLocaleString: new Date(m.lastScan).toLocaleString(I18N.lang) }) : tx('dash.welten_werden_zum_ersten_mal')));
  };
  q('meta').then(m => {
    metricSel.replaceChildren(...m.metrics.map(x => h('option', { value: x.id }, x.label)));
    serverSel.replaceChildren(h('option', { value: '*' }, tx('dash.ganzes_netzwerk')), ...m.servers.map(x => h('option', { value: x }, x)));
    playerSel.replaceChildren(h('option', { value: '' }, tx('dash.spieler_ansehen')), ...m.players.map(x => h('option', { value: x }, x)));
    renderPub(m);
    load();
  }).catch(e => board.replaceChildren(h('div', { class: 'err' }, e.message)));
  metricSel.addEventListener('change', () => { st.metric = metricSel.value; load(); });
  serverSel.addEventListener('change', () => { st.server = serverSel.value; load(); });
  periodSel.addEventListener('change', () => { st.period = periodSel.value; load(); });
  playerSel.addEventListener('change', () => { if (playerSel.value) openPlayer(playerSel.value); playerSel.value = ''; });
  return h('div', {}, h('div', { class: 'card' }, pub, h('div', { class: 'row filters' }, metricSel, serverSel, periodSel, playerSel), board), profile);
}

// ---------- Knoten

function pageNodes() {
  const grid = h('div', { class: 'grid' });
  const load = () => api('/api/nodes').then(d => {
    grid.replaceChildren(...d.nodes.map(n => {
      const total = n.totalMb || 0;
      const used = n.local ? (n.totalMb && n.freeMb != null ? n.totalMb - n.freeMb : 0) : n.usedMb;
      const pct = total ? Math.round(used / total * 100) : 0;
      const bar = h('div', { class: 'bar' + (pct > 90 ? ' bad' : pct > 75 ? ' warn' : '') }, h('div'));
      bar.firstChild.style.width = pct + '%';
      return h('div', { class: 'card' },
        h('div', { class: 'row' }, h('span', { class: 'dot ' + (n.online ? 'running' : n.poweredOff ? 'sleeping' : 'offline') }), h('h3', {}, n.local ? 'Hetzner' : n.name),
          n.local ? h('span', { class: 'badge' }, 'local') : h('span', { class: 'badge node' }, n.address)),
        h('div', { class: 'muted' }, tx('dash.server_ram', { servers: n.servers, used: fmtMb(used), total: fmtMb(total), value: (n.local ? tx('dash.host') : tx('dash.budget')) })),
        bar,
        n.disk >= 0 ? h('div', { class: 'muted small' }, tx('dash.platte_belegt', { disk: n.disk })) : null,
        n.proxmox ? h('div', { class: 'muted small' }, n.online
          ? (n.sleepInMin != null ? tx('dash.proxmox_faehrt_in_min_herunter', { sleepInMin: n.sleepInMin }) : tx('dash.proxmox_an'))
          : tx('dash.proxmox_schlaeft_faehrt_beim_naechsten')) : null,
        !n.online && n.proxmox ? h('button', { class: 'btn small', onclick: () => { cmd('nodes', 'wake', n.name); openFeed(); } }, tx('dash.jetzt_hochfahren')) : null,
        n.online || n.poweredOff ? null : h('div', { class: 'err small' }, n.error || tx('dash.nicht_erreichbar')));
    }));
    if (d.nodes.length === 1) grid.append(h('div', { class: 'card muted' }, tx('dash.noch_kein_homelab_knoten_anleitung')));
  }).catch(e => grid.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  every(10000, load);
  return [h('div', { class: 'row spread' }, h('div', {}, h('h1', {}, tx('dash.knoten_2')), h('div', { class: 'sub' }, tx('dash.wo_deine_server_laufen'))),
    h('button', { class: 'btn', onclick: () => { cmd('nodes', 'reload'); setTimeout(load, 1500); } }, tx('dash.nodes_properties_neu_laden'))), grid];
}

// ---------- Wartung (Dialog)

async function maintenanceDialog(server) {
  const v = await ask(tx('dash.wartung_4', { value: (server || tx('dash.ganzes_netzwerk_2')) }), [
    { key: 'u', label: tx('dash.wie_lange'), type: 'select', options: ['1h', '30m', '2h', '6h', '1d', ['forever', tx('dash.bis_auf_weiteres')]] },
    { key: 'at', label: tx('dash.oder_bis_uhrzeit_hh_mm'), placeholder: '18:00' },
    { key: 'r', label: tx('dash.grund_sehen_spieler'), placeholder: tx('dash.update_auf_1_21_4') }], tx('dash.wartung_starten_2'));
  if (!v) return;
  const args = ['maintenance'];
  if (server) args.push(server);
  args.push('on');
  if (/^\d{1,2}:\d{2}$/.test(v.at)) args.push(v.at);
  else if (v.u !== 'forever') args.push(v.u);
  if (v.r) args.push(...v.r.split(/\s+/));
  await cmd(...args);
  setTimeout(route, 1200);
}

// ---------- Moderation

const DURATIONS = ['1h', '30m', '6h', '1d', '3d', '7d', '30d', ['perm', 'dauerhaft']];

async function punishDialog(type, name) {
  const labels = { ban: tx('dash.bannen_2'), mute: tx('dash.stummschalten'), kick: tx('dash.kicken_2'), warn: tx('dash.verwarnen_2') };
  const fields = [];
  if (!name) fields.push({ key: 'n', label: tx('dash.spielername') });
  if (type === 'ban' || type === 'mute') fields.push({ key: 'd', label: tx('dash.dauer'), type: 'select', options: type === 'ban' ? ['1d', ...DURATIONS.filter(x => x !== '1d')] : DURATIONS });
  fields.push({ key: 'r', label: type === 'warn' ? tx('dash.grund') : tx('dash.grund_optional_sieht_spieler') });
  const v = await ask((name || tx('dash.spieler')) + ' ' + labels[type], fields, labels[type][0].toUpperCase() + labels[type].slice(1));
  if (!v) return false;
  const who = name || v.n;
  if (!who) return false;
  const args = [type, who];
  if (v.d) args.push(v.d);
  if (v.r) args.push(...v.r.split(/\s+/));
  await cmd(...args);
  return true;
}

function pageModeration() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, tx('dash.laedt')));
  const histBox = h('div');
  const load = async () => {
    let d;
    try { d = await action('moderation', { full: true }); } catch (e) { wrap.replaceChildren(h('div', { class: 'err' }, e.message)); return; }
    const later = () => setTimeout(load, 1000);
    const mt = d.maintenance || {};
    const srvMaint = Object.entries(mt.servers || {});
    const row = (...kids) => h('div', { class: 'modrow' }, ...kids);
    const pun = x => row(
      h('span', { class: 'badge ' + (x.type === 'ban' ? 'bad' : x.type === 'mute' ? 'warn' : '') }, x.label),
      h('b', {}, x.name),
      h('span', { class: 'muted small grow' }, tx('dash.von', { value: (x.duration ? x.duration + ' · ' : ''), by: x.by, time: x.time, value2: (x.reason ? ' – ' + x.reason : ''), value3: (x.active ? ' · ' + x.remaining : x.liftedBy ? tx('dash.aufgehoben_von', { liftedBy: x.liftedBy }) : x.until && x.type !== 'kick' && x.type !== 'warn' ? tx('dash.abgelaufen') : '') })),
      x.active ? h('button', { class: 'btn small', onclick: () => { cmd(x.type === 'ban' ? 'unban' : 'unmute', x.name); later(); } }, tx('dash.aufheben')) : null);
    wrap.replaceChildren(
      h('div', { class: 'grid' },
        h('div', { class: 'card' + (mt.network ? ' highlight' : '') }, h('h3', {}, tx('dash.wartung_3')),
          mt.network ? h('p', {}, tx('dash.netzwerk_in_wartung_von', { untilText: mt.network.untilText, value: (mt.network.reason ? ' – ' + mt.network.reason : ''), by: mt.network.by }))
            : h('p', { class: 'muted' }, tx('dash.netzwerk_ist_offen')),
          srvMaint.length ? h('p', { class: 'small' }, tx('dash.server_in_wartung'), ...srvMaint.map(([k, m]) => h('span', { class: 'badge bad', title: m.untilText }, k, ' ',
            h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('maintenance', k, 'off'); later(); } }, '×')))) : null,
          h('div', { class: 'row' },
            mt.network ? h('button', { class: 'btn', onclick: () => { cmd('maintenance', 'off'); later(); } }, tx('dash.netzwerk_oeffnen'))
              : h('button', { class: 'btn', onclick: () => maintenanceDialog(null) }, tx('dash.netzwerk_wartung')),
            h('span', { class: 'muted small' }, tx('dash.einzelne_server_server_aktionen')))),
        h('div', { class: 'card' }, h('h3', {}, tx('dash.spieler_bestrafen')),
          h('p', { class: 'muted' }, tx('dash.gilt_im_ganzen_netzwerk_admins')),
          h('div', { class: 'row' },
            h('button', { class: 'btn danger', onclick: async () => { if (await punishDialog('ban')) later(); } }, tx('dash.bannen')),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('mute')) later(); } }, tx('dash.stumm')),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('kick')) later(); } }, tx('dash.kicken')),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('warn')) later(); } }, tx('dash.verwarnen')))),
        h('div', { class: 'card' }, h('h3', {}, tx('dash.moderatoren')),
          h('p', { class: 'muted small' }, tx('dash.duerfen_bannen_stummschalten_kicken_verwarnen')),
          h('div', { class: 'row' }, ...(d.team || []).map(n => h('span', { class: 'badge' }, n, ' ',
            h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('team', 'remove', n); later(); } }, '×'))),
            (d.team || []).length ? null : h('span', { class: 'muted small' }, tx('dash.noch_keine'))),
          (() => { const i = h('input', { placeholder: tx('dash.spielername') });
            return h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (i.value.trim()) { cmd('team', 'add', i.value.trim()); i.value = ''; later(); } } },
              i, h('button', { class: 'btn', type: 'submit' }, tx('dash.hinzufuegen'))); })())),
      h('h2', {}, tx('dash.reports'), h('span', { class: 'muted small' }, tx('dash.offen', { openReports: d.openReports }))),
      h('div', { class: 'card' }, d.reports.length ? d.reports.map(r => row(
        h('span', { class: 'badge ' + (r.open ? 'warn' : '') }, '#' + r.id),
        h('b', {}, r.target),
        h('span', { class: 'muted small grow' }, tx('dash.gemeldet_von', { reporter: r.reporter, value: (r.server ? tx('dash.auf', { server: r.server }) : ''), time: r.time, reason: r.reason, value2: (r.open ? '' : tx('dash.erledigt_von', { closedBy: r.closedBy, value: (r.note ? ' (' + r.note + ')' : '') })) })),
        h('button', { class: 'btn small', onclick: () => showHistory(r.target) }, tx('dash.verlauf')),
        r.open ? h('button', { class: 'btn small primary', onclick: async () => {
          const v = await ask(tx('dash.report_erledigen', { id: r.id }), [{ key: 'n', label: tx('dash.notiz_optional') }], tx('dash.erledigt'));
          if (v) { cmd('reports', 'close', String(r.id), ...(v.n ? v.n.split(/\s+/) : [])); later(); }
        } }, tx('dash.erledigt')) : null)) : h('div', { class: 'muted' }, tx('dash.keine_reports'))),
      h('h2', {}, tx('dash.aktive_strafen')),
      h('div', { class: 'card' }, d.active.length ? d.active.map(pun) : h('div', { class: 'muted' }, tx('dash.keine_aktiven_banns_oder_stummschaltungen'))),
      h('h2', {}, tx('dash.spieler_nachschlagen')),
      h('div', { class: 'card' }, (() => { const i = h('input', { placeholder: tx('dash.spielername') });
        return h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (i.value.trim()) showHistory(i.value.trim()); } },
          i, h('button', { class: 'btn', type: 'submit' }, tx('dash.verlauf_anzeigen'))); })(), histBox),
      h('h2', {}, tx('dash.letzte_eintraege')),
      h('div', { class: 'card' }, (d.recent || []).length ? d.recent.map(pun) : h('div', { class: 'muted' }, tx('dash.noch_nichts_passiert'))),
      h('h2', {}, tx('dash.online', { length: d.online.length })),
      h('div', { class: 'card' }, d.online.length ? d.online.map(o => row(
        h('b', {}, o.name), o.staff ? h('span', { class: 'badge on' }, tx('dash.team')) : null, o.muted ? h('span', { class: 'badge warn' }, tx('dash.stumm_3')) : null,
        h('span', { class: 'muted small grow' }, o.server || ''),
        h('button', { class: 'btn small', onclick: () => showHistory(o.name) }, tx('dash.verlauf')),
        o.staff ? null : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('kick', o.name)) later(); } }, tx('dash.kick')),
        o.staff ? null : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('mute', o.name)) later(); } }, tx('dash.stumm_2')),
        o.staff ? null : h('button', { class: 'btn small danger', onclick: async () => { if (await punishDialog('ban', o.name)) later(); } }, tx('dash.bann')))) : h('div', { class: 'muted' }, tx('dash.niemand_online'))));
  };
  const showHistory = async name => {
    histBox.replaceChildren(h('div', { class: 'muted' }, tx('dash.laedt')));
    try {
      const d = await action('history', { name });
      histBox.replaceChildren(
        h('h3', {}, d.name, ' ', d.online ? h('span', { class: 'badge on' }, 'online' + (d.server ? ' · ' + d.server : '')) : h('span', { class: 'badge' }, 'offline'),
          d.ban ? h('span', { class: 'badge bad' }, tx('dash.gebannt')) : null, d.mute ? h('span', { class: 'badge warn' }, tx('dash.stumm_3')) : null),
        d.known ? null : h('p', { class: 'muted small' }, tx('dash.war_noch_nie_im_netzwerk')),
        d.entries.length ? h('div', {}, ...d.entries.map(x => h('div', { class: 'modrow' },
          h('span', { class: 'badge' }, x.label), h('span', { class: 'muted small grow' }, tx('dash.von_2', { time: x.time, by: x.by, value: (x.duration ? ' · ' + x.duration : ''), value2: (x.reason ? ' – ' + x.reason : ''), value3: (x.active ? tx('dash.aktiv', { remaining: x.remaining }) : x.liftedBy ? tx('dash.aufgehoben') : '') }))))) : h('p', { class: 'muted' }, tx('dash.keine_eintraege_sauber')),
        h('div', { class: 'row' },
          d.ban ? h('button', { class: 'btn small', onclick: () => { cmd('unban', d.name); setTimeout(() => { showHistory(d.name); load(); }, 900); } }, tx('dash.entbannen'))
            : h('button', { class: 'btn small danger', onclick: async () => { if (await punishDialog('ban', d.name)) setTimeout(() => { showHistory(d.name); load(); }, 900); } }, tx('dash.bannen')),
          d.mute ? h('button', { class: 'btn small', onclick: () => { cmd('unmute', d.name); setTimeout(() => { showHistory(d.name); load(); }, 900); } }, tx('dash.stumm_aufheben'))
            : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('mute', d.name)) setTimeout(() => { showHistory(d.name); load(); }, 900); } }, tx('dash.stumm')),
          h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('warn', d.name)) setTimeout(() => showHistory(d.name), 900); } }, tx('dash.verwarnen'))));
      histBox.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    } catch (e) { histBox.replaceChildren(h('div', { class: 'err' }, e.message)); }
  };
  load();
  every(15000, load);
  return [h('h1', {}, tx('dash.moderation')), h('div', { class: 'sub' }, tx('dash.wartung_strafen_reports_und_moderatoren')), wrap];
}

// ---------- Protokoll

function pageAudit() {
  const q = h('input', { placeholder: tx('dash.suchen_spieler_server_aktion') });
  const via = h('select', {}, ['', tx('dash.spiel'), tx('dash.lobby_menue'), tx('dash.dashboard'), 'Discord', tx('dash.konsole'), tx('dash.system')].map(v => h('option', { value: v }, v || tx('dash.alle_quellen'))));
  const body = h('tbody');
  const more = h('button', { class: 'btn hidden' }, tx('dash.aeltere_laden'));
  let last = 0;
  const fill = async (append) => {
    if (!append) { body.replaceChildren(); last = 0; }
    let d;
    try { d = await action('audit', { q: q.value.trim(), via: via.value, before: last, limit: 100 }); }
    catch (e) { body.replaceChildren(h('tr', {}, h('td', { colspan: 5, class: 'err' }, e.message))); return; }
    for (const e of d.entries) {
      last = e.t;
      body.append(h('tr', {}, h('td', { class: 'small mono' }, e.time), h('td', {}, h('b', {}, e.who)), h('td', { class: 'muted small' }, e.via),
        h('td', {}, h('span', { class: 'badge' }, e.action)), h('td', { class: 'small' }, e.target ? h('b', {}, e.target) : '', e.detail ? ' ' + e.detail : '')));
    }
    if (!body.children.length) body.append(h('tr', {}, h('td', { colspan: 5, class: 'muted' }, tx('dash.nichts_gefunden'))));
    more.classList.toggle('hidden', !d.more);
  };
  more.onclick = () => fill(true);
  let t = null;
  q.addEventListener('input', () => { clearTimeout(t); t = setTimeout(() => fill(false), 300); });
  via.addEventListener('change', () => fill(false));
  fill(false);
  return [h('h1', {}, tx('dash.protokoll')), h('div', { class: 'sub' }, tx('dash.wer_hat_wann_was_geaendert')),
    h('div', { class: 'row' }, q, via, h('button', { class: 'btn', onclick: () => fill(false) }, tx('dash.aktualisieren'))),
    h('div', { class: 'card' }, h('table', { class: 'audit' }, h('thead', {}, h('tr', {}, h('th', {}, tx('dash.zeit')), h('th', {}, tx('dash.wer')), h('th', {}, tx('dash.ueber')), h('th', {}, tx('dash.aktion')), h('th', {}, tx('dash.ziel_details')))), body), more)];
}

// ------------------------------------------------------------------ Router

// ---------- Leistung

const SVG_NS = 'http://www.w3.org/2000/svg';
function svg(tag, attrs, ...kids) {
  const el = document.createElementNS(SVG_NS, tag);
  for (const [k, v] of Object.entries(attrs || {})) if (v != null) el.setAttribute(k, v);
  for (const c of kids.flat()) if (c != null) el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  return el;
}
function num(v, d) { return v == null ? '–' : (d ? v.toFixed(d) : String(Math.round(v))).replace('.', DEC); }
function ago(sec) {
  const s = Math.max(0, Math.round(Date.now() / 1000 - sec));
  if (s < 90) return tx('dash.gerade_eben');
  if (s < 5400) return tx('dash.vor_min', { value: Math.round(s / 60) });
  if (s < 172800) return tx('dash.vor_h', { value: Math.round(s / 3600) });
  return tx('dash.vor_tagen', { value: Math.round(s / 86400) });
}
function clock(sec, withDay) {
  const d = new Date(sec * 1000);
  const t = String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
  return withDay ? ['So', 'Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa'][d.getDay()] + ' ' + t : t;
}
/** Discord-Text (**fett**) als Knoten. */
function mdText(text) {
  return String(text).split('**').map((part, i) => i % 2 ? h('b', {}, part) : part);
}
function niceStep(raw) {
  const p = Math.pow(10, Math.floor(Math.log10(raw)));
  for (const m of [1, 2, 2.5, 5, 10]) if (m * p >= raw) return m * p;
  return 10 * p;
}
function sparkline(values, max, cls) {
  const W = 120, H = 28;
  const pts = values.map((v, i) => v == null ? null : [i / Math.max(1, values.length - 1) * W, H - 2 - Math.min(1, v / max) * (H - 4)]);
  let d = '';
  let pen = false;
  for (const p of pts) {
    if (!p) { pen = false; continue; }
    d += (pen ? 'L' : 'M') + p[0].toFixed(1) + ' ' + p[1].toFixed(1);
    pen = true;
  }
  return svg('svg', { class: 'spark', viewBox: '0 0 ' + W + ' ' + H, preserveAspectRatio: 'none' },
    svg('path', { d, class: 'line ' + (cls || 's1') }));
}

/**
 * Liniendiagramm. data: {rows, from, to, step}; series: [{i, label, cls, scale}]; opts: {min, max, unit, digits, refs:[{v,label}]}
 */
function lineChart(title, data, series, opts = {}) {
  const W = 640, H = 180, L = 46, R = 12, T = 10, B = 24;
  const rows = data.rows;
  const val = (r, s) => r[s.i] == null ? null : r[s.i] * (s.scale || 1);
  const lo = opts.min || 0;
  let hi = opts.max;
  let step;
  if (hi == null) {
    let m = 0;
    for (const r of rows) for (const s of series) { const v = val(r, s); if (v != null && v > m) m = v; }
    for (const ref of opts.refs || []) if (ref.v > m) m = ref.v;
    m = Math.max(m * 1.05, opts.digits ? 0.4 : 4);
    step = niceStep(m / 4);
    hi = Math.ceil(m / step) * step;
  } else {
    step = (hi - lo) / 4;
  }
  const x = t => L + (t - data.from) / Math.max(1, data.to - data.from) * (W - L - R);
  const y = v => T + (1 - (Math.min(hi, Math.max(lo, v)) - lo) / Math.max(1e-9, hi - lo)) * (H - T - B);
  const fmt = v => num(v, opts.digits) + (opts.unit || '');
  const g = svg('svg', { viewBox: '0 0 ' + W + ' ' + H, class: 'chart' });
  const stepDigits = Number.isInteger(step) ? 0 : 1;
  for (let v = lo; v <= hi + step / 2; v += step) {
    g.append(svg('line', { x1: L, x2: W - R, y1: y(v), y2: y(v), class: 'grid' }),
      svg('text', { x: L - 6, y: y(v) + 4, class: 'axis', 'text-anchor': 'end' }, num(v, stepDigits)));
  }
  const long = data.to - data.from > 86400;
  for (let k = 0; k <= 4; k++) {
    const t = data.from + (data.to - data.from) * k / 4;
    g.append(svg('text', { x: x(t), y: H - 6, class: 'axis', 'text-anchor': k === 0 ? 'start' : k === 4 ? 'end' : 'middle' }, clock(t, long)));
  }
  for (const ref of opts.refs || []) {
    g.append(svg('line', { x1: L, x2: W - R, y1: y(ref.v), y2: y(ref.v), class: 'ref' }),
      svg('text', { x: W - R - 2, y: y(ref.v) - 4, class: 'axis ref-label', 'text-anchor': 'end' }, ref.label));
  }
  const gap = (data.step || 60) * 2.5;
  for (const s of series) {
    let d = '';
    let prev = null;
    for (const r of rows) {
      const v = val(r, s);
      if (v == null) { prev = null; continue; }
      d += (prev != null && r[0] - prev <= gap ? 'L' : 'M') + x(r[0]).toFixed(1) + ' ' + y(v).toFixed(1);
      prev = r[0];
    }
    g.append(svg('path', { d, class: 'line ' + s.cls }));
  }
  const cursor = svg('line', { x1: 0, x2: 0, y1: T, y2: H - B, class: 'cursor hidden' });
  g.append(cursor);
  const tip = h('div', { class: 'tip hidden' });
  const box = h('div', { class: 'chartbox' }, g, tip);
  if (!rows.length) box.append(h('div', { class: 'empty muted small' }, tx('dash.noch_keine_messwerte_in_diesem')));
  g.addEventListener('mousemove', e => {
    if (!rows.length) return;
    const rect = g.getBoundingClientRect();
    const px = (e.clientX - rect.left) / rect.width * W;
    const t = data.from + (px - L) / (W - L - R) * (data.to - data.from);
    let best = rows[0];
    for (const r of rows) if (Math.abs(r[0] - t) < Math.abs(best[0] - t)) best = r;
    cursor.setAttribute('x1', x(best[0]));
    cursor.setAttribute('x2', x(best[0]));
    cursor.classList.remove('hidden');
    tip.replaceChildren(h('div', { class: 'muted' }, clock(best[0], true)),
      ...series.map(s => h('div', {}, h('span', { class: 'key ' + s.cls }), s.label + ': ' + (val(best, s) == null ? '–' : fmt(val(best, s))))));
    tip.classList.remove('hidden');
    const left = x(best[0]) / W * rect.width;
    tip.style.left = Math.min(rect.width - 150, Math.max(0, left + 10)) + 'px';
  });
  g.addEventListener('mouseleave', () => { cursor.classList.add('hidden'); tip.classList.add('hidden'); });
  return h('div', { class: 'card chartcard' },
    h('div', { class: 'row spread' }, h('h3', {}, title),
      h('div', { class: 'legend' }, series.length > 1 ? series.map(s => h('span', {}, h('span', { class: 'key ' + s.cls }), s.label)) : null)),
    box);
}

const RANGES = [['1h', '1 h'], ['6h', '6 h'], ['24h', '24 h'], ['7d', tx('dash.7_tage')]];
function rangePicker(cur, onPick) {
  return h('div', { class: 'tabs small-tabs' }, RANGES.map(([id, label]) =>
    h('button', { class: id === cur ? 'on' : '', onclick: () => onPick(id) }, label)));
}

function perfCharts(kind, name) {
  let range = sessionStorage.getItem('perfRange') || '6h';
  const picker = h('div');
  const charts = h('div', { class: 'charts' }, h('div', { class: 'muted' }, tx('dash.laedt')));
  const load = () => api('/api/perf/series?kind=' + kind + '&name=' + encodeURIComponent(name) + '&range=' + range).then(d => {
    const f = n => d.fields.indexOf(n) + 1;
    const c = d.config;
    if (kind === 'node') {
      charts.replaceChildren(
        lineChart('CPU', d, [{ i: f('cpu'), label: 'CPU', cls: 's1' }], { max: 100, unit: ' %' }),
        lineChart(tx('dash.arbeitsspeicher'), d, [{ i: f('mem'), label: 'belegt', cls: 's2', scale: 1 / 1024 }, { i: f('memMax'), label: 'gesamt', cls: 's4', scale: 1 / 1024 }],
          { unit: ' GB', digits: 1, refs: [] }),
        lineChart(tx('dash.platte'), d, [{ i: f('disk'), label: 'belegt', cls: 's3' }], { max: 100, unit: ' %', refs: [{ v: c.diskPercent, label: tx('dash.warnung', { diskPercent: c.diskPercent }) }] }));
      return;
    }
    const hasChunks = d.rows.some(r => r[f('chunks')] != null);
    charts.replaceChildren(...[
      lineChart('TPS', d, [{ i: f('tps'), label: 'TPS', cls: 's1' }], { max: 20, digits: 1, refs: [{ v: c.lagTps, label: tx('dash.lag_unter', { num: num(c.lagTps, 1) }) }] }),
      lineChart(tx('dash.tick_zeit'), d, [{ i: f('mspt'), label: 'Ø', cls: 's2' }, { i: f('p95'), label: '95 %', cls: 's3' }],
        { unit: ' ms', digits: 1, refs: [{ v: 50, label: tx('dash.50_ms_grenze_fuer_20') }] }),
      lineChart('CPU', d, [{ i: f('cpu'), label: 'CPU', cls: 's1' }], { unit: ' %' }),
      lineChart(tx('dash.arbeitsspeicher'), d, [{ i: f('mem'), label: 'belegt', cls: 's2', scale: 1 / 1024 }, { i: f('memMax'), label: tx('dash.grenze'), cls: 's4', scale: 1 / 1024 }],
        { unit: ' GB', digits: 1 }),
      lineChart(tx('dash.spieler'), d, [{ i: f('players'), label: tx('dash.spieler'), cls: 's1' }], {}),
      lineChart(tx('dash.entities'), d, [{ i: f('entities'), label: tx('dash.entities'), cls: 's3' }], {}),
      hasChunks ? lineChart(tx('dash.geladene_chunks'), d, [{ i: f('chunks'), label: tx('dash.chunks'), cls: 's2' }], {}) : null].filter(Boolean));
  }).catch(e => charts.replaceChildren(h('div', { class: 'err' }, e.message)));
  const note = h('div', { class: 'muted small' });
  const pick = id => {
    range = id;
    sessionStorage.setItem('perfRange', id);
    picker.replaceChildren(rangePicker(range, pick));
    note.textContent = range === '7d' ? tx('dash.10_minuten_mittel') : tx('dash.minutenwerte');
    load();
  };
  pick(range);
  every(60000, load);
  return [h('div', { class: 'row spread' }, note, picker), charts];
}

// ------------------------------------------------------------------ Modpack-Ersteller

const SIDE_LABEL = { both: tx('dash.server_client'), client: tx('dash.nur_client'), server: tx('dash.nur_server') };
const KIND_LABEL = { mod: tx('dash.mod'), resourcepack: tx('dash.resourcepack'), shader: tx('dash.shader') };

function tabModpack(name) {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt')));
  const post = async (body, okMsg) => {
    try {
      const r = await api('/api/modpack?server=' + encodeURIComponent(name), { method: 'POST', json: body });
      if (okMsg) toast(typeof okMsg === 'function' ? okMsg(r) : okMsg, 'ok');
      render(r.view);
      return r;
    } catch (e) { toast(e.message, 'err'); return null; }
  };
  const results = h('div', { class: 'grid' });
  const render = (v) => {
    const kind = h('select', { class: 'fit' }, Object.entries(KIND_LABEL).map(([k, l]) => h('option', { value: k }, l + 's')));
    const q = h('input', { placeholder: tx('dash.auf_modrinth_suchen_z_b_2') });
    const lv = h('input', { value: v.loaderVersion || '', placeholder: tx('dash.automatisch'), class: 'numin wide-numin' });
    const packName = h('input', { value: v.name || name });
    const mods = v.entries.filter(e => e.kind === 'mod');
    const extras = v.entries.filter(e => e.kind !== 'mod');
    const row = e => h('tr', {},
      h('td', {}, h('b', {}, e.title), ' ', h('span', { class: 'muted small' }, e.slug), e.auto ? h('span', { class: 'badge', title: tx('dash.als_abhaengigkeit_automatisch_dazugekommen') }, tx('dash.abhaengigkeit')) : null),
      h('td', { class: 'small' }, e.number),
      h('td', {}, e.kind === 'mod' ? h('select', { onchange: ev => post({ op: 'side', project: e.project, side: ev.target.value }) },
        Object.entries(SIDE_LABEL).map(([k, l]) => { const o = h('option', { value: k }, l); if (k === e.side) o.selected = true; return o; }))
        : h('span', { class: 'muted small' }, tx('dash.nur_client'))),
      h('td', { class: 'small' }, fmtSize(e.size)),
      h('td', { class: 'right' }, h('button', { class: 'btn small danger', onclick: () => post({ op: 'remove', project: e.project }, r => 'Entfernt: ' + r.removed.join(', ')) }, tx('dash.entfernen'))));
    const table = (list, empty) => list.length
      ? h('table', { class: 'perf' }, h('thead', {}, h('tr', {}, h('th', {}, tx('dash.name')), h('th', {}, tx('dash.version')), h('th', {}, tx('dash.seite')), h('th', {}, tx('dash.groesse')), h('th'))), h('tbody', {}, list.map(row)))
      : h('p', { class: 'muted' }, empty);
    const cfgPath = h('input', { value: 'config/', class: 'numin wide-numin' });
    const cfgFile = h('input', { type: 'file', multiple: true, class: 'hidden', onchange: async () => {
      for (const f of cfgFile.files) {
        try { const r = await upload('/api/modpack?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(cfgPath.value.replace(/\/?$/, '/') + f.name), f); render(r); }
        catch (e) { toast(e.message, 'err'); }
      }
      cfgFile.value = '';
    } });
    box.replaceChildren(
      h('div', { class: 'card' + (v.dirty ? ' highlight' : '') },
        h('div', { class: 'row spread' },
          h('div', {}, h('h3', {}, (v.name || name) + (v.version ? ' · v' + v.version : tx('dash.noch_nicht_uebernommen'))),
            h('p', { class: 'muted small' }, tx('dash.mods_resource_shaderpacks', { loaderLabel: v.loaderLabel, mcVersion: v.mcVersion, value: (v.loaderVersion ? tx('dash.loader_2', { loaderVersion: v.loaderVersion }) : ''), length: mods.length, length2: extras.length, value2: (v.dirty ? tx('dash.nicht_uebernommene_aenderungen') : '') }))),
          h('div', { class: 'row' },
            h('button', { class: 'btn', onclick: () => post({ op: 'update' }, r => r.changed.length ? 'Aktualisiert: ' + r.changed.length : 'Alles aktuell') }, tx('dash.alles_aktualisieren')),
            h('button', { class: 'btn primary', onclick: async () => {
              if (!await confirmBox(tx('dash.server_mods_und_configs_auf', { name }), tx('dash.uebernehmen'))) return;
              post({ op: 'apply' }, r => r.message);
            } }, tx('dash.uebernehmen')))),
        v.link ? h('div', { class: 'row' }, h('input', { value: v.link, readonly: true, class: 'mono', onclick: e => e.target.select() }),
          h('button', { class: 'btn small', onclick: () => { navigator.clipboard.writeText(v.link); toast(tx('dash.link_kopiert'), 'ok'); } }, tx('dash.kopieren')),
          h('button', { class: 'btn small', onclick: async () => {
            if (await confirmBox(tx('dash.neuen_link_erzeugen_alte_funktioniert'), tx('dash.neuer_link'))) post({ op: 'newlink' }, 'Neuer Link erzeugt');
          } }, tx('dash.neuer_link')))
          : h('p', { class: 'muted small' }, v.version ? tx('dash.kein_oeffentlicher_link_live_karten') : tx('dash.nach_uebernehmen_gibt_es_hier', { name })),
        h('div', { class: 'row' }, h('label', {}, tx('dash.name_2')), packName, h('label', {}, tx('dash.loader_version_2')), lv,
          h('button', { class: 'btn small', onclick: () => post({ op: 'meta', name: packName.value, loaderVersion: lv.value }, 'Gespeichert') }, tx('dash.speichern')))),
      h('h2', {}, tx('dash.hinzufuegen')),
      h('form', { class: 'row', onsubmit: async e => {
        e.preventDefault();
        if (!q.value.trim()) return;
        results.replaceChildren(h('div', { class: 'muted' }, tx('dash.suche')));
        const r = await post({ op: 'search', query: q.value.trim(), kind: kind.value });
        if (!r) { results.replaceChildren(); return; }
        const have = new Set(v.entries.map(e => e.project));
        results.replaceChildren(...(r.hits.length ? r.hits.map(hit => h('div', { class: 'card' },
          h('h3', {}, hit.title), h('div', { class: 'muted small' }, hit.description),
          h('div', { class: 'row spread' }, h('span', { class: 'muted small' }, tx('dash.k_downloads_2', { value: SIDE_LABEL[hit.side], value2: Math.round(hit.downloads / 1000) })),
            have.has(hit.project) ? h('span', { class: 'badge on' }, tx('dash.im_pack'))
              : h('button', { class: 'btn small primary', onclick: async () => {
                const a = await post({ op: 'add', project: hit.project, kind: kind.value }, r2 => 'Hinzugefügt: ' + r2.added.join(', '));
                if (a) results.replaceChildren();
              } }, tx('dash.hinzufuegen')))))
          : [h('div', { class: 'muted' }, tx('dash.nichts_gefunden_fuer', { loaderLabel: v.loaderLabel, mcVersion: v.mcVersion }))]));
      } }, kind, q, h('button', { class: 'btn primary', type: 'submit' }, tx('dash.suchen'))),
      results,
      h('h2', {}, tx('dash.mods', { length: mods.length })),
      h('div', { class: 'card tablecard' }, table(mods, tx('dash.noch_keine_mods_oben_suchen'))),
      h('p', { class: 'muted small' }, tx('dash.nur_client_z_b_minimap', { join: v.managed.join(' und ') })),
      h('h2', {}, tx('dash.resource_shaderpacks', { length: extras.length })),
      h('div', { class: 'card tablecard' }, table(extras, tx('dash.keine_oben_resourcepacks_oder_shaders'))),
      h('h2', {}, tx('dash.config_dateien', { length: v.configs.length })),
      h('div', { class: 'card' },
        v.configs.length ? h('table', { class: 'files' }, h('tbody', {}, v.configs.map(c => h('tr', {},
          h('td', { class: 'mono' }, c.path), h('td', { class: 'small' }, fmtSize(c.size)),
          h('td', { class: 'num' }, h('button', { class: 'btn small danger', onclick: async () => {
            try { render(await api('/api/modpack?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(c.path), { method: 'DELETE' })); } catch (e) { toast(e.message, 'err'); }
          } }, tx('dash.entfernen'))))))) : h('p', { class: 'muted' }, tx('dash.keine_eigenen_configs')),
        h('div', { class: 'row' }, h('label', {}, tx('dash.zielordner')), cfgPath, h('button', { class: 'btn', onclick: () => cfgFile.click() }, tx('dash.dateien_hochladen')), cfgFile),
        h('p', { class: 'muted small' }, tx('dash.gehen_beim_uebernehmen_auf_den'))));
  };
  api('/api/modpack?server=' + encodeURIComponent(name)).then(render).catch(e => box.replaceChildren(h('p', { class: 'err' }, e.message)));
  return box;
}

// ------------------------------------------------------------------ Backups

const BK_KIND = { auto: tx('dash.automatisch'), manual: tx('dash.manuell'), restore: tx('dash.vor_wiederherstellung') };
function fmtWhen(ms) {
  return new Date(ms).toLocaleString(I18N.lang, { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}

/** Spielregeln, Schwierigkeit, Zeit und Wetter (über RCON, geht auf jedem Server). */
function tabRules(name) {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt')));
  const url = '/api/rules?server=' + encodeURIComponent(name);
  const post = async (json, quiet) => {
    try {
      await api(url, { method: 'POST', json });
      if (!quiet) toast(tx('dash.rules.saved'), 'ok');
      return true;
    } catch (e) { toast(e.message, 'err'); return false; }
  };
  const load = async () => {
    let d;
    try { d = await api(url); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    if (!d.running) {
      box.replaceChildren(h('div', { class: 'card' }, h('h3', {}, tx('dash.rules.tab')), h('p', { class: 'muted' }, tx('dash.rules.not_running')),
        h('button', { class: 'btn primary', onclick: () => cmd('start', name) }, tx('dash.starten'))));
      return;
    }
    const quick = (label, key, values) => h('div', { class: 'row' }, h('b', { class: 'small' }, label),
      ...values.map(v => h('button', { class: 'btn small' + (key === 'difficulty' && d.difficulty === v ? ' primary' : ''), onclick: async () => {
        if (await post({ [key]: v })) { if (key === 'difficulty') load(); }
      } }, tx('dash.rules.' + key + '.' + v))));
    const rows = d.rules.map(r => {
      let input;
      if (r.type === 'flag') {
        input = h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: r.value === 'true', onchange: async e => {
          if (!await post({ rule: r.id, value: e.target.checked }, true)) e.target.checked = !e.target.checked;
        } }));
      } else {
        const num = h('input', { type: 'number', min: 0, max: r.max, value: r.value, style: 'width:90px' });
        input = h('div', { class: 'row' }, num, h('button', { class: 'btn small', onclick: () => post({ rule: r.id, value: num.value }) }, tx('dash.speichern')));
      }
      return h('tr', {}, h('td', {}, r.label, r.value !== r.default ? h('span', { class: 'muted small' }, ' ' + tx('dash.rules.default', { value: r.default })) : null),
        h('td', { class: 'right' }, input));
    });
    box.replaceChildren(
      h('div', { class: 'card' }, h('h3', {}, tx('dash.rules.world')),
        quick(tx('dash.rules.difficulty'), 'difficulty', ['peaceful', 'easy', 'normal', 'hard']),
        quick(tx('dash.rules.time'), 'time', ['day', 'noon', 'night', 'midnight']),
        quick(tx('dash.rules.weather'), 'weather', ['clear', 'rain', 'thunder'])),
      h('div', { class: 'card' }, h('h3', {}, tx('dash.rules.tab')), h('p', { class: 'muted small' }, tx('dash.rules.hint')),
        h('table', { class: 'perf' }, h('tbody', {}, rows))));
  };
  load();
  return box;
}

function tabBackups(name) {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt')));
  const load = async () => {
    let d;
    try { d = await api('/api/backups?server=' + encodeURIComponent(name)); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const s = S.servers.find(x => x.name === name);
    const running = s && s.status === 'running';
    const rows = d.backups.map((b, i) => h('tr', {},
      h('td', {}, fmtWhen(b.time)), h('td', {}, BK_KIND[b.kind] || b.kind), h('td', {}, fmtSize(b.size)), h('td', {}, b.node === 'local' ? tx('dash.hauptserver') : b.node),
      h('td', { class: 'right' }, h('button', { class: 'btn small', onclick: async () => {
        if (await confirmBox(tx('dash.auf_den_stand_vom_zuruecksetzen', { name, fmtWhen: fmtWhen(b.time), value: (running ? tx('dash.server_wird_dafuer_gestoppt') : '.') }), tx('dash.einspielen'))) {
          await cmd('backup', name, 'restore', b.file, 'confirm');
          setTimeout(load, 4000);
        }
      } }, tx('dash.einspielen')))));
    box.replaceChildren(
      h('div', { class: 'card' },
        h('div', { class: 'row spread' },
          h('div', {}, h('h3', {}, tx('dash.backups')), h('p', { class: 'muted small' }, tx('dash.ganzer_server_ordner_als_tar'))),
          h('div', { class: 'row' },
            h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: d.auto, onchange: e => cmd('backup', name, 'auto', e.target.checked ? 'on' : 'off') }), tx('dash.im_zeitplan')),
            h('button', { class: 'btn primary', onclick: async () => { await cmd('backup', name); toast(tx('dash.backup_laeuft_meldung_kommt_unten'), 'ok'); setTimeout(load, 8000); } }, tx('dash.jetzt_sichern')))),
        d.backups.length
          ? h('table', { class: 'perf' }, h('thead', {}, h('tr', {}, h('th', {}, tx('dash.zeitpunkt')), h('th', {}, tx('dash.art')), h('th', {}, tx('dash.groesse')), h('th', {}, tx('dash.ort')), h('th'))), h('tbody', {}, rows))
          : h('p', { class: 'muted' }, tx('dash.noch_keine_backups'))));
  };
  load();
  return box;
}

function pageBackups() {
  const box = h('div', {}, h('p', { class: 'muted' }, tx('dash.laedt')));
  const load = async () => {
    let d;
    try { d = await api('/api/backups'); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const mode = h('select', {}, [['off', tx('dash.aus')], ['daily', tx('dash.taeglich_um')], ['every', tx('dash.alle_stunden')]].map(([v, l]) => h('option', { value: v }, l)));
    const time = h('input', { type: 'time', value: d.schedule && d.schedule.includes(':') ? d.schedule : '04:30' });
    const hours = h('input', { type: 'number', min: 1, max: 24, value: d.schedule && d.schedule.endsWith('h') ? parseInt(d.schedule) : 6, class: 'numin' });
    mode.value = !d.schedule ? 'off' : d.schedule.endsWith('h') ? 'every' : 'daily';
    const sync = () => { time.style.display = mode.value === 'daily' ? '' : 'none'; hours.style.display = mode.value === 'every' ? '' : 'none'; };
    mode.onchange = sync; sync();
    const node = h('select', {}, h('option', { value: 'default' }, tx('dash.knoten_des_jeweiligen_servers')),
      ...d.nodes.map(n => h('option', { value: n }, n === 'local' ? tx('dash.hauptserver') : n)));
    node.value = d.node || 'default';
    const restartHint = d.restart ? h('button', { class: 'btn small', onclick: () => {
      const [hh, mm] = d.restart.split(':').map(Number);
      const t = (hh * 60 + mm + 1440 - 15) % 1440;
      mode.value = 'daily'; time.value = String(Math.floor(t / 60)).padStart(2, '0') + ':' + String(t % 60).padStart(2, '0'); sync();
    } }, tx('dash.15_min_vor_dem_neustart', { restart: d.restart })) : null;
    box.replaceChildren(
      h('div', { class: 'card settings' },
        h('h3', {}, tx('dash.zeitplan')),
        h('p', { class: 'muted small' }, tx('dash.gesichert_werden_nur_server_seit', { keep: d.keep })),
        h('div', { class: 'row' }, mode, time, hours, restartHint),
        h('h3', {}, tx('dash.speicherort')),
        h('p', { class: 'muted small' }, tx('dash.standard_auf_dem_knoten_auf')),
        h('div', { class: 'row' }, node),
        h('div', { class: 'row' },
          h('button', { class: 'btn primary', onclick: async () => {
            const v = mode.value === 'off' ? 'off' : mode.value === 'daily' ? time.value : hours.value + 'h';
            await cmd('backups', 'schedule', v);
            if ((d.node || 'default') !== node.value) await cmd('backups', 'node', node.value);
            setTimeout(load, 1200);
          } }, tx('dash.speichern')),
          h('button', { class: 'btn', disabled: d.running, onclick: async () => { await cmd('backups', 'now'); setTimeout(load, 1500); } }, d.running ? tx('dash.laeuft_gerade') : tx('dash.alle_jetzt_sichern')))),
      h('div', { class: 'card' },
        h('h3', {}, tx('dash.stand')),
        h('p', {}, tx('dash.zeitplan_2'), h('b', {}, d.scheduleText), tx('dash.letzter_lauf'), h('b', {}, d.lastRun ? fmtWhen(d.lastRun) : tx('dash.noch_nie')),
          d.lastRunSummary ? ' (' + d.lastRunSummary + ')' : ''),
        d.excluded.length ? h('p', { class: 'muted small' }, tx('dash.nicht_im_zeitplan', { join: d.excluded.join(', ') })) : null,
        h('p', { class: 'muted small' }, tx('dash.backups_eines_servers_ansehen_und'))));
  };
  load();
  return [h('h1', {}, tx('dash.backups')), h('div', { class: 'sub' }, tx('dash.sicherungen_ganzen_server_ordner')), box];
}

function tabPerf(name) {
  return h('div', {}, ...perfCharts('server', name));
}

function pagePerfNode(name) {
  return [h('div', { class: 'row' }, h('a', { href: '#/perf', class: 'btn small' }, tx('dash.leistung_2')), h('h1', {}, tx('dash.knoten_3', { value: (name === 'local' ? 'Hetzner' : name) }))),
    h('div', { class: 'sub' }, tx('dash.auslastung_des_ganzen_rechners')), ...perfCharts('node', name)];
}

function alertSettings(cfg, kinds, reload) {
  const inp = (key, min, max, step) => h('input', { type: 'number', min, max, step: step || 1, value: cfg[key], class: 'numin', 'data-key': key });
  const box = h('div', { class: 'card settings' });
  const checks = kinds.map(k => h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: cfg.discord[k.id], 'data-kind': k.id }), k.label));
  box.append(h('h3', {}, tx('dash.warnungen_einstellen')),
    h('p', { class: 'muted small' }, tx('dash.im_dashboard_erscheint_jede_warnung')),
    h('div', { class: 'row' }, checks),
    h('div', { class: 'rules' },
      h('div', {}, tx('dash.lag_wenn_tps_unter'), inp('lagTps', 1, 19.5, 0.5), tx('dash.fuer'), inp('lagMinutes', 1, 60), tx('dash.min_2')),
      h('div', {}, tx('dash.haengt_wenn'), inp('hangMinutes', 1, 60), tx('dash.min_keine_antwort_kommt')),
      h('div', {}, tx('dash.ram_warnung_ab'), inp('ramPercent', 50, 100), tx('dash.server_bzw'), inp('hostRamPercent', 50, 100), tx('dash.knoten_4')),
      h('div', {}, tx('dash.platte_ab'), inp('diskPercent', 50, 100), ' %')),
    h('button', { class: 'btn primary', onclick: async () => {
      const body = { discord: {} };
      box.querySelectorAll('input[data-kind]').forEach(i => { body.discord[i.dataset.kind] = i.checked; });
      box.querySelectorAll('input[data-key]').forEach(i => { body[i.dataset.key] = Number(i.value); });
      try {
        await api('/api/perf/config', { method: 'POST', json: body });
        toast(tx('dash.warnungen_gespeichert'), 'ok');
        reload();
      } catch (e) { toast(e.message, 'err'); }
    } }, tx('dash.speichern')));
  return box;
}

function pagePerf() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, tx('dash.laedt')));
  let showHistory = false;
  let settingsOpen = false;
  const load = () => api('/api/perf').then(d => {
    const alerts = h('div', { class: 'card' + (d.active.length ? ' alerting' : '') },
      h('div', { class: 'row spread' }, h('h3', {}, d.active.length ? tx('dash.aktive_warnung', { length: d.active.length, value: (d.active.length > 1 ? 'en' : '') }) : tx('dash.alles_im_gruenen_bereich')),
        h('div', { class: 'row' },
          h('button', { class: 'btn small', onclick: () => { showHistory = !showHistory; load(); } }, showHistory ? tx('dash.verlauf_ausblenden') : tx('dash.verlauf_2', { length: d.recent.length })),
          h('button', { class: 'btn small', onclick: () => { settingsOpen = !settingsOpen; load(); } }, tx('dash.einstellungen')))),
      d.active.map(a => h('div', { class: 'alertrow' }, h('span', { class: 'badge bad' }, a.label), h('span', { class: 'grow' }, mdText(a.text)),
        h('span', { class: 'muted small' }, tx('dash.seit', { replace: ago(a.since).replace('vor ', '') })))),
      showHistory ? h('div', { class: 'history' }, d.recent.length ? d.recent.map(a => h('div', { class: 'alertrow' },
        h('span', { class: 'badge' }, a.label), h('span', { class: 'grow' }, mdText(a.text)),
        h('span', { class: 'muted small' }, clock(a.since, true) + (a.ended && a.ended !== a.since ? ' – ' + clock(a.ended) : '')))) : h('div', { class: 'muted small' }, tx('dash.noch_keine_warnungen'))) : null);
    const hosts = h('div', { class: 'grid' }, d.hosts.map(n => {
      const now = n.now || {};
      const memPct = now.mem != null && now.memMax ? Math.round(now.mem / now.memMax * 100) : null;
      const bar = (pct, warnAt) => {
        const b = h('div', { class: 'bar' + (pct == null ? '' : pct >= warnAt ? ' bad' : pct >= warnAt - 15 ? ' warn' : '') }, h('div'));
        b.firstChild.style.width = (pct || 0) + '%';
        return b;
      };
      return h('a', { class: 'card hostcard', href: '#/perf/node/' + encodeURIComponent(n.name) },
        h('div', { class: 'row spread' }, h('div', { class: 'row' }, h('span', { class: 'dot ' + (n.online ? 'running' : 'sleeping') }), h('h3', {}, n.label)),
          now.spark && now.spark.length ? sparkline(now.spark, 100, 's1') : null),
        n.online ? [
          h('div', { class: 'muted small kv' }, h('span', {}, 'CPU'), h('b', {}, num(now.cpu) + ' %')),
          h('div', { class: 'muted small kv' }, h('span', {}, 'RAM'), h('b', {}, now.mem != null ? fmtMb(now.mem) + ' / ' + fmtMb(now.memMax) : '–')),
          bar(memPct, d.config.hostRamPercent),
          h('div', { class: 'muted small kv' }, h('span', {}, tx('dash.platte')), h('b', {}, num(now.disk) + ' %')),
          bar(now.disk == null ? null : Math.round(now.disk), d.config.diskPercent)]
          : h('div', { class: 'muted small' }, tx('dash.schlaeft_wird_nicht_geweckt')));
    }));
    const tpsCls = v => v == null ? '' : v < d.config.lagTps ? 'bad' : v < 19 ? 'warn' : '';
    const table = h('table', { class: 'perf' },
      h('thead', {}, h('tr', {}, [tx('dash.server'), 'TPS', tx('dash.tick'), 'CPU', 'RAM', tx('dash.spieler'), tx('dash.chunks'), tx('dash.entities'), tx('dash.tps_1_h')].map(t => h('th', {}, t)))),
      h('tbody', {}, d.servers.map(s => {
        const n = s.now || {};
        const live = s.status === 'running' && n.t != null;
        const ramPct = n.mem != null && n.memMax ? n.mem / n.memMax * 100 : null;
        return h('tr', { class: live ? '' : 'off', onclick: () => { location.hash = '#/server/' + encodeURIComponent(s.name) + '/perf'; } },
          h('td', {}, h('span', { class: 'dot ' + s.status }), ' ', h('b', {}, s.name), s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null),
          live ? [
            h('td', { class: 'tps ' + tpsCls(n.tps) }, num(n.tps, 1)),
            h('td', { class: n.mspt >= 50 ? 'tps bad' : n.mspt >= 40 ? 'tps warn' : '' }, n.mspt == null ? '–' : tx('dash.ms', { num: num(n.mspt, 1) })),
            h('td', {}, num(n.cpu) + ' %'),
            h('td', { class: ramPct >= d.config.ramPercent ? 'tps bad' : '' }, n.mem == null ? '–' : fmtMb(n.mem) + ' / ' + fmtMb(n.memMax)),
            h('td', {}, num(n.players)),
            h('td', {}, num(n.chunks)),
            h('td', {}, num(n.entities)),
            h('td', {}, n.spark && n.spark.length ? sparkline(n.spark, 20, 's1') : null)]
            : h('td', { colspan: 8, class: 'muted small' }, s.status === 'starting' ? tx('dash.startet') : tx('dash.schlaeft')));
      })));
    wrap.replaceChildren(...[alerts,
      settingsOpen ? alertSettings(d.config, d.kinds, () => { settingsOpen = false; load(); }) : null,
      h('h2', {}, tx('dash.knoten_2')), hosts,
      h('h2', {}, tx('dash.server')), h('div', { class: 'card tablecard' }, d.servers.length ? table : h('div', { class: 'muted' }, tx('dash.noch_keine_server_2')))].filter(Boolean));
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  every(30000, () => { if (!settingsOpen) load(); });
  return [h('h1', {}, tx('dash.leistung')), h('div', { class: 'sub' }, tx('dash.jede_minute_gemessen_24_h')), wrap];
}

// ---------- Einrichtung (gleicher Stand wie /mc setup in der Lobby)

function setupBanner() {
  const box = h('div');
  action('setup').then(d => {
    if (!d.show) return;
    const b = h('div', { class: 'bar' }, h('div'));
    b.firstChild.style.width = Math.round(d.done / d.total * 100) + '%';
    box.replaceChildren(h('div', { class: 'card highlight row spread' },
      h('div', { class: 'grow' }, h('b', {}, tx('dash.einrichtung_von_schritten_erledigt', { done: d.done, total: d.total })), b),
      h('a', { class: 'btn primary', href: '#/setup' }, tx('dash.weiter_einrichten'))));
  }).catch(() => {});
  return box;
}

function pageSetup() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, tx('dash.laedt')));
  const op = async (o, step) => {
    try { await action('setup', { op: o, step }); } catch (e) { toast(e.message, 'err'); }
    load();
  };
  const stepCard = (d, id, num, body, actions) => {
    const st = d.steps.find(s => s.id === id);
    return h('div', { class: 'card setupstep' + (st.done ? ' done' : '') },
      h('div', { class: 'row spread' },
        h('h3', {}, h('span', { class: 'stepnum' }, st.done ? '✓' : num), st.label),
        st.done ? h('button', { class: 'btn small', onclick: () => op('undo', id) }, tx('dash.wieder_oeffnen')) : null),
      h('p', { class: 'muted' }, st.hint),
      st.done && id !== 'server' ? null : body,
      st.done ? null : h('div', { class: 'row' }, actions));
  };
  const load = () => action('setup').then(d => {
    const bar = h('div', { class: 'bar' }, h('div'));
    bar.firstChild.style.width = Math.round(d.done / d.total * 100) + '%';
    const r = d.rules;

    // 1. Server
    const server = stepCard(d, 'server', 1,
      d.servers.length ? h('div', { class: 'row' }, d.servers.map(n => h('a', { class: 'badge', href: '#/server/' + encodeURIComponent(n) }, n)))
        : h('p', {}, tx('dash.noch_kein_server_guter_start'), h('b', {}, 'paper'), tx('dash.version_2'), h('b', {}, 'latest'), tx('dash.24_gb_ram')),
      [h('a', { class: 'btn primary', href: '#/create' }, tx('dash.server_anlegen'))]);

    // 2. Regeln & Grenzen
    const f = {};
    const field = (key, label, val, ph) => { f[key] = h('input', { value: val ?? '', placeholder: ph || '' }); return h('div', {}, h('label', {}, label), f[key]); };
    f.whitelist = h('input', { type: 'checkbox', checked: r.whitelist });
    const rules = stepCard(d, 'rules', 2,
      h('div', {},
        h('div', { class: 'form' },
          field('maxrunning', tx('dash.server_gleichzeitig'), r.maxrunning),
          field('defaultram', tx('dash.standard_ram'), r.defaultram, '2G'),
          field('maxram', tx('dash.max_ram_pro_server'), r.maxram, '4G'),
          field('idle', tx('dash.schlafen_nach_minuten_leer_0'), r.idle)),
        h('label', { class: 'switch' }, f.whitelist, tx('dash.whitelist_nur_eingetragene_spieler_kommen')),
        h('p', { class: 'muted small' }, tx('dash.eigene_server_fuer_spieler_freigeschaltet', { creators: r.creators, playerServers: r.playerServers, playerRam: r.playerRam }),
          h('a', { href: '#/settings' }, tx('dash.spieler_admins_whitelist_verwalten')))),
      [h('button', { class: 'btn primary', onclick: async () => {
        const map = { maxrunning: 'maxrunning', defaultram: 'defaultram', maxram: 'maxram', idle: 'idle' };
        for (const k of Object.keys(map)) {
          const v = f[k].value.trim();
          if (v && v !== String(r[k] ?? '')) await cmd('set', map[k], v);
        }
        if (f.whitelist.checked !== r.whitelist) await cmd('whitelist', f.whitelist.checked ? 'on' : 'off');
        await op('done', 'rules');
      } }, tx('dash.speichern_abhaken')), h('button', { class: 'btn', onclick: () => op('skip', 'rules') }, tx('dash.so_lassen'))]);

    // 3. Lobby
    const lobby = stepCard(d, 'lobby', 3,
      h('div', {},
        h('p', {}, tx('dash.geht_nur_im_spiel_in'), h('code', {}, '/mc setup'), ' → ', h('b', {}, tx('dash.lobby_gestalten')), '.'),
        h('ul', { class: 'muted' },
          h('li', {}, tx('dash.spawn_an_deine_position_setzen')),
          h('li', {}, tx('dash.npcs_oder_portale_aufstellen_direkt')),
          h('li', {}, tx('dash.baumodus_zum_umbauen_text_in')))),
      [h('button', { class: 'btn primary', onclick: () => op('done', 'lobby') }, tx('dash.erledigt')),
        h('button', { class: 'btn', onclick: () => op('skip', 'lobby') }, tx('dash.ueberspringen'))]);

    // 4. Extras
    const ex = d.extras;
    const mapSel = h('select', {}, d.servers.filter(n => !ex.map.servers.includes(n)).map(n => h('option', { value: n }, n)));
    const extraRow = (ok, title, text, act) => h('div', { class: 'extrarow' },
      h('span', { class: 'check ' + (ok ? 'ok' : '') }, ok ? '✓' : '○'),
      h('div', { class: 'grow' }, h('b', {}, title), h('div', { class: 'muted small' }, text)), act || null);
    const extras = stepCard(d, 'extras', 4,
      h('div', {},
        extraRow(ex.dashboard.ok, tx('dash.web_dashboard'), ex.dashboard.ok ? tx('dash.laeuft_du_bist_gerade_hier') : tx('dash.auf_dem_server_sudo_mcnet')),
        extraRow(ex.discord.ok, 'Discord', ex.discord.ok ? tx('dash.bot_ist_verbunden') : tx('dash.chat_bruecke_meldungen_und_befehle'),
          ex.discord.ok ? null : h('a', { class: 'btn small', target: '_blank', rel: 'noopener', href: 'https://github.com/FlorianOppermann/mcnet/blob/main/README.de.md#discord' }, tx('dash.anleitung'))),
        extraRow(ex.bedrock.ok, tx('dash.bedrock_crossplay'), ex.bedrock.ok ? tx('dash.geyser_ist_installiert_handy_und') : tx('dash.auf_dem_server_sudo_mcnet_2')),
        extraRow(ex.map.ok, tx('dash.live_karte'), ex.map.ok ? tx('dash.an_fuer', { join: ex.map.servers.join(', ') }) : tx('dash.karte_im_browser_pro_server'),
          mapSel.options.length ? h('div', { class: 'row' }, mapSel, h('button', { class: 'btn small', onclick: () => { cmd('livemap', mapSel.value, 'on'); setTimeout(load, 1500); } }, tx('dash.einschalten'))) : null)),
      [h('button', { class: 'btn primary', onclick: () => op('done', 'extras') }, tx('dash.erledigt')),
        h('button', { class: 'btn', onclick: () => op('skip', 'extras') }, tx('dash.spaeter'))]);

    wrap.replaceChildren(
      h('div', { class: 'card' },
        h('div', { class: 'row spread' }, h('b', {}, d.done === d.total ? tx('dash.alles_eingerichtet') : tx('dash.von_schritten_erledigt', { done: d.done, total: d.total })),
          h('div', { class: 'row' },
            d.dismissed ? h('button', { class: 'btn small', onclick: () => op('show') }, tx('dash.wieder_anzeigen'))
              : h('button', { class: 'btn small', onclick: () => op('dismiss') }, tx('dash.hinweis_ausblenden')),
            h('button', { class: 'btn small', onclick: () => op('reset') }, tx('dash.von_vorn')))),
        bar,
        h('p', { class: 'muted small' }, tx('dash.gleicher_stand_wie_im_spiel'))),
      server, rules, lobby, extras);
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  return [h('h1', {}, tx('dash.einrichtung')), h('div', { class: 'sub' }, tx('dash.in_vier_schritten_zum_fertigen')), wrap];
}

function route() {
  if (!S.me) return;
  clearTimers();
  S.onServers = null;
  every(2500, pollFeed);
  const hash = location.hash.replace(/^#/, '') || '/';
  const parts = hash.split('?')[0].split('/').filter(Boolean);
  let content;
  if (parts[0] === 'server' && parts[1]) content = pageServer(decodeURIComponent(parts[1]), parts[2]);
  else if (parts[0] === 'create') content = pageCreate();
  else if (parts[0] === 'templates') content = pageTemplates();
  else if (parts[0] === 'settings') content = pageSettings();
  else if (parts[0] === 'nodes') content = pageNodes();
  else if (parts[0] === 'stats') content = pageStats();
  else if (parts[0] === 'setup') content = pageSetup();
  else if (parts[0] === 'backups') content = pageBackups();
  else if (parts[0] === 'packs') content = pagePacks();
  else if (parts[0] === 'perf' && parts[1] === 'node' && parts[2]) content = pagePerfNode(decodeURIComponent(parts[2]));
  else if (parts[0] === 'perf') content = pagePerf();
  else if (parts[0] === 'moderation') content = pageModeration();
  else if (parts[0] === 'audit') content = pageAudit();
  else content = pageServers();
  shell(content);
}

async function start() {
  try {
    const me = await api('/api/me');
    S.me = me.name;
    S.meta = await action('meta');
    const f = await api('/api/feed?after=0');
    S.seq = f.seq; // alte Meldungen nicht erneut als Toast zeigen
    S.feed = f.messages.map(m => m.text.replace(PREFIX, ''));
    route();
  } catch (e) {
    if (!S.me) showLogin();
  }
}

window.addEventListener('hashchange', route);
start();
