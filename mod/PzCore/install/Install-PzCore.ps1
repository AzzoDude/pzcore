#Requires -Version 5.1
<#
.SYNOPSIS
    Installs the PzCore Java agent into Project Zomboid.

.DESCRIPTION
    Copies pzcore-agent.jar and PzCore-Guard.ps1 to a stable per-user
    location, creates Zomboid/PzCore/config.ini, adds a hidden Startup entry,
    and applies the launcher change for the current mod state.

    The guard keeps ProjectZomboid64.json in sync with the in-game mod
    toggle: enabling PzCore adds the agent arguments, disabling it restores
    the game's original launcher settings. RAM is configured in config.ini.

    With -WaitForExit the setup happens only after Project Zomboid has
    closed, so the in-game Lua prompt can hand off the setup and the game
    restarts cleanly.

.PARAMETER GameDir
    Project Zomboid install directory. Auto-detected for Steam libraries.

.PARAMETER AgentJar
    Path to pzcore-agent.jar. Defaults to the copy next to this script.

.PARAMETER WaitForExit
    Wait until Project Zomboid has exited before copying/patching.

.PARAMETER Relaunch
    Start the game again through Steam after the setup finishes.

.PARAMETER Elevated
    Internal: set when this script re-launched itself with administrator
    rights.

.PARAMETER NoJvmTuning
    Accepted for compatibility. Heap settings now live in config.ini.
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

$TaskName = 'PzCore Guard'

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

function New-ConfigFile([string]$Path) {
    if (Test-Path -LiteralPath $Path) {
        return
    }
    $text = @(
        '# PzCore settings. Applied only while the mod is enabled.',
        '#',
        '# ram: maximum Java heap, e.g. 8g or 8192m.',
        '#      Leave empty to keep the game default -Xmx value.',
        'ram=',
        '#',
        '# xms: initial Java heap, e.g. 4g. Empty = JVM default.',
        'xms='
    ) -join "`r`n"
    [System.IO.File]::WriteAllText(
        $Path,
        $text + "`r`n",
        (New-Object System.Text.UTF8Encoding($false))
    )
}

function Install-GuardAutostart([string]$GuardScript) {
    $startup = Join-Path $env:APPDATA (
        'Microsoft\Windows\Start Menu\Programs\Startup'
    )
    New-Item -ItemType Directory -Force -Path $startup | Out-Null
    $vbs = Join-Path $startup 'PzCore Guard.vbs'
    $quoted = $GuardScript.Replace('"', '""')
    $runner = 'shell.Run "powershell.exe -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File ""' + $quoted + '""", 0, False'
    $text = @(
        "' PzCore Guard - keeps ProjectZomboid64.json in sync with the mod toggle.",
        'Set shell = CreateObject("WScript.Shell")',
        $runner
    ) -join "`r`n"
    # UTF-16LE with BOM: WSH handles non-ASCII user paths reliably.
    [System.IO.File]::WriteAllText(
        $vbs,
        $text + "`r`n",
        (New-Object System.Text.UnicodeEncoding($false, $true))
    )
    Write-Info "startup entry written to $vbs"

    # Remove a scheduled task left by an older build when possible.
    try {
        $existing = Get-ScheduledTask -TaskName $TaskName -ErrorAction Stop
        if ($existing) {
            Stop-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
            Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
        }
    } catch {
        # Not elevated: the task (if any) is harmless.
    }

    Start-Process 'wscript.exe' -ArgumentList ('"' + $vbs + '"') `
        -WindowStyle Hidden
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

$guardSource = Join-Path $PSScriptRoot 'PzCore-Guard.ps1'
if (-not (Test-Path -LiteralPath $guardSource)) {
    Write-Result $false 'PzCore-Guard.ps1 not found'
    throw "PzCore-Guard.ps1 not found next to this script: $guardSource"
}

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
    $installedGuard = Join-Path $installDir 'PzCore-Guard.ps1'
    $configPath = Join-Path $installDir 'config.ini'
    New-Item -ItemType Directory -Force -Path $installDir | Out-Null

    Copy-Item -LiteralPath $AgentJar -Destination $installedJar -Force
    Copy-Item -LiteralPath $guardSource -Destination $installedGuard -Force
    New-ConfigFile $configPath
    Write-Info "agent copied to $installedJar"

    $backupPath = $jsonPath + '.pzcore-backup'
    if (-not (Test-Path -LiteralPath $backupPath)) {
        Copy-Item -LiteralPath $jsonPath -Destination $backupPath -Force
        Write-Info "backup written to $backupPath"
    }

    Install-GuardAutostart $installedGuard
    Write-Info 'startup guard registered'

    & powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass `
        -File $installedGuard -Apply
    if ($LASTEXITCODE -ne 0) {
        throw "guard -Apply failed with exit code $LASTEXITCODE"
    }
    Write-Info "launcher synced with the current mod state"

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
