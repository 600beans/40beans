package com.powdercraft.item;

import com.powdercraft.block.ConsumeLogic;
import com.powdercraft.block.Voxels;
import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;

public class VoxelBottleItem extends Item {
    public static final int VOXELS_PER_BOTTLE = 200;
    private static final String TAG_VOXEL = "VoxelId";
    private static final String TAG_COUNT = "VoxelCount";

    public VoxelBottleItem(Properties props) {
        super(props);
    }

    public static int voxelId(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag == null ? 0 : Math.max(0, tag.getInt(TAG_VOXEL));
    }

    public static int voxelCount(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (voxelId(stack) <= 0) return 0;
        if (!tag.contains(TAG_COUNT)) return VOXELS_PER_BOTTLE;
        return Math.max(1, Math.min(VOXELS_PER_BOTTLE, tag.getInt(TAG_COUNT)));
    }

    public static void setCount(ItemStack stack, int count) {
        stack.getOrCreateTag().putInt(TAG_COUNT, Math.max(1, Math.min(VOXELS_PER_BOTTLE, count)));
    }

    public static ItemStack create(Item item, int voxelId) {
        ItemStack stack = new ItemStack(item);
        stack.getOrCreateTag().putInt(TAG_VOXEL, voxelId);
        stack.getOrCreateTag().putInt(TAG_COUNT, VOXELS_PER_BOTTLE);
        return stack;
    }

    /** Writes the element and amount into an existing bottle. */
    public static void fill(ItemStack stack, int voxelId, int count) {
        stack.getOrCreateTag().putInt(TAG_VOXEL, voxelId);
        setCount(stack, count);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, java.util.List<Component> tooltip,
                                net.minecraft.world.item.TooltipFlag flag) {
        int id = voxelId(stack);
        tooltip.add(Component.literal(id > 0
                ? voxelCount(stack) + "/" + VOXELS_PER_BOTTLE + " voxels"
                : "Empty - right-click loose voxels to fill"));
        tooltip.add(PowdercraftFonts.text("Hold P to inspect").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE));
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (entity instanceof ServerPlayer player) {
            int id = voxelId(stack);
            if (id > 0) ConsumeLogic.consumeDirect(player, id, voxelCount(stack));
        }
        if (entity instanceof Player player && !player.getAbilities().instabuild) {
            stack.shrink(1);
            ItemStack empty = new ItemStack(Items.GLASS_BOTTLE);
            if (stack.isEmpty()) return empty;
            player.getInventory().add(empty);
        }
        return stack;
    }

    @Override
    public int getUseDuration(ItemStack stack) { return 32; }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.DRINK; }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (voxelId(stack) <= 0) return InteractionResultHolder.pass(stack);
        if (player.isShiftKeyDown()) {
            empty(stack, player);
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }
        return ItemUtils.startUsingInstantly(level, player, hand);
    }

    @Override
    public net.minecraft.world.InteractionResult useOn(net.minecraft.world.item.context.UseOnContext context) {
        ItemStack stack = context.getItemInHand();
        if (voxelId(stack) <= 0) return net.minecraft.world.InteractionResult.PASS;
        Player player = context.getPlayer();
        if (player == null) return net.minecraft.world.InteractionResult.PASS;
        Level level = context.getLevel();
        // Right-clicking an empty/non-capturing block empties the bottle.
        empty(stack, player);
        if (!level.isClientSide) {
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.BOTTLE_EMPTY, net.minecraft.sounds.SoundSource.PLAYERS, 0.7F, 1.0F);
        }
        return net.minecraft.world.InteractionResult.sidedSuccess(level.isClientSide());
    }

    private static void empty(ItemStack stack, Player player) {
        CompoundTag tag = stack.getTag();
        if (tag != null) {
            tag.remove(TAG_VOXEL);
            tag.remove(TAG_COUNT);
        }
        if (!player.getAbilities().instabuild) {
            // keep the bottle item, just empty it
        }
    }

    @Override
    public int getMaxStackSize(ItemStack stack) { return 127; }

    @Override
    public Component getName(ItemStack stack) {
        int id = voxelId(stack);
        if (id > 0) return Component.literal(ConsumeLogic.label(id) + " Bottle");
        return super.getName(stack);
    }
}
