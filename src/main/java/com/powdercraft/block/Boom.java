package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.function.Supplier;

/**
 * Explosions and ember scatter. Blasts are multi-coloured by reaction kind and ambient temperature.
 */
public final class Boom {

    public enum Kind {
        CHEMICAL(0xFF6622, 0xFFAA44, 0xFF2200, 0x3388FF),
        GUNPOWDER(0xFFCC55, 0xFFE8A0, 0xFF8800, 0xFF3344),
        THERMITE(0xFFFFFF, 0xFFE8C0, 0xFFCC80, 0xFF4422),
        NAPALM(0xFF5500, 0xFF2200, 0xFFAA33, 0x3388FF),
        FIREWORK(0xFF66FF, 0x66FFFF, 0xFFFF66, 0x33AAFF),
        NUCLEAR(0x66FF44, 0xC8FF80, 0xFFFFAA, 0x3388FF, true),
        FUSION(0x88FFFF, 0xFFFFFF, 0x66AAFF, 0xFF4466, true),
        URANIUM_BLAST(0x3CD23C, 0xA0FF70, 0x90B840, 0x3388FF, true),
        PLUTONIUM_BLAST(0x4AA8FF, 0xB0E0FF, 0x6E8B5E, 0xFF4466, true),
        POLONIUM_BLAST(0xC8FF40, 0xFFF0A0, 0xA0FF70, 0x3388FF, true),
        THORIUM_BLAST(0x6E8B5E, 0xB8D8A0, 0xD8EEFF, 0xFF4466, true),
        CRYO(0x88CCFF, 0xE0F0FF, 0x4488FF, 0xFF4466),
        ACID(0xAAFF44, 0xEEFF88, 0x66CC22, 0x3388FF),
        GRAVITY(0x4466FF, 0x88AAFF, 0xAA66FF, 0xFF4466),
        TNT(0xFF7733, 0xFFD080, 0xCC3300, 0x33AAFF),
        C4(0xFFEE88, 0xFFFFFF, 0xFFAA22, 0x44DDFF),
        NITRO(0xFF4444, 0xFFBBBB, 0xFF2200, 0x66AAFF),
        FIRE(0xFF8844, 0xFFDD88, 0xFF3300, 0x3388FF),
        LAVA(0xFF6611, 0xFFBB55, 0xCC2200, 0x55AAFF),
        STEAM(0xDDEEFF, 0xFFFFFF, 0x99CCFF, 0xFF8899),
        SMOKE_BURST(0x999999, 0xCCCCCC, 0x555555, 0xFFAA55),
        DUST(0xD8C8A0, 0xFFF2CC, 0xA09070, 0x88CCFF),
        ELECTRIC(0x88DDFF, 0xFFFFFF, 0x44AAFF, 0xFF66AA),
        PLASMA_BURST(0xFF77FF, 0xFFCCFF, 0xAA44FF, 0x66FFFF),
        VOID_BURST(0x553388, 0xAA77FF, 0x221144, 0xFF66CC),
        HOLY(0xFFF8CC, 0xFFFFFF, 0xFFE066, 0x88DDFF),
        POISON(0x88FF66, 0xCCFFAA, 0x44AA22, 0xFF66FF),
        OIL_BURST(0x665544, 0xAA9977, 0x332211, 0xFFAA44),
        WATER_BURST(0x6699FF, 0xBBDDFF, 0x2255CC, 0xFFAA88),
        ICE_BURST(0xAADDFF, 0xEEFFFF, 0x66AADD, 0xFF8899),
        METAL_BURST(0xD0D8E0, 0xFFFFFF, 0x8898AA, 0xFFAA66),
        SAND_BURST(0xF2D48A, 0xFFF3C0, 0xC8A850, 0x88CCFF),
        GLASS_BURST(0xCCEEFF, 0xFFFFFF, 0x88BBDD, 0xFFCCEE),
        WOOD_BURST(0xC89A5A, 0xFFDDAA, 0x7A4A20, 0x88FFCC),
        SLIME_BURST(0x77DD66, 0xBBFFAA, 0x338833, 0xFF88FF),
        BLOOD_BURST(0xDD3344, 0xFF8899, 0x881122, 0x88DDFF),
        ENDER_BURST(0x66FFCC, 0xBBFFEE, 0x228866, 0xFF77FF),
        REDSTONE_BURST(0xFF3333, 0xFF8888, 0xAA1111, 0x66AAFF),
        GLOWSTONE_BURST(0xFFDD66, 0xFFFFAA, 0xFFAA22, 0x88CCFF),
        COAL_BURST(0x444444, 0x888888, 0x222222, 0xFFAA55),
        DIAMOND_BURST(0x77EEFF, 0xCCFFFF, 0x33AADD, 0xFF99CC),
        EMERALD_BURST(0x66FF99, 0xBBFFCC, 0x22AA55, 0xFF88AA),
        GOLD_BURST(0xFFDD55, 0xFFF2AA, 0xCC9900, 0x88AAFF),
        COPPER_BURST(0xFF9966, 0xFFCCAA, 0xCC6633, 0x88DDFF),
        OBSIDIAN_BURST(0x553377, 0x9977BB, 0x221144, 0xFF77AA),
        QUARTZ_BURST(0xF5F0EA, 0xFFFFFF, 0xD8D0C8, 0xAADDFF),
        MAGMA_BURST(0xFF5522, 0xFFAA66, 0xAA2200, 0x55CCFF),
        FROST_BURST(0x99DDFF, 0xEEFFFF, 0x55AADD, 0xFF99AA),
        SONIC_BURST(0xCCFFFF, 0xFFFFFF, 0x88CCCC, 0xFF88CC),
        SOLAR_BURST(0xFFF2AA, 0xFFFFFF, 0xFFCC44, 0x99CCFF),
        SHADOW_BURST(0x443355, 0x776688, 0x221133, 0xFF6688),
        NEON_BURST(0x66FFEE, 0xCCFFFF, 0x22CCAA, 0xFF55CC),
        BERRY_BURST(0xFF6699, 0xFFBBDD, 0xCC2255, 0x88FFAA),
        TOXIC_BURST(0xAAFF33, 0xDDFF88, 0x669900, 0xFF66FF),
        PRISM_BURST(0xFF99CC, 0x99EEFF, 0xFFEE88, 0x88FFAA),
        STORM_BURST(0x99AADD, 0xDDEEFF, 0x556688, 0xFFEE88),
        ANTIMATTER_BURST(0xFF66FF, 0xFFAADD, 0x7722AA, 0x66FFFF),
        SUGAR_BURST(0xFFFFFF, 0xF7F0FF, 0xEEDDEE, 0xFFCCEE),
        SALT_BURST(0xF0F4FF, 0xFFFFFF, 0xCCD6EE, 0xFFEEAA),
        MUSHROOM_BURST(0xDD88AA, 0xFFCCDD, 0x884466, 0xAAFFCC),
        HONEY_BURST(0xFFCC44, 0xFFF0AA, 0xCC8800, 0xFFAA88),
        CRYSTAL_BURST(0xBBDDFF, 0xEEFFFF, 0x7799DD, 0xFFBBEE),
        IRON_BURST(0xD8D8D8, 0xFFFFFF, 0x999999, 0xFFAA77),
        CLAY_BURST(0xA0A8B8, 0xD0D8E8, 0x707888, 0xFFCC99);

