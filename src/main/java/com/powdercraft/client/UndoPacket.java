package com.powdercraft.client;

import com.powdercraft.block.VoxelUndo;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** C→S request from the Atomizer's Undo button: restore the newest recorded voxel writes. */
public final class UndoPacket {
    public UndoPacket() {}

    public static void encode(UndoPacket packet, FriendlyByteBuf buf) {}

    public static UndoPacket decode(FriendlyByteBuf buf) { return new UndoPacket(); }

    public static void handle(UndoPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player != null) VoxelUndo.undo(player);
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send() { WandSelectPacket.CHANNEL.sendToServer(new UndoPacket()); }
}
