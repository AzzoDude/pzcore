package io.pzcore.patch;

import io.pzcore.PzCoreLog;
import io.pzcore.cache.CacheStore;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Class-to-patcher table built from {@link PzPatch} annotations.
 *
 * The annotation next to each patcher method is the single source of truth;
 * there is no duplicate class list to maintain. A user can still disable or
 * remap an entry at runtime through Zomboid/PzCore/patch.properties, keyed by
 * the annotation id.
 */
public final class PatchRegistry {
    private static final String PATCH_DIR = "io/pzcore/patch/";
    private static final String PATCH_FILE = "patch.properties";
    private static final Pattern OVERRIDE_KEY =
        Pattern.compile("^patch\\.([^.]+)\\.(class|classes|enabled|early)$");

    /** Used only if the code source cannot be read; targets still come from annotations. */
    private static final String[] FALLBACK_CLASSES = {
        "ActionPatcher", "AnimationPatcher", "AssetPatcher", "CharacterPatcher",
        "ChunkPatcher", "MetaGridPatcher", "ModdingPatcher", "ModelPatcher",
        "StartupPatcher", "WorldPatcher"
    };

    private final Map<String, List<PatchSpec>> byClass;
    private final Set<String> earlyClasses;
    private final Map<String, String> classById;

    private PatchRegistry(
        Map<String, List<PatchSpec>> byClass,
        Set<String> earlyClasses,
        Map<String, String> classById
    ) {
        this.byClass = byClass;
        this.earlyClasses = earlyClasses;
        this.classById = classById;
    }

    public static PatchRegistry load() {
        long start = System.nanoTime();

        List<Annotated> annotated = scan();
        Map<String, Override> overrides = readOverrides(
            CacheStore.root().resolve(PATCH_FILE)
        );

        Map<String, List<PatchSpec>> byClass = new LinkedHashMap<>();
        Set<String> early = new LinkedHashSet<>();
        Map<String, String> classById = new LinkedHashMap<>();
        Set<String> knownIds = new LinkedHashSet<>();
        int active = 0;
        int disabled = 0;

        for (Annotated patch : annotated) {
            knownIds.add(patch.id());
            Override override = overrides.get(patch.id());
            if (override != null && Boolean.FALSE.equals(override.enabled())) {
                disabled++;
                continue;
            }

            List<String> targets = patch.targets();
            if (override != null && !override.classes().isEmpty()) {
                targets = override.classes();
            }
            boolean isEarly = override != null && override.early() != null
                ? override.early()
                : patch.early();
            String description = patch.description();

            for (String className : targets) {
                PatchSpec spec = new PatchSpec(
                    patch.id(), className, isEarly, description, patch.fn()
                );
                byClass
                    .computeIfAbsent(className, key -> new ArrayList<>())
                    .add(spec);
                if (isEarly) {
                    early.add(className);
                }
                classById.putIfAbsent(patch.id(), className);
                active++;
            }
        }

        for (String id : overrides.keySet()) {
            if (!knownIds.contains(id)) {
                PzCoreLog.warn("patch override for unknown id: " + id);
            }
        }

        long ms = (System.nanoTime() - start) / 1_000_000L;
        PzCoreLog.info(
            "patches active=" + active
                + " disabled=" + disabled
                + " ids=" + knownIds.size()
                + " userOverrides=" + !overrides.isEmpty()
                + " scanMs=" + ms
        );
        return new PatchRegistry(byClass, early, classById);
    }

    /** Applies every spec registered for this class, in discovery order. */
    public byte[] patch(String className, byte[] bytes, boolean redefined) {
        List<PatchSpec> specs = byClass.get(className);
        if (specs == null || specs.isEmpty()) {
            return null;
        }

        byte[] current = bytes;
        boolean changed = false;
        for (PatchSpec spec : specs) {
            byte[] out = spec.fn().patch(className, current, redefined);
            if (out != null) {
                current = out;
                changed = true;
            }
        }
        return changed ? current : null;
    }

    public boolean isEarlyClass(String className) {
        return earlyClasses.contains(className);
    }

    /** First target class for a manifest id, or null when disabled. */
    public String className(String id) {
        return classById.get(id);
    }

    // --- annotation scan -------------------------------------------------

    private static List<Annotated> scan() {
        List<Annotated> patches = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();

        for (String internal : discoveredClasses()) {
            if (visited.add(internal)) {
                collect(internal, patches);
            }
        }
        for (String simple : FALLBACK_CLASSES) {
            String internal = PATCH_DIR + simple;
            if (visited.add(internal)) {
                collect(internal, patches);
            }
        }

        patches.sort(Comparator.comparing(Annotated::id));
        return patches;
    }