        public final int baseColor;
        public final int accent;
        public final int ember;
        /** Blast pixels pulse toward this blue/red accent while they fade. */
        public final int pulseColor;
        /** Nuclear-like blasts share the hot mushroom tint without sharing one colour. */
        public final boolean nuclearLike;
        Kind(int base, int accent, int ember, int pulse) {
            this(base, accent, ember, pulse, false);
        }
        Kind(int base, int accent, int ember, int pulse, boolean nuclearLike) {
            this.baseColor = base;
            this.accent = accent;
            this.ember = ember;
            this.pulseColor = pulse;
            this.nuclearLike = nuclearLike;
        }
    }

    private Boom() {}

    private static final Direction[] DIRS = Direction.values();
    /** Shared so repeated blasts do not allocate a new colour table for every ring. */
    private static final int[] RAINBOW = {0xFF2244, 0xFF8800, 0xFFEE33, 0x33FF66, 0x3388FF,
            0xAA33FF, 0x66FF44, 0xC8FF80, 0xFFFFAA, 0x88FFFF};

    /** Blasts can reach several blocks now, but always inside the configured hard cap. */
    private static float capped(float power) {
        float scaled = power * Math.max(1.0F, PowderConfig.BLAST_RADIUS_MULTIPLIER.get().floatValue());
        return Math.max(0.1F, Math.min(scaled, PowderConfig.MAX_BLAST_RADIUS_BLOCKS.get().floatValue()));
    }

