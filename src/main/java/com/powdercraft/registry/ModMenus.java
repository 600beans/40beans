package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.screen.ExplosionChamberMenu;
import com.powdercraft.screen.HeatChamberMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModMenus {
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, PowderCraft.MODID);

    public static final RegistryObject<MenuType<HeatChamberMenu>> HEAT_CHAMBER =
            MENUS.register("heat_chamber", () -> IForgeMenuType.create(HeatChamberMenu::new));

    public static final RegistryObject<MenuType<ExplosionChamberMenu>> EXPLOSION_CHAMBER =
            MENUS.register("explosion_chamber", () -> IForgeMenuType.create(ExplosionChamberMenu::new));

    private ModMenus() {}
}
