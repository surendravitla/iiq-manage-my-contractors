/* Manage My Contractors 2.0 UI. Plain JavaScript, no libraries. Server text is always inserted as text, never HTML. */
(function () {
  'use strict';
  const root = document.getElementById('mmc');
  if (!root || root.dataset.ready) return;
  root.dataset.ready = 'true';
  const $ = id => root.querySelector('#mmc-' + id);
  const base = root.dataset.context + '/plugin/rest/manage-my-contractors/';
  const PAGE = 50;
  let cfg = null, people = [], status = 'all', limit = PAGE, selectedId = null, detailVersion = 0, detailTab = 'extend';

  // ---------- helpers ----------
  const el = (tag, cls, text) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  };
  const plural = (n, one, many) => n.toLocaleString() + ' ' + (n === 1 ? one : many);
  const colorOf = s => String(Array.from(String(s)).reduce((a, c) => a + c.codePointAt(0), 0) % 5);
  function initials(s) {
    const w = String(s || '').trim().split(/[\s._-]+/u).filter(Boolean);
    return ((w[0] || '').charAt(0) + (w.length > 1 ? w[w.length - 1].charAt(0) : '')).toUpperCase() || '•';
  }
  function avatar(name, cls) {
    const a = el('span', cls || 'mmc-avatar', initials(name));
    a.dataset.color = colorOf(name);
    a.setAttribute('aria-hidden', 'true');
    return a;
  }
  const parseIso = s => { const p = String(s || '').split('-'); return p.length === 3 ? new Date(Date.UTC(+p[0], +p[1] - 1, +p[2])) : null; };
  const iso = d => d.toISOString().slice(0, 10);
  const addDays = (d, n) => new Date(d.getTime() + n * 864e5);
  function addMonths(d, n) {
    const y = d.getUTCFullYear(), m = d.getUTCMonth() + n, day = d.getUTCDate();
    const last = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
    return new Date(Date.UTC(y, m, Math.min(day, last)));
  }
  function pretty(isoDate) {
    const d = parseIso(isoDate);
    return d ? d.toLocaleDateString(undefined, { timeZone: 'UTC', year: 'numeric', month: 'short', day: 'numeric' }) : 'Not set';
  }
  function statusOf(r) {
    if (r.daysLeft == null) return { key: 'none', cls: '', text: r.endDateError ? 'Unreadable date' : 'No end date' };
    if (r.daysLeft < 0) return { key: 'expired', cls: 'gone', text: 'Ended ' + plural(-r.daysLeft, 'day', 'days') + ' ago' };
    if (r.daysLeft === 0) return { key: 'soon', cls: 'soon', text: 'Ends today' };
    if (r.daysLeft <= cfg.warnDays) return { key: 'soon', cls: 'soon', text: plural(r.daysLeft, 'day', 'days') + ' left' };
    return { key: 'active', cls: 'ok', text: plural(r.daysLeft, 'day', 'days') + ' left' };
  }

  // ---------- HTTP ----------
  async function request(endpoint, body) {
    const headers = { Accept: 'application/json' };
    const helper = window.PluginHelper;
    const csrf = helper && typeof helper.getCsrfToken === 'function' && helper.getCsrfToken();
    if (csrf) headers['X-XSRF-TOKEN'] = csrf;
    if (body) headers['Content-Type'] = 'application/json';
    let response;
    const name = endpoint.split('?')[0], started = Date.now();
    const secs = () => Math.round((Date.now() - started) / 1000);
    try {
      response = await fetch(base + endpoint, { method: body ? 'POST' : 'GET', headers, credentials: 'same-origin',
        cache: 'no-store', body: body ? JSON.stringify(body) : undefined });
    } catch (e) {
      throw Error(secs() >= 25
        ? 'The ' + name + ' request was cut off after ' + secs() + ' seconds, probably by a proxy or load balancer time limit. Check the IdentityIQ log.'
        : 'The connection closed during the ' + name + ' request after ' + secs() + 's (' + (e && e.message ? e.message : 'network error') + '). Check the IdentityIQ log at this time.');
    }
    if (response.status === 401 || response.redirected) throw Error('Your session has expired. Sign in to IdentityIQ again.');
    if (response.status === 403) throw Error('You can only manage people who report to you.');
    if (!(response.headers.get('content-type') || '').includes('json')) throw Error('IdentityIQ returned an unexpected page for ' + name + ' (HTTP ' + response.status + '). Check the IdentityIQ log.');
    let data;
    try { data = await response.json(); }
    catch (e) { throw Error('The ' + name + ' answer was cut off or unreadable after ' + secs() + 's (HTTP ' + response.status + '). Check the IdentityIQ log.'); }
    if (!response.ok) throw Error((data && (data.message || data.error)) || 'IdentityIQ could not complete this (HTTP ' + response.status + ').');
    if (data && typeof data.error === 'string') throw Error(data.error);
    return data;
  }

  // ---------- banners ----------
  function notice(kind, text) {
    const box = $('notice');
    box.replaceChildren();
    if (!text) { box.hidden = true; return; }
    box.className = 'mmc-banner ' + (kind ? 'is-' + kind : '');
    const x = el('button', 'mmc-x', '×');
    x.type = 'button';
    x.setAttribute('aria-label', 'Dismiss');
    x.addEventListener('click', () => { box.hidden = true; });
    box.append(el('p', null, text), x);
    box.hidden = false;
    box.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
  }

  // ---------- list ----------
  function counts() {
    const c = { all: people.length, soon: 0, expired: 0, active: 0, none: 0 };
    for (const r of people) c[statusOf(r).key]++;
    return c;
  }
  function renderChips() {
    const c = counts();
    const chips = [['all', 'All'], ['soon', 'Ending soon'], ['expired', 'Ended'], ['active', 'Active'], ['none', 'No end date']];
    const frag = document.createDocumentFragment();
    for (const [key, label] of chips) {
      if (key !== 'all' && !c[key]) continue;
      const b = el('button', 'mmc-chip' + (status === key ? ' is-on' : ''));
      b.type = 'button';
      b.dataset.status = key;
      b.setAttribute('aria-pressed', status === key ? 'true' : 'false');
      b.append(document.createTextNode(label), el('span', null, c[key].toLocaleString()));
      frag.append(b);
    }
    $('chips').replaceChildren(frag);
  }
  function visible() {
    const words = $('filter').value.trim().toLowerCase().split(/\s+/u).filter(Boolean);
    return people.filter(r => (status === 'all' || statusOf(r).key === status) &&
      (!words.length || words.every(w => r._hay.includes(w))));
  }
  function renderList() {
    renderChips();
    const list = visible();
    const shown = list.slice(0, limit);
    const frag = document.createDocumentFragment();
    for (const r of shown) {
      const li = el('li');
      const b = el('button', 'mmc-row' + (r.id === selectedId ? ' is-on' : ''));
      b.type = 'button';
      b.dataset.id = r.id;
      b.setAttribute('aria-pressed', r.id === selectedId ? 'true' : 'false');
      const text = el('span', 'mmc-row-text');
      text.append(el('b', null, r.displayName || r.name));
      const extra = cfg.columns.map(c => r.columns[c.attribute]).filter(Boolean);
      text.append(el('small', null, [r.name].concat(extra).join(' · ')));
      const st = statusOf(r);
      const end = el('span', 'mmc-row-end');
      end.append(el('span', 'mmc-pill ' + st.cls, st.text), el('small', null, r.endDate ? pretty(r.endDate) : ''));
      b.append(avatar(r.displayName || r.name), text, end);
      li.append(b);
      frag.append(li);
    }
    $('rows').replaceChildren(frag);
    $('total').textContent = list.length === people.length ? plural(people.length, 'person', 'people') : list.length.toLocaleString() + ' of ' + people.length.toLocaleString();
    const rest = list.length - shown.length;
    $('more-wrap').hidden = rest <= 0;
    $('more').textContent = 'Show ' + Math.min(rest, PAGE) + ' more';
    $('empty').hidden = list.length > 0;
    $('empty').textContent = people.length ? 'Nobody matches this filter.' : 'Nobody who reports to you matches the configured rules.';
  }

  async function loadPeople() {
    $('rows').replaceChildren(el('li', 'mmc-loading', 'Loading people…'));
    try {
      const data = await request('people');
      people = data.rows.map(r => Object.assign(r, {
        _hay: [r.displayName, r.name, r.type].concat(Object.values(r.columns || {})).join(' ').toLowerCase() }));
      if (data.truncated) notice('warn', 'Showing ' + data.rows.length.toLocaleString() + ' of your ' + (data.owned || data.rows.length).toLocaleString() + ' people because loading took too long. Use search to find others, and ask your administrator to check the IdentityIQ log.');
      renderList();
    } catch (e) {
      $('rows').replaceChildren();
      notice('error', e.message);
    }
  }

  // ---------- detail ----------
  function section(title) {
    const s = el('div', 'mmc-section');
    if (title) s.append(el('h3', null, title));
    return s;
  }
  function inlineError(host, message) {
    host.querySelectorAll('.mmc-inline-error').forEach(n => n.remove());
    if (message) host.append(el('p', 'mmc-inline-error', message));
  }

  async function select(id) {
    if (id !== selectedId) detailTab = 'extend';
    selectedId = id;
    renderList();
    const version = ++detailVersion;
    const detail = $('detail');
    detail.replaceChildren(el('p', 'mmc-loading', 'Loading…'));
    try {
      const d = await request('accounts?id=' + encodeURIComponent(id));
      if (version !== detailVersion) return;
      renderDetail(d);
    } catch (e) {
      if (version !== detailVersion) return;
      detail.replaceChildren(el('p', 'mmc-inline-error', e.message));
    }
  }

  async function act(button, host, endpoint, body) {
    button.disabled = true;
    inlineError(host, '');
    try {
      const res = await request(endpoint, body);
      notice('ok', res.message || 'Saved.');
      const keep = selectedId;
      await loadPeople();
      if (keep) await select(keep);
    } catch (e) {
      button.disabled = false;
      inlineError(host, e.message);
    }
  }

  function renderDetail(d) {
    const detail = $('detail');
    const frag = document.createDocumentFragment();
    const head = el('div', 'mmc-d-head');
    const who = el('div');
    who.append(el('b', null, d.displayName || d.name), el('small', null, [d.name, d.type].filter(Boolean).join(' · ')));
    head.append(avatar(d.displayName || d.name), who);
    if (cfg.disableEnabled) {
      const dis = el('button', 'mmc-head-danger', 'Disable');
      dis.type = 'button';
      dis.title = 'End access for ' + (d.displayName || d.name);
      dis.addEventListener('click', () => { detailTab = 'disable'; renderDetail(d); });
      head.append(dis);
    }
    frag.append(head);

    const st = statusOf(d);
    const end = el('div', 'mmc-d-end');
    const endText = el('div');
    endText.append(el('span', null, 'End date'), el('strong', null, d.endDate ? pretty(d.endDate) : (d.endDateError ? 'Unreadable: ' + d.endDateError : 'Not set')));
    end.append(endText, el('span', 'mmc-pill ' + st.cls, st.text));
    frag.append(end);

    const accounts = d.accounts || [];
    const disabledCount = accounts.filter(a => a.disabled).length;
    const tabs = el('div', 'mmc-tabs');
    tabs.setAttribute('role', 'tablist');
    for (const [key, label, badge] of [['extend', 'Extend', null], ['accounts', 'Accounts', accounts.length]]) {
      const t = el('button', 'mmc-tab' + (detailTab === key ? ' is-on' : ''), label);
      t.type = 'button';
      t.setAttribute('role', 'tab');
      t.setAttribute('aria-selected', detailTab === key ? 'true' : 'false');
      if (badge != null) t.append(el('span', 'mmc-tab-badge' + (disabledCount ? ' warn' : ''), disabledCount ? disabledCount + ' disabled' : String(badge)));
      t.addEventListener('click', () => { detailTab = key; renderDetail(d); });
      tabs.append(t);
    }
    if (detailTab !== 'disable') frag.append(tabs);
    const body = el('div', 'mmc-d-body');
    body.append(detailTab === 'accounts' ? accountsSection(d) : detailTab === 'disable' && cfg.disableEnabled ? disableSection(d) : extendSection(d));
    frag.append(body);
    detail.replaceChildren(frag);
  }

  function extendSection(d) {
    const s = section('');
    const today = parseIso(cfg.today), latest = addDays(today, cfg.maxDays);
    const current = parseIso(d.endDate);
    const from = !current || current < today ? today : current;
    let chosen = '';
    const save = el('button', 'mmc-primary', 'Save new end date');
    save.type = 'button';
    save.disabled = true;
    const dateInput = el('input');
    dateInput.type = 'date';
    dateInput.min = iso(addDays(today, 1));
    dateInput.max = iso(latest);
    dateInput.id = 'mmc-date';
    const opts = el('div', 'mmc-options');
    const cards = [];
    function pick(value, card) {
      chosen = value || '';
      cards.forEach(c => c.classList.toggle('is-on', c === card));
      if (card) dateInput.value = chosen;
      save.disabled = !chosen;
      save.textContent = chosen ? 'Save — ends ' + pretty(chosen) : 'Save new end date';
    }
    for (const o of cfg.options) {
      const date = addDays(addMonths(from, o.months), o.days);
      const card = el('button', 'mmc-option');
      card.type = 'button';
      card.disabled = date > latest || date <= today;
      card.title = card.disabled ? 'Beyond the latest allowed date' : '';
      card.append(el('b', null, '+ ' + o.label), el('small', null, pretty(iso(date))));
      card.addEventListener('click', () => pick(iso(date), card));
      cards.push(card);
      opts.append(card);
    }
    if (cfg.options.length) s.append(opts);
    if (cfg.allowCustomDate) {
      const lab = el('label', 'mmc-label', cfg.options.length ? 'Or pick a date' : 'New end date');
      lab.htmlFor = 'mmc-date';
      dateInput.addEventListener('input', () => pick(dateInput.value, null));
      s.append(lab, dateInput, el('span', 'mmc-hint', 'Latest allowed: ' + pretty(iso(latest)) + '.'));
    }
    if (cfg.endDateMode !== 'identity') {
      s.append(el('span', 'mmc-hint', cfg.endDateMode === 'application' ? 'The new date is also sent to the source application.' : 'Your organisation’s end date workflow will be started.'));
    }
    save.addEventListener('click', () => act(save, s, 'extend', { id: d.id, date: chosen }));
    s.append(save);
    return s;
  }

  function accountsSection(d) {
    const s = section('');
    const accounts = (d.accounts || []).slice().sort((x, y) => (y.disabled - x.disabled) || String(x.application).localeCompare(String(y.application)));
    if (!accounts.length) { s.append(el('p', 'mmc-hint', 'No application accounts.')); return s; }
    const disabled = accounts.filter(a => a.disabled).length;
    if (cfg.enableAccounts && disabled && !d.canEnable) s.append(el('p', 'mmc-note', d.enableBlockedReason));
    const list = el('ul', 'mmc-accounts');
    const boxes = [];
    for (const a of accounts) {
      const li = el('li', 'mmc-acc');
      if (a.enableable) {
        const box = el('input');
        box.type = 'checkbox';
        box.value = a.id;
        box.setAttribute('aria-label', 'Re-enable ' + a.application);
        boxes.push(box);
        li.append(box);
      }
      const t = el('span', 'mmc-acc-text');
      t.append(el('b', null, a.application), el('small', null, a.account));
      li.append(t, el('span', 'mmc-pill ' + (a.disabled ? 'dis' : 'en'), a.disabled ? 'Disabled' : 'Enabled'));
      list.append(li);
    }
    s.append(list);
    if (boxes.length) {
      const btn = el('button', 'mmc-primary', 'Re-enable selected accounts');
      btn.type = 'button';
      btn.disabled = true;
      const sync = () => {
        const n = boxes.filter(b => b.checked).length;
        btn.disabled = !n;
        btn.textContent = n ? 'Re-enable ' + plural(n, 'account', 'accounts') : 'Re-enable selected accounts';
      };
      boxes.forEach(b => b.addEventListener('change', sync));
      btn.addEventListener('click', () => act(btn, s, 'enable', { id: d.id, accounts: boxes.filter(b => b.checked).map(b => b.value) }));
      s.append(btn, el('span', 'mmc-hint', 'Submitted as a standard access request, so it is tracked and audited.'));
    } else if (!disabled) {
      s.append(el('span', 'mmc-hint', 'All accounts are enabled.'));
    }
    return s;
  }

  function disableSection(d) {
    const s = section('');
    const open = el('button', 'mmc-danger', 'Disable ' + (d.displayName || d.name));
    open.type = 'button';
    const confirmBox = el('div', 'mmc-confirm');
    confirmBox.hidden = true;
    confirmBox.append(el('h3', 'mmc-danger-title', 'Disable ' + (d.displayName || d.name) + '?'), el('p', null, 'This ends their access now using your organisation’s disable process.'));
    const lab = el('label', 'mmc-label', 'Reason' + (cfg.requireReason ? '' : ' (optional)'));
    const reason = el('textarea');
    reason.id = 'mmc-reason';
    reason.maxLength = 500;
    lab.htmlFor = 'mmc-reason';
    const actions = el('div', 'mmc-confirm-actions');
    const cancel = el('button', 'mmc-ghost', 'Cancel');
    cancel.type = 'button';
    const go = el('button', 'mmc-danger solid', 'Disable now');
    go.type = 'button';
    actions.append(cancel, go);
    confirmBox.append(lab, reason, actions);
    open.hidden = true;
    confirmBox.hidden = false;
    setTimeout(() => reason.focus(), 0);
    cancel.addEventListener('click', () => { detailTab = 'extend'; renderDetail(d); });
    go.addEventListener('click', () => {
      if (cfg.requireReason && !reason.value.trim()) { inlineError(s, 'Enter a reason.'); return; }
      act(go, s, 'disable', { id: d.id, reason: reason.value.trim() });
    });
    s.append(open, confirmBox);
    return s;
  }

  // ---------- start ----------
  $('chips').addEventListener('click', e => {
    const b = e.target.closest('.mmc-chip');
    if (!b) return;
    status = b.dataset.status;
    limit = PAGE;
    renderList();
  });
  let timer;
  $('filter').addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(() => { limit = PAGE; renderList(); }, people.length > 500 ? 120 : 0); });
  $('more').addEventListener('click', () => { limit += PAGE; renderList(); });
  $('rows').addEventListener('click', e => { const b = e.target.closest('.mmc-row'); if (b) select(b.dataset.id); });

  (async function start() {
    try {
      cfg = await request('config');
      $('requester').textContent = cfg.requester;
      $('avatar').textContent = initials(cfg.requester);
      if (cfg.problems && cfg.problems.length) {
        const box = $('problems');
        const list = el('ul');
        cfg.problems.forEach(p => list.append(el('li', null, p)));
        const p = el('p', null, 'Some plugin settings need attention. An administrator can fix them under Gear → Plugins → Manage My Contractors → Configure.');
        p.append(list);
        box.replaceChildren(p);
        box.hidden = false;
      }
      await loadPeople();
    } catch (e) { notice('error', e.message); }
  })();
}());
