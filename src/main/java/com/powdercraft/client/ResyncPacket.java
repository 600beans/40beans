package com.powdercraft.client;

import com.powdercraft.block.VoxelBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client to server: this client received a delta sync for a field it never got a full keyframe
 *  for (chunk join / dimension change: chunk BE data is built via getUpdateTag, which may pick
 *  the delta branch). Asks the server to force a full keyframe for that field. */
public final class ResyncPacket {
    private final BlockPos pos;

    public ResyncPacket(BlockPos pos) { this.pos = pos; }

    public static void encode(ResyncPacket p, FriendlyByteBuf buf) { buf.writeBlockPos(p.pos); }

    public static ResyncPacket decode(FriendlyByteBuf buf) { return new ResyncPacket(buf.readBlockPos()); }

    public static void handle(ResyncPacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            // Not a free full-keyframe printer: only fields near the requester may resync
            // (also bounds forceFullSync spam from a malicious/buggy client).
            if (player.blockPosition().distSqr(p.pos) > 128L * 128L) return;
            Level level = player.level();
            if (level.getBlockEntity(p.pos) instanceof VoxelBlockEntity be) {
                be.forceFullSync();
            }
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(BlockPos pos) {
        WandSelectPacket.CHANNEL.sendToServer(new ResyncPacket(pos));
    }
}
