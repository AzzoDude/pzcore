package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;

public final class PzCoreMain {
    private PzCoreMain() {}

    public static void main(String[] args) {
        PzCoreLog.info("abi   = " + PzCoreFFI.abiVersion());
        PzCoreLog.info("add   = " + PzCoreFFI.add(20, 22));
        PzCoreLog.info("greet = " + PzCoreFFI.greet("PZ"));
    }
}
