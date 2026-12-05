#Requires -Version 5.1
<#
.SYNOPSIS
    Builds the PzCore native backend for each x86-64 CPU variant.

.DESCRIPTION
    Produces separate DLLs with different -C target-cpu levels and copies them
    into java/native/ so the agent jar bundles all of them:

        windows-x86_64        baseline x86-64 (SSE2)
        windows-x86_64-v2     x86-64-v2 (SSE4.2/POPCNT/AVX)
        windows-x86_64-v3     x86-64-v3 (AVX2/FMA/BMI2)
        windows-x86_64-v4     x86-64-v4 (AVX-512F)

    NativeLoader picks the highest variant the CPU reports and falls back to
    the next lower one when a DLL is missing.

.PARAMETER RepoRoot
    Repository root. Defaults to the parent of this script.

.PARAMETER Variants
    Variants to build. Default: baseline, v2, v3, v4.
#>
[CmdletBinding()]
param(
    [string]$RepoRoot,
    [string[]]$Variants = @('baseline', 'v2', 'v3', 'v4')
)

$ErrorActionPreference = 'Stop'

if (-not $RepoRoot) {
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
    $RepoRoot = (Resolve-Path -LiteralPath (Join-Path $scriptDir '..')).Path
}

if ($env:OS -ne 'Windows_NT') {
    throw 'build-native.ps1 currently targets Windows x86_64.'
}

$cpu = @{
    'baseline' = 'x86-64'
    'v2'       = 'x86-64-v2'
    'v3'       = 'x86-64-v3'
    'v4'       = 'x86-64-v4'
}
$dir = @{
    'baseline' = 'windows-x86_64'
    'v2'       = 'windows-x86_64-v2'
    'v3'       = 'windows-x86_64-v3'
    'v4'       = 'windows-x86_64-v4'
}

$oldRustFlags = $env:RUSTFLAGS
$oldTargetDir = $env:CARGO_TARGET_DIR

try {
    foreach ($variant in $Variants) {
        if (-not $cpu.ContainsKey($variant)) {
            throw "unknown variant '$variant' (expected baseline, v2, v3, v4)"
        }

        $targetDir = Join-Path $RepoRoot "target\native\$variant"
        $env:RUSTFLAGS = "-C target-cpu=$($cpu[$variant])"
        $env:CARGO_TARGET_DIR = $targetDir

        Write-Host "[PzCore] cargo build --release ($variant, $($cpu[$variant]))"
        & cargo build --release --manifest-path (Join-Path $RepoRoot 'Cargo.toml')
        if ($LASTEXITCODE -ne 0) {
            throw "cargo build failed for $variant"
        }

        $source = Join-Path $targetDir 'release\pzcore.dll'
        if (-not (Test-Path -LiteralPath $source)) {
            throw "missing $source"
        }

        $destinationDir = Join-Path $RepoRoot "java\native\$($dir[$variant])"
        New-Item -ItemType Directory -Force -Path $destinationDir | Out-Null
        $destination = Join-Path $destinationDir 'pzcore.dll'
        Copy-Item -LiteralPath $source -Destination $destination -Force

        $size = (Get-Item -LiteralPath $destination).Length
        Write-Host "[PzCore] $variant -> $destination ($size bytes)"
    }
} finally {
    $env:RUSTFLAGS = $oldRustFlags
    $env:CARGO_TARGET_DIR = $oldTargetDir
}

Write-Host '[PzCore] native variants staged; rebuild the agent jar so they are bundled.'
