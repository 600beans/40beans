package com.powdercraft.block;

import com.powdercraft.client.OpenConsumePacket;
import com.powdercraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;

/**
 * Gravity Anti Well: one purple anchor block that owns a sealed 3x3x3 containment volume. Elements
 * sprayed into it simulate normally (gravity, flow, heat, reactions) while an invisible voxel shell
 * keeps them from spilling out.
 */
public class GravityAntiWellBlock extends BaseEntityBlock {
    private static final VoxelShape SHAPE = Block.box(0, 0, 0, 16, 16, 16);
    /** Top surface of the anchor: solid 1-block floor; 8 neighbors get GravityAntiWellFloorBlock. */
    private static final VoxelShape FIELD_FLOOR = Block.box(0, 16, 0, 16, 17, 16);
    private static final VoxelShape COLLISION = net.minecraft.world.phys.shapes.Shapes.or(SHAPE, FIELD_FLOOR);

    public GravityAntiWellBlock(Properties properties) { super(properties); }

    @Override public VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext c) { return SHAPE; }
    @Override public VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext c) { return COLLISION; }
    @Override public RenderShape getRenderShape(BlockState s) { return RenderShape.MODEL; }
    @Override public float getShadeBrightness(BlockState s, BlockGetter l, BlockPos p) { return 1.0F; }
    @Override public boolean propagatesSkylightDown(BlockState s, BlockGetter l, BlockPos p) { return true; }

    @Nullable @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new GravityAntiWellBlockEntity(pos, state); }

    @Nullable @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return level.isClientSide ? null : createTickerHelper(type, ModBlockEntities.GRAVITY_ANTI_WELL.get(),
                GravityAntiWellBlockEntity::serverTick);
    }

    @Nullable
    public static GravityAntiWellBlockEntity wellAt(BlockGetter level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        return be instanceof GravityAntiWellBlockEntity well ? well : null;
    }

    // Compatibility helpers for older call sites; the well is a single block.
    public static boolean isCentre(BlockState state) { return true; }
    public static BlockPos primaryPos(BlockState state, BlockPos pos) { return pos; }
    public static boolean placeChamber(Level level, BlockPos pos, BlockState state,
                                       @Nullable net.minecraft.world.entity.LivingEntity placer,
                                       ItemStack refund) { return true; }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        net.minecraft.world.item.ItemStack held = player.getItemInHand(hand);
        if (held.getItem() instanceof com.powdercraft.item.VoxelBottleItem) {
            if (level.isClientSide) {
                return com.powdercraft.item.VoxelBottleItem.voxelCount(held)
                        < com.powdercraft.item.VoxelBottleItem.VOXELS_PER_BOTTLE
                        ? InteractionResult.CONSUME : InteractionResult.PASS;
            }
            return player instanceof ServerPlayer server && ConsumeLogic.pickupBottle(server, pos, 0, 0, 0)
                    ? InteractionResult.CONSUME : InteractionResult.PASS;
        }
        if (held.is(net.minecraft.world.item.Items.GLASS_BOTTLE)) {
            if (level.isClientSide) return InteractionResult.sidedSuccess(true);
            if (player instanceof ServerPlayer server
                    && ConsumeLogic.pickupBottle(server, pos, 0, 0, 0)) {
                if (!player.getAbilities().instabuild) held.shrink(1);
                return InteractionResult.CONSUME;
            }
            return InteractionResult.PASS;
        }
        if (!held.isEmpty()) return InteractionResult.PASS;
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof GravityAntiWellBlockEntity be) be.clear();
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (!level.isClientSide && player instanceof ServerPlayer server) OpenConsumePacket.sendTo(server, pos);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean isMoving) {
        super.onPlace(state, level, pos, oldState, isMoving);
        if (level.isClientSide || state.is(oldState.getBlock())) return;
        placeFloor(level, pos);
    }

    public static void ensureFloor(Level level, BlockPos anchor) { if (!level.isClientSide) placeFloor(level, anchor); }

    private static void placeFloor(Level level, BlockPos anchor) {
        BlockState floor = com.powdercraft.registry.ModBlocks.GRAVITY_ANTI_WELL_FLOOR.get().defaultBlockState();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos p = anchor.offset(dx, 0, dz);
                BlockState cur = level.getBlockState(p);
                if (cur.isAir() || cur.canBeReplaced()) level.setBlock(p, floor, 3);
            }
        }
    }

    private static void removeFloor(Level level, BlockPos anchor) {
        Block floor = com.powdercraft.registry.ModBlocks.GRAVITY_ANTI_WELL_FLOOR.get();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos p = anchor.offset(dx, 0, dz);
                if (level.getBlockState(p).is(floor)) level.removeBlock(p, false);
            }
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {
        if (!state.is(newState.getBlock())) {
            if (!level.isClientSide) {
                removeFloor(level, pos);
                Containers.dropItemStack(level, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                        new ItemStack(this));
            }
            super.onRemove(state, level, pos, newState, moving);
        }
    }
}
