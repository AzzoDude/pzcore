#Requires -Version 5.1
<#
.SYNOPSIS
    Removes the PzCore Java agent from Project Zomboid.

.DESCRIPTION
    Stops the logon guard, restores the original ProjectZomboid64.json
    settings (agent, native access and heap), and removes the PzCore status
    files. The mod's active state is left untouched.

.PARAMETER GameDir
    Project Zomboid install directory. Auto-detected for Steam libraries.

.PARAMETER RemoveAgent
    Also delete %USERPROFILE%\Zomboid\PzCore (agent, guard, config, logs).

.PARAMETER Elevated
    Internal: set when this script re-launched itself with administrator
    rights.
#>
[CmdletBinding()]
param(
    [string]$GameDir,
    [switch]$RemoveAgent,
    [switch]$Elevated
)

$ErrorActionPreference = 'Stop'

$TaskName = 'PzCore Guard'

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

function Test-Writable([string]$Path) {
    try {
        $stream = [System.IO.File]::Open($Path, 'Open', 'ReadWrite', 'None')
        $stream.Close()
        return $true
    } catch {
        return $false
    }
}

$game = Find-GameDir
if (-not $game) {
    throw "Project Zomboid not found. Pass -GameDir 'C:\path\to\ProjectZomboid'."
}

$jsonPath = Join-Path $game 'ProjectZomboid64.json'

if (-not $Elevated -and -not (Test-Writable $jsonPath)) {
    Write-Info 'requesting administrator rights...'
    $argLine = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" " +
        "-GameDir `"$game`" -Elevated"
    if ($RemoveAgent) { $argLine += ' -RemoveAgent' }
    Start-Process powershell -Verb RunAs -ArgumentList $argLine | Out-Null
    exit 0
}

# Stop the background guard before touching the launcher.
$guard = Join-Path $env:USERPROFILE 'Zomboid\PzCore\PzCore-Guard.ps1'
if (Test-Path -LiteralPath $guard) {
    & powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass `
        -File $guard -Stop
    # The loop checks the stop flag every two seconds.
    Start-Sleep -Seconds 3
}

$vbs = Join-Path $env:APPDATA (
    'Microsoft\Windows\Start Menu\Programs\Startup\PzCore Guard.vbs'
)
if (Test-Path -LiteralPath $vbs) {
    Remove-Item -LiteralPath $vbs -Force
    Write-Info 'startup guard removed'
}

$task = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
if ($task) {
    Stop-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
    Write-Info 'scheduled guard removed'
}

$restored = $false
if (Test-Path -LiteralPath $guard) {
    & powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass `
        -File $guard -Disable
    $restored = $LASTEXITCODE -eq 0
}

if (-not $restored) {
    # Fallback for a missing or broken guard: remove only the agent line.
    $text = [System.IO.File]::ReadAllText($jsonPath)
    $lines = $text -split "`r?`n"
    $lines = @($lines | Where-Object {
        $_ -notmatch '-javaagent:[^"]*pzcore-agent\.jar'
    })
    $text = $lines -join "`r`n"
    try {
        $null = $text | ConvertFrom-Json
    } catch {
        throw "edited ProjectZomboid64.json is invalid; nothing written. $($_.Exception.Message)"
    }
    [System.IO.File]::WriteAllText(
        $jsonPath, $text, (New-Object System.Text.UTF8Encoding($false))
    )
    Write-Info "removed -javaagent from $jsonPath"
} else {
    Write-Info "restored launcher settings in $jsonPath"
}

$markerDirs = @(
    (Join-Path $env:USERPROFILE 'Zomboid\PzCore'),
    (Join-Path $env:USERPROFILE 'Zomboid\mod_storage\PzCore')
)
foreach ($dir in $markerDirs) {
    foreach ($name in @(
        'agent-state.txt', 'agent-state.tmp', 'setup-result.txt',
        'guard-state.txt', 'guard.log', 'guard.stop'
    )) {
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
