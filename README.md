# DOS Player (Android)

An Android app for playing MS-DOS games. Pick a game folder, .ZIP or .EXE, choose
the program that starts it, and play with configurable on-screen controls, a full
DOS keyboard, a touch mouse, and 10 save-state slots per game.

DOSBox runs as WebAssembly (js-dos 6.22.60, GPL-2) inside a WebView, hosted by a
single-file Java shell. The build has **no Gradle and no AndroidX**: `build.sh`
calls aapt2, javac, d8, zipalign and apksigner directly.

- Package: `com.dosplayer`, min SDK 24 (Android 7), target SDK 34
- Current version: see `versionCode`/`versionName` in `app/AndroidManifest.xml` **and** `build.sh` (keep both in sync)

> **New: DOS Emulator.** `emulator/` holds a native rebuild of this app. It runs DOSBox (DOSBox Pure)
> as native code, with no WebView, and uses a fraction of the CPU. It's a separate app (`com.dosemulator`,
> "DOS Emulator") that installs next to this one. Build it with `./build-emulator.sh`;
> see [`emulator/README.md`](emulator/README.md).

---

## Quick reference

```sh
./build.sh                                  # build DOSPlayer.apk (asks for the keystore password)
/opt/android-sdk/adb install -r DOSPlayer.apk   # install over the existing app (keeps data)
test/run.sh                                 # browser tests of the web layer
tools/patch-jsdos.sh                        # regenerate the patched emulator runtime
```

## Updating the app on your phone (keeping your games and saves)

Android keeps an app's data (imported games, control layouts, save slots) across
an update only if **all three** of these hold:

1. The new APK is signed with **the same keystore** (`keystore/dosplayer.jks`). Restore it from your backup first if this is a fresh clone.
2. You install with **`adb install -r`**, which replaces the app in place. **Never uninstall first**: uninstalling deletes all app data.
3. The `versionCode` is **not lower** than the installed one. Android refuses downgrades.

Steps:

```sh
# 1. Edit code (mostly app/assets/web/), then run the browser tests
test/run.sh

# 2. Bump the version in BOTH places (versionCode must be an integer that goes up):
#    app/AndroidManifest.xml  android:versionCode / android:versionName
#    build.sh                 --version-code / --version-name

# 3. Build, signing with your keystore. With no env var set, the build asks for the password:
./build.sh
#    Or, to skip the prompt for a session, load the password without echoing it
#    or leaving it in shell history:
read -rs DOSPLAYER_KS_PASS && export DOSPLAYER_KS_PASS
./build.sh

# 4. Install over the existing app (phone connected, USB debugging on)
/opt/android-sdk/adb install -r DOSPlayer.apk
```

Don't write the password inline (`DOSPLAYER_KS_PASS=secret ./build.sh`): it ends
up in your shell history. Paste it into the prompt or the `read -rs` above.

If the install fails:

| Error | Cause | Fix |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` / "signatures do not match" | built with a different keystore | restore the original `keystore/dosplayer.jks` and rebuild. **Don't uninstall** unless you accept losing all app data. |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | `versionCode` is lower than the installed one | bump `versionCode` above the installed one (`adb shell dumpsys package com.dosplayer \| grep versionCode`) |
| `keystore password was incorrect` from the build | wrong password | use the password stored in your password manager |
| `adb: no devices/emulators found` | phone not visible over USB | see "Installing on a phone" below |

To check that a build is signed with the same key as the installed app, compare
`apksigner verify --print-certs DOSPlayer.apk` against the certificate digest you
recorded. For the original key it's SHA-256 `2e0c3fa4994a03e8e138d16f50f2f5c6119f6622b97cd86a34f003b989f9e56f`.

---

## Setting up the toolchain

`toolchain/` is git-ignored (~500 MB). To recreate it on Linux x64:

```sh
mkdir -p toolchain && cd toolchain
curl -sSL -o jdk.tar.gz "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
curl -sSL -o cmdline.zip "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
tar xzf jdk.tar.gz && mv jdk-17* jdk && rm jdk.tar.gz
mkdir -p sdk/cmdline-tools && unzip -q cmdline.zip -d sdk/cmdline-tools \
  && mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest && rm cmdline.zip
