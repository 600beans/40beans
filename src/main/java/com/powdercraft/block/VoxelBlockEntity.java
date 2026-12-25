package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** A block holding a 16x16x16 grid of voxels, each with an element id and a temperature. */
public abstract class VoxelBlockEntity extends BlockEntity implements FieldOwner {
    /** Read config once per reload instead of thousands of times inside the lifetime loop. */
    private record Tuning(int particleDelay, int simPasses, int motionPasses, int streamSpeed, int chemistryPasses,
                          boolean lifetime, int contactBoostTicks, float contactChance, int syncEvery,
                          int syncsPerTick) {}

    private static volatile Tuning tuning;

    /** Live VoxelBlockEntity instances (both sides). Hard cap in VoxelSim.ensure(): gas drift
     *  crossing into air creates new fields (~250 KB arrays each); unbounded proliferation at
     *  high TPS OOM-crashed the heap (2026-12-15). Decremented in setRemoved. */
    public static int totalFieldCount;
    /** Fields currently asleep (debug counter). */
    public static int sleepingFieldCount;
    /** Cross-field neighbour notifications this tick (not every one is a wake-up). */
    public static int neighbourNotifications;
    /** Actual wake-ups of sleeping fields caused by neighbours this tick. */
    public static int neighbourWakeUps;
    /** Approximate bytes of block-entity sync payloads sent (diagnostic). */
    public static long syncBytesOut;
    /** Lifecycle delay accumulators in ns: edit -> sync -> client -> rebuilt -> visible. */
    public static long editToSyncNs, syncToClientNs, clientToRebuildNs, rebuildToVisibleNs;
    public static int editToSyncN, syncToClientN, clientToRebuildN, rebuildToVisibleN;
    /** Server-side nanos of the last external edit on this field (0 = none pending). */
    public long editNano;
    /** Client-side marks for the lifecycle breakdown. */
    public long clientSyncNano, rebuiltNano;
    private boolean fieldCounted = true;

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (fieldCounted) {
            fieldCounted = false;
            totalFieldCount--;
        }
    }

    public static void refreshTuning() {
        // Every value here is a live config read: the debug stick sliders must actually bite.
        tuning = new Tuning(
                Math.max(1, PowderConfig.PARTICLE_DELAY.get()),
                Math.max(1, PowderConfig.SIMULATION_PASSES_PER_STEP.get()),
                Math.max(1, PowderConfig.MOTION_PASSES.get()),
                Math.max(1, PowderConfig.STREAM_SPEED.get()),
                Math.max(1, PowderConfig.CHEMISTRY_PASSES.get()),
                PowderConfig.PARTICLE_LIFETIME.get(),
                Math.max(0, PowderConfig.CONTACT_LIFETIME_BOOST_TICKS.get()),
                PowderConfig.CONTACT_LIFETIME_CHANCE.get().floatValue(),
                Math.max(1, PowderConfig.BLOCK_SYNC_INTERVAL_TICKS.get()),
                Math.max(1, PowderConfig.SYNCS_PER_TICK.get()));
    }

    private static Tuning tuning() {
        Tuning t = tuning;
        if (t == null) {
            refreshTuning();
            t = tuning;
        }
        return t;
    }

    /** Element id per voxel. A short keeps the id space open past the old 256-element byte limit. */
    public final short[] c;
    /**
     * One bit per voxel, set when the cell is not empty. Kept exact by {@link #setCell} so the
     * simulation can walk only occupied cells instead of scanning the whole field every step.
     */
    public final long[] occupancy;
    /** Bit i set when cell i holds a gas voxel (layer gas-pass plane skips; maintained in setCell). */
    public final long[] gasOcc;
    /** Live counts maintained in setCell: gravity sources (orbit/gravity gates) and gravitons. */
    public int gravCount;
    public int gravitonCount;
    /** Redstone power this field is currently emitting (0..15); used for tint bookkeeping. */
    public int redstoneLastSignal;
    /** Per-tick cache of "does this field contain redstone", so live signal reads stay cheap. */
    public long redstoneScanTick = Long.MIN_VALUE;
    public boolean redstonePresent;
    public final float[] t;
    /** "Already moved this step" flags, cleared at the start of every simulation step (1 byte per voxel). */
    public final byte[] moved;
    /** Remaining lifetime in 10-tick units; 0 = permanent (solids). */
    public final byte[] life;
    /** Heat/lava exposure counter used by slow cooking reactions (coal dust -> gunpowder). */
    public final byte[] exposure;
    /** Items each particle has already produced; capped per particle (see VoxelSim.takeDropBudget). */
    public final byte[] drops;
    /** Pressure belongs to the particle, not to the air grid: -100..100. */
    public final float[] press;
    /** Distance in voxels from the original source of a flowing liquid. */
    public final byte[] src;
    /** Per-voxel rainbow state: 0 = ordinary colour, 1 = static rainbow, 2 = animated rainbow. */
    public final byte[] rainbow;
    /** Optional RGB override inherited from the element that produced this voxel. */
    public final int[] tint;

    public static int packTint(int rgb) { return rgb == 0 ? 0 : rgb | 0xFF000000; }
    public static int tintRgb(int stored) { return stored == 0 ? 0 : stored & 0x00FFFFFF; }

    /** Brief brush-placed cohesion; holds an element id, so it is as wide as {@link #c}. */
    public final short[] anchor;
    /** Last movement vector of each voxel in voxels/step. */
    public final float[] vx;
    public final float[] vy;
    public final float[] vz;
    /**
     * Persistent fall velocity (cells/pass, >= 0) per voxel: semi-implicit accumulation toward the
     * element's terminal budget, reset on landing. Server-side sim state only (saved, not synced);
     * travels with the voxel through swaps exactly like temperature does.
     */
    public final float[] fallVel;
    /**
     * Sub-cell fall remainder in [0,1): continuous position = cell - fallFrac while falling.
     * Synced (quantized) for flagged movers so the client can render true sub-cell motion at any
     * TPS instead of relying on interpolation glide alone.
     */
    public final float[] fallFrac;
    /** Client mirror of fallFrac from the last snapshot (drawn sub-cell Y offset). */
    public final float[] fracY;
    /**
     * Persistent movement heading per voxel (stored dir+1; 0 = none), exchanged through swaps like
     * fallVel. Gases keep their last drift direction across steps, powders/liquids keep their last
     * diagonal/spread direction - re-rolling headings every step made individual voxels swap ±1
     * cell constantly, which interpolation rendered as smooth vibration.
     */
    public final byte[] heading;
    /**
     * Direction (dir+1, 0 = unknown) the current occupant arrived from, set by every swap.
     * Anti-oscillation memory: a voxel refuses ONE move straight back into the empty cell it
     * just left, then the memory clears. Per-step stamps forget after a step, which is why
     * A-B-A bounces could repeat forever; this one-refusal rule (the original, NOT the
     * persistent version that jammed flow into piles) breaks the bounce without ever
     * permanently blocking a direction - after one refusal the move proceeds normally.
     */
    public final byte[] cameFrom;
    /**
     * Step stamp (low byte of the sim step counter) of the last portal arrival on this voxel.
     * Travels with the voxel through swaps, so matter that just left a portal cannot ride it
     * straight back in (portal ping-pong). 0 = no recent arrival; stale values cost one refusal.
     */
    public final byte[] portalCd;
    /**
     * Marks cells whose vx/vy/vz is a true recorded net displacement (set only by recordMotion,
     * cleared by every swap). The sync sparse list and the client's offset fold use ONLY these
     * cells - swap() stamps ±1 on every cell it touches, and folding those last-touch stamps as
     * if they were the occupant's net displacement injected ±1-cell garbage offsets every step.
     */
    public final byte[] dispFlag;
    /** Cell ids as of the last client rebuild (slab partial-rebuild dirty detection). */
    public final short[] builtC;
    /** Cells whose id changed since the last sync packet (delta sync; set in setCell/clearCells). */
    public final byte[] cellDirty;
    private int dirtyCellCount;
    /** Bumped whenever any src[] value changes (liquid source-distance delta gating). */
    public int srcVersion;
    private boolean sentFull;
    private int syncsSinceFull;
    /** Client-side: has this instance ever applied a full (non-delta) snapshot? */
    private boolean clientReceivedFull;
    private boolean resyncRequested;
    private int lastSentColorVersion = -1;
    private int lastSentSrcVersion = -1;
    private boolean lastSentTintNonzero;
    /** Per-voxel wetness/hydration (0..255). Water wets materials; heat evaporates it. */
    public final byte[] wet;
    /** Per-voxel static/electrical charge (-128..127 stored as byte). */
    public final byte[] charge;
    /**
     * Cells a voxel moved between the previous and the current client snapshot (+ = it came from
     * above). The renderer draws it that far behind and glides it in, like vanilla particles
     * interpolating prevX/prevY/prevZ.
     */
    public final byte[] lagY;
    /**
     * Persistent per-voxel render offset in cell units (client-side only): where the drawn voxel
     * sits relative to its snapshot cell. On each snapshot it is shifted by -displacement so the
     * absolute drawn position doesn't jump, then the renderer decays it exponentially to zero.
     * Exponential damping is continuous at snapshot boundaries at ANY smoothing value - unlike
     * scaling the displacement by frac, which overshoots backward past the previous snapshot
     * whenever smoothing > 100% (the "bouncy" sawtooth).
     */
    public final float[] offX;
    public final float[] offY;
    public final float[] offZ;
    /**
     * Signum of the last displacement folded at each cell (client-side). A new fold that
     * exactly reverses it is sim churn (A<->B oscillation), not travel: the renderer snaps
     * instead of gliding, so oscillation draws still while genuine streams (same direction
     * snapshot after snapshot) keep their glide.
     */
    public final byte[] lastDx;
    public final byte[] lastDy;
    public final byte[] lastDz;
    /**
     * Linear glide rates (cells/ms): applied fold delta / sync period, set at fold time.
     * The renderer moves offsets toward zero at this constant rate, arriving exactly one
     * period after the fold - true linear interpolation. (Exponential decay never arrives
     * and re-folds accumulated against the ±4 clamp, elastic-settling on every landing.)
     */
    public final float[] rateX;
    public final float[] rateY;
    public final float[] rateZ;
    /** True while any render offset is still gliding (renderer decays and clears it). */
    public boolean offActive;
    /**
     * Client render hint: the last received sync carried movement. Set only when a sync packet
     * with displacement data arrives, cleared by a quiet sync. Never saved or sent to the server;
     * the renderer uses it to decide whether a liquid field is airborne.
     */
    public volatile boolean renderMoving;
    /**
     * Generation of the rendered motion data (sub-cell remainder / previous-position offsets).
     * Bumped whenever a snapshot applies or the renderer decays an offset; the instanced
     * renderer re-packs its dynamic stream only when this changes.
     */
    public volatile int motionVersion;
    /** Last render-frame wall time for this field, for offset decay. */
    public long renderClockNano;
    /** Game time of the last snapshot applied, used to interpolate over the sync interval. */
    public long lastSyncTime;
    /** Game time of the last bulk edit (many cells in one sync), used for rebuild priority. */
    public long bulkEditTick;
    /** Wall-clock receipt time of the last snapshot; sub-tick syncs share a game tick, so the
     *  interpolation alpha needs a finer clock than {@link #lastSyncTime}. */
    public long lastSyncNano;
    /** Measured interval between snapshot bursts (ms, EMA). All sub-tick syncs of one step arrive
     *  in a single burst, so a computed period (step/syncs) understates the real glide window and
     *  motion freezes between steps; measuring arrivals gives the true interval. */
    public float syncPeriodMs;
    /** Coarse air grid, (sn/4)^3 cells of 4x4x4 voxels. Channels: 0 pressure,1 vx,2 vy,3 vz,4 temp,5 humidity. */
    public final float[][] air;
    protected final VoxelSim sim;

    /**
     * The single mutator for element ids, so the occupancy bitmap can never drift from {@link #c}.
     * Swaps that just exchange two cells may keep writing {@code c} directly: they never change
     * whether a cell is occupied.
     */
    public void setCell(int i, int id) {
        int old = c[i];
        if (old == id) return;
        c[i] = (short) id;
        if (cellDirty[i] == 0) {
            cellDirty[i] = 1;
            dirtyCellCount++;
        }
        if ((old == 0) != (id == 0)) {
            if (id == 0) occupancy[i >> 6] &= ~(1L << (i & 63));
            else occupancy[i >> 6] |= 1L << (i & 63);
        }
        if (id != 0 && Voxels.kind(id) == Voxels.K.GAS) gasOcc[i >> 6] |= 1L << (i & 63);
        else gasOcc[i >> 6] &= ~(1L << (i & 63));
        if (VoxelSim.isGravSource(id)) gravCount++;
        if (VoxelSim.isGravSource(old)) gravCount--;
        if (id == Voxels.GRAVITON) gravitonCount++;
        if (old == Voxels.GRAVITON) gravitonCount--;
    }

    /** Bulk erase, e.g. when a chamber or well is emptied. */
    public void clearCells() {
        java.util.Arrays.fill(c, (short) 0);
        java.util.Arrays.fill(occupancy, 0L);
        java.util.Arrays.fill(gasOcc, 0L);
        gravCount = 0;
        gravitonCount = 0;
        java.util.Arrays.fill(cellDirty, (byte) 1);
        dirtyCellCount = cellDirty.length;
        java.util.Arrays.fill(fallVel, 0.0F);
        java.util.Arrays.fill(fallFrac, 0.0F);
        java.util.Arrays.fill(heading, (byte) 0);
        java.util.Arrays.fill(cameFrom, (byte) 0);
        java.util.Arrays.fill(dispFlag, (byte) 0);
    }

    /** Rebuilds the bitmap from the cell array after loading or any untracked bulk write. */
    public void rebuildOccupancy() {
        java.util.Arrays.fill(occupancy, 0L);
        java.util.Arrays.fill(gasOcc, 0L);
        gravCount = 0;
        gravitonCount = 0;
        for (int i = 0; i < c.length; i++) {
            int id = c[i];
            if (id != 0) {
                occupancy[i >> 6] |= 1L << (i & 63);
                if (Voxels.kind(id) == Voxels.K.GAS) gasOcc[i >> 6] |= 1L << (i & 63);
                if (VoxelSim.isGravSource(id)) gravCount++;
                if (id == Voxels.GRAVITON) gravitonCount++;
            }
        }
    }

    public int simN() { return sim.sn; }
    public int simSize() { return sim.ssize; }
    public int idx(int x, int y, int z) { return sim.idxI(x, y, z); }

    /* ------------------------------------------------------------ FieldOwner: pure delegation
     * to this block entity's own arrays and services. No behaviour lives here beyond the
     * neighbour/creation resolution that used to sit inline in VoxelSim.look/ensure. */

    @Override public short[] c() { return c; }
    @Override public long[] occupancy() { return occupancy; }
    @Override public long[] gasOcc() { return gasOcc; }
    @Override public float[] t() { return t; }
    @Override public byte[] moved() { return moved; }
    @Override public byte[] life() { return life; }
    @Override public byte[] exposure() { return exposure; }
    @Override public byte[] drops() { return drops; }
    @Override public float[] press() { return press; }
    @Override public byte[] src() { return src; }
    @Override public byte[] rainbow() { return rainbow; }
    @Override public int[] tint() { return tint; }
    @Override public short[] anchor() { return anchor; }
    @Override public float[] vx() { return vx; }
    @Override public float[] vy() { return vy; }
    @Override public float[] vz() { return vz; }
    @Override public float[] fallVel() { return fallVel; }
    @Override public float[] fallFrac() { return fallFrac; }
    @Override public byte[] heading() { return heading; }
    @Override public byte[] cameFrom() { return cameFrom; }
    @Override public byte[] dispFlag() { return dispFlag; }
    @Override public byte[] portalCd() { return portalCd; }
    @Override public byte[] wet() { return wet; }
    @Override public byte[] charge() { return charge; }
    @Override public float[][] air() { return air; }
    @Override public long[] faceLoose() { return faceLoose; }
    @Override public int gravCount() { return gravCount; }
    @Override public int gravitonCount() { return gravitonCount; }
    @Override public int colorVersion() { return colorVersion; }
    @Override public int srcVersion() { return srcVersion; }
    @Override public void bumpColorVersion() { colorVersion++; }
    @Override public void bumpSrcVersion() { srcVersion++; }
    @Override public int occupiedCount() { return remainingVoxels(); }
    @Override public VoxelSim sim() { return sim; }
    @Override public Level level() { return getLevel(); }
    @Override public BlockPos blockPos() { return getBlockPos(); }
    @Override public void markChanged() { setChanged(); }
    @Override public void wakeFromNeighbour() { wakeNeighbour(this); }
    @Override public void clearDeferredTicks() { deferredTicks = 0; }

    /** Slot code for a neighbouring block: 1 empty space, 2 wall, 3 existing dust field. */
    @Override
    public int neighbourState(int cx, int cy, int cz) {
        Level lv = getLevel();
        BlockPos p = getBlockPos().offset(cx, cy, cz);
        if (lv == null || lv.isOutsideBuildHeight(p) || !lv.hasChunkAt(p)) return 2;
        if (lv.getBlockEntity(p) instanceof DustBlockEntity) return 3;
        BlockState bs = lv.getBlockState(p);
        return (bs.isAir() || bs.is(ModBlocks.DUST.get())) ? 1 : 2;
    }

    @Override
    public FieldOwner neighbourField(int cx, int cy, int cz) {
        Level lv = getLevel();
        if (lv == null) return null;
        BlockPos p = getBlockPos().offset(cx, cy, cz);
        return lv.getBlockEntity(p) instanceof DustBlockEntity d ? d : null;
    }

    /** Per-tick new-field creation budget (proliferation guard, see {@link #totalFieldCount}). */
    private static long createTick = -1L;
    private static int createCount;

    /** Creates a dust field in an empty neighbouring block, subject to the proliferation caps. */
    @Override
    public FieldOwner ensureNeighbourField(int cx, int cy, int cz) {
        if (totalFieldCount >= PowderConfig.MAX_DUST_FIELDS.get()) return null;
        Level lv = getLevel();
        if (lv == null) return null;
        long gt = lv.getGameTime();
        if (gt != createTick) {
            createTick = gt;
            createCount = 0;
        }
        if (createCount >= 256) return null;
        createCount++;
        BlockPos p = getBlockPos().offset(cx, cy, cz);
        lv.setBlock(p, ModBlocks.DUST.get().defaultBlockState(), 3);
        if (lv.getBlockEntity(p) instanceof DustBlockEntity d) {
            // A particle crossing into this cell carries the original spray's range with it.
            d.inheritOrigin(this);
            // ...and the source field's runtime eligibility: no load stagger for fields that
            // are created by movement rather than loaded from disk.
            d.inheritRuntimeEligibility(this);
            return d;
        }
        return null;
    }

    protected int age;
    protected int idle;
    protected boolean active = true;
    protected boolean dirty;
    /** Bumped whenever voxel occupancy changes so collision and render caches can rebuild. */
    public int shapeVersion;
    /** Bumped when voxel colours change (heat/light), so the renderer can rebuild only when needed. */
    public int colorVersion;
    /** Lazily recomputed block-light level: no 4096-cell scan unless the light engine asks. */
    private int lightEmission;
    private boolean lightDirty = true;

    public int lightEmission() {
        if (lightDirty) {
            lightEmission = computeLightEmission();
            lightDirty = false;
        }
        return lightEmission;
    }

    private int computeLightEmission() {
        int max = 0;
        int glowing = 0;
        boolean powered = false;
        for (int id : c) if (Voxels.isLed(id)) { powered = levelLedPowered(id); if (powered) break; }
        for (int id : c) {
            int level = Voxels.isLed(id) ? (powered ? Voxels.lightEmission(id) : 0)
                    : Voxels.lightEmission(id);
            if (level > 0) {
                glowing++;
                if (level > max) max = level;
            }
        }
        if (glowing <= 0) return 0;
        // Coarse density buckets: a few sparks glow softly, a dense pool glows stronger, but a
        // single particle moving across a bucket edge no longer flips the block light every tick
        // (that was the visible blinking). Wide ranges make crossings rare.
        float share = glowing >= 25 ? 1.0F : glowing >= 10 ? 0.8F : glowing >= 4 ? 0.6F : 0.45F;
        int scaled = Math.max(2, Math.round(max * share));
        return Math.min(max, Math.max(1, scaled));
    }

    private boolean levelLedPowered(int id) {
        Level level = getLevel();
        if (level == null) return false;
        if (level.hasNeighborSignal(getBlockPos())) return true;
        return level instanceof net.minecraft.server.level.ServerLevel server
                && com.powdercraft.block.RedstoneWire.signalAt(server, getBlockPos()) > 0;
    }

    private void refreshLight(Level level, BlockPos pos) {
        if (!lightDirty) return;
        int before = lightEmission;
        lightEmission = computeLightEmission();
        lightDirty = false;
        if (before != lightEmission) level.getLightEngine().checkBlock(pos);
    }

    protected VoxelBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        this(type, pos, state, VoxelSim.DEFAULT_N);
    }

    protected VoxelBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, int simN) {
        super(type, pos, state);
        totalFieldCount++;
        this.sim = new VoxelSim(this, simN);
        int s = sim.ssize;
        this.c = new short[s];
        this.occupancy = new long[(s + 63) >> 6];
        this.gasOcc = new long[(s + 63) >> 6];
        this.t = new float[s];
        this.moved = new byte[s];
        this.life = new byte[s];
        this.exposure = new byte[s];
        this.drops = new byte[s];
        this.press = new float[s];
        this.src = new byte[s];
        this.rainbow = new byte[s];
        this.tint = new int[s];
        this.anchor = new short[s];
        this.vx = new float[s];
        this.vy = new float[s];
        this.vz = new float[s];
        this.fallVel = new float[s];
        this.fallFrac = new float[s];
        this.heading = new byte[s];
        this.cameFrom = new byte[s];
        this.dispFlag = new byte[s];
        this.builtC = new short[s];
        this.cellDirty = new byte[s];
        java.util.Arrays.fill(this.cellDirty, (byte) 1);
        this.dirtyCellCount = s;
        this.wet = new byte[s];
        this.charge = new byte[s];
        this.portalCd = new byte[s];
        // Sub-tick render lag per voxel (only small fields, i.e. loose dust, need it).
        this.lagY = new byte[s <= 24 * 24 * 24 ? s : 0];
        this.offX = new float[lagY.length];
        this.offY = new float[lagY.length];
        this.offZ = new float[lagY.length];
        this.lastDx = new byte[lagY.length];
        this.lastDy = new byte[lagY.length];
        this.lastDz = new byte[lagY.length];
        this.rateX = new float[lagY.length];
        this.rateY = new float[lagY.length];
        this.rateZ = new float[lagY.length];
        this.fracY = new float[lagY.length];
        int airN = Math.max(1, simN / 4);
        int airSize = airN * airN * airN;
        this.air = new float[6][airSize];
        java.util.Arrays.fill(t, 22.0F);
        java.util.Arrays.fill(air[4], 22.0F);
        java.util.Arrays.fill(air[5], 0.25F);
    }

    /** Physical size of one voxel field in blocks; Tiny World spans 3 blocks on every axis. */
    public int voxelScale() {
        return 1;
    }

    public int voxelScaleX() { return voxelScale(); }

    public int voxelScaleY() { return voxelScale(); }

    public int voxelScaleZ() { return voxelScale(); }

    /**
     * Sealed display cases render their contents as contained, stable little cubes instead of the loose
     * dust billboards. Dust fields keep the cheaper flowing-pixel renderer.
     */
    public boolean stableRender() {
        return false;
    }

    /** Whether the client should render this BE even when its own block box is off-screen. */
    public boolean renderOffScreen() {
        return false;
    }

    /** Client-side render box; may extend beyond the block for large chambers. */
    public net.minecraft.world.phys.AABB renderAabb() {
        BlockPos p = getBlockPos();
        double hx = voxelScaleX() * 0.5D, hy = voxelScaleY() * 0.5D, hz = voxelScaleZ() * 0.5D;
        double cx = p.getX() + 0.5D + renderOffsetX();
        double cy = p.getY() + 0.5D + renderOffsetY();
        double cz = p.getZ() + 0.5D + renderOffsetZ();
        return new net.minecraft.world.phys.AABB(cx - hx, cy - hy, cz - hz, cx + hx, cy + hy, cz + hz);
    }

    /** Shift of the field centre from this block entity's own centre, in blocks. */
    public double renderOffsetX() { return 0.0D; }

    public double renderOffsetY() { return 0.0D; }

    public double renderOffsetZ() { return 0.0D; }

    /** World-space centre of one local voxel inside this block entity's field. */
    public Vec3 voxelCenter(int x, int y, int z) {
        BlockPos p = getBlockPos();
        int n = sim.sn;
        return new Vec3(
                p.getX() + 0.5D + renderOffsetX() + ((x + 0.5D) / n - 0.5D) * voxelScaleX(),
                p.getY() + 0.5D + renderOffsetY() + ((y + 0.5D) / n - 0.5D) * voxelScaleY(),
                p.getZ() + 0.5D + renderOffsetZ() + ((z + 0.5D) / n - 0.5D) * voxelScaleZ());
    }

    /** Sealed cells only react with themselves; open cells flow into their neighbours. */
    public abstract boolean sealed();

    /** Sealed fields are museums of a scene; their contents should not evaporate. Loose dust does age. */
    protected boolean agesParticles() {
        return true;
    }

    /** Wakes a field because a neighbouring field changed it (counted for diagnostics). */
    public static void wakeNeighbour(VoxelBlockEntity be) {
        // Only a sleeping neighbour needs a full wake. An active field already ticks, and its
        // idle counter should reflect its own work, not how often neighbours touched it -
        // otherwise a busy water mass can never let any of its fields sleep.
        if (!be.active) {
            be.wake();
            neighbourWakeUps++;
        }
        neighbourNotifications++;
    }

    public void wake() {
        externalWakes++;
        boolean wasInactive = !active;
        if (wasInactive) {
            active = true;
            if (sleepingFieldCount > 0) sleepingFieldCount--;
        }
        idle = 0;
        // Only schedule a block tick when transitioning from sleeping to active; an active
        // field is already scheduled and re-scheduling on every voxel write wastes tick time.
        if (wasInactive && level != null && !level.isClientSide) {
            BlockState bs = level.getBlockState(worldPosition);
            if (bs.getBlock() instanceof ParticleBlock) {
                level.scheduleTick(worldPosition, bs.getBlock(), 1);
            }
        }
    }

    /** Client-side: has this instance ever applied a full (non-delta) snapshot? */
    public boolean receivedFullSnapshot() {
        return clientReceivedFull;
    }

    /** Runtime simulation-eligibility counters (overlay diagnostics). */
    public static int dynFieldsCreated, staggerWaitTicks, boundaryPauses;
    /** Fields that reached sleep with unsynced changes (flushed immediately by the fix). */
    public static int sleptDirty;
    /** Fields that fell asleep while deferred (must stay 0 after the deferred-idle fix). */
    public static int sleptAfterDefer;

    /**
     * A field created by voxel movement (not loaded from disk) inherits the source field's
     * runtime eligibility instead of the 0-39 tick load stagger, so matter crossing a field
     * boundary does not pause for up to two seconds. Never steps twice in one tick: the
     * global cadence and per-pass move stamps still apply.
     */
    public void inheritRuntimeEligibility(VoxelBlockEntity source) {
        if (getLevel() == null) return;
        long gt = getLevel().getGameTime();
        long from = source != null && source.firstStepTick >= 0L ? source.firstStepTick : gt;
        firstStepTick = Math.max(from, gt); // never earlier than now
        runtimeCreated = true;
        dynFieldsCreated++;
        if (!active) boundaryPauses++;
        wake();
    }

    /** Ticks between simulation steps for this field. A field holding a GRAV well runs flat out. */
    protected int particleDelay() {
        return tuning().particleDelay;
    }

    /** True for fields created during gameplay (movement), not loaded from disk. */
    public boolean runtimeCreated;

    /** Ticks between network syncs. GRAV fields push every change immediately so pulls look instant. */
    protected int syncEvery() {
        return tuning().syncEvery;
    }

    /** Server-side: force the next sync packet for this field to be a full keyframe
     *  (a client asked after receiving a delta without ever getting a full snapshot). */
    public void forceFullSync() {
        sentFull = false;
        java.util.Arrays.fill(cellDirty, (byte) 1);
        dirtyCellCount = cellDirty.length;
        touch();
        wake();
    }

    public void touch() {
        dirty = true;
        lightDirty = true;
        shapeVersion++;
        colorVersion++;
    }

    /** True while any voxel still carries brush cohesion that needs to drain. */
    protected boolean hasAnchoredVoxels() {
        for (short a : anchor) if (a != 0) return true;
        return false;
    }

    /** Last tickSim wall time (ns) for overload detection: gap >70 ms = server behind. */
    private long lastTickNano;
    /** First-step stagger (load herd spreading): game tick from which this field may step. */
    private long firstStepTick = -1L;
    private static long staggerTick = -1L;
    private static int staggerCount;
    /** Shared per-tick sim budget bookkeeping: reset when the game tick changes. */
    private static long budgetTick = -1L;
    private static long budgetStartNano;
    private static int deferredThisTick;
    /** Consecutive ticks this field's whole step was deferred by the shared budget. */
    private int deferredTicks;
    /** Whether the previous step of this field changed anything (settled-pile gate). */
    private boolean lastStepChanged;
    /** Whether the previous game tick overspent the forced-set budget (fairness/demotion). */
    private static boolean lastTickOverBudget;
    /** Ticks the forced budget stays engaged after an overspend, so it cannot oscillate on/off. */
    private static int overloadTicks;
    /** Whether this field last fell asleep through the settled path (periodic boundary recheck). */
    private boolean sleptSettled;
    /** Consecutive steps with no cell writes and no changes (mixed-field sleep gate). */
    private int quietSteps;
    private int stepWrites;
    private boolean stepChanged;
    /** Ring of the last 100 server tick durations (ns), for the debug overlay's worst tick. */
    private static final long[] tickDurations = new long[100];
    private static int tickDurationPos;
    private static long lastBudgetTickNano;
    /** Last completed tick's budget counters (overlay reads these). */
    private static int lastRan, lastForced, lastDeferred;

    /** Worst server tick in the last 100 ticks, in ms (0 when unknown). */
    public static float worstTickMs() {
        long worst = 0L;
        for (long d : tickDurations) if (d > worst) worst = d;
        return worst / 1_000_000.0F;
    }

    /** Average server tick in the last 100 ticks, in ms (0 when unknown). */
    public static float averageTickMs() {
        long sum = 0L;
        int n = 0;
        for (long d : tickDurations) if (d > 0L) { sum += d; n++; }
        return n == 0 ? 0.0F : sum / (float) n / 1_000_000.0F;
    }

    public static int lastTickRan() { return lastRan; }
    public static int lastTickForced() { return lastForced; }
    public static int lastTickDeferred() { return lastDeferred; }
    /** Per-game-tick budget diagnostics: reset and logged when the tick rolls over. */
    private static int diagOrder;    private static int diagRan;
    private static int diagForced;
    private static long diagForcedNs;
    private static long diagExtraNs;
    private static int diagDeferMin = Integer.MAX_VALUE;
    private static int diagDeferMax = -1;
    /** Largest repaid deferral debt this tick, capped at the 4x catch-up limit. */
    private static int diagOwedMax;
    /** Coherent scheduling: fields that waited for a connected neighbour, epoch mismatches,
     *  and the oldest deferral seen this tick (movement debt age). */
    private static int cohesionDefers, epochMismatch, diagMaxDeferAge;
    /** Tick this field last deferred / ran, for neighbour epoch coordination. */
    private long deferredAtTick = -1L, ranAtTick = -1L;
    /** Loose-material bits per face (6 faces x 4 longs), refreshed by the movement-group pass. */
    public final long[] faceLoose = new long[24];
    /** Face order for {@link #faceLoose}: -X, +X, -Y, +Y, -Z, +Z. */
    public static final int[] FDX = {-1, 1, 0, 0, 0, 0};
    public static final int[] FDY = {0, 0, -1, 1, 0, 0};
    public static final int[] FDZ = {0, 0, 0, 0, -1, 1};
    /** Of the fields that ran this tick: full (>= 3500 occupied cells) vs not. */
    private static int diagFullRan;
    private static int diagNotFullRan;
    /** Movement-only passes requested / completed this tick (budget may skip the rest). */
    private static int moveReq, moveDone;
    /** Wake calls since this field's last step (diagnostic, reset after logging). */
    public int externalWakes;
    /** Consecutive active steps, gating the full-field diagnostic log. */
    private int consecutiveSteps;
    /** Rate limit for the full-field log: at most 5 lines per 10 s. */
    private static long diagFieldWindow = -1L;
    private static int diagFieldLines;
    private static boolean[] diagSeen;

    /** True while under the 5-lines-per-10-s cap of the full-field diagnostic. */
    private static boolean takeDiagFieldLine() {
        long now = System.nanoTime();
        if (diagFieldWindow < 0L || now - diagFieldWindow >= 10_000_000_000L) {
            diagFieldWindow = now;
            diagFieldLines = 0;
        }
        if (diagFieldLines >= 5) return false;
        diagFieldLines++;
        return true;
    }

    /** Logs why a full field is still busy: contents, writes last step and wake pressure. */
    private void logFieldDiag(BlockPos pos, int occupiedCells) {
        int n = Voxels.count();
        if (diagSeen == null || diagSeen.length < n) diagSeen = new boolean[n];
        else java.util.Arrays.fill(diagSeen, false);
        int distinct = 0;
        int pressNonzero = 0, anchors = 0, gases = 0;
        float maxVel = 0.0F, tMin = Float.MAX_VALUE, tMax = -Float.MAX_VALUE;
        for (int i = 0; i < c.length; i++) {
            int id = c[i];
            if (id != 0 && id < diagSeen.length && !diagSeen[id]) { diagSeen[id] = true; distinct++; }
            if (press[i] != 0.0F) pressNonzero++;
            if (anchor[i] != 0) anchors++;
            if (id != 0 && Voxels.kind(id) == Voxels.K.GAS) gases++;
            float av = Math.abs(fallVel[i]) + Math.abs(fallFrac[i]);
            if (av > maxVel) maxVel = av;
            if (t[i] < tMin) tMin = t[i];
            if (t[i] > tMax) tMax = t[i];
        }
        org.slf4j.LoggerFactory.getLogger("powdercraft").info(
                "perf field {}: occupied={} distinct={} writes={} changed={} busy={} airBusy={} wakes={}" +
                        " press={} anchors={} gas={} maxVel={} temp=[{}, {}] quiet={} epoch={}",
                pos, occupiedCells, distinct, sim.writesThisStep, sim.changed, sim.busy, sim.airBusy,
                externalWakes, pressNonzero, anchors, gases, maxVel, tMin, tMax, quietSteps,
                sim.passEpoch);
    }

    /**
     * Counts neighbours deferred this tick that share loose material across the boundary.
     * The connectivity test is element-agnostic: each field keeps bits of loose voxels on
     * every boundary plane (refreshed by the movement-group pass), so a blob spanning two
     * fields links them while unrelated fields next door stay independent.
     */
    private int connectedDeferredNeighbours(Level level, BlockPos pos, long tickId) {
        int n = 0;
        for (int d = 0; d < 6; d++) {
            if (!(level.getBlockEntity(pos.offset(FDX[d], FDY[d], FDZ[d])) instanceof VoxelBlockEntity v)) continue;
            if (v.deferredAtTick != tickId || v.ranAtTick == tickId) continue;
            int od = d ^ 1; // opposite face
            for (int w = 0; w < 4; w++) {
                if ((faceLoose[d * 4 + w] & v.faceLoose[od * 4 + w]) != 0L) { n++; break; }
            }
        }
        return n;
    }

    /** Logs one game tick of budget diagnostics and starts a fresh window. */
    private static void logBudgetDiag(long tick) {
        if (!PowderConfig.PERF_LOG.get()) return;
        if (tick < 0L || (diagRan == 0 && deferredThisTick == 0)) return;
        org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger("powdercraft");
        String line = String.format(java.util.Locale.ROOT,
                "perf tick %d: ran=%d full=%d forced=%d forcedFirst=%.2fms extra=%.2fms deferred=%d idx=[%d..%d]",
                tick, diagRan, diagFullRan, diagForced,
                diagForcedNs / 1_000_000.0D, diagExtraNs / 1_000_000.0D,
                deferredThisTick,
                diagDeferMin == Integer.MAX_VALUE ? -1 : diagDeferMin, diagDeferMax);
        line += String.format(java.util.Locale.ROOT, " sleeping=%d wakeUps=%d notify=%d move=%d/%d dynFields=%d stagger=%d bPause=%d",
                sleepingFieldCount, neighbourWakeUps, neighbourNotifications, moveDone, moveReq,
                dynFieldsCreated, staggerWaitTicks, boundaryPauses);
        long lastTickNs = tickDurations[(tickDurationPos + 99) % 100];
        line += String.format(java.util.Locale.ROOT, " coherence: linkedDefers=%d epochMismatch=%d maxDeferAge=%d owed=%d mspt=%.2f",
                cohesionDefers, epochMismatch, diagMaxDeferAge, diagOwedMax, lastTickNs / 1_000_000.0D);
        cohesionDefers = 0;
        epochMismatch = 0;
        diagMaxDeferAge = 0;
        diagOwedMax = 0;
        moveReq = 0;
        moveDone = 0;
        neighbourWakeUps = 0;
        neighbourNotifications = 0;
        // Visible during a profiling session (perfLog on); quiet otherwise.
        if (PowderConfig.PERF_LOG.get()) logger.info(line);
        else logger.debug(line);
        // Snapshot for the debug overlay before the counters are cleared.
        lastRan = diagRan;
        lastForced = diagForced;
        lastDeferred = deferredThisTick;
        // Hysteresis: one cheap tick must not disarm the forced budget and let the next tick
        // spike again (the logs showed a 7 ms / 90 ms oscillation). Stay armed for 20 ticks.
        if (diagForcedNs > Math.max(0, PowderConfig.SIM_FORCED_BUDGET_MS.get()) * 1_000_000L) {
            overloadTicks = 20;
        } else if (overloadTicks > 0) {
            overloadTicks--;
        }
        lastTickOverBudget = overloadTicks > 0;
        diagOrder = 0;
        diagRan = 0;
        diagFullRan = 0;
        diagNotFullRan = 0;
        diagForced = 0;
        diagForcedNs = 0L;
        diagExtraNs = 0L;
        diagDeferMin = Integer.MAX_VALUE;
        diagDeferMax = -1;
    }

    protected void afterStep(Level level, BlockPos pos, BlockState state) {}

    protected void afterAged(Level level, BlockPos pos, BlockState state) {}

    protected void tickSim(Level level, BlockPos pos, BlockState state) {
        com.powdercraft.PerfProbe.begin();
        try {
            tickSimBody(level, pos, state);
        } finally {
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.TICKSIM);
        }
    }

    /** The actual field tick, measured as TICKSIM by {@link #tickSim}. */
    private void tickSimBody(Level level, BlockPos pos, BlockState state) {
        // Paused: nothing moves/reacts/ages, but still flush visual syncs so newly placed voxels
        // appear immediately instead of waiting for an unpause/step.
        if (com.powdercraft.SimPause.isPaused()) {
            if (dirty) {
                dirty = false;
                if (lightDirty) refreshLight(level, pos);
                setChanged();
                com.powdercraft.PerfProbe.countSync();
                level.sendBlockUpdated(pos, state, state, 3);
            }
            return;
        }
        age++;
        // Overload detection: gap since this field's last tick. Sliding voxel TPS up multiplies
        // passes x fields x sub-tick flushes; under overload those packets queue unboundedly in
        // the integrated Netty channel (OOM crash 2026-12-15). Back off syncs + cap pass time.
        long tickNow = System.nanoTime();
        boolean overloaded = lastTickNano != 0L && tickNow - lastTickNano > 70_000_000L;
        lastTickNano = tickNow;
        // Asleep fast path: sleeping fields cost almost nothing per tick (no tuning snapshot,
        // no aging scan, no sync check). Wake events (paint/swap/undo/mine/portal) set active
        // directly; the anchored-globe check remains the only polling wake. Aging pauses while
        // asleep (finite-life particles resume on wake; settled fields have aged out already).
        if (!active) {
            // Anchored globes are the only polling wake: settled fields are woken by neighbours
            // and edits, so re-checking every 40 ticks just churned sleeping fields awake.
            if (age % 40 == 0 && hasAnchoredVoxels()) wake();
            return;
        }
        Tuning tune = tuning();
        // Set when this field falls asleep in this tick: the sync gate below then flushes any
        // pending changes immediately instead of waiting for the (possibly overload-skipped)
        // shared clock, so a sleeping field can never keep its last changes from the client.
        boolean sleptThisTick = false;
        // One block tick per configured delay. The old halving ("faster overall sim speed") made
        // odd delays run at a different TPS than the slider showed.
        int stepEvery = Math.max(1, particleDelay());
        // Global clock: every field steps on the same game tick. Per-field age phases made
        // neighbouring blocks simulate up to a tick apart, which shears a falling stream exactly
        // at every 16-voxel block border.
        // Load-herd stagger: fields first stepping in the same game tick take sequential slots
        // (0..19 ticks out) so a world load doesn't spike every field on one tick. Single placed
        // fields get slot 0 (immediate). Assigned once per BE instance.
        if (firstStepTick < 0L) {
            long gt0 = level.getGameTime();
            if (gt0 != staggerTick) {
                staggerTick = gt0;
                staggerCount = 0;
            }
            // Load-herd stagger applies only to fields loaded from disk: fields created during
            // gameplay (movement crossing a boundary, brush placement) must be eligible at once.
            firstStepTick = runtimeCreated ? gt0 : gt0 + (staggerCount++ % 40);
            staggerWaitTicks += (int) (firstStepTick - gt0);
        }
        if (active && level.getGameTime() >= firstStepTick && level.getGameTime() % stepEvery == 0) {
            // Shared per-tick budget: N busy fields must not spend N x 6 ms of a 50 ms tick.
            // The tracker is keyed by the game tick, so every field sees the same window.
            long tickId = level.getGameTime();
            if (tickId != budgetTick) {
                logBudgetDiag(budgetTick);
                long now = System.nanoTime();
                if (lastBudgetTickNano != 0L) {
                    tickDurations[tickDurationPos++ % 100] = now - lastBudgetTickNano;
                }
                lastBudgetTickNano = now;
                budgetTick = tickId;
                budgetStartNano = now;
                deferredThisTick = 0;
                com.powdercraft.PerfProbe.countTick();
            }
            long budgetNs = Math.max(1L, PowderConfig.SIM_TICK_BUDGET_MS.get()) * 1_000_000L;
            int maxDefer = Math.max(0, PowderConfig.SIM_MAX_DEFER_TICKS.get());
            // Whole-step deferral is the last resort (it can shear border-crossing streams):
            // only when the budget is already spent and this field has not hit the cap.
            boolean budgetSpent = System.nanoTime() - budgetStartNano >= budgetNs;
            boolean hitDeferCap = deferredTicks >= maxDefer;
            // Fairness: a field that has waited far past the cap always runs.
            boolean starved = deferredTicks >= maxDefer + 6;
            // Under sustained overload, cap-forced fields share a wall budget too: once it is
            // spent the rest keep deferring so the tick can recover and the queue drains.
            long forcedBudgetNs = Math.max(0, PowderConfig.SIM_FORCED_BUDGET_MS.get()) * 1_000_000L;
            boolean forcedBudgetSpent = lastTickOverBudget && diagForcedNs >= forcedBudgetNs;
            boolean deferStep = budgetSpent
                    && (!hitDeferCap || (forcedBudgetSpent && !starved));
            boolean forcedStep = budgetSpent && hitDeferCap && !deferStep;
            int orderIndex = diagOrder++;
            // Coherent deferral: while the shared budget is spent and this field is not yet at
            // its defer cap, a connected neighbour that already deferred this tick makes us
            // wait too - a blob spanning fields advances as one epoch instead of half of it.
            if (!deferStep && !hitDeferCap && !starved && budgetSpent
                    && connectedDeferredNeighbours(level, pos, tickId) > 0) {
                deferStep = true;
                cohesionDefers++;
            }
            if (deferStep) {
                deferredTicks++; // retained debt: drives forced runs on later ticks
                deferredThisTick++;
                deferredAtTick = tickId;
                if (deferredTicks > diagMaxDeferAge) diagMaxDeferAge = deferredTicks;
                if (orderIndex < diagDeferMin) diagDeferMin = orderIndex;
                if (orderIndex > diagDeferMax) diagDeferMax = orderIndex;
            } else {
                ranAtTick = tickId;
                // Repay the gravity distance lost while deferred: up to four catch-up
                // sub-passes on this step. Logged owed steps are capped at the same 4.
                if (deferredTicks > diagOwedMax) diagOwedMax = Math.min(4, deferredTicks);
                sim.fallScale = Math.min(4, deferredTicks + 1);
                deferredTicks = 0;
                diagRan++;
                if (forcedStep) diagForced++;
                // Epoch mismatch: this field advanced while a connected neighbour waited.
                epochMismatch += connectedDeferredNeighbours(level, pos, tickId);
            }
            com.powdercraft.PerfProbe.countField(deferStep);
            stepWrites = 0;
            stepChanged = false;
            // Settled full-pile fast path: a completely packed single-element field at ambient
            // temperature that changed nothing last step cannot move or react. Skip every pass
            // and let the idle counter put it to sleep; paint/heat/wake disturbs it again.
            // Mixed fields need sustained inactivity (no writes for N steps) AND an inert
            // content test before they may settle.
            boolean settled = !deferStep && !lastStepChanged && (sim.settledFullField()
                    || (quietSteps >= PowderConfig.SIM_MIXED_SLEEP_STEPS.get() && sim.settledMixedField()));
            int colorBefore = colorVersion;
            boolean anyChanged = false;
            boolean anyBusy = false;
            // Chemistry runs once per block step. TPS only adds movement-only passes, so raising
            // it makes the motion finer instead of multiplying reactions, heat, spreading and
            // anchor decay - the extra chemistry was what made higher TPS look worse.
            int fullPasses = Math.max(1, tune.chemistryPasses) * Math.max(1, tune.simPasses);
            // MOTION_PASSES is the number of ADDITIONAL movement-only passes after the full
            // pass(es) - it no longer multiplies the full pass count.
            int totalPasses = fullPasses + Math.max(0, tune.motionPasses);
            // syncsPerTick is documented per GAME tick; a block step spans stepEvery ticks,
            // so scale the per-step budget by the delay before splitting the passes.
            int syncsPerStep = Math.max(1, tune.syncsPerTick * Math.max(1, stepEvery));
            int flushEvery = Math.max(1, totalPasses / syncsPerStep);
            // Extra passes are limited by min(6 ms of this field, what the shared budget has
            // left): many busy fields degrade to fewer passes instead of melting the tick.
            long stepStart = System.nanoTime();
            for (int pass = 0; pass < totalPasses && !deferStep && !settled; pass++) {
                if (pass >= fullPasses) moveReq++;
                long remaining = budgetNs - (System.nanoTime() - budgetStartNano);
                if (pass > 0 && (System.nanoTime() - stepStart > 3_000_000L || remaining <= 0L)) break;
                // Shared across every field: a voxel crossing a block border stays "moved" for
                // the neighbour's pass instead of being reset by its own Arrays.fill.
                sim.setMoveStamp((byte) ((level.getGameTime() * 73 + pass * 151 + 1) & 0xFF));
                sim.setMoveEpoch(level.getGameTime() * 64L + pass);
                com.powdercraft.PerfProbe.begin();
                long passStart = System.nanoTime();
                // Overload-only demotion: while the forced set overspends, quiet fields run
                // motion-only passes; full chemistry resumes as soon as the queue drains.
                boolean demote = lastTickOverBudget && pass < fullPasses && !lastStepChanged;
                if (pass < fullPasses && !demote) sim.step(level.getRandom());
                else sim.stepMotion(level.getRandom());
                long passNs = System.nanoTime() - passStart;
                if (pass == 0) {
                    if (forcedStep) diagForcedNs += passNs;
                } else {
                    diagExtraNs += passNs;
                }
                com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.SIM);
                if (pass >= fullPasses) moveDone++;
                stepWrites += sim.writesThisStep;
                stepChanged |= sim.changed;
                anyChanged |= sim.changed;
                anyBusy |= sim.busy;
                // Sub-tick sync: flush mid-tick so the client can draw intermediate states between
                // frames. The last pass is left to the normal end-of-tick sync below.
                if (!overloaded && syncEvery() == 1 && sim.changed
                        && pass + 1 < totalPasses && (pass + 1) % flushEvery == 0) {
                    if (lightDirty) refreshLight(level, pos);
                    setChanged();
                    com.powdercraft.PerfProbe.countSync();
                    level.sendBlockUpdated(pos, state, state, 3);
                }
            }
            sim.fallScale = 1;
            // ---- Diagnostic (step 3): a full water field that never sleeps ----
            if (!deferStep) {
                int occupiedCells = sim.nonAir;
                if (occupiedCells >= 3500) consecutiveSteps++;
                else consecutiveSteps = 0;
                if (occupiedCells >= 3500) diagFullRan++;
                else diagNotFullRan++;
                if (occupiedCells >= 3500 && consecutiveSteps >= 60 && takeDiagFieldLine()) {
                    logFieldDiag(pos, occupiedCells);
                }
            }
            externalWakes = 0;
            if (anyChanged) {
                dirty = true;
                shapeVersion++;
            }
            if (colorVersion != colorBefore) dirty = true;
            // A deferred field executed no passes: it must not count as a quiet step, must not
            // advance the idle/sleep counter, and must not overwrite the last genuine step's
            // activity. Otherwise a moving blob's field can fall asleep while waiting for budget
            // and stop advancing entirely (the queue would also lose it).
            if (!deferStep) {
                // Mixed-field sleep gate: count steps that produced nothing at all.
                if (stepWrites == 0 && !stepChanged) quietSteps++;
                else quietSteps = 0;
                // Only real changes count: including busy here made a busy field never settle,
                // because busy itself kept the settled gate from engaging.
                lastStepChanged = anyChanged;
                if (anyBusy) idle = 0;
                else if (++idle > 20) {
                    active = false;
                    sleptSettled = settled;
                    sleepingFieldCount++;
                    sleptThisTick = true;
                    if (deferredTicks > 0) sleptAfterDefer++;
                    if (dirty) sleptDirty++;
                }
            }
            afterStep(level, pos, state);
        }
        // Ages once every 20 ticks (one unit of life = 1 second). Slower than before, so every
        // element lasts about twice as long as it used to.
        if (agesParticles() && tune.lifetime && age % 30 == 0) {
            ageParticles(level, pos, state);
        }
        // Sync on the shared game clock, not each block's own age: a voxel crossing a block border
        // used to be flushed from one block several ticks before the other, so it looked like it
        // teleported. With a common clock both sides update in the same tick.
        if (dirty && (sleptThisTick || (level.getGameTime() % syncEvery() == 0
                && !(overloaded && (level.getGameTime() & 1L) == 1L)))) {
            com.powdercraft.PerfProbe.begin();
            dirty = false;
            if (lightDirty) refreshLight(level, pos);
            setChanged();
            com.powdercraft.PerfProbe.countSync();
            level.sendBlockUpdated(pos, state, state, 3);
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.SYNC);
        }
    }

    /**
     * Slowly decrement finite lifetimes even while the cell is asleep. Runs once per second, so a
     * 60-second powder costs 4096 byte decrements per second - cheap enough for many dust blocks,
     * and it guarantees that settled piles actually disappear instead of sleeping forever.
     */
    private void ageParticles(Level level, BlockPos pos, BlockState state) {
        int expired = 0;
        Tuning tune = tuning();
        // Distance-dissipation knobs: one snapshot per aging pass, not per cell.
        int gasDecayStart = PowderConfig.GAS_DECAY_START.get();
        int gasDecayDivisor = Math.max(1, PowderConfig.GAS_DECAY_DIVISOR.get());
        int gasDecayMax = PowderConfig.GAS_DECAY_MAX.get();
        int gasMaxRange = PowderConfig.GAS_MAX_RANGE.get();
        for (int i = 0; i < life.length; i++) {
            int l = life[i] & 0xFF;
            if (l <= 0) continue;
            if (tune.contactBoostTicks > 0
                    && level.getRandom().nextFloat() < tune.contactChance
                    && touchesOtherElement(i)) {
                int boost = Math.max(1, tune.contactBoostTicks / 10);
                l = Math.min(255, l + boost);
            }
            int dec = 1;
            // Distance decay: reaction gases/energy that have travelled far from their source
            // (src accumulates on every empty-cell move) die progressively sooner, so plumes do
            // not hang around the world. Steam dissipates at roughly half its former travel:
            // decay starts at 16 cells (hot) / 32 (condensing, gentle instead of exempt - the
            // old full exemption let cooled steam drift indefinitely); creatures are exempt.
            int cid = c[i];
            if (cid != 0 && (Voxels.kind(cid) == Voxels.K.GAS || Voxels.isEnergy(cid))
                    && cid != Voxels.BIRD && cid != Voxels.FISH
                    && !Voxels.isWormSegment(cid) && !Voxels.isAntSegment(cid)) {
                int dist = src[i] & 0xFF;
                if (gasMaxRange > 0 && dist > gasMaxRange) {
                    // Hard travel range: the plume simply stops existing past it.
                    l = 0;
                } else if (gasDecayMax > 0) {
                    if (cid == Voxels.STEAM) {
                        // Steam keeps its own profile: hot steam dissipates sooner than
                        // condensing steam, both driven by the shared decay knobs.
                        if (t[i] <= 100.0F) {
                            if (dist > gasDecayStart + 8) {
                                dec += Math.min(Math.min(3, gasDecayMax), dist / (gasDecayDivisor * 4));
                            }
                        } else if (dist > Math.max(0, gasDecayStart - 8)) {
                            dec += Math.min(Math.min(10, gasDecayMax), dist / gasDecayDivisor);
                        }
                    } else if (dist > gasDecayStart) {
                        // Smooth distance dissolution: decay ramps continuously with travel.
                        dec += Math.min(gasDecayMax, dist / gasDecayDivisor);
                    }
                }
            }
            l -= dec;
            if (l < 0) l = 0;
            life[i] = (byte) l;
            if (l == 0 && c[i] != 0) {
                setCell(i, 0);
                t[i] = 22.0F;
                exposure[i] = 0;
                press[i] = 0.0F;
                src[i] = 0;
                rainbow[i] = 0;
                tint[i] = 0;
                expired++;
            }
        }
        if (expired > 0) {
            dirty = true;
            lightDirty = true;
            shapeVersion++;
            wake();
            afterAged(level, pos, state);
        }
    }
    /** True when a finite voxel is packed against a different element; mixed piles last longer. */
    private boolean touchesOtherElement(int i) {
        int n = simN();
        int x = i % n, y = (i / n) % n, z = i / (n * n);
        int id = c[i];
        for (int d = 0; d < 6; d++) {
            int nx = x + VoxelSim.DX[d], ny = y + VoxelSim.DY[d], nz = z + VoxelSim.DZ[d];
            if (nx < 0 || nx >= n || ny < 0 || ny >= n || nz < 0 || nz >= n) continue;
            int other = c[idx(nx, ny, nz)];
            if (other != 0 && other != id) return true;
        }
        return false;
    }

    public int remainingVoxels() {
        int n = 0;
        for (short b : c) if (b != 0) n++;
        return n;
    }

    protected void wakeNeighbours(Level level, BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (level.getBlockEntity(pos.relative(d)) instanceof VoxelBlockEntity vb && !vb.sealed()) {
                vb.wake();
            }
        }
    }

    /**
     * Packs element ids for NBT and sync. Fields whose ids all fit in a byte keep the old
     * one-byte-per-cell size (4 KB per 4096 field); only a field that actually holds an id above
     * 255 pays for two bytes. The length of the array tells the reader which form it is.
     */
    static byte[] packIds(short[] ids) {
        int max = 0;
        for (short id : ids) if (id > max) max = id;
        if (max <= 255) {
            byte[] narrow = new byte[ids.length];
            for (int i = 0; i < ids.length; i++) narrow[i] = (byte) ids[i];
            return narrow;
        }
        byte[] out = new byte[ids.length * 2];
        for (int i = 0; i < ids.length; i++) {
            int v = ids[i] & 0xFFFF;
            out[i * 2] = (byte) v;
            out[i * 2 + 1] = (byte) (v >>> 8);
        }
        return out;
    }

    static void unpackIds(byte[] in, short[] out, int n) {
        if (in.length == n) {
            for (int i = 0; i < n; i++) out[i] = (short) (in[i] & 0xFF);
            return;
        }
        for (int i = 0; i < n; i++) {
            out[i] = (short) ((in[i * 2] & 0xFF) | ((in[i * 2 + 1] & 0xFF) << 8));
        }
    }


    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putByteArray("cells16", packIds(c));
        // Temperatures are stored quantised (1 byte per voxel, 8 Ãƒâ€šÃ‚Â°C steps) instead of 4 bytes each.
        // That is 16 KB less NBT per dust block, which is what was making chunks exceed the region
        // file limit and inflate saves.
        byte[] tq = new byte[sim.ssize];
        for (int i = 0; i < tq.length; i++) {
            tq[i] = (byte) Math.max(0, Math.min(255, Math.round((t[i] + 50.0F) / 16.0F)));
        }
        tag.putByteArray("tq2", tq);

        // Pressure is quantised to 1 unit; that is enough for the reaction thresholds and saves
        // 12 KB per block compared with storing a float for every voxel.
        byte[] pq = new byte[sim.ssize];
        for (int i = 0; i < pq.length; i++) {
            pq[i] = (byte) Math.max(-100, Math.min(100, Math.round(press[i])));
        }
        tag.putByteArray("press", pq);
        // Fall velocity, saved only (never synced): 1 byte at 1/16 cell/pass steps, clamped 0..255.
        byte[] fv = new byte[sim.ssize];
        for (int i = 0; i < fv.length; i++) {
            fv[i] = (byte) Math.max(0, Math.min(255, Math.round(fallVel[i] * 16.0F)));
        }
        tag.putByteArray("fvel", fv);
        byte[] ff = new byte[sim.ssize];
        for (int i = 0; i < ff.length; i++) {
            ff[i] = (byte) Math.max(0, Math.min(255, Math.round(fallFrac[i] * 255.0F)));
        }
        tag.putByteArray("ffrac", ff);
        tag.putByteArray("src", src.clone()); // clone: packet/save encode may read after sim mutates live arrays
        tag.putByteArray("rainbow", rainbow.clone());
        tag.putIntArray("tint", tint.clone());
        tag.putByteArray("anchor16", packIds(anchor));
        tag.putByteArray("life", life);
        tag.putByteArray("exposure", exposure);
        tag.putByteArray("wet", wet);
        tag.putByteArray("charge", charge);
        tag.putInt("shapeVersion", shapeVersion);
        tag.putInt("colorVersion", colorVersion);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        boolean delta = tag.getByte("delta") == 1;
        if (!delta) {
            clientReceivedFull = true;
            resyncRequested = false;
        } else if (!clientReceivedFull && !resyncRequested && getLevel() != null && getLevel().isClientSide()) {
            // Fresh client instance (join / dimension change / chunk reload) whose first packet
            // is a delta: ask the server for a full keyframe instead of rendering a partial field.
            resyncRequested = true;
            try {
                com.powdercraft.client.ResyncPacket.send(getBlockPos());
            } catch (Throwable ignored) {
                resyncRequested = false; // not connected (e.g. menu preview): retry next delta
            }
        }
        boolean hasCells = false;
        byte[] wide = tag.getByteArray("cells16");
        if (wide.length == sim.ssize * 2 || wide.length == sim.ssize) {
            unpackIds(wide, c, sim.ssize);
            lastSyncTime = getLevel() == null ? 0L : getLevel().getGameTime();
            long nowNano = System.nanoTime();
            if (lastSyncNano != 0L) {
                float dMs = (nowNano - lastSyncNano) / 1_000_000.0F;
                // Intra-burst syncs arrive <5 ms apart; only inter-step gaps update the period.
                if (dMs >= 5.0F && dMs <= 2000.0F) {
                    syncPeriodMs = syncPeriodMs <= 0.0F ? dMs : syncPeriodMs * 0.7F + dMs * 0.3F;
                }
            }
            lastSyncNano = nowNano;
            hasCells = true;
        } else if (delta) {
            // Delta sync: apply only the changed cells; everything else keeps its current state.
            int[] dc = tag.getIntArray("dCells");
            byte[] di = tag.getByteArray("dIds");
            boolean wideIds = tag.getByte("dWide") == 1;
            if (dc.length == (wideIds ? di.length / 2 : di.length)) {
                for (int k = 0; k < dc.length; k++) {
                    int i = dc[k];
                    if (i < 0 || i >= sim.ssize) continue;
                    c[i] = wideIds
                            ? (short) ((di[k * 2] & 0xFF) | ((di[k * 2 + 1] & 0xFF) << 8))
                            : (short) (di[k] & 0xFF);
                }
                // A big single sync is a bulk edit (wand/brush/undo), not ordinary simulation
                // churn: mark it so the renderer can rebuild this field ahead of background ones.
                if (dc.length >= 128 && getLevel() != null) {
                    bulkEditTick = getLevel().getGameTime();
                }
            } else if (!resyncRequested && getLevel() != null && getLevel().isClientSide()) {
                // Malformed/truncated delta: previously dropped silently, leaving the
                // client diverged until the next keyframe (up to 1000 syncs). Resync once
                // (flag resets when a full keyframe lands, bounding re-requests).
                resyncRequested = true;
                try {
                    com.powdercraft.client.ResyncPacket.send(getBlockPos());
                } catch (Throwable ignored) {
                    resyncRequested = false;
                }
            }
            lastSyncTime = getLevel() == null ? 0L : getLevel().getGameTime();
            long nowNano = System.nanoTime();
            if (lastSyncNano != 0L) {
                float dMs = (nowNano - lastSyncNano) / 1_000_000.0F;
                if (dMs >= 5.0F && dMs <= 2000.0F) {
                    syncPeriodMs = syncPeriodMs <= 0.0F ? dMs : syncPeriodMs * 0.7F + dMs * 0.3F;
                }
            }
            lastSyncNano = nowNano;
        } else {
            // Older saves stored one byte per voxel under "cells".
            byte[] data = tag.getByteArray("cells");
            if (data.length == sim.ssize) {
                for (int i = 0; i < sim.ssize; i++) c[i] = (short) (data[i] & 0xFF);
                hasCells = true;
            }
        }
        if (hasCells || delta) {
            int[] bits = tag.getIntArray("temps");
            byte[] tq2 = tag.getByteArray("tq2");
            byte[] tq = tag.getByteArray("tq");
            boolean hasTemps = bits.length == sim.ssize || tq2.length == sim.ssize || tq.length == sim.ssize;
            if (hasTemps) {
                for (int i = 0; i < sim.ssize; i++) {
                    if (bits.length == sim.ssize) t[i] = Float.intBitsToFloat(bits[i]);
                    // tq2 covers -50..4030 C at 16 C; the legacy tq only reached 1990 C and clamped lava.
                    else if (tq2.length == sim.ssize) t[i] = (tq2[i] & 0xFF) * 16.0F - 50.0F;
                    else if (tq.length == sim.ssize) t[i] = (tq[i] & 0xFF) * 8.0F - 50.0F;
                }
            } else if (hasCells) {
                for (int i = 0; i < sim.ssize; i++) t[i] = Voxels.baseTemp(c[i]);
            }
            byte[] lf = tag.getByteArray("life");
            if (lf.length == sim.ssize) {
                System.arraycopy(lf, 0, life, 0, sim.ssize);
            } else if (hasCells) {
                for (int i = 0; i < c.length; i++) {
                    if (c[i] != 0) life[i] = (byte) Voxels.lifeUnits(c[i]);
                }
            }
            byte[] ex = tag.getByteArray("exposure");
            if (ex.length == sim.ssize) System.arraycopy(ex, 0, exposure, 0, sim.ssize);
            byte[] pq = tag.getByteArray("press");
            if (pq.length == sim.ssize) {
                for (int i = 0; i < press.length; i++) press[i] = pq[i];
            }
            byte[] fv = tag.getByteArray("fvel");
            if (fv.length == sim.ssize) {
                for (int i = 0; i < sim.ssize; i++) fallVel[i] = (fv[i] & 0xFF) / 16.0F;
            } else if (!delta) {
                java.util.Arrays.fill(fallVel, 0.0F);
            }
            byte[] ff = tag.getByteArray("ffrac");
            if (ff.length == sim.ssize) {
                for (int i = 0; i < sim.ssize; i++) fallFrac[i] = (ff[i] & 0xFF) / 255.0F;
            } else if (!delta) {
                java.util.Arrays.fill(fallFrac, 0.0F);
            }
            byte[] sr = tag.getByteArray("src");
            if (sr.length == sim.ssize) System.arraycopy(sr, 0, src, 0, sim.ssize);
            byte[] rb = tag.getByteArray("rainbow");
            if (rb.length == sim.ssize) {
                System.arraycopy(rb, 0, rainbow, 0, sim.ssize);
            } else if (hasCells) {
                // Older saves predate the activation flag: rebuild it from each particle's current state.
                for (int i = 0; i < sim.ssize; i++) {
                    rainbow[i] = VoxelSim.rainbowState(c[i], t[i], press[i], false);
                }
            }
            int[] ti = tag.getIntArray("tint");
            if (ti.length == sim.ssize) System.arraycopy(ti, 0, tint, 0, sim.ssize);
            // Full sync absent tint = no tint (clear). Delta absent = unchanged; delta carries an
            // explicit empty array when the server tint was cleared.
            else if (!delta || tag.contains("tint")) java.util.Arrays.fill(tint, 0);
            byte[] an16 = tag.getByteArray("anchor16");
            if (an16.length == sim.ssize * 2 || an16.length == sim.ssize) {
                unpackIds(an16, anchor, sim.ssize);
            } else {
                byte[] an = tag.getByteArray("anchor");
                if (an.length == sim.ssize) {
                    for (int i = 0; i < sim.ssize; i++) anchor[i] = (short) (an[i] & 0xFF);
                }
            }
            byte[] wt = tag.getByteArray("wet");
            if (wt.length == sim.ssize) System.arraycopy(wt, 0, wet, 0, sim.ssize);
            byte[] ch = tag.getByteArray("charge");
            if (ch.length == sim.ssize) System.arraycopy(ch, 0, charge, 0, sim.ssize);
            byte[] qx = tag.getByteArray("vx");
            byte[] qy = tag.getByteArray("vy");
            byte[] qz = tag.getByteArray("vz");
            if (qx.length == sim.ssize && qy.length == sim.ssize && qz.length == sim.ssize) {
                for (int i = 0; i < sim.ssize; i++) {
                    vx[i] = qx[i];
                    vy[i] = qy[i];
                    vz[i] = qz[i];
                }
            }
            // Sparse displacement vectors (fast movers only) sent with the sync tag. Clearing first
            // keeps stale streaks from lingering after a voxel slows down.
            int[] vAt = tag.getIntArray("vAt");
            byte[] vVec = tag.getByteArray("vVec");
            // Movement hint for the renderer: only a displaced liquid counts, so a settled pool
            // beside moving sand keeps its settled look. A quiet snapshot clears the hint.
            renderMoving = false;
            for (int k = 0; k < vAt.length; k++) {
                int vi = vAt[k];
                if (vi >= 0 && vi < sim.ssize && Voxels.kind(c[vi]) == Voxels.K.LIQUID) {
                    renderMoving = true;
                    break;
                }
            }
            motionVersion++; // offsets / sub-cell remainders were re-applied from this snapshot
            java.util.Arrays.fill(vx, 0.0F);
            java.util.Arrays.fill(vy, 0.0F);
            java.util.Arrays.fill(vz, 0.0F);
            boolean hasFracArr = fracY.length == sim.ssize;
            if (hasFracArr) java.util.Arrays.fill(fracY, 0.0F);
            // vVec stride 4 (vx,vy,vz,fracY) current; stride 3 = pre-subcell packets.
            int stride = vAt.length > 0 && vAt.length * 4 == vVec.length ? 4
                    : vAt.length * 3 == vVec.length ? 3 : 0;
            if (stride > 0) {
                boolean snapOffsets = offX.length == sim.ssize && getLevel() != null && getLevel().isClientSide();
                for (int k = 0; k < vAt.length; k++) {
                    int i = vAt[k];
                    if (i < 0 || i >= sim.ssize) continue;
                    vx[i] = vVec[k * stride];
                    vy[i] = vVec[k * stride + 1];
                    vz[i] = vVec[k * stride + 2];
                    float newFrac = stride == 4 ? (vVec[k * 4 + 3] & 0xFF) / 255.0F : 0.0F;
                    if (hasFracArr) fracY[i] = newFrac;
                    if (snapOffsets) {
                        // Exact-cell rendering (A/B-confirmed): draw at the snapshot cell and let
                        // only fracY carry sub-cell smoothness. Multi-cell glides read as bounce.
                        offX[i] = 0.0F; offY[i] = 0.0F; offZ[i] = 0.0F;
                        rateX[i] = 0.0F; rateY[i] = 0.0F; rateZ[i] = 0.0F;
                    }
                }
            }
            shapeVersion = tag.getInt("shapeVersion");
            colorVersion = tag.getInt("colorVersion");
        }
        // Lifecycle instrumentation: sync -> client receipt (same clock in singleplayer only).
        long syncNs = tag.getLong("syncNs");
        if (syncNs != 0L) {
            long nowNano = System.nanoTime();
            clientSyncNano = nowNano;
            syncToClientNs += nowNano - syncNs;
            syncToClientN++;
        }
        rebuildOccupancy();
        active = true;
        lightDirty = true;
    }

    @Override
    public CompoundTag getUpdateTag() {
        com.powdercraft.PerfProbe.begin();
        try {
            return buildUpdateTag();
        } finally {
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.ENCODE);
        }
    }

    /** Builds the sync payload; measured as ENCODE by {@link #getUpdateTag}. */
    private CompoundTag buildUpdateTag() {
        CompoundTag tag = new CompoundTag();
        // Delta sync: after the first full keyframe, send only changed cells plus version-gated
        // arrays. Full keyframe again when >50% of cells changed (delta stops paying) or first sync.
        boolean tintNonzero = false;
        for (int v : tint) if (v != 0) { tintNonzero = true; break; }
        // Delta sync ENABLED (fresh-client safety via ResyncPacket + 200-sync keyframes).
        boolean delta = sentFull && dirtyCellCount <= sim.ssize / 2 && syncsSinceFull < 1000;
        if (!delta) {
        tag.putByteArray("cells16", packIds(c));
        byte[] tq = new byte[sim.ssize];
        for (int i = 0; i < tq.length; i++) {
            tq[i] = (byte) Math.max(0, Math.min(255, Math.round((t[i] + 50.0F) / 16.0F)));
        }
        tag.putByteArray("tq2", tq);
        byte[] pq = new byte[sim.ssize];
        for (int i = 0; i < pq.length; i++) {
            pq[i] = (byte) Math.max(-100, Math.min(100, Math.round(press[i])));
        }
        tag.putByteArray("press", pq);
        if (sim.ssize <= 4096) {
            tag.putByteArray("src", src.clone()); // clone: packet/save encode may read after sim mutates live arrays
            tag.putByteArray("rainbow", rainbow.clone());
            // Most fields carry no inherited tint; sending 16 KB of zeros on every sync is pure
            // garbage. A missing key now means "no tint" and the client clears its copy.
            for (int v : tint) {
                if (v != 0) { tag.putIntArray("tint", tint.clone()); break; }
            }
            // Sparse displacement vectors for the motion-streak renderer: only fast movers cost
            // bytes, so a busy field stays far below three full arrays per sync.
            int fast = 0;
            for (int i = 0; i < sim.ssize; i++) {
                // Every recorded move carries its displacement: the client blends all of them
                // between snapshots (Source-style view delay), not just the multi-cell ones.
                if (dispFlag[i] != 0) fast++;
            }
            int[] vAt = new int[fast];
            byte[] vVec = new byte[fast * 4];
            int w = 0;
            for (int i = 0; i < sim.ssize; i++) {
                if (dispFlag[i] == 0) continue;
                vAt[w] = i;
                vVec[w * 4] = (byte) Math.max(-127, Math.min(127, Math.round(vx[i])));
                vVec[w * 4 + 1] = (byte) Math.max(-127, Math.min(127, Math.round(vy[i])));
                vVec[w * 4 + 2] = (byte) Math.max(-127, Math.min(127, Math.round(vz[i])));
                vVec[w * 4 + 3] = (byte) Math.max(0, Math.min(255, Math.round(fallFrac[i] * 255.0F)));
                w++;
            }
            if (fast > 0) {
                tag.putIntArray("vAt", vAt);
                tag.putByteArray("vVec", vVec);
            }
        }
        // Large BEs (gravity wells) omit src/rainbow/tint/vx/vy/vz from sync to avoid oversized packets/OOM.
        } else {
            tag.putByte("delta", (byte) 1);
            int[] dc = new int[dirtyCellCount];
            boolean wideIds = false;
            int w = 0;
            for (int i = 0; i < sim.ssize; i++) {
                if (cellDirty[i] != 0) {
                    dc[w++] = i;
                    if (c[i] > 255) wideIds = true;
                }
            }
            byte[] di = wideIds ? new byte[w * 2] : new byte[w];
            for (int k = 0; k < w; k++) {
                int v = c[dc[k]] & 0xFFFF;
                if (wideIds) {
                    di[k * 2] = (byte) v;
                    di[k * 2 + 1] = (byte) (v >>> 8);
                } else {
                    di[k] = (byte) v;
                }
            }
            tag.putIntArray("dCells", w == dc.length ? dc : java.util.Arrays.copyOf(dc, w));
            tag.putByteArray("dIds", di);
            if (wideIds) tag.putByte("dWide", (byte) 1);
            if (colorVersion != lastSentColorVersion) {
                byte[] tq = new byte[sim.ssize];
                for (int i = 0; i < tq.length; i++) {
                    tq[i] = (byte) Math.max(0, Math.min(255, Math.round((t[i] + 50.0F) / 16.0F)));
                }
                tag.putByteArray("tq2", tq);
                byte[] pq = new byte[sim.ssize];
                for (int i = 0; i < pq.length; i++) {
                    pq[i] = (byte) Math.max(-100, Math.min(100, Math.round(press[i])));
                }
                tag.putByteArray("press", pq);
                if (sim.ssize <= 4096) tag.putByteArray("rainbow", rainbow.clone());
            }
            if (sim.ssize <= 4096 && srcVersion != lastSentSrcVersion) {
                tag.putByteArray("src", src.clone()); // clone: packet/save encode may read after sim mutates live arrays
            }
            if (sim.ssize <= 4096) {
                if (tintNonzero) {
                    tag.putIntArray("tint", tint.clone());
                } else if (lastSentTintNonzero) {
                    tag.putIntArray("tint", new int[0]); // explicit clear marker for the delta client
                }
                int fast = 0;
                for (int i = 0; i < sim.ssize; i++) {
                    // Strictly > 1, same as the full path: a 1-cell stamp is churn, not travel.
                    if (dispFlag[i] != 0 && vx[i] * vx[i] + vy[i] * vy[i] + vz[i] * vz[i] > 1.0F) fast++;
                }
                if (fast > 0) {
                    int[] vAt = new int[fast];
                    byte[] vVec = new byte[fast * 4];
                    int vw = 0;
                    for (int i = 0; i < sim.ssize; i++) {
                        float s2 = vx[i] * vx[i] + vy[i] * vy[i] + vz[i] * vz[i];
                        if (s2 <= 1.0F || dispFlag[i] == 0) continue;
                        vAt[vw] = i;
                        vVec[vw * 4] = (byte) Math.max(-127, Math.min(127, Math.round(vx[i])));
                        vVec[vw * 4 + 1] = (byte) Math.max(-127, Math.min(127, Math.round(vy[i])));
                        vVec[vw * 4 + 2] = (byte) Math.max(-127, Math.min(127, Math.round(vz[i])));
                        vVec[vw * 4 + 3] = (byte) Math.max(0, Math.min(255, Math.round(fallFrac[i] * 255.0F)));
                        vw++;
                    }
                    tag.putIntArray("vAt", vAt);
                    tag.putByteArray("vVec", vVec);
                }
            }
        }
        tag.putInt("shapeVersion", shapeVersion);
        tag.putInt("colorVersion", colorVersion);
        lastSentColorVersion = colorVersion;
        lastSentSrcVersion = srcVersion;
        lastSentTintNonzero = tintNonzero;
        sentFull = true;
        syncsSinceFull = delta ? syncsSinceFull + 1 : 0;
        if (dirtyCellCount > 0) {
            java.util.Arrays.fill(cellDirty, (byte) 0);
            dirtyCellCount = 0;
        }
        // Lifecycle instrumentation: stamp the snapshot and close edit -> sync. The nanoTime
        // origin is shared only in singleplayer (integrated server), which is where we read it.
        long syncNow = System.nanoTime();
        tag.putLong("syncNs", syncNow);
        if (editNano != 0L) {
            editToSyncNs += syncNow - editNano;
            editToSyncN++;
            editNano = 0L;
        }
        // Rough payload size: the data arrays that dominate the packet.
        syncBytesOut += 128L
                + tag.getByteArray("cells16").length
                + tag.getByteArray("tq2").length
                + tag.getByteArray("press").length
                + tag.getByteArray("src").length
                + tag.getByteArray("rainbow").length
                + (long) tag.getIntArray("tint").length * 4L
                + tag.getByteArray("anchor16").length
                + tag.getByteArray("life").length
                + tag.getByteArray("exposure").length
                + tag.getByteArray("wet").length
                + tag.getByteArray("charge").length
                + tag.getByteArray("ffrac").length
                + (long) tag.getIntArray("dCells").length * 4L
                + tag.getByteArray("dIds").length;
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
