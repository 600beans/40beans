package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.event.ShrinkEffects;
import com.powdercraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.phys.BlockHitResult;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Invisible container block for loose voxels. Drawn by the voxel renderer, but solid and semi-solid
 * pixels now push back against entities: a pile of sand is something you can actually stand on.
 */
public class DustBlock extends BaseEntityBlock {
    /**
     * Blocks are singletons, so the cache is keyed by position AND remembers the owning entity. A new
     * block entity at the same position never inherits an old pile's collision shape.
     */
    private static final class CachedShape {
        // Weak: the cache maps live on the block singleton, so a strong owner would keep up to
        // 512 discarded 150 KB fields (and their arrays) reachable forever.
        final java.lang.ref.WeakReference<VoxelBlockEntity> owner;
        final int version;
        final VoxelShape shape;

        CachedShape(VoxelBlockEntity owner, int version, VoxelShape shape) {
            this.owner = new java.lang.ref.WeakReference<>(owner);
            this.version = version;
            this.shape = shape;
        }
    }

    private final Map<BlockPos, CachedShape> shapeCache = new ConcurrentHashMap<>();
    private final Map<BlockPos, CachedShape> collisionCache = new ConcurrentHashMap<>();

    public DustBlock(Properties properties) {
        super(properties);
    }

