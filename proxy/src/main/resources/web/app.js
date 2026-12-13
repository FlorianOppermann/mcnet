'use strict';
/* mcnet Dashboard – ohne Framework, ohne externe Abhängigkeiten. */

const PREFIX = '<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> ';
const S = { me: null, meta: null, servers: [], host: {}, seq: 0, timers: [], feed: [], feedOpen: false };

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
  if (r.status === 401) { showLogin(); throw new Error('Bitte anmelden.'); }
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

function fmtMb(mb) { return mb == null ? '–' : (mb / 1024).toFixed(1).replace('.', ',') + ' GB'; }
function fmtSize(b) {
  if (b < 1024) return b + ' B';
  if (b < 1048576) return (b / 1024).toFixed(0) + ' KB';
  if (b < 1073741824) return (b / 1048576).toFixed(1).replace('.', ',') + ' MB';
  return (b / 1073741824).toFixed(2).replace('.', ',') + ' GB';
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
        if (f.type === 'select') el = h('select', {}, f.options.map(o => h('option', { value: o }, o)));
        else if (f.type === 'checkbox') return h('label', { class: 'switch' }, inputs[f.key] = h('input', { type: 'checkbox' }), f.label);
        else el = h('input', { type: f.type || 'text', value: f.value || '', placeholder: f.placeholder || '' });
        inputs[f.key] = el;
        return h('div', {}, h('label', {}, f.label), el);
      }),
      h('div', { class: 'row', style: null }, h('div', { class: 'grow' }),
        h('button', { class: 'btn', onclick: () => { d.close(); resolve(null); } }, 'Abbrechen'),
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
  return ask(text, [], okText || 'Ja').then(v => v !== null);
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
  const name = h('input', { autocomplete: 'username', placeholder: 'Minecraft-Name' });
  const pw = h('input', { type: 'password', autocomplete: 'current-password', placeholder: 'Passwort' });
  const code = h('input', { placeholder: 'z. B. K7QF-9XPM', autocomplete: 'one-time-code' });
  const pw1 = h('input', { type: 'password', autocomplete: 'new-password', placeholder: 'mind. 8 Zeichen' });
  const pw2 = h('input', { type: 'password', autocomplete: 'new-password' });
  const isReg = tab === 'register';
  const loginForm = h('form', { class: isReg ? 'hidden' : '', onsubmit: async e => {
    e.preventDefault(); err.textContent = '';
    try { await api('/api/login', { method: 'POST', json: { name: name.value, password: pw.value } }); start(); }
    catch (ex) { err.textContent = ex.message; }
  } }, h('label', {}, 'Minecraft-Name'), name, h('label', {}, 'Passwort'), pw,
    h('div', { class: 'row', style: null }, h('button', { class: 'btn primary', type: 'submit' }, 'Anmelden')));
  const regForm = h('form', { class: isReg ? '' : 'hidden', onsubmit: async e => {
    e.preventDefault(); err.textContent = '';
    if (pw1.value !== pw2.value) { err.textContent = 'Passwörter stimmen nicht überein.'; return; }
    try { await api('/api/register', { method: 'POST', json: { code: code.value, password: pw1.value } }); start(); }
    catch (ex) { err.textContent = ex.message; }
  } }, h('p', { class: 'muted small' }, 'Gib im Spiel /mc web ein – du bekommst einen Code, der 10 Minuten gilt. ',
      'Das Konto gehört dann zu deinem Minecraft-Namen. Passwort vergessen? Einfach neuen Code holen.'),
    h('label', {}, 'Code aus dem Spiel'), code, h('label', {}, 'Neues Passwort'), pw1,
    h('label', {}, 'Passwort wiederholen'), pw2,
    h('div', { class: 'row' }, h('button', { class: 'btn primary', type: 'submit' }, 'Konto erstellen')));
  const t1 = h('button', { class: isReg ? '' : 'on', type: 'button', onclick: () => showLogin('login') }, 'Anmelden');
  const t2 = h('button', { class: isReg ? 'on' : '', type: 'button', onclick: () => showLogin('register') }, 'Konto erstellen');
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
      nav('#/', 'Server'), nav('#/create', 'Neuer Server'), nav('#/templates', 'Vorlagen'),
      nav('#/stats', 'Statistik'), nav('#/perf', 'Leistung'), nav('#/moderation', 'Moderation'), nav('#/audit', 'Protokoll'),
      h('a', { class: 'nav', href: '/map/', target: '_blank', rel: 'noopener' }, 'Karte ↗'),
      nav('#/packs', 'Pakete'), nav('#/backups', 'Backups'), nav('#/settings', 'Einstellungen'), nav('#/nodes', 'Knoten'), nav('#/setup', 'Einrichtung'),
      h('div', { class: 'grow' }),
      h('div', { class: 'me' }, 'Angemeldet als ', h('b', {}, S.me), h('br'),
        h('a', { href: '#', onclick: async e => { e.preventDefault(); await api('/api/logout', { method: 'POST' }); showLogin(); } }, 'Abmelden'))),
    h('main', { class: 'main' }, content)), feed);
}

// ------------------------------------------------------------------ Feed

let feedEls = null;
let unread = 0;
function feedBox() {
  const msgs = h('div', { class: 'msgs' });
  const input = h('input', { placeholder: 'mc-Befehl, z. B. list oder set idle 15' });
  const badge = h('span', { class: 'muted small' }, unread ? unread + ' neu' : '/mc');
  const box = h('div', { class: 'feed' + (S.feedOpen ? ' open' : '') },
    h('div', { class: 'head', onclick: () => {
      S.feedOpen = !S.feedOpen; box.classList.toggle('open', S.feedOpen);
      unread = 0; badge.textContent = '/mc'; msgs.scrollTop = msgs.scrollHeight;
    } }, h('span', {}, 'Meldungen & Befehle'), badge),
    h('div', { class: 'body' }, msgs, h('form', { onsubmit: e => {
      e.preventDefault();
      const v = input.value.trim().replace(/^\/?mc\s+/, '');
      if (!v) return;
      input.value = '';
      cmd(...v.split(/\s+/));
    } }, input, h('button', { class: 'btn', type: 'submit' }, 'Ausführen'))));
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
    if (feedEls) feedEls.badge.textContent = unread ? unread + ' neu' : '/mc';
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

function statusOf(s) { return s.status === 'running' ? 'läuft' : s.status === 'starting' ? 'startet'
  : s.status === 'busy' ? 'beschäftigt' : 'schläft'; }

// ------------------------------------------------------------------ Seiten

function pageServers() {
  const grid = h('div', { class: 'grid' });
  const summary = h('div', { class: 'row' });
  const banner = h('div');
  const render = () => {
    const host = S.host;
    const nm = host.networkMaintenance;
    banner.replaceChildren(nm ? h('div', { class: 'card highlight row spread' },
      h('div', {}, h('b', {}, '⚠ Wartung: '), 'Das Netzwerk ist ' + nm.untilText + ' gesperrt' + (nm.reason ? ' – ' + nm.reason : '') + '. Nur Admins und Moderatoren kommen rein.'),
      h('button', { class: 'btn', onclick: () => cmd('maintenance', 'off') }, 'Wartung beenden')) : '');
    const run = S.servers.filter(s => s.status === 'running').length;
    const used = host.hostTotalMb ? host.hostTotalMb - host.hostFreeMb : null;
    const pct = used != null ? Math.round(used / host.hostTotalMb * 100) : 0;
    summary.replaceChildren(
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'Spieler online'), h('b', {}, host.online ?? 0)),
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'Server laufen'), h('b', {}, run + ' / ' + S.servers.length)),
      h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'RAM Hetzner (frei)'),
        h('b', {}, fmtMb(host.hostFreeMb)),
        (() => { const b = h('div', { class: 'bar' + (pct > 90 ? ' bad' : pct > 75 ? ' warn' : '') }, h('div')); b.firstChild.style.width = pct + '%'; return b; })()));
    grid.replaceChildren(...S.servers.map(serverCard));
    if (!S.servers.length) grid.append(h('div', { class: 'card muted' }, 'Noch keine Server. ', h('a', { href: '#/create' }, 'Jetzt einen erstellen')));
  };
  S.onServers = render;
  render();
  refreshServers();
  every(5000, refreshServers);
  return [h('div', { class: 'row spread' }, h('div', {}, h('h1', {}, 'Server'), h('div', { class: 'sub' }, 'Alle Server im Netzwerk')),
    h('div', { class: 'row' }, h('button', { class: 'btn', onclick: () => { cmd('update'); openFeed(); } }, 'Updates prüfen'),
      h('a', { class: 'btn primary', href: '#/create' }, '+ Neuer Server'))), setupBanner(), banner, summary, h('h2', {}, ''), grid];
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
        s.maintenance ? h('span', { class: 'badge bad', title: 'Wartung ' + s.maintenance.untilText + (s.maintenance.reason ? ' – ' + s.maintenance.reason : '') }, 'Wartung') : null,
        s.livemap ? h('a', { class: 'badge', href: '/map/#' + s.name, target: '_blank', rel: 'noopener', title: 'Live-Karte öffnen' }, 'Karte') : null,
        s.update ? h('span', { class: 'badge warn', title: s.updateFrom + ' → ' + s.update }, 'Update') : null,
        s.playerServer ? h('span', { class: 'badge', title: 'Spieler-Server von ' + s.owner }, s.access === 'private' ? 'privat' : 'Spieler') : null,
        s.node && s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null,
        s.alwaysOn ? h('span', { class: 'badge on' }, 'immer an') : null,
        s.pregen ? h('span', { class: 'badge warn', title: 'Gesperrt, bis die Welt vorgeneriert ist' }, 'generiert') : null,
        s.directOnly ? h('span', { class: 'badge warn', title: 'Läuft ohne Proxy – Spieler verbinden sich direkt über ' + s.direct }, 'direkt') : null)),
    h('div', { class: 'meta' },
      typeText(s) + ' · ' + s.ram + ' · ' + statusOf(s)
        + (running ? ' · ' + s.players + ' Spieler' : ''),
      running && s.limitMb ? h('div', { class: 'small' }, 'RAM ' + fmtMb(s.memMb) + ' / ' + fmtMb(s.limitMb) + ' · CPU ' + s.cpu + ' %',
        s.tps != null ? h('span', { class: s.tps < 15 ? 'tps bad' : s.tps < 18 ? 'tps warn' : 'tps' }, ' · TPS ' + String(s.tps).replace('.', ',')) : null) : null,
      running && s.limitMb ? bar : null,
      s.modded || s.directOnly ? h('div', { class: 'small mono' }, s.direct) : null,
      s.pregen ? h('div', { class: 'small' }, 'Vorgenerierung: ' + s.pregen.text, pregenBar(s.pregen)) : null),
    h('div', { class: 'actions' },
      running ? h('button', { class: 'btn small', onclick: () => cmd('stop', s.name) }, 'Stoppen')
        : h('button', { class: 'btn small primary', disabled: s.status !== 'sleeping', onclick: () => cmd('start', s.name) }, 'Starten'),
      running ? h('button', { class: 'btn small', onclick: () => cmd('restart', s.name, '30') }, 'Neustart') : null,
      h('a', { class: 'btn small', href: '#/server/' + s.name + '/console' }, 'Konsole'),
      h('a', { class: 'btn small', href: '#/server/' + s.name + '/files' }, 'Dateien'),
      h('a', { class: 'btn small', href: '#/server/' + s.name }, 'Mehr …')));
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
  if (s.pack) return 'Modpack ' + s.pack;
  if (s.software) return 'Eigene Jar (' + s.software + ') ' + v;
  return s.type + ' ' + v + (s.experimental ? ' (experimental)' : '');
}

// ---------- Server-Detail

