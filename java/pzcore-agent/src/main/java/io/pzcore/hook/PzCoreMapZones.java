package io.pzcore.hook;

import io.pzcore.agent.PzCoreLog;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Fast replacement / prewarm for Lua OnLoadMapZones handlers.
 * Reads map zone lua files directly and calls the same Java registration APIs.
 * Falls back to Lua on any error.
 */
public final class PzCoreMapZones {
    private static volatile boolean logged;
    private static volatile Methods M;
    private static final ConcurrentHashMap<String, List<ZoneRec>> PARSED = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> PARSE_LOCKS = new ConcurrentHashMap<>();
    private static volatile boolean prewarmed;

    private PzCoreMapZones() {}

    public static boolean handle(String event) {
        if (!"OnLoadMapZones".equals(event)) return false;
        String mode = System.getProperty("pzcore.mapzones.fast", "auto").trim().toLowerCase();
        if ("false".equals(mode) || "off".equals(mode) || "0".equals(mode)) return false;
        boolean force = "true".equals(mode) || "on".equals(mode) || "1".equals(mode);
        if (!force) {
            // auto: only when vanilla handler count (3 metazone + 1 basements) is present.
            // Avoids skipping mod OnLoadMapZones handlers.
            int n = onLoadMapZonesCallbackCount();
            if (n != 4) {
                if (!logged) {
                    logged = true;
                    PzCoreLog.info("map zones fast path skipped (handlers=" + n + ", need 4 for auto; set -Dpzcore.mapzones.fast=true to force)");
                }
                return false;
            }
        }
        try {
            long start = System.nanoTime();
            loadAll();
            long ms = (System.nanoTime() - start) / 1_000_000L;
            PzCoreLog.info("map zones fast path ms=" + ms + (force ? " (forced)" : " (auto)"));
            logged = true;
            return true;
        } catch (Throwable t) {
            PzCoreLog.warn("map zones fast path failed, falling back to Lua: " + t);
            return false;
        }
    }

