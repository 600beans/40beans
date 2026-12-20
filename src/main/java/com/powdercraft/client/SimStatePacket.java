package com.powdercraft.client;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.function.Supplier;

/** Server to client: keep every HUD and Atomizer GUI in step with the authoritative pause state. */
public final class SimStatePacket {
    private final boolean paused;

    public SimStatePacket(boolean paused) { this.paused = paused; }

    public static void encode(SimStatePacket p, FriendlyByteBuf buf) { buf.writeBoolean(p.paused); }

    public static SimStatePacket decode(FriendlyByteBuf buf) { return new SimStatePacket(buf.readBoolean()); }

    public static void handle(SimStatePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientSimState.paused = p.paused));
        ctx.get().setPacketHandled(true);
    }

    public static void sendTo(ServerPlayer player, boolean paused) {
        WandSelectPacket.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SimStatePacket(paused));
    }

    public static void sendToAll(boolean paused) {
        WandSelectPacket.CHANNEL.send(PacketDistributor.ALL.noArg(), new SimStatePacket(paused));
    }
}
