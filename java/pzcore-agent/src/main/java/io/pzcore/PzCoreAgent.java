package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;
import java.lang.instrument.Instrumentation;

public final class PzCoreAgent {
    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        PzCoreLog.info("agent starting on " + Thread.currentThread().getName());

        int abi = PzCoreFFI.abiVersion();
        PzCoreLog.info("native ABI = " + abi);
        if (abi != PzCoreFFI.ABI_VERSION) {
            throw new IllegalStateException("PzCore ABI mismatch: " + abi);
        }

        PzCoreLog.info("native add = " + PzCoreFFI.add(20, 22));
        PzCoreLog.info("native greet = " + PzCoreFFI.greet("agent"));

        inst.addTransformer(new GamePatchTransformer(), false);

        // IsoChunk is normally not loaded this early, but retransform it if it is.
        for (Class<?> type : inst.getAllLoadedClasses()) {
            if ("zombie.iso.IsoChunk".equals(type.getName())) {
                try {
                    inst.retransformClasses(type);
                    PzCoreLog.info("retransformed early-loaded IsoChunk");
                } catch (Throwable t) {
                    PzCoreLog.warn("early IsoChunk retransform failed: " + t);
                }
                break;
            }
        }

        PzCoreLog.info("chunk cache transformer armed");
    }
}
