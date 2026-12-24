# DOS Emulator (native Android app)

A rebuild of DOS Player that runs **DOSBox natively** instead of DOSBox-in-WebAssembly
inside a WebView. It's a separate app (package `com.dosemulator`, label "DOS Emulator"),
so it installs next to the old `com.dosplayer` app for side-by-side comparison.

- Emulator core: [DOSBox Pure](https://codeberg.org/schelling/dosbox-pure) (GPL-2.0-or-later), compiled
  with the NDK, with its ARM/x86 dynamic recompiler, linked into `libdosemu.so` and driven through the libretro API
- No WebView, no Gradle, no AndroidX: Java UI built in code, one JNI library
- Package `com.dosemulator`, min SDK 26 (Android 8, for AAudio), target SDK 34, ABIs arm64-v8a + armeabi-v7a

Same features as the old app: import a game folder / .ZIP / .EXE and pick the program that
starts it, per-game settings (program, arguments, CPU speed, screen shape, touch mouse),
configurable on-screen controls per orientation (buttons, combos, toggles, 8-way D-pad,
Save/Load/Slot buttons), a full DOS keyboard, point-and-click or trackpad mouse, and
10 save-state slots per game with thumbnails. Hardware keyboards and basic gamepad buttons work too.

## Build and install

```sh
./build-emulator.sh                                  # -> DOSEmulator.apk (asks for the keystore password)
/opt/android-sdk/adb install -r DOSEmulator.apk
```

The first build fetches the core into `emulator/third_party/dosbox-pure` (git-ignored, pinned
commit in `tools/fetch-dosbox-pure.sh`). It needs the NDK in the toolchain:

```sh
export JAVA_HOME=$PWD/toolchain/jdk
toolchain/sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$PWD/toolchain/sdk "ndk;28.2.13676358"
```

It signs with the same keystore and password as `build.sh` (`keystore/dosplayer.jks`,
`$DOSPLAYER_KS_PASS`). The update rules are the same as for the old app: same key,
`adb install -r`, and `versionCode` (in `build-emulator.sh` **and** `emulator/AndroidManifest.xml`)
never goes down.

Build options (environment variables):

| Variable | Default | Meaning |
|---|---|---|
| `ABIS` | `arm64-v8a armeabi-v7a` | native ABIs; add `x86_64` for the Android emulator |
| `DEBUG=1` | off | debuggable APK (lets `adb shell run-as com.dosemulator` reach app files) |
| `APK_OUT` | `DOSEmulator.apk` | output path |

Games imported into the old app don't carry over: Android keeps each app's data separate.
Import them again in DOS Emulator.

## Why it's lighter

Measured on the Android emulator (x86_64, 4 cores) with a stress program that redraws the
whole VGA screen every frame and plays PC-speaker sound:

| | DOS Player (WebView + wasm) | DOS Emulator (native) |
|---|---|---|
| CPU | ~77% app + ~32% WebView renderer (≈110% of a core) | ~12–15% of a core |
| Resident memory | ~216 MB app + ~245 MB renderer + WebView services | ~188 MB |
| Speed | — | steady 70.0 fps, no audio underruns |

Where the savings come from:
- native code + dynarec instead of WebAssembly + Asyncify
- the frame goes straight into the `SurfaceView`'s buffer and the system compositor scales it;
  no canvas, no browser compositor, no GPU process
- unchanged frames (static DOS screens) are skipped entirely
- emulation is paced by the audio clock and sleeps between frames; it stops completely when the app is in the background
- the game folder is mounted directly as `C:`, so there's no file loading at start and no save sync

## Layout

```
emulator/
  AndroidManifest.xml
  jni/Android.mk, Application.mk      ndk-build: DOSBox Pure sources + frontend.cpp -> libdosemu.so
  jni/frontend.cpp                    the native frontend (see below)
  src/com/dosemulator/
    Emu.java                          JNI bridge; native callbacks are posted to the UI thread
    LibraryActivity.java              game list, import, per-game settings
    PlayActivity.java                 player: surface, menu, save states, mouse, edit mode
    ControlsView.java                 on-screen controls (Canvas), multitouch, editor drag
    KeyboardView.java                 full DOS keyboard (Canvas)
    Layout.java                       control layout model (same JSON shape as the old app)
    Keys.java                         DOS key table (libretro key codes), Android key mapping
    GameStore.java                    storage + import (folder / ZIP / files)
    Ui.java                           programmatic UI helpers in the app's palette
  res/drawable/ic_launcher.xml
  third_party/dosbox-pure/            fetched, git-ignored
build-emulator.sh
tools/fetch-dosbox-pure.sh
```

## How it works

### Start-up
`PlayActivity` writes `games/<id>/run.conf` and loads it as the content. DOSBox Pure treats a
`.conf` like plain DOSBox (no start menu, no overlay drive), so its `[autoexec]` runs:

```
@echo off
mount c "/data/user/0/com.dosemulator/files/games/<id>/files"
c:
cd \<ROOT>\<SUB>
GAME.EXE <args>
```

`C:` is the game's own folder on the device, and DOS writes go straight to disk.
Core options are passed at start (`dosbox_pure_cycles`, `dosbox_pure_mouse_input`, ...);
CPU speed and mouse mode can also change live from the in-game menu.
`dosbox_pure_menu_time=0` makes `EXIT` at the DOS prompt return to the library.

### Processes
The player runs in its own process (`:emu`). DOSBox Pure keeps global state, so every game
starts in a fresh process, and quitting kills that process, which frees everything.
Per-game settings and layouts are JSON files, not SharedPreferences, because two processes use them.

### Native frontend (`frontend.cpp`)
- **Emulation thread**: `retro_init` → `retro_load_game(run.conf)` → loop of `retro_run()`.
  It queues just enough audio to cover one AAudio callback plus one frame, then sleeps
  until the queue drains to that level, so emulation speed locks to the audio clock.
  If audio can't open, a timer paces it. Commands (save/load state) and option changes run between frames.
- **Render thread**: takes the newest frame, converts XRGB→RGBX (optionally 2× nearest
  "sharp pixels" pre-scale), and posts it with `ANativeWindow_lock`/`unlockAndPost`.
  A slow display never blocks emulation; frames are dropped instead.
  A surface-generation counter forces `setBuffersGeometry` after every surface change.
- **Audio**: AAudio data callback reading a lock-free SPSC ring buffer; reopens on device change.
- **Input**: Java queues key/mouse/pointer events, drained in the core's `input_poll` callback.
  Keys go through the core's keyboard callback; held keys are reported via `RETRO_DEVICE_KEYBOARD`.
  Trackpad mouse = relative `RETRO_DEVICE_MOUSE`; point & click = absolute `RETRO_DEVICE_POINTER`
  with `dosbox_pure_mouse_input=direct`.
- A stats line goes to logcat every ~30 s: `adb logcat | grep DosEmu`. DOSBox's own log uses the tag `DOSBoxPure`.

### Save states
`retro_serialize` output, gzip-compressed, with an 8-byte `DOSEMU1` header:
`games/<id>/states/slotN.dst`, plus `slotN.json` (`{time, size}`) and a 160×120 `slotN.jpg` thumbnail.
A typical state is a few tens of KB. Notes:
- DOSBox Pure saves states only **while a game program is running**, not at the bare DOS prompt.
- States are tied to the machine config (memory size, video card) and to the core's state format;
  the core refuses incompatible ones and the app shows its message.
- Loading a state doesn't roll back game files on disk (same as the old app).

## Testing on the Android emulator

```sh
export ANDROID_SDK_ROOT=$PWD/toolchain/sdk
toolchain/sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$PWD/toolchain/sdk \
  "emulator" "platform-tools" "system-images;android-34;default;x86_64"
toolchain/sdk/cmdline-tools/latest/bin/avdmanager create avd -n dostest \
  -k "system-images;android-34;default;x86_64" -d pixel_6
toolchain/sdk/emulator/emulator -avd dostest &
DEBUG=1 ABIS=x86_64 ./build-emulator.sh && toolchain/sdk/platform-tools/adb install -r DOSEmulator.apk
```

The `.COM` test programs in `test/games/` (KEYTEST, GFX) work as games: push a folder to
`/sdcard/Download` and import it with "+ Game folder".
