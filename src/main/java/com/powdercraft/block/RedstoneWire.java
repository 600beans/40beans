package com.powdercraft.block;

import com.powdercraft.entity.VoxelEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Shared redstone-wire network for powder redstone voxels (inside {@link VoxelBlockEntity} fields)
 * and grid-aligned redstone {@link VoxelEntity} cells (inside or under carpets).
 *
 * <p>A block is part of the wire if it holds redstone voxels or a redstone voxel entity. The wire is
 * powered when its connected block span reaches a genuine redstone source, so a run can alternate
 * freely between powder fields and carpet entities and still turn on and off as one wire.</p>
 *
 * <p>Results are memoised per game tick per connected component, so a run of hundreds of carpet
 * entities costs one bounded walk per tick instead of one walk per entity.</p>
 */
public final class RedstoneWire {
    private RedstoneWire() {}

    /** Upper bound on blocks visited in one component walk. */
    private static final int WALK_CAP = 1024;

    private static ServerLevel cacheLevel;
    private static long cacheTick = Long.MIN_VALUE;
    private static final Map<BlockPos, Boolean> CONDUCTIVE = new HashMap<>();
    private static final Map<BlockPos, Integer> SIGNAL = new HashMap<>();

    private static void syncCache(ServerLevel level) {
        long now = level.getGameTime();
        if (cacheLevel != level || cacheTick != now) {
            cacheLevel = level;
            cacheTick = now;
            CONDUCTIVE.clear();
            SIGNAL.clear();
        }
    }

    /** True when the block holds redstone voxels or a redstone voxel entity. */
    public static boolean conductive(ServerLevel level, BlockPos bp) {
        syncCache(level);
        Boolean cached = CONDUCTIVE.get(bp);
        if (cached != null) return cached;
        boolean result = computeConductive(level, bp);
        if (CONDUCTIVE.size() > 16384) CONDUCTIVE.clear();
        CONDUCTIVE.put(bp.immutable(), result);
        return result;
    }

    private static boolean computeConductive(ServerLevel level, BlockPos bp) {
        if (level.getBlockEntity(bp) instanceof VoxelBlockEntity vb) {
            for (short b : vb.c) {
                if (b == Voxels.REDSTONE) return true;
            }
        }
        for (VoxelEntity e : level.getEntitiesOfClass(VoxelEntity.class, new AABB(bp))) {
            if (e.voxelId() == Voxels.REDSTONE) return true;
        }
        return false;
    }

    /**
     * Whether a genuine source powers this position: a neighbour's own signal, or strong power
     * conducted through a solid block (a lever on a block powers the dust beside it). Dust
     * neighbours are skipped so a wire cannot latch itself on through its own stored signal.
     */
    public static boolean sourced(Level level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockPos np = pos.relative(d);
            BlockState st = level.getBlockState(np);
            if (st.getBlock() instanceof DustBlock) continue;
            if (st.getSignal(level, np, d) > 0) return true;
            if (st.isRedstoneConductor(level, np) && level.getDirectSignalTo(np) > 0) return true;
        }
        return false;
    }

    /**
     * Signal (0 or 15) carried by the wire block at {@code pos}: 15 when the connected conductive
     * component reaches a genuine source, else 0. Memoised per game tick/component.
     */
    public static int signalAt(ServerLevel level, BlockPos pos) {
        syncCache(level);
        Integer cached = SIGNAL.get(pos);
        if (cached != null) return cached;
        if (!conductive(level, pos)) {
            SIGNAL.put(pos.immutable(), 0);
            return 0;
        }
        HashSet<BlockPos> visited = new HashSet<>();
        List<BlockPos> component = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(pos.immutable());
        int steps = 0;
        int result = 0;
        boolean complete = true;
        while (!queue.isEmpty()) {
            if (steps++ >= WALK_CAP) {
                complete = false;
                break;
            }
            BlockPos cur = queue.poll();
            if (!visited.add(cur)) continue;
            if (!conductive(level, cur)) continue;
            component.add(cur);
            if (sourced(level, cur)) {
                result = 15;
                break;
            }
            for (Direction d : Direction.values()) {
                BlockPos np = cur.relative(d);
                if (!visited.contains(np)) queue.add(np);
            }
        }
        if (result == 15 || complete) {
            if (SIGNAL.size() > 16384) SIGNAL.clear();
            for (BlockPos b : component) SIGNAL.put(b, result);
        }
        return result;
    }

    /** Drops the per-tick memo so the next query recomputes immediately. */
    public static void invalidate() {
        cacheLevel = null;
        cacheTick = Long.MIN_VALUE;
        CONDUCTIVE.clear();
        SIGNAL.clear();
    }
}
