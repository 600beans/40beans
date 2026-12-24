package com.powdercraft.entity;

import com.powdercraft.block.DustWorld;
import com.powdercraft.registry.ModEntities;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Cohesive Portal-gel-style falling liquid blob entity.
 * Falls smoothly under Minecraft gravity without hitting 16x16x16 voxel field boundaries,
 * and splats into voxels on impact with solid ground.
 */
public class GelBlobEntity extends Entity {
    private static final EntityDataAccessor<Integer> DATA_VOXEL_ID =
            SynchedEntityData.defineId(GelBlobEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_RADIUS =
            SynchedEntityData.defineId(GelBlobEntity.class, EntityDataSerializers.INT);

    private int ageTicks = 0;
    private double gravAx, gravAy, gravAz;
    private boolean nearGravCached = false;
    private final net.minecraft.core.BlockPos.MutableBlockPos scanPos = new net.minecraft.core.BlockPos.MutableBlockPos();

    public GelBlobEntity(EntityType<? extends GelBlobEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = false;
    }

    public GelBlobEntity(Level level, double x, double y, double z, int voxelId, int voxelRadius) {
        this(ModEntities.GEL_BLOB.get(), level);
        this.setPos(x, y, z);
        this.entityData.set(DATA_VOXEL_ID, voxelId);
        this.entityData.set(DATA_RADIUS, Mth.clamp(voxelRadius, 1, 10));
        // Very tight horizontal spread (10x tighter) so blob streams stay compact.
        double jx = (level.getRandom().nextDouble() - 0.5D) * 0.014D;
        double jz = (level.getRandom().nextDouble() - 0.5D) * 0.014D;
        this.setDeltaMovement(jx, -0.05D, jz);
    }

    public int voxelId() {
        return this.entityData.get(DATA_VOXEL_ID);
    }

    public int voxelRadius() {
        return this.entityData.get(DATA_RADIUS);
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_VOXEL_ID, 0);
        this.entityData.define(DATA_RADIUS, 3);
    }

    @Override
    public void tick() {
        super.tick();
        if (com.powdercraft.SimPause.isPaused()) return;
        ageTicks++;

        Vec3 vel = this.getDeltaMovement();
        // Let players gently push falling/floating blobs out of the way on contact (no AABB/list alloc).
        double px = this.getX(), py = this.getY(), pz = this.getZ();
        for (net.minecraft.world.entity.player.Player p : this.level().players()) {
            double dx = px - p.getX();
            double dy = py - (p.getY() + p.getBbHeight() * 0.5D);
            double dz = pz - p.getZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < 0.85D) {
                double inv = 0.08D / Math.max(0.05D, Math.sqrt(d2));
                vel = vel.add(dx * inv, dy * inv, dz * inv);
            }
        }
        // Re-scan GRAV / GPMP / GRAVITON wells only every 10 ticks (staggered by entity id)
        // on the server only to eliminate heavy getBlockEntity scans.
        if (!this.level().isClientSide && ((ageTicks + this.getId()) % 10 == 0)) {
            updateGravPull();
        }
        boolean nearGrav = nearGravCached;
        boolean isGas = com.powdercraft.block.Voxels.kind(voxelId()) == com.powdercraft.block.Voxels.K.GAS;
        if (nearGrav) {
            // Pull smoothly into the center of GRAV with strong damping so blobs never slingshot past it.
            vel = vel.add(gravAx, gravAy, gravAz).scale(0.75D);
        } else if (isGas) {
            // Gases float upward gently and unblob slightly lower in the sky.
            vel = vel.add(0.0D, 0.015D, 0.0D).scale(0.96D);
        } else {
            // Liquids & powders fall smoothly under gravity.
            vel = vel.add(0.0D, -0.04D, 0.0D).scale(0.985D);
        }
        this.setDeltaMovement(vel);
        this.move(MoverType.SELF, vel);

        if (this.level().isClientSide) return;
        if (!(this.level() instanceof ServerLevel sl)) return;

        // Stop and splat immediately when touching the top of an existing voxel pile
        // (DustBlock has no Minecraft block collision, so otherwise blobs fall through the pile).
        boolean hitPile = false;
        if (!isGas && !nearGrav) {
            int vx = Mth.floor(this.getX() * 16.0D);
            int vy = Mth.floor((this.getY() - 0.05D) * 16.0D);
            int vz = Mth.floor(this.getZ() * 16.0D);
            hitPile = DustWorld.readVoxel(sl, vx, vy, vz) != 0;
        }

