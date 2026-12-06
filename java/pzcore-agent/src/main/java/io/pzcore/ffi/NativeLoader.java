package io.pzcore.ffi;

import io.pzcore.agent.PzCoreLog;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Extracts and loads the native backend, choosing the best CPU variant that
 * the agent jar actually contains.
 *
 * <p>Variants are separate DLLs built with different {@code -C target-cpu}
 * levels: baseline {@code x86_64}, {@code v2} (SSE4.2/POPCNT/AVX),
 * {@code v3} (AVX2/FMA/BMI2) and {@code v4} (AVX-512F). They are identical
 * today because the Rust code is scalar; the selection exists so SIMD kernels
 * can be added without changing the loader.
 *
 * <p>On Windows the feature bits come from {@code IsProcessorFeaturePresent},
 * so no separate detector DLL is needed. A missing variant falls back to the
 * next lower one and finally to the baseline.
 */
public final class NativeLoader {
    private static final String VARIANT_PROPERTY = "pzcore.native.variant";

    // winnt.h processor feature ids.
    private static final int PF_AVX_INSTRUCTIONS_AVAILABLE = 39;
    private static final int PF_AVX2_INSTRUCTIONS_AVAILABLE = 40;
    private static final int PF_AVX512F_INSTRUCTIONS_AVAILABLE = 41;

    private static final Arena KERNEL32_ARENA = Arena.ofShared();
    private static volatile MethodHandle isProcessorFeaturePresent;

    private static Path loaded;
    private static String variant = "baseline";

    private NativeLoader() {}

    public static synchronized Path extract() {
        if (loaded != null) {
            return loaded;
        }

        String override = System.getProperty("pzcore.native.path");
        if (override != null && !override.isBlank()) {
            loaded = Path.of(override).toAbsolutePath();
            variant = "custom";
            PzCoreLog.info("native path override = " + loaded);
            return loaded;
        }

        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64")) arch = "x86_64";

        String platform = os.contains("win") ? "windows"
                : os.contains("mac") ? "macos" : "linux";
        String name = platform.equals("windows") ? "pzcore.dll"
                : platform.equals("macos") ? "libpzcore.dylib"
                : "libpzcore.so";

        String[] chain = chain(platform, arch);

        for (String candidate : chain) {
            String resource = resource(platform, arch, name, candidate);
            try (InputStream in = NativeLoader.class.getResourceAsStream(resource)) {
                if (in == null) {
                    continue;
                }

                Path dir = Files.createTempDirectory("pzcore-native-");
                Path dll = dir.resolve(name);
                Files.copy(in, dll, StandardCopyOption.REPLACE_EXISTING);
                dll.toFile().deleteOnExit();
                dir.toFile().deleteOnExit();

                loaded = dll;
                variant = candidate;
                PzCoreLog.info("native variant = " + variant);
                return dll;
            } catch (Exception e) {
                throw new IllegalStateException(
                    "cannot extract native library " + resource, e
                );
            }
        }

        throw new IllegalStateException(
            "missing native resource for " + platform + "-" + arch
                + " (tried " + String.join(", ", chain) + ")"
        );
    }

    /** @return the variant name actually loaded (baseline, v2, v3, v4, custom). */
    public static String variant() {
        return variant;
    }

    private static String resource(
        String platform,
        String arch,
        String name,
        String candidate
    ) {
        String dir = platform + "-" + arch;
        if (!"baseline".equals(candidate)) {
            dir += "-" + candidate;
        }
        return "/native/" + dir + "/" + name;
    }

    private static String[] chain(String platform, String arch) {
        String requested = System.getProperty(VARIANT_PROPERTY);
        if (requested != null && !requested.isBlank()) {
            String variant = requested.trim().toLowerCase(Locale.ROOT);
            return new String[]{variant, "baseline"};
        }

        if (!"x86_64".equals(arch)) {
            return new String[]{"baseline"};
        }

        if ("windows".equals(platform)) {
            if (feature(PF_AVX512F_INSTRUCTIONS_AVAILABLE)) {
                return new String[]{"v4", "v3", "v2", "baseline"};
            }
            if (feature(PF_AVX2_INSTRUCTIONS_AVAILABLE)) {
                return new String[]{"v3", "v2", "baseline"};
            }
            if (feature(PF_AVX_INSTRUCTIONS_AVAILABLE)) {
                return new String[]{"v2", "baseline"};
            }
            return new String[]{"baseline"};
        }

        if ("linux".equals(platform)) {
            try {
                String cpu = Files.readString(Path.of("/proc/cpuinfo"));
                if (cpu.contains(" avx512f ")) {
                    return new String[]{"v4", "v3", "v2", "baseline"};
                }
                if (cpu.contains(" avx2 ")) {
                    return new String[]{"v3", "v2", "baseline"};
                }
                if (cpu.contains(" avx ")) {
                    return new String[]{"v2", "baseline"};
                }
            } catch (Exception ignored) {
                // Baseline below.
            }
        }

        return new String[]{"baseline"};
    }

    private static boolean feature(int id) {
        try {
            MethodHandle handle = isProcessorFeaturePresent;
            if (handle == null) {
                String systemRoot = System.getenv("SystemRoot");
                if (systemRoot == null || systemRoot.isBlank()) {
                    systemRoot = "C:\\Windows";
                }
                Path kernel32 = Path.of(systemRoot, "System32", "kernel32.dll");
                SymbolLookup lookup = SymbolLookup.libraryLookup(
                    kernel32, KERNEL32_ARENA
                );
                handle = Linker.nativeLinker().downcallHandle(
                    lookup.find("IsProcessorFeaturePresent").orElseThrow(),
                    FunctionDescriptor.of(
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT
                    )
                );
                isProcessorFeaturePresent = handle;
            }

            // BOOL IsProcessorFeaturePresent(DWORD)
            int result = (int) handle.invokeExact(id);
            return result != 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
