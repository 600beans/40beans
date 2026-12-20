package com.powdercraft.item;

import com.powdercraft.block.DustWorld;
import com.powdercraft.block.Voxels;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The Vacuum: a gun that sucks loose voxels out of the world and stores them in its own
 * double-chest-sized inventory. Sneak-use opens that inventory.
 */
public class VacuumItem extends Item {
    public static final int SLOTS = 54;          // double chest
    private static final String TAG_INV = "VacuumInv";
    // Suction behaves like an overpowered GRAV pull, but only in a forward cone and at half reach.
    private static final double REACH_BLOCKS = 5.0D;   // half of GRAV's default 10-block reach
    private static final double CONE_COS = Math.cos(Math.toRadians(32.0D)); // tighter, more cone-shaped
    private static final double PULL_BLOCKS_PER_TICK = 1.6D; // how far a voxel is yanked each pull tick
    private static final int MAX_PULL_MOVES = 384;     // hard cap per pull tick (keeps server tame)
    private static final double PICKUP_BLOCKS = 2.0D;  // swallowed 2 blocks before it reaches the vac tip

    public VacuumItem(Properties props) { super(props); }

    /* ------------------------------------------------------------------ use */

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide && player instanceof ServerPlayer sp) {
                openInventory(sp, stack);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Player player = ctx.getPlayer();
        if (player == null) return InteractionResult.PASS;
        ItemStack stack = ctx.getItemInHand();
        if (player.isShiftKeyDown()) {
            if (!ctx.getLevel().isClientSide && player instanceof ServerPlayer sp) {
                openInventory(sp, stack);
            }
            return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
        }
        player.startUsingItem(ctx.getHand());
        return InteractionResult.CONSUME;
    }

    @Override
    public int getUseDuration(ItemStack stack) {
        return 72000;
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.NONE;
    }

    @Override
    public void onUseTick(Level level, LivingEntity living, ItemStack stack, int remainingUseDuration) {
        if (!(level instanceof ServerLevel sl) || !(living instanceof ServerPlayer sp)) return;
        int used = getUseDuration(stack) - remainingUseDuration;
        if (used % 2 != 0) return;
        vacuum(sl, sp, stack);
    }

    /* -------------------------------------------------------------- inventory */

    public static void openInventory(ServerPlayer player, ItemStack stack) {
        Inventory inv = new Inventory(stack);
        player.openMenu(new SimpleMenuProvider(
                (id, playerInv, p) -> new ChestMenu(MenuType.GENERIC_9x6, id, playerInv, inv, 6),
                Component.translatable("container.powdercraft.vacuum")));
    }

    /** SimpleContainer persisted inside the vacuum ItemStack's NBT. */
    public static final class Inventory extends SimpleContainer {
        private final ItemStack host;
        private boolean loading;
        private boolean bulk;

        public Inventory(ItemStack host) {
            super(SLOTS);
            this.host = host;
            this.loading = true;
            read(host, this);
            this.loading = false;
        }

        @Override
        public void setChanged() {
            if (loading || bulk) return;
            write(host, this);
        }

        public void beginBulk() { bulk = true; }

        public void endBulk() {
            bulk = false;
            write(host, this);
        }

        public void cancelBulk() { bulk = false; }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return isVoxelItem(stack);
        }

        /** Adds voxels of one type, stacking up to the item's max. Returns how many fit. */
        public int add(int voxelId, int amount) {
            ItemStack proto = Voxels.itemFor(voxelId);
            if (proto.isEmpty() || amount <= 0) return 0;
            int max = Math.max(1, Math.min(64, proto.getMaxStackSize()));
            int remaining = amount;
            for (int i = 0; i < SLOTS && remaining > 0; i++) {
                ItemStack s = getItem(i);
                if (s.isEmpty() || !ItemStack.isSameItem(s, proto)) continue;
                int space = Math.min(max, s.getMaxStackSize()) - s.getCount();
                if (space <= 0) continue;
                int add = Math.min(space, remaining);
                s.grow(add);
                remaining -= add;
            }
            for (int i = 0; i < SLOTS && remaining > 0; i++) {
                if (!getItem(i).isEmpty()) continue;
                int add = Math.min(max, remaining);
                ItemStack s = proto.copy();
                s.setCount(add);
                setItem(i, s);
                remaining -= add;
            }
            return amount - remaining;
        }

        public int count(int voxelId) {
            ItemStack proto = Voxels.itemFor(voxelId);
            if (proto.isEmpty()) return 0;
            int total = 0;
            for (int i = 0; i < SLOTS; i++) {
                ItemStack s = getItem(i);
                if (!s.isEmpty() && ItemStack.isSameItem(s, proto)) total += s.getCount();
            }
            return total;
        }
    }

    private static boolean isVoxelItem(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem bi)) return false;
        return Voxels.idOf(bi.getBlock()) > 0;
    }

    private static void read(ItemStack host, SimpleContainer inv) {
        CompoundTag tag = host.getTag();
        if (tag == null || !tag.contains(TAG_INV, Tag.TAG_LIST)) return;
        ListTag list = tag.getList(TAG_INV, Tag.TAG_COMPOUND);
        for (int k = 0; k < list.size(); k++) {
            CompoundTag c = list.getCompound(k);
            int slot = c.getByte("Slot") & 255;
            if (slot >= SLOTS) continue;
            ItemStack s = ItemStack.of(c);
            if (!s.isEmpty()) inv.setItem(slot, s);
        }
    }

    private static void write(ItemStack host, SimpleContainer inv) {
        ListTag list = new ListTag();
        for (int slot = 0; slot < SLOTS; slot++) {
            ItemStack s = inv.getItem(slot);
            if (s.isEmpty()) continue;
            CompoundTag c = new CompoundTag();
            c.putByte("Slot", (byte) slot);
            s.save(c);
            list.add(c);
        }
        host.getOrCreateTag().put(TAG_INV, list);
    }

    /* ---------------------------------------------------------------- vacuum */

    /**
     * A directional GRAV-style tractor beam: every loose voxel inside a narrow forward cone is dragged
     * hard toward the player each pull, then swallowed by the vacuum's inventory once close enough.
     * Nothing behind or to the side of the player is touched.
     */
    private static void vacuum(ServerLevel level, ServerPlayer player, ItemStack stack) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getLookAngle().normalize();
        double reach2 = REACH_BLOCKS * REACH_BLOCKS;

        int rBlocks = (int) Math.ceil(REACH_BLOCKS) + 1;
        int pcx = (int) Math.floor(eye.x);
        int pcy = (int) Math.floor(eye.y);
        int pcz = (int) Math.floor(eye.z);
        double blockReach2 = (REACH_BLOCKS + 1.5D) * (REACH_BLOCKS + 1.5D);

        // Worst case the cone may contain a lot of cells; these caps keep one tick bounded.
        final int MAX_EXAMINE = 60_000;
        int examined = 0;

        record Cand(int x, int y, int z, int d16) {}
        List<Cand> cands = new ArrayList<>();

        outer:
        for (int bx = pcx - rBlocks; bx <= pcx + rBlocks; bx++) {
            for (int by = pcy - rBlocks; by <= pcy + rBlocks; by++) {
                for (int bz = pcz - rBlocks; bz <= pcz + rBlocks; bz++) {
                    // Cheap block-level reject before touching 4096 cells: skip boxes behind the player
                    // and boxes fully outside the reach sphere.
                    double bcx = bx + 0.5D - eye.x, bcy = by + 0.5D - eye.y, bcz = bz + 0.5D - eye.z;
                    if (bcx * bcx + bcy * bcy + bcz * bcz > blockReach2) continue;
                    if (bcx * dir.x + bcy * dir.y + bcz * dir.z < -0.6D) continue;
                    BlockPos bp = new BlockPos(bx, by, bz);
                    if (!(level.getBlockEntity(bp) instanceof com.powdercraft.block.VoxelBlockEntity vb)) continue;
                    for (int i = 0; i < vb.c.length; i++) {
                        int id = vb.c[i];
                        if (id <= 0 || !canVacuum(id)) continue;
                        if (++examined > MAX_EXAMINE) break outer;
                        int lx = i & 15, ly = (i >> 4) & 15, lz = (i >> 8) & 15;
                        int vx = (bx << 4) + lx, vy = (by << 4) + ly, vz = (bz << 4) + lz;
                        double cx = (vx + 0.5D) / 16.0D;
                        double cy = (vy + 0.5D) / 16.0D;
                        double cz = (vz + 0.5D) / 16.0D;
                        double dx = cx - eye.x, dy = cy - eye.y, dz = cz - eye.z;
                        double d2 = dx * dx + dy * dy + dz * dz;
                        if (d2 > reach2) continue;
                        double d = Math.sqrt(d2);
                        // Only matter in front of the player (a 45-degree cone).
                        if (d > 0.15D && (dx * dir.x + dy * dir.y + dz * dir.z) / d < CONE_COS) continue;
                        cands.add(new Cand(vx, vy, vz, (int) Math.round(d * 16.0D)));
                    }
                }
            }
        }
        if (cands.isEmpty()) return;
        cands.sort(Comparator.comparingInt(Cand::d16));

        // Collect everything that arrives this tick in one batch so the ItemStack NBT is written once.
        java.util.Map<Integer, Integer> gains = new java.util.HashMap<>();
        int gained = 0;
        int movedCells = 0;

        for (Cand c : cands) {
            int id = DustWorld.readVoxel(level, c.x(), c.y(), c.z());
            if (id <= 0 || !canVacuum(id)) continue;
            double cx = (c.x() + 0.5D) / 16.0D;
            double cy = (c.y() + 0.5D) / 16.0D;
            double cz = (c.z() + 0.5D) / 16.0D;
            double dx = cx - eye.x, dy = cy - eye.y, dz = cz - eye.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);

            if (d <= PICKUP_BLOCKS) {
                if (DustWorld.clearVoxel(level, c.x(), c.y(), c.z(), null)) {
                    gains.merge(id, 1, Integer::sum);
                    gained++;
                }
                continue;
            }
            if (movedCells >= MAX_PULL_MOVES) continue;
            movedCells += pullToward(level, c.x(), c.y(), c.z(), eye);
        }

        if (gained > 0) {
            Inventory inv = new Inventory(stack);
            inv.beginBulk();
            boolean any = false;
            for (var e : gains.entrySet()) {
                if (inv.add(e.getKey(), e.getValue()) > 0) any = true;
            }
            if (any) inv.endBulk(); else inv.cancelBulk();
        }

        if (gained > 0) {
            Vec3 at = eye.add(dir.scale(1.0D));
            level.playSound(null, at.x, at.y, at.z, SoundEvents.BUCKET_EMPTY,
                    SoundSource.PLAYERS, 0.7F, 1.7F);
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                    at.x, at.y, at.z, 8, 0.3D, 0.3D, 0.3D, 0.02D);
        } else if (movedCells == 0 && !player.getAbilities().instabuild) {
            player.displayClientMessage(Component.literal("Vacuum is full or there is nothing in front to take.")
                    .withStyle(ChatFormatting.GRAY), true);
        }
    }

    /**
     * Yanks one voxel a large step toward the eye in a single move, so the pull is fast without doing
     * eight sequential cell moves (which was the expensive part of the old loop). If the direct target
     * is occupied it tries a half step and then a one-cell step before giving up for this tick.
     */
    private static int pullToward(ServerLevel level, int vx, int vy, int vz, Vec3 eye) {
        int id = DustWorld.readVoxel(level, vx, vy, vz);
        if (id <= 0) return 0;
        double cx = (vx + 0.5D) / 16.0D, cy = (vy + 0.5D) / 16.0D, cz = (vz + 0.5D) / 16.0D;
        double dx = eye.x - cx, dy = eye.y - cy, dz = eye.z - cz;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < 1.0D / 16.0D) return 0;
        double ux = dx / d, uy = dy / d, uz = dz / d;

        double[] steps = {Math.min(d, PULL_BLOCKS_PER_TICK), Math.min(d, PULL_BLOCKS_PER_TICK * 0.5D), 1.0D / 16.0D};
        for (double step : steps) {
            int nx = vx + (int) Math.round(ux * step * 16.0D);
            int ny = vy + (int) Math.round(uy * step * 16.0D);
            int nz = vz + (int) Math.round(uz * step * 16.0D);
            if (nx == vx && ny == vy && nz == vz) continue;
            if (DustWorld.readVoxel(level, nx, ny, nz) != 0) continue;
            DustWorld.moveVoxel(level, vx, vy, vz, nx, ny, nz, id);
            if (DustWorld.readVoxel(level, nx, ny, nz) == id) return 1;
        }
        return 0;
    }

    private static boolean canVacuum(int id) {
        if (id <= 0) return false;
        if (Voxels.isWall(id)) return false;
        if (com.powdercraft.block.PortalManager.isPortal(id)) return false;
        return !Voxels.itemFor(id).isEmpty();
    }

    /* ---------------------------------------------------------------- tooltip */

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tip, TooltipFlag flag) {
        int total = 0;
        int types = 0;
        Inventory inv = new Inventory(stack);
        for (int i = 0; i < SLOTS; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            total += s.getCount();
            types++;
        }
        tip.add(Component.literal("Stored: " + total + " voxels in " + types + "/" + SLOTS + " slots")
                .withStyle(ChatFormatting.GRAY));
        tip.add(Component.literal("Hold right-click to vacuum voxels.").withStyle(ChatFormatting.DARK_GRAY));
        tip.add(Component.literal("Sneak + right-click to open its inventory.").withStyle(ChatFormatting.DARK_GRAY));
    }
}