function pageServer(name, tab) {
  tab = tab || 'overview';
  const head = h('div');
  const body = h('div');
  const tabs = [['overview', 'Übersicht'], ['console', 'Konsole'], ['files', 'Dateien'], ['plugins', 'Plugins/Mods'], ['perf', 'Leistung'], ['modpack', 'Modpack'], ['backups', 'Backups'], ['actions', 'Aktionen']];
  const renderHead = () => {
    const s = S.servers.find(x => x.name === name);
    if (!s) { head.replaceChildren(h('h1', {}, name), h('div', { class: 'sub' }, 'Lädt … (oder gibt es nicht mehr)')); return; }
    const running = s.status === 'running';
    head.replaceChildren(
      h('div', { class: 'row spread' },
        h('div', {}, h('div', { class: 'row' }, h('span', { class: 'dot ' + s.status }), h('h1', {}, s.name),
          s.node && s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null),
          h('div', { class: 'sub' }, typeText(s) + ' · ' + s.ram + ' · ' + statusOf(s)
            + (running ? ' · ' + s.players + ' Spieler' : ''))),
        h('div', { class: 'row' },
          running ? h('button', { class: 'btn', onclick: () => cmd('stop', name) }, 'Stoppen')
            : h('button', { class: 'btn primary', disabled: s.status !== 'sleeping', onclick: () => cmd('start', name) }, 'Starten'),
          running ? h('button', { class: 'btn', onclick: () => cmd('restart', name, '30') }, 'Neustart (30 s)') : null)),
      h('div', { class: 'tabs' }, tabs.filter(([id]) => id !== 'modpack' || ['fabric', 'neoforge', 'forge'].includes(s.type)).map(([id, label]) =>
        h('button', { class: id === tab ? 'on' : '', onclick: () => { location.hash = '#/server/' + name + '/' + id; } }, label))));
  };
  S.onServers = renderHead;
  renderHead();
  refreshServers();
  every(5000, refreshServers);
  const views = { overview: tabOverview, console: tabConsole, files: tabFiles, plugins: tabPlugins, perf: tabPerf, modpack: tabModpack, backups: tabBackups, actions: tabActions };
  body.append(...[].concat((views[tab] || tabOverview)(name)));
  return [head, body];
}

function tabOverview(name) {
  const box = h('div', { class: 'grid' });
  const render = () => {
    const s = S.servers.find(x => x.name === name);
    if (!s) return;
    box.replaceChildren(...[
      s.update ? h('div', { class: 'card highlight' }, h('h3', {}, 'Update verfügbar'),
        h('p', { class: 'muted' }, s.updateFrom + ' → ' + s.update + (s.status === 'running' ? ' · der Server wird dafür kurz neu gestartet.' : '')),
        h('button', { class: 'btn primary', onclick: async () => {
          const msg = s.type === 'modpack' ? 'Modpack von ' + name + ' auf ' + s.update + ' aktualisieren? Mods können sich ändern – alte Welten laufen meist weiter.'
            : name + ' auf Minecraft ' + s.update + ' aktualisieren? Die Welt wird umgestellt, ein Zurück gibt es nicht.';
          if (await confirmBox(msg, 'Aktualisieren')) { cmd('update', name, 'confirm'); openFeed(); }
        } }, 'Jetzt aktualisieren')) : null,
      s.pregen ? h('div', { class: 'card highlight' }, h('h3', {}, 'Welt wird vorgeneriert'),
        h('p', { class: 'muted' }, s.pregen.text + ' · Der Server ist gesperrt, bis alles fertig ist; wer beitreten will, wird danach automatisch verbunden.'),
        pregenBar(s.pregen),
        h('button', { class: 'btn small', onclick: async () => { if (await confirmBox('Vorgenerierung von ' + name + ' abbrechen? Der Rest der Welt entsteht dann beim Erkunden.', 'Abbrechen')) cmd('pregen', name, 'stop'); } }, 'Abbrechen')) : null,
      h('div', { class: 'card' }, h('h3', {}, 'Verbinden'),
        h('p', { class: 'muted' }, s.directOnly ? s.software + ' läuft ohne Proxy – im Mehrspieler-Menü diese Adresse hinzufügen (Port in der Hetzner-Firewall freigeben):'
          : s.modded ? 'Mod-Server: direkt verbinden mit' : 'In der Lobby über den Kompass oder direkt:'),
        h('div', { class: 'mono' }, s.direct || ('/mc join ' + s.name))),
      h('div', { class: 'card' }, h('h3', {}, 'Immer an'),
        h('p', { class: 'muted' }, 'Kein Schlafmodus, startet nach Absturz neu.'),
        h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: s.alwaysOn,
          onchange: e => cmd('always', name, e.target.checked ? 'on' : 'off') }), s.alwaysOn ? 'an' : 'aus')),
      h('div', { class: 'card' }, h('h3', {}, 'OP geben'),
        h('p', { class: 'muted' }, 'Nur wenn der Server läuft.'),
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask('OP auf ' + name, [{ key: 'p', label: 'Spielername' }]);
          if (v && v.p) cmd('op', name, v.p);
        } }, 'Spieler auswählen …')),
      s.playerServer ? h('div', { class: 'card' }, h('h3', {}, 'Spieler-Server'),
        h('p', { class: 'muted' }, 'Gehört ' + s.owner + ' · ' + (s.access === 'private' ? 'privat' : 'offen')
          + (s.members && s.members.length ? ' · eingeladen: ' + s.members.join(', ') : '')),
        h('div', { class: 'row' },
          h('button', { class: 'btn small', onclick: () => cmd('access', name, s.access === 'private' ? 'open' : 'private') }, s.access === 'private' ? 'Öffnen' : 'Privat machen'),
          h('button', { class: 'btn small', onclick: async () => {
            const v = await ask('Spieler einladen', [{ key: 'p', label: 'Spielername' }], 'Einladen');
            if (v && v.p) cmd('access', name, 'add', v.p);
          } }, 'Einladen …'))) : null,
      h('div', { class: 'card' }, h('h3', {}, 'Details'),
        h('div', { class: 'muted small' }, 'Erstellt von ' + s.owner),
        s.tps != null ? h('div', { class: 'muted small' }, 'TPS ' + String(s.tps).replace('.', ',')) : null,
        s.packVersion ? h('div', { class: 'muted small' }, 'Pack-Version: ' + s.packVersion) : null,
        h('div', { class: 'muted small' }, 'Knoten: ' + (s.node === 'local' || !s.node ? 'Hetzner' : s.node)),
        h('button', { class: 'btn small', onclick: () => cmd('info', name) }, 'Alle Infos im Feed'))].filter(Boolean));
  };
  const prev = S.onServers;
  S.onServers = () => { prev && prev(); render(); };
  render();
  return box;
}

function tabConsole(name) {
  const out = h('div', { class: 'console' }, 'Lade Log …');
  const input = h('input', { placeholder: 'Befehl an den Server (per RCON), z. B. say Hallo oder time set day' });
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
  } }, input, h('button', { class: 'btn primary', type: 'submit' }, 'Senden'));
  return [out, form];
}

const TEXT_EXT = /\.(txt|yml|yaml|json|json5|properties|toml|cfg|conf|ini|log|md|mcmeta|sk|js|snbt|csv|xml|lang|txt)$/i;

