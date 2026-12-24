#!/usr/bin/env bash
# Fetches the DOSBox Pure emulator core (GPL-2.0-or-later) used by the native
# DOS Emulator app, pinned to a known commit. Output: emulator/third_party/dosbox-pure
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=https://codeberg.org/schelling/dosbox-pure.git
COMMIT=9f829672c0260b2cf0171a2fd2a297ae85a7dc51
DEST=emulator/third_party/dosbox-pure

if [ -d "$DEST/.git" ] && [ "$(git -C "$DEST" rev-parse HEAD)" = "$COMMIT" ]; then
  echo "dosbox-pure already at $COMMIT"
  exit 0
fi
rm -rf "$DEST"
mkdir -p "$DEST"
git -C "$DEST" init -q
git -C "$DEST" remote add origin "$REPO"
git -C "$DEST" fetch -q --depth 1 origin "$COMMIT"
git -C "$DEST" checkout -q FETCH_HEAD
echo "dosbox-pure checked out at $COMMIT"
