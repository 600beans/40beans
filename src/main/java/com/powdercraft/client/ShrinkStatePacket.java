package com.powdercraft.client;

import com.powdercraft.event.ShrinkEffects;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.function.Supplier;

/** S→C packet: mirror the server's shrink timer so the client camera/model also shrink. */
public final class ShrinkStatePacket {
    private final int ticks;

    public ShrinkStatePacket(int ticks) { this.ticks = ticks; }

    public static void encode(ShrinkStatePacket p, FriendlyByteBuf buf) { buf.writeVarInt(p.ticks); }

    public static ShrinkStatePacket decode(FriendlyByteBuf buf) { return new ShrinkStatePacket(buf.readVarInt()); }

    public static void handle(ShrinkStatePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            ShrinkEffects.setClientTicks(p.ticks);
            if (Minecraft.getInstance().player != null) Minecraft.getInstance().player.refreshDimensions();
        }));
        ctx.get().setPacketHandled(true);
    }

    public static void sendTo(ServerPlayer player, int ticks) {
        WandSelectPacket.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new ShrinkStatePacket(ticks));
    }
}
