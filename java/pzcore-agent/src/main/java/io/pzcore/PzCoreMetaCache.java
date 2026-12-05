package io.pzcore;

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
    private static final int MAGIC = 0x505A4D47; // PZMG
    private static final int VERSION = 1;
    private static final int MAX_STRING = 8192;

    private static final boolean ENABLED =
        !Boolean.getBoolean("pzcore.metacache.disabled");

    private static final Path CACHE_DIR = Path.of(
        System.getProperty("user.home"), "Zomboid", "PzCore"
    );

    private static final String GRID = "zombie.iso.IsoMetaGrid";
    private static final String CELL = "zombie.iso.IsoMetaCell";
    private static final String LOT = "zombie.iso.LotHeader";
    private static final String ROOM = "zombie.iso.RoomDef";
    private static final String RECT = "zombie.iso.RoomDef$RoomRect";
    private static final String BUILDING = "zombie.iso.BuildingDef";
    private static final String OBJECT = "zombie.iso.MetaObject";
    private static final String ISOLOT = "zombie.iso.IsoLot";
    private static final String WORLDGEN = "zombie.iso.worldgen.WorldGenParams";

    private static final Map<String, Field> FIELDS = new ConcurrentHashMap<>();
    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();

    private static volatile boolean loaded;
    private static volatile Object loadedGrid;
    private static volatile boolean saving;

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

    /** Called from CreateStep1 just before the loader threads start. */
    public static synchronized boolean tryLoad(Object grid) {
        loaded = false;
        if (!ENABLED) {
            return false;
        }

        try {
            Path cache = cacheFile();
            if (!Files.isRegularFile(cache)) {
                return false;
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
                in.readInt(); // maxX
                in.readInt(); // maxY

                // Read and validate the whole file before touching the live
                // grid, so a truncated file can fall back cleanly.
                long readStart = System.nanoTime();
                RoomD[] rooms = readRooms(in);
                BuildingD[] buildings = readBuildings(in);
                CellD[] cells = readCells(in);
                int[] expectedBuildings = readIntArray(in);
                long readMs = (System.nanoTime() - readStart) / 1_000_000L;

                if (cells.length == 0) {
                    return false;
                }

                if (width != intField(grid, "width")
                    || height != intField(grid, "height")
                    || minX != intField(grid, "minX")
                    || minY != intField(grid, "minY")) {
                    return false;
                }

                long[] timings = new long[2];
                try {
                    apply(grid, rooms, buildings, cells, timings);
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
                PzCoreLog.info(
                    "meta cache hit cells=" + cells.length
                        + " rooms=" + rooms.length
                        + " buildings=" + buildings.length
                        + " sigMs=" + signatureMs
                        + " readMs=" + readMs
                        + " buildMs=" + timings[0]
                        + " tailMs=" + timings[1]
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
                    "meta cache saved rooms=" + data.rooms.size()
                        + " buildings=" + data.buildings.size()
                        + " cells=" + data.cells.size()
                        + " ms=" + ((System.nanoTime() - start) / 1_000_000L)
                );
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

    private static RoomD[] readRooms(DataInputStream in) throws Exception {
        int count = in.readInt();
        if (count < 0 || count > 2_000_000) {
            throw new IllegalStateException("bad room count " + count);
        }
        RoomD[] rooms = new RoomD[count];
        for (int i = 0; i < count; i++) {
            RoomD room = new RoomD();
            room.id = in.readLong();
            room.metaId = in.readLong();
            room.name = readNullableString(in);
            room.level = in.readInt();
            room.x = in.readInt();
            room.y = in.readInt();
            room.x2 = in.readInt();
            room.y2 = in.readInt();
            room.area = in.readInt();
            room.lightsActive = in.readBoolean();
            room.explored = in.readBoolean();
            room.doneSpawn = in.readBoolean();
            room.roofFixed = in.readBoolean();
            room.userDefined = in.readBoolean();
            room.spawnCount = in.readInt();
            room.indoorZombies = in.readInt();
            room.building = in.readInt();
            int rects = in.readInt();
            if (rects < 0 || rects > 1_000_000) {
                throw new IllegalStateException("bad rect count " + rects);
            }
            room.rects = new int[rects * 4];
            for (int r = 0; r < room.rects.length; r++) {
                room.rects[r] = in.readInt();
            }
            int objects = in.readInt();
            if (objects < 0 || objects > 1_000_000) {
                throw new IllegalStateException("bad object count " + objects);
            }
            room.objects = new int[objects * 4];
            for (int o = 0; o < objects; o++) {
                room.objects[o * 4] = in.readInt();
                room.objects[o * 4 + 1] = in.readInt();
                room.objects[o * 4 + 2] = in.readInt();
                room.objects[o * 4 + 3] = in.readBoolean() ? 1 : 0;
            }
            rooms[i] = room;
        }
        return rooms;
    }

    private static BuildingD[] readBuildings(DataInputStream in) throws Exception {
        int count = in.readInt();
        if (count < 0 || count > 2_000_000) {
            throw new IllegalStateException("bad building count " + count);
        }
        BuildingD[] buildings = new BuildingD[count];
        for (int i = 0; i < count; i++) {
            BuildingD building = new BuildingD();
            building.id = in.readLong();
            building.metaId = in.readLong();
            building.x = in.readInt();
            building.y = in.readInt();
            building.x2 = in.readInt();
            building.y2 = in.readInt();
            building.minLevel = in.readInt();
            building.maxLevel = in.readInt();
            building.seen = in.readBoolean();
            building.hasBeenVisited = in.readBoolean();
            building.alarmed = in.readBoolean();
            building.userDefined = in.readBoolean();
            building.stash = readNullableString(in);
            building.lootRespawnHour = in.readInt();
            building.alarmDecay = in.readInt();
            building.food = in.readInt();
            building.keyId = in.readInt();
            building.keySpawned = in.readInt();
            building.collapseX = in.readInt();
            building.collapseY = in.readInt();
            building.collapseX2 = in.readInt();
            building.collapseY2 = in.readInt();
            building.rooms = readIntArray(in);
            building.emptyOutside = readIntArray(in);
            buildings[i] = building;
        }
        return buildings;
    }

    private static CellD[] readCells(DataInputStream in) throws Exception {
        int count = in.readInt();
        if (count < 0 || count > 2_000_000) {
            throw new IllegalStateException("bad cell count " + count);
        }
        CellD[] cells = new CellD[count];
        for (int i = 0; i < count; i++) {
            CellD cell = new CellD();
            cell.wx = in.readInt();
            cell.wy = in.readInt();
            cell.info = readInfo(in);
            cell.rooms = readIntArray(in);
            cell.buildings = readIntArray(in);
            cells[i] = cell;
        }
        return cells;
    }

    private static InfoD readInfo(DataInputStream in) throws Exception {
        InfoD info = new InfoD();
        info.width = in.readInt();
        info.height = in.readInt();
        info.minLevel = in.readInt();
        info.maxLevel = in.readInt();
        info.version = in.readInt();
        info.fixed2x = in.readBoolean();
        int tiles = in.readInt();
        if (tiles < 0 || tiles > 1_000_000) {
            throw new IllegalStateException("bad tile count " + tiles);
        }
        info.tiles = new ArrayList<>(tiles);
        for (int i = 0; i < tiles; i++) {
            info.tiles.add(in.readUTF());
        }
        info.intensity = new byte[1024];
        in.readFully(info.intensity);
        info.fileName = readNullableString(in);
        info.absoluteFilePath = readNullableString(in);
        info.adjacent = new boolean[8];
        for (int i = 0; i < 8; i++) {
            info.adjacent[i] = in.readBoolean();
        }
        return info;
    }

    private static void writeRooms(DataOutputStream out, List<RoomD> rooms) throws Exception {
        out.writeInt(rooms.size());
        for (RoomD room : rooms) {
            out.writeLong(room.id);
            out.writeLong(room.metaId);
            writeNullableString(out, room.name);
            out.writeInt(room.level);
            out.writeInt(room.x);
            out.writeInt(room.y);
            out.writeInt(room.x2);
            out.writeInt(room.y2);
            out.writeInt(room.area);
            out.writeBoolean(room.lightsActive);
            out.writeBoolean(room.explored);
            out.writeBoolean(room.doneSpawn);
            out.writeBoolean(room.roofFixed);
            out.writeBoolean(room.userDefined);
            out.writeInt(room.spawnCount);
            out.writeInt(room.indoorZombies);
            out.writeInt(room.building);
            int rects = room.rects.length / 4;
            out.writeInt(rects);
            for (int value : room.rects) {
                out.writeInt(value);
            }
            int objects = room.objects.length / 4;
            out.writeInt(objects);
            for (int o = 0; o < objects; o++) {
                out.writeInt(room.objects[o * 4]);
                out.writeInt(room.objects[o * 4 + 1]);
                out.writeInt(room.objects[o * 4 + 2]);
                out.writeBoolean(room.objects[o * 4 + 3] != 0);
            }
        }
    }

    private static void writeBuildings(DataOutputStream out, List<BuildingD> buildings) throws Exception {
        out.writeInt(buildings.size());
        for (BuildingD building : buildings) {
            out.writeLong(building.id);
            out.writeLong(building.metaId);
            out.writeInt(building.x);
            out.writeInt(building.y);
            out.writeInt(building.x2);
            out.writeInt(building.y2);
            out.writeInt(building.minLevel);
            out.writeInt(building.maxLevel);
            out.writeBoolean(building.seen);
            out.writeBoolean(building.hasBeenVisited);
            out.writeBoolean(building.alarmed);
            out.writeBoolean(building.userDefined);
            writeNullableString(out, building.stash);
            out.writeInt(building.lootRespawnHour);
            out.writeInt(building.alarmDecay);
            out.writeInt(building.food);
            out.writeInt(building.keyId);
            out.writeInt(building.keySpawned);
            out.writeInt(building.collapseX);
            out.writeInt(building.collapseY);
            out.writeInt(building.collapseX2);
            out.writeInt(building.collapseY2);
            writeIntArray(out, building.rooms);
            writeIntArray(out, building.emptyOutside);
        }
    }

    private static void writeCells(DataOutputStream out, List<CellD> cells) throws Exception {
        out.writeInt(cells.size());
        for (CellD cell : cells) {
            out.writeInt(cell.wx);
            out.writeInt(cell.wy);
            writeInfo(out, cell.info);
            writeIntArray(out, cell.rooms);
            writeIntArray(out, cell.buildings);
        }
    }

    private static void writeInfo(DataOutputStream out, InfoD info) throws Exception {
        out.writeInt(info.width);
        out.writeInt(info.height);
        out.writeInt(info.minLevel);
        out.writeInt(info.maxLevel);
        out.writeInt(info.version);
        out.writeBoolean(info.fixed2x);
        out.writeInt(info.tiles.size());
        for (String tile : info.tiles) {
            out.writeUTF(tile);
        }
        out.write(info.intensity);
        writeNullableString(out, info.fileName);
        writeNullableString(out, info.absoluteFilePath);
        for (boolean adjacent : info.adjacent) {
            out.writeBoolean(adjacent);
        }
    }

    private static int[] readIntArray(DataInputStream in) throws Exception {
        int count = in.readInt();
        if (count < 0 || count > 4_000_000) {
            throw new IllegalStateException("bad array count " + count);
        }
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.readInt();
        }
        return values;
    }

    private static void writeIntArray(DataOutputStream out, int[] values) throws Exception {
        out.writeInt(values.length);
        for (int value : values) {
            out.writeInt(value);
        }
    }

    private static String readNullableString(DataInputStream in) throws Exception {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static void writeNullableString(DataOutputStream out, String value) throws Exception {
        out.writeBoolean(value != null);
        if (value != null) {
            out.writeUTF(value.length() > MAX_STRING ? value.substring(0, MAX_STRING) : value);
        }
    }

    // ------------------------------------------------------------------
    // Collect from the live grid
    // ------------------------------------------------------------------

    private static GridD collect(Object grid) throws Exception {
        GridD data = new GridD();
        data.width = intField(grid, "width");
        data.height = intField(grid, "height");
        data.minX = intField(grid, "minX");
        data.minY = intField(grid, "minY");
        data.maxX = intField(grid, "maxX");
        data.maxY = intField(grid, "maxY");

        IdentityHashMap<Object, Integer> roomIndex = new IdentityHashMap<>();
        IdentityHashMap<Object, Integer> buildingIndex = new IdentityHashMap<>();
        List<Object> roomObjects = new ArrayList<>();
        List<Object> buildingObjects = new ArrayList<>();

        List<Object> cells = new ArrayList<>();
        for (int x = 0; x < data.width; x++) {
            for (int y = 0; y < data.height; y++) {
                Object cell = call(grid, "getCell", x, y);
                if (cell == null || get(cell, "info") == null) {
                    continue;
                }
                cells.add(cell);
                addIndexed(get(cell, "roomList"), roomIndex, roomObjects);
                addIndexed(get(cell, "buildings"), buildingIndex, buildingObjects);
            }
        }
        addIndexed(get(grid, "buildings"), buildingIndex, buildingObjects);

        data.rooms = new ArrayList<>(roomObjects.size());
        for (Object room : roomObjects) {
            RoomD dto = new RoomD();
            dto.id = longField(room, "id");
            dto.metaId = longField(room, "metaId");
            dto.name = (String) get(room, "name");
            dto.level = intField(room, "level");
            dto.x = intField(room, "x");
            dto.y = intField(room, "y");
            dto.x2 = intField(room, "x2");
            dto.y2 = intField(room, "y2");
            dto.area = intField(room, "area");
            dto.lightsActive = boolField(room, "lightsActive");
            dto.explored = boolField(room, "explored");
            dto.doneSpawn = boolField(room, "doneSpawn");
            dto.roofFixed = boolField(room, "roofFixed");
            dto.userDefined = boolField(room, "userDefined");
            dto.spawnCount = intField(room, "spawnCount");
            dto.indoorZombies = intField(room, "indoorZombies");
            Object building = get(room, "building");
            if (building != null && !buildingIndex.containsKey(building)) {
                buildingIndex.put(building, buildingObjects.size());
                buildingObjects.add(building);
            }
            dto.building = building == null ? -1 : buildingIndex.getOrDefault(building, -1);

            List<?> rects = (List<?>) get(room, "rects");
            dto.rects = new int[rects.size() * 4];
            for (int i = 0; i < rects.size(); i++) {
                Object rect = rects.get(i);
                dto.rects[i * 4] = intField(rect, "x");
                dto.rects[i * 4 + 1] = intField(rect, "y");
                dto.rects[i * 4 + 2] = intField(rect, "w");
                dto.rects[i * 4 + 3] = intField(rect, "h");
            }

            List<?> objects = (List<?>) get(room, "objects");
            dto.objects = new int[objects.size() * 4];
            for (int i = 0; i < objects.size(); i++) {
                Object obj = objects.get(i);
                dto.objects[i * 4] = intField(obj, "type");
                dto.objects[i * 4 + 1] = intField(obj, "x");
                dto.objects[i * 4 + 2] = intField(obj, "y");
                dto.objects[i * 4 + 3] = boolField(obj, "used") ? 1 : 0;
            }
            data.rooms.add(dto);
        }

        data.buildings = new ArrayList<>(buildingObjects.size());
        for (Object building : buildingObjects) {
            BuildingD dto = new BuildingD();
            dto.id = longField(building, "id");
            dto.metaId = longField(building, "metaId");
            dto.x = intField(building, "x");
            dto.y = intField(building, "y");
            dto.x2 = intField(building, "x2");
            dto.y2 = intField(building, "y2");
            dto.minLevel = intField(building, "minLevel");
            dto.maxLevel = intField(building, "maxLevel");
            dto.seen = boolField(building, "seen");
            dto.hasBeenVisited = boolField(building, "hasBeenVisited");
            dto.alarmed = boolField(building, "alarmed");
            dto.userDefined = boolField(building, "userDefined");
            dto.stash = (String) get(building, "stash");
            dto.lootRespawnHour = intField(building, "lootRespawnHour");
            dto.alarmDecay = intField(building, "alarmDecay");
            dto.food = intField(building, "food");
            dto.keyId = intField(building, "keyId");
            dto.keySpawned = intField(building, "keySpawned");
            dto.collapseX = intField(building, "collapseRectX");
            dto.collapseY = intField(building, "collapseRectY");
            dto.collapseX2 = intField(building, "collapseRectX2");
            dto.collapseY2 = intField(building, "collapseRectY2");
            dto.rooms = indexList(get(building, "rooms"), roomIndex);
            dto.emptyOutside = indexList(get(building, "emptyoutside"), roomIndex);
            data.buildings.add(dto);
        }

        data.cells = new ArrayList<>(cells.size());
        for (Object cell : cells) {
            CellD dto = new CellD();
            dto.wx = intField(cell, "wx");
            dto.wy = intField(cell, "wy");
            dto.info = collectInfo(get(cell, "info"));
            dto.rooms = indexList(get(cell, "roomList"), roomIndex);
            dto.buildings = indexList(get(cell, "buildings"), buildingIndex);
            data.cells.add(dto);
        }

        data.gridBuildings = indexList(get(grid, "buildings"), buildingIndex);
        return data;
    }

    private static InfoD collectInfo(Object info) throws Exception {
        InfoD dto = new InfoD();
        dto.width = intField(info, "width");
        dto.height = intField(info, "height");
        dto.minLevel = intField(info, "minLevel");
        dto.maxLevel = intField(info, "maxLevel");
        dto.version = intField(info, "version");
        dto.fixed2x = boolField(info, "fixed2x");
        List<?> tiles = (List<?>) get(info, "tilesUsed");
        dto.tiles = new ArrayList<>(tiles.size());
        for (Object tile : tiles) {
            dto.tiles.add(String.valueOf(tile));
        }
        byte[] intensity = (byte[]) call(info, "getZombieIntensity");
        dto.intensity = intensity == null ? new byte[1024] : intensity.clone();
        dto.fileName = (String) get(info, "fileName");
        dto.absoluteFilePath = (String) get(info, "absoluteFilePath");
        Object adjacent = get(info, "adjacentCells");
        dto.adjacent = ((boolean[]) adjacent).clone();
        return dto;
    }

    private static void addIndexed(Object collection, IdentityHashMap<Object, Integer> index, List<Object> values) {
        if (!(collection instanceof Iterable<?> iterable)) {
            return;
        }
        for (Object value : iterable) {
            if (value != null && !index.containsKey(value)) {
                index.put(value, values.size());
                values.add(value);
            }
        }
    }

    private static int[] indexList(Object collection, IdentityHashMap<Object, Integer> index) {
        if (!(collection instanceof Iterable<?> iterable)) {
            return new int[0];
        }
        List<Integer> values = new ArrayList<>();
        for (Object value : iterable) {
            Integer i = index.get(value);
            if (i != null) {
                values.add(i);
            }
        }
        int[] result = new int[values.size()];
        for (int i = 0; i < values.size(); i++) {
            result[i] = values.get(i);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Apply to the live grid
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static void apply(
        Object grid,
        RoomD[] rooms,
        BuildingD[] buildings,
        CellD[] cells,
        long[] timings
    ) throws Exception {
        long applyStart = System.nanoTime();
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

        int gridMinX = intField(grid, "minX");
        int gridMinY = intField(grid, "minY");
        Method setCell = grid.getClass().getMethod(
            "setCell", int.class, int.class, cellClass
        );

        for (CellD dto : cells) {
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
        }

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

    private static int buildWorkers() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(cores, 8));
    }

    private static void parallelFor(int count, int workers, IndexTask task)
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
    private static Path cacheFile() {
        String key = "default";
        try {
            Object gen = staticGet(Class.forName(WORLDGEN), "INSTANCE");
            if (gen != null) {
                long seed = ((Number) call(gen, "getSeed")).longValue();
                String seedString = String.valueOf(call(gen, "getSeedString"));
                key = Long.toHexString(seed) + "-" + Integer.toHexString(seedString.hashCode());
            }
        } catch (Throwable ignored) {
            // Fall back to a shared file for this process.
        }
        return CACHE_DIR.resolve("meta-grid-" + key + ".bin");
    }

    private static long signature() {
        try {
            long hash = 1469598103934665603L;

            Object core = callStatic(Class.forName("zombie.core.Core"), "getInstance");
            if (core != null) {
                hash = mix(hash, String.valueOf(call(core, "getGameVersion")));
            }

            Object gen = staticGet(Class.forName(WORLDGEN), "INSTANCE");
            if (gen != null) {
                hash = mix(hash, String.valueOf(call(gen, "getSeed")));
                hash = mix(hash, String.valueOf(call(gen, "getSeedString")));
                hash = mix(hash, String.valueOf(call(gen, "getMinXCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMinYCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMaxXCell")));
                hash = mix(hash, String.valueOf(call(gen, "getMaxYCell")));
            }

            Object mapFiles = staticGet(Class.forName(ISOLOT), "MapFiles");
            if (!(mapFiles instanceof List<?> list) || list.isEmpty()) {
                return 0L;
            }
            hash = mix(hash, Integer.toString(list.size()));
            for (Object mapFilesEntry : list) {
                hash = mix(hash, String.valueOf(get(mapFilesEntry, "mapDirectoryAbsolutePath")));
                hash = mix(hash, Integer.toString(intField(mapFilesEntry, "priority")));
                Object names = get(mapFilesEntry, "infoFileNames");
                Object headers = get(mapFilesEntry, "infoHeaders");
                if (!(names instanceof Map<?, ?> map) || !(headers instanceof Map<?, ?> headerMap)) {
                    continue;
                }
                List<String> keys = new ArrayList<>();
                for (Object key : headerMap.keySet()) {
                    keys.add(String.valueOf(key));
                }
                keys.sort(String::compareTo);
                for (String key : keys) {
                    hash = mix(hash, key);
                    String path = String.valueOf(map.get(key));
                    hash = mix(hash, path);
                    try {
                        Path file = Path.of(path);
                        hash = mix(hash, Long.toString(Files.size(file)));
                        hash = mix(hash, Long.toString(
                            Files.getLastModifiedTime(file).toMillis()
                        ));
                    } catch (Exception ignored) {
                        hash = mix(hash, "?");
                    }
                }
            }
            return hash;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static long mix(long hash, String value) {
        hash ^= value.hashCode();
        return hash * 1099511628211L;
    }

    // ------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------

    private static Field field(Class<?> type, String name) throws Exception {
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

    private static Object get(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        field(target.getClass(), name).set(target, value);
    }

    private static Object staticGet(Class<?> type, String name) throws Exception {
        return field(type, name).get(null);
    }

    private static int intField(Object target, String name) throws Exception {
        return ((Number) get(target, name)).intValue();
    }

    private static long longField(Object target, String name) throws Exception {
        return ((Number) get(target, name)).longValue();
    }

    private static boolean boolField(Object target, String name) throws Exception {
        return (Boolean) get(target, name);
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        return method(target.getClass(), name, args).invoke(target, args);
    }

    private static Object callStatic(Class<?> type, String name, Object... args) throws Exception {
        return method(type, name, args).invoke(null, args);
    }

    private static Method privateMethod(Class<?> type, String name, Class<?>... params)
        throws Exception {
        Method method = type.getDeclaredMethod(name, params);
        method.setAccessible(true);
        return method;
    }

    private static Method method(Class<?> type, String name, Object... args) throws Exception {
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

    private static Class<?> wrap(Class<?> type) {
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

    private static final class RoomD {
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

    private static final class BuildingD {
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

    private static final class CellD {
        int wx;
        int wy;
        InfoD info;
        int[] rooms;
        int[] buildings;
    }

    private static final class InfoD {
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

    private static final class GridD {
        int width;
        int height;
        int minX;
        int minY;
        int maxX;
        int maxY;
        List<RoomD> rooms;
        List<BuildingD> buildings;
        List<CellD> cells;
        int[] gridBuildings;
    }
}
