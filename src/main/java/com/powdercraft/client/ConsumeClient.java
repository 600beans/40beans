package com.powdercraft.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Client-only opener so {@code DustBlock} never loads a client screen on a dedicated server. */
@OnlyIn(Dist.CLIENT)
public final class ConsumeClient {
    private ConsumeClient() {}

    public static void open(BlockPos block) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) mc.setScreen(new ConsumeScreen(block));
    }

    public static void openWand(int selectedIndex) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) mc.setScreen(new WandScreen(selectedIndex));
    }
}
