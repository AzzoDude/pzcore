#Requires -Version 5.1
<#
.SYNOPSIS
    Removes the PzCore Java agent from Project Zomboid.

.PARAMETER GameDir
    Project Zomboid install directory. Auto-detected for Steam libraries.

.PARAMETER RemoveAgent
    Also delete %USERPROFILE%\Zomboid\PzCore and the mod status/result files.
#>
[CmdletBinding()]
param(
    [string]$GameDir,
    [switch]$RemoveAgent
)

$ErrorActionPreference = 'Stop'

function Write-Info([string]$Message) {
    Write-Host "[PzCore] $Message"
}

function Find-GameDir {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($GameDir) { $candidates.Add($GameDir) }
    $candidates.Add('C:\Program Files (x86)\Steam\steamapps\common\ProjectZomboid')

    $steam = $null
    try {
        $steam = (Get-ItemProperty -Path 'HKCU:\Software\Valve\Steam' -Name SteamPath -ErrorAction Stop).SteamPath
    } catch { }
    if ($steam) {
        $candidates.Add((Join-Path $steam 'steamapps\common\ProjectZomboid'))
        $vdf = Join-Path $steam 'steamapps\libraryfolders.vdf'
        if (Test-Path -LiteralPath $vdf) {
            $raw = Get-Content -Raw -LiteralPath $vdf
            foreach ($match in [regex]::Matches($raw, '"path"\s+"([^"]+)"')) {
                $library = $match.Groups[1].Value.Replace('\\', '\')
                $candidates.Add((Join-Path $library 'steamapps\common\ProjectZomboid'))
            }
        }
    }

    foreach ($candidate in $candidates) {
        if (-not $candidate) { continue }
        if (Test-Path -LiteralPath (Join-Path $candidate 'ProjectZomboid64.json')) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    return $null
}

$game = Find-GameDir
if (-not $game) {
    throw "Project Zomboid not found. Pass -GameDir 'C:\path\to\ProjectZomboid'."
}

$jsonPath = Join-Path $game 'ProjectZomboid64.json'
$text = [System.IO.File]::ReadAllText($jsonPath)
$lines = $text -split "`r?`n"
$lines = @($lines | Where-Object {
    $_ -notmatch '-javaagent:[^"]*pzcore-agent\.jar' -and
    $_ -notmatch '-XX:SharedArchiveFile=[^"]*pzcore\.jsa' -and
    $_ -notmatch '-XX:\+AutoCreateSharedArchive'
})
$text = $lines -join "`r`n"

try {
    $null = $text | ConvertFrom-Json
} catch {
    throw "edited ProjectZomboid64.json is invalid; nothing written. $($_.Exception.Message)"
}

$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($jsonPath, $text, $utf8)
Write-Info "removed -javaagent from $jsonPath"

$markerDirs = @(
    (Join-Path $env:USERPROFILE 'Zomboid\PzCore'),
    (Join-Path $env:USERPROFILE 'Zomboid\mod_storage\PzCore')
)
foreach ($dir in $markerDirs) {
    foreach ($name in @('agent-state.txt', 'agent-state.tmp', 'setup-result.txt', 'pzcore.jsa')) {
        $file = Join-Path $dir $name
        if (Test-Path -LiteralPath $file) {
            Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
        }
    }
}

if ($RemoveAgent) {
    $installDir = Join-Path $env:USERPROFILE 'Zomboid\PzCore'
    if (Test-Path -LiteralPath $installDir) {
        Remove-Item -LiteralPath $installDir -Recurse -Force -ErrorAction SilentlyContinue
        Write-Info "deleted $installDir"
    }
}
