package io.pzcore.agent;

/**
 * Central property access. Keeps defaults/keys in one place and avoids scattered
 * System.getProperty calls.
 *
 * <p>Agent code runs early; this class must stay dependency-free.
 */
public final class PzCoreProps {
    private PzCoreProps() {}

    public static boolean bool(String key, boolean def) {
        String v = System.getProperty(key);
        if (v == null) return def;
        if (v.isEmpty()) return true;
        return Boolean.parseBoolean(v);
    }

    public static boolean boolProp(String key) {
        return Boolean.getBoolean(key);
    }

    public static int integer(String key, int def, int min, int max) {
        String v = System.getProperty(key);
        if (v == null || v.isEmpty()) return def;
        try {
            int n = Integer.parseInt(v.trim());
            if (n < min) return min;
            if (n > max) return max;
            return n;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static long longInt(String key, long def, long min, long max) {
        String v = System.getProperty(key);
        if (v == null || v.isEmpty()) return def;
        try {
            long n = Long.parseLong(v.trim());
            if (n < min) return min;
            if (n > max) return max;
            return n;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static String str(String key, String def) {
        String v = System.getProperty(key);
        return (v == null || v.isEmpty()) ? def : v;
    }
}
