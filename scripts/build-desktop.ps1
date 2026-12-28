# Build the standalone Yalda desktop app for Windows (one .exe with the core inside).
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$Version = (Get-Content (Join-Path $Root "version.txt") -Raw).Trim()
$CoreDir = Join-Path $Root "core\concord"

Push-Location $CoreDir
try {
  cargo build --release -p yalda-desktop
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
  Pop-Location
}

$arch = if ($env:PROCESSOR_ARCHITECTURE -eq "ARM64") { "aarch64" } else { "x86_64" }
$outDir = Join-Path $Root "out"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$name = "YaldaVPN-$Version-desktop-windows-$arch.exe"
$source = Join-Path $CoreDir "target\release\yalda-vpn-desktop.exe"
Copy-Item -Force $source (Join-Path $outDir $name)
Write-Host "Built out\$name"
