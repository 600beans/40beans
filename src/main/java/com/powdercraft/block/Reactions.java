package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Static factory of common reaction lambdas and helper predicates,
 * to keep the per-element react() methods concise.
 */
public final class Reactions {

    private Reactions() {}

    private static final Direction[] DIRS = Direction.values();

    /** True if any neighbour block matches the predicate. */
    public static boolean anyNeighbor(ServerLevel level, BlockPos pos,
                                      java.util.function.Predicate<BlockState> test) {
        for (Direction d : DIRS) {
            if (test.test(level.getBlockState(pos.relative(d)))) return true;
        }
        return false;
    }

    /** True if any neighbour is the given block state's block. */
    public static boolean nextTo(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.Block block) {
        return anyNeighbor(level, pos, s -> s.is(block));
    }

    /** True if any neighbour is a ParticleBlock of the given kind. */
    public static boolean nextToKind(ServerLevel level, BlockPos pos, ParticleBlock.Kind kind) {
        return anyNeighbor(level, pos, s -> s.getBlock() instanceof ParticleBlock pb && pb.kind() == kind);
    }

    /**
     * Attempt to convert one random particle neighbour of kind `from` into `to`.
     * Returns true if a conversion happened.
     */
    public static boolean convertNeighbor(ServerLevel level, BlockPos pos, RandomSource r,
                                          Class<? extends ParticleBlock> from, BlockState to) {
        int start = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            BlockPos n = pos.relative(DIRS[(start + i) % 6]);
            BlockState ns = level.getBlockState(n);
            if (from.isInstance(ns.getBlock())) {
                level.setBlock(n, to, 3);
                return true;
            }
        }
        return false;
    }

    /**
     * Spread `state` to empty neighbours at given 1-in-N chance.
     * Returns true if at least one spread happened.
     */
    public static boolean spreadGas(ServerLevel level, BlockPos pos, RandomSource r,
                                    BlockState state, int chance) {
        boolean spread = false;
        for (Direction d : DIRS) {
            BlockPos n = pos.relative(d);
            if (level.getBlockState(n).isAir() && r.nextInt(chance) == 0) {
                level.setBlock(n, state, 3);
                spread = true;
            }
        }
        return spread;
    }
}