export JAVA_HOME=$PWD/jdk
yes | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$PWD/sdk "build-tools;34.0.0" "platforms;android-34"
```

`adb` is expected at `/opt/android-sdk/adb` (any platform-tools `adb` works).

## Signing key (important)

`build.sh` signs with `keystore/dosplayer.jks` (alias `dosplayer`, PKCS12), or
with whatever `$DOSPLAYER_KEYSTORE` points to. The password comes from
`$DOSPLAYER_KS_PASS`; if that's unset, the build asks for it. If no keystore
exists, the first build creates one with the password you give it.

- **The keystore is git-ignored and must never be committed.** Its private key
  is what Android uses to decide that an APK is a legitimate update of the
  installed app. With the key, anyone could ship an "update" that takes over
  the app's data on every phone that installed your release.
- **Back it up privately.** Android only installs an update over the existing
  app if it's signed with the same key. Losing the key means users must
  uninstall, which deletes their games, layouts and save slots.
- **Building from a fork:** your first build generates your own key. APKs signed
  with different keys can't update each other, so to switch between an official
  release and your own build, uninstall first.

To change the keystore password (the key, and so the app's identity, stays the same):

```sh
toolchain/jdk/bin/keytool -storepasswd -keystore keystore/dosplayer.jks
```

To check which key signed an APK:

```sh
toolchain/sdk/build-tools/34.0.0/apksigner verify --print-certs DOSPlayer.apk
```

## Installing on a phone

Turn on USB debugging (Settings → About phone → tap Build number 7×, then
Developer options → USB debugging) and accept the "Allow USB debugging?" prompt.
`adb devices` should list the phone. If it doesn't show up, check `lsusb` and
`dmesg`: "Cannot enable. Maybe the USB cable is bad?" means a cable or port
problem. Without a cable, copy the APK to the phone (e.g. Google Drive) and open it.

---

## Project layout

```
app/
  AndroidManifest.xml
  res/drawable/ic_launcher.xml        vector launcher icon
  src/com/dosplayer/MainActivity.java the whole native side
  assets/web/                         the app UI (served to the WebView)
    index.html, js/library.js         game library + per-game settings
    play.html,  js/play.js            player: emulator boot, controls, editor, keyboard, mouse, menu, save sync, save states
    js/savestate.js                   full-machine snapshot/restore
    js/keys.js                        DOS key table + D-pad schemes + save-state actions
    js/store.js                       localStorage settings/layouts, toast, bottom sheet, h() DOM helper
    css/app.css, css/play.css
    jsdos/js-dos.js                   js-dos 6.22.60 loader (unmodified)
    jsdos/wdosbox-p1.js, .wasm.js     PATCHED emulator runtime (generated, see below)
tools/
  patch-jsdos.sh                      regenerates jsdos/wdosbox-p1.* from the originals
  patch-wasm.js                       adds wasm global exports
  wdosbox.js.orig, wdosbox.wasm.orig  pristine js-dos 6.22.60 runtime files
test/                                 desktop-Chrome test harness (see Testing)
build.sh
```

## How it works

### Native shell (`MainActivity.java`)
- One fullscreen, immersive `WebView`. It loads `https://appassets.androidplatform.net/web/index.html`.
- `shouldInterceptRequest` serves that fake origin:
  - `/web/...` from APK assets
  - `/games/...` from `filesDir/games/` (path-traversal checked)
- JS bridge `window.Native`:
  - `listGames`, `getManifest`
  - `importFolder`, `importFiles`
  - `deleteGame`, `renameGame`
  - `writeFile` (save sync)
  - `beginState` / `appendState` / `endState`, `listStates`, `deleteState` (save slots)
  - `haptic`
- Import runs on a background thread and reports through `onImportProgress` / `onImportDone` / `onImportError`.
  - Folder: Storage Access Framework tree, copied recursively.
  - .ZIP: extracted. A single top-level folder becomes the game folder.
  - Loose files: copied into one folder.
- Back button calls `window.handleBack()`. `onPause` calls `window.onAppPause()` (flushes saves) before pausing the WebView.

### On-device storage (`filesDir/games/<id>/`)
```
meta.json                {id, name, root, exes[], added}
files/<ROOT>/...         the game; <ROOT> is an 8-char DOS-safe name (C:\<ROOT>)
states/slotN.dps         gzip save state (N = 1..10)
states/slotN.json        {time, thumb (jpeg data URL), size}
```
Per-game settings and control layouts live in WebView localStorage:
- `dosplayer:game:<id>` → `{exe, args, cycles, aspect, mouse, slot}`
- `dosplayer:layout:<id>` → `{opacity, haptics, hidden, landscape:[...], portrait:[...]}`

### Player (`play.js`)
- Boot:
  1. `Dos(canvas, {wdosboxUrl: 'jsdos/wdosbox-p1.js', cycles, autolock:false})`.
  2. Fetch every game file and `fs.createFile` it into the emscripten FS root, so `C:\` is the FS root.
  3. `main(['-c', 'cd \\ROOT\\SUB', '-c', 'GAME.EXE args'])`.
- **Don't await `main()`.** js-dos' "ready" ping never comes when a program switches straight into graphics mode. The player builds its own `ci = { dos: fs.dos, simulateKeyEvent: sendKey }`.
- Keys are synthetic `KeyboardEvent`s with a forced `keyCode`, dispatched on the canvas (SDL1 listens on `document`). Mouse input is synthetic `MouseEvent`s on the canvas. A transparent `#touch` layer catches screen touches so the browser doesn't generate its own mouse events.
- The canvas lives in a `#frame` wrapper that is sized and positioned. Emscripten rewrites the canvas' inline style on video mode changes.
- Controls:
  - Positions are fractions of the viewport; sizes are % of the smaller screen side (vmin).
  - Portrait and landscape have separate layouts.
  - Pointer capture plus hit-testing lets a finger slide between buttons. The D-pad is 8-way.
  - Virtual keys with code ≤ −10 (save/load/slot) are player actions, not DOS keys.