    private static float animationSpeed() {
        return PowderConfig.BLAST_ANIMATED_COLORS.get()
                ? Math.max(0.0F, PowderConfig.BLAST_COLOR_ANIM_SPEED.get().floatValue())
                : 0.0F;
    }

    /** Pre-blend the accent so the renderer only has to lerp from base to pulse and back. */
    private static int pulseTarget(int base, int accentColor, float ambientC, Kind kind) {
        int tinted = tint(accentColor, ambientC, kind);
        float mix = clamp(PowderConfig.BLAST_COLOR_PULSE_MIX.get().floatValue(), 0.0F, 1.0F);
        return blend(base, tinted, mix);
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return (r << 16) | (g << 8) | bl;
    }

    // Blasts are pure show: they never spawn item loot. The old "salvage" gunpowder piles meant a
    // runaway detonation loop produced infinite gunpowder items.

    public static void later(ServerLevel level, BlockPos pos, float power) {
        later(level, Vec3.atCenterOf(pos), power, Kind.CHEMICAL, 22.0F);
    }

    public static void later(ServerLevel level, BlockPos pos, float power, Kind kind, float ambientC) {
        later(level, Vec3.atCenterOf(pos), power, kind, ambientC);
    }

    /**
     * Schedule a blast at an exact position. Voxel reactions pass the parent voxel's sub-block centre;
     * capturing the point here keeps the deferred flash from drifting to a neighbouring block.
     */
    public static void later(ServerLevel level, Vec3 anchor, float power, Kind kind, float ambientC) {
        later(level, anchor, power, kind, ambientC, 0);
    }

    /** Same as {@link #later(ServerLevel, Vec3, float, Kind, float)} but tinted by a source element colour. */
    public static void later(ServerLevel level, Vec3 anchor, float power, Kind kind, float ambientC, int sourceRgb) {
        // A deferred full-circle spawn must not appear after the simulation has been paused.
        if (com.powdercraft.SimPause.isPaused()) return;
        final Vec3 point = anchor;
        final BlockPos block = BlockPos.containing(point);
        final float cappedPower = capped(power);
        int base = sourceRgb != 0 ? sourceRgb : kind.baseColor;
        int accent = sourceRgb != 0 ? blend(sourceRgb, 0xFFFFFF, 0.35F) : kind.accent;
        int ember = sourceRgb != 0 ? blend(sourceRgb, 0x000000, 0.20F) : kind.ember;
        final int primary = tint(base, ambientC, kind);
        final int secondary = tint(accent, ambientC, kind);
        final int tertiary = tint(ember, ambientC, kind);
        final float anim = animationSpeed();
        final int pulse = anim > 0.0F ? pulseTarget(primary, sourceRgb != 0 ? blend(sourceRgb, 0xFFFFFF, 0.55F) : kind.pulseColor, ambientC, kind) : primary;
        level.getServer().execute(() -> {
            if (com.powdercraft.SimPause.isPaused()) return;
            flash(level, block, point, primary, secondary, tertiary, pulse, cappedPower, kind, anim);
        });
    }

    public static void scatter(ServerLevel level, BlockPos pos, float power,
                               Supplier<BlockState> fragment, int fragmentCount) {
        scatter(level, pos, power, fragment, fragmentCount, Kind.CHEMICAL, 22.0F);
    }

