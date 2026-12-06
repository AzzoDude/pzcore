package io.pzcore.hook;


import io.pzcore.agent.PzCoreLog;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Small runtime guards for hot game methods.
 */
public final class PzCoreGameHooks {
    private static final boolean SERVER = detectServer();
    private static final boolean CHECK_VEHICLE_ZONES = Boolean.parseBoolean(
        System.getProperty("pzcore.vehiclezone.check", SERVER ? "false" : "true")
    );

    private static boolean detectServer() {
        try {
            return io.pzcore.agent.PzCoreModState.isServerMode();
        } catch (Throwable ignored) {
            return "true".equalsIgnoreCase(System.getProperty("zomboid.server"));
        }
    }

    private static Field vehicleZonesField;
    private static Object lastGrid;
    private static int lastVehicleZoneCount = -1;
    private static Object lastVehicleZoneTail;
    private static long skippedVehicleChecks;
    private static boolean probeLogged;

    private PzCoreGameHooks() {}

    /**
     * IsoMetaGrid.checkVehiclesZones() is O(n^2) and doMapZones calls it once
     * per map directory. On dedicated servers the validation is pure map-data
     * sanity checking and costs ~1.4s on first load, so it is skipped by
     * default (restore with -Dpzcore.vehiclezone.check=true). When enabled, we
     * still skip redundant rescans when the zone list did not change.
     */
    public static synchronized boolean shouldSkipVehicleZoneCheck(Object grid) {
        if (!probeLogged) {
            probeLogged = true;
            PzCoreLog.info("vehicle zone guard active server=" + SERVER
                + " check=" + CHECK_VEHICLE_ZONES);
        }

        if (!CHECK_VEHICLE_ZONES) {
            skippedVehicleChecks++;
            return true;
        }

        try {
            if (vehicleZonesField == null) {
                vehicleZonesField = grid.getClass().getDeclaredField("vehiclesZones");
                vehicleZonesField.setAccessible(true);
            }

            Object value = vehicleZonesField.get(grid);
            if (!(value instanceof List<?> zones)) {
                return false;
            }

            int size = zones.size();
            Object tail = size == 0 ? null : zones.get(size - 1);
            if (grid == lastGrid
                && size == lastVehicleZoneCount
                && tail == lastVehicleZoneTail) {
                skippedVehicleChecks++;
                return true;
            }

            lastGrid = grid;
            lastVehicleZoneCount = size;
            lastVehicleZoneTail = tail;
            return false;
        } catch (Throwable t) {
            PzCoreLog.warn("vehicle zone guard failed: " + t);
            return false;
        }
    }

    public static synchronized long skippedVehicleChecks() {
        return skippedVehicleChecks;
    }

    /** Called at the start of every load so a reused grid is always rechecked. */
    public static synchronized void resetLoadState() {
        lastGrid = null;
        lastVehicleZoneCount = -1;
        lastVehicleZoneTail = null;
        skippedVehicleChecks = 0;
    }

    /**
     * Faithful O(n) replacement for IsoMetaGrid.checkVehiclesZones() (stock is O(n^2)
     * and calls ArrayList.remove() in the middle). Duplicates are identified by identical
     * bounds (x,y,w,h), same as stock. Keeps the first occurrence, removes later ones.
     */
    @SuppressWarnings("unchecked")
    public static void checkVehiclesZonesFast(Object grid) {
        try {
            // doMapZones calls this once per map directory; skip when the zone
            // list has not changed since the previous pass.
            if (shouldSkipVehicleZoneCheck(grid)) return;
            if (vehicleZonesField == null) {
                vehicleZonesField = grid.getClass().getDeclaredField("vehiclesZones");
                vehicleZonesField.setAccessible(true);
            }
            Object value = vehicleZonesField.get(grid);
            if (!(value instanceof List<?> raw)) {
                return;
            }
            List<Object> zones = (List<Object>) raw;
            int n = zones.size();
            if (n < 2) return;

            // DOD-ish: parallel primitive arrays, no per-zone objects.
            int[] xs = new int[n];
            int[] ys = new int[n];
            int[] ws = new int[n];
            int[] hs = new int[n];
            for (int i = 0; i < n; i++) {
                Object z = zones.get(i);
                xs[i] = getInt(z, "x");
                ys[i] = getInt(z, "y");
                ws[i] = getInt(z, "w");
                hs[i] = getInt(z, "h");
            }

            boolean[] remove = new boolean[n];
            int removeCount = 0;
            for (int i = 0; i < n; i++) {
                if (remove[i]) continue;
                int x = xs[i], y = ys[i], w = ws[i], h = hs[i];
                for (int j = i + 1; j < n; j++) {
                    if (!remove[j] && xs[j] == x && ys[j] == y && ws[j] == w && hs[j] == h) {
                        remove[j] = true;
                        removeCount++;
                    }
                }
            }
            if (removeCount == 0) return;

            int write = 0;
            for (int i = 0; i < n; i++) {
                if (!remove[i]) {
                    if (write != i) zones.set(write, zones.get(i));
                    write++;
                }
            }
            for (int i = n - 1; i >= write; i--) {
                zones.remove(i);
            }
        } catch (Throwable t) {
            PzCoreLog.warn("vehicle zone fast check failed: " + t);
        }
    }

    private static int getInt(Object obj, String field) throws Exception {
        Field f = obj.getClass().getField(field); // Zone fields are public
        return f.getInt(obj);
    }
}
