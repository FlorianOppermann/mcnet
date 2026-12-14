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
// Öffentliche Spielerstatistik (mcnet) – Ranglisten und Spielerprofile.
(() => {
  const $ = id => document.getElementById(id);
  const h = (tag, attrs, ...kids) => {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (k === 'class') e.className = v;
      else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
      else e.setAttribute(k, v);
    }
    for (const k of kids.flat()) if (k != null) e.append(k.nodeType ? k : String(k));
    return e;
  };
  const base = location.pathname.replace(/[^/]*$/, '');
  const get = (op, params) => fetch(base + 'api/' + op + '?' + new URLSearchParams(params || {}))
    .then(r => r.ok ? r.json() : r.text().then(t => { throw new Error(t || r.statusText); }));

  const state = { metric: 'playtime', server: '*', period: 'total', player: null };
  let meta = null;

  function readHash() {
    const q = new URLSearchParams(location.hash.slice(1));
    if (q.get('m')) state.metric = q.get('m');
    if (q.get('s')) state.server = q.get('s');
    if (q.get('w')) state.period = q.get('w') === '1' ? 'week' : 'total';
    state.player = q.get('p');
  }
  function writeHash() {
    const q = new URLSearchParams();
    q.set('m', state.metric);
    if (state.server !== '*') q.set('s', state.server);
    if (state.period === 'week') q.set('w', '1');
    if (state.player) q.set('p', state.player);
    history.replaceState(null, '', '#' + q);
  }

  function label(id) {
    const m = meta.metrics.find(x => x.id === id);
    return m ? m.label : id;
  }

  function loadBoard() {
    writeHash();
    $('boardTitle').textContent = label(state.metric) + ' · ' + (state.server === '*' ? tx('pub.netzwerk') : state.server)
      + ' · ' + (state.period === 'week' ? tx('pub.diese_woche') : 'gesamt');
    get('top', { metric: state.metric, server: state.server, period: state.period, n: 25 }).then(d => {
      const max = d.rows.length ? d.rows[0].value : 0;
      $('board').replaceChildren(...(d.rows.length ? d.rows.map((r, i) => {
        const bar = h('div', { class: 'bar' }, h('div'));
        bar.firstChild.style.width = (max ? Math.max(2, Math.round(r.value / max * 100)) : 0) + '%';
        return h('li', { onclick: () => openPlayer(r.name) },
          h('span', { class: 'rank' }, i + 1),
          h('div', { class: 'who' }, h('span', { class: 'name' }, r.name), bar),
          h('span', { class: 'val' }, r.text));
      }) : [h('li', { class: 'empty' }, tx('pub.noch_keine_daten'))]));
    }).catch(e => $('board').replaceChildren(h('li', { class: 'empty' }, e.message)));
    $('hlTitle').textContent = tx('pub.spitzenreiter', { value: (state.period === 'week' ? tx('pub.diese_woche') : tx('pub.gesamt')) });
    get('highlights', { period: state.period }).then(d => {
      $('highlights').replaceChildren(...(d.rows.length ? d.rows.map(r =>
        h('div', { class: 'hl', onclick: () => { state.metric = r.id; $('metric').value = r.id; loadBoard(); } },
          h('div', { class: 'l' }, r.label), h('div', { class: 'n' }, r.name), h('div', { class: 'v' }, r.text)))
        : [h('div', { class: 'empty' }, tx('pub.noch_keine_daten'))]));
    }).catch(() => {});
  }

  function openPlayer(name) {
    state.player = name;
    writeHash();
    const box = $('profile');
    box.classList.remove('hidden');
    box.replaceChildren(h('div', { class: 'muted' }, tx('pub.laedt')));
    get('player', { name }).then(p => {
      const cards = p.metrics.filter(m => m.total > 0).map(m => h('div', { class: 'card' },
        h('div', { class: 'l' }, m.label),
        h('div', {}, h('span', { class: 't' }, m.totalText), m.rank ? h('span', { class: 'r' }, '#' + m.rank) : null),
        m.week > 0 ? h('div', { class: 'w' }, tx('pub.diese_woche_2', { weekText: m.weekText })) : null));
      const cols = p.metrics.filter(m => m.total > 0);
      const table = p.servers.length ? h('div', { class: 'table' }, h('table', {},
        h('thead', {}, h('tr', {}, h('th', {}, tx('pub.stats.server')), ...cols.map(m => h('th', {}, m.label)))),
        h('tbody', {}, ...p.servers.map(s => h('tr', {}, h('td', {}, s.server),
          ...cols.map(m => h('td', {}, s.values[m.id]))))))) : null;
      box.replaceChildren(
        h('div', { class: 'head' }, h('h2', {}, p.name),
          p.first ? h('span', { class: 'muted' }, tx('pub.dabei_seit', { toLocaleDateString: new Date(p.first).toLocaleDateString(I18N.lang) })) : null,
          h('button', { class: 'close', onclick: closePlayer }, tx('pub.schliessen'))),
        cards.length ? h('div', { class: 'cards' }, cards) : h('div', { class: 'empty' }, tx('pub.noch_keine_werte')),
        table ? h('h3', {}, tx('pub.pro_server')) : null, table);
      box.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }).catch(e => box.replaceChildren(h('div', { class: 'empty' }, e.message),
      h('button', { class: 'close', onclick: closePlayer }, tx('pub.schliessen'))));
  }

  function closePlayer() {
    state.player = null;
    $('profile').classList.add('hidden');
    writeHash();
  }

  get('meta').then(m => {
    meta = m;
    readHash();
    $('metric').replaceChildren(...m.metrics.map(x => h('option', { value: x.id }, x.label)));
    $('server').replaceChildren(h('option', { value: '*' }, tx('pub.ganzes_netzwerk')),
      ...m.servers.map(s => h('option', { value: s }, s)));
    $('names').replaceChildren(...m.players.map(n => h('option', { value: n })));
    if (!m.metrics.some(x => x.id === state.metric)) state.metric = 'playtime';
    if (state.server !== '*' && !m.servers.includes(state.server)) state.server = '*';
    $('metric').value = state.metric;
    $('server').value = state.server;
    for (const b of $('period').children) b.classList.toggle('on', b.dataset.p === state.period);
    $('foot').textContent = m.lastScan ? tx('pub.stand_welten_wird_alle_10', { toLocaleString: new Date(m.lastScan).toLocaleString(I18N.lang) }) : tx('pub.welten_werden_gerade_zum_ersten');
    loadBoard();
    if (state.player) openPlayer(state.player);
  }).catch(e => $('board').replaceChildren(h('li', { class: 'empty' }, e.message)));

  $('metric').addEventListener('change', e => { state.metric = e.target.value; loadBoard(); });
  $('server').addEventListener('change', e => { state.server = e.target.value; loadBoard(); });
  for (const b of $('period').children) {
    b.addEventListener('click', () => {
      state.period = b.dataset.p;
      for (const x of $('period').children) x.classList.toggle('on', x === b);
      loadBoard();
    });
  }
  $('find').addEventListener('change', e => {
    const v = e.target.value.trim();
    const hit = meta && meta.players.find(n => n.toLowerCase() === v.toLowerCase());
    if (hit) { openPlayer(hit); e.target.value = ''; }
  });
})();
