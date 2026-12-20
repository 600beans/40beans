package com.powdercraft.entity;

import com.powdercraft.block.DustWorld;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import com.powdercraft.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;

public class VoxelShotEntity extends ThrowableItemProjectile {
    private static final EntityDataAccessor<Integer> DATA_VOXEL_ID =
            SynchedEntityData.defineId(VoxelShotEntity.class, EntityDataSerializers.INT);
    private String blockId = "";

    public VoxelShotEntity(EntityType<? extends VoxelShotEntity> type, Level level) {
        super(type, level);
    }

    public VoxelShotEntity(Level level, LivingEntity owner, int voxelId, String blockId) {
        super(ModEntities.VOXEL_SHOT.get(), owner, level);
        this.blockId = blockId == null ? "" : blockId;
        this.entityData.set(DATA_VOXEL_ID, voxelId);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_VOXEL_ID, 0);
    }

    public int voxelId() { return this.entityData.get(DATA_VOXEL_ID); }

    @Override
    protected Item getDefaultItem() {
        Block b = block();
        return b == null ? Items.STONE : b.asItem();
    }

    @Nullable
    private Block block() {
        if (blockId == null || blockId.isEmpty()) return null;
        ResourceLocation rl = ResourceLocation.tryParse(blockId);
        if (rl == null) return null;
        Block b = ForgeRegistries.BLOCKS.getValue(rl);
        return b == null || b == net.minecraft.world.level.block.Blocks.AIR ? null : b;
    }

    @Override
    public void tick() {
        if (com.powdercraft.SimPause.isPaused()) return; // pause freezes projectiles too
        super.tick();
        if (!this.level().isClientSide && this.level() instanceof ServerLevel sl) {
            // Lightweight trail for visual clarity/performance.
            if (this.tickCount % 1 == 0) {
                int c = Voxels.color(voxelId());
                sl.sendParticles(com.powdercraft.PlusParticleOptions.color(c, 0.35F, 0.02F),
                        this.getX(), this.getY(), this.getZ(), 1, 0.02D, 0.02D, 0.02D, 0.0D);
            }
        }
        if (this.tickCount > 200) this.discard(); // safety
    }

    @Override
    protected float getGravity() {
        return 0.0F; // very fast straight projectile
    }

    @Override
    protected void onHitEntity(EntityHitResult result) {
        super.onHitEntity(result);
        if (!(this.level() instanceof ServerLevel sl)) return;
        int c = Voxels.color(voxelId());
        sl.sendParticles(com.powdercraft.PlusParticleOptions.color(c, 0.9F, 0.14F),
                result.getLocation().x, result.getLocation().y, result.getLocation().z, 8, 0.15D, 0.15D, 0.15D, 0.03D);
        if (result.getEntity() instanceof LivingEntity living && this.getOwner() instanceof LivingEntity owner) {
            if (living == owner) return;
            int vid = voxelId();
            float damage = Math.max(1.0F, Math.min(12.0F, 1.0F + Voxels.density(vid) / 40.0F + Voxels.sinkWeight(vid) / 50.0F));
            living.hurt(sl.damageSources().thrown(this, owner), damage);
            applyVoxelHit(living, vid);
        }
        this.discard();
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        if (!(this.level() instanceof ServerLevel sl)) return;
        // If the shot hits a life voxel, kill it.
        Vec3 in = result.getLocation().subtract(Vec3.atLowerCornerOf(result.getDirection().getNormal()).scale(0.0625D));
        killLifeAt(sl, in);
        // Small impact burst (visual only).
        int c = Voxels.color(voxelId());
        sl.sendParticles(com.powdercraft.PlusParticleOptions.color(c, 0.9F, 0.12F),
                result.getLocation().x, result.getLocation().y, result.getLocation().z, 6, 0.12D, 0.12D, 0.12D, 0.02D);
        // Place on the face that was hit (lands on top of target voxel/block).
        Vec3 n = Vec3.atLowerCornerOf(result.getDirection().getNormal());
        Vec3 hitPos = result.getLocation().add(n.scale(0.0625D));
        placeVoxelAt(sl, hitPos);
        this.discard();
    }

    @Override
    protected void onHit(HitResult result) {
        super.onHit(result);
        // miss is handled by age discard
    }

    private static void killLifeAt(ServerLevel sl, Vec3 pos) {
        int bx = (int) Math.floor(pos.x * 16.0);
        int by = (int) Math.floor(pos.y * 16.0);
        int bz = (int) Math.floor(pos.z * 16.0);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int vx = bx + dx, vy = by + dy, vz = bz + dz;
                    BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
                    if (!(sl.getBlockEntity(p) instanceof VoxelBlockEntity vb)) continue;
                    int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
                    int id = vb.c[i];
                    if (id > 0 && Voxels.isLife(id)) {
                        creatureDrop(sl, pos, id);
                        vb.setCell(i, Voxels.isWormSegment(id) || Voxels.isAntSegment(id) || id == Voxels.BIRD || id == Voxels.BLOOD || id == Voxels.GOO_SLIME ? Voxels.BLOOD : 0);
                        vb.life[i] = 0;
                        vb.touch();
                    }
                }
            }
        }
    }

    /** Creature-specific loot: birds shed feathers, ants sugar, shot fish cook. */
    private static void creatureDrop(ServerLevel sl, Vec3 pos, int id) {
        net.minecraft.world.item.ItemStack drop = null;
        if (id == Voxels.BIRD) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FEATHER);
        else if (Voxels.isAntSegment(id)) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SUGAR);
        else if (id == Voxels.FISH) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COOKED_COD);
        if (drop != null) {
            net.minecraft.world.level.block.Block.popResource(sl, net.minecraft.core.BlockPos.containing(pos), drop);
        }
    }

    private void placeVoxelAt(ServerLevel sl, Vec3 hitPos) {
        Block ammo = block();
        if (ammo == null) return;
        int baseId = Voxels.idOf(ammo);
        Vec3 motion = this.getDeltaMovement();
        Vec3 dir = motion.lengthSqr() > 1.0E-6 ? motion.normalize() : new Vec3(0, 0, 0);
        int vx = (int) Math.floor(hitPos.x * 16.0 - dir.x * 0.5);
        int vy = (int) Math.floor(hitPos.y * 16.0 - dir.y * 0.5);
        int vz = (int) Math.floor(hitPos.z * 16.0 - dir.z * 0.5);
        // Missed shot places only 1 voxel and it expires quickly (5s max).
        if (DustWorld.putExact(sl, vx, vy, vz, baseId, null)) {
            BlockPos p = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
            if (sl.getBlockEntity(p) instanceof VoxelBlockEntity vb) {
                int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
                if ((vb.c[i]) == baseId) {
                    int normal = Voxels.lifeUnits(baseId);
                    int fiveSeconds = 100; // 20 ticks/s * 5s
                    int life = (normal <= 0) ? fiveSeconds : Math.min(normal, fiveSeconds);
                    vb.life[i] = (byte) Math.max(1, Math.min(255, life));
                    vb.touch();
                }
            }
        }
    }

    private static void applyVoxelHit(LivingEntity target, int vid) {
        if (vid == Voxels.FLAME || vid == Voxels.LAVA_ELEMENT || Voxels.baseTemp(vid) >= 400.0F) {
            target.setSecondsOnFire(5);
        } else if (vid == Voxels.ACID || vid == Voxels.VIRUS || vid == Voxels.POISON_GAS) {
            target.addEffect(new MobEffectInstance(MobEffects.POISON, 20 * 6, 1));
        } else if (vid == Voxels.ICE || vid == Voxels.SNOW || vid == Voxels.LN2 || vid == Voxels.RIME || vid == Voxels.NICE || Voxels.baseTemp(vid) <= -50.0F) {
            target.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 20 * 6, 1));
            target.setTicksFrozen(Math.min(target.getTicksRequiredToFreeze() + 80, target.getTicksFrozen() + 80));
        } else if (vid == Voxels.OIL || vid == Voxels.GOO) {
            target.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 20 * 5, 1));
        } else if (vid == Voxels.ELECTRON || vid == Voxels.BTRY || vid == Voxels.LIGH) {
            target.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 20 * 4, 0));
        } else if (vid == Voxels.PLUTONIUM || vid == Voxels.URANIUM) {
            target.addEffect(new MobEffectInstance(MobEffects.WITHER, 20 * 5, 0));
        } else if (vid == Voxels.SALT || vid == Voxels.SALTWATER) {
            target.addEffect(new MobEffectInstance(MobEffects.HUNGER, 20 * 6, 0));
        } else if (vid == Voxels.SMOKE) {
            target.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 20 * 3, 0));
        } else if (Voxels.density(vid) >= 200) {
            target.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 20 * 2, 0));
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("VoxelId", voxelId());
        tag.putString("BlockId", blockId == null ? "" : blockId);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.entityData.set(DATA_VOXEL_ID, tag.getInt("VoxelId"));
        this.blockId = tag.getString("BlockId");
    }
}
