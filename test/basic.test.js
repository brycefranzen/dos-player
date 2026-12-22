// Emulates the Android shell (asset server + Native bridge) in desktop Chrome and drives the app.
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const WEB = process.argv[2];
const GAMES = process.argv[3];
const OUT = process.argv[4];
const HOST = 'https://appassets.androidplatform.net';
const writes = [];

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
    for (const fn of ['listGames', 'getManifest', 'importFolder', 'importFiles', 'deleteGame', 'renameGame', 'writeFile', 'haptic'])
      window.Native[fn] = (...a) => call(fn, a);
  });

  await page.goto(HOST + '/web/index.html');
  await page.waitForTimeout(500);
  await page.screenshot({ path: OUT + '/1-library.png' });

  await page.locator('.game', { hasText: 'Key Test' }).locator('.play').click();
  await page.waitForSelector('#loading.hidden', { state: 'attached', timeout: 30000 });
  await page.waitForTimeout(2500);
  await page.screenshot({ path: OUT + '/2-playing.png' });

  const tapKey = async label => {
    const k = page.locator('#kbd .key', { hasText: new RegExp('^' + label.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '$') }).first();
    const b = await k.boundingBox();
    await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2);
    await page.mouse.down(); await page.waitForTimeout(60); await page.mouse.up();
    await page.waitForTimeout(60);
  };
  await page.click('#btnKbd');
  await page.waitForTimeout(300);
  for (const c of 'HELLO') await tapKey(c);
  await tapKey('Shift'); await tapKey('1'); // "!"
  await page.waitForTimeout(500);
  await page.screenshot({ path: OUT + '/3-typed.png' });

  // Esc quits KEYTEST -> DOS prompt; create a "save" file and check it syncs back
  await tapKey('Esc');
  await page.waitForTimeout(500);
  for (const c of 'ECHO') await tapKey(c);
  await tapKey('Space'); for (const c of 'HI') await tapKey(c);
  await tapKey('Space'); await tapKey('Shift'); await tapKey('.'); // '>'
  await tapKey('Space'); for (const c of 'SAVE') await tapKey(c); await tapKey('.'); for (const c of 'TXT') await tapKey(c);
  await tapKey('Enter');
  await page.waitForTimeout(800);
  await page.screenshot({ path: OUT + '/4-dos.png' });
  await page.evaluate(() => window.onAppPause());
  console.log('synced files:', JSON.stringify(writes));

  // on-screen controls: hide keyboard, press the d-pad, open editor
  await page.click('#btnKbd');
  await page.waitForTimeout(300);
  await page.screenshot({ path: OUT + '/5-controls.png' });
  await page.click('#btnMenu');
  await page.waitForTimeout(300);
  await page.screenshot({ path: OUT + '/6-menu.png' });
  await page.click('text=Edit controls');
  await page.waitForTimeout(300);
  const ctl = page.locator('.ctl').nth(1);
  const bb = await ctl.boundingBox();
  await page.mouse.move(bb.x + bb.width / 2, bb.y + bb.height / 2);
  await page.mouse.down(); await page.mouse.up();
  await page.waitForTimeout(300);
  await page.screenshot({ path: OUT + '/7-edit-button.png' });

  await page.setViewportSize({ width: 420, height: 880 });
  await page.keyboard.press('Escape').catch(() => {});
  await page.evaluate(() => window.handleBack());
  await page.evaluate(() => window.handleBack());
  await page.waitForTimeout(500);
  await page.screenshot({ path: OUT + '/8-portrait.png' });
  await browser.close();
})().catch(e => { console.error(e); process.exit(1); });
