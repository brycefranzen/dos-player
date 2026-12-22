(function () {
  const N = window.Native;
  const list = document.getElementById('list');
  const busy = document.getElementById('busy');
  const busyText = document.getElementById('busyText');
  let games = [];

  function load() {
    games = N ? JSON.parse(N.listGames()) : [];
    render();
  }

  function render() {
    list.innerHTML = '';
    if (!games.length) {
      list.append(h('div', { class: 'empty' },
        h('pre', {}, 'C:\\> _'),
        h('p', {}, 'No games yet.'),
        h('p', { class: 'hint' }, 'Tap “Game folder” and pick the folder that holds the game’s .EXE and its data files (recommended), or pick a single .EXE / .ZIP.')));
      return;
    }
    for (const g of games) {
      const s = Store.settings(g.id);
      list.append(h('div', { class: 'game' },
        h('div', { class: 'info', onclick: () => play(g) },
          h('div', { class: 'name' }, g.name),
          h('div', { class: 'exe' }, 'C:\\' + (s.exe || '(choose program)').replace(/\//g, '\\'))),
        h('button', { class: 'more', onclick: () => gameMenu(g) }, '⋮'),
        h('button', { class: 'play', onclick: () => play(g) }, '▶')));
    }
  }

  function play(g) {
    const s = Store.settings(g.id);
    if (!s.exe || g.exes.indexOf(s.exe) < 0) {
      if (g.exes.length === 1) {
        s.exe = g.exes[0];
        Store.saveSettings(g.id, s);
      } else {
        return chooseExe(g, () => play(g));
      }
    }
    location.href = 'play.html?id=' + encodeURIComponent(g.id);
  }

  function chooseExe(g, then) {
    openSheet((el, close) => {
      el.append(h('h2', {}, 'Which program starts the game?'),
        h('p', { class: 'hint' }, 'Usually the game’s name. Use SETUP / INSTALL / SOUND programs to configure sound first if the game needs it.'));
      for (const exe of g.exes) {
        el.append(h('button', {
          class: 'list-btn', onclick: () => {
            const s = Store.settings(g.id);
            s.exe = exe;
            Store.saveSettings(g.id, s);
            close(); render(); then && then();
          }
        }, 'C:\\' + exe.replace(/\//g, '\\')));
      }
    });
  }

  function gameMenu(g) {
    openSheet((el, close) => {
      const s = Store.settings(g.id);
      const name = h('input', { value: g.name });
      const exe = h('select', {}, g.exes.map(x => h('option', { value: x, selected: x === s.exe }, 'C:\\' + x.replace(/\//g, '\\'))));
      const args = h('input', { value: s.args || '', placeholder: 'e.g. -nosound' });
      const cycles = h('select', {}, [
        ['auto', 'Auto (recommended)'], ['max', 'Max (fast games, may stutter)'],
        ['fixed 3000', '~286 (3000)'], ['fixed 8000', '~386 (8000)'], ['fixed 20000', '~486 (20000)'], ['fixed 40000', 'Fast 486 (40000)'],
      ].map(([v, l]) => h('option', { value: v, selected: v === s.cycles }, l)));
      const aspect = h('select', {}, [['4:3', 'Classic 4:3'], ['stretch', 'Stretch to screen'], ['native', 'Square pixels']]
        .map(([v, l]) => h('option', { value: v, selected: v === s.aspect }, l)));
      const mouse = h('select', {}, MOUSE_MODES.map(([v, l]) => h('option', { value: v, selected: v === s.mouse }, l)));

      el.append(h('h2', {}, g.name),
        h('label', { class: 'field' }, 'Name', name),
        h('label', { class: 'field' }, 'Program to run', exe),
        h('label', { class: 'field' }, 'Command-line arguments', args),
        h('label', { class: 'field' }, 'CPU speed', cycles),
        h('label', { class: 'field' }, 'Screen', aspect),
        h('label', { class: 'field' }, 'Touch mouse', mouse),
        h('div', { class: 'actions' },
          h('button', {
            class: 'primary', onclick: () => {
              Object.assign(s, { exe: exe.value, args: args.value.trim(), cycles: cycles.value, aspect: aspect.value, mouse: mouse.value });
              Store.saveSettings(g.id, s);
              if (name.value.trim() && name.value.trim() !== g.name) N.renameGame(g.id, name.value.trim());
              close(); load();
            }
          }, 'Save')),
        h('div', { class: 'actions' },
          h('button', { class: 'ghost', onclick: () => { Store.saveLayout(g.id, null); close(); toast('On-screen controls reset'); } }, 'Reset controls'),
          h('button', {
            class: 'danger', onclick: () => {
              if (!confirm('Delete “' + g.name + '” and its saved games from this device?')) return;
              N.deleteGame(g.id); Store.forget(g.id); close(); load();
            }
          }, 'Delete')));
    });
  }

  const MOUSE_MODES = [
    ['off', 'Off (keyboard only)'],
    ['tap', 'Touch = point & click'],
    ['trackpad', 'Trackpad (drag moves, tap clicks)'],
  ];

  // ---- import
  document.getElementById('addFolder').onclick = () => N && N.importFolder();
  document.getElementById('addFiles').onclick = () => N && N.importFiles();

  window.onImportProgress = msg => { busy.classList.remove('hidden'); busyText.textContent = msg; };
  window.onImportCancel = () => busy.classList.add('hidden');
  window.onImportError = msg => { busy.classList.add('hidden'); alert('Import failed: ' + msg); };
  window.onImportDone = meta => {
    busy.classList.add('hidden');
    load();
    toast('Added ' + meta.name);
    const g = games.find(x => x.id === meta.id) || meta;
    if (g.exes.length > 1) chooseExe(g);
    else { const s = Store.settings(g.id); s.exe = g.exes[0]; Store.saveSettings(g.id, s); render(); }
  };

  window.handleBack = () => {
    if (window.__sheetClose) { window.__sheetClose(); return true; }
    return false;
  };

  load();
})();
