#!/usr/bin/env bash
# Builds DOSPlayer.apk without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Expects the toolchain in ./toolchain (JDK 17 + Android SDK build-tools 34 / platform 34).
set -euo pipefail
cd "$(dirname "$0")"
ROOT=$PWD
TC=$ROOT/toolchain
export JAVA_HOME=$TC/jdk
export PATH=$JAVA_HOME/bin:$PATH
BT=$TC/sdk/build-tools/34.0.0
JAR=$TC/sdk/platforms/android-34/android.jar
OUT=$ROOT/build
KS=${DOSPLAYER_KEYSTORE:-$ROOT/keystore/dosplayer.jks}

rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/res"

echo "› compiling resources"
"$BT/aapt2" compile --dir app/res -o "$OUT/res/"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest app/AndroidManifest.xml \
  -A app/assets --java "$OUT/gen" "$OUT"/res/*.flat \
  --min-sdk-version 24 --target-sdk-version 34 --version-code 10 --version-name 1.9 \
  -0 wasm.js

echo "› compiling java"
javac -source 11 -target 11 -encoding UTF-8 -Xlint:-options -classpath "$JAR" -d "$OUT/classes" \
  $(find app/src "$OUT/gen" -name '*.java')

echo "› dexing"
"$BT/d8" --release --min-api 24 --lib "$JAR" --output "$OUT" $(find "$OUT/classes" -name '*.class')
(cd "$OUT" && zip -q -j base.apk classes.dex)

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
  --out "$ROOT/DOSPlayer.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$ROOT/DOSPlayer.apk"
ls -lh "$ROOT/DOSPlayer.apk"