function tabFiles(name) {
  const wrap = h('div');
  let path = '';
  const join = (a, b) => (a ? a + '/' : '') + b;
  const load = async () => {
    wrap.replaceChildren(h('div', { class: 'muted' }, 'Lade …'));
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
        f.dir ? null : h('a', { class: 'btn small', href: '/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)) + '&download=1' }, 'Laden'), ' ',
        h('button', { class: 'btn small danger', onclick: async () => {
          if (!await confirmBox((f.dir ? 'Ordner ' : 'Datei ') + f.name + ' löschen?', 'Löschen')) return;
          try { await api('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, f.name)), { method: 'DELETE' }); load(); }
          catch (e) { toast(e.message, 'err'); }
        } }, 'Löschen'))));
    wrap.replaceChildren(
      h('div', { class: 'row spread' }, crumbs, h('div', { class: 'row' },
        r.running ? h('span', { class: 'muted small' }, 'Server läuft – Änderungen wirken nach dem Neustart') : null,
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask('Neue Datei in /' + path, [{ key: 'n', label: 'Dateiname', placeholder: 'z. B. config.yml' }], 'Anlegen');
          if (v && v.n) { await upload('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(join(path, v.n)), new Blob([''])); load(); }
        } }, 'Neue Datei'),
        h('button', { class: 'btn primary', onclick: () => fileInput.click() }, 'Hochladen'), fileInput)),
      h('div', { class: 'card' }, h('table', { class: 'files' }, h('tbody', {}, rows.length ? rows : h('tr', {}, h('td', { class: 'muted' }, 'Leer'))))));
  };
  const edit = async file => {
    let r;
    try { r = await api('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(file)); }
    catch (e) { toast(e.message, 'err'); return; }
    const ta = h('textarea', { class: 'editor', spellcheck: 'false' });
    ta.value = r.text;
    wrap.replaceChildren(h('div', { class: 'row spread' }, h('b', { class: 'mono' }, file), h('div', { class: 'row' },
      h('button', { class: 'btn', onclick: load }, 'Zurück'),
      h('button', { class: 'btn primary', onclick: async () => {
        try { await upload('/api/file?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(file), new Blob([ta.value])); toast('Gespeichert', 'ok'); }
        catch (e) { toast(e.message, 'err'); }
      } }, 'Speichern'))), ta);
  };
  load();
  return wrap;
}

/** Upload mit Fortschritt (XHR, weil fetch keinen Upload-Fortschritt kennt). */
function upload(url, blob) {
  return new Promise((resolve, reject) => {
    const bar = h('div', { class: 'progress' }, h('div'));
    const t = h('div', { class: 'toast' }, 'Lade hoch … ', bar);
    if (blob.size > 200000) document.getElementById('toasts').append(t);
    const x = new XMLHttpRequest();
    x.open('PUT', url);
    x.setRequestHeader('X-Mcnet', '1');
    x.upload.onprogress = e => { if (e.lengthComputable) bar.firstChild.style.width = Math.round(e.loaded / e.total * 100) + '%'; };
    x.onload = () => {
      t.remove();
      if (x.status === 401) { showLogin(); reject(new Error('Bitte anmelden.')); return; }
      if (x.status >= 200 && x.status < 300) { let d = null; try { d = JSON.parse(x.responseText); } catch (e) { } resolve(d); }
      else { let m = 'HTTP ' + x.status; try { m = JSON.parse(x.responseText).error || m; } catch (e) { } toast(m, 'err'); reject(new Error(m)); }
    };
    x.onerror = () => { t.remove(); toast('Upload fehlgeschlagen', 'err'); reject(new Error('Upload fehlgeschlagen')); };
    x.send(blob);
  });
}

function packCards(name, reloadFiles) {
  const box = h('div', {}, h('p', { class: 'muted' }, 'Lädt Pakete …'));
  const load = async () => {
    let d;
    try { d = await api('/api/packs?server=' + encodeURIComponent(name)); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    if (!d.platform) { box.replaceChildren(); return; }
    box.replaceChildren(
      h('div', { class: 'row spread' }, h('h2', {}, 'Pakete'), h('a', { href: '#/packs', class: 'btn small' }, 'Eigene Pakete …')),
      h('div', { class: 'grid' }, d.packs.map(p => h('div', { class: 'card pack' + (p.enabled ? ' on' : '') },
        h('div', { class: 'row spread' }, h('h3', {}, p.name),
          h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: p.enabled, disabled: !p.here.length && !p.enabled, onchange: async e => {
            await cmd('packs', name, e.target.checked ? 'on' : 'off', p.id);
            setTimeout(() => { load(); if (reloadFiles) reloadFiles(); }, 3500);
          } }))),
        h('div', { class: 'muted small' }, p.description),
        h('div', { class: 'chips' }, p.here.length ? p.here.map(x => h('span', { class: 'chip' + (d.installed[x] ? ' ok' : '') }, x))
          : h('span', { class: 'muted small' }, 'Auf diesem Server nichts nötig.'))))),
      h('p', { class: 'muted small' }, 'Pakete holen beim Start die neueste passende Version (samt Abhängigkeiten) und bleiben im Zwischenspeicher. '
        + (d.running ? 'Änderungen wirken nach einem Neustart.' : '')));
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
    const q = h('input', { placeholder: d.kind + ' auf Modrinth suchen, z. B. worldedit' });
    wrap.replaceChildren(
      h('h2', {}, 'Installiert (' + d.files.length + ')'),
      h('div', { class: 'card' }, h('table', { class: 'files' }, h('tbody', {},
        d.files.length ? d.files.map(f => h('tr', {}, h('td', { class: 'mono' }, f), h('td', { class: 'num' },
          h('button', { class: 'btn small danger', onclick: async () => { await cmd('plugins', name, 'remove', ...f.split(' ')); setTimeout(load, 800); } }, 'Entfernen'))))
          : h('tr', {}, h('td', { class: 'muted' }, 'Noch nichts installiert.'))))),
      h('p', { class: 'muted small' }, d.running ? 'Änderungen wirken nach einem Neustart.' : ''),
      h('h2', {}, 'Neu installieren'),
      h('form', { class: 'row', onsubmit: async e => {
        e.preventDefault();
        if (!q.value.trim()) return;
        results.replaceChildren(h('div', { class: 'muted' }, 'Suche …'));
        try {
          const r = await action('pluginsearch', { server: name, query: q.value.trim() });
          results.replaceChildren(...(r.hits.length ? r.hits.map(hit => h('div', { class: 'card' },
            h('h3', {}, hit.title), h('div', { class: 'muted small' }, hit.description),
            h('div', { class: 'row spread' }, h('span', { class: 'muted small' }, Math.round(hit.downloads / 1000) + 'k Downloads'),
              h('button', { class: 'btn small primary', onclick: async () => { await cmd('plugins', name, 'add', hit.slug); setTimeout(load, 4000); } }, 'Installieren'))))
            : [h('div', { class: 'muted' }, 'Nichts gefunden (für diese Version/diesen Loader).')]));
        } catch (ex) { results.replaceChildren(h('div', { class: 'err' }, ex.message)); }
      } }, q, h('button', { class: 'btn primary', type: 'submit' }, 'Suchen')),
      h('div', {}, ''), results);
  };
  load();
  return [packCards(name, load), wrap];
}

function pagePacks() {
  const box = h('div', {}, h('p', { class: 'muted' }, 'Lädt …'));
  const load = async () => {
    let d;
    try { d = await api('/api/packs'); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const editor = (p) => {
      const name = h('input', { value: p ? p.name : '', placeholder: 'z. B. Survival-Basis' });
      const desc = h('input', { value: p ? p.description : '', placeholder: 'Wofür ist das Paket? (optional)' });
      const slugs = h('textarea', { rows: 4, placeholder: 'Modrinth-Namen oder -Links, je Zeile oder mit Komma\nz. B. simple-voice-chat, https://modrinth.com/plugin/chunky' }, p ? p.items.any.join('\n') : '');
      return h('div', { class: 'card form' },
        h('h3', { class: 'wide' }, p ? 'Paket „' + p.name + '“ bearbeiten' : 'Eigenes Paket anlegen'),
        h('div', {}, h('label', {}, 'Name'), name), h('div', {}, h('label', {}, 'Beschreibung'), desc),
        h('div', { class: 'wide' }, h('label', {}, 'Plugins/Mods'), slugs),
        h('p', { class: 'wide muted small' }, 'mcnet nimmt je Server, was zu dessen Plattform und Version passt – Plugins auf Paper, Mods auf Fabric/NeoForge/Forge. Nicht Passendes wird übersprungen.'),
        h('div', { class: 'wide row' }, h('button', { class: 'btn primary', onclick: async () => {
          try {
            await api('/api/packs', { method: 'POST', json: { id: p ? p.id : null, name: name.value, description: desc.value, slugs: slugs.value.split(/[\n,]+/) } });
            toast('Paket gespeichert', 'ok'); load();
          } catch (e) { toast(e.message, 'err'); }
        } }, 'Speichern'),
        p ? h('button', { class: 'btn danger', onclick: async () => {
          if (!await confirmBox('Paket „' + p.name + '“ löschen? Auf Servern bleibt es liegen, bis man es dort ausschaltet.', 'Löschen')) return;
          try { await api('/api/packs', { method: 'POST', json: { op: 'delete', id: p.id } }); load(); } catch (e) { toast(e.message, 'err'); }
        } }, 'Löschen') : null));
    };
    const pf = { plugin: 'Paper/Purpur', fabric: 'Fabric', neoforge: 'NeoForge', forge: 'Forge' };
    box.replaceChildren(
      h('h2', {}, 'Eingebaut'),
      h('div', { class: 'grid' }, d.packs.filter(p => p.builtin).map(p => h('div', { class: 'card' }, h('h3', {}, p.name),
        h('div', { class: 'muted small' }, p.description),
        ...Object.entries(p.items).map(([k, v]) => h('div', { class: 'small' }, h('b', {}, pf[k] + ': '), v.length ? v.join(', ') : '–'))))),
      h('h2', {}, 'Eigene'),
      ...d.packs.filter(p => !p.builtin).map(p => editor(p)),
      editor(null));
  };
  load();
  return [h('h1', {}, 'Pakete'), h('div', { class: 'sub' }, 'Plugin-/Mod-Bündel, die man je Server mit einem Schalter an- und ausmacht'), box];
}

function tabActions(name) {
  const zip = h('input', { type: 'file', accept: '.zip', class: 'hidden', onchange: async () => {
    const f = zip.files[0];
    if (!f || !await confirmBox('Welt in ' + name + ' durch ' + f.name + ' ersetzen? Die alte bleibt als world.old-… liegen.', 'Hochladen')) return;
    try { await upload('/api/world?server=' + encodeURIComponent(name), f); toast('Welt eingesetzt', 'ok'); } catch (e) { /* Toast kam schon */ }
  } });
  const card = (title, text, btn) => h('div', { class: 'card' }, h('h3', {}, title), h('p', { class: 'muted' }, text), btn);
  const cur = S.servers.find(x => x.name === name) || {};
  return h('div', { class: 'grid' },
    card('Live-Karte', cur.livemap ? 'Die Karte ist an. Spieler finden sie mit /map im Spiel.'
      : 'Draufsicht der Welt mit Spielern in Echtzeit – öffentlich über den Karten-Link. Kostet beim ersten Malen etwas CPU.',
      cur.livemap ? h('div', { class: 'row' },
        h('a', { class: 'btn', href: '/map/#' + name, target: '_blank', rel: 'noopener' }, 'Öffnen ↗'),
        h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'render'); } }, 'Neu malen'),
        h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'off'); setTimeout(route, 1200); } }, 'Ausschalten'))
        : h('button', { class: 'btn', onclick: () => { cmd('livemap', name, 'on'); setTimeout(route, 1200); } }, 'Karte einschalten')),
    card('Wartung', cur.maintenance ? 'In Wartung ' + cur.maintenance.untilText + (cur.maintenance.reason ? ' – ' + cur.maintenance.reason : '') + '.'
      : 'Nur Admins und Moderatoren dürfen rein, alle anderen landen in der Lobby.',
      cur.maintenance ? h('button', { class: 'btn', onclick: () => { cmd('maintenance', name, 'off'); setTimeout(route, 1200); } }, 'Wartung beenden')
        : h('button', { class: 'btn', onclick: () => maintenanceDialog(name) }, 'Wartung starten …')),
    card('Klonen', 'Kopie samt Welt unter neuem Namen (Server muss gestoppt sein).', h('button', { class: 'btn', onclick: async () => {
      const v = await ask('Kopie von ' + name, [{ key: 'n', label: 'Name der Kopie' }], 'Klonen');
      if (v && v.n) cmd('clone', name, v.n.toLowerCase());
    } }, 'Klonen …')),
    card('Als Vorlage speichern', 'Typ, Version, Optionen, Plugins & Configs – auf Wunsch mit Welt.', h('button', { class: 'btn', onclick: async () => {
      const v = await ask('Vorlage aus ' + name, [{ key: 'n', label: 'Name der Vorlage', value: name }, { key: 'w', type: 'checkbox', label: 'Welt mitspeichern (Server gestoppt)' }], 'Speichern');
      if (v && v.n) cmd('template', 'save', v.n.toLowerCase(), name, ...(v.w ? ['mitwelt'] : []));
    } }, 'Speichern …')),
    (S.meta && S.meta.nodes && S.meta.nodes.length > 1) ? card('Umziehen', 'Samt Welt auf einen anderen Knoten verschieben (Server gestoppt).', h('button', { class: 'btn', onclick: async () => {
      const cur = (S.servers.find(x => x.name === name) || {}).node || 'local';
      const opts = S.meta.nodes.filter(n => n !== cur);
      const v = await ask('Wohin soll ' + name + '?', [{ key: 'n', label: 'Knoten', type: 'select', options: opts }], 'Umziehen');
      if (v && v.n) { cmd('move', name, v.n); openFeed(); }
    } }, 'Umziehen …')) : null,
    card('Welt hochladen', 'Eine .zip mit level.dat (Server gestoppt).', h('div', {}, h('button', { class: 'btn', onclick: () => zip.click() }, 'Zip auswählen …'), zip)),
    card('Neue Map per Link', 'Direkter https-Link zu einer .zip (Server gestoppt).', h('button', { class: 'btn', onclick: async () => {
      const v = await ask('Neue Map für ' + name, [{ key: 'u', label: 'Link', placeholder: 'https://…/map.zip' }], 'Einsetzen');
      if (v && v.u) cmd('map', name, v.u);
    } }, 'Link eingeben …')),
    card('Welt zurücksetzen', 'Löscht die Welt; Map/Vorlage wird neu eingesetzt (Server gestoppt).', h('button', { class: 'btn danger', onclick: async () => {
      if (await confirmBox('Welt von ' + name + ' wirklich zurücksetzen?', 'Zurücksetzen')) cmd('reset', name, 'confirm');
    } }, 'Zurücksetzen …')),
    card('Server löschen', 'Container, Welt und alle Dateien – endgültig.', h('button', { class: 'btn danger', onclick: async () => {
      const v = await ask('Zum Löschen den Namen eingeben: ' + name, [{ key: 'n', label: 'Name' }], 'Endgültig löschen');
      if (v && v.n === name) { cmd('delete', name, 'confirm'); location.hash = '#/'; }
      else if (v) toast('Name stimmt nicht – nichts gelöscht.', 'err');
    } }, 'Löschen …')));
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
  const types = [['paper', 'Paper (Plugins)'], ['purpur', 'Purpur'], ['vanilla', 'Vanilla (Fabric ohne Mods)'], ['fabric', 'Fabric'],
    ['modpack', 'Modpack (CurseForge/Modrinth)'], ['neoforge', 'NeoForge'], ['forge', 'Forge'], ['custom', 'Eigene Server-Jar']];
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
    if (!/^[a-z0-9][a-z0-9-]{0,23}$/.test(name)) { err.textContent = 'Name: a-z, 0-9 und -, max. 24 Zeichen.'; return; }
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
      if (!jar) { err.textContent = 'Bitte eine .jar hochladen oder einen Download-Link angeben.'; return; }
      opt('jar', jar);
      if (f.jarkind.value) opt('jarkind', f.jarkind.value);
    }
    opt('modrinth', f.modrinth.value);
    for (const x of f.extra.value.trim().split(/\s+/)) if (x.includes('=')) args.push(x);
    await cmd(...args);
    toast('Wird erstellt – Fortschritt unten in den Meldungen.', 'ok');
    openFeed();
    location.hash = '#/';
  } },
    field('name', 'Name', h('input', { placeholder: 'z. B. survival', required: true })),
    field('type', 'Typ', sel([['', '— aus Vorlage —'], ...types], 'paper')),
    field('version', 'Minecraft-Version', h('input', { list: 'versions', placeholder: 'leer = neueste' })),
    field('ram', 'RAM', h('input', { placeholder: m.defaultRam ? 'Standard ' + m.defaultRam + ' (max. ' + m.maxRam + ')' : 'z. B. 3G' })),
    field('node', 'Knoten', sel((m.nodes || ['local']).map(n => [n, n === 'local' ? 'Hetzner' : n]), 'local')),
    field('template', 'Vorlage', sel([['', '— keine —']])),
    packBox,
    field('mode', 'Spielmodus', sel([['', 'Standard'], 'survival', 'creative', 'adventure'])),
    field('difficulty', 'Schwierigkeit', sel([['', 'Standard'], 'peaceful', 'easy', 'normal', 'hard'])),
    field('level', 'Welt', sel([['', 'Standard'], 'normal', 'flat', 'amplified', 'large_biomes'])),
    field('seed', 'Seed', h('input', { placeholder: 'leer = zufällig' })),
    field('pregen', 'Vorgenerieren: Radius in Blöcken', h('input', { type: 'number', min: 100, max: 30000, step: 100, placeholder: 'leer = aus, z. B. 2000',
      oninput: () => { const r = +f.pregen.value; pregenHint.textContent = r >= 100 ? '≈ ' + Math.round((2 * r / 16) ** 2).toLocaleString('de-DE') + ' Chunks – Server ist gesperrt, bis alles generiert ist' : ''; } })),
    h('div', {}, h('label', {}, ' '), h('label', { class: 'checkline' }, f.border = h('input', { type: 'checkbox' }), ' Weltgrenze auf den Radius setzen')),
    h('div', { class: 'wide muted small' }, pregenHint),
    h('div', { class: 'wide' }, h('label', {}, 'Plugin-/Mod-Pakete ', h('a', { href: '#/packs', class: 'small' }, '(verwalten)')), packChecks),
    field('map', 'Map-Link (optional)', h('input', { placeholder: 'https://…/map.zip' }), true),
    field('modrinth', 'Modrinth-Projekte (optional)', h('input', { placeholder: 'z. B. lithium,worldedit' }), true),
    field('extra', 'Weitere Optionen (optional)', h('input', { placeholder: 'z. B. pvp=false view=12 java=21' }), true),
    h('div', { class: 'wide row' }, h('button', { class: 'btn primary', type: 'submit' }, 'Server erstellen'), err));
  f.pack = h('input', { placeholder: 'curseforge:<slug>, modrinth:<slug> oder Link' });
  f.loader = sel(['neoforge', 'forge', 'fabric']);
  f.loaderversion = h('input', { placeholder: 'optional, z. B. 21.1.249' });
  f.experimental = h('input', { type: 'checkbox' });
  f.jarUrl = h('input', { placeholder: 'https://…/server.jar' });
  f.jarUpload = null;
  f.jarkind = sel([['', 'automatisch erkennen'], ['paper', 'Paper-basiert (über das Netzwerk)'],
    ['fabric', 'Fabric (über das Netzwerk)'], ['direct', 'Direktverbindung (eigener Port)']]);
  const jarInfo = h('div', { class: 'muted small' }, 'Paper/Purpur/Folia und Fabric laufen ganz normal über die Lobby. '
    + 'Vanilla, Spigot, Forge & Co. können nicht hinter dem Proxy laufen – sie bekommen einen eigenen Port und man verbindet sich direkt.');
  const jarFile = h('input', { type: 'file', accept: '.jar', onchange: async () => {
    const file = jarFile.files[0];
    if (!file) return;
    f.jarUpload = null; f.jarUrl.value = '';
    jarInfo.textContent = 'Lade ' + file.name + ' hoch …';
    try {
      const d = await upload('/api/jar', file);
      f.jarUpload = d.jar;
      jarInfo.textContent = 'Erkannt: ' + d.software + (d.version ? ' ' + d.version : '') + ' – ' + d.kindLabel + '.';
      if (d.version && !f.version.value.trim()) f.version.value = d.version;
    } catch (e) { jarInfo.textContent = e.message; jarFile.value = ''; }
  } });
  const updatePack = () => {
    const t = f.type.value;
    packBox.replaceChildren(...[
      t === 'paper' ? h('div', { class: 'wide' }, h('label', { class: 'checkline' }, f.experimental,
        ' Experimental-Builds (neue Minecraft-Versionen, bevor Paper sie als stabil freigibt)')) : null,
      t === 'custom' ? h('div', {}, h('label', {}, 'Jar hochladen'), jarFile) : null,
      t === 'custom' ? h('div', {}, h('label', {}, '… oder Download-Link'), f.jarUrl) : null,
      t === 'custom' ? h('div', {}, h('label', {}, 'Art'), f.jarkind) : null,
      t === 'custom' ? h('div', { class: 'wide' }, jarInfo) : null,
      t === 'modpack' ? h('div', { class: 'wide' }, h('label', {}, 'Modpack'), f.pack) : null,
      t === 'modpack' ? h('div', {}, h('label', {}, 'Loader'), f.loader) : null,
      t === 'neoforge' || t === 'forge' ? h('div', {}, h('label', {}, 'Loader-Version'), f.loaderversion) : null].filter(Boolean));
  };
  f.type.addEventListener('change', updatePack);
  updatePack();
  action('templates').then(d => {
    for (const t of d.templates) f.template.append(h('option', { value: t.name }, t.name + ' (' + t.type + ' ' + t.version + ')'));
    const pre = new URLSearchParams(location.hash.split('?')[1] || '').get('template');
    if (pre) { f.template.value = pre; f.type.value = ''; }
  }).catch(() => { });
  return [h('h1', {}, 'Neuer Server'), h('div', { class: 'sub' }, 'Wird erstellt und gestartet; Fortschritt erscheint unten in den Meldungen.'),
    h('div', { class: 'card' }, form), versions];
}

