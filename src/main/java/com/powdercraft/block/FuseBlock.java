package com.powdercraft.block;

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
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * FUSE: a solid that burns along its length when lit by heat or redstone, lighting the next piece and
 * dropping a hot spark next to anything it touches.
 */
public class FuseBlock extends Block {
    public static final BooleanProperty LIT = BlockStateProperties.LIT;

    private final int burnDelay;
    private final boolean embers;

    public FuseBlock(Properties properties, int burnDelay, boolean embers) {
        super(properties);
        this.burnDelay = burnDelay;
        this.embers = embers;
        registerDefaultState(stateDefinition.any().setValue(LIT, Boolean.FALSE));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(LIT);
    }

    private boolean shouldIgnite(Level level, BlockPos pos) {
        if (level.hasNeighborSignal(pos)) {
            return true;
        }
        for (Direction d : Direction.values()) {
            if (ParticleBlock.isHot(level.getBlockState(pos.relative(d)))) {
                return true;
            }
        }
        return false;
    }

    private void ignite(Level level, BlockPos pos, BlockState state) {
        if (state.getValue(LIT)) {
            return;
        }
        level.setBlock(pos, state.setValue(LIT, Boolean.TRUE), 3);
        level.scheduleTick(pos, this, burnDelay);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
        if (!level.isClientSide && !state.getValue(LIT) && shouldIgnite(level, pos)) {
            ignite(level, pos, state);
        }
    }

    @Override
    public void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos from, boolean moving) {
        if (!level.isClientSide && !state.getValue(LIT) && shouldIgnite(level, pos)) {
            ignite(level, pos, state);
        }
    }

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (com.powdercraft.SimPause.isPaused() || !com.powdercraft.SimChunks.awake(level, pos)) {
            level.scheduleTick(pos, this, 4);
            return;
        }
        if (!state.getValue(LIT)) {
            return;
        }
        BlockState spark = ModBlocks.FLAME.get().defaultBlockState();
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            BlockState ns = level.getBlockState(n);
            if (ns.getBlock() instanceof FuseBlock fuse && !ns.getValue(LIT)) {
                fuse.ignite(level, n, ns);
            } else if (ns.isAir() && random.nextInt(2) == 0) {
                level.setBlock(n, spark, 3);
            }
        }
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
    }
}
