package com.powdercraft.item;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * Debug stick: opens the PowderCraft debug menu (the live config slider panel).
 * Not craftable - it is a development tool handed out from the creative tab only.
 */
public class DebugStickItem extends Item {
    public DebugStickItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isShiftKeyDown()) {
            // Guaranteed toggle path (the debug-menu slider has been unreliable): sneak-use flips
            // the experimental instanced renderer. Client-side setting, applied next frame.
            if (level.isClientSide) {
                int v = com.powdercraft.PowderConfig.RENDER_INSTANCED.get() == 1 ? 0 : 1;
                com.powdercraft.PowderConfig.RENDER_INSTANCED.set(v);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "Instanced billboards: " + (v == 1 ? "ON" : "OFF")), true);
            }
            return InteractionResultHolder.success(stack);
        }
        if (level.isClientSide) {
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
                    net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> com.powdercraft.client.DebugMenu.open());
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }
}
