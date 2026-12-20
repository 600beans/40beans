package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

/**
 * VIBRANIUM: stores energy (charge 0..MAX). Glows as it fills.
 * - Passive: absorbs energy particles and heat into charge.
 * - Release: periodically emits stored energy as photons/neutrons/electrons.
 * - Redstone pulse or overcharge: dumps a burst; overcharge can shatter into broken vibranium.
 */
public class VibraniumBlock extends ParticleBlock {
    public static final int MAX_CHARGE = 7;
    public static final IntegerProperty CHARGE = IntegerProperty.create("charge", 0, MAX_CHARGE);

    public VibraniumBlock(Properties properties) {
        super(properties, Kind.STATIC, 3500);
        registerDefaultState(stateDefinition.any().setValue(CHARGE, 0));
        onEnergy((level, pos, state, particle, random) -> {
            addCharge(level, pos, state, 1 + (particle.type() == EnergyBlock.Type.PROTON ? 1 : 0));
            return true; // absorb
        });
        with((level, pos, state, random) -> {
            int charge = state.getValue(CHARGE);
            // heat slowly charges
            if (touchingHeat(level, pos) && random.nextInt(5) == 0) {
                addCharge(level, pos, state, 1);
                return true;
            }
            // redstone: dump stored energy outward
            if (level.hasNeighborSignal(pos) && charge > 0) {
                releaseBurst(level, pos, charge, random);
                level.setBlock(pos, state.setValue(CHARGE, 0), 3);
                return true;
            }
            // full charge lets go on its own after a moment, then starts over
            if (charge >= MAX_CHARGE && random.nextInt(25) == 0) {
                releaseBurst(level, pos, charge, random);
                level.setBlock(pos, state.setValue(CHARGE, 0), 3);
                return true;
            }
            // passive leak: release one particle while charged
            if (charge > 0 && random.nextInt(10) == 0) {
                emitOne(level, pos, random);
                int next = charge - 1;
                level.setBlock(pos, state.setValue(CHARGE, next), 3);
                return true;
            }
            if (charge > 0) rewake(level, pos);
            return false;
        });
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(CHARGE);
    }

    private static void addCharge(ServerLevel level, BlockPos pos, BlockState state, int amount) {
        int charge = Math.min(MAX_CHARGE, state.getValue(CHARGE) + amount);
        if (charge >= MAX_CHARGE && state.getValue(CHARGE) == MAX_CHARGE) {
            // overcharged while already full → violent release + break
            releaseBurst(level, pos, MAX_CHARGE, level.getRandom());
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            float radius = PowderConfig.MAX_BLAST_RADIUS_BLOCKS.get().floatValue();
            level.explode(null, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, radius,
                    Level.ExplosionInteraction.NONE);
            // The blast itself ignites nearby uranium; a vanilla explosion creates no fire block,
            // so without this the fuel just sat there untouched.
            for (Direction d : Direction.values()) {
                Elements.igniteFromBlast(level, pos.relative(d), level.getRandom());
            }
            BlockState broken = ModBlocks.BROKEN_VIBRANIUM.get().defaultBlockState();
            int span = Math.max(0, (int) Math.floor(radius));
            for (int i = 0; i < 8; i++) {
                RandomSource rnd = level.getRandom();
                BlockPos p = pos.offset(rnd.nextInt(span * 2 + 1) - span,
                        rnd.nextInt(span + 1), rnd.nextInt(span * 2 + 1) - span);
                if (level.getBlockState(p).isAir()) level.setBlock(p, broken, 3);
            }
            return;
        }
        level.setBlock(pos, state.setValue(CHARGE, charge), 3);
    }

    private static void emitOne(ServerLevel level, BlockPos pos, RandomSource random) {
        Direction d = Direction.getRandom(random);
        BlockPos np = pos.relative(d);
        if (!level.getBlockState(np).isAir()) return;
        EnergyBlock.Type[] types = {
                EnergyBlock.Type.PHOTON, EnergyBlock.Type.ELECTRON,
                EnergyBlock.Type.NEUTRON, EnergyBlock.Type.PROTON
        };
        EnergyBlock.Type type = types[random.nextInt(types.length)];
        Block block = switch (type) {
            case PHOTON -> ModBlocks.PHOTON.get();
            case ELECTRON -> ModBlocks.ELECTRON.get();
            case NEUTRON -> ModBlocks.NEUTRON.get();
            case PROTON -> ModBlocks.PROTON.get();
            default -> ModBlocks.PHOTON.get();
        };
        level.setBlock(np, block.defaultBlockState().setValue(BlockStateProperties.FACING, d), 3);
    }

    private static void releaseBurst(ServerLevel level, BlockPos pos, int charge, RandomSource random) {
        int n = Math.min(12, 2 + charge * 2);
        for (int i = 0; i < n; i++) emitOne(level, pos, random);
    }
}
