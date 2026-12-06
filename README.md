# PzCore

Native performance core for **Project Zomboid 42.23**: a Java agent that
patches selected methods at the bytecode level, plus a Rust native backend
loaded through the Foreign Function & Memory API.

> PzCore is **not** a Lua-only mod. A Workshop subscription alone cannot
> attach a JVM agent; a one-time installer adds `-javaagent` to
> `ProjectZomboid64.json`. See [Install](#install).

## What it patches

| Area | Patch |
| --- | --- |
| Tile definitions | Caches the property pass for the seven base-game `.tiles` files; mods always use the stock parser |
| Meta grid | Builds the lotheader grid once per save and replays it on later launches |
| Chunks | In-memory read/write cache, invalidated when a chunk is saved |
| `IsoWorld.checkVehiclesZones` | Memoizes the meta-grid identity and skips redundant calls |
| Loot tables | `ItemPickerJava.Parse` runs on a worker during the load screen (disabled for multiplayer clients) |
| Collision setup | `MapCollisionData.init` overlaps the map-zone phase and is joined before chunk streaming |
| Diagnostics | One size-bounded `load profile phases` line per load |

Nothing in the base game is replaced, and the intro/TIS/Bink logos are
untouched.

### Patch manifest

One file per patched game class, mirroring the decompiled package:

```java
package io.pzcore.patch.game.zombie.iso;

public final class IsoChunkPatch extends ClassPatch {
    public IsoChunkPatch() {
        super("zombie/iso/IsoChunk", true, List.of(new ReadStep(), new WriteStep()));
    }
    // steps implement PatchStep and keep their old ids
}
```

Each class patch is a composite of `PatchStep`s. `PzCorePatches.modules()` is
the explicit manifest: there is no jar scan, no annotation reflection and no
runtime override file. The transformer builds an immutable
`Map<internalName, ClassPatch>` and does one parse/write per class.

The transformer is built on the JDK 25 `java.lang.classfile` API. Stack map
frames are computed by the JDK. ASM is no longer used.

`patch.properties` is removed. To disable a patch, remove its step from the
class patch (or its class from the manifest) and rebuild.

## Repo layout

```
crates/            Rust workspace (chunk cache, load service, sim, render, ABI)
java/pzcore-agent  Java agent (java.lang.classfile transformer + FFM bindings)
mod/PzCore         PZ mod sources (mod.info, Lua prompt, install scripts)
packaging/         Workshop metadata and preview
tools/             build-workshop.ps1, verify-patches.ps1
```

## Build

```powershell
powershell -ExecutionPolicy Bypass -File tools/build-native.ps1
cd java
.\gradlew.bat :pzcore-agent:build :pzcore-agent:distAgent
```

`build-native.ps1` produces four DLLs and stages them in `java/native/`:

| Variant | Target CPU | Requires |
| --- | --- | --- |
| baseline | `x86-64` | SSE2 (always) |
| v2 | `x86-64-v2` | SSE4.2 / POPCNT / AVX |
| v3 | `x86-64-v3` | AVX2 / FMA / BMI2 |
| v4 | `x86-64-v4` | AVX-512F |

The jar bundles all of them. `NativeLoader` asks Windows
`IsProcessorFeaturePresent` for AVX/AVX2/AVX-512F, loads the best available
variant and falls back to the next lower one. Force one with
`-Dpzcore.native.variant=baseline|v2|v3|v4`, or bypass selection entirely
with `-Dpzcore.native.path=C:/path/to/pzcore.dll`.

The Rust crates are still scalar, so the variants are currently identical in
behaviour; the selection layer is there so SIMD kernels can be added with
per-variant builds. The agent jar is written to
`java/pzcore-agent/build/dist/pzcore-agent.jar`; it is self-contained, so no
`java.library.path` setup is needed.

## Install

### Development

Add the agent to `vmArgs` in `ProjectZomboid64.json`:

```json
"-javaagent:C:/Users/<you>/Documents/pzcore/java/pzcore-agent/build/dist/pzcore-agent.jar"
```

`--enable-native-access=ALL-UNNAMED` is required on Java 25.

### Workshop / end users

When the mod is enabled without the agent, the main menu shows the exact
installer folder. Project Zomboid's Lua sandbox cannot launch local files
(`openUrl` only allows four https domains and `showFolderInDesktop` rejects
mod callers), so run the Java setup once (no PS1/BAT required):

```powershell
java -jar Zomboid\PzCore\pzcore-agent.jar apply
java -jar Zomboid\PzCore\pzcore-agent.jar install-guard
```

This applies `ProjectZomboid64.json` for the next launch and installs a
per-user logon guard (via Windows Task Scheduler) that keeps the launcher
in sync with the mod toggle. Restart the game afterwards.

From then on the in-game mod toggle drives the launcher:

| Mod state | Next restart |
| --- | --- |
| PzCore enabled | `-javaagent`, `--enable-native-access` and the configured heap are added |
| PzCore disabled | the agent and native-access arguments are removed and the original `-Xmx`/`-Xms` values are restored |

The Java guard (`java -jar ...\pzcore-agent.jar guard`, installed as the
`PzCore Guard` scheduled task) checks `Zomboid\mods\default.txt` every two
seconds. It only rewrites the launcher when something changed, so a game
update that resets `ProjectZomboid64.json` is repaired automatically.

### RAM / heap

Do not edit the heap in `ProjectZomboid64.json`. Put it in
`%USERPROFILE%\Zomboid\PzCore\config.ini`:

```ini
ram=8g
xms=4g
```

`ram` replaces the game's `-Xmx` only while PzCore is enabled, and the
original value is restored when the mod is turned off. Leave a value empty to
keep the game default. The file is created by the installer and only read
while the mod is enabled. (CDS/AOT archiving is not used: it is unsupported
together with a Java agent.)

To uninstall:

```powershell
java -jar Zomboid\PzCore\pzcore-agent.jar disable
java -jar Zomboid\PzCore\pzcore-agent.jar uninstall-guard
```

This restores the launcher and removes the guard task/state files. Delete
`Zomboid\PzCore` to remove the installed agent/config.

The agent writes `%USERPROFILE%\Zomboid\mod_storage\PzCore\agent-state.txt`
while it runs. The Lua reads that marker to decide whether to prompt.

## Disable

One global kill switch leaves the game completely untouched:

```
-Dpzcore.enabled=false
```

Per-feature switches:

| Property | Default | Effect |
| --- | --- | --- |
| `pzcore.cache.tiles` | `true` | Tile-definition property cache |
| `pzcore.metacache.disabled` | `false` | Disable the persistent meta-grid cache |
| `pzcore.metacache.keep` | `0` | Max saves that keep a meta cache; `0` keeps all existing saves |
| `pzcore.asset.threads` | auto (cap 12) | File/image asset-pool threads; raise to test a cold `assetWait` |
| `pzcore.luawarm` | `true` | Run a small Lua loop at the menu so the Kahlua interpreter is JIT-compiled before the first save load |
| `pzcore.classwarm` | `true` | Class-load the save/load path at the menu (no static initialisers) |
| `pzcore.async.itempicker` | `true` | Off-thread loot-table parse |
| `pzcore.async.collision` | `true` | Overlapped `MapCollisionData.init` |
| `pzcore.load.disabled` | `false` | Native map/media prefetch |
| `pzcore.load.pauseDuringLoad` | `false` | Pause prefetch while the load screen runs (old behaviour) |
| `pzcore.preloadWorld` | `off` | `probe` builds the latest save's world at the menu in the background; `on` also adopts a finished preload; `auto` jumps to the loading screen as soon as the world build is done, unless the menu was used |
| `pzcore.preloadWorld.delay` | `500` | Milliseconds after the menu appears before the preload starts |
| `pzcore.native.variant` | auto | Force `baseline`, `v2`, `v3` or `v4` native DLL |
| `pzcore.native.path` | auto | Load a specific native DLL |
| `pzcore.metagrid.threads` | `16` | Meta-grid loader threads; set `8` to disable the patch |
| `pzcore.modcontrol` | `on` | Follow the in-game mod list: if PzCore is not in `mods/default.txt` or the latest save's `mods.txt`, the agent stays inert; `off` always enables it |
| `pzcore.upnp.timeoutMs` | `1000` | Bound the dedicated server's synchronous UPnP discovery; `0` restores stock (up to ~11 s when no gateway answers) |
| `pzcore.anim.clips.server.skip` | `false` | Opt-in (NOT faithful): skip base animation clip import on a dedicated server for faster boot; may affect server-side animation timing/events |
| `pzcore.anim.server` | `false` | Set `true` to warm the player animation set on a dedicated server |

Any of them can be added to `vmArgs` as `-Dproperty=value`.

### Dedicated server

A dedicated server never renders a skinned mesh, but stock `ModelManager.create`
imports every base game animation clip (~500 MB, ~2,200 files) and the boot
waits for it. PzCore is **faithful by default** (loads all clips on both client
and server).

There is an **opt-in, not-faithful** server mode for faster boot:
`-Dpzcore.anim.clips.server.skip=true` keeps only the three clips the body
models declare as dependencies (`bob/bob_idle`, `bob/bob_walk`, `bob/bob_run`)
and skips remaining base-game clips (mod clips still load). This can save
several seconds but may affect server-side animation timing/events; use only if
you accept that tradeoff.

## Mod and Lua updates

Project Zomboid reads mod Lua and mod data files at **startup**, and a mod
update is applied on the next launch. PzCore does not need to invalidate
anything for a mod update:

- The tile cache stores only the seven base-game `.tiles` property files,
  keyed by size + mtime. Mod `.tiles` files are never cached and always run
  through the stock parser. If a mod overrides a base file path, the cache
  marks itself tainted and stays off for that load.
- The chunk cache is per-process and in-memory; chunks come from the save.
  There is no cross-session chunk file to go stale.
- The meta-grid cache is stored per save in `Zomboid\PzCore\cache`, keyed by
  the save directory, the game version, the map folder set, and each
  `.lotheader` size + mtime. Two saves with the same seed (for example the
  tutorial and a normal save) no longer share or overwrite one file. A map or
  game update invalidates that save's cache; the next launch rebuilds it and
  writes a new file. The first launch after installing or updating is
  therefore a miss. `-Dpzcore.metacache.keep=N` caps how many saves keep a
  cache; the default `0` keeps every save that still exists.
- `ItemPickerJava.Parse` runs once per load, *after* mod Lua has loaded, so a
  restart picks up new loot tables. A mid-session Lua hot-reload does not
  re-run it — same as vanilla.

So: **restart the game after a mod update** (the normal PZ behaviour). A game
update changes the base `.tiles` signatures and invalidates the tile cache
automatically.

## Workshop publishing

`tools/build-workshop.ps1` assembles `Zomboid\Workshop\PzCore`, which the
in-game **Main Menu -> Workshop -> Publish** screen reads.

Important limitation: Steam Workshop cannot pass JVM arguments, so the
Workshop item ships the agent and the description tells subscribers to run
the Java setup once. The Workshop item alone does not activate the agent.

Recommended release flow:

1. Upload as **unlisted** first (`visibility=unlisted` in `workshop.txt`).
2. Verify on a clean machine: subscribe, run the installer, load a save, check
   `[PzCore]` console lines.
3. Only then switch to public.

## Stability status

Verified on the development machine (PZ 42.23.0-RC1, Java 25, Windows 11):

- Offline verifier: all six transformed classes load, method sets unchanged
  (retransform-safe).
- Tile cache: miss -> save -> hit/apply -> invalidation on file change.
- Async item picker: start returns in ~10–16 ms, parse runs once on the worker.
- Two processes, multiple loads: tile cache hit, `vehicleSkips=9`,
  `collision init async`, no PzCore exceptions.
- Cold save load measured at 12.6–16.4 s depending on disk/JIT/asset warmth;
  same-process reload ~6.4 s.
- Native dispatch: the jar bundles baseline/v2/v3/v4; on the dev CPU the agent
  selects v4 and reports ABI/plugins successfully. The baseline DLL is included
  so older CPUs never receive AVX2 code.

Known limits:

- Patches target PZ **42.23.x**. Other builds may skip patches they cannot
  find; the console lists what was applied.
- Multiplayer clients keep the load/chunk improvements but skip the async
  loot parse.
- The agent never aborts game startup: native/ABI failures log and disable
  PzCore.
