package io.pzcore.meta;


import io.pzcore.agent.PzCoreLog;
import io.pzcore.cache.CacheStore;
import static io.pzcore.meta.MetaReflect.*;
import static io.pzcore.meta.MetaCacheIO.*;
import static io.pzcore.meta.MetaCacheStorage.*;
import static io.pzcore.meta.MetaCollector.*;
import static io.pzcore.meta.MetaSignature.*;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Persistent cache for the static meta-grid built from .lotheader files.
 *
 * The stock CreateStep1/CreateStep2 scan ~4,000 lotheaders and rebuild every
 * cell, room and building on each launch. That data only changes when the game
 * build or the installed map set changes, so the finished grid is written once
 * and read back on the next launch. The save's map_meta.bin still applies its
 * room/building flags afterwards, exactly as before.
 *
 * The cache is loaded just before IsoMetaGrid starts its loader threads. On a
 * hit the threads are skipped and CreateStep2 returns early; the stock
 * consolidateBuildings / addRoomsToAdjacentCells / initIncompleteCells
 * routines are then invoked reflectively so the rebuilt cell graph matches
 * what the stock loader would have produced.
 *
 * Everything here is reflection-based so the agent has no compile-time
 * dependency on projectzomboid.jar. On any error or signature mismatch the
 * grid is reset and the stock loader runs.
 */
public final class PzCoreMetaCache {
    public static final int MAGIC = 0x505A4D47; // PZMG
    public static final int VERSION = 2;
    private static final int MAX_STRING = 8192;

    private static final boolean ENABLED =
        !Boolean.getBoolean("pzcore.metacache.disabled");


    private static final String GRID = "zombie.iso.IsoMetaGrid";
    private static final String CELL = "zombie.iso.IsoMetaCell";
    private static final String LOT = "zombie.iso.LotHeader";
    private static final String ROOM = "zombie.iso.RoomDef";
    private static final String RECT = "zombie.iso.RoomDef$RoomRect";
    private static final String BUILDING = "zombie.iso.BuildingDef";
    private static final String OBJECT = "zombie.iso.MetaObject";
    private static final String ISOLOT = "zombie.iso.IsoLot";
    private static final String WORLDGEN = "zombie.iso.worldgen.WorldGenParams";


    private static volatile boolean loaded;
    private static volatile Object loadedGrid;
    private static volatile boolean saving;
    private static volatile Prepared prepared;
    private static volatile boolean preloadStarted;

    private PzCoreMetaCache() {}

    public static boolean wasLoaded(Object grid) {
        return loaded && loadedGrid == grid;
    }

    /**
     * Grows the grid's loader-thread array before CreateStep1 uses it.
     *
     * The array is allocated in IsoMetaGrid's constructor, which runs before
     * the agent can retransform a preloaded class. Patching the loop bound
     * alone would then index past the old 8-slot array, so resize the live
     * instance here. Future instances get the larger allocation from the
     * retransformed constructor.
     */
    public static void ensureThreadArray(Object grid, int desired) {
        try {
            Field field = grid.getClass().getDeclaredField("threads");
            field.setAccessible(true);
            Object current = field.get(grid);
            int length = current == null ? 0 : Array.getLength(current);
            if (length >= desired) {
                return;
            }

            Class<?> component = Class.forName(
                "zombie.iso.IsoMetaGrid$MetaGridLoaderThread"
            );
            field.set(grid, Array.newInstance(component, desired));
        } catch (Throwable t) {
            PzCoreLog.warn("meta grid thread array resize failed: " + t);
        }
    }

    /**
     * Builds the newest meta-grid graph on a background thread at the main
     * menu. The load then only links cells and runs the stock tail, instead of
     * deserialising 90k rooms and all their rects on the loading thread.
     */
    public static synchronized void preloadAsync() {
        if (!ENABLED || preloadStarted) {
            return;
        }
        preloadStarted = true;

        Thread thread = new Thread(PzCoreMetaCache::preload, "pzcore-meta-preload");
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        thread.start();
    }

