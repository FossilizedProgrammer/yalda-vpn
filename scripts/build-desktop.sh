#!/usr/bin/env bash
# Build the standalone Yalda desktop app (one executable with the proxy core inside).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="$(tr -d '[:space:]' < "$ROOT/version.txt")"
ARCH="$(uname -m)"
case "$ARCH" in
  x86_64|amd64) ARCH="x86_64" ;;
  aarch64|arm64) ARCH="aarch64" ;;
esac

cd "$ROOT/core/concord"
cargo build --release -p yalda-desktop

mkdir -p "$ROOT/out"
case "$(uname -s)" in
  Linux)
    NAME="YaldaVPN-${VERSION}-desktop-linux-${ARCH}"
    cp "target/release/yalda-vpn-desktop" "$ROOT/out/$NAME"
    chmod +x "$ROOT/out/$NAME"
    ;;
  Darwin)
    NAME="YaldaVPN-${VERSION}-desktop-macos-${ARCH}"
    cp "target/release/yalda-vpn-desktop" "$ROOT/out/$NAME"
    chmod +x "$ROOT/out/$NAME"
    ;;
  MINGW*|MSYS*|CYGWIN*)
    NAME="YaldaVPN-${VERSION}-desktop-windows-${ARCH}.exe"
    cp "target/release/yalda-vpn-desktop.exe" "$ROOT/out/$NAME"
    ;;
  *)
    NAME="YaldaVPN-${VERSION}-desktop"
    cp "target/release/yalda-vpn-desktop" "$ROOT/out/$NAME"
    ;;
esac

echo "Built out/$NAME"
