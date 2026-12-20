package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-player history for the Atomizer's undo button.
 *
 * <p>Only direct voxel writes made through {@link DustWorld} are recorded. A snapshot stores the
 * complete state of the affected voxel before the write, so undo also restores heat, pressure,
 * lifetime, cohesion and movement instead of merely clearing the new pixel. Undo restores every
 * voxel from the most recent run of placements of one element.</p>
 */
public final class VoxelUndo {
    private static final int MAX = 2000;
    private static final Map<UUID, Deque<Entry>> HISTORY = new HashMap<>();

    private VoxelUndo() {}

    /** A complete pre-write snapshot of one world voxel, tagged with the element that was written. */
    public static final class Entry {
        final BlockPos field;
        final int index;
        final int id;
        final float temp;
        final byte life;
        final byte exposure;
        final byte drops;
        final float pressure;
        final byte src;
        final byte rainbow;
        final int tint;
        final float vx;
        final float vy;
        final float vz;
        final int anchor;
        final boolean local;
        final int writtenId;

        private Entry(BlockPos field, int index, int id, float temp, byte life, byte exposure,
                      byte drops, float pressure, byte src, byte rainbow, int tint, float vx, float vy,
                      float vz, int anchor, boolean local, int writtenId) {
            this.field = field;
            this.index = index;
            this.id = id;
            this.temp = temp;
            this.life = life;
            this.exposure = exposure;
            this.drops = drops;
            this.pressure = pressure;
            this.src = src;
            this.rainbow = rainbow;
            this.tint = tint;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.anchor = anchor;
            this.local = local;
            this.writtenId = writtenId;
        }
    }

    /** Captures a world voxel before it is changed. Safe to call on an empty or unloaded cell. */
    public static Entry capture(ServerLevel level, int vx, int vy, int vz, int writtenId) {
        BlockPos field = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
        if (level.isOutsideBuildHeight(field) || !(level.getBlockEntity(field) instanceof VoxelBlockEntity vb)) {
            return new Entry(field, i, 0, 22.0F, (byte) 0, (byte) 0, (byte) 0, 0.0F,
                    (byte) 0, (byte) 0, 0, 0.0F, 0.0F, 0.0F, 0, false, writtenId);
        }
        return new Entry(field, i, vb.c[i], vb.t[i], vb.life[i], vb.exposure[i], vb.drops[i],
                vb.press[i], vb.src[i], vb.rainbow[i], vb.tint[i], vb.vx[i], vb.vy[i], vb.vz[i],
                vb.anchor[i], false, writtenId);
    }

    /** Captures one voxel inside a chamber/portal block before the atomizer paints it. */
    public static Entry captureLocal(VoxelBlockEntity be, int i, int writtenId) {
        return new Entry(be.getBlockPos().immutable(), i, be.c[i], be.t[i], be.life[i], be.exposure[i],
                be.drops[i], be.press[i], be.src[i], be.rainbow[i], be.tint[i], be.vx[i], be.vy[i],
                be.vz[i], be.anchor[i], true, writtenId);
    }

    /**
     * Remembers one successful placement. Erases are not placements, so they are deliberately left out
     * of undo history; the newest run is kept up to {@link #MAX} voxels.
     */
    public static void record(ServerPlayer player, Entry entry) {
        if (player == null || entry == null || entry.writtenId == 0) return;
        Deque<Entry> deque = HISTORY.computeIfAbsent(player.getUUID(), k -> new ArrayDeque<>());
        deque.addLast(entry);
        while (deque.size() > MAX) deque.removeFirst();
    }

    /**
     * Undoes every voxel from the newest run of placements of one element. Returns how many voxels
     * were restored. A separate later stroke of a different element is preserved.
     */
    public static int undo(ServerPlayer player) {
        if (player == null) return 0;
        Deque<Entry> deque = HISTORY.get(player.getUUID());
        if (deque == null || deque.isEmpty()) return 0;
        int target = deque.peekLast().writtenId;
        int restored = 0;
        while (!deque.isEmpty() && deque.peekLast().writtenId == target) {
            Entry e = deque.removeLast();
            if (restore(player, e)) restored++;
        }
        if (deque.isEmpty()) HISTORY.remove(player.getUUID());
        return restored;
    }

    public static void forget(ServerPlayer player) {
        if (player != null) HISTORY.remove(player.getUUID());
    }

    public static void clear() { HISTORY.clear(); }

    private static boolean restore(ServerPlayer player, Entry e) {
        ServerLevel level = player.serverLevel();
        if (level.isOutsideBuildHeight(e.field) || !level.hasChunkAt(e.field)) return false;
        if (e.local) {
            if (!(level.getBlockEntity(e.field) instanceof VoxelBlockEntity vb)) return false;
            apply(vb, e);
            vb.touch();
            vb.wake();
            vb.setChanged();
            level.sendBlockUpdated(e.field, vb.getBlockState(), vb.getBlockState(), 3);
            return true;
        }
        BlockPos above = e.field.above();
        if (!level.getBlockState(e.field).is(ModBlocks.DUST.get())
                && !level.getBlockState(e.field).canBeReplaced()) {
            return false;
        }
        if (!level.getBlockState(e.field).is(ModBlocks.DUST.get())) {
            level.setBlock(e.field, ModBlocks.DUST.get().defaultBlockState(), 3);
        }
        if (!(level.getBlockEntity(e.field) instanceof VoxelBlockEntity vb)) return false;
        if (vb instanceof DustBlockEntity dust) dust.setOriginIfAbsent(e.field);
        apply(vb, e);
        boolean empty = true;
        for (short b : vb.c) {
            if (b != 0) {
                empty = false;
                break;
            }
        }
        if (empty) {
            // Only remove the 16³ block when this undo emptied it; otherwise older voxels in the
            // same field would be destroyed along with the last stroke.
            level.setBlock(e.field, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
        } else {
            vb.touch();
            vb.wake();
            vb.setChanged();
        }
        level.sendBlockUpdated(e.field, level.getBlockState(e.field), level.getBlockState(e.field), 3);
        level.sendBlockUpdated(above, level.getBlockState(above), level.getBlockState(above), 3);
        return true;
    }

    private static void apply(VoxelBlockEntity vb, Entry e) {
        int i = e.index;
        vb.setCell(i, e.id);
        vb.t[i] = e.temp;
        vb.life[i] = e.life;
        vb.exposure[i] = e.exposure;
        vb.drops[i] = e.drops;
        vb.press[i] = e.pressure;
        vb.src[i] = e.src;
        vb.rainbow[i] = e.rainbow;
        vb.tint[i] = e.tint;
        vb.vx[i] = e.vx;
        vb.vy[i] = e.vy;
        vb.vz[i] = e.vz;
        vb.anchor[i] = (short) e.anchor;
    }
}
