package com.powdercraft.event;

import com.powdercraft.PowderCraft;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.Voxels;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.UUID;

/**
 * Worm bait: worms near a fishing bobber raise the player's hidden luck attribute while they fish.
 * Vanilla fishing odds already read luck, so prizes improve without applying any visible potion
 * effect. Recomputed once a second and only from loaded chunks' block entities.
 */
@Mod.EventBusSubscriber(modid = PowderCraft.MODID)
public final class WormBait {
    private static final UUID BAIT_UUID = UUID.fromString("6f2a8c1e-3b4d-4e5f-9a7b-1c2d3e4f5a6b");
    private static final String BAIT_NAME = "powdercraft_worm_bait";
    /** +10 luck is roughly the old "5x prize odds" feel without showing anything to the player. */
    private static final double BAIT_LUCK = 10.0D;
    private static final int RADIUS = 20;

    private WormBait() {}

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) return;
        if (player.tickCount % 20 != 0) return;
        AttributeInstance luck = player.getAttribute(Attributes.LUCK);
        if (luck == null) return;
        boolean active = false;
        FishingHook hook = player.fishing;
        if (hook != null && hook.isInWater() && hook.level() instanceof ServerLevel level) {
            active = wormsNear(level, hook) > 0;
        }
        AttributeModifier existing = luck.getModifier(BAIT_UUID);
        if (active && existing == null) {
            luck.addTransientModifier(new AttributeModifier(BAIT_UUID, BAIT_NAME, BAIT_LUCK,
                    AttributeModifier.Operation.ADDITION));
        } else if (!active && existing != null) {
            luck.removeModifier(BAIT_UUID);
        }
    }

    /** Counts worm voxels within {@link #RADIUS} blocks, reading only loaded chunks' block entities. */
    private static int wormsNear(ServerLevel level, FishingHook hook) {
        int cx = hook.blockPosition().getX() >> 4;
        int cz = hook.blockPosition().getZ() >> 4;
        int rc = (RADIUS >> 4) + 1;
        int found = 0;
        for (int dx = -rc; dx <= rc; dx++) {
            for (int dz = -rc; dz <= rc; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                if (chunk == null) continue;
                for (var be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof VoxelBlockEntity vb)) continue;
                    if (vb.getBlockPos().distSqr(hook.blockPosition()) > (double) RADIUS * RADIUS) continue;
                    for (short b : vb.c) {
                        if (b == Voxels.WORM) { found++; break; }
                    }
                }
            }
        }
        return found;
    }
}