// ---------- Vorlagen

function pageTemplates() {
  const grid = h('div', { class: 'grid' });
  const load = () => action('templates').then(d => {
    grid.replaceChildren(...(d.templates.length ? d.templates.map(t => h('div', { class: 'card' },
      h('h3', {}, t.name),
      h('div', { class: 'muted' }, t.type + ' ' + t.version + (t.ram ? ' · ' + t.ram : '')),
      h('div', { class: 'muted small' }, t.world ? 'mit Welt' : t.files ? 'mit Plugins/Configs' : 'nur Einstellungen', t.map ? ' · Map' : ''),
      h('div', { class: 'row' },
        h('a', { class: 'btn small primary', href: '#/create?template=' + encodeURIComponent(t.name) }, 'Server daraus'),
        h('button', { class: 'btn small danger', onclick: async () => {
          if (await confirmBox('Vorlage ' + t.name + ' löschen?', 'Löschen')) { await cmd('template', 'delete', t.name); setTimeout(load, 800); }
        } }, 'Löschen'))))
      : [h('div', { class: 'card muted' }, 'Noch keine Vorlagen. Speichern geht bei jedem Server unter „Aktionen“.')]));
  }).catch(e => grid.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  return [h('h1', {}, 'Vorlagen'), h('div', { class: 'sub' }, 'Wiederverwendbare Server-Rezepte'), grid];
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
      field('maxrunning', 'Max. gleichzeitig (Hetzner)', st.maxrunning),
      field('defaultram', 'Standard-RAM', st.defaultram),
      field('maxram', 'Max. RAM pro Server', st.maxram),
      field('idle', 'Schlafen nach (Minuten leer, 0 = nie)', st.idle),
      field('restart', 'Täglicher Neustart (HH:mm, leer = aus)', st.restart),
      field('address', 'Adresse für Direktverbindungen', st.address, 'name.duckdns.org:25566'),
      h('div', { class: 'wide' }, h('label', {}, 'MOTD (MiniMessage)'), f.motd = h('input', { value: st.motd || '' })),
      h('div', { class: 'wide row' }, h('button', { class: 'btn primary', type: 'submit' }, 'Speichern')));
    const wlName = h('input', { placeholder: 'Spielername' });
    const adName = h('input', { placeholder: 'Spielername' });
    wrap.replaceChildren(
      h('div', { class: 'card' }, form),
      h('h2', {}, 'Whitelist'),
      h('div', { class: 'card' },
        h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: wl.enabled, onchange: e => { cmd('whitelist', e.target.checked ? 'on' : 'off'); setTimeout(load, 900); } }),
          'Whitelist ' + (wl.enabled ? 'an' : 'aus') + ' (Admins kommen immer rein)'),
        h('div', { class: 'row' }, ...wl.players.map(p => h('span', { class: 'badge' }, p, ' ',
          h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('whitelist', 'remove', p); setTimeout(load, 900); } }, '×')))),
        h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (wlName.value.trim()) { cmd('whitelist', 'add', wlName.value.trim()); wlName.value = ''; setTimeout(load, 900); } } },
          wlName, h('button', { class: 'btn', type: 'submit' }, 'Hinzufügen'))),
      h('h2', {}, 'Admins'),
      h('div', { class: 'card' },
        h('div', { class: 'muted small' }, 'Fest (aus .env): ' + (ad.fixed.join(', ') || '–')),
        h('div', { class: 'row' }, ...ad.extra.map(p => h('span', { class: 'badge' }, p, ' ',
          h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('admins', 'remove', p); setTimeout(load, 900); } }, '×')))),
        h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (adName.value.trim()) { cmd('admins', 'add', adName.value.trim()); adName.value = ''; setTimeout(load, 900); } } },
          adName, h('button', { class: 'btn', type: 'submit' }, 'Admin hinzufügen'))),
      h('h2', {}, 'Spieler-Server'),
      creatorsCard(load),
      h('h2', {}, 'Dashboard-Konten'),
      h('div', { class: 'card' }, h('p', { class: 'muted' }, 'Neue Konten entstehen nur über /mc web im Spiel. Konto löschen:'),
        h('button', { class: 'btn', onclick: async () => {
          const v = await ask('Dashboard-Konto löschen', [{ key: 'n', label: 'Spielername' }], 'Löschen');
          if (v && v.n) cmd('web', 'remove', v.n);
        } }, 'Konto löschen …'), ' ', h('button', { class: 'btn', onclick: () => { cmd('web', 'list'); openFeed(); } }, 'Konten anzeigen')));
  };
  load();
  return [h('h1', {}, 'Einstellungen'), h('div', { class: 'sub' }, 'Gelten sofort im ganzen Netzwerk'), wrap];
}

function creatorsCard(reload) {
  const box = h('div', { class: 'card' }, h('div', { class: 'muted' }, 'Lädt …'));
  const name = h('input', { placeholder: 'Spielername' });
  const count = h('input', { placeholder: 'Anzahl' });
  const ram = h('input', { placeholder: 'RAM, z. B. 3G' });
  // Liste kommt als Meldung von /mc creators – hier nur Formulare
  box.replaceChildren(
    h('p', { class: 'muted' }, 'Freigeschaltete Spieler dürfen eigene Server erstellen (privat, Freunde einladen mit /mc access oder /invite).'),
    h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (name.value.trim()) { cmd('creators', 'add', name.value.trim()); name.value = ''; } } },
      name, h('button', { class: 'btn', type: 'submit' }, 'Freischalten'),
      h('button', { class: 'btn danger', type: 'button', onclick: () => { if (name.value.trim()) { cmd('creators', 'remove', name.value.trim()); name.value = ''; } } }, 'Entziehen')),
    h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (count.value.trim() && ram.value.trim()) cmd('creators', 'limit', count.value.trim(), ram.value.trim()); } },
      count, ram, h('button', { class: 'btn', type: 'submit' }, 'Limit setzen')),
    h('button', { class: 'btn small', onclick: () => { cmd('creators'); openFeed(); } }, 'Wer ist freigeschaltet?'));
  return box;
}

// ---------- Statistik

function pageStats() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, 'Lädt …'));
  const days = ['Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa', 'So'];
  const dur = sec => { const hh = Math.floor(sec / 3600); const mm = Math.floor(sec % 3600 / 60); return hh ? hh + ' h ' + mm + ' min' : mm + ' min'; };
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
        const c = h('span', { class: 'cell', title: days[dd] + ' ' + hr + ':00 – Ø ' + String(v).replace('.', ',') + ' Spieler' });
        c.style.opacity = v ? (0.15 + 0.85 * v / maxHeat).toFixed(2) : '0.05';
        heat.append(c);
      }
    }
    const maxDay = Math.max(1, ...d.days.map(x => x.peak));
    const daysBox = h('div', { class: 'days' }, ...d.days.map(x => {
      const col = h('div', { class: 'daycol', title: x.day + ': max. ' + x.peak + ' gleichzeitig, ' + x.players + ' Spieler' }, h('div'));
      col.firstChild.style.height = Math.max(3, Math.round(x.peak / maxDay * 100)) + '%';
      return col;
    }));
    wrap.replaceChildren(
      h('div', { class: 'row' },
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'Spieler insgesamt'), h('b', {}, d.totalPlayers)),
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'Heute aktiv'), h('b', {}, d.today)),
        h('div', { class: 'card stat' }, h('span', { class: 'muted small' }, 'Gespielt insgesamt'), h('b', {}, dur(d.totalSeconds)))),
      h('h2', {}, 'Ranglisten'),
      rankings(barRow),
      h('h2', {}, 'Beliebteste Server'),
      h('div', { class: 'card' }, d.servers.length ? d.servers.map(x => barRow(x.name, x.seconds, maxS, dur(x.seconds))) : h('div', { class: 'muted' }, 'Noch keine Daten.')),
      h('h2', {}, 'Stoßzeiten'),
      h('div', { class: 'card' }, h('p', { class: 'muted small' }, 'Durchschnittlich gleichzeitig online, nach Wochentag und Uhrzeit.'), heat),
      h('h2', {}, 'Letzte 30 Tage'),
      h('div', { class: 'card' }, h('p', { class: 'muted small' }, 'Höchste Zahl gleichzeitig online pro Tag.'), daysBox));
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  return [h('h1', {}, 'Statistik'), h('div', { class: 'sub' }, 'Wer spielt wann und wo'), wrap];
}

