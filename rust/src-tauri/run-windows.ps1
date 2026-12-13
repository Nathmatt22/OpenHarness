# Build and start the Rust desktop shell on Windows.
#
# Needs before the first run:
#   - Rust (MSVC toolchain): https://rustup.rs
#   - Visual Studio Build Tools, workload "Desktop development with C++"
#     (provides link.exe); WebView2 is already installed on Windows 10/11.
#   - NASM, needed by the TLS crate: winget install --id NASM.NASM
#   - Node 20+ (the interface): https://nodejs.org
#
# Usage: right-click > "Run with PowerShell", or in a terminal:
#   powershell -ExecutionPolicy Bypass -File .\run-windows.ps1

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

function Need($name, $hint) {
    if (-not (Get-Command $name -ErrorAction SilentlyContinue)) {
        Write-Host "Manque : $name. $hint" -ForegroundColor Red
        exit 1
    }
}

Need cargo 'Installe Rust depuis https://rustup.rs'
Need nasm  'winget install --id NASM.NASM, puis rouvre le terminal'
Need npm   'Installe Node 20 depuis https://nodejs.org'

$ui = Join-Path $PSScriptRoot '..\..\ui'
Write-Host '1/2 Front (ui) : installation et build...' -ForegroundColor Cyan
npm --prefix $ui install
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
npm --prefix $ui run build
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host '2/2 Coquille Rust : compilation et lancement...' -ForegroundColor Cyan
cargo run
