package com.powdercraft.item;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.GravityAntiWellBlock;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.EnergyBlock;
import com.powdercraft.block.OsmiumPortal;
import com.powdercraft.block.Voxels;
import com.powdercraft.block.ParticleBlock;
import com.powdercraft.client.PowdercraftFonts;
import com.powdercraft.client.WandScreen;
import com.powdercraft.client.WandSelectPacket;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Supplier;

/**
 * Powder Wand v2.
 *
 * Controls:
 *   Right-click (hold)      Ã¢â‚¬â€œ spray selected element
 *   Sneak + Right-click     Ã¢â‚¬â€œ open element picker GUI
 *   Middle-click (scroll)   Ã¢â‚¬â€œ cycle element (hotkey shortcut, client-side)
 *   Spray on existing block Ã¢â‚¬â€œ erase mode replaces particles; eraser mode clears all
 *
 * Energy elements (NEUTRON, PHOTON, ELECTRON, PROTON) are fired as single-shot
 * projectiles in the direction the player is looking.
 */
public class PowderWandItem extends Item {

    private static final String TAG = "Element";
    private static final double REACH = 24.0D;

    /**
     * Flat ordered list of all placeable elements (categories grouped).
     * Index into this list is what gets stored in NBT.
     * Last virtual "index" (== elements().size()) is the ERASER.
     */
    public static List<Supplier<Block>> elements() { return WandPalette.flat(); }

    /** One block item equals this many atomizer (sprayed) voxels in survival. */
    public static final int ATOMIZER_PER_BLOCK = 100;
    private static final String SPEND_TAG = "Spend";

    /** Per-element spend key, shared with affordableAtoms. */
    private static String spendKey(net.minecraft.world.item.Item item) {
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(item);
        return SPEND_TAG + "_" + (key == null ? "unknown" : key.getPath());
    }

