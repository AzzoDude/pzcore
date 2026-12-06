package io.pzcore.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Ties the Java agent to the PzCore mod's enabled state.
 *
 * <p>The agent is installed with {@code -javaagent}, so the JVM loads it before
 * Project Zomboid reads its mod list. An in-game mod toggle cannot unload it
 * for the current process. Instead, at startup the agent reads the game's
 * active mod files. When PzCore is not among them it returns from
 * {@code premain} without transforming classes, starting the prefetch or
 * loading the native library. The game then behaves as vanilla until the next
 * launch with the mod enabled.
 *
 * <p>The files are {@code Zomboid/mods/default.txt} (menu/default list) and the
 * latest save's {@code mods.txt}, located through {@code latestSave.ini}.
 * Missing files mean the mod has not been configured yet and leave the agent
 * enabled, so a fresh install still works.
 *
 * <p>Disable this coupling with {@code -Dpzcore.modcontrol=off}.
 */
public final class PzCoreModState {
    private static final String MOD_ID = "PzCore";
    private static final Pattern TOKEN = Pattern.compile(
        "(?i)(^|[^A-Za-z0-9_])" + MOD_ID + "([^A-Za-z0-9_]|$)"
    );

    private PzCoreModState() {}

    public static boolean isServerMode() {
        if ("server".equalsIgnoreCase(System.getProperty("pzcore.mode", ""))) return true;
        if ("client".equalsIgnoreCase(System.getProperty("pzcore.mode", ""))) return false;

        String cmd = "";
        try {
            cmd = String.valueOf(System.getProperty("sun.java.command", "")).toLowerCase();
        } catch (Throwable ignored) {}
        boolean gameServerMain = cmd.contains("zombie.network.gameserver") || cmd.startsWith("gameserver");

        // Explicit server property.
        String zs = System.getProperty("zomboid.server");
        if ("true".equalsIgnoreCase(zs) || "1".equals(zs)) return true;

        // Dedicated server entrypoint is the most reliable signal.
        if (gameServerMain) return true;

        // Headless alone is ambiguous on some client launchers; require server entrypoint.
        if (Boolean.getBoolean("java.awt.headless") && gameServerMain) return true;
        return false;
    }

    public static boolean isEnabled() {
        if ("off".equals(System.getProperty("pzcore.modcontrol"))) {
            return true;
        }
        // Dedicated server / headless runs do not use the client mod toggle files.
        // Enable by default there (use -Dpzcore.enabled=false for a hard kill switch).
        if (isServerMode()) {
            PzCoreLog.info("mod state: server/headless mode detected; enabling PzCore");
            return true;
        }

        Path root = Path.of(System.getProperty("user.home"), "Zomboid");
        List<Path> files = new ArrayList<>();
        files.add(root.resolve("mods").resolve("default.txt"));

        Path latest = root.resolve("latestSave.ini");
        try {
            if (Files.isRegularFile(latest)) {
                List<String> lines = Files.readAllLines(
                    latest, StandardCharsets.UTF_8
                );
                if (lines.size() >= 2) {
                    String save = lines.get(0).trim();
                    String mode = lines.get(1).trim();
                    if (!save.isEmpty() && !mode.isEmpty()) {
                        files.add(
                            root.resolve("Saves").resolve(mode).resolve(save)
                                .resolve("mods.txt")
                        );
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        boolean sawFile = false;
        for (Path file : files) {
            if (!Files.isRegularFile(file)) {
                continue;
            }
            sawFile = true;
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (TOKEN.matcher(text).find()) {
                    PzCoreLog.info(
                        "mod state: " + MOD_ID + " active (" + file + ")"
                    );
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }

        if (!sawFile) {
            return true;
        }
        PzCoreLog.info("mod state: " + MOD_ID + " is not in the active mod list");
        return false;
    }
}
