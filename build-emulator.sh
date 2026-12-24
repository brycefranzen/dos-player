#!/usr/bin/env bash
# Builds DOSEmulator.apk (package com.dosemulator): native DOSBox Pure + a Java UI, no WebView.
# No Gradle: ndk-build -> aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner.
# Expects the toolchain in ./toolchain (JDK 17, build-tools 34, platform 34, NDK 28.2).
# ABIs: arm64-v8a armeabi-v7a by default; override with ABIS="arm64-v8a x86_64".
set -euo pipefail
cd "$(dirname "$0")"
ROOT=$PWD
TC=$ROOT/toolchain
export JAVA_HOME=$TC/jdk
export PATH=$JAVA_HOME/bin:$PATH
BT=$TC/sdk/build-tools/34.0.0
JAR=$TC/sdk/platforms/android-34/android.jar
NDK=${ANDROID_NDK:-$TC/sdk/ndk/28.2.13676358}
APP=$ROOT/emulator
OUT=$ROOT/build/emulator
KS=${DOSPLAYER_KEYSTORE:-$ROOT/keystore/dosplayer.jks}
ABIS=${ABIS:-arm64-v8a armeabi-v7a}
APK=${APK_OUT:-$ROOT/DOSEmulator.apk}
DEBUG_FLAG=""; [ "${DEBUG:-0}" = 1 ] && DEBUG_FLAG="--debug-mode"   # DEBUG=1: debuggable test build (adb run-as)
VERSION_CODE=1
VERSION_NAME=1.0

[ -d "$APP/third_party/dosbox-pure" ] || "$ROOT/tools/fetch-dosbox-pure.sh"

echo "› building native code ($ABIS)"
"$NDK/ndk-build" -j"$(nproc)" -C "$APP" NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk \
  NDK_APPLICATION_MK=jni/Application.mk APP_ABI="$ABIS" \
  NDK_OUT="$ROOT/build/emulator-obj" NDK_LIBS_OUT="$ROOT/build/emulator-libs" >/dev/null

rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/res" "$OUT/apk/lib"

echo "› compiling resources"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res/"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest "$APP/AndroidManifest.xml" \
  --java "$OUT/gen" "$OUT"/res/*.flat $DEBUG_FLAG \
  --min-sdk-version 26 --target-sdk-version 34 --version-code $VERSION_CODE --version-name $VERSION_NAME

echo "› compiling java"
javac -source 11 -target 11 -encoding UTF-8 -Xlint:-options -classpath "$JAR" -d "$OUT/classes" \
  $(find "$APP/src" "$OUT/gen" -name '*.java')

echo "› dexing"
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT" $(find "$OUT/classes" -name '*.class')
(cd "$OUT" && zip -q -j base.apk classes.dex)
for abi in $ABIS; do
  mkdir -p "$OUT/apk/lib/$abi"
  cp "$ROOT/build/emulator-libs/$abi/libdosemu.so" "$OUT/apk/lib/$abi/"
done
(cd "$OUT/apk" && zip -q -r ../base.apk lib)

echo "› aligning + signing"
# Signing password: $DOSPLAYER_KS_PASS, or asked for interactively. Never stored in the repo.
if [ -z "${DOSPLAYER_KS_PASS:-}" ]; then
  if [ -f "$KS" ]; then prompt="Keystore password: "; else prompt="New keystore password (min 6 chars): "; fi
  read -rsp "$prompt" DOSPLAYER_KS_PASS; echo
fi
export DOSPLAYER_KS_PASS
if [ ! -f "$KS" ]; then
  echo "  creating a new signing key at $KS (back it up; see README)"
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -storepass:env DOSPLAYER_KS_PASS -alias dosplayer \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=DOS Player" >/dev/null
fi
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass env:DOSPLAYER_KS_PASS --ks-key-alias dosplayer \
  --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify "$APK"
ls -lh "$APK"