/** Ranglisten aus den Welten (Kills, Blöcke, Strecke …) – pro Server/Netzwerk, gesamt/Woche, mit Spielerprofil. */
function rankings(barRow) {
  const st = { metric: 'playtime', server: '*', period: 'total' };
  const metricSel = h('select', { class: 'fit' });
  const serverSel = h('select', { class: 'fit' });
  const periodSel = h('select', { class: 'fit' }, h('option', { value: 'total' }, 'Gesamt'), h('option', { value: 'week' }, 'Diese Woche'));
  const playerSel = h('select', { class: 'fit' });
  const board = h('div', {}, h('div', { class: 'muted' }, 'Lädt …'));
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
    }) : [h('div', { class: 'muted' }, 'Noch keine Daten.')]));
  }).catch(e => board.replaceChildren(h('div', { class: 'err' }, e.message)));
  const openPlayer = name => {
    profile.classList.remove('hidden');
    profile.replaceChildren(h('div', { class: 'muted' }, 'Lädt …'));
    q('player', { name }).then(p => {
      const cols = p.metrics.filter(m => m.total > 0);
      profile.replaceChildren(
        h('div', { class: 'row between' }, h('h3', {}, p.name), h('button', { class: 'btn small', onclick: () => profile.classList.add('hidden') }, 'Schließen')),
        h('div', { class: 'statgrid' }, ...cols.map(m => h('div', { class: 'card stat' },
          h('span', { class: 'muted small' }, m.label + (m.rank ? ' · Platz ' + m.rank : '')), h('b', {}, m.totalText),
          m.week > 0 ? h('span', { class: 'muted small' }, 'diese Woche ' + m.weekText) : null))),
        p.servers.length ? h('div', { class: 'tablecard' }, h('table', { class: 'perf statsrv' },
          h('thead', {}, h('tr', {}, h('th', {}, 'Server'), ...cols.map(m => h('th', {}, m.label)))),
          h('tbody', {}, ...p.servers.map(x => h('tr', {}, h('td', {}, x.server), ...cols.map(m => h('td', { class: 'right' }, x.values[m.id]))))))) : null);
    }).catch(e => profile.replaceChildren(h('div', { class: 'err' }, e.message)));
  };
  const renderPub = m => {
    const cb = h('input', { type: 'checkbox' });
    cb.checked = !!m.public;
    cb.addEventListener('change', () => api('/api/gamestats', { method: 'POST', json: { public: cb.checked } })
      .then(r => { toast('Öffentliche Statistik-Seite ' + (r.public ? 'an' : 'aus')); m.public = r.public; renderPub(m); })
      .catch(e => toast(e.message, 'err')));
    pub.replaceChildren(h('label', { class: 'checkline' }, cb, ' Öffentliche Seite (für alle mit dem Link)'),
      m.publicUrl && m.public ? h('a', { href: m.publicUrl, target: '_blank', rel: 'noopener' }, m.publicUrl)
        : h('span', { class: 'muted small' }, m.publicUrl ? 'aus' : 'braucht die Live-Karte (Karten-Port)'),
      h('span', { class: 'muted small' }, m.lastScan ? 'Welten gelesen: ' + new Date(m.lastScan).toLocaleString('de-DE') : 'Welten werden zum ersten Mal gelesen …'));
  };
  q('meta').then(m => {
    metricSel.replaceChildren(...m.metrics.map(x => h('option', { value: x.id }, x.label)));
    serverSel.replaceChildren(h('option', { value: '*' }, 'Ganzes Netzwerk'), ...m.servers.map(x => h('option', { value: x }, x)));
    playerSel.replaceChildren(h('option', { value: '' }, 'Spieler ansehen …'), ...m.players.map(x => h('option', { value: x }, x)));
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
        h('div', { class: 'muted' }, n.servers + ' Server · RAM ' + fmtMb(used) + ' / ' + fmtMb(total) + (n.local ? ' (Host)' : ' (Budget)')),
        bar,
        n.disk >= 0 ? h('div', { class: 'muted small' }, 'Platte ' + n.disk + ' % belegt') : null,
        n.proxmox ? h('div', { class: 'muted small' }, n.online
          ? (n.sleepInMin != null ? 'Proxmox: fährt in ' + n.sleepInMin + ' min herunter, wenn nichts startet' : 'Proxmox: an')
          : 'Proxmox: schläft – fährt beim nächsten Start automatisch hoch') : null,
        !n.online && n.proxmox ? h('button', { class: 'btn small', onclick: () => { cmd('nodes', 'wake', n.name); openFeed(); } }, 'Jetzt hochfahren') : null,
        n.online || n.poweredOff ? null : h('div', { class: 'err small' }, n.error || 'nicht erreichbar'));
    }));
    if (d.nodes.length === 1) grid.append(h('div', { class: 'card muted' }, 'Noch kein Homelab-Knoten. Anleitung: README → „Homelab-Knoten“.'));
  }).catch(e => grid.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  every(10000, load);
  return [h('div', { class: 'row spread' }, h('div', {}, h('h1', {}, 'Knoten'), h('div', { class: 'sub' }, 'Wo deine Server laufen')),
    h('button', { class: 'btn', onclick: () => { cmd('nodes', 'reload'); setTimeout(load, 1500); } }, 'nodes.properties neu laden')), grid];
}

// ---------- Wartung (Dialog)

async function maintenanceDialog(server) {
  const v = await ask('Wartung: ' + (server || 'ganzes Netzwerk'), [
    { key: 'u', label: 'Wie lange?', type: 'select', options: ['1h', '30m', '2h', '6h', '1d', 'bis auf Weiteres'] },
    { key: 'at', label: '… oder bis Uhrzeit (HH:mm, optional)', placeholder: '18:00' },
    { key: 'r', label: 'Grund (sehen die Spieler)', placeholder: 'Update auf 1.21.4' }], 'Wartung starten');
  if (!v) return;
  const args = ['maintenance'];
  if (server) args.push(server);
  args.push('on');
  if (/^\d{1,2}:\d{2}$/.test(v.at)) args.push(v.at);
  else if (!v.u.startsWith('bis')) args.push(v.u);
  if (v.r) args.push(...v.r.split(/\s+/));
  await cmd(...args);
  setTimeout(route, 1200);
}

// ---------- Moderation

const DURATIONS = ['1h', '30m', '6h', '1d', '3d', '7d', '30d', 'dauerhaft'];

async function punishDialog(type, name) {
  const labels = { ban: 'bannen', mute: 'stummschalten', kick: 'kicken', warn: 'verwarnen' };
  const fields = [];
  if (!name) fields.push({ key: 'n', label: 'Spielername' });
  if (type === 'ban' || type === 'mute') fields.push({ key: 'd', label: 'Dauer', type: 'select', options: type === 'ban' ? ['1d', ...DURATIONS.filter(x => x !== '1d')] : DURATIONS });
  fields.push({ key: 'r', label: type === 'warn' ? 'Grund' : 'Grund (optional, sieht der Spieler)' });
  const v = await ask((name || 'Spieler') + ' ' + labels[type], fields, labels[type][0].toUpperCase() + labels[type].slice(1));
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
  const wrap = h('div', {}, h('div', { class: 'muted' }, 'Lädt …'));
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
      h('span', { class: 'muted small grow' }, (x.duration ? x.duration + ' · ' : '') + 'von ' + x.by + ' · ' + x.time + (x.reason ? ' – ' + x.reason : '')
        + (x.active ? ' · ' + x.remaining : x.liftedBy ? ' · aufgehoben von ' + x.liftedBy : x.until && x.type !== 'kick' && x.type !== 'warn' ? ' · abgelaufen' : '')),
      x.active ? h('button', { class: 'btn small', onclick: () => { cmd(x.type === 'ban' ? 'unban' : 'unmute', x.name); later(); } }, 'Aufheben') : null);
    wrap.replaceChildren(
      h('div', { class: 'grid' },
        h('div', { class: 'card' + (mt.network ? ' highlight' : '') }, h('h3', {}, 'Wartung'),
          mt.network ? h('p', {}, 'Netzwerk in Wartung ' + mt.network.untilText + (mt.network.reason ? ' – ' + mt.network.reason : '') + ' (von ' + mt.network.by + ').')
            : h('p', { class: 'muted' }, 'Das Netzwerk ist offen.'),
          srvMaint.length ? h('p', { class: 'small' }, 'Server in Wartung: ', ...srvMaint.map(([k, m]) => h('span', { class: 'badge bad', title: m.untilText }, k, ' ',
            h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('maintenance', k, 'off'); later(); } }, '×')))) : null,
          h('div', { class: 'row' },
            mt.network ? h('button', { class: 'btn', onclick: () => { cmd('maintenance', 'off'); later(); } }, 'Netzwerk öffnen')
              : h('button', { class: 'btn', onclick: () => maintenanceDialog(null) }, 'Netzwerk-Wartung …'),
            h('span', { class: 'muted small' }, 'Einzelne Server: Server → Aktionen'))),
        h('div', { class: 'card' }, h('h3', {}, 'Spieler bestrafen'),
          h('p', { class: 'muted' }, 'Gilt im ganzen Netzwerk. Admins können nicht bestraft werden, Moderatoren nur von Admins.'),
          h('div', { class: 'row' },
            h('button', { class: 'btn danger', onclick: async () => { if (await punishDialog('ban')) later(); } }, 'Bannen …'),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('mute')) later(); } }, 'Stumm …'),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('kick')) later(); } }, 'Kicken …'),
            h('button', { class: 'btn', onclick: async () => { if (await punishDialog('warn')) later(); } }, 'Verwarnen …'))),
        h('div', { class: 'card' }, h('h3', {}, 'Moderatoren'),
          h('p', { class: 'muted small' }, 'Dürfen bannen, stummschalten, kicken, verwarnen und Reports bearbeiten – keine Server verwalten.'),
          h('div', { class: 'row' }, ...(d.team || []).map(n => h('span', { class: 'badge' }, n, ' ',
            h('a', { href: '#', onclick: e => { e.preventDefault(); cmd('team', 'remove', n); later(); } }, '×'))),
            (d.team || []).length ? null : h('span', { class: 'muted small' }, 'noch keine')),
          (() => { const i = h('input', { placeholder: 'Spielername' });
            return h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (i.value.trim()) { cmd('team', 'add', i.value.trim()); i.value = ''; later(); } } },
              i, h('button', { class: 'btn', type: 'submit' }, 'Hinzufügen')); })())),
      h('h2', {}, 'Reports ', h('span', { class: 'muted small' }, d.openReports + ' offen')),
      h('div', { class: 'card' }, d.reports.length ? d.reports.map(r => row(
        h('span', { class: 'badge ' + (r.open ? 'warn' : '') }, '#' + r.id),
        h('b', {}, r.target),
        h('span', { class: 'muted small grow' }, 'gemeldet von ' + r.reporter + (r.server ? ' auf ' + r.server : '') + ' · ' + r.time + ' – ' + r.reason
          + (r.open ? '' : ' · erledigt von ' + r.closedBy + (r.note ? ' (' + r.note + ')' : ''))),
        h('button', { class: 'btn small', onclick: () => showHistory(r.target) }, 'Verlauf'),
        r.open ? h('button', { class: 'btn small primary', onclick: async () => {
          const v = await ask('Report #' + r.id + ' erledigen', [{ key: 'n', label: 'Notiz (optional)' }], 'Erledigt');
          if (v) { cmd('reports', 'close', String(r.id), ...(v.n ? v.n.split(/\s+/) : [])); later(); }
        } }, 'Erledigt') : null)) : h('div', { class: 'muted' }, 'Keine Reports.')),
      h('h2', {}, 'Aktive Strafen'),
      h('div', { class: 'card' }, d.active.length ? d.active.map(pun) : h('div', { class: 'muted' }, 'Keine aktiven Banns oder Stummschaltungen.')),
      h('h2', {}, 'Spieler nachschlagen'),
      h('div', { class: 'card' }, (() => { const i = h('input', { placeholder: 'Spielername' });
        return h('form', { class: 'row', onsubmit: e => { e.preventDefault(); if (i.value.trim()) showHistory(i.value.trim()); } },
          i, h('button', { class: 'btn', type: 'submit' }, 'Verlauf anzeigen')); })(), histBox),
      h('h2', {}, 'Letzte Einträge'),
      h('div', { class: 'card' }, (d.recent || []).length ? d.recent.map(pun) : h('div', { class: 'muted' }, 'Noch nichts passiert.')),
      h('h2', {}, 'Online (' + d.online.length + ')'),
      h('div', { class: 'card' }, d.online.length ? d.online.map(o => row(
        h('b', {}, o.name), o.staff ? h('span', { class: 'badge on' }, 'Team') : null, o.muted ? h('span', { class: 'badge warn' }, 'stumm') : null,
        h('span', { class: 'muted small grow' }, o.server || ''),
        h('button', { class: 'btn small', onclick: () => showHistory(o.name) }, 'Verlauf'),
        o.staff ? null : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('kick', o.name)) later(); } }, 'Kick'),
        o.staff ? null : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('mute', o.name)) later(); } }, 'Stumm'),
        o.staff ? null : h('button', { class: 'btn small danger', onclick: async () => { if (await punishDialog('ban', o.name)) later(); } }, 'Bann'))) : h('div', { class: 'muted' }, 'Niemand online.')));
  };
  const showHistory = async name => {
    histBox.replaceChildren(h('div', { class: 'muted' }, 'Lädt …'));
    try {
      const d = await action('history', { name });
      histBox.replaceChildren(
        h('h3', {}, d.name, ' ', d.online ? h('span', { class: 'badge on' }, 'online' + (d.server ? ' · ' + d.server : '')) : h('span', { class: 'badge' }, 'offline'),
          d.ban ? h('span', { class: 'badge bad' }, 'gebannt') : null, d.mute ? h('span', { class: 'badge warn' }, 'stumm') : null),
        d.known ? null : h('p', { class: 'muted small' }, 'War noch nie im Netzwerk – Strafen greifen beim ersten Login.'),
        d.entries.length ? h('div', {}, ...d.entries.map(x => h('div', { class: 'modrow' },
          h('span', { class: 'badge' }, x.label), h('span', { class: 'muted small grow' }, x.time + ' · von ' + x.by + (x.duration ? ' · ' + x.duration : '') + (x.reason ? ' – ' + x.reason : '')
            + (x.active ? ' · aktiv (' + x.remaining + ')' : x.liftedBy ? ' · aufgehoben' : ''))))) : h('p', { class: 'muted' }, 'Keine Einträge – sauber.'),
        h('div', { class: 'row' },
          d.ban ? h('button', { class: 'btn small', onclick: () => { cmd('unban', d.name); setTimeout(() => { showHistory(d.name); load(); }, 900); } }, 'Entbannen')
            : h('button', { class: 'btn small danger', onclick: async () => { if (await punishDialog('ban', d.name)) setTimeout(() => { showHistory(d.name); load(); }, 900); } }, 'Bannen …'),
          d.mute ? h('button', { class: 'btn small', onclick: () => { cmd('unmute', d.name); setTimeout(() => { showHistory(d.name); load(); }, 900); } }, 'Stumm aufheben')
            : h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('mute', d.name)) setTimeout(() => { showHistory(d.name); load(); }, 900); } }, 'Stumm …'),
          h('button', { class: 'btn small', onclick: async () => { if (await punishDialog('warn', d.name)) setTimeout(() => showHistory(d.name), 900); } }, 'Verwarnen …')));
      histBox.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    } catch (e) { histBox.replaceChildren(h('div', { class: 'err' }, e.message)); }
  };
  load();
  every(15000, load);
  return [h('h1', {}, 'Moderation'), h('div', { class: 'sub' }, 'Wartung, Strafen, Reports und Moderatoren'), wrap];
}

