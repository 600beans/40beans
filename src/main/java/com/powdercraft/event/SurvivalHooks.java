package com.powdercraft.event;

import com.powdercraft.registry.ModBlocks;
import net.minecraft.world.item.Item;
import net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = "powdercraft", bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SurvivalHooks {
    private SurvivalHooks() {}

    @SubscribeEvent
    public static void onFuel(FurnaceFuelBurnTimeEvent event) {
        Item item = event.getItemStack().getItem();
        if (item == ModBlocks.COAL_DUST.get().asItem()) event.setBurnTime(1600);
        else if (item == ModBlocks.SAWDUST.get().asItem()) event.setBurnTime(100);
        else if (item == ModBlocks.WOOD.get().asItem()) event.setBurnTime(300);
        else if (item == ModBlocks.OIL.get().asItem()) event.setBurnTime(2400);
        else if (item == ModBlocks.DIESEL.get().asItem()) event.setBurnTime(3200);
        else if (item == ModBlocks.GUNPOWDER.get().asItem()) event.setBurnTime(1200);
        else if (item == ModBlocks.THERMITE.get().asItem()) event.setBurnTime(2000);
        else if (item == ModBlocks.NAPALM.get().asItem()) event.setBurnTime(2400);
        else if (item == ModBlocks.FUSE.get().asItem()) event.setBurnTime(200);
        else if (item == ModBlocks.FIREWORKS_POWDER.get().asItem()) event.setBurnTime(800);
        else if (item == ModBlocks.C4.get().asItem()) event.setBurnTime(1600);
        else if (item == ModBlocks.C5.get().asItem()) event.setBurnTime(2000);
        else if (item == ModBlocks.HYDROGEN.get().asItem()) event.setBurnTime(800);
        else if (item == ModBlocks.WAX.get().asItem()) event.setBurnTime(400);
        else if (item == ModBlocks.MWAX.get().asItem()) event.setBurnTime(400);
        else if (item == ModBlocks.PLANT.get().asItem()) event.setBurnTime(100);
        else if (item == ModBlocks.SEED.get().asItem()) event.setBurnTime(50);
        else if (item == ModBlocks.ACORN.get().asItem()) event.setBurnTime(100);
    }
}