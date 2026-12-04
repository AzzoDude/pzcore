package io.pzcore.ffi;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

public final class PzCoreFFI {
    public static final int ABI_VERSION = 1;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final Arena ARENA = Arena.ofShared();

    private static final MethodHandle ABI;
    private static final MethodHandle ADD;
    private static final MethodHandle GREET;
    private static final MethodHandle FREE;

    static {
        Path dll = NativeLoader.extract();
        SymbolLookup lookup = SymbolLookup.libraryLookup(dll, ARENA);

        ABI = LINKER.downcallHandle(
            lookup.find("pzcore_abi_version").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT)
        );

        ADD = LINKER.downcallHandle(
            lookup.find("pzcore_add").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT
            )
        );

        GREET = LINKER.downcallHandle(
            lookup.find("pzcore_greet").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS
            )
        );

        FREE = LINKER.downcallHandle(
            lookup.find("pzcore_free_string").orElseThrow(),
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
        );
    }

    private PzCoreFFI() {}

    public static int abiVersion() {
        try {
            return (int) ABI.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static int add(int a, int b) {
        try {
            return (int) ADD.invokeExact(a, b);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static String greet(String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cName = arena.allocateFrom(name);
            MemorySegment cOut = (MemorySegment) GREET.invokeExact(cName);
            if (cOut.equals(MemorySegment.NULL)) return null;

            try {
                return cOut.reinterpret(1024).getString(0);
            } finally {
                FREE.invokeExact(cOut);
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }
}