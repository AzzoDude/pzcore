package io.pzcore.ffi;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

public final class NativeLoader {
    private static Path loaded;

    private NativeLoader() {}

    public static synchronized Path extract() {
        if (loaded != null) return loaded;

        String override = System.getProperty("pzcore.native.path");
        if (override != null && !override.isBlank()) {
            loaded = Path.of(override).toAbsolutePath();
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
        String resource = "/native/" + platform + "-" + arch + "/" + name;

        try (InputStream in = NativeLoader.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing resource: " + resource);
            }
            Path dir = Files.createTempDirectory("pzcore-native-");
            Path dll = dir.resolve(name);
            Files.copy(in, dll, StandardCopyOption.REPLACE_EXISTING);
            dll.toFile().deleteOnExit();
            dir.toFile().deleteOnExit();
            loaded = dll;
            return dll;
        } catch (Exception e) {
            throw new IllegalStateException("cannot extract native library", e);
        }
    }
}