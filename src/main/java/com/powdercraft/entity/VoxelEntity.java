package com.powdercraft.entity;

import com.powdercraft.block.DustBlock;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.RedstoneWire;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * A single voxel carried as a non-colliding, non-gravity entity so it can share a block position
 * with a carpet (one block per position is a hard Minecraft rule). The entity is always positioned
 * at the exact centre of a world voxel cell on the regular 1/16-block grid, so it lines up with and
 * renders like powder voxels in neighbouring {@code DustBlock} fields.
 *
 * <p>Redstone entities take part in the shared {@link RedstoneWire} network: they are powered by the
 * same sources as powder redstone, propagate power to and from powder fields, and mirror their state
 * (0/15) through synched entity data for rendering. If the supporting carpet is removed the voxel is
 * written back into the regular voxel field instead of vanishing.</p>
 */
public class VoxelEntity extends Entity {
    private static final EntityDataAccessor<Integer> DATA_VOXEL_ID =
            SynchedEntityData.defineId(VoxelEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_POWER =
            SynchedEntityData.defineId(VoxelEntity.class, EntityDataSerializers.INT);

    /** Half-width (in blocks) of the search box used to locate an entity at an exact voxel cell. */
    private static final double CELL_QUERY = 0.13D;

    public VoxelEntity(EntityType<? extends VoxelEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    public VoxelEntity(Level level, int vx, int vy, int vz, int voxelId) {
        this(ModEntities.VOXEL.get(), level);
        // Place the entity at the exact centre of the world voxel cell (vx, vy, vz).
        setPos((vx + 0.5D) / 16.0D, (vy + 0.5D) / 16.0D, (vz + 0.5D) / 16.0D);
        this.entityData.set(DATA_VOXEL_ID, voxelId);
    }

    public int voxelId() {
        return this.entityData.get(DATA_VOXEL_ID);
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_VOXEL_ID, 0);
        this.entityData.define(DATA_POWER, 0);
    }

    /** Redstone signal this voxel is carrying (0 or 15), synced for rendering. */
    public int power() {
        return this.entityData.get(DATA_POWER);
    }

    public void setPower(int power) {
        this.entityData.set(DATA_POWER, Mth.clamp(power, 0, 15));
    }

    /** World voxel coordinate of this entity's cell along X (cell centres sit at +0.5/16). */
    public int cellX() { return Mth.floor(this.getX() * 16.0D); }
    public int cellY() { return Mth.floor(this.getY() * 16.0D); }
    public int cellZ() { return Mth.floor(this.getZ() * 16.0D); }

    /** Finds the voxel entity occupying exactly this world voxel cell, or null. */
    public static VoxelEntity findAtCell(Level level, int vx, int vy, int vz) {
        return findAtCell(level, vx, vy, vz, 0.0D, 0.0D, 0.0D);
    }

    private static VoxelEntity findAtCell(Level level, int vx, int vy, int vz,
                                          double padX, double padY, double padZ) {
        double x0 = vx / 16.0D, y0 = vy / 16.0D, z0 = vz / 16.0D;
        double x1 = (vx + 1) / 16.0D, y1 = (vy + 1) / 16.0D, z1 = (vz + 1) / 16.0D;
        double pad = Math.max(CELL_QUERY, Math.max(padX, Math.max(padY, padZ)));
        List<VoxelEntity> found = level.getEntitiesOfClass(VoxelEntity.class,
                new AABB(x0 - pad, y0 - pad, z0 - pad, x1 + pad, y1 + pad, z1 + pad));
        for (VoxelEntity v : found) {
            if (v.isRemoved() || v.voxelId() == 0) continue;
            if (v.cellX() == vx && v.cellY() == vy && v.cellZ() == vz) return v;
        }
        return null;
    }

    /** Voxel id occupying this world voxel cell as an entity, or 0 when none. */
    public static int voxelIdAtCell(Level level, int vx, int vy, int vz) {
        VoxelEntity v = findAtCell(level, vx, vy, vz);
        return v == null ? 0 : v.voxelId();
    }

    /** Removes any voxel entity in the exact cell (used by eraser/undo paths). */
    public static boolean removeAtCell(ServerLevel level, int vx, int vy, int vz) {
        VoxelEntity v = findAtCell(level, vx, vy, vz);
        if (v == null) return false;
        v.discard();
        return true;
    }

    /**
     * A voxel entity is only valid while it shares a carpet block or sits in a voxel field that is
     * covered by a carpet. Otherwise it is converted back into an ordinary voxel.
     */
    private static boolean isSupported(ServerLevel level, BlockPos bp) {
        BlockState here = level.getBlockState(bp);
        if (here.getBlock() instanceof CarpetBlock) return true;
        return here.getBlock() instanceof DustBlock
                && level.getBlockState(bp.above()).getBlock() instanceof CarpetBlock;
    }

    private void convertBack(ServerLevel level, int vx, int vy, int vz) {
        // putExact writes into the existing DustBlock field, creates a new field in air, or uses
        // the overlay when the cell is now occupied by another solid block.
        DustWorld.putExact(level, vx, vy, vz, voxelId());
        BlockPos bp = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (level.getBlockEntity(bp) instanceof VoxelBlockEntity be) {
            be.wake();
            RedstoneWire.invalidate();
            BlockState st = level.getBlockState(bp);
            if (st.getBlock() instanceof DustBlock) {
                level.scheduleTick(bp, st.getBlock(), 1);
            }
        }
        discard();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide) return;
        if (!(this.level() instanceof ServerLevel sl)) return;
        BlockPos bp = blockPosition();
        if (!sl.hasChunkAt(bp)) return;
        if (!isSupported(sl, bp)) {
            convertBack(sl, cellX(), cellY(), cellZ());
            return;
        }
        if (voxelId() != com.powdercraft.block.Voxels.REDSTONE) {
            if (power() != 0) setPower(0);
            return;
        }
        // The shared wire owns signal propagation; the entity mirrors its block's wire state and
        // wakes adjacent powder fields whenever its own state flips, so power crosses freely
        // between carpet entities and powder redstone.
        int p = RedstoneWire.signalAt(sl, bp);
        if (p != power()) {
            setPower(p);
            RedstoneWire.invalidate();
            BlockState st = sl.getBlockState(bp);
            if (st.getBlock() instanceof DustBlock) {
                // Recompute the field's block signal (what lamps/pistons read) for the new state.
                sl.scheduleTick(bp, st.getBlock(), 1);
            }
            sl.updateNeighborsAt(bp, st.getBlock());
            // Also wake adjacent dust fields directly (the carpet block at this pos may not relay).
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                BlockPos np = bp.relative(d);
                BlockState ns = sl.getBlockState(np);
                if (ns.getBlock() instanceof DustBlock) {
                    if (sl.getBlockEntity(np) instanceof VoxelBlockEntity be) be.wake();
                    sl.scheduleTick(np, ns.getBlock(), 1);
                }
            }
        }
    }

    @Override
    public void remove(RemovalReason reason) {
        if (!this.level().isClientSide) {
            boolean wire = voxelId() == com.powdercraft.block.Voxels.REDSTONE;
            if (wire) RedstoneWire.invalidate();
            BlockPos bp = blockPosition();
            if (this.level().hasChunkAt(bp)) {
                BlockState st = this.level().getBlockState(bp);
                if (wire) {
                    this.level().updateNeighborsAt(bp, st.getBlock());
                    if (this.level() instanceof ServerLevel sl) {
                        if (st.getBlock() instanceof DustBlock) {
                            sl.scheduleTick(bp, st.getBlock(), 1);
                        }
                        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                            BlockPos np = bp.relative(d);
                            BlockState ns = sl.getBlockState(np);
                            if (ns.getBlock() instanceof DustBlock) {
                                if (sl.getBlockEntity(np) instanceof VoxelBlockEntity be) be.wake();
                                sl.scheduleTick(np, ns.getBlock(), 1);
                            }
                        }
                    }
                }
            }
        }
        super.remove(reason);
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean isAttackable() {
        return true;
    }

    /** Left-click breaks the voxel: a player hit discards it; nothing else can harm it. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (source.getEntity() instanceof Player) {
            if (!this.level().isClientSide) discard();
            return true;
        }
        return false;
    }

    @Override
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean ignoreExplosion() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isPushedByFluid() {
        return false;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distSqr) {
        return distSqr < 16384.0D;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.entityData.set(DATA_VOXEL_ID, tag.getInt("VoxelId"));
        this.entityData.set(DATA_POWER, tag.getInt("Power"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("VoxelId", voxelId());
        tag.putInt("Power", power());
    }
}