    public static void scatter(ServerLevel level, BlockPos pos, float power,
                               Supplier<BlockState> fragment, int fragmentCount,
                               Kind kind, float ambientC) {
        if (com.powdercraft.SimPause.isPaused()) return;
        final float cappedPower = capped(power);
        final int span = Math.max(0, (int) Math.floor(cappedPower));
        final int primary = tint(kind.baseColor, ambientC, kind);
        final int secondary = tint(kind.accent, ambientC, kind);
        final int tertiary = tint(kind.ember, ambientC, kind);
        final float anim = animationSpeed();
        final int pulse = anim > 0.0F ? pulseTarget(primary, kind.pulseColor, ambientC, kind) : primary;
        level.getServer().execute(() -> {
            if (com.powdercraft.SimPause.isPaused()) return;
            flash(level, pos, primary, secondary, tertiary, pulse, cappedPower, kind, anim);
            RandomSource r = level.getRandom();
            for (int i = 0; i < fragmentCount; i++) {
                BlockPos fp = pos.offset(
                        r.nextIntBetweenInclusive(-span, span),
                        r.nextIntBetweenInclusive(0, span),
                        r.nextIntBetweenInclusive(-span, span));
                if (!level.isOutsideBuildHeight(fp) && level.getBlockState(fp).isAir()) {
                    level.setBlock(fp, fragment.get(), 3);
                }
            }
        });
    }

    public static void embers(ServerLevel level, BlockPos pos, RandomSource r, int count, BlockState ember) {
        if (com.powdercraft.SimPause.isPaused()) return;
        int span = Math.max(0, (int) Math.floor(PowderConfig.MAX_BLAST_RADIUS_BLOCKS.get()));
        for (int i = 0; i < count; i++) {
            BlockPos ep = pos.offset(
                    r.nextIntBetweenInclusive(-span, span),
                    r.nextIntBetweenInclusive(0, span),
                    r.nextIntBetweenInclusive(-span, span));
            if (!level.isOutsideBuildHeight(ep) && level.getBlockState(ep).isAir()) {
                level.setBlock(ep, ember, 3);
            }
        }
    }

    public static void replaceNeighbors(ServerLevel level, BlockPos pos,
                                        BlockState target, BlockState replacement) {
        if (com.powdercraft.SimPause.isPaused()) return;
        for (Direction d : DIRS) {
            BlockPos n = pos.relative(d);
            if (level.getBlockState(n).equals(target)) {
                level.setBlock(n, replacement, 3);
            }
        }
    }

    public static void remove(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
    }

    private static void schedule(ServerLevel level, int delay, Runnable task) {
        if (delay <= 0) {
            task.run();
            return;
        }
        level.getServer().tell(new net.minecraft.server.TickTask(level.getServer().getTickCount() + delay, () -> {
            if (!com.powdercraft.SimPause.isPaused()) task.run();
        }));
    }

    public static int tint(int base, float ambientC, Kind kind) {
        float hot = clamp((ambientC - 20.0F) / 700.0F, 0.0F, 1.6F);
        float cold = clamp((20.0F - ambientC) / 70.0F, 0.0F, 1.0F);
        int r = (base >> 16) & 0xFF;
        int g = (base >> 8) & 0xFF;
        int b = base & 0xFF;
        if (kind.nuclearLike) {
            r = (int) clamp(r + hot * 100, 0, 255);
            g = (int) clamp(g + hot * 50, 0, 255);
            b = (int) clamp(b + cold * 50 + hot * 30, 0, 255);
        } else if (kind == Kind.CRYO) {
            r = (int) clamp(r * (1.0F - hot * 0.25F), 0, 255);
            g = (int) clamp(g + cold * 40, 0, 255);
            b = (int) clamp(b + 50 + cold * 50, 0, 255);
        } else if (kind == Kind.FIREWORK) {
            r = (int) clamp(r + hot * 40, 0, 255);
            g = (int) clamp(g + hot * 40, 0, 255);
            b = (int) clamp(b + hot * 40, 0, 255);
        } else {
            r = (int) clamp(r + hot * 35 - cold * 40, 0, 255);
            g = (int) clamp(g + hot * 45 - cold * 10, 0, 255);
            b = (int) clamp(b + hot * 10 + cold * 90, 0, 255);
        }
        return (r << 16) | (g << 8) | b;
    }

