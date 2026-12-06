package io.pzcore.meta;

import io.pzcore.meta.PzCoreMetaCache.RoomD;
import io.pzcore.meta.PzCoreMetaCache.BuildingD;
import io.pzcore.meta.PzCoreMetaCache.CellD;
import io.pzcore.meta.PzCoreMetaCache.InfoD;
import java.io.*;
import java.util.*;

public final class MetaCacheIO {
    private static final int MAX_STRING = 8192;

    public static RoomD[] readRooms(DataInputStream in) throws Exception {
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

    public static BuildingD[] readBuildings(DataInputStream in) throws Exception {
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

    public static CellD[] readCells(DataInputStream in) throws Exception {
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

    public static InfoD readInfo(DataInputStream in) throws Exception {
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

    public static void writeRooms(DataOutputStream out, List<RoomD> rooms) throws Exception {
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

    public static void writeBuildings(DataOutputStream out, List<BuildingD> buildings) throws Exception {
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

    public static void writeCells(DataOutputStream out, List<CellD> cells) throws Exception {
        out.writeInt(cells.size());
        for (CellD cell : cells) {
            out.writeInt(cell.wx);
            out.writeInt(cell.wy);
            writeInfo(out, cell.info);
            writeIntArray(out, cell.rooms);
            writeIntArray(out, cell.buildings);
        }
    }

    public static void writeInfo(DataOutputStream out, InfoD info) throws Exception {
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

    public static int[] readIntArray(DataInputStream in) throws Exception {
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

    public static void writeIntArray(DataOutputStream out, int[] values) throws Exception {
        out.writeInt(values.length);
        for (int value : values) {
            out.writeInt(value);
        }
    }

    public static String readNullableString(DataInputStream in) throws Exception {
        return in.readBoolean() ? in.readUTF() : null;
    }

    public static void writeNullableString(DataOutputStream out, String value) throws Exception {
        out.writeBoolean(value != null);
        if (value != null) {
            out.writeUTF(value.length() > MAX_STRING ? value.substring(0, MAX_STRING) : value);
        }
    }

    // ------------------------------------------------------------------
    // Collect from the live grid
    // ------------------------------------------------------------------

}


