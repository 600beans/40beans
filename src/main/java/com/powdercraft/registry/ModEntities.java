package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.entity.VoxelShotEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, PowderCraft.MODID);

    public static final RegistryObject<EntityType<VoxelShotEntity>> VOXEL_SHOT = ENTITY_TYPES.register("voxel_shot",
            () -> EntityType.Builder.<VoxelShotEntity>of(VoxelShotEntity::new, MobCategory.MISC)
                    .sized(0.25F, 0.25F)
                    .clientTrackingRange(4)
                    .updateInterval(10)
                    .build("voxel_shot"));

    /** Prototype single-voxel entity: can share space with any block since entities have no block position. */
    public static final RegistryObject<EntityType<com.powdercraft.entity.VoxelEntity>> VOXEL =
            ENTITY_TYPES.register("voxel", () -> EntityType.Builder
                    .<com.powdercraft.entity.VoxelEntity>of(com.powdercraft.entity.VoxelEntity::new, MobCategory.MISC)
                    .sized(0.25F, 0.25F)
                    .clientTrackingRange(10)
                    .updateInterval(20)
                    .build("voxel"));

    /** Cohesive Portal-gel-style falling liquid blob that splats into voxels on impact. */
    public static final RegistryObject<EntityType<com.powdercraft.entity.GelBlobEntity>> GEL_BLOB =
            ENTITY_TYPES.register("gel_blob", () -> EntityType.Builder
                    .<com.powdercraft.entity.GelBlobEntity>of(com.powdercraft.entity.GelBlobEntity::new, MobCategory.MISC)
                    .sized(0.35F, 0.35F)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .build("gel_blob"));

    private ModEntities() {}
}