    private static int onLoadMapZonesCallbackCount() {
        try {
            Class<?> lem = Class.forName("zombie.Lua.LuaEventManager");
            java.lang.reflect.Field f = lem.getDeclaredField("EventMap");
            f.setAccessible(true);
            Object map = f.get(null);
            if (!(map instanceof java.util.Map<?, ?> m)) return -1;
            Object ev = m.get("OnLoadMapZones");
            if (ev == null) return -1;
            java.lang.reflect.Field cb = ev.getClass().getField("callbacks");
            Object list = cb.get(ev);
            if (list instanceof java.util.List<?> l) return l.size();
            return -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Pre-parse map zone files on background threads to warm OS cache + parse cache. */
    public static synchronized void prewarmAsync() {
        if (prewarmed) return;
        prewarmed = true;
        Thread t = new Thread(PzCoreMapZones::prewarm, "pzcore-mapzones-prewarm");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private static void prewarm() {
        long start = System.nanoTime();
        try {
            // Scan disk only (no game API calls) to avoid init-order races.
            Path maps = Path.of("media", "maps");
            if (!Files.isDirectory(maps)) {
                prewarmed = false;
                return;
            }
            List<Path> filesToParse = new ArrayList<>(64);
            try (var stream = Files.list(maps)) {
                stream.filter(Files::isDirectory).forEach(dir -> {
                    for (String name : new String[] {"objects.lua", "regions.lua", "roomtones.lua", "spawnOrigins.lua"}) {
                        Path p = dir.resolve(name);
                        if (Files.isRegularFile(p)) filesToParse.add(p);
                    }
                });
            }
            if (filesToParse.isEmpty()) {
                prewarmed = false;
                return;
            }
            int n = Math.max(2, Math.min(Runtime.getRuntime().availableProcessors(), 8));
            ExecutorService ex = Executors.newFixedThreadPool(n, r -> {
                Thread th = new Thread(r, "pzcore-mapzones-parse");
                th.setDaemon(true);
                th.setPriority(Thread.NORM_PRIORITY - 1);
                return th;
            });
            List<Future<?>> futures = new ArrayList<>(filesToParse.size());
            for (Path p : filesToParse) {
                futures.add(ex.submit(() -> {
                    try { parseZoneFileCached(p); } catch (Throwable ignored) {}
                }));
            }
            for (Future<?> f : futures) {
                try { f.get(); } catch (Throwable ignored) {}
            }
            ex.shutdown();
            long ms = (System.nanoTime() - start) / 1_000_000L;
            PzCoreLog.info("map zones prewarm files=" + filesToParse.size() + " parsed=" + PARSED.size() + " threads=" + n + " ms=" + ms);
        } catch (Throwable t) {
            prewarmed = false;
            PzCoreLog.warn("map zones prewarm failed: " + t);
        }
    }

    private static List<ZoneRec> parseZoneFileCached(Path file) throws IOException {
        String key = file.toString();
        List<ZoneRec> cached = PARSED.get(key);
        if (cached != null) return cached;
        Object lock = PARSE_LOCKS.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            cached = PARSED.get(key);
            if (cached != null) return cached;
            List<ZoneRec> parsed = parseZoneFileNative(file);
            if (parsed == null) parsed = parseZoneFile(file);
            PARSED.put(key, parsed);
            return parsed;
        }
    }

    private static List<ZoneRec> parseZoneFileNative(Path file) {
        try {
            byte[] buf = io.pzcore.ffi.PzCoreFFI.mapZonesParse(file.toString());
            if (buf == null || buf.length < 12) return null;
            ByteBuf b = new ByteBuf(buf);
            int magic = b.u32();
            if (magic != 0x504D5A31) return null;
            int ver = b.u32();
            if (ver != 1) return null;
            int count = b.u32();
            ArrayList<ZoneRec> out = new ArrayList<>(count);
            for (int n = 0; n < count; n++) {
                ZoneRec r = new ZoneRec();
                r.name = b.str();
                r.type = b.str();
                r.x = b.i32(); r.y = b.i32(); r.z = b.i32(); r.width = b.i32(); r.height = b.i32();
                r.geometry = b.str(); if (r.geometry.isEmpty()) r.geometry = null;
                r.lineWidth = b.str(); if (r.lineWidth.isEmpty()) r.lineWidth = null;
                int pc = b.u32();
                if (pc > 0) {
                    ArrayList<Object> pts = new ArrayList<>(pc);
                    for (int k = 0; k < pc; k++) pts.add(Integer.valueOf(b.i32()));
                    r.points = pts;
                }
                int propCount = b.u16();
                if (propCount > 0) {
                    HashMap<String, Object> props = new HashMap<>(propCount * 2);
                    for (int k = 0; k < propCount; k++) {
                        String key = b.str();
                        int vt = b.u8();
                        Object val = switch (vt) {
                            case 1 -> b.u8() != 0 ? Boolean.TRUE : Boolean.FALSE;
                            case 2 -> Integer.valueOf((int) b.i64());
                            case 3 -> Double.valueOf(Double.longBitsToDouble(b.i64raw()));
                            case 4 -> b.str();
                            default -> null;
                        };
                        props.put(key, val);
                    }
                    r.properties = props;
                }
                out.add(r);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class ByteBuf {
        private final byte[] b;
        private int p;
        ByteBuf(byte[] b) { this.b = b; }
        int u8() { return b[p++] & 0xFF; }
        int u16() { int v = (b[p] & 0xFF) | ((b[p+1] & 0xFF) << 8); p += 2; return v; }
        int i32() { int v = (b[p] & 0xFF) | ((b[p+1] & 0xFF) << 8) | ((b[p+2] & 0xFF) << 16) | ((b[p+3] & 0xFF) << 24); p += 4; return v; }
        int u32() { return i32(); }
        long i64() { long lo = i32() & 0xFFFFFFFFL; long hi = i32() & 0xFFFFFFFFL; return lo | (hi << 32); }
        long i64raw() { return i64(); }
        String str() {
            int len = u16();
            String s = new String(b, p, len, StandardCharsets.UTF_8);
            p += len;
            return s;
        }
    }

    private static void loadAll() throws Exception {
        Methods m = methods();
        Object world = m.worldInstance.get(null);
        if (world == null) throw new IllegalStateException("IsoWorld.instance is null");
        Object meta = m.getMetaGrid.invoke(world);

        List<String> dirs = getLotDirectories(m, meta);
        // Lua: for i=dirs:size(),1,-1
        for (int i = dirs.size() - 1; i >= 0; i--) {
            String dirName = dirs.get(i);
            loadDir(m, world, meta, dirName);
        }
        // Faithful final result, cheaper than per-dir check (zones only accumulate).
        m.checkVehiclesZones.invoke(world);
        // doSpawnOrigins
        for (int i = dirs.size() - 1; i >= 0; i--) {
            loadSpawnOrigins(m, world, dirs.get(i));
        }
        // initDefaultStreetData
        m.registerNavZones.invoke(world);
    }

    @SuppressWarnings("unchecked")
    private static List<String> getLotDirectories(Methods m, Object meta) throws Exception {
        Object dirs = m.getLotDirectories.invoke(meta);
        ArrayList<String> out = new ArrayList<>((List<String>) dirs);
        return out;
    }

    private static void loadDir(Methods m, Object world, Object meta, String dirName) throws Exception {
        String base = "media/maps/" + dirName;
        Path objects = Path.of(base, "objects.lua");
        if (Files.isRegularFile(objects)) {
            m.removeZonesForLotDirectory.invoke(world, dirName);
            for (ZoneRec v : parseZoneFileCached(objects)) {
                handleObject(m, world, meta, dirName, objects.toString(), v);
            }
        }
        Path regions = Path.of(base, "regions.lua");
        if (Files.isRegularFile(regions)) {
            for (ZoneRec v : parseZoneFileCached(regions)) {
                handleRegion(m, world, meta, regions.toString(), v);
            }
        }
        loadRoomTones(m, world, dirName);
    }

    private static void loadRoomTones(Methods m, Object world, String dirName) throws Exception {
        Path file = Path.of("media/maps/" + dirName + "/roomtones.lua");
        if (!Files.isRegularFile(file)) return;
        for (ZoneRec v : parseZoneFileCached(file)) {
            if ("RoomTone".equals(v.type)) {
                registerRoomTone(m, world, v, file.toString());
            }
        }
    }

    private static void loadSpawnOrigins(Methods m, Object world, String dirName) throws Exception {
        Path file = Path.of("media/maps/" + dirName + "/spawnOrigins.lua");
        if (!Files.isRegularFile(file)) return;
        for (ZoneRec v : parseZoneFileCached(file)) {
            if ("SpawnOrigin".equals(v.type)) {
                m.registerSpawnOrigin.invoke(world, v.x, v.y, v.width, v.height, toKahluaTable(m, v.properties));
            }
        }
    }

    private static void handleObject(Methods m, Object world, Object meta, String dirName, String file, ZoneRec v) throws Exception {
        String type = v.type == null ? "" : v.type;
        if ("Vegitation".equals(type) || "DeepForest".equals(type) || "Forest".equals(type)
                || "TownZone".equals(type) || "Farm".equals(type) || "FarmLand".equals(type)
                || "TrailerPark".equals(type) || "Nav".equals(type)) return;

        switch (type) {
            case "Animal" -> handleAnimalZone(m, world, meta, v);
            case "Basement" -> handleBasementSpawnLocation(m, dirName, v);
            case "Mannequin" -> handleMannequinZone(m, world, v, file);
            case "RoomTone" -> { /* commented out in Lua for objects.lua */ }
            case "SpawnOrigin" -> m.registerSpawnOrigin.invoke(world, v.x, v.y, v.width, v.height, toKahluaTable(m, v.properties));
            case "WaterFlow" -> handleWaterFlow(m, world, v, file);
            case "WaterZone" -> handleWaterZone(m, world, v, file);
            case "Region", "BuildingName" -> registerZone(m, world, v);
            default -> {
                if (v.geometry != null) {
                    if (v.lineWidth != null) {
                        if (v.properties == null) v.properties = new HashMap<>();
                        v.properties.put("LineWidth", v.lineWidth);
                    }
                    registerGeometryZone(m, meta, v);
                } else if ("WorldGen".equals(type)) {
                    m.registerWorldGenZone.invoke(meta, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
                } else {
                    Object vzone = m.registerVehiclesZone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
                    if (vzone == null) registerZone(m, world, v);
                }
            }
        }
    }

    private static void handleRegion(Methods m, Object world, Object meta, String file, ZoneRec v) throws Exception {
        String type = v.type == null ? "" : v.type;
        if ("Mannequin".equals(type)) {
            handleMannequinZone(m, world, v, file);
        } else if ("Region".equals(type) || "BuildingName".equals(type)) {
            registerZone(m, world, v);
        } else {
            Object vzone = m.registerVehiclesZone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
            if (vzone == null) registerZone(m, world, v);
        }
    }

    private static void registerZone(Methods m, Object world, ZoneRec v) throws Exception {
        m.registerZone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.width, v.height);
    }

    private static void registerRoomTone(Methods m, Object world, ZoneRec v, String file) throws Exception {
        if (v.properties == null) { PzCoreLog.warn("RoomTone missing properties in " + file); return; }
        m.registerRoomTone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
    }

    private static void handleAnimalZone(Methods m, Object world, Object meta, ZoneRec v) throws Exception {
        if (v.geometry != null) {
            registerGeometryZone(m, meta, v);
            return;
        }
        m.registerAnimalZone.invoke(meta, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
    }

    private static void handleBasementSpawnLocation(Methods m, String dirName, ZoneRec v) throws Exception {
        Class<?> basements;
        try {
            basements = gameClass("zombie.iso.worldgen.basements.Basements");
        } catch (ClassNotFoundException e) {
            return; // not present on this PZ version
        }
        Object api = basements.getMethod("getAPIv1").invoke(null);
        api.getClass().getMethod("registerBasementSpawnLocation", String.class, String.class, String.class,
                int.class, int.class, int.class, int.class, int.class, m.kahluaTable)
            .invoke(api, dirName, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
    }

    private static void handleMannequinZone(Methods m, Object world, ZoneRec v, String file) throws Exception {
        if (v.properties == null) { PzCoreLog.warn("Mannequin zone missing properties in " + file); return; }
        m.registerMannequinZone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.width, v.height, toKahluaTable(m, v.properties));
    }

    private static void handleWaterFlow(Methods m, Object world, ZoneRec v, String file) throws Exception {
        if (v.properties == null) { warnWaterFlowOnce(file, "missing properties"); return; }
        Object dir = v.properties.get("WaterDirection");
        Object speed = v.properties.get("WaterSpeed");
        if (dir == null || speed == null) { warnWaterFlowOnce(file, "missing property"); return; }
        // Lua passes (x,y,WaterDirection,WaterSpeed). Java signature is (float,float,float,float) in this build.
        m.registerWaterFlow.invoke(world, (float) v.x, (float) v.y, toFloat(dir), toFloat(speed));
    }

    private static void handleWaterZone(Methods m, Object world, ZoneRec v, String file) throws Exception {
        if (v.properties == null) { PzCoreLog.warn("WaterZone missing properties in " + file); return; }
        if (!v.properties.containsKey("WaterGround") || !v.properties.containsKey("WaterShore")) {
            PzCoreLog.warn("WaterZone missing property in " + file); return;
        }
        boolean shore = toBool(v.properties.get("WaterShore"));
        boolean ground = toBool(v.properties.get("WaterGround"));
        m.registerWaterZone.invoke(world, (float) v.x, (float) v.y, (float) (v.x + v.width), (float) (v.y + v.height),
                shore ? 1.0f : 0.0f, ground ? 1.0f : 0.0f);
    }

    private static void registerGeometryZone(Methods m, Object meta, ZoneRec v) throws Exception {
        m.registerGeometryZone.invoke(meta, v.name, v.type, v.z, v.geometry, toKahluaNumberArray(m, v.points), toKahluaTable(m, v.properties));
    }

    private static Object toKahluaTable(Methods m, Map<String, Object> props) throws Exception {
        if (props == null) return null;
        Object table = newTable(m);
        for (Map.Entry<String, Object> e : props.entrySet()) {
            m.rawset.invoke(table, e.getKey(), e.getValue());
        }
        return table;
    }

    private static Object toKahluaNumberArray(Methods m, List<Object> points) throws Exception {
        if (points == null) return null;
        Object table = newTable(m);
        for (int i = 0; i < points.size(); i++) {
            m.rawset.invoke(table, Double.valueOf(i + 1), toDouble(points.get(i)));
        }
        return table;
    }

    private static Object newTable(Methods m) throws Exception {
        if (m.tableCtor.getParameterCount() == 1) {
            return m.tableCtor.newInstance(new HashMap<String, Object>(4));
        }
        return m.tableCtor.newInstance();
    }

    private static Double toDouble(Object o) {
        if (o instanceof Double d) return d;
        if (o instanceof Number n) return Double.valueOf(n.doubleValue());
        try { return Double.valueOf(String.valueOf(o)); } catch (Exception e) { return 0d; }
    }
    private static final java.util.Set<String> WATER_FLOW_WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void warnWaterFlowOnce(String file, String reason) {
        if (WATER_FLOW_WARNED.add(file)) {
            PzCoreLog.warn("WaterFlow " + reason + " in " + file + " (further entries suppressed)");
        }
    }

    private static float toFloat(Object o) {
        if (o instanceof Number n) return n.floatValue();
        try { return Float.parseFloat(String.valueOf(o)); } catch (Exception e) { return 0f; }
    }
    private static boolean toBool(Object o) {
        if (o instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(o));
    }

    // --- reflection cache ---
    private static final class Methods {
        final Class<?> kahluaTable;
        final Class<?> kahluaTableImpl;
        final java.lang.reflect.Constructor<?> tableCtor;
        final Method rawset;
        final java.lang.reflect.Field worldInstance;
        final Method getMetaGrid;
        final Method getLotDirectories;
        final Method removeZonesForLotDirectory;
        final Method checkVehiclesZones;
        final Method registerNavZones;
        final Method registerZone;
        final Method registerVehiclesZone;
        final Method registerMannequinZone;
        final Method registerRoomTone;
        final Method registerSpawnOrigin;
        final Method registerWaterFlow;
        final Method registerWaterZone;
        final Method registerAnimalZone;
        final Method registerGeometryZone;
        final Method registerWorldGenZone;
        Methods() throws Exception {
            Class<?> world = gameClass("zombie.iso.IsoWorld");
            Class<?> meta = gameClass("zombie.iso.IsoMetaGrid");
            kahluaTable = gameClass("se.krka.kahlua.vm.KahluaTable");
            kahluaTableImpl = resolveKahluaTableImpl();
            java.lang.reflect.Constructor<?> ctor;
            try { ctor = kahluaTableImpl.getDeclaredConstructor(java.util.Map.class); }
            catch (NoSuchMethodException e) { ctor = kahluaTableImpl.getDeclaredConstructor(); }
            ctor.setAccessible(true);
            tableCtor = ctor;
            rawset = kahluaTableImpl.getMethod("rawset", Object.class, Object.class);
            worldInstance = world.getField("instance");
            getMetaGrid = world.getMethod("getMetaGrid");
            getLotDirectories = meta.getMethod("getLotDirectories");
            removeZonesForLotDirectory = world.getMethod("removeZonesForLotDirectory", String.class);
            checkVehiclesZones = world.getMethod("checkVehiclesZones");
            registerNavZones = world.getMethod("registerNavZones");
            registerZone = world.getMethod("registerZone", String.class, String.class, int.class, int.class, int.class, int.class, int.class);
            registerVehiclesZone = world.getMethod("registerVehiclesZone", String.class, String.class, int.class, int.class, int.class, int.class, int.class, kahluaTable);
            registerMannequinZone = world.getMethod("registerMannequinZone", String.class, String.class, int.class, int.class, int.class, int.class, int.class, kahluaTable);
            registerRoomTone = world.getMethod("registerRoomTone", String.class, String.class, int.class, int.class, int.class, int.class, int.class, kahluaTable);
            registerSpawnOrigin = world.getMethod("registerSpawnOrigin", int.class, int.class, int.class, int.class, kahluaTable);
            registerWaterFlow = world.getMethod("registerWaterFlow", float.class, float.class, float.class, float.class);
            registerWaterZone = world.getMethod("registerWaterZone", float.class, float.class, float.class, float.class, float.class, float.class);
            registerAnimalZone = meta.getMethod("registerAnimalZone", String.class, String.class, int.class, int.class, int.class, int.class, int.class, kahluaTable);
            registerGeometryZone = meta.getMethod("registerGeometryZone", String.class, String.class, int.class, String.class, kahluaTable, kahluaTable);
            registerWorldGenZone = meta.getMethod("registerWorldGenZone", String.class, String.class, int.class, int.class, int.class, int.class, int.class, kahluaTable);
            for (Method m : new Method[] {getMetaGrid, getLotDirectories, removeZonesForLotDirectory, checkVehiclesZones, registerNavZones, registerZone, registerVehiclesZone, registerMannequinZone, registerRoomTone, registerSpawnOrigin, registerWaterFlow, registerWaterZone, registerAnimalZone, registerGeometryZone, registerWorldGenZone, rawset}) {
                m.setAccessible(true);
            }
        }
    }

    private static Methods methods() throws Exception {
        Methods m = M;
        if (m == null) {
            m = new Methods();
            M = m;
        }
        return m;
    }

    private static Class<?> resolveKahluaTableImpl() throws ClassNotFoundException {
        for (String name : new String[] {
                "se.krka.kahlua.j2se.KahluaTableImpl",
                "se.krka.kahlua.vm.KahluaTableImpl",
                "zombie.network.PZNetKahluaTableImpl"
        }) {
            try {
                return gameClass(name);
            } catch (Throwable ignored) {}
        }
        throw new ClassNotFoundException("No KahluaTableImpl found");
    }

    private static Class<?> gameClass(String name) throws ClassNotFoundException {
        // Prefer game/app classloader (PZ classes may not be visible to agent loader).
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {}
        try {
            ClassLoader cl = Class.forName("zombie.iso.IsoWorld").getClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {}
        try {
            ClassLoader cl = PzCoreMapZones.class.getClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {}
        return Class.forName(name);
    }

    // --- parser ---
    private static final class ZoneRec {
        String name; String type; String geometry; String lineWidth;
        int x, y, z, width, height;
        Map<String, Object> properties;
        List<Object> points;
    }

    private static List<ZoneRec> parseZoneFile(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Parser p = new Parser(text);
        return p.parseRoot();
    }

    private static final class Parser {
        private final String s; private int i;
        Parser(String s) { this.s = s; }
        List<ZoneRec> parseRoot() {
            skipTo('='); skipTo('{'); i++;
            ArrayList<ZoneRec> out = new ArrayList<>(1024);
            while (i < s.length()) {
                skipWs();
                if (i >= s.length()) break;
                char c = s.charAt(i);
                if (c == '}') { i++; break; }
                if (c == '{') { ZoneRec r = parseRecord(); if (r != null) out.add(r); }
                else i++;
            }
            return out;
        }
        ZoneRec parseRecord() {
            if (i < s.length() && s.charAt(i) == '{') i++;
            ZoneRec r = new ZoneRec();
            while (i < s.length()) {
                skipWs(); if (i >= s.length()) break;
                char c = s.charAt(i);
                if (c == '}') { i++; break; }
                if (c == ',') { i++; continue; }
                if (isIdentStart(c)) {
                    String key = readIdent(); skipWs(); if (i < s.length() && s.charAt(i) == '=') i++; skipWs();
                    Object val = readValue(); assign(r, key, val);
                } else i++;
            }
            return r;
        }
        private void assign(ZoneRec r, String key, Object val) {
            switch (key) {
                case "name" -> r.name = val == null ? "" : String.valueOf(val);
                case "type" -> r.type = val == null ? "" : String.valueOf(val);
                case "x" -> r.x = toIntVal(val);
                case "y" -> r.y = toIntVal(val);
                case "z" -> r.z = toIntVal(val);
                case "width" -> r.width = toIntVal(val);
                case "height" -> r.height = toIntVal(val);
                case "geometry" -> r.geometry = val == null ? null : String.valueOf(val);
                case "lineWidth" -> r.lineWidth = val == null ? null : String.valueOf(val);
                case "properties" -> { if (val instanceof Map) { @SuppressWarnings("unchecked") Map<String,Object> m=(Map<String,Object>)val; r.properties=m; } }
                case "points" -> { if (val instanceof List) { @SuppressWarnings("unchecked") List<Object> l=(List<Object>)val; r.points=l; } }
                default -> {}
            }
        }
        private Object readValue() {
            skipWs(); if (i >= s.length()) return null;
            char c = s.charAt(i);
            if (c == '"') return readString();
            if (c == '{') return readTable();
            if (c == '-' || (c >= '0' && c <= '9')) return readNumber();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("nil", i)) { i += 3; return null; }
            if (isIdentStart(c)) return readIdent();
            return null;
        }
        private Object readTable() {
            i++; skipWs();
            if (i < s.length() && s.charAt(i) == '}') { i++; return new HashMap<String,Object>(); }
            // peek to decide map vs array
            int j = i; boolean map = false;
            while (j < s.length()) {
                char c = s.charAt(j);
                if (Character.isWhitespace(c) || c == ',') { j++; continue; }
                if (c == '}') break;
                if (isIdentStart(c)) {
                    int k=j; while (k < s.length() && isIdentPart(s.charAt(k))) k++;
                    int m=k; while (m < s.length() && Character.isWhitespace(s.charAt(m))) m++;
                    if (m < s.length() && s.charAt(m) == '=') map = true;
                }
                break;
            }
            return map ? readMapBody() : readArrayBody();
        }
        private Map<String, Object> readMapBody() {
            Map<String, Object> m = new HashMap<>();
            while (i < s.length()) {
                skipWs(); if (i >= s.length()) break; char c = s.charAt(i);
                if (c == '}') { i++; break; }
                if (c == ',') { i++; continue; }
                if (isIdentStart(c)) { String key=readIdent(); skipWs(); if (i<s.length()&&s.charAt(i)=='=') i++; skipWs(); m.put(key, readValue()); }
                else i++;
            }
            return m;
        }
        private List<Object> readArrayBody() {
            ArrayList<Object> list = new ArrayList<>();
            while (i < s.length()) {
                skipWs(); if (i >= s.length()) break; char c = s.charAt(i);
                if (c == '}') { i++; break; }
                if (c == ',') { i++; continue; }
                list.add(readValue());
            }
            return list;
        }
        private String readString() {
            char quote = s.charAt(i++);
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == quote) break;
                if (c == '\\' && i < s.length()) {
                    char n = s.charAt(i++);
                    sb.append(switch (n) { case 'n'->'\n'; case 'r'->'\r'; case 't'->'\t'; case '\\'->'\\'; case '"'->'"'; case '\''->'\''; default->n; });
                } else sb.append(c);
            }
            return sb.toString();
        }
        private Object readNumber() {
            int start=i; if (i<s.length()&&s.charAt(i)=='-') i++; boolean dot=false;
            while (i<s.length()) { char c=s.charAt(i); if (c>='0'&&c<='9'){i++;continue;} if (c=='.'&&!dot){dot=true;i++;continue;} break; }
            String num=s.substring(start,i);
            try { if (dot) return Double.valueOf(num); long v=Long.parseLong(num); if (v>=Integer.MIN_VALUE&&v<=Integer.MAX_VALUE) return Integer.valueOf((int)v); return Long.valueOf(v); }
            catch (NumberFormatException e) { return Double.valueOf(0); }
        }
        private String readIdent() { int st=i; while (i<s.length()&&isIdentPart(s.charAt(i))) i++; return s.substring(st,i); }
        private void skipWs() {
            while (i<s.length()) { char c=s.charAt(i); if (Character.isWhitespace(c)) { i++; continue; } if (c=='-'&&i+1<s.length()&&s.charAt(i+1)=='-') { while(i<s.length()&&s.charAt(i)!='\n') i++; continue; } break; }
        }
        private void skipTo(char target) { while (i<s.length() && s.charAt(i)!=target) i++; }
        private static boolean isIdentStart(char c){ return (c>='A'&&c<='Z')||(c>='a'&&c<='z')||c=='_'; }
        private static boolean isIdentPart(char c){ return isIdentStart(c)||(c>='0'&&c<='9'); }
        private static int toIntVal(Object v){ if (v instanceof Integer n) return n; if (v instanceof Number n) return n.intValue(); if (v==null) return 0; try { return (int) Double.parseDouble(String.valueOf(v)); } catch(Exception e){ return 0; } }
    }
}
