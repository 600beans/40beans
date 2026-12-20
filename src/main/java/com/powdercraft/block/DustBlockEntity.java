package com.powdercraft.block;

import com.powdercraft.block.Voxels;
import com.powdercraft.registry.ModBlockEntities;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/** One block's worth of loose voxels in the world. Particles drift into neighbouring cells. */
public class DustBlockEntity extends VoxelBlockEntity {
    /** Ticks an empty field is kept before it deletes itself (staggered further by position). */
    private static final int EMPTY_FIELD_GRACE = 20;
    private int emptySteps;
    /** True once this field came back from a save; an empty field from disk is definitely stale. */
    private boolean fromDisk;
    /** Occupied count from the last tick; lets neighbours decide whether this field is worth keeping. */
    public int liveVoxels;
    /** Occupied count the GRAV census last ran for; the census only rescans when cells changed. */
    private int lastCensusOccupied = -1;

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        loadAdditional(tag);
        fromDisk = true;
    }
    /** Where the spray that created this field started. Null means "this block" (fresh placement). */
    private BlockPos origin;

    /** GRAV census for this field, refreshed once per tick in {@link #serverTick}. */
    private boolean gravPresent;
    private int gravMass;
    /** Ticks left of "a well is hauling this field": runs fast animation while it lasts. */
    private int gravPullTicks;

    /** Cells already shuffled by the current pull, so one voxel is never moved twice in a tick. */
    private int[] pullStamp;
    private final int[] bucketHead = new int[16 * 16 * 3];
    private int[] bucketNext;
    private int[] bucketGoal;
    private int pullStampSeq;

    /**
     * Cells a voxel travels per tick, chosen by its own weight. Gas crosses the whole field in one
     * tick, water and dust rip inward, metal crawls. Computed once per element id.
     */
    private static final int[] PULL_STEPS = new int[Voxels.count()];

    private static int pullSteps(int id) {
        int s = PULL_STEPS[id];
        if (s == 0) {
            int w = Math.max(0, Math.min(100, Voxels.sinkWeight(id)));
            s = 4 + (100 - w) * 24 / 100;
            PULL_STEPS[id] = s;
        }
        return s;
    }

    public DustBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.DUST.get(), pos, state);
    }

    @Override
    public boolean sealed() {
        return false;
    }

    /** While GRAV holds this field, every animation runs on the fastest possible cadence. */
    @Override
    protected int particleDelay() {
        return (gravPresent || gravPullTicks > 0) ? 1 : super.particleDelay();
    }

    @Override
    protected int syncEvery() {
        return (gravPresent || gravPullTicks > 0) ? 1 : super.syncEvery();
    }

    private int nextStamp() {
        if (pullStamp == null || pullStamp.length != c.length) pullStamp = new int[c.length];
        if (pullStampSeq == Integer.MAX_VALUE) {
            Arrays.fill(pullStamp, 0);
            pullStampSeq = 0;
        }
        return ++pullStampSeq;
    }

    /** Tries to push one voxel into a free (or lighter) in-field cell. Returns the new index, or -1. */
    private int tryStep(int i, int mx, int my, int mz, int id, int w, int seq, int tx, int ty, int tz) {
        int j = mx + 16 * (my + 16 * mz);
        if (pullStamp[j] == seq) return -1;
        int tid = c[j];
        // A pulled voxel rearranges through anything - equal-weight matter and solids included -
        // otherwise a packed pile jams and the voxels under the well can never move up. Wells
        // themselves are never displaced, and the per-pull stamp stops two cells swapping back.
        if (tid == Voxels.GRAVITY || tid == Voxels.GPMP || tid == Voxels.GRAVITON
                || tid == Voxels.ANTIMATTER) return -1;
        // Shell rule: inside the core radius matter only enters EMPTY cells, so the ball grows
        // as a packed shell instead of endless swap-through churn tunnelling to the centre.
        if (tid != 0 && Math.max(Math.abs(mx - tx), Math.max(Math.abs(my - ty), Math.abs(mz - tz))) <= 2) return -1;
        swapCells(i, j);
        pullStamp[j] = seq;
        sim.holdMagnet(mx, my, mz); // only cells that actually moved are levitated (see pullLocal)
        return j;
    }

    private static final java.util.Random PULL_RNG = new java.util.Random(0x5DEECL);

    /**
     * First axis to walk: picked in proportion to its share of the remaining distance, so matter
     * below a well streams in a cone instead of a dominant-axis-only column. Same trick as
     * VoxelSim.pullToward; pass fallbacks try the other two axes in rotation.
     */
    private static int weightedFirstAxis(int adx, int ady, int adz) {
        int tot = adx + ady + adz;
        if (tot <= 0) return 0;
        int pick = PULL_RNG.nextInt(tot);
        return pick < adx ? 0 : pick < adx + ady ? 1 : 2;
    }

    private void swapCells(int i, int j) {
        short b0 = c[i]; setCell(i, c[j]); setCell(j, b0);
        float f0 = t[i]; t[i] = t[j]; t[j] = f0;
        byte b1 = life[i]; life[i] = life[j]; life[j] = b1;
        byte b2 = exposure[i]; exposure[i] = exposure[j]; exposure[j] = b2;
        byte b3 = drops[i]; drops[i] = drops[j]; drops[j] = b3;
        float f1 = press[i]; press[i] = press[j]; press[j] = f1;
        byte b4 = src[i]; src[i] = src[j]; src[j] = b4;
        byte b5 = rainbow[i]; rainbow[i] = rainbow[j]; rainbow[j] = b5;
        int b6 = tint[i]; tint[i] = tint[j]; tint[j] = b6;
        short b7 = anchor[i]; anchor[i] = anchor[j]; anchor[j] = b7;
        byte b8 = wet[i]; wet[i] = wet[j]; wet[j] = b8;
        byte b9 = charge[i]; charge[i] = charge[j]; charge[j] = b9;
        float f2 = vx[i]; vx[i] = vx[j]; vx[j] = f2;
        float f3 = vy[i]; vy[i] = vy[j]; vy[j] = f3;
        float f4 = vz[i]; vz[i] = vz[j]; vz[j] = f4;
        dispFlag[i] = 0; dispFlag[j] = 0; // grav-pull swaps never fold (see VoxelSim.swap)
    }

    /**
     * The gravity well in this field drags every free voxel in the field toward itself, hard and
     * fast - no distance ring left behind. Each voxel travels a weight-scaled number of cells per
     * tick: gas, water and dust scream inward while heavy powders and metal crawl. The walk is
     * axis-aligned, so the stream stays a round condensing ball instead of diagonal streaks.
     */
    public void pullLocal() {
        // Target the well cluster's centroid, not the nearest grain: matter accretes into one
        // round ball around the cluster instead of teardrop shells around individual grains.
        int sx = 0, sy = 0, sz = 0, wellCount = 0;
        for (int i = 0; i < c.length; i++) {
            if (c[i] == Voxels.GRAVITY) {
                sx += i & 15; sy += (i >> 4) & 15; sz += i >> 8; wellCount++;
            }
        }
        if (wellCount == 0) return;
        int gx = sx / wellCount, gy = sy / wellCount, gz = sz / wellCount;
        int goalCell = gx + 16 * (gy + 16 * gz);
        int seq = nextStamp();
        int moves = 0;
        // Bucket voxels by distance to the centroid; processed farthest-first below.
        if (bucketNext == null || bucketNext.length != c.length) {
            bucketNext = new int[c.length];
            bucketGoal = new int[c.length];
        }
        int[] head = bucketHead, next = bucketNext, goal = bucketGoal;
        Arrays.fill(head, -1);
        for (int i = 0; i < c.length; i++) {
            int id = c[i];
            if (id == 0) continue;
            int x = i & 15, y = (i >> 4) & 15, z = i >> 8;
            // No blanket levitation: stamping every cell froze unmoved matter mid-air in chunks.
            // tryStep stamps only the cells that actually moved.
            if (id == Voxels.GRAVITY) continue;
            int dx = gx - x, dy = gy - y, dz = gz - z;
            int bestD = dx * dx + dy * dy + dz * dz;
            goal[i] = goalCell;
            next[i] = head[bestD];
            head[bestD] = i;
        }
        // Farthest first: surface voxels sink into the pack before interior voxels move and
        // restamp the cells below them (closest-first froze the surface layer in place, so
        // arrivals stacked upward into a mohawk instead of the ball compacting).
        for (int d2 = head.length - 1; d2 >= 2; d2--) {   // d2 == 1 is already touching the well
            for (int i = head[d2]; i >= 0; i = next[i]) {
                int id = c[i];
                if (id == 0 || id == Voxels.GRAVITY || pullStamp[i] == seq) continue;
                int w = goal[i];
                moves += marchLocal(i, i & 15, (i >> 4) & 15, i >> 8,
                        w & 15, (w >> 4) & 15, w >> 8, id, seq);
            }
        }
        if (moves > 0) { touch(); setChanged(); }
    }

    /** Drives one voxel toward the well: a weight-scaled number of axis-aligned single cells. */
    private int marchLocal(int i, int x, int y, int z, int tx, int ty, int tz, int id, int seq) {
        int w = Voxels.sinkWeight(id);
        int steps = pullSteps(id);
        int cx = x, cy = y, cz = z;
        int moved = 0;
        for (int s = 0; s < steps; s++) {
            int ddx = tx - cx, ddy = ty - cy, ddz = tz - cz;
            if (ddx == 0 && ddy == 0 && ddz == 0) break;
            int adx = Math.abs(ddx), ady = Math.abs(ddy), adz = Math.abs(ddz);
            boolean stepped = false;
            int a0 = weightedFirstAxis(adx, ady, adz);
            for (int pass = 0; pass < 3 && !stepped; pass++) {
                int ax = pass == 0 ? a0 : pass == 1 ? (a0 + 1) % 3 : (a0 + 2) % 3;
                int mx = cx + (ax == 0 ? Integer.signum(ddx) : 0);
                int my = cy + (ax == 1 ? Integer.signum(ddy) : 0);
                int mz = cz + (ax == 2 ? Integer.signum(ddz) : 0);
                if (mx == cx && my == cy && mz == cz) continue;
                if (mx == tx && my == ty && mz == tz) return moved; // hold at the rim, never eat the well
                int tid = c[mx + 16 * (my + 16 * mz)];
                int j = tryStep(i, mx, my, mz, id, w, seq, tx, ty, tz);
                if (j >= 0) {
                    i = j; cx = mx; cy = my; cz = mz; moved++; stepped = true;
                    // Viscous drag: one displacement per grab while inside liquid, so a packed
                    // ball mixes by flowing past neighbours instead of teleporting through them.
                    if (tid != 0 && Voxels.kind(tid) == Voxels.K.LIQUID) s = steps;
                }
            }
            if (!stepped) break;
        }
        return moved;
    }

    /**
     * Pulls this field's voxels toward a well that lives in ANOTHER block, inside a block cube of
     * {@code blockReach} side length (10 blocks by default, growing with the well's mass). Voxels
     * that walk off the edge hop into the neighbouring dust field (creating it in mid-air if
     * needed), so a well really does drain matter across block seams.
     */
    public void pullTowardWorld(Level level, int txv, int tyv, int tzv, int blockReach) {
        if (!(level instanceof ServerLevel sl)) return;
        BlockPos p = getBlockPos();
        int ox = p.getX() * 16, oy = p.getY() * 16, oz = p.getZ() * 16;
        // Reach is measured in whole blocks and checked once for the whole field, so a powder sitting
        // on the far side of the GRAV block is pulled just like the water flowing in next to it.
        int lo = -(blockReach / 2), hi = lo + blockReach - 1;
        int bdx = (txv >> 4) - p.getX(), bdy = (tyv >> 4) - p.getY(), bdz = (tzv >> 4) - p.getZ();
        if (bdx < lo || bdx > hi || bdy < lo || bdy > hi || bdz < lo || bdz > hi) return;
        // No blanket hold pass: stamping every cell levitated matter that never moved, leaving
        // frozen chunks hanging in the air when a pull stalled. tryStep/swapVoxels stamp only
        // cells that actually moved; packed pools rest on the ground regardless.
        int seq = nextStamp();
        int moves = 0;
        // Rotate scan origin each pull so the move budget doesn't starve the same voxels every tick
        // (that made some water blobs look frozen while others streamed in smoothly).
        int rot = seq & 15;
        for (int zz = 0; zz < 16 && moves < MOVE_BUDGET; zz++) {
            int z = (zz + rot) & 15;
            for (int yy = 0; yy < 16 && moves < MOVE_BUDGET; yy++) {
                int y = (yy + rot * 3) & 15;
                for (int xx = 0; xx < 16 && moves < MOVE_BUDGET; xx++) {
                    int x = (xx + rot * 7) & 15;
                    int i = x + 16 * (y + 16 * z);
                    int id = c[i];
                    if (id == 0 || id == Voxels.GRAVITY || pullStamp[i] == seq) continue;
                    moves += marchWorld(sl, i, x, y, z, txv, tyv, tzv, id, seq, ox, oy, oz);
                }
            }
        }
        if (moves > 0) {
            // The well is hauling us: animate and sync flat out so matter arrives visibly fast.
            gravPullTicks = 40;
            wake();
            touch();
            setChanged();
        }
    }

    /** Block-level entry point: pull toward a well somewhere else in the world. */
    public void pullToward(Level level, BlockPos target) {
        pullTowardWorld(level, target.getX() * 16 + 8, target.getY() * 16 + 8, target.getZ() * 16 + 8,
                Math.min(32, VoxelSim.gravityReachBlocks() * 2));
    }

    private int marchWorld(ServerLevel sl, int i, int x, int y, int z, int txv, int tyv, int tzv,
                           int id, int seq, int ox, int oy, int oz) {
        int w = Voxels.sinkWeight(id);
        int steps = Math.min(20, pullSteps(id));
        int cx = x, cy = y, cz = z;
        int moved = 0;
        for (int s = 0; s < steps; s++) {
            int tdx = txv - (ox + cx), tdy = tyv - (oy + cy), tdz = tzv - (oz + cz);
            if (tdx == 0 && tdy == 0 && tdz == 0) break;
            int adx = Math.abs(tdx), ady = Math.abs(tdy), adz = Math.abs(tdz);
            boolean stepped = false;
            int a0 = weightedFirstAxis(adx, ady, adz);
            for (int pass = 0; pass < 3 && !stepped; pass++) {
                int ax = pass == 0 ? a0 : pass == 1 ? (a0 + 1) % 3 : (a0 + 2) % 3;
                int mx = cx + (ax == 0 ? Integer.signum(tdx) : 0);
                int my = cy + (ax == 1 ? Integer.signum(tdy) : 0);
                int mz = cz + (ax == 2 ? Integer.signum(tdz) : 0);
                if (mx == cx && my == cy && mz == cz) continue;
                if (ox + mx == txv && oy + my == tyv && oz + mz == tzv) return moved; // hold at the rim
                if (mx >= 0 && mx < 16 && my >= 0 && my < 16 && mz >= 0 && mz < 16) {
                    int tid = c[mx + 16 * (my + 16 * mz)];
                    int j = tryStep(i, mx, my, mz, id, w, seq, txv - ox, tyv - oy, tzv - oz);
                    if (j >= 0) {
                        i = j; cx = mx; cy = my; cz = mz; moved++; stepped = true;
                        if (tid != 0 && Voxels.kind(tid) == Voxels.K.LIQUID) s = steps; // viscous drag
                    }
                } else {
                    // Leaving this block: full-state swap into the neighbouring field (through
                    // occupants, like tryStep; no seam stall, no putExact state reset). Build a
                    // fresh field only when the target is empty air with no field yet.
                    int wtx = ox + mx, wty = oy + my, wtz = oz + mz;
                    int tid = DustWorld.readVoxel(sl, wtx, wty, wtz);
                    if (tid < 0 || tid == Voxels.GRAVITY || tid == Voxels.GPMP
                            || tid == Voxels.GRAVITON || tid == Voxels.ANTIMATTER) return moved;
                    // Shell rule across the seam too: inside the core radius, rest on the pack
                    // instead of swapping through it.
                    if (tid != 0 && Math.max(Math.abs(wtx - txv), Math.max(Math.abs(wty - tyv), Math.abs(wtz - tzv))) <= 2) return moved;
                    if (DustWorld.swapVoxels(sl, ox + cx, oy + cy, oz + cz, wtx, wty, wtz)) return moved + 1;
                    if (tid == 0) {
                        DustWorld.moveVoxel(sl, ox + cx, oy + cy, oz + cz, wtx, wty, wtz, id);
                        return moved + 1;
                    }
                    return moved;
                }
            }
            if (!stepped) break;
        }
        return moved;
    }

    /** Cells a single GRAV field may move in a neighbouring block per tick. Was 1024, which
     *  starved dense pools: a full 16^3 field needs ~50k cell-moves to drain, i.e. seconds of
     *  ball-up time per layer. 16384 keeps the haul fluid without unbounded tick cost. */
    private static final int MOVE_BUDGET = 16384;

    /**
     * The well does the scanning: every dust field inside its 10x10x10 block cube (growing to
     * 13x13x13 as GRAV packs more of its own mass) is told to haul its matter toward this grain.
     * Only GRAV fields pay for the sweep, and matter streams across block seams instead of piling
     * up on an invisible wall one block out.
     */
    private void pullFromWell(Level level) {
        BlockPos p = getBlockPos();
        // Centroid of every grain (the old first-found grain is index-biased to a cluster
        // corner, which dragged the whole accretion cone off-centre into a teardrop).
        int sx = 0, sy = 0, sz = 0, wells = 0;
        for (int i = 0; i < c.length; i++) {
            if (c[i] == Voxels.GRAVITY) { sx += i & 15; sy += (i >> 4) & 15; sz += i >> 8; wells++; }
        }
        if (wells == 0) return;
        int reach = Math.min(26, 20 + gravMass / 4);
        int lo = -(reach / 2), hi = lo + reach - 1;
        int wvx = p.getX() * 16 + sx / wells;
        int wvy = p.getY() * 16 + sy / wells;
        int wvz = p.getZ() * 16 + sz / wells;
        for (int bx = lo; bx <= hi; bx++)
            for (int by = lo; by <= hi; by++)
                for (int bz = lo; bz <= hi; bz++) {
                    if (bx == 0 && by == 0 && bz == 0) continue;
                    BlockPos n = p.offset(bx, by, bz);
                    if (level.getBlockEntity(n) instanceof DustBlockEntity other) {
                        other.pullTowardWorld(level, wvx, wvy, wvz, reach);
                    }
                }
    }

    /** The block this particle field belongs to; a freshly placed field never culls itself. */
    public BlockPos origin() {
        return origin == null ? getBlockPos() : origin;
    }

    /** Direct placement starts a fresh field here. Existing fields keep the origin they inherited. */
    public void setOriginIfAbsent(BlockPos p) {
        if (origin == null) origin = p.immutable();
    }

    /** When a particle flows into a new block, the new field inherits the source field's origin. */
    public void inheritOrigin(VoxelBlockEntity source) {
        if (origin != null) return;
        if (source instanceof DustBlockEntity d) origin = d.origin().immutable();
        else if (source != null) origin = source.getBlockPos().immutable();
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, DustBlockEntity be) {
        if (!com.powdercraft.SimChunks.awake(level, pos)) return;
        if (com.powdercraft.SimPause.isPaused()) {
            be.tickSim(level, pos, state);   // paused branch only syncs, nothing moves
            return;
        }
        // A field vanishes only after it has FLOWED more than two chunks from its own spray origin.
        // Fresh atomizer voxels have origin == pos, so they are never wiped on the tick they are made.
        BlockPos o = be.origin();
        if (Math.abs(pos.getX() - o.getX()) > DustWorld.ORIGIN_RANGE_BLOCKS
                || Math.abs(pos.getY() - o.getY()) > DustWorld.ORIGIN_RANGE_BLOCKS
                || Math.abs(pos.getZ() - o.getZ()) > DustWorld.ORIGIN_RANGE_BLOCKS) {
            be.clearCells();
            Arrays.fill(be.life, (byte) 0);
            Arrays.fill(be.press, 0.0F);
            Arrays.fill(be.src, (byte) 0);
            be.shapeVersion++;
            be.setChanged();
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            return;
        }
        // The bitmap is exact, so the occupied count is 64 popcounts instead of 4096 reads. The
        // GRAVITY census (only needed for GRAV pull strength) rescans the cells only when the field
        // changed or every few ticks, instead of on every tick of every dust block.
        int occupied = 0;
        for (long w : be.occupancy) occupied += Long.bitCount(w);
        if (occupied != be.lastCensusOccupied || (level.getGameTime() & 3) == 0) {
            int mass = 0;
            for (short b : be.c) if (b == Voxels.GRAVITY) mass++;
            be.gravMass = mass;
            be.gravPresent = mass > 0;
            be.lastCensusOccupied = occupied;
        }
        if (be.gravPullTicks > 0) be.gravPullTicks--;

        // A leaked/flowed field that no longer holds a single voxel is dead weight: it still costs
        // ~150 KB of arrays and a full NBT save every time the chunk is written. Empty fields used
        // to linger forever, so a Tron that leaked across block seams could leave thousands of them
        // in one chunk. An empty field read back from disk is already stale (a live field that runs
        // dry deletes itself long before an autosave), so drop it at once; a freshly built field
        // gets a short grace period in case its first voxel arrives a tick late.
        be.liveVoxels = occupied;
        if (occupied == 0) {
            // Keep the field warm while the block above still holds material: a falling stream
            // will arrive here soon, and reusing this field's arrays beats deleting it and
            // allocating ~150 KB again during the same blast.
            if (level.getBlockEntity(pos.above()) instanceof DustBlockEntity up && up.liveVoxels > 0) {
                be.emptySteps = 0;
                return;
            }
            // Keep the field while flattened voxel entities live in it: they carry the signal and
            // the block reads them back.
            if (!level.getEntitiesOfClass(com.powdercraft.entity.VoxelEntity.class,
                    new net.minecraft.world.phys.AABB(pos)).isEmpty()) {
                be.emptySteps = 0;
                return;
            }
            int limit = EMPTY_FIELD_GRACE + Math.floorMod(pos.hashCode(), 40);
            if (be.fromDisk || ++be.emptySteps >= limit) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            }
            return;
        }
        be.emptySteps = 0;

        be.tickSim(level, pos, state);

        // Gravity runs last so the well always wins over ordinary falling within the same tick.
        if (be.gravPresent) {
            be.wake();
            be.pullLocal();
            be.pullFromWell(level);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        if (origin != null) {
            tag.putLongArray("Origin", new long[]{origin.getX(), origin.getY(), origin.getZ()});
        }
    }

    protected void loadAdditional(CompoundTag tag) {
        if (tag.contains("Origin")) {
            long[] o = tag.getLongArray("Origin");
            if (o.length == 3) origin = new BlockPos((int) o[0], (int) o[1], (int) o[2]);
        }
    }
}
