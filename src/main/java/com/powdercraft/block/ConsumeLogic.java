package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.event.ShrinkEffects;
import com.powdercraft.item.VoxelBottleItem;
import com.powdercraft.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared server-side logic for eating loose voxels. Dust blocks and sealed chambers both hold
 * {@link VoxelBlockEntity} voxels, so the picker and consumption rules work for both. Every non-air
 * element is edible: mundane ones feed slightly, while each element carries its own assigned effect.
 */
public final class ConsumeLogic {
    public record Entry(int id, String label, int count) {}

    private record Potion(MobEffect effect, int amplifier, float damage, boolean shrink,
                          MobEffect effect2, int amplifier2) {
        Potion(MobEffect effect, int amplifier, float damage, boolean shrink) {
            this(effect, amplifier, damage, shrink, null, 0);
        }
    }

    private ConsumeLogic() {}

    /** The well is a single block that owns its field; a dust block owns its own field. */
    private static BlockPos fieldPos(Level level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return state.getBlock() instanceof GravityAntiWellBlock
                ? GravityAntiWellBlock.primaryPos(state, pos) : pos;
    }

    /** All elements actually present in this field, so the UI has no hard-coded edible whitelist. */
    public static List<Entry> options(Level level, BlockPos pos) {
        List<Entry> out = new ArrayList<>();
        if (level == null) return out;
        pos = fieldPos(level, pos);
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return out;
        int[] counts = new int[Voxels.count() + 1];
        for (short b : be.c) {
            int id = b;
            if (id > 0 && id < counts.length) counts[id]++;
        }
        for (int id = 1; id < counts.length; id++) {
            if (counts[id] > 0) out.add(new Entry(id, label(id), counts[id]));
        }
        return out;
    }

