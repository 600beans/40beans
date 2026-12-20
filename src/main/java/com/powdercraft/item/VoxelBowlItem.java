package com.powdercraft.item;

import com.powdercraft.block.ConsumeLogic;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.List;

/** Shiny purple bowl that captures voxel soup, up to 12 servings of 50 voxels, mixed types allowed. */
public class VoxelBowlItem extends Item {
    public static final int VOXELS_PER_SERVING = 50;
    public static final int MAX_SERVINGS = 12;
    public static final int MAX_VOXELS = VOXELS_PER_SERVING * MAX_SERVINGS;

    public record Entry(int id, int count) {}

    public VoxelBowlItem(Properties props) { super(props); }

    @Override
    public int getMaxStackSize(ItemStack stack) { return 127; }

    public static List<Entry> contents(ItemStack stack) {
        List<Entry> out = new ArrayList<>();
        CompoundTag t = stack.getTag();
        if (t == null || !t.contains("Contents", Tag.TAG_LIST)) return out;
        ListTag list = t.getList("Contents", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag e = list.getCompound(i);
            int id = e.getInt("Id");
            int c = e.getInt("Count");
            if (id > 0 && c > 0) out.add(new Entry(id, c));
        }
        return out;
    }

    public static int totalVoxels(ItemStack stack) {
        int n = 0;
        for (Entry e : contents(stack)) n += e.count();
        return n;
    }

    public static int servings(ItemStack stack) {
        int total = totalVoxels(stack);
        return (total + VOXELS_PER_SERVING - 1) / VOXELS_PER_SERVING; // round up for partial
    }

    public static int fullServings(ItemStack stack) {
        return totalVoxels(stack) / VOXELS_PER_SERVING;
    }

    public static int voxelId(ItemStack stack) {
        List<Entry> c = contents(stack);
        return c.isEmpty() ? 0 : c.get(0).id();
    }

    public static int drinks(ItemStack stack) {
        CompoundTag t = stack.getTag();
        return t == null ? 0 : Math.max(0, t.getInt("Drinks"));
    }

    private static void setContents(ItemStack stack, List<Entry> entries, int drinks) {
        CompoundTag t = stack.getOrCreateTag();
        ListTag list = new ListTag();
        int total = 0;
        for (Entry e : entries) {
            if (e.id() <= 0 || e.count() <= 0) continue;
            int can = Math.max(0, MAX_VOXELS - total);
            int c = Math.min(can, e.count());
            if (c <= 0) break;
            CompoundTag ct = new CompoundTag();
            ct.putInt("Id", e.id());
            ct.putInt("Count", c);
            list.add(ct);
            total += c;
        }
        if (list.isEmpty()) {
            t.remove("Contents");
            t.remove("Drinks");
            t.remove("VoxelId");
            t.remove("Servings");
        } else {
            t.put("Contents", list);
            t.putInt("Drinks", Math.max(0, drinks));
            t.remove("VoxelId");
            t.remove("Servings");
        }
    }

