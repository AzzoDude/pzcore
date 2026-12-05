#Requires -Version 5.1
<#
.SYNOPSIS
    Installs the PzCore Java agent into Project Zomboid.

.DESCRIPTION
    Copies pzcore-agent.jar to a stable per-user location and adds
    -javaagent to ProjectZomboid64.json. With -WaitForExit the patch happens
    only after Project Zomboid has closed, so the in-game Lua prompt can hand
    off the setup and the game restarts cleanly.

.PARAMETER GameDir
    Project Zomboid install directory. Auto-detected for Steam libraries.

.PARAMETER AgentJar
    Path to pzcore-agent.jar. Defaults to the copy next to this script.

.PARAMETER WaitForExit
    Wait until Project Zomboid has exited before copying/patching.

.PARAMETER Relaunch
    Start the game again through Steam after the setup finishes.

.PARAMETER Elevated
    Internal: set when this script re-launched itself with administrator rights.

.PARAMETER NoJvmTuning
    Skip the PzCore JVM tuning (-Xmx6g, CDS archive, extra compiler threads).
#>
[CmdletBinding()]
param(
    [string]$GameDir,
    [string]$AgentJar,
    [switch]$WaitForExit,
    [switch]$Relaunch,
    [switch]$Elevated,
    [switch]$NoJvmTuning
)

$ErrorActionPreference = 'Stop'

function Write-Info([string]$Message) {
    Write-Host "[PzCore] $Message"
}

