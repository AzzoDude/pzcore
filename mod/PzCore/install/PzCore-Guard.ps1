#Requires -Version 5.1
<#
.SYNOPSIS
    Keeps ProjectZomboid64.json in sync with the PzCore mod toggle.

.DESCRIPTION
    Runs hidden at logon (and once during setup). It watches
    Zomboid/mods/default.txt:

      * PzCore enabled  -> adds -javaagent and --enable-native-access, and
                           applies the optional heap settings from
                           Zomboid/PzCore/config.ini.
      * PzCore disabled -> removes exactly what it added and restores the
                           game's original -Xmx/-Xms values.

    The launcher file is only rewritten when its contents actually change.
    The game's default vmArgs are otherwise left alone; RAM is configured in
    config.ini instead of editing ProjectZomboid64.json by hand.

.PARAMETER Apply
    Run one sync pass and exit.

.PARAMETER Disable
    Treat the mod as disabled, restore the launcher, and exit.

.PARAMETER Stop
    Ask the running guard loop to stop after its current pass.
#>
[CmdletBinding()]
param(
    [switch]$Apply,
    [switch]$Disable,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'

$HomeDir = $env:USERPROFILE
$ZomboidDir = Join-Path $HomeDir 'Zomboid'
$StateDir = Join-Path $ZomboidDir 'PzCore'
$ConfigPath = Join-Path $StateDir 'config.ini'
$StatePath = Join-Path $StateDir 'guard-state.txt'
$LogPath = Join-Path $StateDir 'guard.log'
$StopFlag = Join-Path $StateDir 'guard.stop'
$ModsList = Join-Path $ZomboidDir 'mods\default.txt'
$AgentJar = Join-Path $StateDir 'pzcore-agent.jar'
$NativeArg = '--enable-native-access=ALL-UNNAMED'
$TaskName = 'PzCore Guard'

$script:CachedGameDir = $null

function Write-Text([string]$Path, [string]$Text) {
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Text, $utf8)
}

function Write-Log([string]$Message) {
    try {
        New-Item -ItemType Directory -Force -Path $StateDir | Out-Null
        $line = '[' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + '] ' + $Message
        [System.IO.File]::AppendAllText($LogPath, $line + "`r`n")
    } catch {
        # Diagnostics only.
    }
}

function Read-Config {
    $cfg = @{ ram = ''; xms = '' }
    if (-not (Test-Path -LiteralPath $ConfigPath)) {
        return $cfg
    }
    try {
        foreach ($line in [System.IO.File]::ReadAllLines($ConfigPath)) {
            $trim = $line.Trim()
            if ($trim.Length -eq 0) { continue }
            if ($trim.StartsWith('#') -or $trim.StartsWith(';')) { continue }
            $split = $trim.IndexOf('=')
            if ($split -le 0) { continue }
            $key = $trim.Substring(0, $split).Trim().ToLowerInvariant()
            $value = $trim.Substring($split + 1).Trim()
            if ($cfg.ContainsKey($key)) {
                $cfg[$key] = $value
            }
        }
    } catch {
        Write-Log ('config read failed: ' + $_.Exception.Message)
    }
    return $cfg
}

function ConvertTo-HeapArg([string]$Name, [string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return $null
    }
    $value = $Value.Trim().ToLowerInvariant()
    if ($value -match '^[0-9]+$') {
        $value = $value + 'm'
    }
    if ($value -notmatch '^[0-9]+[kmg]$') {
        Write-Log ('ignored invalid heap value for ' + $Name + ': ' + $Value)
        return $null
    }
    return '-' + $Name + $value
}

function Read-GuardState {
    $state = @{
        addedNativeAccess = '0'
        originalXmx = ''
        addedXmx = ''
        originalXms = ''
        addedXms = ''
    }
    if (-not (Test-Path -LiteralPath $StatePath)) {
        return $state
    }
    foreach ($line in [System.IO.File]::ReadAllLines($StatePath)) {
        $split = $line.IndexOf('=')
        if ($split -le 0) { continue }
        $key = $line.Substring(0, $split).Trim()
        $value = $line.Substring($split + 1).Trim()
        if ($state.ContainsKey($key)) {
            $state[$key] = $value
        }
    }
    return $state
}

function Format-GuardState($State) {
    $keys = @(
        'addedNativeAccess', 'originalXmx', 'addedXmx',
        'originalXms', 'addedXms'
    )
    $parts = foreach ($key in $keys) { $key + '=' + $State[$key] }
    return ($parts -join "`r`n") + "`r`n"
}

