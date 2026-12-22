(function () {
  'use strict';
  const N = window.Native;
  const $ = id => document.getElementById(id);
  const canvas = $('dos');
  const frame = $('frame');
  const controlsEl = $('controls');
  const kbdEl = $('kbd');
  const touchEl = $('touch');

  const gameId = new URLSearchParams(location.search).get('id');
  const game = (N ? JSON.parse(N.listGames()) : []).find(g => g.id === gameId);
  const settings = Store.settings(gameId);

  let ci = null;          // { dos: emscripten module, simulateKeyEvent }

  // Same technique js-dos uses: a KeyboardEvent with a forced keyCode, dispatched on the canvas.
  function sendKey(code, down) {
    const ev = document.createEvent('KeyboardEvent');
    const getter = { get() { return this.keyCodeVal; } };
    Object.defineProperty(ev, 'keyCode', getter);
    Object.defineProperty(ev, 'which', getter);
    Object.defineProperty(ev, 'charCode', getter);
    ev.initKeyboardEvent(down ? 'keydown' : 'keyup', true, true, document.defaultView, false, false, false, false, code, code);
    ev.keyCodeVal = code;
    canvas.dispatchEvent(ev);
  }
  let FSm = null;         // emscripten FS
  let lastSync = 0;
  let editing = false;
  let kbdOpen = false;

  // =====================================================================
  // Key + mouse output
  // =====================================================================
  const keyRef = {};
  const mouse = { x: 0, y: 0, buttons: 0, placed: false };

  function keyDown(id) {
    const k = DOSKEYS[id];
    if (!k) return;
    if (k.code <= -10) return stateAction(id);
    if (k.code < 0) return mouseButton(k.code === -1 ? 0 : 2, true);
    keyRef[k.code] = (keyRef[k.code] || 0) + 1;
    if (keyRef[k.code] === 1 && ci) ci.simulateKeyEvent(k.code, true);
  }
  function keyUp(id) {
    const k = DOSKEYS[id];
    if (!k) return;
    if (k.code <= -10) return;
    if (k.code < 0) return mouseButton(k.code === -1 ? 0 : 2, false);
    if (!keyRef[k.code]) return;
    keyRef[k.code]--;
    if (keyRef[k.code] === 0 && ci) ci.simulateKeyEvent(k.code, false);
  }
  function releaseAllKeys() {
    for (const code of Object.keys(keyRef)) {
      if (keyRef[code] > 0 && ci) ci.simulateKeyEvent(+code, false);
      delete keyRef[code];
    }
  }

  function canvasRect() { return canvas.getBoundingClientRect(); }
  function ensureMousePlaced() {
    if (mouse.placed) return;
    const r = canvasRect();
    mouse.x = r.left + r.width / 2; mouse.y = r.top + r.height / 2; mouse.placed = true;
  }
  function mouseEvent(type, button) {
    canvas.dispatchEvent(new MouseEvent(type, {
      bubbles: true, cancelable: true, view: window,
      clientX: mouse.x, clientY: mouse.y, screenX: mouse.x, screenY: mouse.y,
      button: button || 0, buttons: mouse.buttons,
    }));
  }
  function mouseMoveTo(x, y) {
    const r = canvasRect();
    mouse.x = Math.min(r.right - 1, Math.max(r.left, x));
    mouse.y = Math.min(r.bottom - 1, Math.max(r.top, y));
    mouse.placed = true;
    mouseEvent('mousemove', 0);
  }
  function mouseButton(btn, down) {
    ensureMousePlaced();
    const bit = btn === 0 ? 1 : 2;
    if (down) { if (mouse.buttons & bit) return; mouse.buttons |= bit; mouseEvent('mousedown', btn); }
    else { if (!(mouse.buttons & bit)) return; mouse.buttons &= ~bit; mouseEvent('mouseup', btn); }
  }

  function haptic() { if (layout.haptics !== false && N) N.haptic(); }

  // =====================================================================
  // Screen fitting
  // =====================================================================
  function fitScreen() {
    const W = innerWidth, H = innerHeight;
    const kbH = kbdOpen ? kbdEl.offsetHeight : 0;
    const availH = Math.max(50, H - kbH);
    const portrait = H > W;
    let w = W, h = availH;
    if (settings.aspect !== 'stretch') {
      const ratio = settings.aspect === 'native' && canvas.width && canvas.height
        ? canvas.width / canvas.height : 4 / 3;
      if (w / h > ratio) w = h * ratio; else h = w / ratio;
    }
    // Size a wrapper: emscripten rewrites the canvas' own inline style on video mode changes.
    frame.style.width = w + 'px';
    frame.style.height = h + 'px';
    frame.style.left = ((W - w) / 2) + 'px';
    frame.style.top = ((portrait || kbdOpen) ? 0 : (availH - h) / 2) + 'px';
  }
  let lastCanvasSize = '';
  setInterval(() => {
    const s = canvas.width + 'x' + canvas.height;
    if (s !== lastCanvasSize) { lastCanvasSize = s; fitScreen(); }
  }, 400);

  // =====================================================================
  // On-screen controls
  // =====================================================================
  const orientation = () => (innerWidth > innerHeight ? 'landscape' : 'portrait');

  function defaultControls(orient) {
    const b = (keys, x, y, size, shape) => ({ type: 'button', keys, x, y, size, shape: shape || 'circle', label: '' });
    if (orient === 'landscape') {
      return [
        { type: 'dpad', scheme: 'arrows', diag: true, x: 0.14, y: 0.68, size: 40 },
        b(['Space'], 0.90, 0.74, 17),
        b(['Ctrl'], 0.77, 0.84, 16),
        b(['Alt'], 0.80, 0.56, 15),
        b(['Enter'], 0.93, 0.44, 13, 'square'),
        b(['Esc'], 0.05, 0.12, 11, 'square'),
      ];
    }
    return [
      { type: 'dpad', scheme: 'arrows', diag: true, x: 0.26, y: 0.76, size: 44 },
      b(['Space'], 0.82, 0.80, 19),
      b(['Ctrl'], 0.62, 0.90, 16),
      b(['Alt'], 0.64, 0.68, 16),
      b(['Enter'], 0.86, 0.60, 14, 'square'),
      b(['Esc'], 0.10, 0.52, 12, 'square'),
    ];
  }

  let layout = Store.layout(gameId) || {};
  if (layout.opacity == null) layout.opacity = 0.7;
  function currentControls() {
    const o = orientation();
    if (!layout[o]) layout[o] = defaultControls(o);
    return layout[o];
  }
  function saveLayout() {
    Store.saveLayout(gameId, JSON.parse(JSON.stringify(layout, (k, v) => (k === 'latched' ? undefined : v))));
  }

  function ctlLabel(c) {
    if (c.label) return c.label;
    const first = (c.keys || [])[0];
    if (first === 'SlotNext') return 'Slot ' + slot + ' ▶';
    if (first === 'SlotPrev') return '◀ Slot ' + slot;
    return (c.keys || []).filter(Boolean).map(k => (DOSKEYS[k] || { label: k }).label).join('+');
  }

  let ctlEls = [];      // [{ctl, el}]
  let selected = null;

  function renderControls() {
    releaseAllKeys();
    for (const p of pointers.values()) if (p.hitEl) p.hitEl.classList.remove('down');
    pointers.clear();
    for (const c of currentControls()) c.latched = false;
    controlsEl.innerHTML = '';
    ctlEls = [];
    controlsEl.classList.toggle('editing', editing);
    controlsEl.classList.toggle('off', kbdOpen && !editing);
    const vmin = Math.min(innerWidth, innerHeight) / 100;
    for (const c of currentControls()) {
      const px = c.size * vmin;
      const wpx = c.type === 'button' && c.shape === 'pill' ? px * 1.7 : px;
      const el = document.createElement('div');
      el.className = 'ctl ' + (c.type === 'dpad' ? 'dpad' : (c.shape || 'circle'));
      if (c === selected) el.classList.add('sel');
      if (c.latched) el.classList.add('latched');
      Object.assign(el.style, {
        width: wpx + 'px', height: px + 'px',
        left: (c.x * innerWidth - wpx / 2) + 'px', top: (c.y * innerHeight - px / 2) + 'px',
        opacity: editing ? Math.max(layout.opacity, 0.6) : layout.opacity,
        fontSize: Math.max(10, Math.min(22, px / (ctlLabel(c).length > 3 ? 4.2 : 2.8))) + 'px',
      });
      if (c.type === 'dpad') {
        el.innerHTML = '<div class="arm u">▲</div><div class="arm d">▼</div><div class="arm l">◀</div><div class="arm r">▶</div><div class="hub"></div>';
      } else {
        el.textContent = ctlLabel(c);
      }
      el.addEventListener('pointerdown', e => onCtlDown(e, c, el));
      controlsEl.appendChild(el);
      ctlEls.push({ ctl: c, el });
    }
  }

  // ---- play-mode pointer tracking (supports sliding between buttons)
  const pointers = new Map(); // pointerId -> {ctl, el, keys:Set}

  function dpadKeys(c, el, x, y) {
    const r = el.getBoundingClientRect();
    const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    const dx = x - cx, dy = y - cy;
    const dead = r.width * 0.12;
    const out = new Set();
    if (Math.hypot(dx, dy) < dead) return out;
    const s = DPAD_SCHEMES[c.scheme] || DPAD_SCHEMES.arrows;
    let a = Math.atan2(dy, dx) * 180 / Math.PI; // 0 = right, 90 = down
    if (a < 0) a += 360;
    const sectors = c.diag !== false ? 8 : 4;
    const idx = Math.round(a / (360 / sectors)) % sectors;
    const dirs8 = [['right'], ['right', 'down'], ['down'], ['down', 'left'], ['left'], ['left', 'up'], ['up'], ['up', 'right']];
    const dirs4 = [['right'], ['down'], ['left'], ['up']];
    for (const d of (sectors === 8 ? dirs8 : dirs4)[idx]) out.add(s[d]);
    el.querySelectorAll('.arm').forEach(arm => arm.classList.remove('on'));
    const cls = { up: 'u', down: 'd', left: 'l', right: 'r' };
    for (const d of (sectors === 8 ? dirs8 : dirs4)[idx]) el.querySelector('.' + cls[d]).classList.add('on');
    return out;
  }

  function hitButton(x, y) {
    for (let i = ctlEls.length - 1; i >= 0; i--) {
      const { ctl, el } = ctlEls[i];
      if (ctl.type !== 'button') continue;
      const r = el.getBoundingClientRect();
      if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return ctlEls[i];
    }
    return null;
  }

  function setPointerKeys(p, keys) {
    for (const k of p.keys) if (!keys.has(k)) keyUp(k);
    let pressedNew = false;
    for (const k of keys) if (!p.keys.has(k)) { keyDown(k); pressedNew = true; }
    p.keys = keys;
    if (pressedNew) haptic();
  }

  function onCtlDown(e, c, el) {
    e.preventDefault();
    e.stopPropagation();
    el.setPointerCapture(e.pointerId);
    if (editing) return startDrag(e, c, el);

    if (c.type === 'button' && c.toggle) {
      c.latched = !c.latched;
      el.classList.toggle('latched', !!c.latched);
      for (const k of c.keys.filter(Boolean)) (c.latched ? keyDown : keyUp)(k);
      haptic();
      return;
    }
    const p = { ctl: c, el, keys: new Set(), hitEl: null };
    pointers.set(e.pointerId, p);
    updatePointer(p, e.clientX, e.clientY);
    el.addEventListener('pointermove', onCtlMove);
    el.addEventListener('pointerup', onCtlUp);
    el.addEventListener('pointercancel', onCtlUp);
  }

  function updatePointer(p, x, y) {
    if (p.ctl.type === 'dpad') {
      setPointerKeys(p, dpadKeys(p.ctl, p.el, x, y));
      return;
    }
    const hit = hitButton(x, y);
    const target = hit && !hit.ctl.toggle ? hit : null;
    if (p.hitEl && p.hitEl !== (target && target.el)) p.hitEl.classList.remove('down');
    p.hitEl = target ? target.el : null;
    if (p.hitEl) p.hitEl.classList.add('down');
    setPointerKeys(p, new Set(target ? target.ctl.keys.filter(Boolean) : []));
  }

  function onCtlMove(e) {
    const p = pointers.get(e.pointerId);
    if (p) updatePointer(p, e.clientX, e.clientY);
  }
  function onCtlUp(e) {
    const p = pointers.get(e.pointerId);
    if (!p) return;
    pointers.delete(e.pointerId);
    setPointerKeys(p, new Set());
    if (p.hitEl) p.hitEl.classList.remove('down');
    if (p.ctl.type === 'dpad') p.el.querySelectorAll('.arm').forEach(a => a.classList.remove('on'));
    e.currentTarget.removeEventListener('pointermove', onCtlMove);
    e.currentTarget.removeEventListener('pointerup', onCtlUp);
    e.currentTarget.removeEventListener('pointercancel', onCtlUp);
  }

  // =====================================================================
  // Edit mode
  // =====================================================================
  function startDrag(e, c, el) {
    const sx = e.clientX, sy = e.clientY, ox = c.x, oy = c.y;
    let moved = false;
    const move = ev => {
      const dx = ev.clientX - sx, dy = ev.clientY - sy;
      if (!moved && Math.hypot(dx, dy) < 8) return;
      moved = true;
      c.x = Math.min(1, Math.max(0, ox + dx / innerWidth));
      c.y = Math.min(1, Math.max(0, oy + dy / innerHeight));
      const w = el.offsetWidth, hgt = el.offsetHeight;
      el.style.left = (c.x * innerWidth - w / 2) + 'px';
      el.style.top = (c.y * innerHeight - hgt / 2) + 'px';
    };
    const up = () => {
      el.removeEventListener('pointermove', move);
      el.removeEventListener('pointerup', up);
      el.removeEventListener('pointercancel', up);
      if (!moved) editControl(c);
    };
    el.addEventListener('pointermove', move);
    el.addEventListener('pointerup', up);
    el.addEventListener('pointercancel', up);
  }

  function keySelect(value, allowNone) {
    const groups = {};
    for (const k of Object.values(DOSKEYS)) (groups[k.group] = groups[k.group] || []).push(k);
    const sel = h('select', {});
    if (allowNone) sel.append(h('option', { value: '' }, '— none —'));
    for (const [g, keys] of Object.entries(groups)) {
      sel.append(h('optgroup', { label: g }, keys.map(k => h('option', { value: k.id, selected: k.id === value }, k.label + (k.label !== k.id && k.group !== 'Digits' ? '  (' + k.id + ')' : '')))));
    }
    if (allowNone && !value) sel.value = '';
    return sel;
  }

  function editControl(c) {
    selected = c;
    renderControls();
    const live = () => { renderControls(); };
    openSheet((el, close) => {
      const del = h('button', {
        class: 'danger', onclick: () => {
          const list = currentControls();
          list.splice(list.indexOf(c), 1);
          selected = null; close(); renderControls();
        }
      }, 'Delete');
      const done = h('button', { class: 'primary', onclick: () => { selected = null; close(); renderControls(); } }, 'Done');
      if (c.type === 'dpad') {
        const scheme = h('select', { onchange: () => { c.scheme = scheme.value; live(); } },
          Object.entries(DPAD_SCHEMES).map(([k, s]) => h('option', { value: k, selected: k === c.scheme }, s.name)));
        const diag = h('input', { type: 'checkbox', checked: c.diag !== false, onchange: () => { c.diag = diag.checked; } });
        const size = h('input', { type: 'range', min: 20, max: 70, value: c.size, oninput: () => { c.size = +size.value; live(); } });
        el.append(h('h2', {}, 'D-pad'),
          h('label', { class: 'field' }, 'Sends', scheme),
          h('label', { class: 'field' }, 'Size', size),
          h('label', { class: 'field row' }, diag, h('span', {}, 'Allow diagonals (8-way)')),
          h('div', { class: 'actions' }, del, done));
      } else {
        const k1 = keySelect(c.keys[0], false);
        const k2 = keySelect(c.keys[1], true);
        const k3 = keySelect(c.keys[2], true);
        const syncKeys = () => { c.keys = [k1.value, k2.value, k3.value].filter(Boolean); live(); };
        k1.onchange = k2.onchange = k3.onchange = syncKeys;
        const label = h('input', { value: c.label || '', placeholder: 'Automatic (' + ctlLabel(Object.assign({}, c, { label: '' })) + ')', oninput: () => { c.label = label.value; live(); } });
        const shape = h('select', { onchange: () => { c.shape = shape.value; live(); } },
          [['circle', 'Round'], ['square', 'Square'], ['pill', 'Wide']].map(([v, l]) => h('option', { value: v, selected: v === c.shape }, l)));
        const size = h('input', { type: 'range', min: 6, max: 34, value: c.size, oninput: () => { c.size = +size.value; live(); } });
        const toggle = h('input', { type: 'checkbox', checked: !!c.toggle, onchange: () => { c.toggle = toggle.checked; c.latched = false; } });
        el.append(h('h2', {}, 'Button'),
          h('label', { class: 'field' }, 'Key', k1),
          h('div', { class: 'row' },
            h('label', { class: 'field' }, '+ key (combo)', k2),
            h('label', { class: 'field' }, '+ key', k3)),
          h('label', { class: 'field' }, 'Label', label),
          h('div', { class: 'row' },
            h('label', { class: 'field' }, 'Shape', shape),
            h('label', { class: 'field' }, 'Size', size)),
          h('label', { class: 'field row' }, toggle, h('span', {}, 'Toggle (tap to hold, tap again to release)')),
          h('div', { class: 'actions' }, del, done));
      }
    }, { side: true });
  }

  function setEditing(on) {
    editing = on;
    selected = null;
    if (on && kbdOpen) setKeyboard(false);
    $('editbar').classList.toggle('hidden', !on);
    $('topbar').classList.toggle('hidden', on);
    $('opacity').value = layout.opacity;
    $('haptics').checked = layout.haptics !== false;
    controlsEl.style.display = on || !layout.hidden ? '' : 'none';
    if (!on) saveLayout();
    renderControls();
  }

  $('addBtn').onclick = () => {
    const c = { type: 'button', keys: ['Space'], x: 0.5, y: 0.5, size: 15, shape: 'circle', label: '' };
    currentControls().push(c);
    renderControls();
    editControl(c);
  };
  $('addStates').onclick = () => {
    const land = orientation() === 'landscape';
    const y = land ? 0.09 : 0.45;
    const xs = land ? [0.33, 0.45, 0.57] : [0.42, 0.62, 0.82];
    const list = currentControls();
    list.push({ type: 'button', keys: ['SlotNext'], x: xs[0], y, size: land ? 9 : 12, shape: 'pill', label: '' });
    list.push({ type: 'button', keys: ['StateSave'], x: xs[1], y, size: land ? 9 : 12, shape: 'square', label: '' });
    list.push({ type: 'button', keys: ['StateLoad'], x: xs[2], y, size: land ? 9 : 12, shape: 'square', label: '' });
    renderControls();
    toast('Added Slot / Save / Load buttons');
  };
  $('addDpad').onclick = () => {
    currentControls().push({ type: 'dpad', scheme: 'arrows', diag: true, x: 0.5, y: 0.5, size: 38 });
    renderControls();
  };
  $('resetLayout').onclick = () => {
    if (!confirm('Reset the controls for this screen orientation to the defaults?')) return;
    layout[orientation()] = defaultControls(orientation());
    renderControls();
  };
  $('doneEdit').onclick = () => setEditing(false);
  $('opacity').oninput = e => { layout.opacity = +e.target.value; renderControls(); };
  $('haptics').onchange = e => { layout.haptics = e.target.checked; };

  // =====================================================================
  // Full keyboard
  // =====================================================================
  const KB_ROWS = [
    ['Esc', 'F1', 'F2', 'F3', 'F4', 'F5', 'F6', 'F7', 'F8', 'F9', 'F10', 'F11', 'F12'],
    ['Backquote', 'D1', 'D2', 'D3', 'D4', 'D5', 'D6', 'D7', 'D8', 'D9', 'D0', 'Minus', 'Equal', 'Backspace:1.6'],
    ['Tab:1.4', 'Q', 'W', 'E', 'R', 'T', 'Y', 'U', 'I', 'O', 'P', 'BracketLeft', 'BracketRight', 'Backslash'],
    ['CapsLock:1.6', 'A', 'S', 'D', 'F', 'G', 'H', 'J', 'K', 'L', 'Semicolon', 'Quote', 'Enter:1.9'],
    ['Shift:2', 'Z', 'X', 'C', 'V', 'B', 'N', 'M', 'Comma', 'Period', 'Slash', 'Up', 'Delete'],
    ['Ctrl:1.3', 'Alt:1.3', 'Space:4', 'Insert', 'Home', 'End', 'PageUp', 'PageDown', 'Left', 'Down', 'Right'],
  ];
  const MODIFIERS = new Set(['Shift', 'Ctrl', 'Alt']);
  const latchedMods = new Set();

  function buildKeyboard() {
    kbdEl.innerHTML = '';
    for (const row of KB_ROWS) {
      const r = h('div', { class: 'krow' });
      for (const spec of row) {
        const [id, grow] = spec.split(':');
        const k = DOSKEYS[id];
        const el = h('div', { class: 'key' + (k.label.length > 2 ? ' fn' : '') }, k.label);
        if (grow) el.style.flex = grow;
        el.addEventListener('pointerdown', e => {
          e.preventDefault();
          el.setPointerCapture(e.pointerId);
          haptic();
          if (MODIFIERS.has(id)) {
            if (latchedMods.has(id)) { latchedMods.delete(id); keyUp(id); el.classList.remove('latched'); }
            else { latchedMods.add(id); keyDown(id); el.classList.add('latched'); }
            return;
          }
          el.classList.add('down');
          keyDown(id);
          const up = () => {
            el.classList.remove('down');
            keyUp(id);
            for (const m of latchedMods) keyUp(m);
            latchedMods.clear();
            kbdEl.querySelectorAll('.latched').forEach(x => x.classList.remove('latched'));
            el.removeEventListener('pointerup', up);
            el.removeEventListener('pointercancel', up);
          };
          el.addEventListener('pointerup', up);
          el.addEventListener('pointercancel', up);
        });
        r.append(el);
      }
      kbdEl.append(r);
    }
  }

  function sizeKeyboard() {
    const portrait = innerHeight > innerWidth;
    kbdEl.style.height = Math.round(innerHeight * (portrait ? 0.38 : 0.52)) + 'px';
  }

  function setKeyboard(on) {
    kbdOpen = on;
    kbdEl.classList.toggle('hidden', !on);
    $('btnKbd').classList.toggle('primary', on);
    if (!on) { for (const m of latchedMods) keyUp(m); latchedMods.clear(); }
    sizeKeyboard();
    fitScreen();
    renderControls();
  }

  // =====================================================================
  // Touch mouse on the game screen
  // =====================================================================
  const touches = new Map();
  let trackTap = null;

  touchEl.addEventListener('pointerdown', e => {
    e.preventDefault();
    touchEl.setPointerCapture(e.pointerId);
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY, t: Date.now(), moved: 0 });
    const mode = settings.mouse;
    if (mode === 'off') return;
    if (touches.size === 2) {           // second finger = right button
      if (mode === 'tap') { mouseButton(0, false); mouseButton(2, true); }
      trackTap = { two: true, t: Date.now() };
      return;
    }
    if (touches.size > 2) return;
    if (mode === 'tap') {
      mouseMoveTo(e.clientX, e.clientY);
      mouseButton(0, true);
    } else {
      ensureMousePlaced();
      trackTap = { two: false, t: Date.now() };
    }
  });
  touchEl.addEventListener('pointermove', e => {
    const t = touches.get(e.pointerId);
    if (!t || settings.mouse === 'off') return;
    const dx = e.clientX - t.x, dy = e.clientY - t.y;
    t.moved += Math.abs(dx) + Math.abs(dy);
    t.x = e.clientX; t.y = e.clientY;
    if (touches.size > 1 && settings.mouse !== 'tap') return;
    if (settings.mouse === 'tap') mouseMoveTo(e.clientX, e.clientY);
    else mouseMoveTo(mouse.x + dx * 1.6, mouse.y + dy * 1.6);
  });
  const touchEnd = e => {
    const t = touches.get(e.pointerId);
    touches.delete(e.pointerId);
    if (!t || settings.mouse === 'off') return;
    if (settings.mouse === 'tap') {
      if (touches.size === 0) { mouseButton(2, false); mouseButton(0, false); }
      return;
    }
    // trackpad: quick tap = click, two-finger tap = right click
    if (touches.size === 0 && trackTap) {
      const quick = Date.now() - trackTap.t < 280 && t.moved < 14;
      if (quick) {
        const btn = trackTap.two ? 2 : 0;
        mouseButton(btn, true);
        setTimeout(() => mouseButton(btn, false), 60);
      }
      trackTap = null;
    }
  };
  touchEl.addEventListener('pointerup', touchEnd);
  touchEl.addEventListener('pointercancel', touchEnd);
  // Keep the browser from synthesizing its own mouse events / gestures.
  ['touchstart', 'touchmove', 'touchend'].forEach(t =>
    document.addEventListener(t, e => {
      if (e.target === touchEl || e.target.closest('.ctl, #kbd')) e.preventDefault();
    }, { passive: false }));

  // =====================================================================
  // Save states (10 slots per game)
  // =====================================================================
  const RUNTIME_ID = 'jsdos-6.22.60-p1';
  let slot = Math.min(10, Math.max(1, settings.slot || 1));
  let stateBusy = false;

  function selectSlot(n) {
    slot = ((n - 1 + 10) % 10) + 1;
    settings.slot = slot;
    Store.saveSettings(gameId, settings);
    for (const { ctl, el } of ctlEls) if (ctl.type === 'button') el.textContent = ctlLabel(ctl);
    const info = listStates().find(x => x.slot === slot);
    toast('Slot ' + slot + (info ? ' · saved ' + timeAgo(info.time) : ' · empty'), 1400);
  }

  function stateAction(id) {
    if (id === 'StateSave') return saveState(slot);
    if (id === 'StateLoad') return loadState(slot);
    if (id === 'SlotNext') return selectSlot(slot + 1);
    if (id === 'SlotPrev') return selectSlot(slot - 1);
    const m = /^Slot(\d+)$/.exec(id);
    if (m) return selectSlot(+m[1]);
  }

  function listStates() {
    try { return N ? JSON.parse(N.listStates(gameId)) : []; } catch (e) { return []; }
  }

  function timeAgo(t) {
    const s = Math.round((Date.now() - t) / 1000);
    if (s < 60) return 'just now';
    if (s < 3600) return Math.round(s / 60) + ' min ago';
    if (s < 86400) return Math.round(s / 3600) + ' h ago';
    return new Date(t).toLocaleDateString();
  }

  function thumbnail() {
    try {
      const t = document.createElement('canvas');
      t.width = 160; t.height = 120;
      t.getContext('2d').drawImage(canvas, 0, 0, 160, 120);
      return t.toDataURL('image/jpeg', 0.7);
    } catch (e) { return ''; }
  }

  function heldCodes() {
    return Object.keys(keyRef).filter(c => keyRef[c] > 0).map(Number);
  }

  async function saveState(n) {
    if (!ci || stateBusy) return;
    if (!SaveStates.supported(ci.dos)) return toast('Save states unavailable: ' + SaveStates.unsupportedReason(ci.dos), 4000);
    stateBusy = true;
    try {
      const thumb = thumbnail();
      const bytes = await SaveStates.capture(ci.dos, { runtime: RUNTIME_ID, game: gameId, held: heldCodes() });
      if (!N.beginState(gameId, n)) throw new Error('cannot write slot');
      const CHUNK = 3 * 256 * 1024;
      for (let i = 0; i < bytes.length; i += CHUNK) {
        if (!N.appendState(toB64(bytes.subarray(i, i + CHUNK)))) throw new Error('write failed');
      }
      if (!N.endState(JSON.stringify({ time: Date.now(), thumb, size: bytes.length }))) throw new Error('write failed');
      haptic();
      toast('Saved to slot ' + n);
    } catch (e) {
      toast('Save failed: ' + (e.message || e), 3000);
    } finally {
      stateBusy = false;
    }
  }

  async function loadState(n) {
    if (!ci || stateBusy) return;
    if (!SaveStates.supported(ci.dos)) return toast('Save states unavailable: ' + SaveStates.unsupportedReason(ci.dos), 4000);
    stateBusy = true;
    try {
      const res = await fetch('/games/' + encodeURIComponent(gameId) + '/states/slot' + n + '.dps', { cache: 'no-store' });
      if (!res.ok) { toast('Slot ' + n + ' is empty'); return; }
      const st = await SaveStates.parse(new Uint8Array(await res.arrayBuffer()));
      if (st.meta.runtime !== RUNTIME_ID) throw new Error('made by a different emulator version');
      // A few tries: the emulator must be idle in the same run state as when saved.
      let err = null;
      for (let i = 0; i < 20; i++) {
        try {
          const nowHeld = heldCodes();
          SaveStates.apply(ci.dos, st);
          for (const c of new Set([...(st.meta.held || []), ...nowHeld])) ci.simulateKeyEvent(c, false);
          for (const c of nowHeld) ci.simulateKeyEvent(c, true);
          err = null;
          break;
        } catch (e) {
          err = e;
          await new Promise(r => setTimeout(r, 25));
        }
      }
      if (err) throw err;
      fitScreen();
      haptic();
      toast('Loaded slot ' + n);
    } catch (e) {
      toast('Load failed: ' + (e.message || e), 3000);
    } finally {
      stateBusy = false;
    }
  }

  function slotsPanel(close) {
    const states = listStates();
    const grid = h('div', { class: 'slots' });
    const saveBtn = h('button', { class: 'primary' });
    const loadBtn = h('button', {});
    const refresh = () => {
      grid.querySelectorAll('.slot').forEach(x => x.classList.toggle('sel', +x.dataset.slot === slot));
      saveBtn.textContent = 'Save to slot ' + slot;
      loadBtn.textContent = 'Load slot ' + slot;
      loadBtn.disabled = !states.find(x => x.slot === slot);
    };
    for (let n = 1; n <= 10; n++) {
      const info = states.find(x => x.slot === n);
      const cell = h('div', { class: 'slot' + (info ? '' : ' empty'), onclick: () => { slot = n; settings.slot = n; Store.saveSettings(gameId, settings); refresh(); } },
        info && info.thumb ? h('img', { src: info.thumb }) : h('div', { class: 'blank' }, 'empty'),
        h('div', { class: 'cap' }, h('b', {}, String(n)), info ? ' ' + timeAgo(info.time) : ''));
      cell.dataset.slot = n;
      grid.append(cell);
    }
    saveBtn.onclick = () => {
      if (states.find(x => x.slot === slot) && !confirm('Overwrite slot ' + slot + '?')) return;
      close(); setTimeout(() => saveState(slot), 50);
    };
    loadBtn.onclick = () => { close(); setTimeout(() => loadState(slot), 50); };
    refresh();
    return [h('label', { class: 'field' }, 'Save states'), grid, h('div', { class: 'actions' }, saveBtn, loadBtn)];
  }

  // =====================================================================
  // Menu
  // =====================================================================
  function openMenu() {
    openSheet((el, close) => {
      const mouseSel = h('select', {
        onchange: () => { settings.mouse = mouseSel.value; Store.saveSettings(gameId, settings); }
      }, [['off', 'Off (keyboard only)'], ['tap', 'Touch = point & click'], ['trackpad', 'Trackpad (drag moves, tap clicks)']]
        .map(([v, l]) => h('option', { value: v, selected: v === settings.mouse }, l)));
      const aspect = h('select', {
        onchange: () => { settings.aspect = aspect.value; Store.saveSettings(gameId, settings); fitScreen(); }
      }, [['4:3', 'Classic 4:3'], ['stretch', 'Stretch to screen'], ['native', 'Square pixels']]
        .map(([v, l]) => h('option', { value: v, selected: v === settings.aspect }, l)));
      const hideCtl = h('input', {
        type: 'checkbox', checked: !!layout.hidden,
        onchange: () => { layout.hidden = hideCtl.checked; saveLayout(); controlsEl.style.display = layout.hidden ? 'none' : ''; }
      });
      el.append(h('h2', {}, game ? game.name : 'DOS Player'),
        h('div', { class: 'actions' },
          h('button', { class: 'primary', onclick: close }, 'Resume'),
          h('button', { onclick: () => { close(); setEditing(true); } }, 'Edit controls')),
        ...slotsPanel(close),
        h('div', { class: 'actions' },
          h('button', { onclick: () => { close(); setKeyboard(!kbdOpen); } }, kbdOpen ? 'Hide keyboard' : 'Show keyboard'),
          h('button', { onclick: () => { close(); keyDown('Ctrl'); keyDown('F12'); setTimeout(() => { keyUp('F12'); keyUp('Ctrl'); }, 80); toast('Faster (Ctrl+F12)'); } }, 'CPU +'),
          h('button', { onclick: () => { close(); keyDown('Ctrl'); keyDown('F11'); setTimeout(() => { keyUp('F11'); keyUp('Ctrl'); }, 80); toast('Slower (Ctrl+F11)'); } }, 'CPU −')),
        h('label', { class: 'field' }, 'Touch mouse', mouseSel),
        h('label', { class: 'field' }, 'Screen', aspect),
        h('label', { class: 'field row' }, hideCtl, h('span', {}, 'Hide on-screen controls')),
        h('div', { class: 'actions' },
          h('button', { class: 'danger', onclick: exitToLibrary }, 'Save & quit to library')));
    });
  }

  $('btnMenu').onclick = openMenu;
  $('btnKbd').onclick = () => setKeyboard(!kbdOpen);

  window.handleBack = () => {
    if (window.__sheetClose) window.__sheetClose();
    else if (editing) setEditing(false);
    else if (kbdOpen) setKeyboard(false);
    else openMenu();
    return true;
  };

  // =====================================================================
  // Save sync: copy files the game changed back to the device
  // =====================================================================
  function toB64(bytes) {
    let s = '';
    for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(s);
  }
  function syncSaves() {
    if (!FSm || !game || !N) return 0;
    const since = lastSync;
    const started = Date.now();
    let n = 0;
    const walk = (path, rel) => {
      let names;
      try { names = FSm.readdir(path); } catch (e) { return; }
      for (const name of names) {
        if (name === '.' || name === '..') continue;
        const p = path + '/' + name, r = rel ? rel + '/' + name : name;
        let st;
        try { st = FSm.stat(p); } catch (e) { continue; }
        if (FSm.isDir(st.mode)) walk(p, r);
        else if (new Date(st.mtime).getTime() > since) {
          try { if (N.writeFile(gameId, r, toB64(FSm.readFile(p)))) n++; } catch (e) { console.error('sync ' + r, e); }
        }
      }
    };
    walk('/' + game.root, game.root);
    lastSync = started;
    return n;
  }
  setInterval(syncSaves, 20000);
  document.addEventListener('visibilitychange', () => { if (document.hidden) syncSaves(); });
  window.onAppPause = () => { syncSaves(); releaseAllKeys(); return true; };

  function exitToLibrary() {
    syncSaves();
    location.replace('index.html');
  }

  // =====================================================================
  // Boot
  // =====================================================================
  function loadStatus(text, frac) {
    $('loadText').textContent = text;
    if (frac != null) $('loadBar').style.width = Math.round(frac * 100) + '%';
  }
  function fail(msg) {
    loadStatus('Error: ' + msg);
    $('loading').classList.remove('hidden');
    $('loadBack').classList.remove('hidden');
  }
  $('loadBack').onclick = () => location.replace('index.html');

  async function loadFiles(fs) {
    const manifest = JSON.parse(N.getManifest(gameId));
    const total = manifest.reduce((a, f) => a + f.s, 0) || 1;
    let done = 0, idx = 0;
    const worker = async () => {
      while (idx < manifest.length) {
        const f = manifest[idx++];
        const url = '/games/' + encodeURIComponent(gameId) + '/files/' + f.p.split('/').map(encodeURIComponent).join('/');
        const res = await fetch(url);
        if (!res.ok) throw new Error('Cannot read ' + f.p);
        fs.createFile('/' + f.p, new Uint8Array(await res.arrayBuffer()));
        done += f.s;
        loadStatus('Loading ' + f.p, done / total);
      }
    };
    await Promise.all([worker(), worker(), worker(), worker()]);
  }

  function boot() {
    if (!game) return fail('Game not found');
    if (!settings.exe) return fail('No program selected for this game');
    buildKeyboard();
    controlsEl.style.display = layout.hidden ? 'none' : '';
    renderControls();
    fitScreen();
    window.addEventListener('resize', () => { sizeKeyboard(); fitScreen(); renderControls(); });

    Dos(canvas, {
      wdosboxUrl: 'jsdos/wdosbox-p1.js',
      cycles: settings.cycles || 'auto',
      autolock: false,
      onprogress: (stage, total, loaded) => loadStatus('Starting DOSBox…', total ? loaded / total : null),
      onerror: msg => fail(String(msg)),
      log: m => console.log(m),
    }).ready(async (fs, main) => {
      try {
        await loadFiles(fs);
        FSm = fs.fs;
        lastSync = Date.now() + 1;
        const parts = settings.exe.split('/');
        const file = parts.pop();
        const args = ['-c', 'cd \\' + parts.join('\\'), '-c', file + (settings.args ? ' ' + settings.args : '')];
        loadStatus('Running ' + file, 1);
        // Don't wait for js-dos' "ready" signal: it never arrives for programs that
        // switch straight into a graphics mode.
        ci = { dos: fs.dos, simulateKeyEvent: sendKey };
        main(args).catch(e => fail(e && e.message ? e.message : String(e)));
        setTimeout(() => { $('loading').classList.add('hidden'); fitScreen(); }, 400);
      } catch (e) {
        fail(e && e.message ? e.message : String(e));
      }
    });
  }

  boot();
})();
