package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Helpers for painting voxels into the open world (1 block = 16x16x16 voxels). */
public final class DustWorld {
    /** A loose particle field may drift two chunks from the block where the spray started. */
    public static final int ORIGIN_RANGE_BLOCKS = 32;

    private DustWorld() {}

    /** How far above a full cell a sprayed particle may settle before placement gives up. */
    private static final int STACK_HEIGHT = 4;

    /** Side offsets tried when the column straight up is full, in a fixed order. */
    private static final int[][] SIDE = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /**
     * Radius that a single spray call always finishes. Older configs can carry a tiny write budget;
     * without this floor a brush above 8 voxels fills the first 16³ field and never reaches the cells
     * that would make the rest of the globe.
     */
    private static final int FULL_GLOBE_BUDGET_RADIUS = 512;

    /**
     * Paints one voxel. id 0 erases. When the aimed cell already holds powder the particle lands on top
     * of the pile (see {@link #stackOnTop}), so spraying builds mounds instead of being swallowed.
     */
    public static boolean setVoxel(ServerLevel level, int vx, int vy, int vz, int id) {
        return setVoxel(level, vx, vy, vz, id, null);
    }

    /** Atomizer variant: records the pre-write state so the last stroke can be undone. */
    public static boolean setVoxel(ServerLevel level, int vx, int vy, int vz, int id,
                                   net.minecraft.server.level.ServerPlayer player) {
        if (id == 0) return clearVoxel(level, vx, vy, vz, player);
        if (putExact(level, vx, vy, vz, id, player)) return true;
        // only stack onto existing powder; a solid wall in the way is simply a miss
        if (!occupied(level, vx, vy, vz)) return false;
        return stackOnTop(level, vx, vy, vz, id, player);
    }

    /** True when this world voxel already holds a particle inside a dust block. */
    private static boolean occupied(ServerLevel level, int vx, int vy, int vz) {
        BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (level.isOutsideBuildHeight(p)) return false;
        if (!(level.getBlockEntity(p) instanceof VoxelBlockEntity vb)) return false;
        return vb.c[VoxelSim.idx(vx & 15, vy & 15, vz & 15)] != 0;
    }

    /** Places a voxel in exactly this cell (creating a dust block if the space is free). */
    public static boolean putExact(ServerLevel level, int vx, int vy, int vz, int id) {
        return putExact(level, vx, vy, vz, id, null);
    }

    /** Exact write that optionally records an undo snapshot before mutating the voxel. */
    public static boolean putExact(ServerLevel level, int vx, int vy, int vz, int id,
                                   net.minecraft.server.level.ServerPlayer player) {
        if (id == 0) return clearVoxel(level, vx, vy, vz, player);
        VoxelUndo.Entry undo = player == null ? null : VoxelUndo.capture(level, vx, vy, vz, id);
        BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (id == Voxels.GRAVITY || id == Voxels.GPMP || id == Voxels.GRAVITON) {
            GravWells.add(p);
        }
        if (level.isOutsideBuildHeight(p)) return false;
        BlockState s = level.getBlockState(p);
        BlockEntity be;
        if (s.is(ModBlocks.DUST.get())) {
            be = level.getBlockEntity(p);
        } else if (s.isAir() || s.canBeReplaced()) {
            level.setBlock(p, ModBlocks.DUST.get().defaultBlockState(), 3);
            be = level.getBlockEntity(p);
        } else if (s.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
            // The cell's block is a carpet, so it cannot hold a DustBlock field. Carry the voxel as
            // a grid-aligned entity sharing the carpet's block; it renders and conducts redstone
            // exactly like the same cell inside a powder field.
            if (com.powdercraft.entity.VoxelEntity.findAtCell(level, vx, vy, vz) != null) return false;
            com.powdercraft.entity.VoxelEntity ent =
                    new com.powdercraft.entity.VoxelEntity(level, vx, vy, vz, id);
            if (!level.addFreshEntity(ent)) return false;
            if (id == Voxels.REDSTONE) {
                RedstoneWire.invalidate();
                ent.setPower(RedstoneWire.signalAt(level, p));
                level.updateNeighborsAt(p, s.getBlock());
            }
            VoxelUndo.record(player, undo);
            return true;
        } else {
            // The position is occupied by another block (stone, ...). Keep the voxels in the world
            // overlay beside it so voxels can be painted anywhere.
            int oi = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
            return VoxelOverlay.of(level).setCell(p, oi, id);
        }
        if (!(be instanceof VoxelBlockEntity vb)) return false;
        if (vb instanceof DustBlockEntity d) d.setOriginIfAbsent(p);
        int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
        if (vb.c[i] != 0) return false;
        vb.setCell(i, id);
        vb.t[i] = Voxels.baseTemp(id);
        vb.life[i] = (byte) Voxels.lifeUnits(id);
        vb.exposure[i] = Voxels.isEnergy(id) ? (byte) 6 : (byte) 0;
        vb.press[i] = 0.0F;   // a directly placed particle is its own pressure source
        vb.src[i] = 0;        // and the source of its own liquid body
        vb.tint[i] = 0;       // hand-placed matter always uses its element's base colour
        vb.portalCd[i] = 0;
        vb.cameFrom[i] = 0;   // fresh placement: no arrival history
        vb.vx[i] = 0.0F; vb.vy[i] = 0.0F; vb.vz[i] = 0.0F;
        vb.anchor[i] = brushAnchor(id);
        vb.wet[i] = (byte) (Voxels.kind(id) == Voxels.K.LIQUID && (id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.SALTWATER || id == Voxels.BUBBLE_WATER) ? 255 : 0);
        vb.charge[i] = 0;
        vb.touch();
        vb.editNano = System.nanoTime(); // lifecycle instrumentation: edit -> sync -> visible
        vb.wake();
        level.scheduleTick(p, level.getBlockState(p).getBlock(), 1);
        if (PortalManager.isPortal(id)) {
            if (player != null) {
                // Store the OPEN / approach side of the orb, i.e. the side the placer is standing on.
                // That is the side you walk in from, the side you come out of, and the bright face.
                // player.getDirection() points into the surface being painted, so invert it.
                // Exact opposite of the look vector: the bright face always points back at the
                // player who placed it, at any pitch (not just horizontal).
                Vec3 look = player.getLookAngle();
                net.minecraft.core.Direction facing =
                        net.minecraft.core.Direction.getNearest(-look.x, -look.y, -look.z);
                PortalManager.register(level, p, id, facing);
            } else {
                PortalManager.registerAuto(level, p, id);
            }
            // Paint the dark back side immediately; the field may sleep and skip its tint pass.
            int sn = vb.simN();
            int rgb = PortalManager.faceTint(level, id, vx & 15, vy & 15, vz & 15, sn);
            vb.tint[i] = VoxelBlockEntity.packTint(rgb);
        }
        VoxelUndo.record(player, undo);
        if (id == Voxels.REDSTONE) RedstoneWire.invalidate();
        return true;
    }

    /**
     * Stacks a particle on top of what is already there: straight up first, then the crown around the
     * pile. Cells may belong to another 16-voxel block, so a pile can grow past one block's ceiling.
     */
    private static boolean stackOnTop(ServerLevel level, int vx, int vy, int vz, int id) {
        return stackOnTop(level, vx, vy, vz, id, null);
    }

    private static boolean stackOnTop(ServerLevel level, int vx, int vy, int vz, int id,
                                      net.minecraft.server.level.ServerPlayer player) {
        for (int up = 1; up <= STACK_HEIGHT; up++) {
            if (putExact(level, vx, vy + up, vz, id, player)) return true;
        }
        for (int up = 1; up <= STACK_HEIGHT; up++) {
            for (int[] d : SIDE) {
                if (putExact(level, vx + d[0], vy + up, vz + d[1], id, player)) return true;
            }
        }
        return false;
    }

