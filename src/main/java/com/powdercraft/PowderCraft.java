package com.powdercraft;

import com.powdercraft.block.HeatChamberBlockEntity;
import com.powdercraft.block.OsmiumBlock;
import com.powdercraft.block.OsmiumPortal;
import com.powdercraft.block.GravityAntiWellBlock;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.VoxelMining;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import com.powdercraft.block.VoxelUndo;
import com.powdercraft.client.SimStatePacket;
import com.powdercraft.client.WandSelectPacket;
import com.powdercraft.event.ShrinkEffects;
import com.powdercraft.item.VoxelDispenseBehavior;
import com.powdercraft.item.VoxelPlaceBlockItem;
import com.powdercraft.registry.ModBlockEntities;
import com.powdercraft.registry.ModBlocks;
import com.powdercraft.registry.ModCreativeTabs;
import com.powdercraft.registry.ModEntities;
import com.powdercraft.registry.ModMenus;
import com.powdercraft.registry.ModItems;
import com.powdercraft.registry.ModParticles;
import com.powdercraft.world.VoidLab;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.ChunkDataEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.RegistryObject;

@Mod(PowderCraft.MODID)
public class PowderCraft {
    public static final String MODID = "powdercraft";
    private boolean steppingThisTick;

    public PowderCraft() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();

