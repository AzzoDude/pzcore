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

INSTALL (one-time, restart required)
------------------------------------
1. Subscribe to this Workshop item and enable PzCore in the mod list.
2. Launch Project Zomboid. On the main menu PzCore shows setup instructions
   if the agent is not installed yet.
3. Close Project Zomboid.
4. Run the Java setup (uses the agent jar shipped in the mod):
     java -jar "<mod-install>\install\pzcore-agent.jar" apply
     java -jar "<mod-install>\install\pzcore-agent.jar" install-guard
5. Start Project Zomboid again (restart is required for JVM args to apply).
6. After restart, the console shows:
     [PzCore] agent active v0.1.0
     [PzCore] native variant = ...
     [PzCore] plugins = chunk v1 abi1, load v1 abi1, sim v1 abi1, render v1 abi1

Steam Workshop can distribute mod files, but it cannot add JVM arguments.
This one-time local setup is required for every user (including friends).

The setup patches ProjectZomboid64.json (backup kept as
ProjectZomboid64.json.pzcore-backup). Heap is configured in
%USERPROFILE%\Zomboid\PzCore\config.ini (ram=8g). The Java guard keeps the
launcher in sync with the in-game mod toggle.

(CDS/AOT archiving is not used: it is unsupported together with a Java agent.)

FILES
-----
Contents\mods\PzCore\install\pzcore-agent.jar   agent + bundled native pzcore.dll
Contents\mods\PzCore\install\*.ps1               install / uninstall scripts

UNINSTALL
---------
Run:
  java -jar "%USERPROFILE%\Zomboid\PzCore\pzcore-agent.jar" disable
  java -jar "%USERPROFILE%\Zomboid\PzCore\pzcore-agent.jar" uninstall-guard

Then delete %USERPROFILE%\Zomboid\PzCore if you want to remove files.
Your saves are never touched.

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
