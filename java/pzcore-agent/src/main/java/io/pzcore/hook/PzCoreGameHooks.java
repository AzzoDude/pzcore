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
}