function Find-GameDir {
    if ($script:CachedGameDir) {
        $cached = Join-Path $script:CachedGameDir 'ProjectZomboid64.json'
        if (Test-Path -LiteralPath $cached) {
            return $script:CachedGameDir
        }
        $script:CachedGameDir = $null
    }

    $candidates = New-Object System.Collections.Generic.List[string]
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
            $script:CachedGameDir = (Resolve-Path -LiteralPath $candidate).Path
            return $script:CachedGameDir
        }
    }
    return $null
}

function Test-ModEnabled {
    if (-not (Test-Path -LiteralPath $ModsList)) {
        return $false
    }
    try {
        $text = [System.IO.File]::ReadAllText($ModsList)
    } catch {
        Write-Log ('mod list read failed: ' + $_.Exception.Message)
        return $false
    }
    return [regex]::IsMatch(
        $text, '(?i)(^|[^A-Za-z0-9_])PzCore([^A-Za-z0-9_]|$)'
    )
}

function Get-VmArgsBounds([string]$Text) {
    $vm = $Text.IndexOf('"vmArgs"')
    if ($vm -lt 0) { return $null }
    $open = $Text.IndexOf('[', $vm)
    if ($open -lt 0) { return $null }
    $close = $Text.IndexOf(']', $open)
    if ($close -lt 0) { return $null }
    return @{ Open = $open; Close = $close }
}

