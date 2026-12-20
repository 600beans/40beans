package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.DustBlock;
import com.powdercraft.block.EnergyBlock;
import com.powdercraft.block.ParticleBlock;
import com.powdercraft.block.GravityAntiWellBlock;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.item.PowderWandItem;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.network.NetworkEvent;

import java.util.List;
import java.util.function.Supplier;

/**
 * C→S: the "=" key. Sweeps every loose Powdercraft particle (voxel dust, particle blocks and energy
 * projectiles) out of a configurable radius around the player, plus any reaction item drops. Osmium
 * portal frames and portal surfaces are deliberately preserved so clearing matter never breaks a portal.
 */
public final class ClearParticlesPacket {

    public ClearParticlesPacket() {}

    public static void encode(ClearParticlesPacket p, FriendlyByteBuf buf) {}

    public static ClearParticlesPacket decode(FriendlyByteBuf buf) {
        return new ClearParticlesPacket();
    }

    public static void handle(ClearParticlesPacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!holdsWand(player)) return;

            ServerLevel level = player.serverLevel();
            // Three times the configured radius (192 blocks by default), loaded chunks only.
            int radius = PowderConfig.CLEAR_RADIUS.get() * 3;
            int max = Math.max(32768, PowderConfig.CLEAR_MAX_BLOCKS.get());
            BlockPos center = player.blockPosition();
            int removed = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

            for (int cx = (center.getX() - radius) >> 4; cx <= (center.getX() + radius) >> 4; cx++) {
                for (int cz = (center.getZ() - radius) >> 4; cz <= (center.getZ() + radius) >> 4; cz++) {
                    if (removed >= max || !level.hasChunk(cx, cz)) continue;
                    LevelChunkSection[] sections = level.getChunk(cx, cz).getSections();
                    for (int s = 0; s < sections.length && removed < max; s++) {
                        LevelChunkSection section = sections[s];
                        // Skipping sections without particles keeps the large radius cheap.
                        if (section.hasOnlyAir() || !section.maybeHas(ClearParticlesPacket::isClearable)) continue;
                        int baseY = level.getSectionYFromSectionIndex(s) << 4;
                        if (baseY + 15 < center.getY() - radius || baseY > center.getY() + radius) continue;
                        for (int i = 0; i < 4096 && removed < max; i++) {
                            int x = i & 15, y = i >> 8, z = (i >> 4) & 15;
                            BlockState state = section.getBlockState(x, y, z);
                            if (!isClearable(state)) continue;
                            pos.set((cx << 4) + x, baseY + y, (cz << 4) + z);
                            if (Math.abs(pos.getX() - center.getX()) > radius
                                    || Math.abs(pos.getY() - center.getY()) > radius
                                    || Math.abs(pos.getZ() - center.getZ()) > radius) continue;
                            // The well keeps its shell but its contents are emptied like any dust pile.
                            if (state.is(ModBlocks.GRAVITY_ANTI_WELL.get())) {
                                if (level.getBlockEntity(pos) instanceof GravityAntiWellBlockEntity well) {
                                    well.clear();
                                    removed++;
                                }
                                continue;
                            }
                            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
                            removed++;
                        }
                    }
                }
            }

            // Reaction drops are particles too; clean up the item entities as well.
            int items = 0;
            AABB box = new AABB(center).inflate(radius);
            List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, box, ClearParticlesPacket::isParticleItem);
            for (ItemEntity drop : drops) {
                if (items >= max) break;
                drop.discard();
                items++;
            }

            level.playSound(null, center, SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 0.4F, 1.45F);
        });
        ctx.get().setPacketHandled(true);
    }

    /** Loose matter and wells. Osmium frames and portal surfaces are never cleared. */
    private static boolean isClearable(BlockState state) {
        if (state.is(ModBlocks.OSMIUM.get()) || state.is(ModBlocks.OSMIUM_PORTAL.get())) return false;
        return state.is(ModBlocks.GRAVITY_ANTI_WELL.get()) || state.getBlock() instanceof DustBlock
                || state.getBlock() instanceof ParticleBlock || state.getBlock() instanceof EnergyBlock;
    }

    private static boolean holdsWand(ServerPlayer player) {
        for (InteractionHand hand : InteractionHand.values()) {
            if (player.getItemInHand(hand).getItem() instanceof PowderWandItem) return true;
        }
        return false;
    }

    private static boolean isParticleItem(ItemEntity entity) {
        ItemStack stack = entity.getItem();
        if (!(stack.getItem() instanceof BlockItem blockItem)) return false;
        if (blockItem.getBlock() == ModBlocks.OSMIUM.get()) return false;
        return blockItem.getBlock() instanceof ParticleBlock || blockItem.getBlock() instanceof EnergyBlock;
    }

    public static void send() {
        WandSelectPacket.CHANNEL.sendToServer(new ClearParticlesPacket());
    }
}
