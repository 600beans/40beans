package com.powdercraft.block;

import com.powdercraft.PortalParticleOptions;
import com.powdercraft.world.VoidLab;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/** The thin, animated surface inside a lit osmium frame. Stepping in travels to the particle lab. */
public class OsmiumPortalBlock extends Block {

    public static final EnumProperty<Direction.Axis> AXIS = BlockStateProperties.HORIZONTAL_AXIS;

    public OsmiumPortalBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(AXIS, Direction.Axis.X));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(AXIS);
    }

    @Override
    public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
        if (!level.isClientSide && entity instanceof ServerPlayer player && level instanceof ServerLevel server) {
            VoidLab.tryTeleport(player, server);
        }
    }

    /** Small fast grey motes that die in a few ticks, drifting along the plane of the sheet. */
    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource random) {
        // A paused simulation is a still frame: no new motes, not even the cheap ones.
        if (com.powdercraft.SimPause.isPaused()) return;
        if (random.nextInt(3) != 0) return;
        // AXIS is the in-plane span axis, matching the blockstate models:
        // X means the sheet spans X/Y at a fixed Z; Z means it spans Z/Y at a fixed X.
        boolean spansX = state.getValue(AXIS) == Direction.Axis.X;
        double cx = pos.getX() + 0.5D;
        double cy = pos.getY() + 0.1D + random.nextDouble() * 0.8D;
        double cz = pos.getZ() + 0.5D;
        if (spansX) cx += (random.nextDouble() - 0.5D) * 0.92D;
        else cz += (random.nextDouble() - 0.5D) * 0.92D;

        double vx = spansX ? (random.nextDouble() - 0.5D) * 0.018D : 0.0D;
        double vz = spansX ? 0.0D : (random.nextDouble() - 0.5D) * 0.018D;
        double vy = 0.012D + random.nextDouble() * 0.024D;
        float shade = 0.72F + random.nextFloat() * 0.18F;
        level.addParticle(new PortalParticleOptions(shade, shade + 0.02F, shade + 0.07F, 0.85F, 0.015F),
                cx, cy, cz, vx, vy, vz);
    }
}
