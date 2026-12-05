#Requires -Version 5.1
<#
.SYNOPSIS
    Builds the PzCore Steam Workshop staging folder.

.DESCRIPTION
    Assembles Zomboid\Workshop\PzCore from the repo mod sources, the built
    agent jar, and the installer scripts. The in-game Workshop Submit screen
    reads this folder (Core.getMyDocumentFolder()\Workshop).

.PARAMETER RepoRoot
    Repository root. Defaults to the parent of this script.

.PARAMETER StageDir
    Destination. Defaults to %USERPROFILE%\Zomboid\Workshop\PzCore.

.PARAMETER SyncLiveMod
    Also refresh %USERPROFILE%\Zomboid\mods\PzCore so local testing uses the
    same mod.info/Lua as the Workshop item. A backup is written first.
#>
[CmdletBinding()]
param(
    [string]$RepoRoot,
    [string]$StageDir,
    [switch]$SyncLiveMod
)

$ErrorActionPreference = 'Stop'

if (-not $RepoRoot) {
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
    $RepoRoot = (Resolve-Path -LiteralPath (Join-Path $scriptDir '..')).Path
}
if (-not $StageDir) {
    $StageDir = Join-Path $env:USERPROFILE 'Zomboid\Workshop\PzCore'
}

function Write-Info([string]$Message) {
    Write-Host "[PzCore] $Message"
}

$jar = Join-Path $RepoRoot 'java\pzcore-agent\build\dist\pzcore-agent.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    throw "agent jar not found: $jar`nBuild it first: cd java; .\gradlew.bat :pzcore-agent:build :pzcore-agent:distAgent"
}

$modSource = Join-Path $RepoRoot 'mod\PzCore'
if (-not (Test-Path -LiteralPath (Join-Path $modSource 'common\mod.info'))) {
    throw "mod sources not found: $modSource"
}

$workshopSource = Join-Path $RepoRoot 'packaging\workshop'
$preview = Join-Path $workshopSource 'preview.png'
if (-not (Test-Path -LiteralPath $preview)) {
    $preview = Join-Path $RepoRoot 'assets\pzcore-icon.png'
}

if (Test-Path -LiteralPath $StageDir) {
    Remove-Item -LiteralPath $StageDir -Recurse -Force
}

$contents = Join-Path $StageDir 'Contents'
$modsDir = Join-Path $contents 'mods'
New-Item -ItemType Directory -Force -Path $modsDir | Out-Null

$stagedMod = Join-Path $modsDir 'PzCore'
New-Item -ItemType Directory -Force -Path $stagedMod | Out-Null
Copy-Item -Path (Join-Path $modSource '*') -Destination $stagedMod -Recurse -Force

# modSource contains install\Run-PzCore-Setup.cmd and the installer scripts;
# only the built jar is added here.
$installDir = Join-Path $stagedMod 'install'
New-Item -ItemType Directory -Force -Path $installDir | Out-Null
Copy-Item -LiteralPath $jar -Destination (Join-Path $installDir 'pzcore-agent.jar') -Force

Copy-Item -LiteralPath (Join-Path $workshopSource 'workshop.txt') -Destination $StageDir -Force
Copy-Item -LiteralPath (Join-Path $workshopSource 'README.txt') -Destination $StageDir -Force
Copy-Item -LiteralPath $preview -Destination (Join-Path $StageDir 'preview.png') -Force

Write-Info "staged Workshop item at $StageDir"
Write-Info "installer: $installDir\Install-PzCore.ps1"

if ($SyncLiveMod) {
    $live = Join-Path $env:USERPROFILE 'Zomboid\mods\PzCore'
    if (Test-Path -LiteralPath $live) {
        $backup = "$live.backup-" + (Get-Date -Format 'yyyyMMdd-HHmmss')
        Copy-Item -LiteralPath $live -Destination $backup -Recurse -Force
        Write-Info "live mod backed up to $backup"
        Remove-Item -LiteralPath $live -Recurse -Force
    }
    New-Item -ItemType Directory -Force -Path $live | Out-Null
    Copy-Item -Path (Join-Path $modSource '*') -Destination $live -Recurse -Force
    $liveInstall = Join-Path $live 'install'
    New-Item -ItemType Directory -Force -Path $liveInstall | Out-Null
    Copy-Item -LiteralPath $jar -Destination (Join-Path $liveInstall 'pzcore-agent.jar') -Force
    Write-Info "live mod refreshed at $live"
}

Write-Info "next: launch PZ -> Main Menu -> Workshop -> Publish, pick PzCore"
