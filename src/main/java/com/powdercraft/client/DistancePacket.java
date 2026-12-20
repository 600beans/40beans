package com.powdercraft.client;

import com.powdercraft.item.PowderWandItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client to server: set the wand's mid-air paint distance (0 = paint on the surface you look at). */
public final class DistancePacket {
    private final int distance;

    public DistancePacket(int distance) { this.distance = distance; }

    public static void encode(DistancePacket p, FriendlyByteBuf buf) { buf.writeVarInt(p.distance); }

    public static DistancePacket decode(FriendlyByteBuf buf) { return new DistancePacket(buf.readVarInt()); }

    public static void handle(DistancePacket p, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            for (InteractionHand hand : InteractionHand.values()) {
                ItemStack stack = player.getItemInHand(hand);
                if (stack.getItem() instanceof PowderWandItem) {
                    int d = PowderWandItem.setDistance(stack, p.distance);
                    // The change is NBT-only, so force the slot back to the client. Without this the
                    // client kept its old stack and the HUD mirror snapped back to the old range.
                    player.inventoryMenu.broadcastChanges();
                    if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
                        player.containerMenu.broadcastChanges();
                    }
                    player.displayClientMessage(PowdercraftFonts.text(d == 0
                            ? "Paint range: surface" : "Paint range: " + d + " blocks"), true);
                    break;
                }
            }
        });
        ctx.get().setPacketHandled(true);
    }

    public static void send(int distance) {
        ClientSimState.distance = distance;
        ClientEvents.noteRangeChange();
        WandSelectPacket.CHANNEL.sendToServer(new DistancePacket(distance));
    }
}
