package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.block.ExplosionChamberBlockEntity;
import com.powdercraft.block.HeatChamberBlockEntity;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.block.DustBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModBlockEntities {
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, PowderCraft.MODID);


    public static final RegistryObject<BlockEntityType<ExplosionChamberBlockEntity>> EXPLOSION_CHAMBER =
            BLOCK_ENTITIES.register("explosion_chamber",
                    () -> BlockEntityType.Builder.of(ExplosionChamberBlockEntity::new,
                            ModBlocks.EXPLOSION_CHAMBER.get()).build(null));

    public static final RegistryObject<BlockEntityType<HeatChamberBlockEntity>> HEAT_CHAMBER =
            BLOCK_ENTITIES.register("heat_chamber",
                    () -> BlockEntityType.Builder.of(HeatChamberBlockEntity::new,
                            ModBlocks.HEAT_CHAMBER.get()).build(null));

    public static final RegistryObject<BlockEntityType<GravityAntiWellBlockEntity>> GRAVITY_ANTI_WELL =
            BLOCK_ENTITIES.register("gravity_anti_well",
                    () -> BlockEntityType.Builder.of(GravityAntiWellBlockEntity::new,
                            ModBlocks.GRAVITY_ANTI_WELL.get()).build(null));

    public static final RegistryObject<BlockEntityType<DustBlockEntity>> DUST = BLOCK_ENTITIES.register("dust",
            () -> BlockEntityType.Builder.of(DustBlockEntity::new, ModBlocks.DUST.get()).build(null));

    private ModBlockEntities() {}
}
