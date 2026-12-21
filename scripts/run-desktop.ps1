# Download one of Yalda's default profiles and run it with the Concord core.
# Requires concord.exe in PATH (https://github.com/concord-net/concord/releases).
$ErrorActionPreference = "Stop"

$urls = @(
  "https://raw.githubusercontent.com/zhuhaiuk/free-nodes/main/clash_config.yaml",
  "https://raw.githubusercontent.com/lemonnova/free-clash-nodes/main/clash.yaml",
  "https://raw.githubusercontent.com/passionsu-su/free-nodes/main/clash/cn.yaml",
  "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/clash.yaml",
  "https://raw.githubusercontent.com/Komeiji6/Clash-config/main/cmfa-merged-config.yaml"
)

$homeDir = Join-Path $env:USERPROFILE ".config\yalda"
New-Item -ItemType Directory -Force -Path $homeDir | Out-Null
$profile = Join-Path $homeDir "config.yaml"

if (-not (Get-Command concord -ErrorAction SilentlyContinue)) {
  Write-Host "concord not found in PATH. Install it from https://github.com/concord-net/concord/releases"
  exit 1
}

$ok = $false
foreach ($url in $urls) {
  Write-Host "Trying $url"
  try {
    Invoke-WebRequest -Uri $url -OutFile "$profile.tmp" -TimeoutSec 30 | Out-Null
    if ((Test-Path "$profile.tmp") -and (Get-Item "$profile.tmp").Length -gt 0) {
      Move-Item -Force "$profile.tmp" $profile
      $ok = $true
      break
    }
  } catch {
    Remove-Item -Force "$profile.tmp" -ErrorAction SilentlyContinue
  }
}

if (-not $ok) {
  Write-Host "Could not download any profile."
  exit 1
}

Write-Host "Starting concord (TUN needs Administrator on Windows)."
& concord run -c $profile -d $homeDir