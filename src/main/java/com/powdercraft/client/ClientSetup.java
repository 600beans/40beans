package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.PowderCraft;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.compat.JadeCompat;
import com.powdercraft.registry.ModBlockEntities;
import com.powdercraft.registry.ModEntities;
import com.powdercraft.registry.ModMenus;
import com.powdercraft.registry.ModParticles;
import com.powdercraft.registry.ModBlocks;
import com.powdercraft.registry.ModItems;
import com.powdercraft.item.VoxelBowlItem;
import com.powdercraft.item.VoxelBottleItem;
import com.powdercraft.block.Voxels;
import com.powdercraft.screen.ExplosionChamberScreen;
import com.powdercraft.screen.HeatChamberScreen;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RegisterParticleProvidersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = PowderCraft.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() {}

    @SubscribeEvent
    public static void setupRenderLayers(FMLClientSetupEvent event) {
        // Reflection-only Jade bridge: harmless no-op unless the information HUD is installed.
        JadeCompat.install();
        event.enqueueWork(() -> {
            // Saved slider/toggle preferences override the config defaults once, at startup.
            ClientPrefs.loadAndApply();
            // Persist slider prefs on exit too, even when the game quits with a screen open.
            Runtime.getRuntime().addShutdownHook(new Thread(ClientPrefs::save, "powdercraft-prefs-save"));
            // The void-lab portal is a grey, animated End-style sheet with real alpha, not a solid cube.
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.OSMIUM_PORTAL.get(), RenderType.translucent());
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.CONTAINMENT_GLASS.get(), RenderType.translucent());
            MenuScreens.register(ModMenus.HEAT_CHAMBER.get(), HeatChamberScreen::new);
            MenuScreens.register(ModMenus.EXPLOSION_CHAMBER.get(), ExplosionChamberScreen::new);
            net.minecraft.client.renderer.item.ItemProperties.register(ModItems.VOXEL_BOWL.get(),
                    new net.minecraft.resources.ResourceLocation(PowderCraft.MODID, "fill"),
                    (stack, level, entity, seed) -> VoxelBowlItem.servings(stack) / (float) VoxelBowlItem.MAX_SERVINGS);
            net.minecraft.client.renderer.item.ItemProperties.register(ModItems.VOXEL_BOTTLE.get(),
                    new net.minecraft.resources.ResourceLocation(PowderCraft.MODID, "filled"),
                    (stack, level, entity, seed) -> VoxelBottleItem.voxelId(stack) > 0 ? 1.0F : 0.0F);
        });
    }

    @SubscribeEvent
    public static void onConfigReloaded(ModConfigEvent event) {
        if (event.getConfig().getSpec() == PowderConfig.SPEC) {
            VoxelRenderer.refreshTuning();
            VoxelColors.refreshTuning();
        }
    }

    @SubscribeEvent
    public static void registerParticles(RegisterParticleProvidersEvent event) {
        // not json/sprite based: both are drawn from raw coloured quads
        event.registerSpecial(ModParticles.PLUS.get(), new PlusParticle.Provider());
        event.registerSpecial(ModParticles.PORTAL.get(), new PortalParticle.Provider());
    }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(Keys.BIGGER);
        event.register(Keys.SMALLER);
        event.register(Keys.CLEAR);
        event.register(Keys.STEP);
        event.register(Keys.PAUSE);
        event.register(Keys.RANGE_LOCK);
        event.register(Keys.INFO);
        event.register(Keys.DIAG_TOGGLE);
    }

    @SubscribeEvent
    public static void registerOverlays(net.minecraftforge.client.event.RegisterGuiOverlaysEvent event) {
        event.registerAboveAll("ambient_temperature", new AmbientTempOverlay());
        event.registerAboveAll("render_diag", new RenderDebug());
    }

    @SubscribeEvent
    public static void registerItemColors(net.minecraftforge.client.event.RegisterColorHandlersEvent.Item event) {
        event.register((stack, tintIndex) -> {
            if (tintIndex != 0) return -1;
            int id = VoxelBottleItem.voxelId(stack);
            return id > 0 ? (0xFF000000 | Voxels.color(id)) : -1;
        }, ModItems.VOXEL_BOTTLE.get());
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.<VoxelBlockEntity>registerBlockEntityRenderer(ModBlockEntities.EXPLOSION_CHAMBER.get(), VoxelRenderer::new);
        event.<VoxelBlockEntity>registerBlockEntityRenderer(ModBlockEntities.GRAVITY_ANTI_WELL.get(), VoxelRenderer::new);
        event.<VoxelBlockEntity>registerBlockEntityRenderer(ModBlockEntities.DUST.get(), VoxelRenderer::new);
        event.registerEntityRenderer(ModEntities.VOXEL_SHOT.get(), ThrownItemRenderer::new);
        event.registerEntityRenderer(ModEntities.VOXEL.get(), VoxelEntityRenderer::new);
        event.registerEntityRenderer(ModEntities.GEL_BLOB.get(), GelBlobRenderer::new);
    }
}