        // Gases unblob in the sky after rising briefly; GRAV-pulled blobs splat after orbiting briefly;
        // liquids & powders splat on impact with solid ground OR the top of an existing voxel pile.
        if ((isGas && ageTicks >= 7) || (nearGrav && ageTicks >= 60)
                || hitPile || this.onGround() || this.verticalCollision || ageTicks > 600) {
            splat(sl);
            this.discard();
        }
    }

    private void updateGravPull() {
        double gx = 0.0D, gy = 0.0D, gz = 0.0D;
        boolean found = false;
        int cx = Mth.floor(this.getX()), cy = Mth.floor(this.getY()), cz = Mth.floor(this.getZ());
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    scanPos.set(cx + dx, cy + dy, cz + dz);
                    if (!(this.level().getBlockEntity(scanPos) instanceof com.powdercraft.block.VoxelBlockEntity be)) continue;
                    short[] c = be.c();
                    boolean hasGrav = false;
                    for (int i = 0; i < c.length; i += 16) {
                        int id = c[i];
                        if (id == com.powdercraft.block.Voxels.GRAVITY
                                || id == com.powdercraft.block.Voxels.GPMP
                                || id == com.powdercraft.block.Voxels.GRAVITON) {
                            hasGrav = true;
                            break;
                        }
                    }
                    if (!hasGrav) continue;
                    found = true;
                    double tx = scanPos.getX() + 0.5D - this.getX();
                    double ty = scanPos.getY() + 0.5D - this.getY();
                    double tz = scanPos.getZ() + 0.5D - this.getZ();
                    double dist2 = Math.max(0.25D, tx * tx + ty * ty + tz * tz);
                    double dist = Math.sqrt(dist2);
                    double accel = Math.min(0.10D, 0.22D / dist2);
                    double scale = accel / dist;
                    gx += tx * scale;
                    gy += ty * scale;
                    gz += tz * scale;
                }
            }
        }
        gravAx = gx;
        gravAy = gy;
        gravAz = gz;
        nearGravCached = found;
    }

    private void splat(ServerLevel sl) {
        int id = voxelId();
        if (id <= 0) return;
        int r = voxelRadius();
        int cx = Mth.floor(this.getX() * 16.0D);
        int cy = Mth.floor((this.getY() + 0.05D) * 16.0D);
        int cz = Mth.floor(this.getZ() * 16.0D);

        boolean isGas = com.powdercraft.block.Voxels.kind(id) == com.powdercraft.block.Voxels.K.GAS;
        // Compact top-cap splat matching the falling blob size (or fluffier for gas).
        int rx = isGas ? r + 2 : Math.max(1, r);
        int ry = isGas ? r + 2 : (r <= 2 ? 0 : 1);
        double rx2 = (rx + 0.35D) * (rx + 0.35D);
        double ry2 = (ry + 0.35D) * (ry + 0.35D);

        if (!isGas) {
            // Coarse-to-fine column scan: jump 16 voxels (1 block) at a time through occupied
            // columns, then step back inside the first open block. Unlimited build-height
            // stacking with ~16x fewer getBlockEntity lookups.
            int maxVoxelsUp = (sl.getMaxBuildHeight() << 4) - cy - 1;
            int baseDy = 0;
            while (baseDy < maxVoxelsUp && DustWorld.readVoxel(sl, cx, cy + baseDy, cz) != 0) {
                baseDy += 16;
            }
            if (baseDy > 0) {
                int lo = Math.max(0, baseDy - 16);
                while (lo < Math.min(baseDy, maxVoxelsUp) && DustWorld.readVoxel(sl, cx, cy + lo, cz) != 0) {
                    lo++;
                }
                baseDy = lo;
            }
            cy += baseDy;
        }

        int maxBuildVoxel = (sl.getMaxBuildHeight() << 4) - 1;
        if (cy > maxBuildVoxel) return;

        for (int dy = 0; dy <= ry; dy++) {
            int wy = cy + dy;
            if (wy > maxBuildVoxel) break;
            double ny = (dy * dy) / ry2;
            for (int dx = -rx; dx <= rx; dx++) {
                double nx = (dx * dx) / rx2;
                if (nx + ny > 1.0D) continue;
                for (int dz = -rx; dz <= rx; dz++) {
                    double nz = (dz * dz) / rx2;
                    if (nx + ny + nz <= 1.0D && DustWorld.readVoxel(sl, cx + dx, wy, cz + dz) == 0) {
                        DustWorld.putExact(sl, cx + dx, wy, cz + dz, id);
                    }
                }
            }
        }
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distSqr) {
        return distSqr < 16384.0D;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.entityData.set(DATA_VOXEL_ID, tag.getInt("VoxelId"));
        this.entityData.set(DATA_RADIUS, Math.max(1, tag.getInt("Radius")));
        this.ageTicks = tag.getInt("Age");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("VoxelId", voxelId());
        tag.putInt("Radius", voxelRadius());
        tag.putInt("Age", ageTicks);
    }
}
