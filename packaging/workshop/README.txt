PzCore - Native Performance Core
================================

PzCore is a Java-agent + Rust performance core for Project Zomboid 42.23.
The Lua mod only makes it visible in the mod list; the actual optimization is
performed by the agent attached to the JVM.

WHY AN INSTALLER
----------------
Project Zomboid is a Java game launched by a small bootstrap exe that reads
ProjectZomboid64.json. Steam Workshop can distribute files, but it cannot add
JVM arguments, and PZ has no supported way for a Workshop mod to attach a
-javaagent. The installer performs that one-time step.

INSTALL
-------
1. Subscribe to this Workshop item and enable PzCore in the mod list.
2. Launch Project Zomboid. On the main menu PzCore shows the exact installer
   folder if the agent is not installed yet.
3. Open that folder in Explorer and run Run-PzCore-Setup.cmd once.
   The Lua sandbox cannot launch local files, so this one step is manual.
4. Run-PzCore-Setup.cmd waits for Project Zomboid to close, copies the agent,
   adds -javaagent to ProjectZomboid64.json (backup kept), then restarts the
   game through Steam.
5. After the restart, the console shows:
     [PzCore] agent active v0.1.0
     [PzCore] native variant = ...
     [PzCore] plugins = chunk v1 abi1, load v1 abi1, sim v1 abi1, render v1 abi1
6. Load a save once to build the tile cache; the next load reports "tile cache hit".

If Windows asks to allow the setup file / administrator rights, accept it;
the game folder is under Program Files and the JSON patch needs write access.
A backup is written to ProjectZomboid64.json.pzcore-backup.

Manual fallback: run Contents\mods\PzCore\install\Install-PzCore.ps1 with
PowerShell:
     powershell -ExecutionPolicy Bypass -File Install-PzCore.ps1
It applies immediately; restart the game afterwards.

The installer accepts -GameDir if the game is in a non-default Steam library:
  Install-PzCore.ps1 -GameDir "D:\SteamLibrary\steamapps\common\ProjectZomboid"

Phase 2 also applies JVM tuning: -Xmx6g and -XX:CICompilerCount=4.
Pass -NoJvmTuning to keep the original heap/GC settings.
(CDS/AOT archiving is not used: it is unsupported together with a Java agent.)

FILES
-----
Contents\mods\PzCore\install\pzcore-agent.jar   agent + bundled native pzcore.dll
Contents\mods\PzCore\install\*.ps1               install / uninstall scripts

UNINSTALL
---------
Run Contents\mods\PzCore\install\Uninstall-PzCore.ps1. It removes the
-javaagent line and can delete %USERPROFILE%\Zomboid\PzCore. Your saves are
never touched.

PRIVATE TESTING
---------------
In the publish screen set Visibility to Private to keep the item visible only
to your account. To exercise the actual download path, use Unlisted and
subscribe from a second Steam account (or a friend's), or copy
Contents\mods\PzCore to Zomboid\mods and run the installer locally.

TROUBLESHOOTING
---------------- No [PzCore] lines in the console: the agent is not attached. Re-run the
  installer and confirm ProjectZomboid64.json contains -javaagent.
- "native ABI mismatch" or "native init failed": PzCore disables itself; the
  game still starts. Update the item or disable with -Dpzcore.enabled=false.
- Disable everything without uninstalling: add -Dpzcore.enabled=false to the
  vmArgs array in ProjectZomboid64.json.
