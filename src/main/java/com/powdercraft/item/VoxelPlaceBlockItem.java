package com.powdercraft.item;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.GravityAntiWellBlock;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.block.Voxels;
import com.powdercraft.client.PowdercraftFonts;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Crafted element items lay the same atomizer voxels as the wand: a solid sphere at the player's
 * set paint distance. The item is the material, so placing it consumes one item.
 */
public class VoxelPlaceBlockItem extends BlockItem {
    private final int voxelId;

    public VoxelPlaceBlockItem(Block block, Properties properties, int voxelId) {
        super(block, properties);
        this.voxelId = voxelId > 0 ? voxelId : Voxels.idOf(block);
    }

    public int voxelId() { return voxelId; }

    /** Default direct-placement scale, used until the player changes it with [ / ]. */
    public static int defaultScale() {
        return Math.max(0, PowderConfig.PLACED_VOXEL_SPHERE_RADIUS.get());
    }

    /** Current direct-placement scale for this player (the [ / ] bracket keys change it). */
    public static int elementScale(Player player) {
        if (player == null) return defaultScale();
        var data = player.getPersistentData();
        return data.contains("pcElemScale") ? data.getInt("pcElemScale") : defaultScale();
    }

    /** Per-element survival spend key, mirrored on the player so it works without the wand. */
    private String spendKey() {
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(this);
        return "pcSpend_" + (key == null ? "unknown" : key.getPath());
    }

