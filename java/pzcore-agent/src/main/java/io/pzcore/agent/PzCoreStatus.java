package io.pzcore.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Writes a small liveness marker that the PzCore Lua mod reads from its mod
 * storage. It lets the main menu know whether the agent is actually attached
 * to this JVM, instead of guessing from ProjectZomboid64.json.
 *
 * <p>Path is exactly what {@code ModStorage.forMod("PzCore")} uses:
 * {@code %USERPROFILE%\Zomboid\mod_storage\PzCore\agent-state.txt}.
 * The file is refreshed every 30 seconds and deleted on a clean shutdown, so
 * a stale marker from a crash is detected by the Lua timestamp check.
 */
public final class PzCoreStatus {
    private static final long HEARTBEAT_MS = 30_000L;

    private static final Path DIR = Path.of(
        System.getProperty("user.home"), "Zomboid", "mod_storage", "PzCore"
    );
    private static final Path FILE = DIR.resolve("agent-state.txt");
    private static final Path TEMP = DIR.resolve("agent-state.tmp");

    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static volatile Thread heartbeat;
    private static long startEpoch;
    private static int abiVersion;

    private PzCoreStatus() {}

    /** Starts the heartbeat marker. Safe to call more than once. */
    public static synchronized void start(int abi) {
        if (!RUNNING.compareAndSet(false, true)) {
            return;
        }

        abiVersion = abi;
        startEpoch = System.currentTimeMillis() / 1000L;
        write();

        Thread thread = new Thread(() -> {
            while (RUNNING.get()) {
                try {
                    Thread.sleep(HEARTBEAT_MS);
                } catch (InterruptedException e) {
                    return;
                }
                if (RUNNING.get()) {
                    write();
                }
            }
        }, "pzcore-status");
        thread.setDaemon(true);
        heartbeat = thread;
        thread.start();

        Runtime.getRuntime().addShutdownHook(
            new Thread(PzCoreStatus::stop, "pzcore-status-stop")
        );
    }

    /** Stops the heartbeat and removes the marker. */
    public static synchronized void stop() {
        if (!RUNNING.compareAndSet(true, false)) {
            return;
        }

        Thread thread = heartbeat;
        if (thread != null) {
            thread.interrupt();
            heartbeat = null;
        }

        try {
            Files.deleteIfExists(FILE);
            Files.deleteIfExists(TEMP);
        } catch (IOException ignored) {
            // Advisory marker only.
        }
    }

    private static void write() {
        try {
            Files.createDirectories(DIR);

            String version = PzCoreStatus.class.getPackage()
                .getImplementationVersion();
            if (version == null || version.isBlank()) {
                version = "0.1.0";
            }

            long now = System.currentTimeMillis() / 1000L;
            String body = "version=" + version + "\n"
                + "abi=" + abiVersion + "\n"
                + "pid=" + ProcessHandle.current().pid() + "\n"
                + "start=" + startEpoch + "\n"
                + "beat=" + now + "\n";

            Files.writeString(TEMP, body, StandardCharsets.UTF_8);
            try {
                Files.move(
                    TEMP, FILE,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(TEMP, FILE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {
            // A missing marker only means the mod shows the setup prompt.
        }
    }
}
