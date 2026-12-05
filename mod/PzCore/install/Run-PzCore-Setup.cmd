@echo off
setlocal
rem
rem Launched by the PzCore Lua prompt. It copies the installer, the guard and
rem the agent to a stable per-user folder, then applies the setup after Project
rem Zomboid exits. This file itself can be replaced by a Steam update, hence
rem the copy.
rem

set "HERE=%~dp0"
set "DEST=%USERPROFILE%\Zomboid\PzCore\setup"

if not exist "%DEST%" mkdir "%DEST%" >nul 2>&1
if errorlevel 1 goto fail

if not exist "%HERE%pzcore-agent.jar" goto fail
if not exist "%HERE%Install-PzCore.ps1" goto fail
if not exist "%HERE%PzCore-Guard.ps1" goto fail

copy /Y "%HERE%pzcore-agent.jar" "%DEST%\pzcore-agent.jar" >nul
if errorlevel 1 goto fail
copy /Y "%HERE%\Install-PzCore.ps1" "%DEST%\Install-PzCore.ps1" >nul
if errorlevel 1 goto fail
copy /Y "%HERE%\PzCore-Guard.ps1" "%DEST%\PzCore-Guard.ps1" >nul
if errorlevel 1 goto fail

powershell -NoProfile -ExecutionPolicy Bypass -File "%DEST%\Install-PzCore.ps1" -AgentJar "%DEST%\pzcore-agent.jar" -WaitForExit -Relaunch
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" goto failrc
exit /b 0

:fail
echo.
echo [PzCore] Could not find pzcore-agent.jar, Install-PzCore.ps1 or
echo [PzCore] PzCore-Guard.ps1 next to this file.
echo [PzCore] Re-subscribe or reinstall the PzCore Workshop item.
pause
exit /b 1

:failrc
echo.
echo [PzCore] Setup returned error code %RC%.
echo [PzCore] Check %USERPROFILE%\Zomboid\PzCore\setup-result.txt
pause
exit /b %RC%
