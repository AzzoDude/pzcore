package io.pzcore.verify;

import io.pzcore.patch.PzCorePatches;
import io.pzcore.patch.api.ClassPatch;
import io.pzcore.patch.api.PatchApp;
import io.pzcore.patch.api.PatchContext;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Applies every registered patch to its real game class and reports failures.
 *
 * <p>A patch that throws is silently discarded by the JVM at runtime, which
 * turns an optimization into a no-op with no error in the log.
 *
 * <p>With {@code --write} the sha256 of every patched class is stored in a
 * baseline file; {@code --check} (the Gradle default) fails when any class
 * patches to different bytes. That makes refactors provably behavior-preserving.
 */
public final class VerifyPatches {
    private VerifyPatches() {}

    private static final String DEFAULT_JAR =
        "C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid/projectzomboid.jar";
    private static final String DEFAULT_BASELINE = "build/verify/baseline.txt";

    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args.length > 0 ? args[0] : DEFAULT_JAR);
        String mode = args.length > 1 ? args[1] : "--check";
        Path baseline = Path.of(args.length > 2 ? args[2] : DEFAULT_BASELINE);

        ClassFile cf = ClassFile.of();
        Map<String, String> hashes = new TreeMap<>();
        int nul = 0;
        int failed = 0;
        try (JarFile jf = new JarFile(jar.toFile())) {
            for (ClassPatch patch : PatchApp.create()
                .addPlugins(PzCorePatches.plugins())
                .resolve()) {
                String entry = patch.target() + ".class";
                JarEntry e = jf.getJarEntry(entry);
                if (e == null) {
                    System.out.println("MISSING " + entry);
                    failed++;
                    continue;
                }
                byte[] bytes;
                try (InputStream in = jf.getInputStream(e)) {
                    bytes = in.readAllBytes();
                }
                try {
                    byte[] out = patch.apply(new PatchContext(cf, false), bytes);
                    if (out == null) {
                        System.out.println("NULL    " + patch.target()
                            + " [" + patch.ids() + "]");
                        nul++;
                    } else {
                        hashes.put(patch.target(), sha256(out));
                        System.out.println("OK      " + patch.target()
                            + " [" + patch.ids() + "] "
                            + bytes.length + " -> " + out.length);
                    }
                } catch (Throwable t) {
                    System.out.println("THREW   " + patch.target()
                        + " [" + patch.ids() + "]: " + t);
                    failed++;
                }
            }
        }
        System.out.println("summary ok=" + hashes.size()
            + " null=" + nul + " failed=" + failed);

        if (failed > 0 || nul > 0) {
            System.exit(1);
        }

        switch (mode) {
            case "--write" -> {
                writeBaseline(baseline, hashes);
                System.out.println("baseline written: " + baseline
                    + " (" + hashes.size() + " classes)");
            }
            case "--check" -> {
                if (!checkBaseline(baseline, hashes)) {
                    System.exit(1);
                }
            }
            default -> System.out.println("mode " + mode + ": no baseline compare");
        }
    }

    private static void writeBaseline(Path path, Map<String, String> hashes)
        throws Exception {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            text.append(entry.getKey()).append(' ')
                .append(entry.getValue()).append('\n');
        }
        Files.writeString(path, text.toString(), StandardCharsets.UTF_8);
    }

    private static boolean checkBaseline(Path path, Map<String, String> hashes)
        throws Exception {
        if (!Files.isRegularFile(path)) {
            System.out.println("baseline missing: " + path
                + " (run updateBaseline first)");
            return false;
        }
        Map<String, String> expected = new TreeMap<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            int space = line.lastIndexOf(' ');
            if (space > 0) {
                expected.put(line.substring(0, space), line.substring(space + 1));
            }
        }
        int mismatches = 0;
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            String actual = hashes.get(entry.getKey());
            if (actual == null) {
                System.out.println("BASELINE MISSING " + entry.getKey());
                mismatches++;
            } else if (!actual.equals(entry.getValue())) {
                System.out.println("BASELINE CHANGED " + entry.getKey());
                mismatches++;
            }
        }
        for (String target : hashes.keySet()) {
            if (!expected.containsKey(target)) {
                System.out.println("BASELINE EXTRA " + target);
                mismatches++;
            }
        }
        if (mismatches == 0) {
            System.out.println("baseline check: " + expected.size()
                + " classes identical");
            return true;
        }
        System.out.println("baseline check: " + mismatches + " mismatch(es)");
        return false;
    }

    private static String sha256(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }
}
