package com.powdercraft.block;

import net.minecraft.core.BlockPos;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight registry of active GRAV / GPMP / GRAVITON block positions, inspired by
 * The Powder Toy's gravity source list. Lets entities and simulation steps pull toward
 * active wells in O(k) time with zero 7x7x7 block-entity scanning.
 */
public final class GravWells {
    private static final Set<BlockPos> WELLS = ConcurrentHashMap.newKeySet();

    private GravWells() {}

    public static void add(BlockPos pos) {
        WELLS.add(pos.immutable());
    }

    public static void remove(BlockPos pos) {
        WELLS.remove(pos);
    }

    public static Set<BlockPos> all() {
        return WELLS;
    }

    public static boolean isEmpty() {
        return WELLS.isEmpty();
    }
}
