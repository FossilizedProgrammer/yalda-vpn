#!/usr/bin/env bash
# Run the Yalda desktop app (local proxy only). Builds it first when it is missing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BIN="$ROOT/core/concord/target/release/yalda-vpn-desktop"

if [ ! -x "$BIN" ]; then
  "$ROOT/scripts/build-desktop.sh"
fi

exec "$BIN" "$@"
