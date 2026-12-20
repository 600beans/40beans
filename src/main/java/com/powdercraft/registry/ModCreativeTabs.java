package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

public final class ModCreativeTabs {
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, PowderCraft.MODID);

    public static final RegistryObject<CreativeModeTab> MAIN = TABS.register("powdercraft",
            () -> CreativeModeTab.builder()
                    .title(PowdercraftFonts.translate("itemGroup.powdercraft"))
                    .icon(() -> new ItemStack(ModItems.POWDER_WAND.get()))
                    .displayItems((params, output) -> {
                        output.accept(ModItems.POWDER_WAND.get());
                        output.accept(ModItems.VOXEL_GUN.get());
                        output.accept(ModItems.VACUUM.get());                        output.accept(ModItems.VOXEL_BOWL.get());
                        output.accept(ModItems.VOXEL_BOTTLE.get());
                        output.accept(ModItems.DEBUG_STICK.get());

                        // Tools / utility blocks first.
                        for (String id : new String[]{
                                "gravity_anti_well", "explosion_chamber", "heat_chamber",
                                "heater", "cooler", "containment_casing", "containment_glass", "clone"
                        }) {
                            ModBlocks.BLOCKS.getEntries().stream()
                                    .filter(b -> b.getId().getPath().equals(id))
                                    .findFirst()
                                    .ifPresent(b -> output.accept(b.get()));
                        }
                        // Energy particles.
                        output.accept(ModBlocks.NEUTRON.get());
                        output.accept(ModBlocks.PROTON.get());

                        ModBlocks.BLOCKS.getEntries().forEach(b -> {
                            String id = b.getId().getPath();
                            if (id.equals("dust") || id.equals("reactor_core") || id.equals("gravity_anti_well_floor")) return;
                            if (id.equals("osmium_portal")) return;   // created by lighting a frame
                            if (id.equals("gravity_anti_well") || id.equals("explosion_chamber") || id.equals("heat_chamber")
                                    || id.equals("heater") || id.equals("cooler") || id.equals("containment_casing")
                                    || id.equals("containment_glass") || id.equals("clone")
                                    || id.equals("neutron") || id.equals("proton")) return;
                            if (b.get().asItem() == net.minecraft.world.item.Items.AIR) return;
                            if (!ModBlocks.SOLID_IDS.contains(id)) output.accept(b.get());
                        });
                    })
                    .build());

    private ModCreativeTabs() {}
}
