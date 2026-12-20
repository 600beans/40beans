package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.compat.MekanismCompat;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.common.Tags;

/**
 * A moving energy particle (neutron, photon, electron, proton, graviton). It flies in a straight line,
 * one block per step, passing through matter and reacting with anything that implements an energy handler.
 * Water absorbs it, solid walls reflect or kill it depending on the type.
 */
public class EnergyBlock extends Block {

    public enum Type { NEUTRON, PHOTON, ELECTRON, PROTON, GRAVITON }

    public static final DirectionProperty FACING = BlockStateProperties.FACING;
    /** Sub-atomic particles are 1-2 px big in The Powder Toy, not full blocks. */
    private static final VoxelShape SHAPE_POINT = Block.box(7.0D, 7.0D, 7.0D, 9.0D, 9.0D, 9.0D);
    private static final VoxelShape SHAPE_NUCLEON = Block.box(6.5D, 6.5D, 6.5D, 9.5D, 9.5D, 9.5D);
    private static final VoxelShape SHAPE_GRAVITON = Block.box(6.0D, 6.0D, 6.0D, 10.0D, 10.0D, 10.0D);

    private final Type type;
    private final int lifeDivisor;
    private final VoxelShape shape;

    /** @param lifeDivisor each step the particle has a 1-in-lifeDivisor chance to fizzle out */
    public EnergyBlock(Properties properties, Type type, int lifeDivisor) {
        super(properties);
        this.type = type;
        this.lifeDivisor = lifeDivisor;
        this.shape = switch (type) {
            case PHOTON, ELECTRON -> SHAPE_POINT;
            case GRAVITON -> SHAPE_GRAVITON;
            default -> SHAPE_NUCLEON;
        };
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    public Type type() {
        return type;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getNearestLookingDirection());
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return shape;
    }

    @Override
    public boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Override
    public float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    /* ------------------------------------------------------------------ simulation */

    private void schedule(Level level, BlockPos pos) {
        level.scheduleTick(pos, this, PowderConfig.ENERGY_DELAY.get());
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
        if (!level.isClientSide) {
            schedule(level, pos);
        }
    }

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (com.powdercraft.SimPause.isPaused()) {
            schedule(level, pos);   // stay frozen but keep ticking so it resumes with the world
            return;
        }
        if (!com.powdercraft.SimChunks.awake(level, pos)) {
            level.scheduleTick(pos, this, 20);
            return;
        }
        trail(level, pos);
        int life = type == Type.PHOTON ? lifeDivisor * 3 : lifeDivisor;
        if (random.nextInt(Math.max(1, life)) == 0) {
            level.removeBlock(pos, false);
            return;
        }
        if (type == Type.GRAVITON && PowderConfig.GRAVITY_ENABLED.get()) {
            pull(level, pos);
        }

        Direction dir = state.getValue(FACING);
        BlockPos to = pos.relative(dir);
        if (level.isOutsideBuildHeight(to)) {
            level.removeBlock(pos, false);
            return;
        }
        BlockState t = level.getBlockState(to);
        Block tb = t.getBlock();

