#!/usr/bin/env bash
# Runs the browser tests against app/assets/web using a throwaway copy of test/games.
# Screenshots go to test/shots/. Needs Google Chrome at /usr/bin/google-chrome.
set -euo pipefail
cd "$(dirname "$0")"
[ -d node_modules ] || npm install --silent
GAMES=$(mktemp -d)
trap 'rm -rf "$GAMES"' EXIT
cp -r games/. "$GAMES/"
mkdir -p shots
echo "== basic: library, keyboard input, save-file sync, controls"
node basic.test.js ../app/assets/web "$GAMES" shots | grep -v '^\[console\]'
echo "== save states (expected values in parentheses)"
node savestates.test.js ../app/assets/web "$GAMES" shots | grep -v '^\[console\]'