    private static void collect(String internal, List<Annotated> patches) {
        Class<?> type;
        try {
            type = Class.forName(
                internal.replace('/', '.'), false,
                PatchRegistry.class.getClassLoader()
            );
        } catch (Throwable t) {
            PzCoreLog.warn("patch scan skipped " + internal + ": " + t);
            return;
        }

        for (Method method : type.getDeclaredMethods()) {
            PzPatch meta = method.getAnnotation(PzPatch.class);
            if (meta == null) {
                continue;
            }
            if (!Modifier.isStatic(method.getModifiers())
                || method.getReturnType() != byte[].class
                || method.getParameterCount() < 1
                || method.getParameterCount() > 3) {
                PzCoreLog.warn(
                    "ignoring @" + PzPatch.class.getSimpleName() + " "
                        + "on " + internal + "." + method.getName()
                        + ": wrong signature"
                );
                continue;
            }

            List<String> targets = new ArrayList<>();
            for (String target : meta.targets()) {
                String normalized = normalize(target);
                if (!normalized.isEmpty()) {
                    targets.add(normalized);
                }
            }
            if (targets.isEmpty()) {
                PzCoreLog.warn("patch " + meta.id() + " has no targets");
                continue;
            }

            patches.add(new Annotated(
                meta.id(), targets, meta.early(), meta.description(),
                bind(method)
            ));
        }
    }

    private static List<String> discoveredClasses() {
        Path location = codeSource();
        if (location == null) {
            return List.of();
        }

        List<String> names = new ArrayList<>();
        try {
            if (Files.isDirectory(location)) {
                Path dir = location.resolve(PATCH_DIR);
                if (Files.isDirectory(dir)) {
                    try (DirectoryStream<Path> stream =
                             Files.newDirectoryStream(dir, "*.class")) {
                        for (Path file : stream) {
                            names.add(stripClass(PATCH_DIR + file.getFileName()));
                        }
                    }
                }
            } else {
                try (ZipFile zip = new ZipFile(location.toFile())) {
                    zip.stream()
                        .map(entry -> entry.getName())
                        .filter(name -> name.startsWith(PATCH_DIR)
                            && name.endsWith(".class")
                            && name.indexOf('/', PATCH_DIR.length()) < 0)
                        .map(PatchRegistry::stripClass)
                        .forEach(names::add);
                }
            }
        } catch (Throwable t) {
            PzCoreLog.warn("patch scan failed: " + t);
        }
        return names;
    }

    private static String stripClass(String entry) {
        return entry.endsWith(".class")
            ? entry.substring(0, entry.length() - ".class".length())
            : entry;
    }

    private static Path codeSource() {
        try {
            CodeSource source =
                PatchRegistry.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            URI uri = source.getLocation().toURI();
            return Path.of(uri);
        } catch (Throwable t) {
            return null;
        }
    }

    // --- runtime overrides ----------------------------------------------

    private static Map<String, Override> readOverrides(Path file) {
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }

        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(
            file, StandardCharsets.UTF_8
        )) {
            props.load(reader);
        } catch (Throwable t) {
            PzCoreLog.warn("patch override read failed: " + t);
            return Map.of();
        }

        Map<String, Boolean> enabled = new LinkedHashMap<>();
        Map<String, List<String>> classes = new LinkedHashMap<>();
        Map<String, Boolean> early = new LinkedHashMap<>();

        for (String key : props.stringPropertyNames()) {
            Matcher matcher = OVERRIDE_KEY.matcher(key);
            if (!matcher.matches()) {
                if (key.startsWith("patch.")) {
                    PzCoreLog.warn("ignoring unknown patch key: " + key);
                }
                continue;
            }
            String id = matcher.group(1);
            String value = props.getProperty(key, "").trim();
            switch (matcher.group(2)) {
                case "enabled" -> enabled.put(id, Boolean.parseBoolean(value));
                case "early" -> early.put(id, Boolean.parseBoolean(value));
                case "class" -> classes.put(id, parseClasses(value));
                case "classes" -> classes.put(id, parseClasses(value));
                default -> {
                }
            }
        }

        Map<String, Override> out = new LinkedHashMap<>();
        Set<String> ids = new LinkedHashSet<>();
        ids.addAll(enabled.keySet());
        ids.addAll(classes.keySet());
        ids.addAll(early.keySet());
        for (String id : ids) {
            out.put(id, new Override(
                enabled.get(id),
                classes.getOrDefault(id, List.of()),
                early.get(id)
            ));
        }
        return out;
    }

    private static List<String> parseClasses(String value) {
        List<String> out = new ArrayList<>();
        for (String entry : value.split(",")) {
            String normalized = normalize(entry);
            if (!normalized.isEmpty()) {
                out.add(normalized);
            }
        }
        return out;
    }

    /**
     * Accepts both JVM form (zombie/iso/IsoChunk) and source form
     * (zombie.iso.IsoChunk). The transformer always sees the JVM form.
     */
    private static String normalize(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        return trimmed.isEmpty() ? "" : trimmed.replace('.', '/');
    }

    // --- method binding --------------------------------------------------

    private static PatchFn bind(Method method) {
        method.setAccessible(true);
        int count = method.getParameterCount();
        return (className, bytes, redefined) -> {
            try {
                Object result = switch (count) {
                    case 1 -> method.invoke(null, bytes);
                    case 2 -> method.invoke(null, bytes, redefined);
                    default -> method.invoke(null, className, bytes, redefined);
                };
                return (byte[]) result;
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException(cause);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    private record Annotated(
        String id,
        List<String> targets,
        boolean early,
        String description,
        PatchFn fn
    ) {}

    private record Override(
        Boolean enabled,
        List<String> classes,
        Boolean early
    ) {}
}
