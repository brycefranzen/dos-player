// Full-machine save states for the js-dos (DOSBox/wasm) runtime.
//
// A snapshot is everything that makes up the running emulator:
//   * the whole WebAssembly memory (emulated PC RAM, CPU, devices, DOSBox itself)
//   * the wasm globals (stack pointer + Asyncify bookkeeping; exported by tools/patch-wasm.js)
//   * JS-side runtime state: Asyncify sleep data, SDL screen surfaces + palette,
//     open file handles, and the clocks DOSBox reads.
// Our JS only ever runs while the wasm code is suspended (it yields through
// Asyncify sleeps), so capturing/restoring between tasks is consistent.
(function () {
  'use strict';
  const MAGIC = 0x31535044; // "DPS1"
  const VERSION = 1;
  const O_CREAT = 64, O_EXCL = 128, O_TRUNC = 512;

  function globals(dos) {
    const out = [];
    for (let i = 0; dos.asm['g' + i]; i++) out.push(dos.asm['g' + i]);
    return out;
  }

  async function gzip(blob) {
    return new Uint8Array(await new Response(blob.stream().pipeThrough(new CompressionStream('gzip'))).arrayBuffer());
  }
  async function gunzip(bytes) {
    return new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer());
  }

  // Returns '' when save states work, otherwise what is missing.
  function unsupportedReason(dos) {
    if (!dos) return 'emulator not running';
    const miss = [];
    if (!dos.Asyncify || !dos.resizeHeap) miss.push('runtime hooks');
    if (!dos.asm || !dos.asm.g0) miss.push('wasm globals');
    if (!dos.SDL || !dos.FS) miss.push('SDL/FS');
    if (!window.CompressionStream || !window.DecompressionStream) miss.push('compression (update Android System WebView)');
    return miss.join(', ');
  }
  function supported(dos) { return !unsupportedReason(dos); }

  // Synchronous part of a save: copy everything right now.
  function snapshot(dos, extra) {
    const A = dos.Asyncify, SDL = dos.SDL, FS = dos.FS;
    if (A.state !== 0) throw new Error('Emulator busy, try again');
    const canvas = dos.canvas;
    const surfaces = [];
    for (const k in SDL.surfaces) {
      const s = SDL.surfaces[k];
      if (!s) continue;
      surfaces.push({
        surf: s.surf, width: s.width, height: s.height, flags: s.flags, usePageCanvas: !!s.usePageCanvas,
        source: s.source, alpha: s.alpha, buffer: s.buffer, pixelFormat: s.pixelFormat, locked: s.locked || 0,
        colors: s.colors ? Array.from(s.colors) : null,
      });
    }
    const streams = [];
    FS.streams.forEach((s, fd) => {
      if (s && fd > 2 && s.path) streams.push({ fd, path: s.path, flags: s.flags, position: s.position });
    });
    const meta = Object.assign({
      magic: 'DPS', v: VERSION,
      memSize: dos.HEAPU8.length,
      globals: globals(dos).map(g => g.value),
      currData: A.currData,
      bottom: A.currData && A.dataInfo[A.currData] ? A.dataInfo[A.currData].bottomOfCallStack : null,
      ticks: Date.now() - SDL.startTime,
      mono: performance.now() + (dos.clockOffset || 0),
      screen: SDL.screen, cw: canvas.width, ch: canvas.height,
      surfaces, streams,
    }, extra || {});
    let pixels = new Uint8Array(0);
    try {
      if (canvas.width && canvas.height) pixels = new Uint8Array(canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height).data.buffer);
    } catch (e) { /* no 2d context yet */ }
    meta.pixelBytes = pixels.length;
    const json = new TextEncoder().encode(JSON.stringify(meta));
    const head = new Uint32Array([MAGIC, json.length]);
    return new Blob([head, json, dos.HEAPU8.slice(), pixels]);
  }

  async function capture(dos, extra) {
    return gzip(snapshot(dos, extra));
  }

  async function parse(gz) {
    const raw = await gunzip(gz);
    const head = new Uint32Array(raw.buffer, 0, 2);
    if (head[0] !== MAGIC) throw new Error('Not a save state');
    const meta = JSON.parse(new TextDecoder().decode(raw.subarray(8, 8 + head[1])));
    if (meta.v !== VERSION) throw new Error('Save state from an incompatible version');
    const memStart = 8 + head[1];
    return {
      meta,
      mem: raw.subarray(memStart, memStart + meta.memSize),
      pixels: raw.subarray(memStart + meta.memSize, memStart + meta.memSize + meta.pixelBytes),
    };
  }

  // Synchronous part of a load: swap the whole machine in one task.
  function apply(dos, st) {
    const { meta, mem, pixels } = st;
    const A = dos.Asyncify, SDL = dos.SDL, FS = dos.FS;
    if (A.state !== 0) throw new Error('Emulator busy, try again');
    if (!A.currData !== !meta.currData) throw new Error('Emulator is in a different run state, try again');
    const gs = globals(dos);
    if (gs.length !== meta.globals.length) throw new Error('Save state does not match this emulator');

    // 1. memory
    if (dos.HEAPU8.length < meta.memSize) dos.resizeHeap(meta.memSize);
    const heap = dos.HEAPU8;
    if (heap.length < meta.memSize) throw new Error('Not enough memory to load this state');
    heap.set(mem);
    if (heap.length > meta.memSize) heap.fill(0, meta.memSize);

    // 2. wasm globals + Asyncify (the pending wake-up timer resumes the restored stack)
    gs.forEach((g, i) => { g.value = meta.globals[i]; });
    A.dataInfo = {};
    A.currData = meta.currData;
    if (meta.currData) A.dataInfo[meta.currData] = { bottomOfCallStack: meta.bottom };

    // 3. clocks continue from the saved moment
    SDL.startTime = Date.now() - meta.ticks;
    dos.clockOffset = meta.mono - performance.now();

    // 4. SDL surfaces / screen
    for (const k in SDL.surfaces) {
      const s = SDL.surfaces[k];
      if (s && !s.usePageCanvas && s.canvas) SDL.canvasPool.push(s.canvas);
    }
    SDL.surfaces = {};
    SDL.settingVideoMode = true;
    try { dos.Browser.setCanvasSize(meta.cw, meta.ch); } finally { SDL.settingVideoMode = false; }
    for (const m of meta.surfaces) {
      let canvas;
      if (m.usePageCanvas) canvas = dos.canvas;
      else { canvas = SDL.canvasPool.pop() || document.createElement('canvas'); canvas.width = m.width; canvas.height = m.height; }
      const ctx = canvas.getContext('2d');
      const flags = m.flags;
      const s = {
        width: m.width, height: m.height, canvas, ctx, surf: m.surf, buffer: m.buffer, pixelFormat: m.pixelFormat,
        alpha: m.alpha, flags, locked: m.locked, usePageCanvas: m.usePageCanvas, source: m.source,
        isFlagSet: f => flags & f,
      };
      if (m.colors) {
        const ab = new ArrayBuffer(256 * 4);
        s.colors = new Uint8Array(ab); s.colors.set(m.colors); s.colors32 = new Uint32Array(ab);
      }
      if (m.locked) s.image = ctx.getImageData(0, 0, m.width, m.height);
      SDL.surfaces[m.surf] = s;
    }
    SDL.screen = meta.screen;
    if (pixels.length && meta.cw && meta.ch && pixels.length === meta.cw * meta.ch * 4) {
      dos.canvas.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(pixels), meta.cw, meta.ch), 0, 0);
    }
    if (SDL.events) SDL.events.length = 0;

    // 5. open files: reopen what the saved machine had open, at the same descriptors
    const want = new Map(meta.streams.map(s => [s.fd, s]));
    FS.streams.forEach((s, fd) => {
      if (!s || fd <= 2) return;
      const w = want.get(fd);
      if (!w || w.path !== s.path) { try { FS.close(s); } catch (e) { /* ignore */ } }
    });
    for (const w of meta.streams) {
      let s = FS.streams[w.fd];
      if (!s) {
        try { s = FS.open(w.path, w.flags & ~(O_CREAT | O_EXCL | O_TRUNC), 0o666, w.fd, w.fd); } catch (e) { continue; }
      }
      s.flags = w.flags;
      s.position = w.position;
    }
    return meta;
  }

  window.SaveStates = { supported, unsupportedReason, capture, parse, apply };
})();
