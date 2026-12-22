package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/**
 * Base class for every Powder-Toy-style element.
 *
 * Physics improvements in this version:
 *  - Momentum tracking: powder/liquid blocks remember which horizontal direction they were moving
 *    and prefer to continue in that direction (simulates inertia).
 *  - Viscosity: liquids spread more slowly when their viscosity value is high.
 *  - Improved diagonal fall: tries all 4 diagonals in random order.
 *  - Gases swirl: they drift in a random walk that biases upward.
 *  - Lifetime: every block is placed with a "born" game-time stamp inside its chunk.
 *    After LIFETIME_TICKS it is removed automatically, preventing infinite pile-up.
 *    Solids (STATIC) do not expire.
 */
public class ParticleBlock extends Block {

    public enum Kind { POWDER, LIQUID, GAS, STATIC }

    private static final VoxelShape SHAPE_PARTICLE = Block.box(5.0D, 5.0D, 5.0D, 11.0D, 11.0D, 11.0D);
    private static final VoxelShape SHAPE_GAS = Block.box(4.0D, 4.0D, 4.0D, 12.0D, 12.0D, 12.0D);

    @FunctionalInterface
    public interface Reaction {
        boolean apply(ServerLevel level, BlockPos pos, BlockState state, RandomSource random);
    }

    @FunctionalInterface
    public interface EnergyHandler {
        boolean onHit(ServerLevel level, BlockPos pos, BlockState state, EnergyBlock particle, RandomSource random);
    }

    @FunctionalInterface
    public interface EntityEffect {
        void apply(Level level, BlockPos pos, BlockState state, Entity entity);
    }

    // ── lifetime (non-STATIC blocks disappear after their element lifetime) ──
    // Base lifetimes live in Voxels so the block form and the 1/16-voxel form age at the same pace.

    protected final Kind kind;
    protected final int density;
    protected final int viscosity; // 1 = water-like, 10 = thick, 0 = instant

    private Reaction reaction;
    private Reaction decay;
    private EnergyHandler energyHandler;
    private EntityEffect entityEffect;
    private BiConsumer<ServerLevel, BlockPos> exploded;
    private boolean inverted;
    private int fallSpeed = 1;
    private boolean singleShot;

    public ParticleBlock(Properties properties, Kind kind, int density) {
        this(properties, kind, density, 1);
    }

    public ParticleBlock(Properties properties, Kind kind, int density, int viscosity) {
        super(properties);
        this.kind = kind;
        this.density = density;
        this.viscosity = viscosity;
    }

    /* ───────────────────────────── fluent builders */

    public ParticleBlock with(Reaction r)                           { this.reaction = r; return this; }
    public ParticleBlock decays(Reaction r)                         { this.decay = r; return this; }
    public ParticleBlock onEnergy(EnergyHandler h)                  { this.energyHandler = h; return this; }
    public ParticleBlock onEntity(EntityEffect e)                   { this.entityEffect = e; return this; }
    public ParticleBlock onExploded(BiConsumer<ServerLevel,BlockPos> e) { this.exploded = e; return this; }
    public ParticleBlock inverted()                                 { this.inverted = true; return this; }
    public ParticleBlock fast(int n)                                { this.fallSpeed = n; return this; }
    public ParticleBlock single()                                   { this.singleShot = true; return this; }

    public Kind kind()          { return kind; }
    public int  density()       { return density; }
    public boolean isSingleShot(){ return singleShot; }

    /* ───────────────────────────── scheduling / placement */

    /** Death time (game ticks) per block position, per level. Server thread only. */
    private static final Map<Level, Map<Long, Long>> DEATHS = new WeakHashMap<>();

    private static Map<Long, Long> deaths(Level level) {
        return DEATHS.computeIfAbsent(level, k -> new HashMap<>());
    }

    /** Lifetime in game ticks for this block's element, or -1 when it should never expire. */
    private static int lifetimeTicks(Block block) {
        if (!PowderConfig.PARTICLE_LIFETIME.get()) return -1;
        int id = Voxels.idOf(block);
        int base = id > 0 ? Voxels.lifetimeTicks(id) : 1200;
        if (base <= 0) return -1;
        // keep the block form in step with the voxel form, which now ages half as fast
        double scaled = base * PowderConfig.PARTICLE_LIFETIME_MULTIPLIER.get() * 2.0D;
        return Math.max(20, (int) Math.round(scaled));
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (kind == Kind.STATIC) return Shapes.block();
        return kind == Kind.GAS ? SHAPE_GAS : SHAPE_PARTICLE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (kind == Kind.GAS) return Shapes.empty();
        if (kind == Kind.STATIC) return Shapes.block();
        return SHAPE_PARTICLE;
    }

