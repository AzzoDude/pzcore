package io.pzcore.meta;

import io.pzcore.meta.PzCoreMetaCache.*;
import java.util.*;
import static io.pzcore.meta.MetaReflect.*;
import static io.pzcore.meta.MetaCacheStorage.*;

public final class MetaCollector {
    public static GridD collect(Object grid) throws Exception {
        GridD data = new GridD();
        data.width = intField(grid, "width");
        data.height = intField(grid, "height");
        data.minX = intField(grid, "minX");
        data.minY = intField(grid, "minY");
        data.maxX = intField(grid, "maxX");
        data.maxY = intField(grid, "maxY");
        data.savePath = currentSavePath();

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

    public static InfoD collectInfo(Object info) throws Exception {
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

    public static void addIndexed(Object collection, IdentityHashMap<Object, Integer> index, List<Object> values) {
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

    public static int[] indexList(Object collection, IdentityHashMap<Object, Integer> index) {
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
}

