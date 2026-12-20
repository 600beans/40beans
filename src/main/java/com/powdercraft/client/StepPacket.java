package com.powdercraft.client;

import com.powdercraft.SimPause;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client to server: advance the paused simulation by one or more single ticks. */
public final class StepPacket {
    private final int steps;

    public StepPacket(int steps) { this.steps = steps; }

    public static void encode(StepPacket p, FriendlyByteBuf buf) { buf.writeVarInt(p.steps); }

    public static StepPacket decode(FriendlyByteBuf buf) { return new StepPacket(buf.readVarInt()); }

    public static void handle(StepPacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null || !PausePacket.canControl(player)) return;
            int steps = Math.max(1, Math.min(16, p.steps));
            SimPause.requestSteps(steps);
            player.displayClientMessage(PowdercraftFonts.text(
                    "Simulation step queued: " + steps + (steps == 1 ? " tick" : " ticks")), true);
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(int steps) {
        WandSelectPacket.CHANNEL.sendToServer(new StepPacket(Math.max(1, Math.min(16, steps))));
    }
}
