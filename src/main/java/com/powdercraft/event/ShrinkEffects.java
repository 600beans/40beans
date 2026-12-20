package com.powdercraft.event;

import com.powdercraft.PowderCraft;
import com.powdercraft.PowderConfig;
import com.powdercraft.client.ShrinkStatePacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Server-authoritative shrink gas effect. The timer lives on the player so it survives saves and
 * dimension changes; a small packet mirrors it to the client's camera/model and hitbox.
 */
@Mod.EventBusSubscriber(modid = PowderCraft.MODID)
public final class ShrinkEffects {
    private static final String TICKS_TAG = "powdercraft:shrinkTicks";
    private static final String SYNC_TAG = "powdercraft:shrinkSync";
    private static final String PERMANENT_TAG = "powdercraft:shrinkPermanent";
    private static final String JUMP_TAG = "powdercraft:shrinkJump";

    private static volatile int clientTicks;

    private ShrinkEffects() {}

    /** Keeps the jump boost alive without clobbering a potion the player brought themselves. */
    private static void refreshJump(ServerPlayer player) {
        int amplifier = Math.max(0, PowderConfig.SHRINK_JUMP_AMPLIFIER.get());
        CompoundTag data = player.getPersistentData();
        if (amplifier <= 0) return;
        MobEffectInstance current = player.getEffect(MobEffects.JUMP);
        if (current != null && current.getDuration() > 40 && current.getAmplifier() >= amplifier) return;
        player.addEffect(new MobEffectInstance(MobEffects.JUMP, 80, amplifier, false, false, true));
        data.putBoolean(JUMP_TAG, true);
    }

    /** Contact with the block form or voxel form of shrink gas tops up the timer. */
    public static void apply(Entity entity) {
        if (!(entity instanceof ServerPlayer player) || player.level().isClientSide) return;
        if (player.isDeadOrDying() || player.isSpectator()) return;

        int full = Math.max(1, PowderConfig.SHRINK_DURATION_TICKS.get());
        int max = Math.max(full, PowderConfig.SHRINK_MAX_DURATION_TICKS.get());
        int refresh = Math.max(1, PowderConfig.SHRINK_REFRESH_TICKS.get());
        CompoundTag data = player.getPersistentData();
        int old = data.getInt(TICKS_TAG);
        boolean permanent = PowderConfig.SHRINK_PERMANENT.get();
        int next;
        if (permanent) {
            next = Math.max(full, old);
            data.putBoolean(PERMANENT_TAG, true);
        } else {
            data.remove(PERMANENT_TAG);
            next = old <= 0 ? full : Math.min(max, Math.max(old + refresh, full));
        }
        data.putInt(TICKS_TAG, next);
        refreshJump(player);

        boolean immediate = old < full;
        int sync = data.getInt(SYNC_TAG) + 1;
        if (immediate || sync >= 5) {
            player.refreshDimensions();
            ShrinkStatePacket.sendTo(player, next);
            sync = 0;
        }
        data.putInt(SYNC_TAG, sync);
    }

    /** Milk immediately clears the shrink state and restores full player dimensions. */
    public static boolean cure(Entity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        CompoundTag data = player.getPersistentData();
        if (!data.contains(TICKS_TAG)) return false;
        data.remove(TICKS_TAG);
        data.remove(PERMANENT_TAG);
        if (data.getBoolean(JUMP_TAG)) player.removeEffect(MobEffects.JUMP);
        data.remove(JUMP_TAG);
        data.putInt(SYNC_TAG, 0);
        player.refreshDimensions();
        ShrinkStatePacket.sendTo(player, 0);
        return true;
    }

    /** Drinking a milk bucket is the intended cure for shrink gas and graviton flight. */
    @SubscribeEvent
    public static void onItemFinished(LivingEntityUseItemEvent.Finish event) {
        if (event.getItem().is(Items.MILK_BUCKET)) {
            cure(event.getEntity());
            if (event.getEntity() instanceof ServerPlayer sp) com.powdercraft.GravitonFlight.cure(sp);
        }
    }

