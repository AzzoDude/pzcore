package io.pzcore.agent;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Small logger for the agent.
 *
 * Before the game is ready, lines go to stdout and a bounded file. Once the
 * game logger is available, lines also go through PZ's own logger so they
 * appear in the normal console/DebugLog stream.
 */
public final class PzCoreLog {
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final Path FILE = Path.of(
        System.getProperty("user.home"), "Zomboid", "PzCore.log"
    );

    private static volatile boolean gameReady;
    private static volatile Method gameLog;
    private static volatile long lastRotationCheck;
    private static final boolean DEBUG = Boolean.getBoolean("pzcore.debug");

    private PzCoreLog() {}

    public static void error(String message) {
        write("ERROR", message);
    }

    public static void warn(String message) {
        write("WARN ", message);
    }

    public static void info(String message) {
        write("INFO ", message);
    }

    public static void debug(String message) {
        if (DEBUG) {
            write("DEBUG", message);
        }
    }

    public static synchronized void attachGame() {
        if (gameReady) {
            return;
        }

        try {
            Class<?> debugLog = Class.forName("zombie.debug.DebugLog");
            Method method = debugLog.getMethod("log", String.class);
            gameLog = method;
            gameReady = true;
            write("INFO ", "logger attached to PZ console");
        } catch (Throwable ignored) {
            // The file/stdout sink remains usable.
        }
    }

    private static void write(String level, String message) {
        String line = "[PzCore] " + level + " " + message;
        Method method = gameLog;

        // Once attached, PZ's logger already echoes to stdout/console.txt.
        // Writing to both sinks duplicates every line.
        if (method != null) {
            try {
                method.invoke(null, line);
                writeFile(line);
                return;
            } catch (Throwable ignored) {
                // Fall back to the early sinks.
            }
        }

        System.out.println(line);
        writeFile(line);
    }

    private static void writeFile(String line) {
        try {
            Files.createDirectories(FILE.getParent());

            long now = System.currentTimeMillis();
            if (now - lastRotationCheck > 5_000) {
                lastRotationCheck = now;
                rotateIfNeeded();
            }

            Files.writeString(
                FILE,
                line + System.lineSeparator(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );
        } catch (IOException ignored) {
            // Logging must never break the agent.
        }
    }

    private static void rotateIfNeeded() throws IOException {
        if (!Files.exists(FILE) || Files.size(FILE) < MAX_BYTES) {
            return;
        }

        Files.move(
            FILE,
            Path.of(FILE.toString() + ".1"),
            StandardCopyOption.REPLACE_EXISTING
        );
    }
}