        ModBlocks.BLOCKS.register(bus);
        ModItems.ITEMS.register(bus);
        ModBlockEntities.BLOCK_ENTITIES.register(bus);
        ModEntities.ENTITY_TYPES.register(bus);
        ModMenus.MENUS.register(bus);
        ModCreativeTabs.TABS.register(bus);
        ModParticles.PARTICLES.register(bus);

        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, PowderConfig.SPEC);

        bus.addListener(this::commonSetup);
        bus.addListener(this::onConfigReloaded);

        MinecraftForge.EVENT_BUS.addListener(this::serverStarted);
        MinecraftForge.EVENT_BUS.addListener(this::serverStopped);
        MinecraftForge.EVENT_BUS.addListener(this::serverTick);
        MinecraftForge.EVENT_BUS.addListener(this::playerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(this::playerLoggedOut);
        MinecraftForge.EVENT_BUS.addListener(this::spawnCheck);
        MinecraftForge.EVENT_BUS.addListener(this::explosionChargesHeatChambers);
        MinecraftForge.EVENT_BUS.addListener(this::igniteGlassPortal);
        MinecraftForge.EVENT_BUS.addListener(this::purgeStaleWells);
        MinecraftForge.EVENT_BUS.addListener(VoxelMining::onBreak);
        MinecraftForge.EVENT_BUS.addListener(LabCommand::register);
    }

    private void serverStarted(ServerStartedEvent event) {
        var lab = event.getServer().getLevel(VoidLab.DIMENSION);
        if (lab != null) VoidLab.ensureGenerated(lab);
    }

    /**
     * Older builds could leave a Tiny World block entity saved under an air block. Forge would then
     * log "invalid for ticking" forever, so drop any chamber BE that is not on a valid centre block
     * as soon as its chunk loads. Live chambers are untouched.
     */
    private void purgeStaleWells(ChunkDataEvent.Load event) {
        // Voxy's chunk preloader fires this event with a null LevelAccessor. The chunk itself is still
        // usable, but asking the event for its level is enough to NPE on every preloaded chunk.
        var accessor = event.getLevel();
        if (accessor == null || accessor.isClientSide()
                || !(event.getChunk() instanceof LevelChunk chunk)) return;
        for (var entry : new java.util.ArrayList<>(chunk.getBlockEntities().entrySet())) {
            if (!(entry.getValue() instanceof GravityAntiWellBlockEntity)) continue;
            var state = chunk.getBlockState(entry.getKey());
            if (!(state.getBlock() instanceof GravityAntiWellBlock) || !GravityAntiWellBlock.isCentre(state)) {
                chunk.removeBlockEntity(entry.getKey());
            }
        }
    }

    /** Rebuilds the active-chunk set once per tick and drives the one-tick debug step. */
    private void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            for (ServerLevel level : event.getServer().getAllLevels()) SimChunks.refresh(level);
            steppingThisTick = SimPause.beginStep();
        } else if (event.phase == TickEvent.Phase.END) {
            GravitonFlight.tick(event.getServer());
            if (steppingThisTick) {
                SimPause.endStep();
                steppingThisTick = false;
            }
        }
    }

    private void serverStopped(ServerStoppedEvent event) {
        SimChunks.clear();
        SimPause.set(false);
        VoxelUndo.clear();
        GravitonFlight.clear();
    }

    private void playerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var level = player.getServer().getLevel(player.level().dimension());
        if (level != null && VoidLab.isLab(level)) {
            VoidLab.ensureGenerated(level);
            VoidLab.keepPlayerOnIsland(player, level);
        }
        SimStatePacket.sendTo(player, SimPause.isPaused());
        ShrinkEffects.sendTo(player);
    }

    private void playerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        VoxelUndo.forget(event.getEntity() instanceof ServerPlayer player ? player : null);
    }

    /** Flint, fire charges and fire-type elements light the portal inside a vanilla-glass frame. */
    private void igniteGlassPortal(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!level.getBlockState(event.getPos()).is(Blocks.GLASS)) return;
        InteractionHand hand = event.getHand();
        ItemStack held = event.getEntity().getItemInHand(hand);
        if (!OsmiumBlock.isFireStarter(held)) return;
        if (!OsmiumPortal.ignite(level, event.getPos())) return;

        if (held.is(net.minecraft.world.item.Items.FLINT_AND_STEEL)) {
            held.hurtAndBreak(1, event.getEntity(), broken -> broken.broadcastBreakEvent(hand));
        } else if (!event.getEntity().isCreative()) {
            held.shrink(1);
        }
        level.playSound(null, event.getPos(), net.minecraft.sounds.SoundEvents.PORTAL_TRIGGER,
                net.minecraft.sounds.SoundSource.BLOCKS, 1.0F, 1.0F);
        event.setCanceled(true);
        event.setUseItem(Event.Result.DENY);
        event.setUseBlock(Event.Result.DENY);
    }

    private void spawnCheck(MobSpawnEvent.PositionCheck event) {
        if (event.getLevel() instanceof ServerLevel level && VoidLab.isLab(level)) {
            event.setResult(Event.Result.DENY);
        }
    }

    /** A nearby world explosion charges heat chambers instead of breaking them outright. */
    private void explosionChargesHeatChambers(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        net.minecraft.world.entity.Entity source = event.getExplosion().getDirectSourceEntity();
        Vec3 centre = source != null ? source.position() : event.getExplosion().getPosition();
        BlockPos origin = BlockPos.containing(centre);
        int radius = Math.min(16, Math.max(4, PowderConfig.STEAM_DEVICE_RANGE.get()));
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(p)) continue;
                    if (level.getBlockEntity(p) instanceof HeatChamberBlockEntity chamber) {
                        chamber.absorbExplosion(centre);
                    }
                }
            }
        }
    }

    /** Keeps the shared fall-speed cache in step with config edits without a per-voxel config read. */
    private void onConfigReloaded(ModConfigEvent event) {
        if (event.getConfig().getSpec() == PowderConfig.SPEC) {
            Voxels.refreshFallSpeed();
            VoxelBlockEntity.refreshTuning();
            VoxelSim.refreshTuning();
        }
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            WandSelectPacket.register();
            bumpDefaultStacksTo127();
            // Element items work in dispensers exactly as they do in the hand.
            ModItems.ITEMS.getEntries().stream()
                    .map(RegistryObject::get)
                    .filter(VoxelPlaceBlockItem.class::isInstance)
                    .forEach(item -> DispenserBlock.registerBehavior(item, new VoxelDispenseBehavior()));
        });
    }

    /** Powdercraft makes items stack to 128 naturally (vanilla 64-stack items included). */
    private static void bumpDefaultStacksTo127() {
        for (net.minecraft.world.item.Item item : net.minecraftforge.registries.ForgeRegistries.ITEMS.getValues()) {
            try {
                if (item.getMaxStackSize() == 64) {
                    setIntField(item, "maxStackSize", 128);
                    setIntField(item, "f_41370_", 128);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void setIntField(Object obj, String name, int value) {
        try {
            java.lang.reflect.Field f = net.minecraft.world.item.Item.class.getDeclaredField(name);
            f.setAccessible(true);
            if (f.getInt(obj) == 64) f.setInt(obj, value);
        } catch (Throwable ignored) {}
    }
}
