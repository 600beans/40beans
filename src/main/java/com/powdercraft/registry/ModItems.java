package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.item.PowderWandItem;
import com.powdercraft.item.DebugStickItem;
import com.powdercraft.item.VoxelBowlItem;
import com.powdercraft.item.VoxelBottleItem;
import com.powdercraft.item.VoxelGunItem;
import com.powdercraft.item.VacuumItem;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModItems {
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, PowderCraft.MODID);

    // NOTE: must not reference ModBlocks during static init (ModBlocks registers block items into ITEMS).
    public static final RegistryObject<Item> POWDER_WAND = ITEMS.register("powder_wand",
            () -> new PowderWandItem(new Item.Properties().stacksTo(128)));

    public static final RegistryObject<Item> VOXEL_BOWL = ITEMS.register("voxel_bowl",
            () -> new VoxelBowlItem(new Item.Properties().stacksTo(128)));

    public static final RegistryObject<Item> VOXEL_BOTTLE = ITEMS.register("voxel_bottle",
            () -> new VoxelBottleItem(new Item.Properties().stacksTo(128)));

    public static final RegistryObject<Item> VOXEL_GUN = ITEMS.register("voxel_gun",
            () -> new VoxelGunItem(new Item.Properties().stacksTo(1)));

    public static final RegistryObject<Item> VACUUM = ITEMS.register("vacuum",
            () -> new VacuumItem(new Item.Properties().stacksTo(1)));

    /** Opens the debug menu; not craftable, creative tab only. */
    public static final RegistryObject<Item> DEBUG_STICK = ITEMS.register("debug_stick",
            () -> new DebugStickItem(new Item.Properties().stacksTo(1)));

    private ModItems() {}
}
