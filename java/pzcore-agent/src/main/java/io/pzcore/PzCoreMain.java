package io.pzcore;

import io.pzcore.ffi.PzCoreFFI;

public final class PzCoreMain {
    private PzCoreMain() {}

    public static void main(String[] args) {
        System.out.println("[PzCore] abi   = " + PzCoreFFI.abiVersion());
        System.out.println("[PzCore] add   = " + PzCoreFFI.add(20, 22));
        System.out.println("[PzCore] greet = " + PzCoreFFI.greet("PZ"));
    }
}