        // 1) reactive blocks may absorb us
        if (tb instanceof ParticleBlock pb && pb.onEnergyHit(level, to, t, this, random)) {
            level.removeBlock(pos, false);
            return;
        }
        // 2) fly through other particles, energy and free space
        if (tb instanceof EnergyBlock || (tb instanceof ParticleBlock pb2 && pb2.kind() != ParticleBlock.Kind.STATIC)) {
            swap(level, pos, to, state, t);
            return;
        }
        if (t.isAir() || (t.canBeReplaced() && t.getFluidState().isEmpty())) {
            swap(level, pos, to, state, Blocks.AIR.defaultBlockState());
            return;
        }
        // 3) vanilla fluids and solids
        hitSolid(level, pos, to, state, t, dir, random);
    }

    private void swap(ServerLevel level, BlockPos from, BlockPos to, BlockState me, BlockState other) {
        level.setBlock(to, me, 3);
        level.setBlock(from, other, 3);
        schedule(level, to);
        if (other.getBlock() instanceof EnergyBlock) {
            schedule(level, from);
        }
    }

    private void turn(ServerLevel level, BlockPos pos, BlockState state, Direction newDir) {
        level.setBlock(pos, state.setValue(FACING, newDir), 3);
        schedule(level, pos);
    }

    private void hitSolid(ServerLevel level, BlockPos pos, BlockPos to, BlockState state, BlockState t,
                          Direction dir, RandomSource r) {
        if (!t.getFluidState().isEmpty()) {
            // Photons boil water; electrons spark-freeze; others absorb
            if (type == Type.PHOTON && t.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && r.nextInt(3) == 0) {
                level.setBlock(to, ModBlocks.STEAM.get().defaultBlockState(), 3);
            } else if (type == Type.ELECTRON && t.getFluidState().is(net.minecraft.tags.FluidTags.WATER) && r.nextInt(4) == 0) {
                level.setBlock(to, Blocks.ICE.defaultBlockState(), 3);
            }
            level.removeBlock(pos, false);
            return;
        }
        switch (type) {
            case PHOTON -> {
                // transmit through glass (refraction-ish: keep heading)
                if (isGlass(t)) {
                    BlockPos p = to;
                    int n = 0;
                    while (n < 16 && isGlass(level.getBlockState(p))) {
                        p = p.relative(dir);
                        n++;
                    }
                    if (level.getBlockState(p).isAir() || level.getBlockState(p).canBeReplaced()) {
                        level.setBlock(p, state, 3);
                        level.removeBlock(pos, false);
                        schedule(level, p);
                        return;
                    }
                }
                // water: slow + occasional steam, else refract randomly
                if (t.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) {
                    if (r.nextInt(8) == 0) level.setBlock(to, ModBlocks.STEAM.get().defaultBlockState(), 3);
                    Direction bend = r.nextBoolean() ? dir.getClockWise() : dir.getCounterClockWise();
                    if (r.nextInt(3) == 0) bend = dir;
                    turn(level, pos, state, bend);
                    return;
                }
                if (t.is(Blocks.SAND) && r.nextInt(8) == 0) {
                    level.setBlock(to, Blocks.GLASS.defaultBlockState(), 3);
                    level.removeBlock(pos, false);
                    return;
                }
                if ((t.is(Blocks.OAK_LOG) || t.is(Blocks.OAK_PLANKS) || t.is(ModBlocks.WOOD.get())) && r.nextInt(6) == 0) {
                    level.setBlock(to, ModBlocks.COAL_DUST.get().defaultBlockState(), 3);
                    level.removeBlock(pos, false);
                    return;
                }
                if (t.isFlammable(level, to, dir.getOpposite()) && r.nextInt(8) == 0) {
                    level.setBlock(to, Blocks.FIRE.defaultBlockState(), 3);
                    // photon continues
                }
                // Specular bounce: prefer axis reflection; metals bounce cleanly
                boolean metal = t.getSoundType() == SoundType.METAL
                        || t.is(Blocks.IRON_BLOCK) || t.is(Blocks.GOLD_BLOCK)
                        || t.is(Blocks.COPPER_BLOCK) || t.is(ModBlocks.CONTAINMENT_CASING.get());
                Direction bounce;
                if (metal || r.nextInt(4) != 0) {
                    bounce = dir.getOpposite();
                    // slight scatter
                    if (!metal && r.nextInt(5) == 0) {
                        bounce = r.nextBoolean() ? dir.getClockWise() : dir.getCounterClockWise();
                    }
                } else {
                    bounce = Direction.getRandom(r);
                }
                // rare absorption on dark blocks
                if (!metal && r.nextInt(12) == 0) {
                    level.removeBlock(pos, false);
                    return;
                }
                turn(level, pos, state, bounce);
            }
            case NEUTRON -> {
                Boom.Kind radKind = null;
                if (t.getBlock() instanceof Elements.Uranium) radKind = Boom.Kind.URANIUM_BLAST;
                else if (t.getBlock() instanceof Elements.Plutonium) radKind = Boom.Kind.PLUTONIUM_BLAST;
                else if (t.getBlock() instanceof Elements.Polonium) radKind = Boom.Kind.POLONIUM_BLAST;
                else if (t.getBlock() instanceof Elements.Thorium) radKind = Boom.Kind.THORIUM_BLAST;
                if (radKind != null) {
                    level.setBlock(to, Blocks.AIR.defaultBlockState(), 3);
                    // The fissile block was cleared at `to`; the neutron's old cell must not become the flash.
                    Boom.later(level, to, 3.5F, radKind, 500.0F);
                    level.removeBlock(pos, false);
                    return;
                }
                if (t.is(Blocks.STONE) && r.nextInt(40) == 0) {
                    level.setBlock(to, ModBlocks.URANIUM.get().defaultBlockState(), 3);
                }
                if (r.nextInt(5) < 2) level.removeBlock(pos, false);
                else turn(level, pos, state, Direction.getRandom(r));
            }
            case ELECTRON -> {
                if (t.getBlock() instanceof ParticleBlock pb && pb.kind() != ParticleBlock.Kind.STATIC && r.nextInt(3) == 0) {
                    Direction kick = Direction.getRandom(r);
                    BlockPos kickTo = to.relative(kick);
                    if (level.getBlockState(kickTo).isAir()) {
                        level.setBlock(kickTo, t, 3);
                        level.setBlock(to, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                if (t.isFlammable(level, to, dir.getOpposite()) && r.nextInt(4) == 0) {
                    level.setBlock(to, Blocks.FIRE.defaultBlockState(), 3);
                }
                if (r.nextInt(8) == 0) {
                    Direction d = Direction.getRandom(r);
                    BlockPos np = pos.relative(d);
                    if (level.getBlockState(np).isAir()) {
                        level.setBlock(np, ModBlocks.PHOTON.get().defaultBlockState().setValue(FACING, d), 3);
                    }
                }
                level.removeBlock(pos, false);
            }
            case PROTON -> {
                float hardness = t.getDestroySpeed(level, to);
                if (hardness >= 0.5F && hardness <= 5.0F && !t.hasBlockEntity() && r.nextInt(18) == 0) {
                    Block product;
                    if (t.is(Blocks.IRON_BLOCK) || t.is(Blocks.IRON_ORE)) {
                        product = ModBlocks.URANIUM.get();
                        MekanismCompat.dropFromReaction(level, to, "iron_dust", 0.6F * PowderConfig.dropScale());
                        MekanismCompat.dropFromReaction(level, to, "dirty_iron", 0.3F * PowderConfig.dropScale());
                    } else if (t.is(Blocks.GOLD_BLOCK) || t.is(Blocks.GOLD_ORE)) {
                        product = ModBlocks.PLUTONIUM.get();
                        MekanismCompat.dropFromReaction(level, to, "gold_dust", 0.5F * PowderConfig.dropScale());
                    } else if (t.is(Blocks.COPPER_BLOCK) || t.is(Blocks.COPPER_ORE) || t.is(Blocks.RAW_COPPER_BLOCK)) {
                        product = Blocks.RAW_COPPER_BLOCK;
                        MekanismCompat.dropFromReaction(level, to, "copper_dust", 0.6F * PowderConfig.dropScale());
                    } else if (t.is(Blocks.COBBLESTONE) || t.is(Blocks.STONE)) {
                        product = Blocks.IRON_ORE;
                        MekanismCompat.dropFromReaction(level, to, "tin", 0.2F * PowderConfig.dropScale());
                        MekanismCompat.dropFromReaction(level, to, "lead", 0.15F * PowderConfig.dropScale());
                        MekanismCompat.dropFromReaction(level, to, "osmium", 0.12F * PowderConfig.dropScale());
                    } else if (t.is(Blocks.SAND)) product = Blocks.GLASS;
                    else product = r.nextBoolean() ? ModBlocks.URANIUM.get() : ModBlocks.PLUTONIUM.get();
                    level.setBlock(to, product.defaultBlockState(), 3);
                }
                level.removeBlock(pos, false);
            }
            case GRAVITON -> {
                // local pull of particles into impact point
                for (Direction d : Direction.values()) {
                    BlockPos n = to.relative(d);
                    BlockState ns = level.getBlockState(n);
                    if (ns.getBlock() instanceof ParticleBlock && r.nextInt(2) == 0 && level.getBlockState(to).isAir()) {
                        level.setBlock(to, ns, 3);
                        level.setBlock(n, Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                if (r.nextInt(5) == 0) {
                    Direction d = Direction.getRandom(r);
                    BlockPos np = pos.relative(d);
                    if (level.getBlockState(np).isAir())
                        level.setBlock(np, ModBlocks.PHOTON.get().defaultBlockState().setValue(FACING, d), 3);
                }
                level.removeBlock(pos, false);
            }
            default -> level.removeBlock(pos, false);
        }
    }

    private static boolean isGlass(BlockState s) {
        return s.is(Tags.Blocks.GLASS) || s.is(Tags.Blocks.GLASS_PANES);
    }

    /** A tiny plus-shaped pixel in the element's own colour. */
    private void trail(ServerLevel level, BlockPos pos) {
        if (level.getRandom().nextInt(3) != 0) return;
        int rgb = switch (type) {
            case PHOTON -> 0xFFE660;
            case ELECTRON -> 0x4A8CFF;
            case NEUTRON -> 0xE8E8F0;
            case PROTON -> 0xFF5A5A;
            case GRAVITON -> 0x9060FF;
        };
        level.sendParticles(com.powdercraft.PlusParticleOptions.color(rgb, 0.85F, 0.16F),
                pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                1, 0.06D, 0.06D, 0.06D, 0.005D);
    }

    private void pull(ServerLevel level, BlockPos pos) {
        int radius = Math.min(24, Math.max(1, PowderConfig.GRAVITON_SAMPLE_RADIUS.get()));
        AABB box = new AABB(pos).inflate(radius);
        Vec3 c = Vec3.atCenterOf(pos);
        double strength = PowderConfig.GRAVITY_ENTITY_PULL_STRENGTH.get() * 6.0D;
        double cap = PowderConfig.GRAVITY_ENTITY_PULL_CAP.get();
        for (Entity e : level.getEntities((Entity) null, box, ent -> !ent.isSpectator())) {
            Vec3 d = c.subtract(e.position());
            double len = d.length();
            if (len < 0.4D) continue;
            e.setDeltaMovement(e.getDeltaMovement().add(d.scale(0.5D * Math.min(cap, strength) / len)));
            e.hurtMarked = true;
            if (e instanceof net.minecraft.server.level.ServerPlayer sp) {
                com.powdercraft.GravitonFlight.launch(sp);
            }
        }
        RandomSource r = level.getRandom();
        float chance = Math.min(PowderConfig.GRAVITON_PULL_CHANCE.get().floatValue(),
                PowderConfig.GRAVITON_SPEED_BLOCKS_PER_SECOND.get().floatValue() / 20.0F);
        int maxSteps = Math.max(1, PowderConfig.GRAVITON_PULL_BLOCKS.get());
        int r2 = Math.min(radius * radius, 12 + radius * radius / 4);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dy * dy + dz * dz > r2) continue;
                    BlockPos n = pos.offset(dx, dy, dz);
                    BlockState ns = level.getBlockState(n);
                    if (!(ns.getBlock() instanceof ParticleBlock pb) || pb.kind() == ParticleBlock.Kind.STATIC) continue;
                    if (r.nextFloat() > chance) continue;
                    int sx = Integer.signum(-dx), sy = Integer.signum(-dy), sz = Integer.signum(-dz);
                    BlockPos from = n;
                    for (int step = 0; step < maxSteps; step++) {
                        BlockPos toward = from.offset(sx, sy, sz);
                        if (!level.getBlockState(toward).isAir()) break;
                        level.setBlock(toward, ns, 3);
                        level.setBlock(from, Blocks.AIR.defaultBlockState(), 3);
                        from = toward;
                        if (from.equals(pos)) break;
                    }
                }
            }
        }
    }

    @Override
    public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
        if (level.isClientSide) {
            return;
        }
        switch (type) {
            case NEUTRON -> {
                if (entity instanceof LivingEntity living) {
                    living.addEffect(new MobEffectInstance(MobEffects.POISON, 80));
                }
            }
            case PHOTON -> entity.setSecondsOnFire(2);
            case ELECTRON -> entity.hurt(level.damageSources().lightningBolt(), 2.0F);
            case PROTON -> entity.hurt(level.damageSources().generic(), 2.0F);
            default -> { }
        }
    }
}
