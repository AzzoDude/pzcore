package io.pzcore.agent;

import io.pzcore.ffi.PzCoreFFI;

public final class PzCoreMain {
    private PzCoreMain() {}

    public static void main(String[] args) {
        PzCoreLog.info("abi = " + PzCoreFFI.abiVersion());
        PzCoreLog.info("plugins = " + String.join(", ", PzCoreFFI.plugins()));
    }
}
