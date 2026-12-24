#!/usr/bin/env bash
# Shared conversations and mentions, the app's screens against the real store (SharingTest, no emulator).
# Usage: tools/e2e/sharing.sh [captures folder]      STORE: the store's checkout (../store), PYTHON: with its requirements
set -euo pipefail
cd "$(dirname "$0")/../.."
port="${PORT:-18932}"
"${PYTHON:-python3}" -B "${STORE:-../store}/tools/stand.py" --port "$port" & stand=$!
trap 'kill $stand 2>/dev/null; wait $stand 2>/dev/null || true' EXIT
for _ in $(seq 100); do curl -sf "http://127.0.0.1:$port/stand/asked" >/dev/null && break; sleep .1; done
STAND_URL="http://127.0.0.1:$port" SHOTS_DIR="${1:-}" bash gradlew :app:testDebugUnitTest --tests '*SharingTest*' --rerun