    /** Count of an item across the player's inventory. */
    private static int count(Player player, net.minecraft.world.item.Item item) {
        var inv = player.getInventory();
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(item)) n += s.getCount();
        }
        return n;
    }

    /** Survival: how many atomizer voxels the player can still afford for this element right now. */
    public static int affordableAtoms(Player player, ItemStack wand, Block element) {
        net.minecraft.world.item.Item item = element.asItem();
        if (item == net.minecraft.world.item.Items.AIR) return 0;
        CompoundTag tag = wand.getTag();
        int spend = tag == null ? 0 : tag.getInt(spendKey(item));
        int full = count(player, item) * ATOMIZER_PER_BLOCK;     // each held block = 100 atomizer voxels
        // total atoms remaining = everything in inventory, minus what has already been spent toward the next block
        return Math.max(0, full - spend);
    }

    /** Survival: true if the player has at least one of this element block in inventory. */
    public static boolean hasMaterial(Player player, Block element) {
        if (element == null) return true;
        return player.getInventory().contains(new ItemStack(element.asItem()));
    }

    /**
     * Survival atomizer accounting: each block spent is worth {@link #ATOMIZER_PER_BLOCK} voxels.
     * Partial spend is tracked per element on the wand; every 100 voxels removes one block from inventory.
     */
    public static void consumeAtoms(Player player, ItemStack wand, Block element, int atoms) {
        if (element == null || atoms <= 0) return;
        net.minecraft.world.item.Item item = element.asItem();
        if (item == net.minecraft.world.item.Items.AIR) return;
        CompoundTag tag = wand.getOrCreateTag();
        String key = spendKey(item);
        int spend = tag.getInt(key) + atoms;
        while (spend >= ATOMIZER_PER_BLOCK) {
            // remove one block if we have it; can't go negative in inventory
            if (removeOne(player, item)) spend -= ATOMIZER_PER_BLOCK;
            else { spend = Math.min(spend, ATOMIZER_PER_BLOCK - 1); break; }   // wait until another block arrives
        }
        tag.putInt(key, Math.max(0, spend));
    }

    /** Removes one item from the player's inventory. */
    private static boolean removeOne(Player player, net.minecraft.world.item.Item item) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(item)) { s.shrink(1); inv.setChanged(); return true; }
        }
        return false;
    }

    /** Only scaler 1 uses exact single-voxel placement; 2+ use the full brush / blob spawner. */
    public static final int EXACT_BRUSH_MAX_LEVEL = 1;

    /** Brush scaler, changed with [ and ], 1..100. */
    public static int brush(ItemStack stack) {
        int max = brushLevelMax();
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.contains("Brush")) return Math.max(1, Math.min(max, tag.getInt("Brush")));
        return Math.max(1, Math.min(max, PowderConfig.BRUSH_RADIUS.get()));
    }

    /** Surface placement mode for range 0: 1 = Paint (no stack), 2 = Spiral, 3 = Normal (default). */
    public static int surfaceMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains("SurfaceMode")) return 3;
        int mode = tag.getInt("SurfaceMode");
        return (mode >= 1 && mode <= 3) ? mode : 3;
    }

    public static int cycleSurfaceMode(ItemStack stack) {
        int next = switch (surfaceMode(stack)) {
            case 3 -> 1;
            case 1 -> 2;
            default -> 3;
        };
        stack.getOrCreateTag().putInt("SurfaceMode", next);
        return next;
    }

    private static int brushLevelMax() {
        return 100;
    }

    public static int addBrush(ItemStack stack, int delta) {
        int v = Math.max(1, Math.min(brushLevelMax(), brush(stack) + delta));
        stack.getOrCreateTag().putInt("Brush", v);
        return v;
    }

    /** Returns the exact voxel count for low scaler values, or 0 when the full globe should be used. */
    public static int exactBrushCount(int level) {
        return level <= EXACT_BRUSH_MAX_LEVEL ? Math.max(1, level) : 0;
    }

    /**
     * Radius for the normal globe curve. Scaler 0..12 is handled by {@link #exactBrushCount(int)} and
     * returns 0 here; the fast-growth curve takes over immediately above 12.
     */
    public static int brushRadius(int level) {
        int max = Math.max(8, PowderConfig.MAX_BRUSH_RADIUS.get());
        int two = Math.max(1, PowderConfig.ATOMIZER_LEVEL_TWO_RADIUS.get());
        if (level <= EXACT_BRUSH_MAX_LEVEL) return 0;

        int start = Math.max(EXACT_BRUSH_MAX_LEVEL,
                Math.min(max, PowderConfig.ATOMIZER_HIGH_LEVEL_START.get()));
        float lowScale = (float) Math.max(0.25D, PowderConfig.ATOMIZER_LEVEL_SCALE.get());
        int radius;
        if (level <= start) {
            radius = Math.round(two + (level - 2) * lowScale);
        } else {
            // Past the legacy threshold the globe keeps growing quickly instead of appearing frozen.
            int atStart = Math.round(two + (start - 2) * lowScale);
            float highScale = (float) Math.max(0.25D, PowderConfig.ATOMIZER_HIGH_LEVEL_SCALE.get());
            radius = Math.round(atStart + (level - start) * highScale);
        }
        return Math.max(two + 1, Math.min(max, radius));
    }

    /** HUD/tooltip label shared by the wand tooltip and the brush-change packet. */
    public static String brushLabel(int level) {
        return Integer.toString(Math.max(1, Math.min(brushLevelMax(), level)));
    }

    private static final int MAX_SUB_BLOBS_PER_EMISSION = 48;
    private static final int MAX_GRAV_SUB_BLOBS_PER_EMISSION = 16;

    private static double subBlobSide(int level) {
        int clamped = Math.max(1, Math.min(brushLevelMax(), level));
        return clamped <= 12 ? 1.0D : 1.0D + (clamped - 12) * 0.1D;
    }

    private static int subBlobCount(int level) {
        int clamped = Math.max(1, Math.min(brushLevelMax(), level));
        if (clamped <= 12) return clamped;
        double side = subBlobSide(clamped);
        return Math.min(MAX_SUB_BLOBS_PER_EMISSION, (int) Math.ceil(12.0D * side * side * side));
    }

    private static int spawnSubBlobs(ServerLevel level, Vec3 center, int voxelId, int brushLevel, int maxBlobs) {
        boolean gravFormation = voxelId == Voxels.GRAVITY;
        int count = Math.min(subBlobCount(brushLevel), Math.max(0, maxBlobs));
        if (gravFormation) count = Math.min(count, MAX_GRAV_SUB_BLOBS_PER_EMISSION);
        if (count == 0) return 0;

        double side = subBlobSide(brushLevel);
        // Include the entity's tiny spawn jitter and half-width so low levels stay inside one block.
        double halfBlob = 0.190D;
        double minX = center.x - side * 0.5D + halfBlob;
        double minY = center.y - side * 0.5D + halfBlob;
        double minZ = center.z - side * 0.5D + halfBlob;
        double span = Math.max(0.0D, side - halfBlob * 2.0D);
        int nx = Math.max(1, (int) Math.ceil(Math.cbrt(count)));
        int ny = Math.max(1, (int) Math.ceil(Math.sqrt((double) count / nx)));
        int nz = Math.max(1, (int) Math.ceil((double) count / (nx * ny)));
        RandomSource random = level.getRandom();
        int spawned = 0;
        boolean leaderAssigned = false;
        for (int i = 0; i < count; i++) {
            double x = center.x;
            double y = center.y;
            double z = center.z;
            if (count == 1 && gravFormation) {
                double angle = random.nextDouble() * Math.PI * 2.0D;
                double ring = 0.22D;
                x = center.x + Math.cos(angle) * ring;
                y = center.y + (random.nextDouble() - 0.5D) * 0.16D;
                z = center.z + Math.sin(angle) * ring;
            } else if (count > 1) {
                int gx = i % nx;
                int gy = (i / nx) % ny;
                int gz = i / (nx * ny);
                x = minX + ((gx + random.nextDouble()) / nx) * span;
                y = minY + ((gy + random.nextDouble()) / ny) * span;
                z = minZ + ((gz + random.nextDouble()) / nz) * span;
            }
            com.powdercraft.entity.GelBlobEntity blob = new com.powdercraft.entity.GelBlobEntity(
                    level, x, y, z, voxelId, 1);
            boolean leader = gravFormation && !leaderAssigned;
            if (gravFormation) blob.beginGravFormation(center.x, center.y, center.z, count, brushLevel, leader);
            if (level.addFreshEntity(blob)) {
                spawned++;
                if (leader) leaderAssigned = true;
            }
        }
        return spawned;
    }

    /** Blocks placed by the wand keep their registered state; Tiny World is always one block. */
    private static BlockState placementState(Block block, int level) {
        return block.defaultBlockState();
    }

    /**
     * Legacy density ramp. Both ends default to 1.0, so every globe is solid regardless of radius;
     * the threshold remains configurable only for old worlds that still rely on it.
     */
    private static float brushDensity(int radius) {
        int threshold = Math.max(1, PowderConfig.BRUSH_DENSITY_THRESHOLD.get());
        float base = Math.max(0.05F, PowderConfig.BRUSH_BASE_DENSITY.get().floatValue());
        if (radius <= threshold) return base;
        int max = Math.max(threshold + 1, Math.max(8, PowderConfig.MAX_BRUSH_RADIUS.get()));
        float k = Math.min(1.0F, (radius - threshold) / (float) (max - threshold));
        float top = Math.max(base, PowderConfig.BRUSH_DENSITY_MAX.get().floatValue());
        return base + (top - base) * k;
    }

    /** Worm heads are rare; a full-density brush used to create a crowd that each grew a worm. */
    private static float brushDensity(int radius, int vid) {
        float density = brushDensity(radius);
        return vid == Voxels.WORM
                ? Math.min(density, PowderConfig.WORM_BRUSH_DENSITY.get().floatValue()) : density;
    }

    /**
     * Cells of spray to bridge between two emissions: the distance the previous clump fell in one
     * tick (fall cap, motion passes and stream speed, spread over the step delay) times the spray
     * cadence. Capped so one spray can never lay an absurd line.
     */
    private static int streamFill() {
        int cap = Math.max(1, PowderConfig.FALL_STEP_CAP.get());
        int motion = Math.max(1, PowderConfig.MOTION_PASSES.get());
        int stream = Math.max(1, PowderConfig.STREAM_SPEED.get());
        int delay = Math.max(1, PowderConfig.PARTICLE_DELAY.get());
        int cadence = Math.max(1, PowderConfig.SPRAY_CADENCE.get());
        int perTick = (int) Math.ceil(cap * (float) motion * stream / delay * Voxels.speedScale());
        return Math.min(64, perTick * cadence);
    }

    /**
     * Outward normal of the surface that the empty cell {@code cell} is sitting in front of. Scans the
     * six neighbours for an occupied voxel and picks the one whose outward face points most directly
     * back at the player. Returns null when the cell is not touching any voxel (mid-air aim).
     */
    private static Direction voxelFaceNormal(ServerLevel level, int[] cell, Vec3 look) {
        Direction best = null;
        double bestDot = -2.0D;
        for (Direction d : Direction.values()) {
            int id = DustWorld.readVoxel(level,
                    cell[0] + d.getStepX(), cell[1] + d.getStepY(), cell[2] + d.getStepZ());
            if (id <= 0) continue;
            Direction out = d.getOpposite(); // face of that neighbour points back into our empty cell
            double dot = out.getStepX() * -look.x + out.getStepY() * -look.y + out.getStepZ() * -look.z;
            if (dot > bestDot) { bestDot = dot; best = out; }
        }
        return best;
    }

    /**
     * Mid-air paint distance in blocks. 0 means "paint whatever surface you are looking at"; 1..16
     * paints a floating blob that far in front of the player.
     */
    public static int distance(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains("Dist")) return 2;
        // -1 is the special "eggshell / cage" range; 0 paints normally on the aimed surface.
        return Math.max(-1, Math.min(16, tag.getInt("Dist")));
    }

    public static int setDistance(ItemStack stack, int value) {
        int v = Math.max(-1, Math.min(16, value));
        stack.getOrCreateTag().putInt("Dist", v);
        return v;
    }

    public PowderWandItem(Properties properties) { super(properties); }

    /* ----------------------------------------------------- NBT index helpers */

    public static int getIndex(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return Math.floorMod(tag == null ? 0 : tag.getInt(TAG), elements().size() + 1);
    }

    public static void setIndex(ItemStack stack, int idx) {
        stack.getOrCreateTag().putInt(TAG, Math.floorMod(idx, elements().size() + 1));
    }

    private static boolean isEraser(int idx) { return idx >= elements().size(); }

    private static boolean isEnergy(int idx) {
        // energy particles are now sprayed as voxels like every other element
        return false;
    }

    private static Component nameOf(int idx) {
        return isEraser(idx)
                ? Component.translatable("item.powdercraft.powder_wand.eraser")
                : elements().get(idx).get().getName();
    }

    /* ----------------------------------------------------- use */

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        if (player.isShiftKeyDown()) {
            // Open GUI on client; on server do nothing (GUI sends packet back)
            if (level.isClientSide) {
                openGui(stack);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }

        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    private static void openGui(ItemStack stack) {
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> com.powdercraft.client.ConsumeClient.openWand(getIndex(stack)));
    }

    @Override public int getUseDuration(ItemStack stack) { return 72000; }
    @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.NONE; }

    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entity, int remaining) {
        if (!level.isClientSide && entity instanceof Player player) {
            clearSpiralState(player);
        }
        super.releaseUsing(stack, level, entity, remaining);
    }

    public static void clearSpiralState(Player player) {
        CompoundTag data = player.getPersistentData();
        data.remove("pcSpiralAnchor");
        data.remove("pcSpiralNormal");
        data.remove("pcSpiralCursor");
        data.remove("pcSpiralStep");
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
        if (!(level instanceof ServerLevel serverLevel) || !(entity instanceof Player player)) return;
        int used = getUseDuration(stack) - remaining;
        int idx = getIndex(stack);
        boolean place = !isEraser(idx) && !isEnergy(idx);
        int cadence = place
                ? Math.max(1, Math.min(6, PowderConfig.SPRAY_CADENCE.get())) : 3;
        // Placement emits every `cadence` ticks (1 = every tick, so the stream is continuous);
        // erasing and energy shots keep the slower 3-tick cadence.
        if (used % cadence != 0) return;
        act(serverLevel, player, stack, used, cadence);
    }

    private void act(ServerLevel level, Player player, ItemStack stack, int used, int cadence) {
        // Counts are scaled by the cadence so the material per second is stable: at cadence 3 a
        // call writes the full globe, at cadence 1 it writes a third of it.
        float cadenceScale = cadence / 3.0F;
        boolean continuous = cadence == 1;
        // The emission slider is the fraction of a globe written per emission, whatever the
        // cadence; it used to be silently ignored whenever the cadence was above one tick.
        float emission = PowderConfig.BRUSH_EMISSION.get().floatValue();
        int idx = getIndex(stack);

        if (isEnergy(idx)) {
            fireEnergy(level, player, idx);
            return;
        }

        // --- Spray ---
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(REACH));
        BlockHitResult hit = level.clip(new ClipContext(eye, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        // A tiny player has no chamber collider, so the outline ray is the second chance to target the
        // 3x3x3 chamber. Its outline is a full box while its collision stays open for walking.
        BlockHitResult outline = level.clip(new ClipContext(eye, end,
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (outline.getType() == HitResult.Type.BLOCK
                && GravityAntiWellBlock.wellAt(level, outline.getBlockPos()) != null
                && (hit.getType() != HitResult.Type.BLOCK
                    || outline.getLocation().distanceToSqr(eye) < hit.getLocation().distanceToSqr(eye))) {
            hit = outline;
        }

        // elements are sprayed as 1/16-block voxels (machines and solids stay full blocks)
        Block selB = isEraser(idx) ? null : elements().get(idx).get();
        int vid = 0;
        if (selB != null) {
            var key = ForgeRegistries.BLOCKS.getKey(selB);
            boolean machine = key != null && ModBlocks.SOLID_IDS.contains(key.getPath());
            // The Clone Atomizer is itself a voxel, never a full placed block. Loose clone grains
            // copy the other elements that touch them, but never copy another clone.
            if (selB == ModBlocks.CLONE.get() || selB == ModBlocks.CLONE_VOXEL.get()) {
                vid = Voxels.CLONE_STATIC;
            } else {
                vid = machine ? -1 : Voxels.idOf(selB);
            }
        }

        // A fire-type element in the Atomizer lights a vanilla-glass frame just like a held fire block.
        if (vid > 0 && Voxels.isFireElement(vid) && hit.getType() == HitResult.Type.BLOCK
                && level.getBlockState(hit.getBlockPos()).is(Blocks.GLASS)) {
            Block element = elements().get(idx).get();
            if (!player.isCreative() && !hasMaterial(player, element)) return;
            if (OsmiumPortal.ignite(level, hit.getBlockPos())) {
                level.playSound(null, hit.getBlockPos(), net.minecraft.sounds.SoundEvents.PORTAL_TRIGGER,
                        net.minecraft.sounds.SoundSource.BLOCKS, 1.0F, 1.0F);
                if (!player.isCreative()) consumeAtoms(player, stack, element, 1);
                return;
            }
        }

        // spraying onto a Tiny World paints its voxels instead, at any paint distance: if the ray
        // actually hit the chamber, painting the chamber is what the player aimed at. Gating this
        // on surface mode meant any wand with a distance set silently painted nothing into the box.
        int paintDist = distance(stack);
        GravityAntiWellBlockEntity chamber = hit.getType() == HitResult.Type.BLOCK
                ? GravityAntiWellBlock.wellAt(level, hit.getBlockPos()) : null;
        if (chamber != null && (isEraser(idx) || vid > 0)) {
            int max = Integer.MAX_VALUE;
            boolean survival = !player.isCreative();
            if (survival && !isEraser(idx)) {
                if (!hasMaterial(player, selB)) return;
                max = affordableAtoms(player, stack, selB);
                if (max <= 0) return;
            }
            int exact = exactBrushCount(brush(stack));
            int placed;
            if (exact > 0) {
                placed = chamber.brushExact((net.minecraft.server.level.ServerPlayer) player, hit,
                        isEraser(idx) ? 0 : vid, exact, max);
            } else {
                int radius = Math.max(0, brushRadius(brush(stack)));
                float density = (isEraser(idx) || Voxels.isGel(vid)) ? 1.0F : brushDensity(Math.max(1, radius), vid) * emission;
                placed = chamber.brush((net.minecraft.server.level.ServerPlayer) player, hit,
                        isEraser(idx) ? 0 : vid, radius, density, level.getRandom(), max);
            }
            if (survival && !isEraser(idx) && placed > 0) consumeAtoms(player, stack, selB, placed);
            return;
        }
        // Normal powder redstone painted on the floor next to/under a carpet is targeted by the
        // regular voxel-grid painter below; DustWorld.putExact routes cells inside a carpet to a
        // grid-aligned VoxelEntity, so no special-case placement is needed here.
        if (isEraser(idx) || vid > 0) {
            Vec3 loc;
            int scaler = brush(stack);
            int exact = exactBrushCount(scaler);
            int radius = Math.max(0, brushRadius(scaler));
            double frontOffset = exact > 0 ? 0.5D / 16.0D : (radius + 0.5D) / 16.0D;
            int[] front = null;
            // Range 0 paints ON the surface you aim at: target the surface cell and restrict
            // writes to that face layer, so repeated strokes trace it instead of mounding up.
            // Bridge pieces always target the aimed surface too: their anchor is the piece
            // being aimed at, however far away it is, not a fixed distance in front of the eyes.
            boolean bridgeTarget = !isEraser(idx)
                    && (vid == Voxels.ROPE || vid == Voxels.BRIDGE_PLANK || vid == Voxels.BRIDGE_POST);
            // Aiming at a surface builds to that surface; aiming into air builds outward to
            // the usual paint distance, stretched from the nearest piece along the gaze.
            boolean bridgeSurface = bridgeTarget && hit.getType() == HitResult.Type.BLOCK;
            boolean surfaceMode = (paintDist == 0 || bridgeSurface) && !isEraser(idx) && vid > 0;
            boolean rangeZeroSurface = (paintDist == 0 && !bridgeSurface) && !isEraser(idx) && vid > 0;
            if (paintDist > 0 && !bridgeSurface) {
                // Mid-air painting: use the exact paintDist set by the distance slider.
                loc = eye.add(player.getLookAngle().scale(paintDist));
            } else {
                // Dust blocks have no collision, so the block ray flies straight through a pile. March
                // the voxel grid first and spray against the pile's surface.
                front = DustWorld.surfaceAlongRay(level, eye,
                        hit.getType() == HitResult.Type.BLOCK ? hit.getLocation() : end);
                if (front != null) {
                    // Surface mode targets the aimed cell; otherwise auto-centre on the blob for
                    // cake-pop/eggshell layering. Only empty voxels are filled either way.
                    loc = surfaceMode
                            ? DustWorld.voxelCentre(front)
                            : DustWorld.blobCenter(level, front[0], front[1], front[2], radius);
                } else if (hit.getType() == HitResult.Type.MISS) {
                    loc = end;
                } else {
                    // On a normal block face, step half a voxel out of the surface so floor()
                    // lands in the empty cell for side faces as reliably as for tops.
                    Direction fd = hit.getDirection();
                    loc = hit.getLocation().add(fd.getStepX() * 0.5D / 16.0D,
                            fd.getStepY() * 0.5D / 16.0D, fd.getStepZ() * 0.5D / 16.0D);
                }
            }
            Direction surfaceNormal = null;
            if (surfaceMode && (front != null || hit.getType() == HitResult.Type.BLOCK)) {
                if (front != null) {
                    Vec3 look = player.getLookAngle();
                    surfaceNormal = Direction.getNearest(-look.x, -look.y, -look.z);
                } else {
                    surfaceNormal = hit.getDirection();
                }
            }
            // Survival economy: you can't use a material you don't have; each block is 100 atomizer voxels.
            boolean survival = !player.isCreative();
            // Per-emission ceiling: a spray must never place millions of voxels (and stall the
            // tick) even in creative or with a huge brush radius.
            int maxVoxels = 262_144;
            if (survival && vid > 0 && !isEraser(idx)) {
                Block element = selB;
                if (!hasMaterial(player, element)) return;   // can't use the material until you have it
                // can't place more than you can pay for: each block is 100 atomizer voxels
                maxVoxels = Math.min(maxVoxels, affordableAtoms(player, stack, element));
                if (maxVoxels <= 0) return;
            }
            int placed;
            boolean subBlobMode = false;
            boolean surfacePlaced = false;
            boolean cageMode = (!isEraser(idx) && vid > 0 && front != null && paintDist < 0 && !Voxels.isWall(vid));
            boolean bitWall = !isEraser(idx) && Voxels.isBitWall(vid);
            // The exact voxel under the crosshair, used for precise bit editing and for anchoring
            // placement on the face you are actually looking at.
            int[] aimed = front != null
                    ? DustWorld.firstVoxelAlongRay(level, eye, hit.getType() == HitResult.Type.BLOCK ? hit.getLocation() : end)
                    : bridgeTarget
                            ? DustWorld.firstVoxelAlongRay(level, eye, end)
                            : null;
            boolean aimedBitWall = aimed != null
                    && Voxels.isBitWall(DustWorld.readVoxel(level, aimed[0], aimed[1], aimed[2]));
            // Precision shapes that cannot be scaled by cadence stay on the 3-tick cadence.
            if ((cageMode || bitWall) && used % 3 != 0) return;
            int exactN = Math.max(1, Math.round(exact * cadenceScale));
        if (isEraser(idx)) {
            double eraseRadius = exact > 0 ? Math.max(0.20D, exact / 32.0D) : Math.max(0.20D, radius / 16.0D);
            var box = new net.minecraft.world.phys.AABB(loc.x - eraseRadius, loc.y - eraseRadius, loc.z - eraseRadius,
                    loc.x + eraseRadius, loc.y + eraseRadius, loc.z + eraseRadius);
            for (com.powdercraft.entity.GelBlobEntity blob : level.getEntitiesOfClass(
                    com.powdercraft.entity.GelBlobEntity.class, box, entity -> !entity.isGravForming())) {
                blob.discard();
            }
        }
            if (isEraser(idx) && aimedBitWall) {
                // Precision erase: one bit at a time (no 10x10x10 cascade).
                placed = DustWorld.clearVoxel(level, aimed[0], aimed[1], aimed[2],
                        (net.minecraft.server.level.ServerPlayer) player) ? 1 : 0;
            } else if (!isEraser(idx) && vid == Voxels.BRIDGE_POST) {
                // Posts stack straight up: aiming at an existing post extends it, instead of
                // spraying a blob around the aim point.
                int count = exact > 0 ? exactN
                        : Math.max(1, Math.round((radius + 1) * cadenceScale));
                int[] basePost = aimed != null
                        && DustWorld.readVoxel(level, aimed[0], aimed[1], aimed[2]) == Voxels.BRIDGE_POST
                        ? aimed : null;
                placed = DustWorld.extendPost(level, loc, basePost, count, maxVoxels,
                        (net.minecraft.server.level.ServerPlayer) player);
            } else if (!isEraser(idx) && (vid == Voxels.ROPE || vid == Voxels.BRIDGE_PLANK)) {
                // Rope only stretches from the top of a post (enforced in DustWorld); aiming
                // at a post/plank connects straight to it, aiming elsewhere bursts outward.
                boolean aimedBridge = false;
                int[] foundPost = null;
                // Prefer the actual aimed voxel from the raycast; fall back to floor(loc) only if ray missed.
                int[] aimCell = aimed != null ? aimed
                        : new int[]{(int) Math.floor(loc.x * 16.0D), (int) Math.floor(loc.y * 16.0D),
                                (int) Math.floor(loc.z * 16.0D)};
                // Also directly check the aimed voxel itself (not just its neighbourhood)
                if (aimed != null) {
                    int nid = DustWorld.readVoxel(level, aimed[0], aimed[1], aimed[2]);
                    if (nid == Voxels.ROPE || nid == Voxels.BRIDGE_PLANK || nid == Voxels.BRIDGE_POST) {
                        aimedBridge = true;
                        if (nid == Voxels.BRIDGE_POST && foundPost == null) {
                            foundPost = new int[]{aimed[0], aimed[1], aimed[2]};
                        }
                    }
                }
                if (!aimedBridge) {
                    for (int dx = -1; dx <= 1 && !aimedBridge; dx++) {
                        for (int dy = -1; dy <= 1 && !aimedBridge; dy++) {
                            for (int dz = -1; dz <= 1 && !aimedBridge; dz++) {
                                int nid = DustWorld.readVoxel(level, aimCell[0] + dx, aimCell[1] + dy, aimCell[2] + dz);
                                aimedBridge = nid == Voxels.ROPE || nid == Voxels.BRIDGE_PLANK || nid == Voxels.BRIDGE_POST;
                                if (nid == Voxels.BRIDGE_POST && foundPost == null) {
                                    foundPost = new int[]{aimCell[0] + dx, aimCell[1] + dy, aimCell[2] + dz};
                                }
                            }
                        }
                    }
                }
                boolean connect = aimedBridge;
                int count = connect ? Integer.MAX_VALUE
                        : Math.max(8, exact > 0 ? exactN
                                : Math.max(1, Math.round((radius + 1) * cadenceScale)));
                Vec3 rayEnd = hit.getType() == HitResult.Type.BLOCK ? hit.getLocation() : end;
                // Remember the first post touched (lead anchor): aiming at the destination
                // post must not overwrite it, or the rope would build backward from there.
                int[] remembered = null;
                int[] mem = player.getPersistentData().getIntArray("pcBridgeAnchor");
                long memT = player.getPersistentData().getLong("pcBridgeAnchorT");
                long age = level.getGameTime() - memT;
                if (mem.length == 3 && age >= 0 && age < 6000
                        && DustWorld.readVoxel(level, mem[0], mem[1], mem[2]) == Voxels.BRIDGE_POST) {
                    remembered = mem;
                }
                // Keep the lead anchor only while it belongs to the span being built now. A stale
                // post from an earlier bridge must not drag the rope across the world.
                if (foundPost != null) {
                    long d2 = Long.MAX_VALUE;
                    if (remembered != null) {
                        long dx = remembered[0] - (long) foundPost[0];
                        long dy = remembered[1] - (long) foundPost[1];
                        long dz = remembered[2] - (long) foundPost[2];
                        d2 = dx * dx + dy * dy + dz * dz;
                    }
                    if (d2 > 128L * 128L) {
                        remembered = foundPost;
                        player.getPersistentData().putIntArray("pcBridgeAnchor", foundPost);
                        player.getPersistentData().putLong("pcBridgeAnchorT", level.getGameTime());
                    }
                }
                placed = DustWorld.extendBridgePiece(level, eye, rayEnd, loc, player.getLookAngle(), count,
                        exact > 0 && !connect ? 0 : radius, maxVoxels, connect,
                        vid, remembered, (net.minecraft.server.level.ServerPlayer) player);
            } else if (bitWall) {
                // Chisel-&-Bits style: point at a surface and paint a flat patch of bits there, in the
                // plane of the face you are looking at. This makes rims/walls/containers traceable
                // pixel by pixel instead of forcing a long straight line through the aim point.
                Direction normal = null;
                int tx = 0, ty = 0, tz = 0;
                if (aimedBitWall) {
                    // Anchor on the bit you are looking at: place into the empty cell on its face
                    // nearest the player. More accurate than inferring the plane from the front cell.
                    Vec3 look = player.getLookAngle();
                    Direction n = Direction.getNearest(-look.x, -look.y, -look.z);
                    int ax = aimed[0] + n.getStepX(), ay = aimed[1] + n.getStepY(), az = aimed[2] + n.getStepZ();
                    if (DustWorld.readVoxel(level, ax, ay, az) == 0) {
                        tx = ax; ty = ay; tz = az;
                        normal = n;
                    }
                }
                if (normal == null && front != null) {
                    Direction n = voxelFaceNormal(level, front, player.getLookAngle());
                    if (n != null) {
                        tx = front[0]; ty = front[1]; tz = front[2];
                        normal = n;
                    }
                }
                if (normal == null && hit.getType() == HitResult.Type.BLOCK) {
                    normal = hit.getDirection();
                    Vec3 p = hit.getLocation().add(
                            normal.getStepX() * 0.5D / 16.0D,
                            normal.getStepY() * 0.5D / 16.0D,
                            normal.getStepZ() * 0.5D / 16.0D);
                    tx = (int) Math.floor(p.x * 16.0D);
                    ty = (int) Math.floor(p.y * 16.0D);
                    tz = (int) Math.floor(p.z * 16.0D);
                }
                if (normal == null) {
                    Vec3 look = player.getLookAngle();
                    normal = Direction.getNearest(-look.x, -look.y, -look.z);
                    tx = (int) Math.floor(loc.x * 16.0D);
                    ty = (int) Math.floor(loc.y * 16.0D);
                    tz = (int) Math.floor(loc.z * 16.0D);
                }
                placed = DustWorld.brushBits(level, tx, ty, tz, normal, radius, exact, vid, maxVoxels,
                        (net.minecraft.server.level.ServerPlayer) player);
            } else if (!isEraser(idx) && Voxels.isWall(vid)) {
                int lineLen = exact > 0 ? exactN : Math.max(1, Math.round((radius * 2 + 1) * cadenceScale));
                placed = DustWorld.brushLine(level, loc, player.getLookAngle(), lineLen, vid, maxVoxels,
                        (net.minecraft.server.level.ServerPlayer) player);
            } else if (cageMode) {
                // Range -1 acts as a voxel cage around the targeted blob. Brush size = eggshell thickness.
                int thickness = Math.max(1, Math.min(8, exact > 0 ? exact : radius + 1));
                int inner = DustWorld.blobExtent(level, loc, front[0], front[1], front[2], radius);
                placed = DustWorld.brushShell(level, loc, inner, thickness, vid, maxVoxels,
                        (net.minecraft.server.level.ServerPlayer) player);
            } else if (rangeZeroSurface || surfaceNormal != null) {
                surfacePlaced = true;
                // Range 0 always places single voxels on real block surfaces (never sub-blobs, never fallback orb).
                // Mode 1: No-stack paint (only on bare solid block face, never stacks on existing voxels)
                // Mode 2: Flat spiral (anchors on block face and spirals outward flat along that face)
                // Mode 3: Normal (default single-voxel placement, can stack on voxels or blocks)
                var sp = (net.minecraft.server.level.ServerPlayer) player;
                int mode = surfaceMode(stack);
                placed = 0;

                // Exact solid-block surface cell and outward face normal (never polluted by dust ray hit).
                boolean hitBlock = hit.getType() == HitResult.Type.BLOCK;
                Direction blockNormal = hitBlock ? hit.getDirection() : null;
                int bx = 0, by = 0, bz = 0;
                if (hitBlock) {
                    Vec3 bp = hit.getLocation().add(
                            blockNormal.getStepX() * 0.5D / 16.0D,
                            blockNormal.getStepY() * 0.5D / 16.0D,
                            blockNormal.getStepZ() * 0.5D / 16.0D);
                    bx = (int) Math.floor(bp.x * 16.0D);
                    by = (int) Math.floor(bp.y * 16.0D);
                    bz = (int) Math.floor(bp.z * 16.0D);
                }

                if (mode == 1) {
                    // Mode 1: Paint on the bare solid block face only — never stack onto an existing voxel.
                    if (hitBlock && aimed == null && DustWorld.readVoxel(level, bx, by, bz) == 0) {
                        placed = DustWorld.putExact(level, bx, by, bz, vid, sp) ? 1 : 0;
                    }
                } else if (mode == 2) {
                    // Mode 2: Lock onto the initial solid block face cell for this hold and build a
                    // flat square spiral outward on that exact surface plane (never stacking/floating).
                    CompoundTag data = player.getPersistentData();
                    int[] anchor = data.getIntArray("pcSpiralAnchor");
                    int[] cursor = data.getIntArray("pcSpiralCursor");
                    Direction spiralNormal;
                    if (anchor.length == 3 && cursor.length == 6 && data.contains("pcSpiralNormal")) {
                        spiralNormal = Direction.from3DDataValue(data.getInt("pcSpiralNormal"));
                    } else if (hitBlock) {
                        anchor = new int[]{bx, by, bz};
                        spiralNormal = blockNormal;
                        // cursor = {px, pz, dx, dz, segLen, segPassed}
                        cursor = new int[]{0, 0, 1, 0, 1, 0};
                        data.putIntArray("pcSpiralAnchor", anchor);
                        data.putInt("pcSpiralNormal", spiralNormal.get3DDataValue());
                        data.putIntArray("pcSpiralCursor", cursor);
                        data.putInt("pcSpiralStep", 0);
                    } else {
                        spiralNormal = null;
                    }

                    if (spiralNormal != null) {
                        int ux = 0, uy = 0, uz = 0, vx = 0, vy = 0, vz = 0;
                        switch (spiralNormal.getAxis()) {
                            case Y -> { ux = 1; vz = 1; }
                            case X -> { uy = 1; vz = 1; }
                            case Z -> { ux = 1; vy = 1; }
                        }
                        int nx = spiralNormal.getStepX();
                        int ny = spiralNormal.getStepY();
                        int nz = spiralNormal.getStepZ();
                        // Scan outward from the anchor so any gap (including on vertical walls)
                        // is always filled cleanly in spiral order.
                        int px = 0, pz = 0, dx = 1, dz = 0, segLen = 1, segPassed = 0;
                        for (int tries = 0; tries < 1024; tries++) {
                            int sx = anchor[0] + px * ux + pz * vx;
                            int sy = anchor[1] + px * uy + pz * vy;
                            int sz = anchor[2] + px * uz + pz * vz;

                            px += dx;
                            pz += dz;
                            segPassed++;
                            if (segPassed == segLen) {
                                segPassed = 0;
                                int tmp = dx;
                                dx = -dz;
                                dz = tmp;
                                if (dz == 0) segLen++;
                            }

                            // Stay strictly on real solid block surfaces (no floating off edges, no stacking).
                            // A painted voxel is valid backing for the next spiral cell too;
                            // only air behind the target means this wall position is unsupported.
                            if (DustWorld.readVoxel(level, sx - nx, sy - ny, sz - nz) == 0) continue;
                            if (DustWorld.readVoxel(level, sx, sy, sz) == 0) {
                                placed = DustWorld.putExact(level, sx, sy, sz, vid, sp) ? 1 : 0;
                                if (placed > 0) break;
                            }
                        }
                    }
                } else {
                    // Mode 3 (default): Normal single-voxel placement on blocks or existing voxels (can stack).
                    if (front != null) {
                        placed = DustWorld.putExact(level, front[0], front[1], front[2], vid, sp) ? 1 : 0;
                    } else if (hitBlock) {
                        placed = DustWorld.putExact(level, bx, by, bz, vid, sp) ? 1 : 0;
                    }
                }
            } else if (!isEraser(idx) && vid > 0) {
                // All voxel materials use the same small, spaced cloud. The volume expands
                // after level 12; a fixed cap keeps high-level spraying bounded.
                subBlobMode = true;
                placed = spawnSubBlobs(level, loc, vid, scaler, maxVoxels);
            } else if (exact > 0) {
                placed = DustWorld.brushExact(level, loc, exactN, vid, maxVoxels,
                        (net.minecraft.server.level.ServerPlayer) player);
            } else {
                float density = (isEraser(idx) || Voxels.isGel(vid)) ? 1.0F : brushDensity(Math.max(1, radius), vid) * emission;
                placed = DustWorld.brush(level, loc, radius, vid, density,
                        level.getRandom(), maxVoxels, (net.minecraft.server.level.ServerPlayer) player);
                // Stream bridging is disabled: it wrote a dotted pillar of the painted element
                // below every blob. Falling clumps read better than stray columns.
            }
            // Never block normal placement: if the auto-centered spot is fully occupied, nudge toward the
            // player until the layer finds empty voxels to fill. (Skip for cage mode to avoid duplicate shells.)
            if (placed == 0 && !subBlobMode && !surfacePlaced && !isEraser(idx) && vid > 0 && !cageMode && !Voxels.isBitWall(vid)
                    && vid != Voxels.BRIDGE_POST && vid != Voxels.BRIDGE_PLANK && vid != Voxels.ROPE) {
                Vec3 center = (front != null) ? DustWorld.blobCenter(level, front[0], front[1], front[2], radius) : loc;
                Vec3 towardPlayer = player.getLookAngle().scale(-1.0D / 16.0D);
                for (int step = 1; step <= (radius * 2 + 8) && placed == 0; step++) {
                    Vec3 tryLoc = center.add(towardPlayer.scale(step));
                    if (exact > 0) {
                        placed = DustWorld.brushExact(level, tryLoc, exactN, vid, maxVoxels,
                                (net.minecraft.server.level.ServerPlayer) player);
                    } else {
                        placed = DustWorld.brush(level, tryLoc, radius, vid,
                                brushDensity(Math.max(1, radius), vid) * emission,
                                level.getRandom(), maxVoxels, (net.minecraft.server.level.ServerPlayer) player);
                    }
                }
            }
            if (survival && vid > 0 && !isEraser(idx) && placed > 0) {
                consumeAtoms(player, stack, selB, placed);
            }

            if (vid > 0) return;
        }
        // solids, machines and the like are placed one block at a time instead of sprayed
        if (!isEraser(idx)) {
            Block sel = elements().get(idx).get();
            boolean spray = sel instanceof ParticleBlock pb && pb.kind() != ParticleBlock.Kind.STATIC;
            if (!spray) {
                if (used % 8 == 0) {
                    BlockPos at = hit.getType() == HitResult.Type.MISS
                            ? BlockPos.containing(end) : hit.getBlockPos().relative(hit.getDirection());
                    BlockState cur = level.getBlockState(at);
                    boolean survival = !player.isCreative();
                    if (!level.isOutsideBuildHeight(at) && level.mayInteract(player, at)
                            && (cur.isAir() || cur.canBeReplaced())) {
                        // survival: you need the block, and placing it consumes one
                        if (survival && !hasMaterial(player, sel)) return;
                        if (survival && !removeOne(player, sel.asItem())) return;
                        level.setBlock(at, placementState(sel, brush(stack)), 3);
                        // Level.setBlock bypasses Block.setPlacedBy. Tiny World needs its 125-cell
                        // expansion here too, otherwise only the empty centre model is placed.
                        if (sel == ModBlocks.GRAVITY_ANTI_WELL.get()) {
                            GravityAntiWellBlock.placeChamber(level, at, level.getBlockState(at), player,
                                    new ItemStack(ModBlocks.GRAVITY_ANTI_WELL.get()));
                        }
                    }
                }
                return;
            }
        }

        BlockPos center = hit.getType() == HitResult.Type.MISS
                ? BlockPos.containing(end)
                : hit.getBlockPos().relative(hit.getDirection());

        boolean erase = isEraser(idx);
        BlockState placed = erase ? null : placementState(elements().get(idx).get(), brush(stack));

        int r = Math.max(0, PowderConfig.BRUSH_BLOCK_RADIUS.get());
        RandomSource rand = level.getRandom();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx * dx + dy * dy + dz * dz > r * r + 1) continue;
                    BlockPos p = center.offset(dx, dy, dz);
                    if (level.isOutsideBuildHeight(p) || !level.mayInteract(player, p)) continue;
                    BlockState cur = level.getBlockState(p);
                    if (erase) {
                        if (cur.getBlock() instanceof ParticleBlock || cur.getBlock() instanceof LiquidBlock)
                            level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
                    } else if (rand.nextFloat() < PowderConfig.BRUSH_BLOCK_FILL_CHANCE.get()
                            && (cur.isAir() || cur.canBeReplaced())) {
                        level.setBlock(p, placed, 3);
                    }
                }
            }
        }
    }

    /** Fire a single energy projectile block in the look direction. */
    private void fireEnergy(ServerLevel level, Player player, int idx) {
        Direction dir = Direction.getNearest(
                (float) player.getLookAngle().x,
                (float) player.getLookAngle().y,
                (float) player.getLookAngle().z);
        BlockPos spawnPos = BlockPos.containing(player.getEyePosition()).relative(dir);
        if (level.isOutsideBuildHeight(spawnPos)) return;
        BlockState cur = level.getBlockState(spawnPos);
        if (!cur.isAir() && !cur.canBeReplaced()) return;
        BlockState projectile = elements().get(idx).get().defaultBlockState()
                .setValue(BlockStateProperties.FACING, dir);
        level.setBlock(spawnPos, projectile, 3);
    }

    /* ----------------------------------------------------- tooltip */

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        int idx = getIndex(stack);
        tooltip.add(PowdercraftFonts.translate("tooltip.powdercraft.selected", nameOf(idx))
                .withStyle(ChatFormatting.GOLD));
        tooltip.add(PowdercraftFonts.text("Sneak + Right-Click: element picker").withStyle(ChatFormatting.DARK_GRAY));
    }
}