// ---------- Protokoll

function pageAudit() {
  const q = h('input', { placeholder: 'Suchen: Spieler, Server, Aktion …' });
  const via = h('select', {}, ['', 'Spiel', 'Lobby-Menü', 'Dashboard', 'Discord', 'Konsole', 'System'].map(v => h('option', { value: v }, v || 'Alle Quellen')));
  const body = h('tbody');
  const more = h('button', { class: 'btn hidden' }, 'Ältere laden');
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
    if (!body.children.length) body.append(h('tr', {}, h('td', { colspan: 5, class: 'muted' }, 'Nichts gefunden.')));
    more.classList.toggle('hidden', !d.more);
  };
  more.onclick = () => fill(true);
  let t = null;
  q.addEventListener('input', () => { clearTimeout(t); t = setTimeout(() => fill(false), 300); });
  via.addEventListener('change', () => fill(false));
  fill(false);
  return [h('h1', {}, 'Protokoll'), h('div', { class: 'sub' }, 'Wer hat wann was geändert – Spiel, Lobby-Menü, Dashboard und Discord · 90 Tage'),
    h('div', { class: 'row' }, q, via, h('button', { class: 'btn', onclick: () => fill(false) }, 'Aktualisieren')),
    h('div', { class: 'card' }, h('table', { class: 'audit' }, h('thead', {}, h('tr', {}, h('th', {}, 'Zeit'), h('th', {}, 'Wer'), h('th', {}, 'Über'), h('th', {}, 'Aktion'), h('th', {}, 'Ziel / Details'))), body), more)];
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
function num(v, d) { return v == null ? '–' : (d ? v.toFixed(d) : String(Math.round(v))).replace('.', ','); }
function ago(sec) {
  const s = Math.max(0, Math.round(Date.now() / 1000 - sec));
  if (s < 90) return 'gerade eben';
  if (s < 5400) return 'vor ' + Math.round(s / 60) + ' min';
  if (s < 172800) return 'vor ' + Math.round(s / 3600) + ' h';
  return 'vor ' + Math.round(s / 86400) + ' Tagen';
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
  if (!rows.length) box.append(h('div', { class: 'empty muted small' }, 'Noch keine Messwerte in diesem Zeitraum.'));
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

const RANGES = [['1h', '1 h'], ['6h', '6 h'], ['24h', '24 h'], ['7d', '7 Tage']];
function rangePicker(cur, onPick) {
  return h('div', { class: 'tabs small-tabs' }, RANGES.map(([id, label]) =>
    h('button', { class: id === cur ? 'on' : '', onclick: () => onPick(id) }, label)));
}

function perfCharts(kind, name) {
  let range = sessionStorage.getItem('perfRange') || '6h';
  const picker = h('div');
  const charts = h('div', { class: 'charts' }, h('div', { class: 'muted' }, 'Lädt …'));
  const load = () => api('/api/perf/series?kind=' + kind + '&name=' + encodeURIComponent(name) + '&range=' + range).then(d => {
    const f = n => d.fields.indexOf(n) + 1;
    const c = d.config;
    if (kind === 'node') {
      charts.replaceChildren(
        lineChart('CPU', d, [{ i: f('cpu'), label: 'CPU', cls: 's1' }], { max: 100, unit: ' %' }),
        lineChart('Arbeitsspeicher', d, [{ i: f('mem'), label: 'belegt', cls: 's2', scale: 1 / 1024 }, { i: f('memMax'), label: 'gesamt', cls: 's4', scale: 1 / 1024 }],
          { unit: ' GB', digits: 1, refs: [] }),
        lineChart('Platte', d, [{ i: f('disk'), label: 'belegt', cls: 's3' }], { max: 100, unit: ' %', refs: [{ v: c.diskPercent, label: 'Warnung ' + c.diskPercent + ' %' }] }));
      return;
    }
    const hasChunks = d.rows.some(r => r[f('chunks')] != null);
    charts.replaceChildren(...[
      lineChart('TPS', d, [{ i: f('tps'), label: 'TPS', cls: 's1' }], { max: 20, digits: 1, refs: [{ v: c.lagTps, label: 'Lag unter ' + num(c.lagTps, 1) }] }),
      lineChart('Tick-Zeit', d, [{ i: f('mspt'), label: 'Ø', cls: 's2' }, { i: f('p95'), label: '95 %', cls: 's3' }],
        { unit: ' ms', digits: 1, refs: [{ v: 50, label: '50 ms = Grenze für 20 TPS' }] }),
      lineChart('CPU', d, [{ i: f('cpu'), label: 'CPU', cls: 's1' }], { unit: ' %' }),
      lineChart('Arbeitsspeicher', d, [{ i: f('mem'), label: 'belegt', cls: 's2', scale: 1 / 1024 }, { i: f('memMax'), label: 'Grenze', cls: 's4', scale: 1 / 1024 }],
        { unit: ' GB', digits: 1 }),
      lineChart('Spieler', d, [{ i: f('players'), label: 'Spieler', cls: 's1' }], {}),
      lineChart('Entities', d, [{ i: f('entities'), label: 'Entities', cls: 's3' }], {}),
      hasChunks ? lineChart('Geladene Chunks', d, [{ i: f('chunks'), label: 'Chunks', cls: 's2' }], {}) : null].filter(Boolean));
  }).catch(e => charts.replaceChildren(h('div', { class: 'err' }, e.message)));
  const note = h('div', { class: 'muted small' });
  const pick = id => {
    range = id;
    sessionStorage.setItem('perfRange', id);
    picker.replaceChildren(rangePicker(range, pick));
    note.textContent = range === '7d' ? '10-Minuten-Mittel' : 'Minutenwerte';
    load();
  };
  pick(range);
  every(60000, load);
  return [h('div', { class: 'row spread' }, note, picker), charts];
}

// ------------------------------------------------------------------ Modpack-Ersteller

const SIDE_LABEL = { both: 'Server + Client', client: 'nur Client', server: 'nur Server' };
const KIND_LABEL = { mod: 'Mod', resourcepack: 'Resourcepack', shader: 'Shader' };

function tabModpack(name) {
  const box = h('div', {}, h('p', { class: 'muted' }, 'Lädt …'));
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
    const q = h('input', { placeholder: 'Auf Modrinth suchen, z. B. sodium, create, xaeros minimap' });
    const lv = h('input', { value: v.loaderVersion || '', placeholder: 'automatisch', class: 'numin wide-numin' });
    const packName = h('input', { value: v.name || name });
    const mods = v.entries.filter(e => e.kind === 'mod');
    const extras = v.entries.filter(e => e.kind !== 'mod');
    const row = e => h('tr', {},
      h('td', {}, h('b', {}, e.title), ' ', h('span', { class: 'muted small' }, e.slug), e.auto ? h('span', { class: 'badge', title: 'Als Abhängigkeit automatisch dazugekommen' }, 'Abhängigkeit') : null),
      h('td', { class: 'small' }, e.number),
      h('td', {}, e.kind === 'mod' ? h('select', { onchange: ev => post({ op: 'side', project: e.project, side: ev.target.value }) },
        Object.entries(SIDE_LABEL).map(([k, l]) => { const o = h('option', { value: k }, l); if (k === e.side) o.selected = true; return o; }))
        : h('span', { class: 'muted small' }, 'nur Client')),
      h('td', { class: 'small' }, fmtSize(e.size)),
      h('td', { class: 'right' }, h('button', { class: 'btn small danger', onclick: () => post({ op: 'remove', project: e.project }, r => 'Entfernt: ' + r.removed.join(', ')) }, 'Entfernen')));
    const table = (list, empty) => list.length
      ? h('table', { class: 'perf' }, h('thead', {}, h('tr', {}, h('th', {}, 'Name'), h('th', {}, 'Version'), h('th', {}, 'Seite'), h('th', {}, 'Größe'), h('th'))), h('tbody', {}, list.map(row)))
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
          h('div', {}, h('h3', {}, (v.name || name) + (v.version ? ' · v' + v.version : ' · noch nicht übernommen')),
            h('p', { class: 'muted small' }, v.loaderLabel + ' ' + v.mcVersion + (v.loaderVersion ? ' · Loader ' + v.loaderVersion : '') + ' · '
              + mods.length + ' Mods, ' + extras.length + ' Resource-/Shaderpacks' + (v.dirty ? ' · nicht übernommene Änderungen' : ''))),
          h('div', { class: 'row' },
            h('button', { class: 'btn', onclick: () => post({ op: 'update' }, r => r.changed.length ? 'Aktualisiert: ' + r.changed.length : 'Alles aktuell') }, 'Alles aktualisieren'),
            h('button', { class: 'btn primary', onclick: async () => {
              if (!await confirmBox('Server-Mods und Configs auf ' + name + ' legen und eine neue Pack-Version veröffentlichen?'
                + ' Wirkt nach einem Neustart; Spieler müssen ihr Pack aktualisieren.', 'Übernehmen')) return;
              post({ op: 'apply' }, r => r.message);
            } }, 'Übernehmen'))),
        v.link ? h('div', { class: 'row' }, h('input', { value: v.link, readonly: true, class: 'mono', onclick: e => e.target.select() }),
          h('button', { class: 'btn small', onclick: () => { navigator.clipboard.writeText(v.link); toast('Link kopiert', 'ok'); } }, 'Kopieren'),
          h('button', { class: 'btn small', onclick: async () => {
            if (await confirmBox('Neuen Link erzeugen? Der alte funktioniert dann nicht mehr.', 'Neuer Link')) post({ op: 'newlink' }, 'Neuer Link erzeugt');
          } }, 'Neuer Link'))
          : h('p', { class: 'muted small' }, v.version ? 'Kein öffentlicher Link: Live-Karten-Port ist aus (MCNET_MAP_PORT).' : 'Nach „Übernehmen“ gibt es hier den Link zum Client-Pack (.mrpack für Prism Launcher / Modrinth App). Im Spiel: /mc modpack ' + name),
        h('div', { class: 'row' }, h('label', {}, 'Name '), packName, h('label', {}, 'Loader-Version '), lv,
          h('button', { class: 'btn small', onclick: () => post({ op: 'meta', name: packName.value, loaderVersion: lv.value }, 'Gespeichert') }, 'Speichern'))),
      h('h2', {}, 'Hinzufügen'),
      h('form', { class: 'row', onsubmit: async e => {
        e.preventDefault();
        if (!q.value.trim()) return;
        results.replaceChildren(h('div', { class: 'muted' }, 'Suche …'));
        const r = await post({ op: 'search', query: q.value.trim(), kind: kind.value });
        if (!r) { results.replaceChildren(); return; }
        const have = new Set(v.entries.map(e => e.project));
        results.replaceChildren(...(r.hits.length ? r.hits.map(hit => h('div', { class: 'card' },
          h('h3', {}, hit.title), h('div', { class: 'muted small' }, hit.description),
          h('div', { class: 'row spread' }, h('span', { class: 'muted small' }, SIDE_LABEL[hit.side] + ' · ' + Math.round(hit.downloads / 1000) + 'k Downloads'),
            have.has(hit.project) ? h('span', { class: 'badge on' }, 'im Pack')
              : h('button', { class: 'btn small primary', onclick: async () => {
                const a = await post({ op: 'add', project: hit.project, kind: kind.value }, r2 => 'Hinzugefügt: ' + r2.added.join(', '));
                if (a) results.replaceChildren();
              } }, 'Hinzufügen'))))
          : [h('div', { class: 'muted' }, 'Nichts gefunden für ' + v.loaderLabel + ' ' + v.mcVersion + '.')]));
      } }, kind, q, h('button', { class: 'btn primary', type: 'submit' }, 'Suchen')),
      results,
      h('h2', {}, 'Mods (' + mods.length + ')'),
      h('div', { class: 'card tablecard' }, table(mods, 'Noch keine Mods – oben suchen und hinzufügen.')),
      h('p', { class: 'muted small' }, '„Nur Client“ (z. B. Minimap, Shader-Loader) kommt nur ins Client-Pack, „nur Server“ nur auf den Server. '
        + 'mcnet stellt die Seite nach Modrinth ein – bei Bedarf hier ändern. ' + v.managed.join(' und ') + ' bringt der Server selbst mit.'),
      h('h2', {}, 'Resource- & Shaderpacks (' + extras.length + ')'),
      h('div', { class: 'card tablecard' }, table(extras, 'Keine – oben „Resourcepacks“ oder „Shaders“ wählen und suchen.')),
      h('h2', {}, 'Config-Dateien (' + v.configs.length + ')'),
      h('div', { class: 'card' },
        v.configs.length ? h('table', { class: 'files' }, h('tbody', {}, v.configs.map(c => h('tr', {},
          h('td', { class: 'mono' }, c.path), h('td', { class: 'small' }, fmtSize(c.size)),
          h('td', { class: 'num' }, h('button', { class: 'btn small danger', onclick: async () => {
            try { render(await api('/api/modpack?server=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(c.path), { method: 'DELETE' })); } catch (e) { toast(e.message, 'err'); }
          } }, 'Entfernen')))))) : h('p', { class: 'muted' }, 'Keine eigenen Configs.'),
        h('div', { class: 'row' }, h('label', {}, 'Zielordner '), cfgPath, h('button', { class: 'btn', onclick: () => cfgFile.click() }, 'Dateien hochladen …'), cfgFile),
        h('p', { class: 'muted small' }, 'Gehen beim Übernehmen auf den Server und als „overrides“ ins Client-Pack (config/, defaultconfigs/ oder kubejs/).')));
  };
  api('/api/modpack?server=' + encodeURIComponent(name)).then(render).catch(e => box.replaceChildren(h('p', { class: 'err' }, e.message)));
  return box;
}

