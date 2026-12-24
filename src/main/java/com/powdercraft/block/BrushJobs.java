package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Persistent-ish server-side brush jobs. A large atomizer stroke is split into per-dust-block jobs
 * so every touched 16³ field can be filled over several ticks instead of being truncated to a single
 * axis-ordered pass.
 */
public final class BrushJobs {
    private static final Map<UUID, PendingBrush> PENDING = new HashMap<>();

    private BrushJobs() {}

    public record Result(int placed, boolean complete) {}

    private static final class PendingBrush {
        final int id;
        final double fx;
        final double fy;
        final double fz;
        final int radius;
        final double reach2;
        final int shellLimit;
        final int budget;
        final boolean erase;
        int shell;
        int placed;

        PendingBrush(int id, double fx, double fy, double fz, int radius, double reach2,
                     int shellLimit, int budget) {
            this.id = id;
            this.fx = fx;
            this.fy = fy;
            this.fz = fz;
            this.radius = radius;
            this.reach2 = reach2;
            this.shellLimit = shellLimit;
            this.budget = budget;
            this.erase = id == 0;
        }

        boolean done() {
            return placed >= budget || shell > shellLimit;
        }
    }

    public static Result apply(ServerLevel level, BlockPos pos, Vec3 loc, int radius, int id,
                               float density, RandomSource r, int max,
                               net.minecraft.server.level.ServerPlayer player) {
        double fx = loc.x * 16.0D;
        double fy = loc.y * 16.0D;
        double fz = loc.z * 16.0D;
        // For liquids painted in open air, spawn a cohesive Portal-gel-style falling blob
        // entity instead of voxels that pancake across 16x16x16 field boundaries.
        if (id > 0 && radius >= 2 && Voxels.kind(id) == Voxels.K.LIQUID
                && level.isEmptyBlock(pos) && level.isEmptyBlock(pos.below())) {
            com.powdercraft.entity.GelBlobEntity blob = new com.powdercraft.entity.GelBlobEntity(
                    level, loc.x, loc.y, loc.z, id, Math.min(radius, 8));
            level.addFreshEntity(blob);
            return new Result(1, true);
        }

        double reach = Math.max(0.5D, radius + 0.5D);
        int shellLimit = (int) Math.ceil(reach) + 1;
        int budget = DustWorld.brushBudget(radius, max);

        UUID key = key(level, pos, id, fx, fy, fz, radius, budget);
        PendingBrush job = PENDING.get(key);
        if (job == null || job.id != id || job.budget != budget
                || Math.abs(job.fx - fx) > 1.0E-4D || Math.abs(job.fy - fy) > 1.0E-4D
                || Math.abs(job.fz - fz) > 1.0E-4D || job.radius != radius) {
            job = new PendingBrush(id, fx, fy, fz, radius, reach * reach, shellLimit, budget);
            PENDING.put(key, job);
        }

        int placed = paint(level, pos, job, density, r, player);
        if (job.done()) PENDING.remove(key);
        return new Result(placed, job.done());
    }

    public static int tick(ServerLevel level, BlockPos pos, RandomSource r) {
        int placed = 0;
        Iterator<Map.Entry<UUID, PendingBrush>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PendingBrush> e = it.next();
            PendingBrush job = e.getValue();
            if (!belongs(e.getKey(), level, pos)) continue;
            placed += paint(level, pos, job, 1.0F, r, null);
            if (job.done()) it.remove();
        }
        return placed;
    }

    private static int paint(ServerLevel level, BlockPos pos, PendingBrush job, float density,
                             RandomSource r, net.minecraft.server.level.ServerPlayer player) {
        int bx = pos.getX() << 4;
        int by = pos.getY() << 4;
        int bz = pos.getZ() << 4;
        int cx = (int) Math.floor(job.fx);
        int cy = (int) Math.floor(job.fy);
        int cz = (int) Math.floor(job.fz);

        // Hollow out the dead center of large spawned globs (keep a 2-voxel thick
        // outer shell) to save TPS and FPS while keeping them looking solid 3D.
        double innerR2 = 0.0D;
        if (!job.erase && job.radius >= 3) {
            double innerR = Math.sqrt(job.reach2) - 2.0D;
            if (innerR > 0.0D) innerR2 = innerR * innerR;
        }

        int placed = 0;
        while (job.shell <= job.shellLimit && job.placed < job.budget) {
            int shell = job.shell;
            int minX = Math.max(bx, cx - shell), maxX = Math.min(bx + 15, cx + shell);
            int minY = Math.max(by, cy - shell), maxY = Math.min(by + 15, cy + shell);
            int minZ = Math.max(bz, cz - shell), maxZ = Math.min(bz + 15, cz + shell);

            for (int vx = minX; vx <= maxX; vx++) {
                double dx = vx + 0.5D - job.fx;
                for (int vy = minY; vy <= maxY; vy++) {
                    double dy = vy + 0.5D - job.fy;
                    for (int vz = minZ; vz <= maxZ; vz++) {
                        if (Math.max(Math.abs(vx - cx), Math.max(Math.abs(vy - cy), Math.abs(vz - cz))) != shell) {
                            continue;
                        }
                        if (job.placed >= job.budget) return placed;
                        double dz = vz + 0.5D - job.fz;
                        double dist2 = dx * dx + dy * dy + dz * dz;
                        if (dist2 > job.reach2 || (innerR2 > 0.0D && dist2 < innerR2)) continue;
                        if (!job.erase && density < 1.0F && r.nextFloat() > density) continue;
                        boolean wrote = job.erase
                                ? DustWorld.clearVoxel(level, vx, vy, vz, player)
                                : DustWorld.putExact(level, vx, vy, vz, job.id, player);
                        if (wrote) {
                            placed++;
                            job.placed++;
                        }
                    }
                }
            }
            job.shell++;
        }
        return placed;
    }

    private static UUID key(ServerLevel level, BlockPos pos, int id, double fx, double fy, double fz,
                            int radius, int budget) {
        long l1 = ((long) pos.getX() * 341873128712L) ^ ((long) pos.getY() * 132897987541L)
                ^ ((long) pos.getZ() * 42317861L) ^ ((long) id * 0x9E3779B97F4A7C15L);
        long l2 = Double.doubleToLongBits(fx) * 31L ^ Double.doubleToLongBits(fy)
                ^ (Double.doubleToLongBits(fz) << 1) ^ ((long) radius << 32) ^ budget;
        l2 ^= ((long) level.dimension().location().hashCode()) << 16;
        return new UUID(l1, l2);
    }

    private static boolean belongs(UUID key, ServerLevel level, BlockPos pos) {
        // key encodes dim/pos; cheap filter by recomputing the pos hash prefix is not stored, so just
        // tick jobs by attempting paint only when their bounding box intersects this block. We encode
        // pos into key for uniqueness; belongs is checked by scanning pending entries in tick().
        // For correctness we store key->job and tick() checks block intersection via shell window;
        // this helper remains a no-op gate.
        return true;
    }

    public static void clear() {
        PENDING.clear();
    }
}
