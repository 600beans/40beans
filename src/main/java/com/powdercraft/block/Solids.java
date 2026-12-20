package com.powdercraft.block;

import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Solid machine blocks that react with the Powdercraft elements around them. */
public final class Solids {
    private Solids() {}

    private static final Direction[] DIRS = Direction.values();

    /** Base: keeps ticking every few ticks and wakes up on neighbour changes. */
    abstract static class Active extends Block {
        private final int period;

        Active(Properties p, int period) {
            super(p);
            this.period = period;
        }

        @Override
        public void onPlace(BlockState s, Level level, BlockPos pos, BlockState old, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 2);
        }

        @Override
        public void neighborChanged(BlockState s, Level level, BlockPos pos, Block b, BlockPos from, boolean moving) {
            if (!level.isClientSide) level.scheduleTick(pos, this, 2);
        }

        abstract void work(ServerLevel level, BlockPos pos, RandomSource r);

        @Override
        public void tick(BlockState s, ServerLevel level, BlockPos pos, RandomSource r) {
            if (com.powdercraft.SimPause.isPaused() || !com.powdercraft.SimChunks.awake(level, pos)) {
                level.scheduleTick(pos, this, 4);
                return;
            }
            work(level, pos, r);
            level.scheduleTick(pos, this, period);
        }
    }

    /** Eats every energy particle (neutron, photon, electron, proton) that touches it. */
    /** Ignites its neighbours: flame in free air, ignites oil, napalm, wax, melts snow and ice. Redstone switches it off. */
    public static class Heater extends Active {
        public Heater(Properties p) { super(p, 8); }

        @Override
        void work(ServerLevel level, BlockPos pos, RandomSource r) {
            if (level.hasNeighborSignal(pos)) return;
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.isAir()) {
                    if (r.nextInt(3) == 0) level.setBlock(n, ModBlocks.FLAME.get().defaultBlockState(), 3);
                } else if (ns.is(Blocks.ICE) || ns.is(Blocks.PACKED_ICE)) {
                    level.setBlock(n, Blocks.WATER.defaultBlockState(), 3);
                } else if (ns.is(Blocks.SNOW) || ns.is(Blocks.SNOW_BLOCK)) {
                    level.setBlock(n, Blocks.AIR.defaultBlockState(), 3);
                } else if (ns.is(Blocks.WATER) && ns.getFluidState().isSource() && r.nextInt(4) == 0) {
                    level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
                } else if (ns.getBlock() instanceof ParticleBlock) {
                    ParticleBlock.rewake(level, n);
                }
            }
        }
    }

    /** Freezes: water to ice, lava to obsidian/cobble, lava element to obsidian, flame out, steam to water, gel/mercury stay. */
    public static class Cooler extends Active {
        public Cooler(Properties p) { super(p, 8); }

        @Override
        void work(ServerLevel level, BlockPos pos, RandomSource r) {
            if (level.hasNeighborSignal(pos)) return;
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                Block b = ns.getBlock();
                if (ns.is(Blocks.WATER) && ns.getFluidState().isSource()) {
                    level.setBlock(n, Blocks.ICE.defaultBlockState(), 3);
                } else if (ns.is(Blocks.LAVA)) {
                    level.setBlock(n, ns.getFluidState().isSource()
                            ? Blocks.OBSIDIAN.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState(), 3);
                } else if (b == ModBlocks.LAVA_ELEMENT.get()) {
                    level.setBlock(n, Blocks.OBSIDIAN.defaultBlockState(), 3);
                } else if (b == ModBlocks.FLAME.get() || b == ModBlocks.SMOKE.get()) {
                    level.setBlock(n, Blocks.AIR.defaultBlockState(), 3);
                } else if (b == ModBlocks.STEAM.get()) {
                    level.setBlock(n, Blocks.WATER.defaultBlockState(), 3);
                } else if (b == ModBlocks.NAPALM.get() || b == ModBlocks.OIL.get()) {
                    level.setBlock(n, ModBlocks.WAX.get().defaultBlockState(), 3);
                }
            }
        }
    }

    /** Scrubs smoke, poison gas and steam out of the air within 2 blocks, neutralises acid next to it. */
    /**
     * Fission reactor. Fuel (uranium / plutonium) touching the core makes it fire neutrons and boil
     * adjacent water into steam. Fuel with no coolant for a while means a meltdown.
     */
    public static class ReactorCore extends Active {
        public ReactorCore(Properties p) { super(p, 20); }

        @Override
        void work(ServerLevel level, BlockPos pos, RandomSource r) {
            int fuel = 0;
            int coolant = 0;
            for (Direction d : DIRS) {
                BlockState ns = level.getBlockState(pos.relative(d));
                Block b = ns.getBlock();
                if (b instanceof Elements.Uranium) fuel++;
                else if (b instanceof Elements.Plutonium) fuel += 2;
                if (ns.getFluidState().is(FluidTags.WATER) || b == ModBlocks.STEAM.get()) coolant++;
            }
            if (fuel == 0) return;

            // neutron emission
            Direction out = DIRS[r.nextInt(6)];
            BlockPos np = pos.relative(out);
            if (level.getBlockState(np).isAir()) {
                level.setBlock(np, ModBlocks.NEUTRON.get().defaultBlockState()
                        .setValue(BlockStateProperties.FACING, out), 3);
            }
            // heat the coolant
            for (Direction d : DIRS) {
                BlockPos n = pos.relative(d);
                BlockState ns = level.getBlockState(n);
                if (ns.is(Blocks.WATER) && ns.getFluidState().isSource() && r.nextInt(2) == 0) {
                    level.setBlock(n, ModBlocks.STEAM.get().defaultBlockState(), 3);
                }
            }
            // no coolant: dangerous
            if (coolant == 0 && fuel >= 2 && r.nextInt(8) == 0) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                Boom.later(level, pos, 6.0F, Boom.Kind.NUCLEAR, 600.0F);
            }
        }
    }
}
