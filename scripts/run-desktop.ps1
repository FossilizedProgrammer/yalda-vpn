# Run the Yalda desktop app (local proxy only). Builds it first when it is missing.
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$Bin = Join-Path $Root "core\concord\target\release\yalda-vpn-desktop.exe"

if (-not (Test-Path $Bin)) {
  & (Join-Path $PSScriptRoot "build-desktop.ps1")
}

& $Bin @args
