// Emulates the Android shell (asset server + Native bridge) in desktop Chrome and drives the app.
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const WEB = process.argv[2];
const GAMES = process.argv[3];
const OUT = process.argv[4];
const HOST = 'https://appassets.androidplatform.net';
const writes = [];
let st = null;

function walk(dir, prefix, out) {
  for (const n of fs.readdirSync(dir)) {
    const p = path.join(dir, n), rel = prefix ? prefix + '/' + n : n;
    if (fs.statSync(p).isDirectory()) walk(p, rel, out); else out.push({ p: rel, s: fs.statSync(p).size });
  }
  return out;
}

(async () => {
  const browser = await chromium.launch({ executablePath: '/usr/bin/google-chrome', args: ['--autoplay-policy=no-user-gesture-required'] });
  const page = await browser.newPage({ viewport: { width: 900, height: 420 } });
  page.on('console', m => console.log('[console]', m.text().slice(0, 200)));
  page.on('pageerror', e => console.log('[pageerror]', e.message));

  await page.route(HOST + '/**', async route => {
    const u = new URL(route.request().url());
    const p = decodeURIComponent(u.pathname);
    if (p.startsWith('/__native/')) {
      const fn = p.slice(10);
      const args = JSON.parse(route.request().postData() || '[]');
      let result = null;
      if (fn === 'listGames') result = JSON.stringify(fs.readdirSync(GAMES).map(id => JSON.parse(fs.readFileSync(path.join(GAMES, id, 'meta.json'), 'utf8'))));
      if (fn === 'getManifest') result = JSON.stringify(walk(path.join(GAMES, args[0], 'files'), '', []));
      if (fn === 'writeFile') { writes.push(args[1]); result = true; }
      if (fn === 'beginState') { st = { id: args[0], slot: args[1], chunks: [] }; result = true; }
      if (fn === 'appendState') { st.chunks.push(Buffer.from(args[0], 'base64')); result = true; }
      if (fn === 'endState') {
        const d = path.join(GAMES, st.id, 'states'); fs.mkdirSync(d, { recursive: true });
        fs.writeFileSync(path.join(d, 'slot' + st.slot + '.dps'), Buffer.concat(st.chunks));
        fs.writeFileSync(path.join(d, 'slot' + st.slot + '.json'), args[0]);
        console.log('STATE saved slot', st.slot, Buffer.concat(st.chunks).length, 'bytes');
        result = true;
      }
      if (fn === 'listStates') {
        const d = path.join(GAMES, args[0], 'states'); const out = [];
        for (let n = 1; n <= 10; n++) { const f = path.join(d, 'slot' + n + '.json'); if (fs.existsSync(f)) out.push(Object.assign(JSON.parse(fs.readFileSync(f, 'utf8')), { slot: n })); }
        result = JSON.stringify(out);
      }
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(result) });
    }
    let file = null;
    if (p.startsWith('/web/')) file = path.join(WEB, p.slice(5));
    if (p.startsWith('/games/')) file = path.join(GAMES, p.slice(7));
    if (!file || !fs.existsSync(file)) return route.fulfill({ status: 404, body: '' });
    const ct = file.endsWith('.html') ? 'text/html' : file.endsWith('.css') ? 'text/css' : file.endsWith('.js') && !file.endsWith('.wasm.js') ? 'application/javascript' : 'application/octet-stream';
    route.fulfill({ status: 200, contentType: ct, body: fs.readFileSync(file) });
  });

  await page.addInitScript(() => {
    const call = (fn, args) => {
      const x = new XMLHttpRequest();
      x.open('POST', '/__native/' + fn, false);
      x.send(JSON.stringify(args));
      return JSON.parse(x.responseText);
    };
    window.Native = {};
    for (const fn of ['listGames', 'getManifest', 'importFolder', 'importFiles', 'deleteGame', 'renameGame', 'writeFile', 'haptic', 'beginState', 'appendState', 'endState', 'listStates', 'deleteState'])
      window.Native[fn] = (...a) => call(fn, a);
  });


  const bars = () => page.evaluate(() => {
    const c = document.getElementById('dos');
    const ctx = c.getContext('2d');
    let n = 0;
    for (let k = 0; k < 25; k++) {
      const y = Math.floor((8 * k + 4) / 200 * c.height);
      const d = ctx.getImageData(Math.floor(c.width / 2), y, 1, 1).data;
      if (d[0] + d[1] + d[2] > 30) n++; else break;
    }
    return c.width + 'x' + c.height + ' bars=' + n;
  });
  const boot = async () => {
    await page.goto(HOST + '/web/play.html?id=g2');
    await page.waitForSelector('#loading.hidden', { state: 'attached', timeout: 30000 });
    await page.waitForTimeout(2000);
  };
  const keys = async (n) => { for (let i = 0; i < n; i++) { await page.keyboard.press('a'); await page.waitForTimeout(120); } await page.waitForTimeout(300); };
  const tap = async (text) => {
    const b = await page.locator('.ctl', { hasText: text }).first().boundingBox();
    await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2);
    await page.mouse.down(); await page.waitForTimeout(80); await page.mouse.up();
  };
  const waitToast = async (re) => {
    await page.waitForFunction(r => [...document.querySelectorAll('.toast')].some(t => new RegExp(r).test(t.textContent)), re.source, { timeout: 20000 });
    const t = await page.evaluate(() => [...document.querySelectorAll('.toast')].map(t => t.textContent).join(' | '));
    await page.waitForTimeout(400);
    return t;
  };

  await page.goto(HOST + '/web/index.html');
  await page.evaluate(() => { localStorage.clear(); localStorage.setItem('dosplayer:game:g2', JSON.stringify({ exe: 'GFX/GFX.COM' })); });
  await boot();
  // add Slot/Save/Load buttons via the editor
  await page.click('#btnMenu'); await page.click('text=Edit controls'); await page.click('#addStates'); await page.click('#doneEdit');
  await page.waitForTimeout(300);

  await keys(3); console.log('A after 3 keys:', await bars());
  await tap('Save'); console.log('  ', await waitToast(/Saved|failed/));
  await keys(2); console.log('B after 2 more:', await bars());
  await tap('Load'); console.log('  ', await waitToast(/Loaded|failed/));
  await page.waitForTimeout(300);
  console.log('C after load (expect 3):', await bars());
  await keys(1); console.log('D one more key (expect 4):', await bars());
  await page.screenshot({ path: OUT + '/s1-loaded.png' });

  await page.keyboard.press('Escape'); await page.waitForTimeout(800);
  console.log('E back in DOS text mode:', await bars());
  await page.screenshot({ path: OUT + '/s2-dos.png' });
  // save slot 2 in text mode
  await tap('Slot'); await page.waitForTimeout(200);
  await tap('Save'); console.log('  ', await waitToast(/Saved|failed/));
  await tap('Slot'); // -> slot 3 ... go back to slot 1 via 9 more taps
  for (let i = 0; i < 8; i++) { await tap('Slot'); await page.waitForTimeout(50); }
  console.log('  slot label:', await page.locator('.ctl', { hasText: 'Slot' }).first().textContent());
  await tap('Load'); console.log('  ', await waitToast(/Loaded|failed/));
  console.log('F load slot1 from text mode (expect 3):', await bars());
  await keys(2); console.log('G two more keys (expect 5):', await bars());
  await page.screenshot({ path: OUT + '/s3-from-text.png' });

  // slot 2 (text mode) while in graphics
  await tap('Slot'); await page.waitForTimeout(200);
  await tap('Load'); console.log('  ', await waitToast(/Loaded|failed/));
  console.log('H loaded text-mode slot 2:', await bars());
  await page.screenshot({ path: OUT + '/s4-text-restored.png' });
  await page.keyboard.type('GFX'); await page.keyboard.press('Enter'); await page.waitForTimeout(800); await keys(2);
  console.log('I DOS prompt still works, ran GFX + 2 keys (expect 2):', await bars());

  // new session: reboot the emulator and load slot 1
  await boot();
  console.log('J fresh boot:', await bars());
  for (let i = 0; i < 9; i++) { await tap('Slot'); await page.waitForTimeout(50); }  // 2 -> 1
  await tap('Load'); console.log('  ', await waitToast(/Loaded|failed/));
  console.log('K cross-session load slot 1 (expect 3):', await bars());
  await keys(3); console.log('L three more (expect 6):', await bars());
  await page.screenshot({ path: OUT + '/s5-cross-session.png' });
  await page.click('#btnMenu'); await page.waitForTimeout(300);
  await page.screenshot({ path: OUT + '/s6-menu.png' });
  await browser.close();
})().catch(e => { console.error(e); process.exit(1); });
