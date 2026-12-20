package com.powdercraft.block;

import com.powdercraft.item.PowderWandItem;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Punching a loose voxel field removes the connected cluster of the hit element plus one layer of
 * immediately touching grains of other elements. Destroyed voxels drop nothing.
 */
public final class VoxelMining {
    private static final double REACH = 6.0D;
    private static final int[][] NEIGHBOURS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private VoxelMining() {}

    public static void onBreak(BlockEvent.BreakEvent event) {
        if (event.getLevel().isClientSide() || !(event.getPlayer() instanceof ServerPlayer player)) return;
        if (!event.getState().is(ModBlocks.DUST.get())) return;
        // Cancel immediately: the normal break would remove the whole 16^3 container.
        event.setCanceled(true);
        if (!(player.level() instanceof ServerLevel level)) return;
        punch(level, event.getPos(), player);
    }

    /** Removes the hit grain's same-element cluster and the one-voxel shell around it. */
    public static void punch(ServerLevel level, BlockPos field, ServerPlayer player) {
        int[] target = clickedVoxel(level, field, player, REACH);
        Map<Integer, Integer> mined = new HashMap<>();
        Set<BlockPos> touched = new HashSet<>();
        if (target != null) {
            BlockPos hit = new BlockPos(target[0], target[1], target[2]);
            if (player.getAbilities().instabuild) {
                int clickedId = DustWorld.readVoxel(level, target[0], target[1], target[2]);
                if (clickedId > 0 && connectedCount(level, hit, clickedId, 200) < 200) {
                    // Small break: only the little quad around the hit voxel, not the full type.
                    clearQuad(level, hit, clickedId, mined, touched);
                } else {
                    eraseElement(level, hit, clickedId, mined, touched);
                }
            } else {
                destroyAttached(level, hit, mined, touched);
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

    /** Same-element voxels connected to start, counting only up to cap (threshold probe). */
    private static int connectedCount(ServerLevel level, BlockPos start, int id, int cap) {
        Set<BlockPos> seen = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        int count = 0;
        while (!queue.isEmpty() && count < cap) {
            BlockPos p = queue.poll();
            count++;
            for (int[] d : NEIGHBOURS) {
                BlockPos n = new BlockPos(p.getX() + d[0], p.getY() + d[1], p.getZ() + d[2]);
                if (seen.contains(n)) continue;
                if (DustWorld.readVoxel(level, n.getX(), n.getY(), n.getZ()) == id) {
                    seen.add(n);
                    queue.add(n);
                }
            }
        }
        return count;
    }

    /** Same-element voxels inside the 4x4x4 quad containing start (the small local break). */
    private static Set<BlockPos> quadTargets(ServerLevel level, BlockPos start, int id) {
        Set<BlockPos> targets = new HashSet<>();
        int qx = Math.floorDiv(start.getX(), 4) * 4;
        int qy = Math.floorDiv(start.getY(), 4) * 4;
        int qz = Math.floorDiv(start.getZ(), 4) * 4;
        for (int dx = 0; dx < 4; dx++) {
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = 0; dz < 4; dz++) {
                    int vx = qx + dx, vy = qy + dy, vz = qz + dz;
                    if (DustWorld.readVoxel(level, vx, vy, vz) == id) {
                        targets.add(new BlockPos(vx, vy, vz));
                    }
                }
            }
        }
        return targets;
    }

    private static void clearQuad(ServerLevel level, BlockPos hit, int id,
                                  Map<Integer, Integer> mined, Set<BlockPos> touched) {
        for (BlockPos p : quadTargets(level, hit, id)) {
            if (DustWorld.clearVoxel(level, p.getX(), p.getY(), p.getZ())) {
                mined.merge(id, 1, Integer::sum);
                touched.add(new BlockPos(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4));
            }
        }
    }

    /**
     * Creative punch: delete every voxel of the clicked element in the touched dust structure.
     *
     * <p>The field network is walked out from the clicked 16^3 block so a pile that spans several
     * dust blocks is cleared in one punch, while unrelated builds further away are untouched. The
     * walk is bounded in both field count and distance, and diamond stays indestructible.</p>
     */
    private static void eraseElement(ServerLevel level, BlockPos start, int id,
                                     Map<Integer, Integer> mined, Set<BlockPos> touched) {
        if (id <= 0 || id == Voxels.DMND) return;
        BlockPos startField = new BlockPos(start.getX() >> 4, start.getY() >> 4, start.getZ() >> 4);
        Set<BlockPos> seen = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        seen.add(startField);
        queue.add(startField);
        int fields = 0;
        int removed = 0;
        while (!queue.isEmpty() && fields < 1024) {
            BlockPos p = queue.poll();
            if (Math.abs(p.getX() - startField.getX()) > 16
                    || Math.abs(p.getY() - startField.getY()) > 16
                    || Math.abs(p.getZ() - startField.getZ()) > 16) continue;
            BlockEntity be = level.getBlockEntity(p);
            if (!(be instanceof VoxelBlockEntity vb)) continue;
            fields++;
            int n = clearType(vb, id);
            if (n > 0) {
                vb.touch();
                vb.wake();
                removed += n;
                touched.add(p);
            }
            // Only loose dust fields form a walkable network. Machines/display cases are single
            // block entities and never spill into their neighbours.
            if (!(vb instanceof DustBlockEntity)) continue;
            // Diagonal neighbours count too: a blob that touches a field only at an edge is
            // still one body.
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = new BlockPos(p.getX() + dx, p.getY() + dy, p.getZ() + dz);
                        if (seen.add(next) && level.getBlockEntity(next) instanceof DustBlockEntity) {
                            queue.add(next);
                        }
                    }
                }
            }
        }
        // Stragglers: droplets that drifted away are no longer connected to the body, so the
        // field walk never reaches them. Sweep one block around the hit for the same element.
        int rad = 16;
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dy = -rad; dy <= rad; dy++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    int vx = start.getX() + dx, vy = start.getY() + dy, vz = start.getZ() + dz;
                    if (DustWorld.readVoxel(level, vx, vy, vz) != id) continue;
                    if (DustWorld.clearVoxel(level, vx, vy, vz)) {
                        removed++;
                        touched.add(new BlockPos(vx >> 4, vy >> 4, vz >> 4));
                    }
                }
            }
        }
        if (removed > 0) {
            mined.merge(id, removed, Integer::sum);
        }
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
            int perBlock = com.powdercraft.item.PowderWandItem.ATOMIZER_PER_BLOCK;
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

    private static void destroyAttached(ServerLevel level, BlockPos start,
                                        Map<Integer, Integer> mined, Set<BlockPos> touched) {
        int id = DustWorld.readVoxel(level, start.getX(), start.getY(), start.getZ());
        if (id <= 0 || id == com.powdercraft.block.Voxels.DMND) return;

        Set<BlockPos> targets = new HashSet<>();
        // Connected same-element cluster.
        Deque<BlockPos> queue = new ArrayDeque<>();
        targets.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            for (int[] d : NEIGHBOURS) {
                BlockPos n = new BlockPos(p.getX() + d[0], p.getY() + d[1], p.getZ() + d[2]);
                if (targets.contains(n)) continue;
                if (DustWorld.readVoxel(level, n.getX(), n.getY(), n.getZ()) == id) {
                    targets.add(n);
                    queue.add(n);
                }
            }
        }
        // Small break (<200 connected): only the little quad around the hit voxel.
        if (targets.size() < 200) {
            targets = quadTargets(level, start, id);
            for (BlockPos p : targets) {
                int nid = DustWorld.readVoxel(level, p.getX(), p.getY(), p.getZ());
                if (nid == id && DustWorld.clearVoxel(level, p.getX(), p.getY(), p.getZ())) {
                    mined.merge(nid, 1, Integer::sum);
                    touched.add(new BlockPos(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4));
                }
            }
            return;
        }
        // Also scan nearby for same-element voxels, even if not connected.
        int r = 16;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    int vx = start.getX() + dx, vy = start.getY() + dy, vz = start.getZ() + dz;
                    if (DustWorld.readVoxel(level, vx, vy, vz) == id) {
                        targets.add(new BlockPos(vx, vy, vz));
                    }
                }
            }
        }

        for (BlockPos p : targets) {
            int nid = DustWorld.readVoxel(level, p.getX(), p.getY(), p.getZ());
            if (nid == id && DustWorld.clearVoxel(level, p.getX(), p.getY(), p.getZ())) {
                mined.merge(nid, 1, Integer::sum);
                touched.add(new BlockPos(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4));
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