    /** Removes the voxel in exactly this cell. */
    public static boolean clearVoxel(ServerLevel level, int vx, int vy, int vz) {
        return clearVoxel(level, vx, vy, vz, null);
    }

    /** Exact erase that optionally records an undo snapshot before mutating the voxel. */
    public static boolean clearVoxel(ServerLevel level, int vx, int vy, int vz,
                                     net.minecraft.server.level.ServerPlayer player) {
        return clearVoxel(level, vx, vy, vz, player, false);
    }

    /**
     * Erase a single voxel. When {@code cascadeSame} is true, every voxel of the same type within a
     * 10x10x10 area is also removed, even if not touching - breaking one chunk clears the nearby cluster.
     */
    public static boolean clearVoxel(ServerLevel level, int vx, int vy, int vz,
                                     net.minecraft.server.level.ServerPlayer player, boolean cascadeSame) {
        VoxelUndo.Entry undo = player == null ? null : VoxelUndo.capture(level, vx, vy, vz, 0);
        BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (level.isOutsideBuildHeight(p)) return false;
        if (!(level.getBlockEntity(p) instanceof VoxelBlockEntity vb)) {
            BlockState cur = level.getBlockState(p);
            if (cur.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
                int eid = com.powdercraft.entity.VoxelEntity.voxelIdAtCell(level, vx, vy, vz);
                if (eid != 0 && com.powdercraft.entity.VoxelEntity.removeAtCell(level, vx, vy, vz)) {
                    if (eid == Voxels.REDSTONE) RedstoneWire.invalidate();
                    VoxelUndo.record(player, undo);
                    return true;
                }
            }
            // Voxels painted into an occupied block are erased from the world overlay.
            int oi = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
            int old = VoxelOverlay.of(level).getCell(p, oi);
            boolean ok = VoxelOverlay.of(level).setCell(p, oi, 0);
            if (ok && old == Voxels.REDSTONE) RedstoneWire.invalidate();
            return ok;
        }
        int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
        int id = vb.c[i];
        if (id == 0) return false;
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
        vb.vx[i] = 0.0F; vb.vy[i] = 0.0F; vb.vz[i] = 0.0F;
        vb.touch();
        vb.editNano = System.nanoTime(); // lifecycle instrumentation: edit -> sync -> visible
        vb.wake();
        level.scheduleTick(p, level.getBlockState(p).getBlock(), 1);
        if (id == Voxels.REDSTONE) RedstoneWire.invalidate();
        VoxelUndo.record(player, undo);
        if (PortalManager.isPortal(id)) PortalManager.onVoxelRemoved(level, p, id);
        if (cascadeSame) clearSameNearby(level, vx, vy, vz, id, 8, player);
        return true;
    }

    /** Clears matching voxels in a 10x10x10 cube around a world voxel. */
    private static void clearSameNearby(ServerLevel level, int cx, int cy, int cz, int id, int radius,
                                        net.minecraft.server.level.ServerPlayer player) {
        for (int dx = -radius; dx < radius; dx++) {
            for (int dy = -radius; dy < radius; dy++) {
                for (int dz = -radius; dz < radius; dz++) {
                    int vx = cx + dx, vy = cy + dy, vz = cz + dz;
                    if (vx == cx && vy == cy && vz == cz) continue;
                    if (readVoxel(level, vx, vy, vz) != id) continue;
                    clearVoxel(level, vx, vy, vz, player, false);
                }
            }
        }
    }

    /** Voxel id at a world voxel position: 0 empty, -1 solid/unloaded, else the element id. */
    public static int readVoxel(ServerLevel level, int vx, int vy, int vz) {
        BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (level.isOutsideBuildHeight(p) || !level.hasChunkAt(p)) return -1;
        BlockEntity be = level.getBlockEntity(p);
        if (be instanceof VoxelBlockEntity vb) return vb.c[VoxelSim.idx(vx & 15, vy & 15, vz & 15)];
        net.minecraft.world.level.block.state.BlockState st = level.getBlockState(p);
        if (st.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
            // A carpet cell is empty air for voxel painting except where a voxel entity occupies the
            // exact cell. Treating empty carpet cells as 0 lets rays fall through the thin carpet
            // to its base layer, so painting on a carpet lands in the bottom cell of the carpet
            // block - the same world height as a normal floor line in the neighbouring block.
            int eid = com.powdercraft.entity.VoxelEntity.voxelIdAtCell(level, vx, vy, vz);
            if (eid != 0) return eid;
            int ov = VoxelOverlay.of(level).getCell(p, VoxelSim.idx(vx & 15, vy & 15, vz & 15));
            return ov;
        }
        if (!st.isAir()) {
            // Voxels painted into an occupied block live in the world overlay beside it.
            int ov = VoxelOverlay.of(level).getCell(p, VoxelSim.idx(vx & 15, vy & 15, vz & 15));
            if (ov != 0) return ov;
        }
        return st.isAir() ? 0 : -1;
    }

    /** Brush-cohesion counter at a world voxel position; 0 means the particle has fully settled. */
    public static int readAnchor(ServerLevel level, int vx, int vy, int vz) {
        BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (level.isOutsideBuildHeight(p) || !level.hasChunkAt(p)) return 0;
        BlockEntity be = level.getBlockEntity(p);
        return be instanceof VoxelBlockEntity vb
                ? vb.anchor[VoxelSim.idx(vx & 15, vy & 15, vz & 15)] : 0;
    }

    /** Moves one voxel between world positions. The target must be empty; no stacking happens here. */
    public static void moveVoxel(ServerLevel level, int fx, int fy, int fz, int tx, int ty, int tz, int id) {
        if (putExact(level, tx, ty, tz, id)) clearVoxel(level, fx, fy, fz);
    }

