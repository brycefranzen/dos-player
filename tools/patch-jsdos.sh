#!/usr/bin/env bash
# Re-creates the save-state-capable js-dos runtime from the pristine js-dos 6.22.60 files in tools/.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=app/assets/web/jsdos
# Unique name per patch level: js-dos caches the runtime in IndexedDB by URL.
NAME=wdosbox-p1
node tools/patch-wasm.js tools/wdosbox.wasm.orig "$OUT/$NAME.wasm.js"
python3 - tools/wdosbox.js.orig "$OUT/$NAME.js" <<'PY'
import sys
s = open(sys.argv[1]).read()
def rep(a, b):
    global s
    assert s.count(a) == 1, a
    s = s.replace(a, b)
# expose runtime internals needed for snapshots
rep('return Asyncify.handleSleepReturnValue}};FS.staticInit();',
    'return Asyncify.handleSleepReturnValue}};Module["Asyncify"]=Asyncify;Module["Browser"]=Browser;'
    'Module["resizeHeap"]=function(n){return _emscripten_resize_heap(n)};FS.staticInit();')
# restorable monotonic clock
rep('if(clk_id===1&&_emscripten_get_now_is_monotonic()){now=_emscripten_get_now()}',
    'if(clk_id===1&&_emscripten_get_now_is_monotonic()){now=_emscripten_get_now()+(Module.clockOffset||0)}')
open(sys.argv[2], 'w').write(s)
PY
echo "patched js-dos runtime written to $OUT"
