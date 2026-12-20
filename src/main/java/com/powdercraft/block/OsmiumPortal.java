package com.powdercraft.block;

import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/** Finds and lights small, rectangular vanilla-glass frames. Deliberately capped for low lag. */
public final class OsmiumPortal {

    /** Largest interior width/height, in blocks. Frames larger than this are ignored. */
    private static final int MAX = 8;

    private OsmiumPortal() {}

    public static boolean ignite(ServerLevel level, BlockPos clicked) {
        Shape shape = find(level, clicked);
        if (shape == null) return false;
        shape.fill(level);
        return true;
    }

    private static Shape find(ServerLevel level, BlockPos clicked) {
        for (Direction.Axis axis : List.of(Direction.Axis.X, Direction.Axis.Z)) {
            int cu = u(clicked, axis);
            int cy = clicked.getY();
            int w = w(clicked, axis);

            for (int u0 = cu - MAX; u0 <= cu + MAX; u0++) {
                for (int u1 = u0 + 1; u1 <= u0 + MAX; u1++) {
                    int width = u1 - u0 + 1;
                    if (width < 2 || width > MAX) continue;

                    for (int y0 = cy - MAX; y0 <= cy + MAX; y0++) {
                        for (int y1 = y0 + 2; y1 <= y0 + MAX; y1++) {
                            int height = y1 - y0 + 1;
                            if (height > MAX) break;

                            boolean onBorder = cu >= u0 - 1 && cu <= u1 + 1
                                    && cy >= y0 - 1 && cy <= y1 + 1
                                    && (cu == u0 - 1 || cu == u1 + 1
                                        || cy == y0 - 1 || cy == y1 + 1);
                            if (onBorder && valid(level, axis, w, u0, u1, y0, y1)) {
                                return new Shape(axis, w, u0, u1, y0, y1);
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean valid(ServerLevel level, Direction.Axis axis, int w,
                                 int u0, int u1, int y0, int y1) {
        for (int u = u0 - 1; u <= u1 + 1; u++) {
            for (int y = y0 - 1; y <= y1 + 1; y++) {
                boolean frame = u == u0 - 1 || u == u1 + 1 || y == y0 - 1 || y == y1 + 1;
                BlockState state = level.getBlockState(pos(u, y, w, axis));
                if (frame) {
                    if (!state.is(Blocks.GLASS)) return false;
                } else if (!state.canBeReplaced() && !state.is(ModBlocks.OSMIUM_PORTAL.get())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static int u(BlockPos pos, Direction.Axis axis) {
        return axis == Direction.Axis.X ? pos.getX() : pos.getZ();
    }

    private static int w(BlockPos pos, Direction.Axis axis) {
        return axis == Direction.Axis.X ? pos.getZ() : pos.getX();
    }

    private static BlockPos pos(int u, int y, int w, Direction.Axis axis) {
        return axis == Direction.Axis.X ? new BlockPos(u, y, w) : new BlockPos(w, y, u);
    }

    private record Shape(Direction.Axis axis, int w, int u0, int u1, int y0, int y1) {
        void fill(ServerLevel level) {
            // AXIS follows the sheet's in-plane span, matching the blockstate models.
            BlockState portal = ModBlocks.OSMIUM_PORTAL.get().defaultBlockState()
                    .setValue(OsmiumPortalBlock.AXIS, axis);
            for (int u = u0; u <= u1; u++) {
                for (int y = y0; y <= y1; y++) {
                    level.setBlock(pos(u, y, w, axis), portal, 3);
                }
            }
        }
    }
}