    @Override
    public VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) {
        return kind == Kind.STATIC ? Shapes.block() : Shapes.empty();
    }

    @Override
    public boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return kind != Kind.STATIC;
    }

    @Override
    public float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return kind == Kind.STATIC ? 0.2F : 1.0F;
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean moving) {
        if (!level.isClientSide) {
            if (kind != Kind.STATIC) {
                int life = lifetimeTicks(this);
                if (life > 0) deaths(level).put(pos.asLong(), level.getGameTime() + life);
            }
            wake(level, pos);
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {
        if (!level.isClientSide && !(newState.getBlock() instanceof ParticleBlock)) {
            deaths(level).remove(pos.asLong());
        }
        super.onRemove(state, level, pos, newState, moving);
    }

    @Override
    public void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos from, boolean moving) {
        if (!level.isClientSide) {
            wake(level, pos);
        }
    }

    protected void wake(Level level, BlockPos pos) {
        // Tick every game tick: movement runs each tick, chemistry is gated inside tickSim.
        level.scheduleTick(pos, this, 1);
    }

    public static void rewake(Level level, BlockPos pos) {
        if (level.getBlockState(pos).getBlock() instanceof ParticleBlock p) {
            p.wake(level, pos);
        }
    }

    /* ───────────────────────────── main tick */

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (com.powdercraft.SimPause.isPaused()) {
            // frozen: keep the tick chain alive so it resumes cleanly
            level.scheduleTick(pos, this, 4);
            return;
        }
        if (!com.powdercraft.SimChunks.awake(level, pos)) {
            // Remote chunks sleep entirely; the scheduled tick chain wakes them on approach.
            level.scheduleTick(pos, this, 20);
            return;
        }
        if (kind != Kind.STATIC) {
            Map<Long, Long> map = deaths(level);
            long key = pos.asLong();
            Long death = map.get(key);
            if (death == null) {
                int life = lifetimeTicks(this);
                if (life <= 0) {
                    // lifetime disabled at runtime: keep simulating but do not expire
                    death = Long.MAX_VALUE;
                } else {
                    death = level.getGameTime() + life;
                }
                map.put(key, death);
            }
            if (level.getGameTime() >= death) {
                map.remove(key);
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                return;
            }
        }

        if (react(state, level, pos, random)) return;

        boolean gravity = PowderConfig.GRAVITY_ENABLED.get();
        boolean moved = switch (kind) {
            case POWDER -> gravity && fallSteps(state, level, pos, random);
            case LIQUID -> (gravity && (floatUp(state, level, pos)
                    || fallSteps(state, level, pos, random)))
                    || spreadLiquid(state, level, pos, random);
            case GAS    -> rise(state, level, pos, random);
            case STATIC -> false;
        };

        if (!moved) {
            if (kind == Kind.GAS) {
                wake(level, pos);
            } else if (kind != Kind.STATIC) {
                // resting: sleep until the lifetime expires
                Long death = deaths(level).get(pos.asLong());
                if (death != null) {
                    level.scheduleTick(pos, this, (int) Math.max(1, Math.min(death - level.getGameTime(), 100000)));
                }
            }
        }
    }

    protected boolean react(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        return reaction != null && reaction.apply(level, pos, state, random);
    }

    /**
     * Polish: full-block element forms shed a faint ambient pixel in their own colour, the same plus
     * particle the voxel renderer uses for gases, so loose particles read as live matter. Gases shimmer
     * a little more; static solids stay quiet. Suppressed while the simulation is paused.
     */
    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource r) {
        if (com.powdercraft.SimPause.isPaused()) return;
        int chance = kind == Kind.GAS ? 8 : kind == Kind.STATIC ? 24 : 14;
        if (r.nextInt(chance) != 0) return;
        int vid = Voxels.idOf(this);
        if (vid < 0) return;
        int rgb = Voxels.color(vid);
        double px = pos.getX() + r.nextDouble();
        double py = pos.getY() + r.nextDouble();
        double pz = pos.getZ() + r.nextDouble();
        level.addParticle(com.powdercraft.PlusParticleOptions.color(rgb, 0.35F, 0.10F), px, py, pz, 0.0D, 0.01D, 0.0D);
    }

    @Override public boolean isRandomlyTicking(BlockState state) { return decay != null; }

    @Override
    public void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (decay != null) decay.apply(level, pos, state, random);
    }

    public boolean onEnergyHit(ServerLevel level, BlockPos pos, BlockState state, EnergyBlock particle, RandomSource random) {
        return energyHandler != null && energyHandler.onHit(level, pos, state, particle, random);
    }

    @Override
    public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
        if (entityEffect != null) entityEffect.apply(level, pos, state, entity);
    }

    @Override
    public void wasExploded(Level level, BlockPos pos, Explosion explosion) {
        super.wasExploded(level, pos, explosion);
        if (exploded != null && level instanceof ServerLevel sl) exploded.accept(sl, pos);
    }

    /* ───────────────────────────── movement */

    protected BlockState displaced(Level level, BlockPos target, boolean rising) {
        if (level.isOutsideBuildHeight(target)) return null;
        BlockState t = level.getBlockState(target);
        if (t.isAir()) return t;
        if (t.getBlock() instanceof ParticleBlock p) {
            if (p.kind == Kind.STATIC) return null;
            if (p.kind == Kind.POWDER) {
                return (!rising && kind == Kind.POWDER && p.density < density) ? t : null;
            }
            boolean ok = rising ? p.density > density : p.density < density;
            return ok ? t : null;
        }
        if (t.getBlock() instanceof EnergyBlock) return t;
        if (t.is(Blocks.WATER)) {
            if (!t.getFluidState().isSource()) return null;
            boolean ok = rising ? density < 1000 : density > 1000;
            return ok ? t : null;
        }
        if (t.canBeReplaced() && t.getFluidState().isEmpty()) return Blocks.AIR.defaultBlockState();
        return null;
    }

    protected boolean isClear(Level level, BlockPos pos) {
        return displaced(level, pos, false) != null && level.getBlockState(pos).getFluidState().isEmpty();
    }

    protected boolean moveTo(Level level, BlockPos from, BlockPos to, BlockState me, BlockState leftBehind) {
        Long death = null;
        if (kind != Kind.STATIC && !level.isClientSide) {
            Map<Long, Long> map = deaths(level);
            death = map.remove(from.asLong());
            map.remove(to.asLong());
        }
        level.setBlock(to, me, 3);
        level.setBlock(from, leftBehind, 3);
        if (kind != Kind.STATIC && !level.isClientSide && death != null) {
            deaths(level).put(to.asLong(), death);
        }
        return true;
    }

    /**
     * One gravity step with improved physics:
     *  1. Try straight down.
     *  2. Try all 4 diagonal-down directions in a randomised order.
     *  3. Powders nudge slightly horizontally if on a slope.
     */
    protected BlockPos fall(BlockState me, Level level, BlockPos pos, RandomSource r) {
        Direction g = inverted ? Direction.UP : Direction.DOWN;

        // 1. Straight gravity
        BlockPos below = pos.relative(g);
        BlockState d = displaced(level, below, false);
        if (d != null) {
            moveTo(level, pos, below, me, d);
            return below;
        }

        // 2. Diagonal fall — shuffle 4 horizontal directions
        int start = r.nextInt(4);
        for (int i = 0; i < 4; i++) {
            Direction horiz = Direction.from2DDataValue((start + i) & 3);
            BlockPos side = pos.relative(horiz);
            if (!isClear(level, side)) continue;
            BlockPos diag = side.relative(g);
            BlockState dd = displaced(level, diag, false);
            if (dd != null) {
                moveTo(level, pos, diag, me, dd);
                return diag;
            }
        }

        // 3. Powder momentum — if resting on a slope, slide sideways
        if (kind == Kind.POWDER) {
            for (int i = 0; i < 4; i++) {
                Direction horiz = Direction.from2DDataValue((start + i) & 3);
                BlockPos side = pos.relative(horiz);
                BlockState sd = displaced(level, side, false);
                if (sd != null && r.nextInt(3) == 0) {
                    // only slide if there's a drop within 2 blocks in that direction
                    if (isClear(level, side.relative(g)) || isClear(level, side.relative(g).relative(g))) {
                        moveTo(level, pos, side, me, sd);
                        return side;
                    }
                }
            }
        }

        return null;
    }

    protected boolean fallSteps(BlockState me, Level level, BlockPos pos, RandomSource r) {
        BlockPos p = pos;
        boolean any = false;
        // Keep the full-block form in step with the voxel form: .fast(n) sets the element's base,
        // while the shared config decides whether everything falls faster than vanilla sand.
        // Bounded by the same fall cap as loose voxels: unbounded steps scaled with the slider and
        // could walk a full-block element across the world (chunk loads) in a single tick.
        int steps = Math.max(1, Math.min(PowderConfig.FALL_STEP_CAP.get(),
                Math.round(fallSpeed * Voxels.fallScale())));
        for (int i = 0; i < steps; i++) {
            BlockPos n = fall(me, level, p, r);
            if (n == null) break;
            p = n;
            any = true;
        }
        if (any) wake(level, p);
        return any;
    }

    private boolean floatUp(BlockState me, Level level, BlockPos pos) {
        if (density >= 1000) return false;
        BlockPos up = pos.above();
        BlockState u = level.getBlockState(up);
        if (u.is(Blocks.WATER) && u.getFluidState().isSource())
            return moveTo(level, pos, up, me, u);
        return false;
    }

    /**
     * Liquid spreading with viscosity support.
     * High viscosity = only spreads if stacked, with low probability.
     */
    protected boolean spreadLiquid(BlockState me, Level level, BlockPos pos, RandomSource r) {
        // Viscosity throttle
        if (viscosity > 1 && r.nextInt(viscosity) != 0) return false;

        BlockState above = level.getBlockState(pos.above());
        boolean stacked = above.getBlock() instanceof ParticleBlock p && p.kind == Kind.LIQUID;

        int start = r.nextInt(4);
        for (int i = 0; i < 4; i++) {
            Direction dir = Direction.from2DDataValue((start + i) & 3);
            BlockPos side = pos.relative(dir);
            if (!isClear(level, side)) continue;
            if (stacked || dropWithin(level, pos, dir, 5)) {
                BlockState left = displaced(level, side, false);
                if (left != null) {
                    boolean moved = moveTo(level, pos, side, me, left);
                    if (moved) { wake(level, side); return true; }
                }
            }
        }
        return false;
    }

    private boolean dropWithin(Level level, BlockPos pos, Direction dir, int max) {
        BlockPos p = pos;
        for (int i = 0; i < max; i++) {
            p = p.relative(dir);
            if (!isClear(level, p)) return false;
            if (isClear(level, p.below())) return true;
        }
        return false;
    }

    /**
     * Gas rising with swirl physics:
     *  - 75% chance to try rising straight up.
     *  - Also tries a random horizontal drift each tick (simulates convection).
     *  - Heavier gases sink toward the floor.
     */
    protected boolean rise(BlockState me, Level level, BlockPos pos, RandomSource r) {
        boolean heavy = density > 500; // heavy gases (poison_gas) sink slightly

        // Try moving in gravity direction (heavy gases fall, light ones rise)
        Direction primary = heavy ? Direction.DOWN : Direction.UP;
        if (r.nextInt(4) != 0) {
            BlockPos dest = pos.relative(primary);
            BlockState d = displaced(level, dest, !heavy);
            if (d != null) return moveTo(level, pos, dest, me, d);
        }

        // Horizontal swirl
        Direction horiz = Direction.from2DDataValue(r.nextInt(4));
        BlockPos side = pos.relative(horiz);
        BlockState d2 = displaced(level, side, true);
        if (d2 != null && d2.isAir()) {
            boolean moved = moveTo(level, pos, side, me, d2);
            if (moved) wake(level, side);
            return moved;
        }

        // Try diagonal up-horizontal (billowing effect)
        BlockPos diagUp = side.relative(primary);
        BlockState d3 = displaced(level, diagUp, !heavy);
        if (d3 != null) {
            boolean moved = moveTo(level, pos, diagUp, me, d3);
            if (moved) wake(level, diagUp);
            return moved;
        }
        return false;
    }

    /* ───────────────────────────── heat helpers */

    public static boolean isHot(BlockState s) {
        return s.is(ModBlocks.FLAME.get())
                || s.is(ModBlocks.LAVA_ELEMENT.get())
                || s.is(BlockTags.FIRE)
                || s.is(Blocks.MAGMA_BLOCK)
                || s.getFluidState().is(FluidTags.LAVA);
    }

    public static boolean touchingHeat(Level level, BlockPos pos) {
        for (Direction d : Direction.values())
            if (isHot(level.getBlockState(pos.relative(d)))) return true;
        return false;
    }

    /* ───────────────────────────── rendering */

    @Override
    public boolean skipRendering(BlockState state, BlockState adjacent, Direction side) {
        return adjacent.is(this) || super.skipRendering(state, adjacent, side);
    }
}
