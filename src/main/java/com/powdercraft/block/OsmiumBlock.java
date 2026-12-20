package com.powdercraft.block;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.registries.ForgeRegistries;

/** Osmium is a normal particle solid. Vanilla-glass frames are lit by the shared fire-starter helper. */
public class OsmiumBlock extends ParticleBlock {

    public OsmiumBlock(Properties properties) {
        super(properties, Kind.STATIC, 22600);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.PASS;
        ItemStack held = player.getItemInHand(hand);
        if (!isFireStarter(held)) return InteractionResult.PASS;

        if (!(level instanceof ServerLevel server) || !OsmiumPortal.ignite(server, pos)) {
            return InteractionResult.PASS;
        }

        if (held.is(Items.FLINT_AND_STEEL)) {
            held.hurtAndBreak(1, player, broken -> broken.broadcastBreakEvent(hand));
        } else if (!player.isCreative()) {
            held.shrink(1);
        }
        level.playSound(null, pos, SoundEvents.PORTAL_TRIGGER, SoundSource.BLOCKS, 1.0F, 1.0F);
        return InteractionResult.SUCCESS;
    }

    /** Flint, fire charges and any fire-type Powdercraft element can light a glass portal frame. */
    public static boolean isFireStarter(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.is(Items.FLINT_AND_STEEL) || stack.is(Items.FIRE_CHARGE)) return true;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null || !key.getNamespace().equals("powdercraft")) return false;
        int id = Voxels.idByName(key.getPath());
        return id >= 0 && Voxels.isFireElement(id);
    }
}
