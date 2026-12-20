package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Voxels stored at block positions already occupied by another block (carpet, stone, ...).
 *
 * <p>A Minecraft block position holds exactly one block, so a voxel field cannot live inside an
 * existing block. This overlay keeps those voxels beside it in world data instead, so voxels can
 * be painted anywhere. Stages 1-2: storage and persistence only - the overlay is not ticked or
 * rendered yet, so it is written and saved but not yet visible or simulated.
 */
public final class VoxelOverlay extends SavedData {
    private static final String DATA_NAME = "powdercraft_voxel_overlays";
    private static final int CELLS = 16 * 16 * 16;

    private final Map<BlockPos, short[]> fields = new HashMap<>();

    /** Per-level instance cache so the hot read path does not hit DimensionDataStorage every call. */
    private static final Map<ServerLevel, VoxelOverlay> CACHE = new WeakHashMap<>();

    private VoxelOverlay() {
    }

    public static VoxelOverlay of(ServerLevel level) {
        VoxelOverlay o = CACHE.get(level);
        if (o == null) {
            o = level.getDataStorage().computeIfAbsent(VoxelOverlay::load, VoxelOverlay::new, DATA_NAME);
            CACHE.put(level, o);
        }
        return o;
    }

    private static VoxelOverlay load(CompoundTag tag) {
        VoxelOverlay o = new VoxelOverlay();
        ListTag list = tag.getList("Fields", Tag.TAG_COMPOUND);
        for (int n = 0; n < list.size(); n++) {
            CompoundTag e = list.getCompound(n);
            BlockPos pos = BlockPos.of(e.getLong("Pos"));
            int[] idx = e.getIntArray("Idx");
            int[] ids = e.getIntArray("Id");
            short[] cells = new short[CELLS];
            int m = Math.min(idx.length, ids.length);
            for (int i = 0; i < m; i++) {
                if (idx[i] >= 0 && idx[i] < CELLS) cells[idx[i]] = (short) ids[i];
            }
            o.fields.put(pos, cells);
        }
        return o;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Map.Entry<BlockPos, short[]> en : fields.entrySet()) {
            short[] cells = en.getValue();
            int nz = 0;
            for (short s : cells) if (s != 0) nz++;
            if (nz == 0) continue;
            int[] idx = new int[nz];
            int[] ids = new int[nz];
            int j = 0;
            for (int i = 0; i < CELLS; i++) {
                if (cells[i] != 0) { idx[j] = i; ids[j] = cells[i]; j++; }
            }
            CompoundTag e = new CompoundTag();
            e.putLong("Pos", en.getKey().asLong());
            e.putIntArray("Idx", idx);
            e.putIntArray("Id", ids);
            list.add(e);
        }
        tag.put("Fields", list);
        return tag;
    }

    /** Voxel id at a cell of an overlaid position, or 0. */
    public int getCell(BlockPos pos, int idx) {
        short[] cells = fields.get(pos);
        return cells == null ? 0 : cells[idx];
    }

    /** Write one cell; returns true if it changed. */
    public boolean setCell(BlockPos pos, int idx, int id) {
        short[] cells = fields.get(pos);
        if (cells == null) {
            if (id == 0) return false;
            cells = new short[CELLS];
            fields.put(pos, cells);
        }
        if (cells[idx] == id) return false;
        cells[idx] = (short) id;
        setDirty();
        if (id == 0) {
            boolean any = false;
            for (short s : cells) if (s != 0) { any = true; break; }
            if (!any) fields.remove(pos);
        }
        return true;
    }
}
