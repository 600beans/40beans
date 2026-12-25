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
    private static final double GRAV_PULL_RADIUS = 40.0D;
    private static final double GRAV_CORE_RADIUS = 0.35D;
    private static final double DISK_GM = 5.0D;
    private static final double DISK_GRAV_ACCEL_BLEND = 0.05D;
    private static final double DISK_INITIAL_RADIUS_SCALE = 0.90D;
    private static final double DISK_MAX_RADIAL_SPEED = 0.48D;
    private static final double DISK_MAX_TANGENTIAL_SPEED = 0.38D;
    private static final double DISK_MAX_TOTAL_SPEED = 0.45D;
    private int ageTicks = 0;
    private int gravFormationAge = 0;
    private int gravFormationCount = 1;
    private boolean gravFormationLeader = false;
    private double gravOriginX, gravOriginY, gravOriginZ;
    private double gravStartRadius, gravStartAngle, gravStartYOffset;
    private double[] gravFormationX, gravFormationY, gravFormationZ;
    private double gravAx, gravAy, gravAz;
    private double gravCenterX, gravCenterY, gravCenterZ;
    private boolean nearGravCached = false;
    private boolean gravPullScanned = false;
    private int gravPullTicks = 0;
    private double gravOrbitStartRadius = -1.0D;
    private double gravOrbitMaxRadius = -1.0D;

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
    public void beginGravFormation(double originX, double originY, double originZ, int count, int brushLevel, boolean leader) {
        if (this.level().isClientSide || voxelId() != Voxels.GRAVITY) return;
        this.gravOriginX = originX;
        this.gravOriginY = originY;
        this.gravOriginZ = originZ;
        this.gravFormationCount = Math.max(1, brushLevel);
        this.gravFormationLeader = leader;
        this.gravFormationAge = 0;
        double dx = this.getX() - originX;
        double dz = this.getZ() - originZ;
        this.gravStartRadius = Math.sqrt(dx * dx + dz * dz);
        this.gravStartAngle = Math.atan2(dz, dx);
        this.gravStartYOffset = this.getY() - originY;
        // Precompute the exact existing eased spiral once per formation instead of evaluating
        // trigonometry for every sub-blob on every tick.
        this.gravFormationX = new double[GRAV_FORM_TICKS];
        this.gravFormationY = new double[GRAV_FORM_TICKS];
        this.gravFormationZ = new double[GRAV_FORM_TICKS];
        for (int i = 1; i <= GRAV_FORM_TICKS; i++) {
            double progress = i / (double) GRAV_FORM_TICKS;
            double eased = progress * progress * (3.0D - 2.0D * progress);
            double angle = this.gravStartAngle + progress * Math.PI * 1.5D;
            double radius = this.gravStartRadius * (1.0D - eased);
            double bob = Math.sin(progress * Math.PI * 4.0D + this.gravStartAngle)
                    * 0.025D * (1.0D - progress);
            this.gravFormationX[i - 1] = originX + Math.cos(angle) * radius;
            this.gravFormationY[i - 1] = originY + this.gravStartYOffset * (1.0D - eased) + bob;
            this.gravFormationZ[i - 1] = originZ + Math.sin(angle) * radius;
        }
        this.setDeltaMovement(Vec3.ZERO);
        this.entityData.set(DATA_GRAV_FORMING, true);
    }

    public boolean isGravForming() {
        return this.entityData.get(DATA_GRAV_FORMING);
    }

    @Override
    public void tick() {
        super.tick();
        if (com.powdercraft.SimPause.isPaused()) {
            // Freeze every blob in place. Turning entities into voxels here made GRAV sub-blobs
            // lose their formation state, so they could not resume after unpausing.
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
        if (!this.level().isClientSide
                && (!gravPullScanned || (ageTicks + this.getId()) % 10 == 0)) {
            updateGravPull();
            gravPullScanned = true;
        }
        boolean nearGrav = nearGravCached;
        // Measure GRAV exposure from when the pull starts, not from entity spawn.
        // A blob should get a full GRAV exposure window even if it was spawned earlier.
        gravPullTicks = nearGrav ? Math.min(GRAV_SPLAT_TICKS, gravPullTicks + 1) : 0;
        if (nearGrav && gravOrbitStartRadius > 0.0D) {
            double progress = Mth.clamp(gravPullTicks / (double) GRAV_SPLAT_TICKS, 0.0D, 1.0D);
            double endRadius = Math.min(GRAV_CORE_RADIUS, gravOrbitStartRadius);
            gravOrbitMaxRadius = gravOrbitStartRadius + (endRadius - gravOrbitStartRadius) * progress;
        }
        boolean isGas = com.powdercraft.block.Voxels.kind(voxelId()) == com.powdercraft.block.Voxels.K.GAS;
        if (nearGrav) {
            vel = steerInAccretionDisk(vel, px, py, pz);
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

        // Capture on the swept path as well as at the endpoint, so a fast blob cannot cross
        // the softened core between ticks and emerge on the far side.
        if (nearGrav && crossesGravCore(px, py, pz, this.getX(), this.getY(), this.getZ())) {
            this.setPos(gravCenterX, gravCenterY, gravCenterZ);
            this.setDeltaMovement(Vec3.ZERO);
            splat(sl);
            this.discard();
            return;
        }
        if (nearGrav) constrainGravOrbitRadius();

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
        if ((isGas && !nearGrav && ageTicks >= 7) || (nearGrav && gravPullTicks >= GRAV_SPLAT_TICKS)
                || hitPile || this.onGround() || this.verticalCollision || (!nearGrav && ageTicks > 600)) {
            splat(sl);
            this.discard();
        }
    }

    private Vec3 steerInAccretionDisk(Vec3 velocity, double x, double y, double z) {
        double rx = x - gravCenterX;
        double rz = z - gravCenterZ;
        double radius = Math.sqrt(rx * rx + rz * rz);
        double ux, uz;
        if (radius > 1.0E-6D) {
            ux = rx / radius;
            uz = rz / radius;
        } else {
            // Stable per-entity direction at the axis; avoid random angle flips near the core.
            double angle = (this.getId() * 2.399963229728653D) % (Math.PI * 2.0D);
            ux = Math.cos(angle);
            uz = Math.sin(angle);
        }

        double tangentX = -uz;
        double tangentZ = ux;
        double softenedRadius = Math.max(GRAV_CORE_RADIUS, radius);
        double vPhi = Math.min(DISK_MAX_TANGENTIAL_SPEED, Math.sqrt(DISK_GM / softenedRadius));
        double radialVelocity = velocity.x * ux + velocity.z * uz;
        double tangentVelocity = velocity.x * tangentX + velocity.z * tangentZ;
        // Fade the outward component near the core so the orbit cannot alternate across it
        // from one tick to the next (the visible sub-blob jitter/shake).
        double radialDamping = Mth.clamp(radius / 3.0D, 0.04D, 0.82D);
        radialVelocity *= radialDamping;

        // Reach the core on the 480-tick release schedule instead of settling into a permanent ring.
        double remainingPullTicks = Math.max(1.0D, GRAV_SPLAT_TICKS - gravPullTicks);
        double distanceToCore = Math.max(0.0D, radius - GRAV_CORE_RADIUS);
        double targetInwardSpeed = Math.min(0.55D, distanceToCore / Math.max(48.0D, remainingPullTicks * 0.25D));
        double tangentSpeedBudget = Math.sqrt(2.0D * softenedRadius * targetInwardSpeed);
        double targetTangentialSpeed = Math.min(vPhi, tangentSpeedBudget);

        // Keep tangential movement inside the slow radial shrink budget instead of allowing it to widen the orbit.
        double tangentSteer = 0.07D;
        tangentVelocity += (targetTangentialSpeed - tangentVelocity) * tangentSteer;
        double tangentExpansion = Math.sqrt(radius * radius + tangentVelocity * tangentVelocity) - radius;
        double outsideLimit = Math.max(0.0D, radius - gravOrbitMaxRadius);
        double boundaryCorrection = Math.min(0.18D, outsideLimit * 0.45D);
        double targetRadialVelocity = -Math.min(DISK_MAX_RADIAL_SPEED,
                targetInwardSpeed + tangentExpansion + boundaryCorrection);
        boolean nearOrbitLimit = gravOrbitMaxRadius > 0.0D && radius >= gravOrbitMaxRadius * 0.97D;
        double radialSteer = nearOrbitLimit ? 0.38D : 0.28D;
        radialVelocity += (targetRadialVelocity - radialVelocity) * radialSteer;

        double vx = ux * radialVelocity + tangentX * tangentVelocity + gravAx * DISK_GRAV_ACCEL_BLEND;
        double vz = uz * radialVelocity + tangentZ * tangentVelocity + gravAz * DISK_GRAV_ACCEL_BLEND;

        double dy = y - gravCenterY;
        double omegaSq = Math.min(0.12D, DISK_GM / (softenedRadius * softenedRadius * softenedRadius));
        double verticalAcceleration = Mth.clamp(-omegaSq * dy, -0.035D, 0.035D) + gravAy * DISK_GRAV_ACCEL_BLEND;
        double vy = velocity.y * 0.88D + verticalAcceleration * 0.12D;

        double speedSq = vx * vx + vy * vy + vz * vz;
        double maxSpeedSq = DISK_MAX_TOTAL_SPEED * DISK_MAX_TOTAL_SPEED;
        if (speedSq > maxSpeedSq) {
            double scale = DISK_MAX_TOTAL_SPEED / Math.sqrt(speedSq);
            vx *= scale;
            vy *= scale;
            vz *= scale;
        }
        return new Vec3(vx, vy, vz);
    }

    private void constrainGravOrbitRadius() {
        if (gravOrbitMaxRadius <= 0.0D) return;
        double rx = this.getX() - gravCenterX;
        double rz = this.getZ() - gravCenterZ;
        double radius = Math.sqrt(rx * rx + rz * rz);
        if (radius <= gravOrbitMaxRadius || radius < 1.0E-6D) return;

        double ux = rx / radius;
        double uz = rz / radius;
        this.setPos(gravCenterX + ux * gravOrbitMaxRadius, this.getY(), gravCenterZ + uz * gravOrbitMaxRadius);
        Vec3 velocity = this.getDeltaMovement();
        double radialVelocity = velocity.x * ux + velocity.z * uz;
        if (radialVelocity > 0.0D) {
            this.setDeltaMovement(velocity.subtract(ux * radialVelocity, 0.0D, uz * radialVelocity));
        }
    }

    private boolean crossesGravCore(double x0, double y0, double z0, double x1, double y1, double z1) {
        double sx = x1 - x0, sy = y1 - y0, sz = z1 - z0;
        double lengthSq = sx * sx + sy * sy + sz * sz;
        double t = 0.0D;
        if (lengthSq > 1.0E-12D) {
            t = Mth.clamp(((gravCenterX - x0) * sx + (gravCenterY - y0) * sy
                    + (gravCenterZ - z0) * sz) / lengthSq, 0.0D, 1.0D);
        }
        double dx = x0 + sx * t - gravCenterX;
        double dy = y0 + sy * t - gravCenterY;
        double dz = z0 + sz * t - gravCenterZ;
        return dx * dx + dy * dy + dz * dz <= GRAV_CORE_RADIUS * GRAV_CORE_RADIUS;
    }

    private void tickGravFormation(ServerLevel sl) {
        int tick = ++this.gravFormationAge;
        int waypoint = Math.min(GRAV_FORM_TICKS, tick) - 1;
        this.setPos(this.gravFormationX[waypoint], this.gravFormationY[waypoint], this.gravFormationZ[waypoint]);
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
        // Increase radius by one voxel for every two atomizer levels, without a size cap.
        double radius = 1.5D + Math.floor((Math.max(1, this.gravFormationCount) - 1) / 2.0D);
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
        double pullStrength = switch (this.gravFormationCount) {
            case 0 -> 0.45D;
            case 1 -> 0.70D;
            case 2 -> 1.00D;
            default -> 1.35D;
        };
        com.powdercraft.block.GravWells.addWell(new net.minecraft.core.BlockPos(cx, cy, cz), pullStrength);
    }

    private void updateGravPull() {
        java.util.Set<net.minecraft.core.BlockPos> wells = com.powdercraft.block.GravWells.all();
        if (wells.isEmpty()) {
            nearGravCached = false;
            gravOrbitStartRadius = -1.0D;
            gravOrbitMaxRadius = -1.0D;
            gravAx = gravAy = gravAz = 0.0D;
            return;
        }
        double gx = 0.0D, gy = 0.0D, gz = 0.0D;
        boolean found = false;
        double nearestD2 = Double.POSITIVE_INFINITY;
        double nearestX = 0.0D, nearestY = 0.0D, nearestZ = 0.0D;
        double ex = this.getX(), ey = this.getY(), ez = this.getZ();
        for (net.minecraft.core.BlockPos bp : wells) {
            double tx = bp.getX() + 0.5D - ex;
            double ty = bp.getY() + 0.5D - ey;
            double tz = bp.getZ() + 0.5D - ez;
            double rawD2 = tx * tx + ty * ty + tz * tz;
            if (rawD2 > GRAV_PULL_RADIUS * GRAV_PULL_RADIUS) continue;
            if (!(this.level().getBlockEntity(bp) instanceof com.powdercraft.block.VoxelBlockEntity)) {
                com.powdercraft.block.GravWells.remove(bp);
                continue;
            }
            found = true;
            if (rawD2 < nearestD2) {
                nearestD2 = rawD2;
                nearestX = bp.getX() + 0.5D;
                nearestY = bp.getY() + 0.5D;
                nearestZ = bp.getZ() + 0.5D;
            }
            double dist2 = Math.max(0.25D, rawD2);
            double dist = Math.sqrt(dist2);
            double accel = Math.min(0.18D, (0.65D * com.powdercraft.block.GravWells.strength(bp)) / dist2);
            double scale = accel / dist;
            gx += tx * scale;
            gy += ty * scale;
            gz += tz * scale;
        }
        double accelerationSq = gx * gx + gy * gy + gz * gz;
        if (accelerationSq > 0.18D * 0.18D) {
            double scale = 0.18D / Math.sqrt(accelerationSq);
            gx *= scale;
            gy *= scale;
            gz *= scale;
        }
        gravAx = gx;
        gravAy = gy;
        gravAz = gz;
        if (found) {
            boolean newCenter = !nearGravCached
                    || Math.abs(nearestX - gravCenterX) > 1.0E-6D
                    || Math.abs(nearestY - gravCenterY) > 1.0E-6D
                    || Math.abs(nearestZ - gravCenterZ) > 1.0E-6D;
            gravCenterX = nearestX;
            gravCenterY = nearestY;
            gravCenterZ = nearestZ;
            if (newCenter) {
                double dx = ex - nearestX;
                double dz = ez - nearestZ;
                double entryRadius = Math.sqrt(dx * dx + dz * dz);
                gravOrbitStartRadius = Math.max(0.01D, entryRadius * DISK_INITIAL_RADIUS_SCALE);
                gravOrbitMaxRadius = gravOrbitStartRadius;
            }
        } else {
            gravOrbitStartRadius = -1.0D;
            gravOrbitMaxRadius = -1.0D;
        }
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
        this.gravFormationCount = Math.max(1, tag.getInt("GravFormationCount"));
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