    private static void flash(ServerLevel level, BlockPos pos, int primary, int secondary, int tertiary,
                              int pulse, float power, Kind kind, float anim) {
        flash(level, pos, Vec3.atCenterOf(pos), primary, secondary, tertiary, pulse, power, kind, anim);
    }

    private static void flash(ServerLevel level, BlockPos pos, Vec3 anchor, int primary, int secondary,
                              int tertiary, int pulse, float power, Kind kind, float anim) {
        // Spread particle spawning across ticks to avoid GPU spikes, keeping total counts.
        int budget = Math.max(32, PowderConfig.MAX_BLAST_PARTICLES.get());
        int b1 = budget / 3;
        int b2 = budget / 3;
        int b3 = budget - b1 - b2;
        // Physical shove is cheap and immediate.
        nudgeEntities(level, pos, anchor, power);

        schedule(level, 0, () -> {
            int used = 0;
            used += dustBurst(level, anchor, primary, pulse, power, 1.6F,
                    (int) (5 + power * 3), b1 - used, anim);
            used += dustBurst(level, anchor, secondary, pulse, power * 0.85F, 1.2F,
                    (int) (3 + power * 2), b1 - used, anim);
        });
        schedule(level, 1, () -> {
            RandomSource rr = level.getRandom();
            int used = 0;
            used += dustBurst(level, anchor, tertiary, pulse, power * 0.6F, 0.9F,
                    (int) (2 + power), b2 - used, anim);
            int rings = kind.nuclearLike ? PowderConfig.RADIOACTIVE_RAINBOW_RINGS.get() : (kind == Kind.FIREWORK ? 2 : 1);
            for (int ring = 0; ring < rings && used < b2; ring++) {
                for (int i = 0; i < RAINBOW.length && used < b2; i++) {
                    int baseCol = RAINBOW[(i + ring + rr.nextInt(RAINBOW.length)) % RAINBOW.length];
                    int nextCol = RAINBOW[(i + ring + 1 + rr.nextInt(RAINBOW.length)) % RAINBOW.length];
                    int col = tint(baseCol, kind.nuclearLike ? 900 : 250, kind);
                    int next = tint(nextCol, kind.nuclearLike ? 900 : 250, kind);
                    int count = kind.nuclearLike ? 3 : (kind == Kind.FIREWORK ? 3 : 2);
                    used += dustBurst(level, anchor, col, next,
                            power * (ring == 0 ? 0.6F : 0.9F), 0.8F, count,
                            b2 - used, anim);
                }
            }
        });
        schedule(level, 2, () -> {
            RandomSource rr = level.getRandom();
            int used = 0;
            var spark = com.powdercraft.PlusParticleOptions.animated(primary, pulse, 0.9F, 0.18F, anim);
            int sparkCount = Math.min(Math.max(0, b3 - used), 3 + (int) power);
            if (sparkCount > 0) {
                level.sendParticles(spark, anchor.x, anchor.y, anchor.z,
                        sparkCount, power * 0.5, power * 0.5, power * 0.5, 0.08);
                used += sparkCount;
            }
            if (kind == Kind.FIREWORK || power >= 1.2F) {
                int bursts = kind == Kind.FIREWORK
                        ? Math.max(1, PowderConfig.FIREWORK_BURST_COUNT.get())
                        : 1;
                for (int i = 0; i < bursts && used < b3; i++) {
                    used += spawnFirework(level, anchor, rr, primary, secondary, tertiary, pulse, kind,
                            power, b3 - used, anim);
                }
            }
            spawnFlashVoxels(level, anchor, rr, primary, secondary, tertiary, pulse, kind, power, Math.max(0, b3 - used), anim);
        });
    }

