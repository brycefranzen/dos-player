// Adds exports "g0".."gN" for every global defined in the wasm module, so the
// page can snapshot/restore the emulator's complete state (memory + globals).
// Usage: node tools/patch-wasm.js <in.wasm> <out.wasm>
const fs = require('fs');
const [, , inFile, outFile] = process.argv;
const buf = fs.readFileSync(inFile);

function readU32(b, pos) {
  let result = 0, shift = 0, byte;
  do { byte = b[pos++]; result |= (byte & 0x7f) << shift; shift += 7; } while (byte & 0x80);
  return [result >>> 0, pos];
}
function u32(n) {
  const out = [];
  do { let byte = n & 0x7f; n >>>= 7; if (n) byte |= 0x80; out.push(byte); } while (n);
  return out;
}

if (buf.readUInt32LE(0) !== 0x6d736100) throw new Error('not wasm');
let pos = 8;
const sections = [];
while (pos < buf.length) {
  const id = buf[pos];
  const [size, start] = readU32(buf, pos + 1);
  sections.push({ id, start: pos, bodyStart: start, end: start + size });
  pos = start + size;
}

// count imported globals + defined globals
let importedGlobals = 0, definedGlobals = 0;
const imp = sections.find(s => s.id === 2);
if (imp) {
  let p = imp.bodyStart, n;
  [n, p] = readU32(buf, p);
  for (let i = 0; i < n; i++) {
    let len;
    [len, p] = readU32(buf, p); p += len;
    [len, p] = readU32(buf, p); p += len;
    const kind = buf[p++];
    if (kind === 0) { [, p] = readU32(buf, p); }
    else if (kind === 1) { p++; const flags = buf[p++]; [, p] = readU32(buf, p); if (flags & 1) [, p] = readU32(buf, p); }
    else if (kind === 2) { const flags = buf[p++]; [, p] = readU32(buf, p); if (flags & 1) [, p] = readU32(buf, p); }
    else if (kind === 3) { p += 2; importedGlobals++; }
  }
}
const glob = sections.find(s => s.id === 6);
const globalInfo = [];
if (glob) {
  let p = glob.bodyStart;
  [definedGlobals, p] = readU32(buf, p);
  for (let i = 0; i < definedGlobals; i++) {
    const type = buf[p++], mut = buf[p++];
    globalInfo.push({ type: type.toString(16), mut });
    while (buf[p++] !== 0x0b) { /* skip init expr (simple const exprs only) */ }
  }
}
console.log('imported globals:', importedGlobals, 'defined globals:', definedGlobals, JSON.stringify(globalInfo));

const exp = sections.find(s => s.id === 7);
let p = exp.bodyStart, count;
[count, p] = readU32(buf, p);
const entries = buf.slice(p, exp.end);
const extra = [];
for (let i = 0; i < definedGlobals; i++) {
  const name = Buffer.from('g' + i);
  extra.push(...u32(name.length), ...name, 0x03, ...u32(importedGlobals + i));
}
const body = Buffer.concat([Buffer.from(u32(count + definedGlobals)), entries, Buffer.from(extra)]);
const newSection = Buffer.concat([Buffer.from([7]), Buffer.from(u32(body.length)), body]);
const out = Buffer.concat([buf.slice(0, exp.start), newSection, buf.slice(exp.end)]);
fs.writeFileSync(outFile, out);
const m = new WebAssembly.Module(out);
console.log('ok; exports:', WebAssembly.Module.exports(m).filter(e => e.kind === 'global').map(e => e.name).join(','));
