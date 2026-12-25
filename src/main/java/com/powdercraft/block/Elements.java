package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.compat.MekanismCompat;
import com.powdercraft.event.ShrinkEffects;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class Elements {
    private Elements() {}

    static final Direction[] DIRS = Direction.values();
    static BlockState air() { return Blocks.AIR.defaultBlockState(); }

    /** One shared chance gate so rad-steam emission sites do not flood a world with green vapour. */
    private static boolean rollRadSteam(RandomSource r) {
        return r.nextFloat() < PowderConfig.RAD_STEAM_SPAWN_CHANCE.get().floatValue();
    }

    /* ============================================================ POWDERS */

    /** SALT – dissolves ice/snow/water. Also reacts with acid to neutralise it. */
    public static class Salt extends ParticleBlock {
        public Salt(Properties p) { super(p, Kind.POWDER, 2160); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                boolean ice = ns.is(Blocks.ICE) || ns.is(Blocks.PACKED_ICE)
                        || ns.is(Blocks.SNOW_BLOCK) || ns.is(Blocks.SNOW) || ns.is(Blocks.POWDER_SNOW);
                boolean water = ns.is(Blocks.WATER) && ns.getFluidState().isSource();
                boolean acid  = ns.getBlock() instanceof Acid;
                if (ice && r.nextInt(4) == 0) {
                    level.setBlock(n, ns.is(Blocks.ICE) ? Blocks.WATER.defaultBlockState() : air(), 3);
                    level.setBlock(pos, air(), 3);
                    return true;
                }
                if (water && r.nextInt(12) == 0) {
                    MekanismCompat.dropFromReaction(level, pos, "salt", 0.048F * PowderConfig.dropScale());
                    level.setBlock(pos, air(), 3);
                    return true;
                }
                if (acid && r.nextInt(6) == 0) {
                    // Neutralise: salt + acid → water + CO2 (steam)
                    level.setBlock(n, Blocks.WATER.defaultBlockState(), 3);
                    level.setBlock(pos, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    return true;
                }
                if (ice || water || acid) wake(level, pos);
                if (ns.getBlock() instanceof Gel && r.nextInt(10) == 0) {
                    level.setBlock(n, Blocks.STONE.defaultBlockState(), 3);
                    level.setBlock(pos, air(), 3);
                    return true;
                }
                if (ns.getBlock() instanceof PoisonGas && r.nextInt(6) == 0) {
                    level.setBlock(n, air(), 3);
                    level.setBlock(pos, air(), 3);
                    return true;
                }
            }
            return false;
        }
    }

    /** GUNPOWDER – small explosion; chain-reacts with other gunpowder. */
    public static class Gunpowder extends ParticleBlock {
        public Gunpowder(Properties p) { super(p, Kind.POWDER, 1700); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!touchingHeat(level, pos)) return false;
            level.setBlock(pos, air(), 3);
            Boom.later(level, pos, 1.6F, Boom.Kind.GUNPOWDER, 300.0F);
            Boom.embers(level, pos, r, 4, ModBlocks.FLAME.get().defaultBlockState());
            return true;
        }
    }

    /** THERMITE – heavy; burns into lava, melts iron. Resists water. */
    public static class Thermite extends ParticleBlock {
        public Thermite(Properties p) { super(p, Kind.POWDER, 3000); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!touchingHeat(level, pos)) return false;
            if (r.nextInt(3) != 0) { wake(level, pos); return false; }
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (isIron(ns) && r.nextBoolean()) level.setBlock(n, Blocks.LAVA.defaultBlockState(), 3);
            }
            level.setBlock(pos, PowderConfig.THERMITE_MAKES_LAVA.get()
                    ? Blocks.LAVA.defaultBlockState()
                    : ModBlocks.FLAME.get().defaultBlockState(), 3);
            MekanismCompat.dropFromReaction(level, pos, "steel", 0.140F * PowderConfig.dropScale());
            MekanismCompat.dropFromReaction(level, pos, "iron_dust", 0.100F * PowderConfig.dropScale());
            return true;
        }

        private static boolean isIron(BlockState s) {
            return s.is(Blocks.IRON_BLOCK) || s.is(Blocks.IRON_BARS) || s.is(Blocks.IRON_ORE)
                    || s.is(Blocks.DEEPSLATE_IRON_ORE) || s.is(Blocks.RAW_IRON_BLOCK)
                    || s.is(Blocks.ANVIL) || s.is(Blocks.CHAIN);
        }
    }

    /** COAL DUST – slowly ignites near heat; can explode in a dust cloud (if 3+ neighbours). */
    public static class CoalDust extends ParticleBlock {
        public CoalDust(Properties p) { super(p, Kind.POWDER, 1200); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!touchingHeat(level, pos)) return false;
            if (r.nextInt(18) == 0) MekanismCompat.dropFromReaction(level, pos, "coal_dust", 0.160F * PowderConfig.dropScale());
            // Coal dust explosion if concentrated
            int neighbours = 0;
            for (Direction d : DIRS) if (level.getBlockState(pos.relative(d)).getBlock() instanceof CoalDust) neighbours++;
            if (neighbours >= 3 && r.nextInt(4) == 0) {
                level.setBlock(pos, air(), 3);
                Boom.later(level, pos, 2.5F, Boom.Kind.CHEMICAL, 200.0F);
                return true;
            }
            if (r.nextInt(5) == 0) { level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3); return true; }
            wake(level, pos);
            return false;
        }
    }

    /** SAND – falls; melts to glass in lava; hardens when wet; acid etches it away. */
    public static class Sand extends ParticleBlock {
        public Sand(Properties p) { super(p, Kind.POWDER, 1600); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (Reactions.nextTo(level, pos, Blocks.LAVA) && r.nextInt(8) == 0) {
                level.setBlock(pos, Blocks.GLASS.defaultBlockState(), 3);
                return true;
            }
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                Block b = level.getBlockState(n).getBlock();
                if (b instanceof Acid && r.nextInt(12) == 0) {
                    level.setBlock(pos, air(), 3);
                    return true;
                }
                if (b instanceof Thermite && touchingHeat(level, pos) && r.nextInt(8) == 0) {
                    level.setBlock(pos, Blocks.GLASS.defaultBlockState(), 3);
                    return true;
                }
            }
            int waterCount = 0;
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                if (ns.getFluidState().is(FluidTags.WATER) || ns.is(ModBlocks.WATER_ELEMENT.get())) waterCount++;
            }
            if (waterCount >= 3 && r.nextInt(20) == 0) {
                level.setBlock(pos, Blocks.SANDSTONE.defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /** NITROGLYCERIN – detonates on any mechanical disturbance or heat. */
    public static class Nitroglycerin extends ParticleBlock {
        public Nitroglycerin(Properties p) { super(p, Kind.POWDER, 1600); }

        @Override public void neighborChanged(BlockState state, Level level, BlockPos pos,
                                               Block block, BlockPos from, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 1);
        }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            // detonates from heat or a real disturbance (a neighbour changing), never from a dice roll
            if (touchingHeat(level, pos)) {
                level.setBlock(pos, air(), 3);
                Boom.later(level, pos, 3.5F, Boom.Kind.CHEMICAL, 180.0F);
                return true;
            }
            return false;
        }
    }

    /**
     * WAX – slow-falling powder; melts near heat into an oil-like liquid,
     * seals cracks (turns adjacent air into barriers when cold).
     */
    public static class Wax extends ParticleBlock {
        public Wax(Properties p) { super(p, Kind.POWDER, 900); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(6) == 0) {
                level.setBlock(pos, ModBlocks.OIL.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /**
     * WOOD – burns to coal dust, acid digests into gel. Classic organic fuel.
     */
    public static class Wood extends ParticleBlock {
        public Wood(Properties p) { super(p, Kind.POWDER, 1200); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos)) {
                if (r.nextInt(3) == 0) {
                    level.setBlock(pos, ModBlocks.COAL_DUST.get().defaultBlockState(), 3);
                    for (Direction d : DIRS) {
                        BlockPos n = pos.relative(d);
                        if (level.getBlockState(n).isAir() && r.nextBoolean()) {
                            level.setBlock(n, r.nextBoolean()
                                    ? ModBlocks.FLAME.get().defaultBlockState()
                                    : ModBlocks.SMOKE.get().defaultBlockState(), 3);
                        }
                    }
                    return true;
                }
                wake(level, pos);
                return false;
            }
            for (Direction d : DIRS) {
                if (level.getBlockState(pos.relative(d)).getBlock() instanceof Acid && r.nextInt(8) == 0) {
                    level.setBlock(pos, ModBlocks.GEL.get().defaultBlockState(), 3);
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * GRAVITY – dense exotic powder that pulls nearby particles and entities inward.
     * Arriving matter reacts (explosives detonate, water compresses, wood ignites, etc.).
     */
    public static class Gravity extends ParticleBlock {
        public Gravity(Properties p) {
            super(p, Kind.POWDER, 7000);
            fast(3);
        }

        @Override
        public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean moving) {
            super.onPlace(state, level, pos, oldState, moving);
            if (!level.isClientSide) level.scheduleTick(pos, this, 1);
        }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!PowderConfig.GRAVITY_ENABLED.get()) return false;
            // Pull voxels out of the dust blocks around this GRAV block too, so a GRAV placed as a
            // real block drains loose particles from its whole 10x10x10 block reach.
            boolean pulled = false;
            int pullR = Math.min(32, Math.max(1, PowderConfig.GRAVITY_REACH_BLOCKS.get() * 2));
            for (int dx = -pullR; dx <= pullR; dx++)
                for (int dy = -pullR; dy <= pullR; dy++)
                    for (int dz = -pullR; dz <= pullR; dz++) {
                        BlockPos n = pos.offset(dx, dy, dz);
                        if (level.getBlockEntity(n) instanceof DustBlockEntity dbe) {
                            dbe.pullToward(level, pos);
                            pulled = true;
                        }
                    }
            boolean did = false;
            if (pulled) did = true;
            int radius = Math.min(64, Math.max(1, PowderConfig.GRAVITY_REACH_BLOCKS.get()));
            // cluster mass — more GRAV nearby = stronger well, scaled by the shared strength setting.
            float massG = 28.0F * (float) (PowderConfig.GRAVITY_STRENGTH.get() / 3.5D)
                    * (float) Math.max(0.05D, PowderConfig.GRAV_POWER_MULTIPLIER.get() / 20.0D);
            float pullRate = Math.min(1.0F,
                    PowderConfig.GRAVITY_PULL_BLOCKS_PER_SECOND.get().floatValue() / 20.0F * 20.0F);
            for (Direction d : DIRS) {
                if (level.getBlockState(pos.relative(d)).getBlock() instanceof Gravity) massG += 5.0F;
            }
            // Sample the whole 64-block sphere without scanning every cell in its cube. The sample
            // budget doubles as the move cap, so a crowded scene cannot stall on one GRAV block.
            int span = radius * 2 + 1;
            int samples = Math.min(PowderConfig.GRAVITY_SAMPLES_PER_STEP.get(), span * span * span);
            int movesLeft = Math.max(1, PowderConfig.GRAVITY_MAX_MOVES_PER_STEP.get());
            for (int sample = 0; sample < samples && movesLeft > 0; sample++) {
                int dx = r.nextInt(span) - radius;
                int dy = r.nextInt(span) - radius;
                int dz = r.nextInt(span) - radius;
                double r2 = dx * dx + dy * dy + dz * dz;
                if (r2 < 0.4D || r2 > radius * radius) continue;
                BlockPos n = pos.offset(dx, dy, dz);
                BlockState ns = level.getBlockState(n);
                if (!(ns.getBlock() instanceof ParticleBlock pb)) continue;
                float massP = Math.max(1.0F, pb.density() / 8.0F);
                float accel = (massG * massP) / (float) Math.max(0.4, r2);
                float kindMul = pb.kind() == Kind.GAS ? 0.55F : pb.kind() == Kind.LIQUID ? 0.85F : 1.0F;
                if (r.nextFloat() > Math.min(0.92F, 0.14F * accel * kindMul * pullRate)) continue;

                int adx = Math.abs(dx), ady = Math.abs(dy), adz = Math.abs(dz);
                int sx = Integer.signum(-dx), sy = Integer.signum(-dy), sz = Integer.signum(-dz);
                if (adx >= ady && adx >= adz) { sy = 0; sz = 0; }
                else if (ady >= adz) { sx = 0; sz = 0; }
                else { sx = 0; sy = 0; }
                BlockPos toward = n.offset(sx, sy, sz);
                if (toward.equals(pos)) {
                    level.setBlock(n, air(), 3);
                    if (pb instanceof Gunpowder || pb instanceof Nitroglycerin || pb instanceof Bomb
                            || pb instanceof C4 || pb instanceof FireworksPowder) {
                        Boom.later(level, pos, 2.5F + r.nextFloat(), Boom.Kind.GRAVITY, 50.0F);
                    } else if (pb instanceof Wood) {
                        level.setBlock(pos.relative(Direction.UP), ModBlocks.FLAME.get().defaultBlockState(), 3);
                    } else if (ns.is(ModBlocks.WATER_ELEMENT.get())) {
                        level.setBlock(n, r.nextBoolean() ? Blocks.ICE.defaultBlockState()
                                : ModBlocks.STEAM.get().defaultBlockState(), 3);
                    }
                    did = true;
                    movesLeft--;
                    continue;
                }
                BlockState ts = level.getBlockState(toward);
                if (ts.isAir() || (ts.getBlock() instanceof ParticleBlock tpb && tpb.kind() != Kind.STATIC
                        && tpb.density() < pb.density())) {
                    level.setBlock(toward, ns, 3);
                    level.setBlock(n, ts.isAir() ? air() : ts, 3);
                    did = true;
                    movesLeft--;
                }
            }
            // Newtonian entity pull: a ∝ 1/r² toward the well
            AABB box = new AABB(pos).inflate(radius);
            Vec3 c = Vec3.atCenterOf(pos);
            double maxR2 = (double) radius * radius;
            float entityStrength = PowderConfig.GRAVITY_ENTITY_PULL_STRENGTH.get().floatValue();
            float entityCap = PowderConfig.GRAVITY_ENTITY_PULL_CAP.get().floatValue();
            for (Entity e : level.getEntities((Entity) null, box, ent -> !ent.isSpectator())) {
                Vec3 d = c.subtract(e.position());
                double r2 = d.lengthSqr();
                if (r2 < 0.09 || r2 > maxR2) continue;
                double strength = massG * entityStrength / r2;
                Vec3 pull = d.normalize().scale(Math.min(entityCap, strength));
                e.setDeltaMovement(e.getDeltaMovement().add(pull));
                e.hurtMarked = true;
            }
            if (did) wake(level, pos);
            return did;
        }
    }

    /* ============================================================ EXPLOSIVES */

    /** C4 – stable; detonates from redstone or fire. */
    public static class C4 extends ParticleBlock {
        public C4(Properties p) { super(p, Kind.STATIC, 1600); }

        @Override public void neighborChanged(BlockState state, Level level, BlockPos pos,
                                               Block block, BlockPos from, boolean moving) {
            if (!level.isClientSide && level.hasNeighborSignal(pos)) level.scheduleTick(pos, this, 2);
        }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) || level.hasNeighborSignal(pos)) {
                level.setBlock(pos, air(), 3);
                Boom.later(level, pos, 5.0F, Boom.Kind.CHEMICAL, 200.0F);
                return true;
            }
            return false;
        }
    }

    /** BOMB – contact/heat explosive. */
    public static class Bomb extends ParticleBlock {
        public Bomb(Properties p) { super(p, Kind.POWDER, 1500); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos)) {
                level.setBlock(pos, air(), 3);
                Boom.later(level, pos, 4.0F, Boom.Kind.CHEMICAL, 250.0F);
                return true;
            }
            return false;
        }

        @Override public void neighborChanged(BlockState state, Level level, BlockPos pos,
                                               Block block, BlockPos from, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 1);
        }
    }

    /** NAPALM – sticky burning liquid; spreads fire, clings to blocks. */
    public static class Napalm extends ParticleBlock {
        public Napalm(Properties p) { super(p, Kind.LIQUID, 950, 6); } // viscosity 6

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!touchingHeat(level, pos)) return false;
            Boom.embers(level, pos, r, 6, Blocks.FIRE.defaultBlockState());
            if (r.nextInt(8) == 0) { level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3); return true; }
            wake(level, pos);
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.makeStuckInBlock(state, new Vec3(0.6, 0.6, 0.6));
            if (!level.isClientSide && !entity.fireImmune()) {
                entity.hurt(level.damageSources().inFire(), 2.0F);
                entity.setSecondsOnFire(8);
            }
        }
    }

    /** FIREWORKS POWDER – multi-color firework rockets + flame spray when lit. */
    public static class FireworksPowder extends ParticleBlock {
        public FireworksPowder(Properties p) { super(p, Kind.POWDER, 1400); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (!touchingHeat(level, pos)) return false;
            // The burst belongs to this voxel: light the origin itself, then sparks in its own cell.
            level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
            for (int i = 0; i < 12; i++) {
                BlockPos fp = pos.offset(r.nextInt(3) - 1, r.nextInt(2), r.nextInt(3) - 1);
                if (!level.isOutsideBuildHeight(fp) && level.getBlockState(fp).isAir())
                    level.setBlock(fp, ModBlocks.FLAME.get().defaultBlockState(), 3);
            }
            Boom.later(level, pos, PowderConfig.FIREWORK_BURST_POWER.get().floatValue(),
                    Boom.Kind.FIREWORK, 400.0F);
            final BlockPos center = pos.immutable();
            final int[] colors = {0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0xFF8800, 0xFF44AA, 0xFFFFFF};
            level.getServer().execute(() -> {
                for (int k = 0; k < Math.max(1, PowderConfig.FIREWORK_ROCKET_COUNT.get()); k++) {
                    net.minecraft.world.item.ItemStack rocket = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FIREWORK_ROCKET);
                    net.minecraft.nbt.CompoundTag tag = rocket.getOrCreateTagElement("Fireworks");
                    tag.putByte("Flight", (byte) 0);
                    net.minecraft.nbt.ListTag explosions = new net.minecraft.nbt.ListTag();
                    for (int e = 0; e < 1 + r.nextInt(2); e++) {
                        net.minecraft.nbt.CompoundTag exp = new net.minecraft.nbt.CompoundTag();
                        exp.putByte("Type", (byte) r.nextInt(5));
                        exp.putBoolean("Flicker", r.nextBoolean());
                        exp.putBoolean("Trail", r.nextBoolean());
                        net.minecraft.nbt.ListTag cols = new net.minecraft.nbt.ListTag();
                        for (int c = 0; c < 1 + r.nextInt(3); c++)
                            cols.add(net.minecraft.nbt.IntTag.valueOf(colors[r.nextInt(colors.length)]));
                        exp.put("Colors", cols);
                        if (r.nextBoolean()) {
                            net.minecraft.nbt.ListTag fade = new net.minecraft.nbt.ListTag();
                            fade.add(net.minecraft.nbt.IntTag.valueOf(colors[r.nextInt(colors.length)]));
                            exp.put("FadeColors", fade);
                        }
                        explosions.add(exp);
                    }
                    tag.put("Explosions", explosions);
                    double spread = PowderConfig.FIREWORK_ROCKET_SPREAD_VOXELS.get() / 16.0D;
                    double ox = (r.nextDouble() - 0.5) * spread;
                    double oz = (r.nextDouble() - 0.5) * spread;
                    var fw = new net.minecraft.world.entity.projectile.FireworkRocketEntity(
                            level, center.getX() + 0.5 + ox, center.getY() + 0.5,
                            center.getZ() + 0.5 + oz, rocket);
                    fw.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    level.addFreshEntity(fw);
                }
            });
            return true;
        }
    }

    /* ============================================================ LIQUIDS */

    /** OIL – floats on water, flammable; acid saponifies to gel; lava ignites instantly. */
    public static class Oil extends ParticleBlock {
        public Oil(Properties p) { super(p, Kind.LIQUID, 800); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                Block b = ns.getBlock();
                if (b instanceof Acid && r.nextInt(10) == 0) {
                    level.setBlock(pos, ModBlocks.GEL.get().defaultBlockState(), 3);
                    level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    return true;
                }
                if ((b instanceof LavaElement || ns.is(Blocks.LAVA)) && r.nextInt(3) == 0) {
                    level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                    return true;
                }
                // float: swap upward through water
                if (d == Direction.UP && (b == ModBlocks.WATER_ELEMENT.get() || ns.is(Blocks.WATER))) {
                    level.setBlock(n, state, 3);
                    level.setBlock(pos, ns, 3);
                    return true;
                }
            }
            if (!touchingHeat(level, pos)) return false;
            if (r.nextInt(2) == 0) { level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3); return true; }
            wake(level, pos);
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.makeStuckInBlock(state, new Vec3(0.8, 0.8, 0.8));
        }
    }

    /** ACID – dissolves soft blocks; reacts with salt to become water; reacts with metal (iron→rust). */
    public static class Acid extends ParticleBlock {
        public Acid(Properties p) { super(p, Kind.LIQUID, 1100); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                Block b = ns.getBlock();
                if ((ns.is(Blocks.IRON_BLOCK) || ns.is(Blocks.IRON_BARS)) && r.nextInt(10) == 0) {
                    level.setBlock(n, air(), 3);
                    level.setBlock(pos, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    return true;
                }
                if (b instanceof Wood && r.nextInt(8) == 0) {
                    level.setBlock(n, ModBlocks.GEL.get().defaultBlockState(), 3);
                    if (r.nextBoolean()) level.setBlock(pos, air(), 3);
                    return true;
                }
                if (b instanceof LavaElement || ns.is(Blocks.LAVA)) {
                    if (r.nextInt(5) == 0) {
                        level.setBlock(pos, ModBlocks.POISON_GAS.get().defaultBlockState(), 3);
                        if (r.nextBoolean()) level.setBlock(n, Blocks.OBSIDIAN.defaultBlockState(), 3);
                        return true;
                    }
                }
                if (b instanceof Oil && r.nextInt(10) == 0) {
                    level.setBlock(n, ModBlocks.GEL.get().defaultBlockState(), 3);
                    level.setBlock(pos, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    return true;
                }
            }
            int start = r.nextInt(6);
            for (int i = 0; i < 6; i++) {
                Direction d = DIRS[(start+i)%6];
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (!canDissolve(level, n, ns)) continue;
                if (r.nextInt(3) == 0) {
                    level.destroyBlock(n, false);
                    if (r.nextInt(3) == 0) { level.setBlock(pos, air(), 3); return true; }
                }
                wake(level, pos);
                break;
            }
            return false;
        }

        private static boolean canDissolve(Level level, BlockPos pos, BlockState s) {
            if (s.isAir() || !s.getFluidState().isEmpty()) return false;
            if (s.getBlock() instanceof ParticleBlock pb) return pb.kind() == Kind.POWDER;
            if (s.hasBlockEntity()) return false;
            float h = s.getDestroySpeed(level, pos);
            return h >= 0.0F && h <= 3.5F;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.makeStuckInBlock(state, new Vec3(0.8, 0.8, 0.8));
            if (!level.isClientSide && entity instanceof LivingEntity living)
                living.hurt(level.damageSources().magic(), 1.5F);
        }
    }

    /** MERCURY – very dense, toxic, conducts heat. Reacts with gold → amalgam (removes gold block). */
    public static class Mercury extends ParticleBlock {
        public Mercury(Properties p) { super(p, Kind.LIQUID, 13534); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                Block b = ns.getBlock();
                if (b instanceof Acid && r.nextInt(8) == 0) {
                    level.setBlock(n, ModBlocks.POISON_GAS.get().defaultBlockState(), 3);
                    return true;
                }
                // sink through water/oil
                if (d == Direction.DOWN && (b == ModBlocks.WATER_ELEMENT.get() || b instanceof Oil || b instanceof Acid || b instanceof Gel)) {
                    level.setBlock(n, state, 3);
                    level.setBlock(pos, ns, 3);
                    return true;
                }
            }
            if (touchingHeat(level, pos)) {
                for (Direction d : DIRS) {
                    BlockPos n = pos.relative(d);
                    BlockState ns = level.getBlockState(n);
                    if (ns.getBlock() instanceof ParticleBlock pb && pb.kind() == Kind.POWDER
                            && ns.isFlammable(level, n, d.getOpposite()) && r.nextInt(10) == 0) {
                        level.setBlock(n, ModBlocks.FLAME.get().defaultBlockState(), 3);
                        return true;
                    }
                }
                wake(level, pos);
            }
            // Amalgamate gold
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if ((ns.is(Blocks.GOLD_BLOCK) || ns.is(Blocks.GOLD_ORE)) && r.nextInt(20) == 0) {
                    level.setBlock(n, air(), 3); // consumed by mercury
                    level.setBlock(pos, Blocks.GOLD_BLOCK.defaultBlockState(), 3); // amalgam solidifies
                    return true;
                }
            }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.makeStuckInBlock(state, new Vec3(0.7, 0.7, 0.7));
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(10) == 0) {
                living.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 80, 1));
                living.addEffect(new MobEffectInstance(MobEffects.CONFUSION, 80, 0));
            }
        }
    }

    /** LAVA ELEMENT – cools to stone near water, ignites neighbours. */
    public static class LavaElement extends ParticleBlock {
        public LavaElement(Properties p) { super(p, Kind.LIQUID, 3100, 3); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                if (ns.getFluidState().is(FluidTags.WATER)) {
                    if (r.nextInt(4) == 0) { level.setBlock(pos, Blocks.STONE.defaultBlockState(), 3); return true; }
                    if (r.nextInt(3) == 0) { level.setBlock(pos, Blocks.OBSIDIAN.defaultBlockState(), 3); return true; }
                    wake(level, pos);
                    return false;
                }
                // Lava + sand = glass
                if (ns.getBlock() instanceof Sand && r.nextInt(8) == 0) {
                    level.setBlock(pos.relative(d), Blocks.GLASS.defaultBlockState(), 3);
                }
            }
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.isFlammable(level, n, d.getOpposite()) && r.nextInt(12) == 0)
                    level.setBlock(n, Blocks.FIRE.defaultBlockState(), 3);
            }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && !entity.fireImmune()) {
                entity.hurt(level.damageSources().lava(), 4.0F);
                entity.setSecondsOnFire(10);
            }
        }
    }

    /**
     * GEL – very viscous, bouncy liquid. Slows entities greatly.
     * When cold (not near heat) it solidifies temporarily.
     */
    public static class Gel extends ParticleBlock {
        public Gel(Properties p) { super(p, Kind.LIQUID, 1050, 8); } // very viscous

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(20) == 0) {
                level.setBlock(pos, ModBlocks.STEAM.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            // Gel is sticky, springy and safe to fall into: crawl slowly, bounce, never take the impact.
            entity.makeStuckInBlock(state, new Vec3(0.15, 0.2, 0.15));
            entity.fallDistance = 0.0F;
            var motion = entity.getDeltaMovement();
            if (motion.y < -0.1) {
                entity.setDeltaMovement(motion.x * 0.5, Math.abs(motion.y) * 0.55, motion.z * 0.5);
            }
            if (!level.isClientSide && entity instanceof LivingEntity living) {
                living.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 60, 2));
            }
        }
    }

    /** SPEED GEL -- very slippery green gel that ramps speed up the longer you stay on it. */
    public static class SpeedGel extends ParticleBlock {
        public SpeedGel(Properties p) { super(p, Kind.LIQUID, 1050, 8); }
        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.fallDistance = 0.0F;
            if (level.isClientSide) return;
            Vec3 m = entity.getDeltaMovement();
            double t = 0;
            if (entity instanceof LivingEntity living) {
                long now = level.getGameTime();
                long last = living.getPersistentData().getLong("pc_speed_gel_t");
                int prev = living.getPersistentData().getInt("pc_speed_gel");
                if (now - last > 10) prev = 0;
                t = Math.min(220, prev + 4);
                living.getPersistentData().putInt("pc_speed_gel", (int) t);
                living.getPersistentData().putLong("pc_speed_gel_t", now);
            }
            double boost = Math.min(3.8D, 0.35D * Math.exp(t / 40.0D));
            Vec3 horiz = new Vec3(m.x, 0, m.z);
            Vec3 dir = horiz.lengthSqr() > 1.0E-5 ? horiz.normalize() : entity.getLookAngle().multiply(1, 0, 1);
            if (dir.lengthSqr() > 1.0E-5) {
                dir = dir.normalize();
                entity.setDeltaMovement(dir.x * boost, Math.max(m.y, -0.08D), dir.z * boost);
                entity.hurtMarked = true;
            }
        }
    }

    /** BOUNCE GEL -- bright red gel that launches you based on speed. */
    public static class BounceGel extends ParticleBlock {
        public BounceGel(Properties p) { super(p, Kind.LIQUID, 1050, 8); }
        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            entity.fallDistance = 0.0F;
            if (level.isClientSide) return;
            long now = level.getGameTime();
            long last = entity.getPersistentData().getLong("pc_bounce_gel_t");
            if (now - last < 6) return;
            entity.getPersistentData().putLong("pc_bounce_gel_t", now);
            Vec3 m = entity.getDeltaMovement();
            double speed = Math.sqrt(m.x * m.x + m.z * m.z + Math.max(0, -m.y) * 0.6D);
            speed = Math.max(0.45D, speed);
            double up = Math.min(2.8D, 1.1D + speed * 0.85D);
            double horiz = Math.min(3.4D, 0.45D + speed * 1.2D);
            Vec3 flat = new Vec3(m.x, 0, m.z);
            Vec3 dir = flat.lengthSqr() > 1.0E-5 ? flat.normalize() : entity.getLookAngle().multiply(1, 0, 1).normalize();
            if (dir.lengthSqr() < 1.0E-6) dir = new Vec3(0, 0, 1);
            entity.setDeltaMovement(dir.x * horiz, up, dir.z * horiz);
            entity.hurtMarked = true;
        }
    }

    /* ============================================================ GASES */

    /** FLAME – short-lived, rises, ignites. */
    public static class Flame extends ParticleBlock {
        public Flame(Properties p) { super(p, Kind.GAS, 1); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.getFluidState().is(FluidTags.WATER)) {
                    if (ns.is(Blocks.WATER) && ns.getFluidState().isSource() && r.nextInt(6) == 0)
                        level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    if (r.nextBoolean()) { level.setBlock(pos, ModBlocks.STEAM.get().defaultBlockState(), 3); return true; }
                } else if (ns.getBlock() instanceof Oil && r.nextInt(4) == 0) {
                    level.setBlock(n, ModBlocks.FLAME.get().defaultBlockState(), 3); // ignite oil
                } else if (ns.getBlock() instanceof Napalm && r.nextInt(6) == 0) {
                    level.setBlock(n, ModBlocks.FLAME.get().defaultBlockState(), 3);
                } else if (ns.isFlammable(level, n, d.getOpposite()) && r.nextInt(8) == 0) {
                    level.setBlock(n, Blocks.FIRE.defaultBlockState(), 3);
                }
            }
            if (r.nextInt(14) == 0) { level.setBlock(pos, air(), 3); return true; }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && !entity.fireImmune()) entity.setSecondsOnFire(5);
        }
    }

    /** STEAM – rises, condenses on ceilings. */
    public static class Steam extends ParticleBlock {
        public Steam(Properties p) { super(p, Kind.GAS, 2); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            BlockState up = level.getBlockState(pos.above());
            boolean ceiling = !up.isAir() && !(up.getBlock() instanceof ParticleBlock);
            if ((ceiling && r.nextInt(6) == 0) || r.nextInt(120) == 0) {
                level.setBlock(pos, Blocks.WATER.defaultBlockState(), 3);
                return true;
            }
            // Steam turns back to water if touching ice
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                if ((ns.is(Blocks.ICE) || ns.is(Blocks.PACKED_ICE)) && r.nextInt(4) == 0) {
                    level.setBlock(pos, Blocks.WATER.defaultBlockState(), 3);
                    return true;
                }
            }
            return false;
        }
    }

    /** SMOKE – rises slowly, blinds mobs. Reacts with air to slowly dissipate. */
    public static class Smoke extends ParticleBlock {
        public Smoke(Properties p) { super(p, Kind.GAS, 3); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (r.nextInt(60) == 0) { level.setBlock(pos, air(), 3); return true; }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(20) == 0)
                living.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 40, 0));
        }
    }

    /** POISON GAS – heavy, sinks, poisons. Neutralised by water. */
    public static class PoisonGas extends ParticleBlock {
        public PoisonGas(Properties p) { super(p, Kind.GAS, 1400); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            // Water absorbs poison gas
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                if (ns.getFluidState().is(FluidTags.WATER) && r.nextInt(8) == 0) {
                    level.setBlock(pos, air(), 3);
                    return true;
                }
            }
            if (r.nextInt(200) == 0) { level.setBlock(pos, air(), 3); return true; }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(10) == 0)
                living.addEffect(new MobEffectInstance(MobEffects.POISON, 100, 1));
        }
    }

    /** SHRINK GAS – a violet contact gas that temporarily makes players smaller. */
    public static class Shrink extends ParticleBlock {
        public Shrink(Properties p) { super(p, Kind.GAS, 3); }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide) ShrinkEffects.apply(entity);
        }
    }

    /* ============================================================ RADIOACTIVE */

    /** Charge a radioactive solid; returns true if it went critical. Only interactions charge it. */
    private static boolean chargeAndMaybeDetonate(ServerLevel level, BlockPos pos, RandomSource r,
                                                   int baseGain, int threshold, float blastPower, Boom.Kind blastKind) {
        return chargeAndMaybeDetonate(level, pos, r, baseGain, threshold, blastPower, blastKind, false);
    }

    /** Blast heat can ignite uranium without a nearby flame block. */
    public static boolean igniteFromBlast(ServerLevel level, BlockPos pos, RandomSource r) {
        if (!level.getBlockState(pos).getBlock().equals(ModBlocks.URANIUM.get())) return false;
        return chargeAndMaybeDetonate(level, pos, r, 96, 96, 5.5F, Boom.Kind.URANIUM_BLAST, true);
    }

    private static boolean chargeAndMaybeDetonate(ServerLevel level, BlockPos pos, RandomSource r,
                                                   int baseGain, int threshold, float blastPower,
                                                   Boom.Kind blastKind, boolean forced) {
        // Radioactive blocks are throttled: they used to charge (and write to the energy map) every
        // tick, which churned memory and CPU for any sizeable pile.
        if (!forced && r.nextInt(4) != 0) return false;
        int near = 0;
        for (Direction d : DIRS) {
            Block b = level.getBlockState(pos.relative(d)).getBlock();
            if (b instanceof Uranium || b instanceof Plutonium || b instanceof Polonium || b instanceof Thorium)
                near++;
        }
        // Interaction only: touching heat charges it, and being packed next to other fuel is not enough.
        // A real blast is stronger than a neighbouring flame, so it bypasses that heat gate.
        if (!forced && !ParticleBlock.touchingHeat(level, pos)) return false;
        int gain = forced ? baseGain : 2;
        int energy = RadioEnergy.add(level, pos, gain);
        int crit = Math.max(16, threshold - near * 8);
        if (energy < crit) {
            if (energy > crit / 3 && r.nextInt(40) == 0 && rollRadSteam(r)) {
                Direction d = DIRS[r.nextInt(6)];
                BlockPos np = pos.relative(d);
                if (level.getBlockState(np).isAir())
                    level.setBlock(np, ModBlocks.RAD_STEAM.get().defaultBlockState(), 3);
            }
            if (r.nextInt(Math.max(40, 200 - energy)) == 0) {
                Direction d = DIRS[r.nextInt(6)];
                BlockPos np = pos.relative(d);
                if (level.getBlockState(np).isAir())
                    level.setBlock(np, ModBlocks.NEUTRON.get().defaultBlockState()
                            .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING, d), 3);
            }
            RadioEnergy.trimIfHuge();
            return false;
        }
        RadioEnergy.clear(level, pos);
        level.setBlock(pos, air(), 3);
        Boom.later(level, pos, blastPower, blastKind, 80.0F + energy);
        Boom.embers(level, pos, r, 2 + energy / 60, ModBlocks.FALLOUT.get().defaultBlockState());
        int steam = 0;
        for (int i = 0; i < 4; i++) if (rollRadSteam(r)) steam++;
        if (steam > 0) Boom.embers(level, pos, r, steam, ModBlocks.RAD_STEAM.get().defaultBlockState());
        return true;
    }

    /** URANIUM – stores energy, emits neutrons, eventually fissions. */
    public static class Uranium extends ParticleBlock {
        public Uranium(Properties p) { super(p, Kind.STATIC, 19050); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (chargeAndMaybeDetonate(level, pos, r, 2, 96, 5.5F, Boom.Kind.URANIUM_BLAST)) return true;
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                if (level.getBlockState(n).is(Blocks.WATER) && r.nextInt(30) == 0)
                    level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
            }
            return false;
        }
    }

    /** PLUTONIUM – charges quickly; critical clusters detonate hard. */
    public static class Plutonium extends ParticleBlock {
        public Plutonium(Properties p) { super(p, Kind.STATIC, 19800); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (chargeAndMaybeDetonate(level, pos, r, 3, 64, 7.5F, Boom.Kind.PLUTONIUM_BLAST)) return true;
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                if (level.getBlockState(n).is(Blocks.WATER) && r.nextInt(20) == 0)
                    level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
            }
            return false;
        }
    }

    /** POLONIUM – fastest charge; alpha heat + early detonation. */
    public static class Polonium extends ParticleBlock {
        public Polonium(Properties p) { super(p, Kind.STATIC, 9400); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (chargeAndMaybeDetonate(level, pos, r, 4, 48, 4.5F, Boom.Kind.POLONIUM_BLAST)) return true;
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.isAir() && r.nextInt(50) == 0 && rollRadSteam(r))
                    level.setBlock(n, ModBlocks.RAD_STEAM.get().defaultBlockState(), 3);
                if ((ns.is(Blocks.WATER) || ns.is(ModBlocks.WATER_ELEMENT.get()))
                        && r.nextInt(16) == 0 && rollRadSteam(r))
                    level.setBlock(n, ModBlocks.RAD_STEAM.get().defaultBlockState(), 3);
            }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(8) == 0) {
                living.addEffect(new MobEffectInstance(MobEffects.POISON, 80, 1));
                living.addEffect(new MobEffectInstance(MobEffects.WITHER, 40, 0));
            }
        }
    }

    /** THORIUM – slow charge; neutrons breed uranium. */
    public static class Thorium extends ParticleBlock {
        public Thorium(Properties p) {
            super(p, Kind.STATIC, 11700);
            onEnergy((level, pos, st, particle, random) -> {
                if (particle.type() == EnergyBlock.Type.NEUTRON && random.nextInt(10) == 0) {
                    RadioEnergy.clear(level, pos);
                    level.setBlock(pos, ModBlocks.URANIUM.get().defaultBlockState(), 3);
                    return true;
                }
                if (particle.type() == EnergyBlock.Type.NEUTRON) {
                    RadioEnergy.add(level, pos, 6);
                }
                return false;
            });
        }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            return chargeAndMaybeDetonate(level, pos, r, 1, 120, 4.0F, Boom.Kind.THORIUM_BLAST);
        }
    }

    /** BISMUTH – conductive odd metal; melts to gel-like sludge near lava (PT BIZR-ish). */
    public static class Bismuth extends ParticleBlock {
        public Bismuth(Properties p) { super(p, Kind.STATIC, 9800); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(25) == 0) {
                level.setBlock(pos, ModBlocks.GEL.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /** FALLOUT – radioactive ash powder; slowly charges, may pop; contaminates water. */
    /** FALLOUT – inert radioactive dust: it poisons water and decays, but it never detonates. */
    public static class Fallout extends ParticleBlock {
        public Fallout(Properties p) { super(p, Kind.POWDER, 1800); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            // deliberately no chargeAndMaybeDetonate: fallout used to re-arm and chain forever
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if ((ns.is(Blocks.WATER) || ns.is(ModBlocks.WATER_ELEMENT.get()))
                        && r.nextInt(10) == 0 && rollRadSteam(r)) {
                    level.setBlock(n, ModBlocks.RAD_STEAM.get().defaultBlockState(), 3);
                    if (r.nextBoolean()) { level.setBlock(pos, air(), 3); return true; }
                }
            }
            if (r.nextInt(120) == 0) { level.setBlock(pos, air(), 3); return true; }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(12) == 0)
                living.addEffect(new MobEffectInstance(MobEffects.POISON, 60, 0));
        }
    }

    /** DEUTERIUM – heavy water; with neutrons at high heat → fusion flash. */
    public static class Deuterium extends ParticleBlock {
        public Deuterium(Properties p) { super(p, Kind.LIQUID, 1100); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            boolean hot = touchingHeat(level, pos);
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                Block b = level.getBlockState(n).getBlock();
                if (b instanceof Tritium && hot && r.nextInt(8) == 0) {
                    level.setBlock(pos, air(), 3);
                    level.setBlock(n, air(), 3);
                    Boom.later(level, pos, 4.5F, Boom.Kind.FUSION, 1200.0F);
                    Boom.embers(level, pos, r, 6, ModBlocks.PHOTON.get().defaultBlockState());
                    return true;
                }
            }
            if (hot && r.nextInt(40) == 0 && rollRadSteam(r)) {
                level.setBlock(pos, ModBlocks.RAD_STEAM.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /** TRITIUM – light radioactive gas; fusion fuel with deuterium. */
    public static class Tritium extends ParticleBlock {
        public Tritium(Properties p) { super(p, Kind.GAS, 4); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (r.nextInt(90) == 0) { level.setBlock(pos, air(), 3); return true; }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(15) == 0)
                living.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 60, 0));
        }
    }

    /** RAD STEAM – contaminated vapour; condenses to fallout or poisons. */
    public static class RadSteam extends ParticleBlock {
        public RadSteam(Properties p) { super(p, Kind.GAS, 3); }

        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            BlockState up = level.getBlockState(pos.above());
            boolean ceiling = !up.isAir() && !(up.getBlock() instanceof ParticleBlock);
            if ((ceiling && r.nextInt(8) == 0) || r.nextInt(100) == 0) {
                // condenses to water only: rad steam must not breed more fallout blocks
                level.setBlock(pos, ModBlocks.WATER_ELEMENT.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }

        @Override public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
            if (!level.isClientSide && entity instanceof LivingEntity living && level.getRandom().nextInt(10) == 0)
                living.addEffect(new MobEffectInstance(MobEffects.POISON, 80, 0));
        }
    }

    /* ============================================================ SOLIDS */

    /** VOID – deletes every particle and fluid that touches it. */
    public static class VoidElement extends Block {
        public VoidElement(Properties p) { super(p); }

        @Override public void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 2);
        }

        @Override public void neighborChanged(BlockState state, Level level, BlockPos pos,
                                               Block block, BlockPos from, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 2);
        }

        @Override public void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
            if (com.powdercraft.SimPause.isPaused() || !com.powdercraft.SimChunks.awake(level, pos)) {
                level.scheduleTick(pos, this, 4);
                return;
            }
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                Block b = level.getBlockState(n).getBlock();
                if (b instanceof ParticleBlock || b instanceof LiquidBlock)
                    level.setBlock(n, Blocks.AIR.defaultBlockState(), 3);
            }
            level.scheduleTick(pos, this, 4); // keep running
        }
    }


    /* ============================================================ Life tab */

    public static class Dirt extends ParticleBlock {
        public Dirt(Properties p) { super(p, Kind.POWDER, 1600); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            // absorb water slowly into muddy plant fuel
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                if (level.getBlockState(n).is(ModBlocks.WATER_ELEMENT.get()) && r.nextInt(16) == 0) {
                    if (r.nextBoolean()) level.setBlock(n, ModBlocks.PLANT.get().defaultBlockState(), 3);
                    return true;
                }
                if (level.getBlockState(n).getBlock() instanceof Seed && r.nextInt(10) == 0) {
                    // nurture seed
                    return false;
                }
            }
            if (touchingHeat(level, pos) && r.nextInt(80) == 0) {
                level.setBlock(pos, ModBlocks.COAL_DUST.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    public static class Leaf extends ParticleBlock {
        // Tree foliage is anchored structure: treating it as powder made generated leaves
        // immediately detach and fall away from their trunks.
        public Leaf(Properties p) { super(p, Kind.STATIC, 400); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(8) == 0) {
                level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                return true;
            }
            // compost into dirt
            if (r.nextInt(200) == 0) {
                level.setBlock(pos, ModBlocks.DIRT_ELEMENT.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /** SEED – on dirt + water, grows a mini oak. */
    public static class Seed extends ParticleBlock {
        public Seed(Properties p) { super(p, Kind.POWDER, 900); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            boolean onDirt = false, wet = false;
            for (Direction d : DIRS) {
                Block b = level.getBlockState(pos.relative(d)).getBlock();
                if (b instanceof Dirt || level.getBlockState(pos.relative(d)).is(Blocks.DIRT)
                        || level.getBlockState(pos.relative(d)).is(Blocks.GRASS_BLOCK)) onDirt = true;
                if (level.getBlockState(pos.relative(d)).is(ModBlocks.WATER_ELEMENT.get()) || level.getBlockState(pos.relative(d)).is(Blocks.WATER)) wet = true;
            }
            if (onDirt && wet && r.nextInt(12) == 0) {
                growMiniTree(level, pos, r);
                return true;
            }
            if (touchingHeat(level, pos) && r.nextInt(10) == 0) {
                level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
        static void growMiniTree(ServerLevel level, BlockPos pos, RandomSource r) {
            level.setBlock(pos, air(), 3);
            int h = 3 + r.nextInt(3);
            for (int y = 0; y < h; y++) {
                BlockPos p = pos.above(y);
                if (level.getBlockState(p).isAir() || level.getBlockState(p).getBlock() instanceof Seed)
                    level.setBlock(p, Blocks.OAK_LOG.defaultBlockState(), 3);
            }
            int top = h - 1;
            for (int dx = -2; dx <= 2; dx++)
                for (int dy = 0; dy <= 2; dy++)
                    for (int dz = -2; dz <= 2; dz++) {
                        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 3) continue;
                        if (r.nextInt(3) == 0 && Math.abs(dx) + Math.abs(dz) > 2) continue;
                        BlockPos lp = pos.offset(dx, top + dy, dz);
                        if (level.getBlockState(lp).isAir())
                            level.setBlock(lp, r.nextInt(5) == 0
                                    ? ModBlocks.LEAF.get().defaultBlockState()
                                    : Blocks.OAK_LEAVES.defaultBlockState(), 3);
                    }
            if (r.nextFloat() < 0.25F * PowderConfig.dropScale())
                level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(
                        level, pos.getX() + 0.5, pos.getY() + h, pos.getZ() + 0.5,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE)));
        }
    }

    /** ACORN – heavier seed; bigger tree, may drop oak sapling. */
    public static class Acorn extends ParticleBlock {
        public Acorn(Properties p) { super(p, Kind.POWDER, 1200); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            boolean soil = false, wet = false;
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                if (ns.getBlock() instanceof Dirt || ns.is(Blocks.DIRT) || ns.is(Blocks.GRASS_BLOCK)) soil = true;
                if (ns.is(ModBlocks.WATER_ELEMENT.get()) || ns.is(Blocks.WATER)) wet = true;
            }
            if (soil && wet && r.nextInt(40) == 0) {
                Seed.growMiniTree(level, pos, r);
                // taller extra trunk
                for (int y = 4; y <= 6; y++) {
                    BlockPos p = pos.above(y);
                    if (level.getBlockState(p).isAir()) level.setBlock(p, Blocks.OAK_LOG.defaultBlockState(), 3);
                }
                if (r.nextFloat() < 0.15F * PowderConfig.dropScale())
                    level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(
                            level, pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5,
                            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_SAPLING)));
                return true;
            }
            return false;
        }
    }

    /** WORM – crawls through dirt, aerates into plant-ready soil, rare drop. */
    public static class Worm extends ParticleBlock {
        public Worm(Properties p) { super(p, Kind.POWDER, 800); fast(2); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.getBlock() instanceof Dirt
                        && r.nextFloat() < PowderConfig.WORM_MOVE_CHANCE.get().floatValue()) {
                    // Tunnel through dirt and leave the old cell open; worms never create soil.
                    level.setBlock(n, state, 3);
                    level.setBlock(pos, air(), 3);
                    return true;
                }
                if (ns.getBlock() instanceof Mycelium && r.nextInt(20) == 0) {
                    level.setBlock(n, ModBlocks.DIRT_ELEMENT.get().defaultBlockState(), 3);
                }
            }
            if (touchingHeat(level, pos) && r.nextInt(6) == 0) {
                level.setBlock(pos, air(), 3);
                return true;
            }
            return false;
        }
    }

    /** MYCELIUM – spreads across dirt; grows mushrooms. */
    public static class Mycelium extends ParticleBlock {
        public Mycelium(Properties p) { super(p, Kind.POWDER, 1100); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if ((ns.getBlock() instanceof Dirt || ns.is(Blocks.DIRT)) && r.nextInt(18) == 0) {
                    level.setBlock(n, ModBlocks.MYCELIUM.get().defaultBlockState(), 3);
                    return true;
                }
            }
            // fruiting body
            if (r.nextFloat() < PowderConfig.MUSHROOM_SPAWN_CHANCE.get().floatValue()) {
                BlockPos up = pos.above();
                if (level.getBlockState(up).isAir()) {
                    level.setBlock(up, ModBlocks.MUSHROOM.get().defaultBlockState(), 3);
                    return true;
                }
            }
            if (touchingHeat(level, pos) && r.nextInt(15) == 0) {
                level.setBlock(pos, ModBlocks.SMOKE.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    /** MUSHROOM – matures and drops vanilla mushrooms. */
    public static class Mushroom extends ParticleBlock {
        public Mushroom(Properties p) { super(p, Kind.POWDER, 600); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (r.nextInt(80) == 0) {
                level.setBlock(pos, air(), 3);
                var drop = r.nextBoolean() ? net.minecraft.world.item.Items.BROWN_MUSHROOM
                        : net.minecraft.world.item.Items.RED_MUSHROOM;
                if (r.nextFloat() < 0.35F * PowderConfig.dropScale())
                    level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(
                            level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                            new net.minecraft.world.item.ItemStack(drop)));
                return true;
            }
            // spread spores to nearby mycelium
            if (r.nextInt(40) == 0) {
                BlockPos n = pos.relative(DIRS[r.nextInt(6)]);
                if (level.getBlockState(n).getBlock() instanceof Dirt)
                    level.setBlock(n, ModBlocks.MYCELIUM.get().defaultBlockState(), 3);
            }
            if (touchingHeat(level, pos) && r.nextInt(8) == 0) {
                level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                return true;
            }
            return false;
        }
    }

    public static class Snow extends ParticleBlock {
        public Snow(Properties p) { super(p, Kind.POWDER, 500); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) || level.getBlockState(pos.below()).is(Blocks.LAVA)) {
                level.setBlock(pos, ModBlocks.WATER_ELEMENT.get().defaultBlockState(), 3);
                return true;
            }
            for (Direction d : DIRS) {
                if (level.getBlockState(pos.relative(d)).is(ModBlocks.WATER_ELEMENT.get()) && r.nextInt(20) == 0) {
                    level.setBlock(pos.relative(d), Blocks.ICE.defaultBlockState(), 3);
                }
            }
            return false;
        }
    }

    public static class Plant extends ParticleBlock {
        public Plant(Properties p) { super(p, Kind.STATIC, 900); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(12) == 0) {
                level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                return true;
            }
            // grow upward into vine/leaf
            if (r.nextInt(60) == 0) {
                BlockPos up = pos.above();
                if (level.getBlockState(up).isAir()) {
                    level.setBlock(up, r.nextBoolean() ? ModBlocks.LEAF.get().defaultBlockState()
                            : ModBlocks.VINE.get().defaultBlockState(), 3);
                    return true;
                }
            }
            if (r.nextFloat() < (1.0F / 300.0F) * PowderConfig.dropScale())
                level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(
                        level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WHEAT_SEEDS)));
            return false;
        }
    }

    public static class Vine extends ParticleBlock {
        public Vine(Properties p) { super(p, Kind.POWDER, 350); }
        @Override protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource r) {
            if (touchingHeat(level, pos) && r.nextInt(10) == 0) {
                level.setBlock(pos, ModBlocks.FLAME.get().defaultBlockState(), 3);
                return true;
            }
            // creep downward/sideways
            if (r.nextInt(25) == 0) {
                BlockPos n = pos.relative(DIRS[r.nextInt(6)]);
                if (level.getBlockState(n).isAir() && hasSupport(level, n)) {
                    level.setBlock(n, state, 3);
                    return true;
                }
            }
            return false;
        }
        private boolean hasSupport(ServerLevel level, BlockPos pos) {
            for (Direction d : DIRS) {
                BlockState s = level.getBlockState(pos.relative(d));
                if (!s.isAir() && !(s.getBlock() instanceof Vine)) return true;
            }
            return false;
        }
    }

    /* ============================================================ SANDBOXELS BATCH */

    /** DIRTY WATER - murky water: plants clean it, heat boils it, cold freezes it. */
    public static class DirtyWater extends ParticleBlock {
        public DirtyWater(Properties p) { super(p, Kind.LIQUID, 1005, 10); }
    }

    /** AMALGAM - mercury alloy. Salt water attacks it and frees the mercury again. */
    public static class Amalgam extends ParticleBlock {
        public Amalgam(Properties p) { super(p, Kind.POWDER, 13920); }
    }

    /** RAD GLASS - glass that soaked up radiation and keeps re-emitting it. */
    public static class RadGlass extends ParticleBlock {
        public RadGlass(Properties p) { super(p, Kind.STATIC, 2500); }
    }

    /** Generic periodic-table element: kind and density come from its table row. */
    public static class Periodic extends ParticleBlock {
        public Periodic(Properties p, Kind kind, int density) { super(p, kind, density); }
    }
    /** hydrogen_peroxide - compound from the classic-chemistry batch. */
    public static class HydrogenPeroxide extends ParticleBlock {
        public HydrogenPeroxide(Properties p) { super(p, Kind.LIQUID, 1450, 4); }
    }
    /** iodide - compound from the classic-chemistry batch. */
    public static class Iodide extends ParticleBlock {
        public Iodide(Properties p) { super(p, Kind.POWDER, 1660); }
    }
    /** foam - compound from the classic-chemistry batch. */
    public static class Foam extends ParticleBlock {
        public Foam(Properties p) { super(p, Kind.GAS, 2); }
    }
    /** sugar - compound from the classic-chemistry batch. */
    public static class Sugar extends ParticleBlock {
        public Sugar(Properties p) { super(p, Kind.POWDER, 1590); }
    }
    /** sulfuric_acid - compound from the classic-chemistry batch. */
    public static class SulfuricAcid extends ParticleBlock {
        public SulfuricAcid(Properties p) { super(p, Kind.LIQUID, 1840, 4); }
    }
    /** nitric_acid - compound from the classic-chemistry batch. */
    public static class NitricAcid extends ParticleBlock {
        public NitricAcid(Properties p) { super(p, Kind.LIQUID, 1510, 2); }
    }
    /** nitrogen_dioxide - compound from the classic-chemistry batch. */
    public static class NitrogenDioxide extends ParticleBlock {
        public NitrogenDioxide(Properties p) { super(p, Kind.GAS, 3); }
    }
    /** copper_nitrate - compound from the classic-chemistry batch. */
    public static class CopperNitrate extends ParticleBlock {
        public CopperNitrate(Properties p) { super(p, Kind.LIQUID, 1900, 2); }
    }
    /** baking_soda - compound from the classic-chemistry batch. */
    public static class BakingSoda extends ParticleBlock {
        public BakingSoda(Properties p) { super(p, Kind.POWDER, 2220); }
    }
    /** vinegar - compound from the classic-chemistry batch. */
    public static class Vinegar extends ParticleBlock {
        public Vinegar(Properties p) { super(p, Kind.LIQUID, 1010, 1); }
    }
    /** sodium_acetate - compound from the classic-chemistry batch. */
    public static class SodiumAcetate extends ParticleBlock {
        public SodiumAcetate(Properties p) { super(p, Kind.LIQUID, 1300, 2); }
    }
    /** sodium_acetate_solid - compound from the classic-chemistry batch. */
    public static class SodiumAcetateSolid extends ParticleBlock {
        public SodiumAcetateSolid(Properties p) { super(p, Kind.POWDER, 1700); }
    }

    /** YEAST - living powder that ferments sugar when warm. */
    public static class Yeast extends ParticleBlock {
        public Yeast(Properties p) { super(p, Kind.POWDER, 900); }
    }
    /** beef - food element. */
    public static class Beef extends ParticleBlock {
        public Beef(Properties p) { super(p, Kind.POWDER, 1000); }
    }
    /** bread - food element. */
    public static class Bread extends ParticleBlock {
        public Bread(Properties p) { super(p, Kind.POWDER, 300); }
    }
    /** egg - food element. */
    public static class Egg extends ParticleBlock {
        public Egg(Properties p) { super(p, Kind.POWDER, 1030); }
    }
    /** honey - food element. */
    public static class Honey extends ParticleBlock {
        public Honey(Properties p) { super(p, Kind.LIQUID, 1420, 8); }
    }
    /** milk - food element. */
    public static class Milk extends ParticleBlock {
        public Milk(Properties p) { super(p, Kind.LIQUID, 1030, 2); }
    }
    /** apple - food element. */
    public static class Apple extends ParticleBlock {
        public Apple(Properties p) { super(p, Kind.POWDER, 800); }
    }
    /** carrot - food element. */
    public static class Carrot extends ParticleBlock {
        public Carrot(Properties p) { super(p, Kind.POWDER, 700); }
    }
    /** potato - food element. */
    public static class Potato extends ParticleBlock {
        public Potato(Properties p) { super(p, Kind.POWDER, 800); }
    }
    /** wheat - food element. */
    public static class Wheat extends ParticleBlock {
        public Wheat(Properties p) { super(p, Kind.POWDER, 700); }
    }
    /** pork - food element. */
    public static class Pork extends ParticleBlock {
        public Pork(Properties p) { super(p, Kind.POWDER, 1000); }
    }
    /** chicken - food element. */
    public static class Chicken extends ParticleBlock {
        public Chicken(Properties p) { super(p, Kind.POWDER, 900); }
    }

    /** yolk - rich liquid from a broken egg. */
    public static class Yolk extends ParticleBlock {
        public Yolk(Properties p) { super(p, Kind.LIQUID, 1020, 6); }
    }

}