    private static void preload() {
        Path cache = null;
        try {
            cache = newestCache();
            if (cache == null) {
                return;
            }

            long start = System.nanoTime();
            long size = Files.size(cache);
            long mtime = Files.getLastModifiedTime(cache).toMillis();

            try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(cache), 1 << 20)
            )) {
                if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                    return;
                }
                long signature = in.readLong();
                int width = in.readInt();
                int height = in.readInt();
                int minX = in.readInt();
                int minY = in.readInt();
                int maxX = in.readInt();
                int maxY = in.readInt();
                String savePath = readNullableString(in);

                RoomD[] rooms = readRooms(in);
                BuildingD[] buildings = readBuildings(in);
                CellD[] cells = readCells(in);
                int[] expected = readIntArray(in);
                Built built = buildObjects(rooms, buildings);

                prepared = new Prepared(
                    cache, size, mtime, signature,
                    width, height, minX, minY, maxX, maxY, savePath,
                    rooms, buildings, cells, expected, built
                );
                PzCoreLog.info(
                    "meta cache preload ready rooms=" + rooms.length
                        + " cells=" + cells.length
                        + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
                );
            }
        } catch (Throwable t) {
            preloadStarted = false;
            Throwable cause = t;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            PzCoreLog.warn("meta cache preload failed: " + cause);
        }
    }

    /** Drops caches whose save no longer exists, then keeps the newest N. */


    /** Called from CreateStep1 just before the loader threads start. */
    public static synchronized boolean tryLoad(Object grid) {
        loaded = false;
        loadedGrid = null;
        // Allow the next menu visit to prebuild again, including after a miss
        // that just wrote a new cache.
        preloadStarted = false;
        if (!ENABLED) {
            return false;
        }

        try {
            Path cache = cacheFile();
            if (!Files.isRegularFile(cache)) {
                // One-time migration from the old seed-only name, but only if
                // its header still belongs to this save (the tutorial used to
                // overwrite that shared file).
                Path legacy = legacyCacheFile();
                if (legacyMatchesCurrentSave(legacy)) {
                    cache = legacy;
                } else {
                    return false;
                }
            }

            long start = System.nanoTime();
            long signatureStart = System.nanoTime();
            long signature = signature();
            long signatureMs = (System.nanoTime() - signatureStart) / 1_000_000L;

            try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(cache), 1 << 20)
            )) {
                if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                    return false;
                }
                if (signature == 0L || in.readLong() != signature) {
                    return false;
                }

                int width = in.readInt();
                int height = in.readInt();
                int minX = in.readInt();
                int minY = in.readInt();
                int maxX = in.readInt();
                int maxY = in.readInt();
                readNullableString(in); // save path (cleanup metadata)

                if (width != intField(grid, "width")
                    || height != intField(grid, "height")
                    || minX != intField(grid, "minX")
                    || minY != intField(grid, "minY")) {
                    return false;
                }

                // If we already built this graph, only link the cells.
                Prepared p = prepared;
                boolean usePrepared = p != null
                    && p.signature == signature
                    && p.width == width && p.height == height
                    && p.minX == minX && p.minY == minY
                    && p.path.toString().equalsIgnoreCase(cache.toString());

                RoomD[] rooms;
                BuildingD[] buildings;
                CellD[] cells;
                int[] expectedBuildings;
                Built built;
                long readMs = 0L;
                long buildMs = 0L;

                if (usePrepared) {
                    rooms = p.rooms;
                    buildings = p.buildings;
                    cells = p.cells;
                    expectedBuildings = p.expected;
                    built = p.built;
                    // Keep prepared for next load (in-memory prebuilt reuse).
                } else {
                    long readStart = System.nanoTime();
                    rooms = readRooms(in);
                    buildings = readBuildings(in);
                    cells = readCells(in);
                    expectedBuildings = readIntArray(in);
                    readMs = (System.nanoTime() - readStart) / 1_000_000L;

                    long buildStart = System.nanoTime();
                    built = buildObjects(rooms, buildings);
                    buildMs = (System.nanoTime() - buildStart) / 1_000_000L;

                    // Cache for next load.
                    try {
                        prepared = new Prepared(cache, Files.size(cache), Files.getLastModifiedTime(cache).toMillis(), signature,
                            width, height, minX, minY, maxX, maxY, "", rooms, buildings, cells, expectedBuildings, built);
                    } catch (Throwable ignored) {}
                }

                if (cells.length == 0) {
                    return false;
                }

                long[] timings = new long[2];
                try {
                    applyCells(grid, cells, built, timings);
                    if (!validate(grid, rooms, buildings, cells, expectedBuildings.length)) {
                        reset(grid);
                        return false;
                    }
                } catch (Throwable t) {
                    reset(grid);
                    throw t;
                }

                loaded = true;
                loadedGrid = grid;
                // Allow the next main-menu visit to prebuild again.
                preloadStarted = false;
                PzCoreLog.info(
                    "meta cache hit cells=" + cells.length
                        + " rooms=" + rooms.length
                        + " buildings=" + buildings.length
                        + " prebuilt=" + usePrepared
                        + " sigMs=" + signatureMs
                        + " readMs=" + readMs
                        + " buildMs=" + buildMs
                        + " cellMs=" + timings[0]
                        + " tailMs=" + timings[1]
                        + " heapMb=" + ((Runtime.getRuntime().totalMemory()
                            - Runtime.getRuntime().freeMemory()) / (1024 * 1024))
                        + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
                );
                return true;
            }
        } catch (Throwable t) {
            loaded = false;
            PzCoreLog.warn("meta cache load failed: " + t);
            return false;
        }
    }

    /** Called from the end of CreateStep2 after the stock loader finished. */
    public static void saveAsync(Object grid) {
        if (!ENABLED || wasLoaded(grid) || saving) {
            return;
        }
        saving = true;

        Thread thread = new Thread(() -> {
            long start = System.nanoTime();
            try {
                long signature = signature();
                if (signature == 0L) {
                    return;
                }

                Path cache = cacheFile();
                Path temp = Path.of(cache.toString() + ".tmp");
                Path parent = cache.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }

                GridD data = collect(grid);

                try (DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(temp), 1 << 20)
                )) {
                    out.writeInt(MAGIC);
                    out.writeInt(VERSION);
                    out.writeLong(signature);
                    out.writeInt(data.width);
                    out.writeInt(data.height);
                    out.writeInt(data.minX);
                    out.writeInt(data.minY);
                    out.writeInt(data.maxX);
                    out.writeInt(data.maxY);
                    writeNullableString(out, data.savePath);
                    writeRooms(out, data.rooms);
                    writeBuildings(out, data.buildings);
                    writeCells(out, data.cells);
                    writeIntArray(out, data.gridBuildings);
                }

                try {
                    Files.move(
                        temp, cache,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (Exception e) {
                    Files.move(temp, cache, StandardCopyOption.REPLACE_EXISTING);
                }

                PzCoreLog.info(
                    "meta cache saved file=" + cache.getFileName()
                        + " rooms=" + data.rooms.size()
                        + " buildings=" + data.buildings.size()
                        + " cells=" + data.cells.size()
                        + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
                );
                pruneCaches();
            } catch (Throwable t) {
                PzCoreLog.warn("meta cache save failed: " + t);
            } finally {
                saving = false;
            }
        }, "pzcore-meta-cache");
        thread.setDaemon(true);
        thread.start();
    }

    // ------------------------------------------------------------------
    // Read / write
    // ------------------------------------------------------------------

    private static Built buildObjects(RoomD[] rooms, BuildingD[] buildings)
        throws Exception {
        Class<?> roomClass = Class.forName(ROOM);
        Class<?> buildingClass = Class.forName(BUILDING);
        Class<?> rectClass = Class.forName(RECT);
        Class<?> objectClass = Class.forName(OBJECT);
        Class<?> cellClass = Class.forName(CELL);

        Method roomBounds = roomClass.getMethod("CalculateBounds");
        Method buildingBounds = buildingClass.getMethod(
            "CalculateBounds", ArrayList.class
        );
        Constructor<?> rectConstructor = rectClass.getConstructor(
            int.class, int.class, int.class, int.class
        );
        Constructor<?> objectConstructor = objectClass.getConstructor(
            int.class, int.class, int.class, roomClass
        );

        Constructor<?> roomConstructor = roomClass.getConstructor(long.class, String.class);
        Constructor<?> buildingConstructor = buildingClass.getConstructor();
        int workers = buildWorkers();

        Object[] roomObjects = new Object[rooms.length];
        parallelFor(rooms.length, workers, i -> {
            RoomD dto = rooms[i];
            Object room = roomConstructor.newInstance(
                dto.id, dto.name == null ? "" : dto.name
            );
            set(room, "metaId", dto.metaId);
            set(room, "level", dto.level);
            set(room, "lightsActive", dto.lightsActive);
            set(room, "explored", dto.explored);
            set(room, "doneSpawn", dto.doneSpawn);
            set(room, "roofFixed", dto.roofFixed);
            set(room, "userDefined", dto.userDefined);
            set(room, "spawnCount", dto.spawnCount);
            set(room, "indoorZombies", dto.indoorZombies);

            List<Object> rects = (List<Object>) get(room, "rects");
            for (int r = 0; r < dto.rects.length; r += 4) {
                rects.add(rectConstructor.newInstance(
                    dto.rects[r], dto.rects[r + 1], dto.rects[r + 2], dto.rects[r + 3]
                ));
            }
            roomBounds.invoke(room);

            List<Object> objects = (List<Object>) get(room, "objects");
            for (int o = 0; o < dto.objects.length; o += 4) {
                Object obj = objectConstructor.newInstance(
                    dto.objects[o], dto.objects[o + 1], dto.objects[o + 2], room
                );
                set(obj, "used", dto.objects[o + 3] != 0);
                objects.add(obj);
            }
            roomObjects[i] = room;
        });

        Object[] buildingObjects = new Object[buildings.length];
        parallelFor(buildings.length, workers, i -> {
            BuildingD dto = buildings[i];
            Object building = buildingConstructor.newInstance();
            set(building, "id", dto.id);
            set(building, "metaId", dto.metaId);
            set(building, "minLevel", dto.minLevel);
            set(building, "maxLevel", dto.maxLevel);
            set(building, "seen", dto.seen);
            set(building, "hasBeenVisited", dto.hasBeenVisited);
            set(building, "alarmed", dto.alarmed);
            set(building, "userDefined", dto.userDefined);
            set(building, "stash", dto.stash);
            set(building, "lootRespawnHour", dto.lootRespawnHour);
            set(building, "alarmDecay", dto.alarmDecay);
            set(building, "food", dto.food);
            set(building, "keyId", dto.keyId);
            set(building, "keySpawned", dto.keySpawned);
            set(building, "collapseRectX", dto.collapseX);
            set(building, "collapseRectY", dto.collapseY);
            set(building, "collapseRectX2", dto.collapseX2);
            set(building, "collapseRectY2", dto.collapseY2);

            List<Object> target = (List<Object>) get(building, "rooms");
            for (int index : dto.rooms) {
                Object room = roomObjects[index];
                target.add(room);
                set(room, "building", building);
            }
            List<Object> empty = (List<Object>) get(building, "emptyoutside");
            for (int index : dto.emptyOutside) {
                Object room = roomObjects[index];
                empty.add(room);
                set(room, "building", building);
            }
            buildingBounds.invoke(building, new ArrayList<>());
            buildingObjects[i] = building;
        });

        return new Built(roomObjects, buildingObjects, cellClass, buildingClass);
    }

    @SuppressWarnings("unchecked")
    private static void applyCells(
        Object grid,
        CellD[] cells,
        Built built,
        long[] timings
    ) throws Exception {
        long applyStart = System.nanoTime();
        Object[] roomObjects = built.roomObjects;
        Object[] buildingObjects = built.buildingObjects;
        Class<?> cellClass = built.cellClass;
        Class<?> buildingClass = built.buildingClass;

        int gridMinX = intField(grid, "minX");
        int gridMinY = intField(grid, "minY");
        Method setCell = grid.getClass().getMethod(
            "setCell", int.class, int.class, cellClass
        );

        parallelFor(cells.length, buildWorkers(), cellIndex -> {
            CellD dto = cells[cellIndex];
            Object cell = cellClass.getConstructor(int.class, int.class)
                .newInstance(dto.wx, dto.wy);
            applyInfo(cell, dto.info, dto.wx, dto.wy);

            List<Object> roomList = (List<Object>) get(cell, "roomList");
            Map<Long, Object> roomsById = (Map<Long, Object>) get(cell, "rooms");
            Object roomByMetaId = get(cell, "roomByMetaId");
            Method putRoomMeta = trovePut(roomByMetaId);
            for (int index : dto.rooms) {
                Object room = roomObjects[index];
                roomList.add(room);
                roomsById.put((Long) get(room, "id"), room);
                putRoomMeta.invoke(roomByMetaId, get(room, "metaId"), room);
            }

            List<Object> buildingList = (List<Object>) get(cell, "buildings");
            Object buildingByMetaId = get(cell, "buildingByMetaId");
            Method putBuildingMeta = trovePut(buildingByMetaId);
            for (int index : dto.buildings) {
                Object building = buildingObjects[index];
                buildingList.add(building);
                putBuildingMeta.invoke(buildingByMetaId, get(building, "metaId"), building);
            }

            setCell.invoke(grid, dto.wx - gridMinX, dto.wy - gridMinY, cell);
        });

        timings[0] = (System.nanoTime() - applyStart) / 1_000_000L;

        // Reproduce the stock CreateStep2 tail so the chunk room lists and the
        // adjacent-cell additions are identical to a real loader run.
        long tailStart = System.nanoTime();
        List<Object> gridBuildings = (List<Object>) get(grid, "buildings");
        gridBuildings.clear();

        Method consolidate = privateMethod(grid.getClass(), "consolidateBuildings");
        consolidate.invoke(grid);

        Method adjacent = privateMethod(
            grid.getClass(), "addRoomsToAdjacentCells", buildingClass
        );
        for (Object building : new ArrayList<>(gridBuildings)) {
            adjacent.invoke(grid, building);
        }

        Method incomplete = privateMethod(grid.getClass(), "initIncompleteCells");
        incomplete.invoke(grid);
        timings[1] = (System.nanoTime() - tailStart) / 1_000_000L;
    }

    private static void applyInfo(Object cell, InfoD dto, int wx, int wy) throws Exception {
        Object info = callStatic(Class.forName(ISOLOT), "getHeader", wx, wy);
        if (info == null) {
            info = Class.forName(LOT).getConstructor(int.class, int.class)
                .newInstance(wx, wy);
        }
        set(info, "version", dto.version);
        set(info, "width", dto.width);
        set(info, "height", dto.height);
        set(info, "minLevel", dto.minLevel);
        set(info, "maxLevel", dto.maxLevel);
        set(info, "fixed2x", dto.fixed2x);
        List<Object> tiles = (List<Object>) get(info, "tilesUsed");
        tiles.clear();
        tiles.addAll(dto.tiles);
        for (int i = 0; i < dto.intensity.length; i++) {
            call(info, "setZombieIntensity", i, dto.intensity[i]);
        }
        set(info, "fileName", dto.fileName);
        set(info, "absoluteFilePath", dto.absoluteFilePath);
        boolean[] adjacent = (boolean[]) get(info, "adjacentCells");
        System.arraycopy(dto.adjacent, 0, adjacent, 0, Math.min(8, dto.adjacent.length));
        set(cell, "info", info);
    }

    @FunctionalInterface
    private interface IndexTask {
        void run(int index) throws Exception;
    }

    private static Method trovePut(Object map) throws Exception {
        return map.getClass().getMethod("put", long.class, Object.class);
    }

    /** Cheap structural check so a silently wrong decode falls back to stock. */
    private static boolean validate(
        Object grid,
        RoomD[] rooms,
        BuildingD[] buildings,
        CellD[] cells,
        int expectedGridBuildings
    ) throws Exception {
        if (((List<?>) get(grid, "buildings")).size() != expectedGridBuildings) {
            return false;
        }

        int minX = intField(grid, "minX");
        int minY = intField(grid, "minY");
        for (CellD dto : cells) {
            Object cell = call(grid, "getCell", dto.wx - minX, dto.wy - minY);
            if (cell == null || get(cell, "info") == null) {
                return false;
            }
            if (((List<?>) get(cell, "roomList")).size() != dto.rooms.length
                || ((List<?>) get(cell, "buildings")).size() != dto.buildings.length) {
                return false;
            }
        }
        return true;
    }

    /** Clears a partially applied grid so the stock loader can run cleanly. */
    private static void reset(Object grid) {
        try {
            int width = intField(grid, "width");
            int height = intField(grid, "height");
            Object fresh = Array.newInstance(
                Class.forName(CELL), width, height
            );
            field(grid.getClass(), "grid").set(grid, fresh);
            ((List<?>) get(grid, "buildings")).clear();
        } catch (Throwable t) {
            PzCoreLog.warn("meta cache reset failed: " + t);
        }
    }

    // ------------------------------------------------------------------
    // Signature
    // ------------------------------------------------------------------

    /**
     * One cache file per world seed. The base map set is shared, but the
     * zombie voronoi and procedural cell bounds are seed-specific, so keying
     * by seed keeps several saves fast instead of thrashing a single file.
     */
    /** Save directory recorded with the cache, used to drop caches of deleted saves. */
    public static final class Header {
        final int version;
        final String savePath;

        Header(int version, String savePath) {
            this.version = version;
            this.savePath = savePath;
        }
    }

    public static final class MapMeta {
        String dir;
        int priority;
        List<Stat> stats;
    }

    public static final class Stat {
        String key;
        String path;
        long size;
        long mtime;
        boolean ok;
    }

    public static final class Built {
        final Object[] roomObjects;
        final Object[] buildingObjects;
        final Class<?> cellClass;
        final Class<?> buildingClass;

        Built(
            Object[] roomObjects,
            Object[] buildingObjects,
            Class<?> cellClass,
            Class<?> buildingClass
        ) {
            this.roomObjects = roomObjects;
            this.buildingObjects = buildingObjects;
            this.cellClass = cellClass;
            this.buildingClass = buildingClass;
        }
    }

    public static final class Prepared {
        final Path path;
        final long size;
        final long mtime;
        final long signature;
        final int width;
        final int height;
        final int minX;
        final int minY;
        final int maxX;
        final int maxY;
        final String savePath;
        final RoomD[] rooms;
        final BuildingD[] buildings;
        final CellD[] cells;
        final int[] expected;
        final Built built;

        Prepared(
            Path path,
            long size,
            long mtime,
            long signature,
            int width,
            int height,
            int minX,
            int minY,
            int maxX,
            int maxY,
            String savePath,
            RoomD[] rooms,
            BuildingD[] buildings,
            CellD[] cells,
            int[] expected,
            Built built
        ) {
            this.path = path;
            this.size = size;
            this.mtime = mtime;
            this.signature = signature;
            this.width = width;
            this.height = height;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.savePath = savePath;
            this.rooms = rooms;
            this.buildings = buildings;
            this.cells = cells;
            this.expected = expected;
            this.built = built;
        }
    }

    public static final class RoomD {
        long id;
        long metaId;
        String name;
        int level;
        int x;
        int y;
        int x2;
        int y2;
        int area;
        boolean lightsActive;
        boolean explored;
        boolean doneSpawn;
        boolean roofFixed;
        boolean userDefined;
        int spawnCount;
        int indoorZombies;
        int building;
        int[] rects;
        int[] objects;
    }

    public static final class BuildingD {
        long id;
        long metaId;
        int x;
        int y;
        int x2;
        int y2;
        int minLevel;
        int maxLevel;
        boolean seen;
        boolean hasBeenVisited;
        boolean alarmed;
        boolean userDefined;
        String stash;
        int lootRespawnHour;
        int alarmDecay;
        int food;
        int keyId;
        int keySpawned;
        int collapseX;
        int collapseY;
        int collapseX2;
        int collapseY2;
        int[] rooms;
        int[] emptyOutside;
    }

    public static final class CellD {
        int wx;
        int wy;
        InfoD info;
        int[] rooms;
        int[] buildings;
    }

    public static final class InfoD {
        int width;
        int height;
        int minLevel;
        int maxLevel;
        int version;
        boolean fixed2x;
        List<String> tiles;
        byte[] intensity;
        String fileName;
        String absoluteFilePath;
        boolean[] adjacent;
    }

    public static final class GridD {
        int width;
        int height;
        int minX;
        int minY;
        int maxX;
        int maxY;
        String savePath;
        List<RoomD> rooms;
        List<BuildingD> buildings;
        List<CellD> cells;
        int[] gridBuildings;
    }
}



