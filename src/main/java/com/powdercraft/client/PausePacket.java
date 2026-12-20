package com.powdercraft.client;

import com.powdercraft.SimPause;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client to server: freeze or resume the whole simulation. */
public final class PausePacket {
    private final boolean paused;

    public PausePacket(boolean paused) { this.paused = paused; }

    public static void encode(PausePacket p, FriendlyByteBuf buf) { buf.writeBoolean(p.paused); }

    public static PausePacket decode(FriendlyByteBuf buf) { return new PausePacket(buf.readBoolean()); }

    public static boolean canControl(ServerPlayer player) {
        return player.hasPermissions(2) || player.server.isSingleplayerOwner(player.getGameProfile());
    }

    public static void handle(PausePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null || !canControl(player)) return;
            SimPause.set(p.paused);
            SimStatePacket.sendToAll(p.paused);
            player.displayClientMessage(PowdercraftFonts.text(p.paused
                    ? "Simulation paused" : "Simulation resumed"), true);
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(boolean paused) {
        ClientSimState.paused = paused;
        WandSelectPacket.CHANNEL.sendToServer(new PausePacket(paused));
    }
}
