package com.powdercraft.entity;

import com.powdercraft.block.DustWorld;
import com.powdercraft.block.Voxels;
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
    private static final EntityDataAccessor<Boolean> DATA_GRAV_FORMING =
            SynchedEntityData.defineId(GelBlobEntity.class, EntityDataSerializers.BOOLEAN);

    private static final int GRAV_FORM_TICKS = 18;
    private static final int GRAV_SPLAT_TICKS = 480;
    private int ageTicks = 0;
    private int gravFormationAge = 0;
    private int gravFormationCount = 1;
    private boolean gravFormationLeader = false;
    private double gravOriginX, gravOriginY, gravOriginZ;
    private double gravStartRadius, gravStartAngle, gravStartYOffset;
    private double gravAx, gravAy, gravAz;
    private boolean nearGravCached = false;
    private int gravPullTicks = 0;

    public GelBlobEntity(EntityType<? extends GelBlobEntity> type, Level level) {
        super(type, level);
        this.blocksBuilding = false;
    }

    public GelBlobEntity(Level level, double x, double y, double z, int voxelId, int voxelRadius) {
        this(ModEntities.GEL_BLOB.get(), level);
        // Keep the visible release just off the exact voxel center without changing the final
        // voxel cell. The spray bounds reserve this offset so one-block brushes stay contained.
        double positionJitter = 0.024D;
        double spawnJitterX = (level.getRandom().nextDouble() - 0.5D) * positionJitter;
        double spawnJitterY = (level.getRandom().nextDouble() - 0.5D) * positionJitter;
        double spawnJitterZ = (level.getRandom().nextDouble() - 0.5D) * positionJitter;
        this.setPos(x + spawnJitterX, y + spawnJitterY, z + spawnJitterZ);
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
    public net.minecraft.network.chat.Component getName() {
        if (this.hasCustomName()) return this.getCustomName();

        int id = voxelId();
        if (id > 0 && id < Voxels.count()) {
            String elementKey = Voxels.name(id);
            net.minecraft.resources.ResourceLocation key = new net.minecraft.resources.ResourceLocation(
                    "powdercraft", elementKey);
            net.minecraft.world.level.block.Block block =
                    net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(key);
            if (block != null && block != net.minecraft.world.level.block.Blocks.AIR) {
                return block.getName();
            }

            String readable = elementKey.replace('_', ' ').trim();
            if (!readable.isEmpty()) {
                String[] words = readable.split("\\s+");
                StringBuilder label = new StringBuilder();
                for (String word : words) {
                    if (label.length() > 0) label.append(' ');
                    label.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
                }
                return net.minecraft.network.chat.Component.literal(label.toString());
            }
        }
        return net.minecraft.network.chat.Component.translatable("entity.powdercraft.gel_blob");
    }

    @Override
    public net.minecraft.network.chat.Component getTypeName() {
        return net.minecraft.network.chat.Component.translatable("entity.powdercraft.gel_blob");
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_VOXEL_ID, 0);
        this.entityData.define(DATA_RADIUS, 3);
        this.entityData.define(DATA_GRAV_FORMING, false);
    }

    /** Starts the short, server-authoritative inward spiral used by atomizer-placed GRAV. */
    public void beginGravFormation(double originX, double originY, double originZ, int count, boolean leader) {
        if (this.level().isClientSide || voxelId() != Voxels.GRAVITY) return;
        this.gravOriginX = originX;
        this.gravOriginY = originY;
        this.gravOriginZ = originZ;
        this.gravFormationCount = Mth.clamp(count, 1, 16);
        this.gravFormationLeader = leader;
        this.gravFormationAge = 0;
        double dx = this.getX() - originX;
        double dz = this.getZ() - originZ;
        this.gravStartRadius = Math.sqrt(dx * dx + dz * dz);
        this.gravStartAngle = Math.atan2(dz, dx);
        this.gravStartYOffset = this.getY() - originY;
        this.setDeltaMovement(Vec3.ZERO);
        this.entityData.set(DATA_GRAV_FORMING, true);
    }

    private boolean isGravForming() {
        return this.entityData.get(DATA_GRAV_FORMING);
    }

    @Override
    public void tick() {
        super.tick();
        if (com.powdercraft.SimPause.isPaused()) {
            // Forming GRAV is an intentional visual phase; pause it in place and let it resume.
            // Ordinary blobs keep the established pause-to-voxel behavior.
            if (!isGravForming() && !this.level().isClientSide && this.level() instanceof ServerLevel sl) {
                splat(sl);
                this.discard();
            }
            return;
        }
        ageTicks++;
        if (isGravForming()) {
            if (!this.level().isClientSide && this.level() instanceof ServerLevel sl) tickGravFormation(sl);
            return;
        }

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
        // Measure GRAV exposure from when the pull starts, not from entity spawn.
        // A blob already older than the old 60-tick threshold should still get time to orbit.
        gravPullTicks = nearGrav ? Math.min(GRAV_SPLAT_TICKS, gravPullTicks + 1) : 0;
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
        if ((isGas && ageTicks >= 7) || (nearGrav && gravPullTicks >= GRAV_SPLAT_TICKS)
                || hitPile || this.onGround() || this.verticalCollision || ageTicks > 600) {
            splat(sl);
            this.discard();
        }
    }

    private void tickGravFormation(ServerLevel sl) {
        int tick = ++this.gravFormationAge;
        double progress = Math.min(1.0D, tick / (double) GRAV_FORM_TICKS);
        double eased = progress * progress * (3.0D - 2.0D * progress);
        double angle = this.gravStartAngle + progress * Math.PI * 1.5D;
        double radius = this.gravStartRadius * (1.0D - eased);
        double bob = Math.sin(progress * Math.PI * 4.0D + this.gravStartAngle)
                * 0.025D * (1.0D - progress);
        this.setPos(this.gravOriginX + Math.cos(angle) * radius,
                this.gravOriginY + this.gravStartYOffset * (1.0D - eased) + bob,
                this.gravOriginZ + Math.sin(angle) * radius);
        this.setDeltaMovement(Vec3.ZERO);
        if (tick < GRAV_FORM_TICKS) return;

        this.setPos(this.gravOriginX, this.gravOriginY, this.gravOriginZ);
        if (this.gravFormationLeader) materializeGravOrb(sl);
        this.discard();
    }

    /** Writes one bounded, rounded voxel sphere after all GRAV sub-blobs converge. */
    private void materializeGravOrb(ServerLevel sl) {
        int cx = Mth.floor(this.gravOriginX * 16.0D);
        int cy = Mth.floor(this.gravOriginY * 16.0D);
        int cz = Mth.floor(this.gravOriginZ * 16.0D);
        double radius = Math.min(2.9D, 0.90D + 0.47D * Math.sqrt(this.gravFormationCount));
        double radiusSq = radius * radius;
        int bound = (int) Math.ceil(radius);
        int minBuildVoxel = sl.getMinBuildHeight() << 4;
        int maxBuildVoxel = (sl.getMaxBuildHeight() << 4) - 1;
        for (int dy = -bound; dy <= bound; dy++) {
            int wy = cy + dy;
            if (wy < minBuildVoxel || wy > maxBuildVoxel) continue;
            for (int dx = -bound; dx <= bound; dx++) {
                for (int dz = -bound; dz <= bound; dz++) {
                    if ((double) (dx * dx + dy * dy + dz * dz) > radiusSq) continue;
                    int wx = cx + dx;
                    int wz = cz + dz;
                    if (DustWorld.readVoxel(sl, wx, wy, wz) == 0) {
                        DustWorld.putExact(sl, wx, wy, wz, Voxels.GRAVITY);
                    }
                }
            }
        }
    }

    private void updateGravPull() {
        java.util.Set<net.minecraft.core.BlockPos> wells = com.powdercraft.block.GravWells.all();
        if (wells.isEmpty()) {
            nearGravCached = false;
            gravAx = gravAy = gravAz = 0.0D;
            return;
        }
        double gx = 0.0D, gy = 0.0D, gz = 0.0D;
        boolean found = false;
        double ex = this.getX(), ey = this.getY(), ez = this.getZ();
        for (net.minecraft.core.BlockPos bp : wells) {
            double tx = bp.getX() + 0.5D - ex;
            double ty = bp.getY() + 0.5D - ey;
            double tz = bp.getZ() + 0.5D - ez;
            double rawD2 = tx * tx + ty * ty + tz * tz;
            if (rawD2 > 576.0D) continue; // 24-block pull radius
            if (!(this.level().getBlockEntity(bp) instanceof com.powdercraft.block.VoxelBlockEntity)) {
                com.powdercraft.block.GravWells.remove(bp);
                continue;
            }
            found = true;
            double dist2 = Math.max(0.25D, rawD2);
            double dist = Math.sqrt(dist2);
            double accel = Math.min(0.18D, 0.65D / dist2);
            double scale = accel / dist;
            gx += tx * scale;
            gy += ty * scale;
            gz += tz * scale;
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
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean displayFireAnimation() {
        return false;
    }

    @Override
    public boolean ignoreExplosion() {
        return true;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.entityData.set(DATA_VOXEL_ID, tag.getInt("VoxelId"));
        this.entityData.set(DATA_RADIUS, Math.max(1, tag.getInt("Radius")));
        this.ageTicks = tag.getInt("Age");
        this.entityData.set(DATA_GRAV_FORMING, tag.getBoolean("GravForming"));
        this.gravFormationAge = tag.getInt("GravFormationAge");
        this.gravFormationCount = Mth.clamp(tag.getInt("GravFormationCount"), 1, 16);
        this.gravFormationLeader = tag.getBoolean("GravFormationLeader");
        this.gravOriginX = tag.getDouble("GravOriginX");
        this.gravOriginY = tag.getDouble("GravOriginY");
        this.gravOriginZ = tag.getDouble("GravOriginZ");
        this.gravStartRadius = tag.getDouble("GravStartRadius");
        this.gravStartAngle = tag.getDouble("GravStartAngle");
        this.gravStartYOffset = tag.getDouble("GravStartYOffset");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("VoxelId", voxelId());
        tag.putInt("Radius", voxelRadius());
        tag.putInt("Age", ageTicks);
        tag.putBoolean("GravForming", isGravForming());
        tag.putInt("GravFormationAge", this.gravFormationAge);
        tag.putInt("GravFormationCount", this.gravFormationCount);
        tag.putBoolean("GravFormationLeader", this.gravFormationLeader);
        tag.putDouble("GravOriginX", this.gravOriginX);
        tag.putDouble("GravOriginY", this.gravOriginY);
        tag.putDouble("GravOriginZ", this.gravOriginZ);
        tag.putDouble("GravStartRadius", this.gravStartRadius);
        tag.putDouble("GravStartAngle", this.gravStartAngle);
        tag.putDouble("GravStartYOffset", this.gravStartYOffset);
    }
}