    /**
     * Gentle radial knockback, limited to survival players outside a sealed chamber. Creative players,
     * spectators, mobs and anything inside a Tiny World are left alone.
     */
    private static void nudgeEntities(ServerLevel level, BlockPos pos, Vec3 anchor, float power) {
        if (insideChamber(level, pos)) return;
        double radius = Math.min(PowderConfig.MAX_BLAST_RADIUS_BLOCKS.get(),
                1.5D + Math.min(4.0D, power) * 1.4D);
        AABB box = new AABB(anchor.x - radius, anchor.y - radius, anchor.z - radius,
                anchor.x + radius, anchor.y + radius, anchor.z + radius);
        Vec3 centre = anchor;
        for (ServerPlayer player : level.getEntitiesOfClass(ServerPlayer.class, box)) {
            if (player.isSpectator() || !player.isAlive()) continue;
            if (player.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) continue;
            if (insideChamber(level, player.blockPosition())) continue;
            Vec3 away = new Vec3(player.getX() - centre.x,
                    player.getY() + player.getBbHeight() * 0.5D - centre.y,
                    player.getZ() - centre.z);
            double dist = away.length();
            if (dist < 0.05D) continue;
            double falloff = 1.0D - Math.min(1.0D, dist / radius);
            double impulse = falloff * Math.min(4.0D, power) * 0.10D;
            if (impulse <= 0.0D) continue;
            player.setDeltaMovement(player.getDeltaMovement().add(away.scale(impulse / dist)));
            player.hurtMarked = true;   // sync the new velocity to the client immediately
        }
    }

    /** Containment cubes suppress knockback; decorative casing/glass do not. */
    private static boolean insideChamber(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return state.getBlock() instanceof GravityAntiWellBlock
                || state.is(ModBlocks.EXPLOSION_CHAMBER.get());
    }

    private static int dustBurst(ServerLevel level, Vec3 anchor, int color, int pulse, float power,
                                 float size, int count, int budget, float anim) {
        int n = Math.max(0, Math.min(count, budget));
        if (n <= 0) return 0;
        level.sendParticles(com.powdercraft.PlusParticleOptions.animated(color, pulse,
                        0.85F, size * 0.09F, anim),
                anchor.x, anchor.y, anchor.z,
                n, power * 0.55, power * 0.45, power * 0.55, 0.03);
        return n;
    }

