// Persistent per-game settings and control layouts (localStorage).
(function () {
  const P = 'dosplayer:';
  const read = (k, def) => {
    try { const v = localStorage.getItem(P + k); return v ? JSON.parse(v) : def; } catch (e) { return def; }
  };
  const write = (k, v) => localStorage.setItem(P + k, JSON.stringify(v));

  const DEFAULT_SETTINGS = { exe: null, args: '', cycles: 'auto', aspect: '4:3', mouse: 'off' };

  window.Store = {
    settings(id) { return Object.assign({}, DEFAULT_SETTINGS, read('game:' + id, {})); },
    saveSettings(id, s) { write('game:' + id, s); },
    layout(id) { return read('layout:' + id, null); },
    saveLayout(id, l) { write('layout:' + id, l); },
    forget(id) { localStorage.removeItem(P + 'game:' + id); localStorage.removeItem(P + 'layout:' + id); },
  };

  window.toast = function (msg, ms) {
    document.querySelectorAll('.toast').forEach(x => x.remove());
    const t = document.createElement('div');
    t.className = 'toast';
    t.textContent = msg;
    document.body.appendChild(t);
    setTimeout(() => t.remove(), ms || 2200);
  };

  // A simple bottom sheet. build(el) fills it; returns close().
  window.openSheet = function (build, opts) {
    const back = document.createElement('div');
    back.className = 'sheet-backdrop' + (opts && opts.side ? ' side' : '');
    const sheet = document.createElement('div');
    sheet.className = 'sheet';
    back.appendChild(sheet);
    const close = () => { back.remove(); if (window.__sheetClose === close) window.__sheetClose = null; };
    back.addEventListener('pointerdown', e => { if (e.target === back) close(); });
    build(sheet, close);
    document.body.appendChild(back);
    window.__sheetClose = close;
    return close;
  };

  window.h = function (tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
      else if (k === 'class') el.className = v;
      else if (k in el && k !== 'list') el[k] = v;
      else el.setAttribute(k, v);
    }
    for (const kid of kids.flat()) if (kid != null) el.append(kid.nodeType ? kid : String(kid));
    return el;
  };
})();