function Invoke-Sync([bool]$ForceDisabled) {
    $game = Find-GameDir
    if (-not $game) {
        Write-Log 'game directory not found; waiting'
        return
    }

    $jsonPath = Join-Path $game 'ProjectZomboid64.json'
    try {
        $text = [System.IO.File]::ReadAllText($jsonPath)
    } catch {
        Write-Log ('launcher read failed: ' + $_.Exception.Message)
        return
    }

    $enabled = -not $ForceDisabled
    if ($enabled) {
        $enabled = Test-ModEnabled
    }

    $previousState = Format-GuardState (Read-GuardState)
    $state = Read-GuardState
    $cfg = Read-Config

    $bounds = Get-VmArgsBounds $text
    if (-not $bounds) {
        Write-Log 'vmArgs array not found in ProjectZomboid64.json'
        return
    }

    $newline = "`n"
    if ($text.Contains("`r`n")) { $newline = "`r`n" }

    $body = $text.Substring(
        $bounds.Open + 1, $bounds.Close - $bounds.Open - 1
    )
    $lines = @($body -split "`r?`n")

    $indent = "`t`t"
    foreach ($line in $lines) {
        if ($line.Trim().Length -gt 0) {
            $indent = $line.Substring(0, $line.Length - $line.TrimStart().Length)
            break
        }
    }

    $out = New-Object System.Collections.Generic.List[string]
    $toAdd = New-Object System.Collections.Generic.List[string]

    $desiredXmx = ConvertTo-HeapArg 'Xmx' $cfg.ram
    $desiredXms = ConvertTo-HeapArg 'Xms' $cfg.xms
    $sawNative = $false
    $sawXmx = $false
    $sawXms = $false

    foreach ($line in $lines) {
        $trim = $line.Trim()
        if ($trim.Length -eq 0) {
            $out.Add($line)
            continue
        }
        $arg = $trim.TrimEnd(',').Trim('"')

        # The agent line is always managed (re-added below when enabled).
        if ($arg -like '-javaagent:*pzcore-agent.jar') {
            continue
        }

        if ($arg -eq $NativeArg) {
            if (-not $enabled -and $state.addedNativeAccess -eq '1') {
                continue
            }
            $sawNative = $true
            $out.Add($line)
            continue
        }

        if ($arg -match '^-Xmx[0-9]') {
            $sawXmx = $true
            if ($enabled -and $desiredXmx) {
                if ($state.originalXmx -eq '' -and $state.addedXmx -eq '') {
                    $state.originalXmx = $arg
                }
                $out.Add($indent + '"' + $desiredXmx + '",')
                continue
            }
            if ((-not $enabled) -or (-not $desiredXmx)) {
                if ($state.originalXmx -ne '') {
                    $out.Add($indent + '"' + $state.originalXmx + '",')
                    $state.originalXmx = ''
                    continue
                }
                if ($state.addedXmx -ne '' -and $arg -eq $state.addedXmx) {
                    $state.addedXmx = ''
                    continue
                }
            }
            $out.Add($line)
            continue
        }

        if ($arg -match '^-Xms[0-9]') {
            $sawXms = $true
            if ($enabled -and $desiredXms) {
                if ($state.originalXms -eq '' -and $state.addedXms -eq '') {
                    $state.originalXms = $arg
                }
                $out.Add($indent + '"' + $desiredXms + '",')
                continue
            }
            if ((-not $enabled) -or (-not $desiredXms)) {
                if ($state.originalXms -ne '') {
                    $out.Add($indent + '"' + $state.originalXms + '",')
                    $state.originalXms = ''
                    continue
                }
                if ($state.addedXms -ne '' -and $arg -eq $state.addedXms) {
                    $state.addedXms = ''
                    continue
                }
            }
            $out.Add($line)
            continue
        }

        $out.Add($line)
    }

    if ($enabled -and $desiredXmx -and -not $sawXmx) {
        $toAdd.Add($desiredXmx)
        $state.addedXmx = $desiredXmx
    }
    if ($enabled -and $desiredXms -and -not $sawXms) {
        $toAdd.Add($desiredXms)
        $state.addedXms = $desiredXms
    }

    if ($enabled) {
        if (-not $sawNative) {
            $toAdd.Add($NativeArg)
            $state.addedNativeAccess = '1'
        }
        if (Test-Path -LiteralPath $AgentJar) {
            $toAdd.Add('-javaagent:' + $AgentJar.Replace('\', '/'))
        } else {
            Write-Log ('agent jar missing, not enabling: ' + $AgentJar)
        }
    } else {
        $state.addedNativeAccess = '0'
    }

    if ($toAdd.Count -gt 0) {
        $last = $out.Count - 1
        while ($last -ge 0 -and $out[$last].Trim().Length -eq 0) {
            $last--
        }
        if ($last -ge 0 -and -not $out[$last].TrimEnd().EndsWith(',')) {
            $out[$last] = $out[$last].TrimEnd() + ','
        }
        foreach ($arg in $toAdd) {
            $out.Insert($last + 1, $indent + '"' + $arg + '",')
            $last++
        }
    }

    $newBody = $out -join $newline
    $newText = $text.Substring(0, $bounds.Open + 1) + $newBody +
        $text.Substring($bounds.Close)
    $newText = [regex]::Replace($newText, ',(\s*\])', '$1')

    try {
        $null = $newText | ConvertFrom-Json
    } catch {
        Write-Log (
            'launcher edit is invalid, not written: ' +
            $_.Exception.Message
        )
        return
    }

    if ($newText -ne $text) {
        $backup = $jsonPath + '.pzcore-backup'
        if (-not (Test-Path -LiteralPath $backup)) {
            Copy-Item -LiteralPath $jsonPath -Destination $backup -Force
        }
        Write-Text $jsonPath $newText
        Write-Log (
            'launcher updated enabled=' + $enabled +
            ' ram=' + $cfg.ram + ' xms=' + $cfg.xms
        )
    }

    $newState = Format-GuardState $state
    if ($newState -ne $previousState) {
        Write-Text $StatePath $newState
    }
}

function Invoke-WithLock([scriptblock]$Action) {
    $mutex = New-Object System.Threading.Mutex($false, 'Local\PzCoreGuard')
    $acquired = $false
    try {
        $acquired = $mutex.WaitOne(10000)
        if ($acquired) {
            & $Action
        } else {
            Write-Log 'timed out waiting for another guard pass'
        }
    } finally {
        if ($acquired) { [void]$mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}

New-Item -ItemType Directory -Force -Path $StateDir | Out-Null

if ($Stop) {
    Set-Content -LiteralPath $StopFlag -Value 'stop' -Encoding ASCII
    return
}

if ($Apply -or $Disable) {
    Invoke-WithLock { Invoke-Sync ([bool]$Disable) }
    return
}

# Only one logon loop may run per session.
$loopMutex = New-Object System.Threading.Mutex($false, 'Local\PzCoreGuardLoop')
if (-not $loopMutex.WaitOne(0)) {
    return
}

# Long-running logon guard.
try {
    if ((Get-Item -LiteralPath $LogPath -ErrorAction SilentlyContinue).Length -gt 262144) {
        $tail = Get-Content -LiteralPath $LogPath -Tail 300
        Set-Content -LiteralPath $LogPath -Value $tail -Encoding UTF8
    }
} catch { }

Remove-Item -LiteralPath $StopFlag -Force -ErrorAction SilentlyContinue
Write-Log 'guard started'

try {
    while ($true) {
        if (Test-Path -LiteralPath $StopFlag) {
            break
        }
        Invoke-WithLock { Invoke-Sync $false }
        Start-Sleep -Seconds 2
    }
} finally {
    Remove-Item -LiteralPath $StopFlag -Force -ErrorAction SilentlyContinue
    Write-Log 'guard stopped'
    [void]$loopMutex.ReleaseMutex()
    $loopMutex.Dispose()
}