    /**
     * A one-pixel player can have trouble finishing the vanilla drink animation. While small, milk
     * cures on right-click instead, consumes the bucket and returns the empty bucket immediately.
     */
    @SubscribeEvent
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.level().isClientSide) return;
        if (!event.getItemStack().is(Items.MILK_BUCKET) || !isSmall(player)) return;
        boolean curedShrink = cure(player);
        boolean curedGrav = com.powdercraft.GravitonFlight.cure(player);
        if (!curedShrink && !curedGrav) return;

        ItemStack held = event.getItemStack();
        held.shrink(1);
        if (held.isEmpty()) {
            player.setItemInHand(event.getHand(), new ItemStack(Items.BUCKET));
        } else if (!player.getInventory().add(new ItemStack(Items.BUCKET))) {
            player.drop(new ItemStack(Items.BUCKET), false);
        }
        player.level().playSound(null, player.blockPosition(), SoundEvents.GENERIC_DRINK,
                SoundSource.PLAYERS, 0.9F, 1.0F);
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    public static void setClientTicks(int ticks) {
        clientTicks = Math.max(0, ticks);
    }

    public static void sendTo(ServerPlayer player) {
        int ticks = ticksFor(player);
        ShrinkStatePacket.sendTo(player, ticks);
        if (ticks > 0) refreshJump(player);
    }

    /** True while the shrink timer is active, on either side of the connection. */
    public static boolean isSmall(Player player) {
        return player != null && ticksFor(player) > 0;
    }

    private static int ticksFor(Player player) {
        if (player.level() != null && player.level().isClientSide) return clientTicks;
        return player instanceof ServerPlayer ? player.getPersistentData().getInt(TICKS_TAG) : 0;
    }

    private static float scale(int ticks) {
        int full = Math.max(1, PowderConfig.SHRINK_DURATION_TICKS.get());
        float min = Mth.clamp(PowderConfig.SHRINK_MIN_SCALE.get().floatValue(), 0.02F, 0.95F);
        float progress = Mth.clamp(ticks / (float) full, 0.0F, 1.0F);
        return 1.0F - (1.0F - min) * progress;
    }

    /**
     * Shrink to a two-pixel-tall hitbox that can walk through the Tiny World housing. The render eye
     * stays low, but the interaction eye is kept around half normal height: a floor-level eye made the
     * vanilla crosshair, the wand ray and every use packet miss ordinary blocks entirely.
     */
    @SubscribeEvent
    @SuppressWarnings("deprecation")
    public static void onSize(EntityEvent.Size event) {
        if (!(event.getEntity() instanceof Player player)) return;
        int ticks = ticksFor(player);
        if (ticks <= 0) return;

        int full = Math.max(1, PowderConfig.SHRINK_DURATION_TICKS.get());
        float progress = Mth.clamp(ticks / (float) full, 0.0F, 1.0F);
        float baseEye = event.getNewEyeHeight();
        if (PowderConfig.SHRINK_CAMERA_MODE.get()) {
            float voxel = Mth.clamp(PowderConfig.SHRINK_VOXEL_SIZE.get().floatValue(), 0.02F, 0.5F);
            EntityDimensions base = event.getNewSize();
            float width = Mth.lerp(progress, base.width, voxel);
            float height = Mth.lerp(progress, base.height, voxel * 2.0F);
            // One entity eye drives both the camera and all interaction rays. Keeping it near half
            // normal height preserves a low viewpoint while still letting tiny players aim at blocks.
            float usableEye = Math.max(voxel * 1.5F, baseEye * 0.5F);
            float eye = Mth.lerp(progress, baseEye, usableEye);
            event.setNewSize(EntityDimensions.fixed(width, height));
            event.setNewEyeHeight(eye);
            return;
        }

        float scale = scale(ticks);
        if (scale >= 0.999F) return;
        event.setNewSize(event.getNewSize().scale(scale));
        event.setNewEyeHeight(Math.max(baseEye * scale, baseEye * 0.5F));
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) sendTo(player);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        com.powdercraft.GravitonFlight.tick(event.getServer());
    }

    /** Permanent shrink lasts until milk; otherwise fade back, but never grow into a solid block. */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.player instanceof ServerPlayer player) || player.level().isClientSide) return;
        CompoundTag data = player.getPersistentData();
        int ticks = data.getInt(TICKS_TAG);
        if (ticks <= 0) return;

        refreshJump(player);
        if (PowderConfig.SHRINK_PERMANENT.get() || data.getBoolean(PERMANENT_TAG)) return;

        int next = ticks - 1;
        float currentScale = scale(ticks);
        float nextScale = scale(next);
        if (nextScale > currentScale + 0.0001F) {
            EntityDimensions dims = player.getDimensions(player.getPose()).scale(nextScale);
            AABB box = dims.makeBoundingBox(player.position());
            if (!player.level().noCollision(player, box)) return; // retry once there is room
        }

        if (next <= 0) data.remove(TICKS_TAG);
        else data.putInt(TICKS_TAG, next);

        player.refreshDimensions();
        int sync = data.getInt(SYNC_TAG) + 1;
        if (next == 0 || sync >= 5) {
            ShrinkStatePacket.sendTo(player, next);
            sync = 0;
        }
        data.putInt(SYNC_TAG, sync);
    }
}
