package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;
import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class PzCoreAgent {
    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        log("[PzCore] premain on " + Thread.currentThread().getName());

        int abi = PzCoreFFI.abiVersion();
        log("[PzCore] native ABI = " + abi);
        if (abi != PzCoreFFI.ABI_VERSION) {
            throw new IllegalStateException("PzCore ABI mismatch: " + abi);
        }

        log("[PzCore] native add = " + PzCoreFFI.add(20, 22));
        log("[PzCore] native greet = " + PzCoreFFI.greet("agent"));
    }

    private static void log(String message) {
        System.out.println(message);
        try {
            Path file = Path.of(System.getProperty("user.home"), "Zomboid", "PzCore-agent.log");
            Files.createDirectories(file.getParent());
            Files.writeString(
                file,
                message + System.lineSeparator(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );
        } catch (IOException ignored) {
            // The agent must not fail just because the log file is unavailable.
        }
    }
}
