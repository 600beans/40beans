package com.powdercraft;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Cheap chunk-proximity gate for simulation work.
 *
 * <p>The active set is rebuilt once per server tick from player positions, then every particle field
 * and block-form particle asks a single hash lookup. Chunks with no nearby player sleep completely;
 * a queued debug step still only advances the chunks near players, which is what makes stepping useful.</p>
 */
public final class SimChunks {
    private static final Map<ResourceKey<Level>, Set<Long>> ACTIVE = new HashMap<>();

    private SimChunks() {}

    public static void refresh(ServerLevel level) {
        int radius = Math.max(0, PowderConfig.SIMULATION_RANGE_CHUNKS.get());
        Set<Long> chunks = new HashSet<>();
        if (radius > 0) {
            for (ServerPlayer player : level.getPlayers(p -> true)) {
                ChunkPos centre = player.chunkPosition();
                for (int dz = -radius; dz <= radius; dz++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        chunks.add(ChunkPos.asLong(centre.x + dx, centre.z + dz));
                    }
                }
            }
        }
        ACTIVE.put(level.dimension(), chunks);
    }

    public static void clear() {
        ACTIVE.clear();
    }

    /** True until the first server tick has built the active set; after that, only nearby chunks run. */
    public static boolean awake(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel)) return true;
        Set<Long> chunks = ACTIVE.get(level.dimension());
        if (chunks == null) return true;
        if (PowderConfig.SIMULATION_RANGE_CHUNKS.get() <= 0) return true;
        return chunks.contains(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
    }
}
