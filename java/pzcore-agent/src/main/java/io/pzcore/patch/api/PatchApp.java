package io.pzcore.patch.api;

import io.pzcore.agent.PzCoreLog;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Patch composition root, mirroring Bevy's {@code App}.
 *
 * <p>Plugins register patches and startup actions. {@link #resolve()} applies
 * {@link ClassPatch#requires()} recursively (like {@code #[require(...)]}) and
 * drops steps whose sibling step requirement is missing. {@link #run()} then
 * builds the registry, publishes it as a resource and executes the startup
 * actions in plugin order.
 *
 * <p>Resources are keyed by type, like Bevy's {@code Resource}.
 */
public final class PatchApp {
    private final List<PatchPlugin> plugins = new ArrayList<>();
    private final Map<Class<?>, Object> resources = new HashMap<>();
    private final List<ClassPatch> patches = new ArrayList<>();
    private final List<Consumer<PatchApp>> startup = new ArrayList<>();
    private List<ClassPatch> resolved;
    private boolean halted;

    private PatchApp() {}

    public static PatchApp create() {
        return new PatchApp();
    }

    public PatchApp addPlugin(PatchPlugin plugin) {
        if (resolved != null) {
            throw new IllegalStateException("PatchApp already resolved");
        }
        plugins.add(plugin);
        return this;
    }

    public PatchApp addPlugins(List<? extends PatchPlugin> more) {
        for (PatchPlugin plugin : more) {
            addPlugin(plugin);
        }
        return this;
    }

    /** Called by plugins from {@link PatchPlugin#build(PatchApp)}. */
    public PatchApp add(ClassPatch patch) {
        patches.add(patch);
        return this;
    }

    /** Queues work for {@link #run()}, after all plugins are built. */
    public PatchApp onStartup(Consumer<PatchApp> action) {
        startup.add(action);
        return this;
    }

    public <T> PatchApp insertResource(Class<T> type, T value) {
        resources.put(type, value);
        return this;
    }

    public <T> T resource(Class<T> type) {
        Object value = resources.get(type);
        return value == null ? null : type.cast(value);
    }

    /** Stops the remaining startup actions (a failed precondition). */
    public void halt() {
        halted = true;
    }

    public boolean isHalted() {
        return halted;
    }

    /** Collects all plugin patches, resolving requirements. Idempotent. */
    public List<ClassPatch> resolve() {
        if (resolved != null) {
            return resolved;
        }
        for (PatchPlugin plugin : order(plugins)) {
            plugin.build(this);
        }
        resolved = List.copyOf(resolveRequirements(patches));
        return resolved;
    }

    public PatchRegistry build() {
        return PatchFactory.create(resolve());
    }

    /**
     * Builds the registry and runs the startup schedule. The registry is
     * available to startup actions as a {@link PatchRegistry} resource.
     */
    public PatchRegistry run() {
        PatchRegistry registry = build();
        insertResource(PatchRegistry.class, registry);
        for (Consumer<PatchApp> action : startup) {
            if (halted) {
                break;
            }
            action.accept(this);
        }
        return registry;
    }

    /**
     * Stable topological order. Plugins with no ordering edge keep their
     * insertion order, so the manifest stays readable and deterministic.
     */
    private static List<PatchPlugin> order(List<PatchPlugin> input) {
        Map<Class<?>, PatchPlugin> byType = new LinkedHashMap<>();
        Map<Class<?>, Integer> position = new HashMap<>();
        for (int i = 0; i < input.size(); i++) {
            byType.putIfAbsent(input.get(i).getClass(), input.get(i));
            position.putIfAbsent(input.get(i).getClass(), i);
        }

        Map<Class<?>, Integer> indegree = new HashMap<>();
        Map<Class<?>, List<Class<?>>> dependents = new HashMap<>();
        for (Class<?> type : byType.keySet()) {
            indegree.put(type, 0);
        }

        for (PatchPlugin plugin : byType.values()) {
            for (Class<? extends PatchPlugin> target : plugin.after()) {
                edge(target, plugin.getClass(), byType, indegree, dependents);
            }
            for (Class<? extends PatchPlugin> target : plugin.before()) {
                edge(plugin.getClass(), target, byType, indegree, dependents);
            }
        }

        PriorityQueue<Class<?>> ready = new PriorityQueue<>(
            (a, b) -> Integer.compare(position.get(a), position.get(b))
        );
        for (Map.Entry<Class<?>, Integer> entry : indegree.entrySet()) {
            if (entry.getValue() == 0) {
                ready.add(entry.getKey());
            }
        }

        List<PatchPlugin> ordered = new ArrayList<>(input.size());
        while (!ready.isEmpty()) {
            Class<?> type = ready.poll();
            ordered.add(byType.get(type));
            for (Class<?> dependent : dependents.getOrDefault(type, List.of())) {
                int left = indegree.merge(dependent, -1, Integer::sum);
                if (left == 0) {
                    ready.add(dependent);
                }
            }
        }

        if (ordered.size() != byType.size()) {
            PzCoreLog.warn(
                "patch plugin ordering cycle, keeping insertion order"
            );
            return input;
        }
        return ordered;
    }

    private static void edge(
        Class<? extends PatchPlugin> from,
        Class<? extends PatchPlugin> to,
        Map<Class<?>, PatchPlugin> byType,
        Map<Class<?>, Integer> indegree,
        Map<Class<?>, List<Class<?>>> dependents
    ) {
        if (!byType.containsKey(from) || !byType.containsKey(to)
            || from == to) {
            return;
        }
        List<Class<?>> out = dependents.computeIfAbsent(
            from, key -> new ArrayList<>()
        );
        if (!out.contains(to)) {
            out.add(to);
            indegree.merge(to, 1, Integer::sum);
        }
    }

    /**
     * Bevy-style required patches: a patch's requirements are inserted when
     * missing, recursively. Step-level requirements are validated against the
     * siblings in the same class; a missing one disables only that step.
     */
    private static List<ClassPatch> resolveRequirements(List<ClassPatch> input) {
        List<ClassPatch> all = new ArrayList<>(input);
        Set<Class<?>> present = new LinkedHashSet<>();
        for (ClassPatch patch : input) {
            present.add(patch.getClass());
        }

        Deque<ClassPatch> queue = new ArrayDeque<>(all);
        while (!queue.isEmpty()) {
            ClassPatch patch = queue.poll();
            for (Class<? extends ClassPatch> required : patch.requires()) {
                if (present.add(required)) {
                    try {
                        ClassPatch created = required
                            .getDeclaredConstructor().newInstance();
                        all.add(created);
                        queue.add(created);
                    } catch (Throwable t) {
                        PzCoreLog.warn(
                            "patch " + patch.target() + " requires "
                                + required.getSimpleName()
                                + " but it could not be created: " + t
                        );
                    }
                }
            }
        }

        List<ClassPatch> result = new ArrayList<>(all.size());
        for (ClassPatch patch : all) {
            result.add(resolveStepRequirements(patch));
        }
        return result;
    }

    private static ClassPatch resolveStepRequirements(ClassPatch patch) {
        List<PatchStep> steps = patch.steps();
        Set<String> ids = new LinkedHashSet<>();
        for (PatchStep step : steps) {
            ids.add(step.id());
        }

        List<PatchStep> kept = new ArrayList<>(steps.size());
        for (PatchStep step : steps) {
            List<String> missing = new ArrayList<>();
            for (String required : step.requires()) {
                if (!ids.contains(required)) {
                    missing.add(required);
                }
            }
            if (missing.isEmpty()) {
                kept.add(step);
            } else {
                PzCoreLog.warn(
                    "patch " + patch.target() + " step " + step.id()
                        + " requires missing step(s) " + missing
                        + "; step disabled"
                );
            }
        }
        return kept.size() == steps.size() ? patch : patch.retainSteps(kept);
    }
}