// ------------------------------------------------------------------ Backups

const BK_KIND = { auto: 'automatisch', manual: 'manuell', restore: 'vor Wiederherstellung' };
function fmtWhen(ms) {
  return new Date(ms).toLocaleString('de-DE', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}

function tabBackups(name) {
  const box = h('div', {}, h('p', { class: 'muted' }, 'Lädt …'));
  const load = async () => {
    let d;
    try { d = await api('/api/backups?server=' + encodeURIComponent(name)); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const s = S.servers.find(x => x.name === name);
    const running = s && s.status === 'running';
    const rows = d.backups.map((b, i) => h('tr', {},
      h('td', {}, fmtWhen(b.time)), h('td', {}, BK_KIND[b.kind] || b.kind), h('td', {}, fmtSize(b.size)), h('td', {}, b.node === 'local' ? 'Hauptserver' : b.node),
      h('td', { class: 'right' }, h('button', { class: 'btn small', onclick: async () => {
        if (await confirmBox(name + ' auf den Stand vom ' + fmtWhen(b.time) + ' zurücksetzen? Der aktuelle Stand wird vorher gesichert'
          + (running ? ', der Server wird dafür gestoppt.' : '.'), 'Einspielen')) {
          await cmd('backup', name, 'restore', b.file, 'confirm');
          setTimeout(load, 4000);
        }
      } }, 'Einspielen'))));
    box.replaceChildren(
      h('div', { class: 'card' },
        h('div', { class: 'row spread' },
          h('div', {}, h('h3', {}, 'Backups'), h('p', { class: 'muted small' }, 'Ganzer Server-Ordner als .tar.gz · die letzten 3 bleiben · laufende Server werden im Betrieb gesichert.')),
          h('div', { class: 'row' },
            h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: d.auto, onchange: e => cmd('backup', name, 'auto', e.target.checked ? 'on' : 'off') }), 'Im Zeitplan'),
            h('button', { class: 'btn primary', onclick: async () => { await cmd('backup', name); toast('Backup läuft – Meldung kommt unten im Feed', 'ok'); setTimeout(load, 8000); } }, 'Jetzt sichern'))),
        d.backups.length
          ? h('table', { class: 'perf' }, h('thead', {}, h('tr', {}, h('th', {}, 'Zeitpunkt'), h('th', {}, 'Art'), h('th', {}, 'Größe'), h('th', {}, 'Ort'), h('th'))), h('tbody', {}, rows))
          : h('p', { class: 'muted' }, 'Noch keine Backups.')));
  };
  load();
  return box;
}

function pageBackups() {
  const box = h('div', {}, h('p', { class: 'muted' }, 'Lädt …'));
  const load = async () => {
    let d;
    try { d = await api('/api/backups'); } catch (e) { box.replaceChildren(h('p', { class: 'err' }, e.message)); return; }
    const mode = h('select', {}, [['off', 'Aus'], ['daily', 'Täglich um …'], ['every', 'Alle … Stunden']].map(([v, l]) => h('option', { value: v }, l)));
    const time = h('input', { type: 'time', value: d.schedule && d.schedule.includes(':') ? d.schedule : '04:30' });
    const hours = h('input', { type: 'number', min: 1, max: 24, value: d.schedule && d.schedule.endsWith('h') ? parseInt(d.schedule) : 6, class: 'numin' });
    mode.value = !d.schedule ? 'off' : d.schedule.endsWith('h') ? 'every' : 'daily';
    const sync = () => { time.style.display = mode.value === 'daily' ? '' : 'none'; hours.style.display = mode.value === 'every' ? '' : 'none'; };
    mode.onchange = sync; sync();
    const node = h('select', {}, h('option', { value: 'default' }, 'Knoten des jeweiligen Servers'),
      ...d.nodes.map(n => h('option', { value: n }, n === 'local' ? 'Hauptserver' : n)));
    node.value = d.node || 'default';
    const restartHint = d.restart ? h('button', { class: 'btn small', onclick: () => {
      const [hh, mm] = d.restart.split(':').map(Number);
      const t = (hh * 60 + mm + 1440 - 15) % 1440;
      mode.value = 'daily'; time.value = String(Math.floor(t / 60)).padStart(2, '0') + ':' + String(t % 60).padStart(2, '0'); sync();
    } }, '15 min vor dem Neustart (' + d.restart + ')') : null;
    box.replaceChildren(
      h('div', { class: 'card settings' },
        h('h3', {}, 'Zeitplan'),
        h('p', { class: 'muted small' }, 'Gesichert werden nur Server, die seit ihrem letzten Backup liefen – nacheinander, laufende im Betrieb. Je Server bleiben die letzten ' + d.keep + '.'),
        h('div', { class: 'row' }, mode, time, hours, restartHint),
        h('h3', {}, 'Speicherort'),
        h('p', { class: 'muted small' }, 'Standard: auf dem Knoten, auf dem der Server liegt. Ein Backup-Knoten sammelt alle Backups – sie übersteht dann auch den Ausfall des Servers.'),
        h('div', { class: 'row' }, node),
        h('div', { class: 'row' },
          h('button', { class: 'btn primary', onclick: async () => {
            const v = mode.value === 'off' ? 'off' : mode.value === 'daily' ? time.value : hours.value + 'h';
            await cmd('backups', 'schedule', v);
            if ((d.node || 'default') !== node.value) await cmd('backups', 'node', node.value);
            setTimeout(load, 1200);
          } }, 'Speichern'),
          h('button', { class: 'btn', disabled: d.running, onclick: async () => { await cmd('backups', 'now'); setTimeout(load, 1500); } }, d.running ? 'Läuft gerade …' : 'Alle jetzt sichern'))),
      h('div', { class: 'card' },
        h('h3', {}, 'Stand'),
        h('p', {}, 'Zeitplan: ', h('b', {}, d.scheduleText), ' · Letzter Lauf: ', h('b', {}, d.lastRun ? fmtWhen(d.lastRun) : 'noch nie'),
          d.lastRunSummary ? ' (' + d.lastRunSummary + ')' : ''),
        d.excluded.length ? h('p', { class: 'muted small' }, 'Nicht im Zeitplan: ' + d.excluded.join(', ')) : null,
        h('p', { class: 'muted small' }, 'Backups eines Servers ansehen und einspielen: Server öffnen → Reiter „Backups“.')));
  };
  load();
  return [h('h1', {}, 'Backups'), h('div', { class: 'sub' }, 'Sicherungen der ganzen Server-Ordner'), box];
}

function tabPerf(name) {
  return h('div', {}, ...perfCharts('server', name));
}

function pagePerfNode(name) {
  return [h('div', { class: 'row' }, h('a', { href: '#/perf', class: 'btn small' }, '← Leistung'), h('h1', {}, 'Knoten ' + (name === 'local' ? 'Hetzner' : name))),
    h('div', { class: 'sub' }, 'Auslastung des ganzen Rechners'), ...perfCharts('node', name)];
}

function alertSettings(cfg, kinds, reload) {
  const inp = (key, min, max, step) => h('input', { type: 'number', min, max, step: step || 1, value: cfg[key], class: 'numin', 'data-key': key });
  const box = h('div', { class: 'card settings' });
  const checks = kinds.map(k => h('label', { class: 'switch' }, h('input', { type: 'checkbox', checked: cfg.discord[k.id], 'data-kind': k.id }), k.label));
  box.append(h('h3', {}, 'Warnungen einstellen'),
    h('p', { class: 'muted small' }, 'Im Dashboard erscheint jede Warnung. Nach Discord nur die angehakten Arten:'),
    h('div', { class: 'row' }, checks),
    h('div', { class: 'rules' },
      h('div', {}, 'Lag, wenn TPS unter ', inp('lagTps', 1, 19.5, 0.5), ' für ', inp('lagMinutes', 1, 60), ' min'),
      h('div', {}, 'Hängt, wenn ', inp('hangMinutes', 1, 60), ' min keine Antwort kommt'),
      h('div', {}, 'RAM-Warnung ab ', inp('ramPercent', 50, 100), ' % (Server) bzw. ', inp('hostRamPercent', 50, 100), ' % (Knoten)'),
      h('div', {}, 'Platte ab ', inp('diskPercent', 50, 100), ' %')),
    h('button', { class: 'btn primary', onclick: async () => {
      const body = { discord: {} };
      box.querySelectorAll('input[data-kind]').forEach(i => { body.discord[i.dataset.kind] = i.checked; });
      box.querySelectorAll('input[data-key]').forEach(i => { body[i.dataset.key] = Number(i.value); });
      try {
        await api('/api/perf/config', { method: 'POST', json: body });
        toast('Warnungen gespeichert', 'ok');
        reload();
      } catch (e) { toast(e.message, 'err'); }
    } }, 'Speichern'));
  return box;
}

