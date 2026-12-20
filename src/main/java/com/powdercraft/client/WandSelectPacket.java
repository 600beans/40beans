package com.powdercraft.client;

import com.powdercraft.PowderCraft;
import com.powdercraft.item.PowderWandItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.function.Supplier;

/**
 * C→S packet: player picked element index `idx` in the wand GUI.
 */
public final class WandSelectPacket {

    private static final String VERSION = "8";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(PowderCraft.MODID, "wand_select"),
            () -> VERSION, VERSION::equals, VERSION::equals);

    private final int idx;

    public WandSelectPacket(int idx) { this.idx = idx; }

    // --- Registration (call from PowderCraft.commonSetup) ---
    public static void register() {
        CHANNEL.registerMessage(0, WandSelectPacket.class,
                WandSelectPacket::encode, WandSelectPacket::decode, WandSelectPacket::handle);
        CHANNEL.registerMessage(1, BrushPacket.class,
                BrushPacket::encode, BrushPacket::decode, BrushPacket::handle);
        CHANNEL.registerMessage(2, ClearParticlesPacket.class,
                ClearParticlesPacket::encode, ClearParticlesPacket::decode, ClearParticlesPacket::handle);
        CHANNEL.registerMessage(3, ConsumePacket.class,
                ConsumePacket::encode, ConsumePacket::decode, ConsumePacket::handle);
        CHANNEL.registerMessage(4, PausePacket.class,
                PausePacket::encode, PausePacket::decode, PausePacket::handle);
        CHANNEL.registerMessage(5, DistancePacket.class,
                DistancePacket::encode, DistancePacket::decode, DistancePacket::handle);
        CHANNEL.registerMessage(6, StepPacket.class,
                StepPacket::encode, StepPacket::decode, StepPacket::handle);
        CHANNEL.registerMessage(7, SimStatePacket.class,
                SimStatePacket::encode, SimStatePacket::decode, SimStatePacket::handle);
        CHANNEL.registerMessage(8, UndoPacket.class,
                UndoPacket::encode, UndoPacket::decode, UndoPacket::handle);
        CHANNEL.registerMessage(9, ShrinkStatePacket.class,
                ShrinkStatePacket::encode, ShrinkStatePacket::decode, ShrinkStatePacket::handle);
        CHANNEL.registerMessage(10, OpenConsumePacket.class,
                OpenConsumePacket::encode, OpenConsumePacket::decode, OpenConsumePacket::handle);
        CHANNEL.registerMessage(11, ResyncPacket.class,
                ResyncPacket::encode, ResyncPacket::decode, ResyncPacket::handle);
    }

    private static void encode(WandSelectPacket pkt, FriendlyByteBuf buf) { buf.writeVarInt(pkt.idx); }
    private static WandSelectPacket decode(FriendlyByteBuf buf) { return new WandSelectPacket(buf.readVarInt()); }

    private static void handle(WandSelectPacket pkt, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            for (InteractionHand hand : InteractionHand.values()) {
                ItemStack stack = player.getItemInHand(hand);
                if (stack.getItem() instanceof PowderWandItem) {
                    PowderWandItem.setIndex(stack, pkt.idx);
                    break;
                }
            }
        });
        ctx.get().setPacketHandled(true);
    }

    // --- Client-side helper ---
    public static void sendToServer(int idx) {
        CHANNEL.sendToServer(new WandSelectPacket(idx));
    }
}
