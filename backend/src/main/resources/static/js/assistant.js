/**
 * Tatalance assistant widget (Objectives 2 + 3): floating chat + approval queue on index.html / freelance.html.
 * Chat messages become agent tasks (type "chat"); the bot's answer is the task result. No websockets:
 * the panel refreshes every few seconds while a reply is pending. Approvals run only when the owner clicks.
 */
(function () {
  'use strict';

  var L = {
    en: { title: 'Assistant', chat: 'Chat', approvals: 'Approvals', send: 'Send', placeholder: 'Ask your assistant…',
      clear: 'Clear chat', thinking: 'Working on it…', failed: 'The assistant could not answer: ', none: 'Nothing waiting for approval.',
      approve: 'Approve', reject: 'Reject', settings: 'Keys & Google', open: 'Open assistant', close: 'Close',
      confirmClear: 'Delete the whole chat history?', by: 'Proposed by ', untrusted: 'From an email (untrusted)' },
    es: { title: 'Asistente', chat: 'Chat', approvals: 'Aprobaciones', send: 'Enviar', placeholder: 'Pregúntale a tu asistente…',
      clear: 'Borrar chat', thinking: 'Trabajando en ello…', failed: 'El asistente no pudo responder: ', none: 'Nada pendiente de aprobación.',
      approve: 'Aprobar', reject: 'Rechazar', settings: 'Claves y Google', open: 'Abrir asistente', close: 'Cerrar',
      confirmClear: '¿Borrar todo el historial del chat?', by: 'Propuesto por ', untrusted: 'De un correo (no confiable)' }
  };
  function lang() {
    try { var v = localStorage.getItem('tatalance-lang'); if (v === 'es' || v === 'en') return v; } catch (e) { /* ignore */ }
    return (navigator.language || '').toLowerCase().indexOf('es') === 0 ? 'es' : 'en';
  }
  function tr(k) { return (L[lang()] || L.en)[k] || L.en[k] || k; }

  function el(tag, attrs, text) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'class') e.className = attrs[k]; else if (k.indexOf('on') === 0) e.addEventListener(k.slice(2), attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    if (text != null) e.textContent = text;
    return e;
  }
  function api(method, url, body) {
    return fetch(url, { method: method, credentials: 'same-origin',
      headers: body ? { 'Content-Type': 'application/json' } : {}, body: body ? JSON.stringify(body) : undefined })
      .then(function (r) {
        if (r.status === 401) { throw new Error('auth'); }
        return r.status === 204 ? null : r.json().then(function (j) { if (!r.ok) throw new Error(j.message || j.error || r.status); return j; });
      });
  }
  function profileId() {
    try { return localStorage.getItem('activeProfileId') || ''; } catch (e) { return ''; }
  }

  var css = '' +
    '#ta-fab{position:fixed;right:16px;bottom:84px;z-index:9000;width:56px;height:56px;border-radius:50%;border:0;' +
    'background:#1f4e79;color:#fff;font-size:24px;box-shadow:0 4px 14px rgba(0,0,0,.25);cursor:pointer}' +
    '#ta-fab .ta-badge{position:absolute;top:-4px;right:-4px;background:#c0392b;color:#fff;border-radius:10px;' +
    'font-size:12px;min-width:20px;height:20px;line-height:20px;padding:0 5px;display:none}' +
    '#ta-panel{position:fixed;right:16px;bottom:150px;z-index:9001;width:min(380px,calc(100vw - 32px));height:min(560px,calc(100vh - 180px));' +
    'background:#fff;color:#222;border-radius:12px;box-shadow:0 8px 30px rgba(0,0,0,.3);display:none;flex-direction:column;overflow:hidden;font:14px system-ui,sans-serif}' +
    '#ta-panel.open{display:flex}#ta-head{display:flex;align-items:center;gap:8px;padding:10px 12px;background:#1f4e79;color:#fff}' +
    '#ta-head b{flex:1}#ta-head button,#ta-head a{background:none;border:0;color:#fff;cursor:pointer;font-size:13px;text-decoration:underline}' +
    '#ta-tabs{display:flex;border-bottom:1px solid #ddd}#ta-tabs button{flex:1;padding:8px;border:0;background:#f5f5f5;cursor:pointer}' +
    '#ta-tabs button.on{background:#fff;font-weight:600}#ta-body{flex:1;overflow:auto;padding:10px}' +
    '.ta-msg{margin:6px 0;padding:8px 10px;border-radius:10px;white-space:pre-wrap;word-wrap:break-word;max-width:85%}' +
    '.ta-me{background:#dbe9f7;margin-left:auto}.ta-bot{background:#f1f1f1}.ta-err{background:#fde2e2}' +
    '#ta-form{display:flex;gap:6px;padding:8px;border-top:1px solid #ddd}#ta-form textarea{flex:1;resize:none;height:40px;padding:8px;font:inherit}' +
    '#ta-form button{padding:0 14px;border:0;border-radius:8px;background:#1f4e79;color:#fff;cursor:pointer}' +
    '.ta-appr{border:1px solid #ddd;border-radius:8px;padding:8px;margin:6px 0}.ta-appr small{color:#666;display:block}' +
    '.ta-appr button{margin:6px 6px 0 0;padding:6px 12px;border-radius:6px;border:1px solid #1f4e79;background:#fff;cursor:pointer}' +
    '.ta-appr button.ok{background:#1f4e79;color:#fff}';

  var state = { tab: 'chat', open: false, pollTimer: null };
  var fab, badge, panel, body, form, input, tabChat, tabAppr;

  function build() {
    document.head.appendChild(el('style', {}, css));
    fab = el('button', { id: 'ta-fab', type: 'button', 'aria-label': tr('open'), onclick: toggle }, '💬');
    badge = el('span', { class: 'ta-badge' });
    fab.appendChild(badge);
    panel = el('div', { id: 'ta-panel', role: 'dialog', 'aria-label': tr('title') });
    var head = el('div', { id: 'ta-head' });
    head.appendChild(el('b', {}, tr('title')));
    head.appendChild(el('a', { href: '/assistant.html' }, tr('settings')));
    head.appendChild(el('button', { type: 'button', onclick: clearChat }, tr('clear')));
    head.appendChild(el('button', { type: 'button', 'aria-label': tr('close'), onclick: toggle }, '✕'));
    var tabs = el('div', { id: 'ta-tabs' });
    tabChat = el('button', { type: 'button', onclick: function () { show('chat'); } }, tr('chat'));
    tabAppr = el('button', { type: 'button', onclick: function () { show('approvals'); } }, tr('approvals'));
    tabs.appendChild(tabChat); tabs.appendChild(tabAppr);
    body = el('div', { id: 'ta-body', 'aria-live': 'polite' });
    form = el('form', { id: 'ta-form' });
    input = el('textarea', { placeholder: tr('placeholder'), maxlength: '4000', 'aria-label': tr('placeholder') });
    input.addEventListener('keydown', function (e) { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(e); } });
    form.appendChild(input);
    form.appendChild(el('button', { type: 'submit' }, tr('send')));
    form.addEventListener('submit', send);
    [head, tabs, body, form].forEach(function (n) { panel.appendChild(n); });
    document.body.appendChild(panel);
    document.body.appendChild(fab);
  }

  function toggle() {
    state.open = !state.open;
    panel.classList.toggle('open', state.open);
    if (state.open) show(state.tab); else stopPoll();
  }

  function show(tab) {
    state.tab = tab;
    tabChat.classList.toggle('on', tab === 'chat');
    tabAppr.classList.toggle('on', tab === 'approvals');
    form.style.display = tab === 'chat' ? 'flex' : 'none';
    return tab === 'chat' ? loadChat() : loadApprovals();
  }

  function loadChat() {
    var pid = profileId();
    return api('GET', '/api/tasks/chat' + (pid ? '?profileId=' + encodeURIComponent(pid) : '')).then(function (items) {
      body.textContent = '';
      var pending = false;
      (items || []).forEach(function (t) {
        body.appendChild(el('div', { class: 'ta-msg ta-me' }, t.prompt));
        if (t.status === 'DONE') body.appendChild(el('div', { class: 'ta-msg ta-bot' }, t.result || ''));
        else if (t.status === 'FAILED') body.appendChild(el('div', { class: 'ta-msg ta-err' }, tr('failed') + (t.error || '')));
        else { pending = true; body.appendChild(el('div', { class: 'ta-msg ta-bot' }, tr('thinking'))); }
      });
      body.scrollTop = body.scrollHeight;
      if (pending) schedule(loadChat, 3000); else stopPoll();
    }).catch(function () { /* offline or logged out: leave as is */ });
  }

  function send(e) {
    if (e) e.preventDefault();
    var text = input.value.trim();
    if (!text) return;
    input.value = '';
    api('POST', '/api/tasks/chat', { prompt: text, profileId: profileId() || null }).then(loadChat);
  }

  function clearChat() {
    if (!window.confirm(tr('confirmClear'))) return;
    var pid = profileId();
    api('DELETE', '/api/tasks/chat' + (pid ? '?profileId=' + encodeURIComponent(pid) : '')).then(loadChat);
  }

  function loadApprovals() {
    stopPoll();
    return api('GET', '/api/tasks/approvals').then(function (items) {
      body.textContent = '';
      if (!items || !items.length) { body.appendChild(el('p', {}, tr('none'))); }
      (items || []).forEach(function (t) {
        var card = el('div', { class: 'ta-appr' });
        card.appendChild(el('div', {}, t.prompt));
        card.appendChild(el('small', {}, t.action + ' · ' + tr('by') + (t.createdBy || '')));
        if (t.args && Object.keys(t.args).length) card.appendChild(el('small', {}, JSON.stringify(t.args)));
        card.appendChild(el('button', { class: 'ok', type: 'button', onclick: function () { decide(t.id, 'approve'); } }, tr('approve')));
        card.appendChild(el('button', { type: 'button', onclick: function () { decide(t.id, 'reject'); } }, tr('reject')));
        body.appendChild(card);
      });
      refreshBadge();
    }).catch(function () { /* ignore */ });
  }

  function decide(id, what) {
    api('POST', '/api/tasks/' + encodeURIComponent(id) + '/' + what).then(loadApprovals);
  }

  function refreshBadge() {
    api('GET', '/api/tasks/approvals/count').then(function (r) {
      var n = r && r.count ? r.count : 0;
      badge.textContent = n > 99 ? '99+' : String(n);
      badge.style.display = n ? 'block' : 'none';
      tabAppr.textContent = tr('approvals') + (n ? ' (' + n + ')' : '');
    }).catch(function () { /* ignore */ });
  }

  function schedule(fn, ms) { stopPoll(); state.pollTimer = setTimeout(fn, ms); }
  function stopPoll() { if (state.pollTimer) { clearTimeout(state.pollTimer); state.pollTimer = null; } }

  function init() {
    build();
    refreshBadge();
    setInterval(refreshBadge, 30000);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init); else init();
})();