    private int countItem(Player player) {
        int n = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(this)) n += s.getCount();
        }
        return n;
    }

    /** Survival: voxels this element can still place (100 per held item, minus what is spent). */
    private int affordable(Player player) {
        int spend = player.getPersistentData().getInt(spendKey());
        return Math.max(0, countItem(player) * PowderWandItem.ATOMIZER_PER_BLOCK - spend);
    }

    /** Survival: charge placed voxels against the 100-per-item budget, removing items as they empty. */
    private void consumeAtoms(Player player, int atoms) {
        int spend = player.getPersistentData().getInt(spendKey()) + atoms;
        while (spend >= PowderWandItem.ATOMIZER_PER_BLOCK) {
            if (!removeOneItem(player)) { spend = PowderWandItem.ATOMIZER_PER_BLOCK - 1; break; }
            spend -= PowderWandItem.ATOMIZER_PER_BLOCK;
        }
        player.getPersistentData().putInt(spendKey(), Math.max(0, spend));
    }

    private boolean removeOneItem(Player player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(this)) { s.shrink(1); return true; }
        }
        return false;
    }

    /** Placement radius for this player's current scale; single well-type elements stay 1 voxel. */
    private int elementRadius(Player player, int id) {
        boolean single = id == Voxels.WORM || id == Voxels.GRAVITY
                || id == Voxels.GPMP || id == Voxels.GRAVITON;
        return single ? 0 : Math.max(0, Math.min(8, elementScale(player)));
    }

    @Override
    public int getMaxStackSize(ItemStack stack) {
        return 127;
    }

    /**
     * Element items paint the Gravity Anti Well fishbowl exactly like the wand: the click is
     * translated into the well's 48^3 field instead of dropping voxels outside it.
     */
    private InteractionResult paintWell(ServerLevel level, ServerPlayer player,
                                        ItemStack stack, BlockHitResult hit, int id) {
        GravityAntiWellBlockEntity well = GravityAntiWellBlock.wellAt(level, hit.getBlockPos());
        if (well == null) return InteractionResult.PASS;
        int radius = elementRadius(player, id);
        int budget = player.isCreative() ? Integer.MAX_VALUE : affordable(player);
        if (budget <= 0) return InteractionResult.FAIL;
        int placed = radius == 0
                ? well.brushExact(player, hit, id, 1, 1)
                : well.brush(player, hit, id, radius, 1.0F, level.getRandom(), budget);
        if (placed <= 0) return InteractionResult.FAIL;
        if (!player.isCreative()) consumeAtoms(player, placed);
        return InteractionResult.CONSUME;
    }

    /** Find the well under the crosshair even when its ray target is small. */
    private static BlockHitResult wellHit(ServerLevel level, Player player, int distance) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(Math.max(1, distance)));
        BlockHitResult outline = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, player));
        BlockHitResult collider = level.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player));
        BlockHitResult best = null;
        if (outline.getType() == HitResult.Type.BLOCK
                && GravityAntiWellBlock.wellAt(level, outline.getBlockPos()) != null) {
            best = outline;
        }
        if (collider.getType() == HitResult.Type.BLOCK
                && GravityAntiWellBlock.wellAt(level, collider.getBlockPos()) != null
                && (best == null
                    || collider.getLocation().distanceToSqr(eye) < best.getLocation().distanceToSqr(eye))) {
            best = collider;
        }
        return best;
    }

    /** Let a fire-type element light an osmium frame instead of placing a particle beside it. */
    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (Voxels.isFireElement(voxelId)
                && context.getLevel().getBlockState(context.getClickedPos()).is(ModBlocks.OSMIUM.get())) {
            return InteractionResult.PASS;
        }
        if (!(context.getLevel() instanceof ServerLevel level) || voxelId <= 0) {
            return InteractionResult.PASS;
        }
        // UseOnContext.getHitResult() is protected outside the item contract, so rebuild the ray hit
        // from its public click data; the well brush needs the exact location and face.
        BlockHitResult hit = new BlockHitResult(context.getClickLocation(), context.getClickedFace(),
                context.getClickedPos(), false);
        if (context.getPlayer() instanceof ServerPlayer serverPlayer) {
            InteractionResult result = paintWell(level, serverPlayer,
                    context.getItemInHand(), hit, voxelId);
            if (result != InteractionResult.PASS) return result;
        }
        Player player = context.getPlayer();
        int radius = elementRadius(player, voxelId);
        Vec3 normal = Vec3.atLowerCornerOf(context.getClickedFace().getNormal());
        // Push the whole globe into free space; centring on the face left a half-sphere inside the wall.
        Vec3 loc = context.getClickLocation().add(normal.scale((radius + 0.5D) / 16.0D));
        int placed;
        if (player instanceof ServerPlayer sp && !sp.isCreative()) {
            int afford = affordable(sp);
            if (afford <= 0) return InteractionResult.FAIL;
            placed = DustWorld.brush(level, loc, radius, voxelId, 1.0F, level.getRandom(), afford, sp);
            if (placed > 0) consumeAtoms(sp, placed);
        } else {
            placed = DustWorld.sphere(level, (int) Math.floor(loc.x * 16.0D),
                    (int) Math.floor(loc.y * 16.0D), (int) Math.floor(loc.z * 16.0D), radius, voxelId, null);
        }
        return placed > 0 ? InteractionResult.CONSUME : InteractionResult.FAIL;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(level instanceof ServerLevel server) || voxelId <= 0) {
            return InteractionResultHolder.pass(stack);
        }
        int distance = wandDistance(player);
        if (player instanceof ServerPlayer serverPlayer) {
            BlockHitResult wellHit = wellHit(server, player, distance);
            if (wellHit != null) {
                InteractionResult result = paintWell(server, serverPlayer, stack, wellHit, voxelId);
                if (result == InteractionResult.CONSUME) return InteractionResultHolder.consume(stack);
                if (result == InteractionResult.FAIL) return InteractionResultHolder.fail(stack);
            }
        }
        int radius = elementRadius(player, voxelId);
        Vec3 target = targetVoxel(server, player, distance, radius);
        if (target == null) return InteractionResultHolder.pass(stack);
        int placed;
        if (player instanceof ServerPlayer sp && !sp.isCreative()) {
            int afford = affordable(sp);
            if (afford <= 0) return InteractionResultHolder.fail(stack);
            placed = DustWorld.brush(server, target, radius, voxelId, 1.0F, server.getRandom(), afford, sp);
            if (placed > 0) consumeAtoms(sp, placed);
        } else {
            placed = DustWorld.sphere(server, (int) Math.floor(target.x * 16.0D),
                    (int) Math.floor(target.y * 16.0D), (int) Math.floor(target.z * 16.0D), radius, voxelId, null);
        }
        return placed > 0 ? InteractionResultHolder.consume(stack) : InteractionResultHolder.pass(stack);
    }

    /** Show the physical numbers behind this element so weight is visible outside the wand picker. */
    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        if (voxelId <= 0) return;
        tooltip.add(PowdercraftFonts.text("Kind: " + Voxels.kind(voxelId)
                        + "  wt " + Voxels.weight(voxelId)
                        + "  sink " + Voxels.sinkWeight(voxelId)
                        + "  dens " + Voxels.density(voxelId)
                        + "  base " + (int) Voxels.baseTemp(voxelId) + "C")
                .withStyle(ChatFormatting.DARK_AQUA));
        tooltip.add(PowdercraftFonts.text("Hold P to inspect").withStyle(ChatFormatting.LIGHT_PURPLE));
    }

    private static int sphereRadius() {
        return Math.max(0, PowderConfig.PLACED_VOXEL_SPHERE_RADIUS.get());
    }

    /** GRAV sources land as one well so the aimed pocket stays usable for later voxels. */
    private static int placementRadius(int id) {
        boolean single = id == Voxels.WORM || id == Voxels.GRAVITY
                || id == Voxels.GPMP || id == Voxels.GRAVITON;
        return single ? 0 : sphereRadius();
    }

    /** Uses the wand's stored distance when one is being carried; otherwise a comfortable 3 blocks. */
    private static int wandDistance(Player player) {
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack held = player.getItemInHand(hand);
            if (held.getItem() instanceof PowderWandItem) {
                int distance = PowderWandItem.distance(held);
                return distance > 0 ? distance : 3;
            }
        }
        return 3;
    }

    /** Marches from the interaction eye to the stored range and places in front of the first pile. */
    private static Vec3 targetVoxel(ServerLevel level, Player player, int distance, int radius) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(distance));
        int[] surface = DustWorld.surfaceAlongRay(level, eye, end);
        if (surface != null) {
            // The surface cell is the last empty voxel before the pile; step back by one radius plus
            // half a cell so the sphere sits in front of it instead of being half buried.
            return DustWorld.voxelCentre(surface).subtract(player.getLookAngle()
                    .scale((radius + 0.5D) / 16.0D));
        }
        return end;
    }

    /** Places a solid atomizer sphere around one voxel with no random density. */
    public static boolean placeSphere(ServerLevel level, int vx, int vy, int vz, int id) {
        int radius = placementRadius(id);
        return DustWorld.sphere(level, vx, vy, vz, radius, id, null) > 0;
    }

    /** Legacy name kept for dispenser callers; now lays the same sphere. */
    public static boolean placeCluster(ServerLevel level, int vx, int vy, int vz, int id) {
        return placeSphere(level, vx, vy, vz, id);
    }
}
