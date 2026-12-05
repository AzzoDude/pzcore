package io.pzcore.meta;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

public final class MetaReflect {
    private static final Map<String, Field> FIELDS = new ConcurrentHashMap<>();
    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();

    @FunctionalInterface
    public interface IndexTask {
        void run(int index) throws Exception;
    }

    public static int buildWorkers() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(cores, 8));
    }

    public static void parallelFor(int count, int workers, IndexTask task)
        throws Exception {
        if (count <= 0) {
            return;
        }
        if (workers <= 1 || count < 512) {
            for (int i = 0; i < count; i++) {
                task.run(i);
            }
            return;
        }

        int threads = Math.min(workers, count);
        ExecutorService pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "pzcore-meta-build");
            thread.setDaemon(true);
            return thread;
        });

        try {
            List<Future<?>> futures = new ArrayList<>(threads);
            int chunk = (count + threads - 1) / threads;
            for (int t = 0; t < threads; t++) {
                int start = t * chunk;
                int end = Math.min(count, start + chunk);
                if (start >= end) {
                    break;
                }
                futures.add(pool.submit(() -> {
                    try {
                        for (int i = start; i < end; i++) {
                            task.run(i);
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }));
            }

            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof Exception ex) {
                        throw ex;
                    }
                    if (cause instanceof Error err) {
                        throw err;
                    }
                    throw new RuntimeException(cause);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    public static Field field(Class<?> type, String name) throws Exception {
        String key = type.getName() + "#" + name;
        Field found = FIELDS.get(key);
        if (found != null) {
            return found;
        }
        Class<?> current = type;
        while (current != null) {
            try {
                found = current.getDeclaredField(name);
                found.setAccessible(true);
                FIELDS.put(key, found);
                return found;
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(key);
    }

    public static Object get(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    public static void set(Object target, String name, Object value) throws Exception {
        field(target.getClass(), name).set(target, value);
    }

    public static Object staticGet(Class<?> type, String name) throws Exception {
        return field(type, name).get(null);
    }

    public static int intField(Object target, String name) throws Exception {
        return ((Number) get(target, name)).intValue();
    }

    public static long longField(Object target, String name) throws Exception {
        return ((Number) get(target, name)).longValue();
    }

    public static boolean boolField(Object target, String name) throws Exception {
        return (Boolean) get(target, name);
    }

    public static Object call(Object target, String name, Object... args) throws Exception {
        return method(target.getClass(), name, args).invoke(target, args);
    }

    public static Object callStatic(Class<?> type, String name, Object... args) throws Exception {
        return method(type, name, args).invoke(null, args);
    }

    public static Method privateMethod(Class<?> type, String name, Class<?>... params)
        throws Exception {
        Method method = type.getDeclaredMethod(name, params);
        method.setAccessible(true);
        return method;
    }

    public static Method method(Class<?> type, String name, Object... args) throws Exception {
        StringBuilder key = new StringBuilder(type.getName()).append('#').append(name).append('(');
        for (Object arg : args) {
            key.append(arg == null ? "null" : arg.getClass().getName()).append(',');
        }
        String cacheKey = key.append(')').toString();
        Method found = METHODS.get(cacheKey);
        if (found != null) {
            return found;
        }
        Class<?> current = type;
        while (current != null) {
            for (Method candidate : current.getDeclaredMethods()) {
                if (!candidate.getName().equals(name)
                    || candidate.getParameterCount() != args.length) {
                    continue;
                }
                Class<?>[] parameters = candidate.getParameterTypes();
                boolean matches = true;
                for (int i = 0; i < parameters.length; i++) {
                    if (args[i] != null && !wrap(parameters[i]).isInstance(args[i])) {
                        matches = false;
                        break;
                    }
                }
                if (matches) {
                    candidate.setAccessible(true);
                    METHODS.put(cacheKey, candidate);
                    return candidate;
                }
            }
            current = current.getSuperclass();
        }
        throw new NoSuchMethodException(cacheKey);
    }

    public static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return Void.class;
    }

    // ------------------------------------------------------------------
    // DTOs
    // ------------------------------------------------------------------
}
