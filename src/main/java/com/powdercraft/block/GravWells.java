package com.powdercraft.block;

import net.minecraft.core.BlockPos;

import java.util.Set;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight registry of active GRAV / GPMP / GRAVITON block positions, inspired by
 * The Powder Toy's gravity source list. Lets entities and simulation steps pull toward
 * active wells in O(k) time with zero 7x7x7 block-entity scanning.
 */
public final class GravWells {
    private static final Set<BlockPos> WELLS = ConcurrentHashMap.newKeySet();
    private static final Map<BlockPos, Double> WELL_STRENGTH = new ConcurrentHashMap<>();

    private GravWells() {}

    public static void add(BlockPos pos) {
        WELLS.add(pos.immutable());
    }

    /** Registers an atomizer-created well center and its size-scaled pull multiplier. */
    public static void addWell(BlockPos pos, double strength) {
        BlockPos key = pos.immutable();
        WELLS.add(key);
        WELL_STRENGTH.put(key, strength);
    }

    public static double strength(BlockPos pos) {
        return WELL_STRENGTH.getOrDefault(pos, 1.0D);
    }

    public static void remove(BlockPos pos) {
        WELLS.remove(pos);
        WELL_STRENGTH.remove(pos);
    }

    public static Set<BlockPos> all() {
        return WELLS;
    }

    public static boolean isEmpty() {
        return WELLS.isEmpty();
    }
}
