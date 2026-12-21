#!/usr/bin/env bash
# Download one of Yalda's default profiles and run it with the Concord core.
# Requires the `concord` executable in PATH (https://github.com/concord-net/concord/releases).
set -euo pipefail

URLS=(
  "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml"
  "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml"
  "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml"
  "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml"
  "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml"
)

HOME_DIR="${HOME}/.config/yalda"
mkdir -p "$HOME_DIR"
PROFILE="$HOME_DIR/config.yaml"

if ! command -v concord >/dev/null 2>&1; then
  echo "concord not found in PATH. Install it from https://github.com/concord-net/concord/releases"
  exit 1
fi

for url in "${URLS[@]}"; do
  echo "Trying $url"
  if curl -fsSL --max-time 30 "$url" -o "$PROFILE.tmp" && [ -s "$PROFILE.tmp" ]; then
    mv "$PROFILE.tmp" "$PROFILE"
    echo "Profile saved to $PROFILE"
    break
  fi
  rm -f "$PROFILE.tmp"
done

if [ ! -s "$PROFILE" ]; then
  echo "Could not download any profile."
  exit 1
fi

echo "Starting concord (TUN needs root on Linux)."
exec concord run -c "$PROFILE" -d "$HOME_DIR"