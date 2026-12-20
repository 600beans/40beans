package com.powdercraft.client;

import com.powdercraft.item.PowderWandItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client to server: change the wand's brush size by delta. */
public final class BrushPacket {
    private final int delta;

    public BrushPacket(int delta) { this.delta = delta; }

    public static void encode(BrushPacket p, FriendlyByteBuf buf) { buf.writeVarInt(p.delta + 64); }

    public static BrushPacket decode(FriendlyByteBuf buf) { return new BrushPacket(buf.readVarInt() - 64); }

    public static void handle(BrushPacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            for (InteractionHand hand : InteractionHand.values()) {
                ItemStack stack = player.getItemInHand(hand);
                if (stack.getItem() instanceof PowderWandItem) {
                    int level = PowderWandItem.addBrush(stack, Integer.signum(p.delta));
                    player.displayClientMessage(PowdercraftFonts.translate("message.powdercraft.brush",
                            PowderWandItem.brushLabel(level)), true);
                    return;
                }
            }
            // No wand in hand: the bracket keys scale direct element placement instead.
            var data = player.getPersistentData();
            int cur = data.contains("pcElemScale")
                    ? data.getInt("pcElemScale") : com.powdercraft.item.VoxelPlaceBlockItem.defaultScale();
            int next = net.minecraft.util.Mth.clamp(cur + Integer.signum(p.delta), 0, 8);
            data.putInt("pcElemScale", next);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Element scale: " + next), true);
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(int delta) {
        WandSelectPacket.CHANNEL.sendToServer(new BrushPacket(delta));
    }
}
