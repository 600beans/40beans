package com.powdercraft.block;

import com.powdercraft.item.PowderWandItem;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.level.BlockEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Punching a loose voxel field removes the hit element throughout a local 3x3x3 field area.
 */
public final class VoxelMining {
    private static final double REACH = 6.0D;

    private VoxelMining() {}

    public static void onBreak(BlockEvent.BreakEvent event) {
        if (event.getLevel().isClientSide() || !(event.getPlayer() instanceof ServerPlayer player)) return;
        if (!event.getState().is(ModBlocks.DUST.get())) return;
        // Cancel immediately: the normal break would remove the whole 16^3 container.
        event.setCanceled(true);
        if (!(player.level() instanceof ServerLevel level)) return;
        punch(level, event.getPos(), player);
    }

    /** Removes all voxels matching the hit element in the 3x3x3 dust-field area around the hit. */
    public static void punch(ServerLevel level, BlockPos field, ServerPlayer player) {
        int[] target = clickedVoxel(level, field, player, REACH);
        Map<Integer, Integer> mined = new HashMap<>();
        Set<BlockPos> touched = new HashSet<>();
        if (target != null) {
            BlockPos hit = new BlockPos(target[0], target[1], target[2]);
            int clickedId = DustWorld.readVoxel(level, target[0], target[1], target[2]);
            if (clickedId > 0 && clickedId != Voxels.DMND) {
                clearTypeInRange(level, hit, clickedId, mined, touched);
            }
        }
        // A cancelled break or a creative punch repaints stale voxels unless every edited field is
        // force-synced, even when the ray missed.
        for (BlockPos p : touched) {
            if (level.getBlockEntity(p) instanceof VoxelBlockEntity vb && vb.remainingVoxels() == 0) {
                level.removeBlock(p, false);
            } else {
                syncField(level, p);
            }
        }
        if (mined.isEmpty()) {
            // A stale ray or an empty field must still be forced to the client after a cancelled break.
            syncField(level, field);
        }
        // Survival: return half the placed amount (1 block item = 100 atomizer voxels).
        if (!player.getAbilities().instabuild && !mined.isEmpty()) {
            dropHalfRecovered(level, field, player, mined);
        }
    }