    private static void addToContents(List<Entry> entries, int id, int count) {
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.id() == id) { entries.set(i, new Entry(id, e.count() + count)); return; }
        }
        entries.add(new Entry(id, count));
    }

    @Override
    public boolean isFoil(ItemStack stack) { return totalVoxels(stack) > 0; }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.EAT; }

    @Override
    public int getUseDuration(ItemStack stack) { return 32; }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        int total = totalVoxels(stack);
        if (player.isShiftKeyDown() && total > 0) {
            player.startUsingItem(hand);
            return InteractionResultHolder.consume(stack);
        }
        if (total < MAX_VOXELS) {
            if (!level.isClientSide && player instanceof ServerPlayer sp) {
                HitResult hr = player.pick(5.0D, 0.0F, false);
                if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                    int captured = tryCapture(sp, stack, bhr.getBlockPos());
                    if (captured > 0) {
                        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                                SoundEvents.BUCKET_FILL, SoundSource.PLAYERS, 0.7F, 1.2F);
                        player.displayClientMessage(Component.literal("Captured " + captured + " voxels (" + totalVoxels(stack) + "/" + MAX_VOXELS + ")"), true);
                        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
                    }
                }
            } else if (level.isClientSide) {
                HitResult hr = player.pick(5.0D, 0.0F, false);
                if (hr instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                    BlockEntity be = level.getBlockEntity(bhr.getBlockPos());
                    if (be instanceof VoxelBlockEntity) return InteractionResultHolder.sidedSuccess(stack, true);
                }
            }
        }
        if (total > 0) {
            player.startUsingItem(hand);
            return InteractionResultHolder.consume(stack);
        }
        return InteractionResultHolder.pass(stack);
    }

    @Override
    public net.minecraft.world.InteractionResult useOn(net.minecraft.world.item.context.UseOnContext context) {
        ItemStack stack = context.getItemInHand();
        Player player = context.getPlayer();
        if (player == null || totalVoxels(stack) <= 0) return net.minecraft.world.InteractionResult.PASS;
        BlockEntity be = context.getLevel().getBlockEntity(context.getClickedPos());
        // On an empty/non-voxel block, right-click empties the bowl.
        if (be instanceof VoxelBlockEntity) return net.minecraft.world.InteractionResult.PASS;
        setContents(stack, new ArrayList<>(), 0);
        if (!context.getLevel().isClientSide) {
            context.getLevel().playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.BUCKET_EMPTY, net.minecraft.sounds.SoundSource.PLAYERS, 0.7F, 1.1F);
            player.displayClientMessage(Component.literal("Bowl emptied"), true);
        }
        return net.minecraft.world.InteractionResult.sidedSuccess(context.getLevel().isClientSide());
    }

    private int tryCapture(ServerPlayer player, ItemStack stack, BlockPos pos) {
        ServerLevel level = player.serverLevel();
        BlockEntity be = level.getBlockEntity(pos);
        int space = MAX_VOXELS - totalVoxels(stack);
        if (space <= 0) return 0;
        List<Entry> entries = new ArrayList<>(contents(stack));
        int drinks = drinks(stack);
        int got = 0;

        if (be instanceof com.powdercraft.block.GravityAntiWellBlockEntity well) {
            // Capture any type present, preferring existing types in bowl
            List<Integer> types = typesInOrder(entries, well);
            for (int id : types) {
                if (got >= space) break;
                int take = Math.min(space - got, VOXELS_PER_SERVING);
                int took = well.consume(id, take);
                if (took > 0) { addToContents(entries, id, took); got += took; }
            }
        } else if (be instanceof VoxelBlockEntity) {
            List<Integer> types = typesInOrder(entries, (VoxelBlockEntity) be);
            for (int id : types) {
                if (got >= space) break;
                int take = Math.min(space - got, VOXELS_PER_SERVING);
                int took = consumeFromField(level, pos, id, take);
                if (took > 0) { addToContents(entries, id, took); got += took; }
            }
        }
        if (got > 0) setContents(stack, entries, drinks);
        return got;
    }

    private static List<Integer> typesInOrder(List<Entry> existing, VoxelBlockEntity be) {
        List<Integer> out = new ArrayList<>();
        for (Entry e : existing) if (hasType(be, e.id())) out.add(e.id());
        for (int i = 0; i < be.c.length; i++) {
            int id = be.c[i];
            if (id > 0 && !out.contains(id)) out.add(id);
        }
        return out;
    }

    private static boolean hasType(VoxelBlockEntity be, int id) {
        for (short b : be.c) if (b == id) return true;
        return false;
    }

    private static int consumeFromField(ServerLevel level, BlockPos field, int id, int want) {
        BlockEntity be = level.getBlockEntity(field);
        if (!(be instanceof VoxelBlockEntity vb)) return 0;
        int got = 0;
        for (int i = 0; i < vb.c.length && got < want; i++) {
            if ((vb.c[i]) != id) continue;
            vb.setCell(i, 0); vb.t[i] = 22.0F; vb.life[i] = 0; vb.exposure[i] = 0;
            vb.drops[i] = 0; vb.press[i] = 0.0F; vb.src[i] = 0; vb.rainbow[i] = 0;
            vb.tint[i] = 0; vb.anchor[i] = 0; vb.vx[i] = 0.0F; vb.vy[i] = 0.0F; vb.vz[i] = 0.0F;
            got++;
        }
        if (got > 0) {
            if (vb.remainingVoxels() == 0 && vb instanceof com.powdercraft.block.DustBlockEntity) {
                level.removeBlock(field, false);
            } else {
                vb.wake(); vb.touch(); vb.setChanged();
                level.sendBlockUpdated(field, vb.getBlockState(), vb.getBlockState(), 3);
            }
        }
        return got;
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (entity instanceof ServerPlayer player) {
            List<Entry> entries = new ArrayList<>(contents(stack));
            int total = totalVoxels(stack);
            int d = drinks(stack);
            if (total > 0) {
                int drinkAmount = Math.min(VOXELS_PER_SERVING, total);
                List<Entry> drank = drain(entries, drinkAmount);
                for (Entry e : drank) ConsumeLogic.applyBowlDrink(player, e.id(), d, e.count());
                player.getFoodData().eat(1, 0.3F);
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 0.8F, 1.0F);
                setContents(stack, entries, d + 1);
            }
        }
        return stack;
    }

    private static List<Entry> drain(List<Entry> entries, int amount) {
        List<Entry> drank = new ArrayList<>();
        int left = amount;
        while (left > 0 && !entries.isEmpty()) {
            Entry e = entries.get(0);
            int take = Math.min(left, e.count());
            drank.add(new Entry(e.id(), take));
            left -= take;
            if (take >= e.count()) entries.remove(0);
            else entries.set(0, new Entry(e.id(), e.count() - take));
        }
        return drank;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, java.util.List<Component> tooltip, net.minecraft.world.item.TooltipFlag flag) {
        int total = totalVoxels(stack);
        List<Entry> c = contents(stack);
        if (total > 0) {
            tooltip.add(Component.literal("Voxels: " + total + "/" + MAX_VOXELS + " (" + fullServings(stack) + "/" + MAX_SERVINGS + " servings)"));
            for (Entry e : c) {
                tooltip.add(Component.literal("  " + ConsumeLogic.label(e.id()) + ": " + e.count()));
            }
            int d = drinks(stack);
            double mult = 3.0D * Math.pow(1.45D, Math.max(0, Math.min(20, d)));
            tooltip.add(Component.literal(String.format("Drinks: %d (next effect x%.2f)", d, mult)));
        } else {
            tooltip.add(Component.literal("Empty - capture voxels from dust or a well"));
        }
        tooltip.add(PowdercraftFonts.text("Hold P to inspect").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE));
    }
}