function pagePerf() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, 'Lädt …'));
  let showHistory = false;
  let settingsOpen = false;
  const load = () => api('/api/perf').then(d => {
    const alerts = h('div', { class: 'card' + (d.active.length ? ' alerting' : '') },
      h('div', { class: 'row spread' }, h('h3', {}, d.active.length ? d.active.length + ' aktive Warnung' + (d.active.length > 1 ? 'en' : '') : 'Alles im grünen Bereich'),
        h('div', { class: 'row' },
          h('button', { class: 'btn small', onclick: () => { showHistory = !showHistory; load(); } }, showHistory ? 'Verlauf ausblenden' : 'Verlauf (' + d.recent.length + ')'),
          h('button', { class: 'btn small', onclick: () => { settingsOpen = !settingsOpen; load(); } }, 'Einstellungen'))),
      d.active.map(a => h('div', { class: 'alertrow' }, h('span', { class: 'badge bad' }, a.label), h('span', { class: 'grow' }, mdText(a.text)),
        h('span', { class: 'muted small' }, 'seit ' + ago(a.since).replace('vor ', '')))),
      showHistory ? h('div', { class: 'history' }, d.recent.length ? d.recent.map(a => h('div', { class: 'alertrow' },
        h('span', { class: 'badge' }, a.label), h('span', { class: 'grow' }, mdText(a.text)),
        h('span', { class: 'muted small' }, clock(a.since, true) + (a.ended && a.ended !== a.since ? ' – ' + clock(a.ended) : '')))) : h('div', { class: 'muted small' }, 'Noch keine Warnungen.')) : null);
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
          h('div', { class: 'muted small kv' }, h('span', {}, 'Platte'), h('b', {}, num(now.disk) + ' %')),
          bar(now.disk == null ? null : Math.round(now.disk), d.config.diskPercent)]
          : h('div', { class: 'muted small' }, 'schläft – wird nicht geweckt'));
    }));
    const tpsCls = v => v == null ? '' : v < d.config.lagTps ? 'bad' : v < 19 ? 'warn' : '';
    const table = h('table', { class: 'perf' },
      h('thead', {}, h('tr', {}, ['Server', 'TPS', 'Tick Ø', 'CPU', 'RAM', 'Spieler', 'Chunks', 'Entities', 'TPS (1 h)'].map(t => h('th', {}, t)))),
      h('tbody', {}, d.servers.map(s => {
        const n = s.now || {};
        const live = s.status === 'running' && n.t != null;
        const ramPct = n.mem != null && n.memMax ? n.mem / n.memMax * 100 : null;
        return h('tr', { class: live ? '' : 'off', onclick: () => { location.hash = '#/server/' + encodeURIComponent(s.name) + '/perf'; } },
          h('td', {}, h('span', { class: 'dot ' + s.status }), ' ', h('b', {}, s.name), s.node !== 'local' ? h('span', { class: 'badge node' }, s.node) : null),
          live ? [
            h('td', { class: 'tps ' + tpsCls(n.tps) }, num(n.tps, 1)),
            h('td', { class: n.mspt >= 50 ? 'tps bad' : n.mspt >= 40 ? 'tps warn' : '' }, n.mspt == null ? '–' : num(n.mspt, 1) + ' ms'),
            h('td', {}, num(n.cpu) + ' %'),
            h('td', { class: ramPct >= d.config.ramPercent ? 'tps bad' : '' }, n.mem == null ? '–' : fmtMb(n.mem) + ' / ' + fmtMb(n.memMax)),
            h('td', {}, num(n.players)),
            h('td', {}, num(n.chunks)),
            h('td', {}, num(n.entities)),
            h('td', {}, n.spark && n.spark.length ? sparkline(n.spark, 20, 's1') : null)]
            : h('td', { colspan: 8, class: 'muted small' }, s.status === 'starting' ? 'startet …' : 'schläft'));
      })));
    wrap.replaceChildren(...[alerts,
      settingsOpen ? alertSettings(d.config, d.kinds, () => { settingsOpen = false; load(); }) : null,
      h('h2', {}, 'Knoten'), hosts,
      h('h2', {}, 'Server'), h('div', { class: 'card tablecard' }, d.servers.length ? table : h('div', { class: 'muted' }, 'Noch keine Server.'))].filter(Boolean));
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  every(30000, () => { if (!settingsOpen) load(); });
  return [h('h1', {}, 'Leistung'), h('div', { class: 'sub' }, 'Jede Minute gemessen · 24 h minutengenau, 7 Tage als 10-Minuten-Mittel'), wrap];
}

// ---------- Einrichtung (gleicher Stand wie /mc setup in der Lobby)

function setupBanner() {
  const box = h('div');
  action('setup').then(d => {
    if (!d.show) return;
    const b = h('div', { class: 'bar' }, h('div'));
    b.firstChild.style.width = Math.round(d.done / d.total * 100) + '%';
    box.replaceChildren(h('div', { class: 'card highlight row spread' },
      h('div', { class: 'grow' }, h('b', {}, 'Einrichtung: ' + d.done + ' von ' + d.total + ' Schritten erledigt'), b),
      h('a', { class: 'btn primary', href: '#/setup' }, 'Weiter einrichten →')));
  }).catch(() => {});
  return box;
}

function pageSetup() {
  const wrap = h('div', {}, h('div', { class: 'muted' }, 'Lädt …'));
  const op = async (o, step) => {
    try { await action('setup', { op: o, step }); } catch (e) { toast(e.message, 'err'); }
    load();
  };
  const stepCard = (d, id, num, body, actions) => {
    const st = d.steps.find(s => s.id === id);
    return h('div', { class: 'card setupstep' + (st.done ? ' done' : '') },
      h('div', { class: 'row spread' },
        h('h3', {}, h('span', { class: 'stepnum' }, st.done ? '✓' : num), st.label),
        st.done ? h('button', { class: 'btn small', onclick: () => op('undo', id) }, 'Wieder öffnen') : null),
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
        : h('p', {}, 'Noch kein Server. Ein guter Start: Typ ', h('b', {}, 'paper'), ', Version ', h('b', {}, 'latest'), ', 2–4 GB RAM.'),
      [h('a', { class: 'btn primary', href: '#/create' }, 'Server anlegen →')]);

    // 2. Regeln & Grenzen
    const f = {};
    const field = (key, label, val, ph) => { f[key] = h('input', { value: val ?? '', placeholder: ph || '' }); return h('div', {}, h('label', {}, label), f[key]); };
    f.whitelist = h('input', { type: 'checkbox', checked: r.whitelist });
    const rules = stepCard(d, 'rules', 2,
      h('div', {},
        h('div', { class: 'form' },
          field('maxrunning', 'Server gleichzeitig', r.maxrunning),
          field('defaultram', 'Standard-RAM', r.defaultram, '2G'),
          field('maxram', 'Max. RAM pro Server', r.maxram, '4G'),
          field('idle', 'Schlafen nach (Minuten leer, 0 = nie)', r.idle)),
        h('label', { class: 'switch' }, f.whitelist, 'Whitelist: nur eingetragene Spieler kommen rein'),
        h('p', { class: 'muted small' }, 'Eigene Server für Spieler: ' + r.creators + ' freigeschaltet (je ' + r.playerServers + ' Server à ' + r.playerRam + '). ',
          h('a', { href: '#/settings' }, 'Spieler, Admins & Whitelist verwalten →'))),
      [h('button', { class: 'btn primary', onclick: async () => {
        const map = { maxrunning: 'maxrunning', defaultram: 'defaultram', maxram: 'maxram', idle: 'idle' };
        for (const k of Object.keys(map)) {
          const v = f[k].value.trim();
          if (v && v !== String(r[k] ?? '')) await cmd('set', map[k], v);
        }
        if (f.whitelist.checked !== r.whitelist) await cmd('whitelist', f.whitelist.checked ? 'on' : 'off');
        await op('done', 'rules');
      } }, 'Speichern & abhaken'), h('button', { class: 'btn', onclick: () => op('skip', 'rules') }, 'So lassen')]);

    // 3. Lobby
    const lobby = stepCard(d, 'lobby', 3,
      h('div', {},
        h('p', {}, 'Das geht nur im Spiel: in die Lobby, dann ', h('code', {}, '/mc setup'), ' → ', h('b', {}, 'Lobby gestalten'), '.'),
        h('ul', { class: 'muted' },
          h('li', {}, 'Spawn an deine Position setzen'),
          h('li', {}, 'NPCs oder Portale aufstellen, die direkt zu deinen Servern bringen'),
          h('li', {}, 'Baumodus zum Umbauen, Text in der Serverliste (MOTD)'))),
      [h('button', { class: 'btn primary', onclick: () => op('done', 'lobby') }, 'Erledigt'),
        h('button', { class: 'btn', onclick: () => op('skip', 'lobby') }, 'Überspringen')]);

    // 4. Extras
    const ex = d.extras;
    const mapSel = h('select', {}, d.servers.filter(n => !ex.map.servers.includes(n)).map(n => h('option', { value: n }, n)));
    const extraRow = (ok, title, text, act) => h('div', { class: 'extrarow' },
      h('span', { class: 'check ' + (ok ? 'ok' : '') }, ok ? '✓' : '○'),
      h('div', { class: 'grow' }, h('b', {}, title), h('div', { class: 'muted small' }, text)), act || null);
    const extras = stepCard(d, 'extras', 4,
      h('div', {},
        extraRow(ex.dashboard.ok, 'Web-Dashboard', ex.dashboard.ok ? 'Läuft – du bist gerade hier.' : 'Auf dem Server: sudo mcnet dashboard'),
        extraRow(ex.discord.ok, 'Discord', ex.discord.ok ? 'Bot ist verbunden.' : 'Chat-Brücke, Meldungen und Befehle über einen eigenen Bot.',
          ex.discord.ok ? null : h('a', { class: 'btn small', target: '_blank', rel: 'noopener', href: 'https://github.com/FlorianOppermann/mcnet/blob/main/README.de.md#discord' }, 'Anleitung')),
        extraRow(ex.bedrock.ok, 'Bedrock-Crossplay', ex.bedrock.ok ? 'Geyser ist installiert – Handy und Konsole können mitspielen.' : 'Auf dem Server: sudo mcnet bedrock'),
        extraRow(ex.map.ok, 'Live-Karte', ex.map.ok ? 'An für: ' + ex.map.servers.join(', ') : 'Karte im Browser pro Server.',
          mapSel.options.length ? h('div', { class: 'row' }, mapSel, h('button', { class: 'btn small', onclick: () => { cmd('livemap', mapSel.value, 'on'); setTimeout(load, 1500); } }, 'Einschalten')) : null)),
      [h('button', { class: 'btn primary', onclick: () => op('done', 'extras') }, 'Erledigt'),
        h('button', { class: 'btn', onclick: () => op('skip', 'extras') }, 'Später')]);

    wrap.replaceChildren(
      h('div', { class: 'card' },
        h('div', { class: 'row spread' }, h('b', {}, d.done === d.total ? 'Alles eingerichtet 🎉' : d.done + ' von ' + d.total + ' Schritten erledigt'),
          h('div', { class: 'row' },
            d.dismissed ? h('button', { class: 'btn small', onclick: () => op('show') }, 'Wieder anzeigen')
              : h('button', { class: 'btn small', onclick: () => op('dismiss') }, 'Hinweis ausblenden'),
            h('button', { class: 'btn small', onclick: () => op('reset') }, 'Von vorn'))),
        bar,
        h('p', { class: 'muted small' }, 'Gleicher Stand wie im Spiel unter /mc setup (Lobby → Admin-Menü → Einrichtung).')),
      server, rules, lobby, extras);
  }).catch(e => wrap.replaceChildren(h('div', { class: 'err' }, e.message)));
  load();
  return [h('h1', {}, 'Einrichtung'), h('div', { class: 'sub' }, 'In vier Schritten zum fertigen Netzwerk'), wrap];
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
