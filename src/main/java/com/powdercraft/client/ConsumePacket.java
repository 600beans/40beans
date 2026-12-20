package com.powdercraft.client;

import com.powdercraft.block.ConsumeLogic;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** C→S: eat a chosen number of one selected voxel element from a dust field or chamber. */
public final class ConsumePacket {
    private final BlockPos block;
    private final int id;
    private final int count;

    public ConsumePacket(BlockPos block, int id, int count) {
        this.block = block.immutable();
        this.id = id;
        this.count = Math.max(1, count);
    }

    public static void encode(ConsumePacket p, FriendlyByteBuf buf) {
        buf.writeBlockPos(p.block).writeVarInt(p.id).writeVarInt(p.count);
    }

    public static ConsumePacket decode(FriendlyByteBuf buf) {
        return new ConsumePacket(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(ConsumePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player != null) ConsumeLogic.consume(player, p.block, p.id, p.count);
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(BlockPos block, int id, int count) {
        WandSelectPacket.CHANNEL.sendToServer(new ConsumePacket(block, id, count));
    }
}