- Save sync: every 20 s, when the page is hidden, and on exit. Files in `C:\<ROOT>` with a newer mtime than the last sync are written back through `Native.writeFile`.

### Save states (`savestate.js`)
A snapshot holds:
- the **whole wasm linear memory**
- the **wasm globals**: stack pointer and Asyncify state
- the **JS-side runtime state**:
  - `Asyncify.currData` / `dataInfo`
  - SDL surfaces and palette (the screen surface is rebuilt and the canvas resized)
  - open emscripten FS streams (reopened at the same fds and positions)
  - `SDL.startTime` and a monotonic `clockOffset`, so time continues from the saved moment
  - the canvas pixels

This works because page JS only ever runs while the wasm code is suspended in an Asyncify sleep. Swapping everything inside one JS task is consistent, and the already-pending wake-up timer resumes the restored stack. The format is `gzip([u32 magic "DPS1"][u32 jsonLen][json meta][memory][canvas RGBA])`, about 270 KB.

Loading does **not** roll back game files on disk; neither do most emulators. A state records `runtime: 'jsdos-6.22.60-p1'` (`RUNTIME_ID` in play.js) and refuses to load into a different runtime.

### The patched runtime (`tools/patch-jsdos.sh`)
Save states need things the stock js-dos build hides:
- `patch-wasm.js` rewrites the wasm export section to export all defined globals as `g0..gN`.
- The `wdosbox.js` patch:
  - adds `Module.Asyncify`, `Module.Browser` and `Module.resizeHeap`
  - adds `Module.clockOffset` to `clock_gettime(CLOCK_MONOTONIC)`

**Gotcha: js-dos caches the runtime in IndexedDB by URL**, in the database `js-dos-cache (6.22.60)`. If you change the patch, bump the name: `NAME=wdosbox-p2` in `patch-jsdos.sh`, `wdosboxUrl` in `play.js`, and `RUNTIME_ID` in `play.js`. Then delete the old `wdosbox-p1.*` files. Otherwise phones keep running the cached old runtime. That cache is what caused "Save states are not supported" in v1.1.

---

## Testing

`test/run.sh` serves `app/assets/web` to headless Chrome through Playwright route
interception, which mimics `shouldInterceptRequest`. It injects a mock
`window.Native` that writes to a temporary copy of `test/games/`.

The two test "games" are tiny hand-assembled .COM programs:
- **KEYTEST**: echoes keys until Esc.
- **GFX**: switches to VGA mode 13h and draws one colored bar per keypress; Esc returns to text mode.

The tests cover:
- the library and the on-screen keyboard
- save-file write-back
- the controls editor and portrait layout
- save/load in graphics mode
- loading across text/graphics mode switches
- loading after a full emulator restart

Each save-state line prints the expected bar count in parentheses. Screenshots go to `test/shots/`.

Requirements: Node, Google Chrome at `/usr/bin/google-chrome`. `run.sh` installs `playwright-core` the first time.

For on-device debugging, `adb logcat | grep DosPlayer` shows the page's console messages.

## Known limitations
- Mouse games work best with "Trackpad" mode. DOSBox's absolute mouse mapping can drift in some games.
- A game that writes outside `C:\<ROOT>` (e.g. straight to `C:\`) won't have those files synced back.
- Save slots are tied to the runtime version (see the gotcha above).

## License

DOS Player is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 2 of the License, or (at your option) any later
version. See [`LICENSE`](LICENSE). SPDX: `GPL-2.0-or-later`.

This program is distributed in the hope that it will be useful, but WITHOUT
ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE.

Copyright (C) 2026 DOS Player contributors.

Bundled third-party code:
- **DOSBox Pure** (GPL-2.0-or-later) is compiled into the DOS Emulator app (`emulator/`). Its source is
  fetched at a pinned commit by `tools/fetch-dosbox-pure.sh` from https://codeberg.org/schelling/dosbox-pure.
- **js-dos 6.22.60** (`app/assets/web/jsdos/`) and the **DOSBox** emulator compiled into it are GPL-2
  (`app/assets/web/jsdos/LICENSE`). `wdosbox-p1.*` are modified versions of the original
  js-dos files kept in `tools/`. `tools/patch-jsdos.sh` documents the changes.