    /** Clears one exact element id from the 27 dust fields centered on the hit field. */
    private static void clearTypeInRange(ServerLevel level, BlockPos hit, int id,
                                         Map<Integer, Integer> mined, Set<BlockPos> touched) {
        int centerX = Math.floorDiv(hit.getX(), 16);
        int centerY = Math.floorDiv(hit.getY(), 16);
        int centerZ = Math.floorDiv(hit.getZ(), 16);
        int removed = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos field = new BlockPos(centerX + dx, centerY + dy, centerZ + dz);
                    if (!(level.getBlockEntity(field) instanceof VoxelBlockEntity voxels)) continue;
                    int count = clearType(voxels, id);
                    if (count == 0) continue;
                    voxels.touch();
                    voxels.wake();
                    removed += count;
                    touched.add(field);
                }
            }
        }
        if (removed > 0) mined.merge(id, removed, Integer::sum);
    }

    /** Zero every voxel of one element id inside a single field, returning how many were erased. */
    private static int clearType(VoxelBlockEntity vb, int id) {
        int removed = 0;
        for (int i = 0; i < vb.c.length; i++) {
            if ((vb.c[i]) != id) continue;
            vb.setCell(i, 0);
            vb.t[i] = 22.0F;
            vb.rainbow[i] = 0;
            vb.tint[i] = 0;
            vb.life[i] = 0;
            vb.exposure[i] = 0;
            vb.drops[i] = 0;
            vb.press[i] = 0.0F;
            vb.src[i] = 0;
            vb.anchor[i] = 0;
            vb.moved[i] = 0;
            vb.wet[i] = 0;
            vb.charge[i] = 0;
            vb.vx[i] = 0.0F;
            vb.vy[i] = 0.0F;
            vb.vz[i] = 0.0F;
            removed++;
        }
        return removed;
    }

    private static void dropHalfRecovered(ServerLevel level, BlockPos field, ServerPlayer player, Map<Integer, Integer> mined) {
        for (Map.Entry<Integer, Integer> e : mined.entrySet()) {
            int voxelId = e.getKey();
            int count = e.getValue();
            if (count <= 0) continue;
            int giveVoxels = count / 2; // half the amount
            int perBlock = PowderWandItem.ATOMIZER_PER_BLOCK;
            int blocks = giveVoxels / perBlock;
            int rem = giveVoxels % perBlock;
            if (rem > 0 && level.random.nextInt(perBlock) < rem) blocks++; // probabilistic remainder
            if (blocks <= 0 && giveVoxels > 0 && level.random.nextInt(4) == 0) blocks = 1; // small clusters still have a chance
            if (blocks <= 0) continue;
            net.minecraft.world.item.ItemStack stack = Voxels.itemFor(voxelId);
            if (stack.isEmpty()) continue;
            while (blocks > 0) {
                int take = Math.min(blocks, stack.getMaxStackSize());
                net.minecraft.world.item.ItemStack out = stack.copy();
                out.setCount(take);
                net.minecraft.world.level.block.Block.popResource(level, field, out);
                blocks -= take;
            }
        }
    }

    /** Voxel under the player's crosshair in one dust field, or null when the ray missed. */
    public static int[] clickedVoxel(ServerLevel level, BlockPos field, Player player, double reach) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(reach));
        BlockHitResult hit = level.clip(new ClipContext(eye, end,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (hit.getType() != BlockHitResult.Type.MISS && hit.getBlockPos().equals(field)) {
            int[] near = nearestOccupiedVoxel(level, field, hit.getLocation());
            if (near != null) return near;
        }
        int[] ray = DustWorld.firstVoxelAlongRay(level, eye, end);
        if (ray != null && new BlockPos(ray[0] >> 4, ray[1] >> 4, ray[2] >> 4).equals(field)) return ray;
        return null;
    }

    /** Closest occupied pixel to the point where the player's outline ray met this dust field. */
    private static int[] nearestOccupiedVoxel(ServerLevel level, BlockPos field, Vec3 location) {
        double hx = (location.x - field.getX()) * 16.0D;
        double hy = (location.y - field.getY()) * 16.0D;
        double hz = (location.z - field.getZ()) * 16.0D;
        int bx = Mth.clamp((int) Math.floor(hx / 4.0D) * 4, 0, 12);
        int by = Mth.clamp((int) Math.floor(hy / 4.0D) * 4, 0, 12);
        int bz = Mth.clamp((int) Math.floor(hz / 4.0D) * 4, 0, 12);
        int baseX = field.getX() * 16, baseY = field.getY() * 16, baseZ = field.getZ() * 16;
        int[] best = null;
        double bestDist = Double.MAX_VALUE;
        for (int y = by; y < by + 4; y++) {
            for (int z = bz; z < bz + 4; z++) {
                for (int x = bx; x < bx + 4; x++) {
                    int id = DustWorld.readVoxel(level, baseX + x, baseY + y, baseZ + z);
                    if (id <= 0) continue;
                    double dx = x + 0.5D - hx, dy = y + 0.5D - hy, dz = z + 0.5D - hz;
                    double dist = dx * dx + dy * dy + dz * dz;
                    if (dist < bestDist) { bestDist = dist; best = new int[]{baseX + x, baseY + y, baseZ + z}; }
                }
            }
        }
        return best;
    }

    /** Force a fresh block-state and block-entity payload so mined pixels cannot repaint on the client. */
    public static void syncField(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof VoxelBlockEntity voxels)) return;
        BlockState state = level.getBlockState(pos);
        level.sendBlockUpdated(pos, state, state, 3);
        Packet<ClientGamePacketListener> packet = voxels.getUpdatePacket();
        if (packet == null) return;
        double cx = pos.getX() + 0.5D, cy = pos.getY() + 0.5D, cz = pos.getZ() + 0.5D;
        for (ServerPlayer player : level.getPlayers(p -> true)) {
            if (player.distanceToSqr(cx, cy, cz) <= 64.0D * 64.0D) player.connection.send(packet);
        }
    }
}
