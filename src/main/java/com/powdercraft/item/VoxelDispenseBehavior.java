package com.powdercraft.item;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.Voxels;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockSource;
import net.minecraft.core.Direction;
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.phys.Vec3;

/**
 * Dispensers fire the full atomizer spray, not just an item entity. One dispensed element block is worth
 * exactly one block in the survival economy: 100 atomizer pixels in a small cloud ahead of the dispenser.
 */
public final class VoxelDispenseBehavior extends DefaultDispenseItemBehavior {

    @Override
    protected ItemStack execute(BlockSource source, ItemStack stack) {
        if (!(stack.getItem() instanceof VoxelPlaceBlockItem item) || item.voxelId() <= 0) {
            return super.execute(source, stack);
        }
        ServerLevel level = source.getLevel();
        Direction facing = source.getBlockState().getValue(DispenserBlock.FACING);
        BlockPos front = source.getPos().relative(facing);
        Vec3 dir = Vec3.atLowerCornerOf(facing.getNormal());
        Vec3 centre = Vec3.atCenterOf(front).add(dir.scale(1.5D));

        // Same brush the wand uses: a rounded cloud of 1/16-pixel voxels, capped at 300 per item (3x).
        float density = PowderConfig.DISPENSER_BRUSH_DENSITY.get().floatValue();
        if (item.voxelId() == Voxels.WORM) {
            density = Math.min(density, PowderConfig.WORM_BRUSH_DENSITY.get().floatValue());
        }
        int placed = DustWorld.brush(level, centre, PowderConfig.BRUSH_RADIUS.get(), item.voxelId(),
                density, level.getRandom(), 300);
        if (placed == 0) {
            // A wall directly ahead blocks the cloud, so fall back to the same small globe.
            int vx = front.getX() * 16 + 8, vy = front.getY() * 16 + 8, vz = front.getZ() * 16 + 8;
            placed = DustWorld.sphere(level, vx, vy, vz,
                    Math.max(0, PowderConfig.PLACED_VOXEL_SPHERE_RADIUS.get()), item.voxelId(), null);
            if (placed > 0 && placed < 300) {
                placed += DustWorld.sphere(level, vx, vy, vz,
                        Math.max(0, PowderConfig.PLACED_VOXEL_SPHERE_RADIUS.get()), item.voxelId(), null);
                placed += DustWorld.sphere(level, vx, vy, vz,
                        Math.max(0, PowderConfig.PLACED_VOXEL_SPHERE_RADIUS.get()), item.voxelId(), null);
            }
        }
        if (placed == 0) return super.execute(source, stack);
        stack.shrink(1);
        return stack;
    }
}