    @Override
    public int getLightEmission(BlockState state, BlockGetter level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        return be instanceof VoxelBlockEntity vb ? vb.lightEmission() : 0;
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    /** Loose redstone in this field can power adjacent vanilla mechanisms (pistons, lamps, ...). */
    @Override
    public boolean isSignalSource(BlockState state) {
        return true;
    }

    @Override
    public int getSignal(BlockState state, BlockGetter level, BlockPos pos, net.minecraft.core.Direction dir) {
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return 0;
        if (level instanceof ServerLevel sl) {
            // Compute from the shared wire so stale redstoneLastSignal never latches the output on.
            int sig = RedstoneWire.signalAt(sl, pos);
            if (sig != be.redstoneLastSignal) {
                be.redstoneLastSignal = sig;
            }
            return sig;
        }
        return be.redstoneLastSignal;
    }

    @Override
    public int getDirectSignal(BlockState state, BlockGetter level, BlockPos pos, net.minecraft.core.Direction dir) {
        return 0;
    }

    /**
     * Guarded external query kept for callers that want a one-off source test (e.g. voxel entities).
     * The shared {@link RedstoneWire} network handles propagation for powder fields and entities.
     */
    public static boolean poweredAt(Level level, BlockPos pos) {
        return RedstoneWire.sourced(level, pos);
    }

    public static boolean sourced(Level level, BlockPos pos) {
        return RedstoneWire.sourced(level, pos);
    }

    @Override
    public void neighborChanged(BlockState state, Level level, BlockPos pos, net.minecraft.world.level.block.Block block,
                                BlockPos fromPos, boolean isMoving) {
        if (level.isClientSide) return;
        // Topology or a neighbouring source may have changed: drop the shared wire memo so this
        // tick's queries see the new state.
        RedstoneWire.invalidate();
        // A change nearby may alter power: wake the field so the sim re-evaluates, and recompute
        // next tick. Scheduled ticks are deduplicated per position, so this cannot loop within a tick.
        if (level.getBlockEntity(pos) instanceof VoxelBlockEntity be) be.wake();
        level.scheduleTick(pos, this, 1);
        // A carpet laid on top flattens redstone voxels in this field into grid-aligned entities
        // that share the block with the (now empty) field, keeping the signal and exposing it via
        // this block's getSignal.
        if (level instanceof ServerLevel sl
                && level.getBlockState(pos.above()).getBlock()
                instanceof net.minecraft.world.level.block.CarpetBlock) {
            flattenVoxelsIntoEntities(sl, pos);
        }
    }

    /**
     * Converts voxels in this field into grid-aligned {@link com.powdercraft.entity.VoxelEntity}
     * instances, so a carpet can sit on top / take the block space while the contents are preserved.
     * Redstone entities join the shared {@link RedstoneWire} network. The field block stays in place
     * as the invisible host when a carpet is placed above it, and keeps exposing the wire signal to
     * adjacent mechanisms through {@link #getSignal}.
     */
    private void flattenVoxelsIntoEntities(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return;
        List<com.powdercraft.entity.VoxelEntity> created = new ArrayList<>();
        boolean hasRedstone = false;
        for (int i = 0; i < be.c.length; i++) {
            int id = be.c[i];
            if (id == 0) continue;
            int x = i & 15, y = (i >> 4) & 15, z = i >> 8;
            int vx = pos.getX() * 16 + x;
            int vy = pos.getY() * 16 + y;
            int vz = pos.getZ() * 16 + z;
            if (com.powdercraft.entity.VoxelEntity.findAtCell(level, vx, vy, vz) != null) {
                be.setCell(i, 0);
                continue;
            }
            com.powdercraft.entity.VoxelEntity ent =
                    new com.powdercraft.entity.VoxelEntity(level, vx, vy, vz, id);
            if (level.addFreshEntity(ent)) {
                if (id == Voxels.REDSTONE) hasRedstone = true;
                be.setCell(i, 0);
                be.charge[i] = 0;
                be.tint[i] = 0;
                created.add(ent);
            }
        }
        RedstoneWire.invalidate();
        int sig = hasRedstone ? RedstoneWire.signalAt(level, pos) : 0;
        for (com.powdercraft.entity.VoxelEntity ent : created) {
            if (ent.voxelId() == Voxels.REDSTONE) ent.setPower(sig);
        }
        be.redstoneLastSignal = sig;
        be.touch();
        be.wake();
        level.scheduleTick(pos, this, 1);
        level.updateNeighborsAt(pos, this);
        // Wake adjacent dust fields directly so power crosses the carpeted gap in both directions.
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            BlockPos np = pos.relative(d);
            BlockState ns = level.getBlockState(np);
            if (ns.getBlock() instanceof DustBlock) {
                if (level.getBlockEntity(np) instanceof VoxelBlockEntity nbe) nbe.wake();
                level.scheduleTick(np, ns.getBlock(), 1);
            }
        }
    }

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, net.minecraft.util.RandomSource random) {
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return;
        // Reachability through the shared wire (powder voxels + redstone voxel entities).
        int sig = RedstoneWire.signalAt(level, pos);
        if (sig == be.redstoneLastSignal) return; // no change: stop propagating
        be.redstoneLastSignal = sig;
        for (int i = 0; i < be.c.length; i++) {
            if (be.c[i] != Voxels.REDSTONE) continue;
            be.charge[i] = (byte) (sig > 0 ? 1 : 0);
            be.tint[i] = sig > 0 ? 0xFF3A3A : 0;
        }
        be.touch();
        level.updateNeighborsAt(pos, this);
        // Let neighbours recompute: the signal travels one block per hop.
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            BlockPos np = pos.relative(d);
            level.scheduleTick(np, level.getBlockState(np).getBlock(), 1);
        }
    }

    @Override
    public float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        return 0.0F;
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        // A removed dust field must also drop its saved portal link, or a later teleport reads a
        // dead orb's position and facing (the "teleported under the platform" case).
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel sl) {
            PortalManager.onFieldRemoved(sl, pos);
            RedstoneWire.invalidate();
            // If a carpet is replacing this field, preserve its voxels as grid-aligned entities that
            // can share the carpet's block space (one block per position is a hard Minecraft rule).
            if (newState.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
                flattenVoxelsIntoEntities(sl, pos);
            }
        }
        // Carpet removal does not need handling here: a voxel entity that lived in this field or in
        // the carpet block detects the missing support on its next tick and writes itself back into
        // the regular voxel grid (DustWorld.putExact).
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    public void attack(BlockState state, Level level, BlockPos pos, Player player) {
        if (!(level instanceof ServerLevel sl) || !(player instanceof ServerPlayer server)) return;
        VoxelMining.punch(sl, pos, server);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return voxelShape(level, pos);
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        // Dropped items pass straight through voxel piles instead of resting on an invisible shelf.
        if (ctx instanceof EntityCollisionContext entityCtx
                && entityCtx.getEntity() instanceof ItemEntity) return Shapes.empty();
        return collisionShape(level, pos);
    }

    /**
     * Player collision is restricted to structural solids. Powders, liquids and gases contribute no
     * collision shape at all, so they can be walked through and pushed aside instead of acting as walls.
     */
    private VoxelShape collisionShape(BlockGetter level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return Shapes.empty();
        CachedShape cached = collisionCache.get(pos);
        if (cached != null && cached.owner.get() == be && cached.version == be.shapeVersion) return cached.shape;

        List<VoxelShape> parts = new ArrayList<>();
        double unit = 1.0D / 16.0D;
        for (int by = 0; by < 16; by += 4) {
            for (int bz = 0; bz < 16; bz += 4) {
                for (int bx = 0; bx < 16; bx += 4) {
                    boolean solid = false;
                    for (int y = by; y < by + 4 && !solid; y++) {
                        for (int z = bz; z < bz + 4 && !solid; z++) {
                            for (int x = bx; x < bx + 4; x++) {
                                int id = be.c[VoxelSim.idx(x, y, z)];
                                if (Voxels.blocksPlayer(id)) { solid = true; break; }
                            }
                        }
                    }
                    if (solid) {
                        parts.add(Shapes.box(bx * unit, by * unit, bz * unit,
                                (bx + 4) * unit, (by + 4) * unit, (bz + 4) * unit));
                    }
                }
            }
        }
        VoxelShape shape = parts.isEmpty() ? Shapes.empty()
                : Shapes.or(Shapes.empty(), parts.toArray(new VoxelShape[0]));
        if (collisionCache.size() > 512) collisionCache.clear();
        collisionCache.put(pos, new CachedShape(be, be.shapeVersion, shape));
        return shape;
    }

    /**
     * Coarse collision: one box per 4x4x4 occupied macro-cell instead of one per pixel. That is at most
     * 64 boxes rather than up to 4096, so a moving pile no longer rebuilds thousands of shapes every
     * tick. Gases and energy are skipped, so smoke never becomes an invisible platform.
     */
    private VoxelShape voxelShape(BlockGetter level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof VoxelBlockEntity be)) return Shapes.empty();
        CachedShape cached = shapeCache.get(pos);
        if (cached != null && cached.owner.get() == be && cached.version == be.shapeVersion) return cached.shape;

        List<VoxelShape> parts = new ArrayList<>();
        double unit = 1.0D / 16.0D;
        for (int by = 0; by < 16; by += 4) {
            for (int bz = 0; bz < 16; bz += 4) {
                for (int bx = 0; bx < 16; bx += 4) {
                    if (!occupied(be, bx, by, bz)) continue;
                    parts.add(Shapes.box(bx * unit, by * unit, bz * unit,
                            (bx + 4) * unit, (by + 4) * unit, (bz + 4) * unit));
                }
            }
        }
        VoxelShape shape = parts.isEmpty() ? Shapes.empty()
                : Shapes.or(Shapes.empty(), parts.toArray(new VoxelShape[0]));
        if (shapeCache.size() > 512) shapeCache.clear();
        shapeCache.put(pos, new CachedShape(be, be.shapeVersion, shape));
        return shape;
    }

    private static boolean occupied(VoxelBlockEntity be, int bx, int by, int bz) {
        for (int y = by; y < by + 4; y++) {
            for (int z = bz; z < bz + 4; z++) {
                for (int x = bx; x < bx + 4; x++) {
                    int id = be.c[VoxelSim.idx(x, y, z)];
                    // Any visible voxel gives the block an outline, so gas/energy clouds can be
                    // targeted and punched (they still contribute no collision shape).
                    if (id != 0 && id != Voxels.INVISIBLE) return true;
                }
            }
        }
        return false;
    }

    /**
     * A field holding voxels must not be overwritten by placing a block into it - that is what
     * wiped redstone when a carpet was placed over it. An empty field stays replaceable so dust
     * can still be sprayed into place.
     */
    @Override
    public boolean canBeReplaced(BlockState state, net.minecraft.world.item.context.BlockPlaceContext ctx) {
        boolean hasRedstone = false;
        if (ctx.getLevel().getBlockEntity(ctx.getClickedPos()) instanceof VoxelBlockEntity be) {
            for (short b : be.c) {
                if (b == Voxels.REDSTONE) { hasRedstone = true; break; }
            }
        }
        boolean hasRedstoneEntity = false;
        for (com.powdercraft.entity.VoxelEntity ve : ctx.getLevel().getEntitiesOfClass(
                com.powdercraft.entity.VoxelEntity.class, new AABB(ctx.getClickedPos()))) {
            if (ve.voxelId() == Voxels.REDSTONE) { hasRedstoneEntity = true; break; }
        }
        // Only protect redstone voxels; any other voxels can be overwritten/deleted by placing a block.
        if (!hasRedstone && !hasRedstoneEntity) return true;
        // Allow a carpet to be laid over/into a field: onRemove will flatten redstone voxels into
        // entities so the signal is preserved while the carpet takes the block space.
        if (ctx.getItemInHand().getItem() instanceof net.minecraft.world.item.BlockItem bi
                && bi.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
            return true;
        }
        return false;
    }

    @Override
    public boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    /**
     * A non-empty voxel field must be able to support carpet/blocks placed on top of it (the carpet
     * is then flattened into entity voxels). The visual/collision shape may be a thin layer, so the
     * support shape is reported as a full block whenever the field holds any voxel or hosts flattened
     * redstone entities.
     */
    @Override
    public VoxelShape getBlockSupportShape(BlockState state, BlockGetter level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof VoxelBlockEntity be) {
            for (short b : be.c) {
                if (b != 0) return Shapes.block();
            }
        }
        if (level instanceof Level l && !l.getEntitiesOfClass(com.powdercraft.entity.VoxelEntity.class,
                new AABB(pos)).isEmpty()) {
            return Shapes.block();
        }
        return Shapes.empty();
    }


    @Override
    public float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new DustBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return level.isClientSide ? null
                : createTickerHelper(type, ModBlockEntities.DUST.get(), DustBlockEntity::serverTick);
    }

    /**
     * Crouch-right-click eats the exact grain under the cursor. There is no middle GUI and no small-player
     * gate: a two-voxel-tall player can still eat a single voxel. Tiny World keeps its count picker.
     */
    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        net.minecraft.world.item.ItemStack held = player.getItemInHand(hand);
        if (held.getItem() instanceof com.powdercraft.item.VacuumItem) {
            // Let the vacuum handle its own use/use-on (sneak-click opens its storage).
            return InteractionResult.PASS;
        }
        if (held.getItem() instanceof com.powdercraft.item.VoxelBottleItem) {
            if (level.isClientSide) {
                // A bottle with room is handled by the server; a full one falls through to drinking.
                return com.powdercraft.item.VoxelBottleItem.voxelCount(held)
                        < com.powdercraft.item.VoxelBottleItem.VOXELS_PER_BOTTLE
                        ? InteractionResult.CONSUME : InteractionResult.PASS;
            }
            if (level instanceof ServerLevel server && player instanceof ServerPlayer serverPlayer) {
                int[] target = VoxelMining.clickedVoxel(server, pos, player,
                        PowderConfig.CONSUME_REACH_BLOCKS.get().floatValue());
                if (target != null && ConsumeLogic.pickupBottle(serverPlayer, pos, target[0], target[1], target[2])) {
                    return InteractionResult.CONSUME;
                }
            }
            return InteractionResult.PASS;
        }
        if (held.is(net.minecraft.world.item.Items.GLASS_BOTTLE)) {
            if (level.isClientSide) return InteractionResult.sidedSuccess(true);
            if (!(level instanceof ServerLevel server) || !(player instanceof ServerPlayer serverPlayer)) {
                return InteractionResult.PASS;
            }
            int[] target = VoxelMining.clickedVoxel(server, pos, player,
                    PowderConfig.CONSUME_REACH_BLOCKS.get().floatValue());
            if (target != null && ConsumeLogic.pickupBottle(serverPlayer, pos, target[0], target[1], target[2])) {
                if (!player.getAbilities().instabuild) held.shrink(1);
                return InteractionResult.CONSUME;
            }
            return InteractionResult.PASS;
        }
        // Creature care: a name tag marks a creature, a seed tames birds, glucose tames ants.
        if (held.is(net.minecraft.world.item.Items.NAME_TAG)
                || held.is(com.powdercraft.registry.ModBlocks.SEED.get().asItem())
                || held.is(com.powdercraft.registry.ModBlocks.GLUCOSE.get().asItem())) {
            if (level.isClientSide) return InteractionResult.sidedSuccess(true);
            if (!(level instanceof ServerLevel server) || !(player instanceof ServerPlayer serverPlayer)) {
                return InteractionResult.PASS;
            }
            int[] target = VoxelMining.clickedVoxel(server, pos, player,
                    PowderConfig.CONSUME_REACH_BLOCKS.get().floatValue());
            if (target == null) return InteractionResult.PASS;
            int vid = DustWorld.readVoxel(server, target[0], target[1], target[2]);
            boolean applied = false;
            if (held.is(net.minecraft.world.item.Items.NAME_TAG)) {
                VoxelSim.setCreatureFlag(server, target[0], target[1], target[2],
                        VoxelSim.CREATURE_NAMED, true);
                applied = true;
            } else if (held.is(com.powdercraft.registry.ModBlocks.SEED.get().asItem())
                    && vid == Voxels.BIRD) {
                VoxelSim.setCreatureFlag(server, target[0], target[1], target[2],
                        VoxelSim.CREATURE_TAMED, true);
                applied = true;
            } else if (held.is(com.powdercraft.registry.ModBlocks.GLUCOSE.get().asItem())
                    && Voxels.isAntSegment(vid)) {
                VoxelSim.setCreatureFlag(server, target[0], target[1], target[2],
                        VoxelSim.CREATURE_TAMED, true);
                applied = true;
            }
            if (applied) {
                if (!player.getAbilities().instabuild) held.shrink(1);
                return InteractionResult.CONSUME;
            }
            return InteractionResult.PASS;
        }
        if (!player.isShiftKeyDown()) return InteractionResult.PASS;
        if (level.isClientSide) return InteractionResult.sidedSuccess(true);
        if (!(level instanceof ServerLevel server) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }
        int[] target = VoxelMining.clickedVoxel(server, pos, player,
                PowderConfig.CONSUME_REACH_BLOCKS.get().floatValue());
        if (target != null) {
            ConsumeLogic.consumeExact(serverPlayer, target[0], target[1], target[2]);
        }
        return InteractionResult.sidedSuccess(false);
    }

    /** Standing in hot, acidic or poisonous voxels hurts; gel glues you in place. */
    @Override
    public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
        // Dropped items pass through, and must not shove the pile with their own motion either.
        if (entity instanceof ItemEntity) return;
        // Runs on both sides: vanilla cobweb logic is client-side too, and a server-only stuck
        // effect gets overridden by the client's own movement prediction every tick.
        if (!(level.getBlockEntity(pos) instanceof DustBlockEntity be)) return;
        int x = Mth.clamp((int) Math.floor((entity.getX() - pos.getX()) * 16), 0, 15);
        int y = Mth.clamp((int) Math.floor((entity.getY()
                + PowderConfig.PLAYER_PUSH_FOOT_OFFSET.get().floatValue() - pos.getY()) * 16), 0, 15);
        int z = Mth.clamp((int) Math.floor((entity.getZ() - pos.getZ()) * 16), 0, 15);
        int id = be.c[VoxelSim.idx(x, y, z)];
        // Gel contact is sampled over a slightly larger radius (±2 voxels). A fast-moving player can
        // cross a thin gel surface in a single tick, so only checking the exact foot voxel made the
        // pad miss. Bounce is preferred over speed when both are in range (it sits on top of speed).
        // The sample reaches across block borders: a gel stuck to a wall (or just below the feet)
        // lives in the neighbouring field, and skipping out-of-block coords made adhesion feel dead.
        int gelId = -1;
        int gelBest = Integer.MAX_VALUE;
        int gelBestD2 = Integer.MAX_VALUE;
        for (int dy = -2; dy <= 2; dy++) {
            int ny = y + dy;
            for (int dx = -2; dx <= 2; dx++) {
                int nx = x + dx;
                for (int dz = -2; dz <= 2; dz++) {
                    int nz = z + dz;
                    int nid = nearVoxel(level, be, pos, nx, ny, nz);
                    if (!Voxels.isGel(nid)) continue;
                    int prio = nid == Voxels.BOUNCE_GEL ? 0 : nid == Voxels.SPEED_GEL ? 1
                            : nid == Voxels.SLIME_GEL ? 2 : nid == Voxels.ADHESION_GEL ? 3
                            : nid == Voxels.REFLECTION_GEL ? 4 : 5;
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (prio < gelBest || (prio == gelBest && d2 < gelBestD2)) {
                        // Encode priority then distance so bounce always wins when present.
                        gelBest = prio;
                        gelBestD2 = d2;
                        gelId = nid;
                    }
                }
            }
        }
        if (gelId < 0) gelId = id;
        if (gelId == Voxels.GEL) {
            // Gel is springy, clinging and forgiving: slow movement, a soft bounce, and no fall damage.
            entity.makeStuckInBlock(state, new Vec3(PowderConfig.GEL_STICK_XZ.get().floatValue(),
                    PowderConfig.GEL_STICK_Y.get().floatValue(), PowderConfig.GEL_STICK_XZ.get().floatValue()));
            entity.fallDistance = 0.0F;
            var motion = entity.getDeltaMovement();
            if (motion.y < -PowderConfig.GEL_BOUNCE_MIN_DOWN_SPEED.get().floatValue()) {
                entity.setDeltaMovement(motion.x * PowderConfig.GEL_BOUNCE_HORIZONTAL.get().floatValue(),
                        -motion.y * PowderConfig.GEL_BOUNCE_VERTICAL.get().floatValue(),
                        motion.z * PowderConfig.GEL_BOUNCE_HORIZONTAL.get().floatValue());
                entity.hurtMarked = true;
            }
            if (entity instanceof LivingEntity living) {
                living.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN,
                        PowderConfig.GEL_SLOWDOWN_TICKS.get(), PowderConfig.GEL_SLOWDOWN_AMPLIFIER.get(),
                        false, false, false));
            }
        } else if (gelId == Voxels.SPEED_GEL) {
            // Super smooth speed ramp (like momentum gel): faster the longer you stay on it.
            entity.fallDistance = 0.0F;
            Vec3 m = entity.getDeltaMovement();
            double t = 0;
            if (entity instanceof LivingEntity living) {
                long now = level.getGameTime();
                long last = living.getPersistentData().getLong("pc_speed_gel_t");
                int prev = living.getPersistentData().getInt("pc_speed_gel");
                if (now - last > 10) prev = 0; // decay when not continuously on gel
                t = Math.min(220, prev + 4);
                living.getPersistentData().putInt("pc_speed_gel", (int) t);
                living.getPersistentData().putLong("pc_speed_gel_t", now);
            }
            double boost = Math.min(3.8D, 0.35D * Math.exp(t / 40.0D));
            Vec3 horiz = new Vec3(m.x, 0, m.z);
            Vec3 dir;
            if (horiz.lengthSqr() > 1.0E-5) dir = horiz.normalize();
            else {
                Vec3 look = entity.getLookAngle().multiply(1, 0, 1);
                dir = look.lengthSqr() > 1.0E-5 ? look.normalize() : new Vec3(0, 0, 0);
            }
            if (dir.lengthSqr() > 1.0E-6) {
                double yVel = Math.max(m.y, -0.08D);
                entity.setDeltaMovement(dir.x * boost, yVel, dir.z * boost);
                entity.hurtMarked = true;
                if (level instanceof net.minecraft.server.level.ServerLevel slg && (level.getGameTime() % 3 == 0)) {
                    // Speed trail visuals (no sound), throttled for performance.
                    slg.sendParticles(net.minecraft.core.particles.ParticleTypes.GLOW, entity.getX(), entity.getY() + 0.1D, entity.getZ(), 2, 0.18D, 0.02D, 0.18D, 0.01D);
                    slg.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD, entity.getX() - dir.x * 0.2D, entity.getY() + 0.1D, entity.getZ() - dir.z * 0.2D, 1, 0.05D, 0.01D, 0.05D, 0.0D);
                    if (t > 80) slg.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK, entity.getX(), entity.getY() + 0.15D, entity.getZ(), 1, 0.12D, 0.02D, 0.12D, 0.02D);
                }
            }
        } else if (gelId == Voxels.BOUNCE_GEL) {
            // Super smooth bounce pad: launch based on speed.
            entity.fallDistance = 0.0F;
            long now = level.getGameTime();
            long last = entity.getPersistentData().getLong("pc_bounce_gel_t");
            if (now - last < 6) {
                // cooldown to avoid repeated re-launch jitter
            } else {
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
                if (level instanceof net.minecraft.server.level.ServerLevel sl2) {
                    // Visual pop (no sound), kept light for performance.
                    sl2.sendParticles(net.minecraft.core.particles.ParticleTypes.CLOUD, entity.getX(), entity.getY() + 0.15D, entity.getZ(), 6, 0.25D, 0.06D, 0.25D, 0.02D);
                    sl2.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT, entity.getX(), entity.getY() + 0.2D, entity.getZ(), 5, 0.20D, 0.10D, 0.20D, 0.08D);
                    sl2.sendParticles(net.minecraft.core.particles.ParticleTypes.GLOW, entity.getX(), entity.getY() + 0.2D, entity.getZ(), 2, 0.15D, 0.05D, 0.15D, 0.0D);
                }
            }
        } else if (gelId == Voxels.SLIME_GEL) {
            // Portal sewage: adhesive enough to hold you, slippery enough to keep you sliding.
            entity.fallDistance = 0.0F;
            entity.makeStuckInBlock(state, new Vec3(0.70D, 0.55D, 0.70D));
            if (entity instanceof LivingEntity living) {
                living.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 30, 0, false, false, false));
            }
        } else if (gelId == Voxels.ADHESION_GEL) {
            // Adhesion gel: stickier than a cobweb (0.25/0.05/0.25). Crouching shears the
            // hold so you drop fast instead of hanging.
            entity.fallDistance = 0.0F;
            if (entity.isShiftKeyDown()) {
                entity.makeStuckInBlock(state, new Vec3(0.50D, 0.85D, 0.50D));
            } else {
                entity.makeStuckInBlock(state, new Vec3(0.20D, 0.04D, 0.20D));
                Vec3 m = entity.getDeltaMovement();
                if (m.y < -0.02D) {
                    entity.setDeltaMovement(m.x, -0.02D, m.z);
                    entity.hurtMarked = true;
                }
            }
        } else if (gelId == Voxels.REFLECTION_GEL) {
            // Mirror gel: slick and inert, no fall damage.
            entity.fallDistance = 0.0F;
        } else if (id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT) {
            if (!entity.fireImmune()) entity.setSecondsOnFire(4);
        } else if (entity instanceof LivingEntity living) {
            if (id == Voxels.SHRINK) ShrinkEffects.apply(living);
            if (id == Voxels.ACID) living.hurt(level.damageSources().magic(), 1.0F);
            else if (id == Voxels.POISON_GAS) living.addEffect(new MobEffectInstance(MobEffects.POISON, 60, 0));
            else if (id == Voxels.SMOKE) living.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 30, 0));
        }
        if (level instanceof ServerLevel sl) {
            int portalId = PortalManager.isPortal(id) ? id : findPortalNear(be, entity, pos);
            if (portalId >= 0) {
                PortalManager.registerAuto(sl, pos, portalId);
                if (PortalManager.entersFront(sl, entity, portalId, pos)) {
                    PortalManager.teleportToPartner(sl, entity, portalId);
                }
            }
        }
        if (level instanceof ServerLevel sl) displaceLightVoxels(sl, pos, entity, be);
    }


    /**
     * Find any portal voxel the entity is actually touching. Samples the entity's bounding-box overlap
     * with this field (plus a one-voxel grace margin) rather than a single foot voxel, so a portal orb
     * that straddles fields or sits slightly above the feet still triggers reliably.
     */
    private static int findPortalNear(VoxelBlockEntity be, Entity entity, BlockPos pos) {
        var bb = entity.getBoundingBox();
        int x0 = Mth.clamp((int) Math.floor((bb.minX - pos.getX()) * 16.0D) - 1, 0, 15);
        int x1 = Mth.clamp((int) Math.floor((bb.maxX - pos.getX()) * 16.0D) + 1, 0, 15);
        int y0 = Mth.clamp((int) Math.floor((bb.minY - pos.getY()) * 16.0D) - 1, 0, 15);
        int y1 = Mth.clamp((int) Math.floor((bb.maxY - pos.getY()) * 16.0D) + 1, 0, 15);
        int z0 = Mth.clamp((int) Math.floor((bb.minZ - pos.getZ()) * 16.0D) - 1, 0, 15);
        int z1 = Mth.clamp((int) Math.floor((bb.maxZ - pos.getZ()) * 16.0D) + 1, 0, 15);
        double ex = (bb.minX + bb.maxX) * 0.5D, ey = (bb.minY + bb.maxY) * 0.5D, ez = (bb.minZ + bb.maxZ) * 0.5D;
        int bestId = -1;
        double best = Double.MAX_VALUE;
        for (int vy = y0; vy <= y1; vy++) {
            for (int vx = x0; vx <= x1; vx++) {
                for (int vz = z0; vz <= z1; vz++) {
                    int nid = be.c[VoxelSim.idx(vx, vy, vz)];
                    if (!PortalManager.isPortal(nid)) continue;
                    double px = pos.getX() + (vx + 0.5D) / 16.0D;
                    double py = pos.getY() + (vy + 0.5D) / 16.0D;
                    double pz = pos.getZ() + (vz + 0.5D) / 16.0D;
                    double d2 = (px - ex) * (px - ex) + (py - ey) * (py - ey) + (pz - ez) * (pz - ez);
                    if (d2 < best) { best = d2; bestId = nid; }
                }
            }
        }
        return bestId;
    }


    /** Voxel at a possibly out-of-field local coordinate, reading the neighbouring dust field. */
    private static int nearVoxel(Level level, VoxelBlockEntity be, BlockPos pos, int x, int y, int z) {
        if (x >= 0 && x < 16 && y >= 0 && y < 16 && z >= 0 && z < 16) return be.c[VoxelSim.idx(x, y, z)];
        int wx = pos.getX() * 16 + x, wy = pos.getY() * 16 + y, wz = pos.getZ() * 16 + z;
        if (level.getBlockEntity(new BlockPos(wx >> 4, wy >> 4, wz >> 4)) instanceof VoxelBlockEntity nb) {
            return nb.c[VoxelSim.idx(wx & 15, wy & 15, wz & 15)];
        }
        return 0;
    }


    /**
     * The entity's real AABB is a solid body that shoves loose matter forward. Powders, liquids and
     * gases (including buoyant ones) all move now; only structural solids and deliberate hazards stay put.
     */
    private static void displaceLightVoxels(ServerLevel level, BlockPos pos, Entity entity, VoxelBlockEntity be) {
        if (com.powdercraft.SimPause.isPaused()) return; // a frozen field must not be shoved by walking
        Vec3 motion = entity.getDeltaMovement();
        double ax = Math.abs(motion.x), ay = Math.abs(motion.y), az = Math.abs(motion.z);
        double biggest = Math.max(ax, Math.max(ay, az));
        if (biggest < PowderConfig.PLAYER_PUSH_MIN_SPEED.get().doubleValue()) return;
        int dx = 0, dy = 0, dz = 0;
        if (biggest == ax) dx = motion.x > 0.0D ? 1 : -1;
        else if (biggest == ay) dy = motion.y > 0.0D ? 1 : -1;
        else dz = motion.z > 0.0D ? 1 : -1;

        AABB body = entity.getBoundingBox();
        int minX = Mth.clamp((int) Math.floor((body.minX - pos.getX()) * 16.0D), 0, 15);
        int maxX = Mth.clamp((int) Math.ceil((body.maxX - pos.getX()) * 16.0D) - 1, minX, 15);
        int minY = Mth.clamp((int) Math.floor((body.minY - pos.getY()) * 16.0D), 0, 15);
        int maxY = Mth.clamp((int) Math.ceil((body.maxY - pos.getY()) * 16.0D) - 1, minY, 15);
        int minZ = Mth.clamp((int) Math.floor((body.minZ - pos.getZ()) * 16.0D), 0, 15);
        int maxZ = Mth.clamp((int) Math.ceil((body.maxZ - pos.getZ()) * 16.0D) - 1, minZ, 15);

        for (int y = minY; y <= maxY; y += 2) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    int id = be.c[VoxelSim.idx(x, y, z)];
                    if (id <= 0 || Voxels.kind(id) == Voxels.K.STATIC || Voxels.blocksPlayer(id)) continue;
                    // Hazards stay exactly where they were placed; bulk matter is pushed aside.
                    if (Voxels.isGel(id)
                            || id == Voxels.ACID || id == Voxels.FLAME
                            || id == Voxels.LAVA_ELEMENT || id == Voxels.SHRINK) continue;
                    if (level.getRandom().nextFloat() > Voxels.pushChance(id)) continue;
                    int wx = x + pos.getX() * 16, wy = y + pos.getY() * 16, wz = z + pos.getZ() * 16;
                    int steps = Voxels.pushSteps(id);
                    for (int step = steps; step >= 1; step--) {
                        int tx = wx + dx * step, ty = wy + dy * step, tz = wz + dz * step;
                        if (DustWorld.readVoxel(level, tx, ty, tz) != 0) continue;
                        DustWorld.moveVoxel(level, wx, wy, wz, tx, ty, tz, id);
                        break;
                    }
                }
            }
        }
    }
}