    /**
     * Full-state exchange of two world voxels in (possibly different) fields: every per-cell array
     * travels with its voxel, like {@code VoxelSim.swap}. Used by the GRAV march at block seams,
     * where the old empty-only move stalled streams at occupied borders and reset the mover's
     * temperature/pressure/tint via {@link #putExact}. Returns false when either side has no
     * voxel field (caller then falls back to {@link #moveVoxel} for empty air).
     */
    public static boolean swapVoxels(ServerLevel level, int fx, int fy, int fz, int tx, int ty, int tz) {
        BlockPos pa = new BlockPos(fx >> 4, fy >> 4, fz >> 4);
        BlockPos pb = new BlockPos(tx >> 4, ty >> 4, tz >> 4);
        if (level.isOutsideBuildHeight(pa) || level.isOutsideBuildHeight(pb)) return false;
        if (!(level.getBlockEntity(pa) instanceof VoxelBlockEntity a)) return false;
        if (!(level.getBlockEntity(pb) instanceof VoxelBlockEntity b)) return false;
        int i = VoxelSim.idx(fx & 15, fy & 15, fz & 15);
        int j = VoxelSim.idx(tx & 15, ty & 15, tz & 15);
        if (!VoxelSim.isGravSource(a.c[i]) && VoxelSim.isGravSource(b.c[j])) return false;
        short tc = b.c[j]; b.setCell(j, a.c[i]); a.setCell(i, tc);
        float tf = b.t[j]; b.t[j] = a.t[i]; a.t[i] = tf;
        byte tl = b.life[j]; b.life[j] = a.life[i]; a.life[i] = tl;
        byte te = b.exposure[j]; b.exposure[j] = a.exposure[i]; a.exposure[i] = te;
        byte td = b.drops[j]; b.drops[j] = a.drops[i]; a.drops[i] = td;
        float tp = b.press[j]; b.press[j] = a.press[i]; a.press[i] = tp;
        byte ts = b.src[j]; b.src[j] = a.src[i]; a.src[i] = ts;
        byte tr = b.rainbow[j]; b.rainbow[j] = a.rainbow[i]; a.rainbow[i] = tr;
        int ti = b.tint[j]; b.tint[j] = a.tint[i]; a.tint[i] = ti;
        short ta = b.anchor[j]; b.anchor[j] = a.anchor[i]; a.anchor[i] = ta;
        byte tw = b.wet[j]; b.wet[j] = a.wet[i]; a.wet[i] = tw;
        byte tq = b.charge[j]; b.charge[j] = a.charge[i]; a.charge[i] = tq;
        float tv = b.fallVel[j]; b.fallVel[j] = a.fallVel[i]; a.fallVel[i] = tv;
        float tfr = b.fallFrac[j]; b.fallFrac[j] = a.fallFrac[i]; a.fallFrac[i] = tfr;
        byte th = b.heading[j]; b.heading[j] = a.heading[i]; a.heading[i] = th;
        byte tcf = b.cameFrom[j]; b.cameFrom[j] = a.cameFrom[i]; a.cameFrom[i] = tcf;
        byte tpc = b.portalCd[j]; b.portalCd[j] = a.portalCd[i]; a.portalCd[i] = tpc;
        float mx = tx - fx, my = ty - fy, mz = tz - fz;
        b.vx[j] = mx; b.vy[j] = my; b.vz[j] = mz;
        a.vx[i] = -mx; a.vy[i] = -my; a.vz[i] = -mz;
        // Arrival history for the anti-oscillation rule (same encoding as VoxelSim.swap).
        int ddx = Integer.signum((int) mx), ddy = Integer.signum((int) my), ddz = Integer.signum((int) mz);
        int d = ddx != 0 ? (ddx > 0 ? 0 : 1) : ddy != 0 ? (ddy > 0 ? 2 : 3) : (ddz > 0 ? 4 : 5);
        b.cameFrom[j] = (byte) ((d ^ 1) + 1);
        a.cameFrom[i] = (byte) (d + 1);
        b.dispFlag[j] = 0;
        a.dispFlag[i] = 0; // swap stamps never fold (see VoxelSim.swap)
        a.touch(); b.touch();
        a.wake(); b.wake();
        level.scheduleTick(pa, level.getBlockState(pa).getBlock(), 1);
        level.scheduleTick(pb, level.getBlockState(pb).getBlock(), 1);
        return true;
    }

    /**
     * Marches a ray through the voxel grid until it meets a particle or a solid block and returns the
     * last empty voxel in front of it, as {x, y, z} in world voxel coordinates (or null if the ray
     * never hits anything). Used for painting so a spray lands on top of a pile instead of inside it.
     */
    public static int[] surfaceAlongRay(ServerLevel level, Vec3 from, Vec3 to) {
        return walkRay(level, from, to, false);
    }

    /**
     * First occupied voxel along a ray, for mining. Returns null when the ray meets a normal solid
     * block or nothing at all. Unlike {@link #surfaceAlongRay}, this returns the pixel itself rather
     * than the empty cell in front of it.
     */
    public static int[] firstVoxelAlongRay(ServerLevel level, Vec3 from, Vec3 to) {
        return walkRay(level, from, to, true);
    }

    /**
     * Amanatides &amp; Woo grid traversal (DDA): visits every voxel cell the ray crosses, exactly
     * once and in order. Replaces fixed-step sampling, which could tunnel through thin diagonal
     * pixel sheets (0.4-voxel steps miss corners) and read the same cell many times.
     * hitMode: return the first occupied voxel (or null on a solid block); otherwise return the
     * last empty cell before the first obstruction.
     */
    private static int[] walkRay(ServerLevel level, Vec3 from, Vec3 to, boolean hitMode) {
        double fx = from.x * 16.0D, fy = from.y * 16.0D, fz = from.z * 16.0D;
        double gx = to.x * 16.0D, gy = to.y * 16.0D, gz = to.z * 16.0D;
        double dx = gx - fx, dy = gy - fy, dz = gz - fz;
        if (dx == 0.0D && dy == 0.0D && dz == 0.0D) return null;
        int x = (int) Math.floor(fx), y = (int) Math.floor(fy), z = (int) Math.floor(fz);
        int ex = (int) Math.floor(gx), ey = (int) Math.floor(gy), ez = (int) Math.floor(gz);
        int stepX = dx > 0 ? 1 : dx < 0 ? -1 : 0;
        int stepY = dy > 0 ? 1 : dy < 0 ? -1 : 0;
        int stepZ = dz > 0 ? 1 : dz < 0 ? -1 : 0;
        double tDeltaX = stepX == 0 ? Double.MAX_VALUE : Math.abs(1.0D / dx);
        double tDeltaY = stepY == 0 ? Double.MAX_VALUE : Math.abs(1.0D / dy);
        double tDeltaZ = stepZ == 0 ? Double.MAX_VALUE : Math.abs(1.0D / dz);
        double tMaxX = stepX == 0 ? Double.MAX_VALUE : (stepX > 0 ? x + 1 - fx : fx - x) / Math.abs(dx);
        double tMaxY = stepY == 0 ? Double.MAX_VALUE : (stepY > 0 ? y + 1 - fy : fy - y) / Math.abs(dy);
        double tMaxZ = stepZ == 0 ? Double.MAX_VALUE : (stepZ > 0 ? z + 1 - fz : fz - z) / Math.abs(dz);
        int[] lastEmpty = null;
        // Exact upper bound on cells crossed; tMax comparisons alone can stall on zero-length axes.
        int guard = Math.abs(ex - x) + Math.abs(ey - y) + Math.abs(ez - z) + 2;
        for (int n = 0; n < guard; n++) {
            int id = readVoxel(level, x, y, z);
            if (hitMode) {
                if (id > 0) return new int[]{x, y, z};
                if (id < 0) return null;
            } else if (id != 0) {
                return lastEmpty;
            }
            lastEmpty = new int[]{x, y, z};
            if (tMaxX < tMaxY && tMaxX < tMaxZ) { x += stepX; tMaxX += tDeltaX; }
            else if (tMaxY < tMaxZ) { y += stepY; tMaxY += tDeltaY; }
            else { z += stepZ; tMaxZ += tDeltaZ; }
        }
        return hitMode ? null : lastEmpty;
    }

    /** World position at the centre of a voxel. */
    public static Vec3 voxelCentre(int[] v) {
        return new Vec3((v[0] + 0.5D) / 16.0D, (v[1] + 0.5D) / 16.0D, (v[2] + 0.5D) / 16.0D);
    }

    /** Center of mass of occupied voxels near a hit voxel (used for centered "eggshell" placement). */
    public static Vec3 blobCenter(ServerLevel level, int vx, int vy, int vz, int radius) {
        int r = 32; // generous fixed scan so large blobs don't drift to one side
        long sx = 0, sy = 0, sz = 0;
        int n = 0;
        for (int x = vx - r; x <= vx + r; x++) {
            for (int y = vy - r; y <= vy + r; y++) {
                for (int z = vz - r; z <= vz + r; z++) {
                    if (readVoxel(level, x, y, z) > 0) {
                        sx += x; sy += y; sz += z; n++;
                    }
                }
            }
        }
        if (n == 0) return voxelCentre(new int[]{vx, vy, vz});
        double cx = sx / (double) n;
        double cy = sy / (double) n;
        double cz = sz / (double) n;
        // Second pass: ignore far-out shell voxels so a partial eggshell doesn't pull center sideways.
        long sx2 = 0; long sy2 = 0; long sz2 = 0; int n2 = 0;
        int maxD2 = 0;
        for (int x = vx - r; x <= vx + r; x++) {
            for (int y = vy - r; y <= vy + r; y++) {
                for (int z = vz - r; z <= vz + r; z++) {
                    if (readVoxel(level, x, y, z) > 0) {
                        int dx = (int)Math.round(x - cx);
                        int dy = (int)Math.round(y - cy);
                        int dz = (int)Math.round(z - cz);
                        int d2 = dx*dx + dy*dy + dz*dz;
                        if (d2 > maxD2) maxD2 = d2;
                    }
                }
            }
        }
        double keepR2 = Math.max(9.0D, maxD2 * 0.70D); // keep core + most of blob, ignore outlier shell side
        for (int x = vx - r; x <= vx + r; x++) {
            for (int y = vy - r; y <= vy + r; y++) {
                for (int z = vz - r; z <= vz + r; z++) {
                    if (readVoxel(level, x, y, z) > 0) {
                        double dx = x - cx, dy = y - cy, dz = z - cz;
                        if ((dx*dx + dy*dy + dz*dz) <= keepR2) { sx2 += x; sy2 += y; sz2 += z; n2++; }
                    }
                }
            }
        }
        if (n2 > 0) { cx = sx2 / (double) n2; cy = sy2 / (double) n2; cz = sz2 / (double) n2; }
        return new Vec3((cx + 0.5D) / 16.0D, (cy + 0.5D) / 16.0D, (cz + 0.5D) / 16.0D);
    }

