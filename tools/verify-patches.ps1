#Requires -Version 5.1
<#
.SYNOPSIS
    Applies every PzCore class patch to projectzomboid.jar and verifies the
    resulting bytecode without launching the game.

.DESCRIPTION
    Builds a tiny Java checker against pzcore-agent.jar. It reads each target
    class from the game jar, runs the classfile patch pipeline, then defines the
    whole game hierarchy in one child loader (patched classes override the
    originals) so superclass/subclass checks stay consistent.

.PARAMETER GameJar
    Path to projectzomboid.jar.

.PARAMETER AgentJar
    Path to the built agent jar. Defaults to build/dist/pzcore-agent.jar.
#>
[CmdletBinding()]
param(
    [string]$GameJar = 'C:\Program Files (x86)\Steam\steamapps\common\ProjectZomboid\projectzomboid.jar',
    [string]$AgentJar
)

$ErrorActionPreference = 'Stop'

$repo = Split-Path -Parent $PSScriptRoot
if (-not $AgentJar) {
    $AgentJar = Join-Path $repo 'java\pzcore-agent\build\dist\pzcore-agent.jar'
}
if (-not (Test-Path -LiteralPath $GameJar)) {
    throw "game jar not found: $GameJar"
}
if (-not (Test-Path -LiteralPath $AgentJar)) {
    throw "agent jar not found: $AgentJar`nBuild it first: cd java; .\gradlew.bat :pzcore-agent:jar :pzcore-agent:distAgent"
}

$work = Join-Path ([System.IO.Path]::GetTempPath()) ('pzcore-verify-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $work | Out-Null

$source = @'
import io.pzcore.patch.PzCorePatches;
import io.pzcore.patch.api.PatchFactory;
import io.pzcore.patch.api.PatchRegistry;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class PatchVerify {
    /**
     * Defines the entire game hierarchy in this loader. Patched classes come
     * from the map; all other game classes are read from the game jar, so a
     * patched superclass and its unpatched subclass still share one hierarchy.
     * java.* and io.pzcore.* stay with the parent (JDK / agent classes).
     */
    static final class DefLoader extends ClassLoader implements AutoCloseable {
        private final Path game;
        private final Map<String, byte[]> patched;
        private final ZipFile zip;

        DefLoader(Path game, ClassLoader parent, Map<String, byte[]> patched)
            throws Exception
        {
            super(parent);
            this.game = game;
            this.patched = patched;
            this.zip = new ZipFile(game.toFile());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException
        {
            if (name.startsWith("java.")
                || name.startsWith("jdk.")
                || name.startsWith("sun.")
                || name.startsWith("com.sun.")
                || name.startsWith("io.pzcore.")) {
                return super.loadClass(name, resolve);
            }

            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    String internal = name.replace('.', '/');
                    byte[] bytes = patched.get(internal);
                    if (bytes == null) {
                        bytes = read(internal);
                    }
                    type = bytes != null
                        ? defineClass(name, bytes, 0, bytes.length)
                        : super.loadClass(name, false);
                }
                if (resolve) {
                    resolveClass(type);
                }
                return type;
            }
        }

        private byte[] read(String internal) {
            try {
                ZipEntry entry = zip.getEntry(internal + ".class");
                return entry == null
                    ? null
                    : zip.getInputStream(entry).readAllBytes();
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public void close() throws Exception {
            zip.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path game = Path.of(args[0]);
        URLClassLoader resolverLoader = new URLClassLoader(
            new URL[]{game.toUri().toURL()}, ClassLoader.getPlatformClassLoader()
        );
        PatchRegistry registry = PatchFactory.create(
            PzCorePatches.modules(), resolverLoader
        );

        Map<String, byte[]> patched = new LinkedHashMap<>();
        int skipped = 0;
        for (String target : registry.targets()) {
            byte[] original = read(game, target);
            byte[] bytes = registry.patch(target, original, false);
            if (bytes == null) {
                System.out.println("SKIP " + target);
                skipped++;
            } else {
                patched.put(target, bytes);
            }
        }

        int ok = 0;
        int fail = 0;
        try (DefLoader loader = new DefLoader(
            game, ClassLoader.getSystemClassLoader(), patched
        )) {
            for (Map.Entry<String, byte[]> entry : patched.entrySet()) {
                String target = entry.getKey();
                try {
                    Class<?> type = Class.forName(
                        target.replace('/', '.'), false, loader
                    );
                    type.getDeclaredMethods();
                    type.getDeclaredConstructors();
                    type.getDeclaredFields();
                    System.out.println(
                        "OK   " + target + " (" + entry.getValue().length
                            + " bytes)"
                    );
                    ok++;
                } catch (Throwable t) {
                    System.out.println("FAIL " + target + ": " + t);
                    Throwable cause = t;
                    while (cause.getCause() != null
                        && cause.getCause() != cause) {
                        cause = cause.getCause();
                    }
                    if (cause != t) {
                        System.out.println("  cause: " + cause);
                    }
                    fail++;
                }
            }
        }
        System.out.println(
            "verified=" + ok + " failed=" + fail + " skipped=" + skipped
        );
        if (fail > 0) {
            System.exit(1);
        }
    }

    static byte[] read(Path game, String name) throws Exception {
        try (ZipFile zip = new ZipFile(game.toFile())) {
            ZipEntry entry = zip.getEntry(name + ".class");
            if (entry == null) {
                throw new IllegalStateException("missing " + name);
            }
            return zip.getInputStream(entry).readAllBytes();
        }
    }
}
'@

$javaFile = Join-Path $work 'PatchVerify.java'
$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($javaFile, $source, $utf8)

$javac = (Get-Command javac -ErrorAction Stop).Source
$java = (Get-Command java -ErrorAction Stop).Source

& $javac -cp $AgentJar -d $work $javaFile
if ($LASTEXITCODE -ne 0) {
    throw 'verifier failed to compile'
}

& $java -cp "$AgentJar;$work" PatchVerify $GameJar
$code = $LASTEXITCODE
Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
exit $code