function Write-Result([bool]$Ok, [string]$Message) {
    $text = "ok=" + ($(if ($Ok) { 1 } else { 0 })) + "`r`n" +
        "time=" + [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() + "`r`n" +
        "message=" + ($Message -replace "`r?`n", " ") + "`r`n"

    $paths = @(
        (Join-Path $env:USERPROFILE 'Zomboid\PzCore'),
        (Join-Path $env:USERPROFILE 'Zomboid\mod_storage\PzCore')
    )
    foreach ($path in $paths) {
        try {
            New-Item -ItemType Directory -Force -Path $path | Out-Null
            [System.IO.File]::WriteAllText(
                (Join-Path $path 'setup-result.txt'),
                $text,
                (New-Object System.Text.UTF8Encoding($false))
            )
        } catch {
            # Diagnostics only.
        }
    }
}

function Find-GameDir {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($GameDir) { $candidates.Add($GameDir) }
    $candidates.Add('C:\Program Files (x86)\Steam\steamapps\common\ProjectZomboid')

    $steam = $null
    try {
        $steam = (Get-ItemProperty -Path 'HKCU:\Software\Valve\Steam' -Name SteamPath -ErrorAction Stop).SteamPath
    } catch { }
    if (-not $steam) {
        try {
            $steam = (Get-ItemProperty -Path 'HKLM:\SOFTWARE\WOW6432Node\Valve\Steam' -Name InstallPath -ErrorAction Stop).InstallPath
        } catch { }
    }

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

function Insert-VmArg([string]$Json, [string]$Argument) {
    $vm = $Json.IndexOf('"vmArgs"')
    if ($vm -lt 0) { throw 'vmArgs array not found in ProjectZomboid64.json' }
    $open = $Json.IndexOf('[', $vm)
    if ($open -lt 0) { throw 'vmArgs array not found in ProjectZomboid64.json' }
    return $Json.Insert($open + 1, "`r`n    `"$Argument`",")
}

$game = Find-GameDir
if (-not $game) {
    Write-Result $false 'Project Zomboid not found'
    throw "Project Zomboid not found. Pass -GameDir 'C:\path\to\ProjectZomboid'."
}

if (-not $AgentJar) {
    $candidates = @(
        (Join-Path $PSScriptRoot 'pzcore-agent.jar'),
        (Join-Path $PSScriptRoot '..\Java\pzcore-agent.jar')
    )
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) {
            $AgentJar = (Resolve-Path -LiteralPath $candidate).Path
            break
        }
    }
}
if (-not $AgentJar -or -not (Test-Path -LiteralPath $AgentJar)) {
    Write-Result $false 'pzcore-agent.jar not found'
    throw 'pzcore-agent.jar not found. Pass -AgentJar <path>.'
}
$AgentJar = (Resolve-Path -LiteralPath $AgentJar).Path

$jsonPath = Join-Path $game 'ProjectZomboid64.json'

# The game often lives under Program Files. Elevate only when needed.
if (-not $Elevated -and -not (Test-Writable $jsonPath)) {
    Write-Info 'requesting administrator rights...'
    $argLine = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" " +
        "-GameDir `"$game`" -AgentJar `"$AgentJar`" -Elevated"
    if ($WaitForExit) { $argLine += ' -WaitForExit' }
    if ($Relaunch) { $argLine += ' -Relaunch' }
    if ($NoJvmTuning) { $argLine += ' -NoJvmTuning' }

    try {
        Start-Process powershell -Verb RunAs -ArgumentList $argLine | Out-Null
        exit 0
    } catch {
        Write-Result $false 'administrator rights were declined'
        throw
    }
}

try {
    if ($WaitForExit) {
        Write-Info 'waiting for Project Zomboid to close...'
        $deadline = (Get-Date).AddHours(12)
        while (
            (Get-Process -Name ProjectZomboid64 -ErrorAction SilentlyContinue) -and
            (Get-Date) -lt $deadline
        ) {
            Start-Sleep -Seconds 2
        }
        if (Get-Process -Name ProjectZomboid64 -ErrorAction SilentlyContinue) {
            throw 'timed out waiting for Project Zomboid to close'
        }
    }

    $installDir = Join-Path $env:USERPROFILE 'Zomboid\PzCore'
    $installedJar = Join-Path $installDir 'pzcore-agent.jar'
    New-Item -ItemType Directory -Force -Path $installDir | Out-Null
    Copy-Item -LiteralPath $AgentJar -Destination $installedJar -Force
    Write-Info "agent copied to $installedJar"

    $backupPath = $jsonPath + '.pzcore-backup'
    $text = [System.IO.File]::ReadAllText($jsonPath)
    if (-not (Test-Path -LiteralPath $backupPath)) {
        Copy-Item -LiteralPath $jsonPath -Destination $backupPath -Force
        Write-Info "backup written to $backupPath"
    }

    # Remove any previous PzCore agent line so re-running is idempotent.
    $lines = $text -split "`r?`n"
    $lines = @($lines | Where-Object { $_ -notmatch '-javaagent:[^"]*pzcore-agent\.jar' })
    $text = $lines -join "`r`n"

    $javaAgentPath = $installedJar.Replace('\', '/')
    $javaAgentArg = '-javaagent:' + $javaAgentPath
    if ($text.IndexOf($javaAgentArg) -lt 0) {
        $text = Insert-VmArg $text $javaAgentArg
    }
    if ($text -notmatch 'enable-native-access=ALL-UNNAMED') {
        $text = Insert-VmArg $text '--enable-native-access=ALL-UNNAMED'
    }

    # Keep the game's original JVM args. Only the agent and the FFM access
    # flag are required; heap and compiler tuning are left to the player.
    try {
        $null = $text | ConvertFrom-Json
    } catch {
        Copy-Item -LiteralPath $backupPath -Destination $jsonPath -Force
        throw "edited ProjectZomboid64.json is invalid; backup restored. $($_.Exception.Message)"
    }

    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($jsonPath, $text, $utf8)

    Write-Result $true "installed $installedJar"
    Write-Info "patched $jsonPath"

    if ($Relaunch) {
        Start-Sleep -Seconds 2
        Write-Info 'restarting Project Zomboid...'
        Start-Process 'steam://rungameid/108600'
    }
} catch {
    Write-Result $false $_.Exception.Message
    Write-Info ('setup failed: ' + $_.Exception.Message)
    throw
}