    /** Readable label for every registered voxel element. */
    public static String label(int id) {
        if (id <= 0 || id >= Voxels.count()) return "Unknown grain";
        if (id == Voxels.GRAVITY) return "Graviton";   // display names are swapped from internal ids
        if (id == Voxels.GRAVITON) return "Gravity";
        String raw = Voxels.name(id).replace('_', ' ');
        StringBuilder out = new StringBuilder(raw.length());
        boolean capital = true;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            out.append(capital ? Character.toUpperCase(ch) : ch);
            capital = ch == ' ';
        }
        return out.toString();
    }

    /** Air is the only non-edible id; fire-type voxels eat as a tiny amount of damage. */
    public static boolean edible(int id) {
        return id > 0 && id < Voxels.count();
    }

    private static int food(int id) {
        if (id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.BUBBLE_WATER
                || id == Voxels.HEAVY_WATER || id == Voxels.DEUTERIUM) {
            return Math.max(0, PowderConfig.CONSUME_WATER_FOOD.get());
        }
        if (id == Voxels.GLUCOSE) return Math.max(0, PowderConfig.CONSUME_GLUCOSE_FOOD.get());
        if (isFood(id)) return Math.max(0, PowderConfig.CONSUME_GENERIC_FOOD.get() * 2);
        return Math.max(0, PowderConfig.CONSUME_GENERIC_FOOD.get());
    }

    /** Real foodstuffs restore more hunger than an arbitrary handful of matter. */
    private static boolean isFood(int id) {
        return id == Voxels.BEEF || id == Voxels.BREAD || id == Voxels.EGG || id == Voxels.HONEY
                || id == Voxels.MILK || id == Voxels.APPLE || id == Voxels.CARROT || id == Voxels.POTATO
                || id == Voxels.WHEAT || id == Voxels.PORK || id == Voxels.CHICKEN || id == Voxels.YEST
                || id == Voxels.SUGAR || id == Voxels.COOKED_YOLK;
    }

    private static float saturation(int id) {
        if (id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.BUBBLE_WATER
                || id == Voxels.HEAVY_WATER || id == Voxels.DEUTERIUM) {
            return Math.max(0.0F, PowderConfig.CONSUME_WATER_SATURATION.get().floatValue());
        }
        if (id == Voxels.GLUCOSE) {
            return Math.max(0.0F, PowderConfig.CONSUME_GLUCOSE_SATURATION.get().floatValue());
        }
        if (isFood(id)) return food(id) * 0.5F;
        return 0.0F;
    }

    /**
     * Eats up to {@code count} matching voxels from a dust field or chamber. Food and fire damage apply
     * per voxel, while the element's potion is applied once for the whole drink so its level and
     * duration can compound with the number of voxels consumed.
     */
    public static boolean consume(ServerPlayer player, BlockPos block, int id, int count) {
        if (player == null || !edible(id)) return false;
        int wanted = Math.max(1, Math.min(count, Math.max(1, PowderConfig.CONSUME_MAX_COUNT.get())));
        ServerLevel level = player.serverLevel();
        if (level.isOutsideBuildHeight(block)) return false;
        if (!player.blockPosition().closerThan(block,
                PowderConfig.CONSUME_REACH_BLOCKS.get().floatValue())) return false;
        BlockPos field = fieldPos(level, block);
        if (!(level.getBlockEntity(field) instanceof VoxelBlockEntity be)) return false;
        boolean well = level.getBlockState(block).getBlock() instanceof GravityAntiWellBlock;
        if (!(level.getBlockState(block).getBlock() instanceof DustBlock) && !well) return false;

        // The well's voxels are scaled and offset, so eat them through their own storage rather
        // than the world-grid helpers used by loose dust.
        if (well && be instanceof GravityAntiWellBlockEntity wellBe) {
            int eaten = wellBe.consume(id, wanted);
            if (eaten <= 0) return false;
            for (int i = 0; i < eaten; i++) applyImmediate(player, id);
            VoxelMining.syncField(level, field);
            applyEffects(player, id, eaten);
            finish(player, id, eaten);
            return true;
        }

        int eaten = 0;
        Set<BlockPos> touched = new HashSet<>();
        for (int i = 0; i < be.c.length && eaten < wanted; i++) {
            if ((be.c[i]) != id) continue;
            int vx = field.getX() * 16 + (i & 15);
            int vy = field.getY() * 16 + ((i >> 4) & 15);
            int vz = field.getZ() * 16 + (i >> 8);
            if (!DustWorld.clearVoxel(level, vx, vy, vz)) continue;
            touched.add(new BlockPos(vx >> 4, vy >> 4, vz >> 4));
            applyImmediate(player, id);
            eaten++;
        }
        if (eaten <= 0) return false;
        for (BlockPos p : touched) VoxelMining.syncField(level, p);
        applyEffects(player, id, eaten);
        finish(player, id, eaten);
        return true;
    }

    /** Directly consume voxels (e.g. from a bottle) without removing from a field. */
    public static void consumeDirect(ServerPlayer player, int id, int voxels) {
        if (player == null || !edible(id)) return;
        int n = Math.max(1, voxels);
        for (int i = 0; i < n; i++) applyImmediate(player, id);
        applyEffects(player, id, n);
        player.playSound(SoundEvents.GENERIC_DRINK, 0.8F, 1.0F);
        portalTeleport(player, id);
        explodeIfTnt(player, id);
        player.displayClientMessage(Component.literal("Drank " + n + " "
                + label(id) + (n == 1 ? " voxel." : " voxels.")), true);
    }

    /** Pick up voxels of the clicked type into a voxel bottle (up to a full bottle). */
    public static boolean pickupBottle(ServerPlayer player, BlockPos block, int vx, int vy, int vz) {
        if (player == null) return false;
        ServerLevel level = player.serverLevel();
        BlockPos field = fieldPos(level, block);
        if (!(level.getBlockEntity(field) instanceof VoxelBlockEntity be)) return false;
        boolean well = level.getBlockState(block).getBlock() instanceof GravityAntiWellBlock;
        int id = 0;
        if (well && be instanceof GravityAntiWellBlockEntity wellBe) {
            int[] cell = wellBe.aimCell(player);
            if (cell != null) id = wellBe.c[wellBe.idx(cell[0], cell[1], cell[2])];
        } else {
            id = DustWorld.readVoxel(level, vx, vy, vz);
        }
        if (!edible(id)) return false;
        // A voxel bottle in hand can be filled or topped up, but only with the element it already holds.
        ItemStack held = player.getMainHandItem().getItem() instanceof VoxelBottleItem
                ? player.getMainHandItem() : player.getOffhandItem();
        boolean refill = held.getItem() instanceof VoxelBottleItem;
        int had = refill ? VoxelBottleItem.voxelCount(held) : 0;
        if (refill && had > 0 && VoxelBottleItem.voxelId(held) != id) return false;
        int wanted = VoxelBottleItem.VOXELS_PER_BOTTLE - had;
        if (wanted <= 0) return false;
        int available = 0;
        for (short b : be.c) if (b == id) available++;
        if (available <= 0) return false;
        int toTake = Math.min(wanted, available);
        int taken = 0;
        if (well && be instanceof GravityAntiWellBlockEntity wellBe) {
            taken = wellBe.consume(id, toTake);
        } else {
            Set<BlockPos> touched = new HashSet<>();
            for (int i = 0; i < be.c.length && taken < toTake; i++) {
                if ((be.c[i]) != id) continue;
                int px = field.getX() * 16 + (i & 15);
                int py = field.getY() * 16 + ((i >> 4) & 15);
                int pz = field.getZ() * 16 + (i >> 8);
                if (!DustWorld.clearVoxel(level, px, py, pz)) continue;
                touched.add(new BlockPos(px >> 4, py >> 4, pz >> 4));
                taken++;
            }
            for (BlockPos p : touched) VoxelMining.syncField(level, p);
        }
        if (taken <= 0) return false;
        if (well) VoxelMining.syncField(level, field);
        if (refill && held.getCount() == 1) {
            VoxelBottleItem.fill(held, id, had + taken);
        } else {
            ItemStack bottle = VoxelBottleItem.create(ModItems.VOXEL_BOTTLE.get(), id);
            VoxelBottleItem.setCount(bottle, had + taken);
            if (refill) held.shrink(1);   // split one bottle off the stack
            if (!player.getInventory().add(bottle)) player.drop(bottle, false);
        }
        player.playSound(SoundEvents.BOTTLE_FILL, 0.8F, 1.0F);
        player.displayClientMessage(Component.literal("Bottled " + taken + " " + label(id) + " voxels."), true);
        return true;
    }

    /** Crouch-clicking raw dust eats the exact voxel under the cursor, with no GUI in between. */
    public static boolean consumeExact(ServerPlayer player, int vx, int vy, int vz) {
        if (player == null) return false;
        ServerLevel level = player.serverLevel();
        int id = DustWorld.readVoxel(level, vx, vy, vz);
        if (!edible(id)) return false;
        if (!DustWorld.clearVoxel(level, vx, vy, vz)) return false;
        VoxelMining.syncField(level, new BlockPos(vx >> 4, vy >> 4, vz >> 4));
        applyImmediate(player, id);
        applyEffects(player, id, 1);
        finish(player, id, 1);
        return true;
    }

    private static void finish(ServerPlayer player, int id, int eaten) {
        player.playSound(SoundEvents.GENERIC_EAT, 0.6F, 1.0F);
        portalTeleport(player, id);
        explodeIfTnt(player, id);
        player.displayClientMessage(Component.literal("Ate " + eaten + " "
                + label(id) + (eaten == 1 ? " grain." : " grains.")), true);
    }

    private static void portalTeleport(ServerPlayer player, int id) {
        if (!PortalManager.isPortal(id)) return;
        PortalManager.teleportToPartner(player.serverLevel(), player, id);
    }

    private static void explodeIfTnt(ServerPlayer player, int id) {
        if (id != Voxels.TNT || player == null) return;
        player.serverLevel().explode(player, player.getX(), player.getY(), player.getZ(), 3.0F, Level.ExplosionInteraction.MOB);
    }

    /** Per-voxel consequences: nutrition, fire damage and the shrink gas. */
    private static void applyImmediate(ServerPlayer player, int id) {
        player.getFoodData().eat(food(id), saturation(id));
        if (!PowderConfig.CONSUME_EFFECTS.get()) return;
        Potion potion = effectFor(id);
        if (potion.shrink && PowderConfig.CONSUME_SHRINK_EFFECT.get()) {
            ShrinkEffects.apply(player);
        }
        if (potion.damage > 0.0F) {
            player.hurt(player.level().damageSources().onFire(), potion.damage);
        }
    }

    /**
     * One potion effect per voxel type. More voxels eaten at once or in succession stack the effect.
     */
    private static void applyEffects(ServerPlayer player, int id, int voxels) {
        if (!PowderConfig.CONSUME_EFFECTS.get()) return;
        Potion potion = effectFor(id);
        if (potion.effect == null) return;
        int base = Math.max(1, (PowderConfig.CONSUME_EFFECT_TICKS.get() * 3) / 4);
        int extra = Math.max(0, voxels - 1);
        // 1 voxel = base, more voxels stack duration/amplifier modestly.
        int amp = Math.min(4, potion.amplifier + extra / 20);
        int ticks = Math.min(Math.max(1, PowderConfig.CONSUME_EFFECT_MAX_TICKS.get()), base + extra * 20);
        MobEffectInstance existing = player.getEffect(potion.effect);
        if (existing != null) {
            amp = Math.min(4, Math.max(amp, existing.getAmplifier() + Math.max(0, extra / 25)));
            ticks = Math.min(Math.max(1, PowderConfig.CONSUME_EFFECT_MAX_TICKS.get()), Math.max(ticks, existing.getDuration() + extra * 15));
        }
        player.addEffect(new MobEffectInstance(potion.effect, ticks, amp, false, false, true));
    }

    /** A secondary effect paired with each primary so large drinks read as a compound potion. */
    private static MobEffect companion(MobEffect primary) {
        if (primary == null) return null;
        if (primary == MobEffects.JUMP) return MobEffects.MOVEMENT_SPEED;
        if (primary == MobEffects.MOVEMENT_SPEED) return MobEffects.JUMP;
        if (primary == MobEffects.REGENERATION || primary == MobEffects.DAMAGE_RESISTANCE
                || primary == MobEffects.SATURATION) return MobEffects.ABSORPTION;
        if (primary == MobEffects.WATER_BREATHING || primary == MobEffects.GLOWING)
            return MobEffects.NIGHT_VISION;
        if (primary == MobEffects.NIGHT_VISION) return MobEffects.WATER_BREATHING;
        if (primary == MobEffects.DIG_SPEED) return MobEffects.LUCK;
        if (primary == MobEffects.INVISIBILITY) return MobEffects.MOVEMENT_SPEED;
        if (primary == MobEffects.POISON || primary == MobEffects.WITHER)
            return MobEffects.MOVEMENT_SLOWDOWN;
        if (primary == MobEffects.LEVITATION) return MobEffects.SLOW_FALLING;
        if (primary == MobEffects.MOVEMENT_SLOWDOWN) return MobEffects.DAMAGE_RESISTANCE;
        return MobEffects.REGENERATION;
    }

    /** Potion effect for a voxel bowl drink: base 3x on first drink, 1.45x per drink. */
    public static void applyBowlDrink(ServerPlayer player, int id, int drinkIndex) {
        applyBowlDrink(player, id, drinkIndex, 50);
    }

    public static void applyBowlDrink(ServerPlayer player, int id, int drinkIndex, int count) {
        if (!PowderConfig.CONSUME_EFFECTS.get()) return;
        if (id == Voxels.MILK) { player.removeAllEffects(); return; } // milk clears effects, like vanilla
        Potion potion = effectFor(id);
        if (potion.shrink && PowderConfig.CONSUME_SHRINK_EFFECT.get()) {
            ShrinkEffects.apply(player);
        }
        if (potion.damage > 0.0F) {
            player.hurt(player.level().damageSources().onFire(), potion.damage * Math.max(1, count / 50.0F));
        }
        explodeIfTnt(player, id);
        if (potion.effect == null) return;
        int base = Math.max(1, (PowderConfig.CONSUME_EFFECT_TICKS.get() * 3) / 4);
        double mult = 3.0D * Math.pow(1.45D, Math.max(0, Math.min(20, drinkIndex)));
        double scale = Math.max(0.2D, Math.min(1.0D, count / 50.0D));
        int ticks = Math.min(Math.max(1, PowderConfig.CONSUME_EFFECT_MAX_TICKS.get()), (int) (base * mult * scale));
        player.addEffect(new MobEffectInstance(potion.effect, ticks, potion.amplifier, false, false, true));
        if (potion.effect2 != null) {
            player.addEffect(new MobEffectInstance(potion.effect2, ticks, potion.amplifier2, false, false, true));
        }
    }

    public static int effectColor(int id) {
        Potion p = effectFor(id);
        if (p.effect == null) return 0x8855CC;
        return p.effect.getColor();
    }

    /** Short human-readable drink effect for the inspect screen. */
    public static String effectLabel(int id) {
        Potion p = effectFor(id);
        if (p.shrink) return "Shrink";
        if (p.effect == null) return p.damage > 0.0F ? "fire damage (no potion)" : "none";
        String label = p.effect.getDisplayName().getString() + " " + (p.amplifier + 1);
        if (p.effect2 != null) label += " + " + p.effect2.getDisplayName().getString() + " " + (p.amplifier2 + 1);
        return label;
    }

    /** Every element has an assigned effect with logic; some are harmful, some helpful, some none. */
    private static Potion effectFor(int id) {
        // Fire/heat: burn damage, no potion
        if (Voxels.isFireElement(id) || id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT
                || id == Voxels.PLASMA || id == Voxels.SPRK || id == Voxels.EMBR
                || id == Voxels.MOLTEN_IRON || id == Voxels.MOLTEN_COPPER || id == Voxels.MOLTEN_GOLD
                || id == Voxels.MOLTEN_TUNGSTEN || id == Voxels.MOLTEN_QUARTZ
                || id == Voxels.MOLTEN_CLAY || id == Voxels.MOLTEN_CERAMIC
                || id == Voxels.MOLTEN_ALUMINUM || id == Voxels.MOLTEN_TIN || id == Voxels.MOLTEN_LEAD
                || id == Voxels.MOLTEN_ZINC || id == Voxels.MOLTEN_SILVER || id == Voxels.MOLTEN_SALT
                || id == Voxels.BMTL || id == Voxels.FIREWORKS_POWDER) {
            float damage = Math.max(0.0F, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue());
            return new Potion(null, 0, damage, false);
        }
        if (id == Voxels.SHRINK) return new Potion(null, 0, 0.0F, true);
        if (id == Voxels.VOID) return new Potion(MobEffects.WITHER, 3, 0.0F, false);
        if (id == Voxels.ANTIMATTER) return new Potion(MobEffects.HARM, 9, 0.0F, false); // Instant Damage X: you do not survive it

        // Gravity / space
        if (id == Voxels.GRAVITY) return new Potion(MobEffects.LEVITATION, 1, 0.0F, false); // gravity reverse
        if (id == Voxels.GRAVITON) return new Potion(MobEffects.LEVITATION, 2, 0.0F, false);
        if (id == Voxels.GPMP) return new Potion(MobEffects.SLOW_FALLING, 1, 0.0F, false);
        if (id == Voxels.GRAVITY_BOMB) return new Potion(MobEffects.LEVITATION, 3, 0.0F, false);
        if (id == Voxels.WARP) return new Potion(MobEffects.BLINDNESS, 0, 0.0F, false);

        // Water / cold
        if (id == Voxels.WATER_ELEMENT) return new Potion(MobEffects.WATER_BREATHING, 0, 0.0F, false);
        if (id == Voxels.DISTILLED_WATER) return new Potion(MobEffects.DOLPHINS_GRACE, 0, 0.0F, false);
        if (id == Voxels.BUBBLE_WATER) return new Potion(MobEffects.CONDUIT_POWER, 0, 0.0F, false);
        if (id == Voxels.HEAVY_WATER) return new Potion(MobEffects.DAMAGE_RESISTANCE, 0, 0.0F, false);
        if (id == Voxels.DEUTERIUM) return new Potion(MobEffects.NIGHT_VISION, 0, 0.0F, false);
        if (id == Voxels.TRITIUM) return new Potion(MobEffects.GLOWING, 1, 0.0F, false, MobEffects.WITHER, 0);
        if (id == Voxels.ICE) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 1, 0.0F, false);
        if (id == Voxels.SNOW) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.RIME) return new Potion(MobEffects.DIG_SLOWDOWN, 1, 0.0F, false);
        if (id == Voxels.DRY_ICE) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 2, 0.0F, false);
        if (id == Voxels.NICE) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 1, 0.0F, false);
        if (id == Voxels.LN2) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 3, 0.0F, false);
        if (id == Voxels.SALTWATER) return new Potion(MobEffects.HUNGER, 1, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 0);
        if (id == Voxels.FOG) return new Potion(MobEffects.INVISIBILITY, 0, 0.0F, false);
        if (id == Voxels.STEAM) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.BLINDNESS, 0);
        if (id == Voxels.BOYLE) return new Potion(MobEffects.SLOW_FALLING, 1, 0.0F, false);
        if (id == Voxels.RFRG) return new Potion(MobEffects.DIG_SPEED, 1, 0.0F, false);

        // Poisons / radiation / biohazard
        if (id == Voxels.POISON_GAS) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.ACID) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.CAUS) return new Potion(MobEffects.WITHER, 2, 0.0F, false);
        if (id == Voxels.VIRUS) return new Potion(MobEffects.CONFUSION, 1, 0.0F, false);
        if (id == Voxels.FALLOUT) return new Potion(MobEffects.WITHER, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.RAD_STEAM) return new Potion(MobEffects.HARM, 0, 0.0F, false, MobEffects.WITHER, 0);
        if (id == Voxels.ISOTOPE) return new Potion(MobEffects.HUNGER, 2, 0.0F, false);
        if (id == Voxels.URANIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false);
        if (id == Voxels.PLUTONIUM) return new Potion(MobEffects.WITHER, 2, 0.0F, false, MobEffects.WEAKNESS, 2);
        if (id == Voxels.POLONIUM) return new Potion(MobEffects.WITHER, 3, 0.0F, false, MobEffects.POISON, 2);
        if (id == Voxels.THORIUM) return new Potion(MobEffects.WITHER, 0, 0.0F, false, MobEffects.WEAKNESS, 0);

        // Life / organic
        if (id == Voxels.BLOOD) return new Potion(MobEffects.REGENERATION, 1, 0.0F, false);
        if (id == Voxels.WORM) return new Potion(MobEffects.HUNGER, 0, 0.0F, false);
        if (id == Voxels.WORM_BODY) return new Potion(MobEffects.HUNGER, 1, 0.0F, false);
        if (id == Voxels.WORM_TAIL) return new Potion(MobEffects.DIG_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.ANT) return new Potion(MobEffects.DIG_SPEED, 0, 0.0F, false);
        if (id == Voxels.ANT_BODY) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false);
        if (id == Voxels.ANT_TAIL) return new Potion(MobEffects.POISON, 0, 0.0F, false);
        if (id == Voxels.GLUCOSE) return new Potion(MobEffects.SATURATION, 1, 0.0F, false);
        if (id == Voxels.YEST) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.HUNGER, 0);
        if (id == Voxels.PLANT) return new Potion(MobEffects.REGENERATION, 0, 0.0F, false);
        if (id == Voxels.VINE) return new Potion(MobEffects.JUMP, 0, 0.0F, false);
        if (id == Voxels.LEAF || id == Voxels.LEAF_BIRCH || id == Voxels.LEAF_SPRUCE) return new Potion(MobEffects.SLOW_FALLING, 0, 0.0F, false);
        if (id == Voxels.SEED || id == Voxels.SEED_BIRCH || id == Voxels.SEED_SPRUCE || id == Voxels.ACORN) return new Potion(MobEffects.LUCK, 0, 0.0F, false);
        if (id == Voxels.MUSHROOM || id == Voxels.MUSHROOM_CAP) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.MYCELIUM) return new Potion(MobEffects.NIGHT_VISION, 0, 0.0F, false);
        if (id == Voxels.GOO_SLIME) return new Potion(MobEffects.JUMP, 2, 0.0F, false);

        // Gases / energy particles
        if (id == Voxels.OXYGEN) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false, MobEffects.POISON, 0);
        if (id == Voxels.HYDROGEN) return new Potion(MobEffects.SLOW_FALLING, 0, 0.0F, false); // lifting gas
        if (id == Voxels.LIQUID_OXYGEN) return new Potion(MobEffects.HARM, 2, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 2);
        if (id == Voxels.OZONE) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0); // respiratory irritant
        if (id == Voxels.CO2) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.NEUTRON) return new Potion(MobEffects.WITHER, 0, 0.0F, false); // radiation
        if (id == Voxels.GLOW_MOTE) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);
        if (id == Voxels.ANTI_AIR) return new Potion(MobEffects.SLOW_FALLING, 1, 0.0F, false);
        if (id == Voxels.PROTON) return new Potion(MobEffects.DAMAGE_BOOST, 0, 0.0F, false);
        if (id == Voxels.ELECTRON) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false, MobEffects.HARM, 0);
        if (id == Voxels.PHOTON) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);
        if (id == Voxels.BLUE_PHOTON) return new Potion(MobEffects.NIGHT_VISION, 1, 0.0F, false);
        if (id == Voxels.RED_PHOTON) return new Potion(MobEffects.FIRE_RESISTANCE, 0, 0.0F, false);
        if (id == Voxels.NOBLE_GAS) return new Potion(MobEffects.INVISIBILITY, 1, 0.0F, false);

        // Explosives
        if (id == Voxels.GUNPOWDER) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0);
        if (id == Voxels.NITROGLYCERIN) return new Potion(MobEffects.HARM, 0, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.C4) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.TNT) return new Potion(MobEffects.DAMAGE_BOOST, 1, 0.0F, false);
        if (id == Voxels.BOMB) return new Potion(MobEffects.FIRE_RESISTANCE, 0, 0.0F, false);
        if (id == Voxels.ANAR) return new Potion(MobEffects.MOVEMENT_SPEED, 2, 0.0F, false);

        // Metals / minerals
        if (id == Voxels.IRON) return new Potion(MobEffects.DAMAGE_BOOST, 0, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.STEEL) return new Potion(MobEffects.DAMAGE_RESISTANCE, 1, 0.0F, false, MobEffects.HARM, 0);
        if (id == Voxels.COPPER) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.POISON, 0);
        if (id == Voxels.GOLD) return new Potion(MobEffects.ABSORPTION, 1, 0.0F, false);
        if (id == Voxels.TIN) return new Potion(MobEffects.HUNGER, 0, 0.0F, false);
        if (id == Voxels.TUNGSTEN) return new Potion(MobEffects.DAMAGE_RESISTANCE, 2, 0.0F, false);
        if (id == Voxels.OSMIUM) return new Potion(null, 0, 0.0F, false); // bulk metal inert; the oxide is POISON_GAS
        if (id == Voxels.ALUMINUM) return new Potion(MobEffects.HARM, 0, 0.0F, false); // foil-on-a-filling zap; otherwise inert
        if (id == Voxels.MERCURY) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.VIBRANIUM) return new Potion(MobEffects.ABSORPTION, 3, 0.0F, false);
        if (id == Voxels.BROKEN_VIBRANIUM) return new Potion(MobEffects.ABSORPTION, 0, 0.0F, false);
        if (id == Voxels.DMND) return new Potion(MobEffects.LUCK, 2, 0.0F, false);
        if (id == Voxels.QUARTZ) return new Potion(MobEffects.NIGHT_VISION, 0, 0.0F, false);
        if (id == Voxels.GLASS) return new Potion(null, 0, 0.0F, false);
        if (id == Voxels.REFINED_OBSIDIAN) return new Potion(MobEffects.FIRE_RESISTANCE, 1, 0.0F, false);

        // Powders / earth
        if (id == Voxels.SAND_ELEMENT) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.DIRT) return new Potion(MobEffects.HUNGER, 0, 0.0F, false);
        if (id == Voxels.CLAY) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.STONE) return new Potion(MobEffects.DAMAGE_RESISTANCE, 0, 0.0F, false);
        if (id == Voxels.SALT) return new Potion(MobEffects.HUNGER, 0, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 0);
        if (id == Voxels.SAWDUST) return new Potion(MobEffects.DIG_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.COAL_DUST) return new Potion(MobEffects.BLINDNESS, 1, 0.0F, false, MobEffects.HUNGER, 0);
        if (id == Voxels.RUST_POWDER) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0);

        // Utility / weird
        if (id == Voxels.SMOKE) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.SOAP) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.HUNGER, 0);
        if (id == Voxels.SPONGE) return new Potion(MobEffects.WATER_BREATHING, 0, 0.0F, false);
        if (id == Voxels.GEL) return new Potion(MobEffects.HUNGER, 0, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 0);
        if (id == Voxels.GLOWSTONE) return new Potion(MobEffects.GLOWING, 1, 0.0F, false);
        if (id == Voxels.GLOW) return new Potion(MobEffects.NIGHT_VISION, 1, 0.0F, false);
        if (id == Voxels.REDSTONE) return new Potion(MobEffects.DIG_SPEED, 1, 0.0F, false);
        if (id == Voxels.EXOTIC) return new Potion(MobEffects.LEVITATION, 0, 0.0F, false);
        if (id == Voxels.EXOTIC_GRAY) return new Potion(MobEffects.SLOW_FALLING, 1, 0.0F, false);
        if (id == Voxels.CLONE_STATIC) return new Potion(MobEffects.HERO_OF_THE_VILLAGE, 0, 0.0F, false);
        if (id == Voxels.HEATER) return new Potion(MobEffects.FIRE_RESISTANCE, 0, 0.0F, false);

        // Filling the gaps that used to fall through to the generic kind defaults.
        if (id == Voxels.FISH) return new Potion(MobEffects.SATURATION, 0, 0.0F, false);
        if (id == Voxels.BIRD) return new Potion(MobEffects.SLOW_FALLING, 0, 0.0F, false);
        if (id == Voxels.WAX) return new Potion(MobEffects.HUNGER, 0, 0.0F, false);
        if (id == Voxels.SPEED_GEL) return new Potion(MobEffects.MOVEMENT_SPEED, 1, 0.0F, false);
        if (id == Voxels.BOUNCE_GEL) return new Potion(MobEffects.JUMP, 2, 0.0F, false);
        if (id == Voxels.SLIME_GEL) return new Potion(MobEffects.JUMP, 1, 0.0F, false);
        if (id == Voxels.ADHESION_GEL) return new Potion(MobEffects.SLOW_FALLING, 1, 0.0F, false);
        if (id == Voxels.REFLECTION_GEL) return new Potion(MobEffects.NIGHT_VISION, 0, 0.0F, false);
        if (id == Voxels.FERROFLUID) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.DUSTY) return new Potion(MobEffects.BLINDNESS, 0, 0.0F, false);
        if (id == Voxels.DEUT_COND) return new Potion(MobEffects.DIG_SLOWDOWN, 2, 0.0F, false);
        if (id == Voxels.TRITIUM_COND) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);

        // Periodic-table additions: effects follow each element's real biological role.
        if (id == Voxels.MAGNESIUM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.BORON) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0);
        if (id == Voxels.PHOSPHORUS) return new Potion(MobEffects.POISON, 2, 0.0F, false, MobEffects.WITHER, 1);
        if (id == Voxels.SULFUR) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 0);
        if (id == Voxels.CHLORINE) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.POTASSIUM) return new Potion(MobEffects.HARM, 1, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue(), false, MobEffects.WEAKNESS, 2);
        if (id == Voxels.CALCIUM) return new Potion(MobEffects.HARM, 0, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.ZINC) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0);
        if (id == Voxels.SILVER) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 0, 0.0F, false, MobEffects.GLOWING, 0);
        if (id == Voxels.LEAD) return new Potion(MobEffects.WEAKNESS, 1, 0.0F, false, MobEffects.DIG_SLOWDOWN, 1);
        if (id == Voxels.IODINE) return new Potion(MobEffects.HARM, 0, 0.0F, false, MobEffects.CONFUSION, 0);

        // List batch: compounds, Chemistry-II salts, and the periodic-table gaps.
        if (id == Voxels.WOOD) return new Potion(MobEffects.DIG_SLOWDOWN, 0, 0.0F, false, MobEffects.HARM, 0);
        if (id == Voxels.THERMITE) return new Potion(MobEffects.DIG_SLOWDOWN, 0, 0.0F, false);
        if (id == Voxels.FUSE) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.OIL) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.HUNGER, 1);
        if (id == Voxels.NAPALM) return new Potion(MobEffects.CONFUSION, 0, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue(), false, MobEffects.POISON, 0);
        if (id == Voxels.BASE) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.SULFURIC_ACID) return new Potion(MobEffects.HARM, 2, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.NITRIC_ACID) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.NITROGEN_DIOXIDE) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.COPPER_NITRATE) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.HYDROGEN_PEROXIDE) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.HARM, 1);
        if (id == Voxels.IODIDE) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false, MobEffects.WEAKNESS, 0);
        if (id == Voxels.FOAM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.HUNGER, 0);
        if (id == Voxels.BAKING_SODA) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.VINEGAR) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false);
        if (id == Voxels.SODIUM_ACETATE || id == Voxels.SODIUM_ACETATE_SOLID) return new Potion(null, 0, 0.0F, false);
        if (id == Voxels.SUGAR) return new Potion(MobEffects.MOVEMENT_SPEED, 0, 0.0F, false, MobEffects.SATURATION, 0);
        if (id == Voxels.YOLK) return new Potion(MobEffects.SATURATION, 0, 0.0F, false);
        // Cooked food is richer: cooked yolk gives a stronger meal than raw.
        if (id == Voxels.COOKED_YOLK) return new Potion(MobEffects.SATURATION, 1, 0.0F, false, MobEffects.REGENERATION, 0);
        if (id == Voxels.MERCURY_VAPOR) return new Potion(MobEffects.WEAKNESS, 2, 0.0F, false, MobEffects.DIG_SLOWDOWN, 2);
        if (id == Voxels.SOLID_MERCURY) return new Potion(MobEffects.MOVEMENT_SLOWDOWN, 1, 0.0F, false, MobEffects.POISON, 1);
        if (id == Voxels.COPPER_SULFATE) return new Potion(MobEffects.POISON, 2, 0.0F, false, MobEffects.CONFUSION, 1);
        if (id == Voxels.SILVER_NITRATE) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.POISON, 0);
        if (id == Voxels.IRON_SULFATE) return new Potion(MobEffects.DAMAGE_BOOST, 0, 0.0F, false, MobEffects.POISON, 2);
        if (id == Voxels.ZINC_SULFATE) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.WEAKNESS, 0);
        if (id == Voxels.SILVER_CHLORIDE) return new Potion(null, 0, 0.0F, false); // insoluble: passes harmlessly
        if (id == Voxels.COPPER_HYDROXIDE) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.NICKEL) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 0);
        if (id == Voxels.VANADIUM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false, MobEffects.MOVEMENT_SLOWDOWN, 1);
        if (id == Voxels.GADOLINIUM) return new Potion(MobEffects.POISON, 0, 0.0F, false);
        if (id == Voxels.AMERICIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.CERIUM) return new Potion(null, 0, 0.0F, false);
        if (id == Voxels.PROTACTINIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false);
        if (id == Voxels.CESIUM) return new Potion(MobEffects.HARM, 1, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue(), false);
        if (id == Voxels.COBALT) return new Potion(MobEffects.DAMAGE_BOOST, 0, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.PROMETHIUM) return new Potion(MobEffects.WITHER, 0, 0.0F, false, MobEffects.GLOWING, 0);
        if (id == Voxels.RADIUM) return new Potion(MobEffects.WITHER, 2, 0.0F, false, MobEffects.DIG_SLOWDOWN, 1);
        if (id == Voxels.THALLIUM) return new Potion(MobEffects.POISON, 3, 0.0F, false, MobEffects.WITHER, 1);
        if (id == Voxels.BERYLLIUM) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.ACTINIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false);
        if (id == Voxels.CHROMIUM) return new Potion(MobEffects.POISON, 1, 0.0F, false);
        if (id == Voxels.TELLURIUM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.ASTATINE) return new Potion(MobEffects.WITHER, 1, 0.0F, false);
        if (id == Voxels.NEPTUNIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false);
        if (id == Voxels.YTTRIUM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.MANGANESE) return new Potion(MobEffects.DAMAGE_BOOST, 0, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.FLUORINE) return new Potion(MobEffects.HARM, 2, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue(), false, MobEffects.POISON, 2);
        if (id == Voxels.RADON) return new Potion(MobEffects.WITHER, 0, 0.0F, false);
        if (id == Voxels.CURIUM) return new Potion(MobEffects.WITHER, 2, 0.0F, false, MobEffects.GLOWING, 0);
        if (id == Voxels.TECHNETIUM) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);
        if (id == Voxels.CADMIUM) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.EINSTEINIUM) return new Potion(MobEffects.WITHER, 2, 0.0F, false);
        if (id == Voxels.GERMANIUM) return new Potion(MobEffects.WEAKNESS, 1, 0.0F, false, MobEffects.POISON, 0);
        if (id == Voxels.BROMINE) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.CONFUSION, 1);
        if (id == Voxels.STRONTIUM) return new Potion(MobEffects.HARM, 0, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.ARSENIC) return new Potion(MobEffects.POISON, 2, 0.0F, false, MobEffects.CONFUSION, 1);
        if (id == Voxels.BARIUM) return new Potion(MobEffects.POISON, 2, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.ANTIMONY) return new Potion(MobEffects.POISON, 1, 0.0F, false, MobEffects.CONFUSION, 1);
        if (id == Voxels.CALIFORNIUM) return new Potion(MobEffects.WITHER, 2, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.BERKELIUM) return new Potion(MobEffects.WITHER, 1, 0.0F, false, MobEffects.WEAKNESS, 1);
        if (id == Voxels.HELIUM) return new Potion(MobEffects.LEVITATION, 0, 0.0F, false);
        if (id == Voxels.GALLIUM) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);
        if (id == Voxels.SELENIUM) return new Potion(MobEffects.REGENERATION, 0, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.PLATINUM) return new Potion(MobEffects.CONFUSION, 0, 0.0F, false);
        if (id == Voxels.LIGH) return new Potion(MobEffects.HARM, 9, PowderConfig.CONSUME_FIRE_DAMAGE.get().floatValue(), false, MobEffects.GLOWING, 0);
        if (id == Voxels.THDR) return new Potion(MobEffects.HARM, 2, 0.0F, false, MobEffects.CONFUSION, 0);
        if (id == Voxels.DYE) return new Potion(MobEffects.GLOWING, 0, 0.0F, false);
        if (id == Voxels.CNCT) return new Potion(MobEffects.HARM, 1, 0.0F, false, MobEffects.WEAKNESS, 0);

        // Default by kind, with varied amplifiers to reduce sameness
        // Foods: a fitting effect on top of the hunger they restore.
        if (id == Voxels.HONEY || id == Voxels.APPLE) return new Potion(MobEffects.REGENERATION, 0, 0.0F, false);
        if (id == Voxels.CARROT) return new Potion(MobEffects.NIGHT_VISION, 0, 0.0F, false);
        if (id == Voxels.BEEF || id == Voxels.PORK || id == Voxels.CHICKEN) {
            return new Potion(MobEffects.SATURATION, 1, 0.0F, false);
        }
        if (isFood(id)) return new Potion(MobEffects.SATURATION, 0, 0.0F, false);
        Voxels.K kind = Voxels.kind(id);
        if (kind == Voxels.K.GAS) return new Potion(MobEffects.SLOW_FALLING, id % 2, 0.0F, false);
        if (kind == Voxels.K.LIQUID) return new Potion(MobEffects.DOLPHINS_GRACE, id % 2, 0.0F, false);
        if (kind == Voxels.K.POWDER) return new Potion(MobEffects.DIG_SPEED, id % 2, 0.0F, false);
        if (kind == Voxels.K.STATIC) return new Potion(MobEffects.DAMAGE_RESISTANCE, id % 2, 0.0F, false);
        return new Potion(null, 0, 0.0F, false);
    }
}