    /**
     * Radius that contains the aimed blob: 98 Fibonacci-sphere rays out to 256 voxels, padded a few
     * percent because rays are discrete. A full cube scan is O(r^3) and unusable for big eggshells;
     * this is O(rays * r) reads and stays accurate as the blob grows (26 axis/diagonal rays left wide
     * angular gaps that a large blob could poke through).
     */
    public static int blobExtent(ServerLevel level, Vec3 center, int vx, int vy, int vz, int radius) {
        int cx = (int) Math.floor(center.x * 16.0D);
        int cy = (int) Math.floor(center.y * 16.0D);
        int cz = (int) Math.floor(center.z * 16.0D);
        int max = 256;
        double maxD2 = 0.0D;
        int rays = 98;
        double golden = Math.PI * (3.0D - Math.sqrt(5.0D));
        for (int i = 0; i < rays; i++) {
            double uy = 1.0D - 2.0D * (i + 0.5D) / rays;
            double ring = Math.sqrt(Math.max(0.0D, 1.0D - uy * uy));
            double phi = i * golden;
            double dx = Math.cos(phi) * ring, dy = uy, dz = Math.sin(phi) * ring;
            for (int s = 1; s <= max; s++) {
                int px = cx + (int) Math.round(dx * s);
                int py = cy + (int) Math.round(dy * s);
                int pz = cz + (int) Math.round(dz * s);
                int found = readVoxel(level, px, py, pz);
                if (found < 0) break; // a solid wall ends this ray
                if (found > 0) maxD2 = Math.max(maxD2, (double) s * s);
            }
        }
        if (maxD2 <= 0.0D) return Math.max(2, radius + 1);
        // Fixed small margin only: a percentage pad grows into a huge air gap at large radii.
        int measured = (int) Math.ceil(Math.sqrt(maxD2)) + 1;
        return Math.max(2, measured);
    }

    /**
     * Very short brush cohesion: just enough for a fresh globe to read as a sphere for a moment, then
     * weight and friction take over. The old 80/64 values outlived the block's awake window and could
     * leave powder frozen forever.
     */
    public static byte brushAnchor(int id) {
        // Fresh rope holds only while being stretched; unconnected it flops down at once.
        if (id == Voxels.ROPE) return 16;
        if (id == Voxels.BRIDGE_PLANK) return 24;
        Voxels.K kind = Voxels.kind(id);
        // Liquids should flow immediately (filling pools/lakes) instead of hanging in place.
        if (kind == Voxels.K.LIQUID) return 0;
        if (kind == Voxels.K.POWDER) return (byte) 8;
        return 0;
    }

    /**
     * Lays a solid sphere centred on one voxel cell. Unlike the old 2x2 cluster this is a true globe:
     * level 0 is a single voxel, 1 is a small ball, and larger radii keep the rounded silhouette.
     * Occupied cells are skipped instead of stacking a column on top of them, which used to turn the
     * sphere into a lumpy mound. Returns the number of voxels placed.
     */
    public static int sphere(ServerLevel level, int cx, int cy, int cz, int radius, int id,
                             net.minecraft.server.level.ServerPlayer player) {
        double reach = Math.max(0.5D, radius + 0.5D);
        double reach2 = reach * reach;
        int placed = 0;
        for (int vx = cx - radius - 1; vx <= cx + radius + 1; vx++) {
            double dx = vx - cx;
            for (int vy = cy - radius - 1; vy <= cy + radius + 1; vy++) {
                double dy = vy - cy;
                for (int vz = cz - radius - 1; vz <= cz + radius + 1; vz++) {
                    double dz = vz - cz;
                    if (dx * dx + dy * dy + dz * dz > reach2) continue;
                    if (putExact(level, vx, vy, vz, id, player)) placed++;
                }
            }
        }
        return placed;
    }

    /**
     * Places exactly {@code count} voxels around the aimed cell, never leaving its 16³ field. This is
     * the wand's low scaler mode (0/1 = one voxel, 2..12 = that many voxels). Candidates are visited in
     * a fixed nearest-first order, so a small placement always lands in the same local cells instead of
     * spilling across a block border like a radius-based globe.
     */
    /**
     * Range -1 cage mode: places a hollow shell around a blob so particles stay inside.
     * Thickness controls eggshell wall thickness (in voxels). Only empty voxels are filled.
     * The shell radius can now reach 256, and the scan is O(radius^2 * thickness) instead of
     * O(radius^3) by solving the z-span of the shell per column.
     */
    public static int brushShell(ServerLevel level, Vec3 center, int innerRadius, int thickness, int id, int max,
                                 net.minecraft.server.level.ServerPlayer player) {
        if (id < 0) return 0;
        int t = Math.max(1, Math.min(8, thickness));
        int inner = Math.max(1, Math.min(256, innerRadius));
        double cxf = center.x * 16.0D, cyf = center.y * 16.0D, czf = center.z * 16.0D;
        int placed = 0;
        int limit = Math.max(0, max);
        if (limit == 0) return 0;
        // innerRadius already contains the blob, so start half a voxel outside it: thickness 1 is
        // then exactly one layer hugging the previous glob (Gobstopper-style, no gap between layers).
        double innerR = Math.max(0.5D, inner - 0.9D);
        double outerR = innerR + t + 0.70D;
        double outer2 = outerR * outerR;
        double inner2 = innerR * innerR;
        for (int x = (int) Math.floor(cxf - outerR); x <= (int) Math.floor(cxf + outerR) && placed < limit; x++) {
            double dx = (x + 0.5D) - cxf;
            for (int y = (int) Math.floor(cyf - outerR); y <= (int) Math.floor(cyf + outerR) && placed < limit; y++) {
                double dy = (y + 0.5D) - cyf;
                double dxy2 = dx * dx + dy * dy;
                double zOut2 = outer2 - dxy2;
                if (zOut2 <= 0.0D) continue;
                double zOut = Math.sqrt(zOut2);
                double zIn = inner2 > dxy2 ? Math.sqrt(inner2 - dxy2) : 0.0D;
                int zLo = (int) Math.ceil(czf - 0.5D - zOut);
                int zHi = (int) Math.floor(czf - 0.5D + zOut);
                for (int z = zLo; z <= zHi && placed < limit; z++) {
                    double dz = (z + 0.5D) - czf;
                    if (Math.abs(dz) < zIn) continue; // inside the hollow egg
                    if (id == 0) { if (clearVoxel(level, x, y, z)) placed++; }
                    else if (putExact(level, x, y, z, id, player)) placed++;
                }
            }
        }
        return placed;
    }

