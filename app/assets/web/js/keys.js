// DOS key table: id -> { label, code } where code is the DOM keyCode SDL expects.
// Negative codes are virtual mouse buttons.
(function () {
  const K = {};
  const add = (id, label, code, group) => { K[id] = { id, label, code, group }; };

  ['Up:↑:38', 'Down:↓:40', 'Left:←:37', 'Right:→:39'].forEach(s => {
    const [id, l, c] = s.split(':'); add(id, l, +c, 'Arrows');
  });
  add('Space', 'Space', 32, 'Common');
  add('Enter', 'Enter', 13, 'Common');
  add('Esc', 'Esc', 27, 'Common');
  add('Ctrl', 'Ctrl', 17, 'Common');
  add('Alt', 'Alt', 18, 'Common');
  add('Shift', 'Shift', 16, 'Common');
  add('Tab', 'Tab', 9, 'Common');
  add('Backspace', '⌫', 8, 'Common');
  for (let c = 65; c <= 90; c++) add(String.fromCharCode(c), String.fromCharCode(c), c, 'Letters');
  for (let d = 0; d <= 9; d++) add('D' + d, String(d), 48 + d, 'Digits');
  for (let f = 1; f <= 12; f++) add('F' + f, 'F' + f, 111 + f, 'Function');
  add('Insert', 'Ins', 45, 'Navigation');
  add('Delete', 'Del', 46, 'Navigation');
  add('Home', 'Home', 36, 'Navigation');
  add('End', 'End', 35, 'Navigation');
  add('PageUp', 'PgUp', 33, 'Navigation');
  add('PageDown', 'PgDn', 34, 'Navigation');
  add('CapsLock', 'Caps', 20, 'Other');
  add('NumLock', 'NumLk', 144, 'Other');
  add('ScrollLock', 'ScrLk', 145, 'Other');
  add('Pause', 'Pause', 19, 'Other');
  add('Backquote', '`', 192, 'Symbols');
  add('Minus', '-', 189, 'Symbols');
  add('Equal', '=', 187, 'Symbols');
  add('BracketLeft', '[', 219, 'Symbols');
  add('BracketRight', ']', 221, 'Symbols');
  add('Backslash', '\\', 220, 'Symbols');
  add('Semicolon', ';', 186, 'Symbols');
  add('Quote', "'", 222, 'Symbols');
  add('Comma', ',', 188, 'Symbols');
  add('Period', '.', 190, 'Symbols');
  add('Slash', '/', 191, 'Symbols');
  for (let n = 0; n <= 9; n++) add('Num' + n, 'Num ' + n, 96 + n, 'Numpad');
  add('NumAdd', 'Num +', 107, 'Numpad');
  add('NumSub', 'Num -', 109, 'Numpad');
  add('NumMul', 'Num *', 106, 'Numpad');
  add('NumDiv', 'Num /', 111, 'Numpad');
  add('NumDot', 'Num .', 110, 'Numpad');
  add('MouseLeft', 'L-Click', -1, 'Mouse');
  add('MouseRight', 'R-Click', -2, 'Mouse');
  // Save-state actions (handled by the player, not sent to DOS)
  add('StateSave', 'Save', -10, 'Save states');
  add('StateLoad', 'Load', -11, 'Save states');
  add('SlotNext', 'Slot ▶', -12, 'Save states');
  add('SlotPrev', '◀ Slot', -13, 'Save states');
  for (let n = 1; n <= 10; n++) add('Slot' + n, 'Slot ' + n, -20 - n, 'Save states');

  const DPAD_SCHEMES = {
    arrows: { name: 'Arrow keys', up: 'Up', down: 'Down', left: 'Left', right: 'Right' },
    wasd: { name: 'W A S D', up: 'W', down: 'S', left: 'A', right: 'D' },
    numpad: { name: 'Numpad 8/2/4/6', up: 'Num8', down: 'Num2', left: 'Num4', right: 'Num6' },
    ijkl: { name: 'I J K L', up: 'I', down: 'K', left: 'J', right: 'L' },
    qaop: { name: 'Q A O P', up: 'Q', down: 'A', left: 'O', right: 'P' },
  };

  window.DOSKEYS = K;
  window.DPAD_SCHEMES = DPAD_SCHEMES;
})();
