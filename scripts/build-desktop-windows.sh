#!/usr/bin/env bash
# Build the Yalda desktop app for Windows from Linux (cross-compile).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="$(tr -d '[:space:]' < "$ROOT/version.txt")"
COREDIR="$ROOT/core/concord"

# Find or fetch NASM.
CACHE="${HOME}/.cache/yalda-nasm"
mkdir -p "$CACHE"
if ! command -v nasm >/dev/null 2>&1; then
  if [ ! -x "$CACHE/usr/bin/nasm" ]; then
    cd "$CACHE"
    if [ ! -f nasm.deb ]; then
      curl -sL -o nasm.deb "http://ftp.debian.org/debian/pool/main/n/nasm/nasm_2.16.01-1_amd64.deb"
    fi
    rm -rf usr
    ar x nasm.deb && tar -xf data.tar.xz
  fi
  export PATH="$CACHE/usr/bin:$PATH"
fi

# Wrapper: drop -pthread (nasm reads it as -p thread).
REAL_NASM="$(command -v nasm)"
WRAPPER="$CACHE/nasm-wrapper"
mkdir -p "$WRAPPER"
cat > "$WRAPPER/nasm" <<EOF
#!/bin/sh
args=""
for a in "\$@"; do
  case "\$a" in -pthread) ;; *) args="\$args \"\$a\"" ;; esac
done
eval exec "$REAL_NASM" \$args
EOF
chmod +x "$WRAPPER/nasm"
export PATH="$WRAPPER:$PATH"

cd "$COREDIR"
export BORING_BSSL_RUST_CPPLIB="static=stdc++"
export RUSTFLAGS="-L native=/usr/lib/gcc/x86_64-w64-mingw32/14-win32 -L native=/usr/x86_64-w64-mingw32/lib"
cargo build --release -p yalda-desktop --target x86_64-pc-windows-gnu

mkdir -p "$ROOT/out"
cp "target/x86_64-pc-windows-gnu/release/yalda-vpn-desktop.exe" "$ROOT/out/YaldaVPN-${VERSION}-desktop-windows-x86_64.exe"
echo "Built out/YaldaVPN-${VERSION}-desktop-windows-x86_64.exe"