    public static int brushExact(ServerLevel level, Vec3 loc, int count, int id, int max,
                                 net.minecraft.server.level.ServerPlayer player) {
        int wanted = Math.min(Math.max(1, count), Math.max(1, max));
        int cx = (int) Math.floor(loc.x * 16.0D);
        int cy = (int) Math.floor(loc.y * 16.0D);
        int cz = (int) Math.floor(loc.z * 16.0D);
        int baseX = (cx >> 4) << 4, baseY = (cy >> 4) << 4, baseZ = (cz >> 4) << 4;
        int localX = cx - baseX, localY = cy - baseY, localZ = cz - baseZ;

        List<int[]> candidates = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (int dy = -2; dy <= 2; dy++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int lx = clampLocal(localX + dx), ly = clampLocal(localY + dy), lz = clampLocal(localZ + dz);
                    long key = ((long) lx << 8) | ((long) ly << 4) | lz;
                    if (!seen.add(key)) continue;
                    int ox = lx - localX, oy = ly - localY, oz = lz - localZ;
                    candidates.add(new int[]{baseX + lx, baseY + ly, baseZ + lz,
                            ox * ox + oy * oy + oz * oz});
                }
            }
        }
        candidates.sort(Comparator.comparingInt((int[] a) -> a[3])
                .thenComparingInt(a -> a[1]).thenComparingInt(a -> a[2]).thenComparingInt(a -> a[0]));

        int placed = 0;
        for (int[] cell : candidates) {
            if (placed >= wanted) break;
            boolean wrote = id == 0
                    ? clearVoxel(level, cell[0], cell[1], cell[2], player, true)
                    : putExact(level, cell[0], cell[1], cell[2], id, player);
            if (wrote) placed++;
        }
        return placed;
    }

    private static int clampLocal(int v) {
        return Math.max(0, Math.min(15, v));
    }

    private static boolean isBridgePiece(int id) {
        return id == Voxels.ROPE || id == Voxels.BRIDGE_PLANK || id == Voxels.BRIDGE_POST;
    }

    private static boolean adjacentBridge(ServerLevel level, int x, int y, int z) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            if (isBridgePiece(readVoxel(level, x + d[0], y + d[1], z + d[2]))) return true;
        }
        return false;
    }

    /**
     * Stretches a rope (or lays the next deck plank) from the existing bridge piece nearest the
     * aim. Every new voxel is adjacent to the previous one, so a span grows cell by cell along
     * the player's look instead of appearing as a disconnected spray globe.
     */
    public static int extendBridgePiece(ServerLevel level, Vec3 eye, Vec3 rayEnd, Vec3 loc, Vec3 look, int count,
                                        int width, int max, boolean toTarget, int id, int[] remembered,
                                        net.minecraft.server.level.ServerPlayer player) {
        if (id != Voxels.ROPE && id != Voxels.BRIDGE_PLANK) return 0;
        boolean plank = id == Voxels.BRIDGE_PLANK;
        int wanted = Math.min(Math.max(1, count), Math.max(0, max));
        if (wanted == 0) return 0;
        int cap = plank && width > 0 ? brushBudget(width, max) : (toTarget ? Math.max(0, max) : wanted);
        int tx = (int) Math.floor(loc.x * 16.0D);
        int ty = (int) Math.floor(loc.y * 16.0D);
        int tz = (int) Math.floor(loc.z * 16.0D);

        int[] anchor = null;
        boolean rememberedValid = remembered != null && remembered.length == 3
                && isBridgePiece(readVoxel(level, remembered[0], remembered[1], remembered[2]));
        // Rope always stretches from the post the player last touched, even if it is no
        // longer on the crosshair (so both posts do not need to be in view at once).
        if (rememberedValid && !plank) anchor = remembered.clone();
        // First bridge piece met along the whole gaze ray (tolerating a three-voxel offset):
        // that is the piece being stretched from, however far ahead it is. The component walk
        // below then refines it to the component point nearest the aimed cell.
        double dist = eye.distanceTo(rayEnd);
        int steps = Math.max(1, (int) Math.ceil(dist * 4.0D));
        if (anchor == null) outer:
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            int sx = (int) Math.floor((eye.x + (rayEnd.x - eye.x) * t) * 16.0D);
            int sy = (int) Math.floor((eye.y + (rayEnd.y - eye.y) * t) * 16.0D);
            int sz = (int) Math.floor((eye.z + (rayEnd.z - eye.z) * t) * 16.0D);
            for (int dx = -3; dx <= 3; dx++) {
                for (int dy = -3; dy <= 3; dy++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        int px = sx + dx, py = sy + dy, pz = sz + dz;
                        if (isBridgePiece(readVoxel(level, px, py, pz))) {
                            anchor = new int[]{px, py, pz};
                            break outer;
                        }
                    }
                }
            }
        }
        if (anchor == null && rememberedValid) anchor = remembered.clone();
        if (anchor == null) {
            int best = Integer.MAX_VALUE;
            for (int dx = -8; dx <= 8; dx++) {
                for (int dy = -8; dy <= 8; dy++) {
                    for (int dz = -8; dz <= 8; dz++) {
                        if (!isBridgePiece(readVoxel(level, tx + dx, ty + dy, tz + dz))) continue;
                        int d2 = dx * dx + dy * dy + dz * dz;
                        if (d2 < best) { best = d2; anchor = new int[]{tx + dx, ty + dy, tz + dz}; }
                    }
                }
            }
        }
        if (anchor == null) {
            // First plank of a deck: lay it at the aimed cell, then fill its strip around it.
            if (!plank || readVoxel(level, tx, ty, tz) != 0) return 0;
            if (!putExact(level, tx, ty, tz, id, player)) return 0;
            int placedFirst = 1;
            if (width > 0) {
                int[] perp = dominantStep(look)[0] != 0 ? new int[]{0, 0, 1} : new int[]{1, 0, 0};
                for (int layer = 0; layer <= 1 && placedFirst < cap; layer++) {
                    int wantY = ty + layer;
                    for (int mag = 1; mag <= width && placedFirst < cap; mag++) {
                        for (int sgn = -1; sgn <= 1 && placedFirst < cap; sgn += 2) {
                            int nx = tx + perp[0] * sgn * mag;
                            int nz = tz + perp[2] * sgn * mag;
                            if (readVoxel(level, nx, wantY, nz) != 0) continue;
                            if (!adjacentBridge(level, nx, wantY, nz)) continue;
                            if (putExact(level, nx, wantY, nz, id, player)) placedFirst++;
                        }
                    }
                }
            }
            return placedFirst;
        }
        // Refresh the whole strand's construction hold and start from its point nearest the aim.
        // Rope starts from a post TOP, never from blank wall or a plank-only span.
        anchor = bridgeComponentStart(level, anchor, tx, ty, tz, !plank);
        // Rope only places from a span that reaches a bridge post.
        if (!plank && anchor[3] == 0) return 0;

        // A* over empty cells from the component point nearest the aim to a goal one brush-step
        // past the aimed cell, so the strand routes around obstructions instead of getting stuck.
        // Planks are a deck: the goal is the aimed cell itself, clamped to a two-layer band.
        int[] step = dominantStep(look);
        int deckLow = anchor[1];
        if (plank && readVoxel(level, anchor[0], anchor[1], anchor[2]) == Voxels.BRIDGE_PLANK
                && readVoxel(level, anchor[0], anchor[1] - 1, anchor[2]) == Voxels.BRIDGE_PLANK) {
            deckLow = anchor[1] - 1; // already two deep here: do not allow a third layer
        }
        int gx, gy, gz;
        if (plank) {
            gx = tx; gy = Math.max(deckLow, Math.min(deckLow + 1, ty)); gz = tz;
        } else if (toTarget) {
            gx = tx; gy = ty; gz = tz;
        } else {
            gx = tx + step[0] * wanted; gy = ty + step[1] * wanted; gz = tz + step[2] * wanted;
        }
        boolean goalEmpty = readVoxel(level, gx, gy, gz) == 0;
        int minX = Math.min(anchor[0], gx) - 8, maxX = Math.max(anchor[0], gx) + 8;
        int minY = plank ? deckLow : Math.min(anchor[1], gy) - 8;
        int maxY = plank ? deckLow + 1 : Math.max(anchor[1], gy) + 8;
        int minZ = Math.min(anchor[2], gz) - 8, maxZ = Math.max(anchor[2], gz) + 8;

        java.util.PriorityQueue<int[]> open = new java.util.PriorityQueue<>(
                java.util.Comparator.comparingInt((int[] a) -> a[3] + a[4]).thenComparingInt(a -> a[4]));
        java.util.HashMap<Long, Integer> gScore = new java.util.HashMap<>();
        java.util.HashMap<Long, Long> parent = new java.util.HashMap<>();
        long startKey = bridgeKey(anchor[0], anchor[1], anchor[2]);
        gScore.put(startKey, 0);
        open.add(new int[]{anchor[0], anchor[1], anchor[2], 0, manhattan(anchor[0], anchor[1], anchor[2], gx, gy, gz)});
        int[] goalCell = null;
        int expansions = 0;
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!open.isEmpty() && expansions++ < 30000) {
            int[] cur = open.poll();
            long curKey = bridgeKey(cur[0], cur[1], cur[2]);
            Integer known = gScore.get(curKey);
            if (known == null || cur[3] > known) continue;
            boolean atGoal = goalEmpty
                    ? (cur[0] == gx && cur[1] == gy && cur[2] == gz)
                    : manhattan(cur[0], cur[1], cur[2], gx, gy, gz) <= 1;
            if (atGoal && !(cur[0] == anchor[0] && cur[1] == anchor[1] && cur[2] == anchor[2])) {
                goalCell = new int[]{cur[0], cur[1], cur[2]};
                break;
            }
            for (int[] d : dirs) {
                int nx = cur[0] + d[0], ny = cur[1] + d[1], nz = cur[2] + d[2];
                if (nx < minX || nx > maxX || ny < minY || ny > maxY || nz < minZ || nz > maxZ) continue;
                if (readVoxel(level, nx, ny, nz) != 0) continue;
                int ng = cur[3] + 1;
                long nk = bridgeKey(nx, ny, nz);
                Integer old = gScore.get(nk);
                if (old != null && old <= ng) continue;
                gScore.put(nk, ng);
                parent.put(nk, curKey);
                open.add(new int[]{nx, ny, nz, ng, manhattan(nx, ny, nz, gx, gy, gz)});
            }
        }
        if (goalCell == null) return 0;

        List<int[]> path = new ArrayList<>();
        long k = bridgeKey(goalCell[0], goalCell[1], goalCell[2]);
        while (k != startKey) {
            path.add(new int[]{(int) (k >> 42) - 1048576, (int) ((k >> 21) & 0x1FFFFF) - 1048576,
                    (int) (k & 0x1FFFFF) - 1048576});
            Long p = parent.get(k);
            if (p == null) break;
            k = p;
        }
        java.util.Collections.reverse(path);

        int placed = 0;
        List<int[]> spine = new ArrayList<>();
        spine.add(anchor);
        for (int[] cell : path) {
            if (placed < cap && readVoxel(level, cell[0], cell[1], cell[2]) == 0) {
                if (!putExact(level, cell[0], cell[1], cell[2], id, player)) break;
                placed++;
            }
            spine.add(cell);
        }
        if (plank && width > 0 && placed < cap) {
            // Plank form: fill sideways from the spine into a strip, then a second layer on
            // top of it. Nothing is placed above deckLow+1, so the deck stays two voxels tall.
            int[] perp = step[0] != 0 ? new int[]{0, 0, 1} : new int[]{1, 0, 0};
            for (int layer = 0; layer <= 1 && placed < cap; layer++) {
                int wantY = deckLow + layer;
                for (int[] c : spine) {
                    if (placed >= cap) break;
                    for (int mag = 1; mag <= width && placed < cap; mag++) {
                        for (int sgn = -1; sgn <= 1 && placed < cap; sgn += 2) {
                            int off = sgn * mag;
                            int nx = c[0] + perp[0] * off;
                            int ny = wantY;
                            int nz = c[2] + perp[2] * off;
                            if (readVoxel(level, nx, ny, nz) != 0) continue;
                            if (!adjacentBridge(level, nx, ny, nz)) continue;
                            if (putExact(level, nx, ny, nz, id, player)) placed++;
                        }
                    }
                }
            }
        }
        return placed;
    }

    private static long bridgeKey(int x, int y, int z) {
        return (((long) (x + 1048576) & 0x1FFFFFL) << 42)
                | (((long) (y + 1048576) & 0x1FFFFFL) << 21)
                | ((long) (z + 1048576) & 0x1FFFFFL);
    }

    private static int manhattan(int ax, int ay, int az, int bx, int by, int bz) {
        return Math.abs(ax - bx) + Math.abs(ay - by) + Math.abs(az - bz);
    }

    private static int[] dominantStep(Vec3 look) {
        double ax = Math.abs(look.x), ay = Math.abs(look.y), az = Math.abs(look.z);
        if (ay >= ax && ay >= az) return new int[]{0, look.y >= 0 ? 1 : -1, 0};
        if (ax >= az) return new int[]{look.x >= 0 ? 1 : -1, 0, 0};
        return new int[]{0, 0, look.z >= 0 ? 1 : -1};
    }

    private static void setBridgeAnchor(ServerLevel level, int x, int y, int z, int value) {
        BlockPos p = new BlockPos(x >> 4, y >> 4, z >> 4);
        if (level.isOutsideBuildHeight(p) || !(level.getBlockEntity(p) instanceof VoxelBlockEntity vb)) return;
        vb.anchor[VoxelSim.idx(x & 15, y & 15, z & 15)] = (short) value;
        vb.touch();
        vb.editNano = System.nanoTime(); // lifecycle instrumentation: edit -> sync -> visible
        vb.wake();
        level.scheduleTick(p, level.getBlockState(p).getBlock(), 1);
    }

    /**
     * Walks the bridge component containing {@code anchor}: refreshes the construction anchor on
     * its rope/plank cells (so a strand being stretched does not fall mid-build) and returns the
     * component cell nearest the aimed target, which is where extension should start.
     */
    private static int[] bridgeComponentStart(ServerLevel level, int[] anchor, int tx, int ty, int tz,
                                              boolean preferTopPost) {
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        queue.add(anchor);
        seen.add(bridgeKey(anchor[0], anchor[1], anchor[2]));
        int[] best = new int[]{anchor[0], anchor[1], anchor[2], 0};
        int bestDist = manhattan(anchor[0], anchor[1], anchor[2], tx, ty, tz);
        int[] bestTop = null;
        int bestTopDist = Integer.MAX_VALUE;
        boolean hasPost = false;
        int visits = 0;
        while (!queue.isEmpty() && visits++ < 8192) {
            int[] cur = queue.poll();
            int id = readVoxel(level, cur[0], cur[1], cur[2]);
            if (id == Voxels.BRIDGE_POST) {
                hasPost = true;
                // Rope ties only at a post top (no post voxel above this one).
                if (readVoxel(level, cur[0], cur[1] + 1, cur[2]) != Voxels.BRIDGE_POST) {
                    int d = manhattan(cur[0], cur[1], cur[2], tx, ty, tz);
                    if (d < bestTopDist) { bestTopDist = d; bestTop = cur; }
                }
            }
            if (id == Voxels.ROPE) setBridgeAnchor(level, cur[0], cur[1], cur[2], 16);
            else if (id == Voxels.BRIDGE_PLANK) setBridgeAnchor(level, cur[0], cur[1], cur[2], 24);
            int d = manhattan(cur[0], cur[1], cur[2], tx, ty, tz);
            if (d < bestDist) { bestDist = d; best = new int[]{cur[0], cur[1], cur[2], 0}; }
            for (int[] dir : dirs) {
                int nx = cur[0] + dir[0], ny = cur[1] + dir[1], nz = cur[2] + dir[2];
                if (!seen.add(bridgeKey(nx, ny, nz))) continue;
                if (isBridgePiece(readVoxel(level, nx, ny, nz))) queue.add(new int[]{nx, ny, nz});
            }
        }
        if (preferTopPost && bestTop != null) {
            return new int[]{bestTop[0], bestTop[1], bestTop[2], 1};
        }
        best[3] = hasPost ? 1 : 0;
        return best;
    }

    /**
     * Builds a straight bridge post upward. When the player aims at an existing post the new
     * voxels stack directly on top of it; otherwise they rise from the aimed cell.
     */
    public static int extendPost(ServerLevel level, Vec3 loc, int[] aimedPost, int count, int max,
                                 net.minecraft.server.level.ServerPlayer player) {
        int wanted = Math.min(Math.max(1, count), Math.max(0, max));
        if (wanted == 0) return 0;
        int x, y, z;
        if (aimedPost != null && readVoxel(level, aimedPost[0], aimedPost[1], aimedPost[2]) == Voxels.BRIDGE_POST) {
            x = aimedPost[0]; z = aimedPost[2]; y = aimedPost[1] + 1;
        } else {
            x = (int) Math.floor(loc.x * 16.0D);
            y = (int) Math.floor(loc.y * 16.0D);
            z = (int) Math.floor(loc.z * 16.0D);
            // A mid-air aim may sit below the top of an existing column: find it and continue up.
            for (int scan = y; scan > y - 64; scan--) {
                if (readVoxel(level, x, scan, z) == Voxels.BRIDGE_POST) { y = scan + 1; break; }
            }
            while (readVoxel(level, x, y, z) == Voxels.BRIDGE_POST) y++;
        }
        int placed = 0;
        while (placed < wanted) {
            int here = readVoxel(level, x, y, z);
            if (here == Voxels.BRIDGE_POST) { y++; continue; }
            if (here != 0) break;
            if (!putExact(level, x, y, z, Voxels.BRIDGE_POST, player)) break;
            placed++;
            y++;
        }
        return placed;
    }

    /**
     * Per-call write budget for a brush. The configured cap is still honoured when it is larger, but a
     * stale/small value can no longer stop a large globe at the first 16³ field. Globes up to
     * {@link #FULL_GLOBE_BUDGET_RADIUS} get enough writes to finish in one stroke; larger ones keep the
     * same centre-out order and finish over the next strokes.
     */
    static int brushBudget(int radius, int max) {
        // Hard ceiling: the configured value can be raised to millions, which would let one
        // spray place millions of voxels in a tick. Larger globes simply finish over several.
        int configured = Math.max(1, Math.min(262_144, PowderConfig.BRUSH_WRITES_PER_CALL.get()));
        int fullRadius = Math.max(0, Math.min(radius, FULL_GLOBE_BUDGET_RADIUS));
        double reach = Math.max(0.5D, fullRadius + 0.5D);
        // Continuous sphere volume plus a lattice-boundary margin is a safe upper bound on the number
        // of voxel centres the brush visits.
        long fullGlobe = (long) Math.ceil((4.0D / 3.0D) * Math.PI * reach * reach * reach)
                + 16L * (fullRadius + 2L) * (fullRadius + 2L);
        long budget = Math.max(configured, fullGlobe);
        if (budget > Integer.MAX_VALUE) budget = Integer.MAX_VALUE;
        return Math.min(Math.max(1, max), (int) budget);
    }

    /** Sprays or erases a ball of voxels (radius in voxels) around a world position. Returns voxels placed. */
    public static int brush(ServerLevel level, Vec3 loc, int radius, int id, float density, RandomSource r) {
        return brush(level, loc, radius, id, density, r, Integer.MAX_VALUE);
    }

    /** Sprays or erases a ball of voxels; returns count placed; placing stops at {@code max}. */
    public static int brush(ServerLevel level, Vec3 loc, int radius, int id, float density, RandomSource r, int max) {
        return brush(level, loc, radius, id, density, r, max, null);
    }

    /** Brush whose successful writes are recorded for the player's undo button. */
    public static int brush(ServerLevel level, Vec3 loc, int radius, int id, float density, RandomSource r, int max,
                            net.minecraft.server.level.ServerPlayer player) {
        com.powdercraft.PerfProbe.begin();
        try {
            return brushBody(level, loc, radius, id, density, r, max, player);
        } finally {
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.BRUSH);
        }
    }

    /** The brush write loop, measured as BRUSH by {@link #brush}. */
    private static int brushBody(ServerLevel level, Vec3 loc, int radius, int id, float density, RandomSource r, int max,
                            net.minecraft.server.level.ServerPlayer player) {
        // Measure from the aimed point in voxel-centre space, otherwise the circle is offset by
        // half a voxel and reads as a broken half-disc on a surface.
        double fx = loc.x * 16.0D, fy = loc.y * 16.0D, fz = loc.z * 16.0D;
        double reach = Math.max(0.5D, radius + 0.5D);
        double reach2 = reach * reach;
        // Visit cells in centre-out shells. A large brush can be cut short by the per-tick write
        // budget or by the material the player actually owns; centre-out writes make that a smaller
        // globe instead of a flat slab from whichever axis happened to be scanned first.
        int cx = (int) Math.floor(fx);
        int cy = (int) Math.floor(fy);
        int cz = (int) Math.floor(fz);
        int maxShell = (int) Math.ceil(reach) + 1;
        int budget = brushBudget(radius, max);
        int placed = 0;
        for (int shell = 0; shell <= maxShell; shell++) {
            for (int vx = cx - shell; vx <= cx + shell; vx++) {
                double dx = vx + 0.5D - fx;
                for (int vy = cy - shell; vy <= cy + shell; vy++) {
                    double dy = vy + 0.5D - fy;
                    for (int vz = cz - shell; vz <= cz + shell; vz++) {
                        if (Math.max(Math.abs(vx - cx),
                                Math.max(Math.abs(vy - cy), Math.abs(vz - cz))) != shell) continue;
                        if (placed >= budget) return placed;
                        double dz = vz + 0.5D - fz;
                        if (dx * dx + dy * dy + dz * dz > reach2) continue;
                        if (density < 1.0F && r.nextFloat() > density) continue;
                        // Exact writes keep the brush a sphere. Stacking on occupied cells used to grow a
                        // mound one voxel at a time and destroy the globe silhouette on repeated strokes.
                        boolean wrote = id == 0
                                ? clearVoxel(level, vx, vy, vz, player, true)
                                : putExact(level, vx, vy, vz, id, player);
                        if (wrote) placed++;
                    }
                }
            }
        }
        return placed;
    }

    /**
     * Chisel-&-Bits-style bit placement. Fills a flat patch of bits on the plane of the aimed face,
     * one voxel thick along {@code normal}; the two other axes form the plane. With {@code count > 0}
     * exactly that many bits are placed nearest-first (brush sizes 1-4); with {@code radius >= 0} a
     * square patch of side {@code 2*radius+1} is filled. Only empty cells are written, so a stroke
     * traces rims, walls and little containers a pixel at a time instead of carving a line through air.
     */
    public static int brushBits(ServerLevel level, int vx, int vy, int vz, Direction normal,
                                int radius, int count, int id, int max,
                                net.minecraft.server.level.ServerPlayer player) {
        if (id < 0) return 0;
        int limit = Math.max(0, max);
        if (limit == 0) return 0;

        int ax = Math.abs(normal.getStepX());
        int ay = Math.abs(normal.getStepY());
        // Two in-plane axes perpendicular to the face normal.
        int ux, uy, uz, wx, wy, wz;
        if (ay == 1) {
            ux = 1; uy = 0; uz = 0; wx = 0; wy = 0; wz = 1;
        } else if (ax == 1) {
            ux = 0; uy = 1; uz = 0; wx = 0; wy = 0; wz = 1;
        } else {
            ux = 1; uy = 0; uz = 0; wx = 0; wy = 1; wz = 0;
        }

        int placed = 0;
        if (count > 0) {
            int r = Math.max(2, Math.min(8, (int) Math.ceil(Math.sqrt(count)) + 1));
            List<int[]> cells = new ArrayList<>();
            for (int du = -r; du <= r; du++) {
                for (int dw = -r; dw <= r; dw++) {
                    cells.add(new int[]{du, dw, du * du + dw * dw});
                }
            }
            cells.sort(Comparator.comparingInt((int[] a) -> a[2])
                    .thenComparingInt(a -> a[1]).thenComparingInt(a -> a[0]));
            for (int[] c : cells) {
                if (placed >= count || placed >= limit) break;
                int tx = vx + ux * c[0] + wx * c[1];
                int ty = vy + uy * c[0] + wy * c[1];
                int tz = vz + uz * c[0] + wz * c[1];
                if (id == 0) {
                    if (clearVoxel(level, tx, ty, tz, player, true)) placed++;
                } else if (placeStacked(level, tx, ty, tz, normal, id, player)) {
                    placed++;
                }
            }
            return placed;
        }

        int r = Math.max(0, Math.min(24, radius));
        for (int du = -r; du <= r && placed < limit; du++) {
            for (int dw = -r; dw <= r && placed < limit; dw++) {
                int tx = vx + ux * du + wx * dw;
                int ty = vy + uy * du + wy * dw;
                int tz = vz + uz * du + wz * dw;
                if (id == 0) {
                    if (clearVoxel(level, tx, ty, tz, player, true)) placed++;
                } else if (placeStacked(level, tx, ty, tz, normal, id, player)) {
                    placed++;
                }
            }
        }
        return placed;
    }

    /**
     * Places one bit, stacking on top of what is already there instead of punching through it.
     * The aimed cell is tried first, then the same column upward (so filling a container builds
     * layer by layer), then outward along the face normal when there is a ceiling above.
     */
    private static boolean placeStacked(ServerLevel level, int vx, int vy, int vz, Direction normal,
                                        int id, net.minecraft.server.level.ServerPlayer player) {
        if (putExact(level, vx, vy, vz, id, player)) return true;
        for (int up = 1; up <= 4; up++) {
            if (putExact(level, vx, vy + up, vz, id, player)) return true;
        }
        int x = vx, y = vy, z = vz;
        for (int i = 0; i < 12; i++) {
            x += normal.getStepX();
            y += normal.getStepY();
            z += normal.getStepZ();
            if (putExact(level, x, y, z, id, player)) return true;
        }
        return false;
    }

    /**
     * Places a straight line of voxels along the dominant horizontal look axis. Used by wall voxels
     * to build clean barriers/waterslide walls instead of blobs.
     */
    public static int brushLine(ServerLevel level, Vec3 loc, Vec3 look, int length, int id, int max,
                                net.minecraft.server.level.ServerPlayer player) {
        double ax = Math.abs(look.x), ay = Math.abs(look.y), az = Math.abs(look.z);
        int dx = 0, dy = 0, dz = 0;
        // Prefer horizontal line for walls; use look direction to pick X or Z.
        if (ax >= az) dx = look.x >= 0 ? 1 : -1;
        else dz = look.z >= 0 ? 1 : -1;
        if (ax < 0.01 && az < 0.01) { dx = 1; }

        int cx = (int) Math.floor(loc.x * 16.0D);
        int cy = (int) Math.floor(loc.y * 16.0D);
        int cz = (int) Math.floor(loc.z * 16.0D);
        int len = Math.max(1, length);
        int start = -(len / 2); int endIdx = start + len - 1;
        int budget = Math.min(Math.max(1, max), len);
        int placed = 0;
        for (int i = start; i <= endIdx && placed < budget; i++) {
            int vx = cx + dx * i, vy = cy + dy * i, vz = cz + dz * i;
            boolean wrote = id == 0
                    ? clearVoxel(level, vx, vy, vz, player, true)
                    : putExact(level, vx, vy, vz, id, player);
            if (wrote) placed++;
        }
        return placed;
    }

    /**
     * Fills a short straight run of cells from a point along the Y axis, skipping occupied cells.
     * The wand uses it to bridge the gap between successive spray emissions: a fast stream would
     * otherwise read as separate clumps with empty space between them.
     */
    public static int brushStream(ServerLevel level, Vec3 loc, int dirY, int length,
                                  int id, float density, int max,
                                  net.minecraft.server.level.ServerPlayer player) {
        if (id <= 0 || dirY == 0 || length <= 0) return 0;
        if (Voxels.kind(id) == Voxels.K.STATIC) return 0; // statics never stream: no strays below a blob
        int cx = (int) Math.floor(loc.x * 16.0D);
        int cy = (int) Math.floor(loc.y * 16.0D);
        int cz = (int) Math.floor(loc.z * 16.0D);
        int budget = Math.min(Math.max(1, max), length);
        int placed = 0;
        for (int i = 1; i <= length && placed < budget; i++) {
            if (density < 1.0F && level.getRandom().nextFloat() > density) continue;
            if (putExact(level, cx, cy + dirY * i, cz, id, player)) placed++;
        }
        return placed;
    }

    /**
     * Fills a calm pool of liquid voxels. Places a rounded pool shape and pours downward into empty
     * space so a small lake can be filled quickly without a huge spray of active particles.
     * Capped to keep the sim stable.
     */
    public static int fillLiquid(ServerLevel level, Vec3 loc, int radius, int id, int max,
                                 net.minecraft.server.level.ServerPlayer player) {
        if (id <= 0) return 0;
        int r = Math.max(1, Math.min(radius, 16));
        int cx = (int) Math.floor(loc.x * 16.0D);
        int cy = (int) Math.floor(loc.y * 16.0D);
        int cz = (int) Math.floor(loc.z * 16.0D);
        double horizR = r + 0.25D;
        double horizR2 = horizR * horizR;
        int depth = Math.max(3, Math.min(16, r + 4));
        int top = Math.max(1, r / 2);
        // Hard cap: one pour should not create an absurd number of active liquid voxels.
        int budget = Math.min(Math.max(1, max), Math.min(2048, (r * 2 + 1) * (r * 2 + 1) * 4));
        int placed = 0;
        for (int dy = top; dy >= -depth && placed < budget; dy--) {
            // Rounded top, wider middle, slightly narrowing bottom to avoid a weird flat cylinder.
            double layerScale = dy > 0 ? (1.0D - (dy / (double) (top + 1)) * 0.35D)
                    : (1.0D - (Math.abs(dy) / (double) (depth + 1)) * 0.20D);
            double layerR2 = horizR2 * layerScale * layerScale;
            for (int dx = -r; dx <= r && placed < budget; dx++) {
                for (int dz = -r; dz <= r && placed < budget; dz++) {
                    double d2 = dx * dx + dz * dz;
                    if (d2 > layerR2) continue;
                    int vx = cx + dx;
                    int vy = cy + dy;
                    int vz = cz + dz;
                    BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
                    if (level.isOutsideBuildHeight(p)) continue;
                    BlockState s = level.getBlockState(p);
                    // Only pour into air/replaceable space or an existing voxel field with room.
                    if (!(s.is(ModBlocks.DUST.get()) || s.isAir() || s.canBeReplaced())) continue;
                    if (id == 0) {
                        if (clearVoxel(level, vx, vy, vz, player, true)) placed++;
                    } else if (putExact(level, vx, vy, vz, id, player)) {
                        placed++;
                    }
                }
            }
        }
        return placed;
    }
}