    /**
     * Firework-style look without a real rocket: a small burst of coloured plus pixels at the blast.
     * No FireworkRocketEntity is spawned, so there is no large airborne firework.
     */
    private static int spawnFirework(ServerLevel level, Vec3 anchor, RandomSource r,
                                     int c1, int c2, int c3, int pulse, Kind kind,
                                     float power, int budget, float anim) {
        double x = anchor.x, y = anchor.y, z = anchor.z;
        int used = 0;
        // Shell variety: each type is a distinct recognisable shape, point-placed (zero
        // spread) so the silhouette reads. Counts stay tiny - a firework is a handful of
        // server particle packets, not a wall of them.
        int shell = r.nextInt(5); // 0 peony, 1 ring, 2 willow, 3 crossette, 4 pistil
        int col = RAINBOW[r.nextInt(RAINBOW.length)];
        int col2 = RAINBOW[r.nextInt(RAINBOW.length)];
        var opt = com.powdercraft.PlusParticleOptions.animated(col, col2, 0.95F, 0.12F, anim);
        switch (shell) {
            case 1 -> { // RING: one circle in a random plane
                double tilt = r.nextDouble() * Math.PI;
                for (int k = 0; k < 8 && used < budget; k++) {
                    double a = k * Math.PI / 4.0;
                    level.sendParticles(opt, x + Math.cos(a) * 0.55,
                            y + Math.sin(a) * Math.cos(tilt) * 0.55, z + Math.sin(a) * Math.sin(tilt) * 0.55,
                            1, 0.0, 0.0, 0.0, 0.0);
                    used++;
                }
            }
            case 2 -> { // WILLOW: a drooping gold spray - wide top fan, dim trail falling below
                level.sendParticles(com.powdercraft.PlusParticleOptions.animated(0xFFD966, 0xFFB840, 0.9F, 0.14F, anim),
                        x, y + 0.15, z, 5, 0.35, 0.05, 0.35, 0.02);
                level.sendParticles(com.powdercraft.PlusParticleOptions.animated(0xB88020, 0x6A4810, 0.9F, 0.10F, anim),
                        x, y - 0.25, z, 3, 0.30, 0.02, 0.30, 0.01);
                used += 8;
            }
            case 3 -> { // CROSSETTE: four sharp clusters on the axes, each a mini comet
                for (int k = 0; k < 4 && used < budget; k++) {
                    double dx = k == 0 ? 0.55 : k == 1 ? -0.55 : 0.0;
                    double dy = k == 2 ? 0.55 : k == 3 ? -0.55 : 0.0;
                    level.sendParticles(opt, x + dx, y + dy, z, 2, 0.04, 0.04, 0.04, 0.01);
                    used += 2;
                }
            }
            case 4 -> { // PISTIL: a bright contrasting core inside the peony
                int core = RAINBOW[(r.nextInt(RAINBOW.length) + 3) % RAINBOW.length];
                for (int i = 0; i < 3 && used < budget; i++) {
                    int n = Math.min(budget - used, 4);
                    level.sendParticles(com.powdercraft.PlusParticleOptions.animated(col, col2, 0.95F, 0.13F, anim),
                            x, y, z, n, 0.45, 0.45, 0.45, 0.05);
                    used += n;
                }
                level.sendParticles(com.powdercraft.PlusParticleOptions.animated(core, 0xFFFFFF, 1.0F, 0.10F, anim),
                        x, y, z, 3, 0.10, 0.10, 0.10, 0.01);
                used += 3;
            }
            default -> { // PEONY: the classic radial multi-burst
                int bursts = 3 + r.nextInt(3);
                for (int i = 0; i < bursts && used < budget; i++) {
                    int pc1 = RAINBOW[r.nextInt(RAINBOW.length)];
                    int pc2 = RAINBOW[r.nextInt(RAINBOW.length)];
                    int n = Math.min(budget - used, 4 + r.nextInt(5));
                    if (n <= 0) break;
                    level.sendParticles(com.powdercraft.PlusParticleOptions.animated(pc1, pc2, 0.95F, 0.12F + r.nextFloat() * 0.05F, anim),
                            x, y, z, n, 0.45, 0.45, 0.45, 0.05);
                    used += n;
                }
            }
        }
        return used;
    }


    /** Extra bright micro-flash voxels (tiny plus particles) to sell impact without adding heavy particles. */
    private static int spawnFlashVoxels(ServerLevel level, Vec3 anchor, RandomSource r,
                                        int c1, int c2, int c3, int pulse, Kind kind,
                                        float power, int budget, float anim) {
        if (budget <= 0) return 0;
        int flashes = Math.min(budget, 4 + r.nextInt(5) + Math.min(6, (int) (power * 1.5F)));
        int used = 0;
        for (int i = 0; i < flashes && used < budget; i++) {
            int pick = r.nextInt(6);
            int col = switch (pick) {
                case 0 -> c1;
                case 1 -> c2;
                case 2 -> c3;
                case 3 -> pulse;
                case 4 -> kind.baseColor;
                default -> kind.accent;
            };
            // brighten and vary
            col = brighten(col, 0.35F + r.nextFloat() * 0.35F);
            int col2 = brighten(blend(col, pulse, r.nextFloat() * 0.6F), 0.2F);
            float size = 0.035F + r.nextFloat() * 0.03F; // very small
            int n = Math.min(budget - used, 1 + r.nextInt(2));
            level.sendParticles(com.powdercraft.PlusParticleOptions.animated(col, col2, 1.0F, size, Math.max(anim, 0.12F)),
                    anchor.x + (r.nextDouble() - 0.5) * power * 0.6,
                    anchor.y + (r.nextDouble() - 0.5) * power * 0.5,
                    anchor.z + (r.nextDouble() - 0.5) * power * 0.6,
                    n, power * 0.25, power * 0.20, power * 0.25, 0.02);
            used += n;
        }
        return used;
    }

    private static int brighten(int c, float amt) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        r = Math.min(255, (int) (r + (255 - r) * amt));
        g = Math.min(255, (int) (g + (255 - g) * amt));
        b = Math.min(255, (int) (b + (255 - b) * amt));
        return (r << 16) | (g << 8) | b;
    }
    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
