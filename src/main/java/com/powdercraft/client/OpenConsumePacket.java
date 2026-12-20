package com.powdercraft.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.function.Supplier;

/**
 * S→C: open the voxel consume interface on the game thread. Server-side {@code Block#use} must
 * never call {@code Minecraft#setScreen} directly; doing so races Screen.init and crashes render.
 */
public final class OpenConsumePacket {
    private final BlockPos block;

    public OpenConsumePacket(BlockPos block) { this.block = block.immutable(); }

    public static void encode(OpenConsumePacket p, FriendlyByteBuf buf) {
        buf.writeBlockPos(p.block);
    }

    public static OpenConsumePacket decode(FriendlyByteBuf buf) {
        return new OpenConsumePacket(buf.readBlockPos());
    }

    public static void handle(OpenConsumePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) mc.setScreen(new ConsumeScreen(p.block));
        }));
        ctx.get().setPacketHandled(true);
    }

    public static void sendTo(ServerPlayer player, BlockPos block) {
        WandSelectPacket.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new OpenConsumePacket(block));
    }
}
