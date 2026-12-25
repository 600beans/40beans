package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.compat.AE2Compat;
import com.powdercraft.compat.MekanismCompat;
import com.powdercraft.compat.SteamLoop;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/**
 * Per-voxel cellular automaton with temperature, in the spirit of The Powder Toy.
 * Open cells (dust in the world) see their neighbouring cells, so particles fall and flow across block borders.
 * Sealed cells (chambers) treat everything outside as a wall.
 *
 * Modelled: density-based displacement, powder piling, liquid flow range, gas diffusion, per-voxel temperature,
 * heat conduction, ambient cooling, state changes and temperature-triggered burning/explosions.
 * Air pressure and wind run on a coarse grid that crosses block borders. Not modelled: most of the original's 190+ elements.
 */
public final class VoxelSim {
    public static final int DEFAULT_N = 16;
    public static final int N = 16;
    public static final int SIZE = N * N * N;
    /** Rainbow states stored per voxel: normal colour, static rainbow, animated rainbow. */
    public static final byte RAINBOW_NONE = 0;
    public static final byte RAINBOW_STATIC = 1;
    public static final byte RAINBOW_ACTIVE = 2;
    private static final float AMBIENT = 22.0F;
    // Denormal guard (Java alternative to x86 FTZ/DAZ): tiny floats are flushed to zero to avoid slow CPU paths.
    private static final float DENORM = 1.0e-5F;
    private static float nz(float v) { return Math.abs(v) < DENORM ? 0.0F : v; }
    private static final float HIGH_HEAT = 1000.0F;
    private static final float EXTREME_HEAT = 3000.0F;
    private static final float NEGATIVE_PRESSURE = -10.0F;
    /** Reusable per-block scratch for airStep. */
    private float[][] airScratch;

    public final int sn;
    /** sn is a power of two, so wrapping is a mask/shift instead of floorMod/floorDiv. */
    private final int snMask;
    private final int snShift;
    public final int ssize;

    private static final int[] HX = {1, -1, 0, 0};
    private static final int[] HZ = {0, 0, 1, -1};
    /** Ants walk on the horizontal plane; worms are free to tunnel up and down through dirt. */
    private static final int[] HORIZONTAL_DIRS = {0, 1, 4, 5};
    public static final int[] DX = {1, -1, 0, 0, 0, 0};
    public static final int[] DY = {0, 0, 1, -1, 0, 0};
    public static final int[] DZ = {0, 0, 0, 0, 1, -1};

    /** Direction index matching DX/DY/DZ for a single-cell delta, or -1. */
    private static int dirIndex(int dx, int dy, int dz) {
        for (int k = 0; k < 6; k++) if (DX[k] == dx && DY[k] == dy && DZ[k] == dz) return k;
        return -1;
    }

    private static final int[] SPARK_CONDUCTORS = {Voxels.IRON, Voxels.COPPER, Voxels.GOLD,
            Voxels.TIN, Voxels.STEEL, Voxels.WATER_ELEMENT, Voxels.DISTILLED_WATER,
            Voxels.ACID, Voxels.WIFI};

    /**
     * Structural static voxels cannot take part in chemistry; skipping their reaction scan avoids six
     * neighbour lookups and the whole long law chain for walls, casings and decorative glass every step.
     */
    private static final boolean[] CAN_REACT = reactionCandidates();

    private static boolean[] reactionCandidates() {
        boolean[] ok = new boolean[Voxels.count()];
        for (int id = 1; id < ok.length; id++) {
            ok[id] = Voxels.kind(id) != Voxels.K.STATIC || isReactiveStatic(id);
        }
        return ok;
    }

    private static boolean isReactiveStatic(int id) {
        // Elements added from Sandboxels onwards are always scanned: they carry family chemistry
        // (melting, water reactions) instead of being inert structural solids. Without this they
        // were skipped by the CAN_REACT gate and ignored extreme heat entirely.
        if (id >= Voxels.DIRTY_WATER) return true;
        return id == Voxels.IRON || id == Voxels.GLASS || id == Voxels.VIBRANIUM || id == Voxels.GRAVITY
                || id == Voxels.HEATER || id == Voxels.C4 || id == Voxels.PLANT
                || id == Voxels.DRY_ICE || id == Voxels.TUNGSTEN
                || id == Voxels.REFINED_OBSIDIAN || id == Voxels.SPONGE
                || id == Voxels.GRAVITY_BOMB || id == Voxels.ALUMINUM || id == Voxels.TIN
                || id == Voxels.CLONE_STATIC
                // Added energy/sensor/tool statics: these are inert in the world but must still run
                // their one-line behaviours in specReactions().
                || id == Voxels.DEST || id == Voxels.BTRY || id == Voxels.ETRD || id == Voxels.REDSTONE
                || id == Voxels.BHOL || id == Voxels.WHOL || id == Voxels.SING
                || id == Voxels.TTAN || id == Voxels.ROCK || id == Voxels.VRSS || id == Voxels.NICE
                || id == Voxels.VENT || id == Voxels.VACU || id == Voxels.HEAC || id == Voxels.SHLD
                || id == Voxels.FILT || id == Voxels.PIPE || id == Voxels.PUMP || id == Voxels.STOR
                || id == Voxels.RPEL || id == Voxels.DLAY || id == Voxels.DTEC || id == Voxels.TSNS
                || id == Voxels.PSNS || id == Voxels.LSNS || id == Voxels.ACEL || id == Voxels.DCEL
                || id == Voxels.FRME || id == Voxels.PSTN || id == Voxels.BCLN || id == Voxels.PCLN
                || id == Voxels.HSWC || id == Voxels.FRAY || id == Voxels.PPIP || id == Voxels.PVOD
                || id == Voxels.PBCN || id == Voxels.VSNS || id == Voxels.LDTC || id == Voxels.INVS
                || id == Voxels.DMG
                || Voxels.isLed(id)
                // Portals are STATIC (no gravity) but still need their per-tick facing/frame tint and
                // gentle orb wobble, so they must pass the reaction gate.
                || id == Voxels.PORTAL_ORANGE || id == Voxels.PORTAL_BLUE
                || Voxels.radioactive(id); // U/Pu/Po/Th must reach radioCharge() and detonate
    }

    // ---- Reaction-family eligibility -------------------------------------------------
    // Exact primary-material sets: only constants compared directly against `id` (plus
    // materials reached through a generic predicate, unioned in familyAllowTable).
    // Neighbour targets never make a family applicable to this voxel.
    private static final int FAM_EVERYDAY = 0, FAM_MODERN = 1, FAM_CONTACT = 2, FAM_WORLD = 3, FAM_PERIODIC = 4, FAM_EXPERIMENT = 5, FAM_EXTRA = 6, FAM_COUNT = 7;
    private static final int[][] FAMILY_IDS = {
        // everydayReactions
        { Voxels.CLAY_DUST, Voxels.CO2, Voxels.MOLTEN_ALUMINUM, Voxels.MOLTEN_TUNGSTEN, Voxels.SALT, Voxels.SALTWATER },
        // modernReactions
        { Voxels.ALUMINUM, Voxels.BROKEN_ELECTRONIC, Voxels.BUBBLE_WATER, Voxels.CARBON, Voxels.CAUS, Voxels.CLST, Voxels.DIESEL, Voxels.DRY_ICE, Voxels.ELECTRON, Voxels.EXOTIC, Voxels.EXOTIC_GRAY, Voxels.GRAVITON, Voxels.GRAVITY_BOMB, Voxels.GUNPOWDER, Voxels.HEAVY_WATER, Voxels.LAVA_ELEMENT, Voxels.LIQUID_OXYGEN, Voxels.LITHIUM, Voxels.NITROGLYCERIN, Voxels.OXYGEN, Voxels.PLANT, Voxels.PLATINUM, Voxels.PLUTONIUM, Voxels.POLONIUM, Voxels.PROTON, Voxels.RUBIDIUM, Voxels.SALT, Voxels.SOAP, Voxels.SODIUM, Voxels.SPONGE, Voxels.STEAM, Voxels.THERMITE, Voxels.VIRUS, Voxels.WATER_ELEMENT },
        // contactReactions
        { Voxels.BLUE_PHOTON, Voxels.GLUCOSE, Voxels.MUSHROOM, Voxels.MYCELIUM, Voxels.PHOTON, Voxels.RED_PHOTON, Voxels.STEAM, Voxels.WATER_ELEMENT, Voxels.YEST },
        // worldChemistry
        { Voxels.CARBON, Voxels.DRY_ICE, Voxels.GLUCOSE, Voxels.IRON, Voxels.OZONE, Voxels.SAND_ELEMENT, Voxels.WATER_ELEMENT },
        // periodicReactions
        { Voxels.BORON, Voxels.CALCIUM, Voxels.CHLORINE, Voxels.IODINE, Voxels.LEAD, Voxels.MAGNESIUM, Voxels.PHOSPHORUS, Voxels.POTASSIUM, Voxels.SILVER, Voxels.SULFUR, Voxels.ZINC },
        // experimentReactions
        { Voxels.CARBON, Voxels.COAL_DUST, Voxels.DIESEL, Voxels.FALLOUT, Voxels.FISH, Voxels.ISOTOPE, Voxels.MERCURY, Voxels.NEON, Voxels.OIL, Voxels.RAD_STEAM, Voxels.SAWDUST, Voxels.SPONGE, Voxels.THORIUM, Voxels.TRUNK, Voxels.WOOD, Voxels.WORM },
        // extraReactions
        { Voxels.BLOOD, Voxels.COAL_DUST, Voxels.DIESEL, Voxels.FOG, Voxels.GOO_SLIME, Voxels.IRON, Voxels.ISOTOPE, Voxels.MOLTEN_TUNGSTEN, Voxels.NITRATE, Voxels.OZONE, Voxels.POISON_GAS, Voxels.RAD_STEAM, Voxels.RUST_POWDER, Voxels.SALT, Voxels.SAND_ELEMENT, Voxels.SAWDUST, Voxels.SNOW, Voxels.SOAP, Voxels.SPRK, Voxels.STEAM },
    };
    /** family -> material eligibility, indexed by material id. */
    private static final boolean[][] FAMILY_ALLOW = familyAllowTable();

    private static boolean[][] familyAllowTable() {
        boolean[][] t = new boolean[FAM_COUNT][];
        for (int f = 0; f < FAM_COUNT; f++) {
            t[f] = new boolean[Voxels.count()];
            for (int id : FAMILY_IDS[f]) if (id >= 0 && id < t[f].length) t[f][id] = true;
        }
        // Generic predicates the family applies to `id` directly.
        for (int id = 0; id < Voxels.count(); id++) {
            if (Voxels.radioactive(id)) t[FAM_EXPERIMENT][id] = true;
            if (Voxels.ignite(id) > 0 || Voxels.isTreeWood(id)) t[FAM_EXTRA][id] = true;
        }
        return t;
    }

    /** Unknown / out-of-range materials keep the conservative full path. */
    private static boolean familyApplies(int family, int id) {
        boolean[] allow = FAMILY_ALLOW[family];
        return id < 0 || id >= allow.length || allow[id];
    }

    /** One config snapshot per reload; GRAV's tight loops must not hit NightConfig thousands of times. */
    private record GravTuning(boolean enabled, boolean newtonian, float strength, float power,
                              float thermalScale, double pullBlocksPerSecond, int particleDelay,
                              int cubeLo, int cubeHi, int samples, int maxMoves, int movesPerStep,
                              boolean pullStatic,
                               int pullPasses,
                              float gravitonChance, float gravitonSpeed,
                              int gravitonSampleRadius, int gravitonSamples,
                              int gravitonPullBlocks, float gravitonPressureGain,
                               boolean gravitonSelfPull, boolean gravitonSourceMerge,
                               float gravitonEntityPullStrength, float gravitonEntityPullCap,
                               int gravitonEntityPullRadius, int reachBlocks) {}

    private static volatile GravTuning gravTuning;

    /** Reaction feedback is snapshot too, so a busy scene does not reread NightConfig per spark. */
    private record ReactionFxTuning(float sparkChance, int sparkCount) {}

    private static volatile ReactionFxTuning reactionFx;

    /**
     * Hot-path simulation switches. These used to be reread from NightConfig for every voxel in every
     * layer; one snapshot per config reload keeps the same behaviour without the repeated lookups.
     */
    private record SimTuning(boolean airSimulation, boolean heatSimulation, boolean ambientHeat,
                             boolean waterEqualisation, int pressureInterval, int airInterval,
                             int maxReactions, float steamCondenseChance, float waterSkipChance,
                             float waterFreezeTemp, float waterBoilTemp,
                             float reactionVoxelChance, float sparkByproductChance,
                             float radSteamChance, int simStride, float ambientTemp,
                             float liquidSpread) {}

    private static volatile SimTuning simTuning;

    public static void refreshTuning() {
        com.powdercraft.PerfProbe.enabled = PowderConfig.PERF_LOG.get();
        ReactionTable.refresh();
        reactionFx = new ReactionFxTuning(
                Math.max(0.0F, PowderConfig.REACTION_SPARK_CHANCE.get().floatValue()),
                Math.max(1, PowderConfig.REACTION_SPARK_COUNT.get()));
        simTuning = new SimTuning(
                PowderConfig.AIR_SIMULATION.get(),
                PowderConfig.HEAT_SIMULATION.get(),
                PowderConfig.AMBIENT_HEAT.get(),
                PowderConfig.WATER_EQUALISATION.get(),
                // Live config: the debug stick sliders must actually bite.
                Math.max(1, PowderConfig.PRESSURE_STEP_INTERVAL.get()),
                Math.max(1, PowderConfig.AIR_STEP_INTERVAL.get()),
                Math.max(0, PowderConfig.MAX_REACTIONS_PER_STEP.get()),
                Math.max(0.0F, PowderConfig.STEAM_CONDENSE_CHANCE.get().floatValue()),
                Math.max(0.0F, Math.min(1.0F, PowderConfig.WATER_REACTION_SKIP_CHANCE.get().floatValue())),
                PowderConfig.WATER_FREEZE_TEMP.get().floatValue(),
                PowderConfig.WATER_BOIL_TEMP.get().floatValue(),
                Math.max(0.0F, PowderConfig.REACTION_VOXEL_CHANCE.get().floatValue()),
                Math.max(0.0F, PowderConfig.REACTION_SPARK_BYPRODUCT_CHANCE.get().floatValue()),
                Math.max(0.0F, PowderConfig.RAD_STEAM_SPAWN_CHANCE.get().floatValue()),
                Math.max(1, PowderConfig.SIM_STRIDE.get()),
                PowderConfig.ambientTemp(),
                Math.max(0.0F, Math.min(3.0F, PowderConfig.LIQUID_SPREAD_SPEED.get().floatValue() / 100.0F)));
        int cube = Math.max(2, Math.min(16, PowderConfig.GRAVITY_CUBE_SIZE_VOXELS.get()));
        int cubeLo = -(cube / 2);
        int cubeHi = cubeLo + cube - 1;
        gravTuning = new GravTuning(
                PowderConfig.GRAVITY_ENABLED.get(),
                PowderConfig.NEWTONIAN_GRAVITY.get(),
                PowderConfig.GRAVITY_STRENGTH.get().floatValue(),
                Math.max(1.0F, PowderConfig.GRAV_POWER_MULTIPLIER.get().floatValue()),
                PowderConfig.GRAVITY_THERMAL_SCALE.get().floatValue(),
                PowderConfig.GRAVITY_PULL_BLOCKS_PER_SECOND.get().doubleValue(),
                1,
                cubeLo, cubeHi,
                Math.max(8192, PowderConfig.GRAVITY_SAMPLES_PER_STEP.get()),
                Math.max(16384, PowderConfig.GRAVITY_MAX_MOVES_PER_STEP.get()),
                Math.max(16384, PowderConfig.GRAVITY_MOVES_PER_STEP.get()),
                PowderConfig.GRAVITY_PULL_STATIC.get(),
                Math.max(4, PowderConfig.GRAVITY_PASSES_PER_STEP.get()),
                PowderConfig.GRAVITON_PULL_CHANCE.get().floatValue(),
                PowderConfig.GRAVITON_SPEED_BLOCKS_PER_SECOND.get().floatValue(),
                Math.max(1, PowderConfig.GRAVITON_SAMPLE_RADIUS.get()),
                Math.max(1, PowderConfig.GRAVITON_SAMPLES_PER_PULL.get()),
                Math.max(1, PowderConfig.GRAVITON_PULL_BLOCKS.get()),
                PowderConfig.GRAVITON_PRESSURE_GAIN.get().floatValue(),
                PowderConfig.GRAVITON_SELF_PULL.get(),
                PowderConfig.GRAVITON_SOURCE_MERGE.get(),
                Math.max(0.0F, PowderConfig.GRAVITON_ENTITY_PULL_STRENGTH.get().floatValue()),
                Math.max(0.0F, PowderConfig.GRAVITON_ENTITY_PULL_CAP.get().floatValue()),
                Math.max(1, PowderConfig.GRAVITON_ENTITY_PULL_RADIUS_BLOCKS.get()),
                Math.max(2, PowderConfig.GRAVITY_REACH_BLOCKS.get()));
    }

    static GravTuning gravTuning() {
        GravTuning t = gravTuning;
        if (t == null) {
            refreshTuning();
            t = gravTuning;
        }
        return t;
    }

    public static int gravityReachBlocks() {
        return gravTuning().reachBlocks;
    }

    private static ReactionFxTuning reactionFx() {
        ReactionFxTuning t = reactionFx;
        if (t == null) {
            refreshTuning();
            t = reactionFx;
        }
        return t;
    }

    private static SimTuning simTuning() {
        SimTuning t = simTuning;
        if (t == null) {
            refreshTuning();
            t = simTuning;
        }
        return t;
    }

    private final FieldOwner self;
    private final FieldOwner[] cells = new FieldOwner[27];
    private final byte[] state = new byte[27]; // 0 unresolved, 1 empty space, 2 wall, 3 cell

    private int lastSlot;
    private RandomSource r;
    private int reactionsThisStep;
    private int pressureCounter;
    private int airCounter;
    private int stepCounter;
    private int simPhase;
    private int simStride = 1;
    /** A movement-only pass: ballistic motion runs for every voxel, chemistry and flow do not. */
    private boolean movementOnly;
    /**
     * When a voxel has bodyId != -1, it belongs to a rigid body. This map stores per-body
     * shared state: the body's reference Y position and fall velocity. All voxels with the
     * same bodyId move together as one rigid body, maintaining their relative Y offsets.
     */
    private final java.util.Map<Integer, float[]> bodySharedY = new java.util.HashMap<>();
    private final java.util.Map<Integer, Float> bodyFallVel = new java.util.HashMap<>();
    private final java.util.Map<Integer, Boolean> bodyMoving = new java.util.HashMap<>();
    /**
     * "Already moved" stamp for this pass. It is a shared value derived from the game tick and
     * pass index, not a per-block boolean: a voxel that crosses a block border must stay marked
     * for the neighbour's pass too, or it moves twice (or waits a tick) exactly at the seam.
     */
    private byte moveStamp = 1;
    /** Rotating start of the hashed plane walk, shared by every Y plane in one step. */
    private int layerStart;
    /** Precomputed 16x16 plane columns for the layer walk (k -> x, z, y=0 index base). */
    private static final int[] COL16_X = new int[256];
    private static final int[] COL16_Z = new int[256];
    private static final int[] COL16_BASE = new int[256];
    static {
        for (int k = 0; k < 256; k++) {
            COL16_X[k] = k & 15;
            COL16_Z[k] = k >> 4;
            COL16_BASE[k] = COL16_X[k] + (COL16_Z[k] << 8); // idxI(x,0,z) = x + 16*(16*z) = x + 256z
        }
    }
    /** Connected GRAV-source cluster id per cell (-1 = not a source); rebuilt by buildGravLists. */
    private int[] gravCluster;
    /** Centroid (x,y,z per cluster) so a painted GRAV orb pulls from its centre, not every grain. */
    private int[] gravClusterCentroid = new int[48];
    /** Chebyshev radius of each cluster: pull speed and reach scale with the orb's size. */
    private int[] gravClusterRadius = new int[16];
    /** Radius/speed of the cluster currently being pulled. */
    private int gravPullRadius;
    private float gravPullSpeed = 1.0F;
    /** Pull-round generation: a GRAV cluster is done for this round when its stamp matches. */
    private int[] gravClusterDoneStamp = new int[16];
    private int gravClusterDoneGen;
    private int gravClusterCount;
    /** Visited scratch for the cross-field part of a GRAV cluster walk. */
    private final int[] gravSeen = new int[1024];
    /** Step-stamped hold so a GRAV-pulled voxel can ignore ordinary gravity on its next movement pass. */
    private int[] gravHeldUntil;
    /**
     * Transient per-voxel splash budget: a liquid impact converts part of its fall velocity into
     * a few sideways steps. Not persisted - it is halved every pass and gone in a few ticks - but
     * it travels with its voxel through swaps so a boundary crossing does not lose it.
     */
    private byte[] splashBudget;
    /** Rotating cursors so repeated pulls cover the whole cube and every well source. */
    private int gravScanCursor;
    private int gravSourceCursor;
    /** Voxel moves already spent by GRAV this step, shared by every source and post pass. */
    private int gravMovesThisStep;
    private static final int GRAV_MIX_INTERVAL = 4;
    private static final int GRAV_MIX_SCAN_LIMIT = 256;
    private static final int GRAV_MIX_SWAP_LIMIT = 16;
    private int gravMixCursor;
    /** Per-step cap on new lightning cells: bounds branch growth no matter how big a bolt gets. */
    private int lightningCellsThisStep = 0;
    // Cached 2^(1-smoothness) for acceleratedSteps: Math.pow per voxel per step was pure waste
    // (smoothness only changes via config, so key the cache on the value itself).
    private float accelRateMul = 1.0F;
    private float accelRateMulKey = Float.NaN;
    /** Hard per-step cap on attraction sparkles: one per well per pass still pegs the GPU. */
    private int gravParticlesThisStep;
    /** BFS scratch for GRAV clustering (reuses the old source-list storage). */
    private int[] gravSources;
    /** Six neighbour ids sampled once per react() call, reused by every near()/randomNeighbour(). */
    private final int[] reactionNeighbours = new int[6];
    private boolean reactionNeighboursReady;
    private int mvX, mvY, mvZ;
    public boolean airBusy;

    public boolean changed;
    public boolean busy;
    public int nonAir;
    /** Cell writes this step (swap/put/morph), reset at the start of every step. Diagnostic. */
    public int writesThisStep;
    /** Sampled breakdown of the layer sweep: heat vs reaction handling (1 in 512 voxels). */
    private static final int SL_MASK = 511;
    private static long slHeatNs, slReactNs;
    private static int slHeatN, slReactN;

    public static long slHeatNsAvg() { return slHeatN == 0 ? 0L : slHeatNs / slHeatN; }
    public static int slHeatCount() { return slHeatN; }
    public static long slReactNsAvg() { return slReactN == 0 ? 0L : slReactNs / slReactN; }
    public static int slReactCount() { return slReactN; }
    public static void resetSl() {
        slHeatNs = 0L; slReactNs = 0L; slHeatN = 0; slReactN = 0;
        java.util.Arrays.fill(mvNs, 0L);
        java.util.Arrays.fill(mvN, 0);
        java.util.Arrays.fill(predCatHits, 0L);
        predExamined = 0L;
        predSampled = 0L;
        predCandidateHits = 0L;
        predNsTotal = 0L;
    }

    // Movement-sweep sample categories: only 1 in 512 voxels is timed, one marker per section.
    private static final int MV_ANCHOR = 0, MV_FALL = 1, MV_SPREAD = 2, MV_PUSH = 3, MV_PROPS = 4, MV_COUNT = 5;
    private static final long[] mvNs = new long[MV_COUNT];
    private static final int[] mvN = new int[MV_COUNT];
    private static long slTp2;

    // ---- Candidate-predicate probe (instrumentation only: read-only, no RNG, no mutation) ----
    public static final int PC_FALL = 0, PC_MOTION = 1, PC_SPREAD = 2, PC_AIR = 3, PC_REACT = 4,
            PC_THERMAL = 5, PC_ANCHOR = 6, PC_SPECIAL = 7, PC_CATEGORIES = 8;
    private static final String[] PC_LABELS =
            {"fall", "motion", "spread", "air", "react", "thermal", "anchor", "special"};
    private static final int PRED_MASK = 63; // 1 in 64 cells is evaluated
    private static final long[] predCatHits = new long[PC_CATEGORIES];
    private static long predExamined, predSampled, predCandidateHits, predNsTotal;

    // ---- Reaction-chain sample (instrumentation only; shared RNG order untouched) ----
    private static final int RX_MASK = 511; // 1 in 512 react() calls is timed
    private static int rxCounter;
    private static boolean rxSample;
    private static long rxInnerNs, rxBeginNs;
    private static int rxSamples;
    private static final int[] rxAttempts = new int[Voxels.count()];
    private static final int[] rxSuccess = new int[Voxels.count()];
    private static final long[] rxNsPerId = new long[Voxels.count()];
    private static final int[] rxSamplesPerId = new int[Voxels.count()];

    public static int rxSamples() { return rxSamples; }
    public static long rxInnerAvgNs() { return rxSamples == 0 ? 0L : rxInnerNs / rxSamples; }
    public static long rxBeginAvgNs() { return rxSamples == 0 ? 0L : rxBeginNs / rxSamples; }
    public static int rxAttemptsOf(int id) { return id >= 0 && id < rxAttempts.length ? rxAttempts[id] : 0; }
    public static int rxSuccessOf(int id) { return id >= 0 && id < rxSuccess.length ? rxSuccess[id] : 0; }
    public static long rxNsOf(int id) { return id >= 0 && id < rxNsPerId.length ? rxNsPerId[id] : 0L; }

    /** Up to k element ids with the most sampled reaction time, heaviest first. */
    public static int[] rxTopIds(int k) {
        int n = 0;
        for (int id = 0; id < rxNsPerId.length; id++) if (rxNsPerId[id] > 0L) n++;
        int[] ids = new int[Math.min(k, n)];
        for (int s = 0; s < ids.length; s++) {
            int best = -1;
            long bestNs = -1L;
            for (int id = 0; id < rxNsPerId.length; id++) {
                if (rxNsPerId[id] <= bestNs) continue;
                boolean used = false;
                for (int q = 0; q < s && !used; q++) used = ids[q] == id;
                if (!used) { best = id; bestNs = rxNsPerId[id]; }
            }
            ids[s] = best;
        }
        return ids;
    }

    private static final long[] lvNs = new long[5];
    private static final int[] lvN = new int[5];
    // Reaction path split (sampled): 0 Arrhenius, 1 everydayReactions, 2 specReactions,
    // 3 dispatch to the lava branch, 4 dispatch to the water branch.
    private static final int RXP_ARR = 0, RXP_EVERYDAY = 1, RXP_SPEC = 2, RXP_LAVA = 3, RXP_WATER = 4, RXP_COUNT = 5;
    private static final String[] RXP_NAMES = {"arr", "everyday", "spec", "lavaPre", "waterPre"};
    private static final long[] rxpNs = new long[RXP_COUNT];
    private static final int[] rxpN = new int[RXP_COUNT];

    public static long rxpNsAvg(int i) { return i < 0 || i >= RXP_COUNT || rxpN[i] == 0 ? 0L : rxpNs[i] / rxpN[i]; }
    public static int rxpCount(int i) { return i < 0 || i >= RXP_COUNT ? 0 : rxpN[i]; }
    public static String rxpName(int i) { return i >= 0 && i < RXP_NAMES.length ? RXP_NAMES[i] : "?"; }

    /** Sampled lava-branch cost per section: 0 water RN, 1 sand RN, 2 oil loop, 3 world reactions, 4 rest. */
    public static long lvNsAvg(int i) { return i < 0 || i >= lvNs.length || lvN[i] == 0 ? 0L : lvNs[i] / lvN[i]; }
    public static int lvCount(int i) { return i < 0 || i >= lvN.length ? 0 : lvN[i]; }

    public static void resetRx() {
        rxInnerNs = 0L;
        rxBeginNs = 0L;
        rxSamples = 0;
        java.util.Arrays.fill(lvNs, 0L);
        java.util.Arrays.fill(lvN, 0);
        java.util.Arrays.fill(rxpNs, 0L);
        java.util.Arrays.fill(rxpN, 0);
        java.util.Arrays.fill(rxAttempts, 0);
        java.util.Arrays.fill(rxSuccess, 0);
        java.util.Arrays.fill(rxNsPerId, 0L);
        java.util.Arrays.fill(rxSamplesPerId, 0);
    }

    public static long predExamined() { return predExamined; }
    public static long predSampled() { return predSampled; }
    public static long predCandidateHits() { return predCandidateHits; }
    public static long predNsTotal() { return predNsTotal; }
    public static long predCategoryHits(int i) { return i >= 0 && i < PC_CATEGORIES ? predCatHits[i] : 0L; }
    public static String predCategoryName(int i) { return i >= 0 && i < PC_LABELS.length ? PC_LABELS[i] : "?"; }

    /**
     * Conservative, RNG-free, read-only candidate test for one cell. False positives are fine,
     * false negatives are not - anything whose behaviour cannot be cheaply represented is
     * classified as always eligible. Counts only; it never writes simulation state.
     */
    private void predicateProbe(int id, Voxels.K kind, int x, int y, int z, int at) {
        long t0 = System.nanoTime();
        predSampled++;
        int weight = Voxels.sinkWeight(id);
        boolean any = false;
        // Falling: open or lighter cell below, or stored motion.
        int below = get(x, y - 1, z);
        if (below <= 0 || Voxels.sinkWeight(below) < weight) { predCatHits[PC_FALL]++; any = true; }
        if (self.fallVel()[at] != 0.0F || self.fallFrac()[at] != 0.0F) { predCatHits[PC_MOTION]++; any = true; }
        // Spreading: a liquid can always attempt it (cooldown is not cheaply provable here).
        if (kind == Voxels.K.LIQUID) { predCatHits[PC_SPREAD]++; any = true; }
        // Air/pressure influence.
        if (self.press()[at] != 0.0F) { predCatHits[PC_AIR]++; any = true; }
        else {
            int an = airN();
            int ai = (x >> 2) + an * ((y >> 2) + an * (z >> 2));
            if (ai >= 0 && ai < self.air()[0].length
                    && (self.air()[0][ai] != 0.0F || self.air()[1][ai] != 0.0F
                        || self.air()[2][ai] != 0.0F || self.air()[3][ai] != 0.0F)) {
                predCatHits[PC_AIR]++;
                any = true;
            }
        }
        // Reactions: a reactive element is eligible only if it has a neighbour to react with,
        // or it is self-driven. Anything uncertain stays eligible (false positives are fine).
        if (CAN_REACT[id]) {
            boolean selfDriven = Voxels.isEnergy(id) || isReactiveStatic(id) || isGravSource(id)
                    || Voxels.radioactive(id) || id == Voxels.TRON
                    || Voxels.isWormSegment(id) || id == Voxels.BIRD || id == Voxels.FISH
                    || id == Voxels.ANT || id == Voxels.ANT_BODY || id == Voxels.ANT_TAIL;
            boolean hasNeighbour = false;
            for (int d = 0; d < 6 && !hasNeighbour; d++) {
                hasNeighbour = get(x + DX[d], y + DY[d], z + DZ[d]) > 0;
            }
            if (selfDriven || hasNeighbour) { predCatHits[PC_REACT]++; any = true; }
        }
        // Thermal/phase: eligible when the voxel is off ambient, off the local air temperature,
        // or has a conducting neighbour with a real gradient.
        float t = self.t()[at];
        float amb = PowderConfig.ambientTemp();
        boolean thermal = Math.abs(t - amb) > 0.5F;
        if (!thermal && Math.abs(t - airTemp(x, y, z)) > 0.01F) thermal = true;
        if (!thermal) {
            for (int d = 0; d < 6 && !thermal; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                int nid = get(nx, ny, nz);
                if (nid <= 0 || Math.min(Voxels.conductivity(id), Voxels.conductivity(nid)) <= 0) continue;
                float tn = (nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn)
                        ? self.t()[idxI(nx, ny, nz)] : temp(nx, ny, nz);
                if (Math.abs(tn - t) >= 0.05F) thermal = true;
            }
        }
        if (thermal) { predCatHits[PC_THERMAL]++; any = true; }
        // Brush cohesion still draining.
        if (self.anchor()[at] != 0) { predCatHits[PC_ANCHOR]++; any = true; }
        // Elements with their own law are always eligible.
        if (isGravSource(id) || PortalManager.isPortal(id) || Voxels.isGel(id) || Voxels.isEnergy(id)
                || id == Voxels.REDSTONE || Voxels.isWormSegment(id) || id == Voxels.ANT
                || id == Voxels.ANT_BODY || id == Voxels.ANT_TAIL || id == Voxels.BIRD || id == Voxels.FISH
                || id == Voxels.TRON) {
            predCatHits[PC_SPECIAL]++;
            any = true;
        }
        if (any) predCandidateHits++;
        predNsTotal += System.nanoTime() - t0;
    }

    /** Closes the current movement category (sampled voxels only). */
    private static void mvMark(int cat) {
        long now = System.nanoTime();
        mvNs[cat] += now - slTp2;
        mvN[cat]++;
        slTp2 = now;
    }

    public static long mvNsAvg(int cat) { return mvN[cat] == 0 ? 0L : mvNs[cat] / mvN[cat]; }
    public static int mvCount(int cat) { return mvN[cat]; }
    /** Cheap per-step counters (flushed to PerfProbe at the end of the step). Diagnostic. */
    public int layerVisits, fallPowder, fallLiquid, spreadAttempts, reactionAttempts, swapCalls, capHits;
    /** Cells actually crossed by falling powder / liquid this step (displacement counters). */
    public int fallCellsPowder, fallCellsLiquid;
    /** Displacement funnel: requested steps, steps after the per-voxel decision, cells actually moved. */
    public int moveRequested, moveAfterColumn, moveAccepted;
    /** Loss attribution: fall attempts that ended blocked (the column cap is no longer applied). */
    public int moveBlocked, moveColumnLimited;
    /** Liquid funnel: steps requested, cells crossed through verified-empty space, stops. */
    public int liquidRequested, liquidEmptySteps, liquidDispStops, liquidCollisionStops;

    public VoxelSim(FieldOwner self) {
        this(self, DEFAULT_N);
    }

    public VoxelSim(FieldOwner self, int n) {
        this.self = self;
        this.sn = n;
        this.snMask = n - 1;
        this.snShift = Integer.numberOfTrailingZeros(n);
        this.ssize = n * n * n;
        int an = Math.max(1, sn / 4);
        int asz = an * an * an;
        this.airScratch = new float[][]{ new float[asz], new float[asz], new float[asz], new float[asz], new float[asz] };
        this.gravCluster = new int[ssize];
        this.gravHeldUntil = new int[ssize];
        this.splashBudget = new byte[ssize];
        this.gravSources = new int[ssize];
        // Stagger pressure work across neighbouring blocks so a crowded scene does not spike every
        // eighth tick. BlockPos hashes mix x/y/z well enough for an even 0-7 spread.
        this.pressureCounter = self.blockPos() == null ? 0 : (self.blockPos().hashCode() & 7);
        // Same staggering for the air solve: without it every field solves on the same tick.
        this.airCounter = self.blockPos() == null ? 0 : Math.floorMod(self.blockPos().hashCode(), 3);
    }

    private int airN() { return Math.max(1, sn / 4); }
    private int airSize() { int an = airN(); return an * an * an; }

    public static int idx(int x, int y, int z) { return x + N * (y + N * z); }
    public static int idx(int x, int y, int z, int n) { return x + n * (y + n * z); }
    public int idxI(int x, int y, int z) { return x + sn * (y + sn * z); }

    /** Quick blasts rewrite voxels only inside their own parent 16ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â³ field. */
    private boolean inParentBlock(int x, int y, int z) {
        return x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn;
    }

    /**
     * Rainbow particles are born with a static hue. Heat, pressure, or being produced by a reaction
     * switches them to the animated hue; until then the colour is deliberately time-independent.
     */
    public static byte rainbowState(int id, float temp, float pressure, boolean fromReaction) {
        if (!Voxels.rainbowVoxel(id)) return RAINBOW_NONE;
        if (id == Voxels.BISMUTH) return RAINBOW_ACTIVE;
        if (!fromReaction && !PowderConfig.RAINBOW_ON_CREATE.get()) return RAINBOW_NONE;
        boolean hot = temp >= PowderConfig.RAINBOW_ACTIVATION_TEMP.get().floatValue();
        boolean squeezed = Math.abs(pressure) >= PowderConfig.RAINBOW_ACTIVATION_PRESSURE.get().floatValue();
        return fromReaction || hot || squeezed ? RAINBOW_ACTIVE : RAINBOW_STATIC;
    }

    /** Wakes a still rainbow when its own temperature or pressure crosses the configured threshold. */
    private static boolean activateRainbow(FieldOwner be, int i, int id, float temp, float pressure) {
        if (!Voxels.rainbowVoxel(id) || be.rainbow()[i] != RAINBOW_STATIC) return false;
        boolean hot = temp >= PowderConfig.RAINBOW_ACTIVATION_TEMP.get().floatValue();
        boolean squeezed = Math.abs(pressure) >= PowderConfig.RAINBOW_ACTIVATION_PRESSURE.get().floatValue();
        if (!hot && !squeezed) return false;
        be.rainbow()[i] = RAINBOW_ACTIVE;
        be.bumpColorVersion();
        return true;
    }

    /* ------------------------------------------------------------ source-coloured products */

    /** Many materials can pick up stains/tints from reactions and nearby materials. */
    private static boolean sourceColoredProduct(int id) {
        if (id <= 0) return false;
        Voxels.K k = Voxels.kind(id);
        return k == Voxels.K.LIQUID || k == Voxels.K.POWDER || k == Voxels.K.GAS
                || id == Voxels.FLAME || id == Voxels.GLASS || id == Voxels.ICE || id == Voxels.SNOW
                || id == Voxels.GOO_SLIME || id == Voxels.BLOOD
                || id == Voxels.DIRT || id == Voxels.CLAY || id == Voxels.SAND_ELEMENT
                || id == Voxels.STONE || id == Voxels.WOOD || id == Voxels.BISMUTH
                || id == Voxels.PLANT || id == Voxels.LEAF || id == Voxels.VINE
                || id == Voxels.MYCELIUM || id == Voxels.MUSHROOM || id == Voxels.CERAMIC;
    }

    private static boolean usableTintSource(int source, int product) {
        if (source <= 0 || source == product) return false;
        if (source == Voxels.GRAVITY || source == Voxels.GRAVITON || source == Voxels.GRAVITY_BOMB) return false;
        return true;
    }

    /**
     * Stores an RGB override on a newly created product. The element being replaced is the best source;
     * when the product is written into an empty cell, the first touching fuel provides the colour.
     */
    private void inheritSourceTint(FieldOwner be, int i, int x, int y, int z, int oldId, int product) {
        if (!sourceColoredProduct(product)) {
            return; // keep existing tint when possible
        }
        int source = usableTintSource(oldId, product) ? oldId : 0;
        if (source == 0 && product == Voxels.FLAME) {
            // Prefer a flame-test metal over the first arbitrary neighbour: putProductNear
            // into an empty cell would otherwise let scan order (+x first) pick the oxidiser.
            for (int d = 0; d < 6; d++) {
                int nearId = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (usableTintSource(nearId, product) && Voxels.flameColor(nearId) != 0) {
                    source = nearId;
                    break;
                }
            }
        }
        if (source == 0) {
            for (int d = 0; d < 6; d++) {
                int nearId = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (usableTintSource(nearId, product)) {
                    source = nearId;
                    break;
                }
            }
        }
        if (source <= 0) return;
        // Flame-test colours win outright for flame products: a copper flame burns blue-green
        // whatever the metal itself looks like (line emission, not reflected base colour).
        // Early-return so vibrantTint/existing-stain mixing cannot dilute the signature hue.
        if (product == Voxels.FLAME) {
            int ft = Voxels.flameColor(source);
            if (ft != 0) {
                be.tint()[i] = VoxelBlockEntity.packTint(ft);
                return;
            }
        }
        int rgb = ReactionTable.tint(source, product);
        if (rgb == 0) rgb = Voxels.color(source);
        if (rgb == 0) return;
        // Boost saturation/vibrancy for visible stains.
        rgb = vibrantTint(rgb);
        int existing = VoxelBlockEntity.tintRgb(be.tint()[i]);
        if (existing != 0) {
            // Keep an existing stain dominant: products should not stack vivid colours into neon.
            rgb = mixTint(existing, rgb, 0.28F);
        }
        be.tint()[i] = VoxelBlockEntity.packTint(rgb & 0x00FFFFFF);
    }

    private static int vibrantTint(int rgb) {
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        float[] hsb = java.awt.Color.RGBtoHSB(r, g, b, null);
        // Gentle lift only: full cubes show a stain across a whole face, so over-saturating here
        // made reacting piles look like neon paint.
        hsb[1] = Math.min(1.0F, Math.max(0.50F, hsb[1] * 1.10F));
        hsb[2] = Math.min(1.0F, Math.max(0.50F, hsb[2] * 1.03F));
        return java.awt.Color.HSBtoRGB(hsb[0], hsb[1], hsb[2]) & 0xFFFFFF;
    }

    private static int mixTint(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        int r = Math.max(0, Math.min(255, Math.round(ar + (br - ar) * t)));
        int g = Math.max(0, Math.min(255, Math.round(ag + (bg - ag) * t)));
        int bl = Math.max(0, Math.min(255, Math.round(ab + (bb - ab) * t)));
        return (r << 16) | (g << 8) | bl;
    }

    /* ------------------------------------------------------------ cell access (may cross into neighbours) */

    private int look(int x, int y, int z) {
        int cx = x >> snShift, cy = y >> snShift, cz = z >> snShift;
        // only the 3x3x3 block neighbourhood is cached; anything further out is treated as a wall
        if (cx < -1 || cx > 1 || cy < -1 || cy > 1 || cz < -1 || cz > 1) return 2;
        int s = (cx + 1) + 3 * ((cy + 1) + 3 * (cz + 1));
        lastSlot = s;
        if (state[s] == 0) {
            if (cx == 0 && cy == 0 && cz == 0) {
                cells[s] = self;
                state[s] = 3;
            } else if (self.sealed()) {
                state[s] = 2;
            } else {
                int st = self.neighbourState(cx, cy, cz);
                state[s] = (byte) st;
                if (st == 3) cells[s] = self.neighbourField(cx, cy, cz);
            }
        }
        return state[s];
    }

    private int get(int x, int y, int z) {
        int st = look(x, y, z);
        if (st == 3) return cells[lastSlot].c()[idxI(x & snMask, y & snMask, z & snMask)];
        return st == 1 ? 0 : -1;
    }

    /** Bit d set once reactionNeighbours[d] has been read (or updated) this invocation. */
    private byte reactionNeighbourMask;

    /**
     * Cached neighbour read while a reaction is deciding what to do at the current cell.
     * Directions are loaded on demand, at most once each per invocation.
     */
    private int nget(int x, int y, int z, int d) {
        if (reactionNeighboursReady && x == curX && y == curY && z == curZ) {
            int bit = 1 << d;
            if ((reactionNeighbourMask & bit) == 0) {
                reactionNeighbours[d] = get(x + DX[d], y + DY[d], z + DZ[d]);
                reactionNeighbourMask |= bit;
            }
            return reactionNeighbours[d];
        }
        return get(x + DX[d], y + DY[d], z + DZ[d]);
    }

    /**
     * Start a reaction context. Neighbours are loaded on demand by {@link #nget} instead of all
     * six up front: many reaction paths decide before touching a single neighbour.
     */
    private void beginReaction(int x, int y, int z) {
        curX = x; curY = y; curZ = z;
        reactionNeighbourMask = 0;
        reactionNeighboursReady = true;
    }

    private void endReaction() {
        reactionNeighboursReady = false;
        reactionNeighbourMask = 0;
    }

    /** Keep the cached neighbour view honest when a reaction consumes or creates a neighbour. */
    private void noteReactionChange(int x, int y, int z, int id) {
        if (!reactionNeighboursReady) return;
        int dx = x - curX, dy = y - curY, dz = z - curZ;
        for (int d = 0; d < 6; d++) {
            if (dx == DX[d] && dy == DY[d] && dz == DZ[d]) {
                reactionNeighbours[d] = id;
                reactionNeighbourMask |= (byte) (1 << d);
                return;
            }
        }
    }

    /* ---- per-invocation lazy reaction context (never reused across particles) ---- */
    private int rLx, rLy, rLz, rLid;
    private boolean rLHotKnown, rLHot, rLBurnKnown, rLBurn, rLFireKnown, rLFire;

    private void beginLazy(int id, int x, int y, int z) {
        rLid = id; rLx = x; rLy = y; rLz = z;
        rLHotKnown = false;
        rLBurnKnown = false;
        rLFireKnown = false;
    }

    private boolean lazHot() {
        if (!rLHotKnown) { rLHot = hot(rLx, rLy, rLz); rLHotKnown = true; }
        return rLHot;
    }

    private boolean lazBurning() {
        if (!rLBurnKnown) { rLBurn = burning(rLid, rLx, rLy, rLz); rLBurnKnown = true; }
        return rLBurn;
    }

    private boolean lazBurnSpec(float t) {
        return lazHot() || lazBurning() || t >= 200.0F;
    }

    private boolean lazFire() {
        if (!rLFireKnown) {
            rLFire = near(rLx, rLy, rLz, Voxels.FLAME) || near(rLx, rLy, rLz, Voxels.SPRK);
            rLFireKnown = true;
        }
        return rLFire;
    }

    private float temp(int x, int y, int z) {
        if (look(x, y, z) == 3) return cells[lastSlot].t()[idxI(x & snMask, y & snMask, z & snMask)];
        return AMBIENT;
    }

    private void setTemp(int x, int y, int z, float v) {
        if (look(x, y, z) == 3) {
            int i = idxI(x & snMask, y & snMask, z & snMask);
            if (Math.abs(cells[lastSlot].t()[i] - v) > 2.0F) cells[lastSlot].bumpColorVersion();
            // Flush denormal residue: repeated tiny heat exchanges otherwise leave values like
            // 1e-39 behind, and denormal arithmetic is slow on many CPUs.
            cells[lastSlot].t()[i] = nz(v);
        }
    }

    private void handleWall(int id, int x, int y, int z) {
        if (id == Voxels.WALL_HEAT) {
            if (temp(x, y, z) >= 900.0F) {
                put(x, y, z, 0, AMBIENT);
            }
            return;
        }
        // Tron light-beam tails are energy walls with a lifetime. Manually placed walls have no
        // lifetime and stay put, while the tail dims to cyan-black and then disappears.
        if (id == Voxels.WALL_ENERGY) {
            int at = idxI(x, y, z);
            int fade = self.life()[at] & 0xFF;
            // Walls saved by an older build have no lifetime but still carry the exact Tron tint.
            // Only those age out; a player-placed energy wall with an inherited colour stays.
            if (fade == 0 && VoxelBlockEntity.tintRgb(self.tint()[at]) == (Voxels.color(Voxels.TRON) & 0xFFFFFF)) {
                fade = TRON_TRAIL_LIFE;
            }
            if (fade > 0) {
                fade--;
                if (fade == 0) {
                    put(x, y, z, 0, AMBIENT);
                    return;
                }
                self.life()[at] = (byte) fade;
                float glow = 0.30F + 0.70F * (fade / (float) TRON_TRAIL_LIFE);
                int c = Voxels.color(Voxels.TRON);
                int r = (int) (((c >> 16) & 0xFF) * glow);
                int g = (int) (((c >> 8) & 0xFF) * glow);
                int b = (int) ((c & 0xFF) * glow);
                setTint(x, y, z, (r << 16) | (g << 8) | b);
            }
            return;
        }
        if (id == Voxels.WALL_VOID) {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                int nid = get(nx, ny, nz);
                if (nid > 0 && nid != Voxels.WALL_VOID) {
                    put(nx, ny, nz, 0, AMBIENT);
                }
            }
        }
    }

    /** Particle-owned pressure (-100..100), read from whichever voxel block holds this cell. */
    private float pressure(int x, int y, int z) {
        if (look(x, y, z) == 3) return cells[lastSlot].press()[idxI(x & snMask, y & snMask, z & snMask)];
        return 0.0F;
    }

    private void setPressure(int x, int y, int z, float v) {
        if (look(x, y, z) == 3) {
            int i = idxI(x & snMask, y & snMask, z & snMask);
            if (Math.abs(cells[lastSlot].press()[i] - v) > 0.5F) cells[lastSlot].bumpColorVersion();
            float nv = clampPressure(v);
            cells[lastSlot].press()[i] = Math.abs(nv) < DENORM ? 0.0F : nv;
        }
    }

    private static float clampPressure(float v) {
        float c = Math.max(-100.0F, Math.min(100.0F, v));
        return Math.abs(c) < DENORM ? 0.0F : c;
    }

    /** How many voxels a liquid has travelled from its source (0 at the source). */
    /** Liquid voxels (this element or any liquid) stacked directly below a cell, up to 8. */
    private int columnHeight(int x, int y, int z, int me) {
        int h = 0;
        for (int d = 1; d <= 8; d++) {
            int nid = get(x, y - d, z);
            if (nid != me && Voxels.kind(nid) != Voxels.K.LIQUID) break;
            h++;
        }
        return h;
    }

    private int sourceDist(int x, int y, int z) {
        if (look(x, y, z) == 3) return cells[lastSlot].src()[idxI(x & snMask, y & snMask, z & snMask)] & 0xFF;
        return 0;
    }

    /** The cell holding these coordinates, creating dust there if it is empty space. */
    private FieldOwner ensure(int x, int y, int z) {
        int st = look(x, y, z);
        if (st == 3) return cells[lastSlot];
        if (st != 1) return null;
        int s = lastSlot;
        // Hard caps (total live fields, creations per game tick) live in the owner's
        // ensureNeighbourField; beyond them this simply aborts (callers handle null).
        FieldOwner created = self.ensureNeighbourField(
                Math.floorDiv(x, sn), Math.floorDiv(y, sn), Math.floorDiv(z, sn));
        if (created == null) {
            state[s] = 2;
            return null;
        }
        cells[s] = created;
        state[s] = 3;
        return created;
    }

    /**
     * Water is deliberately unreliable to conjure: reactions.waterReactionSkipChance (0.75 by
     * default) decides how often a would-be water voxel fizzles. Direct painting uses DustWorld, so
     * survival water buckets are unaffected.
     */
    private boolean skipWaterSpawn() {
        return r != null && r.nextFloat() < simTuning().waterSkipChance;
    }

    private void put(int x, int y, int z, int id, float temp, float pressure, int source) {
        put(x, y, z, id, temp, pressure, source, false);
    }

    private void put(int x, int y, int z, int id, float temp, float pressure, int source,
                     boolean fromReaction) {
        // Clearing an empty cell must NOT create a dust block just to write a zero into it. Explosions
        // and reactions used to leave thousands of empty 16^3 block entities behind that way.
        if (id == Voxels.WATER_ELEMENT && skipWaterSpawn()) return;
        // Reactions create too much lava/steam; only 1 in 3 reaction placements lands.
        if ((id == Voxels.STEAM || id == Voxels.LAVA_ELEMENT) && r != null && r.nextInt(3) != 0) return;
        // Smoke is visually heavy and tends to clot: only half of the would-be smoke lands.
        if (id == Voxels.SMOKE && r != null && r.nextBoolean()) return;
        if (id == 0 && look(x, y, z) != 3) return;
        FieldOwner be = ensure(x, y, z);
        if (be == null) return;
        int lx = Math.floorMod(x, sn), ly = Math.floorMod(y, sn), lz = Math.floorMod(z, sn);
        int i = idxI(lx, ly, lz);
        if (be.isProtectedCell(lx, ly, lz)) return;
        int oldId = be.c()[i];
        be.setCell(i, id);
        writesThisStep++;
        inheritSourceTint(be, i, x, y, z, oldId, id);
        be.t()[i] = temp;
        be.life()[i] = (byte) Voxels.lifeUnits(id);
        be.exposure()[i] = Voxels.isEnergy(id) ? (byte) 6 : (byte) 0;
        be.drops()[i] = 0;
        be.press()[i] = clampPressure(pressure);
        be.src()[i] = (byte) Math.max(0, Math.min(255, source));
        be.bumpSrcVersion();
        be.rainbow()[i] = rainbowState(id, temp, be.press()[i], fromReaction);
        be.anchor()[i] = 0;
        be.vx()[i] = 0.0F; be.vy()[i] = 0.0F; be.vz()[i] = 0.0F;
        be.fallVel()[i] = 0.0F;
        be.fallFrac()[i] = 0.0F;
        be.sim().splashBudget[i] = 0;
        be.heading()[i] = 0;
        be.cameFrom()[i] = 0; // newly placed element: no arrival history
        be.dispFlag()[i] = 0;
        be.touch();
        noteReactionChange(x, y, z, id);
        if (Voxels.isFireElement(id)) notePortalIgnition(be, x, y, z);
        if (PortalManager.isPortal(id) && self.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            PortalManager.registerAuto(sl, be.blockPos(), id);
        }
        be.portalCd()[i] = 0;
        if (be != self) be.wakeFromNeighbour();
        changed = true;
    }

    private void put(int x, int y, int z, int id, float temp) {
        put(x, y, z, id, temp, 0.0F, 0);
    }

    private void put(int x, int y, int z, int id) {
        put(x, y, z, id, Voxels.baseTemp(id));
    }

    /** Reaction products inherit the pressure at the reaction site; that is what makes a blast travel. */
    private void putReact(int x, int y, int z, int id, float temp) {
        put(x, y, z, id, temp, pressure(x, y, z), sourceDist(x, y, z), true);
    }

    /** Change what a voxel is but keep its temperature. */
    private void morph(int x, int y, int z, int id) {
        if (id == Voxels.WATER_ELEMENT && skipWaterSpawn()) return;
        FieldOwner be = ensure(x, y, z);
        if (be == null) return;
        int lx = Math.floorMod(x, sn), ly = Math.floorMod(y, sn), lz = Math.floorMod(z, sn);
        int i = idxI(lx, ly, lz);
        if (be.isProtectedCell(lx, ly, lz)) return;
        int oldId = be.c()[i];
        int oldPressure = Math.round(be.press()[i]);
        int oldSource = be.src()[i] & 0xFF;
        be.setCell(i, id);
        writesThisStep++;
        inheritSourceTint(be, i, x, y, z, oldId, id);
        be.life()[i] = (byte) Voxels.lifeUnits(id);
        be.exposure()[i] = Voxels.isEnergy(id) ? (byte) 6 : (byte) 0;
        // Pressure and source distance belong to the matter, so a phase/reaction keeps both.
        be.press()[i] = clampPressure(oldPressure);
        be.src()[i] = (byte) oldSource;
        // A morph is a phase change or reaction, so it counts as activation for a new rainbow voxel.
        be.rainbow()[i] = rainbowState(id, be.t()[i], be.press()[i], true);
        be.anchor()[i] = 0;
        be.vx()[i] = 0.0F; be.vy()[i] = 0.0F; be.vz()[i] = 0.0F;
        be.fallVel()[i] = 0.0F;
        be.fallFrac()[i] = 0.0F;
        be.sim().splashBudget[i] = 0;
        be.heading()[i] = 0;
        be.cameFrom()[i] = 0; // morphed element: no arrival history
        be.dispFlag()[i] = 0;
        be.portalCd()[i] = 0;
        be.touch();
        noteReactionChange(x, y, z, id);
        if (Voxels.isFireElement(id)) notePortalIgnition(be, x, y, z);
        if (be != self) be.wakeFromNeighbour();
        changed = true;
    }

    /**
     * A loose fire voxel touching a vanilla-glass frame lights the portal too, not just a held fire item.
     * The check is cheap because only fire-type products call it.
     */
    private void notePortalIgnition(FieldOwner be, int x, int y, int z) {
        if (!(be.level() instanceof ServerLevel level)) return;
        BlockPos base = be.blockPos();
        int wx = base.getX() * sn + Math.floorMod(x, sn);
        int wy = base.getY() * sn + Math.floorMod(y, sn);
        int wz = base.getZ() * sn + Math.floorMod(z, sn);
        for (int d = 0; d < 6; d++) {
            BlockPos p = new BlockPos((wx + DX[d]) >> 4, (wy + DY[d]) >> 4, (wz + DZ[d]) >> 4);
            if (!level.isOutsideBuildHeight(p) && level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.GLASS)
                    && OsmiumPortal.ignite(level, p)) {
                level.playSound(null, p, SoundEvents.PORTAL_TRIGGER, SoundSource.BLOCKS, 1.0F, 1.0F);
                return;
            }
        }
    }

    /** Direction of a straight multi-cell move along one axis, or -1 (jumpDown cameFrom stamps). */
    private static int straightDir(int dx, int dy, int dz) {
        if (dy == 0 && dz == 0 && dx != 0) return dirIndex(Integer.signum(dx), 0, 0);
        if (dx == 0 && dz == 0 && dy != 0) return dirIndex(0, Integer.signum(dy), 0);
        if (dx == 0 && dy == 0 && dz != 0) return dirIndex(0, 0, Integer.signum(dz));
        return -1;
    }

    /** @return true when the two cells actually exchanged (false on any refusal). */
    private boolean swap(int x, int y, int z, int tx, int ty, int tz) {
        swapCalls++;
        FieldOwner a = ensure(x, y, z);
        FieldOwner b = ensure(tx, ty, tz);
        if (a == null || b == null) return false;
        int an = a.simN(), bn = b.simN();
        int ax = Math.floorMod(x, an), ay = Math.floorMod(y, an), az = Math.floorMod(z, an);
        int bx = Math.floorMod(tx, bn), by = Math.floorMod(ty, bn), bz = Math.floorMod(tz, bn);
        int i = a.idx(ax, ay, az);
        int j = b.idx(bx, by, bz);
        if (a.isProtectedCell(ax, ay, az)) return false;
        if (b.isProtectedCell(bx, by, bz)) return false;
        short movedId = a.c()[i];
        boolean targetWasEmpty = b.c()[j] == 0;
        // Grav sources are stable wells: ordinary matter must not displace them.
        int movedInt = movedId;
        int targetInt = b.c()[j];
        if (!isGravSource(movedInt) && isGravSource(targetInt)) return false;
        int d = dirIndex(tx - x, ty - y, tz - z);
        // Anti-oscillation (original one-refusal rule): refuse once to step straight back
        // into the empty cell we just left, then clear - the bounce breaks but flow can
        // never jam permanently, because the very next attempt proceeds.
        if (d >= 0 && targetWasEmpty && a.cameFrom()[i] == d + 1) { a.cameFrom()[i] = 0; return false; }

        short tc = b.c()[j]; b.setCell(j, movedId); a.setCell(i, tc);
        writesThisStep++;
        float tt = b.t()[j]; b.t()[j] = a.t()[i]; a.t()[i] = tt;
        byte tl = b.life()[j]; b.life()[j] = a.life()[i]; a.life()[i] = tl;
        byte te = b.exposure()[j]; b.exposure()[j] = a.exposure()[i]; a.exposure()[i] = te;
        byte td = b.drops()[j]; b.drops()[j] = a.drops()[i]; a.drops()[i] = td;
        float tp = b.press()[j]; b.press()[j] = a.press()[i]; a.press()[i] = tp;
        byte ts = b.src()[j]; b.src()[j] = a.src()[i]; a.src()[i] = ts;
        byte tr = b.rainbow()[j]; b.rainbow()[j] = a.rainbow()[i]; a.rainbow()[i] = tr;
        int ti = b.tint()[j]; b.tint()[j] = a.tint()[i]; a.tint()[i] = ti;
        short ta = b.anchor()[j]; b.anchor()[j] = a.anchor()[i]; a.anchor()[i] = ta;
        byte tw = b.wet()[j]; b.wet()[j] = a.wet()[i]; a.wet()[i] = tw;
        byte tq = b.charge()[j]; b.charge()[j] = a.charge()[i]; a.charge()[i] = tq;
        float tf = b.fallVel()[j]; b.fallVel()[j] = a.fallVel()[i]; a.fallVel()[i] = tf;
        float tfr = b.fallFrac()[j]; b.fallFrac()[j] = a.fallFrac()[i]; a.fallFrac()[i] = tfr;
        byte th = b.heading()[j]; b.heading()[j] = a.heading()[i]; a.heading()[i] = th;
        byte tsp = b.sim().splashBudget[j]; b.sim().splashBudget[j] = a.sim().splashBudget[i]; a.sim().splashBudget[i] = tsp;
        byte tpc = b.portalCd()[j]; b.portalCd()[j] = a.portalCd()[i]; a.portalCd()[i] = tpc;
        // A liquid moving into open space is one pixel farther from its source; that distance drives
        // the renderer's shrinking pool edge. Swaps through other matter do not advance the source.
        if (targetWasEmpty && Voxels.kind(movedId) == Voxels.K.LIQUID) {
            b.src()[j] = (byte) Math.min(255, (b.src()[j] & 0xFF) + 1);
            b.bumpSrcVersion();
        } else if (targetWasEmpty && (Voxels.kind(movedId) == Voxels.K.GAS || Voxels.isEnergy(movedId))
                && movedId != Voxels.BIRD && movedId != Voxels.FISH
                && !Voxels.isWormSegment(movedId) && !Voxels.isAntSegment(movedId)) {
            // Reaction gases/energy track travel distance so aging can decay far-travellers faster.
            b.src()[j] = (byte) Math.min(255, (b.src()[j] & 0xFF) + 1);
            b.bumpSrcVersion();
        } else if (!targetWasEmpty && (Voxels.kind(movedId) == Voxels.K.GAS || Voxels.isEnergy(movedId))) {
            // Swapping through other gas used to hand the traveller the destination's low
            // distance, resetting it forever - only the leading edge ever aged out, so the
            // plume piled up behind it. Keep the larger distance on the mover.
            int carried = Math.max(b.src()[j] & 0xFF, a.src()[i] & 0xFF);
            b.src()[j] = (byte) carried;
            b.bumpSrcVersion();
        }
        // Any displacement breaks brush cohesion; the voxel is now settling/flowing on its own.
        if (movedId != 0) b.anchor()[j] = 0;
        if (tc != 0) a.anchor()[i] = 0;
        // Remember the displacement for the velocity colour tint. The displaced voxel knows which way
        // it travelled; when something swaps back into the old cell it gets the opposite vector.
        float mx = tx - x, my = ty - y, mz = tz - z;
        b.vx()[j] = mx; b.vy()[j] = my; b.vz()[j] = mz;
        a.vx()[i] = -mx; a.vy()[i] = -my; a.vz()[i] = -mz;
        // Multi-cell straight jumps (jumpDown) also stamp arrival direction: leaving the
        // destination's previous cameFrom in place later triggers a spurious one-refusal
        // for the next occupant moving the same way.
        int sd = d >= 0 ? d : straightDir(tx - x, ty - y, tz - z);
        if (sd >= 0) {
            b.cameFrom()[j] = (byte) ((sd ^ 1) + 1); // mover at j came from i
            a.cameFrom()[i] = (byte) (sd + 1);       // displaced voxel at i came from j
        }
        // Swap stamps (vx above) are velocity-tint data only and must NOT fold into render
        // offsets: a voxel that swaps +1 then -1 within one step ends at home stamped -1,
        // which the client folded as a real 1-cell excursion every sync (the sawtooth
        // bounce). Only recordMotion net displacements set dispFlag (original semantics).
        b.dispFlag()[j] = 0;
        a.dispFlag()[i] = 0;
        if (reactionNeighboursReady) {
            noteReactionChange(tx, ty, tz, movedId);
            noteReactionChange(x, y, z, tc);
        }
        a.moved()[i] = moveStamp;
        mvX = tx;
        mvY = ty;
        mvZ = tz;
        b.moved()[j] = moveStamp;
        a.touch();
        b.touch();
        if (a != self) a.wakeFromNeighbour();
        if (b != self) b.wakeFromNeighbour();
        changed = true;
        return true;
    }

    /** Same swap as above, but for two cells in this field: no cache lookup, block lookup or wake call. */
    private boolean swapLocal(int x, int y, int z, int tx, int ty, int tz) {
        int i = idxI(x, y, z), j = idxI(tx, ty, tz);
        short movedId = self.c()[i];
        // Grav wells are immovable by swaps (same guard swap() has): without it, swapLocal
        // callers (orbit, catch-up fall, pulls) could displace a grain cell-by-cell.
        if (!isGravSource(movedId) && isGravSource(self.c()[j])) return false;
        boolean targetWasEmpty = self.c()[j] == 0;
        int d = dirIndex(tx - x, ty - y, tz - z);
        // Anti-oscillation (original one-refusal rule, as in swap()): refuse once to step
        // straight back into the empty cell we just left (grav-hauled matter is exempt -
        // the pull must win over churn damping), then clear so flow never jams.
        if (d >= 0 && targetWasEmpty && self.cameFrom()[i] == d + 1 && !gravHeld(i)) {
            self.cameFrom()[i] = 0;
            return false;
        }

        short tc = self.c()[j]; self.setCell(j, movedId); self.setCell(i, tc);
        writesThisStep++;
        float tt = self.t()[j]; self.t()[j] = self.t()[i]; self.t()[i] = tt;
        byte tl = self.life()[j]; self.life()[j] = self.life()[i]; self.life()[i] = tl;
        byte te = self.exposure()[j]; self.exposure()[j] = self.exposure()[i]; self.exposure()[i] = te;
        byte td = self.drops()[j]; self.drops()[j] = self.drops()[i]; self.drops()[i] = td;
        float tp = self.press()[j]; self.press()[j] = self.press()[i]; self.press()[i] = tp;
        byte ts = self.src()[j]; self.src()[j] = self.src()[i]; self.src()[i] = ts;
        byte tr = self.rainbow()[j]; self.rainbow()[j] = self.rainbow()[i]; self.rainbow()[i] = tr;
        int ti = self.tint()[j]; self.tint()[j] = self.tint()[i]; self.tint()[i] = ti;
        short ta = self.anchor()[j]; self.anchor()[j] = self.anchor()[i]; self.anchor()[i] = ta;
        byte tw = self.wet()[j]; self.wet()[j] = self.wet()[i]; self.wet()[i] = tw;
        byte tq = self.charge()[j]; self.charge()[j] = self.charge()[i]; self.charge()[i] = tq;
        float tf = self.fallVel()[j]; self.fallVel()[j] = self.fallVel()[i]; self.fallVel()[i] = tf;
        float tfr = self.fallFrac()[j]; self.fallFrac()[j] = self.fallFrac()[i]; self.fallFrac()[i] = tfr;
        byte th = self.heading()[j]; self.heading()[j] = self.heading()[i]; self.heading()[i] = th;
        byte tsp = splashBudget[j]; splashBudget[j] = splashBudget[i]; splashBudget[i] = tsp;
        byte tpc = self.portalCd()[j]; self.portalCd()[j] = self.portalCd()[i]; self.portalCd()[i] = tpc;
        if (targetWasEmpty && Voxels.kind(movedId) == Voxels.K.LIQUID) {
            self.src()[j] = (byte) Math.min(255, (self.src()[j] & 0xFF) + 1);
            self.bumpSrcVersion();
        } else if (targetWasEmpty && (Voxels.kind(movedId) == Voxels.K.GAS || Voxels.isEnergy(movedId))
                && movedId != Voxels.BIRD && movedId != Voxels.FISH
                && !Voxels.isWormSegment(movedId) && !Voxels.isAntSegment(movedId)) {
            self.src()[j] = (byte) Math.min(255, (self.src()[j] & 0xFF) + 1);
            self.bumpSrcVersion();
        } else if (!targetWasEmpty && (Voxels.kind(movedId) == Voxels.K.GAS || Voxels.isEnergy(movedId))) {
            // Keep the travel distance when swapping through other gas (see swap()).
            int carried = Math.max(self.src()[j] & 0xFF, self.src()[i] & 0xFF);
            self.src()[j] = (byte) carried;
            self.bumpSrcVersion();
        }
        if (movedId != 0) self.anchor()[j] = 0;
        if (tc != 0) self.anchor()[i] = 0;
        float mx = tx - x, my = ty - y, mz = tz - z;
        self.vx()[j] = nz(mx); self.vy()[j] = nz(my); self.vz()[j] = nz(mz);
        self.vx()[i] = nz(-mx); self.vy()[i] = nz(-my); self.vz()[i] = nz(-mz);
        int sd = d >= 0 ? d : straightDir(tx - x, ty - y, tz - z);
        if (sd >= 0) {
            self.cameFrom()[j] = (byte) ((sd ^ 1) + 1);
            self.cameFrom()[i] = (byte) (sd + 1);
        }
        self.dispFlag()[j] = 0;
        self.dispFlag()[i] = 0; // swap stamps never fold (see swap()); recordMotion sets it
        if (reactionNeighboursReady) {
            noteReactionChange(tx, ty, tz, movedId);
            noteReactionChange(x, y, z, tc);
        }
        self.moved()[i] = moveStamp;
        self.moved()[j] = moveStamp;
        self.touch();
        changed = true;
        return true;
    }

    /* ------------------------------------------------------------ stepping */

    public void step(RandomSource rnd) {
        r = rnd;
        if (!beginStepEpoch()) return;
        steppingFull = true;
        changed = false;
        busy = false;
        airBusy = false;
        reactionsThisStep = 0;
        gravMovesThisStep = 0;
        gravParticlesThisStep = 0;
        lightningCellsThisStep = 0;
        nonAir = 0;
        writesThisStep = 0;
        resetCounters();
        Arrays.fill(state, (byte) 0);
        // Occupancy comes from the exact per-cell bitmap: 64 word popcounts instead of 4096 reads.
        // The layer walk itself keeps its original hashed order, which the physics is tuned around.
        int occupied = 0;
        for (long w : self.occupancy()) occupied += Long.bitCount(w);
        nonAir = occupied;
        if (occupied == 0) return;
        if (self.gravCount() > 0) {
            nextGravGen();       // each GRAV cluster pulls once per step
            buildGravLists();    // cluster GRAV sources so one orb pulls from its centre
        }
        updatePoweredLeds();
        // Pressure diffusion is O(4096 * 6) per block, but the interval is config-only so players can
        // trade responsiveness for load without an in-game slider. All of these switches are read from
        // one reload-time snapshot instead of NightConfig inside every voxel loop.
        SimTuning tuning = simTuning();
        com.powdercraft.PerfProbe.begin();
        if (pressureCounter++ % tuning.pressureInterval == 0 && anyPressure()) pressureStep();
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.PRESSURE);
        com.powdercraft.PerfProbe.begin();
        if (tuning.airSimulation && airCounter++ % tuning.airInterval == 0) airStep();
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.AIR);
        // liquidPressureSolve() dropped: its velocity output lost its only consumer (the spread
        // velocity hint), leaving its oscillating pressure writes flipping spread gates at step
        // rate on settled pools (dense liquids bounce worst - gravity seeding scales with weight).
        // Particle pressure itself is still diffused by pressureStep() above.
        // Only one stripe of each layer runs per step; the phase rotates so every voxel is still
        // visited once per stride. This is the single biggest server-side saving for large fields.
        simStride = tuning.simStride;
        simPhase = stepCounter++ % simStride;
        layerStart = r.nextInt(sn * sn);
        buildMovementGroups();
        // GRAV runs FIRST, before ordinary movement: the pull pass marks every voxel in the
        // well's pull cube as grav-held, so fast-falling matter cannot outrun the well, fall
        // through it and shoot out the far side before the pull ever sees it. Held voxels also
        // stop resting on the GRAV core like a solid floor; the pull itself does the work.
        com.powdercraft.PerfProbe.begin();
        if (gravTuning().enabled) {
            orbitStep();
            gravityPostPasses();
            gravSurfaceMixStep();
        }
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.GRAV);
        com.powdercraft.PerfProbe.begin();
        for (int y = 0; y < sn; y++) layer(y, false, tuning);
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.LAYER_DOWN);
        com.powdercraft.PerfProbe.begin();
        for (int y = sn - 1; y >= 0; y--) layer(y, true, tuning);
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.LAYER_UP);
        // Margolus block-gravity pass: the partition shifts every pass, heavier voxels sink.
        com.powdercraft.PerfProbe.begin();
        margolusParity ^= 1;
        margolusPass(margolusParity);
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.MARGOLUS);
        stepAboveNeighbourIfConnected();
        flushCounters();
        if (changed) busy = true;
    }

    /**
     * Movement-only pass. Extra speed passes use this instead of {@link #step}: matter moves the
     * same distance, but reactions, heat, spreading and anchor decay do not run again, so raising
     * the speed sliders cannot erode or flatten the stream.
     */
    public void stepMotion(RandomSource rnd) {
        r = rnd;
        if (!beginStepEpoch()) return;
        steppingFull = false;
        changed = false;
        busy = false;
        airBusy = false;
        writesThisStep = 0;
        resetCounters();
        Arrays.fill(state, (byte) 0);
        int occupied = 0;
        for (long w : self.occupancy()) occupied += Long.bitCount(w);
        if (occupied == 0) return;
        updatePoweredLeds();
        SimTuning tuning = simTuning();
        simStride = tuning.simStride;
        simPhase = stepCounter++ % simStride;
        layerStart = r.nextInt(sn * sn);
        buildMovementGroups();
        movementOnly = true;
        try {
            com.powdercraft.PerfProbe.begin();
            for (int y = 0; y < sn; y++) layer(y, false, tuning);
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.LAYER_DOWN);
            com.powdercraft.PerfProbe.begin();
            for (int y = sn - 1; y >= 0; y--) layer(y, true, tuning);
            com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.LAYER_UP);
        } finally {
            movementOnly = false;
        }
        com.powdercraft.PerfProbe.begin();
        margolusParity ^= 1;
        margolusPass(margolusParity);
        com.powdercraft.PerfProbe.end(com.powdercraft.PerfProbe.MARGOLUS);
        stepAboveNeighbourIfConnected();
        flushCounters();
        if (changed) busy = true;
    }

    /**
     * True when this field is completely packed with one non-reactive element at ambient
     * temperature AND genuinely unable to do useful work: no stored fall velocity, no pressure
     * work, no active air motion, and no open face through which a particle could leave.
     * The tick path uses it (with "nothing changed last step") to skip every pass, so a
     * settled pile sleeps until it is painted, heated, woken or a boundary opens.
     */
    public boolean settledFullField() {
        if (self.gravCount() != 0 || self.occupiedCount() != self.c().length) return false;
        float amb = PowderConfig.ambientTemp();
        float ambP = PowderConfig.AMBIENT_PRESSURE.get().floatValue();
        int first = -1;
        for (int i = 0; i < self.c().length; i++) {
            int id = self.c()[i];
            if (id == 0) return false;
            if (Voxels.kind(id) == Voxels.K.GAS || isGravSource(id) || isReactiveStatic(id)) return false;
            if (first < 0) first = id;
            else if (id != first) return false;
            if (Math.abs(self.t()[i] - amb) > 8.0F) return false;   // hot/cold: chemistry must keep running
            // Stored movement state would be silently discarded by sleeping.
            if (self.fallVel()[i] != 0.0F || self.fallFrac()[i] != 0.0F) return false;
            if (self.press()[i] != 0.0F) return false;               // pressure solver still has work
        }
        // Active air movement (pressure offset or wind) keeps the field awake.
        for (int ch = 0; ch < Math.min(4, self.air().length); ch++) {
            for (float v : self.air()[ch]) {
                if (ch == 0 ? Math.abs(v - ambP) > 0.01F : v != 0.0F) return false;
            }
        }
        return boundariesClosed();
    }

    /**
     * Conservative mixed-field settled test: every voxel is inert (cannot react at all), not a
     * gas or a well, with no stored motion, pressure or cohesion and at ambient temperature; no
     * air motion; and no particle can leave through a boundary. Empty cells are allowed because
     * the caller additionally requires many consecutive write-free steps.
     */
    public boolean settledMixedField() {
        if (self.gravCount() != 0 || self.gravitonCount() != 0) return false;
        float amb = PowderConfig.ambientTemp();
        float ambP = PowderConfig.AMBIENT_PRESSURE.get().floatValue();
        for (int i = 0; i < self.c().length; i++) {
            int id = self.c()[i];
            if (id == 0) continue;
            if (id >= CAN_REACT.length || CAN_REACT[id]) return false; // contact chemistry could fire
            if (Voxels.kind(id) == Voxels.K.GAS) return false;         // gases drift
            if (isGravSource(id) || isReactiveStatic(id)) return false;
            if (Math.abs(self.t()[i] - amb) > 8.0F) return false;        // thermal activity
            if (self.fallVel()[i] != 0.0F || self.fallFrac()[i] != 0.0F) return false; // stored motion
            if (self.press()[i] != 0.0F) return false;                   // pressure work
            if (self.anchor()[i] != 0) return false;                     // pending cohesion
        }
        for (int ch = 0; ch < Math.min(4, self.air().length); ch++) {
            for (float v : self.air()[ch]) {
                if (ch == 0 ? Math.abs(v - ambP) > 0.01F : v != 0.0F) return false;
            }
        }
        return boundariesClosed();
    }

    /**
     * True when no particle can leave through a block boundary: for every occupied cell on a
     * face of this field, the neighbour across that face is a solid block or a voxel cell with
     * no empty and no lighter matter. Diagonal escapes need two faces open, so the face test
     * covers them too.
     */
    private boolean boundariesClosed() {
        Level lv = self.level();
        if (lv == null) return false;
        BlockPos base = self.blockPos();
        int n = sn;
        for (int d = 0; d < 6; d++) {
            BlockPos np = base.offset(DX[d], DY[d], DZ[d]);
            FieldOwner nv = lv.getBlockEntity(np) instanceof FieldOwner v ? v : null;
            if (nv == null) {
                BlockState bs = lv.getBlockState(np);
                if ((bs.isAir() || bs.canBeReplaced()) && faceHasOccupied(d)) return false;
                continue; // solid block: closed
            }
            if (nv.sealed()) continue;
            int nn = nv.simN();
            // Different field sizes: the facing planes do not line up - be conservative.
            if (nn != n) return false;
            int axis = d / 2;
            int ourLayer = (d & 1) == 0 ? n - 1 : 0;
            int nLayer = (d & 1) == 0 ? 0 : nn - 1;
            for (int u = 0; u < n; u++) {
                for (int v = 0; v < n; v++) {
                    int ox = axis == 0 ? ourLayer : u;
                    int oy = axis == 1 ? ourLayer : (axis == 0 ? u : v);
                    int oz = axis == 2 ? ourLayer : v;
                    int oid = self.c()[ox + n * (oy + n * oz)];
                    if (oid == 0) continue;
                    int nx = axis == 0 ? nLayer : u;
                    int ny = axis == 1 ? nLayer : (axis == 0 ? u : v);
                    int nz = axis == 2 ? nLayer : v;
                    int nid = nv.c()[nx + nn * (ny + nn * nz)];
                    if (nid == 0) return false;                          // empty: we could move in
                    if (Voxels.sinkWeight(nid) < Voxels.sinkWeight(oid)) return false; // lighter: we could sink
                }
            }
        }
        return true;
    }

    /** Whether this field's face in direction d has any occupied cell. */
    private boolean faceHasOccupied(int d) {
        int axis = d / 2;
        int layer = (d & 1) == 0 ? sn - 1 : 0;
        for (int u = 0; u < sn; u++) {
            for (int v = 0; v < sn; v++) {
                int x = axis == 0 ? layer : u;
                int y = axis == 1 ? layer : (axis == 0 ? u : v);
                int z = axis == 2 ? layer : v;
                if (self.c()[x + sn * (y + sn * z)] != 0) return true;
            }
        }
        return false;
    }

    public void setMoveStamp(byte stamp) {
        moveStamp = stamp == 0 ? 1 : stamp;
    }

    /** Epoch (game tick * 64 + pass) this field's movement data belongs to. */
    public long passEpoch = -1L;

    /** Last epoch this sim actually stepped (double-step guard for dependency ordering). */
    private long lastStepEpoch = Long.MIN_VALUE;
    /** True while this sim is running a full chemistry pass (vs movement-only). */
    private boolean steppingFull;

    /** Claims this pass epoch; false when this sim already stepped under it. */
    private boolean beginStepEpoch() {
        if (passEpoch == lastStepEpoch) return false;
        lastStepEpoch = passEpoch;
        return true;
    }

    public void setMoveEpoch(long epoch) {
        passEpoch = epoch;
    }

    /** Clears the per-step diagnostic counters. */
    private void resetCounters() {
        layerVisits = 0;
        fallPowder = 0;
        fallLiquid = 0;
        spreadAttempts = 0;
        reactionAttempts = 0;
        swapCalls = 0;
        capHits = 0;
        fallCellsPowder = 0;
        fallCellsLiquid = 0;
        moveRequested = 0;
        moveAfterColumn = 0;
        moveAccepted = 0;
        moveBlocked = 0;
        moveColumnLimited = 0;
        liquidRequested = 0;
        liquidEmptySteps = 0;
        liquidDispStops = 0;
        liquidCollisionStops = 0;
    }

    /** Pushes this step's counters into PerfProbe (averaged per step over the 30 s window). */
    private void flushCounters() {
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_LAYER, layerVisits);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_FALL_POWDER, fallPowder);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_FALL_LIQUID, fallLiquid);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_SPREAD, spreadAttempts);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_REACT, reactionAttempts);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_SWAP, swapCalls);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_CAP, capHits);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_CELLS_POWDER, fallCellsPowder);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_CELLS_LIQUID, fallCellsLiquid);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_REQ_CELLS, moveRequested);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_COL_CELLS, moveAfterColumn);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_ACC_CELLS, moveAccepted);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_BLOCKED, moveBlocked);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_COL_LIMIT, moveColumnLimited);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_LIQ_REQ, liquidRequested);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_LIQ_EMPTY, liquidEmptySteps);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_LIQ_DISP, liquidDispStops);
        com.powdercraft.PerfProbe.count(com.powdercraft.PerfProbe.CNT_LIQ_BLOCK, liquidCollisionStops);
        com.powdercraft.PerfProbe.countStep();
    }


    private float clampVel(float v) {
        v = Math.max(-2.5F, Math.min(2.5F, v));
        return Math.abs(v) < DENORM ? 0.0F : v;
    }


    /**
     * Pressure is a particle property: it diffuses between touching voxels, bleeds into the vacuum and
     * rises where matter is hot. High pressure makes a voxel shove outward; low pressure pulls its
     * neighbours into a clump. This runs before movement so the current frame reacts to its own field.
     */

    /** True if any voxel carries nonzero pressure (gate for the 4096x6 diffusion pass). */
    private boolean anyPressure() {
        for (float p : self.press()) if (p != 0.0F) return true;
        return false;
    }

    private void pressureStep() {
        boolean active = false;
        for (int y = 0; y < sn; y++) {
            for (int z = 0; z < sn; z++) {
                for (int x = 0; x < sn; x++) {
                    int at = idxI(x, y, z);
                    int id = self.c()[at];
                    if (id == 0) continue;
                    float p = self.press()[at];
                    float t = self.t()[at];
                    Voxels.K kind = Voxels.kind(id);
                    float sum = 0.0F;
                    int n = 0;
                    for (int d = 0; d < 6; d++) {
                        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                        if (nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn) {
                            int ni = idxI(nx, ny, nz);
                            if (self.c()[ni] <= 0) continue;
                            sum += self.press()[ni];
                            n++;
                        } else {
                            if (get(nx, ny, nz) <= 0) continue;
                            sum += pressure(nx, ny, nz);
                            n++;
                        }
                    }
                    float next = n > 0 ? p + ((sum / n) - p) * 0.24F : p * 0.90F;
                    // Hot matter generates pressure; cold matter slowly consumes it (condensation).
                    if (t > 120.0F) next += Math.min(2.0F, (t - 120.0F) * 0.008F);
                    else if (t < 0.0F) next -= Math.min(0.5F, -t * 0.004F);
                    // Hydrostatic pressure: liquids under a column feel weight from above.
                    if (kind == Voxels.K.LIQUID) {
                        int above = get(x, y + 1, z);
                        if (above > 0 && Voxels.kind(above) == Voxels.K.LIQUID) {
                            // Enforce the hydrostatic law p = p_above + rho*g*h instead of a weak
                            // hint: rho comes from the element's density, h is one voxel.
                            float aboveP = pressure(x, y + 1, z);
                            float rho = Math.max(0.15F, Voxels.density(id) / 16.0F);
                            next = Math.max(next, aboveP + rho);
                        }
                        // Water equalizes toward nearby open space: slight lateral push when under pressure.
                        if (n < 6 && next > 1.0F) next += 0.02F * (6 - n);
                    }
                    next = clampPressure(next);
                    if (Math.abs(next) < DENORM) next = 0.0F;
                    // Settled ambient liquids should not keep a block awake because of microscopic pressure drift.
                    boolean settledLiquid = (kind == Voxels.K.LIQUID) && t > -5.0F && t < 80.0F && Math.abs(next) < 0.12F;
                    if (settledLiquid) next = 0.0F;
                    float change = Math.abs(next - p);
                    if (change > 0.01F) {
                        self.press()[at] = next;
                        self.bumpColorVersion();
                        if (change > 0.03F) active = true;
                    } else if (p != 0.0F && next == 0.0F) {
                        self.press()[at] = 0.0F;
                    }
                    if (activateRainbow(self, at, id, self.t()[at], self.press()[at])) active = true;
                }
            }
        }
        if (active) airBusy = true;
    }

    private void layer(int y, boolean gasPass, SimTuning tuning) {
        GravTuning gt = gravTuning();
        int plane = sn * sn;
        long[] occ = self.occupancy();
        long[] gas = self.gasOcc();
        short[] cellArr = self.c();
        byte[] movedArr = self.moved();
        // Empty-plane skip (CORRECT strided version): a Y-plane's cells are one row per z
        // (row start = y*sn + z*sn*sn), NOT a contiguous block. Test each row's occupancy
        // words; gas pass checks gasOcc, solid pass checks occupancy&~gasOcc. Planes with
        // no relevant cells return after ~sn word reads instead of sn*sn iterations.
        {
            long any = 0L;
            for (int z = 0; z < sn && any == 0L; z++) {
                int rowStart = y * sn + z * plane;
                int w0 = rowStart >> 6;
                int w1 = (rowStart + sn - 1) >> 6;
                for (int w = w0; w <= w1 && w < occ.length; w++) {
                    any |= gasPass ? gas[w] : (occ[w] & ~gas[w]);
                }
            }
            if (any == 0L) return;
        }
        // One shared start: the stripe scheduled this step is the same set of columns in every
        // Y plane, so a column is either fully scheduled or not at all.
        int start = layerStart;
        boolean fast16 = sn == 16;
        int stripePos = 0; // i % simStride, maintained incrementally (no per-cell modulo)
        for (int i = 0; i < plane; i++) {
            boolean scheduled = stripePos == simPhase;
            if (++stripePos >= simStride) stripePos = 0;
            int x, z, at;
            if (fast16) {
                // Pow2 plane: mask instead of %/divisions, precomputed column tables.
                int k = (start + i * 37) & 255;
                x = COL16_X[k]; z = COL16_Z[k];
                at = COL16_BASE[k] + (y << 4);
            } else {
                int k = (start + i * 37) % plane;
                x = k % sn; z = k / sn;
                at = idxI(x, y, z);
            }
            int id = cellArr[at];
            if (id == 0) continue;
            layerVisits++;
            boolean slSample = (layerVisits & SL_MASK) == 0; // 1 in 512 voxels
            Voxels.K kind = Voxels.kind(id);
            predExamined++;
            if ((layerVisits & PRED_MASK) == 0) predicateProbe(id, kind, x, y, z, at);
            if ((kind == Voxels.K.GAS) != gasPass) continue;
            if (movedArr[at] == moveStamp) continue;
            // Only the scheduled stripe runs the full rule set. Every other loose voxel still
            // takes its straight-down move: if a falling voxel moves while the ones above it are
            // frozen, a plume shears into detached horizontal sheets of material.
            if (!movementOnly && !scheduled) {
                catchUpMove(id, kind, x, y, z, at);
                continue;
            }
            if (id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT || id == Voxels.ACID || id == Voxels.VOID
                    || id == Voxels.PLUTONIUM || id == Voxels.URANIUM || id == Voxels.POLONIUM
                    || id == Voxels.THORIUM || id == Voxels.FALLOUT || id == Voxels.HEATER
                    || Voxels.ignite(id) > 0) {
                busy = true;
            }

            curX = x; curY = y; curZ = z;
            if (Voxels.isWall(id)) {
                if (!movementOnly) {
                    if (id == Voxels.WALL_HEAT) heat(id, x, y, z, tuning);
                    handleWall(id, x, y, z);
                }
                continue;
            }
            if (!movementOnly) {
            long slTp = slSample ? System.nanoTime() : 0L;
            heat(id, x, y, z, tuning);
            if (slSample) { long now = System.nanoTime(); slHeatNs += now - slTp; slHeatN++; slTp = now; }
            if ((stepCounter & 7) == 0 || isWaterLike(id) || self.charge()[at] != 0 || self.wet()[at] != 0) {
                if (r.nextInt(isWaterLike(id) ? 4 : 10) == 0) tickWetCharge(id, x, y, z, at);
            }
            // Event-driven Mekanism handoff: fire/lava/top up a nearby evaporation plant, and steam
            // near a condenser is returned to the plant as water. Sampled rarely so a packed field
            // never scans the whole device radius every voxel every tick.
            if (self.level() instanceof ServerLevel steamLevel && r.nextInt(120) == 0) {
                BlockPos steamPos = self.blockPos();
                if (id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT || id == Voxels.HEATER) {
                    try { SteamLoop.heat(steamLevel, steamPos, false); } catch (Throwable ignored) {}
                } else if (id == Voxels.STEAM
                        && r.nextFloat() < tuning.steamCondenseChance) {
                    try { SteamLoop.condense(steamLevel, steamPos); } catch (Throwable ignored) {}
                }
            }
            // Portals are frozen in place (no gravity, no generic chemistry) but their exit/frame
            // faces still need recolouring every step, so handle them outside the reaction gate.
            if (PortalManager.isPortal(id)) {
                reactionNeighboursReady = false;
                portalBehavior(id, x, y, z);
                continue;
            }
            // Hot matter pumps pressure smoothly; no random gust noise so flow stays box-stable.
            if (id == Voxels.FLAME) {
                addPressure(x, y, z, 0.20F);
                addWind(x, y, z, 0.0F, 0.18F, 0.0F);
            } else if (id == Voxels.LAVA_ELEMENT) {
                addPressure(x, y, z, 0.10F);
                addWind(x, y, z, 0.0F, 0.05F, 0.0F);
            } else if (id == Voxels.STEAM) {
                addPressure(x, y, z, 0.05F);
                addWind(x, y, z, 0.0F, 0.04F, 0.0F);
            } else if (id == Voxels.SMOKE) {
                addPressure(x, y, z, 0.03F);
            }
            // Pull before reactions so gas gravitons cannot return early and skip their magnet field.
            if (isGravSource(id) && gt.enabled) {
                int cl = gravCluster[at];
                if (cl >= 0 && cl < gravClusterDoneStamp.length
                        && gravClusterDoneStamp[cl] != gravClusterDoneGen) {
                    gravClusterDoneStamp[cl] = gravClusterDoneGen;
                    reactionNeighboursReady = false;
                    int gx = gravClusterCentroid[cl * 3];
                    int gy = gravClusterCentroid[cl * 3 + 1];
                    int gz = gravClusterCentroid[cl * 3 + 2];
                    prepareWell(cl);
                    if (gt.newtonian) gravityAttract(gx, gy, gz);
                    else gravityAttractSimple(gx, gy, gz);
                }
                busy = true;
            }
            reactionAttempts++;
            if (phase(id, at, tuning)) { if (slSample) { slReactNs += System.nanoTime() - slTp; slReactN++; } continue; }
            int budget = tuning.maxReactions;
            // Locality gate (kinetic Monte Carlo): a cell that neither moved nor neighbours a
            // mover this step has no new contact - it can only hit pure-chance reactions
            // (rust, slow decay). Those run at half cadence; contact chemistry needs a changed
            // neighbour and is unaffected. Out-of-field neighbours count as dirty (cross-field
            // chemistry lives at the seams).
            boolean quiet = self.moved()[at] != moveStamp;
            if (quiet) {
                for (int dd = 0; dd < 6; dd++) {
                    int nx = x + DX[dd], ny = y + DY[dd], nz = z + DZ[dd];
                    if (nx < 0 || nx >= sn || ny < 0 || ny >= sn || nz < 0 || nz >= sn
                            || self.moved()[idxI(nx, ny, nz)] == moveStamp) { quiet = false; break; }
                }
            }
            boolean rxDue = !quiet || gravHeld(at) || (((x * 73856093) ^ (y * 19349663) ^ (z * 83492791)) & 1) == 0;
            // Tron must never be budget-starved: a skipped reaction step drops it into generic gas
            // drift, which makes the cycle wander off and "leak" out of its lane.
            int effectiveBudget = gravHeld(at) ? budget * 2 : budget;
            if (CAN_REACT[id] && rxDue && (id == Voxels.TRON || budget == 0 || reactionsThisStep < effectiveBudget)) {
                if (react(id, x, y, z)) {
                    reactionsThisStep++;
                    sparkReaction(id, x, y, z);
                    reactionSparkByproduct(id, x, y, z);
                    universalReactionDrop(id, x, y, z);
                    if (slSample) { slReactNs += System.nanoTime() - slTp; slReactN++; }
                    continue;
                }
            }
            if (slSample) { slReactNs += System.nanoTime() - slTp; slReactN++; }
            }
            if (slSample) slTp2 = System.nanoTime();
            // VOID / CLNE handled as static in react; still keep busy
            if (kind == Voxels.K.POWDER) {
                // Gels stick to the first surface they touch: once attached they have no gravity.
                if (Voxels.isGel(id) && gelHeld(x, y, z)) continue;
                // Sticky gels hold whatever is painted onto them, so a voxel on a gel-coated
                // wall stays put instead of dropping.
                if (stuckToAdhesive(x, y, z)) continue;
                // Rope is a tether line like a vanilla lead: it stays where it is drawn instead of
                // falling as a powder. Erase it to remove it. A plank deck stays while it is part of
                // a span touching a post, rope or solid; a lone plank still falls.
                if (id == Voxels.ROPE) continue;
                if (id == Voxels.BRIDGE_PLANK && plankHeld(x, y, z)) continue;
                if (Voxels.motionAllowed() && tuning.airSimulation && !gravHeld(at) && push(id, x, y, z)) { if (slSample) mvMark(MV_PUSH); continue; }
                if (slSample) mvMark(MV_PUSH);
                if (movementOnly) {
                    if (anchor(x, y, z) > 8) { if (slSample) mvMark(MV_ANCHOR); continue; }
                } else if (anchored(id, x, y, z)) {
                    tickAnchor(id, x, y, z);
                    if (slSample) mvMark(MV_ANCHOR);
                    continue;
                }
                if (slSample) mvMark(MV_ANCHOR);
                // Sawdust trapped below the surface bobs upward by displacing the water above it.
                if (id == Voxels.SAWDUST && get(x, y + 1, z) == Voxels.WATER_ELEMENT) {
                    swap(x, y, z, x, y + 1, z);
                    continue;
                }
                // Powder Toy velocity accumulation: weight decides how far a particle drops per tick
                int term = gt.enabled && !gravHeld(at) ? Voxels.fallSteps(id) : 0;
                if (term == 0 && gravHeld(at)) { setFallVel(x, y, z, 0.0F); setFallFrac(x, y, z, 0.0F); }
                // Individual-particle movement: every grain carries its own velocity and falls
                // on its own. No blob velocity averaging and no group-synchronized displacement.
                int steps = term > 0 ? acceleratedSteps(at, term, false) * fallScale : 0;
                moveRequested += steps;
                moveAfterColumn += steps;
                if (steps >= Voxels.looseStepCap()) capHits++;
                if (slSample) mvMark(MV_PROPS);
                int cx = x, cy = y, cz = z;
                boolean blocked = false;
                int s = 0;
                while (s < steps) {
                    fallPowder++;
                    // Verified-empty space is crossed in one swap: occupancy proves every cell
                    // in the run empty, so no collision test or swap happens per cell.
                    int run = emptyRunBelow(cx, cy, cz, steps - s);
                    if (run > 0 && jumpDown(id, cx, cy, cz, run)) {
                        cy -= run;
                        s += run;
                        continue;
                    }
                    if (!fall(id, cx, cy, cz) || mvY != cy - 1) { blocked = true; break; }
                    // Liquid drag: if the grain swapped places with liquid, it sinks no further this tick.
                    int displaced = get(cx, cy, cz);
                    if (displaced > 0 && Voxels.kind(displaced) == Voxels.K.LIQUID) break;
                    cx = mvX;
                    cy = mvY;
                    cz = mvZ;
                    s++;
                }
                if (blocked) moveBlocked++;
                if (blocked) {
                    // Keep velocity when the blocker is part of the same falling body: only a
                    // real landing should reset it, or a body re-ramps every pass forever.
                    if (get(cx, cy - 1, cz) != id) {
                        if (landedOnStatic(cx, cy, cz)) setFallVel(cx, cy, cz, 0.0F);
                        setFallFrac(cx, cy, cz, 0.0F);
                    }
                }
                fallCellsPowder += y - cy;
                moveAccepted += y - cy;
                recordMotion(cx, cy, cz, cx - x, cy - y, cz - z);
                if (slSample) mvMark(MV_FALL);
            } else if (kind == Voxels.K.LIQUID) {
                // Liquids break grass/plants on contact.
                if (!movementOnly) for (int d = 0; d < 6; d++) {
                    int nid = nget(x, y, z, d);
                    if (nid == Voxels.PLANT || nid == Voxels.VINE) {
                        put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                        busy = true;
                    }
                }
                // Gels: the first voxel on a surface seeds a plane normal; the sheet inherits
                // it, so gravity is oriented into the wall and the gel spreads in that plane.
                if (Voxels.isGel(id)) {
                    if (gelHeld(x, y, z)) {
                        if (!movementOnly && id == Voxels.REFLECTION_GEL) gelSpread(x, y, z);
                        continue;
                    }
                    // Not attached yet: the mirror gel is pulled toward a nearby surface so it
                    // can coat a wall from a distance. Other gels keep the shape you drew.
                    if (!movementOnly && id == Voxels.REFLECTION_GEL && r.nextInt(2) == 0) {
                        int d = gelSurfaceDir(x, y, z, 4);
                        if (d >= 0) {
                            int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                            int there = get(tx, ty, tz);
                            if (there == 0 || Voxels.kind(there) == Voxels.K.GAS) {
                                swap(x, y, z, tx, ty, tz);
                                recordMotion(tx, ty, tz, DX[d], DY[d], DZ[d]);
                                continue;
                            }
                        }
                    }
                }
                if (stuckToAdhesive(x, y, z)) continue;
                if (Voxels.motionAllowed() && tuning.airSimulation && !gravHeld(at) && push(id, x, y, z)) { if (slSample) mvMark(MV_PUSH); continue; }
                if (slSample) mvMark(MV_PUSH);
                if (movementOnly) {
                    if (anchor(x, y, z) > 8) { if (slSample) mvMark(MV_ANCHOR); continue; }
                } else if (anchored(id, x, y, z)) {
                    tickAnchor(id, x, y, z);
                    if (slSample) mvMark(MV_ANCHOR);
                    continue;
                }
                if (slSample) mvMark(MV_ANCHOR);
                // heavy liquids plunge (mercury, lava), light ones ooze (oil, diesel)
                // Held liquids do not fall: ungated fall let velocity spool to terminal while GRAV
                // hauled the voxel upward, so gravity outran the pull and matter just rained back.
                boolean heldNow = gravHeld(at);
                int lterm = gt.enabled && !heldNow ? Voxels.fallSteps(id) : 0;
                if (heldNow) { setFallVel(x, y, z, 0.0F); setFallFrac(x, y, z, 0.0F); }
                if (!heldNow && Voxels.motionAllowed() && (id == Voxels.LAVA_ELEMENT || Voxels.isMoltenMetal(id))) {
                    lterm = Math.max(lterm + 2, 4);
                }
                // Liquids move as individual particles too: each voxel keeps its own velocity.
                int lsteps = lterm > 0 ? acceleratedSteps(at, lterm, true) * fallScale : 0;
                moveRequested += lsteps;
                liquidRequested += lsteps;
                moveAfterColumn += lsteps;
                if (lsteps >= Voxels.looseStepCap()) capHits++;
                if (slSample) mvMark(MV_PROPS);
                boolean fell = false;
                boolean lblocked = false;
                int cx = x, cy = y, cz = z;
                int ls = 0;
                while (ls < lsteps) {
                    fallLiquid++;
                    int run = emptyRunBelow(cx, cy, cz, lsteps - ls);
                    if (run > 0 && jumpDown(id, cx, cy, cz, run)) {
                        cy -= run;
                        ls += run;
                        fell = true;
                        liquidEmptySteps += run;
                        continue;
                    }
                    // Keep the source cell: after the swap the destination holds the moving
                    // liquid itself, so testing it always saw "liquid" and stopped every plunge
                    // after one cell. The displaced material sits in the source cell.
                    int sx = cx, sy = cy, sz = cz;
                    if (!fall(id, cx, cy, cz) || mvY != cy - 1) { lblocked = true; break; }
                    fell = true;
                    cx = mvX;
                    cy = mvY;
                    cz = mvZ;
                    ls++;
                    // Liquid drag (same rule powders already had): once we've displaced another
                    // liquid we're inside a viscous body - one swap per step, not a multi-cell
                    // plunge through it. In air the full accelerated fall still applies. A much
                    // lighter liquid is not a viscosity wall: dense liquids keep plunging
                    // through light ones, while close densities still stop after one swap.
                    int displaced = get(sx, sy, sz);
                    if (displaced > 0 && Voxels.kind(displaced) == Voxels.K.LIQUID
                            && Voxels.sinkWeight(id) - Voxels.sinkWeight(displaced) < 30) {
                        liquidDispStops++;
                        break;
                    }
                }
                if (lblocked) { liquidCollisionStops++; moveBlocked++; }
                if (lblocked) {
                    // Impact splash: convert the downward velocity of a real collision into a
                    // short sideways budget. A voxel that is merely resting (supported below)
                    // never refills it, so a settled puddle cannot keep splashing.
                    float impactVel = getFallVel(cx, cy, cz);
                    if (impactVel >= 8.0F && (ls > 0 || !hasSupportBelow(id, cx, cy, cz))) {
                        int splash = Math.min(1, (int) (impactVel / 8.0F));
                        if (splash > splashAt(cx, cy, cz)) setSplash(cx, cy, cz, splash);
                    }
                    // Same cohesion rule as powders: a blocker of the same element is part of
                    // the falling body, not a landing.
                    if (get(cx, cy - 1, cz) != id) {
                        if (landedOnStatic(cx, cy, cz)) setFallVel(cx, cy, cz, 0.0F);
                        // Supported by own kind: damp velocity, don't plunge (factor 0.5 at smoothness
                        // 100%, 0 at 0% = instant stop, 1.0 at 200% = keep full velocity with the body).
                        else setFallVel(cx, cy, cz, getFallVel(cx, cy, cz) * Math.max(0.0F, Math.min(1.0F, 0.5F * Voxels.motionSmoothness())));
                        setFallFrac(cx, cy, cz, 0.0F);
                    }
                }
                fallCellsLiquid += y - cy;
                moveAccepted += y - cy;
                recordMotion(cx, cy, cz, cx - x, cy - y, cz - z);
                if (slSample) mvMark(MV_FALL);
                // Note: diagonal deformation while falling was removed because it detached
                // exposed liquid voxels from falling columns and created holes/fragmentation.
                boolean splashed = false;
                if (!fell) {
                    // Impact splash first: spend at most one checked sideways cell, then halve
                    // whatever is left. Ordinary spreading runs when the splash could not move.
                    int budget = splashAt(x, y, z);
                    if (budget > 0) {
                        splashed = splashStep(id, x, y, z);
                        int sx = splashed ? mvX : x, sy = splashed ? mvY : y, sz = splashed ? mvZ : z;
                        setSplash(sx, sy, sz, budget >> 1);
                    }
                    // Liquid spread speed slider: 0 = no sideways spreading. Above 100% the voxel
                    // chains extra spread attempts, each continuing from where it actually landed
                    // (the old repeated calls at the origin cell mostly no-opped once it moved).
                    // Airborne liquid may spread sideways only from an exposed surface voxel -
                    // the interior of a falling column keeps falling straight, while its surface
                    // drips, spreads and deforms around obstacles instead of pancaking into layers.
                    float lss = tuning.liquidSpread;
                    if (!splashed && lss > 0.0F && !gravHeld(at) && exposedSide(x, y, z)) {
                        // Do not spread sideways while airborne or resting on a falling liquid column;
                        // doing so pancakes falling 3D globs into flat horizontal sheets in mid-air.
                        int belowSpread = get(x, y - 1, z);
                        boolean airborneLiquid = belowSpread == 0
                                || (belowSpread > 0 && Voxels.kind(belowSpread) == Voxels.K.GAS)
                                || (belowSpread == id && getFallVel(x, y - 1, z) > 0.5F);
                        if (!airborneLiquid) {
                        int attempts = Math.max(1, Math.round(lss * 0.85F));
                        // High-volume/pressured liquids get one extra attempt so pools fill fast.
                        if (pressure(x, y, z) > 10.0F || count(x, y, z, id) >= 4) attempts++;
                        attempts = Math.min(attempts, 2); // keep pools compact and cap per-voxel work
                        int px = x, py = y, pz = z;
                        for (int a = 0; a < attempts; a++) {
                            spreadAttempts++;
                            if (!spread(id, px, py, pz, a > 0)) break;
                            if (get(mvX, mvY, mvZ) != id) break; // landed on something else: stop
                            px = mvX; py = mvY; pz = mvZ;
                        }
                        }
                    }
                }
                if (slSample) mvMark(MV_SPREAD);
                if (!splashed && Voxels.motionAllowed() && Voxels.isMagnetic(id)) magnetNudge(id, cx, cy, cz);
            } else if (kind == Voxels.K.GAS) {
                // NOTE: no unconditional busy=true here - settled gas fields must be allowed to
                // sleep (idle counter). Actual movement sets `changed` via swap(), and step()
                // promotes changed->busy. Unconditional busy kept gas fields stepping every tick
                // forever (tick cost at scale).
                // energy particles are ballistic, but even they get a whisper of downward pull
                if (id == Voxels.GRAVITON) continue;   // moved by orbitStep()
                // Tron drives itself in specReactions(); gas drift would smear it through walls.
                if (id == Voxels.TRON) continue;
                // Birds fly via their own AI.
                if (id == Voxels.BIRD) continue;
                if (Voxels.isEnergy(id)) {
                    if (gt.enabled && Voxels.motionAllowed()) bounce(x, y, z);
                    continue;
                }
                // Grav-source particles float in place; world gravity must not drag the well itself down.
                if (isGravSource(id)) continue;
                if (!gravHeld(at)) {
                    if (Voxels.motionAllowed() && tuning.airSimulation && push(id, x, y, z)) continue;
                    // Random turbulent jitter so smoke and reaction gases break out of tight pockets
                    // instead of getting trapped in a 3x3 area.
                    if (Voxels.motionAllowed() && r.nextInt(2) == 0) {
                        int jx = x + r.nextInt(3) - 1;
                        int jy = y + r.nextInt(3) - 1;
                        int jz = z + r.nextInt(3) - 1;
                        if ((jx != x || jy != y || jz != z) && get(jx, jy, jz) == 0) {
                            swap(x, y, z, jx, jy, jz);
                            continue;
                        }
                    }
                    // PT: fire/steam rise quickly; smoke slower; heavy gas sinks
                    drift(id, x, y, z);
                }
            } else if (kind == Voxels.K.STATIC) {
                // Solids stay solid: only unsupported fragments creep, and very slowly at that.
                if (!movementOnly && gt.enabled && Voxels.motionAllowed()) settleStatic(id, x, y, z);
            }
        }
    }

    /**
     * Ballistic move for a voxel whose stripe is not scheduled this step, so every kind keeps
     * moving as one body: loosed powder and liquid fall straight, gases drift. Reactions, wind,
     * spreading, magnets and cohesion decay still run only in the scheduled stripe.
     */
    private void catchUpMove(int id, Voxels.K kind, int x, int y, int z, int at) {
        if (kind == Voxels.K.GAS) {
            if (!gravTuning().enabled || gravHeld(at)) return;
            if (id == Voxels.GRAVITON || id == Voxels.TRON || id == Voxels.BIRD) return;
            if (Voxels.isEnergy(id) || isGravSource(id)) return;
            drift(id, x, y, z);
            return;
        }
        catchUpFall(id, kind, x, y, z, at);
    }

    /**
     * Straight-down move for a loose voxel whose stripe is not scheduled this step. The stripe
     * walk only visits 1/stride of the field; without this, a voxel that falls while the ones
     * above it stay frozen shears a falling plume into detached horizontal sheets. Diagonal
     * slides, spreading, wind and reactions still run only in the scheduled stripe.
     */
    /** Margolus block-gravity partition parity: flipped every pass so the blocks shift by one. */
    private int margolusParity;
    /**
     * Catch-up multiplier for gravity only, set from a field's retained deferral debt
     * (1 = normal, up to 4). Reactions, heat and gas flow ignore it.
     */
    public int fallScale = 1;

    private void catchUpFall(int id, Voxels.K kind, int x, int y, int z, int at) {
        if (kind != Voxels.K.POWDER && kind != Voxels.K.LIQUID) return;
        if (!gravTuning().enabled) return;
        if (Voxels.isGel(id) && gelHeld(x, y, z)) return;
        if (stuckToAdhesive(x, y, z)) return;
        // Rope is a tether: it never falls. A plank is held on off-stripe steps too.
        if (id == Voxels.ROPE) return;
        if (id == Voxels.BRIDGE_PLANK && plankHeld(x, y, z)) return;
        // Same oobleck impact rule as the scheduled stripe (see fall()).
        if (id != Voxels.OOBLECK && get(x, y - 1, z) == Voxels.OOBLECK) {
            float impact = getFallVel(x, y, z);
            if (impact >= 1.5F) {
                holdOobleck(x, y - 1, z, impact);
                setFallVel(x, y, z, 0.0F);
                return;
            }
        }
        if (!can(id, x, y - 1, z)) return;
        if (gravHeld(at)) return;
        int term = Voxels.fallSteps(id);
        if (term <= 0) return;
        int steps = acceleratedSteps(at, term, kind == Voxels.K.LIQUID) * fallScale;
        if (steps <= 0) return;
        int a = anchor(x, y, z);
        if (a > 0) {
            // Same hold rule as the scheduled stripe, so an anchored globe cannot erode in slices.
            boolean held = kind == Voxels.K.POWDER ? a > 8
                    : kind == Voxels.K.LIQUID && a > 6 && hasSupportBelow(id, x, y, z);
            if (held) return;
        }
        int cy = y;
        boolean blocked = false;
        int s = 0;
        while (s < steps) {
            int run = emptyRunBelow(x, cy, z, steps - s);
            if (run > 0 && jumpDown(id, x, cy, z, run)) {
                cy -= run;
                s += run;
                continue;
            }
            if (!can(id, x, cy - 1, z)) { blocked = true; break; }
            int oldY = cy;
            // Local column fast path: swapLocal skips the cross-field ensure/wake machinery.
            if (oldY - 1 >= 0 && x >= 0 && x < sn && z >= 0 && z < sn) swapLocal(x, oldY, z, x, oldY - 1, z);
            else swap(x, oldY, z, x, oldY - 1, z);
            int displaced = get(x, oldY, z);
            if (displaced > 0 && Voxels.kind(displaced) == Voxels.K.LIQUID) break;
            cy = oldY - 1;
            s++;
        }
        if (blocked && landedOnStatic(x, cy, z)) setFallVel(x, cy, z, 0.0F);
        if (blocked) setFallFrac(x, cy, z, 0.0F);
        recordMotion(x, cy, z, 0, cy - y, 0);
    }

    /**
     * One Margolus block-gravity pass over the field. The lattice is partitioned into 2x2x2
     * blocks whose origin shifts one cell every pass (the parity alternates), and each vertical
     * pair inside a block is resolved independently: the heavier voxel sinks one cell. Disjoint
     * blocks resolved once conserve matter exactly and remove the scan-order bias of the
     * ordinary layer walk - the Margolus scheme the falling-sand references describe.
     */
    private void margolusPass(int parity) {
        for (int by = 0; by + 1 < sn; by += 2) {
            int y0 = by + parity;
            if (y0 + 1 >= sn) continue;
            for (int bx = 0; bx + 1 < sn; bx += 2) {
                int x0 = bx + parity;
                if (x0 + 1 >= sn) continue;
                for (int bz = 0; bz + 1 < sn; bz += 2) {
                    int z0 = bz + parity;
                    if (z0 + 1 >= sn) continue;
                    for (int cx = 0; cx < 2; cx++) {
                        for (int cz = 0; cz < 2; cz++) {
                            margolusPair(x0 + cx, y0, z0 + cz);
                        }
                    }
                }
            }
        }
    }

    /** Resolves the vertical pair (x,y,z)-(x,y+1,z) inside a block: the heavier voxel sinks. */
    private void margolusPair(int x, int y, int z) {
        int ai = idxI(x, y, z), bi = idxI(x, y + 1, z);
        int a = self.c()[ai], b = self.c()[bi];
        if (b == 0) return;
        if (!margolusMovable(a) || !margolusMovable(b)) return;
        if (self.moved()[ai] == moveStamp || self.moved()[bi] == moveStamp) return;
        if (self.anchor()[ai] != 0 || self.anchor()[bi] != 0) return;
        if (gravHeld(ai) || gravHeld(bi)) return;
        int wa = a == 0 ? 0 : Voxels.sinkWeight(a);
        int wb = Voxels.sinkWeight(b);
        if (wb <= wa) return; // already settled: heavier below or equal
        swapLocal(x, y, z, x, y + 1, z);
    }

    /** Only plain loose matter takes part in block gravity; special states keep their own rules. */
    private boolean margolusMovable(int id) {
        if (id == 0) return true;
        Voxels.K kind = Voxels.kind(id);
        if (kind != Voxels.K.POWDER && kind != Voxels.K.LIQUID) return false;
        return !isGravSource(id) && !PortalManager.isPortal(id) && id != Voxels.REDSTONE;
    }

    /* ------------------------------------------------------------ heat */

    private void heat(int id, int x, int y, int z, SimTuning tuning) {
        if (!tuning.heatSimulation) return;
        int at = idxI(x, y, z);
        float t = self.t()[at];
        if (id == Voxels.HEATER) t = 600.0F;
        else if (id == Voxels.FLAME) {
            // Oxy-fuel tier: flame in air floors at 700C (lossy open flame); bathing in oxygen
            // raises it toward oxy-fuel temperatures (real adiabatic ~2000-2800C in pure O2,
            // capped here at 1600/2000 as deliberate spectacle tiers).
            float floor = 700.0F;
            if (near(x, y, z, Voxels.LIQUID_OXYGEN)) floor = 2000.0F;
            else if (near(x, y, z, Voxels.OXYGEN)) floor = 1600.0F;
            t = Math.max(t, floor);
        }
        else if (id == Voxels.LAVA_ELEMENT) t = Math.max(t, 1200.0F);
        else if (id == Voxels.PLUTONIUM && t < 150.0F) t = 150.0F;
        float hc = Voxels.hcond(id);
        // PT: conduct to a random neighbour more aggressively, then ambient bleed
        int d = r.nextInt(6);
        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
        // Local-neighbour fast path: most heat exchanges stay inside the field; avoid the
        // cross-field look() in get/temp/setTemp for those.
        boolean localN = nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn;
        int nid = localN ? self.c()[idxI(nx, ny, nz)] : get(nx, ny, nz);
        if (nid > 0) {
            // Powder Toy rule: the exchange happens only when a random roll under 140 beats the
            // lower of the two conductivities, so good conductors pass heat every time and poor ones rarely
            int gate = Math.min(Voxels.conductivity(id), Voxels.conductivity(nid));
            float k = gate > 0 && r.nextInt(140) < gate ? 0.35F * Math.min(hc, Voxels.hcond(nid)) : 0.0F;
            if (k > 0) {
                // Heat early-out: at ambient equilibrium the exchange is a no-op that still writes
                // temps (and can bump colorVersion -> recolor + sync work). Skip when |tn-t| tiny.
                if (localN) {
                    int ni = idxI(nx, ny, nz);
                    float tn = self.t()[ni];
                    if (Math.abs(tn - t) >= 0.05F) {
                        float delta = (tn - t) * k;
                        t += delta;
                        float nv = nz(tn - delta);
                        if (Math.abs(self.t()[ni] - nv) > 2.0F) self.bumpColorVersion();
                        self.t()[ni] = nv;
                    }
                } else {
                    float tn = temp(nx, ny, nz);
                    if (Math.abs(tn - t) >= 0.05F) {
                        float delta = (tn - t) * k;
                        t += delta;
                        setTemp(nx, ny, nz, tn - delta);
                    }
                }
            }
        } else if (tuning.ambientHeat) {
            // Real ambient heat: exchange with the air-temperature field, which itself diffuses and
            // convects (see airStep). A fire therefore warms the air, and the warm air heats things that
            // are not touching the fire at all - which is what "ambient heat" is supposed to mean.
            float airT = airTemp(x, y, z);
            float flow = (t - airT) * 0.12F * Math.max(0.10F, hc);
            if (flow != 0.0F) {
                addAirHeat(x, y, z, flow * 1.25F);
                t -= flow * 0.45F;
            }
        }
        // Quick ambient cooldown so hot material does not glow forever.
        if (tuning.ambientHeat) {
            float ambient = tuning.ambientTemp;
            float hot = t - ambient;
            if (hot > 5.0F) {
                float cool = hot * (hot > 400.0F ? 0.060F : hot > 120.0F ? 0.036F : 0.020F) * Math.max(0.35F, hc);
                t -= cool;
                addAirHeat(x, y, z, cool * 0.20F);
            } else if (hot < -5.0F) {
                t += (-hot) * 0.012F * Math.max(0.35F, hc);
            }
        }
        // Any genuinely hot voxel radiates, not just the three named fire sources. A heated metal
        // bar or a cooking uranium grain now warms its neighbours and the air plume around it.
        float excess = t - 60.0F;
        if (excess > 0.0F) {
            radiateHeat(x, y, z, Math.min(60.0F, excess * 0.012F) * Math.max(0.35F, hc));
            if (tuning.ambientHeat) addAirHeat(x, y, z, Math.min(24.0F, excess * 0.020F));
        }
        // Fire, lava and heaters remain the strongest sources, with a wider and faster halo.
        if (id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT || id == Voxels.HEATER) {
            float radiance = id == Voxels.LAVA_ELEMENT ? 90.0F
                    : (id == Voxels.HEATER ? 55.0F : t >= 1600.0F ? 120.0F : 65.0F); // oxy-flame tier radiates harder
            radiateHeat(x, y, z, radiance);
            // ... and into the air at the source, so the heat plume travels faster
            addAirHeat(x, y, z, id == Voxels.LAVA_ELEMENT ? 48.0F : (id == Voxels.HEATER ? 30.0F : 32.0F));
        }
        if (Math.abs(self.t()[at] - t) > 2.0F) self.bumpColorVersion();
        self.t()[at] = t;
        activateRainbow(self, at, id, t, self.press()[at]);
    }

    /** Radiates hot matter into nearby voxels with distance falloff, respecting sealed field walls. */
    private void radiateHeat(int x, int y, int z, float amount) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 == 0 || d2 > 4) continue;
                    int tx = x + dx, ty = y + dy, tz = z + dz;
                    int tid = get(tx, ty, tz);
                    if (tid <= 0) continue;
                    float falloff = d2 <= 1 ? 1.0F : (d2 == 2 ? 0.55F : 0.30F);
                    setTemp(tx, ty, tz, Math.min(4000.0F,
                            temp(tx, ty, tz) + amount * falloff * Voxels.hcond(tid) * 0.45F));
                }
            }
        }
    }

    /** State changes driven by temperature. Returns true if the voxel changed into something else. */
    private boolean phase(int id, int at, SimTuning tuning) {
        float t = self.t()[at];
        int to = -1;
        // Pressure belongs to the particle itself, not to a coarse air cell.
        int px = at % sn, py = (at / sn) % sn, pz = at / (sn * sn);
        float pressure = self.press()[at];
        // HighPressure: explosives go off when a pressure wave reaches them
        if ((id == Voxels.TNT || id == Voxels.GUNPOWDER) && pressure >= 25.0F) {
            int wx = px, wy = py, wz = pz;
            self.setCell(at, 0);
            self.touch();
            changed = true;
            explode(wx, wy, wz, id == Voxels.TNT ? 10 : 6, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }
        // HighPressure: steam is squeezed back into water
        if (id == Voxels.STEAM && pressure >= 60.0F) {
            to = Voxels.WATER_ELEMENT;
        }
        // Approximate Powder Toy phase thresholds (temperatures in ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C)
        if (id == Voxels.WATER_ELEMENT) {
            float hum = airHumidity(px, py, pz);
            // Evaporation: hotter water + dry air + low pressure -> steam. Boiling is faster.
            // Le Chatelier / Clausius-Clapeyron: pressure raises the boiling point (+0.5C per
            // pressure unit) and suppresses evaporation, favouring the condensed side.
            float boilT = tuning.waterBoilTemp + Math.max(0.0F, pressure) * 0.5F;
            boolean boiling = t >= boilT;
            boolean nearBoil = t >= boilT - 10.0F;
            int evapDiv = (int) Math.min(480.0F, (boiling ? 8 : 120) * (1.0F + Math.max(0.0F, pressure) / 25.0F));
            boolean nitrogenCold = near(px, py, pz, Voxels.LN2) || near(px, py, pz, Voxels.NICE);
            if (nitrogenCold && r.nextInt(2) == 0) {
                to = Voxels.ICE;
            } else if (boiling && r.nextInt(nearBoil ? 4 : 12) == 0) {
                to = Voxels.STEAM;
            } else if (t >= 60.0F && hum < 0.85F && r.nextInt(evapDiv) == 0) {
                to = Voxels.STEAM;
            } else if (t <= tuning.waterFreezeTemp) {
                // Freezing is slower in moving/pressurised water.
                if (pressure < 30.0F && r.nextInt(3) == 0) to = Voxels.ICE;
            }
            if (to == Voxels.STEAM) addAirHumidity(px, py, pz, 0.08F);
        } else if (id == Voxels.STEAM) {
            float hum = airHumidity(px, py, pz);
            // Condense when cool, or when air is saturated and steam loses energy.
            if (t <= 70.0F || (hum > 0.92F && t < 100.0F && r.nextInt(8) == 0)) {
                to = Voxels.DISTILLED_WATER;
                addAirHumidity(px, py, pz, -0.05F);
            }
        } else if (id == Voxels.ICE) {
            // Melting depends on temperature and a little on pressure. Salt depresses the
            // freezing point (real brine stays liquid to ~-21C), so salted ice melts below 0.
            boolean salty = near(px, py, pz, Voxels.SALT) || near(px, py, pz, Voxels.SALTWATER);
            if (t >= 0.5F || (pressure > 35.0F && t > -5.0F) || (salty && t > -21.0F)) {
                if (r.nextInt(t > 20.0F ? 1 : salty && t < 0.5F ? 8 : 4) == 0) to = Voxels.WATER_ELEMENT;
            }
        } else if (id == Voxels.SALTWATER) {
            // Boil saltwater: distilled steam leaves salt residue (survival desalination).
            // Boiling point rises with pressure, same as fresh water.
            if (t >= 102.0F + Math.max(0.0F, pressure) * 0.5F && r.nextInt(8) == 0) {
                to = Voxels.STEAM;
                if (get(px, py - 1, pz) == 0 && r.nextInt(3) != 0) {
                    put(px, py - 1, pz, Voxels.SALT, AMBIENT);
                }
            } else if (t >= 40.0F && airHumidity(px, py, pz) < 0.7F && r.nextInt(200) == 0) {
                // Slow sub-boiling evaporation: brine concentrates until salt crystallizes
                // in place (boiling instead deposits residue below and distills steam).
                to = Voxels.SALT;
            } else if (t <= -5.0F && pressure < 30.0F && r.nextInt(6) == 0) {
                to = Voxels.ICE;
            }
        } else if (id == Voxels.ACID) {
            // Neutralize hazardous acid into safer salts/water.
            int baseDir = -1;
            for (int d = 0; d < 6; d++) {
                if (nget(px, py, pz, d) == Voxels.BASE) { baseDir = d; break; }
            }
            if (baseDir >= 0 && r.nextInt(4) == 0) {
                int bx = px + DX[baseDir], by = py + DY[baseDir], bz = pz + DZ[baseDir];
                // Neutralization is strongly exothermic: products come out hot (concentrated
                // acid+base can flash water to steam at the interface).
                put(bx, by, bz, r.nextBoolean() ? Voxels.SALTWATER : Voxels.SALT, 110.0F);
                to = r.nextBoolean() ? Voxels.WATER_ELEMENT : Voxels.SALT;
                self.t()[at] = Math.max(self.t()[at], 110.0F);
            } else if (near(px, py, pz, Voxels.SALTWATER) && r.nextInt(12) == 0) {
                to = Voxels.WATER_ELEMENT;
            }
        } else if (id == Voxels.LAVA_ELEMENT) {
            if (t <= 700) to = Voxels.STONE;
        } else if (id == Voxels.STONE) {
            if (t >= 950) to = Voxels.LAVA_ELEMENT;
        } else if (id == Voxels.SAND_ELEMENT) {
            if (t >= 1700) to = Voxels.GLASS;
            else if (t >= 700) {
                // Survival smelt: a pool of ~12 lava voxels nearby can vitrify sand.
                int lava = countNear(px, py, pz, Voxels.LAVA_ELEMENT, 2);
                if (lava >= 12 || (lava >= 1 && t >= 900)) to = Voxels.GLASS;
            }
        } else if (id == Voxels.WAX) {
            if (t >= 62) to = Voxels.MWAX; // wax softens/melts (real-life ~45-65C)
        } else if (id == Voxels.MWAX) {
            if (t <= 45) to = Voxels.WAX;
        } else if (id == Voxels.GALLIUM) {
            if (t >= 29.8F) to = Voxels.MOLTEN_GALLIUM; // melts in a warm hand (mp 29.8C)
        } else if (id == Voxels.MOLTEN_GALLIUM) {
            if (t <= 24.0F) to = Voxels.GALLIUM; // supercools a few degrees before setting
        } else if (id == Voxels.DRY_ICE) {
            if (t > -78) to = Voxels.CO2; // solid CO2 sublimates
        } else if (id == Voxels.CO2) {
            if (t <= -90 && r.nextInt(8) == 0) to = Voxels.DRY_ICE; // deposition in extreme cold
        } else if (id == Voxels.LIQUID_OXYGEN) {
            if (t > -183) to = Voxels.OXYGEN;
        } else if (id == Voxels.OXYGEN) {
            if (t <= -200 && r.nextInt(8) == 0) to = Voxels.LIQUID_OXYGEN; // liquefies only in extreme cold
        } else if (id == Voxels.COPPER) {
            if (t >= 1085) to = Voxels.MOLTEN_COPPER;
        } else if (id == Voxels.MOLTEN_COPPER) {
            if (t <= 1060) to = Voxels.COPPER;
        } else if (id == Voxels.GOLD) {
            if (t >= 1064) to = Voxels.MOLTEN_GOLD;
        } else if (id == Voxels.MOLTEN_GOLD) {
            if (t <= 1040) to = Voxels.GOLD;
        } else if (id == Voxels.PASTE) {
            if (t >= 747) to = Voxels.BRICK;
        } else if (id == Voxels.QUARTZ) {
            if (t >= 1713) to = Voxels.MOLTEN_QUARTZ;
        } else if (id == Voxels.MOLTEN_QUARTZ) {
            // Faceted quartz: fills crystal corners quickly, grows lone tips slowly.
            if (t <= 1690) {
                int q = count(px, py, pz, Voxels.QUARTZ);
                if (q >= 2 || r.nextInt(8) == 0) to = Voxels.QUARTZ;
            }
        } else if (id == Voxels.CLAY_DUST) {
            // Dust clay can be fired directly into building materials.
            if (t >= 1200) to = Voxels.CERAMIC;
            else if (t >= 900 && r.nextInt(12) == 0) to = Voxels.BRICK;
        } else if (id == Voxels.CLAY) {
            if (t >= 1100) to = Voxels.MOLTEN_CLAY;
        } else if (id == Voxels.MOLTEN_CLAY) {
            if (t <= 1000) to = Voxels.BRICK;
        } else if (id == Voxels.BRICK) {
            if (t >= 1250) to = Voxels.MOLTEN_CLAY;      // hard brick melts in a smelter
        } else if (id == Voxels.CERAMIC) {
            if (t >= 1250) to = Voxels.MOLTEN_CERAMIC;   // fired ceramic melts back to slag
        } else if (id == Voxels.MOLTEN_CERAMIC) {
            if (t <= 1200) to = Voxels.CERAMIC;          // paste fires into brick
                } else if (id == Voxels.TUNGSTEN) {
            if (t >= 2400) to = Voxels.MOLTEN_TUNGSTEN;
        } else if (id == Voxels.MOLTEN_TUNGSTEN) {
            if (t <= 2350) to = Voxels.TUNGSTEN;
        } else if (id == Voxels.ALUMINUM) {
            if (t >= 660) to = Voxels.MOLTEN_ALUMINUM;
        } else if (id == Voxels.MOLTEN_ALUMINUM) {
            if (t <= 640) to = Voxels.ALUMINUM;
        } else if (id == Voxels.TIN) {
            if (t >= 232) to = Voxels.MOLTEN_TIN;        // real tin melting point
        } else if (id == Voxels.MOLTEN_TIN) {
            if (t <= 220) to = Voxels.TIN;
        } else if (id == Voxels.LEAD) {
            if (t >= 328) to = Voxels.MOLTEN_LEAD;
        } else if (id == Voxels.MOLTEN_LEAD) {
            if (t <= 315) to = Voxels.LEAD;
        } else if (id == Voxels.ZINC) {
            if (t >= 420) to = Voxels.MOLTEN_ZINC;
        } else if (id == Voxels.MOLTEN_ZINC) {
            if (t <= 405) to = Voxels.ZINC;
        } else if (id == Voxels.SILVER) {
            if (t >= 962) to = Voxels.MOLTEN_SILVER;
        } else if (id == Voxels.MOLTEN_SILVER) {
            if (t <= 945) to = Voxels.SILVER;
        } else if (id == Voxels.SALT) {
            if (t >= 801) to = Voxels.MOLTEN_SALT;
        } else if (id == Voxels.MOLTEN_SALT) {
            if (t <= 785) to = Voxels.SALT;
        } else if (id == Voxels.MERCURY) {
            if (t >= 357 && r.nextInt(6) == 0) to = Voxels.MERCURY_VAPOR;   // boils at 357C: toxic vapor
            else if (t <= -39 && r.nextInt(3) == 0) to = Voxels.SOLID_MERCURY;
        } else if (id == Voxels.SOLID_MERCURY) {
            if (t >= -30 && r.nextInt(3) == 0) to = Voxels.MERCURY;
        } else if (id == Voxels.MERCURY_VAPOR) {
            if (t <= 300 && r.nextInt(4) == 0) to = Voxels.MERCURY;          // condenses back to liquid metal
} else if (id == Voxels.RIME) {
            if (t >= 0.5F) to = Voxels.WATER_ELEMENT;
        } else if (id == Voxels.MOLTEN_IRON) {
            if (t <= 1500) to = Voxels.IRON;          // molten iron solidifies
        } else if (id == Voxels.IRON) {
            if (t >= 1538) to = Voxels.MOLTEN_IRON;   // iron melts
            else if (t >= 900 && r.nextInt(25) == 0) {
                // Survival alloying: hot iron absorbs nearby carbon/coal dust into steel.
                if (near(px, py, pz, Voxels.CARBON)) {
                    consumeNear(px, py, pz, Voxels.CARBON, 1, 1);
                    to = Voxels.STEEL;
                } else if (near(px, py, pz, Voxels.COAL_DUST)) {
                    consumeNear(px, py, pz, Voxels.COAL_DUST, 1, 1);
                    to = Voxels.STEEL;
                }
            }
        } else if (id == Voxels.SNOW) {
            if (t >= 2) to = Voxels.WATER_ELEMENT;   // snow melts at the freezing point
        } else if (id == Voxels.GEL) {
            if (t >= 260) to = Voxels.STEAM;          // gel boils off above water's boiling range
        } else if (id == Voxels.FLAME) {
            if (t < 220) to = r.nextBoolean() ? Voxels.SMOKE : 0; // dies into smoke only half the time
        } else if (id == Voxels.GLASS) {
            if (t >= 1700) to = Voxels.LAVA_ELEMENT;
        } else if (id == Voxels.WOOD || id == Voxels.SAWDUST) {
            // Charcoal: heat wood/sawdust without open flame/lava contact.
            if (t >= 260.0F && t < 700.0F && !near(px, py, pz, Voxels.FLAME) && !near(px, py, pz, Voxels.LAVA_ELEMENT)) {
                if (r.nextInt(45) == 0) to = Voxels.CARBON;
            } else if (t >= 700.0F && r.nextInt(20) == 0) {
                to = Voxels.FLAME;
            }
        } else if (id == Voxels.COAL_DUST) {
            if (t >= 900 && r.nextInt(30) == 0) to = Voxels.FLAME;
        } else if (id == Voxels.POISON_GAS) {
            if ((near(px, py, pz, Voxels.WATER_ELEMENT) || near(px, py, pz, Voxels.DISTILLED_WATER)
                    || near(px, py, pz, Voxels.SALTWATER) || near(px, py, pz, Voxels.SPONGE)) && r.nextInt(5) == 0) {
                to = 0; // absorbed/filtered by water or sponge
            }
        } else if (id == Voxels.SMOKE) {
            if ((near(px, py, pz, Voxels.WATER_ELEMENT) || near(px, py, pz, Voxels.DISTILLED_WATER)
                    || near(px, py, pz, Voxels.SPONGE)) && r.nextInt(8) == 0) {
                to = 0; // scrubbed by water/sponge
            }
        }
        if (to < 0) return false;
        self.setCell(at, to);
        inheritSourceTint(self, at, px, py, pz, id, to);
        // Latent heat: first-order transitions absorb/release formation energy instead of
        // moving temperature freely. Melting pulls the new phase DOWN toward its threshold
        // (clamped at it, so it cannot instantly revert); freezing/condensing warms it back
        // UP toward the same threshold. Scaled game equivalents (real water fusion ~80C/kg,
        // boiling ~540C/kg paid by the boiler rather than the steam, so boiling is exempt).
        {
            float nt0 = self.t()[at];
            if ((id == Voxels.ICE || id == Voxels.SNOW || id == Voxels.RIME) && to == Voxels.WATER_ELEMENT) {
                self.t()[at] = Math.max(0.0F, nt0 - 20.0F);
            } else if (id == Voxels.WATER_ELEMENT && to == Voxels.ICE) {
                self.t()[at] = Math.min(0.0F, nt0 + 15.0F);
            } else if (id == Voxels.STEAM && (to == Voxels.DISTILLED_WATER || to == Voxels.WATER_ELEMENT)) {
                self.t()[at] = nt0 + 10.0F;
            } else if (Voxels.molten(to) && !Voxels.molten(id)) {
                float mp = Voxels.meltingPoint(id);
                self.t()[at] = mp == Float.MAX_VALUE ? nt0 - 25.0F : Math.max(mp, nt0 - 25.0F);
            } else if (Voxels.molten(id) && !Voxels.molten(to) && to != 0) {
                float mp = Voxels.meltingPoint(id);
                self.t()[at] = mp == Float.MAX_VALUE ? nt0 + 20.0F : Math.min(mp, nt0 + 20.0F);
            }
        }
        self.touch();
        changed = true;
        return true;
    }

    /* ------------------------------------------------------------ movement */

    /**
     * Powder-Toy-style occupancy test.
     * Heavier powders sink through lighter powders; denser liquids sink through lighter ones
     * (so oil floats on water, mercury sinks through everything); anything displaces gas.
     */
    private boolean can(int me, int tx, int ty, int tz) {
        int t = get(tx, ty, tz);
        if (t < 0) return false;
        if (t == 0) return true;
        Voxels.K tk = Voxels.kind(t);
        Voxels.K mk = Voxels.kind(me);
        if (tk == Voxels.K.STATIC) {
            if (Voxels.isWall(t)) {
                if (t == Voxels.WALL_HEAT && temp(tx, ty, tz) >= 900.0F) return true; // melted
                return Voxels.wallAllows(t, me);
            }
            return false;
        }
        if (tk == Voxels.K.GAS) return mk != Voxels.K.GAS || Voxels.sinkWeight(me) > Voxels.sinkWeight(t);
        if (mk == Voxels.K.GAS) return false; // gases don't fall into solids/liquids
        if (tk == Voxels.K.POWDER) {
            // denser powder sinks through looser powder (sand through snow-like piles)
            return Voxels.sinkWeight(me) > Voxels.sinkWeight(t);
        }
        if (tk == Voxels.K.LIQUID) {
            // Sawdust is fibrous and traps air: it floats on water instead of sinking like sand.
            if (me == Voxels.SAWDUST && t == Voxels.WATER_ELEMENT) return false;
            // classic PT buoyancy: denser liquid sinks, lighter floats
            return Voxels.sinkWeight(me) > Voxels.sinkWeight(t);
        }
        return true;
    }

    /**
     * Fall step: straight down, then diagonal down (powder piles / liquid rivulets).
     * Liquids also try one extra density-swap downward through a lighter liquid.
     */
    private boolean fall(int me, int x, int y, int z) {        // Shear-thickening oobleck: a fast hit jams it solid instead of sinking in. The impact is
        // absorbed from the mover and stored as a cohesion hold; the hold then decays normally,
        // so a heavy object rides the surface for a moment and sinks a step at a time.
        if (me != Voxels.OOBLECK && get(x, y - 1, z) == Voxels.OOBLECK) {
            float impact = getFallVel(x, y, z);
            if (impact >= 1.5F) {
                holdOobleck(x, y - 1, z, impact);
                setFallVel(x, y, z, 0.0F);
                return false;
            }
        }
        if (can(me, x, y - 1, z)) {
            // Propagate refusal: callers advance their coordinates on a reported success,
            // so a silently refused swap would "fall" the empty cell and desync the mover.
            return swap(x, y, z, x, y - 1, z);
        }
        // Individual particles deform freely: no blob-interior lock and no "the body below is
        // moving" veto. A grain that cannot fall straight may still slide around an obstacle.
        // Powder slide tendency: sand slides readily, dirt less, heavy grit barely. Other
        // materials keep their friction-derived grip.
        float grip = Voxels.friction(me) * 0.22F;
        if (me == Voxels.SAND_ELEMENT) grip = 0.04F;
        else if (me == Voxels.DIRT) grip = 0.035F;
        else if (Voxels.kind(me) == Voxels.K.POWDER) grip = Math.min(grip, 0.11F);
        if (r.nextFloat() < grip) return false;
        // Heading persistence: prefer last step's diagonal direction (80%) over a fresh roll -
        // re-rolling every step made grains alternate left/right diagonals on slopes.
        int hd = getHeading(x, y, z);
        int s = hd >= 0 && hd < 4 && r.nextFloat() < headingKeep(0.8F) ? hd : r.nextInt(4);
        for (int i = 0; i < 4; i++) {
            int dx = HX[(s + i) & 3], dz = HZ[(s + i) & 3];
            // The diagonal-down target must be passable (empty or lighter material).
            // The horizontal neighbor at same Y only needs to not be a solid wall: liquid
            // can flow past same-liquid neighbors while descending, so interior voxels of a
            // falling column aren't frozen in place by same-liquid below and horizontally.
            int hCell = get(x + dx, y, z + dz);
            boolean hOk = hCell >= 0 && Voxels.kind(hCell) != Voxels.K.STATIC;
            if (!hOk && Voxels.kind(me) == Voxels.K.LIQUID) {
                // can() returned false for same-density liquid (sinkWeight equality), which is
                // fine for diagonal-down movement: liquid flows around same-liquid neighbors.
                hOk = true;
            }
            if (hOk && can(me, x + dx, y - 1, z + dz)
                    && tensionAllows(me, x, y, z, x + dx, y - 1, z + dz)) {
                if (!swap(x, y, z, x + dx, y - 1, z + dz)) return false;
                setHeading(x + dx, y - 1, z + dz, (s + i) & 3);
                return true;
            }
        }
        return false;
    }

    private int anchor(int x, int y, int z) {
        int st = look(x, y, z);
        if (st != 3) return 0;
        return cells[lastSlot].anchor()[idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn))];
    }

    /** Brush-placed globes keep their shape for a moment, then relax into normal physics. */
    /** Sticky gels (slime, adhesion) hold any non-gel matter that touches them. */
    private boolean stuckToAdhesive(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int n = nget(x, y, z, d);
            if (n == Voxels.SLIME_GEL || n == Voxels.ADHESION_GEL) return true;
        }
        return false;
    }

    /**
     * Gel sheet orientation. The first gel voxel on a surface seeds a plane normal (the
     * direction into that surface) in its heading byte; the rest of the sheet inherits it.
     * A gel is held while a solid is still reachable along that normal, which orients its
     * gravity into the wall and lets it spread in the wall plane instead of piling up.
     */
    private int gelSurfaceDir(int x, int y, int z) {
        return gelSurfaceDir(x, y, z, 1);
    }

    /** Direction to the nearest solid surface within {@code max} cells (air/gel is searched through). */
    private int gelSurfaceDir(int x, int y, int z, int max) {
        int best = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int d = 0; d < 6; d++) {
            for (int k = 1; k <= max; k++) {
                int nid = get(x + DX[d] * k, y + DY[d] * k, z + DZ[d] * k);
                if (nid < 0) {
                    if (k < bestDist) { bestDist = k; best = d; }
                    break;
                }
                if (nid > 0 && !Voxels.isGel(nid)) {
                    Voxels.K nk = Voxels.kind(nid);
                    if (nk == Voxels.K.STATIC || nk == Voxels.K.POWDER) {
                        if (k < bestDist) { bestDist = k; best = d; }
                    }
                    break;
                }
            }
        }
        return best;
    }

    private int gelNeighbourNormal(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (!Voxels.isGel(get(nx, ny, nz))) continue;
            int h = getHeading(nx, ny, nz);
            if (h >= 0) return h;
        }
        return -1;
    }

    /** True when a solid is still reachable along the normal (small gaps in the sheet are fine). */
    private boolean gelWallAlong(int x, int y, int z, int d) {
        for (int k = 1; k <= 6; k++) {
            int nid = get(x + DX[d] * k, y + DY[d] * k, z + DZ[d] * k);
            if (nid < 0) return true;
            if (nid > 0 && !Voxels.isGel(nid)) {
                Voxels.K nk = Voxels.kind(nid);
                if (nk == Voxels.K.STATIC || nk == Voxels.K.POWDER) return true;
            }
        }
        return false;
    }

    /** Seeds or inherits the sheet normal, then reports whether this gel is held. */
    private boolean gelHeld(int x, int y, int z) {
        int normal = getHeading(x, y, z);
        if (normal >= 0 && !gelWallAlong(x, y, z, normal)) {
            clearHeading(x, y, z);
            normal = -1;
        }
        if (normal < 0) {
            int d = gelSurfaceDir(x, y, z);
            if (d < 0) d = gelNeighbourNormal(x, y, z);
            if (d >= 0) { setHeading(x, y, z, d); normal = d; }
        }
        return normal >= 0 && gelWallAlong(x, y, z, normal);
    }

    /**
     * One relaxation step for a stuck mirror gel: keep the coating at most two voxels deep by
     * sliding excess gel sideways along the surface. It only moves when a surface-adjacent
     * empty cell exists in the plane - never off the surface, so excess cannot rain onto the
     * ground. If the surface is full the coating simply stays thicker there.
     */
    private void gelSpread(int x, int y, int z) {
        if (r.nextInt(3) != 0) return;
        // The mother-seeded sheet normal decides the plane; no re-detection (which could flip).
        int stored = getHeading(x, y, z);
        if (stored < 0) return;
        int nx = DX[stored], ny = DY[stored], nz = DZ[stored];
        int depth = 1;
        for (int k = 1; k <= 2; k++) {
            if (Voxels.isGel(get(x - nx * k, y - ny * k, z - nz * k))) depth++;
            else break;
        }
        if (depth <= 2) return; // the film is allowed to be two voxels deep
        // Only a filled patch is flattened. A drawn line (at most two gel neighbours) keeps
        // its exact shape - this is what makes the mirror drawable.
        int gelNeighbours = 0;
        for (int d = 0; d < 6; d++) {
            if (Voxels.isGel(get(x + DX[d], y + DY[d], z + DZ[d]))) gelNeighbours++;
        }
        if (gelNeighbours < 3) return;
        // Two in-plane axes.
        int ux, uy, uz, wx, wy, wz;
        if (nx != 0) { ux = 0; uy = 1; uz = 0; wx = 0; wy = 0; wz = 1; }
        else if (ny != 0) { ux = 1; uy = 0; uz = 0; wx = 0; wy = 0; wz = 1; }
        else { ux = 1; uy = 0; uz = 0; wx = 0; wy = 1; wz = 0; }
        int[][] dirs = {{ux, uy, uz}, {-ux, -uy, -uz}, {wx, wy, wz}, {-wx, -wy, -wz}};
        int start = r.nextInt(4);
        int[] best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            int[] dd = dirs[(start + i) & 3];
            for (int s = 1; s <= 6; s++) {
                int tx = x + dd[0] * s, ty = y + dd[1] * s, tz = z + dd[2] * s;
                if (get(tx, ty, tz) != 0) break; // blocked run
                if (surfaceAdjacent(tx, ty, tz)) {
                    if (s < bestDist) { bestDist = s; best = dd; }
                    break;
                }
            }
        }
        if (best == null) return;
        int tx = x + best[0], ty = y + best[1], tz = z + best[2];
        swap(x, y, z, tx, ty, tz);
        recordMotion(tx, ty, tz, best[0], best[1], best[2]);
    }

    /** True when a cell is still next to a surface a gel can cling to (solid or gel). */
    private boolean surfaceAdjacent(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (nid < 0 || Voxels.isGel(nid)) return true;
            if (nid > 0) {
                Voxels.K k = Voxels.kind(nid);
                if (k == Voxels.K.STATIC || k == Voxels.K.POWDER) return true;
            }
        }
        return false;
    }

    /** Visited stamps shared by the gel and rope connectivity walks (stamp avoids clearing). */
    private byte[] gelSeen;
    private byte gelSeenGen;

    /** Per-step cache of bridge-support flags by world voxel, so a whole bridge is walked once. */
    private final java.util.Map<Long, Integer> bridgeSpanCache = new java.util.HashMap<>();
    private int bridgeSpanCacheStep = Integer.MIN_VALUE;

    private static long bridgeKey(int x, int y, int z) {
        return (((long) (x + 1048576) & 0x1FFFFFL) << 42)
                | (((long) (y + 1048576) & 0x1FFFFFL) << 21)
                | ((long) (z + 1048576) & 0x1FFFFFL);
    }

    /**
     * Walks the bridge component containing (x,y,z) via {@link BridgeSupport} (the tested,
     * engine-independent anchor-propagation model) and caches the flags for the whole span so a
     * bridge is walked once per tick, not once per voxel.
     */
    private int bridgeSupport(int x, int y, int z) {
        if (bridgeSpanCacheStep != stepCounter) {
            bridgeSpanCache.clear();
            bridgeSpanCacheStep = stepCounter;
        }
        int gx0 = self.blockPos().getX() * 16 + x;
        int gy0 = self.blockPos().getY() * 16 + y;
        int gz0 = self.blockPos().getZ() * 16 + z;
        long startKey = bridgeKey(gx0, gy0, gz0);
        Integer cached = bridgeSpanCache.get(startKey);
        if (cached != null) return cached;

        int baseX = self.blockPos().getX() * 16;
        int baseY = self.blockPos().getY() * 16;
        int baseZ = self.blockPos().getZ() * 16;
        net.minecraft.server.level.ServerLevel level =
                self.level() instanceof net.minecraft.server.level.ServerLevel s ? s : null;
        BridgeSupport.World world = new BridgeSupport.World() {
            @Override public int id(int wx, int wy, int wz) {
                return level != null ? DustWorld.readVoxel(level, wx, wy, wz)
                        : get(wx - baseX, wy - baseY, wz - baseZ);
            }
            @Override public boolean isBridge(int id) {
                return id == Voxels.ROPE || id == Voxels.BRIDGE_PLANK || id == Voxels.BRIDGE_POST;
            }
            @Override public boolean isPost(int id) { return id == Voxels.BRIDGE_POST; }
            @Override public boolean isPlank(int id) { return id == Voxels.BRIDGE_PLANK; }
            @Override public boolean isRope(int id) { return id == Voxels.ROPE; }
            @Override public boolean isSolid(int id) {
                if (id <= 0 || isBridge(id)) return false;
                Voxels.K k = Voxels.kind(id);
                return k == Voxels.K.STATIC || k == Voxels.K.POWDER || k == Voxels.K.LIQUID;
            }
            @Override public boolean isLoadedBlock(int wx, int wy, int wz) {
                if (level == null) return false;
                BlockPos bp = new BlockPos(wx >> 4, wy >> 4, wz >> 4);
                return level.hasChunkAt(bp) && !level.isOutsideBuildHeight(bp);
            }
        };
        java.util.List<int[]> visited = new java.util.ArrayList<>();
        int flags = BridgeSupport.compute(world, gx0, gy0, gz0, visited);
        for (int[] c : visited) bridgeSpanCache.put(bridgeKey(c[0], c[1], c[2]), flags);
        return flags;
    }

    /**
     * A plank deck stays up while it is part of a span touching a post, rope or solid tie-off,
     * so a deck laid over rope holds even before it reaches a post. A lone plank still falls.
     */
    private boolean plankHeld(int x, int y, int z) {
        return BridgeSupport.plankHeld(bridgeSupport(x, y, z));
    }

    private boolean anchored(int me, int x, int y, int z) {
        if (me == Voxels.SAWDUST) return false;
        int a = anchor(x, y, z);
        if (a <= 0) return false;
        Voxels.K kind = Voxels.kind(me);
        // Liquids only hold when something is actually underneath them. The old "any neighbour
        // supports it" test let small splashed droplets hang in mid-air for ages.
        boolean held = kind == Voxels.K.POWDER ? a > 8
                : kind == Voxels.K.LIQUID && a > 6 && hasSupportBelow(me, x, y, z);
        if (!held) {
            // Release fully so stale cohesion cannot keep neighbouring liquid piles propped up.
            int at = idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
            if (self.anchor()[at] != 0) {
                self.anchor()[at] = 0;
                busy = true;
            }
        }
        return held;
    }

    /** True when the cell below is solid or the same liquid: a puddle can actually rest on that. */
    private boolean hasSupportBelow(int me, int x, int y, int z) {
        int n = get(x, y - 1, z);
        return n > 0 && (Voxels.kind(n) == Voxels.K.STATIC || n == me || anchor(x, y - 1, z) > 0);
    }

    private void tickAnchor(int me, int x, int y, int z) {
        int idx = idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
        int a = self.anchor()[idx];
        if (a <= 0) return;
        int support = 0;
        for (int i = 0; i < 6; i++) {
            int n = get(x + DX[i], y + DY[i], z + DZ[i]);
            if (n < 0) { support = 6; break; }
            if (n > 0) {
                Voxels.K nk = Voxels.kind(n);
                if (nk == Voxels.K.STATIC || nk == Voxels.K.POWDER || nk == Voxels.K.LIQUID) support++;
            }
        }
        int next = Math.max(0, a - Math.max(1, Math.round((support >= 3 ? 4 : 8) / Voxels.passesPerTick())));
        self.anchor()[idx] = (short) next;
        // Cohesion is not motion, but the field must stay awake until the anchor releases; otherwise
        // a static globe sleeps with its anchor intact and never feels weight at all.
        busy = true;
    }

    private void magnetNudge(int id, int x, int y, int z) {
        // Ferromagnetic materials (and ferrofluid) are attracted toward nearby magnetic/electromagnetic sources.
        int chance = (id == Voxels.FERROFLUID) ? 2 : 5;
        if (r.nextInt(chance) != 0) return;
        for (int i = 0; i < 6; i++) {
            int d = (r.nextInt(6) + i) % 6;
            int nx = x + DX[d] * 2, ny = y + DY[d] * 2, nz = z + DZ[d] * 2;
            int nid = get(nx, ny, nz);
            if (nid > 0 && Voxels.isMagnetSource(nid)) {
                int tx = x + Integer.signum(nx - x);
                int ty = y + Integer.signum(ny - y);
                int tz = z + Integer.signum(nz - z);
                if (can(id, tx, ty, tz)) { swap(x, y, z, tx, ty, tz); recordMotion(tx, ty, tz, tx - x, ty - y, tz - z); busy = true; }
                return;
            }
        }
    }

    /**
     * True when at least one horizontal side of (x,y,z) is empty or gas: an exposed surface voxel
     * that may spread sideways even while the mass around it is still falling. Interior voxels
     * fully surrounded by liquid on all four sides keep falling straight instead of spreading.
     */
    private boolean exposedSide(int x, int y, int z) {
        for (int d = 0; d < 4; d++) {
            int nid = get(x + HX[d], y, z + HZ[d]);
            if (nid == 0 || Voxels.kind(nid) == Voxels.K.GAS) return true;
        }
        return false;
    }

    /**
     * Liquids seek level, one voxel at a time. Short runs keep water from streaking across the floor:
     * it oozes out of the way instead of running five pixels in a single step.
     */
    private boolean spread(int me, int x, int y, int z, boolean chained) {
        float lss = simTuning().liquidSpread;
        if (lss <= 0.0F) return false;
        boolean moltenFlow = Voxels.isMoltenMetal(me);
        boolean lava = me == Voxels.LAVA_ELEMENT;
        boolean waterLike = me == Voxels.WATER_ELEMENT || me == Voxels.DISTILLED_WATER || me == Voxels.SALTWATER || me == Voxels.BUBBLE_WATER;
        int visc = liquidViscosity(me);
        // Spread cooldown: after a successful spread the voxel rests 3 steps. Parallel updates
        // made every surface voxel chase the same notches in the same step - filling one opens
        // another - so settled surfaces rippled forever instead of calming.
        int cd = getSpreadCooldown(x, y, z);
        if (!chained && cd > 0) {
            setSpreadCooldown(x, y, z, cd - 1);
            return false;
        }
        float ownP = pressure(x, y, z);
        int stackDepth = columnHeight(x, y, z, me);
        int above = get(x, y + 1, z);
        boolean pressured = (above > 0 && Voxels.kind(above) == Voxels.K.LIQUID) || ownP > 4.0F;
        // Deterministic surface rest: a supported, unpressured voxel with no sideways drop has
        // nothing to do. The old settled gate only rested randomly (40%), so flat surfaces kept
        // swapping into notches at step rate forever (parallel-update churn = pool vibration).
        if (!pressured) {
            int below0 = get(x, y - 1, z);
            boolean supportedBelow = below0 > 0 && (below0 == me || Voxels.kind(below0) != Voxels.K.GAS);
            if (supportedBelow) {
                boolean sideDrop = false;
                for (int i = 0; i < 4 && !sideDrop; i++) {
                    if (get(x + HX[i], y, z + HZ[i]) == 0 && get(x + HX[i], y - 1, z + HZ[i]) == 0) sideDrop = true;
                }
                // Above 100% spread speed the pool keeps levelling sideways instead of resting
                // here: this gate (not range) was what kept flat pools from widening.
                if (!sideDrop && lss <= 1.0F) return false;
            }
        }
        int same = count(x, y, z, me);
        int volumeBoost = same + (pressured ? 2 : 0); // more nearby liquid = faster leveling
        // High-volume/pressured liquids should flow much faster.
        if (!pressured && volumeBoost < 4) {
            if (visc > 1 && r.nextInt(visc) != 0) return false;
            // Friction makes a settled puddle hold together. Pressure/volume overrides both. Every
            // liquid gets the low water-like gate: only genuinely thick substances resist.
            if (ownP <= 3.0F && r.nextFloat() < Voxels.friction(me) * (lava || moltenFlow ? 0.85F : waterLike ? 0.6F : 0.02F) / Math.max(0.25F, lss)) return false;
        } else {
            // Under pressure/volume, only very viscous gels keep some resistance.
            if (me == Voxels.GEL && r.nextInt(3) != 0) return false;
            if ((lava || moltenFlow) && r.nextInt(4) != 0) return false;
        }

        int source = sourceDist(x, y, z);
        // Short scan reach keeps a pool from flattening across a container in a few simulation steps.
        // Moves remain adjacent and pressure still widens the scan before the material cap below.
        int range = waterLike ? 5
                : me == Voxels.ACID ? 4
                : me == Voxels.OIL ? 4
                : lava ? 3
                : moltenFlow ? 3
                : visc > 1 ? 3 : 4;
        if (pressured) range += (waterLike ? 2 : 1);
        if (volumeBoost >= 4) range += 1;
        if (ownP > 10.0F) range += 1;
        range = Math.min(range, Math.max(4, sn)); // never scan farther than one field wide
        // The farther a pixel has travelled from its source, the weaker its sideways run: the pool
        // thins into smaller pixels instead of spreading forever (the renderer shrinks it as well).
        range = Math.max(2, range - source / (waterLike ? 64 : 48));
        // Horizontal travel limits bound liquid reach per step; the actual swap remains adjacent.
        int travelCap = waterLike ? 2 : me == Voxels.OIL ? 1 : lava ? 1
                : visc > 1 ? 1 : 2;
        range = Math.min(range, Math.max(1, travelCap));
        // Settled pools: only rest when fully supported and level, so lakes can still fill.
        if (!pressured && same >= 5) {
            int below = get(x, y - 1, z);
            boolean supported = below > 0 && (below == me || Voxels.kind(below) != Voxels.K.GAS);
            boolean hasRoom = false;
            for (int i = 0; i < 4 && !hasRoom; i++) {
                int nid = get(x + HX[i], y, z + HZ[i]);
                hasRoom = nid == 0;
                if (!hasRoom && get(x + HX[i], y - 1, z + HZ[i]) == 0) hasRoom = true;
            }
            if (supported && !hasRoom) return false;
            if (supported && ownP <= 0.5F && r.nextFloat() < (waterLike ? 0.40F : 0.18F) / Math.max(0.25F, lss)) return false;
        }
        // (Removed: CFD velocity-hint swap. It followed the pressure-solve velocity stored in the
        // shared vx/vy/vz arrays, which the solve rewrites every other step - the hint direction
        // flipped sign between solves and surface voxels ping-ponged sideways at step rate.)

        // Find the nearest edge: the direction whose floor drops soonest. A pool should level toward
        // its lowest rim instead of wandering randomly, which is what makes water read as a liquid.
        // Only a third of steps do the scan (and it is capped at 6 cells): a full 4x8 probe on every
        // spread call was one of the biggest tick costs in busy reactions.
        if ((visc <= 1 || r.nextInt(visc) == 0) && r.nextInt(3) == 0) {
            int edgeDx = 0, edgeDz = 0, edgeSteps = Integer.MAX_VALUE;
            int edgeScan = Math.min(range, 6);
            for (int i = 0; i < 4; i++) {
                int dx = HX[i], dz = HZ[i];
                int ex = x, ez = z;
                for (int st = 1; st <= edgeScan; st++) {
                    int next = get(ex + dx, y, ez + dz);
                    if (next != 0) break;
                    ex += dx; ez += dz;
                    if (get(ex, y - 1, ez) == 0) {
                        if (st < edgeSteps) { edgeSteps = st; edgeDx = dx; edgeDz = dz; }
                        break;
                    }
                }
            }
            if (edgeSteps != Integer.MAX_VALUE && tensionAllows(me, x, y, z, x + edgeDx, y, z + edgeDz)) {
                // One adjacent step toward the rim (recorded, glides like gas drift) instead of
                // teleporting straight to the rim cell: multi-cell snapped leaps at step rate
                // were the liquid surface vibration. Speed comes from repeated spread calls.
                swap(x, y, z, x + edgeDx, y, z + edgeDz);
                recordMotion(x + edgeDx, y, z + edgeDz, edgeDx, 0, edgeDz);
                setSpreadCooldown(x + edgeDx, y, z + edgeDz, spreadCooldown());
                for (int hi = 0; hi < 4; hi++) {
                    if (HX[hi] == edgeDx && HZ[hi] == edgeDz) { setHeading(x + edgeDx, y, z + edgeDz, hi); break; }
                }
                return true;
            }
        }

        // Prefer last spread's direction (80%): re-rolling the scan order every step let surface
        // voxels spread toward alternate rims on alternating steps (churn/vibration).
        int hd = getHeading(x, y, z);
        int s = hd >= 0 && hd < 4 && r.nextFloat() < headingKeep(0.9F) ? hd : r.nextInt(4);
        // Every reasonably thin liquid levels with several passes, not just water. "Liquid solids"
        // like mercury and molten metals used to crawl because they only got one scan per step.
        boolean thin = Voxels.kind(me) == Voxels.K.LIQUID && me != Voxels.GEL && me != Voxels.NAPALM;
        int passes;
        if (waterLike) passes = pressured ? 3 : (stackDepth >= 2 ? 1 : 2);
        else if (thin) passes = pressured ? 2 : (stackDepth >= 2 ? 1 : 2);
        else passes = 1;
        for (int pass = 0; pass < passes; pass++) {
            for (int i = 0; i < 4; i++) {
                int dx = HX[(s + i) & 3], dz = HZ[(s + i) & 3];
                int ex = x, ez = z, steps = 0;
                boolean drop = false;
                while (steps < range) {
                    int next = get(ex + dx, y, ez + dz);
                    if (next == 0) {
                        float targetP = pressure(ex + dx, y, ez + dz);
                        if (targetP > ownP + 6.0F && ownP < 40.0F) break;  // do not climb a pressure hill
                        ex += dx;
                        ez += dz;
                        steps++;
                        if (get(ex, y - 1, ez) == 0) drop = true;   // there is somewhere lower to go
                        // don't run too far past the first drop when unpressured, but allow a little spill.
                        if (drop && !pressured && steps >= 3) break;
                    } else if (next > 0 && Voxels.kind(next) == Voxels.K.LIQUID
                            && Voxels.sinkWeight(me) > Voxels.sinkWeight(next)) {
                        // Push through lighter liquid sideways - adjacent only (steps==0). A leap
                        // over the empty run to reach it teleports; the 1-step move below handles
                        // the empty-run case when the direction otherwise qualifies.
                        if (steps > 0) break;
                        if (!tensionAllows(me, x, y, z, ex + dx, y, ez + dz)) break;
                        swap(x, y, z, ex + dx, y, ez + dz);
                        recordMotion(ex + dx, y, ez + dz, dx, 0, dz);
                        setSpreadCooldown(ex + dx, y, ez + dz, spreadCooldown());
                        return true;
                    } else break;
                }
                if (steps > 0) {
                    // Anti-jitter gate: sideways spread needs a downhill reason - a drop below
                    // the destination, or destination pressure actually lower than ours. The old
                    // pressured/volume exemptions let settled-pool voxels swap sideways at equal
                    // pressure every step, chasing surface notches forever (pool vibration).
                    float destP = pressure(x + dx, y, z + dz);
                    // Anti-jitter gate: sideways spread needs a downhill reason - a drop below
                    // the destination, lower destination pressure, or a genuinely lower liquid
                    // column there. The column test is a monotonic potential (moving only from
                    // taller to shorter columns cannot oscillate), replacing the spread-speed-
                    // scaled coin flip that let blobs shuffle sideways forever.
                    if (!drop && destP >= ownP - 1.0F
                            && columnHeight(x + dx, y, z + dz, me) >= stackDepth) continue;
                    // One adjacent step (recorded), not a leap to the furthest scanned cell.
                    if (!tensionAllows(me, x, y, z, x + dx, y, z + dz)) continue;
                    swap(x, y, z, x + dx, y, z + dz);
                    recordMotion(x + dx, y, z + dz, dx, 0, dz);
                    setHeading(x + dx, y, z + dz, (s + i) & 3);
                    setSpreadCooldown(x + dx, y, z + dz, spreadCooldown());
                    return true;
                }
            }
        }
        return false;
    }

    /* ------------------------------------------------- liquid splash / surface tension */

    /** Relative viscosity used by both spreading and splashing (1 = water-like). */
    private int liquidViscosity(int id) {
        if (id == Voxels.GEL) return 10;
        if (id == Voxels.NAPALM) return 4;
        if (id == Voxels.OOBLECK) return 6;
        if (id == Voxels.LAVA_ELEMENT) return 6;
        if (Voxels.isMoltenMetal(id)) return 4;
        return 1;
    }

    /**
     * Chance an exposed falling liquid voxel deforms diagonally instead of falling straight.
     * Water-like liquids deform readily; viscous ones hold together. Base 0.55, lower for
     * thicker liquids, clamped to a narrow band so deformation stays controlled.
     */
    private float liquidDeformChance(int id) {
        return Math.max(0.15F, Math.min(0.65F, 0.55F - (liquidViscosity(id) - 1) * 0.05F));
    }

    /** Sideways budget carried by the voxel at (x,y,z), across field boundaries. */
    private int splashAt(int x, int y, int z) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return 0;
            owner = cells[lastSlot];
        }
        VoxelSim s = owner.sim();
        return s.splashBudget[s.idxI(Math.floorMod(x, s.sn), Math.floorMod(y, s.sn), Math.floorMod(z, s.sn))] & 0xFF;
    }

    /** Stores a sideways budget on the voxel now at (x,y,z), in whichever field owns it. */
    private void setSplash(int x, int y, int z, int v) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        VoxelSim s = owner.sim();
        s.splashBudget[s.idxI(Math.floorMod(x, s.sn), Math.floorMod(y, s.sn), Math.floorMod(z, s.sn))] = (byte) Math.max(0, Math.min(255, v));
    }

    /**
     * One checked sideways cell of the impact splash. The current heading is tried first when it
     * is open; otherwise a deterministic random direction is chosen. Viscosity only lowers the
     * chance of moving - collision, occupancy and support are the ordinary swap checks.
     */
    private boolean splashStep(int me, int x, int y, int z) {
        int visc = liquidViscosity(me);
        float resist = Math.min(0.85F, (visc - 1) * 0.12F + Voxels.friction(me) * 0.35F);
        if (r.nextFloat() < resist) return false;
        int hd = getHeading(x, y, z);
        if (hd >= 0 && hd < 4 && splashDir(me, x, y, z, hd)) return true;
        int start = r.nextInt(4);
        for (int i = 0; i < 4; i++) {
            int d = (start + i) & 3;
            if (d == hd) continue;
            if (splashDir(me, x, y, z, d)) return true;
        }
        return false;
    }

    private boolean splashDir(int me, int x, int y, int z, int d) {
        int dx = HX[d], dz = HZ[d];
        int tx = x + dx, tz = z + dz;
        if (!can(me, tx, y, tz)) return false;
        if (!tensionAllows(me, x, y, z, tx, y, tz)) return false;
        if (!swap(x, y, z, tx, y, tz)) return false;
        recordMotion(tx, y, tz, dx, 0, dz);
        setHeading(tx, y, tz, d);
        return true;
    }

    /** Same-element face neighbours around a cell, optionally skipping one cell (the mover). */
    private int sameElemNeighbours(int x, int y, int z, int me, int skipX, int skipY, int skipZ) {
        int n = 0;
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (nx == skipX && ny == skipY && nz == skipZ) continue;
            if (get(nx, ny, nz) == me) n++;
        }
        return n;
    }

    /** Material surface-tension strength (0..1): water 0.35, mercury 0.8, oil 0.15. */
    private float surfaceTensionStrength(int id) {
        if (id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.SALTWATER
                || id == Voxels.BUBBLE_WATER || id == Voxels.HEAVY_WATER) return 0.35F;
        if (id == Voxels.MERCURY) return 0.8F;
        if (id == Voxels.OIL) return 0.15F;
        return Math.min(0.6F, 0.15F + (liquidViscosity(id) - 1) * 0.05F);
    }

    /**
     * Surface tension gate for sideways and diagonal liquid movement. Straight-down falling is
     * always allowed; otherwise a move that would reduce the number of same-element neighbours is
     * rejected with a probability that grows with the deficit and the material strength.
     */
    private boolean tensionAllows(int me, int x, int y, int z, int tx, int ty, int tz) {
        if (Voxels.kind(me) != Voxels.K.LIQUID) return true;
        if (tx == x && tz == z && ty == y - 1) return true;
        int cur = sameElemNeighbours(x, y, z, me, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE);
        int dst = sameElemNeighbours(tx, ty, tz, me, x, y, z);
        int delta = dst - cur;
        if (delta >= 0) return true;
        float p = surfaceTensionStrength(me) * Math.min(1.0F, -delta / 3.0F);
        return r.nextFloat() >= p;
    }

    /**
     * Gases: Powder Toy style buoyancy + mild pressure advection.
     * Flame/steam rise hard; cool smoke falls like fine dust; hot smoke rises; heavy gases sink.
     */
    private void drift(int me, int x, int y, int z) {
        int dens = Voxels.density(me);
        // Prefer air-grid wind when strong (PT particles ride pressure)
        int a = (x >> 2) + airN() * ((y >> 2) + airN() * (z >> 2));
        float vx = self.air()[1][a], vy = self.air()[2][a], vz = self.air()[3][a];
        float sp = Math.abs(vx) + Math.abs(vy) + Math.abs(vz);
        float ownP = pressure(x, y, z);
        // Heading persistence across steps: keep last step's direction 75% of the time -
        // re-rolling every step made gas voxels random-walk in place (smooth vibration).
        int heading = getHeading(x, y, z);
        int d = heading >= 0 && heading < 6 && r.nextFloat() < headingKeep(0.75F)
                ? heading : gasDir(me, x, y, z, dens, sp, vx, vy, vz);
        heading = d;
        int steps = Math.max(1, Math.round(Voxels.flowSteps(
                (me == Voxels.STEAM || me == Voxels.RAD_STEAM || me == Voxels.MERCURY_VAPOR) ? 5
                : (sp > 1.2F || ownP > 20.0F) ? 4 : 2)));
        int cx = x, cy = y, cz = z;
        for (int s = 0; s < steps; s++) {
            int tx = cx + DX[d], ty = cy + DY[d], tz = cz + DZ[d];
            int dest = get(tx, ty, tz);
            if (dest == 0) {
                swap(cx, cy, cz, tx, ty, tz);
                cx = tx; cy = ty; cz = tz;
            } else if (dest > 0 && Voxels.kind(dest) == Voxels.K.GAS
                    && (d == 2 ? Voxels.sinkWeight(me) < Voxels.sinkWeight(dest)
                        : d == 3 ? Voxels.sinkWeight(me) > Voxels.sinkWeight(dest)
                        : me != dest)) {
                // Density stratification (from TPT's per-gas Gravity/Weight): a light gas only
                // rises into a heavier one, a heavy gas only sinks into a lighter one, and
                // sideways it can mix.
                swap(cx, cy, cz, tx, ty, tz);
                cx = tx; cy = ty; cz = tz;
            } else {
                // Blocked going up or down: slide along the ceiling or floor instead of sticking.
                if (d == 2 || d == 3) {
                    int side = r.nextInt(4);
                    if (get(cx + HX[side], cy, cz + HZ[side]) == 0) {
                        swap(cx, cy, cz, cx + HX[side], cy, cz + HZ[side]);
                        cz += HZ[side]; cx += HX[side];
                    } else {
                        int side2 = (side + 1 + r.nextInt(3)) & 3;
                        if (get(cx + HX[side2], cy, cz + HZ[side2]) == 0) {
                            swap(cx, cy, cz, cx + HX[side2], cy, cz + HZ[side2]);
                            cz += HZ[side2]; cx += HX[side2];
                        }
                    }
                }
                break;
            }
            if (me == Voxels.STEAM || me == Voxels.RAD_STEAM || me == Voxels.MERCURY_VAPOR) {
                // All steam types rise briskly with gentle organic billow.
                d = (r.nextFloat() < 0.22F) ? (r.nextInt(4) < 2 ? (r.nextBoolean() ? 0 : 1) : (r.nextBoolean() ? 4 : 5)) : 2;
            } else if (me == Voxels.FLAME
                    || (me == Voxels.SMOKE && temp(cx, cy, cz) > 180.0F)) {
                // Billow organically while rising instead of shooting straight up in blocky columns.
                d = (r.nextFloat() < 0.40F) ? (r.nextInt(4) < 2 ? (r.nextBoolean() ? 0 : 1) : (r.nextBoolean() ? 4 : 5)) : 2;
            } else if (sp > 0.8F && r.nextBoolean()) {
                if (Math.abs(vx) >= Math.abs(vy) && Math.abs(vx) >= Math.abs(vz)) d = vx > 0 ? 0 : 1;
                else if (Math.abs(vy) >= Math.abs(vz)) d = vy > 0 ? 2 : 3;
                else d = vz > 0 ? 4 : 5;
            } else if (s == 0 && r.nextBoolean()) {
                // Diffusion re-roll, but keep the current heading 70% of the time: a cloud still
                // branches and wisps, without every voxel reversing direction every step.
                if (heading < 0 || r.nextFloat() >= headingKeep(0.7F)) d = gasDir(me, cx, cy, cz, dens, sp, vx, vy, vz);
                else d = heading;
            }
            heading = d;
        }
        setHeading(cx, cy, cz, heading);
        recordMotion(cx, cy, cz, cx - x, cy - y, cz - z);
        // Stagnant gas dissolves. A voxel that could not move at all - boxed in, wedged at a
        // field edge, or held back by the field cap - used to sit there forever and form a
        // pile at the border. It now ages instead, so plumes always dissipate.
        if (cx == x && cy == y && cz == z && r.nextInt(8) == 0) {
            int at = idxI(x, y, z);
            int l = self.life()[at] & 0xFF;
            if (l > 0) self.life()[at] = (byte) (l - 1);
        }
    }

    /** One heading choice for a gas voxel: pressure, wind, cohesion, buoyancy, then weight. */
    private int gasDir(int me, int x, int y, int z, int dens, float sp, float vx, float vy, float vz) {
        // Pressure response: light matter is shoved harder (PT-style)
        float pressureSensitivity = 1.05F - Math.min(0.7F, dens / 55.0F);
        float ownP = pressure(x, y, z);
        int clump = sameKindDirection(me, x, y, z);
        int d;
        if (ownP > 8.0F && r.nextFloat() < 0.65F) {
            d = lowerPressureDirection(x, y, z, ownP);
        } else if (sp > 0.35F && r.nextFloat() < 0.28F + 0.42F * pressureSensitivity * Math.min(2.0F, sp)) {
            if (Math.abs(vx) >= Math.abs(vy) && Math.abs(vx) >= Math.abs(vz)) d = vx > 0 ? 0 : 1;
            else if (Math.abs(vy) >= Math.abs(vz)) d = vy > 0 ? 2 : 3;
            else d = vz > 0 ? 4 : 5;
        } else if (clump >= 0 && r.nextFloat() < (me == Voxels.SMOKE ? 0.15F : 0.35F)) {
            // Keep some cohesion, but don't let clumping freeze flow (smoke clots least).
            d = clump;
        } else if (me == Voxels.FLAME) {
            d = r.nextInt(10) < 8 ? 2 : r.nextInt(6);
        } else if (me == Voxels.STEAM || me == Voxels.RAD_STEAM || me == Voxels.MERCURY_VAPOR) {
            d = r.nextInt(10) < 9 ? 2 : r.nextInt(6);
        } else if (me == Voxels.SMOKE) {
            // Smoke billows sideways and only slowly settles: it should wisp, not clot.
            boolean hotSmoke = temp(x, y, z) > 180.0F;
            if (hotSmoke) {
                d = r.nextInt(10) < 7 ? 2 : r.nextInt(6);
            } else {
                int roll = r.nextInt(10);
                if (roll < 5) d = r.nextBoolean() ? 4 : 5;        // sideways along Z
                else if (roll < 8) d = r.nextBoolean() ? 0 : 1;   // sideways along X
                else if (roll < 9) d = 3;                          // occasional slow sink
                else d = 2;                                       // occasional rise
            }
        } else if (dens >= 10) {
            d = r.nextInt(10) < 7 ? 3 : r.nextInt(6);
        } else {
            // even the lightest haze feels a little gravity on some ticks
            d = r.nextInt(10) == 0 ? 3 : r.nextInt(6);
        }
        return d;
    }

    /** A random direction towards a touching voxel of the same gas, or -1 when it is alone. */
    private int sameKindDirection(int me, int x, int y, int z) {
        int found = -1, n = 0;
        for (int d = 0; d < 6; d++) {
            if (get(x + DX[d], y + DY[d], z + DZ[d]) != me) continue;
            n++;
            if (r.nextInt(n) == 0) found = d;
        }
        return found;
    }

    /** A free neighbour with the lowest particle pressure; keeps a compressed cloud from expanding. */
    private int lowerPressureDirection(int x, int y, int z, float ownP) {
        int best = -1;
        float lowest = ownP;
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            int id = get(nx, ny, nz);
            if (id > 0 && Voxels.kind(id) != Voxels.K.GAS) continue;
            float p = pressure(nx, ny, nz);
            if (p < lowest) {
                lowest = p;
                best = d;
            }
        }
        return best >= 0 ? best : r.nextInt(6);
    }

    /**
     * Solids are nearly immovable: a whole wall or floor never shifts. Only a lone floating fragment
     * (empty below and at most one sideways neighbour) can settle down, and it does so slowly. Most
     * fragments are anchored by their position hash until heat unlocks them; cooling anchors them again.
     */
    private void settleStatic(int id, int x, int y, int z) {
        if (id == Voxels.DMND) return; // diamond defies gravity
        if (isGravSource(id)) return;  // wells float in place: never shed, never creep
        // GRAV core voxels remain packed; the old undersurface creep produced the downward jet.
        if (id == Voxels.GRAVITY && nearestGravSourceWithin3(x, y, z) >= 0) return;
        // Bridge posts are structure: they anchor spans and must never creep or shed.
        if (id == Voxels.BRIDGE_POST || id == Voxels.BRIDGE_PLANK || id == Voxels.ROPE) return;
        if (get(x, y - 1, z) != 0) return; // supported
        // Structure never creeps. A voxel that touches ANYTHING - above all the mass above it -
        // is part of a whole and stays where it was built; the old "<= 1 sideways support" test
        // let blob undersides shed a pixel tail one voxel at a time (grav shared that tail).
        // Only a fully isolated stray voxel may settle down.
        for (int i = 0; i < 6; i++) if (get(x + DX[i], y + DY[i], z + DZ[i]) != 0) return;
        float soft = Voxels.softenTemp(id);
        boolean hot = soft > 0 && temp(x, y, z) >= soft;
        // A fully isolated, unsupported voxel always settles: the old hash/roll gate left 75%
        // of strays hovering forever (dotted leftovers from sparse brush emission).
        if (hot && r.nextInt(2) != 0) return;
        if (fall(id, x, y, z)) recordMotion(mvX, mvY, mvZ, mvX - x, mvY - y, mvZ - z);
    }

    /** Powered LEDs keep their chosen hue and tint only the six touching voxels. */
    private void updateLed(int id, int x, int y, int z) {
        if (!Voxels.isLed(id) || !self.sealed() || self.level() == null || self.blockPos() == null) return;
        int color = Voxels.ledColor(id);
        boolean powered = self.level().hasNeighborSignal(self.blockPos());
        if (self.level() instanceof ServerLevel server) {
            powered |= RedstoneWire.signalAt(server, self.blockPos()) > 0;
        }
        int ownTint = powered ? color : 0;
        if (tintAt(x, y, z) != ownTint) setTint(x, y, z, ownTint);
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            int neighbour = get(nx, ny, nz);
            if (neighbour > 0 && !Voxels.isLed(neighbour)) {
                int tint = powered ? blend(Voxels.color(neighbour), color, 0.32F) : 0;
                if (tintAt(nx, ny, nz) != tint) setTint(nx, ny, nz, tint);
            }
        }
    }

    private void updatePoweredLeds() {
        if (!self.sealed() || self.level() == null || self.blockPos() == null) return;
        short[] cells = self.c();
        int mask = sn - 1;
        for (int i = 0; i < cells.length; i++) {
            int id = cells[i];
            if (!Voxels.isLed(id)) continue;
            updateLed(id, i & mask, (i >> snShift) & mask, i >> (snShift * 2));
        }
    }

    /* ------------------------------------------------------------ energy particles */

    /** Directions perpendicular to each move direction, used when a bounce needs a free side. */
    private static final int[][] PERP = {{2, 4}, {2, 4}, {0, 4}, {0, 4}, {0, 2}, {0, 2}};

    /** Steps a Tron light-beam tail glows before fading out (about 0.8 s at 20 tps). */
    private static final int TRON_TRAIL_LIFE = 16;

    /**
     * Powder Toy energy particles (NEUT, ELEC, PHOT, PROT): weight -1, no drag, no settling. Each one
     * stores its travel direction (in {@code exposure}) and shoots several voxels a tick, mirroring off
     * anything solid it hits - so a single photon ricochets around a sealed chamber until it fades.
     */
    private void bounce(int x, int y, int z) {
        int me = self.c()[idxI(x, y, z)];
        int dir = self.exposure()[idxI(x, y, z)] & 0xFF;
        if (dir >= 6) {
            dir = r.nextInt(6);
            self.exposure()[idxI(x, y, z)] = (byte) dir;
        }
        // energy does not loiter in a ball: a knot of particles scatters apart
        int knots = 0;
        for (int d = 0; d < 6; d++) {
            int t = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (t > 0 && Voxels.isEnergy(t)) knots++;
        }
        if (knots >= PowderConfig.ENERGY_SCATTER_KNOTS.get() || r.nextInt(5) == 0) dir = r.nextInt(6);
        // a rare downward bend gives light a faint pull without breaking its ricochet feel
        if ((dir == 0 || dir == 1 || dir == 4 || dir == 5)
                && r.nextFloat() < PowderConfig.ENERGY_BEND_CHANCE.get().floatValue()) dir = 3;
        int steps = (PowderConfig.ENERGY_BOUNCE_MIN_STEPS.get()
                + r.nextInt(PowderConfig.ENERGY_BOUNCE_EXTRA_STEPS.get() + 1)) * 2;
        // Volatile fast particles get a tighter range to reduce lag and feel more controllable.
        if (me == Voxels.PHOTON || me == Voxels.BLUE_PHOTON || me == Voxels.RED_PHOTON) {
            steps = Math.min(steps, 4 + r.nextInt(4)); // short light hops
        } else if (me == Voxels.ELECTRON) {
            steps = Math.min(steps, 4 + r.nextInt(6)); // quick but shorter arcs
        } else if (me == Voxels.NEUTRON || me == Voxels.PROTON) {
            steps = Math.min(steps, 6 + r.nextInt(6));
        } else if (me == Voxels.SPRK) {
            steps = 2 + r.nextInt(4); // irl sparks: short, erratic pops
        }
        int cx = x, cy = y, cz = z;
        boolean mirrorLock = false;
        for (int s = 0; s < steps; s++) {
            // Sparks/energy spray erratically instead of flying one direction. A step that just
            // reflected off mirror gel keeps its exact mirrored direction (no re-scatter).
            if (mirrorLock) {
                mirrorLock = false;
            } else if (me == Voxels.SPRK) {
                dir = r.nextInt(6);
                if (r.nextInt(3) == 0) dir = 3; // sparks fall
            } else {
                // Energy should scatter in all directions, not march in one fixed lane.
                if (r.nextInt(3) == 0) {
                    dir = r.nextInt(6);
                } else if (s > 0 && r.nextInt(2) == 0) {
                    dir = PERP[dir][r.nextInt(2)];
                }
            }
            int tx = cx + DX[dir], ty = cy + DY[dir], tz = cz + DZ[dir];
            if (passable(me, tx, ty, tz)) {
                swap(cx, cy, cz, tx, ty, tz);
                // swap() carries the direction along with the particle; keep it explicit for clarity
                setExposure(tx, ty, tz, dir);
                cx = tx;
                cy = ty;
                cz = tz;
                continue;
            }
            // hit something: it does damage on contact, then bounces off along a free reflected direction
            // A reflection-gel surface is a clean mirror: reverse the blocked axis and absorb nothing.
            if (get(tx, ty, tz) == Voxels.REFLECTION_GEL) {
                int mirror = (dir & 1) == 0 ? dir + 1 : dir - 1;
                dir = passable(me, cx + DX[mirror], cy + DY[mirror], cz + DZ[mirror])
                        ? mirror : reflect(me, dir, cx, cy, cz);
                mirrorLock = true;
                continue;
            }
            energyImpact(me, cx, cy, cz, tx, ty, tz);
            dir = reflect(me, dir, cx, cy, cz);
            if (dir < 0) {
                recordMotion(cx, cy, cz, cx - x, cy - y, cz - z);
                return;
            }
        }
        recordMotion(cx, cy, cz, cx - x, cy - y, cz - z);
    }

    /** Energy flies through empty space, gases and (for photons) glass; matter is what it hits. */
    private boolean passable(int me, int x, int y, int z) {
        int t = get(x, y, z);
        if (t == 0) return true;
        if (t < 0) return false;
        if (Voxels.kind(t) == Voxels.K.GAS) return true;
        return me == Voxels.PHOTON && t == Voxels.GLASS;   // light shines through glass
    }

    /** Energy particles react with each other: fusion, neutralisation, scattering. */
    private boolean energyPair(int id, int x, int y, int z) {
        if (id == Voxels.PROTON) {
            int d = randomNeighbour(x, y, z, Voxels.ELECTRON);
            if (d >= 0 && r.nextInt(3) == 0) {
                // proton + electron -> a hydrogen atom, with a flash and a puff of pressure
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.HYDROGEN, 200.0F);
                addAirHeat(x, y, z, 120.0F);
                addPressure(x, y, z, 4.0F);
                return true;
            }
        }
        if (id == Voxels.NEUTRON) {
            int d = randomNeighbour(x, y, z, Voxels.PROTON);
            if (d >= 0 && r.nextInt(4) == 0) {
                // neutron capture: proton + neutron -> deuterium
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.DEUTERIUM, 250.0F);
                addAirHeat(x, y, z, 160.0F);
                return true;
            }
        }
        if (id == Voxels.PHOTON) {
            int d = randomNeighbour(x, y, z, Voxels.ELECTRON);
            if (d >= 0 && r.nextInt(8) == 0) {
                // the photon is absorbed and the electron is kicked into a new, faster path
                int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                put(x, y, z, 0, AMBIENT);
                setTemp(tx, ty, tz, Math.min(3000.0F, temp(tx, ty, tz) + 400.0F));
                setExposure(tx, ty, tz, r.nextInt(6));
                addAirHeat(x, y, z, 90.0F);
                return true;
            }
        }
        if (id == Voxels.ELECTRON) {
            int d = randomNeighbour(x, y, z, Voxels.PHOTON);
            if (d >= 0 && r.nextInt(10) == 0) {
                // electron scatters a photon: both change course, the gas warms
                setExposure(x, y, z, r.nextInt(6));
                setExposure(x + DX[d], y + DY[d], z + DZ[d], r.nextInt(6));
                addAirHeat(x, y, z, 60.0F);
                return false;
            }
        }
        return false;
    }

    /**
     * What an energy particle does to the matter it slams into: photons burn, protons roast,
     * neutrons shatter light matter, electrons chill (and crack water into hydrogen and oxygen).
     */
    private void energyImpact(int me, int cx, int cy, int cz, int tx, int ty, int tz) {
        int t = get(tx, ty, tz);
        if (t <= 0) return;
        Voxels.K k = Voxels.kind(t);
        float heat = 0.0F;
        if (me == Voxels.PHOTON || me == Voxels.BLUE_PHOTON || me == Voxels.RED_PHOTON) heat = 55.0F;
        else if (me == Voxels.PROTON) heat = 90.0F;
        else if (me == Voxels.NEUTRON) heat = 25.0F;
        else if (me == Voxels.ELECTRON) heat = -70.0F;
        if (heat != 0.0F) {
            setTemp(tx, ty, tz, Math.max(-90.0F, Math.min(3200.0F, temp(tx, ty, tz) + heat)));
        }
        // A hard particle hit bursts a worm into blood instead of only heating it. Keep the blood
        // cool so it does not instantly clot back into dirt.
        if (Voxels.isWormSegment(t) && (me == Voxels.PROTON || me == Voxels.NEUTRON)) {
            put(tx, ty, tz, Voxels.BLOOD, AMBIENT);
            changed = true;
            return;
        }
        if (me == Voxels.NEUTRON && (k == Voxels.K.POWDER || k == Voxels.K.LIQUID) && r.nextInt(100) < 20) {
            // Neutrons knock light matter apart; only a fraction of hits leave radioactive vapour.
            put(tx, ty, tz, rollRadSteam() ? Voxels.RAD_STEAM : 0, 200.0F);
            changed = true;
            return;
        }
        if (me == Voxels.PHOTON && Voxels.ignite(t) > 0 && r.nextInt(100) < 30) {
            put(tx, ty, tz, Voxels.FLAME, 700.0F);
            return;
        }
        if (me == Voxels.ELECTRON && t == Voxels.WATER_ELEMENT && r.nextInt(100) < 10) {
            put(tx, ty, tz, r.nextBoolean() ? Voxels.HYDROGEN : Voxels.OXYGEN, 30.0F);
            changed = true;
        }
    }

    /** Mirrors the blocked axis, then picks whichever reflected direction is free (stays bouncy in corners). */
    private int reflect(int me, int dir, int x, int y, int z) {
        int back = (dir & 1) == 0 ? dir + 1 : dir - 1;
        int[] perp = PERP[dir];
        int start = r.nextInt(3);
        for (int i = 0; i < 3; i++) {
            int cand = switch ((start + i) % 3) {
                case 0 -> back;
                case 1 -> perp[0];
                default -> perp[1];
            };
            if (passable(me, x + DX[cand], y + DY[cand], z + DZ[cand])) return cand;
        }
        return -1;
    }

    /** Writes the travel direction into a voxel's exposure byte (energy particles only). */
    private void setExposure(int x, int y, int z, int v) {
        if (look(x, y, z) == 3) {
            cells[lastSlot].exposure()[idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn))] = (byte) v;
        }
    }

    /* ------------------------------------------------------------ air (pressure and wind) */

    /** Adds wind to the local coarse air cell, making gusts more present near fire/explosions. */
    private void addWind(int x, int y, int z, float wx, float wy, float wz) {
        int a = airIdx(x, y, z);
        if (a < 0 || a >= self.air()[1].length) return;
        self.air()[1][a] = nz(Math.max(-4.5F, Math.min(4.5F, self.air()[1][a] + wx)));
        self.air()[2][a] = nz(Math.max(-4.5F, Math.min(4.5F, self.air()[2][a] + wy)));
        self.air()[3][a] = nz(Math.max(-4.5F, Math.min(4.5F, self.air()[3][a] + wz)));
        airBusy = true;
        busy = true;
    }

    /**
     * Adds pressure to the voxels at (and immediately around) a reaction site. The coarse air grid still
     * carries wind, but the pressure that drives phase changes and reactions is stored on the particles.
     */
    private void addPressure(int x, int y, int z, float amount) {
        boolean applied = false;
        if (look(x, y, z) == 3 && get(x, y, z) > 0) {
            setPressure(x, y, z, pressure(x, y, z) + amount);
            applied = true;
        }
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (get(nx, ny, nz) <= 0) continue;
            setPressure(nx, ny, nz, pressure(nx, ny, nz) + amount * 0.55F);
            applied = true;
        }
        if (!applied && look(x, y, z) == 3) setPressure(x, y, z, pressure(x, y, z) + amount);
        // Mirror a share into the coarse air grid so pressure visibly drives wind/flow.
        int a = airIdx(x, y, z);
        if (a >= 0 && a < self.air()[0].length) {
            float ap = Math.max(-450.0F, Math.min(450.0F, self.air()[0][a] + amount * 1.35F));
            self.air()[0][a] = Math.abs(ap) < DENORM ? 0.0F : ap;
            airBusy = true;
            busy = true;
        }
    }

    /**
     * Air-grid sample at a block-local coarse cell (ax, ay, az may run from -1 to 4). Cells that fall
     * in a neighbouring block are read from that block, so pressure and wind cross block borders.
     */
    private float av(int w, int ax, int ay, int az, float fallback) {
        int an = airN();
        int st = look(ax * 4, ay * 4, az * 4);
        if (st == 3) {
            FieldOwner vb = cells[lastSlot];
            if (w < 0 || w >= vb.air().length) return fallback;
            int van = Math.max(1, vb.simN() / 4);
            int lx = Math.floorMod(ax, van), ly = Math.floorMod(ay, van), lz = Math.floorMod(az, van);
            int idx = lx + van * (ly + van * lz);
            return idx < vb.air()[w].length ? vb.air()[w][idx] : fallback;
        }
        // Cached open air (st == 1): the neighbour cache already resolved it - no world lookup.
        if (st == 1) return openAirFallback(w, fallback);
        if (!(self.level() instanceof net.minecraft.server.level.ServerLevel sl)) return fallback;
        BlockPos p = self.blockPos().offset(Math.floorDiv(ax, an), Math.floorDiv(ay, an), Math.floorDiv(az, an));
        if (sl.isOutsideBuildHeight(p) || !sl.hasChunkAt(p)) return openAirFallback(w, fallback);
        if (sl.getBlockEntity(p) instanceof FieldOwner vb) {
            if (w < 0 || w >= vb.air().length) return fallback;
            int van = Math.max(1, vb.simN() / 4);
            int lx = Math.floorMod(ax, van), ly = Math.floorMod(ay, van), lz = Math.floorMod(az, van);
            int idx = lx + van * (ly + van * lz);
            return idx < vb.air()[w].length ? vb.air()[w][idx] : fallback;
        }
        // Open space (no dust field): treat as a large ambient box, not a hard/random border.
        return openAirFallback(w, fallback);
    }

    private float openAirFallback(int w, float fallback) {
        return switch (w) {
            case 0 -> PowderConfig.AMBIENT_PRESSURE.get().floatValue();
            case 1, 2, 3 -> 0.0F;
            case 4 -> PowderConfig.ambientTemp();
            case 5 -> 0.25F;
            default -> fallback;
        };
    }

    /**
     * CFD-style air solver on the coarse grid (stable-fluid inspired):
     * 1) apply buoyancy/forces, 2) advect velocity/temp/humidity, 3) compute divergence,
     * 4) Jacobi pressure solve, 5) project velocity to near-divergence-free.
     */
    private void airStep() {
        float[][] src = self.air();
        int an = Math.max(1, self.simN() / 4);
        int asz = an * an * an;
        if (airScratch == null || airScratch.length < 8 || airScratch[0].length != asz) {
            airScratch = new float[][]{ new float[asz], new float[asz], new float[asz], new float[asz], new float[asz], new float[asz], new float[asz], new float[asz] };
        }
        float[] p0 = airScratch[0];
        float[] vx0 = airScratch[1];
        float[] vy0 = airScratch[2];
        float[] vz0 = airScratch[3];
        float[] t0 = airScratch[4];
        float[] h0 = airScratch[5];
        float[] div = airScratch[6];
        float[] p1 = airScratch[7];
        System.arraycopy(src[0], 0, p0, 0, asz);
        System.arraycopy(src[1], 0, vx0, 0, asz);
        System.arraycopy(src[2], 0, vy0, 0, asz);
        System.arraycopy(src[3], 0, vz0, 0, asz);
        System.arraycopy(src[4], 0, t0, 0, asz);
        if (src.length > 5) System.arraycopy(src[5], 0, h0, 0, asz); else Arrays.fill(h0, 0.25F);
        Arrays.fill(div, 0.0F);
        Arrays.fill(p1, 0.0F);

        boolean live = false;
        float ambP = PowderConfig.AMBIENT_PRESSURE.get().floatValue();
        float ambT = PowderConfig.ambientTemp();
        float ambH = 0.25F;
        float vort = 0.86F + PowderConfig.VORTICITY.get().floatValue() * 0.22F;
        float dt = 0.9F;

        // 1) Forces (buoyancy + pressure gradient from existing field) + damping.
        for (int az = 0; az < an; az++) {
            for (int ay = 0; ay < an; ay++) {
                for (int ax = 0; ax < an; ax++) {
                    int i = ax + an * (ay + an * az);
                    float pxp = av(0, ax + 1, ay, az, p0[i]), pxm = av(0, ax - 1, ay, az, p0[i]);
                    float pyp = av(0, ax, ay + 1, az, p0[i]), pym = av(0, ax, ay - 1, az, p0[i]);
                    float pzp = av(0, ax, ay, az + 1, p0[i]), pzm = av(0, ax, ay, az - 1, p0[i]);
                    float vx = (src[1][i] + (pxm - pxp) * 0.10F) * vort;
                    float vy = (src[2][i] + (pym - pyp) * 0.10F) * vort;
                    float vz = (src[3][i] + (pzm - pzp) * 0.10F) * vort;
                    // Buoyancy from the ideal-gas density ratio: rho ~ 1/T, so the upward
                    // acceleration is g*(T - T_amb)/T (Kelvin), not a linear guess in Celsius.
                    float tK = Math.max(1.0F, src[4][i] + 273.15F);
                    float ambK = Math.max(1.0F, ambT + 273.15F);
                    vy += Math.max(-0.25F, Math.min(0.25F, (tK - ambK) / tK * 0.35F));
                    vy += (h0[i] - ambH) * 0.004F;
                    vx0[i] = nz(Math.max(-4.5F, Math.min(4.5F, vx)));
                    vy0[i] = nz(Math.max(-4.5F, Math.min(4.5F, vy)));
                    vz0[i] = nz(Math.max(-4.5F, Math.min(4.5F, vz)));
                }
            }
        }

        // 2) Advect velocity/temp/humidity (semi-Lagrangian, coarse grid).
        for (int az = 0; az < an; az++) {
            for (int ay = 0; ay < an; ay++) {
                for (int ax = 0; ax < an; ax++) {
                    int i = ax + an * (ay + an * az);
                    float sx = ax - vx0[i] * dt;
                    float sy = ay - vy0[i] * dt;
                    float sz = az - vz0[i] * dt;
                    src[1][i] = nz(sampleAirVel(1, sx, sy, sz, vx0[i]));
                    src[2][i] = nz(sampleAirVel(2, sx, sy, sz, vy0[i]));
                    src[3][i] = nz(sampleAirVel(3, sx, sy, sz, vz0[i]));
                    src[4][i] = sampleAirScalar(4, sx, sy, sz, t0[i]) + (ambT - t0[i]) * 0.006F;
                    if (src.length > 5) {
                        float nh = sampleAirScalar(5, sx, sy, sz, h0[i]) + (ambH - h0[i]) * 0.002F;
                        src[5][i] = Math.max(0.0F, Math.min(1.0F, nh));
                    }
                }
            }
        }

        // 3) Divergence of advected velocity field.
        for (int az = 0; az < an; az++) {
            for (int ay = 0; ay < an; ay++) {
                for (int ax = 0; ax < an; ax++) {
                    int i = ax + an * (ay + an * az);
                    float vxr = av(1, ax + 1, ay, az, src[1][i]) - av(1, ax - 1, ay, az, src[1][i]);
                    float vyr = av(2, ax, ay + 1, az, src[2][i]) - av(2, ax, ay - 1, az, src[2][i]);
                    float vzr = av(3, ax, ay, az + 1, src[3][i]) - av(3, ax, ay, az - 1, src[3][i]);
                    div[i] = nz(0.5F * (vxr + vyr + vzr));
                    p1[i] = (p0[i] - ambP) * 0.8F; // warm start
                }
            }
        }

        // 4) Pressure solve (Poisson). Red-black Gauss-Seidel with over-relaxation: Jacobi needs
        //    O(n^2) sweeps to converge, SOR needs O(n), so the same sweep count is far more accurate
        //    and the velocity field is closer to divergence-free. Red-black ordering keeps the
        //    in-place updates symmetric (no directional bias).
        float omega = 1.6F;
        for (int iter = 0; iter < 4; iter++) {
            for (int color = 0; color < 2; color++) {
                for (int az = 0; az < an; az++) {
                    for (int ay = 0; ay < an; ay++) {
                        for (int ax = 0; ax < an; ax++) {
                            if (((ax + ay + az) & 1) != color) continue;
                            int i = ax + an * (ay + an * az);
                            float pxp = sampleP(p1, ax + 1, ay, az, an);
                            float pxm = sampleP(p1, ax - 1, ay, az, an);
                            float pyp = sampleP(p1, ax, ay + 1, az, an);
                            float pym = sampleP(p1, ax, ay - 1, az, an);
                            float pzp = sampleP(p1, ax, ay, az + 1, an);
                            float pzm = sampleP(p1, ax, ay, az - 1, an);
                            float gs = (pxp + pxm + pyp + pym + pzp + pzm - div[i]) / 6.0F;
                            p1[i] += omega * (gs - p1[i]);
                        }
                    }
                }
            }
        }

        // 5) Project velocity and write out pressure/temp/humidity.
        for (int az = 0; az < an; az++) {
            for (int ay = 0; ay < an; ay++) {
                for (int ax = 0; ax < an; ax++) {
                    int i = ax + an * (ay + an * az);
                    float pxp = sampleP(p1, ax + 1, ay, az, an);
                    float pxm = sampleP(p1, ax - 1, ay, az, an);
                    float pyp = sampleP(p1, ax, ay + 1, az, an);
                    float pym = sampleP(p1, ax, ay - 1, az, an);
                    float pzp = sampleP(p1, ax, ay, az + 1, an);
                    float pzm = sampleP(p1, ax, ay, az - 1, an);
                    float vx = src[1][i] - 0.5F * (pxp - pxm);
                    float vy = src[2][i] - 0.5F * (pyp - pym);
                    float vz = src[3][i] - 0.5F * (pzp - pzm);

                    float np = Math.max(-450.0F, Math.min(450.0F, ambP + p1[i] * 0.95F));
                    float nt = Math.max(-150.0F, Math.min(4000.0F, src[4][i]));
                    float nh = src.length > 5 ? Math.max(0.0F, Math.min(1.0F, src[5][i])) : ambH;
                    np = nz(np); vx = nz(vx); vy = nz(vy); vz = nz(vz);
                    if (Math.abs(nt - ambT) < DENORM) nt = ambT;
                    if (Math.abs(nh - ambH) < 0.001F) nh = ambH;

                    src[0][i] = np;
                    src[1][i] = Math.max(-4.5F, Math.min(4.5F, vx));
                    src[2][i] = Math.max(-4.5F, Math.min(4.5F, vy));
                    src[3][i] = Math.max(-4.5F, Math.min(4.5F, vz));
                    src[4][i] = nt;
                    if (src.length > 5) src[5][i] = nh;
                    if (Math.abs(np - ambP) > 0.03F || Math.abs(vx) + Math.abs(vy) + Math.abs(vz) > 0.03F
                            || Math.abs(nt - ambT) > 6.0F || Math.abs(nh - ambH) > 0.02F) live = true;
                }
            }
        }
        airBusy = live;
        if (live) busy = true;
        liquidHeightStep();
    }

    /** Coarse liquid-height field for the shallow-water flow bias (reused each air step). */
    private float[] liquidHeight;

    /**
     * S2 shallow-water increment: build a coarse height field from the liquid voxels, then bias
     * each water-like voxel's spread heading downhill (steepest descent). The existing spread
     * physics does the moving; this only supplies the height gradient it was missing.
     */
    private void liquidHeightStep() {
        int an = airN();
        int asz = an * an * an;
        if (liquidHeight == null || liquidHeight.length != asz) liquidHeight = new float[asz];
        Arrays.fill(liquidHeight, 0.0F);
        for (int y = 0; y < sn; y++) {
            for (int z = 0; z < sn; z++) {
                for (int x = 0; x < sn; x++) {
                    int id = self.c()[idxI(x, y, z)];
                    if (id == 0 || !isWaterLike(id)) continue;
                    liquidHeight[(x >> 2) + an * ((y >> 2) + an * (z >> 2))] += 1.0F / 64.0F;
                }
            }
        }
        for (int y = 0; y < sn; y++) {
            for (int z = 0; z < sn; z++) {
                for (int x = 0; x < sn; x++) {
                    int id = self.c()[idxI(x, y, z)];
                    if (id == 0 || !isWaterLike(id)) continue;
                    int ax = x >> 2, ay = y >> 2, az = z >> 2;
                    float here = liquidHeight[ax + an * (ay + an * az)];
                    float gx = sampleHeight(ax - 1, ay, az, here) - sampleHeight(ax + 1, ay, az, here);
                    float gz = sampleHeight(ax, ay, az - 1, here) - sampleHeight(ax, ay, az + 1, here);
                    if (Math.abs(gx) + Math.abs(gz) < 0.02F) continue;
                    int dir = Math.abs(gx) >= Math.abs(gz) ? (gx > 0 ? 0 : 1) : (gz > 0 ? 2 : 3);
                    setHeading(x, y, z, dir);
                }
            }
        }
    }

    private float sampleHeight(int ax, int ay, int az, float fallback) {
        int an = airN();
        if (ax < 0 || ay < 0 || az < 0 || ax >= an || ay >= an || az >= an) return fallback;
        return liquidHeight[ax + an * (ay + an * az)];
    }

    private float sampleP(float[] p, int ax, int ay, int az, int an) {
        if (ax < 0 || ay < 0 || az < 0 || ax >= an || ay >= an || az >= an) return 0.0F;
        return p[ax + an * (ay + an * az)];
    }

    private float sampleAirScalar(int channel, float ax, float ay, float az, float fallback) {
        int an = airN();
        int x0 = (int) Math.floor(ax), y0 = (int) Math.floor(ay), z0 = (int) Math.floor(az);
        int x1 = x0 + 1, y1 = y0 + 1, z1 = z0 + 1;
        float tx = ax - x0, ty = ay - y0, tz = az - z0;
        float c000 = av(channel, x0, y0, z0, fallback);
        float c100 = av(channel, x1, y0, z0, fallback);
        float c010 = av(channel, x0, y1, z0, fallback);
        float c110 = av(channel, x1, y1, z0, fallback);
        float c001 = av(channel, x0, y0, z1, fallback);
        float c101 = av(channel, x1, y0, z1, fallback);
        float c011 = av(channel, x0, y1, z1, fallback);
        float c111 = av(channel, x1, y1, z1, fallback);
        float x00 = c000 + (c100 - c000) * tx;
        float x10 = c010 + (c110 - c010) * tx;
        float x01 = c001 + (c101 - c001) * tx;
        float x11 = c011 + (c111 - c011) * tx;
        float y0v = x00 + (x10 - x00) * ty;
        float y1v = x01 + (x11 - x01) * ty;
        return y0v + (y1v - y0v) * tz;
    }

    private float sampleAirVel(int channel, float ax, float ay, float az, float fallback) {
        float v = sampleAirScalar(channel, ax, ay, az, fallback);
        return Math.max(-4.5F, Math.min(4.5F, v));
    }

    /** Air temperature at a block-local voxel (neighbouring blocks share the field). */
    private float airTemp(int x, int y, int z) {
        return av(4, x >> 2, y >> 2, z >> 2, PowderConfig.ambientTemp());
    }

    /** Local air humidity (0..1). */
    private float airHumidity(int x, int y, int z) {
        return av(5, x >> 2, y >> 2, z >> 2, 0.25F);
    }

    /** Adds moisture to local air (0..1). */
    private void addAirHumidity(int x, int y, int z, float amount) {
        if (self.air().length <= 5) return;
        int a = airIdx(x, y, z);
        if (a < 0 || a >= self.air()[5].length) return;
        self.air()[5][a] = Math.max(0.0F, Math.min(1.0F, self.air()[5][a] + amount));
        airBusy = true;
    }

    private static boolean isWaterLike(int id) {
        return id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.SALTWATER || id == Voxels.BUBBLE_WATER;
    }

    /** Wetness/charge helpers: water hydrates neighbors; heat dries; charge dissipates. */
    private void tickWetCharge(int id, int x, int y, int z, int at) {
        if (id == 0) return;
        // Contact staining: colorful materials bleed tint into nearby stainable voxels.
        if (r.nextInt(9) == 0) {
            int selfTint = VoxelBlockEntity.tintRgb(self.tint()[at]);
            int srcColor = selfTint != 0 ? selfTint : Voxels.color(id);
            if (srcColor != 0) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (look(nx, ny, nz) == 3) {
                    FieldOwner vb = cells[lastSlot];
                    int nat = vb.sim().idxI(nx & (vb.sim().sn - 1), ny & (vb.sim().sn - 1), nz & (vb.sim().sn - 1));
                    int nid = vb.c()[nat];
                    if (nid > 0 && nid != id && sourceColoredProduct(nid)) {
                        int nt = VoxelBlockEntity.tintRgb(vb.tint()[nat]);
                        int mixed = nt == 0 ? vibrantTint(srcColor) : mixTint(nt, srcColor, 0.18F);
                        vb.tint()[nat] = VoxelBlockEntity.packTint(mixed & 0x00FFFFFF);
                        vb.bumpColorVersion();
                        vb.touch();
                    }
                }
            }
        }
        // Water-like liquids are fully wet and humidify air.
        if (isWaterLike(id) || id == Voxels.ICE || id == Voxels.SNOW) {
            if (self.wet()[at] != (byte) 255) self.wet()[at] = (byte) 255;
            if (isWaterLike(id) && r.nextInt(24) == 0) addAirHumidity(x, y, z, 0.01F);
            if (r.nextInt(10) == 0) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (look(nx, ny, nz) == 3) {
                    FieldOwner vb = cells[lastSlot];
                    int nat = vb.sim().idxI(nx & (vb.sim().sn - 1), ny & (vb.sim().sn - 1), nz & (vb.sim().sn - 1));
                    int nid = vb.c()[nat];
                    if (nid != 0 && !isWaterLike(nid) && Voxels.kind(nid) != Voxels.K.GAS) {
                        int nw = vb.wet()[nat] & 0xFF;
                        if (nw < 180) { vb.wet()[nat] = (byte) Math.min(255, nw + 24); vb.touch(); }
                    }
                }
            }
        } else {
            int wet = self.wet()[at] & 0xFF;
            if (wet > 0) {
                float temp = self.t()[at];
                float hum = airHumidity(x, y, z);
                if (temp > 100.0F && r.nextInt(8) == 0) {
                    self.wet()[at] = (byte) Math.max(0, wet - 12);
                    addAirHumidity(x, y, z, 0.01F);
                } else if (temp > 40.0F && hum < 0.4F && r.nextInt(24) == 0) {
                    self.wet()[at] = (byte) (wet - 1);
                } else if (hum < 0.15F && r.nextInt(120) == 0) {
                    self.wet()[at] = (byte) (wet - 1);
                }
            }
        }

        int ch = self.charge()[at];
        if (ch != 0) {
            // Charge dissipates, faster in water/metal.
            boolean metal = id == Voxels.IRON || id == Voxels.STEEL || id == Voxels.COPPER || id == Voxels.GOLD
                    || id == Voxels.TIN || id == Voxels.TUNGSTEN || id == Voxels.OSMIUM || id == Voxels.ALUMINUM
                    || id == Voxels.REFINED_OBSIDIAN || id == Voxels.MOLTEN_IRON || id == Voxels.MOLTEN_COPPER
                    || id == Voxels.MOLTEN_GOLD || id == Voxels.MOLTEN_TUNGSTEN || id == Voxels.MOLTEN_ALUMINUM;
            int cond = (isWaterLike(id) || metal) ? 2 : 12;
            if (r.nextInt(cond) == 0) self.charge()[at] = (byte) (ch > 0 ? ch - 1 : ch + 1);
            // Occasional discharge to a neighbor conductor.
            if (Math.abs(ch) > 20 && r.nextInt(20) == 0) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (look(nx, ny, nz) == 3) {
                    FieldOwner vb = cells[lastSlot];
                    int nat = vb.sim().idxI(nx & (vb.sim().sn - 1), ny & (vb.sim().sn - 1), nz & (vb.sim().sn - 1));
                    int nid = vb.c()[nat];
                    boolean nmetal = nid == Voxels.IRON || nid == Voxels.STEEL || nid == Voxels.COPPER || nid == Voxels.GOLD
                            || nid == Voxels.TIN || nid == Voxels.TUNGSTEN || nid == Voxels.OSMIUM || nid == Voxels.ALUMINUM;
                    if (nid != 0 && (nmetal || isWaterLike(nid))) {
                        int nc = vb.charge()[nat];
                        int delta = ch > 0 ? 1 : -1;
                        vb.charge()[nat] = (byte) Math.max(-127, Math.min(127, nc + delta));
                        self.charge()[at] = (byte) (ch - delta);
                        vb.touch();
                    }
                }
            }
        }
    }

    private int airIdx(int x, int y, int z) {
        int an = Math.max(1, self.simN() / 4);
        int ax = Math.max(0, Math.min(an - 1, x >> 2));
        int ay = Math.max(0, Math.min(an - 1, y >> 2));
        int az = Math.max(0, Math.min(an - 1, z >> 2));
        return ax + an * (ay + an * az);
    }

    /** Adds (or removes) heat from the local air cell. */
    private void addAirHeat(int x, int y, int z, float amount) {
        int a = airIdx(x, y, z);
        if (a >= 0 && a < self.air()[4].length) {
            float nt = Math.max(-150.0F, Math.min(4000.0F, self.air()[4][a] + amount));
            float amb = simTuning().ambientTemp;
            self.air()[4][a] = Math.abs(nt - amb) < DENORM ? amb : nt;
        }
    }

    /** Wind shoves loose particles one voxel along the air velocity; heavy ones barely notice. */
    private boolean push(int id, int x, int y, int z) {
        if (Voxels.kind(id) == Voxels.K.STATIC) return false; // stationary elements like gravity resist wind
        if (id == Voxels.GLUCOSE) return false; // glucose grains are food/dust, not aerodynamics
        int a = airIdx(x, y, z);
        if (a < 0 || a >= self.air()[1].length) return false;
        float vx = self.air()[1][a], vy = self.air()[2][a], vz = self.air()[3][a];
        float sp = Math.max(Math.abs(vx), Math.max(Math.abs(vy), Math.abs(vz)));
        int sw = Voxels.sinkWeight(id);
        // Per-element wind resistance: heavier/rougher elements need stronger gusts.
        float resist = 0.14F + sw * 0.011F + Voxels.friction(id) * 0.18F;
        float need = PowderConfig.WIND_PUSH_THRESHOLD.get().floatValue()
                + sw * PowderConfig.WIND_PUSH_WEIGHT_FACTOR.get().floatValue() * 0.75F
                + Math.max(0.0F, pressure(x, y, z)) * PowderConfig.WIND_PUSH_PRESSURE_FACTOR.get().floatValue() * 0.7F
                + resist;
        if (sp < need) return false;
        // Settled matter in a pile resists ordinary gusts. Air/pressure solve pulses arrive
        // every couple of steps; shoving supported voxels sideways each pulse made piles
        // twitch on a fixed interval. They now yield only to strong wind (2x the threshold).
        if (Voxels.kind(id) != Voxels.K.GAS && get(x, y - 1, z) != 0 && sp < need * 2.0F) return false;
        if (Voxels.kind(id) != Voxels.K.GAS
                && r.nextFloat() < Voxels.friction(id) * PowderConfig.WIND_PUSH_FRICTION_FACTOR.get().floatValue() * 0.75F) return false;
        float chance = Math.min(Math.max(0.55F, PowderConfig.WIND_PUSH_CHANCE_CAP.get().floatValue()),
                (sp - need) * PowderConfig.WIND_PUSH_CHANCE_SCALE.get().floatValue()
                        / (Math.max(2.0F, PowderConfig.WIND_PUSH_CHANCE_DIVISOR.get().floatValue() * 0.6F) + sw * 0.6F + resist));
        if (r.nextFloat() > chance) return false;
        int d;
        if (Math.abs(vx) >= Math.abs(vy) && Math.abs(vx) >= Math.abs(vz)) d = vx > 0 ? 0 : 1;
        else if (Math.abs(vy) >= Math.abs(vz)) d = vy > 0 ? 2 : 3;
        else d = vz > 0 ? 4 : 5;
        // updrafts only lift gases: liquids and powders stay settled instead of floating
        if (d == 2 && Voxels.kind(id) != Voxels.K.GAS) return false;
        int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
        if (can(id, tx, ty, tz)) {
            swap(x, y, z, tx, ty, tz);
            recordMotion(tx, ty, tz, tx - x, ty - y, tz - z);
            return true;
        }
        // Try a sideways slip when directly blocked so flow looks less sticky.
        if (d == 2 || d == 3) {
            int side = r.nextInt(4);
            int sx = x + HX[side], sz = z + HZ[side];
            if (can(id, sx, y, sz)) {
                swap(x, y, z, sx, y, sz);
                recordMotion(sx, y, sz, sx - x, 0, sz - z);
                return true;
            }
        }
        return false;
    }

    /* ------------------------------------------------------------ chemistry helpers */

    /**
     * Colorful reaction feedback: every reaction sheds a small `powdercraft:plus` pixel. Each named
     * reaction has its own real-life-inspired hue (rust orange, steam white, acid green, ruby red,
     * cyan Cherenkov glow...), with heat only nudging that hue rather than replacing it.
     */
    private void sparkReaction(int id, int x, int y, int z) {
        Level lv = self.level();
        if (!(lv instanceof ServerLevel sl)) return;
        ReactionFxTuning fx = reactionFx();
        float sparkChance = gravHeld(idxI(x, y, z)) ? Math.max(fx.sparkChance, 0.45F) : fx.sparkChance;
        if (r.nextFloat() >= sparkChance) return;
        float t = temp(x, y, z);
        int other = nearestPartner(id, x, y, z);
        int rgb = reactionColor(id, t, other);
        BlockPos base = self.blockPos();
        double wx = base.getX() + (x + 0.5D) / 16.0D;
        double wy = base.getY() + (y + 0.5D) / 16.0D;
        double wz = base.getZ() + (z + 0.5D) / 16.0D;
        boolean radioactive = Voxels.radioactive(id) || id == Voxels.FALLOUT || id == Voxels.RAD_STEAM
                || id == Voxels.ISOTOPE || id == Voxels.TRITIUM || id == Voxels.DEUTERIUM
                || id == Voxels.NEUTRON;
        int count = fx.sparkCount + (radioactive ? 1 : 0);
        int primary = (count + 1) / 2;
        int secondary = count - primary;
        // Both reacting elements contribute a hue, with random spread/jitter so reaction
        // particles disperse naturally instead of clumping in a tight spot.
        sl.sendParticles(com.powdercraft.PlusParticleOptions.color(rgb, 0.92F, 0.13F),
                wx, wy, wz, primary, 0.10D, 0.10D, 0.10D, 0.04D);
        if (secondary > 0) {
            int partner = other > 0 ? reactionColor(other, t, id) : rgb;
            sl.sendParticles(com.powdercraft.PlusParticleOptions.color(partner, 0.88F, 0.11F),
                    wx, wy, wz, secondary, 0.12D, 0.12D, 0.12D, 0.05D);
        }
        if (radioactive) {
            // radioactive glow: each element keeps its own hue, brightening as it gets hotter
            int rad = radSparkColor(id);
            if (t > 600) rad = blend(rad, 0xFFFFFF, Math.min(1.0F, (t - 600) / 800.0F));
            sl.sendParticles(com.powdercraft.PlusParticleOptions.color(rad, 0.95F, 0.10F),
                    wx, wy, wz, 1, 0.12D, 0.12D, 0.12D, 0.04D);
        }

        // Reaction-specific silhouettes, acid fizz, and molten droplets:
        if (id == Voxels.ACID || id == Voxels.CAUS || other == Voxels.ACID || other == Voxels.CAUS) {
            // Acid crawling color front + fizz bubbles.
            sl.sendParticles(com.powdercraft.PlusParticleOptions.animated(0xA8FF44, 0xEEFF99, 0.90F, 0.08F, 0.25F),
                    wx, wy, wz, 0, (r.nextDouble() - 0.5) * 0.4, 0.85, (r.nextDouble() - 0.5) * 0.4, 0.07);
            int nd = randomNeighbour(x, y, z, other);
            if (nd >= 0) {
                setTint(x + DX[nd], y + DY[nd], z + DZ[nd], 0x8CF53A);
            }
        } else if (id == Voxels.MOLTEN_IRON || id == Voxels.MOLTEN_COPPER || id == Voxels.MOLTEN_GOLD
                || id == Voxels.LAVA_ELEMENT || id == Voxels.THERMITE) {
            // Lingering molten droplets: arc down, glow bright orange, cool toward dark red.
            var dropOpt = com.powdercraft.PlusParticleOptions.animated(0xFFAA33, 0x551200, 0.95F, 0.09F, 0.22F);
            for (int k = 0; k < 2; k++) {
                sl.sendParticles(dropOpt, wx, wy, wz, 0,
                        (r.nextDouble() - 0.5) * 1.2, 0.4 + r.nextDouble() * 0.5, (r.nextDouble() - 0.5) * 1.2, 0.08);
            }
        } else if (Voxels.isEnergy(id) || id == Voxels.BTRY || id == Voxels.REDSTONE) {
            // Branching arc silhouette for electrical reactions.
            double ax = wx, ay = wy, az = wz;
            double dx = (r.nextDouble() - 0.5) * 0.14;
            double dy = (r.nextDouble() - 0.5) * 0.14;
            double dz = (r.nextDouble() - 0.5) * 0.14;
            var arcOpt = com.powdercraft.PlusParticleOptions.animated(0x88EEFF, 0xFFFFFF, 0.95F, 0.07F, 0.20F);
            for (int seg = 0; seg < 3; seg++) {
                ax += dx + (r.nextDouble() - 0.5) * 0.06;
                ay += dy + (r.nextDouble() - 0.5) * 0.06;
                az += dz + (r.nextDouble() - 0.5) * 0.06;
                sl.sendParticles(arcOpt, ax, ay, az, 0, dx, dy, dz, 0.04);
            }
        } else if (id == Voxels.TNT || id == Voxels.C4 || id == Voxels.NITROGLYCERIN || id == Voxels.GUNPOWDER) {
            // Radial ring silhouette for pressure releases.
            var ringOpt = com.powdercraft.PlusParticleOptions.animated(rgb, 0xFFFFFF, 0.90F, 0.08F, 0.18F);
            for (int k = 0; k < 6; k++) {
                double a = k * Math.PI / 3.0;
                sl.sendParticles(ringOpt, wx, wy, wz, 0, Math.cos(a), 0.1, Math.sin(a), 0.09);
            }
        } else if (Voxels.kind(id) == Voxels.K.LIQUID) {
            // Liquid splash silhouette.
            var splashOpt = com.powdercraft.PlusParticleOptions.color(rgb, 0.85F, 0.08F);
            for (int k = 0; k < 2; k++) {
                sl.sendParticles(splashOpt, wx, wy, wz, 0,
                        (r.nextDouble() - 0.5) * 1.4, 0.9, (r.nextDouble() - 0.5) * 1.4, 0.07);
            }
        } else if (Voxels.kind(id) == Voxels.K.GAS) {
            // Short upward jet for gas generation.
            sl.sendParticles(com.powdercraft.PlusParticleOptions.color(rgb, 0.80F, 0.08F),
                    wx, wy, wz, 0, (r.nextDouble() - 0.5) * 0.3, 1.0, (r.nextDouble() - 0.5) * 0.3, 0.10);
        }
    }

    /**
     * Real Spark voxels are a rare byproduct of successful chemistry, separate from the cosmetic
     * plus-particles above. Only an empty neighbour is used, so this never overwrites a reaction product.
     */
    private void reactionSparkByproduct(int id, int x, int y, int z) {
        if (id == Voxels.SPRK) return;
        // Only energetic/electrical materials shed spark voxels; dirt/water/etc should not.
        if (!(Voxels.isEnergy(id) || Voxels.radioactive(id) || id == Voxels.REDSTONE || id == Voxels.BTRY
                || id == Voxels.LIGH || id == Voxels.THDR || id == Voxels.ELECTRON
                || id == Voxels.COAL_DUST || id == Voxels.IRON || id == Voxels.COPPER || id == Voxels.GOLD
                || id == Voxels.TUNGSTEN || id == Voxels.CARBON || id == Voxels.BROKEN_ELECTRONIC)) return;
        SimTuning tuning = simTuning();
        if (tuning.sparkByproductChance <= 0.0F
                || r.nextFloat() >= tuning.sparkByproductChance) return;
        if (r.nextInt(4) != 0) return; // extra throttle
        int d = randomNeighbour(x, y, z, 0);
        if (d < 0) return;
        putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.SPRK, 120.0F);
    }

    private boolean isHeatVoxel(int id, float liveTemp) {
        if (id <= 0) return false;
        if (id == Voxels.HEATER || id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT
                || id == Voxels.PLASMA || id == Voxels.NAPALM || id == Voxels.FIREWORKS_POWDER) return true;
        if (Voxels.ignite(id) > 0 && liveTemp >= Voxels.ignite(id) * 0.6F) return true;
        return liveTemp >= 180.0F || Voxels.baseTemp(id) >= 250.0F;
    }

    private boolean nearHeatVoxel(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            int nid = get(nx, ny, nz);
            if (isHeatVoxel(nid, temp(nx, ny, nz))) return true;
        }
        return false;
    }

    private boolean tritiumFusion(int id, int x, int y, int z, boolean burn) {
        boolean partnerIsTritium = id == Voxels.DEUTERIUM || id == Voxels.DEUT_COND;
        int partner = partnerIsTritium ? randomNeighbourAny(x, y, z, Voxels.TRITIUM, Voxels.TRITIUM_COND)
                : randomNeighbourAny(x, y, z, Voxels.DEUTERIUM, Voxels.DEUT_COND);
        if (partner < 0) return false;
        boolean heat = burn || self.t()[idxI(x, y, z)] > 180.0F || nearHeatVoxel(x, y, z)
                || hot(x, y, z) || cooking(x, y, z);
        if (!heat) return false;
        float chance = Math.max(0.08F, PowderConfig.RADIO_TRITIUM_FUSION_CHANCE.get().floatValue() * 12.0F);
        if (r.nextFloat() >= chance) return false;
        int nx = x + DX[partner], ny = y + DY[partner], nz = z + DZ[partner];
        put(x, y, z, 0, AMBIENT);
        put(nx, ny, nz, 0, AMBIENT);
        explode(x, y, z, 4, Boom.Kind.PLASMA_BURST, Voxels.color(Voxels.HYDROGEN));
        addPressure(x, y, z, 90.0F);
        return true;
    }

    /** Shared gate for radioactive vapour so every emission site obeys the same config knob. */
    private boolean rollRadSteam() {
        return r.nextFloat() < simTuning().radSteamChance;
    }

    /** First different, non-air voxel around this cell; used to pick a reaction-specific colour. */
    private int nearestPartner(int id, int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int n = nget(x, y, z, d);
            if (n > 0 && n != id) return n;
        }
        return 0;
    }

    /** Temperature-shaded reaction colour, read from the precomputed palette. */
    private int reactionColor(int id, float t, int other) {
        // Each flash drifts a little in hue so repeated reactions do not look identical.
        float drift = r == null ? 0.0F : (r.nextFloat() - 0.5F) * 0.14F;
        return ReactionTable.vivid(ReactionTable.color(id, other, t), drift);
    }

    /**
     * Every reaction rolls a matching vanilla item first. The Powdercraft element item is kept only as
     * a much rarer bonus, so the economy still asks you to gather the material before you can use it.
     * Vibranium and its broken dust stay the prized exceptions.
     */
    private void universalReactionDrop(int id, int x, int y, int z) {
        if (!ground(x, y, z)) return;
        int other = nearestPartner(id, x, y, z);
        boolean prized = id == Voxels.VIBRANIUM || id == Voxels.BROKEN_VIBRANIUM
                || other == Voxels.VIBRANIUM || other == Voxels.BROKEN_VIBRANIUM;
        if (prized) {
            universalDrop(new ItemStack(Items.DIAMOND), 0.018F, 3);
            universalDrop(new ItemStack(Items.NETHERITE_INGOT), 0.006F, 3);
            universalDrop(MekanismCompat.stackOrVanilla("ingot_refined_obsidian",
                    new ItemStack(Items.OBSIDIAN), 1), 0.0012F, 3);
            ae2ReactionDrop(id, other);
            return;
        }
        universalDrop(ReactionDrops.generalDrop(id, other), 0.08F, 3);
        universalDrop(Voxels.itemFor(id), 0.0025F, 1);
        ae2ReactionDrop(id, other);
    }

    /**
     * Optional AE2 rewards disabled by design (no AE drops).
     */
    private void ae2ReactionDrop(int id, int other) {
        // Intentionally disabled: nothing drops AE.
    }

    private void universalDrop(ItemStack stack, float chance, int cap) {
        if (stack.isEmpty() || r.nextFloat() >= chance * 0.5F * PowderConfig.dropScale()) return;
        if (!takeDropBudget(stack, cap)) return;
        if (!DropLimiter.allow(self.level())) return;
        BlockPos bp = self.blockPos();
        spawnDrop(bp.getX() + (curX + 0.5D) / 16.0D,
                bp.getY() + (curY + 0.5D) / 16.0D,
                bp.getZ() + (curZ + 0.5D) / 16.0D, stack);
    }

    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    private static int blend(int a, int b, float k) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        int rr = (int) lerp(ar, br, k), gg = (int) lerp(ag, bg, k), bb2 = (int) lerp(ab, bb, k);
        return (Math.max(0, Math.min(255, rr)) << 16) | (Math.max(0, Math.min(255, gg)) << 8) | Math.max(0, Math.min(255, bb2));
    }

    private boolean hot(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int t = nget(x, y, z, d);
            if (t == Voxels.FLAME || t == Voxels.LAVA_ELEMENT || t == Voxels.HEATER) return true;
        }
        return false;
    }

    /** Movement speed of a voxel in voxels/step, used by high-velocity cutting reactions. */
    private float speedAt(int x, int y, int z) {
        int i = idxI(x, y, z);
        return (float) Math.sqrt(self.vx()[i] * self.vx()[i] + self.vy()[i] * self.vy()[i]
                + self.vz()[i] * self.vz()[i]);
    }

    private boolean burning(int id, int x, int y, int z) {
        int ig = Voxels.ignite(id);
        if (ig <= 0) return false;
        boolean gas = Voxels.kind(id) == Voxels.K.GAS;
        float scale = gas ? Math.max(0.1F, PowderConfig.GAS_IGNITION_TEMP_SCALE.get().floatValue()) : 1.0F;
        if (self.t()[idxI(x, y, z)] >= ig * scale) return true;
        if (hot(x, y, z)) {
            // Flammable gases catch from a nearby flame probabilistically; solids and liquids still
            // ignite immediately, so this only softens gas clouds without changing normal fires.
            return !gas || (r != null && r.nextFloat() < PowderConfig.GAS_IGNITION_CHANCE.get().floatValue());
        }
        // ambient heat is real, but it has to be decisively hotter than the ignition point, otherwise
        // a warm plume would set off every flammable in the neighbourhood at once
        return airTemp(x, y, z) >= ig * (gas ? scale * 1.5F : 1.5F);
    }

    private int count(int x, int y, int z, int id) {
        int n = 0;
        for (int d = 0; d < 6; d++) if (nget(x, y, z, d) == id) n++;
        return n;
    }

    private int randomNeighbour(int x, int y, int z, int id) {
        int s = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            int d = (s + i) % 6;
            if (nget(x, y, z, d) == id) return d;
        }
        return -1;
    }

    /** Uniformly picks one neighbour from a set of element ids, reusing the cached reaction view. */
    private int randomNeighbourAny(int x, int y, int z, int... ids) {
        int start = r.nextInt(6);
        int found = -1;
        int seen = 0;
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int nid = nget(x, y, z, d);
            for (int id : ids) {
                if (nid != id) continue;
                seen++;
                if (r.nextInt(seen) == 0) found = d;
                break;
            }
        }
        return found;
    }

    // Allocation-free overloads for the common small id sets: the varargs form allocated a new
    // int[] on every call. Random-number consumption and selection order are identical.
    private int randomNeighbourAny(int x, int y, int z, int a, int b) {
        int start = r.nextInt(6);
        int found = -1, seen = 0;
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int nid = nget(x, y, z, d);
            if (nid == a || nid == b) { seen++; if (r.nextInt(seen) == 0) found = d; }
        }
        return found;
    }

    private int randomNeighbourAny(int x, int y, int z, int a, int b, int c) {
        int start = r.nextInt(6);
        int found = -1, seen = 0;
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int nid = nget(x, y, z, d);
            if (nid == a || nid == b || nid == c) { seen++; if (r.nextInt(seen) == 0) found = d; }
        }
        return found;
    }

    private int randomNeighbourAny(int x, int y, int z, int a, int b, int c, int d4) {
        int start = r.nextInt(6);
        int found = -1, seen = 0;
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int nid = nget(x, y, z, d);
            if (nid == a || nid == b || nid == c || nid == d4) { seen++; if (r.nextInt(seen) == 0) found = d; }
        }
        return found;
    }

    private int randomNeighbourAny(int x, int y, int z, int a, int b, int c, int d4, int e) {
        int start = r.nextInt(6);
        int found = -1, seen = 0;
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int nid = nget(x, y, z, d);
            if (nid == a || nid == b || nid == c || nid == d4 || nid == e) { seen++; if (r.nextInt(seen) == 0) found = d; }
        }
        return found;
    }

    private static boolean explosive(int id) {
        return id == Voxels.GUNPOWDER || id == Voxels.NITROGLYCERIN || id == Voxels.BOMB
                || id == Voxels.C4 || id == Voxels.FIREWORKS_POWDER;
    }

    /* ------------------------------------------------------------ world interaction / item drops */

    /** True when this voxel is supported by something (the floor counts). */
    private boolean ground(int x, int y, int z) {
        return y == 0 || get(x, y - 1, z) > 0;
    }

    private boolean near(int x, int y, int z, int id) {
        for (int d = 0; d < 6; d++) {
            if (nget(x, y, z, d) == id) return true;
        }
        return false;
    }

    /** Heat that slowly cooks coal: element lava/flame/heaters or real Minecraft lava/magma/fire. */
    private boolean cooking(int x, int y, int z) {
        if (near(x, y, z, Voxels.LAVA_ELEMENT) || near(x, y, z, Voxels.FLAME)
                || near(x, y, z, Voxels.HEATER)) return true;
        if (r.nextInt(8) != 0) return false;
        for (int d = 0; d < 6; d++) {
            BlockState ns = worldNeighbor(x, y, z, d);
            if (ns == null) continue;
            if (ns.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)
                    || ns.is(Blocks.MAGMA_BLOCK) || ns.is(Blocks.FIRE)) return true;
        }
        return false;
    }

    /** The vanilla block next to a voxel that crosses the edge of this dust cell, or null. */
    private BlockState worldNeighbor(int x, int y, int z, int d) {
        BlockPos p = worldNeighborPos(x, y, z, d);
        Level lv = self.level();
        if (p == null || lv == null) return null;
        BlockState s = lv.getBlockState(p);
        return s.is(ModBlocks.DUST.get()) ? null : s;
    }

    private BlockPos worldNeighborPos(int x, int y, int z, int d) {
        Level lv = self.level();
        if (lv == null) return null;
        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
        int bx = Math.floorDiv(nx, sn), by = Math.floorDiv(ny, sn), bz = Math.floorDiv(nz, sn);
        if ((bx | by | bz) == 0) return null; // still inside this dust block
        BlockPos p = self.blockPos().offset(bx, by, bz);
        if (lv.isOutsideBuildHeight(p) || !lv.hasChunkAt(p)) return null;
        return p;
    }

    private static boolean wood(BlockState s) {
        return s.is(BlockTags.LOGS) || s.is(BlockTags.PLANKS)
                || s.is(BlockTags.WOODEN_STAIRS) || s.is(BlockTags.WOODEN_SLABS)
                || s.is(BlockTags.WOODEN_FENCES) || s.is(BlockTags.FENCE_GATES)
                || s.is(BlockTags.WOODEN_DOORS) || s.is(BlockTags.WOODEN_TRAPDOORS);
    }

    private static boolean iron(BlockState s) {
        return s.is(Blocks.IRON_BLOCK) || s.is(Blocks.IRON_BARS) || s.is(Blocks.IRON_ORE)
                || s.is(Blocks.DEEPSLATE_IRON_ORE) || s.is(Blocks.RAW_IRON_BLOCK)
                || s.is(Blocks.ANVIL) || s.is(Blocks.CHAIN);
    }

    private static boolean gold(BlockState s) {
        return s.is(Blocks.GOLD_BLOCK) || s.is(Blocks.GOLD_ORE)
                || s.is(Blocks.DEEPSLATE_GOLD_ORE) || s.is(Blocks.RAW_GOLD_BLOCK);
    }

    private static boolean isFragilePlant(BlockState s) {
        if (s.isAir()) return false;
        if (s.getBlock() instanceof net.minecraft.world.level.block.BushBlock) return true;
        if (s.is(BlockTags.SAPLINGS) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.CROPS)) return true;
        return s.is(Blocks.SUGAR_CANE) || s.is(Blocks.VINE) || s.is(Blocks.LILY_PAD)
                || s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS) || s.is(Blocks.KELP)
                || s.is(Blocks.KELP_PLANT) || s.is(Blocks.FERN) || s.is(Blocks.LARGE_FERN)
                || s.is(Blocks.DEAD_BUSH) || s.is(Blocks.SWEET_BERRY_BUSH)
                || s.is(Blocks.NETHER_WART) || s.is(Blocks.COCOA);
    }

    private void spawnDrop(double wx, double wy, double wz, ItemStack stack) {
        if (stack.isEmpty() || !(self.level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        ItemEntity item = new ItemEntity(level, wx, wy, wz, stack);
        item.setDeltaMovement((r.nextDouble() - 0.5D) * 0.08D, 0.12D, (r.nextDouble() - 0.5D) * 0.08D);
        item.setPickUpDelay(15);
        level.addFreshEntity(item);
    }

    private int curX, curY, curZ;

    /** Items a single particle may produce: cheap items up to 5, valuable ones only 2. */
    private static int dropCap(ItemStack stack) {
        var item = stack.getItem();
        if (item == Items.DIAMOND || item == Items.EMERALD || item == Items.NETHERITE_INGOT
                || item == Items.GOLD_INGOT || item == Items.IRON_INGOT) return 1;
        return 2;
    }

    /** Spends one unit of the currently reacting particle's drop budget. False once it is used up. */
    private boolean takeDropBudget(ItemStack stack) {
        return takeDropBudget(stack, dropCap(stack));
    }

    private boolean takeDropBudget(ItemStack stack, int cap) {
        FieldOwner be = ensure(curX, curY, curZ);
        if (be == null) return false;
        int i = idxI(Math.floorMod(curX, sn), Math.floorMod(curY, sn), Math.floorMod(curZ, sn));
        if ((be.drops()[i] & 0xFF) >= cap) return false;
        be.drops()[i]++;
        return true;
    }

    /** Mod-compat reaction drops: rolled and capped per particle like every other drop. */
    private void compatDrop(String key, float chance) {
        if (r.nextFloat() >= chance * 0.5F * PowderConfig.dropChance() * 1.5F) return;
        if (!takeDropBudget(ItemStack.EMPTY, 5)) return;
        if (!DropLimiter.allow(self.level())) return;
        MekanismCompat.dropFromReaction(self.level(), self.blockPos(), key, 1.0F);
    }

    private void dropVanilla(BlockPos at, ItemStack stack, float chance) {
        float c = chance * 0.5F * PowderConfig.dropChance();
        if (r.nextFloat() >= c) return;
        if (!takeDropBudget(stack)) return;
        if (!DropLimiter.allow(self.level())) return;
        spawnDrop(at.getX() + 0.5D, at.getY() + 0.5D, at.getZ() + 0.5D, stack);
    }

    /**
     * Lava + water leaves a cobblestone item as a visible byproduct of quenching.
     * Rare, but common enough to notice in normal play.
     */
    private void quenchDrop(int x, int y, int z) {
        // Cobble generators pay out very rarely now: 1 in 256 quenches leaves a cobblestone behind.
        if (r.nextFloat() >= (1.0F / 256.0F)) return;
        if (!DropLimiter.allow(self.level())) return;
        BlockPos bp = self.blockPos();
        spawnDrop(bp.getX() + (x + 0.5D) / 16.0D,
                bp.getY() + (y + 0.5D) / 16.0D,
                bp.getZ() + (z + 0.5D) / 16.0D,
                new ItemStack(Items.COBBLESTONE));
    }

    /**
     * Drop the item form of a reaction product when the reaction happens on the ground. Heavy products
     * condense into items a little more readily; the global drop cap prevents lag from chain reactions.
     */
    private boolean maybeDrop(int x, int y, int z, int product, float multiplier) {
        if (!ground(x, y, z)) return false;
        float chance = PowderConfig.dropChance() * multiplier * 0.5F;
        chance *= 0.70F + Voxels.weight(product) / 300.0F;
        chance = Math.min(1.0F, chance);
        if (r.nextFloat() >= chance) return false;

        boolean dropped = false;
        BlockPos bp = self.blockPos();
        double wx = bp.getX() + (x + 0.5D) / 16.0D;
        double wy = bp.getY() + (y + 0.5D) / 16.0D;
        double wz = bp.getZ() + (z + 0.5D) / 16.0D;

        // Vanilla item is the primary reward; the element item is a 20x rarer keepsake.
        ItemStack vanilla = ReactionDrops.generalDrop(product, product);
        if (!vanilla.isEmpty() && takeDropBudget(vanilla) && DropLimiter.allow(self.level())) {
            spawnDrop(wx, wy, wz, vanilla);
            dropped = true;
        }
        ItemStack own = Voxels.itemFor(product);
        if (!own.isEmpty() && r.nextFloat() < chance * 0.05F
                && takeDropBudget(own, 1) && DropLimiter.allow(self.level())) {
            spawnDrop(wx, wy, wz, own);
            dropped = true;
        }
        return dropped;
    }

    /**
     * A recipe-aware drop: if the surrounding voxels contain all (or most) of the product's crafting
     * ingredients, the drop chance is multiplied and the ingredients are consumed.
     */
    private void maybeRecipeDrop(int x, int y, int z, int product, float multiplier) {
        if (!ground(x, y, z)) return;
        ReactionDrops.Recipe recipe = ReactionDrops.forResult(product);
        float boost = multiplier * 0.5F;
        boolean fullRecipe = false;
        if (recipe != null && recipe.ingredients().length > 0) {
            int present = 0;
            for (int ing : recipe.ingredients()) {
                if (countNear(x, y, z, ing, 3) > 0) present++;
            }
            float fraction = present / (float) recipe.ingredients().length;
            if (fraction >= 0.66F) {
                boost *= 2.0F;
                fullRecipe = true;
            } else if (fraction >= 0.34F) {
                boost *= 1.3F;
            }
        }
        if (maybeDrop(x, y, z, product, boost) && fullRecipe) {
            for (int ing : recipe.ingredients()) {
                if (countNear(x, y, z, ing, 3) > 0) consumeNear(x, y, z, ing, 3, 1);
            }
        }
    }

    /** Oak-like default seed tree. Species seeds call the same grower with their own dimensions. */
    private void growTreeStep(int x, int y, int z) {
        growTreeStep(x, y, z, Voxels.TRUNK, Voxels.LEAF,
                PowderConfig.TREE_TRUNK_HEIGHT.get(), PowderConfig.TREE_CANOPY_RADIUS.get(),
                PowderConfig.TREE_CANOPY_LAYERS.get(), PowderConfig.TREE_CANOPY_ATTEMPTS.get());
    }

    /**
     * One growth step of a seed's tree: a thick trunk climbs several layers at once, then a broad
     * rounded canopy fills in several leaves at once. Every count and radius is config-driven.
     */
    private void growTreeStep(int x, int y, int z, int wood, int leaf,
                              int height, int radius, int layers, int attempts) {
        int top = y;
        while (top + 1 < sn && get(x, top + 1, z) == wood) top++;

        int trunkR = Math.max(1, Math.min(4, PowderConfig.TREE_TRUNK_RADIUS.get()));
        int woodPer = Math.max(1, PowderConfig.TREE_WOOD_PER_STEP.get());
        if (top - y < height) {
            for (int layer = 0; layer < woodPer && top + 1 < sn; layer++) {
                int ty = top + 1;
                boolean any = false;
                for (int dx = -trunkR; dx <= trunkR; dx++) {
                    for (int dz = -trunkR; dz <= trunkR; dz++) {
                        if (dx * dx + dz * dz > trunkR * trunkR) continue;
                        int tx = x + dx, tz = z + dz;
                        if ((tx | tz) < 0 || tx >= sn || tz >= sn) continue;
                        if (get(tx, ty, tz) == 0) {
                            put(tx, ty, tz, wood, AMBIENT);
                            any = true;
                        }
                    }
                }
                // occasional branch so wood is not just a straight line
                if (any && r.nextInt(3) == 0) {
                    int bd = r.nextInt(4);
                    int bx = (bd == 0 ? 1 : bd == 1 ? -1 : 0);
                    int bz = (bd == 2 ? 1 : bd == 3 ? -1 : 0);
                    int blen = 1 + r.nextInt(3);
                    int bxPos = x, byPos = ty, bzPos = z;
                    for (int b = 0; b < blen; b++) {
                        bxPos += bx; bzPos += bz;
                        if (bxPos < 0 || bxPos >= sn || bzPos < 0 || bzPos >= sn) break;
                        if (get(bxPos, byPos, bzPos) == 0) put(bxPos, byPos, bzPos, wood, AMBIENT);
                        if (get(bxPos, byPos + 1, bzPos) == 0 && r.nextBoolean()) put(bxPos, byPos + 1, bzPos, leaf, AMBIENT);
                    }
                }
                if (!any) break;
                top++;
            }
            return;
        }

        layers = Math.max(1, Math.min(15, layers));
        radius = Math.max(trunkR, Math.min(7, radius));
        int leavesPer = Math.max(1, PowderConfig.TREE_LEAVES_PER_STEP.get());
        for (int leafN = 0; leafN < leavesPer; leafN++) {
            for (int attempt = 0; attempt < Math.max(1, attempts); attempt++) {
                int dy = -layers / 2 + r.nextInt(layers + 1);
                int rad = Math.max(trunkR, radius - Math.abs(dy) / 3);
                int dx = r.nextInt(2 * rad + 1) - rad;
                int dz = r.nextInt(2 * rad + 1) - rad;
                if (dx * dx + dz * dz > rad * rad + 1) continue;
                int cy = top + dy;
                int cx = x + dx, cz = z + dz;
                if (cy < 0 || cy >= sn || cx < 0 || cx >= sn || cz < 0 || cz >= sn) continue;
                if (get(cx, cy, cz) == 0) {
                    put(cx, cy, cz, leaf, AMBIENT);
                    break;
                }
            }
        }
    }

    /** Mycelium fruiting bodies grow a short stem, then a broad mushroom cap. */
    private void growMushroomStep(int x, int y, int z) {
        // Only the base (sitting on mycelium/dirt) drives growth; stem voxels just sit there.
        int below = get(x, y - 1, z);
        if (below == Voxels.MUSHROOM) return;
        if (!(below == Voxels.MYCELIUM || below == Voxels.DIRT)) {
            // orphan stem piece: let it decay slowly
            if (r.nextInt(40) == 0) { put(x, y, z, 0, AMBIENT); }
            return;
        }

        int top = y;
        while (top + 1 < sn && get(x, top + 1, z) == Voxels.MUSHROOM) top++;
        int mushroomType = (Math.floorMod(x * 31 + z * 17, 3)); // 0=red,1=brown,2=glow
        int capColor = mushroomType == 0 ? 0xD84030 : mushroomType == 1 ? 0xB07A4A : 0x7ED8FF;
        int height = 2 + Math.floorMod(x + z, 2); // short proper stalk
        if (top - y < height) {
            if (top + 1 < sn && get(x, top + 1, z) == 0) {
                put(x, top + 1, z, Voxels.MUSHROOM, AMBIENT);
            }
            return;
        }
        // Build a cap once: a small umbrella, not endless dupes.
        int capY = top + 1;
        if (capY >= sn) return;
        // if cap already exists, stop
        if (get(x, capY, z) == Voxels.MUSHROOM_CAP) return;
        int radius = (mushroomType == 2 ? 1 : 2);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > radius + 1) continue;
                int cx = x + dx, cz = z + dz;
                if (cx < 0 || cx >= sn || cz < 0 || cz >= sn) continue;
                if (get(cx, capY, cz) == 0) {
                    put(cx, capY, cz, Voxels.MUSHROOM_CAP, AMBIENT);
                    setTint(cx, capY, cz, capColor);
                }
            }
        }
        // center cap top for bigger mushrooms
        if (mushroomType != 2 && capY + 1 < sn && get(x, capY + 1, z) == 0) {
            put(x, capY + 1, z, Voxels.MUSHROOM_CAP, AMBIENT);
            setTint(x, capY + 1, z, capColor);
        }
    }

    private int countNear(int x, int y, int z, int id, int radius) {
        int n = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (get(x + dx, y + dy, z + dz) == id) n++;
                }
            }
        }
        return n;
    }

    private boolean nearPlantAirBoost(int x, int y, int z) {
        // Within ~6 blocks: oxygen/nitrogen-rich air helps plants grow faster.
        int max = 6 * sn;
        for (int step = sn; step <= max; step += sn) {
            if (isPlantAirBoost(get(x + step, y, z)) || isPlantAirBoost(get(x - step, y, z))
                    || isPlantAirBoost(get(x, y + step, z)) || isPlantAirBoost(get(x, y - step, z))
                    || isPlantAirBoost(get(x, y, z + step)) || isPlantAirBoost(get(x, y, z - step))) return true;
        }
        return isPlantAirBoost(get(x + 1, y, z)) || isPlantAirBoost(get(x - 1, y, z))
                || isPlantAirBoost(get(x, y + 1, z)) || isPlantAirBoost(get(x, y - 1, z))
                || isPlantAirBoost(get(x, y, z + 1)) || isPlantAirBoost(get(x, y, z - 1));
    }

    private static boolean isPlantAirBoost(int id) {
        return id == Voxels.OXYGEN || id == Voxels.LN2 || id == Voxels.NICE;
    }

    private void consumeNear(int x, int y, int z, int id, int radius, int max) {
        int used = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (get(x + dx, y + dy, z + dz) == id) {
                        put(x + dx, y + dy, z + dz, 0, AMBIENT);
                        if (++used >= max) return;
                    }
                }
            }
        }
    }

    /** A few reactions happen against real Minecraft blocks (wood, iron, gold) at the cell edge. */
    private void worldReactions(int id, int x, int y, int z) {
        if (r.nextInt(8) != 0) return;
        Level lv = self.level();
        if (lv == null || lv.isClientSide) return;
        for (int d = 0; d < 6; d++) {
            BlockState ns = worldNeighbor(x, y, z, d);
            if (ns == null) continue;
            BlockPos np = worldNeighborPos(x, y, z, d);
            if (np == null) continue;
            // Moving/active voxels flatten grass and fragile plants so piles don't look goofy.
            if (isFragilePlant(ns)) {
                lv.destroyBlock(np, true);
                return;
            }
            if (id == Voxels.LAVA_ELEMENT) {
                if (wood(ns) && r.nextFloat() < 0.30F * Voxels.reactivity(Voxels.LAVA_ELEMENT)) {
                    lv.setBlock(np, Blocks.COAL_BLOCK.defaultBlockState(), 3); // lava chars wood into coal
                    dropVanilla(np, new ItemStack(Items.COAL), 1.0F);
                    return;
                }
                // lava smelts real metal blocks into molten metal voxels
                if (r.nextFloat() < 0.12F) {
                    int molten = -1;
                    if (iron(ns)) molten = Voxels.MOLTEN_IRON;
                    else if (ns.is(Blocks.COPPER_BLOCK) || ns.is(Blocks.RAW_COPPER_BLOCK)
                            || ns.is(Blocks.COPPER_ORE) || ns.is(Blocks.DEEPSLATE_COPPER_ORE)) molten = Voxels.MOLTEN_COPPER;
                    else if (gold(ns)) molten = Voxels.MOLTEN_GOLD;
                    if (molten >= 0) {
                        lv.setBlock(np, Blocks.AIR.defaultBlockState(), 3);
                        if (lv instanceof net.minecraft.server.level.ServerLevel sl)
                            DustWorld.setVoxel(sl, np.getX() * 16 + 8, np.getY() * 16 + 8, np.getZ() * 16 + 8, molten);
                        return;
                    }
                }
                if ((ns.is(Blocks.ICE) || ns.is(Blocks.SNOW_BLOCK) || ns.is(Blocks.SNOW)) && r.nextBoolean()) {
                    lv.setBlock(np, Blocks.WATER.defaultBlockState(), 3);
                    return;
                }
                if (isFragilePlant(ns) && r.nextFloat() < 0.35F) {
                    lv.destroyBlock(np, true);
                    return;
                }
            } else if (id == Voxels.WATER_ELEMENT) {
                if (isFragilePlant(ns) && r.nextFloat() < 0.30F) {
                    lv.destroyBlock(np, true);
                    return;
                }
            } else if (id == Voxels.FLAME) {
                if (wood(ns) && r.nextFloat() < 0.35F) {
                    lv.setBlock(np, Blocks.FIRE.defaultBlockState(), 3);
                    return;
                }
            } else if (id == Voxels.THERMITE) {
                if (iron(ns) && r.nextFloat() < 0.20F) {
                    // thermite melts the iron block into molten iron voxels
                    lv.setBlock(np, Blocks.AIR.defaultBlockState(), 3);
                    if (lv instanceof net.minecraft.server.level.ServerLevel sl)
                        DustWorld.setVoxel(sl, np.getX() * 16 + 8, np.getY() * 16 + 8, np.getZ() * 16 + 8, Voxels.MOLTEN_IRON);
                    return;
                }
            } else if (id == Voxels.ACID) {
                if (iron(ns) && r.nextFloat() < 0.18F) {
                    // acid rusts iron into rust powder (not wood!), sometimes shedding an item
                    lv.setBlock(np, ModBlocks.RUST_POWDER.get().defaultBlockState(), 3);
                    dropVanilla(np, Voxels.itemFor(Voxels.RUST_POWDER), 0.20F);
                    return;
                }
            } else if (id == Voxels.MERCURY) {
                if (gold(ns) && r.nextFloat() < 0.12F) {
                    lv.setBlock(np, Blocks.AIR.defaultBlockState(), 3);
                    return;
                }
            }
        }
    }

    private void explode(int x, int y, int z, int rad) {
        explode(x, y, z, rad, Boom.Kind.CHEMICAL, 0);
    }

    private void explode(int x, int y, int z, int rad, Boom.Kind kind) {
        explode(x, y, z, rad, kind, 0);
    }

    /** Every radioactive element gets its own blast palette instead of one shared green flash. */
    static Boom.Kind radBlastKind(int id) {
        if (id == Voxels.URANIUM) return Boom.Kind.URANIUM_BLAST;
        if (id == Voxels.PLUTONIUM) return Boom.Kind.PLUTONIUM_BLAST;
        if (id == Voxels.POLONIUM) return Boom.Kind.POLONIUM_BLAST;
        if (id == Voxels.THORIUM) return Boom.Kind.THORIUM_BLAST;
        return Boom.Kind.NUCLEAR;
    }

    /** Matching spark colour for each radioactive element, so mixed piles read as different matter. */
    private static int radSparkColor(int id) {
        if (id == Voxels.URANIUM) return 0x78FF64;
        if (id == Voxels.PLUTONIUM) return 0x66B4FF;
        if (id == Voxels.POLONIUM) return 0xD8FF58;
        if (id == Voxels.THORIUM) return 0x9CCB84;
        if (id == Voxels.FALLOUT) return 0x90B840;
        if (id == Voxels.RAD_STEAM) return 0xC8FFD0;
        if (id == Voxels.ISOTOPE) return 0xAAFFCC;
        return 0x88DDFF;
    }

    /** Hard cap on detonations per game tick, so a chain reaction cannot snowball into a server stall. */
    private static int blastTick = -1;
    private static int blastsThisTick;

    private static boolean allowBlast(Level level) {
        int now = level == null ? 0 : (int) level.getGameTime();
        if (now != blastTick) {
            blastTick = now;
            blastsThisTick = 0;
        }
        return ++blastsThisTick <= 16;
    }

    /** Hard cap on new fire voxels per game tick, so a firestorm cannot ignite a whole valley at once. */
    private static int fireTick = -1;
    private static int firesThisTick;

    /** True if this tick still has fire budget; call before turning fuel into FLAME. */
    private boolean allowIgnition() {
        Level lv = self.level();
        int now = lv == null ? 0 : (int) lv.getGameTime();
        if (now != fireTick) {
            fireTick = now;
            firesThisTick = 0;
        }
        if (firesThisTick >= 24) return false;
        firesThisTick++;
        return true;
    }

    private void explode(int x, int y, int z, int rad, Boom.Kind kind, int sourceColor) {
        // Blasts are stronger than the old one-voxel-block cap, but still bounded. Variance makes
        // identical charges read differently; nuclear blasts stay deterministic so their colour and
        // steam output remain predictable.
        float multiplier = Math.max(1.0F, PowderConfig.BLAST_RADIUS_MULTIPLIER.get().floatValue());
        float variance = Math.max(0.0F, PowderConfig.BLAST_POWER_VARIANCE.get().floatValue());
        float chain = Math.max(0.0F, PowderConfig.BLAST_CHAIN_CHANCE.get().floatValue());
        if (!kind.nuclearLike && variance > 0.0F && r != null) {
            rad = Math.round(rad * (1.0F + (r.nextFloat() * 2.0F - 1.0F) * variance));
        }
        rad = Math.max(1, Math.min(Math.round(rad * multiplier),
                Math.max(1, PowderConfig.MAX_EXPLOSION_RADIUS_VOXELS.get())));
        // Too many detonations this tick: heat and shove, skip the terrain rewrite,
        // but still show the blast flash inside a GRAV well so dense reactions stay visible.
        if (!allowBlast(self.level())) {
            addPressure(x, y, z, rad * 20.0F);
            addAirHeat(x, y, z, rad * 60.0F);
            if (self.level() instanceof ServerLevel sl && gravHeld(idxI(x, y, z))) {
                float power = kind.nuclearLike
                        ? (float) Math.min(PowderConfig.RADIOACTIVE_BLAST_POWER_CAP.get(),
                                PowderConfig.RADIOACTIVE_BLAST_BASE_POWER.get()
                                        + rad * PowderConfig.RADIOACTIVE_BLAST_RADIUS_POWER.get())
                        : Math.min(2.2F, 0.35F + rad * 0.35F);
                Boom.later(sl, self.voxelCenter(x, y, z), power, kind, temp(x, y, z), sourceColor);
            }
            return;
        }
        // PT-style blast: pressure spike + outward wind + heat + debris + coloured flash
        addPressure(x, y, z, rad * 45.0F);
        if (self.level() instanceof ServerLevel sl) {
            float ambient = temp(x, y, z);
            BlockPos parent = self.blockPos();
            // x/y/z are voxel indices inside this 16ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â³ field, never whole-block offsets. Anchoring the
            // flash to the exact sub-voxel centre keeps uranium and every other quick blast at home,
            // including when the field sits inside Tiny World.
            Vec3 anchor = self.voxelCenter(x, y, z);
            // soft world cue (low power) so colour reads without deleting the chamber
            float power = kind.nuclearLike
                    ? (float) Math.min(PowderConfig.RADIOACTIVE_BLAST_POWER_CAP.get(),
                            PowderConfig.RADIOACTIVE_BLAST_BASE_POWER.get()
                                    + rad * PowderConfig.RADIOACTIVE_BLAST_RADIUS_POWER.get())
                    : Math.min(2.2F, 0.35F + rad * 0.35F);
            Boom.later(sl, anchor, power, kind, ambient, sourceColor);
            if (kind.nuclearLike) {
                // The steam loop only ever receives a capped, event-driven slice of a nuclear blast.
                double joules = Math.min(1.0E6D,
                        PowderConfig.FUSION_HEAT_PER_EVENT.get() * 0.01D + rad * 1000.0D);
                try { SteamLoop.fissionEnergy(sl, parent, joules); } catch (Throwable ignored) {}
            }
        }
        int a = airIdx(x, y, z);
        if (a >= 0 && a < self.air()[1].length) {
            // radial wind kick on air grid - stronger for more visible blast wind
            self.air()[1][a] += (r.nextFloat() - 0.5F) * rad * 6.0F;
            self.air()[2][a] += rad * 3.0F;
            self.air()[3][a] += (r.nextFloat() - 0.5F) * rad * 6.0F;
            airBusy = true;
        }
        // Radioactive blasts rise as a mushroom column; chemical blasts tear a ragged crater.
        boolean mushroom = kind.nuclearLike;
        for (int dx = -rad; dx <= rad; dx++) {
            for (int dy = -rad; dy <= rad; dy++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    int dist2 = dx * dx + dy * dy + dz * dz;
                    if (mushroom) {
                        // stem below the source, broad cap above it
                        float t = Math.max(0.0F, dy) / (float) rad;
                        float allowed = dy >= 0
                                ? rad * (0.30F + 1.05F * (float) Math.sin(Math.PI * Math.min(1.0F, t)))
                                : rad * 0.34F;
                        if (dx * dx + dz * dz > allowed * allowed) continue;
                        if (dy > rad) continue;
                    } else {
                        // smooth round fireball without jagged spikes
                        float noise = 0.90F + 0.14F * burstNoise(dx, dy, dz);
                        float flat = dy < 0 ? 0.92F : 1.0F;
                        if (dist2 > rad * rad * noise * flat) continue;
                    }
                    int tx = x + dx, ty = y + dy, tz = z + dz;
                    // Allow blasts to expand naturally across neighboring 16x16x16 fields
                    // instead of slicing flat into a cube at the parent block walls.
                    if (tx < -sn || tx >= sn * 2 || ty < -sn || ty >= sn * 2 || tz < -sn || tz >= sn * 2) continue;
                    int t = get(tx, ty, tz);
                    if (t < 0) continue;
                    if (t != 0) {
                        if (explosive(t)) {
                            // Chain arming is deliberately narrow now: only the hot core arms a
                            // neighbour, and only some of the time, so blasts stay interesting
                            // without turning into an unstoppable daisy-chain.
                            if (dist2 <= (rad * rad) / 4 && r.nextFloat() < chain) {
                                setTemp(tx, ty, tz, 600.0F);
                            }
                            continue;
                        }
                        if (Voxels.radioactive(t)) {
                            // A nuclear blast heats nearby fissile fuel without deleting it, so a
                            // mixed pile chains into its own differently coloured detonations.
                            if (dist2 <= rad * rad && r.nextFloat() < 0.35F) {
                                setTemp(tx, ty, tz, Math.max(temp(tx, ty, tz), 650.0F));
                            }
                            continue;
                        }
                        if (Voxels.isWormSegment(t)) {
                            // Enough blast force splatters a worm into blood (kept cool so it
                            // does not instantly clot back into dirt).
                            if (rad >= 2) put(tx, ty, tz, Voxels.BLOOD, AMBIENT);
                            continue;
                        }
                        if (Voxels.kind(t) == Voxels.K.STATIC && t != Voxels.FUSE && t != Voxels.C4) continue;
                    }
                    // Fling movable voxels outward so explosions scatter debris; gravity can pull it back.
                    if (t != 0 && Voxels.kind(t) != Voxels.K.STATIC && dist2 > 0) {
                        float fx = tx - x;
                        float fy = ty - y;
                        float fz = tz - z;
                        float len = (float) Math.sqrt(Math.max(1.0F, fx * fx + fy * fy + fz * fz));
                        boolean isLocal = local(tx, ty, tz);
                        boolean gravPulled = isLocal && gravHeld(idxI(tx, ty, tz));
                        float power = Math.max(10.0F, rad * 6.0F) * (1.0F - Math.min(1.0F, len / Math.max(1.0F, rad)));
                        if (gravPulled) power *= 2.2F;
                        if (isLocal) {
                            int i = idxI(tx, ty, tz);
                            self.vx()[i] = clampVel(self.vx()[i] + (fx / len) * power);
                            self.vy()[i] = clampVel(self.vy()[i] + (fy / len) * power * 0.85F + 0.8F * rad);
                            self.vz()[i] = clampVel(self.vz()[i] + (fz / len) * power);
                            self.t()[i] = Math.min(2500.0F, self.t()[i] + 120.0F + rad * 10.0F);
                        }
                        // Push the voxel outward hard now (strong immediate blast), then let
                        // normal gravity/velocity pull it back for an implosion feel.
                        int steps = Math.max(6, Math.min(rad * 6 + 14, 96));
                        if (gravPulled) steps = Math.min(128, steps + rad * 5);
                        float afx = Math.abs(fx), afy = Math.abs(fy), afz = Math.abs(fz);
                        float invLen = 1.0F / len;
                        int sfx = fx == 0 ? (r.nextBoolean() ? 1 : -1) : (fx > 0 ? 1 : -1);
                        int sfy = fy == 0 ? (r.nextBoolean() ? 1 : -1) : (fy > 0 ? 1 : -1);
                        int sfz = fz == 0 ? (r.nextBoolean() ? 1 : -1) : (fz > 0 ? 1 : -1);
                        int cx2 = tx, cy2 = ty, cz2 = tz;
                        for (int s = 0; s < steps; s++) {
                            // Step each axis probabilistically by its radial share to avoid spiky
                            // 6-axis/diagonal starburst artifacts.
                            int nx = cx2 + (r.nextFloat() < afx * invLen ? sfx : 0);
                            int ny = cy2 + (r.nextFloat() < afy * invLen ? sfy : 0);
                            int nz = cz2 + (r.nextFloat() < afz * invLen ? sfz : 0);
                            if (nx == cx2 && ny == cy2 && nz == cz2) continue;
                            if (nx < -sn || nx >= sn * 2 || ny < -sn || ny >= sn * 2 || nz < -sn || nz >= sn * 2) break;
                            int dest = get(nx, ny, nz);
                            if (dest == 0) {
                                swap(cx2, cy2, cz2, nx, ny, nz);
                                cx2 = nx; cy2 = ny; cz2 = nz;
                            } else if (Voxels.kind(dest) != Voxels.K.STATIC && r.nextInt(3) != 0) {
                                // Keep blasting through movable clutter so more voxels fly at once.
                                swap(cx2, cy2, cz2, nx, ny, nz);
                                cx2 = nx; cy2 = ny; cz2 = nz;
                            } else {
                                break;
                            }
                        }
                        // Most actual voxels survive as debris and get pulled back by gravity.
                        if (r.nextFloat() < 0.85F) continue;
                        // small remainder gets consumed by the blast below
                    }
                    setTemp(tx, ty, tz, 800.0F + r.nextInt(400));
                    if (mushroom) {
                        // white-hot core, glowing green cloud, radioactive fallout at the rim
                        int roll = r.nextInt(12);
                        if (dist2 <= 4) {
                            put(tx, ty, tz, Voxels.FLAME, 2600.0F);
                            if (sourceColor != 0) setTint(tx, ty, tz, sourceColor);
                        } else if (roll < 8) {
                            int debris = rollRadSteam() ? Voxels.RAD_STEAM : 0;
                            put(tx, ty, tz, debris, 500.0F);
                            if (sourceColor != 0 && debris != 0) setTint(tx, ty, tz, sourceColor);
                        } else if (roll < 9) {
                            put(tx, ty, tz, Voxels.FALLOUT, 320.0F);
                            if (sourceColor != 0) setTint(tx, ty, tz, sourceColor);
                        } else if (roll < 11) {
                            put(tx, ty, tz, Voxels.FLAME, 1500.0F);
                            if (sourceColor != 0) setTint(tx, ty, tz, sourceColor);
                        } else {
                            put(tx, ty, tz, 0, AMBIENT);
                        }
                        continue;
                    }
                    // Radial density falloff: dense core, ragged wispy outer rim (avoids a solid cube of gas).
                    float edgeT = (float) Math.sqrt(dist2) / Math.max(1.0F, rad);
                    if (edgeT > 0.55F && r.nextFloat() < (edgeT - 0.50F) * 1.15F) {
                        continue;
                    }
                    int roll = r.nextInt(10);
                    boolean placed = true;
                    if (dist2 <= 1) {
                        put(tx, ty, tz, Voxels.FLAME, 1100.0F);
                    } else if (roll < 5) {
                        put(tx, ty, tz, Voxels.FLAME, 900.0F);
                    } else if (roll < 7) {
                        put(tx, ty, tz, Voxels.SMOKE, 150.0F);
                    } else if (roll < 8) {
                        // blasts leave smoke, not water: steam used to condense into puddles everywhere
                        put(tx, ty, tz, Voxels.SMOKE, 220.0F);
                    } else {
                        put(tx, ty, tz, 0, AMBIENT);
                        placed = false;
                    }
                    if (placed) {
                        if (sourceColor != 0) setTint(tx, ty, tz, sourceColor);
                        // Type-specific random landing area: some blasts scatter into pockets.
                        if (kind == Boom.Kind.ELECTRIC || kind == Boom.Kind.PLASMA_BURST || kind == Boom.Kind.FIREWORK
                                || kind == Boom.Kind.STORM_BURST || kind == Boom.Kind.SONIC_BURST) {
                            int rx = tx + r.nextInt(5) - 2;
                            int ry = ty + r.nextInt(5) - 2;
                            int rz = tz + r.nextInt(5) - 2;
                            if (inParentBlock(rx, ry, rz) && get(rx, ry, rz) == 0) {
                                int moved = get(tx, ty, tz);
                                float mt = temp(tx, ty, tz);
                                put(tx, ty, tz, 0, AMBIENT);
                                put(rx, ry, rz, moved, mt);
                                if (sourceColor != 0) setTint(rx, ry, rz, sourceColor);
                                tx = rx; ty = ry; tz = rz;
                            }
                        } else if (kind == Boom.Kind.SLIME_BURST || kind == Boom.Kind.WATER_BURST || kind == Boom.Kind.OIL_BURST
                                || kind == Boom.Kind.HONEY_BURST || kind == Boom.Kind.MUSHROOM_BURST) {
                            int rx = tx + r.nextInt(3) - 1;
                            int ry = ty - r.nextInt(2);
                            int rz = tz + r.nextInt(3) - 1;
                            if (inParentBlock(rx, ry, rz) && get(rx, ry, rz) == 0) {
                                int moved = get(tx, ty, tz);
                                float mt = temp(tx, ty, tz);
                                put(tx, ty, tz, 0, AMBIENT);
                                put(rx, ry, rz, moved, mt);
                                if (sourceColor != 0) setTint(rx, ry, rz, sourceColor);
                                tx = rx; ty = ry; tz = rz;
                            }
                        }
                        blastKick(tx, ty, tz, dx, dy, dz, rad);
                    }
            }

        }
        // Only emit directional jets for mushroom-like nuclear blasts; chemical/liquid blasts
        // stay as smooth expanding fireballs without sharp spikes sticking out.
        if (mushroom) {
            blastJets(x, y, z, rad, true);
        }
        // "Nearby dust reacts" response: brief color pulse / shockwave ripple on surrounding
        // non-static dust voxels just outside the blast core.
        int rippleR = rad + 3;
        for (int k = 0; k < 10; k++) {
            int rx = x + r.nextInt(rippleR * 2 + 1) - rippleR;
            int ry = y + r.nextInt(rippleR * 2 + 1) - rippleR;
            int rz = z + r.nextInt(rippleR * 2 + 1) - rippleR;
            int rid = get(rx, ry, rz);
            if (rid > 0 && Voxels.kind(rid) != Voxels.K.STATIC) {
                setTemp(rx, ry, rz, Math.min(1200.0F, temp(rx, ry, rz) + 45.0F));
                setTint(rx, ry, rz, sourceColor != 0 ? sourceColor : 0xFFCC88);
            }
        }
        blastSpill(x, y, z, rad, mushroom);
        busy = true;
    }
    }


    /** Give blast debris outward velocity so powerful explosions overpower grav pull briefly. */
    private void blastKick(int x, int y, int z, int dx, int dy, int dz, int rad) {
        if (look(x, y, z) != 3) return;
        FieldOwner be = cells[lastSlot];
        int bi = idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
        float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < 0.5F) d = 1.0F;
        float v = Math.min(6.0F, 2.2F + rad * 0.45F);
        // If grav is pulling this voxel, give it extra blast velocity so the explosion wins.
        if (gravHeld(bi)) v *= 1.8F;
        // Random area math: jitter scatter so debris lands in pockets, not perfect rings.
        float jx = (r.nextFloat() - 0.5F) * 0.9F;
        float jy = (r.nextFloat() - 0.5F) * 0.7F;
        float jz = (r.nextFloat() - 0.5F) * 0.9F;
        be.vx()[bi] = nz((dx / d) * v + jx);
        be.vy()[bi] = nz((dy / d) * v * 0.7F + 0.4F + jy);
        be.vz()[bi] = nz((dz / d) * v + jz);
        be.drops()[bi] = 5; // explosion voxel: can dye a neighbor once
    }
    /**
     * Bounded cross-block scorching. A strong blast can reach past its own 16ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â³ field, but every write
     * goes through the normal world-voxel path under a much smaller budget than the dense in-field pass.
     */
    private void blastSpill(int x, int y, int z, int rad, boolean mushroom) {
        int spillBlocks = Math.max(0, PowderConfig.BLAST_SPILL_BLOCKS.get());
        int budget = Math.max(0, PowderConfig.BLAST_SPILL_WRITES.get());
        if (spillBlocks == 0 || budget == 0 || !(self.level() instanceof ServerLevel sl)) return;
        Vec3 centre = self.voxelCenter(x, y, z);
        int cx = (int) Math.floor(centre.x * 16.0D);
        int cy = (int) Math.floor(centre.y * 16.0D);
        int cz = (int) Math.floor(centre.z * 16.0D);
        BlockPos parent = self.blockPos();
        int reach = rad + spillBlocks * 16;
        int attempts = budget * 8;
        int written = 0;
        for (int i = 0; i < attempts && written < budget; i++) {
            int vx = cx + r.nextInt(reach * 2 + 1) - reach;
            int vy = cy + r.nextInt(reach * 2 + 1) - reach;
            int vz = cz + r.nextInt(reach * 2 + 1) - reach;
            BlockPos block = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
            if (block.equals(parent)) continue;
            int dx = vx - cx, dy = vy - cy, dz = vz - cz;
            if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
            int id = DustWorld.readVoxel(sl, vx, vy, vz);
            if (id <= 0 || (Voxels.kind(id) == Voxels.K.STATIC && id != Voxels.FUSE
                    && id != Voxels.C4)) continue;
            DustWorld.clearVoxel(sl, vx, vy, vz);
            int product = mushroom ? (rollRadSteam() && r.nextInt(4) == 0 ? Voxels.RAD_STEAM : Voxels.FLAME)
                    : (r.nextInt(3) == 0 ? Voxels.SMOKE : Voxels.FLAME);
            if (DustWorld.putExact(sl, vx, vy, vz, product)) written++;
        }
    }

    /** Fingers of fire and dust thrown out of a blast, with their own pressure kick. */
    private void blastJets(int x, int y, int z, int rad, boolean mushroom) {
        int jets = 1 + r.nextInt(2);
        for (int j = 0; j < jets; j++) {
            // pick a mostly-horizontal direction, biased upward for a mushroom cloud
            float ang = r.nextFloat() * 6.2832F;
            double dirX = Math.cos(ang), dirZ = Math.sin(ang);
            double dirY = mushroom ? 0.25 + r.nextDouble() * 0.5 : (r.nextDouble() - 0.35) * 0.8;
            int len = Math.min(PowderConfig.MAX_EXPLOSION_RADIUS_VOXELS.get(),
                    (int) (rad * (1.4F + r.nextFloat() * 1.1F)));
            for (int s = 1; s <= len; s++) {
                double widen = s * 0.22;
                int bx = x + (int) Math.round(dirX * s + (r.nextDouble() - 0.5) * widen);
                int by = y + (int) Math.round(dirY * s + (r.nextDouble() - 0.5) * widen);
                int bz = z + (int) Math.round(dirZ * s + (r.nextDouble() - 0.5) * widen);
                if (!inParentBlock(bx, by, bz)) break;
                int t = get(bx, by, bz);
                if (t > 0 && Voxels.kind(t) == Voxels.K.STATIC) break;   // jet stops at solids
                if (s <= len / 2) put(bx, by, bz, Voxels.FLAME, 1400.0F);
                else if (r.nextBoolean()) put(bx, by, bz, Voxels.SMOKE, 200.0F);
                else put(bx, by, bz, 0, AMBIENT);
            }
            int a = (x >> 2) + airN() * ((y >> 2) + airN() * (z >> 2));
            if (a >= 0 && a < 64) {
                self.air()[1][a] += (float) dirX * rad * 4.0F;
                self.air()[2][a] += (float) dirY * rad * 3.0F;
                self.air()[3][a] += (float) dirZ * rad * 4.0F;
            }
        }
        // ground ring of dust, only for low air-burst chemical blasts
        if (!mushroom) {
            for (int i = 0; i < rad * 3; i++) {
                float ang = r.nextFloat() * 6.2832F;
                int ring = Math.min(PowderConfig.MAX_EXPLOSION_RADIUS_VOXELS.get(), rad + 1);
                int bx = x + (int) Math.round(Math.cos(ang) * ring);
                int bz = z + (int) Math.round(Math.sin(ang) * ring);
                if (!inParentBlock(bx, y - 1, bz) || !inParentBlock(bx, y, bz)) continue;
                if (get(bx, y - 1, bz) == 0 && get(bx, y, bz) == 0 && r.nextBoolean()) {
                    put(bx, y, bz, Voxels.SMOKE, 120.0F);
                }
            }
        }
    }

    /** Cheap deterministic 0..1 noise, used to make blast craters ragged instead of spherical. */
    private static float burstNoise(int x, int y, int z) {
        int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        h ^= h >>> 13;
        h *= 0x5bd1e995;
        h ^= h >>> 15;
        return (h & 255) / 255.0F;
    }

    /* ------------------------------------------------------------ chemistry */

    /** True when an element sits within a small voxel radius, without needing a direct face touch. */
    private boolean nearElementWithin(int wanted, int x, int y, int z, int radius) {
        int r2 = radius * radius;
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 == 0 || d2 > r2) continue;
                    if (get(x + dx, y + dy, z + dz) == wanted) return true;
                }
            }
        }
        return false;
    }

    /**
     * Radioactive voxels store energy in {@code exposure} up to their cap ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â but only when something is
     * actually acting on them: fire, lava, a heater, genuinely hot matter or hot air, or an energy
     * particle strike. Sitting next to other fuel is NOT enough any more, so a pile of plutonium can
     * be placed and left alone without ever detonating itself. At the cap it detonates (or, with blasts
     * disabled, becomes a permanent meltdown).
     */
    private boolean radioCharge(int id, int x, int y, int z) {
        int at = idxI(x, y, z);
        int e = self.exposure()[at] & 0xFF;
        float t = self.t()[at];

        boolean lavaContact = nearElementWithin(Voxels.LAVA_ELEMENT, x, y, z, 2);
        boolean touchedByFire = near(x, y, z, Voxels.FLAME) || lavaContact;
        boolean heated = touchedByFire || near(x, y, z, Voxels.HEATER)
                || t >= 250.0F || airTemp(x, y, z) >= 250.0F;

        int gain = 0;
        if (heated) {
            gain = 1;
            if (id == Voxels.POLONIUM) gain = 2;      // polonium is the liveliest isotope
            if (t > 600.0F) gain += 1;
            if (touchedByFire) gain += 1;
            // A single uranium grain near lava cooks off in about a second of sustained exposure.
            // The temperature kick makes the soak reliable even when the surrounding air is still cool.
            if (id == Voxels.URANIUM && lavaContact) {
                gain = Math.max(gain, 3);
                t = Math.max(t, 240.0F + e * 2.0F);
                setTemp(x, y, z, t);
            }
        }

        // Every energy species has its own chance, charge transfer and side effect (below).
        int hitGain = radioEnergyStrike(id, x, y, z);
        if (hitGain > 0) gain += hitGain;
        else if (hitGain < 0) e = Math.max(0, e + hitGain);

        int cap = radioCap(id);
        boolean mayExplode = PowderConfig.RADIO_ENERGY_BUILDUP.get();
        if (gain > 0) {
            e = Math.min(cap, e + gain);
        } else if (e > 0 && r.nextInt(6) == 0) {
            e--;                                      // no more heat: the charge bleeds away
        }
        self.exposure()[at] = (byte) e;
        float charge = (float) e / cap;
        if (gain > 0) sparkReaction(id, x, y, z);   // radioactive charging now has visible colour feedback
        // heat rises with stored energy: a nearly critical isotope glows at ~1400 ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C
        setTemp(x, y, z, Math.max(self.t()[at], 40.0F + charge * 1400.0F));
        // Note: deliberately no unconditional busy flag here. Charging used to keep every block holding
        // an isotope awake forever, which meant a full 4096-voxel pass twice a second for a dormant
        // pile. The block sleeps unless something nearby is actually happening.

        // A charged isotope is a furnace, but it only melts neighbours on some ticks so big piles
        // do not rewrite half a chamber every frame.
        if (charge >= 0.35F && r.nextInt(3) == 0) {
            radiateMelt(x, y, z, 40.0F + 200.0F * charge);
            busy = true;
        }

        if (mayExplode && e >= cap) {
            self.exposure()[at] = 0;
            put(x, y, z, 0, AMBIENT);
            int rad = id == Voxels.PLUTONIUM || id == Voxels.POLONIUM ? 4 : 3;
            int blastColor = Voxels.color(id);
            explode(x, y, z, rad, radBlastKind(id), blastColor);
            fissionProducts(id, x, y, z);
            // scatter fallout / rad steam
            for (int d = 0; d < 6; d++) {
                int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                if (get(tx, ty, tz) == 0 && rollRadSteam()) {
                    int debris = r.nextInt(4) == 0 ? Voxels.FALLOUT : Voxels.RAD_STEAM;
                    put(tx, ty, tz, debris, 200.0F + e);
                    setTint(tx, ty, tz, blastColor);
                }
            }
            if (id == Voxels.PLUTONIUM) {
                compatDrop("plutonium_pellet", 0.4F);
                compatDrop("polonium", 0.2F);
            } else if (id == Voxels.URANIUM) {
                compatDrop("uranium_dust", 0.35F);
            }
            maybeRecipeDrop(x, y, z, id, 0.25F);
            return true;
        }
        if (!mayExplode && charge >= 1.0F) {
            // blasts disabled: the cap is a permanent meltdown instead of a bang
            radiateMelt(x, y, z, 420.0F);
        }
        // soft emissions while charging
        if (charge > 0.33F && r.nextInt(30) == 0 && rollRadSteam()) {
            int d = r.nextInt(6);
            int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
            if (get(tx, ty, tz) == 0) put(tx, ty, tz, Voxels.RAD_STEAM, 100.0F);
        }
        return false;
    }

    /**
     * One neighbouring energy species drives radioactive matter in its own way. Every species has
     * an independent config chance and charge transfer; EMP is the one that drains instead of feeding.
     */
    private int radioEnergyStrike(int id, int x, int y, int z) {
        int start = r.nextInt(6);
        for (int k = 0; k < 6; k++) {
            int d = (start + k) % 6;
            int eid = nget(x, y, z, d);
            if (eid <= 0) continue;

            float chance;
            int gain;
            if (eid == Voxels.PHOTON) {
                chance = PowderConfig.RADIO_PHOTON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_PHOTON_GAIN.get();
            } else if (eid == Voxels.NEUTRON) {
                chance = PowderConfig.RADIO_NEUTRON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_NEUTRON_GAIN.get();
            } else if (eid == Voxels.PROTON) {
                chance = PowderConfig.RADIO_PROTON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_PROTON_GAIN.get();
            } else if (eid == Voxels.ELECTRON) {
                chance = PowderConfig.RADIO_ELECTRON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_ELECTRON_GAIN.get();
            } else if (eid == Voxels.BLUE_PHOTON) {
                chance = PowderConfig.RADIO_BLUE_PHOTON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_BLUE_PHOTON_GAIN.get();
            } else if (eid == Voxels.RED_PHOTON) {
                chance = PowderConfig.RADIO_RED_PHOTON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_RED_PHOTON_GAIN.get();
            } else if (eid == Voxels.DRAY) {
                chance = PowderConfig.RADIO_DRAY_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_DRAY_GAIN.get();
            } else if (eid == Voxels.CRAY) {
                chance = PowderConfig.RADIO_CRAY_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_CRAY_GAIN.get();
            } else if (eid == Voxels.ARAY) {
                chance = PowderConfig.RADIO_ARAY_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_ARAY_GAIN.get();
            } else if (eid == Voxels.BRAY) {
                chance = PowderConfig.RADIO_BRAY_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_BRAY_GAIN.get();
            } else if (eid == Voxels.EMP) {
                chance = PowderConfig.RADIO_EMP_CHANCE.get().floatValue();
                gain = -PowderConfig.RADIO_EMP_DRAIN.get();
            } else if (eid == Voxels.SPRK) {
                chance = PowderConfig.RADIO_SPRK_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_SPRK_GAIN.get();
            } else if (eid == Voxels.GRAVITON) {
                chance = PowderConfig.RADIO_GRAVITON_CHANCE.get().floatValue();
                gain = PowderConfig.RADIO_GRAVITON_GAIN.get();
            } else {
                continue;
            }
            if (r.nextFloat() >= chance) continue;

            int ex = x + DX[d], ey = y + DY[d], ez = z + DZ[d];
            put(ex, ey, ez, 0, AMBIENT);
            if (eid == Voxels.PHOTON) {
                setTemp(x, y, z, Math.min(3000.0F, temp(x, y, z) + 60.0F));
                addAirHeat(x, y, z, 60.0F);
            } else if (eid == Voxels.NEUTRON) {
                if (r.nextFloat() < PowderConfig.RADIO_ISOTOPE_TRANSMUTE_CHANCE.get().floatValue()) {
                    int next = id == Voxels.URANIUM ? Voxels.PLUTONIUM
                            : id == Voxels.PLUTONIUM ? Voxels.POLONIUM
                            : id == Voxels.DEUTERIUM ? Voxels.TRITIUM : 0;
                    if (next > 0) morph(x, y, z, next);
                }
            } else if (eid == Voxels.PROTON) {
                setTemp(x, y, z, Math.min(3000.0F, temp(x, y, z) + 40.0F));
                addPressure(x, y, z, 2.0F);
            } else if (eid == Voxels.ELECTRON) {
                setExposure(x, y, z, r.nextInt(6));
                addAirHeat(x, y, z, -25.0F);
            } else if (eid == Voxels.BLUE_PHOTON) {
                setTemp(x, y, z, Math.max(-150.0F, temp(x, y, z) - 30.0F));
                addAirHeat(x, y, z, -30.0F);
            } else if (eid == Voxels.RED_PHOTON) {
                addAirHeat(x, y, z, 140.0F);
                addPressure(x, y, z, 1.0F);
            } else if (eid == Voxels.DRAY) {
                addPressure(x, y, z, 1.0F);
            } else if (eid == Voxels.CRAY) {
                addPressure(x, y, z, 4.0F);
            } else if (eid == Voxels.ARAY) {
                addPressure(x, y, z, 3.0F);
            } else if (eid == Voxels.BRAY) {
                addPressure(x, y, z, -2.0F);
            } else if (eid == Voxels.EMP) {
                addPressure(x, y, z, -3.0F);
            } else if (eid == Voxels.SPRK) {
                addPressure(x, y, z, 4.0F);
            } else if (eid == Voxels.GRAVITON) {
                addPressure(x, y, z, 3.0F);
            }
            return gain;
        }
        return 0;
    }

    /** Stored-energy cap for a radioactive element. */
    private static int radioCap(int id) {
        if (id == Voxels.POLONIUM) return 110;
        if (id == Voxels.PLUTONIUM) return 140;
        if (id == Voxels.URANIUM) return 120;   // ~20 sim steps under lava soak: a visible delay, not instant
        if (id == Voxels.THORIUM) return 230;
        if (id == Voxels.FALLOUT) return 250;
        return 180;
    }

    /** Radiates heat into neighbouring voxels and melts the ones that have a molten form. */
    private void radiateMelt(int x, int y, int z, float heat) {
        for (int i = 0; i < 2; i++) {
            int d = r.nextInt(6);
            int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
            int t = get(tx, ty, tz);
            if (t <= 0) continue;
            setTemp(tx, ty, tz, Math.min(3000.0F, temp(tx, ty, tz) + heat * Math.max(0.15F, Voxels.hcond(t))));
            int melt = moltenForm(t);
            if (melt > 0 && r.nextFloat() < 0.05F + heat / 9000.0F) {
                put(tx, ty, tz, melt, 1800.0F);
                changed = true;
            }
        }
    }

    /**
     * Vibranium soaks up energy and heat (stored in {@code exposure}, 0ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã¢â‚¬Å“255). At full charge it lets the
     * whole lot go at once: a pressure spike, a fusion flash and a spray of photons and electrons.
     * It is never consumed ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â it just starts charging again.
     */
    private void vibraniumStep(int x, int y, int z, int at) {
        int charge = self.exposure()[at] & 0xFF;
        int gain = 0;
        // absorbs energy particles that touch it
        int d = randomNeighbour(x, y, z, Voxels.PHOTON);
        if (d < 0) d = randomNeighbour(x, y, z, Voxels.ELECTRON);
        if (d < 0) d = randomNeighbour(x, y, z, Voxels.NEUTRON);
        if (d < 0) d = randomNeighbour(x, y, z, Voxels.PROTON);
        if (d >= 0) {
            put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            gain += 26;
        }
        float t = self.t()[at];
        if (t > 300.0F) gain += 4;
        if (near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT)) gain += 3;
        if (gain > 0) {
            charge = Math.min(255, charge + gain);
            self.exposure()[at] = (byte) charge;
        }
        if (charge >= 240) {
            // full: release everything
            self.exposure()[at] = 0;
            addPressure(x, y, z, 70.0F);
            addAirHeat(x, y, z, 300.0F);
            if (self.level() instanceof ServerLevel sl) {
                Boom.later(sl, self.blockPos(), 2.0F, Boom.Kind.FUSION, 500.0F);
            }
            for (int i = 0; i < 6; i++) {
                int tx = x + DX[i], ty = y + DY[i], tz = z + DZ[i];
                int neighbour = get(tx, ty, tz);
                if (neighbour == Voxels.URANIUM) {
                    // A voxel fusion flash has no fire block, so charge the uranium directly. It
                    // detonates on its next uranium step using the normal fission logic.
                    FieldOwner target = ensure(tx, ty, tz);
                    if (target != null) {
                        int j = idxI(Math.floorMod(tx, sn), Math.floorMod(ty, sn), Math.floorMod(tz, sn));
                        target.exposure()[j] = (byte) Math.max(target.exposure()[j] & 0xFF,
                                radioCap(Voxels.URANIUM));
                        target.touch();
                        target.wakeFromNeighbour();
                        target.markChanged();
                    }
                } else if (neighbour == 0) {
                    put(tx, ty, tz, r.nextBoolean() ? Voxels.PHOTON : Voxels.ELECTRON, AMBIENT);
                }
            }
            changed = true;
            busy = true;
            return;
        }
        // slow leak while charging, so a charged block visibly glows and spits
        if (charge > 60 && r.nextInt(50) == 0) {
            int d2 = r.nextInt(6);
            if (get(x + DX[d2], y + DY[d2], z + DZ[d2]) == 0) {
                put(x + DX[d2], y + DY[d2], z + DZ[d2], Voxels.PHOTON, AMBIENT);
                self.exposure()[at] = (byte) Math.max(0, charge - 40);
                busy = true;
            }
        }
    }

    /**
     * Bismuth grows hopper crystals: real bismuth crystallises as stepped cubes, so new voxels are
     * added on the shell of a growing cube, layer by layer, one voxel at a time. Each layer is slightly
     * inset from the one below, which is exactly the "hopper" look.
     */
    private void growBismuth(int x, int y, int z) {
        for (int size = 1; size <= 4; size++) {
            int rad = size;
            for (int attempt = 0; attempt < 32; attempt++) {
                int dx = r.nextInt(2 * rad + 1) - rad;
                int dy = r.nextInt(2 * rad + 1) - rad;
                int dz = r.nextInt(2 * rad + 1) - rad;
                if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) != rad) continue; // shell only
                int tx = x + dx, ty = y + dy, tz = z + dz;
                if (get(tx, ty, tz) != 0) continue;
                if (!touchingBismuth(tx, ty, tz)) continue;   // crystals only grow from the crystal
                put(tx, ty, tz, Voxels.BISMUTH, AMBIENT);
                changed = true;
                busy = true;
                return;
            }
        }
    }

    private boolean touchingBismuth(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            if (get(x + DX[d], y + DY[d], z + DZ[d]) == Voxels.BISMUTH) return true;
        }
        return false;
    }

    /** What a red-hot isotope turns a neighbour into, or -1 when the neighbour only gets hot. */
    private static int moltenForm(int id) {
        if (id == Voxels.STONE || id == Voxels.GLASS) return Voxels.LAVA_ELEMENT;
        if (id == Voxels.IRON) return Voxels.MOLTEN_IRON;
        if (id == Voxels.COPPER) return Voxels.MOLTEN_COPPER;
        if (id == Voxels.GOLD) return Voxels.MOLTEN_GOLD;
        if (id == Voxels.TUNGSTEN) return Voxels.MOLTEN_TUNGSTEN;
        if (id == Voxels.QUARTZ) return Voxels.MOLTEN_QUARTZ;
        if (id == Voxels.CLAY) return Voxels.MOLTEN_CLAY;
        if (id == Voxels.CERAMIC) return Voxels.MOLTEN_CERAMIC;
        if (id == Voxels.SAND_ELEMENT) return Voxels.GLASS;
        if (id == Voxels.ICE || id == Voxels.SNOW || id == Voxels.RIME) return Voxels.WATER_ELEMENT;
        if (id == Voxels.WOOD || id == Voxels.LEAF || id == Voxels.VINE || id == Voxels.SEED
                || id == Voxels.ACORN || id == Voxels.WORM || id == Voxels.MYCELIUM
                || id == Voxels.MUSHROOM || id == Voxels.PLANT || id == Voxels.TRUNK
                || id == Voxels.SAWDUST || id == Voxels.WAX || id == Voxels.OIL
                || id == Voxels.NAPALM || id == Voxels.GEL || id == Voxels.COAL_DUST) return Voxels.FLAME;
        return -1;
    }

    /**
     * Powder Toy GRAV, reimagined as a black hole: it never destroys matter, it just reels it in and
     * holds it at the core. Reach, sample count and pull speed are all config-driven; the default speed
     * is one full block per simulated second, so the well feels steady instead of teleporting matter.
     */
    /** Every form of GRAV is a magnet: the static voxel, the gravity pump gas and the graviton gas. */
    static boolean isGravSource(int id) {
        return id == Voxels.GRAVITY || id == Voxels.GPMP || id == Voxels.GRAVITON
                || id == Voxels.ANTIMATTER;
    }

    /**
     * Attractors pull each other as well as ordinary matter. Powder Toy's GRAV reels in solid
     * elements too, so a grain can drag stone, metal and smoke alike; vanilla world blocks are
     * walls because they are not voxels. {@code gravityPullStaticVoxels=false} restores the old
     * "only loose matter" behaviour.
     */
    private static boolean isGravTarget(int id) {
        if (id <= 0) return false;
        if (isGravSource(id)) return false; // keep grav balls stable
        if (id == Voxels.REDSTONE || PortalManager.isPortal(id)) return false;
        if (Voxels.kind(id) == Voxels.K.STATIC) {
            return gravTuning().pullStatic;
        }
        return true;
    }

    /**
     * Freshly brushed voxels keep their short cohesion anchor. GRAV used to ignore that anchor and
     * vacuum the new globe away before it could settle, which made every later placement look like a
     * no-op. Let anchored matter finish settling; the well can pull it once cohesion releases.
     */
    private boolean gravTargetAt(int x, int y, int z, int id) {
        // GRAV pulls every voxel it can reach, including freshly placed ones.
        return isGravTarget(id);
    }

    /**
     * Gravity wells merge with each other, but ordinary matter still stops at a solid well core.
     *
     * <p>The comparison is {@code <=}: a pulled voxel must be able to displace matter of the same
     * weight, otherwise a cloud of smoke or a packed pile can never shift toward the well when a
     * neighbour is the same element and the old strict {@code <} test refused every swap. Motion is
     * always toward the core, so equal-weight swaps cannot loop.</p>
     */
    private static boolean canGravSwap(int movingId, int targetId) {
        if (targetId == 0) return true;
        if (isGravSource(movingId) && isGravSource(targetId)) return true;
        if (!isGravTarget(targetId) || isGravSource(targetId)) return false;
        // When pulled by gravity, allow swapping through matter so fluids/gases can collapse into
        // an orb instead of stacking into cubes. Movement is always toward the core.
        return true;
    }

    /** One scan builds the source list before every GRAV pass. Targets are sampled locally per source. */
    private static final float ORBIT_PULL = 1.6F;
    private static final float ORBIT_MAX_SPEED = 1.2F;
    private static final int ORBIT_MAX_PARTICLES = 128;

    /**
     * Particles of internal type GRAVITON (shown as "Gravity") attract each other and keep their
     * momentum, so they circle. They pass through each other by swapping cells. Works within one
     * field; other matter and the field edge reflect them.
     */
    /** Scratch reused by {@link #orbitStep()} so a busy graviton field allocates nothing per step. */
    private final int[] orbitAt = new int[ORBIT_MAX_PARTICLES];
    private final float[] orbitVel = new float[ORBIT_MAX_PARTICLES * 3];

    private void orbitStep() {
        if (self.gravitonCount() < 2) return; // maintained count: skip the full-field scan entirely
        int[] at = orbitAt;
        int n = 0;
        for (int i = 0; i < self.c().length && n < at.length; i++) {
            if ((self.c()[i]) == Voxels.GRAVITON) at[n++] = i;
        }
        if (n < 2) return;
        // Velocities are read up front because swapping cells overwrites the stored vectors.
        float[] v = orbitVel;
        for (int p = 0; p < n; p++) {
            int i = at[p];
            int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
            float ax = 0.0F, ay = 0.0F, az = 0.0F;
            for (int q = 0; q < n; q++) {
                if (q == p) continue;
                int j = at[q];
                float dx = j % sn - x, dy = (j / sn) % sn - y, dz = j / (sn * sn) - z;
                float d2 = Math.max(4.0F, dx * dx + dy * dy + dz * dz);   // softened up close
                float k = ORBIT_PULL / (d2 * (float) Math.sqrt(d2));
                ax += dx * k; ay += dy * k; az += dz * k;
            }
            float vx = self.vx()[i], vy = self.vy()[i], vz = self.vz()[i];
            if (vx * vx + vy * vy + vz * vz < 0.01F) {
                // Starting from rest would just collapse: give a sideways kick so it orbits.
                vx = -az + ay; vy = -ax + az; vz = -ay + ax;
                float len = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
                if (len > 0.0001F) { vx *= 0.6F / len; vy *= 0.6F / len; vz *= 0.6F / len; }
                else { vx = r.nextFloat() - 0.5F; vy = r.nextFloat() - 0.5F; vz = r.nextFloat() - 0.5F; }
            }
            vx += ax; vy += ay; vz += az;
            float speed = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
            if (speed > ORBIT_MAX_SPEED) {
                float s = ORBIT_MAX_SPEED / speed;
                vx *= s; vy *= s; vz *= s;
            }
            v[p * 3] = vx; v[p * 3 + 1] = vy; v[p * 3 + 2] = vz;
        }
        for (int p = 0; p < n; p++) {
            int i = at[p];
            for (int axis = 0; axis < 3; axis++) {
                float speed = v[p * 3 + axis];
                // Fractional speeds move one cell with matching probability.
                int move = (int) Math.floor(Math.abs(speed) + r.nextFloat());
                for (int m = 0; m < move; m++) {
                    int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
                    int dir = speed > 0 ? 1 : -1;
                    int tx = x + (axis == 0 ? dir : 0);
                    int ty = y + (axis == 1 ? dir : 0);
                    int tz = z + (axis == 2 ? dir : 0);
                    int tid = local(tx, ty, tz) ? localId(tx, ty, tz) : -1;
                    if (tid != 0 && tid != Voxels.GRAVITON) {
                        v[p * 3 + axis] = -speed;
                        break;
                    }
                    int j = idxI(tx, ty, tz);
                    if (tid == Voxels.GRAVITON) {
                        // The two trade places, so update the other particle's position too.
                        for (int q = 0; q < n; q++) if (at[q] == j) { at[q] = i; break; }
                    }
                    swapLocal(x, y, z, tx, ty, tz);
                    i = j;
                    at[p] = j;
                }
            }
        }
        for (int p = 0; p < n; p++) {
            int i = at[p];
            self.vx()[i] = nz(v[p * 3]); self.vy()[i] = nz(v[p * 3 + 1]); self.vz()[i] = nz(v[p * 3 + 2]);
        }
        busy = true;
        changed = true;
    }

    /**
     * Clusters connected GRAV sources and stores each cluster's centroid. A painted orb is
     * dozens of GRAV voxels; pulling from every grain scattered the pull directions and
     * trapped matter at many rim cells. The walk continues across block borders, so an orb
     * straddling a field boundary pulls from its true centre instead of each half's centre.
     */
    private void buildGravLists() {
        gravClusterCount = 0;
        if (self.gravCount() <= 0) return;
        Arrays.fill(gravCluster, -1);
        int[] queue = gravSources;
        for (int i = 0; i < self.c().length; i++) {
            int id = self.c()[i];
            if (id == 0 || gravCluster[i] >= 0 || !isGravSource(id)) continue;
            int cl = gravClusterCount++;
            int head = 0, tail = 0;
            queue[tail++] = packCell(i % sn, (i / sn) % sn, i / (sn * sn));
            gravCluster[i] = cl;
            int sumX = 0, sumY = 0, sumZ = 0, count = 0;
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
            int seen = 0;
            while (head < tail) {
                int key = queue[head++];
                int x = (key & 255) - sn;
                int y = ((key >> 8) & 255) - sn;
                int z = ((key >> 16) & 255) - sn;
                sumX += x; sumY += y; sumZ += z; count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (z < minZ) minZ = z;
                if (z > maxZ) maxZ = z;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if (local(nx, ny, nz)) {
                        int ni = idxI(nx, ny, nz);
                        if (gravCluster[ni] >= 0 || !isGravSource(self.c()[ni])) continue;
                        gravCluster[ni] = cl;
                        if (tail < queue.length) queue[tail++] = packCell(nx, ny, nz);
                    } else {
                        int nid = get(nx, ny, nz);
                        if (nid <= 0 || !isGravSource(nid)) continue;
                        int pk = packCell(nx, ny, nz);
                        boolean dup = false;
                        for (int q = 0; q < seen; q++) if (gravSeen[q] == pk) { dup = true; break; }
                        if (dup || seen >= gravSeen.length || tail >= queue.length) continue;
                        gravSeen[seen++] = pk;
                        queue[tail++] = pk;
                    }
                }
            }
            if (cl * 3 + 2 >= gravClusterCentroid.length) {
                gravClusterCentroid = Arrays.copyOf(gravClusterCentroid,
                        Math.max(48, gravClusterCentroid.length * 2));
            }
            int cx = Math.round((float) sumX / count);
            int cy = Math.round((float) sumY / count);
            int cz = Math.round((float) sumZ / count);
            gravClusterCentroid[cl * 3] = cx;
            gravClusterCentroid[cl * 3 + 1] = cy;
            gravClusterCentroid[cl * 3 + 2] = cz;
            if (cl >= gravClusterRadius.length) {
                gravClusterRadius = Arrays.copyOf(gravClusterRadius, gravClusterCentroid.length / 3);
                gravClusterDoneStamp = Arrays.copyOf(gravClusterDoneStamp, gravClusterRadius.length);
            }
            gravClusterRadius[cl] = Math.max(0, Math.max(Math.max(cx - minX, maxX - cx),
                    Math.max(Math.max(cy - minY, maxY - cy), Math.max(cz - minZ, maxZ - cz))));
        }
    }

    /** Pack a cell coordinate (may lie one field outside) for the GRAV cluster walk. */
    private int packCell(int x, int y, int z) {
        return (x + sn) | ((y + sn) << 8) | ((z + sn) << 16);
    }

    /**
     * Pull geometry for one cluster. The orb's outer voxels stay visual only: the pull always
     * comes from the centroid. A single voxel keeps the shipped defaults; each extra voxel of
     * radius adds one default's worth of pull speed, and the reach grows to cover the orb.
     */
    private void prepareWell(int cl) {
        int rad = cl >= 0 && cl < gravClusterRadius.length ? gravClusterRadius[cl] : 0;
        gravPullRadius = rad;
        gravPullSpeed = Math.min(8.0F, 0.5F * (1.0F + rad));
    }

    /** Advance the pull-round generation; a wrap clears the stamps once. */
    private void nextGravGen() {
        if (++gravClusterDoneGen <= 0) {
            Arrays.fill(gravClusterDoneStamp, 0);
            gravClusterDoneGen = 1;
        }
    }

    private boolean local(int x, int y, int z) {
        return x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn;
    }

    private int localId(int x, int y, int z) {
        return self.c()[idxI(x, y, z)];
    }

    private int localAnchor(int x, int y, int z) {
        return self.anchor()[idxI(x, y, z)];
    }

    /**
     * Voxels travelled by one successful grab this tick, derived from blocks/second so changing the
     * particle delay cannot silently change how fast GRAV feels. The fractional part is probabilistic.
     */
    private int gravSteps(int base) {
        GravTuning t = gravTuning();
        double rate = t.pullBlocksPerSecond * 16.0D * t.particleDelay / 20.0D;
        double scale = base >= 6 ? 1.5D : base >= 4 ? 1.0D : 0.5D;
        double steps = Math.max(0.0D, rate * scale);
        int whole = (int) Math.floor(steps);
        return whole + ((r != null && r.nextFloat() < (float) (steps - whole)) ? 1 : 0);
    }

    /**
     * GRAV's own temperature changes how hard it pulls: -20 ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C is cold/weak, +20 ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C is hot/strong.
     * The stored temperature is clamped to -100..100 first so a runaway heater cannot make it infinite.
     */
    private float gravityThermal(int gx, int gy, int gz) {
        float t = Math.max(-100.0F, Math.min(100.0F, temp(gx, gy, gz)));
        float thermal = 1.0F + gravTuning().thermalScale
                * Math.max(-1.0F, Math.min(1.0F, (t - 20.0F) / 20.0F));
        // Heat boosts the pull, but cold must never switch it off: at 0 C the old formula hit
        // exactly zero, so a well sitting in cold water stopped pulling anything.
        return Math.max(0.35F, thermal);
    }

    /** Cube pull: GRAV drags matter from every direction inside its small 6x6x6 neighbourhood. */
    private void gravityAttract(int gx, int gy, int gz) {
        GravTuning gt = gravTuning();
        int budget = gt.movesPerStep;
        if (budget > 0 && gravMovesThisStep >= budget) return;
        int maxMoves = budget > 0 ? Math.min(gt.maxMoves, budget - gravMovesThisStep) : gt.maxMoves;
        int moves = 0;
        // The cube may straddle block borders: a GRAV grain near a wall of its own 16^3 field must
        // still reach the neighbouring fields, otherwise spraying matter "next to" the well looks
        // like a no-op. look()/get() fall back to the 3x3 block neighbourhood for outside cells.
        // A scaled-up orb also widens the cube: its own shell must not eat the whole reach.
        int reach = Math.max(4, Math.min(8, (gravPullRadius + 4) / 2));
        int loX = gx + Math.min(gt.cubeLo, -reach);
        int hiX = gx + Math.max(gt.cubeHi, reach);
        int loY = gy + Math.min(gt.cubeLo, -reach);
        int hiY = gy + Math.max(gt.cubeHi, reach);
        int loZ = gz + Math.min(gt.cubeLo, -reach);
        int hiZ = gz + Math.max(gt.cubeHi, reach);
        int spanX = hiX - loX + 1;
        int spanY = hiY - loY + 1;
        int spanZ = hiZ - loZ + 1;
        int total = spanX * spanY * spanZ;
        // Round-robin over the cube: the start advances one cell per step, so every voxel is the
        // first candidate exactly once per cycle. Random starts could starve a light voxel forever.
        int start = total > 1 ? Math.floorMod(gravScanCursor++, total) : 0;
        for (int cell = 0; cell < total; cell++) {
            int ci = (start + cell) % total;
            int cx = loX + ci % spanX;
            int cy = loY + (ci / spanX) % spanY;
            int cz = loZ + ci / (spanX * spanY);
            if (cx == gx && cy == gy && cz == gz) continue;
            int dx = cx - gx, dy = cy - gy, dz = cz - gz;
            int d2 = dx * dx + dy * dy + dz * dz;
            // Spherical capture volume so saturated wells stay round instead of clipping into box edges.
            if (d2 == 0 || d2 > reach * reach) continue;
            int nid = local(cx, cy, cz) ? localId(cx, cy, cz) : get(cx, cy, cz);
            if (nid <= 0 || !gravTargetAt(cx, cy, cz, nid)) continue;
            // Everything inside the pull sphere is captured: hold it so ordinary falling cannot
            // drag it back out between pulls (this is what used to let half a stream shoot past).
            markGravHeldAnywhere(cx, cy, cz);
            // Pull every voxel in reach; no probability gate. Uniform speed: every material takes
            // the same number of steps, so a blob collapses as one shape instead of light/near
            // voxels racing ahead of heavy/far ones.
            // Symmetric pull speed so top and bottom halves collect evenly around the well
            // instead of piling voxels onto the underside.
            float localPullSpeed = gravPullSpeed;
            int done = pullToward(gx, gy, gz, cx, cy, cz, nid, d2 <= 9, localPullSpeed);
            if (done > 0) {
                moves += done;
                gravMovesThisStep += done;
            }
            if (moves >= maxMoves) break;
        }
        if (moves > 0) {
            changed = true;
            busy = true;
            // Sparkles are cosmetic. Send at most a couple per step, never one per moved voxel, or a
            // violent well floods the particle engine and pins the GPU.
            if (gravParticlesThisStep < 2
                    && self.level() instanceof ServerLevel sl && r.nextInt(10) == 0) {
                gravParticlesThisStep++;
                BlockPos bp = self.blockPos();
                sl.sendParticles(com.powdercraft.PlusParticleOptions.color(0x66AAFF, 0.55F, 0.02F),
                        bp.getX() + (gx + 0.5D) / sn,
                        bp.getY() + (gy + 0.5D) / sn,
                        bp.getZ() + (gz + 0.5D) / sn,
                        1, 0.06D, 0.06D, 0.06D, 0.02D);
            }
        }
    }

    /** Drags one particle toward the well; never into the well, never destroying it. Returns voxel moves. */
    private int pullToward(int wx, int wy, int wz, int sx, int sy, int sz, int id,
                           boolean hard, float speed) {
        // Worms/ants/birds pulled by gravity die almost instantly into blood.
        if (Voxels.isWormSegment(id) || id == Voxels.ANT || id == Voxels.ANT_BODY || id == Voxels.ANT_TAIL || id == Voxels.BIRD) {
            put(sx, sy, sz, Voxels.BLOOD, AMBIENT);
            return 0;
        }
        // Fast matter is grabbed too: falling liquids used to outrun the pull and drop straight
        // through a GRAV shell. High velocity is only damped, never used as a reason to skip.
        if (look(sx, sy, sz) == 3) {
            FieldOwner be = cells[lastSlot];
            int bi = idxI(Math.floorMod(sx, sn), Math.floorMod(sy, sn), Math.floorMod(sz, sn));
            float sp2 = be.vx()[bi] * be.vx()[bi] + be.vy()[bi] * be.vy()[bi] + be.vz()[bi] * be.vz()[bi];
            if (sp2 > 2.25F) {
                float damp = gravHeld(bi) ? 0.94F : 0.88F;
                be.vx()[bi] *= damp; be.vy()[bi] *= damp; be.vz()[bi] *= damp;
            }
        }
        int cx = sx, cy = sy, cz = sz;
        int steps = Math.max(1, Math.round(gravSteps(hard ? 20 : 14) * speed));
        int moved = 0;
        for (int s = 0; s < steps; s++) {
            int ddx = wx - cx, ddy = wy - cy, ddz = wz - cz;
            int adx = Math.abs(ddx), ady = Math.abs(ddy), adz = Math.abs(ddz);
            int dist2 = ddx * ddx + ddy * ddy + ddz * ddz;
            if (dist2 == 0) break;
            boolean stepped = false;
            int a0 = 0, a1 = 1, a2 = 2;
            // Always use isotropic 3D Euclidean weighting for real voxels so they settle into
            // a round orb/sphere around the well center instead of flattening into a disk with
            // vertical ridges or horizontal spikes.
            int tot = adx + ady + adz;
            if (tot > 0) {
                int pick = r.nextInt(tot);
                int first = pick < adx ? 0 : pick < adx + ady ? 1 : 2;
                a0 = first;
                a1 = (first + 1) % 3;
                a2 = (first + 2) % 3;
            }
            for (int pass = 0; pass < 3 && !stepped; pass++) {
                int axis = pass == 0 ? a0 : pass == 1 ? a1 : a2;
                int delta = axis == 0 ? ddx : axis == 1 ? ddy : ddz;
                if (delta == 0) continue;
                int stepDir = Integer.signum(delta);
                int mx = cx + (axis == 0 ? stepDir : 0);
                int my = cy + (axis == 1 ? stepDir : 0);
                int mz = cz + (axis == 2 ? stepDir : 0);
                boolean inField = local(mx, my, mz);
                int nextDx = wx - mx, nextDy = wy - my, nextDz = wz - mz;
                int nextDist2 = nextDx * nextDx + nextDy * nextDy + nextDz * nextDz;
                if (nextDist2 >= dist2) continue;
                int tid = inField ? localId(mx, my, mz) : get(mx, my, mz);
                if (tid == 0 || canGravSwap(id, tid)) {
                    boolean swapped = inField && local(cx, cy, cz)
                            ? swapLocal(cx, cy, cz, mx, my, mz)
                            : swap(cx, cy, cz, mx, my, mz);
                    if (swapped) {
                        markGravHeldAnywhere(mx, my, mz);
                        cx = mx; cy = my; cz = mz;
                        moved++;
                        stepped = true;
                    }
                }
            }
            // Spherical surface relaxation: when cardinal inward moves are blocked, pick the
            // open/swappable neighbor in the full 3x3x3 neighborhood with the strictly smallest
            // Euclidean distance to the well center. This collapses ridges, fins, and flat disk
            // edges into a smooth, dense orb.
            if (!stepped) {
                int bestDist2 = dist2;
                int bx = cx, by = cy, bz = cz;
                int startOff = r.nextInt(27);
                for (int k = 0; k < 27; k++) {
                    int n = (startOff + k) % 27;
                    int ox = (n % 3) - 1;
                    int oy = ((n / 3) % 3) - 1;
                    int oz = (n / 9) - 1;
                    if (ox == 0 && oy == 0 && oz == 0) continue;
                    int mx = cx + ox, my = cy + oy, mz = cz + oz;
                    int nextDx = wx - mx, nextDy = wy - my, nextDz = wz - mz;
                    int nextDist2 = nextDx * nextDx + nextDy * nextDy + nextDz * nextDz;
                    if (nextDist2 >= bestDist2) continue;
                    boolean inField = local(mx, my, mz);
                    int tid = inField ? localId(mx, my, mz) : get(mx, my, mz);
                    if (tid == 0 || canGravSwap(id, tid)) {
                        bestDist2 = nextDist2;
                        bx = mx; by = my; bz = mz;
                    }
                }
                if (bestDist2 < dist2) {
                    boolean inField = local(bx, by, bz);
                    boolean swapped = inField && local(cx, cy, cz)
                            ? swapLocal(cx, cy, cz, bx, by, bz)
                            : swap(cx, cy, cz, bx, by, bz);
                    if (swapped) {
                        markGravHeldAnywhere(bx, by, bz);
                        cx = bx; cy = by; cz = bz;
                        moved++;
                        stepped = true;
                    }
                }
            }
            // Optional tangential churn ONLY if it stays inside or on the current spherical shell
            // (never flinging voxels outward along diagonals/axes into spiky disk fins).
            if (stepped && (cx != wx || cy != wy || cz != wz)) {
                int rdx = cx - wx, rdy = cy - wy, rdz = cz - wz;
                int curDist2 = rdx * rdx + rdy * rdy + rdz * rdz;
                int ox = -Integer.signum(rdz);
                int oz = Integer.signum(rdx);
                if (ox != 0 || oz != 0) {
                    int tx = cx + ox, tz = cz + oz;
                    int tdx = tx - wx, tdz = tz - wz;
                    if (tdx * tdx + rdy * rdy + tdz * tdz <= curDist2) {
                        boolean tInField = local(tx, cy, tz);
                        int tId = tInField ? localId(tx, cy, tz) : get(tx, cy, tz);
                        if (tId == 0 || canGravSwap(id, tId)) {
                            boolean tSwapped = tInField && local(cx, cy, cz)
                                    ? swapLocal(cx, cy, cz, tx, cy, tz)
                                    : swap(cx, cy, cz, tx, cy, tz);
                            if (tSwapped) {
                                markGravHeldAnywhere(tx, cy, tz);
                                cx = tx; cz = tz;
                                moved++;
                            }
                        }
                    }
                }
            }
            if (!stepped) break;
        }
        // Record the whole pull, not just the last single-cell swap: the renderer interpolates
        // airborne voxels by their recorded displacement, so GRAV-hauled matter glides smoothly
        // instead of snapping cell by cell (TPT is smooth because it moves one pixel per frame).
        recordMotion(cx, cy, cz, cx - sx, cy - sy, cz - sz);
        return moved;
    }

    /** Cheaper gravity when Newtonian is disabled, constrained to the same small pull cube. */
    private void gravityAttractSimple(int gx, int gy, int gz) {
        GravTuning gt = gravTuning();
        int budget = gt.movesPerStep;
        if (budget > 0 && gravMovesThisStep >= budget) return;
        int maxMoves = budget > 0 ? Math.min(gt.maxMoves, budget - gravMovesThisStep) : gt.maxMoves;
        int moves = 0;
        int reach = Math.max(4, Math.min(8, (gravPullRadius + 4) / 2));
        int loX = gx + Math.min(gt.cubeLo, -reach);
        int hiX = gx + Math.max(gt.cubeHi, reach);
        int loY = gy + Math.min(gt.cubeLo, -reach);
        int hiY = gy + Math.max(gt.cubeHi, reach);
        int loZ = gz + Math.min(gt.cubeLo, -reach);
        int hiZ = gz + Math.max(gt.cubeHi, reach);
        int spanX = hiX - loX + 1;
        int spanY = hiY - loY + 1;
        int spanZ = hiZ - loZ + 1;
        int total = spanX * spanY * spanZ;
        int start = total > 1 ? Math.floorMod(gravScanCursor++, total) : 0;
        int candidates = 0;
        for (int cell = 0; cell < total; cell++) {
            int ci = (start + cell) % total;
            int cx = loX + ci % spanX;
            int cy = loY + (ci / spanX) % spanY;
            int cz = loZ + ci / (spanX * spanY);
            if (cx == gx && cy == gy && cz == gz) continue;
            int nid = local(cx, cy, cz) ? localId(cx, cy, cz) : get(cx, cy, cz);
            if (nid <= 0 || !gravTargetAt(cx, cy, cz, nid)) continue;
            markGravHeldAnywhere(cx, cy, cz); // captured: falling must not pull it back out
            candidates++;
            if (candidates > gt.samples && r.nextInt(candidates) >= gt.samples) continue;
            int dx = cx - gx, dy = cy - gy, dz = cz - gz;
            int d2 = dx * dx + dy * dy + dz * dz;
            if (d2 == 0) continue;
            int px = cx, py = cy, pz = cz;
            // Uniform pull, same as the Newtonian path: every material and every distance gets
            // the same common step count (no density/luck gate).
            int done = 0;
            int simpleSteps = Math.max(1, Math.round(gravSteps(1) * gravPullSpeed));
            for (int step = 0; step < simpleSteps; step++) {
                int ddx = gx - px, ddy = gy - py, ddz = gz - pz;
                int adx = Math.abs(ddx), ady = Math.abs(ddy), adz = Math.abs(ddz);
                int tx = px, ty = py, tz = pz;
                if (adx >= ady && adx >= adz && adx > 0) tx += Integer.signum(ddx);
                else if (ady >= adz && ady > 0) ty += Integer.signum(ddy);
                else if (adz > 0) tz += Integer.signum(ddz);
                else break;
                boolean inField = local(tx, ty, tz);
                int tid = inField ? localId(tx, ty, tz) : get(tx, ty, tz);
                if (!canGravSwap(nid, tid)) break;
                boolean swapped = inField && local(px, py, pz)
                        ? swapLocal(px, py, pz, tx, ty, tz)
                        : swap(px, py, pz, tx, ty, tz);
                if (!swapped) break;
                markGravHeldAnywhere(tx, ty, tz);
                px = tx; py = ty; pz = tz;
                done++;
            }
            if (done > 0) recordMotion(px, py, pz, px - cx, py - cy, pz - cz);
            if (done > 0) {
                moves += done;
                gravMovesThisStep += done;
            }
            if (moves >= maxMoves) return;
        }
        if (moves > 0) changed = true;
    }

    private void gravityPostPasses() {
        GravTuning gt = gravTuning();
        if (nonAir <= 0 || self.gravCount() == 0) return; // maintained count: skip per-pass source scans
        int passes = gt.pullPasses;
        int maxSources = 8;
        // Sources never move during pulls, so the cluster geometry is built once per step.
        buildGravLists();
        if (gravClusterCount == 0) return;
        for (int pass = 0; pass < passes; pass++) {
            if (gt.movesPerStep > 0 && gravMovesThisStep >= gt.movesPerStep) return;
            nextGravGen();
            reactionNeighboursReady = false;
            int n = Math.min(gravClusterCount, maxSources);
            for (int s = 0; s < n; s++) {
                // Rotate through the wells too: with more than eight clusters the old fixed
                // slice always served the same ones.
                int cl = Math.floorMod(gravSourceCursor + s, gravClusterCount);
                int x = gravClusterCentroid[cl * 3];
                int y = gravClusterCentroid[cl * 3 + 1];
                int z = gravClusterCentroid[cl * 3 + 2];
                prepareWell(cl);
                if (gt.newtonian) gravityAttract(x, y, z);
                else gravityAttractSimple(x, y, z);
                if (gt.movesPerStep > 0 ? gravMovesThisStep >= gt.movesPerStep : gravMovesThisStep >= 256) return;
            }
            gravSourceCursor += n;
        }
    }

    /**
     * Periodic, bounded tangential swaps make loose matter churn around the GRAV surface
     * without adding a second full volume sweep or moving static machinery.
     */
    private void gravSurfaceMixStep() {
        if (self.gravCount() <= 0 || (stepCounter % GRAV_MIX_INTERVAL) != 0) return;
        short[] cells = self.c();
        int size = cells.length;
        if (size == 0) return;

        int scan = Math.min(GRAV_MIX_SCAN_LIMIT, size);
        int swaps = 0;
        for (int visited = 0; visited < scan && swaps < GRAV_MIX_SWAP_LIMIT; visited++) {
            int i = Math.floorMod(gravMixCursor++, size);
            int id = cells[i];
            if (id <= 0 || isGravSource(id) || Voxels.kind(id) == Voxels.K.STATIC) continue;

            int x = i % sn;
            int y = (i / sn) % sn;
            int z = i / (sn * sn);
            int source = nearestGravSourceWithin3(x, y, z);
            if (source < 0) continue;

            int gx = (source & 255) - sn;
            int gy = ((source >> 8) & 255) - sn;
            int gz = ((source >> 16) & 255) - sn;
            int rx = x - gx;
            int rz = z - gz;
            int tangentX = -rz;
            int tangentZ = rx;
            int absX = Math.abs(tangentX);
            int absZ = Math.abs(tangentZ);
            int tx = x;
            int tz = z;
            if (absX + absZ == 0) {
                if (r.nextBoolean()) tx += r.nextBoolean() ? 1 : -1;
                else tz += r.nextBoolean() ? 1 : -1;
            } else if (r.nextInt(absX + absZ) < absX) {
                tx += Integer.signum(tangentX);
            } else {
                tz += Integer.signum(tangentZ);
            }

            // Never let surface mixing push a voxel farther from the GRAV well center (which
            // widened the equatorial disk into a flat pancake).
            int nrx = tx - gx, nrz = tz - gz;
            if (nrx * nrx + nrz * nrz > rx * rx + rz * rz) continue;

            int target = local(tx, y, tz) ? localId(tx, y, tz) : get(tx, y, tz);
            if (target <= 0 || target == id || isGravSource(target)
                    || Voxels.kind(target) == Voxels.K.STATIC) continue;
            boolean swapped = local(tx, y, tz)
                    ? swapLocal(x, y, z, tx, y, tz)
                    : swap(x, y, z, tx, y, tz);
            if (!swapped) continue;

            markGravHeldAnywhere(x, y, z);
            markGravHeldAnywhere(tx, y, tz);
            swaps++;
            changed = true;
            busy = true;
        }
    }

    /** Returns the nearest actual GRAV-source cell within three voxels, packed in field coordinates. */
    private int nearestGravSourceWithin3(int x, int y, int z) {
        int bestDistanceSq = 10;
        int best = -1;
        for (int dy = -3; dy <= 3; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int distanceSq = dx * dx + dy * dy + dz * dz;
                    if (distanceSq > 9 || distanceSq >= bestDistanceSq) continue;
                    int sx = x + dx, sy = y + dy, sz = z + dz;
                    int id = local(sx, sy, sz) ? localId(sx, sy, sz) : get(sx, sy, sz);
                    if (!isGravSource(id)) continue;
                    bestDistanceSq = distanceSq;
                    best = packCell(sx, sy, sz);
                }
            }
        }
        return best;
    }
    private boolean gravHeld(int at) {
        return at >= 0 && at < gravHeldUntil.length && gravHeldUntil[at] > stepCounter;
    }

    /**
     * Remembers that a voxel was magnetically moved, so it ignores ordinary gravity on its next
     * movement pass. The stamp lasts through the following step as well: GRAV pulls at the end of a
     * step, and without that one-step grace the voxel fell straight back out of the well before the
     * player ever saw it move.
     */
    private void markGravHeldLocal(int x, int y, int z) {
        if (x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn) {
            int at = idxI(x, y, z);
            // Hold long enough to survive multiple sim passes per tick: scaled to passes/tick so
            // the real-time hold is the same at every TPS.
            int hold = Math.max(2, Math.round(24 * Voxels.passesPerTick()));
            if (gravHeldUntil[at] < stepCounter + hold) gravHeldUntil[at] = stepCounter + hold;
        }
    }

    /**
     * Stores the whole displacement of one simulation step on the voxel that ended up at
     * (x,y,z), not just the last single-cell swap. The renderer stretches a fast voxel along this
     * vector, which fills the empty strata a multi-voxel jump would otherwise leave behind.
     */
    /**
     * Semi-implicit fall velocity: the voxel's persistent {@code fallVel} accelerates toward the
     * element's terminal per-pass budget ({@code term}, from {@link Voxels#fallSteps}) instead of
     * jumping straight to it. Velocity is updated BEFORE the move (semi-implicit Euler), and the
     * fractional remainder below 1 cell keeps accumulating across passes, so slow matter creeps
     * deterministically instead of relying on the old random spendFraction rounding. Landing (a
     * blocked step) resets the velocity to zero via {@link #setFallVel}; a voxel that is still
     * airborne after a full move keeps its velocity and accelerates next pass.
     */
    /** Motion-smoothness-scaled heading retention: base prob at smoothness 100%, stickier above, looser below. */
    private float headingKeep(float base) {
        float s = Voxels.motionSmoothness();
        return Math.min(0.98F, Math.max(0.02F, base + (s - 1.0F) * 0.45F));
    }

    /** Spread cooldown steps from motion smoothness: round(3*s^2) - 0 at 0%, 3 at 100%, 12 at 200%. */
    /** Cooldown after a spread, shortened by the liquid spread speed slider (100% = full). */
    private int spreadCooldown() {
        float s = simTuning().liquidSpread;
        int base = spreadCooldownSteps();
        // Stored in a 4-bit nibble, and scaled to passes/tick so TPS does not shorten the rest.
        base = Math.min(15, Math.round(base * Voxels.passesPerTick()));
        return s > 0.0F ? Math.max(0, Math.min(15, Math.round(base / Math.max(0.25F, s)))) : base;
    }

    private int spreadCooldownSteps() {
        float s = Voxels.motionSmoothness();
        return Math.max(0, Math.min(14, Math.round(3.0F * s * s)));
    }

    /**
     * Verified-empty run straight down from (x,y,z): the occupancy bitmap of the field that owns
     * the starting cell proves every crossed cell empty, up to {@code max} cells and the field's
     * bottom edge. The fall loops use it to cross such a run with one swap instead of one swap per
     * cell, while every occupied cell and every field boundary is still resolved by the normal
     * collision path.
     */
    private int emptyRunBelow(int x, int y, int z, int max) {
        if (max <= 0) return 0;
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return 0;
            owner = cells[lastSlot];
        }
        int base = Math.floorDiv(y, sn) * sn; // bottom world y of the owning field
        int lx = Math.floorMod(x, sn), lz = Math.floorMod(z, sn);
        int run = 0, yy = y - 1;
        while (run < max && yy >= base) {
            int i = owner.idx(lx, Math.floorMod(yy, sn), lz);
            if ((owner.occupancy()[i >> 6] & (1L << (i & 63))) != 0L) break;
            run++;
            yy--;
        }
        return run;
    }

    /**
     * Moves the voxel at (x,y,z) {@code run} cells straight down through verified-empty space with
     * a single swap. Equivalent to the per-cell loop for empty targets - nothing is displaced and
     * no collision can occur inside the run - but one array shuffle instead of {@code run}. The
     * per-cell source-distance advance liquids used to accumulate is preserved so pool edges
     * render exactly as before.
     */
    private boolean jumpDown(int id, int x, int y, int z, int run) {
        // Single cells take the normal path: oobleck impact, bounce refusal and liquid drag
        // all live there, and a one-cell jump saves nothing.
        if (run <= 1) return false;
        int ty = y - run;
        if (local(x, y, z) && ty >= 0) swapLocal(x, y, z, x, ty, z);
        else swap(x, y, z, x, ty, z);
        // A refused swap (field-creation cap) leaves the voxel at the origin: never let the
        // caller advance its coordinates on an unverified move.
        if (get(x, ty, z) != id) return false;
        if (Voxels.kind(id) == Voxels.K.LIQUID) {
            if (local(x, ty, z)) {
                int j = idxI(x, ty, z);
                self.src()[j] = (byte) Math.min(255, (self.src()[j] & 0xFF) + (run - 1));
                self.bumpSrcVersion();
            } else {
                addSourceDistance(x, ty, z, run - 1);
            }
        }
        return true;
    }

    /** Adds travel distance to the liquid/energy at (x,y,z), in whichever field now owns it. */
    private void addSourceDistance(int x, int y, int z, int extra) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int i = owner.idx(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
        owner.src()[i] = (byte) Math.min(255, (owner.src()[i] & 0xFF) + extra);
        owner.bumpSrcVersion();
    }

    /* ------------------------------------------------------ movement groups */

    /** Pass-start decision: the field above overlaps us with loose matter (see aboveNeighbourOverlaps). */
    private boolean aboveOverlap;
    /** The upper neighbour captured at pass start (cells[lastSlot] is not stable across a pass). */
    private FieldOwner aboveNeighbour;
    /**
     * Nested hook-driven field steps allowed per top-level pass. Bounds one tick's work to
     * (1 + MAX_GROUP_STEPS) field passes: an oversized linked stack is split and the remainder
     * runs on a later tick through the existing fairness mechanism. Thread-local: tick threads
     * are independent.
     */
    public static final int MAX_GROUP_STEPS = 8;
    private static final ThreadLocal<Integer> GROUP_DEPTH = ThreadLocal.withInitial(() -> 0);
    /** Hook steps refused because the chain cap was reached (reset-free session counter). */
    public static int groupCapped;
    /** Hook-driven field steps executed (chain work). */
    public static int groupSteps;

    /** Runs one linked field inside the chain cap; returns without stepping when capped. */
    private void stepLinked(FieldOwner be) {
        int depth = GROUP_DEPTH.get();
        if (depth >= MAX_GROUP_STEPS) {
            groupCapped++;
            return;
        }
        VoxelSim bs = be.sim();
        if (bs.lastStepEpoch == passEpoch) return; // already stepped this pass
        GROUP_DEPTH.set(depth + 1);
        int savedFallScale = bs.fallScale;
        try {
            be.wakeFromNeighbour();
            // This linked step runs under the caller's catch-up multiplier, so the linked
            // field's own deferral debt is being repaid now: clear it instead of paying twice.
            be.clearDeferredTicks();
            bs.fallScale = fallScale;
            bs.setMoveEpoch(passEpoch);
            bs.setMoveStamp(moveStamp);
            groupSteps++;
            if (steppingFull) bs.step(r);
            else bs.stepMotion(r);
        } finally {
            bs.fallScale = savedFallScale;
            GROUP_DEPTH.set(depth);
        }
    }
    /** Sets one bit of a boundary face's loose-material mask. */
    private void markFace(int face, int key) {
        self.faceLoose()[face * 4 + (key >> 6)] |= 1L << (key & 63);
    }

    /**
     * Dependency-ordered stepping: when this field has loose matter on its bottom face that
     * aligns with loose matter on the top face of the field below (previous pass's masks),
     * step that neighbour first (same stamp/epoch, same pass kind) so the lower particles are
     * always considered before the upper ones regardless of ticker order. Without this, an
     * upper field processed first could move while the lower one has not, opening a gap that
     * persists as horizontal banding. Recursion terminates at the bottom of the connected
     * stack; the epoch guard in step/stepMotion prevents double-stepping when the ticker later
     * reaches the neighbour.
     */
    private void stepBelowNeighbourIfConnected() {
        boolean anyBottom = false;
        for (int w = 8; w < 12; w++) if (self.faceLoose()[w] != 0L) { anyBottom = true; break; }
        if (!anyBottom) return;
        if (look(0, -1, 0) != 3) return;
        FieldOwner be = cells[lastSlot];
        if (be.simN() != sn) return;
        // Overlap checked against the neighbour's CURRENT top row (its faceLoose mask may
        // be stale/empty when it was created by movement during the previous pass and has
        // not stepped yet - exactly the crossing case that needs ordering).
        boolean overlap = false;
        for (int z = 0; z < sn && !overlap; z++) {
            for (int x = 0; x < sn; x++) {
                int bottomId = self.c()[idxI(x, 0, z)];
                if (bottomId == 0) continue;
                Voxels.K bk = Voxels.kind(bottomId);
                if (bk != Voxels.K.POWDER && bk != Voxels.K.LIQUID) continue;
                int topId = be.c()[be.idx(x, sn - 1, z)];
                if (topId == 0) continue;
                Voxels.K tk = Voxels.kind(topId);
                if (tk == Voxels.K.POWDER || tk == Voxels.K.LIQUID) { overlap = true; break; }
            }
        }
        if (!overlap) return;
        stepLinked(be);
    }

    /**
     * Symmetric dependency ordering for the UPPER neighbour, run after this field's pass
     * completes: when loose matter on our top face aligns with loose matter on the bottom
     * face of the field above, step it now (same stamp/epoch), so a deferred or not-yet-
     * ticked upper section is not left behind when the lower section runs (which sheared a
     * gap at the boundary). The
     * epoch guard in step/stepMotion prevents double-stepping when the ticker later
     * reaches the neighbour; recursion terminates at the top of the connected stack.
     */
    private void stepAboveNeighbourIfConnected() {
        if (!aboveOverlap) return;
        aboveOverlap = false;
        FieldOwner be = aboveNeighbour;
        aboveNeighbour = null;
        if (be != null) stepLinked(be);
    }

    /**
     * Pass-start test for {@link #stepAboveNeighbourIfConnected}: loose matter on our top
     * row aligns with loose matter on the bottom row of the field above. Must run before
     * this pass moves anything (the top row vacates during the pass).
     */
    private boolean aboveNeighbourOverlaps() {
        boolean anyTop = false;
        for (int w = 12; w < 16; w++) if (self.faceLoose()[w] != 0L) { anyTop = true; break; }
        if (!anyTop) return false;
        if (look(0, sn, 0) != 3) return false; // one full block up (y=1 is still inside this field)
        FieldOwner be = cells[lastSlot];
        if (be.simN() != sn) return false;
        for (int z = 0; z < sn; z++) {
            for (int x = 0; x < sn; x++) {
                int topId = self.c()[idxI(x, sn - 1, z)];
                if (topId == 0) continue;
                Voxels.K tk = Voxels.kind(topId);
                if (tk != Voxels.K.POWDER && tk != Voxels.K.LIQUID) continue;
                int bottomId = be.c()[be.idx(x, 0, z)];
                if (bottomId == 0) continue;
                Voxels.K bk = Voxels.kind(bottomId);
                if (bk == Voxels.K.POWDER || bk == Voxels.K.LIQUID) {
                    aboveNeighbour = be;
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Marks boundary faces for coherent cross-field scheduling and resolves dependency ordering.
     * Only the six boundary planes are scanned (6*sn^2 cells) instead of the whole field: the
     * masks exist solely to decide which neighbouring field must step first.
     */
    private void buildMovementGroups() {
        java.util.Arrays.fill(self.faceLoose(), 0L);
        short[] c = self.c();
        int plane = sn * sn, last = sn - 1;
        // Face order -X,+X,-Y,+Y,-Z,+Z matches FieldOwner.FDX/FDY/FDZ.
        for (int z = 0; z < sn; z++) {
            for (int y = 0; y < sn; y++) {
                int key = y * sn + z;
                if (loose(c[y * sn + plane * z])) markFace(0, key);
                if (loose(c[last + y * sn + plane * z])) markFace(1, key);
            }
        }
        for (int z = 0; z < sn; z++) {
            for (int x = 0; x < sn; x++) {
                int key = x * sn + z;
                if (loose(c[x + plane * z])) markFace(2, key);
                if (loose(c[x + last * sn + plane * z])) markFace(3, key);
            }
        }
        for (int y = 0; y < sn; y++) {
            for (int x = 0; x < sn; x++) {
                int key = x * sn + y;
                if (loose(c[x + y * sn])) markFace(4, key);
                if (loose(c[x + y * sn + plane * last])) markFace(5, key);
            }
        }
        // Dependency ordering uses THIS pass's fresh masks (previous-pass masks miss voxels
        // that arrived at the boundary during the last pass - exactly the crossing pass).
        // The lower field is stepped first, so particles are considered bottom-up across
        // field boundaries regardless of block-entity tick order.
        stepBelowNeighbourIfConnected();
        // Decide the symmetric upper-neighbour dependency now, before this pass moves the
        // top row away; it is executed after the pass (see stepAboveNeighbourIfConnected).
        aboveOverlap = aboveNeighbourOverlaps();
    }

    /** Loose (movable) matter only: powders and liquids. */
    private static boolean loose(int id) {
        if (id == 0) return false;
        Voxels.K k = Voxels.kind(id);
        return k == Voxels.K.POWDER || k == Voxels.K.LIQUID;
    }

    private int acceleratedSteps(int at, int term, boolean liquid) {        float v = self.fallVel()[at];
        // Exponential ramp scaling: rate multiplier 2^(1-s) (1.0 at 100%, 0.5 at 200%, 2 at 0%),
        // so the top of the slider ramps roughly twice as slowly as shipped - clearly visible.
        float smooth = Voxels.motionSmoothness();
        if (smooth != accelRateMulKey) {
            accelRateMulKey = smooth;
            accelRateMul = (float) Math.pow(0.5D, smooth - 1.0F);
        }
        float rateMul = accelRateMul;
        // Speeding up is instant: a voxel that can fall reaches its element's terminal
        // per-pass budget in the same decision, so a short fall is never slow because it
        // spent its passes ramping. The exponential ramp is only for settling and landing.
        float rate = term > v ? 1.0F
                : Math.min(0.95F, (liquid ? 0.30F : 0.45F) * rateMul);
        v += (term - v) * rate;
        if (v < 0.0F || Float.isNaN(v)) v = 0.0F;
        if (term == 0 && v < 0.001F) v = 0.0F; // flush denormal tail on decaying velocity
        self.fallVel()[at] = v;
        // Sub-cell remainder: move floor(frac + v) cells this pass, keep the fraction synced to
        // the client so drawn position is continuous even when v < 1 (slow matter creeping).
        float total = self.fallFrac()[at] + v * Voxels.speedScale() * Voxels.verticalFall();
        int move = (int) total;
        float frac = total - move;
        self.fallFrac()[at] = frac >= 0.0F && frac < 1.0F ? frac : 0.0F;
        return move;
    }

    /** Zeroes the sub-cell fall remainder on whichever field owns the voxel now at (x,y,z). */
    private void setFallFrac(int x, int y, int z, float f) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        owner.fallFrac()[owner.sim().idxI(lx, ly, lz)] = f;
    }

    /**
     * True when the cell below is static ground (or the world edge). Only a ground landing resets
     * fall velocity: a voxel blocked by its own kind still belongs to a falling body, and zeroing
     * it while the layers beneath accelerate tears blobs/plumes into separated strata.
     */
    private boolean landedOnStatic(int x, int y, int z) {
        int below = get(x, y - 1, z);
        return below < 0 || Voxels.kind(below) == Voxels.K.STATIC;
    }

    /** Stored heading (dir+1 in low 3 bits) at (x,y,z) in its owning field, or -1 when none. */
    private int getHeading(int x, int y, int z) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return -1;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        int dirPlus = owner.heading()[owner.sim().idxI(lx, ly, lz)] & 7;
        return dirPlus <= 0 ? -1 : dirPlus - 1;
    }

    /** Stores heading dir (0..5 gas / 0..3 horizontal) on the voxel now at (x,y,z), keeping cooldown bits. */
    private void setHeading(int x, int y, int z, int dir) {
        if (dir < 0) return;
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        int i = owner.sim().idxI(lx, ly, lz);
        owner.heading()[i] = (byte) ((owner.heading()[i] & 0xF8) | (dir + 1));
    }

    /** Clears the stored heading while keeping the spread-cooldown bits. */
    private void clearHeading(int x, int y, int z) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int i = owner.sim().idxI(Math.floorMod(x, owner.sim().sn), Math.floorMod(y, owner.sim().sn),
                Math.floorMod(z, owner.sim().sn));
        owner.heading()[i] &= (byte) 0xF8;
    }

    /** Spread cooldown (high nibble of the heading byte) at (x,y,z); 0 when none/unowned. */
    private int getSpreadCooldown(int x, int y, int z) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return 0;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        return (owner.heading()[owner.sim().idxI(lx, ly, lz)] >> 3) & 0xF;
    }

    /** Sets the spread cooldown on the voxel now at (x,y,z), keeping its heading bits. */
    private void setSpreadCooldown(int x, int y, int z, int cd) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        int i = owner.sim().idxI(lx, ly, lz);
        owner.heading()[i] = (byte) ((owner.heading()[i] & 7) | ((cd & 0xF) << 3));
    }

    /** Fall velocity of the voxel now at (x,y,z) in its owning field (0 if unowned). */
    private float getFallVel(int x, int y, int z) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return 0.0F;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        return owner.fallVel()[owner.sim().idxI(lx, ly, lz)];
    }

    /** Zeroes fall velocity on whichever field owns the voxel now at (x,y,z) after a landing. */
    private void setFallVel(int x, int y, int z, float v) {
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        owner.fallVel()[owner.sim().idxI(lx, ly, lz)] = v;
    }

    /**
     * Shear-thickening hold for OOBLECK: a fast impact jams it solid for a few steps by raising its
     * cohesion anchor, which the normal anchor decay then releases. A stronger hit holds longer.
     */
    private void holdOobleck(int x, int y, int z, float impact) {
        short hold = (short) Math.max(8, Math.min(28, 8 + Math.round(impact * 4.0F)));
        if (local(x, y, z)) {
            int i = idxI(x, y, z);
            if (self.anchor()[i] < hold) self.anchor()[i] = hold;
            busy = true;
            return;
        }
        if (look(x, y, z) == 3) {
            FieldOwner be = cells[lastSlot];
            int i = be.sim().idxI(Math.floorMod(x, be.sim().sn), Math.floorMod(y, be.sim().sn), Math.floorMod(z, be.sim().sn));
            if (be.anchor()[i] < hold) be.anchor()[i] = hold;
            be.sim().busy = true;
        }
    }

    private void recordMotion(int x, int y, int z, int dx, int dy, int dz) {
        if (dx == 0 && dy == 0 && dz == 0) return;
        FieldOwner owner = self;
        if (!local(x, y, z)) {
            if (look(x, y, z) != 3) return;
            owner = cells[lastSlot];
        }
        int lx = Math.floorMod(x, owner.sim().sn);
        int ly = Math.floorMod(y, owner.sim().sn);
        int lz = Math.floorMod(z, owner.sim().sn);
        int i = owner.sim().idxI(lx, ly, lz);
        // Displacement evidence for the client streak renderer: legit per-pass travel
        // routinely exceeds 16 cells at fast fall settings (packet encoding allows ±127),
        // so clamp wide enough not to truncate real falls into jerky half-jumps.
        owner.vx()[i] = Math.max(-64, Math.min(64, dx));
        owner.vy()[i] = Math.max(-64, Math.min(64, dy));
        owner.vz()[i] = Math.max(-64, Math.min(64, dz));
        owner.dispFlag()[i] = 1;
    }

    /** Holds the voxel in whichever field owns it; a pull can push matter across a block border. */
    private void markGravHeldAnywhere(int x, int y, int z) {
        if (local(x, y, z)) {
            markGravHeldLocal(x, y, z);
            return;
        }
        if (look(x, y, z) == 3) {
            FieldOwner be = cells[lastSlot];
            if (be != self) be.sim().holdGrav(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
        }
    }

    /** Step-stamped hold for another field's voxel that GRAV just moved. */
    void holdGrav(int x, int y, int z) {
        if (x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn) {
            int at = idxI(x, y, z);
            if (gravHeldUntil[at] < stepCounter + 24) gravHeldUntil[at] = stepCounter + 24;
        }
    }

    /**
     * Longer magnet hold used while a GRAV well is actively hauling this field from
     * {@link DustBlockEntity#pullLocal()}. Gravity, air push and liquid fall are all suppressed for
     * the stamped cells, so matter streams in and condenses into a floating blob instead of raining
     * back onto the ground between pulls. The stamp expires on its own a couple of steps after the
     * well stops pulling, so nothing stays levitated once GRAV is gone.
     */
    void holdMagnet(int x, int y, int z) {
        if (x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn) {
            int at = idxI(x, y, z);
            if (gravHeldUntil[at] < stepCounter + 48) gravHeldUntil[at] = stepCounter + 48;
        }
    }

    /** Reactions for the reference elements (clay, nitrate, TNT, oxygen, plasma, and the rest). */
    /**
     * Exploratory chemistry: pairs meant to be found by mixing rather than read from a list.
     * Radioactive matter is the most generous partner; a few ordinary odd pairs reward curiosity.
     */
    private boolean experimentReactions(int id, int x, int y, int z) {
        if (Voxels.radioactive(id)) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(14) == 0) {           // water flashes into radioactive steam
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RAD_STEAM, 160.0F);
                setTemp(x, y, z, temp(x, y, z) + 30.0F);
                addPressure(x, y, z, 0.5F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(10) == 0) {           // acid carries it off as steam
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.RAD_STEAM, 200.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.ICE);
            if (d >= 0 && r.nextInt(8) == 0) {            // it melts ice hard
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, 30.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.PLANT);
            if (d >= 0 && r.nextInt(25) == 0) {           // life mutates instead of dying
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.MYCELIUM, AMBIENT);
                return true;
            }
            if (id == Voxels.THORIUM && near(x, y, z, Voxels.COAL_DUST) && r.nextInt(120) == 0) {
                morph(x, y, z, Voxels.URANIUM);           // breeder reactor
                return true;
            }
            if (id == Voxels.ISOTOPE && near(x, y, z, Voxels.NEUTRON) && r.nextInt(10) == 0) {
                morph(x, y, z, Voxels.URANIUM);           // neutron capture
                return true;
            }
            if (id == Voxels.FALLOUT) {
                d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (d >= 0 && r.nextInt(30) == 0) {       // fallout sours water
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.DIRTY_WATER, 30.0F);
                    return true;
                }
            }
            if (id == Voxels.RAD_STEAM) {
                d = randomNeighbour(x, y, z, Voxels.RIME);
                if (d >= 0 && r.nextInt(25) == 0) {       // hot steam melts rime
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, 20.0F);
                    put(x, y, z, 0, AMBIENT);
                    return true;
                }
            }
        }
        // Mercury swallows a precious metal into amalgam.
        if (id == Voxels.MERCURY) {
            int d = randomNeighbour(x, y, z, Voxels.GOLD);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.SILVER);
            if (d >= 0 && r.nextInt(12) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.AMALGAM, AMBIENT);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // A sponge drinks radioactive steam and leaves plain water.
        if (id == Voxels.SPONGE) {
            int d = randomNeighbour(x, y, z, Voxels.RAD_STEAM);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, 40.0F);
                return true;
            }
        }
        // Worms crawl into the wrong material and become soil.
        if (id == Voxels.WORM && near(x, y, z, Voxels.URANIUM) && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.DIRT);
            return true;
        }
        // Acid digests a fish into carbon dioxide.
        if (id == Voxels.FISH) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(10) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 30.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Radiation excites noble gas into plasma.
        if (id == Voxels.NEON && near(x, y, z, Voxels.URANIUM) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.PLASMA);
            return true;
        }
        // Incomplete combustion: a burning fuel sealed away from air (no empty neighbour and
        // no oxygen voxels touching) smoulders into smoke instead of clean flame.
        if ((id == Voxels.WOOD || id == Voxels.SAWDUST || id == Voxels.TRUNK || id == Voxels.OIL
                || id == Voxels.DIESEL || id == Voxels.COAL_DUST || id == Voxels.CARBON)
                && burning(id, x, y, z) && r.nextInt(3) == 0
                && !near(x, y, z, Voxels.OXYGEN) && !near(x, y, z, Voxels.LIQUID_OXYGEN)) {
            boolean openAir = false;
            for (int d = 0; d < 6; d++) if (nget(x, y, z, d) == 0) { openAir = true; break; }
            if (!openAir) {
                put(x, y, z, Voxels.SMOKE, 300.0F);
                return true;
            }
        }
        return false;
    }

    private boolean advanced(int id, int x, int y, int z) {
        float t = self.t()[idxI(x, y, z)];
        // WATR + CLST -> PSTE
        if (id == Voxels.CLAY) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.PASTE);
                return true;
            }
        }
        // NITR + CLST -> TNT (the clay is kept; the reference consumes it)
        if (id == Voxels.NITRATE && near(x, y, z, Voxels.CLAY) && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.TNT);
            return true;
        }
        // TNT detonates at its own temperature threshold (or when touched by fire)
        if (id == Voxels.TNT && (burning(id, x, y, z) || self.t()[idxI(x, y, z)] >= Voxels.explodeTemp(Voxels.TNT))) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }
        // ANAR burns when touched by CFLM (catalyst)
        if (id == Voxels.ANAR && near(x, y, z, Voxels.CATALYST) && r.nextInt(3) == 0) {
            put(x, y, z, Voxels.FLAME, 700.0F);
            return true;
        }
        // TUNG at 2400 degrees touching OXYG: 1% per tick it becomes lava
        if ((id == Voxels.TUNGSTEN || id == Voxels.MOLTEN_TUNGSTEN) && t >= 2400
                && near(x, y, z, Voxels.OXYGEN) && r.nextInt(100) == 0) {
            morph(x, y, z, Voxels.LAVA_ELEMENT);
            return true;
        }
        // PHOT fired through INVS becomes NEUT
        if (id == Voxels.PHOTON && near(x, y, z, Voxels.INVISIBLE) && r.nextInt(3) == 0) {
            morph(x, y, z, Voxels.NEUTRON);
            return true;
        }
        // electricity through noble gas makes plasma, which fades on its own
        if (id == Voxels.NOBLE_GAS && near(x, y, z, Voxels.ELECTRON) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.PLASMA);
            return true;
        }
        if (id == Voxels.EXOTIC) {
            // Neutrons first drive exotic matter into a grey, unstable state. The grey voxel then
            // copies whatever matter it touches (handled by modernReactions).
            if (near(x, y, z, Voxels.NEUTRON)
                    && r.nextFloat() < PowderConfig.EXOTIC_NEUTRON_CHANCE.get().floatValue()) {
                morph(x, y, z, Voxels.EXOTIC_GRAY);
                return true;
            }
            // protons cool exotic matter into catalyst
            if (near(x, y, z, Voxels.PROTON) && r.nextInt(6) == 0) {
                morph(x, y, z, Voxels.CATALYST);
                return true;
            }
        }
        // electricity on rime makes fog (reference: RIME + SPRK -> FOG)
        if (id == Voxels.RIME && near(x, y, z, Voxels.ELECTRON) && r.nextInt(5) == 0) {
            morph(x, y, z, Voxels.FOG);
            return true;
        }
        // exotic matter cooled by protons drops to -230 degrees and becomes catalyst
        if (id == Voxels.EXOTIC && near(x, y, z, Voxels.PROTON) && r.nextInt(6) == 0) {
            put(x, y, z, Voxels.CATALYST, -230.0F);
            return true;
        }
        // plasma recombines into noble gas once it cools, and neighbouring plasma coalesces so a
        // reaction cannot snowball into an unbounded swarm of hot pixels
        if (id == Voxels.PLASMA) {
            int d = randomNeighbour(x, y, z, Voxels.PLASMA);
            if (d >= 0 && r.nextInt(4) == 0) {
                morph(x, y, z, Voxels.NOBLE_GAS);
                return true;
            }
            if (r.nextInt(30) == 0) {
                morph(x, y, z, Voxels.NOBLE_GAS);
                return true;
            }
        }
        // blue and red photons are still photons: they split deuterium into neutrons
        if ((id == Voxels.BLUE_PHOTON || id == Voxels.RED_PHOTON) && near(x, y, z, Voxels.DEUTERIUM)) {
            int dd = randomNeighbour(x, y, z, Voxels.DEUTERIUM);
            if (dd >= 0 && r.nextInt(4) == 0) {
                put(x + DX[dd], y + DY[dd], z + DZ[dd], Voxels.NEUTRON, AMBIENT);
                return true;
            }
        }
        // hydrogen: set alight next to oxygen it makes water; very hot it fuses into noble gas
        if (id == Voxels.HYDROGEN) {
            if (burning(id, x, y, z) && near(x, y, z, Voxels.OXYGEN)) {
                int dO = randomNeighbour(x, y, z, Voxels.OXYGEN);
                // Stoichiometry: 2 H2 + O2 -> 2 H2O, so two hydrogen voxels per oxygen voxel.
                // Consuming them 1:1 made hydrogen and oxygen deplete at the same rate; with
                // the balanced ratio hydrogen runs out first, exactly as the equation says.
                int dH = -1;
                int start = r.nextInt(6);
                for (int k = 0; k < 6; k++) {
                    int d = (start + k) % 6;
                    if (d == dO) continue;
                    if (nget(x, y, z, d) == Voxels.HYDROGEN) { dH = d; break; }
                }
                if (dO >= 0 && dH >= 0) {
                    put(x + DX[dO], y + DY[dO], z + DZ[dO], 0, AMBIENT);
                    put(x + DX[dH], y + DY[dH], z + DZ[dH], 0, AMBIENT);
                    morph(x, y, z, Voxels.WATER_ELEMENT);
                    // Bond enthalpy from the valence table (Pauling estimate) as heat.
                    setTemp(x, y, z, Math.min(1500.0F,
                            400.0F + Voxels.bondEnergyKJ(Voxels.HYDROGEN, Voxels.OXYGEN)));
                    return true;
                }
                // Not enough hydrogen at this site for the balanced ratio: no reaction yet.
                return false;
            }
            // High-pressure fusion now lives only in reactionLaws(). It reads the particle's own
            // pressure there, so the old coarse-air copy must not run first and steal the reaction.
        }
        // distilled water slowly reverts to ordinary water when it touches water
        if (id == Voxels.DISTILLED_WATER && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        // CO2 dissolves into water as carbonated / bubble water (CO2 + H2O ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ H2CO3).
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.CO2)
                && r.nextFloat() < PowderConfig.CARBONATION_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.CO2);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.BUBBLE_WATER);
            return true;
        }
        // boyle: oxygen becomes water, and water becomes fog
        if (id == Voxels.OXYGEN && near(x, y, z, Voxels.BOYLE) && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.BOYLE) && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.FOG);
            return true;
        }
        // molten quartz and molten clay mix into molten ceramic (reference: CRMC)
        if (id == Voxels.MOLTEN_QUARTZ && near(x, y, z, Voxels.MOLTEN_CLAY)) {
            int d = randomNeighbour(x, y, z, Voxels.MOLTEN_CLAY);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.MOLTEN_CERAMIC, 1250.0F);
                morph(x, y, z, Voxels.MOLTEN_CERAMIC);
                return true;
            }
        }
        // GLOW + WATR -> DEUT
        if (id == Voxels.GLOW) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.DEUTERIUM);
                return true;
            }
        }
        // A powder grain hitting wood fast enough chips the wood into sawdust. Slow dust piling on a
        // bench does nothing, which keeps a stored pile from turning the whole bench into sawdust.
        int below = get(x, y - 1, z);
        if (Voxels.kind(id) == Voxels.K.POWDER && !Voxels.isWormSegment(id) && !Voxels.isAntSegment(id)
                && Voxels.isCuttableWood(below)
                && speedAt(x, y, z) >= PowderConfig.WOOD_SAWDUST_SPEED.get().floatValue()
                && r.nextFloat() < PowderConfig.WOOD_SAWDUST_CHANCE.get().floatValue()) {
            put(x, y - 1, z, Voxels.isTreeLeaf(below) ? Voxels.PLANT : Voxels.SAWDUST, AMBIENT);
        }
        // ACID + NEUT -> ISOZ
        if (id == Voxels.NEUTRON && near(x, y, z, Voxels.ACID) && r.nextInt(3) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.ISOTOPE, AMBIENT);
                return true;
            }
        }
        // CO2/SMKE + PLNT -> OXYG (smoke stands in for CO2)
        if ((id == Voxels.SMOKE || id == Voxels.CO2 || id == Voxels.FOG)
                && (near(x, y, z, Voxels.PLANT) || near(x, y, z, Voxels.VINE)) && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.OXYGEN);
            return true;
        }
        // OXYG at 250 pressure and 9725 degrees becomes molten BMTL (the reference's gravity condition is skipped)
        if (id == Voxels.OXYGEN && t >= 9725.0F && self.air()[0][(x >> 2) + airN() * ((y >> 2) + airN() * (z >> 2))] >= 250.0F) {
            morph(x, y, z, Voxels.BMTL);
            return true;
        }
        // fired clay: clay or paste bakes into ceramic next to lava or while hot
        if ((id == Voxels.CLAY || id == Voxels.PASTE) && r.nextInt(30) == 0
                && (near(x, y, z, Voxels.LAVA_ELEMENT) || t >= 700.0F)) {
            morph(x, y, z, Voxels.CERAMIC);
            maybeRecipeDrop(x, y, z, Voxels.CERAMIC, 0.5F);
            return true;
        }
        // snow packs down into ice next to existing ice
        if (id == Voxels.SNOW && near(x, y, z, Voxels.ICE) && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.ICE);
            return true;
        }
        // oil vapour: oil touching oxygen and fire flashes off
        if (id == Voxels.OIL && near(x, y, z, Voxels.OXYGEN)
                && (burning(id, x, y, z) || near(x, y, z, Voxels.FLAME)) && r.nextInt(20) == 0) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }
        // hot iron with coal dust carburises into steel-hard iron (a slow, useful reaction)
        if (id == Voxels.COAL_DUST && near(x, y, z, Voxels.IRON) && t >= 900.0F && r.nextInt(60) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.IRON);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.TUNGSTEN, 1500.0F);
                compatDrop("steel", 0.6F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // oxygen feeds flame
        if (id == Voxels.FLAME && near(x, y, z, Voxels.OXYGEN) && r.nextInt(4) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 800.0F);
        }
        return false;
    }

    /**
     * Extra cross-reactions layered on top of the core tables: classic falling-sand chemistry that the
     * stock elements were missing. Runs before the built-in cases, so it can add rust, fusion glue,
     * nitrochemistry, poison, fog and phase hooks without disturbing the hands that already work.
     */
    private boolean extraReactions(int id, int x, int y, int z) {
        if (!extraCandidate(id)) return false;   // perf: skip neighbour scans for ids that cannot match
        float t = temp(x, y, z);
        boolean burn = hot(x, y, z) || (Voxels.ignite(id) > 0 && t >= Voxels.ignite(id));

        /* ---- rust & metal corrosion ---- */
        // bare iron slowly rusts next to water or acid
        if (id == Voxels.IRON && (near(x, y, z, Voxels.WATER_ELEMENT) || near(x, y, z, Voxels.ACID))
                && r.nextInt(160) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        // classic thermite synthesis: rust + coal dust + heat -> thermite, consuming the coal
        if (id == Voxels.RUST_POWDER && near(x, y, z, Voxels.COAL_DUST) && (burn || t >= 250.0F)
                && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.COAL_DUST);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.THERMITE);
            return true;
        }
        // quenching molten tungsten sets it solid and flashes water to steam
        if (id == Voxels.MOLTEN_TUNGSTEN) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(5) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 200.0F);
                morph(x, y, z, Voxels.TUNGSTEN);
                return true;
            }
        }

        /* ---- salt, sand & silicates ---- */
        // salt + sand + heat fuses table-salt fluxed glass, consuming the salt
        if (id == Voxels.SAND_ELEMENT && near(x, y, z, Voxels.SALT)
                && (near(x, y, z, Voxels.LAVA_ELEMENT) || t >= 900.0F || burn) && r.nextInt(12) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.SALT);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.GLASS);
            return true;
        }
        // soda water: salt + water + carbon dioxide bubbles, salt consumed
        if (id == Voxels.SALT && near(x, y, z, Voxels.WATER_ELEMENT) && near(x, y, z, Voxels.CO2)
                && r.nextInt(16) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.BUBBLE_WATER, 20.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // wet sand packs into muddy clay
        if (id == Voxels.SAND_ELEMENT && near(x, y, z, Voxels.WATER_ELEMENT) && !near(x, y, z, Voxels.LAVA_ELEMENT)
                && r.nextInt(300) == 0) {
            morph(x, y, z, Voxels.CLAY);
            return true;
        }
        // salt melts snow as surely as it melts ice
        if (id == Voxels.SNOW && near(x, y, z, Voxels.SALT) && r.nextInt(4) == 0) {
            put(x, y, z, Voxels.WATER_ELEMENT, 10.0F);
            return true;
        }

        /* ---- nitrochemistry ---- */
        if (id == Voxels.NITRATE) {
            // saltpeter + fuel + fire is a blast
            if (hot(x, y, z) && (near(x, y, z, Voxels.COAL_DUST) || near(x, y, z, Voxels.SAWDUST)
                    || near(x, y, z, Voxels.OIL) || near(x, y, z, Voxels.GUNPOWDER)) && r.nextInt(6) == 0) {
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
            // real gunpowder: saltpeter + charcoal
            if (near(x, y, z, Voxels.COAL_DUST) && r.nextInt(10) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.COAL_DUST);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.GUNPOWDER);
                return true;
            }
        }

        /* ---- combustion ---- */
        // flammable powders burn cleaner next to free oxygen: the oxygen is consumed.
        // (No CO2 spawned in empty cells here: creating new dust blocks can snowball memory use.)
        if ((id == Voxels.COAL_DUST || id == Voxels.SAWDUST || Voxels.isTreeWood(id)) && burn
                && near(x, y, z, Voxels.OXYGEN) && r.nextInt(4) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            // fall through: the ordinary burn-off still runs
        }
        // diesel and sawdust are proper fuels: fire takes them
        if ((id == Voxels.DIESEL || id == Voxels.SAWDUST) && burn && r.nextInt(3) == 0) {
            put(x, y, z, Voxels.FLAME, 700.0F);
            return true;
        }

        /* ---- poison ---- */
        // poison gas kills living voxels
        if (id == Voxels.POISON_GAS && r.nextInt(8) == 0) {
            int s = r.nextInt(6);
            for (int i = 0; i < 6; i++) {
                int d = (s + i) % 6;
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                int victim = get(nx, ny, nz);
                if (victim == Voxels.PLANT || victim == Voxels.LEAF || victim == Voxels.VINE
                        || victim == Voxels.MYCELIUM || victim == Voxels.MUSHROOM || victim == Voxels.SEED
                        || victim == Voxels.ACORN || victim == Voxels.TRUNK || victim == Voxels.WORM) {
                    put(nx, ny, nz, r.nextInt(4) == 0 ? Voxels.DIRT : 0, AMBIENT);
                    return true;
                }
            }
        }

        /* ---- fog / water cycle ---- */
        // electricity and heat clear fog; cold condenses it back to water
        if (id == Voxels.FOG) {
            if (hot(x, y, z) && r.nextInt(4) == 0) {
                put(x, y, z, 0, AMBIENT);
                return true;
            }
            // Condensation is deliberately slow: fog is a cloud, not a water generator. It used to
            // rain a tenth of itself every step next to ice. One drop at a time now.
            if ((near(x, y, z, Voxels.ICE) || near(x, y, z, Voxels.RIME) || t <= 0.0F) && r.nextInt(40) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 10.0F);
                return true;
            }
            // Water cycle: clouds condense into droplets that rain down.
            if (t <= 40.0F && r.nextInt(90) == 0) {
                put(x, y, z, Voxels.DISTILLED_WATER, Math.max(5.0F, t));
                return true;
            }
            // Dense cloud self-condensation.
            if (count(x, y, z, Voxels.FOG) >= 2 && r.nextInt(70) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, Math.max(8.0F, t));
                return true;
            }
            // Lightning in dense wet clouds: fog + spark/electric makes a lightning bolt.
            if ((near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.ELECTRON))
                    && r.nextInt(18) == 0) {
                put(x, y, z, Voxels.LIGH, 1800.0F);
                addPressure(x, y, z, 6.0F);
                return true;
            }
        }
        if (id == Voxels.STEAM || id == Voxels.RAD_STEAM) {
            // Condensation: steam cools into water; rad steam leaves cleaner water + a trace.
            if (t <= 60.0F && r.nextInt(id == Voxels.RAD_STEAM ? 18 : 28) == 0) {
                put(x, y, z, (id == Voxels.RAD_STEAM && r.nextInt(5) == 0) ? Voxels.FALLOUT : Voxels.DISTILLED_WATER, Math.max(10.0F, t));
                return true;
            }
            // Cloud-to-lightning: charged steam pockets discharge.
            if (near(x, y, z, Voxels.SPRK) && r.nextInt(30) == 0) {
                put(x, y, z, Voxels.LIGH, 1600.0F);
                return true;
            }
        }

        /* ---- unstable isotopes ---- */
        if (id == Voxels.ISOTOPE) {
            // hot enough, it breeds into uranium
            if (t >= 800.0F && r.nextInt(60) == 0) {
                put(x, y, z, Voxels.URANIUM, 40.0F);
                return true;
            }
            // otherwise it slowly decays, occasionally shedding a free neutron
            if (r.nextInt(300) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                put(x, y, z, 0, AMBIENT);
                if (r.nextInt(4) == 0 && d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.NEUTRON, AMBIENT);
                return true;
            }
        }

        /* ---- expanded 1.1.1 laws: all products are existing element ids ---- */
        // Ozone is only stable while cool; warm ozone relaxes back to breathable oxygen.
        if (id == Voxels.OZONE && t >= PowderConfig.OZONE_DECAY_TEMP.get().floatValue()
                && r.nextFloat() < PowderConfig.OZONE_DECAY_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.OXYGEN);
            return true;
        }

        // Soap dragged through water makes soapy bubbles without consuming the soap bar.
        if (id == Voxels.SOAP && r.nextFloat() < PowderConfig.SOAP_BUBBLE_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.BUBBLE_WATER,
                        Voxels.baseTemp(Voxels.BUBBLE_WATER));
                return true;
            }
        }

        // Acid digests rust and soft biological residue into inert grit and poison fumes.
        if (id == Voxels.RUST_POWDER && r.nextFloat() < PowderConfig.RUST_ACID_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS,
                        Math.max(t, Voxels.baseTemp(Voxels.POISON_GAS)));
                morph(x, y, z, Voxels.DUST);
                return true;
            }
        }
        if (id == Voxels.GOO_SLIME && r.nextFloat() < PowderConfig.GOO_ACID_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS,
                        Math.max(t, Voxels.baseTemp(Voxels.POISON_GAS)));
                morph(x, y, z, Voxels.DIRT);
                return true;
            }
        }
        if (id == Voxels.BLOOD && r.nextFloat() < PowderConfig.BLOOD_ACID_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS,
                        Math.max(t, Voxels.baseTemp(Voxels.POISON_GAS)));
                morph(x, y, z, Voxels.DIRT);
                return true;
            }
        }

        // A spark striking glass emerges as a photon, the inverse of the photon-prism law.
        if (id == Voxels.SPRK && r.nextFloat() < PowderConfig.SPARK_GLASS_CHANCE.get().floatValue()
                && randomNeighbour(x, y, z, Voxels.GLASS) >= 0) {
            morph(x, y, z, Voxels.PHOTON);
            setTemp(x, y, z, Voxels.baseTemp(Voxels.PHOTON));
            return true;
        }

        return false;
    }

    /** Perf gate: only ids with any extra reaction need the neighbour scanning above. */
    private static boolean extraCandidate(int id) {
        return ReactionTable.extraCandidate(id);
    }

    /**
     * The pressure/temperature law set layered on top of the older reaction table. It uses the
     * particle's own pressure, so a compressed voxel can fuse or decompose without depending on the
     * coarse air grid. Existing laws below still run for every element they already covered.
     */
    private boolean reactionLaws(int id, int x, int y, int z) {
        float p = pressure(x, y, z);
        float t = temp(x, y, z);
        int at = idxI(x, y, z);

        // HYGN fusion. Default is the wiki product set (NBLE + NEUT + PHOT + PLSM, 10% ELEC);
        // the config alternative trades the energy particles for CO2/OXYG. Every threshold is tunable.
        if (id == Voxels.HYDROGEN
                && self.press()[at] >= PowderConfig.HYDROGEN_FUSION_PRESSURE.get().floatValue()) {
            float heat = Math.max(t, PowderConfig.HYDROGEN_FUSION_HEAT.get().floatValue());
            putReact(x, y, z, Voxels.NOBLE_GAS, heat);
            addPressure(x, y, z, PowderConfig.HYDROGEN_FUSION_PRESSURE_GAIN.get().floatValue());
            addAirHeat(x, y, z, heat * 0.32F);
            if (PowderConfig.HYDROGEN_FUSION_ALTERNATIVE.get()) {
                putProductNear(x, y, z, r.nextBoolean() ? Voxels.CO2 : Voxels.OXYGEN, heat * 0.6F);
                putProductNear(x, y, z, Voxels.OXYGEN, heat * 0.4F);
            } else {
                if (r.nextInt(3) == 0) putProductNear(x, y, z, Voxels.NEUTRON, 300.0F);
                if (r.nextInt(4) == 0) putProductNear(x, y, z, Voxels.PHOTON, 500.0F);
                if (r.nextInt(6) == 0) putProductNear(x, y, z, Voxels.PLASMA, 900.0F);
                if (r.nextFloat() < PowderConfig.HYDROGEN_FUSION_ELEC_CHANCE.get() * 0.5F) {
                    putProductNear(x, y, z, Voxels.ELECTRON, 240.0F);
                }
                if (self.level() instanceof ServerLevel fusionLevel) {
                    try { SteamLoop.fissionEnergy(fusionLevel, self.blockPos(), heat * 2.0D); } catch (Throwable ignored) {}
                }
            }
            changed = true;
            busy = true;
            return true;
        }

        // Compressed carbon crystallises into diamond. Pressure and heat are both tunable so a cold
        // pile stays carbon and a hot but uncompressed pile still burns instead of turning to gemstone.
        if (id == Voxels.CARBON
                && p >= PowderConfig.CARBON_DIAMOND_PRESSURE.get().floatValue()
                && t >= PowderConfig.CARBON_DIAMOND_TEMP.get().floatValue()
                && r.nextFloat() < PowderConfig.CARBON_DIAMOND_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.DMND);
            return true;
        }

        // OIL: keep the low-pressure boiling alternative, but only in a genuine vacuum. A freshly
        // painted grain starts at p=0, so the old p<=0 rule broke oil almost instantly; real vacuum
        // needs sustained negative pressure and even then only an occasional grain flashes off.
        if (id == Voxels.OIL && !PowderConfig.OIL_NEUTRON_ONLY.get() && p < -20.0F && r.nextInt(300) == 0) {
            putReact(x, y, z, Voxels.POISON_GAS, 45.0F);
            addPressure(x, y, z, -2.0F);
            return true;
        }
        if (id == Voxels.OIL) {
            int d = randomNeighbour(x, y, z, Voxels.NEUTRON);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                putReact(x, y, z, Voxels.POISON_GAS, 90.0F);
                addPressure(x, y, z, 12.0F);
                addAirHeat(x, y, z, 80.0F);
                return true;
            }
            // HYGN + diesel under pressure (or in contact with platinum) reforms oil and water.
            if (near(x, y, z, Voxels.HYDROGEN)
                    && (p >= PowderConfig.HYDROGEN_DIESEL_PRESSURE.get().floatValue()
                        || near(x, y, z, Voxels.PLATINUM)) && r.nextInt(8) == 0) {
                morph(x, y, z, Voxels.OIL);
                putProductNear(x, y, z, Voxels.WATER_ELEMENT, 60.0F);
                addPressure(x, y, z, -8.0F);
                return true;
            }
        }
        if (id == Voxels.NEUTRON) {
            int d = randomNeighbour(x, y, z, Voxels.OIL);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x, y, z, 0, AMBIENT);
                putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS, 90.0F);
                addPressure(x + DX[d], y + DY[d], z + DZ[d], 12.0F);
                return true;
            }
            // NEUT + NITR -> diesel: the neutron strips the nitrate into a liquid fuel.
            d = randomNeighbour(x, y, z, Voxels.NITROGLYCERIN);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x, y, z, 0, AMBIENT);
                putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.DIESEL, 60.0F);
                addAirHeat(x + DX[d], y + DY[d], z + DZ[d], 40.0F);
                return true;
            }
        }

        // Diesel is a proper fuel: fire, high pressure or its ignition temperature all take it.
        if (id == Voxels.DIESEL && (burning(id, x, y, z)
                || p >= PowderConfig.DIESEL_IGNITION_PRESSURE.get().floatValue()
                || near(x, y, z, Voxels.FLAME)) && r.nextInt(3) == 0) {
            put(x, y, z, Voxels.FLAME, 800.0F);
            addPressure(x, y, z, 18.0F);
            addAirHeat(x, y, z, 140.0F);
            return true;
        }

        // WATR + ELEC -> OXYG + HYGN (default). The electron is consumed, so water cannot be
        // split indefinitely by a single spark.
        if (id == Voxels.ELECTRON && PowderConfig.WATER_ELECTROLYSIS_ENABLED.get()
                && r.nextFloat() < 0.08F) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                int wx = x + DX[d], wy = y + DY[d], wz = z + DZ[d];
                put(x, y, z, 0, AMBIENT);
                putReact(wx, wy, wz, Voxels.OXYGEN, 30.0F);
                putProductNear(wx, wy, wz, Voxels.HYDROGEN, 30.0F);
                addPressure(wx, wy, wz, 4.0F);
                return true;
            }
        }

        // CAUS: caustic gas etches anything except glass/acid/refrigerant. CAUS + GAS under
        // pressure neutralises both into two refrigerant voxels.
        if (id == Voxels.CAUS) {
            int d = randomNeighbour(x, y, z, Voxels.POISON_GAS);
            if (d >= 0 && p >= PowderConfig.CAUS_GAS_PRESSURE.get().floatValue()) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RFRG, 20.0F);
                morph(x, y, z, Voxels.RFRG);
                addPressure(x, y, z, -8.0F);
                return true;
            }
            for (int i = 0; i < 3; i++) {
                d = r.nextInt(6);
                int nid = nget(x, y, z, d);
                if (nid <= 0 || nid == Voxels.ACID || nid == Voxels.CAUS || nid == Voxels.RFRG
                        || nid == Voxels.DEUT_COND || nid == Voxels.INVISIBLE) continue;
                if (r.nextFloat() >= PowderConfig.CAUS_ETCH_CHANCE.get()) continue;
                int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                setTemp(x, y, z, t + 40.0F);
                put(tx, ty, tz, 0, AMBIENT);
                int life = (self.life()[at] & 0xFF) == 0 ? 75 : (self.life()[at] & 0xFF);
                self.life()[at] = (byte) Math.max(0, life - 1);
                if (life <= 1) put(x, y, z, 0, AMBIENT);
                return true;
            }
        }

        // RFRG liquefies under pressure and boils back when the pressure drops.
        if (id == Voxels.RFRG && p >= PowderConfig.RFRG_LIQUEFY_PRESSURE.get().floatValue()) {
            morph(x, y, z, Voxels.DEUT_COND);
            addPressure(x, y, z, -4.0F);
            return true;
        }
        if (id == Voxels.DEUT_COND && p < PowderConfig.RFRG_LIQUEFY_PRESSURE.get() * 0.5D
                && t > Voxels.baseTemp(Voxels.RFRG) + 20.0F) {
            morph(x, y, z, Voxels.RFRG);
            return true;
        }

        // CLST (clay dust) + water -> paste; CLST + NITR -> two BANG/TNT grains.
        if (id == Voxels.CLST) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextFloat() < PowderConfig.CLST_WATER_CHANCE.get().floatValue()) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.PASTE);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.NITROGLYCERIN);
            if (d >= 0 && r.nextInt(40) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.TNT, AMBIENT);
                morph(x, y, z, Voxels.TNT);
                return true;
            }
        }

        // Yeast grows in a warm band, dies into dirty dust when hot; dirty dust burns to ordinary dust.
        if (id == Voxels.YEST) {
            if (t >= PowderConfig.YEAST_DIE_TEMP.get().floatValue() && r.nextInt(10) == 0) {
                morph(x, y, z, Voxels.DYST);
                return true;
            }
            if (near(x, y, z, Voxels.DYST) && r.nextFloat() < 0.16F) {
                morph(x, y, z, Voxels.DYST);
                return true;
            }
            if (t >= PowderConfig.YEAST_GROW_TEMP_LOW.get().floatValue()
                    && t <= PowderConfig.YEAST_GROW_TEMP_HIGH.get().floatValue()
                    && r.nextFloat() < PowderConfig.YEAST_GROW_CHANCE.get().floatValue()) {
                putProductNear(x, y, z, Voxels.YEST, t);
                return true;
            }
        }
        if (id == Voxels.DYST && t >= PowderConfig.DIRTY_DUST_BURN_TEMP.get().floatValue()
                && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.DUST);
            return true;
        }
        if (id == Voxels.DUST && burning(id, x, y, z) && r.nextInt(4) == 0) {
            put(x, y, z, Voxels.FLAME, 700.0F);
            return true;
        }

        // WARP trades places with anything but diamond/clone; a charged warp sheds an electron.
        if (id == Voxels.WARP && r.nextFloat() < PowderConfig.WARP_SWAP_CHANCE.get().floatValue()) {
            int d = r.nextInt(6);
            int nid = nget(x, y, z, d);
            if (nid > 0 && nid != Voxels.WARP && nid != Voxels.DMND && nid != Voxels.INVISIBLE) {
                int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                swap(x, y, z, tx, ty, tz);
                if (p > 40.0F && r.nextInt(50) == 0) putProductNear(tx, ty, tz, Voxels.ELECTRON, 300.0F);
                return true;
            }
        }

        // WIFI keys off its own temperature channel; high pressure breaks it into BRMT.
        if (id == Voxels.WIFI) {
            if (p >= PowderConfig.WIFI_PRESSURE_THRESHOLD.get().floatValue()) {
                morph(x, y, z, Voxels.BRMT);
                return true;
            }
            if ((near(x, y, z, Voxels.ELECTRON) || near(x, y, z, Voxels.SPRK)) && r.nextInt(30) == 0) {
                for (int dy = -4; dy <= 4; dy++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        for (int dx = -4; dx <= 4; dx++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            int other = get(x + dx, y + dy, z + dz);
                            if (other == Voxels.WIFI
                                    && Math.abs(temp(x + dx, y + dy, z + dz) - t) < 110.0F) {
                                put(x + dx, y + dy, z + dz, Voxels.ELECTRON, 240.0F);
                                return true;
                            }
                        }
                    }
                }
            }
        }

        // Ray emitters fire when a spark touches them. DRAY duplicates, CRAY emits its sampled
        // particle, ARAY/BRAY lay down a visible BRAY point trail. The source spark is consumed.
        if (id == Voxels.DRAY || id == Voxels.CRAY || id == Voxels.ARAY || id == Voxels.BRAY) {
            int d = randomNeighbour(x, y, z, Voxels.ELECTRON);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.SPRK);
            if (d >= 0 && r.nextInt(12) == 0) {
                int bx = -DX[d], by = -DY[d], bz = -DZ[d];
                for (int s = 1; s <= 8; s++) {
                    int tx = x + bx * s, ty = y + by * s, tz = z + bz * s;
                    if (get(tx, ty, tz) != 0) break;
                    int shot = id == Voxels.BRAY ? Voxels.BRAY
                            : id == Voxels.CRAY ? (r.nextBoolean() ? Voxels.ELECTRON : Voxels.PHOTON)
                            : id == Voxels.DRAY ? Voxels.DRAY : Voxels.BRAY;
                    put(tx, ty, tz, shot, t);
                }
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
        }

        // SPRK conducts along metals and water; EMP wipes out nearby electronics then dissipates.
        if (id == Voxels.SPRK && r.nextInt(4) == 0) {
            for (int c : SPARK_CONDUCTORS) {
                int d = randomNeighbour(x, y, z, c);
                if (d >= 0) {
                    // The spark MOVES along the conductor instead of branching: always consuming
                    // the source keeps a wire from breeding an exponential spark population.
                    put(x, y, z, 0, AMBIENT);
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SPRK, 260.0F);
                    return true;
                }
            }
        }
        if (id == Voxels.EMP && r.nextInt(8) == 0) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    for (int dx = -3; dx <= 3; dx++) {
                        int other = get(x + dx, y + dy, z + dz);
                        if (other == Voxels.WIFI || other == Voxels.DRAY || other == Voxels.CRAY
                                || other == Voxels.ARAY || other == Voxels.BRAY) {
                            put(x + dx, y + dy, z + dz, Voxels.BRMT, AMBIENT);
                        } else if (other == Voxels.ELECTRON || other == Voxels.SPRK) {
                            put(x + dx, y + dy, z + dz, 0, AMBIENT);
                        }
                    }
                }
            }
            addAirHeat(x, y, z, 30.0F);
            put(x, y, z, 0, AMBIENT);
            return true;
        }

        // Diamond is indestructible and simply bleeds off local pressure.
        if (id == Voxels.DMND) {
            setPressure(x, y, z, p * 0.5F);
            return false;
        }

        // BRMT forms when structural metal sees a sharp pressure delta; hot broken metal plus
        // bismuth/thermite recombines into thermite.
        if ((id == Voxels.IRON || id == Voxels.STEEL || id == Voxels.TIN || id == Voxels.COPPER)
                && r.nextInt(200) == 0) {
            float threshold = Math.abs(PowderConfig.TUNGSTEN_PRESSURE_DELTA.get().floatValue());
            for (int d = 0; d < 6; d++) {
                int nid = nget(x, y, z, d);
                if (nid <= 0) continue;
                float np = pressure(x + DX[d], y + DY[d], z + DZ[d]);
                if (Math.abs(np - p) > threshold) {
                    morph(x, y, z, Voxels.BRMT);
                    return true;
                }
            }
        }
        if (id == Voxels.BRMT && t > 250.0F
                && (near(x, y, z, Voxels.BREL) || near(x, y, z, Voxels.THERMITE))
                && r.nextFloat() < PowderConfig.BROKEN_METAL_THERMITE_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.THERMITE);
            return true;
        }

        // Gold absorbs a neutron and flashes into molten gold at the configured spawn temperature.
        if (id == Voxels.GOLD && near(x, y, z, Voxels.NEUTRON)
                && r.nextFloat() < PowderConfig.GOLD_NEUTRON_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.NEUTRON);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            put(x, y, z, Voxels.MOLTEN_GOLD,
                    PowderConfig.GOLD_SPAWN_TEMP.get().floatValue());
            return true;
        }

        // EXOT/BREL/VIBR/CFLM interconversions from the extended legacy set.
        if (id == Voxels.BREL && near(x, y, z, Voxels.EXOTIC)
                && r.nextFloat() < PowderConfig.EXOTIC_BREL_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.EXOTIC);
            return true;
        }
        if (id == Voxels.EXOTIC && near(x, y, z, Voxels.VIBRANIUM)
                && r.nextFloat() < PowderConfig.VIBRANIUM_EXOTIC_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.VIBRANIUM);
            return true;
        }
        if (id == Voxels.CATALYST && near(x, y, z, Voxels.VIBRANIUM)
                && r.nextFloat() < PowderConfig.CATALYST_VIBRANIUM_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.EXOTIC);
            return true;
        }

        // Deuterium concentrates into a black condensed phase when deeply cold; dry ice is solid CO2.
        if (id == Voxels.DEUTERIUM && t <= PowderConfig.DEUT_CONDENSE_TEMP.get().floatValue()) {
            morph(x, y, z, Voxels.DEUT_COND);
            return true;
        }
        if (id == Voxels.DEUT_COND && t > PowderConfig.DEUT_CONDENSE_TEMP.get() + 20.0D) {
            morph(x, y, z, Voxels.DEUTERIUM);
            return true;
        }
        if (id == Voxels.TRITIUM && t <= PowderConfig.TRITIUM_CONDENSE_TEMP.get().floatValue()) {
            morph(x, y, z, Voxels.TRITIUM_COND);
            return true;
        }
        if (id == Voxels.TRITIUM_COND && t > PowderConfig.TRITIUM_CONDENSE_TEMP.get() + 20.0D) {
            morph(x, y, z, Voxels.TRITIUM);
            return true;
        }
        if (id == Voxels.CO2 && t <= PowderConfig.DRY_ICE_FORM_TEMP.get().floatValue()) {
            morph(x, y, z, Voxels.DRY_ICE);
            return true;
        }
        if (id == Voxels.DRY_ICE && t > PowderConfig.DRY_ICE_SUBLIME_TEMP.get().floatValue()) {
            morph(x, y, z, Voxels.CO2);
            return true;
        }
        return false;
    }

    /**
     * Laws ported from real Sandboxels element definitions, one audited batch at a time. Every rule
     * names the source pair and uses existing Powdercraft ids only; probabilities follow the source
     * ({@code chance} in the definition) rather than inventing new numbers.
     */
    private boolean sandboxelsLaws(int id, int x, int y, int z) {
        // Magnesium strips oxygen from steam or salt water, freeing hydrogen (chance 0.05 / 0.01).
        if (id == Voxels.MAGNESIUM) {
            if (near(x, y, z, Voxels.STEAM) && r.nextInt(20) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.STEAM);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 120.0F);
                    put(x, y, z, 0, AMBIENT);
                    return true;
                }
            }
            if (near(x, y, z, Voxels.SALTWATER) && r.nextInt(100) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.SALTWATER);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, AMBIENT);
                    put(x, y, z, 0, AMBIENT);
                    return true;
                }
            }
        }
        // Acid attacks magnesium and gives off hydrogen (chance 0.03).
        if (id == Voxels.ACID && near(x, y, z, Voxels.MAGNESIUM) && r.nextInt(33) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.MAGNESIUM);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.HYDROGEN);
                return true;
            }
        }
        // Other above-hydrogen metals + acid -> H2 + heat + pressure (E°<0: Al -1.66 film-slowed,
        // Zn -0.76 brisk, Fe -0.44 moderate, Sn/Pb -0.13 crawl/armour). Below-H metals (Cu +0.34,
        // Ag, Au, Hg) are inert to non-oxidizing acid, so they are deliberately absent here.
        if (id == Voxels.ACID) {
            int metal = 0, roll = 0;
            if (near(x, y, z, Voxels.ZINC)) { metal = Voxels.ZINC; roll = 10; }
            else if (near(x, y, z, Voxels.ALUMINUM)) { metal = Voxels.ALUMINUM; roll = 18; }
            else if (near(x, y, z, Voxels.IRON)) { metal = Voxels.IRON; roll = 25; }
            else if (near(x, y, z, Voxels.MANGANESE)) { metal = Voxels.MANGANESE; roll = 12; } // E° -1.19: brisk
            else if (near(x, y, z, Voxels.CADMIUM)) { metal = Voxels.CADMIUM; roll = 25; }   // E° -0.40 ~ Fe
            else if (near(x, y, z, Voxels.NICKEL)) { metal = Voxels.NICKEL; roll = 30; }     // E° -0.26
            else if (near(x, y, z, Voxels.COBALT)) { metal = Voxels.COBALT; roll = 45; }     // E° -0.28
            else if (near(x, y, z, Voxels.STEEL)) { metal = Voxels.STEEL; roll = 40; }
            else if (near(x, y, z, Voxels.TIN)) { metal = Voxels.TIN; roll = 60; }
            else if (near(x, y, z, Voxels.LEAD)) { metal = Voxels.LEAD; roll = 120; }
            if (metal != 0 && r.nextInt(roll) == 0) {
                int d = randomNeighbour(x, y, z, metal);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                    morph(x, y, z, Voxels.HYDROGEN);
                    setTemp(x, y, z, Math.min(300.0F, temp(x, y, z) + 60.0F));
                    addPressure(x, y, z, 4.0F);
                    return true;
                }
            }
        }
        // Acid dilution is strongly exothermic (concentrated acid + water boils violently):
        // at the interface the acid flashes a neighbouring water voxel to steam and is itself
        // carried off as vapour, so acid poured into water fizzes away instead of piling up.
        // Sulfuric dilutes fastest, nitric slower, generic acid slowest. Saltwater keeps its
        // gentler existing rule (phase block) - brine is already partly reacted.
        if ((id == Voxels.ACID || id == Voxels.SULFURIC_ACID || id == Voxels.NITRIC_ACID)
                && r.nextInt(id == Voxels.SULFURIC_ACID ? 3 : id == Voxels.NITRIC_ACID ? 6 : 8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.DISTILLED_WATER);
            if (d >= 0) {
                int wx = x + DX[d], wy = y + DY[d], wz = z + DZ[d];
                morph(wx, wy, wz, Voxels.STEAM);
                setTemp(wx, wy, wz, 140.0F);
                morph(x, y, z, Voxels.STEAM);
                setTemp(x, y, z, 120.0F);
                addPressure(x, y, z, 3.0F);
                return true;
            }
        }
        // E° displacement: a less noble metal reduces a nobler metal's ions out of solution
        // (Zn in copper sulfate plates copper and dissolves as zinc sulfate). Rate and heat
        // scale with the potential gap; wrong-way pairs (Cu in iron sulfate) do nothing.
        {
            float myE = metalEo(id);
            if (!Float.isNaN(myE)) {
                for (int d = 0; d < 6; d++) {
                    int nid = nget(x, y, z, d);
                    float theirE = solutionEo(nid);
                    if (Float.isNaN(theirE) || theirE <= myE) continue;
                    float gap = theirE - myE;
                    // One roll per voxel per step: continuing to other directions would multiply
                    // the intended probability by up to 6x when surrounded by solution.
                    if (r.nextFloat() >= Math.min(0.5F, 0.01F + gap * 0.09F)) break;
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    put(nx, ny, nz, platedMetal(nid), temp(nx, ny, nz));
                    morph(x, y, z, dissolvedForm(id));
                    setTemp(x, y, z, Math.min(250.0F, temp(x, y, z) + gap * 30.0F));
                    return true;
                }
            }
        }
        // Precipitation: double displacement driven by an insoluble product falling out.
        if (id == Voxels.SILVER_NITRATE) {
            int d = randomNeighbour(x, y, z, Voxels.SALT);
            boolean brine = d < 0;
            if (brine) d = randomNeighbour(x, y, z, Voxels.SALTWATER);
            if (d >= 0 && r.nextInt(brine ? 16 : 6) == 0) {
                morph(x, y, z, Voxels.SILVER_CHLORIDE);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.COPPER_SULFATE && near(x, y, z, Voxels.BASE) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.BASE);
            if (d >= 0) {
                morph(x, y, z, Voxels.COPPER_HYDROXIDE);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.IRON_SULFATE && near(x, y, z, Voxels.BASE) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.BASE);
            if (d >= 0) {
                morph(x, y, z, Voxels.IRON_II_HYDROXIDE); // pale-green Fe(OH)2 (browns in air - see below)
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, AMBIENT);
                return true;
            }
        }
        // Oxidizer + fuel: nitrate needs a heat/flame gate; chlorine + fuel ignites on contact
        // (NOAA's worked example: Cl2 + gasoline flashes, with HCl heat pressure).
        if (id == Voxels.NITRATE && (temp(x, y, z) > 150.0F || near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT))) {
            int d = randomNeighbour(x, y, z, Voxels.OIL);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.DIESEL);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.SAWDUST);
            if (d >= 0 && r.nextInt(24) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 1100.0F);
                morph(x, y, z, Voxels.FLAME);
                return true;
            }
        }
        if (id == Voxels.CHLORINE) {
            int d = randomNeighbour(x, y, z, Voxels.OIL);
            if (d < 0) d = randomNeighbour(x, y, z, Voxels.DIESEL);
            if (d >= 0 && r.nextInt(10) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 1100.0F);
                addPressure(x, y, z, 6.0F);
                return true;
            }
        }
        // Molten metal + water: violent steam flash; red-hot iron even splits some steam to H2.
        if (Voxels.isMoltenMetal(id) && id != Voxels.LAVA_ELEMENT && id != Voxels.MOLTEN_CLAY
                && id != Voxels.MOLTEN_CERAMIC && id != Voxels.MOLTEN_QUARTZ && id != Voxels.MOLTEN_SALT) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(2) == 0) {
                boolean split = id == Voxels.MOLTEN_IRON && r.nextInt(8) == 0;
                put(x + DX[d], y + DY[d], z + DZ[d], split ? Voxels.HYDROGEN : Voxels.STEAM, 180.0F);
                addPressure(x, y, z, 5.0F);
                return true;
            }
        }
        // Saponification: fat/oil + strong base -> soap (glycerol byproduct left implicit).
        if (id == Voxels.OIL && near(x, y, z, Voxels.BASE) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.BASE);
            if (d >= 0) {
                morph(x, y, z, Voxels.SOAP);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, AMBIENT);
                return true;
            }
        }
        /* ---- heavy-metal batch: the inert-by-neglect metals get their real chemistry ---- */
        // Amalgams: mercury wets and dissolves gold/silver (classic recovery) and destroys
        // aluminum's protective oxide film (structural embrittlement - slow, but permanent).
        if (id == Voxels.MERCURY && r.nextInt(20) == 0
                && (near(x, y, z, Voxels.GOLD) || near(x, y, z, Voxels.SILVER) || near(x, y, z, Voxels.ALUMINUM))) {
            morph(x, y, z, Voxels.AMALGAM);
            return true;
        }
        if (id == Voxels.ALUMINUM && near(x, y, z, Voxels.MERCURY) && r.nextInt(150) == 0) {
            morph(x, y, z, Voxels.AMALGAM);
            return true;
        }
        // Silver tarnishes to silver chloride in chlorine (white/grey crust, like the precipitate).
        if (id == Voxels.SILVER && near(x, y, z, Voxels.CHLORINE) && r.nextInt(60) == 0) {
            morph(x, y, z, Voxels.SILVER_CHLORIDE);
            return true;
        }
        // Volatile toxic oxides: osmium burns to OsO4 fumes, arsenic to arsenous oxide vapor,
        // antimony fumes in hot chlorine. All read as poison gas (no dedicated oxide elements).
        if (id == Voxels.OSMIUM && near(x, y, z, Voxels.OXYGEN) && temp(x, y, z) > 600.0F && r.nextInt(30) == 0) {
            morph(x, y, z, Voxels.POISON_GAS);
            return true;
        }
        if (id == Voxels.ARSENIC && near(x, y, z, Voxels.OXYGEN) && temp(x, y, z) > 300.0F && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.POISON_GAS);
            return true;
        }
        if (id == Voxels.ANTIMONY && near(x, y, z, Voxels.CHLORINE) && temp(x, y, z) > 400.0F && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.POISON_GAS);
            return true;
        }
        // Hot uranium splits water/steam to hydrogen (U + 2H2O -> UO2 + 2H2), like iron but faster.
        if (id == Voxels.URANIUM && near(x, y, z, Voxels.WATER_ELEMENT) && temp(x, y, z) > 400.0F && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 300.0F);
                addPressure(x, y, z, 6.0F);
                return true;
            }
        }
        // Plutonium hydride is pyrophoric: hot Pu in contact with water can flare into flame.
        if (id == Voxels.PLUTONIUM && near(x, y, z, Voxels.WATER_ELEMENT) && temp(x, y, z) > 200.0F && r.nextInt(50) == 0) {
            morph(x, y, z, Voxels.FLAME);
            return true;
        }
        // Lead corrodes slowly in moist oxygenated air to a white carbonate crust
        // (silver chloride stands in as the white-powder proxy).
        if (id == Voxels.LEAD && near(x, y, z, Voxels.OXYGEN) && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(300) == 0) {
            morph(x, y, z, Voxels.SILVER_CHLORIDE);
            return true;
        }
        // Thorium oxidises to refractory ThO2 ceramic at high temperature in oxygen.
        if (id == Voxels.THORIUM && near(x, y, z, Voxels.OXYGEN) && temp(x, y, z) > 800.0F && r.nextInt(60) == 0) {
            morph(x, y, z, Voxels.CERAMIC);
            return true;
        }
        // Aqua regia: gold only dissolves when nitric acid and a chloride source meet it hot
        // (product is the chloroauric-acid solution; HEAVY_WATER stands in as the dense liquid).
        if (id == Voxels.GOLD && near(x, y, z, Voxels.NITRIC_ACID) && near(x, y, z, Voxels.SALT)
                && temp(x, y, z) > 200.0F && r.nextInt(100) == 0) {
            morph(x, y, z, Voxels.HEAVY_WATER);
            setTemp(x, y, z, temp(x, y, z) + 50.0F);
            return true;
        }
        /* ---- animated batch: growth, fizz, jets and crystal fronts (motion is the point) ---- */
        // Crystal dendrites: a metal seed grows into its own salt solution cell by cell
        // (electroless plating fronts crawl outward instead of jumping).
        if ((id == Voxels.COPPER || id == Voxels.SILVER) && r.nextInt(24) == 0) {
            int sol = id == Voxels.COPPER ? Voxels.COPPER_SULFATE : Voxels.SILVER_NITRATE;
            int d = randomNeighbour(x, y, z, sol);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], id, temp(x, y, z));
                return true;
            }
        }
        // Copper patina: moist oxygen slowly greens copper (hydroxide/carbonate crust proxy).
        if (id == Voxels.COPPER && near(x, y, z, Voxels.OXYGEN) && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextInt(800) == 0) {
            morph(x, y, z, Voxels.COPPER_HYDROXIDE);
            return true;
        }
        // Tollens' test: glucose reduces silver nitrate to a metallic silver mirror film.
        if (id == Voxels.SILVER_NITRATE && near(x, y, z, Voxels.GLUCOSE) && r.nextInt(16) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.GLUCOSE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SILVER, AMBIENT);
                morph(x, y, z, Voxels.SALTWATER); // reagent spent: Ag+ reduced out of solution
                return true;
            }
        }
        // Fehling's test (3-body): alkaline copper sulfate + glucose -> red Cu2O precipitate.
        if (id == Voxels.COPPER_SULFATE && near(x, y, z, Voxels.GLUCOSE) && near(x, y, z, Voxels.BASE)
                && r.nextInt(16) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER); // red cuprous oxide reads as rust-red powder
            return true;
        }
        // Catalase foam: blood's enzymes + peroxide -> instant foaming oxygen burst.
        if (id == Voxels.BLOOD && near(x, y, z, Voxels.HYDROGEN_PEROXIDE) && r.nextInt(8) == 0) {
            morph(x, y, z, Voxels.FOAM);
            putProductNear(x, y, z, Voxels.OXYGEN, 60.0F);
            return true;
        }
        // Magnesium thermite: Mg even out-burns aluminum, spraying molten iron and sparks.
        if (id == Voxels.MAGNESIUM && near(x, y, z, Voxels.RUST_POWDER) && temp(x, y, z) >= 900.0F
                && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.RUST_POWDER);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.MOLTEN_IRON, 2600.0F);
                put(x, y, z, Voxels.FLAME, 1800.0F);
                specCreateSparks(x, y, z, 3 + r.nextInt(3));
                return true;
            }
        }
        // Rocket candy: nitrate oxidizer + sugar jets flame upward when lit.
        if (id == Voxels.SUGAR && near(x, y, z, Voxels.NITRATE)
                && (temp(x, y, z) > 250.0F || near(x, y, z, Voxels.FLAME)) && r.nextInt(24) == 0) {
            put(x, y, z, Voxels.FLAME, 1500.0F);
            putProductNear(x, y, z, Voxels.FLAME, 1300.0F);
            addPressure(x, y, z, 8.0F);
            return true;
        }
        // Molten salt + water: violent crackle - steam flash plus salt crystals spattering out.
        if (id == Voxels.MOLTEN_SALT && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(3) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 200.0F);
                putProductNear(x, y, z, Voxels.SALT, AMBIENT);
                addPressure(x, y, z, 6.0F);
                return true;
            }
        }
        // Sodium acetate hand-warmer wave: one crystal triggers its neighbours in a chain,
        // releasing stored heat as the front sweeps through the supersaturated solution.
        // The front prefers the most enclosed candidate, so the solid grows as faceted grains.
        if (id == Voxels.SODIUM_ACETATE_SOLID && r.nextInt(6) == 0) {
            int best = -1, bestN = -1;
            int start = r.nextInt(6);
            for (int k = 0; k < 6; k++) {
                int d = (start + k) % 6;
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) != Voxels.SODIUM_ACETATE) continue;
                int contacts = count(nx, ny, nz, Voxels.SODIUM_ACETATE_SOLID);
                if (contacts > bestN) { bestN = contacts; best = d; }
            }
            if (best >= 0) {
                morph(x + DX[best], y + DY[best], z + DZ[best], Voxels.SODIUM_ACETATE_SOLID);
                addAirHeat(x, y, z, 30.0F);
                return true;
            }
        }
        // Faceted freeze front: water in a concave corner of the crystal fills fast, a lone
        // protruding tip grows slowly - so ice forms blocky angular grains instead of a fuzzy blob.
        if (id == Voxels.WATER_ELEMENT && temp(x, y, z) <= 0.0F) {
            int iceN = count(x, y, z, Voxels.ICE);
            if ((iceN >= 2 && r.nextInt(3) == 0) || (iceN == 1 && r.nextInt(12) == 0)) {
                morph(x, y, z, Voxels.ICE);
                return true;
            }
        }
        // Zinc + steam (tier-3 water reaction): slow hydrogen evolution only when hot.
        if (id == Voxels.ZINC && near(x, y, z, Voxels.WATER_ELEMENT) && temp(x, y, z) > 300.0F && r.nextInt(30) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 250.0F);
                return true;
            }
        }
        // Cinnabar: mercury + sulfur heated sets to red mercury sulfide (rust-red proxy).
        if (id == Voxels.MERCURY && near(x, y, z, Voxels.SULFUR) && temp(x, y, z) > 100.0F && r.nextInt(30) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        // Gallium liquid-metal embrittlement: gallium wets aluminum and destroys it like mercury.
        if (id == Voxels.ALUMINUM && (near(x, y, z, Voxels.GALLIUM) || near(x, y, z, Voxels.MOLTEN_GALLIUM)) && r.nextInt(120) == 0) {
            morph(x, y, z, Voxels.AMALGAM);
            return true;
        }
        // Hot iron in chlorine fumes to iron chloride (orange-brown rust proxy, fuming).
        if (id == Voxels.IRON && near(x, y, z, Voxels.CHLORINE) && temp(x, y, z) > 600.0F && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            putProductNear(x, y, z, Voxels.POISON_GAS, 300.0F);
            return true;
        }
        // Generic acid + baking soda: harder fizz than vinegar alone (CO2 burst + acetate brine).
        if (id == Voxels.BAKING_SODA && near(x, y, z, Voxels.ACID) && r.nextInt(6) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 40.0F);
                put(x, y, z, Voxels.SALTWATER, AMBIENT);
                addPressure(x, y, z, 4.0F);
                return true;
            }
        }
        /* ---- more reactions: electrolysis, galvanic corrosion, dust blasts, quench cracks ---- */
        // Brine electrolysis (chlor-alkali): spark/electron in saltwater evolves chlorine at the
        // anode, hydrogen at the cathode, leaving caustic residue. Bubbles rise on both fronts.
        if ((id == Voxels.ELECTRON || id == Voxels.SPRK) && r.nextFloat() < 0.06F) {
            int d = randomNeighbour(x, y, z, Voxels.SALTWATER);
            if (d >= 0) {
                int bx = x + DX[d], by = y + DY[d], bz = z + DZ[d];
                put(bx, by, bz, Voxels.CHLORINE, 40.0F);
                putProductNear(bx, by, bz, Voxels.HYDROGEN, 40.0F);
                putProductNear(bx, by, bz, Voxels.BASE, 40.0F);
                addPressure(bx, by, bz, 4.0F);
                if (id == Voxels.ELECTRON) put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Acid etches limestone/stone: slow fizzing CO2 as the surface crumbles to sand.
        if ((id == Voxels.VINEGAR || id == Voxels.ACID) && r.nextInt(30) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.STONE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SAND_ELEMENT, AMBIENT);
                putProductNear(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 40.0F);
                return true;
            }
        }
        // Galvanic corrosion: iron touching copper in water rusts far faster than iron alone
        // (the nobler copper drives the sacrificial oxidation of the iron).
        if (id == Voxels.IRON && near(x, y, z, Voxels.COPPER) && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        // Rust creep: an established rust patch wicks moisture and eats adjacent iron.
        if (id == Voxels.RUST_POWDER && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(120) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.IRON);
            if (d >= 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.RUST_POWDER);
                return true;
            }
        }
        // Baking soda thermally decomposes when hot: CO2 fizz + white carbonate residue (salt proxy).
        if (id == Voxels.BAKING_SODA && temp(x, y, z) > 150.0F && r.nextInt(20) == 0) {
            putProductNear(x, y, z, Voxels.CO2, 120.0F);
            morph(x, y, z, Voxels.SALT);
            return true;
        }
        // Dust explosions: a dense cloud of fine fuel dust near flame detonates as a blast wave.
        if ((id == Voxels.SUGAR || id == Voxels.COAL_DUST || id == Voxels.SAWDUST) && count(x, y, z, id) >= 3
                && (near(x, y, z, Voxels.FLAME) || temp(x, y, z) > 400.0F) && r.nextInt(30) == 0) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }
        // Magnesium keeps burning in CO2 (it strips the oxygen): white-hot flame + ash spatter.
        if (id == Voxels.MAGNESIUM && near(x, y, z, Voxels.CO2)
                && (temp(x, y, z) > 650.0F || near(x, y, z, Voxels.FLAME)) && r.nextInt(10) == 0) {
            putProductNear(x, y, z, Voxels.ALUMINA, 900.0F); // MgO ash proxy
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 1800.0F);
            return true;
        }
        // Fenton chemistry: iron/rust catalyses peroxide into a furious oxygen bubble burst.
        if (id == Voxels.HYDROGEN_PEROXIDE && (near(x, y, z, Voxels.IRON) || near(x, y, z, Voxels.RUST_POWDER))
                && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            putProductNear(x, y, z, Voxels.OXYGEN, 80.0F);
            putProductNear(x, y, z, Voxels.OXYGEN, 80.0F);
            addAirHeat(x, y, z, 40.0F);
            return true;
        }
        // Quench cracking: red-hot steel plunged in water steam-bursts and shatters to broken metal.
        if (id == Voxels.STEEL && temp(x, y, z) > 800.0F && r.nextInt(40) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 200.0F);
                morph(x, y, z, Voxels.BROKEN_METAL);
                addPressure(x, y, z, 8.0F);
                return true;
            }
        }
        // Galena formation: lead + sulfur heated sets to lead sulfide mineral (broken-metal proxy).
        if (id == Voxels.LEAD && near(x, y, z, Voxels.SULFUR) && temp(x, y, z) > 200.0F && r.nextInt(60) == 0) {
            morph(x, y, z, Voxels.BROKEN_METAL);
            return true;
        }
        // LN2 in water: the nitrogen boils away violently and flash-freezes the interface
        // (ice at cryogenic temp, which then warms naturally) - it does NOT make steam.
        if (id == Voxels.LN2 && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.ICE, -80.0F);
                putProductNear(x, y, z, Voxels.NITROGEN, -100.0F);
                morph(x, y, z, Voxels.NITROGEN);
                return true;
            }
        }
        // Distilled water freeze front (supercooled pure water flash-freezes on contact with ice).
        if (id == Voxels.DISTILLED_WATER && near(x, y, z, Voxels.ICE) && temp(x, y, z) <= 0.0F && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.ICE);
            return true;
        }
        // Honey crystallizes when cold (glucose separates as sweet crystals; sugar is the proxy).
        if (id == Voxels.HONEY && temp(x, y, z) < 10.0F && r.nextInt(200) == 0) {
            morph(x, y, z, Voxels.SUGAR);
            return true;
        }
        // Milk sours when warm: lactic acid formation (vinegar stands in as the sour liquid).
        if (id == Voxels.MILK && temp(x, y, z) > 35.0F && r.nextInt(400) == 0) {
            morph(x, y, z, Voxels.VINEGAR);
            return true;
        }
        /* ---- glass tinting + dissolution + tin pest: slow, colour-first chemistry ---- */
        // Molten glass takes the colour of metal oxides dissolved in it (the classic glassmaker's
        // palette): cobalt blue, manganese violet, gold-ruby, uranium green. Tint, don't consume.
        if ((id == Voxels.COBALT || id == Voxels.MANGANESE || id == Voxels.GOLD
                || id == Voxels.URANIUM || id == Voxels.BERYLLIUM)
                && temp(x, y, z) > 800.0F && r.nextInt(30) == 0) {
            int gc = 0;
            if (id == Voxels.COBALT) gc = 0x2440FF;
            else if (id == Voxels.MANGANESE) gc = 0x8A3FFC;
            else if (id == Voxels.GOLD) gc = 0xFF2A4A;
            else if (id == Voxels.URANIUM) gc = 0x66FF33;
            else if (id == Voxels.BERYLLIUM) gc = 0x00C864; // emerald: beryl + chromium traces
            if (gc != 0) {
                int d = randomNeighbour(x, y, z, Voxels.GLASS);
                if (d >= 0) {
                    setTint(x + DX[d], y + DY[d], z + DZ[d], gc);
                    return true;
                }
            }
        }
        // Dissolution: salt and sugar quietly dissolve into plain water (morph to the solution).
        if (id == Voxels.SALT && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.SALTWATER);
            return true;
        }
        if (id == Voxels.SUGAR && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(40) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        // Tin pest: below ~13C real tin slowly crumbles to grey powder (beta->alpha transition).
        if (id == Voxels.TIN && temp(x, y, z) < 5.0F && r.nextInt(500) == 0) {
            morph(x, y, z, Voxels.BROKEN_METAL);
            return true;
        }
        // Copper black oxide: hot copper in oxygen skins over with black CuO (broken-metal proxy).
        if (id == Voxels.COPPER && near(x, y, z, Voxels.OXYGEN) && temp(x, y, z) > 900.0F && r.nextInt(80) == 0) {
            morph(x, y, z, Voxels.BROKEN_METAL);
            return true;
        }
        /* ---- list batch 1: freezing mixtures, fulgurites, relights, whirls, compost, nuclear ---- */
        // Salt + ice freezing mixture (down to -21C) flash-freezes water droplets touching both.
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.SALT) && near(x, y, z, Voxels.ICE)
                && temp(x, y, z) < 10.0F && r.nextInt(4) == 0) {
            morph(x, y, z, Voxels.ICE);
            return true;
        }
        // Fulgurite: lightning/spark through sand fuses a branching glass tube downward.
        if (id == Voxels.SAND_ELEMENT && (near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.ELECTRON)
                || near(x, y, z, Voxels.THDR) || near(x, y, z, Voxels.LIGH)) && r.nextInt(8) == 0) {
            morph(x, y, z, Voxels.GLASS);
            setTemp(x, y, z, 1500.0F);
            if (get(x, y - 1, z) == Voxels.SAND_ELEMENT) morph(x, y - 1, z, Voxels.GLASS);
            return true;
        }
        // Wax relight: a flame near a smoking wick jumps down the smoke trail and relights it.
        if (id == Voxels.SMOKE && near(x, y, z, Voxels.FLAME)
                && (near(x, y, z, Voxels.WAX) || near(x, y, z, Voxels.MWAX)) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 800.0F);
            return true;
        }
        // Leidenfrost snow: snow on hot rock skitters sideways on its vapour cushion, jetting steam.
        if (id == Voxels.SNOW && near(x, y, z, Voxels.LAVA_ELEMENT) && r.nextInt(8) == 0) {
            for (int i = 0; i < 4; i++) {
                int tx = x + HX[i], tz = z + HZ[i];
                if (get(tx, y, tz) == 0) {
                    swap(x, y, z, tx, y, tz);
                    recordMotion(tx, y, tz, tx - x, 0, tz - z);
                    putProductNear(x, y, z, Voxels.STEAM, 200.0F);
                    return true;
                }
            }
        }
        // Napalm smoke: burning napalm throws thick black smoke alongside its clinging flame.
        if (id == Voxels.NAPALM && burning(id, x, y, z) && r.nextInt(6) == 0) {
            putProductNear(x, y, z, Voxels.SMOKE, 300.0F);
            return true;
        }
        // Oil boilover: water trapped under burning oil flash-boils and throws a fireball.
        if (id == Voxels.OIL && burning(id, x, y, z) && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(30) == 0) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 1, Boom.Kind.CHEMICAL, Voxels.color(id));
            putProductNear(x, y, z, Voxels.FLAME, 1100.0F);
            return true;
        }
        // Fire whirl: a tight flame cluster in oxygen stretches upward and superheats.
        if (id == Voxels.FLAME && count(x, y, z, Voxels.FLAME) >= 3 && near(x, y, z, Voxels.OXYGEN)
                && r.nextInt(10) == 0) {
            setTemp(x, y, z, Math.max(temp(x, y, z), 1500.0F));
            if (get(x, y + 1, z) == 0) put(x, y + 1, z, Voxels.FLAME, 1200.0F);
            return true;
        }
        // Boiler rupture: steam at extreme pressure bursts the vessel instead of condensing.
        if (id == Voxels.STEAM && pressure(x, y, z) >= 120.0F && r.nextInt(10) == 0) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(Voxels.STEAM));
            putProductNear(x, y, z, Voxels.WATER_ELEMENT, 80.0F);
            return true;
        }
        // Backdraft: accumulated unburnt smoke gas ignites rolling when oxygen reaches it.
        if (id == Voxels.SMOKE && count(x, y, z, Voxels.SMOKE) >= 3
                && near(x, y, z, Voxels.OXYGEN) && near(x, y, z, Voxels.FLAME) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 900.0F);
            return true;
        }
        // Compost self-heating: organics in dirt warm the pile toward steaming (and beyond).
        if (id == Voxels.DIRT && (near(x, y, z, Voxels.LEAF) || near(x, y, z, Voxels.PLANT)
                || near(x, y, z, Voxels.SAWDUST) || near(x, y, z, Voxels.WOOD)) && r.nextInt(20) == 0) {
            float nt = Math.min(70.0F, temp(x, y, z) + 1.0F);
            setTemp(x, y, z, nt);
            if (nt >= 60.0F && r.nextInt(10) == 0) putProductNear(x, y, z, Voxels.STEAM, 80.0F);
            return true;
        }
        // Petrification: silica-laden water slowly replaces buried wood with stone (very slow).
        if (id == Voxels.TRUNK && near(x, y, z, Voxels.SAND_ELEMENT) && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextInt(1000) == 0) {
            morph(x, y, z, Voxels.STONE);
            return true;
        }
        // Cherenkov glow: water around uranium takes a blue radiation tint.
        if (id == Voxels.URANIUM && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) setTint(x + DX[d], y + DY[d], z + DZ[d], 0x4488FF);
            return true;
        }
        // Hydrogen + chlorine mixture detonates on a photon flash.
        if (id == Voxels.PHOTON && near(x, y, z, Voxels.HYDROGEN) && near(x, y, z, Voxels.CHLORINE)
                && r.nextInt(10) == 0) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 1, Boom.Kind.CHEMICAL, Voxels.color(Voxels.CHLORINE));
            return true;
        }
        // Aurora tint: energetic electrons excite nearby oxygen green (557.7 nm).
        if (id == Voxels.ELECTRON && near(x, y, z, Voxels.OXYGEN) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) setTint(x + DX[d], y + DY[d], z + DZ[d], 0x00FF88);
            return true;
        }
        // Neutron activation: Na-23 captures a neutron and becomes radioactive Na-24 (isotope proxy).
        if (id == Voxels.NEUTRON && near(x, y, z, Voxels.SODIUM) && r.nextInt(30) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.SODIUM);
            if (d >= 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.ISOTOPE);
                morph(x, y, z, Voxels.PROTON);
                return true;
            }
        }
        // First machine-split atom: proton + lithium-7 -> two alphas (helium).
        if (id == Voxels.PROTON && near(x, y, z, Voxels.LITHIUM) && r.nextInt(30) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.LITHIUM);
            if (d >= 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.HELIUM);
                morph(x, y, z, Voxels.HELIUM);
                return true;
            }
        }
        // Iron sparkler: hot iron in flame/oxygen spits spark showers.
        if (id == Voxels.IRON && temp(x, y, z) > 800.0F
                && (near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.OXYGEN)) && r.nextInt(20) == 0) {
            specCreateSparks(x, y, z, 1 + r.nextInt(2));
            if (r.nextInt(4) == 0) putProductNear(x, y, z, Voxels.FLAME, 900.0F);
            return true;
        }
        // Plaster sets with water (gypsum hydration) long before any firing temperature.
        if (id == Voxels.PASTE && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(30) == 0) {
            morph(x, y, z, Voxels.CERAMIC);
            return true;
        }
        // Endothermic freezing mixture: nitrate + base + water crashes temperature (ice forms).
        if (id == Voxels.NITRATE && near(x, y, z, Voxels.BASE) && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.ICE, -20.0F);
                morph(x, y, z, Voxels.SALT);
                return true;
            }
        }
        // Plasma streamers crawl outward from metal surfaces into empty air.
        if (id == Voxels.PLASMA && (near(x, y, z, Voxels.IRON) || near(x, y, z, Voxels.COPPER))
                && r.nextInt(20) == 0) {
            putProductNear(x, y, z, Voxels.PLASMA, temp(x, y, z));
            return true;
        }
        // Rime feathers: frost grows from rime into adjacent fog.
        if (id == Voxels.RIME && near(x, y, z, Voxels.FOG) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.FOG);
            if (d >= 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.RIME);
                return true;
            }
        }
        // Hydrogen-filled soap bubbles pop into flame.
        if (id == Voxels.HYDROGEN && near(x, y, z, Voxels.SOAP) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 900.0F);
            return true;
        }
        // Mentos geyser: sugar nucleates a violent CO2 eruption from bubble water.
        if (id == Voxels.BUBBLE_WATER && near(x, y, z, Voxels.SUGAR) && r.nextInt(10) == 0) {
            putProductNear(x, y, z, Voxels.CO2, 40.0F);
            putProductNear(x, y, z, Voxels.CO2, 40.0F);
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        // Cyanotype: blue light reduces iron sulfate to Prussian-blue pigment (hydroxide proxy).
        if (id == Voxels.BLUE_PHOTON && near(x, y, z, Voxels.IRON_SULFATE) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.IRON_SULFATE);
            if (d >= 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.COPPER_HYDROXIDE);
                return true;
            }
        }
        // Ruby laser tint: red photons stain alumina ruby-red.
        if (id == Voxels.RED_PHOTON && near(x, y, z, Voxels.ALUMINA) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.ALUMINA);
            if (d >= 0) setTint(x + DX[d], y + DY[d], z + DZ[d], 0xFF2040);
            return true;
        }
        // Water in vacuum both boils and freezes at once: exposed to VOID it flashes one way or t'other.
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.VOID) && r.nextInt(20) == 0) {
            if (r.nextBoolean()) {
                morph(x, y, z, Voxels.STEAM);
                setTemp(x, y, z, 100.0F);
            } else {
                morph(x, y, z, Voxels.ICE);
                setTemp(x, y, z, -20.0F);
            }
            return true;
        }
        // Oxygen oxidises steel into rust, spending the oxygen (chance 0.02).
        if (id == Voxels.OXYGEN && near(x, y, z, Voxels.STEEL) && r.nextInt(50) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.STEEL);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RUST_POWDER, AMBIENT);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Ozone does the same but is spent as ordinary oxygen (chance 0.04).
        if (id == Voxels.OZONE && near(x, y, z, Voxels.STEEL) && r.nextInt(25) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.STEEL);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RUST_POWDER, AMBIENT);
                morph(x, y, z, Voxels.OXYGEN);
                return true;
            }
        }
        // Salt thaws rime into brine, consuming the salt (chance 0.075).
        if (id == Voxels.SALT && near(x, y, z, Voxels.RIME) && r.nextInt(13) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.RIME);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, 5.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Wet blood corrodes bare iron and steel into rust (chance 0.003 / 0.002).
        if (id == Voxels.IRON && near(x, y, z, Voxels.BLOOD) && r.nextInt(334) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        if (id == Voxels.STEEL && near(x, y, z, Voxels.BLOOD) && r.nextInt(500) == 0) {
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        // Oxygen is spent by yeast into carbon dioxide (chance 0.05).
        if (id == Voxels.OXYGEN && near(x, y, z, Voxels.YEST) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.CO2);
            return true;
        }
        // A neutron shatters gunpowder into inert dust (chance 0.05).
        if (id == Voxels.GUNPOWDER && near(x, y, z, Voxels.NEUTRON) && r.nextInt(20) == 0) {
            morph(x, y, z, Voxels.DUST);
            return true;
        }

        /* ---- batch 3: dirty water, amalgam and rad glass ---- */
        // Water muddied by dust becomes dirty water.
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.DUST) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.DUST);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.DIRTY_WATER);
                return true;
            }
        }
        // Plants clean dirty water (chance 0.05); rock silts it into sand very slowly.
        if (id == Voxels.DIRTY_WATER) {
            if ((near(x, y, z, Voxels.PLANT) || near(x, y, z, Voxels.VINE) || near(x, y, z, Voxels.MYCELIUM))
                    && r.nextInt(20) == 0) {
                morph(x, y, z, Voxels.WATER_ELEMENT);
                return true;
            }
            if (near(x, y, z, Voxels.ROCK) && r.nextInt(2500) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.ROCK);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SAND_ELEMENT, AMBIENT);
                    put(x, y, z, 0, AMBIENT);
                    return true;
                }
            }
            // Boiling leaves steam plus a little carbon dioxide; freezing thickens it into ice.
            float t = temp(x, y, z);
            if (t >= 105.0F) {
                morph(x, y, z, Voxels.STEAM);
                if (r.nextInt(4) == 0) {
                    int d = randomNeighbour(x, y, z, 0);
                    if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 120.0F);
                }
                return true;
            }
            if (t <= -5.0F) {
                morph(x, y, z, Voxels.ICE);
                return true;
            }
            // It smothers fire like clean water, but turns into clean water doing it.
            if (near(x, y, z, Voxels.FLAME) && r.nextInt(3) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.FLAME);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 120.0F);
                    morph(x, y, z, Voxels.WATER_ELEMENT);
                    return true;
                }
            }
        }
        // Mercury amalgamates soft metals (chance 0.01); heating amalgam frees the mercury.
        if ((id == Voxels.GOLD || id == Voxels.COPPER || id == Voxels.SILVER || id == Voxels.TIN
                || id == Voxels.ZINC || id == Voxels.LEAD || id == Voxels.SODIUM || id == Voxels.ALUMINUM
                || id == Voxels.NICKEL || id == Voxels.PLATINUM_ELEMENT || id == Voxels.CADMIUM
                || id == Voxels.INDIUM || id == Voxels.THALLIUM || id == Voxels.BISMUTH)
                && near(x, y, z, Voxels.MERCURY) && r.nextInt(100) == 0) {
            morph(x, y, z, Voxels.AMALGAM);
            return true;
        }
        if (id == Voxels.AMALGAM) {
            if (temp(x, y, z) >= 223.0F && r.nextInt(20) == 0) {
                morph(x, y, z, Voxels.MERCURY);
                return true;
            }
            // Salt water attacks the alloy: mercury back, with sodium and hydrogen (chance 0.01).
            if (near(x, y, z, Voxels.SALTWATER) && r.nextInt(100) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.SALTWATER);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SODIUM, AMBIENT);
                    int e = randomNeighbour(x, y, z, 0);
                    if (e >= 0) put(x + DX[e], y + DY[e], z + DZ[e], Voxels.HYDROGEN, AMBIENT);
                    morph(x, y, z, Voxels.MERCURY);
                    return true;
                }
            }
        }
        // Glass absorbs radiation into rad glass, consuming the rad steam it soaked up
        // (Sandboxels: glass + rad_steam, elem1 rad_glass, elem2 null, chance 0.33).
        if (id == Voxels.GLASS && near(x, y, z, Voxels.RAD_STEAM) && r.nextInt(3) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.RAD_STEAM);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.RAD_GLASS);
            return true;
        }
        if (id == Voxels.GLASS && near(x, y, z, Voxels.URANIUM) && r.nextInt(100) == 0) {
            morph(x, y, z, Voxels.RAD_GLASS);
            return true;
        }
        if (id == Voxels.RAD_GLASS) {
            if (temp(x, y, z) >= 1500.0F) {
                morph(x, y, z, Voxels.MOLTEN_QUARTZ);
                return true;
            }
            if (r.nextInt(60) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    // Stay inside this field. Emitting into empty space would create new voxel
                    // blocks (each one costs real memory) and let the source grow without bound.
                    if (nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn) {
                        put(nx, ny, nz, Voxels.RAD_STEAM, 140.0F);
                        return true;
                    }
                }
            }
        }

        /* ---- periodic-table chemistry: family behaviour of the real elements ---- */
        // Caesium and francium tear water apart instantly; francium is the most violent alkali metal.
        if (id == Voxels.CESIUM || id == Voxels.FRANCIUM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(id == Voxels.FRANCIUM ? 2 : 3) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 240.0F);
                put(x, y, z, 0, AMBIENT);
                putProductNear(x, y, z, Voxels.HYDROGEN, 200.0F);
                addPressure(x, y, z, 14.0F);
                if (id == Voxels.FRANCIUM || r.nextBoolean()) {
                    explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
                }
                return true;
            }
        }
        // Strontium, barium and radium fizz in water like calcium; radium is the most energetic.
        if (id == Voxels.STRONTIUM || id == Voxels.BARIUM || id == Voxels.RADIUM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(id == Voxels.RADIUM ? 6 : 8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 150.0F);
                put(x, y, z, 0, AMBIENT);
                addAirHeat(x, y, z, 60.0F);
                return true;
            }
        }
        // Beryllium ignores cold water but strips oxygen from steam.
        if (id == Voxels.BERYLLIUM && near(x, y, z, Voxels.STEAM) && r.nextInt(15) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.STEAM);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 150.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Fluorine is the most aggressive halogen: it rips water into oxygen and burns with hydrogen.
        if (id == Voxels.FLUORINE) {
            int dw = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (dw >= 0 && r.nextInt(3) == 0) {
                put(x + DX[dw], y + DY[dw], z + DZ[dw], Voxels.OXYGEN, 120.0F);
                put(x, y, z, 0, AMBIENT);
                addAirHeat(x, y, z, 140.0F);
                return true;
            }
            int dh = randomNeighbour(x, y, z, Voxels.HYDROGEN);
            if (dh >= 0 && r.nextInt(4) == 0) {
                put(x + DX[dh], y + DY[dh], z + DZ[dh], Voxels.FLAME, 900.0F);
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }
        // Bromine is volatile and corrosive: heat drives it off as toxic vapour, alkali metals fix it as salt.
        if (id == Voxels.BROMINE) {
            if (temp(x, y, z) >= 60.0F && r.nextInt(6) == 0) {
                morph(x, y, z, Voxels.POISON_GAS);
                return true;
            }
            int d = randomNeighbourAny(x, y, z, Voxels.SODIUM, Voxels.POTASSIUM);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.SALT, 180.0F);
                putProductNear(x, y, z, Voxels.FLAME, 400.0F);
                return true;
            }
        }
        /* ---- batch 2 (user list): sparkler metals, solution colours, food, devices ---- */
        // Cerium (ferrocerium flints): showers sparks when hot or struck against flame, slowly oxidising.
        if (id == Voxels.CERIUM && (near(x, y, z, Voxels.FLAME) || temp(x, y, z) > 350.0F) && r.nextInt(6) == 0) {
            putProductNear(x, y, z, Voxels.SPRK, 700.0F);
            if (r.nextInt(40) == 0) morph(x, y, z, Voxels.RUST_POWDER); // ceria proxy
            addPressure(x, y, z, 1.0F);
            return true;
        }
        // Samarium ignites and burns fiercely once hot.
        if (id == Voxels.SAMARIUM && temp(x, y, z) > 450.0F && r.nextInt(8) == 0) {
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 1000.0F);
            return true;
        }
        // Tellurium burns with a blue flame (its oxide fume rule above still applies in oxygen).
        if (id == Voxels.TELLURIUM && near(x, y, z, Voxels.FLAME) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.FLAME);
            setTint(x, y, z, 0x3A6AFF);
            setTemp(x, y, z, 800.0F);
            return true;
        }
        // Zirconium strips oxygen from steam at high heat: zirconia + hydrogen (the accident chemistry).
        if (id == Voxels.ZIRCONIUM && temp(x, y, z) > 700.0F && near(x, y, z, Voxels.STEAM) && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.STEAM);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 500.0F);
                morph(x, y, z, Voxels.RUST_POWDER); // zirconia proxy
                addPressure(x, y, z, 4.0F);
                return true;
            }
        }
        // Bromine flashes on aluminium foil: violent surface attack with sparks and fire.
        if (id == Voxels.BROMINE && near(x, y, z, Voxels.ALUMINUM) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.ALUMINUM);
            if (d >= 0) {
                put(x, y, z, Voxels.FLAME, 900.0F);
                setTemp(x + DX[d], y + DY[d], z + DZ[d],
                        Math.min(900.0F, temp(x + DX[d], y + DY[d], z + DZ[d]) + 250.0F));
                putProductNear(x, y, z, Voxels.SPRK, 800.0F);
                return true;
            }
        }
        // Platinum catalyses hydrogen oxidation: H2 ignites at the metal surface, Pt unconsumed.
        if (id == Voxels.PLATINUM && near(x, y, z, Voxels.HYDROGEN) && r.nextInt(10) == 0) {
            putProductNear(x, y, z, Voxels.FLAME, 600.0F);
            return true;
        }
        // Tantalum anodising: the oxide film takes interference colours from the applied potential.
        if (id == Voxels.TANTALUM && r.nextInt(20) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.ELECTRON, Voxels.BTRY);
            if (d >= 0) {
                int[] rc = {0x8A5CFF, 0x3A7BFF, 0x2AD8C8, 0x43D95A, 0xFFC93A, 0xFF7A3A, 0xFF3A6A};
                setTint(x, y, z, rc[r.nextInt(rc.length)]);
                return true;
            }
        }
        // Permanganate chameleon + cobalt ink: solids tint their water (purple / pink-blue by heat).
        if ((id == Voxels.MANGANESE || id == Voxels.COBALT) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                setTint(x + DX[d], y + DY[d], z + DZ[d],
                        id == Voxels.MANGANESE ? 0x9B30C9 : (temp(x, y, z) > 50.0F ? 0x2A5AD8 : 0xE88BB0));
                return true;
            }
        }
        // Acid bleaches the purple permanganate solution colourless.
        if (id == Voxels.WATER_ELEMENT && tintAt(x, y, z) != 0
                && near(x, y, z, Voxels.ACID) && r.nextInt(8) == 0) {
            setTint(x, y, z, 0);
            return true;
        }
        // Iodine clock, simplified: peroxide liberates iodine from iodide; iodine stains water deep blue.
        if (id == Voxels.HYDROGEN_PEROXIDE && near(x, y, z, Voxels.IODIDE) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.IODINE);
            return true;
        }
        if (id == Voxels.IODINE && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(24) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                setTint(x + DX[d], y + DY[d], z + DZ[d], 0x23235E);
                return true;
            }
        }
        // Golden rain: lead + iodine shimmering crystals in water (tint signature).
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.LEAD) && near(x, y, z, Voxels.IODINE)
                && r.nextInt(24) == 0) {
            setTint(x, y, z, 0xFFC93A);
            return true;
        }
        // Silver cleaning, reversed: aluminium in soda lifts tarnish back to bright metal.
        if (id == Voxels.SILVER && tintAt(x, y, z) != 0
                && near(x, y, z, Voxels.ALUMINUM)
                && (near(x, y, z, Voxels.SALTWATER) || near(x, y, z, Voxels.BAKING_SODA))
                && r.nextInt(10) == 0) {
            setTint(x, y, z, 0xF2F2F5);
            return true;
        }
        // Quench contrast: hot soda glass shatters to cullet in water; borosilicate cullet (BGLA)
        // shrugs off the same quench (no cracking rule - it only fuses back under heat/pressure).
        if (id == Voxels.GLASS && temp(x, y, z) > 550.0F && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(6) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 140.0F);
                morph(x, y, z, Voxels.BGLA);
                return true;
            }
        }
        // Frost ferns: vapour condensing on freezing glass tracery (tint signature).
        if (id == Voxels.GLASS && temp(x, y, z) < 0.0F && near(x, y, z, Voxels.STEAM) && r.nextInt(30) == 0) {
            setTint(x, y, z, 0xEAF6FF);
            return true;
        }
        // Lichtenberg figures: a discharge tree freezes white into glass.
        if (id == Voxels.GLASS && tintAt(x, y, z) == 0 && r.nextInt(16) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.LIGH, Voxels.ELECTRON);
            if (d >= 0) {
                setTint(x, y, z, 0xFFFFFF);
                return true;
            }
        }
        // Sparkler wire: a steel wire coated in pyrotechnic composition showers sparks.
        if (id == Voxels.IRON && near(x, y, z, Voxels.FIREWORKS_POWDER) && near(x, y, z, Voxels.FLAME)
                && r.nextInt(6) == 0) {
            putProductNear(x, y, z, Voxels.SPRK, 800.0F);
            int d = randomNeighbour(x, y, z, Voxels.FIREWORKS_POWDER);
            if (d >= 0 && r.nextInt(3) == 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            return true;
        }
        // Silicon junction LED: a powered P-N junction lights (morph to glowstone at the junction).
        if (id == Voxels.P_TYPE_SILICON && near(x, y, z, Voxels.N_TYPE_SILICON) && r.nextInt(12) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.ELECTRON, Voxels.BTRY, Voxels.REDSTONE, Voxels.PROTON);
            if (d >= 0) {
                morph(x, y, z, Voxels.GLOWSTONE);
                return true;
            }
        }
        // Daniell cell: Zn | CuSO4 | Cu is a live cell - it sheds current sparks while assembled.
        if (id == Voxels.COPPER_SULFATE && near(x, y, z, Voxels.ZINC) && near(x, y, z, Voxels.COPPER)
                && r.nextInt(20) == 0) {
            putProductNear(x, y, z, Voxels.SPRK, 150.0F);
            return true;
        }
        // Electric fish discharge near metal in water.
        if (id == Voxels.FISH && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(50) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.COPPER, Voxels.IRON);
            if (d >= 0) {
                putProductNear(x, y, z, Voxels.SPRK, 300.0F);
                addPressure(x, y, z, 2.0F);
                return true;
            }
        }
        // Molten-wax lava lamp: hot blobs rise through water, cooled blobs sink back.
        if (id == Voxels.MWAX && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(3) == 0) {
            float wt = temp(x, y, z);
            if (wt > 55.0F && get(x, y + 1, z) == 0) { swap(x, y, z, x, y + 1, z); return true; }
            if (wt < 42.0F && get(x, y - 1, z) == 0) { swap(x, y, z, x, y - 1, z); return true; }
        }
        // Leidenfrost dance: a water droplet skates on its vapour cushion over liquid nitrogen.
        if (id == Voxels.WATER_ELEMENT && get(x, y - 1, z) == Voxels.LN2 && r.nextInt(3) == 0) {
            int h = r.nextInt(4);
            int nx = x + HX[h], nz = z + HZ[h];
            if (get(nx, y, nz) == 0) {
                swap(x, y, z, nx, y, nz);
                if (r.nextInt(6) == 0) putProductNear(x, y, z, Voxels.NITROGEN, -100.0F);
                return true;
            }
        }
        // Ferrofluid spikes: near a field source the liquid climbs into peaks.
        if (id == Voxels.FERROFLUID && r.nextInt(4) == 0 && get(x, y + 1, z) == 0) {
            for (int d = 0; d < 6; d++) {
                if (Voxels.isMagnetSource(nget(x, y, z, d))) {
                    swap(x, y, z, x, y + 1, z);
                    return true;
                }
            }
        }
        // Food: Maillard browning then charring for bread and meats; ceviche sets egg white;
        // acid curdles milk.
        if ((id == Voxels.BREAD || id == Voxels.BEEF || id == Voxels.PORK || id == Voxels.CHICKEN)
                && temp(x, y, z) > 150.0F && r.nextInt(20) == 0) {
            if (temp(x, y, z) > 240.0F) morph(x, y, z, Voxels.COAL_DUST);
            else setTint(x, y, z, 0x8A5A28);
            return true;
        }
        if (id == Voxels.EGG && near(x, y, z, Voxels.ACID) && r.nextInt(60) == 0) {
            morph(x, y, z, Voxels.SNOW); // acid-denatured white (ceviche)
            return true;
        }
        if (id == Voxels.MILK && near(x, y, z, Voxels.ACID) && r.nextInt(60) == 0) {
            morph(x, y, z, Voxels.GOO_SLIME); // curdled
            return true;
        }
        /* ---- valence bonding: ionic combination by outright electron transfer ---- */
        // An electropositive metal (valence 1-2, low EN: it donates its valence electrons)
        // meets a halogen (valence 1, takes one): when the Pauling gap says ionic, the pair
        // locks into a salt lattice and the bond enthalpy (Pauling estimate) comes out as
        // heat. Covalent pairs (small gap) just touch - no transfer, no salt.
        if ((id == Voxels.SODIUM || id == Voxels.POTASSIUM || id == Voxels.LITHIUM
                || id == Voxels.RUBIDIUM || id == Voxels.CESIUM
                || id == Voxels.CALCIUM || id == Voxels.MAGNESIUM) && r.nextInt(10) == 0) {
            for (int d = 0; d < 6; d++) {
                int nid = nget(x, y, z, d);
                if ((nid == Voxels.CHLORINE || nid == Voxels.BROMINE || nid == Voxels.FLUORINE
                        || nid == Voxels.IODINE) && Voxels.bondType(id, nid) == Voxels.BOND_IONIC) {
                    // Valence ratio: the metal donates valence(id) electrons and a halogen
                    // takes exactly one, so Mg (2) needs two halogens (MgCl2) while Na needs
                    // one. Insufficient halogen at this site means no salt yet.
                    int need = Math.max(1, Math.min(4, Voxels.valenceOf(id)));
                    if (count(x, y, z, nid) < need) continue;
                    int left = need;
                    for (int k = 0; k < 6 && left > 0; k++) {
                        if (nget(x, y, z, k) == nid) { put(x + DX[k], y + DY[k], z + DZ[k], 0, AMBIENT); left--; }
                    }
                    morph(x, y, z, Voxels.SALT);
                    setTemp(x, y, z, Math.min(1000.0F, 250.0F + Voxels.bondEnergyKJ(id, nid) / 8.0F));
                    if (r.nextInt(3) == 0) putProductNear(x, y, z, Voxels.SPRK, 400.0F);
                    return true;
                }
            }
        }
        // Halogen displacement by electronegativity: the stronger oxidiser takes the electron
        // from the weaker halide - Cl2 + iodide -> chloride salt + free iodine.
        if (id == Voxels.CHLORINE && near(x, y, z, Voxels.IODIDE) && r.nextInt(15) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.IODIDE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.IODINE, AMBIENT);
                morph(x, y, z, Voxels.SALT);
                return true;
            }
        }
        // Briggs-Rauscher oscillator as a cyclic activator-inhibitor CA on the solution:
        // colourless -> blue -> amber -> colourless. A cell adopts the NEXT state when a
        // neighbour already holds it, so fronts travel and curl into spirals instead of every
        // voxel cycling on its own timer. Rare spontaneous excitation seeds fresh waves.
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.HYDROGEN_PEROXIDE)
                && near(x, y, z, Voxels.IODINE) && near(x, y, z, Voxels.MANGANESE)
                && r.nextInt(6) == 0) {
            int cur = tintAt(x, y, z);
            int next = cur == 0 ? 0x23235E : cur == 0x23235E ? 0xD88A20 : 0;
            for (int k = 0; k < 4; k++) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) == Voxels.WATER_ELEMENT && tintAt(nx, ny, nz) == next) {
                    setTint(x, y, z, next);
                    return true;
                }
            }
            if (cur == 0 && r.nextInt(10) == 0) setTint(x, y, z, 0x23235E);
            return true;
        }
        // Luminol: peroxide + blood (iron catalyst) gives cold blue light - glow motes at
        // ambient temperature, zero heat - and the blood itself fluoresces blue.
        if (id == Voxels.HYDROGEN_PEROXIDE && near(x, y, z, Voxels.BLOOD) && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.BLOOD);
            if (d >= 0) {
                setTint(x + DX[d], y + DY[d], z + DZ[d], 0x3A6AFF);
                putProductNear(x, y, z, Voxels.GLOW_MOTE, AMBIENT);
                morph(x, y, z, Voxels.WATER_ELEMENT);
                return true;
            }
        }
        /* ---- qualitative analysis: hydroxide precipitation tests (NaOH = BASE) ---- */
        // Metal salt solution + alkali drops the insoluble coloured hydroxide out. The ppt
        // is the solution voxel morphing solid; the alkali neighbour becomes salt water.
        {
            int ppt = id == Voxels.FERRIC_SULFATE ? Voxels.FERRIC_HYDROXIDE
                    : id == Voxels.ALUMINUM_SULFATE ? Voxels.ALUMINUM_HYDROXIDE
                    : id == Voxels.ZINC_SULFATE ? Voxels.ZINC_HYDROXIDE
                    : id == Voxels.LEAD_NITRATE ? Voxels.LEAD_HYDROXIDE
                    : id == Voxels.COBALT_NITRATE ? Voxels.COBALT_HYDROXIDE
                    : id == Voxels.NICKEL_SULFATE ? Voxels.NICKEL_HYDROXIDE : 0;
            if (ppt != 0 && near(x, y, z, Voxels.BASE) && r.nextInt(8) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.BASE);
                if (d >= 0) {
                    morph(x, y, z, ppt);
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER, AMBIENT);
                    return true;
                }
            }
        }
        // Amphoteric hydroxides redissolve in excess alkali (aluminate / zincate solutions).
        if ((id == Voxels.ALUMINUM_HYDROXIDE || id == Voxels.ZINC_HYDROXIDE)
                && near(x, y, z, Voxels.BASE) && r.nextInt(10) == 0) {
            morph(x, y, z, id == Voxels.ALUMINUM_HYDROXIDE ? Voxels.ALUMINUM_SULFATE : Voxels.ZINC_SULFATE);
            return true;
        }
        // Fe(OH)2 is pale green but air oxidises it to orange-brown Fe(OH)3.
        if (id == Voxels.IRON_II_HYDROXIDE && near(x, y, z, Voxels.OXYGEN) && r.nextInt(30) == 0) {
            morph(x, y, z, Voxels.FERRIC_HYDROXIDE);
            return true;
        }
        /* ---- qualitative analysis: ammonia tests (complex formation) ---- */
        // Dilute ammonia first precipitates copper hydroxide like any alkali...
        if (id == Voxels.COPPER_SULFATE && near(x, y, z, Voxels.AMMONIUM_HYDROXIDE) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.AMMONIUM_HYDROXIDE);
            if (d >= 0) {
                morph(x, y, z, Voxels.COPPER_HYDROXIDE);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, AMBIENT);
                return true;
            }
        }
        // ...but excess ammonia pulls it back down as deep-blue tetraamminecopper(II).
        if (id == Voxels.COPPER_HYDROXIDE && near(x, y, z, Voxels.AMMONIUM_HYDROXIDE) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.AMMONIUM_HYDROXIDE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, AMBIENT);
                morph(x, y, z, Voxels.COPPER_SULFATE);
                setTint(x, y, z, 0x14248A);
                return true;
            }
        }
        // Silver chloride white precipitate dissolves in ammonia (diamminesilver).
        if (id == Voxels.SILVER_CHLORIDE && near(x, y, z, Voxels.AMMONIUM_HYDROXIDE) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.SILVER_NITRATE);
            return true;
        }
        // Zinc hydroxide is soluble in ammonia (tetraamminezinc); aluminium/lead ones are not.
        if (id == Voxels.ZINC_HYDROXIDE && near(x, y, z, Voxels.AMMONIUM_HYDROXIDE) && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.ZINC_SULFATE);
            return true;
        }
        // Nickel ammine deepens to blue-violet in ammonia; cobalt chloride turns blue when warm.
        if (id == Voxels.NICKEL_SULFATE && near(x, y, z, Voxels.AMMONIUM_HYDROXIDE) && r.nextInt(16) == 0) {
            setTint(x, y, z, 0x3A3AA8);
            return true;
        }
        // Cobalt chloride equilibrium: the hydrated hexaaqua ion is pink when cool/dilute; hot
        // and chloride-rich (salt or acid) it shifts to the deep-blue tetrachlorocobaltate ion.
        // (No cyanide element exists in the sim, so the CN- complex rules are deliberately absent.)
        if (id == Voxels.COBALT_NITRATE && r.nextInt(20) == 0) {
            if ((near(x, y, z, Voxels.SALT) || near(x, y, z, Voxels.ACID)) && temp(x, y, z) > 50.0F) {
                setTint(x, y, z, 0x2A5AD8);
                return true;
            }
            if (near(x, y, z, Voxels.WATER_ELEMENT) && temp(x, y, z) < 40.0F) {
                setTint(x, y, z, 0xF08FB8); // dilute/cool: back to pink hexaaqua
                return true;
            }
        }
        // The copper ammine complex dilutes back to pale hexaaqua blue in excess water.
        if (id == Voxels.COPPER_SULFATE && tintAt(x, y, z) == 0x14248A
                && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
            setTint(x, y, z, 0);
            return true;
        }
        // Universal pH indicator: reads acid/base around it and tints itself and touching
        // water (red acid, violet base, green neutral).
        if (id == Voxels.INDICATOR && r.nextInt(6) == 0) {
            // Universal-indicator ramp by how much acid/base surrounds it: strong acid red,
            // weak acid orange, neutral green, weak base blue, strong base violet.
            int acid = count(x, y, z, Voxels.ACID);
            int base = count(x, y, z, Voxels.BASE) + count(x, y, z, Voxels.AMMONIUM_HYDROXIDE);
            int ph = acid > base ? (acid >= 2 ? 0xD82020 : 0xE8703A)
                    : base > acid ? (base >= 2 ? 0x8A2BE2 : 0x3A6AD8)
                    : 0x2FA84F;
            setTint(x, y, z, ph);
            int dw = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (dw >= 0) setTint(x + DX[dw], y + DY[dw], z + DZ[dw], ph);
            return true;
        }
        /* ---- ammonia itself ---- */
        // NH3 gas + acid vapour -> ammonium salt white fume.
        if (id == Voxels.AMMONIA && near(x, y, z, Voxels.ACID) && r.nextInt(8) == 0) {
            morph(x, y, z, Voxels.STEAM);
            setTint(x, y, z, 0xFFFFFF);
            return true;
        }
        // Ammonia dissolves in water to ammonium hydroxide; warming drives it back out.
        if (id == Voxels.AMMONIA && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.AMMONIUM_HYDROXIDE, AMBIENT);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.AMMONIUM_HYDROXIDE && temp(x, y, z) > 50.0F && r.nextInt(20) == 0) {
            putProductNear(x, y, z, Voxels.AMMONIA, 60.0F);
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        // Greek fire: floats on water and keeps burning on it (water cannot smother it);
        // only burial in sand kills it. Throws flame above itself while fuel lasts.
        if (id == Voxels.GREEK_FIRE) {
            if (near(x, y, z, Voxels.SAND_ELEMENT) && !near(x, y, z, Voxels.FLAME) && r.nextInt(16) == 0) {
                morph(x, y, z, Voxels.SMOKE); // smothered in the sand
                return true;
            }
            if (near(x, y, z, Voxels.FLAME) && r.nextInt(4) == 0) {
                if (get(x, y + 1, z) == 0) {
                    put(x, y + 1, z, Voxels.FLAME, 900.0F);
                    setTint(x, y + 1, z, 0x28FF45); // bright green flame, matching flameColor(GREEK_FIRE)
                }
                if (r.nextInt(8) == 0) { morph(x, y, z, Voxels.SMOKE); return true; } // fuel burned away
                return true;
            }
            if (near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(30) == 0) {
                putProductNear(x, y, z, Voxels.STEAM, 120.0F); // interface boils away; the fire persists
            }
        }
        /* ---- compounds meeting lava: real thermal chemistry, not one generic fume ---- */
        // Each class gets its honest high-temperature outcome. Water-bearing solids boil
        // out their water (steam) before dissolving into the melt; sulfate and nitrate
        // salts decompose to their genuinely acidic/brown fumes; ammonia oxidises; the
        // rest simply melt into the lava.
        if (near(x, y, z, Voxels.LAVA_ELEMENT) && r.nextInt(6) == 0) {
            if (id == Voxels.COPPER_SULFATE || id == Voxels.IRON_SULFATE || id == Voxels.ZINC_SULFATE
                    || id == Voxels.ALUMINUM_SULFATE || id == Voxels.NICKEL_SULFATE
                    || id == Voxels.FERRIC_SULFATE) {
                // Metal sulfates decompose above ~600C to the oxide + SO2/SO3: real fumes.
                putProductNear(x, y, z, Voxels.POISON_GAS, 500.0F);
                morph(x, y, z, Voxels.LAVA_ELEMENT);
                return true;
            }
            if (id == Voxels.LEAD_NITRATE || id == Voxels.COBALT_NITRATE) {
                // Nitrates decompose to the oxide + NO2 (brown fumes).
                putProductNear(x, y, z, Voxels.NITROGEN_DIOXIDE, 450.0F);
                morph(x, y, z, Voxels.LAVA_ELEMENT);
                return true;
            }
            if (id == Voxels.AMMONIA || id == Voxels.AMMONIUM_HYDROXIDE) {
                // Ammonia oxidises at red heat: 4 NH3 + 5 O2 -> 4 NO + 6 H2O (NO2 in air).
                putProductNear(x, y, z, Voxels.NITROGEN_DIOXIDE, 350.0F);
                putProductNear(x, y, z, Voxels.STEAM, 300.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
            if (id == Voxels.ALUMINUM_HYDROXIDE) {
                putProductNear(x, y, z, Voxels.STEAM, 350.0F);
                morph(x, y, z, Voxels.ALUMINA); // 2 Al(OH)3 -> Al2O3 + 3 H2O (exact oxide)
                return true;
            }
            if (id == Voxels.FERRIC_HYDROXIDE || id == Voxels.IRON_II_HYDROXIDE) {
                putProductNear(x, y, z, Voxels.STEAM, 350.0F);
                morph(x, y, z, Voxels.RUST_POWDER); // -> Fe2O3
                return true;
            }
            if (id == Voxels.COPPER_HYDROXIDE || id == Voxels.ZINC_HYDROXIDE
                    || id == Voxels.LEAD_HYDROXIDE || id == Voxels.COBALT_HYDROXIDE
                    || id == Voxels.NICKEL_HYDROXIDE) {
                putProductNear(x, y, z, Voxels.STEAM, 350.0F);
                morph(x, y, z, Voxels.LAVA_ELEMENT); // oxide dissolves into the melt
                return true;
            }
            if (id == Voxels.INDICATOR) {
                putProductNear(x, y, z, Voxels.SMOKE, 300.0F); // organic dye chars
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Neon lamp: a spark or redstone charge lights the WHOLE blob. The colour cycles
        // through the rainbow (12 hues, 2 shades each chosen per voxel by hash) and spreads
        // to connected neon; neon is permanent, so a charged blob stays lit as a lamp.
        if (id == Voxels.NEON && r.nextInt(3) == 0) {
            boolean charged = near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.REDSTONE)
                    || near(x, y, z, Voxels.BTRY) || near(x, y, z, Voxels.ELECTRON)
                    || near(x, y, z, Voxels.LIGH);
            if (charged) {
                long gt = self.level() != null ? self.level().getGameTime() : 0L;
                int hue = (int) ((gt / 6) % 12); // 12 rainbow hues, shared phase per blob
                int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
                boolean bright = ((h >>> 21) & 1) == 0; // 2 shades of each hue
                int rgb = java.awt.Color.HSBtoRGB(hue / 12.0F, 0.85F, bright ? 1.0F : 0.62F) & 0xFFFFFF;
                if (tintAt(x, y, z) != rgb) setTint(x, y, z, rgb);
                return true;
            }
            int cur = tintAt(x, y, z);
            if (cur != 0) {
                int d = randomNeighbour(x, y, z, Voxels.NEON);
                if (d >= 0 && tintAt(x + DX[d], y + DY[d], z + DZ[d]) != cur) {
                    setTint(x + DX[d], y + DY[d], z + DZ[d], cur); // whole blob shares the colour
                    return true;
                }
            }
        }
        // Glow stick: peroxide oxidises a fluorescent dye - chemiluminescence, cold light
        // (glow motes at ambient temperature, no heat released).
        if (id == Voxels.HYDROGEN_PEROXIDE && near(x, y, z, Voxels.DYE) && r.nextInt(12) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.DYE);
            if (d >= 0) {
                putProductNear(x, y, z, Voxels.GLOW_MOTE, AMBIENT);
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.WATER_ELEMENT);
                return true;
            }
        }
        // Elephant toothpaste: iodide (or blood) catalysts erupt peroxide into hot foam.
        if (id == Voxels.HYDROGEN_PEROXIDE && near(x, y, z, Voxels.IODIDE) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.IODIDE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FOAM, 60.0F);
                putProductNear(x, y, z, Voxels.OXYGEN, 50.0F);
                morph(x, y, z, Voxels.WATER_ELEMENT);
                addAirHeat(x, y, z, 40.0F);
                return true;
            }
        }
        // Chromium colours by oxidation state: Cr3+ green, Cr6+ yellow/orange, and the
        // violet Cr2+ seen in reducing solution - one tint step per oxidation event.
        if (id == Voxels.CHROMIUM && near(x, y, z, Voxels.OXYGEN)
                && temp(x, y, z) > 200.0F && r.nextInt(10) == 0) {
            int cur = tintAt(x, y, z);
            setTint(x, y, z, cur == 0x3AB03A ? 0xE8C020 : cur == 0xE8C020 ? 0xE87820
                    : cur == 0xE87820 ? 0x8A40C8 : 0x3AB03A);
            return true;
        }
        // Vanadium rainbow: each further oxidation state tints the voxel one step along
        // yellow -> green -> blue -> violet (V2+ to V5+ in acidic solution).
        if (id == Voxels.VANADIUM && near(x, y, z, Voxels.OXYGEN)
                && temp(x, y, z) > 200.0F && r.nextInt(10) == 0) {
            int cur = tintAt(x, y, z);
            int next = cur == 0xE8E040 ? 0x40C840 : cur == 0x40C840 ? 0x4060E8
                    : cur == 0x4060E8 ? 0x9A40E8 : 0xE8E040;
            setTint(x, y, z, next);
            return true;
        }
        // Dancing raisins: a grain in carbonated water catches CO2 bubbles and floats up;
        // out of the fizz the bubbles pop and ordinary falling brings it back - the dance
        // needs no extra state, just buoyancy while bubbly.
        if (id == Voxels.SUGAR && r.nextInt(4) == 0 && near(x, y, z, Voxels.BUBBLE_WATER)
                && get(x, y + 1, z) == 0) {
            swap(x, y, z, x, y + 1, z);
            return true;
        }
        // Extreme heat melts every element added from Sandboxels onwards (append-only id range):
        // solids run into lava, energetic gases ionise into plasma. Existing elements keep their
        // own hand-written thermal rules.
        if (id >= Voxels.DIRTY_WATER) {
            float heat = temp(x, y, z);
            if (heat >= 1500.0F) {
                Voxels.K hk = Voxels.kind(id);
                if ((hk == Voxels.K.STATIC || hk == Voxels.K.POWDER)
                        && !Voxels.isWall(id) && !PortalManager.isPortal(id) && !isGravSource(id)) {
                    morph(x, y, z, Voxels.LAVA_ELEMENT);
                    return true;
                }
            }
            if (heat >= 3000.0F && Voxels.kind(id) == Voxels.K.GAS && r.nextInt(8) == 0) {
                morph(x, y, z, Voxels.PLASMA);
                return true;
            }
        }
        return false;
    }

    /**
     * Family chemistry for the periodic-table elements, derived from the real periodic families.
     * Runs only for elements at or above the first Sandboxels id, so the hand-tuned rules for the
     * original palette are untouched.
     */
    /** Foodstuffs that char over a flame. */
    private static boolean isFoodVoxel(int id) {
        return id == Voxels.BEEF || id == Voxels.BREAD || id == Voxels.EGG || id == Voxels.HONEY
                || id == Voxels.MILK || id == Voxels.APPLE || id == Voxels.CARROT || id == Voxels.POTATO
                || id == Voxels.WHEAT || id == Voxels.PORK || id == Voxels.CHICKEN || id == Voxels.YEST
                || id == Voxels.SUGAR || id == Voxels.VINEGAR;
    }

    private boolean periodicLaws(int id, int x, int y, int z) {
        if (id < Voxels.DIRTY_WATER) return false;
        int fam = Voxels.family(id);
        if (fam == 0) return false;
        // Alkali and alkaline-earth metals split water into hydrogen, releasing heat.
        if (fam <= 2 && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(fam == 1 ? 6 : 12) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 150.0F);
                put(x, y, z, 0, AMBIENT);
                addAirHeat(x, y, z, 50.0F);
                return true;
            }
        }
        // Metals dissolve in acid, giving off hydrogen.
        if ((fam <= 4 || fam == 9 || fam == 10) && near(x, y, z, Voxels.ACID) && r.nextInt(120) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 120.0F);
                put(x, y, z, 0, AMBIENT);
                addAirHeat(x, y, z, 30.0F);
                return true;
            }
        }
        // Halogens attack metals, forming a salt with a hot flash.
        if (fam == 7 && r.nextInt(12) == 0) {
            for (int d = 0; d < 6; d++) {
                int nf = Voxels.family(nget(x, y, z, d));
                if (nf >= 1 && nf <= 4) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALT, 400.0F);
                    put(x, y, z, 0, AMBIENT);
                    addAirHeat(x, y, z, 60.0F);
                    return true;
                }
            }
        }
        // Halogens and hydrogen burn together into a hot flare.
        if (fam == 7 && near(x, y, z, Voxels.HYDROGEN) && r.nextInt(12) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.HYDROGEN);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 800.0F);
                return true;
            }
        }
        // Metals and metalloids oxidise in hot oxygen: the oxygen is consumed and heat released.
        if ((fam <= 5 || fam == 9 || fam == 10) && temp(x, y, z) >= 300.0F
                && near(x, y, z, Voxels.OXYGEN) && r.nextInt(30) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                addAirHeat(x, y, z, 90.0F);
                return true;
            }
        }
        // Nitrogen burns in oxygen under a spark into brown nitrogen dioxide.
        if (id == Voxels.NITROGEN && near(x, y, z, Voxels.OXYGEN)
                && (near(x, y, z, Voxels.SPRK) || temp(x, y, z) >= 800.0F) && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.NITROGEN_DIOXIDE);
                return true;
            }
        }
        // Selenium, tellurium and arsenic give off toxic fumes when oxidised.
        if ((id == Voxels.SELENIUM || id == Voxels.TELLURIUM || id == Voxels.ARSENIC)
                && near(x, y, z, Voxels.OXYGEN) && temp(x, y, z) >= 300.0F && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS, 400.0F);
                return true;
            }
        }
        // Excited noble gases emit light (their discharge spectra) without being consumed.
        if (fam == 8 && r.nextInt(40) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.ELECTRON, Voxels.LIGH, Voxels.PLASMA);
            if (d >= 0) {
                int e = randomNeighbour(x, y, z, 0);
                if (e >= 0) put(x + DX[e], y + DY[e], z + DZ[e], Voxels.PHOTON, 200.0F);
                return true;
            }
        }
        // Radon is radioactive: it slowly decays into polonium, releasing helium.
        if (id == Voxels.RADON && r.nextInt(2000) == 0) {
            morph(x, y, z, Voxels.POLONIUM);
            putProductNear(x, y, z, Voxels.HELIUM, 100.0F);
            return true;
        }
        // Neon lamps: nearby electricity is wattage. The tube accumulates charge and, once it
        // strikes, it settles on one colour and keeps it (the tint is saved and moves with it).
        if (id == Voxels.NEON) {
            int at = idxI(x, y, z);
            if (self.tint()[at] == 0) {
                int source = 0;
                for (int d = 0; d < 6; d++) {
                    int nid = nget(x, y, z, d);
                    if (nid == Voxels.SPRK || nid == Voxels.ELECTRON || nid == Voxels.LIGH
                            || nid == Voxels.BTRY || nid == Voxels.REDSTONE || nid == Voxels.WIFI) {
                        source = nid;
                        break;
                    }
                }
                if (source != 0) {
                    int charge = (self.charge()[at] & 0xFF) + 1;
                    self.charge()[at] = (byte) Math.min(255, charge);
                    if (charge >= 8) {
                        int color = source == Voxels.ELECTRON ? 0x5A9CFF
                                : source == Voxels.LIGH ? 0xFFE09A
                                : source == Voxels.BTRY ? 0xFF5AC8
                                : source == Voxels.REDSTONE ? 0xFF3A3A
                                : source == Voxels.WIFI ? 0x6AFF8A
                                : 0xFF6A3C;
                        setTint(x, y, z, color);
                        self.charge()[at] = 0;
                        busy = true;
                        return true;
                    }
                } else if ((self.charge()[at] & 0xFF) > 0 && r.nextInt(4) == 0) {
                    self.charge()[at] = (byte) ((self.charge()[at] & 0xFF) - 1); // leaks without power
                }
            }
        }
        // Helium is buoyant enough to lift whatever rests on it: a rising bubble shoves the voxel
        // above one cell upward instead of being blocked by it.
        if (id == Voxels.HELIUM && r.nextInt(8) == 0) {
            int above = get(x, y + 1, z);
            if (above > 0 && Voxels.kind(above) != Voxels.K.GAS && !Voxels.isWall(above)
                    && !isGravSource(above) && !PortalManager.isPortal(above)
                    && get(x, y + 2, z) == 0) {
                float liftedTemp = temp(x, y + 1, z);
                put(x, y + 2, z, above, liftedTemp);
                put(x, y + 1, z, Voxels.HELIUM, temp(x, y, z));
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Game feature: argon is a shielding gas, so it reverses rust back into iron.
        if (id == Voxels.ARGON && near(x, y, z, Voxels.RUST_POWDER) && r.nextInt(6) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.RUST_POWDER);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.IRON, AMBIENT);
                return true;
            }
        }
        // Coloured fire: metal vapour tints a flame with its flame-test colour (any of the
        // metals in Voxels.flameColor, not just Cu/Na/K). Spawn-time inheritance covers flames
        // created from burning metal; this covers pre-existing flames beside static metals.
        if (id == Voxels.FLAME && r.nextInt(3) == 0) {
            int color = 0;
            for (int d = 0; d < 6 && color == 0; d++) {
                int nid = nget(x, y, z, d);
                if (nid > 0) color = saltFlameColor(nid); // salt on the wire = its metal's emission
                if (color == 0 && nid > 0) color = Voxels.flameColor(nid);
            }
            if (color != 0) {
                int at = idxI(x, y, z);
                if (VoxelBlockEntity.tintRgb(self.tint()[at]) != color) {
                    setTint(x, y, z, color);
                    busy = true;
                }
            }
        }

        /* ---- classic demonstration chemistry (compound batch) ---- */
        // Elephant toothpaste: iodide catalyses peroxide into oxygen; soap turns the burst into
        // foam. The iodide is a catalyst and is deliberately never consumed.
        if (id == Voxels.HYDROGEN_PEROXIDE && near(x, y, z, Voxels.IODIDE) && r.nextInt(4) == 0) {
            if (near(x, y, z, Voxels.SOAP)) {
                put(x, y, z, Voxels.FOAM, 60.0F);
                putProductNear(x, y, z, Voxels.OXYGEN, 60.0F);
                addAirHeat(x, y, z, 40.0F);
            } else {
                put(x, y, z, Voxels.WATER_ELEMENT, 40.0F);
                putProductNear(x, y, z, Voxels.OXYGEN, 40.0F);
                addAirHeat(x, y, z, 20.0F);
            }
            return true;
        }
        // Peroxide also decomposes on its own when hot.
        if (id == Voxels.HYDROGEN_PEROXIDE && temp(x, y, z) >= 80.0F && r.nextInt(6) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            putProductNear(x, y, z, Voxels.OXYGEN, 60.0F);
            return true;
        }
        // Foam is unstable froth: it collapses back into water.
        if (id == Voxels.FOAM && r.nextInt(200) == 0) {
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }
        // Carbon snake: sulfuric acid dehydrates sugar into a growing carbon column, steam,
        // choking gas and heat.
        if (id == Voxels.SUGAR && near(x, y, z, Voxels.SULFURIC_ACID) && r.nextInt(4) == 0) {
            put(x, y, z, Voxels.CARBON, 350.0F);
            putProductNear(x, y, z, Voxels.STEAM, 300.0F);
            putProductNear(x, y, z, Voxels.POISON_GAS, 250.0F);
            addAirHeat(x, y, z, 150.0F);
            return true;
        }
        // Copper + nitric acid: blue-green nitrate solution, brown fumes and heat.
        if (id == Voxels.COPPER && near(x, y, z, Voxels.NITRIC_ACID) && r.nextInt(10) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.NITRIC_ACID);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.NITROGEN_DIOXIDE, 250.0F);
                morph(x, y, z, Voxels.COPPER_NITRATE);
                addAirHeat(x, y, z, 120.0F);
                return true;
            }
        }
        // Hot ice: baking soda + vinegar makes sodium acetate solution and CO2.
        if (id == Voxels.BAKING_SODA && near(x, y, z, Voxels.VINEGAR) && r.nextInt(4) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.VINEGAR);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 30.0F);
                put(x, y, z, Voxels.SODIUM_ACETATE, 25.0F);
                addAirHeat(x, y, z, 10.0F);
                return true;
            }
        }
        // Supercooled sodium acetate crystallises on a seed and releases its stored heat.
        if (id == Voxels.SODIUM_ACETATE && temp(x, y, z) <= 25.0F && r.nextInt(40) == 0
                && (near(x, y, z, Voxels.SALT) || near(x, y, z, Voxels.SODIUM_ACETATE_SOLID))) {
            morph(x, y, z, Voxels.SODIUM_ACETATE_SOLID);
            addAirHeat(x, y, z, 80.0F);
            return true;
        }
        // Cornstarch stirred into water makes oobleck: the starch grains swell into a
        // shear-thickening suspension (the water is taken up, not left behind).
        if (id == Voxels.CORNSTARCH && r.nextInt(4) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.OOBLECK);
                return true;
            }
        }

        /* ---- food chemistry ---- */
        // Alchemy: lead held in a gravity well slowly transmutes into gold.
        if (id == Voxels.LEAD && gravHeld(idxI(x, y, z)) && r.nextInt(400) == 0) {
            morph(x, y, z, Voxels.GOLD);
            return true;
        }
        // Fermentation: warm yeast feeds on sugar-rich food, breathing out CO2 and heat.
        // Milk ferments into vinegar (lactic acid stand-in); the others are simply consumed.
        if (id == Voxels.YEST && temp(x, y, z) >= 30.0F && r.nextInt(12) == 0) {
            int d = randomNeighbourAny(x, y, z, Voxels.SUGAR, Voxels.HONEY, Voxels.APPLE, Voxels.MILK);
            if (d >= 0) {
                int eaten = get(x + DX[d], y + DY[d], z + DZ[d]);
                put(x + DX[d], y + DY[d], z + DZ[d], eaten == Voxels.MILK ? Voxels.VINEGAR : 0, AMBIENT);
                putProductNear(x, y, z, Voxels.CO2, 40.0F);
                addAirHeat(x, y, z, 15.0F);
                return true;
            }
        }
        // Lava cooks yolk: raw yolk sets into cooked yolk near lava or at cooking heat.
        if (id == Voxels.YOLK && (near(x, y, z, Voxels.LAVA_ELEMENT) || temp(x, y, z) >= 120.0F)
                && r.nextInt(10) == 0) {
            morph(x, y, z, Voxels.COOKED_YOLK);
            return true;
        }
        // Baking: egg + wheat + water turns into bread when hot.
        if (id == Voxels.EGG && near(x, y, z, Voxels.WHEAT) && near(x, y, z, Voxels.WATER_ELEMENT)
                && temp(x, y, z) >= 90.0F && r.nextInt(8) == 0) {
            int d = randomNeighbour(x, y, z, Voxels.WHEAT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.BREAD);
                return true;
            }
        }
        // Organic food chars when it burns: carbon and steam are left behind.
        if (isFoodVoxel(id) && (near(x, y, z, Voxels.FLAME) || temp(x, y, z) >= 300.0F)
                && r.nextInt(16) == 0) {
            morph(x, y, z, Voxels.CARBON);
            int d = randomNeighbour(x, y, z, 0);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 200.0F);
            return true;
        }
        // Eggs crack from a hard fall or a footstep, leaving yolk. The charge byte counts the
        // cells fallen while there is air below (16 cells = one block).
        if (id == Voxels.EGG) {
            int at = idxI(x, y, z);
            int dropped = self.charge()[at] & 0xFF;
            int below = get(x, y - 1, z);
            if (below == 0) {
                int stepFall = Math.max(1, (int) Math.round(getFallVel(x, y, z)));
                self.charge()[at] = (byte) Math.min(255, dropped + stepFall);
            } else {
                // Fell more than two blocks and landed on something that is not a soft catch.
                boolean caught = below == Voxels.SAND_ELEMENT || Voxels.isGel(below);
                if (dropped > 32 && !caught) {
                    self.charge()[at] = 0;
                    put(x, y, z, Voxels.YOLK, AMBIENT);
                    // Rare: a chicken hatches from the smashed egg.
                    if (r.nextInt(100) == 0 && self.level() instanceof ServerLevel sl) {
                        spawnNamedChicken(sl, x, y, z);
                    }
                    return true;
                }
                self.charge()[at] = 0; // landed safely or was caught: reset the fall counter
            }
            // Stepped on: a player's feet within half a block of this grain.
            if (self.level() instanceof ServerLevel sl) {
                net.minecraft.world.phys.Vec3 centre = self.voxelCenter(x, y, z);
                for (net.minecraft.world.entity.player.Player pl : sl.players()) {
                    double ddx = pl.getX() - centre.x, ddz = pl.getZ() - centre.z;
                    double ddy = pl.getY() - centre.y;
                    if (ddx * ddx + ddz * ddz < 0.25D && ddy > -0.25D && ddy < 0.9D) {
                        put(x, y, z, Voxels.YOLK, AMBIENT);
                        return true;
                    }
                }
            }
        }
        // Wheat + water bakes into bread when hot.
        if (id == Voxels.WHEAT && near(x, y, z, Voxels.WATER_ELEMENT) && temp(x, y, z) >= 90.0F
                && r.nextInt(8) == 0) {
            morph(x, y, z, Voxels.BREAD);
            return true;
        }
        // Carrots take root in dirt and slowly spread through it (bounded patch).
        if (id == Voxels.CARROT && r.nextInt(600) == 0) {
            int patch = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (get(x + dx, y + dy, z + dz) == Voxels.CARROT) patch++;
                    }
                }
            }
            if (patch < 8) {
                int d = randomNeighbour(x, y, z, Voxels.DIRT);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CARROT, AMBIENT);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Fission fragments for a heavy nucleus that just went critical. A real actinide splits
     * asymmetrically into two mid-mass nuclei plus free neutrons, so a detonation seeds lighter
     * elements instead of only fallout. A couple of placements per blast keeps it bounded.
     */
    private void fissionProducts(int id, int x, int y, int z) {
        int zNum = Voxels.atomicNumber(id);
        if (zNum < 90) return;
        int z1 = 28 + r.nextInt(Math.max(1, Math.min(34, zNum - 34)));
        int z2 = zNum - z1;
        for (int k = 0; k < 2; k++) {
            int frag = Voxels.byZ(k == 0 ? z1 : z2);
            if (frag <= 0) continue;
            int d = randomNeighbour(x, y, z, 0);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], frag, 600.0F);
        }
        for (int n = 0; n < 2; n++) {
            int d = randomNeighbour(x, y, z, 0);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.NEUTRON, AMBIENT);
        }
    }

    /**
     * Direct voxel-to-voxel contacts added for the richer reaction set. These run before the older
     * tables so a neighbour is not consumed by a legacy rule first. Every chance and temperature is a
     * config value, and one six-neighbour view is shared with the rest of react().
     */
    private boolean contactReactions(int id, int x, int y, int z) {
        float t = temp(x, y, z);

        // Steam loses its heat to ice, rime, dry ice and chilled glass, then condenses as clean water.
        if (id == Voxels.STEAM
                && r.nextFloat() < PowderConfig.CONTACT_CONDENSE_CHANCE.get().floatValue()) {
            int d = randomNeighbourAny(x, y, z, Voxels.ICE, Voxels.RIME, Voxels.DRY_ICE, Voxels.GLASS);
            if (d >= 0) {
                put(x, y, z, Voxels.DISTILLED_WATER,
                        Math.min(t, Voxels.baseTemp(Voxels.DISTILLED_WATER)));
                return true;
            }
        }

        // Quenching: hot metal gives its heat to water and flashes it into steam instead of glowing on.
        if (id == Voxels.WATER_ELEMENT
                && r.nextFloat() < PowderConfig.CONTACT_QUENCH_CHANCE.get().floatValue()) {
            int d = randomNeighbourAny(x, y, z, Voxels.IRON, Voxels.COPPER, Voxels.GOLD,
                    Voxels.TIN, Voxels.STEEL, Voxels.TUNGSTEN);
            if (d >= 0) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                float metalTemp = temp(nx, ny, nz);
                float boil = simTuning().waterBoilTemp;
                if (metalTemp > boil) {
                    float cooled = Math.max(Voxels.baseTemp(id),
                            metalTemp - PowderConfig.CONTACT_QUENCH_COOLING.get().floatValue());
                    setTemp(nx, ny, nz, cooled);
                    put(x, y, z, Voxels.STEAM, Math.max(metalTemp, boil));
                    return true;
                }
            }
        }

        // Yeast is a catalyst here: glucose it touches becomes CO2 while the yeast colony remains.
        if ((id == Voxels.YEST || id == Voxels.GLUCOSE)
                && r.nextFloat() < PowderConfig.CONTACT_FERMENT_CHANCE.get().floatValue()) {
            int wanted = id == Voxels.YEST ? Voxels.GLUCOSE : Voxels.YEST;
            int d = randomNeighbourAny(x, y, z, wanted);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, t);
                if (id == Voxels.GLUCOSE) put(x, y, z, Voxels.CO2, t);
                return true;
            }
        }

        // Fungi colonise wood and leaves, leaving dirt behind; mycelium can fruit into mushrooms.
        if ((id == Voxels.MYCELIUM || id == Voxels.MUSHROOM)
                && r.nextFloat() < PowderConfig.CONTACT_DECAY_CHANCE.get().floatValue()) {
            int d = randomNeighbourAny(x, y, z, Voxels.TRUNK, Voxels.WOOD, Voxels.LEAF,
                    Voxels.SAWDUST, Voxels.PLANT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.DIRT, t);
                if (id == Voxels.MYCELIUM) morph(x, y, z, Voxels.MUSHROOM);
                return true;
            }
        }

        // A photon passing through a mineral is refracted into one of the coloured photon voxels.
        if ((id == Voxels.PHOTON || id == Voxels.BLUE_PHOTON || id == Voxels.RED_PHOTON)
                && r.nextFloat() < PowderConfig.CONTACT_PRISM_CHANCE.get().floatValue()) {
            int d = randomNeighbourAny(x, y, z, Voxels.REDSTONE, Voxels.GLOWSTONE, Voxels.GLASS);
            if (d >= 0) {
                int host = nget(x, y, z, d);
                int tinted = host == Voxels.REDSTONE ? Voxels.RED_PHOTON
                        : host == Voxels.GLOWSTONE ? Voxels.PHOTON : Voxels.BLUE_PHOTON;
                if (tinted != id) {
                    morph(x, y, z, tinted);
                } else {
                    putProductNear(x, y, z, tinted, t);
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Chemistry added in 1.1.0. Kept in one place so every new law has a config knob and cannot be
     * accidentally skipped by the older Powder Toy table ordering.
     */
    private boolean modernReactions(int id, int x, int y, int z) {
        float t = temp(x, y, z);
        float p = pressure(x, y, z);

        /* ---- alkali metals against water (Rb is deliberately much more violent) ---- */
        if (id == Voxels.LITHIUM || id == Voxels.RUBIDIUM || id == Voxels.SODIUM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                double mult = id == Voxels.RUBIDIUM
                        ? PowderConfig.RUBIDIUM_REACTION_MULTIPLIER.get()
                        : id == Voxels.SODIUM ? 1.0D : 0.8D;
                double chance = Math.min(1.0D, PowderConfig.ALKALI_WATER_CHANCE.get() * mult);
                if (r.nextFloat() < chance) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 220.0F);
                    if (id == Voxels.RUBIDIUM) {
                        put(x, y, z, 0, AMBIENT);
                        explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
                    } else {
                        putProductNear(x, y, z, Voxels.HYDROGEN, 200.0F);
                        put(x, y, z, id == Voxels.SODIUM ? Voxels.CAUS : Voxels.FLAME, 500.0F);
                        addPressure(x, y, z, 12.0F);
                    }
                    return true;
                }
            }
        }

        /* ---- water conducts electricity; electrons spark electronics and react with NEUT ---- */
        if (id == Voxels.WATER_ELEMENT && near(x, y, z, Voxels.ELECTRON)
                && r.nextFloat() < PowderConfig.SPARK_ELECTRIC_CHANCE.get().floatValue()) {
            putProductNear(x, y, z, Voxels.SPRK, 200.0F);
            return true;
        }
        if (id == Voxels.ELECTRON && (near(x, y, z, Voxels.WATER_ELEMENT)
                || near(x, y, z, Voxels.NEUTRON) || near(x, y, z, Voxels.WIFI)
                || near(x, y, z, Voxels.REDSTONE) || near(x, y, z, Voxels.BROKEN_ELECTRONIC))
                && r.nextFloat() < PowderConfig.SPARK_ELECTRIC_CHANCE.get().floatValue()) {
            put(x, y, z, Voxels.SPRK, 300.0F);
            return true;
        }

        /* ---- requested quick reactions ---- */
        if (id == Voxels.CAUS) {
            int g = -1;
            for (int d = 0; d < 6; d++) { int nid = nget(x,y,z,d); if (nid > 0 && Voxels.kind(nid) == Voxels.K.GAS && nid != Voxels.LIGH && nid != Voxels.THDR) { g = d; break; } }
            if (g >= 0 && r.nextInt(4) == 0) {
                put(x + DX[g], y + DY[g], z + DZ[g], Voxels.FLAME, 700.0F);
                addPressure(x, y, z, 3.0F);
                return true;
            }
        }
        if (id == Voxels.CLST) {
            int wd = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (wd < 0) wd = randomNeighbour(x, y, z, Voxels.DISTILLED_WATER);
            if (wd >= 0 && r.nextInt(6) == 0) {
                put(x, y, z, Voxels.PASTE, 22.0F);
                put(x + DX[wd], y + DY[wd], z + DZ[wd], 0, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.DRY_ICE && near(x, y, z, Voxels.SPRK) && r.nextInt(3) == 0) {
            put(x, y, z, Voxels.CO2, -20.0F);
            addPressure(x, y, z, 6.0F);
            return true;
        }
        if (id == Voxels.STEAM && near(x, y, z, Voxels.OXYGEN) && r.nextInt(20) == 0) {
            int od = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (od >= 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 40.0F);
                put(x + DX[od], y + DY[od], z + DZ[od], 0, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.SALT) {
            int wd = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (wd < 0) wd = randomNeighbour(x, y, z, Voxels.DISTILLED_WATER);
            if (wd >= 0 && r.nextInt(12) == 0) {
                put(x, y, z, 0, AMBIENT);
                put(x + DX[wd], y + DY[wd], z + DZ[wd], Voxels.SALTWATER, temp(x + DX[wd], y + DY[wd], z + DZ[wd]));
                return true;
            }
        }
        if (id == Voxels.BUBBLE_WATER && near(x, y, z, Voxels.LIQUID_OXYGEN) && r.nextInt(4) == 0) {
            int od = randomNeighbour(x, y, z, Voxels.LIQUID_OXYGEN);
            if (od >= 0) {
                put(x + DX[od], y + DY[od], z + DZ[od], Voxels.OXYGEN, -120.0F);
                put(x, y, z, Voxels.WATER_ELEMENT, 20.0F);
                explode(x, y, z, 2, Boom.Kind.WATER_BURST, Voxels.color(Voxels.BUBBLE_WATER));
                return true;
            }
        }

        /* ---- gunpowder detonates from fire or a spark, never from plain water ---- */
        if (id == Voxels.GUNPOWDER && lazFire()
                && r.nextFloat() < PowderConfig.GUNPOWDER_SPARK_CHANCE.get().floatValue()) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 2, Boom.Kind.GUNPOWDER, Voxels.color(Voxels.GUNPOWDER));
            return true;
        }

        /* ---- oxygen family: LOX, ignition and ozone ---- */
        if (id == Voxels.LIQUID_OXYGEN && lazFire()
                && r.nextFloat() < PowderConfig.LIQUID_OXYGEN_CHANCE.get().floatValue()) {
            put(x, y, z, Voxels.OXYGEN, -40.0F);
            putProductNear(x, y, z, Voxels.FLAME, 1200.0F);
            addPressure(x, y, z, 24.0F);
            return true;
        }
        if (id == Voxels.OXYGEN && lazFire()
                && r.nextFloat() < PowderConfig.OXYGEN_IGNITE_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.FLAME);
            setTemp(x, y, z, 900.0F);
            return true;
        }
        // 3 O2 -> 2 O3, driven by an electrical discharge.
        if (id == Voxels.OXYGEN && count(x, y, z, Voxels.OXYGEN) >= 2
                && (near(x, y, z, Voxels.ELECTRON) || near(x, y, z, Voxels.SPRK))
                && r.nextFloat() < PowderConfig.OZONE_FORM_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.OZONE);
            return true;
        }
        // CO2 + H2O ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ H2CO3: warm carbonated water releases its gas again.
        if (id == Voxels.BUBBLE_WATER && t >= PowderConfig.CARBONATION_RELEASE_TEMP.get().floatValue()
                && r.nextFloat() < PowderConfig.CARBONATION_CHANCE.get().floatValue()) {
            putProductNear(x, y, z, Voxels.CO2, 40.0F);
            morph(x, y, z, Voxels.WATER_ELEMENT);
            return true;
        }

        /* ---- pressure-sensitive fuels and blasting gel ---- */
        if (id == Voxels.DIESEL && p >= PowderConfig.DIESEL_IGNITION_PRESSURE.get()
                && t >= Voxels.ignite(Voxels.DIESEL)
                && r.nextFloat() < PowderConfig.NITRO_PRESSURE_CHANCE.get().floatValue()) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }
        if (id == Voxels.NITROGLYCERIN
                && p >= PowderConfig.NITRO_PRESSURE_THRESHOLD.get().floatValue()
                && r.nextFloat() < PowderConfig.NITRO_PRESSURE_CHANCE.get().floatValue()) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
            return true;
        }

        /* ---- isotope / radiation behaviour ---- */
        if (id == Voxels.HEAVY_WATER && near(x, y, z, Voxels.NEUTRON)
                && r.nextFloat() < PowderConfig.D2O_NEUTRON_CHANCE.get().floatValue()) {
            put(x, y, z, 0, AMBIENT);
            putProductNear(x, y, z, Voxels.TRITIUM, 400.0F);
            explode(x, y, z, 3, Boom.Kind.FUSION, Voxels.color(id));
            return true;
        }
        if (id == Voxels.PLUTONIUM && p >= PowderConfig.PLUTONIUM_NEUTRON_PRESSURE.get()
                && r.nextFloat() < PowderConfig.PLUTONIUM_NEUTRON_CHANCE.get().floatValue()) {
            if (r.nextInt(3) == 0) putProductNear(x, y, z, Voxels.NEUTRON, 300.0F);
            setTemp(x, y, z, t + 25.0F);
            return true;
        }
        if (id == Voxels.POLONIUM && r.nextFloat() < PowderConfig.POLONIUM_DECAY_CHANCE.get().floatValue()) {
            if (r.nextInt(3) == 0) putProductNear(x, y, z, Voxels.NEUTRON, 200.0F);
            setTemp(x, y, z, t + 30.0F);
            return true;
        }
        // 4 H -> He: four protons packed hot enough fuse into the noble-gas stand-in.
        if (id == Voxels.PROTON && count(x, y, z, Voxels.PROTON) >= 3
                && t >= PowderConfig.HYDROGEN_FUSION_HEAT.get().floatValue()) {
            morph(x, y, z, Voxels.NOBLE_GAS);
            setTemp(x, y, z, t + 100.0F);
            return true;
        }

        /* ---- exotic matter: grey neutron stage, excess-electron blast, and electronics decay ---- */
        if (id == Voxels.EXOTIC_GRAY) {
            int d = r.nextInt(6);
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            int nid = get(nx, ny, nz);
            if (nid > 0 && nid != Voxels.EXOTIC_GRAY && nid != Voxels.EXOTIC
                    && Voxels.kind(nid) != Voxels.K.STATIC) {
                // Exchange, not copy: morphing grey into the neighbour's id while the neighbour
                // stayed duplicated matter (1 exotic + 1 water -> 2 water). Now the grey state
                // trades places with what it touches - the same "transmutation spreads" feel,
                // with matter conserved (the rules bible: only reactions with real reactants
                // create or destroy matter; VOID is the single deliberate exception).
                morph(x, y, z, nid);
                put(nx, ny, nz, Voxels.EXOTIC_GRAY);
                return true;
            }
        }
        if (id == Voxels.EXOTIC && (count(x, y, z, Voxels.ELECTRON) + count(x, y, z, Voxels.SPRK)) >= 2
                && r.nextFloat() < PowderConfig.EXOTIC_ELECTRON_CHANCE.get().floatValue()) {
            put(x, y, z, 0, AMBIENT);
            explode(x, y, z, 3, Boom.Kind.FUSION, Voxels.color(id));
            return true;
        }
        if (id == Voxels.BROKEN_ELECTRONIC && near(x, y, z, Voxels.SPRK)
                && p >= PowderConfig.WIFI_PRESSURE_THRESHOLD.get().floatValue()) {
            int at = idxI(x, y, z);
            int charge = (self.src()[at] & 0xFF) + 1;
            self.src()[at] = (byte) Math.min(255, charge);
            if (charge >= PowderConfig.BROKEN_ELECTRONIC_EXOTIC_CHARGE.get()) {
                morph(x, y, z, Voxels.EXOTIC);
            }
            return true;
        }

        /* ---- gravitons and the sticky gravity bomb ---- */
        GravTuning gt = gravTuning();
        if (id == Voxels.GRAVITON && gt.enabled
                && r.nextFloat() < Math.min(gt.gravitonChance, gt.gravitonSpeed / 20.0F)
                && gravitonPull(x, y, z)) {
            return true;
        }
        if (id == Voxels.GRAVITY_BOMB) {
            int at = idxI(x, y, z);
            int charge = self.src()[at] & 0xFF;
            if (charge == 0) {
                boolean touched = false;
                for (int d = 0; d < 6; d++) {
                    int nid = nget(x, y, z, d);
                    if (nid > 0 && nid != Voxels.GRAVITY_BOMB && Voxels.kind(nid) != Voxels.K.GAS) {
                        touched = true;
                        break;
                    }
                }
                if (touched && r.nextFloat() < PowderConfig.GRAVITY_BOMB_STICK_CHANCE.get().floatValue()) {
                    self.src()[at] = 1;
                    addPressure(x, y, z, PowderConfig.GRAVITY_BOMB_ARM_PRESSURE.get().floatValue());
                    busy = true;
                    changed = true;
                    return true;
                }
            } else {
                charge++;
                if (charge >= PowderConfig.GRAVITY_BOMB_DELAY_TICKS.get()) {
                    gravityBombPush(x, y, z);
                    put(x, y, z, 0, AMBIENT);
                    return true;
                }
                self.src()[at] = (byte) Math.min(255, charge);
                busy = true;
                changed = true;
                return true;
            }
        }

        /* ---- household / biological chemistry ---- */
        if (id == Voxels.SPONGE) {
            // A hot sponge cannot hold water: it flashes the neighbouring drop to steam instead of
            // quietly absorbing it. The release check runs first so the absorption law cannot steal it.
            if (t >= PowderConfig.SPONGE_RELEASE_TEMP.get().floatValue()
                    && t >= simTuning().waterBoilTemp
                    && r.nextFloat() < PowderConfig.SPONGE_RELEASE_CHANCE.get().floatValue()) {
                int hot = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (hot >= 0) {
                    put(x + DX[hot], y + DY[hot], z + DZ[hot], Voxels.STEAM,
                            Math.max(t, simTuning().waterBoilTemp));
                    return true;
                }
            }
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextFloat() < PowderConfig.SPONGE_ABSORB_CHANCE.get().floatValue()) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                setTemp(x, y, z, t + 1.0F);
                return true;
            }
        }
        if (id == Voxels.SOAP && near(x, y, z, Voxels.VIRUS)
                && r.nextFloat() < PowderConfig.SOAP_VIRUS_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.VIRUS);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.VIRUS && near(x, y, z, Voxels.SOAP)
                && r.nextFloat() < PowderConfig.SOAP_VIRUS_CHANCE.get().floatValue()) {
            morph(x, y, z, Voxels.DIRT);
            return true;
        }
        // Soap is the only cure: everything else a virus touches becomes another virus.
        if (id == Voxels.VIRUS && r.nextFloat() < PowderConfig.VIRUS_EAT_CHANCE.get().floatValue()) {
            int start = r.nextInt(6);
            for (int k = 0; k < 6; k++) {
                int d = (start + k) % 6;
                int victim = nget(x, y, z, d);
                if (virusImmune(victim)) continue;
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.VIRUS, temp(x, y, z));
                return true;
            }
        }

        /* ---- catalysts and synthesis equations ---- */
        if (id == Voxels.PLATINUM && near(x, y, z, Voxels.HYDROGEN) && near(x, y, z, Voxels.OXYGEN)
                && r.nextFloat() < PowderConfig.PLATINUM_CATALYST_CHANCE.get().floatValue()) {
            int h = randomNeighbour(x, y, z, Voxels.HYDROGEN);
            int o = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (h >= 0 && o >= 0) {
                put(x + DX[h], y + DY[h], z + DZ[h], 0, AMBIENT);
                put(x + DX[o], y + DY[o], z + DZ[o], 0, AMBIENT);
                putProductNear(x, y, z, Voxels.WATER_ELEMENT, 300.0F);
                return true;
            }
        }
        if (id == Voxels.THERMITE && t >= PowderConfig.THERMITE_MOLTEN_TEMP.get().floatValue()
                && r.nextFloat() < PowderConfig.THERMITE_MOLTEN_CHANCE.get().floatValue()) {
            put(x, y, z, Voxels.MOLTEN_IRON, 2600.0F);
            return true;
        }
        // C + O2 -> CO2
        if (id == Voxels.CARBON && near(x, y, z, Voxels.OXYGEN)
                && (lazFire() || t >= PowderConfig.CARBON_COMBUSTION_TEMP.get().floatValue())
                && r.nextFloat() < PowderConfig.OXYGEN_IGNITE_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.CO2);
            return true;
        }
        // 2 Na + 2 H2O -> 2 NaOH + H2 (caustic stands in for NaOH).
        if (id == Voxels.SODIUM && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextFloat() < PowderConfig.ALKALI_WATER_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                putProductNear(x, y, z, Voxels.HYDROGEN, 200.0F);
                morph(x, y, z, Voxels.CAUS);
                // Sodium's bright yellow flame, and a hot hydrogen cloud that can catch fire.
                specCreateSparks(x, y, z, 2, 0xFFD040);
                addAirHeat(x, y, z, 120.0F);
                if (r.nextInt(3) == 0) putProductNear(x, y, z, Voxels.FLAME, 800.0F);
                return true;
            }
        }
        // 6 CO2 + 6 H2O -> C6H12O6 + 6 O2, approximated as plant + rain + CO2.
        if (id == Voxels.PLANT && near(x, y, z, Voxels.CO2) && near(x, y, z, Voxels.WATER_ELEMENT)) {
            float plantChance = PowderConfig.CARBONATION_CHANCE.get().floatValue() * 0.5F;
            if (nearPlantAirBoost(x, y, z)) plantChance = Math.min(1.0F, plantChance * 3.0F);
            if (r.nextFloat() < plantChance) {
                int d = randomNeighbour(x, y, z, Voxels.CO2);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                putProductNear(x, y, z, Voxels.GLUCOSE, 30.0F);
                put(x, y, z, Voxels.OXYGEN, 30.0F);
                return true;
            }
        }
        // 2 Al + Fe2O3 -> Al2O3 + 2 Fe. Rust stands in for iron oxide; the iron comes out molten.
        if (id == Voxels.ALUMINUM && near(x, y, z, Voxels.RUST_POWDER)
                && t >= PowderConfig.ALUMINOTHERMY_TEMP.get().floatValue()
                && r.nextFloat() < PowderConfig.THERMITE_MOLTEN_CHANCE.get().floatValue()) {
            int d = randomNeighbour(x, y, z, Voxels.RUST_POWDER);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.MOLTEN_IRON, 2500.0F);
                morph(x, y, z, Voxels.ALUMINA);
                // Intense heat: the reaction keeps itself lit until one reactant runs out.
                setTemp(x, y, z, 2200.0F);
                addAirHeat(x, y, z, 500.0F);
                specCreateSparks(x, y, z, 2 + r.nextInt(3));
                return true;
            }
        }

        // Molten lava lights anything flammable it touches, even without a flame voxel between them.
        if (id == Voxels.LAVA_ELEMENT) {
            for (int d = 0; d < 6; d++) {
                int nid = nget(x, y, z, d);
                if (nid <= 0 || Voxels.ignite(nid) <= 0) continue;
                if (r.nextFloat() < PowderConfig.OXYGEN_IGNITE_CHANCE.get().floatValue()) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 900.0F);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A graviton grab drags matter up to gravitonPullBlocks toward the source. Several samples are
     * tried per successful reaction so a small search radius still usually finds a victim.
     */
    private boolean gravitonPull(int x, int y, int z) {
        if (!(self.level() instanceof ServerLevel sl)) return false;
        BlockPos bp = self.blockPos();
        int wx = bp.getX() * 16 + x, wy = bp.getY() * 16 + y, wz = bp.getZ() * 16 + z;
        GravTuning gt = gravTuning();
        int rad = gt.gravitonSampleRadius;
        int span = rad * 2 + 1;
        int samples = gt.gravitonSamples;
        int maxSteps = Math.max(16, gt.gravitonPullBlocks * 16);
        // A graviton is a true singularity: every nearby entity feels it, not just loose voxels.
        boolean entityPulled = pullSingularityEntities(sl, x, y, z, gt);

        for (int sample = 0; sample < samples; sample++) {
            int sx = wx + r.nextInt(span) - rad;
            int sy = wy + r.nextInt(span) - rad;
            int sz = wz + r.nextInt(span) - rad;
            if (sl.isOutsideBuildHeight(sy)) continue;
            int id = DustWorld.readVoxel(sl, sx, sy, sz);
            if (!isGravTarget(id)) continue;

            int px = sx, py = sy, pz = sz;
            boolean moved = false;
            for (int step = 0; step < maxSteps; step++) {
                int dx = wx - px, dy = wy - py, dz = wz - pz;
                if (dx == 0 && dy == 0 && dz == 0) break;
                int ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
                int nx = px, ny = py, nz = pz;
                if (ax >= ay && ax >= az) nx += Integer.signum(dx);
                else if (ay >= az) ny += Integer.signum(dy);
                else nz += Integer.signum(dz);
                if (nx == wx && ny == wy && nz == wz) {
                    // GRAVITON is the singularity: it folds GRAV/GPMP/GRAVITON into its own core
                    // and feeds the well pressure instead of stopping at the rim like ordinary matter.
                    boolean fold = gt.gravitonSourceMerge ? isGravSource(id)
                            : gt.gravitonSelfPull && id == Voxels.GRAVITON;
                    if (fold && !(px == wx && py == wy && pz == wz)) {
                        DustWorld.clearVoxel(sl, px, py, pz);
                        addPressure(x, y, z, gt.gravitonPressureGain * 2.0F);
                        changed = true;
                        return true;
                    }
                    break;
                }
                int tid = DustWorld.readVoxel(sl, nx, ny, nz);
                if (tid == 0) {
                    DustWorld.moveVoxel(sl, px, py, pz, nx, ny, nz, id);
                } else if (canGravSwap(id, tid)) {
                    DustWorld.clearVoxel(sl, nx, ny, nz);
                    DustWorld.putExact(sl, px, py, pz, tid);
                    DustWorld.putExact(sl, nx, ny, nz, id);
                } else {
                    break;
                }
                px = nx; py = ny; pz = nz;
                moved = true;
            }
            if (!moved) continue;
            if (px >= bp.getX() * 16 && px < bp.getX() * 16 + 16
                    && py >= bp.getY() * 16 && py < bp.getY() * 16 + 16
                    && pz >= bp.getZ() * 16 && pz < bp.getZ() * 16 + 16) {
                addPressure(Math.floorMod(px, sn), Math.floorMod(py, sn), Math.floorMod(pz, sn), gt.gravitonPressureGain);
            }
            changed = true;
            return true;
        }
        if (entityPulled) changed = true;
        return entityPulled;
    }

    /** Pulls mobs, players, items and every other entity toward the graviton's exact voxel centre. */
    private boolean pullSingularityEntities(ServerLevel level, int x, int y, int z, GravTuning gt) {
        if (self.sealed()) return false;   // contained gravity never grabs the player
        if (gt.gravitonEntityPullStrength <= 0.0F || gt.gravitonEntityPullCap <= 0.0F) return false;
        Vec3 centre = self.voxelCenter(x, y, z);
        double radius = gt.gravitonEntityPullRadius;
        AABB box = new AABB(centre.x - radius, centre.y - radius, centre.z - radius,
                centre.x + radius, centre.y + radius, centre.z + radius);
        boolean pulled = false;
        for (Entity e : level.getEntities(null, box)) {
            if (e.isSpectator() || !e.isAlive()) continue;
            Vec3 toward = centre.subtract(e.position());
            double dist = toward.length();
            if (dist < 0.05D) continue;
            // Scale down with distance, then hard-cap each tick so a nearby entity is drawn in firmly
            // without being launched across the world.
            double falloff = 1.0D - Math.min(1.0D, dist / radius);
            double impulse = Math.min(gt.gravitonEntityPullCap,
                    gt.gravitonEntityPullStrength * (0.25D + 0.75D * falloff));
            Vec3 delta = toward.scale(0.5D * impulse / dist);
            e.setDeltaMovement(e.getDeltaMovement().add(delta));
            e.hurtMarked = true;
            if (e instanceof net.minecraft.server.level.ServerPlayer sp) {
                com.powdercraft.GravitonFlight.launch(sp);
            }
            pulled = true;
        }
        return pulled;
    }

    /** A fired gravity bomb shoves loose matter and entities away without destroying them. */
    private void gravityBombPush(int x, int y, int z) {
        float power = PowderConfig.GRAVITY_BOMB_PUSH.get().floatValue();
        float falloff = PowderConfig.GRAVITY_BOMB_PRESSURE_FALLOFF.get().floatValue();
        int rad = Math.max(1, PowderConfig.GRAVITY_BOMB_RADIUS.get());
        int limit = rad * rad;
        int steps = Math.max(1, PowderConfig.GRAVITY_BOMB_STEPS.get() * 5); // gravity bomb throws much farther
        for (int dz = -rad; dz <= rad; dz++) {
            for (int dy = -rad; dy <= rad; dy++) {
                for (int dx = -rad; dx <= rad; dx++) {
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 == 0 || d2 > limit) continue;
                    int nx = x + dx, ny = y + dy, nz = z + dz;
                    if (nx < 0 || ny < 0 || nz < 0 || nx >= sn || ny >= sn || nz >= sn) continue;
                    int id = get(nx, ny, nz);
                    if (id <= 0 || Voxels.kind(id) == Voxels.K.STATIC) continue;
                    float dist = (float) Math.sqrt(d2);
                    addPressure(nx, ny, nz, power * 2.5F / (1.0F + falloff * dist));
                    // Strong outward velocity kick (can fling some to deletion distance, but never through blocks).
                    int ni = idxI(nx, ny, nz);
                    self.vx()[ni] = nz(self.vx()[ni] + (dx / dist) * 2.2F);
                    self.vy()[ni] = nz(self.vy()[ni] + (dy / dist) * 2.2F);
                    self.vz()[ni] = nz(self.vz()[ni] + (dz / dist) * 2.2F);
                    setTint(nx, ny, nz, 0x7040C0); // gravity bomb stains pushed matter purple
                    int sx = Integer.signum(dx), sy = Integer.signum(dy), sz = Integer.signum(dz);
                    int tx = nx, ty = ny, tz = nz;
                    int localSteps = steps + (d2 <= 4 ? 16 : 4);
                    for (int step = 0; step < localSteps; step++) {
                        int cx = tx + sx, cy = ty + sy, cz = tz + sz;
                        if (!can(id, cx, cy, cz)) break; // cannot push through blocks/blocked cells
                        swap(tx, ty, tz, cx, cy, cz);
                        tx = cx; ty = cy; tz = cz;
                    }
                }
            }
        }
        if (self.level() instanceof ServerLevel sl) {
            BlockPos base = self.blockPos();
            double wx = base.getX() + (x + 0.5D) / 16.0D;
            double wy = base.getY() + (y + 0.5D) / 16.0D;
            double wz = base.getZ() + (z + 0.5D) / 16.0D;
            AABB box = new AABB(wx, wy, wz, wx, wy, wz).inflate(rad / 16.0D + 1.0D);
            Vec3 center = new Vec3(wx, wy, wz);
            double impulse = PowderConfig.GRAVITY_BOMB_ENTITY_IMPULSE.get().doubleValue();
            double cap = PowderConfig.GRAVITY_BOMB_ENTITY_IMPULSE_CAP.get().doubleValue();
            for (Entity e : sl.getEntities(null, box)) {
                Vec3 away = e.position().subtract(center);
                double len = away.length();
                if (len < 0.05D) continue;
                double push = Math.min(cap * 2.0D, impulse * 3.2D / (1.0D + falloff * len));
                e.setDeltaMovement(e.getDeltaMovement().add(away.scale(push / len)));
                e.hurtMarked = true;
            }
            // Shockwave ring: push outward then snap back slightly (distortion-like wobble).
            shockwaveRing(x, y, z, Math.max(3, rad), true);
            shockwaveRing(x, y, z, Math.max(2, rad - 1), false);
            Boom.later(sl, center, 2.8F, Boom.Kind.GRAVITY, 22.0F);
            putProductNear(x, y, z, Voxels.GLOW_MOTE, 40.0F);
        }
        changed = true;
    }

    /** Distortion shockwave ring: pushes voxels slightly outward then returns them inward. */
    private void shockwaveRing(int x, int y, int z, int rad, boolean outward) {
        int limit = rad * rad;
        int inner = Math.max(1, (rad - 2) * (rad - 2));
        for (int dz = -rad; dz <= rad; dz++) {
            for (int dy = -rad; dy <= rad; dy++) {
                for (int dx = -rad; dx <= rad; dx++) {
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 < inner || d2 > limit) continue;
                    int nx = x + dx, ny = y + dy, nz = z + dz;
                    if (nx < 0 || ny < 0 || nz < 0 || nx >= sn || ny >= sn || nz >= sn) continue;
                    int id = get(nx, ny, nz);
                    if (id <= 0 || Voxels.kind(id) == Voxels.K.STATIC) continue;
                    int sx = Integer.signum(dx), sy = Integer.signum(dy), sz = Integer.signum(dz);
                    if (!outward) { sx = -sx; sy = -sy; sz = -sz; }
                    int tx = nx + sx, ty = ny + sy, tz = nz + sz;
                    if (can(id, tx, ty, tz)) {
                        swap(nx, ny, nz, tx, ty, tz);
                        setTint(tx, ty, tz, 0x7040C0);
                    }
                }
            }
        }
    }

    /** Puts one reaction product into a free neighbour, keeping the parent voxel's pressure. */
    private boolean putProductNear(int x, int y, int z, int product, float temp) {
        if (r.nextFloat() >= simTuning().reactionVoxelChance) return false;
        int start = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            int d = (start + i) % 6;
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (get(nx, ny, nz) != 0) continue;
            putReact(nx, ny, nz, product, temp);
            return true;
        }
        return false;
    }

    /**
     * Static voxel Clone. It remembers the first loose voxel that touches it and emits three copies
     * per burst (plus an optional 25% duplicate). A different material touching it retargets it when
     * cloneResetOnTouch is enabled; emitted copies of the same element do not count as a new touch.
     */
    private boolean cloneVoxel(int x, int y, int z) {
        int at = idxI(x, y, z);
        int cached = self.src()[at] & 0xFF;
        int touched = 0;
        for (int d = 0; d < 6; d++) {
            int n = nget(x, y, z, d);
            if (n <= 0 || n == Voxels.CLONE_STATIC || Voxels.kind(n) == Voxels.K.STATIC
                    || Voxels.isEnergy(n)) continue;
            touched = n;
            break;
        }
        if (touched > 0 && (cached == 0
                || (PowderConfig.CLONE_RESET_ON_TOUCH.get() && touched != cached))) {
            cached = touched;
            self.src()[at] = (byte) cached;
            self.exposure()[at] = 0;
            changed = true;
        }
        if (cached <= 0 || cached >= Voxels.count()) return false;

        int copies = Math.max(1, PowderConfig.CLONE_COPIES.get());
        if (r.nextFloat() < PowderConfig.CLONE_DUPE_CHANCE.get().floatValue()) copies++;
        int start = r.nextInt(6);
        int placed = 0;
        for (int i = 0; i < 6 && placed < copies; i++) {
            int d = (start + i) % 6;
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (get(nx, ny, nz) != 0) continue;
            put(nx, ny, nz, cached, AMBIENT);
            placed++;
        }
        if (placed == 0) return false;
        self.exposure()[at] = (byte) Math.min(255, (self.exposure()[at] & 0xFF) + placed);
        changed = true;
        busy = true;
        return true;
    }

    /** Config-driven virus immunity. Soap is still the only cure; the rest are simply inedible. */
    private static boolean virusImmune(int id) {
        if (id <= 0) return true;
        for (String name : PowderConfig.VIRUS_IMMUNE_ELEMENTS.get()) {
            int immune = Voxels.idByName(name);
            if (immune >= 0 && immune == id) return true;
        }
        return false;
    }

    /** Standard electrode potential (V) for structural metals; NaN = not a metal here. */
    private static float metalEo(int id) {
        if (id == Voxels.MAGNESIUM) return -2.37F;
        if (id == Voxels.ALUMINUM) return -1.66F;
        if (id == Voxels.MANGANESE) return -1.19F;
        if (id == Voxels.ZINC) return -0.76F;
        if (id == Voxels.IRON || id == Voxels.STEEL) return -0.44F;
        if (id == Voxels.CADMIUM) return -0.40F;
        if (id == Voxels.NICKEL) return -0.26F;
        if (id == Voxels.COBALT) return -0.28F;
        if (id == Voxels.TIN || id == Voxels.LEAD) return -0.13F;
        if (id == Voxels.COPPER) return 0.34F;
        if (id == Voxels.SILVER) return 0.80F;
        if (id == Voxels.GOLD) return 1.50F;
        return Float.NaN;
    }

    /** E° of the dissolved metal ion in a salt-solution element; NaN = not a plating bath. */
    private static float solutionEo(int id) {
        if (id == Voxels.COPPER_SULFATE) return 0.34F;
        if (id == Voxels.SILVER_NITRATE) return 0.80F;
        if (id == Voxels.IRON_SULFATE) return -0.44F;
        if (id == Voxels.ZINC_SULFATE) return -0.76F;
        return Float.NaN;
    }

    private static int platedMetal(int solution) {
        if (solution == Voxels.COPPER_SULFATE) return Voxels.COPPER;
        if (solution == Voxels.SILVER_NITRATE) return Voxels.SILVER;
        if (solution == Voxels.IRON_SULFATE) return Voxels.IRON;
        return Voxels.ZINC;
    }

    /** What a structural metal becomes when it dissolves into solution. */
    private static int dissolvedForm(int metal) {
        if (metal == Voxels.ZINC) return Voxels.ZINC_SULFATE;
        if (metal == Voxels.IRON || metal == Voxels.STEEL) return Voxels.IRON_SULFATE;
        if (metal == Voxels.COPPER) return Voxels.COPPER_SULFATE;
        return Voxels.SALTWATER; // dilute generic brine for the rest (Sn/Pb/Al/Mg salts)
    }

    // Arrhenius multiplier cache, indexed by 5C temperature steps from -50C (avoids Math.exp
    // per reacting voxel). 6014K = Ea/R for Ea = 50 kJ/mol; 295.15K (22C) is the m=1 anchor.
    private static final float[] ARR_CACHE = new float[460];

    private static float arrheniusMult(float tempC) {
        int idx = (int) ((tempC + 50.0F) / 5.0F);
        if (idx < 0) idx = 0;
        if (idx >= ARR_CACHE.length) idx = ARR_CACHE.length - 1;
        float m = ARR_CACHE[idx];
        if (m == 0.0F) {
            // Bucket CENTRE, not its low edge: at the edge a 22C voxel read the 20C value (m=0.87
            // instead of 1.00). Centre halving the worst-case error to ~7%.
            float tk = Math.max(10.0F, idx * 5.0F - 50.0F + 2.5F + 273.15F);
            double v = Math.exp(-6014.0 * (1.0 / tk - 1.0 / 295.15));
            m = v < 0.001 ? 0.001F : v > 1000.0 ? 1000.0F : (float) v;
            ARR_CACHE[idx] = m;
        }
        return m;
    }

    private boolean react(int id, int x, int y, int z) {
        // Arrhenius temperature scaling: hard temp gates inside reactInner still decide WHETHER
        // a reaction can fire; this only scales how often the dice are thrown. Cold (<22C)
        // chemistry crawls via randomized skip; hot chemistry gets up to 3 extra rolls (calling
        // reactInner again re-rolls its internal random gates). Tron exempt: its lane-driving
        // must stay deterministic per step.
        boolean sampled = (++rxCounter & RX_MASK) == 0;
        rxSample = sampled;
        long tLoop = 0L;
        try {
            int calls = 1;
            rxAttempts[id]++;
            if (id != Voxels.TRON) {
                long ta = sampled ? System.nanoTime() : 0L;
                try {
                    float m = arrheniusMult(temp(x, y, z));
                    if (m < 1.0F) {
                        if (r.nextFloat() >= m) return false;
                    } else if (m > 1.0F) {
                        // Cap at ONE extra roll: reactInner is the most expensive per-voxel work in the
                        // sim, and 4x on every hot voxel tanked MSPT in big lava/molten scenes.
                        float extra = Math.min(1.0F, m - 1.0F);
                        calls += (int) extra + (r.nextFloat() < extra - (int) extra ? 1 : 0);
                    }
                } finally {
                    if (sampled) { rxpNs[RXP_ARR] += System.nanoTime() - ta; rxpN[RXP_ARR]++; }
                }
            }
            tLoop = sampled ? System.nanoTime() : 0L;
            for (int i = 0; i < calls; i++) {
                beginLazy(id, x, y, z); // fresh lazy hot/burning/fire cache per invocation
                beginReaction(x, y, z);
                try {
                    if (reactInner(id, x, y, z)) { rxSuccess[id]++; return true; }
                } finally {
                    endReaction();
                }
            }
            return false;
        } finally {
            if (sampled) {
                if (tLoop != 0L) {
                    long dt = System.nanoTime() - tLoop;
                    rxInnerNs += dt;
                    rxNsPerId[id] += dt;
                    rxSamplesPerId[id]++;
                    rxSamples++;
                }
                rxSample = false;
            }
        }
    }

    private boolean portalBehavior(int id, int x, int y, int z) {
        if (self.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            PortalManager.registerAuto(sl, self.blockPos(), id);
            // Front rim / bright interior / near-black back side. The orb is deliberately static: no
            // aura particles and no voxel drift, so the portal surface never shimmers or animates.
            setTint(x, y, z, PortalManager.faceTint(sl, id, x, y, z, sn));
            // Matter transport (Powder Toy PRTI/PRTO): particles touching the orb are carried to
            // the partner portal and released in front of its bright face.
            if (r.nextInt(3) == 0 && portalTransport(sl, id, x, y, z)) return true;
        }
        return false;
    }

    /**
     * Carries one adjacent particle to the partner portal's front face. The arriving voxel is
     * placed by put(), which clears velocity/heading/render offsets - so nothing streaks across
     * the jump (the interpolation-reset rule). A traveling step stamp (portalCd) keeps matter
     * from riding the paired portal straight back.
     */
    private boolean portalTransport(net.minecraft.server.level.ServerLevel sl, int id, int x, int y, int z) {
        int start = r.nextInt(6);
        int d = -1;
        for (int i = 0; i < 6; i++) {
            int dd = (start + i) % 6;
            int nid = nget(x, y, z, dd);
            if (nid > 0 && !PortalManager.isPortal(nid) && !isGravSource(nid)
                    && Voxels.kind(nid) != Voxels.K.STATIC) { d = dd; break; }
        }
        if (d < 0) return false;
        int px = x + DX[d], py = y + DY[d], pz = z + DZ[d];
        if (look(px, py, pz) != 3) return false;
        FieldOwner fromBe = cells[lastSlot];
        int fsn = fromBe.sim().sn;
        int fx = Math.floorMod(px, fsn), fy = Math.floorMod(py, fsn), fz = Math.floorMod(pz, fsn);
        int fi = fromBe.sim().idxI(fx, fy, fz);
        int cd = fromBe.portalCd()[fi] & 0xFF;
        if (cd != 0) {
            fromBe.portalCd()[fi] = 0; // one refusal is enough; stale stamps cost nothing after
            if (((stepCounter - cd) & 0xFF) < 24) return false;
        }
        net.minecraft.core.Direction inF = PortalManager.facing(sl, id);
        Vec3 approach = new Vec3(DX[d], DY[d], DZ[d]);
        // Only the bright front is an entrance; the near-black back hemisphere is not.
        if (approach.dot(PortalManager.dir(inF)) < -1.0E-6) return false;
        int pid = fromBe.c()[fi];
        float pt = fromBe.t()[fi];
        Vec3 inVel = new Vec3(fromBe.vx()[fi], fromBe.vy()[fi], fromBe.vz()[fi]);
        BlockPos partner = PortalManager.partner(sl, id);
        if (partner == null) return false;
        int partnerId = PortalManager.isOrange(id) ? Voxels.PORTAL_BLUE : Voxels.PORTAL_ORANGE;
        if (!(sl.getBlockEntity(partner) instanceof FieldOwner destBe)) return false;
        net.minecraft.core.Direction out = PortalManager.facing(sl, partnerId);
        // Same stateless relative transform as entities: the particle's offset from A's orb
        // centre is rotated into B's frame, so a blob keeps its shape (rotated) instead of
        // collapsing onto one fixed exit voxel.
        Vec3 from = PortalManager.dir(inF).scale(-1.0D);
        Vec3 to = PortalManager.dir(out);
        Vec3 inCentre = PortalManager.centre(sl, self.blockPos(), id);
        Vec3 outCentre = PortalManager.centre(sl, partner, partnerId);
        Vec3 mapped = outCentre.add(PortalManager.rotateBetween(
                fromBe.voxelCenter(fx, fy, fz).subtract(inCentre), from, to));
        int[] dest = PortalManager.findPortalVoxelNear(destBe, partnerId, mapped);
        if (dest == null) return false;
        int dsn = destBe.simN();
        int gx = 0, gy = 0, gz = 0;
        boolean placed = false;
        // March out from the exit voxel along its bright face to the first free cell.
        for (int k = 1; k <= 8 && !placed; k++) {
            int lx2 = dest[0] + out.getStepX() * k;
            int ly2 = dest[1] + out.getStepY() * k;
            int lz2 = dest[2] + out.getStepZ() * k;
            if (lx2 < 0 || lx2 >= dsn || ly2 < 0 || ly2 >= dsn || lz2 < 0 || lz2 >= dsn) break;
            gx = partner.getX() * 16 + lx2;
            gy = partner.getY() * 16 + ly2;
            gz = partner.getZ() * 16 + lz2;
            int there = get(gx, gy, gz);
            if (there == 0 || Voxels.kind(there) == Voxels.K.GAS) placed = true;
        }
        if (!placed) return false;
        put(gx, gy, gz, pid, pt);
        put(px, py, pz, 0, AMBIENT);
        if (look(gx, gy, gz) == 3) {
            FieldOwner toBe = cells[lastSlot];
            int tsn = toBe.sim().sn;
            int ti = toBe.sim().idxI(Math.floorMod(gx, tsn), Math.floorMod(gy, tsn), Math.floorMod(gz, tsn));
            // The arriving voxel keeps the redirected momentum of the exiting frame.
            Vec3 ov = PortalManager.rotateBetween(inVel, from, to);
            toBe.vx()[ti] = (float) ov.x;
            toBe.vy()[ti] = (float) ov.y;
            toBe.vz()[ti] = (float) ov.z;
            toBe.portalCd()[ti] = (byte) (stepCounter & 0xFF);
        }
        return true;
    }

    private static int oppositeDir(int d) {
        return switch (d) { case 0 -> 1; case 1 -> 0; case 2 -> 3; case 3 -> 2; case 4 -> 5; default -> 4; };
    }

    private boolean specConductor(int id) {
        return id == Voxels.IRON || id == Voxels.PLATINUM || id == Voxels.P_TYPE_SILICON
                || id == Voxels.N_TYPE_SILICON || id == Voxels.QUARTZ
                || id == Voxels.SALTWATER || id == Voxels.WATER_ELEMENT;
    }

    private void specCreateSparks(int x, int y, int z, int count) {
        specCreateSparks(x, y, z, count, 0);
    }

    private void specCreateSparks(int x, int y, int z, int count, int color) {
        for (int i = 0; i < count; i++) {
            int d = randomNeighbour(x, y, z, 0);
            if (d < 0) break;
            int sx = x + DX[d], sy = y + DY[d], sz = z + DZ[d];
            putReact(sx, sy, sz, Voxels.SPRK, 260.0F);
            if (color != 0) setTint(sx, sy, sz, color);
        }
    }

    /** First direction whose neighbour is a conductor (used by batteries, electrodes and lightning). */
    private int conductorNeighbourDir(int x, int y, int z) {
        int start = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            int d = (start + i) % 6;
            int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (nid > 0 && (specConductor(nid) || nid == Voxels.ETRD || nid == Voxels.BTRY
                    || nid == Voxels.TTAN || nid == Voxels.HEAC || nid == Voxels.HSWC)) return d;
        }
        return -1;
    }

    /** First direction whose neighbour is a fluid (pipe/pump throughput). */
    private int fluidNeighbourDir(int x, int y, int z) {
        int start = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            int d = (start + i) % 6;
            int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (nid > 0 && (Voxels.kind(nid) == Voxels.K.GAS || Voxels.kind(nid) == Voxels.K.LIQUID)) {
                return d;
            }
        }
        return -1;
    }

    /** First direction whose neighbour is ordinary matter other than {@code ignore}. */
    private int matterNeighbourDir(int x, int y, int z, int ignore) {
        int start = r.nextInt(6);
        for (int i = 0; i < 6; i++) {
            int d = (start + i) % 6;
            int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (nid > 0 && nid != ignore) return d;
        }
        return -1;
    }

    private boolean nearEnergy(int x, int y, int z) {
        for (int d = 0; d < 6; d++) {
            int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (nid > 0 && (Voxels.isEnergy(nid) || nid == Voxels.SPRK)) return true;
        }
        return false;
    }

    /** A powered tool is adjacent to a spark, an electron, or a live lightning bolt. */
    private boolean poweredHere(int x, int y, int z) {
        return near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.ELECTRON)
                || near(x, y, z, Voxels.LIGH) || near(x, y, z, Voxels.THDR);
    }

    /** Pushes loose matter one cell farther along d, if the far cell is open. */
    private boolean shoveOut(int x, int y, int z, int d) {
        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
        int nid = get(nx, ny, nz);
        if (nid <= 0 || Voxels.kind(nid) == Voxels.K.STATIC) return false;
        int ox = nx + DX[d], oy = ny + DY[d], oz = nz + DZ[d];
        if (!can(nid, ox, oy, oz)) return false;
        swap(nx, ny, nz, ox, oy, oz);
        return true;
    }

    /** Pulls loose matter one cell toward (x,y,z) from two cells away. */
    private boolean pullIn(int x, int y, int z, int d) {
        int fx = x + DX[d] * 2, fy = y + DY[d] * 2, fz = z + DZ[d] * 2;
        int fid = get(fx, fy, fz);
        if (fid <= 0 || Voxels.kind(fid) == Voxels.K.STATIC) return false;
        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
        if (get(nx, ny, nz) != 0) return false;
        if (!can(fid, nx, ny, nz)) return false;
        swap(fx, fy, fz, nx, ny, nz);
        return true;
    }

    /** Carries one fluid straight through a pipe and out the opposite face. */
    private boolean pipeTransfer(int x, int y, int z) {
        int in = fluidNeighbourDir(x, y, z);
        if (in < 0) return false;
        int out = oppositeDir(in);
        int ox = x + DX[out], oy = y + DY[out], oz = z + DZ[out];
        if (get(ox, oy, oz) != 0) return false;
        int nx = x + DX[in], ny = y + DY[in], nz = z + DZ[in];
        int nid = get(nx, ny, nz);
        if (nid <= 0) return false;
        float nt = temp(nx, ny, nz);
        put(nx, ny, nz, 0, AMBIENT);
        putReact(ox, oy, oz, nid, nt);
        return true;
    }

    /**
     * Flame-test colour of a SALT (what actually burns on the wire - a flame test never burns
     * the bare metal): the cation's emission via Voxels.flameColor. 0 = colourless salt.
     */
    private static int saltFlameColor(int id) {
        int metal = id == Voxels.SALT ? Voxels.SODIUM
                : id == Voxels.COPPER_SULFATE || id == Voxels.COPPER_NITRATE || id == Voxels.COPPER_HYDROXIDE ? Voxels.COPPER
                : id == Voxels.LEAD_NITRATE || id == Voxels.LEAD_HYDROXIDE ? Voxels.LEAD
                : id == Voxels.ZINC_SULFATE || id == Voxels.ZINC_HYDROXIDE ? Voxels.ZINC
                : 0;
        return metal == 0 ? 0 : Voxels.flameColor(metal);
    }

    /** Stored RGB tint at (x,y,z) in its owning field, 0 when none/unowned. */
    private int tintAt(int x, int y, int z) {
        if (look(x, y, z) != 3) return 0;
        int i = idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
        return VoxelBlockEntity.tintRgb(cells[lastSlot].tint()[i]);
    }

    private void setTint(int x, int y, int z, int rgb) {
        if (look(x, y, z) == 3) {
            int i = idxI(Math.floorMod(x, sn), Math.floorMod(y, sn), Math.floorMod(z, sn));
            int packed = VoxelBlockEntity.packTint(rgb);
            if (cells[lastSlot].tint()[i] != packed) {
                cells[lastSlot].tint()[i] = packed;
                cells[lastSlot].bumpColorVersion();
            }
        }
    }

    /** Hurts entities standing in a voxel (the Damage element). */
    private void hurtNearby(int x, int y, int z, float amount) {
        if (!(self.level() instanceof ServerLevel sl)) return;
        Vec3 c = self.voxelCenter(x, y, z);
        AABB box = new AABB(c.x - 0.55D, c.y - 0.55D, c.z - 0.55D,
                c.x + 0.55D, c.y + 0.55D, c.z + 0.55D);
        for (Entity e : sl.getEntities(null, box)) {
            if (!e.isAlive() || e.isSpectator()) continue;
            e.hurt(sl.damageSources().magic(), amount);
        }
    }

    private boolean specReactions(int id, int x, int y, int z) {
        float t = temp(x, y, z);
        float p = pressure(x, y, z);

        /* ---- one tuned, physically distinct behaviour per added element ---- */

        // Ember: a live coal that heats the air, lights nearby fuel, and drowns in water.
        if (id == Voxels.EMBR) {
            setTemp(x, y, z, Math.max(t, 300.0F));
            addAirHeat(x, y, z, 25.0F);
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0 && r.nextInt(4) == 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], Voxels.STEAM, 120.0F);
                morph(x, y, z, Voxels.COAL_DUST);
                return true;
            }
            int f = randomNeighbourAny(x, y, z, Voxels.WOOD, Voxels.COAL_DUST, Voxels.OIL,
                    Voxels.NAPALM, Voxels.PLANT, Voxels.LEAF, Voxels.DIRT, Voxels.GUNPOWDER);
            if (f >= 0 && r.nextInt(5) == 0) {
                put(x + DX[f], y + DY[f], z + DZ[f], Voxels.FLAME, 700.0F);
                return true;
            }
            if (r.nextInt(60) == 0) { morph(x, y, z, Voxels.SMOKE); return true; }
        }

        // Broken glass: sharp cullet that fuses back into a pane under heat or heavy pressure.
        if (id == Voxels.BGLA) {
            if ((t > 880.0F || p > 55.0F) && r.nextInt(12) == 0) {
                morph(x, y, z, Voxels.GLASS);
                return true;
            }
        }

        // Concrete: only sets hard when it drinks water.
        if (id == Voxels.CNCT) {
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], 0, AMBIENT);
                morph(x, y, z, Voxels.ROCK);
                return true;
            }
            if (t > 1200.0F && r.nextInt(25) == 0) { morph(x, y, z, Voxels.LAVA_ELEMENT); return true; }
        }

        // Freeze powder: an endothermic powder, not a liquid cryogen. It freezes water, chills air,
        // and eventually thaws into water itself when it cannot keep up with the heat.
        if (id == Voxels.FRZZ) {
            setTemp(x, y, z, Math.min(t, -20.0F));
            addAirHeat(x, y, z, -30.0F);
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], Voxels.ICE, -15.0F);
                return true;
            }
            int l = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (l >= 0 && r.nextInt(3) == 0) {
                put(x + DX[l], y + DY[l], z + DZ[l], Voxels.STONE, 100.0F);
                morph(x, y, z, Voxels.STEAM);
                return true;
            }
            if (t > 60.0F && r.nextInt(25) == 0) { morph(x, y, z, Voxels.WATER_ELEMENT); return true; }
        }

        // C-5: a pressure/heat-fused military charge. It does not go off from a distant flame.
        if (id == Voxels.C5) {
            if (t > 220.0F || p > 30.0F || lazBurnSpec(t)) {
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 4, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }

        // Destroyer bomb: the biggest chemical charge, set off by fire, spark or 350C.
        if (id == Voxels.DEST) {
            if (t > 350.0F || p > 45.0F || lazBurnSpec(t) || near(x, y, z, Voxels.FLAME)
                    || near(x, y, z, Voxels.SPRK)) {
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 6, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }

        // Fire separator: bursts into a ring of flame, splitting one fire into many.
        if (id == Voxels.FSEP) {
            if (t > 200.0F || lazBurnSpec(t)) {
                put(x, y, z, Voxels.FLAME, 800.0F);
                for (int d = 0; d < 6; d++) {
                    if (r.nextInt(3) == 0) {
                        int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                        if (get(nx, ny, nz) == 0) put(nx, ny, nz, Voxels.FLAME, 750.0F);
                    }
                }
                addAirHeat(x, y, z, 180.0F);
                return true;
            }
        }

        // Firework powder: a small, bright charge that throws coloured light instead of debris.
        if (id == Voxels.FIRW) {
            if (t > 180.0F || lazBurnSpec(t)) {
                put(x, y, z, 0, AMBIENT);
                for (int i = 0; i < 8 + r.nextInt(6); i++) {
                    int d = randomNeighbour(x, y, z, 0);
                    if (d < 0) break;
                    int[] lights = {Voxels.PHOTON, Voxels.BLUE_PHOTON, Voxels.RED_PHOTON,
                            Voxels.SPRK, Voxels.GLOW};
                    putReact(x + DX[d], y + DY[d], z + DZ[d], lights[r.nextInt(lights.length)], 300.0F);
                }
                explode(x, y, z, 2, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }

        // Rubidium bomb: the solid alkali metal, violently set off by water.
        if (id == Voxels.RBDM) {
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], 0, AMBIENT);
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 4, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
            if (t > 200.0F || lazBurnSpec(t) || p > 25.0F) {
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 4, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }

        // Liquid nitrogen: a true cryogen. It freezes water, smothers flame, and boils into gas.
        if (id == Voxels.LN2) {
            setTemp(x, y, z, Math.min(t, -180.0F));
            addAirHeat(x, y, z, -35.0F);
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], Voxels.ICE, -40.0F);
                return true;
            }
            int f = randomNeighbourAny(x, y, z, Voxels.FLAME, Voxels.LAVA_ELEMENT);
            if (f >= 0 && r.nextInt(3) == 0) {
                put(x + DX[f], y + DY[f], z + DZ[f], 0, AMBIENT);
                return true;
            }
            if (t > -10.0F && r.nextInt(8) == 0) { morph(x, y, z, Voxels.NOBLE_GAS); return true; }
        }

        // Bizarre liquid: unstable matter that transmutes what it touches into something else.
        if (id == Voxels.BIZR) {
            if (t > 150.0F && r.nextInt(20) == 0) { morph(x, y, z, Voxels.VRSG); return true; }
            int d = matterNeighbourDir(x, y, z, Voxels.BIZR);
            if (d >= 0 && r.nextInt(35) == 0) {
                int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (nid != Voxels.VOID && nid != Voxels.BHOL && nid != Voxels.WHOL
                        && nid != Voxels.SING && nid != Voxels.TRON && !Voxels.isWall(nid)) {
                    int[] pool = {Voxels.GLOW, Voxels.NOBLE_GAS, Voxels.DUST, Voxels.SMOKE,
                            Voxels.OXYGEN, Voxels.HYDROGEN, Voxels.FOG, Voxels.WATER_ELEMENT};
                    morph(x + DX[d], y + DY[d], z + DZ[d], pool[r.nextInt(pool.length)]);
                    return true;
                }
            }
        }

        // Glow liquid: a luminous fluid that sheds photons and slowly settles into glowstone.
        if (id == Voxels.RFGL) {
            addAirHeat(x, y, z, 8.0F);
            if (r.nextInt(18) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.PHOTON, 60.0F);
            }
            if (t > 250.0F && r.nextInt(30) == 0) { morph(x, y, z, Voxels.GLOW); return true; }
        }

        // Molten wax: freezes into wax when cool, burns when hot, and quenches in water.
        if (id == Voxels.MWAX) {
            if (t < 40.0F) { morph(x, y, z, Voxels.WAX); return true; }
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0 && r.nextInt(3) == 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], Voxels.STEAM, 120.0F);
                morph(x, y, z, Voxels.WAX);
                return true;
            }
            if (t > 300.0F || lazBurnSpec(t)) { morph(x, y, z, Voxels.FLAME); return true; }
        }

        // Liquid rubidium: the molten alkali metal. Water detonates it; heat merely ignites it.
        if (id == Voxels.LRBD) {
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], 0, AMBIENT);
                put(x, y, z, Voxels.FLAME, 900.0F);
                explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
            if (t > 150.0F || lazBurnSpec(t)) { morph(x, y, z, Voxels.FLAME); return true; }
        }

        // Variable gas: a chameleon gas that drifts between real gases and changes buoyancy.
        if (id == Voxels.VRSG) {
            if (t > 250.0F) {
                if (r.nextInt(4) == 0) { morph(x, y, z, Voxels.PLASMA); return true; }
            }
            if (r.nextInt(70) == 0) {
                int[] pool = {Voxels.OXYGEN, Voxels.HYDROGEN, Voxels.CO2, Voxels.NOBLE_GAS,
                        Voxels.FOG, Voxels.POISON_GAS};
                morph(x, y, z, pool[r.nextInt(pool.length)]);
                return true;
            }
            if (r.nextInt(20) == 0) addPressure(x, y, z, r.nextBoolean() ? 0.15F : -0.15F);
        }

        // Lightning: a hot bolt that arcs through conductors, scorches matter and then vanishes.
        if (id == Voxels.LIGH) {
            setTemp(x, y, z, Math.max(t, 1800.0F));
            addAirHeat(x, y, z, 180.0F);
            if (r.nextInt(12) == 0) specCreateSparks(x, y, z, 1 + r.nextInt(2));
            // Branching bolt (dielectric-breakdown model, simplified): the channel grows one
            // jagged step at a time, strongly biased downward toward ground, occasionally
            // forking. A per-step budget bounds total growth (each channel cell lives a few
            // steps, so the bolt forms and fades instead of exploding into a blob).
            if (lightningCellsThisStep < 4 && r.nextInt(3) == 0) {
                int roll = r.nextInt(100);
                int dir = roll < 62 ? 3
                        : roll < 81 ? (r.nextBoolean() ? 0 : 1)
                        : (r.nextBoolean() ? 4 : 5);
                int nx = x + DX[dir], ny = y + DY[dir], nz = z + DZ[dir];
                int there = get(nx, ny, nz);
                if (there == 0 || Voxels.kind(there) == Voxels.K.GAS) {
                    putReact(nx, ny, nz, Voxels.LIGH, Math.max(1500.0F, t * 0.85F));
                    lightningCellsThisStep++;
                    if (r.nextInt(6) == 0) { // fork: a short side branch
                        int fd = r.nextBoolean() ? 0 : 1;
                        if (get(x + DX[fd], y, z) == 0) {
                            putReact(x + DX[fd], y, z, Voxels.LIGH, 1600.0F);
                            lightningCellsThisStep++;
                        }
                    }
                }
            }
            int c = conductorNeighbourDir(x, y, z);
            if (c >= 0 && r.nextInt(3) == 0) {
                int nx = x + DX[c], ny = y + DY[c], nz = z + DZ[c];
                setTemp(nx, ny, nz, Math.min(3200.0F, temp(nx, ny, nz) + 500.0F));
                if (r.nextInt(5) == 0) putReact(nx, ny, nz, Voxels.SPRK, 300.0F);
            }
            if (r.nextInt(12) == 0) { put(x, y, z, 0, AMBIENT); return true; }
        }

        // Thunder: a rolling shock front rather than a single bolt.
        if (id == Voxels.THDR) {
            setTemp(x, y, z, Math.max(t, 2400.0F));
            addAirHeat(x, y, z, 350.0F);
            addPressure(x, y, z, 2.0F);
            if (r.nextInt(4) == 0) {
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    int nid = get(nx, ny, nz);
                    if (nid == 0) {
                        if (r.nextInt(3) == 0) putReact(nx, ny, nz, Voxels.SPRK, 350.0F);
                    } else {
                        setTemp(nx, ny, nz, Math.min(3200.0F, temp(nx, ny, nz) + 250.0F));
                    }
                }
                addPressure(x, y, z, 1.0F);
            }
            if (r.nextInt(8) == 0) { put(x, y, z, 0, AMBIENT); return true; }
        }

        // Tron: a light cycle. It races in a straight line, lays a glowing wall behind it,
        // turns at obstacles/field edges, and only dies when fully boxed in.
        if (id == Voxels.TRON) {
            int at = idxI(x, y, z);
            int dir = self.exposure()[at] & 0xFF;
            if (dir >= 6) dir = r.nextInt(6);
            java.util.function.IntPredicate openDir = (d) -> {
                int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
                int there = get(tx, ty, tz);
                return inParentBlock(tx, ty, tz) && (there == 0
                        || (there > 0 && there != Voxels.TRON && there != Voxels.WALL_ENERGY && Voxels.kind(there) == Voxels.K.GAS));
            };
            boolean open = openDir.test(dir);
            if (!open) {
                int[] perp = PERP[dir];
                int a = perp[r.nextBoolean() ? 0 : 1];
                int b = (a == perp[0]) ? perp[1] : perp[0];
                int back = (dir & 1) == 0 ? dir + 1 : dir - 1;
                int pick = -1;
                for (int cand : new int[]{a, b, back}) {
                    if (openDir.test(cand)) { pick = cand; break; }
                }
                if (pick < 0) {
                    setExposure(x, y, z, dir); // boxed in for now: idle instead of exploding
                    return true;
                }
                dir = pick;
            } else if (r.nextInt(28) == 0) {
                int[] perp = PERP[dir];
                int turn = perp[r.nextBoolean() ? 0 : 1];
                if (openDir.test(turn)) dir = turn;
            }
            int ax = x + DX[dir], ay = y + DY[dir], az = z + DZ[dir];
            // move forward and leave a short-lived light-beam cell where we were
            swap(x, y, z, ax, ay, az);
            setExposure(ax, ay, az, dir);
            int at2 = idxI(x, y, z);
            self.setCell(at2, Voxels.WALL_ENERGY);
            self.t()[at2] = 40.0F;
            self.life()[at2] = (byte) TRON_TRAIL_LIFE;
            setTint(x, y, z, Voxels.color(Voxels.TRON));
            return true;
        }
        // Battery: stores a charge from nearby sparks and releases it into conductors.
        if (id == Voxels.BTRY) {
            int at = idxI(x, y, z);
            int charge = self.exposure()[at] & 0xFF;
            if (near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.ELECTRON)) {
                if (charge < 255) self.exposure()[at] = (byte) (charge + 1);
                return true;
            }
            if (charge > 0 && r.nextInt(8) == 0) {
                int d = conductorNeighbourDir(x, y, z);
                if (d >= 0) {
                    putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.SPRK, 300.0F);
                    self.exposure()[at] = (byte) Math.max(0, charge - 12);
                    return true;
                }
            } else if (r.nextInt(45) == 0) {
                int d = conductorNeighbourDir(x, y, z);
                if (d >= 0) putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.SPRK, 300.0F);
            }
            if (t > 300.0F || lazBurnSpec(t)) {
                put(x, y, z, 0, AMBIENT);
                explode(x, y, z, 3, Boom.Kind.CHEMICAL, Voxels.color(id));
                return true;
            }
        }

        // Electrode: a passive relay that passes a spark on to the next conductor.
        if (id == Voxels.ETRD) {
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.ELECTRON, Voxels.LIGH, Voxels.THDR);
            if (d >= 0 && r.nextInt(2) == 0) {
                int out = conductorNeighbourDir(x, y, z);
                if (out < 0) out = randomNeighbour(x, y, z, 0);
                if (out >= 0) {
                    int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                    putReact(x + DX[out], y + DY[out], z + DZ[out],
                            nid == Voxels.ELECTRON ? Voxels.ELECTRON : Voxels.SPRK, 300.0F);
                    return true;
                }
            }
        }

        // Black hole: a hungry singularity. It drags matter in and erases it.
        if (id == Voxels.BHOL) {
            addPressure(x, y, z, -1.5F);
            if (r.nextInt(3) == 0) {
                int d = matterNeighbourDir(x, y, z, Voxels.BHOL);
                if (d >= 0) {
                    int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                    if (nid != Voxels.WHOL && nid != Voxels.SING && nid != Voxels.SHLD
                            && !Voxels.isWall(nid)) {
                        put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                        return true;
                    }
                }
            }
            for (int d = 0; d < 6; d++) if (r.nextInt(4) == 0 && pullIn(x, y, z, d)) return true;
        }

        // White hole: the mirror image. It ejects matter and drives pressure outward.
        if (id == Voxels.WHOL) {
            addPressure(x, y, z, 1.5F);
            if (r.nextInt(4) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) {
                    int product = r.nextBoolean() ? Voxels.DUST : Voxels.PHOTON;
                    putReact(x + DX[d], y + DY[d], z + DZ[d], product, 120.0F);
                    return true;
                }
            }
            for (int d = 0; d < 6; d++) if (r.nextInt(5) == 0 && shoveOut(x, y, z, d)) return true;
        }

        // Singularity: a gravity well that pulls matter together but does not erase it.
        if (id == Voxels.SING) {
            addPressure(x, y, z, -1.2F);
            if (r.nextInt(2) == 0) {
                int d = r.nextInt(6);
                if (pullIn(x, y, z, d)) { busy = true; return true; }
            }
            if (r.nextInt(40) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.GRAVITON, 22.0F);
            }
        }

        // Gravity: convulse inward / implosion pulse. No chemical reactions with other materials.
        if (id == Voxels.GRAVITY) {
            int gi = idxI(x, y, z);
            self.press()[gi] = clampPressure(self.press()[gi] - 0.8F); // self-only, no neighbor chemistry side effects
            if (r.nextInt(3) == 0) {
                int d = r.nextInt(6);
                if (pullIn(x, y, z, d)) { busy = true; return true; }
            }
            return false;
        }

        // Titanium: strong refractory metal and a good heat path.
        if (id == Voxels.TTAN) {
            if (r.nextInt(3) == 0) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) > 0) {
                    float nt = temp(nx, ny, nz);
                    float avg = (t + nt) * 0.5F;
                    setTemp(x, y, z, avg);
                    setTemp(nx, ny, nz, avg);
                }
            }
            if (t > 1660.0F && r.nextInt(25) == 0) { morph(x, y, z, Voxels.MOLTEN_IRON); return true; }
        }

        // Rock: melts to lava, and acid eats it into sand.
        if (id == Voxels.ROCK) {
            int a = randomNeighbour(x, y, z, Voxels.ACID);
            if (a >= 0 && r.nextInt(8) == 0) {
                put(x + DX[a], y + DY[a], z + DZ[a], 0, AMBIENT);
                morph(x, y, z, Voxels.SAND_ELEMENT);
                return true;
            }
            if (t > 1100.0F && r.nextInt(30) == 0) { morph(x, y, z, Voxels.LAVA_ELEMENT); return true; }
        }

        // Vibrating solid: shakes itself and shatters brittle neighbours.
        if (id == Voxels.VRSS) {
            if (r.nextInt(8) == 0) addPressure(x, y, z, 0.1F);
            int d = randomNeighbourAny(x, y, z, Voxels.GLASS, Voxels.ICE, Voxels.RIME,
                    Voxels.NICE, Voxels.BGLA, Voxels.CLAY, Voxels.BRICK);
            if (d >= 0 && r.nextInt(9) == 0) {
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.DUST);
                return true;
            }
            if (t > 1200.0F && r.nextInt(25) == 0) { morph(x, y, z, Voxels.GLASS); return true; }
        }

        // Nitrogen ice: a very cold solid that freezes water and sublimes when warm.
        if (id == Voxels.NICE) {
            setTemp(x, y, z, Math.min(t, -80.0F));
            addAirHeat(x, y, z, -15.0F);
            int w = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (w >= 0) {
                put(x + DX[w], y + DY[w], z + DZ[w], Voxels.ICE, -30.0F);
                return true;
            }
            if (t > 0.0F && r.nextInt(25) == 0) { morph(x, y, z, Voxels.NOBLE_GAS); return true; }
        }

        // Vent: blows a steady updraft.
        if (id == Voxels.VENT) {
            if (r.nextInt(6) == 0) addWind(x, y, z, 0.0F, 0.8F, 0.0F);
        }

        // Vacuum: pulls gases in and holds a low-pressure pocket.
        if (id == Voxels.VACU) {
            addPressure(x, y, z, -0.4F);
            if (r.nextInt(6) == 0) {
                int d = fluidNeighbourDir(x, y, z);
                if (d >= 0) {
                    int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                    if (Voxels.kind(nid) == Voxels.K.GAS) {
                        put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                        addPressure(x, y, z, -0.1F);
                        return true;
                    }
                }
            }
        }

        // Heat conductor: quickly shares temperature with its neighbours.
        if (id == Voxels.HEAC) {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) > 0) {
                    float nt = temp(nx, ny, nz);
                    float avg = (t + nt) * 0.5F;
                    setTemp(x, y, z, avg);
                    setTemp(nx, ny, nz, avg);
                }
            }
        }

        // Shield: absorbs energy, fire and pressure before they reach what is behind it.
        if (id == Voxels.SHLD) {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                int nid = get(nx, ny, nz);
                if (nid > 0 && (Voxels.isEnergy(nid) || nid == Voxels.SPRK || nid == Voxels.FLAME)) {
                    put(nx, ny, nz, 0, AMBIENT);
                    addPressure(x, y, z, -0.2F);
                    return true;
                }
            }
            if (Math.abs(p) > 10.0F) addPressure(x, y, z, -p * 0.25F);
        }

        // Filter: traps smoke, dust and poison while letting clean gases pass.
        if (id == Voxels.FILT) {
            int d = randomNeighbourAny(x, y, z, Voxels.DUST, Voxels.SMOKE, Voxels.FOG,
                    Voxels.POISON_GAS, Voxels.RAD_STEAM);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
        }

        // Pipe: carries a gas or liquid straight through to the opposite side.
        if (id == Voxels.PIPE) {
            if (r.nextInt(3) == 0 && pipeTransfer(x, y, z)) return true;
        }

        // Pump: pressurises and actually pushes fluids along.
        if (id == Voxels.PUMP) {
            if (r.nextInt(8) == 0) addPressure(x, y, z, 0.6F);
            if (r.nextInt(5) == 0) {
                int d = fluidNeighbourDir(x, y, z);
                if (d >= 0 && shoveOut(x, y, z, d)) return true;
            }
        }

        // Storage: swallows loose gas and dust, then releases it as clean matter.
        if (id == Voxels.STOR) {
            int at2 = idxI(x, y, z);
            int stored = self.exposure()[at2] & 0xFF;
            if (stored < 240 && r.nextInt(8) == 0) {
                int d = fluidNeighbourDir(x, y, z);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                    self.exposure()[at2] = (byte) (stored + 1);
                    return true;
                }
            }
            if (stored > 0 && r.nextInt(18) == 0) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) {
                    putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.DUST, 60.0F);
                    self.exposure()[at2] = (byte) (stored - 1);
                    return true;
                }
            }
        }

        // Repel: pushes loose matter away from itself.
        if (id == Voxels.RPEL) {
            if (r.nextInt(8) == 0) {
                for (int d = 0; d < 6; d++) {
                    if (r.nextInt(2) == 0 && shoveOut(x, y, z, d)) return true;
                }
            }
            if (r.nextInt(16) == 0) addPressure(x, y, z, 0.25F);
        }

        // Delay: holds a signal for a short countdown before passing it on.
        if (id == Voxels.DLAY) {
            int at2 = idxI(x, y, z);
            int held = self.exposure()[at2] & 0xFF;
            if (poweredHere(x, y, z)) {
                self.exposure()[at2] = (byte) 1;
                return true;
            }
            if (held > 0) {
                if (held >= 8) {
                    int d = randomNeighbour(x, y, z, 0);
                    if (d >= 0) putReact(x + DX[d], y + DY[d], z + DZ[d], Voxels.SPRK, 300.0F);
                    self.exposure()[at2] = 0;
                } else {
                    self.exposure()[at2] = (byte) (held + 1);
                }
                return true;
            }
        }

        // Detector: watches for passing energy and fires a spark.
        if (id == Voxels.DTEC) {
            if (nearEnergy(x, y, z) && r.nextInt(6) == 0) {
                specCreateSparks(x, y, z, 1);
                return true;
            }
        }

        // Temperature sensor.
        if (id == Voxels.TSNS) {
            if (t > 200.0F && r.nextInt(8) == 0) { specCreateSparks(x, y, z, 1); return true; }
        }

        // Pressure sensor.
        if (id == Voxels.PSNS) {
            if (Math.abs(p) > 5.0F && r.nextInt(8) == 0) { specCreateSparks(x, y, z, 1); return true; }
        }

        // Life sensor: spots plants, seeds and living tissue.
        if (id == Voxels.LSNS) {
            int d = randomNeighbourAny(x, y, z, Voxels.PLANT, Voxels.LEAF, Voxels.SEED,
                    Voxels.WORM, Voxels.BLOOD, Voxels.VIRUS, Voxels.MYCELIUM, Voxels.MUSHROOM);
            if (d >= 0 && r.nextInt(8) == 0) { specCreateSparks(x, y, z, 1); return true; }
        }

        // Accelerator: adds wind to speed loose particles up.
        if (id == Voxels.ACEL) {
            if (r.nextInt(10) == 0) {
                addWind(x, y, z, (r.nextFloat() - 0.5F) * 0.8F,
                        (r.nextFloat() - 0.5F) * 0.8F, (r.nextFloat() - 0.5F) * 0.8F);
            }
        }

        // Decelerator: brakes matter and bleeds off pressure.
        if (id == Voxels.DCEL) {
            if (r.nextInt(10) == 0) {
                addPressure(x, y, z, -0.2F);
                for (int d = 0; d < 6; d++) {
                    if (r.nextInt(3) == 0) addPressure(x + DX[d], y + DY[d], z + DZ[d], -0.1F);
                }
            }
        }

        // Frame: inert structural voxel; it neither moves nor reacts.
        if (id == Voxels.FRME) return false;

        // Piston: shoves everything around it one cell outward when powered.
        if (id == Voxels.PSTN) {
            if (poweredHere(x, y, z)) {
                for (int d = 0; d < 6; d++) if (shoveOut(x, y, z, d)) return true;
            }
        }

        // Breakable clone: copies its neighbour, but wears out and breaks.
        if (id == Voxels.BCLN) {
            if (r.nextInt(25) == 0) {
                int src = matterNeighbourDir(x, y, z, Voxels.BCLN);
                int dst = randomNeighbour(x, y, z, 0);
                if (src >= 0 && dst >= 0) {
                    int nid = get(x + DX[src], y + DY[src], z + DZ[src]);
                    if (!Voxels.isWall(nid) && nid != Voxels.VOID) {
                        putReact(x + DX[dst], y + DY[dst], z + DZ[dst], nid,
                                temp(x + DX[src], y + DY[src], z + DZ[src]));
                        if (r.nextInt(8) == 0) put(x, y, z, 0, AMBIENT);
                        return true;
                    }
                }
            }
        }

        // Powered clone: copies only while it is receiving power.
        if (id == Voxels.PCLN) {
            if (poweredHere(x, y, z) && r.nextInt(20) == 0) {
                int src = matterNeighbourDir(x, y, z, Voxels.PCLN);
                int dst = randomNeighbour(x, y, z, 0);
                if (src >= 0 && dst >= 0) {
                    int nid = get(x + DX[src], y + DY[src], z + DZ[src]);
                    if (!Voxels.isWall(nid) && nid != Voxels.VOID) {
                        putReact(x + DX[dst], y + DY[dst], z + DZ[dst], nid,
                                temp(x + DX[src], y + DY[src], z + DZ[src]));
                        return true;
                    }
                }
            }
        }

        // Heat switch: closes a circuit once it is hot enough.
        if (id == Voxels.HSWC) {
            if (t > 200.0F) {
                if (r.nextInt(10) == 0) { specCreateSparks(x, y, z, 1); return true; }
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) > 0) {
                    float nt = temp(nx, ny, nz);
                    float avg = (t + nt) * 0.5F;
                    setTemp(x, y, z, avg);
                    setTemp(nx, ny, nz, avg);
                }
            }
        }

        // Force ray: a powered emitter that shoves matter away in a burst.
        if (id == Voxels.FRAY) {
            if (poweredHere(x, y, z)) {
                for (int d = 0; d < 6; d++) if (shoveOut(x, y, z, d)) return true;
            }
        }

        // Powered pipe: pipe throughput gated by power.
        if (id == Voxels.PPIP) {
            if (poweredHere(x, y, z) && r.nextInt(2) == 0 && pipeTransfer(x, y, z)) return true;
        }

        // Powered void: deletes matter only while powered.
        if (id == Voxels.PVOD) {
            if (poweredHere(x, y, z)) {
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    int nid = get(nx, ny, nz);
                    if (nid > 0 && nid != Voxels.PVOD && !Voxels.isWall(nid)) {
                        put(nx, ny, nz, 0, AMBIENT);
                        return true;
                    }
                }
            }
        }

        // Powered breakable clone: clones while powered, then burns itself out.
        if (id == Voxels.PBCN) {
            int at2 = idxI(x, y, z);
            if (poweredHere(x, y, z) && r.nextInt(18) == 0) {
                int src = matterNeighbourDir(x, y, z, Voxels.PBCN);
                int dst = randomNeighbour(x, y, z, 0);
                if (src >= 0 && dst >= 0) {
                    int nid = get(x + DX[src], y + DY[src], z + DZ[src]);
                    if (!Voxels.isWall(nid) && nid != Voxels.VOID) {
                        putReact(x + DX[dst], y + DY[dst], z + DZ[dst], nid,
                                temp(x + DX[src], y + DY[src], z + DZ[src]));
                        int used = (self.exposure()[at2] & 0xFF) + 1;
                        if (used >= 12) {
                            put(x, y, z, 0, AMBIENT);
                        } else {
                            self.exposure()[at2] = (byte) used;
                        }
                        return true;
                    }
                }
            }
        }

        // Velocity sensor: spots a fast particle next door.
        if (id == Voxels.VSNS) {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (inParentBlock(nx, ny, nz) && speedAt(nx, ny, nz) > 0.5F
                        && r.nextInt(6) == 0) {
                    specCreateSparks(x, y, z, 1);
                    return true;
                }
            }
        }

        // Linear detector: watches both ends of the X axis for travelling energy.
        if (id == Voxels.LDTC) {
            for (int s = -1; s <= 1; s += 2) {
                int nx = x + 2 * s;
                int nid = get(nx, y, z);
                if (nid > 0 && (Voxels.isEnergy(nid) || nid == Voxels.SPRK) && r.nextInt(6) == 0) {
                    specCreateSparks(x, y, z, 1);
                    return true;
                }
            }
        }

        // Invisible sensor: trips on any matter that touches it.
        if (id == Voxels.INVS) {
            if (r.nextInt(20) == 0) {
                int d = matterNeighbourDir(x, y, z, Voxels.INVS);
                if (d >= 0) { specCreateSparks(x, y, z, 1); return true; }
            }
        }

        // Damage: a cursed voxel that hurts living things and scorches matter.
        if (id == Voxels.DMG) {
            setTemp(x, y, z, Math.max(t, 200.0F));
            if (r.nextInt(16) == 0) addPressure(x, y, z, 0.2F);
            if (r.nextInt(16) == 0) hurtNearby(x, y, z, 1.0F);
        }

        // 5. Reactions that create sparks
        if (id == Voxels.BASE && near(x, y, z, Voxels.ACID) && r.nextInt(20) == 0) { specCreateSparks(x,y,z,1); }
        if (id == Voxels.GLOW && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) { specCreateSparks(x,y,z,1); }
        if (id == Voxels.LAVA_ELEMENT && near(x, y, z, Voxels.COAL_DUST) && r.nextInt(20) == 0) { specCreateSparks(x,y,z,1); }
        if (id == Voxels.LITHIUM && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(15) == 0) { specCreateSparks(x,y,z,2 + r.nextInt(3)); }
        if (id == Voxels.PLATINUM && near(x, y, z, Voxels.ISOTOPE_Z) && r.nextInt(15) == 0) { specCreateSparks(x,y,z,2 + r.nextInt(3)); }
        if (id == Voxels.ACID && near(x, y, z, Voxels.NEUTRON) && r.nextInt(15) == 0) { specCreateSparks(x,y,z,2 + r.nextInt(3)); }
        if (id == Voxels.NITROGLYCERIN && near(x, y, z, Voxels.NEUTRON) && r.nextInt(15) == 0) { specCreateSparks(x,y,z,2 + r.nextInt(3)); }
        // DESTRUCTIVE+DEUTERIUM spark: skipped (element not present)

        // 2. Nuclear (all consume neutron)
        if (near(x, y, z, Voxels.NEUTRON)) {
            int nd = randomNeighbour(x, y, z, Voxels.NEUTRON);
            if (nd >= 0) {
                int nx = x + DX[nd], ny = y + DY[nd], nz = z + DZ[nd];
                if (id == Voxels.PLATINUM && near(x, y, z, Voxels.ISOTOPE_Z) && r.nextInt(10) == 0) {
                    int zd = randomNeighbour(x, y, z, Voxels.ISOTOPE_Z);
                    if (zd >= 0) { put(x+DX[zd],y+DY[zd],z+DZ[zd],0,AMBIENT); put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.PLUTONIUM); return true; }
                }
                if (id == Voxels.PLANT && r.nextInt(20) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.WOOD); return true; }
                if (id == Voxels.COAL_DUST && r.nextInt(20) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.WOOD); return true; }
                if (id == Voxels.ACID && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.ISOTOPE_Z); return true; }
                if (id == Voxels.DIESEL && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.GAS); return true; }
                if (id == Voxels.NITROGLYCERIN && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.DIESEL); return true; }
                if (id == Voxels.DUST && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.FIREWORKS_POWDER); return true; }
                if (id == Voxels.ISOTOPE_ZS && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.ISOTOPE_Z); return true; }
                if (id == Voxels.BROKEN_VIBRANIUM && r.nextInt(15) == 0) { put(nx,ny,nz,0,AMBIENT); morph(x,y,z,Voxels.PHOTON); return true; }
            }
        }
        // Polonium + Protons -> Plutonium (consumes neutron? spec says "all consume the Neutron" under nuclear section heading - this one listed there; consumes proton/neutron context)
        if (id == Voxels.POLONIUM && near(x,y,z,Voxels.PROTON) && r.nextInt(15) == 0) {
            int pd = randomNeighbour(x,y,z,Voxels.PROTON); if (pd >= 0) { put(x+DX[pd],y+DY[pd],z+DZ[pd],0,AMBIENT); morph(x,y,z,Voxels.PLUTONIUM); return true; }
        }
        // Destructive + Deuterium -> Neutrons
        // DESTRUCTIVE+DEUTERIUM: skipped (element not present)
        // Glow + Water -> Deuterium
        if (id == Voxels.GLOW && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(25) == 0) {
            int wd = randomNeighbour(x,y,z,Voxels.WATER_ELEMENT); if (wd >= 0) { put(x+DX[wd],y+DY[wd],z+DZ[wd],0,AMBIENT); morph(x,y,z,Voxels.DEUTERIUM); return true; }
        }

        // 3. Material conversions
        if (id == Voxels.WOOD && t >= 200.0F && r.nextInt(18) == 0) { morph(x,y,z,Voxels.COAL_DUST); return true; }
        if (id == Voxels.SALT && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(12) == 0) {
            int wd = randomNeighbour(x,y,z,Voxels.WATER_ELEMENT);
            if (wd >= 0) { put(x+DX[wd],y+DY[wd],z+DZ[wd],0,AMBIENT); morph(x,y,z,Voxels.SALTWATER); return true; }
        }
        if (id == Voxels.CLAY && t >= 600.0F && r.nextInt(20) == 0) { morph(x,y,z,Voxels.BRICK); return true; }
        if (id == Voxels.SNOW && t <= -2.0F && p >= 2.0F && r.nextInt(25) == 0) { morph(x,y,z,Voxels.ICE); return true; }
        if (id == Voxels.STONE && t >= 1200.0F && r.nextInt(25) == 0) { morph(x,y,z,Voxels.LAVA_ELEMENT); return true; }
        // Liquid transmutations
        if (id == Voxels.OIL && t >= 220.0F && r.nextInt(22) == 0) { morph(x,y,z,Voxels.DIESEL); return true; }
        if (id == Voxels.OIL && near(x,y,z,Voxels.ACID) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.NAPALM); return true; }
        if (id == Voxels.DIESEL && near(x,y,z,Voxels.ACID) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.NAPALM); return true; }
        if (id == Voxels.WATER_ELEMENT && near(x,y,z,Voxels.SOAP) && r.nextInt(15) == 0) { morph(x,y,z,Voxels.BUBBLE_WATER); return true; }
        if (id == Voxels.SALTWATER && t >= 100.0F && r.nextInt(20) == 0) {
            int sd = randomNeighbour(x,y,z,0); if (sd >= 0) put(x+DX[sd],y+DY[sd],z+DZ[sd],Voxels.STEAM,110.0F);
            morph(x,y,z,Voxels.SALT); return true;
        }
        if (id == Voxels.DISTILLED_WATER && near(x,y,z,Voxels.SALT) && r.nextInt(12) == 0) { morph(x,y,z,Voxels.SALTWATER); return true; }
        if (id == Voxels.HEAVY_WATER && near(x,y,z,Voxels.ACID) && r.nextInt(25) == 0) { morph(x,y,z,Voxels.CAUS); return true; }
        if (id == Voxels.LIQUID_OXYGEN && near(x,y,z,Voxels.OIL) && r.nextInt(18) == 0) { morph(x,y,z,Voxels.NAPALM); return true; }
        if (id == Voxels.ACID && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(30) == 0) { morph(x,y,z,Voxels.DISTILLED_WATER); return true; }
        if (id == Voxels.LAVA_ELEMENT && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(18) == 0) {
            int wd = randomNeighbour(x,y,z,Voxels.WATER_ELEMENT);
            if (wd >= 0) put(x+DX[wd],y+DY[wd],z+DZ[wd],Voxels.STEAM,120.0F);
            morph(x,y,z,Voxels.STONE); return true;
        }
        // Explosive transmutations
        if (id == Voxels.GUNPOWDER && near(x,y,z,Voxels.OIL) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.NAPALM); return true; }
        if (id == Voxels.GUNPOWDER && near(x,y,z,Voxels.NITROGLYCERIN) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.TNT); return true; }
        if (id == Voxels.TNT && near(x,y,z,Voxels.OIL) && r.nextInt(25) == 0) { morph(x,y,z,Voxels.C4); return true; }
        if (id == Voxels.C4 && near(x,y,z,Voxels.ACID) && r.nextInt(25) == 0) { morph(x,y,z,Voxels.NITROGLYCERIN); return true; }
        if (id == Voxels.NITROGLYCERIN && near(x,y,z,Voxels.SALT) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.GUNPOWDER); return true; }
        if (id == Voxels.FIREWORKS_POWDER && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.SALT); return true; }
        if (id == Voxels.THERMITE && near(x,y,z,Voxels.ACID) && r.nextInt(25) == 0) { morph(x,y,z,Voxels.IRON); return true; }
        if (id == Voxels.LAVA_ELEMENT && near(x,y,z,Voxels.COAL_DUST) && r.nextInt(30) == 0) { morph(x,y,z,Voxels.SILICON); return true; }
        if (id == Voxels.WOOD && p < NEGATIVE_PRESSURE && r.nextInt(40) == 0) { morph(x,y,z,Voxels.BROKEN_COAL); return true; }
        if (id == Voxels.BROKEN_COAL && near(x,y,z,Voxels.BASE) && r.nextInt(20) == 0) { int bd=randomNeighbour(x,y,z,Voxels.BASE); if(bd>=0){put(x+DX[bd],y+DY[bd],z+DZ[bd],0,AMBIENT); morph(x,y,z,Voxels.GUNPOWDER); return true;} }
        if (id == Voxels.PASTE && near(x,y,z,Voxels.GEL) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.CLAY_DUST); return true; }
        if (id == Voxels.LITHIUM && near(x,y,z,Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) { int wd=randomNeighbour(x,y,z,Voxels.WATER_ELEMENT); if(wd>=0){put(x+DX[wd],y+DY[wd],z+DZ[wd],Voxels.HYDROGEN,120.0F); addAirHeat(x,y,z,80.0F); return true;} }
        if (id == Voxels.VIBRANIUM && near(x,y,z,Voxels.ANTI_AIR) && r.nextInt(20) == 0) { int ad=randomNeighbour(x,y,z,Voxels.ANTI_AIR); if(ad>=0){put(x+DX[ad],y+DY[ad],z+DZ[ad],0,AMBIENT); morph(x,y,z,Voxels.BROKEN_VIBRANIUM); return true;} }
        if (id == Voxels.BASE && near(x,y,z,Voxels.ACID) && r.nextInt(20) == 0) { int ad=randomNeighbour(x,y,z,Voxels.ACID); if(ad>=0){put(x+DX[ad],y+DY[ad],z+DZ[ad],0,AMBIENT); morph(x,y,z,Voxels.SALTWATER); return true;} }
        if (id == Voxels.POWDERED_QUARTZ && near(x,y,z,Voxels.CLAY_DUST) && t >= HIGH_HEAT && r.nextInt(20) == 0) { int cd=randomNeighbour(x,y,z,Voxels.CLAY_DUST); if(cd>=0){put(x+DX[cd],y+DY[cd],z+DZ[cd],0,AMBIENT); morph(x,y,z,Voxels.CERAMIC); return true;} }
        if (id == Voxels.GAS && near(x,y,z,Voxels.PLATINUM) && t >= EXTREME_HEAT && r.nextInt(20) == 0) { morph(x,y,z,Voxels.INSULATOR); return true; }
        if (id == Voxels.CLAY_DUST && near(x,y,z,Voxels.NITROGLYCERIN) && r.nextInt(20) == 0) { int nd=randomNeighbour(x,y,z,Voxels.NITROGLYCERIN); if(nd>=0){put(x+DX[nd],y+DY[nd],z+DZ[nd],0,AMBIENT); morph(x,y,z,Voxels.TNT); return true;} }
        if (id == Voxels.RESIST && near(x,y,z,Voxels.GUNPOWDER) && r.nextInt(20) == 0) { int gd=randomNeighbour(x,y,z,Voxels.GUNPOWDER); if(gd>=0){put(x+DX[gd],y+DY[gd],z+DZ[gd],0,AMBIENT); morph(x,y,z,Voxels.FIREWORKS_POWDER); return true;} }

        // 4. Material properties
        if (id == Voxels.CERAMIC) {
            if (t >= 1500.0F) { put(x,y,z,Voxels.GLASS,1500.0F); int d=randomNeighbour(x,y,z,0); if(d>=0) put(x+DX[d],y+DY[d],z+DZ[d],Voxels.LAVA_ELEMENT,1500.0F); specCreateSparks(x,y,z,2+r.nextInt(3)); return true; }
            if (near(x,y,z,Voxels.BASE) && r.nextInt(60) == 0) { morph(x,y,z,Voxels.CLAY_DUST); return true; }
            // Ceramic + Acid: nothing happens (explicit no-op by returning false)
        }
        if (id == Voxels.QUARTZ && near(x,y,z,Voxels.FIREWORKS_POWDER) && r.nextInt(20) == 0) { morph(x,y,z,Voxels.POWDERED_QUARTZ); return true; }
        if (id == Voxels.ISOTOPE_Z && (near(x,y,z,Voxels.PHOTON) || p < NEGATIVE_PRESSURE) && r.nextInt(15) == 0) { morph(x,y,z,Voxels.PHOTON); return true; }
        if (id == Voxels.RESIST) {
            if (near(x,y,z,Voxels.PHOTON) && r.nextInt(10) == 0) { morph(x,y,z,Voxels.RESIST_SOLID); return true; }
        }
        if (id == Voxels.RESIST_SOLID && near(x,y,z,Voxels.PHOTON) && r.nextInt(10) == 0) { morph(x,y,z,Voxels.RESIST); return true; }
        // Resist destroyed by Electrons or Spark
        if (id == Voxels.RESIST && (near(x,y,z,Voxels.ELECTRON) || near(x,y,z,Voxels.SPRK)) && r.nextInt(10) == 0) { put(x,y,z,0,AMBIENT); return true; }
        // Base neutralizes Acid, rusts conductive metals
        if (id == Voxels.BASE) {
            int ad=randomNeighbour(x,y,z,Voxels.ACID); if(ad>=0 && r.nextInt(20)==0){ put(x+DX[ad],y+DY[ad],z+DZ[ad],0,AMBIENT); morph(x,y,z,Voxels.SALTWATER); return true; }
            for (int m : new int[]{Voxels.IRON,Voxels.COPPER,Voxels.STEEL}) { int md=randomNeighbour(x,y,z,m); if(md>=0 && r.nextInt(40)==0){ morph(x+DX[md],y+DY[md],z+DZ[md],Voxels.RUST_POWDER); return true; } }
        }

        return false;
    }

    /** Kitchen-and-workshop chemistry that players would expect to work. */
    private boolean everydayReactions(int id, int x, int y, int z) {
        if (id == Voxels.SALT) {
            int d = randomNeighbourAny(x, y, z, Voxels.WATER_ELEMENT, Voxels.ICE);
            if (d >= 0 && r.nextInt(12) == 0) {      // salt dissolves, and melts ice
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.SALTWATER);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        } else if (id == Voxels.SALTWATER) {
            if (temp(x, y, z) >= 130.0F && r.nextInt(20) == 0) {   // boils off, leaving salt
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 130.0F);
                    morph(x, y, z, Voxels.SALT);
                    return true;
                }
            }
            int d = randomNeighbour(x, y, z, Voxels.IRON);
            if (d >= 0 && r.nextInt(150) == 0) {     // salt water rusts iron
                morph(x + DX[d], y + DY[d], z + DZ[d], Voxels.RUST_POWDER);
                return true;
            }
        } else if (id == Voxels.CLAY_DUST) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(10) == 0) {      // wet clay dust becomes clay
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                morph(x, y, z, Voxels.CLAY);
                return true;
            }
        } else if (id == Voxels.MOLTEN_ALUMINUM || id == Voxels.MOLTEN_TUNGSTEN) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(5) == 0) {       // quenching sets the metal
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 130.0F);
                morph(x, y, z, id == Voxels.MOLTEN_ALUMINUM ? Voxels.ALUMINUM : Voxels.TUNGSTEN);
                setTemp(x, y, z, 100.0F);
                return true;
            }
        } else if (id == Voxels.CO2) {
            int d = randomNeighbour(x, y, z, Voxels.FLAME);
            if (d >= 0 && r.nextInt(3) == 0) {       // carbon dioxide smothers fire
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SMOKE, 120.0F);
                return true;
            }
        }
        return false;
    }

    /**
     * Extra real-world chemistry that the older tables did not cover. Every branch is keyed by the
     * reacting voxel's own id, so unrelated elements pay only a handful of int comparisons.
     */
    private boolean worldChemistry(int id, int x, int y, int z) {
        // Every branch rolls its chance BEFORE touching neighbours: this runs for every reacting
        // voxel every tick, and scanning first made busy scenes pay for constant neighbour lookups.
        // Lightning fuses sand into glass (fulgurite).
        if (id == Voxels.SAND_ELEMENT) {
            if (r.nextInt(24) != 0) return false;
            int d = randomNeighbourAny(x, y, z, Voxels.SPRK, Voxels.ELECTRON);
            if (d < 0) return false;
            put(x, y, z, Voxels.GLASS, 900.0F);
            return true;
        }
        // Dry ice in water: the water is chilled hard and its vapour condenses into dense fog.
        if (id == Voxels.DRY_ICE) {
            if (r.nextInt(36) != 0) return false;
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d < 0) return false;
            setTemp(x + DX[d], y + DY[d], z + DZ[d], -40.0F);
            int e = randomNeighbour(x, y, z, 0);
            if (e >= 0) put(x + DX[e], y + DY[e], z + DZ[e], Voxels.FOG, -20.0F);
            return true;
        }
        // Sugar caramelises and chars when heated: carbon residue plus steam.
        if (id == Voxels.GLUCOSE) {
            if (r.nextInt(8) != 0 || temp(x, y, z) < 220.0F) return false;
            put(x, y, z, Voxels.CARBON, 260.0F);
            int d = randomNeighbour(x, y, z, 0);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 130.0F);
            return true;
        }
        // Fischer-Tropsch: carbon and hydrogen under heat and pressure form a hydrocarbon (oil).
        if (id == Voxels.CARBON) {
            if (pressure(x, y, z) < 25.0F || temp(x, y, z) < 280.0F || r.nextInt(18) != 0) return false;
            int d = randomNeighbour(x, y, z, Voxels.HYDROGEN);
            if (d < 0) return false;
            put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            morph(x, y, z, Voxels.OIL);
            return true;
        }
        // Ozone oxidises toxic gas into carbon dioxide and breathable oxygen.
        if (id == Voxels.OZONE) {
            if (r.nextInt(6) != 0) return false;
            int d = randomNeighbour(x, y, z, Voxels.POISON_GAS);
            if (d < 0) return false;
            put(x + DX[d], y + DY[d], z + DZ[d], Voxels.CO2, 40.0F);
            morph(x, y, z, Voxels.OXYGEN);
            return true;
        }
        // Water slowly erodes rock into sand/stone (TPT WATR + ROCK).
        if (id == Voxels.WATER_ELEMENT) {
            if (r.nextInt(1500) != 0 || !near(x, y, z, Voxels.ROCK)) return false;
            int d = randomNeighbour(x, y, z, Voxels.ROCK);
            if (d < 0) return false;
            put(x + DX[d], y + DY[d], z + DZ[d],
                    r.nextInt(3) == 0 ? Voxels.SAND_ELEMENT : Voxels.STONE, AMBIENT);
            return true;
        }
        // Rust needs oxygen as well as water; iron in both corrodes faster than in water alone.
        if (id == Voxels.IRON) {
            if (r.nextInt(70) != 0) return false;
            if (!near(x, y, z, Voxels.OXYGEN) || !near(x, y, z, Voxels.WATER_ELEMENT)) return false;
            morph(x, y, z, Voxels.RUST_POWDER);
            return true;
        }
        return false;
    }

    /**
     * Chemistry for the appended periodic-table elements. Each rule is a real-world reaction
     * expressed with voxels this sim already has.
     */
    private boolean periodicReactions(int id, int x, int y, int z) {
        float t = temp(x, y, z);
        // 2 Mg + O2 -> 2 MgO (brilliant white flame); Mg + 2 H2O -> Mg(OH)2 + H2 when hot.
        if (id == Voxels.MAGNESIUM) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0 && (t >= 500.0F || near(x, y, z, Voxels.FLAME)) && r.nextInt(4) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.FLAME, 1800.0F);
                if (r.nextBoolean()) putProductNear(x, y, z, Voxels.BASE, 600.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && t >= 80.0F && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 120.0F);
                morph(x, y, z, Voxels.BASE);
                return true;
            }
        }
        // 4 B + 3 O2 -> 2 B2O3; with sand and heat that is borosilicate glass.
        if (id == Voxels.BORON) {
            int d = randomNeighbourAny(x, y, z, Voxels.OXYGEN, Voxels.SAND_ELEMENT);
            if (d >= 0 && t >= 600.0F && r.nextInt(6) == 0) {
                if (get(x + DX[d], y + DY[d], z + DZ[d]) == Voxels.SAND_ELEMENT) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.GLASS, 1200.0F);
                }
                put(x, y, z, Voxels.FLAME, 1300.0F); // boron burns green
                return true;
            }
        }
        // White phosphorus self-ignites in air (~34 C) -> P4O10 smoke.
        if (id == Voxels.PHOSPHORUS && t >= 40.0F && r.nextInt(3) == 0) {
            put(x, y, z, Voxels.FLAME, 900.0F);
            putProductNear(x, y, z, Voxels.POISON_GAS, 300.0F);
            return true;
        }
        // S + O2 -> SO2; S + Fe/Cu + heat -> metal sulfide; H2S is the rotten-egg gas.
        if (id == Voxels.SULFUR) {
            int d = randomNeighbour(x, y, z, Voxels.OXYGEN);
            if (d >= 0 && (t >= 230.0F || near(x, y, z, Voxels.FLAME)) && r.nextInt(5) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.FLAME, 700.0F);
                setTint(x, y, z, 0x3366FF); // sulfur flames burn blue (Kawah Ijen)
                putProductNear(x, y, z, Voxels.POISON_GAS, 200.0F);
                return true;
            }
            d = randomNeighbourAny(x, y, z, Voxels.IRON, Voxels.COPPER);
            if (d >= 0 && t >= 200.0F && r.nextInt(12) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.BROKEN_METAL, 150.0F);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
        }
        // Cl2 + 2 Na -> 2 NaCl; H2 + Cl2 -> 2 HCl (explosive in light).
        if (id == Voxels.CHLORINE) {
            int d = randomNeighbourAny(x, y, z, Voxels.SODIUM, Voxels.HYDROGEN);
            if (d >= 0 && r.nextInt(6) == 0) {
                int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                if (nid == Voxels.SODIUM) {
                    put(x, y, z, Voxels.SALT, 200.0F);
                    putProductNear(x, y, z, Voxels.FLAME, 500.0F);
                } else {
                    put(x, y, z, Voxels.ACID, 120.0F);
                }
                return true;
            }
        }
        // 2 K + 2 H2O -> 2 KOH + H2, violently (lilac flame).
        if (id == Voxels.POTASSIUM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                put(x, y, z, Voxels.FLAME, 700.0F);
                putProductNear(x, y, z, Voxels.HYDROGEN, 300.0F);
                putProductNear(x, y, z, Voxels.BASE, 100.0F);
                return true;
            }
        }
        // Ca + 2 H2O -> Ca(OH)2 + H2 (steady fizz).
        if (id == Voxels.CALCIUM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(10) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 60.0F);
                morph(x, y, z, Voxels.BASE);
                return true;
            }
        }
        // Zn + 2 HCl -> ZnCl2 + H2.
        if (id == Voxels.ZINC) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 80.0F);
                return true;
            }
        }
        // Ag tarnishes with sulfur (Ag2S) and kills microbes.
        if (id == Voxels.SILVER) {
            int d = randomNeighbour(x, y, z, Voxels.SULFUR);
            if (d >= 0 && r.nextInt(14) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.DYST, 40.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.VIRUS);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
        }
        // Lead resists water but is attacked by acid; the metal is toxic.
        if (id == Voxels.LEAD) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(16) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.HYDROGEN, 60.0F);
                morph(x, y, z, Voxels.DYST);
                return true;
            }
        }
        // Iodine sublimes into a violet vapour when heated (114 C melting point).
        if (id == Voxels.IODINE && t >= 114.0F && r.nextInt(12) == 0) {
            put(x, y, z, Voxels.POISON_GAS, 120.0F);
            return true;
        }
        return false;
    }

    /* ---- structural stress and phosphorescence ---- */

    private byte[] supportSeen;
    private byte supportGen;

    /** True when a solid's connected span reaches an anchor (a full world block). */
    private boolean structurallySupported(int x, int y, int z) {
        int size = sn * sn * sn;
        if (supportSeen == null || supportSeen.length != size) supportSeen = new byte[size];
        if (++supportGen == 0) { java.util.Arrays.fill(supportSeen, (byte) 0); supportGen = 1; }
        int[] queue = new int[128];
        int head = 0, tail = 0;
        int start = idxI(x, y, z);
        queue[tail++] = start;
        supportSeen[start] = supportGen;
        while (head < tail) {
            int at = queue[head++];
            int lx = at % sn, ly = (at / sn) % sn, lz = at / (sn * sn);
            for (int d = 0; d < 6; d++) {
                int nx = lx + DX[d], ny = ly + DY[d], nz = lz + DZ[d];
                if (nx < 0 || nx >= sn || ny < 0 || ny >= sn || nz < 0 || nz >= sn) {
                    if (get(nx, ny, nz) < 0) return true; // anchored to a full world block
                    continue;
                }
                int ni = idxI(nx, ny, nz);
                int nid = self.c()[ni];
                if (nid <= 0) continue;
                Voxels.K k = Voxels.kind(nid);
                if (k != Voxels.K.STATIC && k != Voxels.K.POWDER) continue;
                if (supportSeen[ni] == supportGen) continue;
                supportSeen[ni] = supportGen;
                if (tail < queue.length) queue[tail++] = ni;
            }
        }
        return false;
    }

    /** Brittle building solids break once their span has no support within reach. */
    private boolean structuralStress(int id, int x, int y, int z) {
        if (!Voxels.structural(id) || r.nextInt(140) != 0) return false;
        if (structurallySupported(x, y, z)) return false;
        int rubble = id == Voxels.GLASS ? Voxels.SAND_ELEMENT
                : (id == Voxels.BRICK || id == Voxels.CERAMIC) ? Voxels.CLAY_DUST
                : id == Voxels.QUARTZ ? Voxels.POWDERED_QUARTZ : Voxels.BROKEN_METAL;
        morph(x, y, z, rubble);
        return true;
    }

    /** Glow materials store nearby light and keep emitting after it is gone (phosphorescence). */
    private boolean phosphorescence(int id, int x, int y, int z) {
        if (id != Voxels.GLOWSTONE && id != Voxels.GLOW) return false;
        if (r.nextInt(4) != 0) return false;
        int at = idxI(x, y, z);
        int ch = self.charge()[at] & 0xFF;
        boolean lit = near(x, y, z, Voxels.PHOTON) || near(x, y, z, Voxels.BLUE_PHOTON)
                || near(x, y, z, Voxels.RED_PHOTON) || near(x, y, z, Voxels.LIGH)
                || near(x, y, z, Voxels.SPRK) || near(x, y, z, Voxels.FLAME)
                || near(x, y, z, Voxels.GLOW_MOTE) || temp(x, y, z) > 400.0F;
        if (lit && ch < 240) {
            self.charge()[at] = (byte) Math.min(255, ch + 16);
            busy = true;
            return true;
        }
        if (ch > 0) {
            if (r.nextBoolean()) self.charge()[at] = (byte) (ch - 1);
            if (r.nextInt(8) == 0) putProductNear(x, y, z, Voxels.GLOW_MOTE, AMBIENT);
            busy = true;
            return true;
        }
        return false;
    }

    /** Tri-state result of an extracted reaction family. */
    private static final int RX_NONE = 0, RX_TRUE = 1, RX_FALSE = 2;

    /**
     * The major-element reaction family (lava, water, steam, flame, mercury, radioactive),
     * extracted verbatim from reactInner so the parent method stays under HotSpot's 8000-byte
     * huge-method limit and can be JIT-compiled. Returns RX_TRUE/RX_FALSE to end reactInner
     * exactly where the original returned true/false, or RX_NONE to continue down the chain.
     * Every rule, random draw and its order are unchanged.
     */
    private int reactMajor(int id, int x, int y, int z, int at, long pre) {
        if (id == Voxels.LAVA_ELEMENT) {
            if (rxSample) { long now = System.nanoTime(); rxpNs[RXP_LAVA] += now - pre; rxpN[RXP_LAVA]++; }
            long lvTp = rxSample ? System.nanoTime() : 0L;
            // MC rule: lava poured *onto* water quenches into cobblestone (never the other way round)
            if (get(x, y - 1, z) == Voxels.WATER_ELEMENT) {
                morph(x, y, z, Voxels.STONE);
                put(x, y - 1, z, Voxels.STEAM, 150.0F);
                addPressure(x, y, z, 12.0F);
                // cobblestone: rare, but common enough that you actually see it
                quenchDrop(x, y, z);
                addAirHeat(x, y, z, 60.0F);
                return RX_TRUE;
            }
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (rxSample) { long now = System.nanoTime(); lvNs[0] += now - lvTp; lvN[0]++; lvTp = now; }
            if (d >= 0 && r.nextFloat() < Voxels.reactionChance(Voxels.LAVA_ELEMENT, Voxels.WATER_ELEMENT, 0.16F)) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 120.0F);
                morph(x, y, z, Voxels.STONE);
                addPressure(x, y, z, 8.0F);
                addAirHeat(x, y, z, 40.0F);
                dropVanilla(self.blockPos(), new ItemStack(Items.STONE), 0.10F);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.SAND_ELEMENT);
            if (rxSample) { long now = System.nanoTime(); lvNs[1] += now - lvTp; lvN[1]++; lvTp = now; }
            if (d >= 0 && r.nextFloat() < Voxels.reactionChance(Voxels.LAVA_ELEMENT, Voxels.SAND_ELEMENT, 0.08F)) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.GLASS, 900.0F);
                dropVanilla(self.blockPos(), new ItemStack(Items.GLASS), 0.10F);
                return RX_FALSE;
            }
            for (int i = 0; i < 6; i++) {
                int t = get(x + DX[i], y + DY[i], z + DZ[i]);
                if ((t == Voxels.OIL || t == Voxels.NAPALM || t == Voxels.WAX) && r.nextInt(8) == 0) {
                    put(x + DX[i], y + DY[i], z + DZ[i], Voxels.FLAME);
                }
            }
            if (rxSample) { long now = System.nanoTime(); lvNs[2] += now - lvTp; lvN[2]++; lvTp = now; }
            worldReactions(id, x, y, z);
            if (rxSample) { long now = System.nanoTime(); lvNs[3] += now - lvTp; lvN[3]++; lvTp = now; }
            if (rxSample) { lvNs[4] += System.nanoTime() - lvTp; lvN[4]++; }
            return RX_FALSE;
        }
        if (id == Voxels.SAND_ELEMENT) {
            if (near(x, y, z, Voxels.LAVA_ELEMENT)
                    && r.nextFloat() < Voxels.reactionChance(Voxels.SAND_ELEMENT, Voxels.LAVA_ELEMENT, 0.06F)) {
                morph(x, y, z, Voxels.GLASS);
                dropVanilla(self.blockPos(), new ItemStack(Items.GLASS), 0.10F);
                return RX_TRUE;
            }
            return RX_FALSE;
        }
        if (id == Voxels.WATER_ELEMENT) {
            if (rxSample) { long now = System.nanoTime(); rxpNs[RXP_WATER] += now - pre; rxpN[RXP_WATER]++; }
            // MC rule: water flowing onto lava makes obsidian; the reverse (lava on water) is cobblestone
            if (get(x, y - 1, z) == Voxels.LAVA_ELEMENT) {
                put(x, y, z, Voxels.STEAM, 200.0F);
                morph(x, y - 1, z, Voxels.STONE);
                addPressure(x, y, z, 10.0F);
                // cobblestone: rare, but common enough that you actually see it
                quenchDrop(x, y, z);
                return RX_TRUE;
            }
            // put out fire / boil
            if (near(x, y, z, Voxels.FLAME) && r.nextInt(3) == 0) {
                put(x, y, z, Voxels.STEAM, 120.0F);
                int d = randomNeighbour(x, y, z, Voxels.FLAME);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 120.0F);
                return RX_TRUE;
            }
            // water + lava handled on lava side; also cool adjacent lava slowly
            int d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x, y, z, Voxels.STEAM, 200.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STONE, 400.0F);
                return RX_TRUE;
            }
            return RX_FALSE;
        }
        if (id == Voxels.STEAM) {
            // Cool steam wets soot into fog while the steam itself condenses into a droplet.
            int smoke = randomNeighbour(x, y, z, Voxels.SMOKE);
            if (smoke >= 0 && self.t()[at] <= 140.0F && r.nextInt(24) == 0) {
                put(x + DX[smoke], y + DY[smoke], z + DZ[smoke], Voxels.FOG, 45.0F);
                morph(x, y, z, Voxels.WATER_ELEMENT);
                return RX_TRUE;
            }
            // condense on ice / cold ceiling
            int d = randomNeighbour(x, y, z, Voxels.ICE);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 20.0F);
                return RX_TRUE;
            }
            // natural cool-down is phase(); an occasional drip only from genuinely cold steam
            if (self.t()[at] <= 60 && r.nextInt(600) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 40.0F);
                return RX_TRUE;
            }
            return RX_FALSE;
        }
        if (id == Voxels.FLAME) {
            int steam = randomNeighbour(x, y, z, Voxels.STEAM);
            if (steam >= 0 && r.nextInt(40) == 0) {
                put(x + DX[steam], y + DY[steam], z + DZ[steam], Voxels.FOG, 90.0F);
                put(x, y, z, Voxels.SMOKE, 120.0F);
                return RX_TRUE;
            }
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(16) == 0) {
                // Water extinguishes fire cleanly. Drowned powder must not turn into smoke.
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 120.0F);
                put(x, y, z, 0, AMBIENT);
                return RX_TRUE;
            }
            // ignite flammables (PT fire spread), throttled by a per-tick fire budget
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i], ny = y + DY[i], nz = z + DZ[i];
                int t = get(nx, ny, nz);
                if ((t == Voxels.OIL || t == Voxels.NAPALM || t == Voxels.COAL_DUST
                        || t == Voxels.GUNPOWDER || t == Voxels.WAX || t == Voxels.FUSE
                        || t == Voxels.DIESEL || t == Voxels.SAWDUST || t == Voxels.LEAF
                        || t == Voxels.VINE || t == Voxels.PLANT) && r.nextInt(5) == 0) {
                    if (!allowIgnition()) break;
                    put(nx, ny, nz, Voxels.FLAME, 700.0F);
                    return RX_TRUE;
                }
            }
            worldReactions(id, x, y, z);
            // die into smoke (Powder Toy fire leaves SMKE)
            if (r.nextInt(12) == 0) {
                put(x, y, z, r.nextInt(3) == 0 ? 0 : Voxels.SMOKE, 100.0F);
                return RX_TRUE;
            }
            return RX_FALSE;
        }
        if (id == Voxels.MERCURY) {
            // sink through lighter liquids (extra push beyond fall())
            int below = get(x, y - 1, z);
            if (below == Voxels.WATER_ELEMENT || below == Voxels.OIL || below == Voxels.ACID || below == Voxels.GEL) {
                swap(x, y, z, x, y - 1, z);
                return RX_TRUE;
            }
            if (r.nextInt(400) == 0) {
                compatDrop("gold_dust", 0.15F);
                compatDrop("osmium", 0.05F);
            }
            worldReactions(id, x, y, z);
            return RX_FALSE;
        }
        if (Voxels.radioactive(id)) {
            // always charge: with blasts disabled the cap becomes a permanent meltdown instead
            if (radioCharge(id, x, y, z)) return RX_TRUE;
            if (id == Voxels.URANIUM && near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(40) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 160.0F);
                compatDrop("uranium_dust", 0.35F);
                compatDrop("yellow_cake", 0.12F);
            }
            if (id == Voxels.PLUTONIUM) {
                int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (d >= 0 && r.nextInt(8) == 0) {
                    put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 160.0F);
                }
            }
            return RX_FALSE;
        }

        return RX_NONE;
    }

    private int openGasFaces(int x, int y, int z) {
        int open = 0;
        for (int d = 0; d < 6; d++) {
            if (get(x + DX[d], y + DY[d], z + DZ[d]) == 0) open++;
        }
        return open;
    }

    /**
     * Extracted reaction family 2, verbatim from reactInner, so the parent method stays under
     * HotSpot's 8000-byte huge-method limit and can be JIT-compiled. Returns RX_TRUE/RX_FALSE
     * where the original returned true/false, RX_NONE to continue down the chain unchanged.
     */
    private int reactFamily2(int id, int x, int y, int z, int at, long pre, boolean burn) {
        if (id == Voxels.SMOKE) {
            // Smoke's own little chemistry set: scrubbing, neutralising, cooling and ash fallout.
            int water = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (water >= 0 && r.nextInt(20) == 0) {
                morph(x, y, z, Voxels.FOG);          // wet soot becomes fog
                return RX_TRUE;
            }
            int acid = randomNeighbour(x, y, z, Voxels.ACID);
            if (acid >= 0 && r.nextInt(14) == 0) {
                put(x, y, z, Voxels.CO2, 40.0F);     // alkaline ash neutralises acid
                return RX_TRUE;
            }
            if (temp(x, y, z) < 0.0F && r.nextInt(30) == 0) {
                morph(x, y, z, Voxels.FOG);          // cold haze
                return RX_TRUE;
            }
            // Hot soot can oxidise when oxygen is adjacent, leaving CO2 and a small pressure/heat pulse.
            if (temp(x, y, z) >= 160.0F) {
                int oxygen = randomNeighbour(x, y, z, Voxels.OXYGEN);
                if (oxygen >= 0 && r.nextInt(20) == 0) {
                    put(x + DX[oxygen], y + DY[oxygen], z + DZ[oxygen], 0, AMBIENT);
                    morph(x, y, z, Voxels.CO2);
                    addPressure(x, y, z, 1.2F);
                    addAirHeat(x, y, z, 12.0F);
                    return RX_TRUE;
                }
            }
            int open = openGasFaces(x, y, z);
            int decayRoll = Math.max(36, 108 - open * 12);
            if (r.nextInt(decayRoll) == 0) { put(x, y, z, 0, AMBIENT); return RX_TRUE; }
        }
        if (id == Voxels.POISON_GAS) {
            int water = randomNeighbourAny(x, y, z, Voxels.WATER_ELEMENT, Voxels.DISTILLED_WATER, Voxels.SALTWATER);
            if (water >= 0 && r.nextInt(8) == 0) {
                put(x, y, z, 0, AMBIENT); // wet surfaces scrub a small amount of airborne toxin
                return RX_TRUE;
            }
            int open = openGasFaces(x, y, z);
            int decayRoll = Math.max(120, 300 - open * 30);
            if (r.nextInt(decayRoll) == 0) { put(x, y, z, 0, AMBIENT); return RX_TRUE; }
            return RX_FALSE;
        }
        if (id == Voxels.CHLORINE) {
            int water = randomNeighbourAny(x, y, z, Voxels.WATER_ELEMENT, Voxels.DISTILLED_WATER, Voxels.SALTWATER);
            if (water >= 0 && r.nextInt(28) == 0) {
                put(x + DX[water], y + DY[water], z + DZ[water], Voxels.ACID, 35.0F);
                put(x, y, z, 0, AMBIENT); // chlorine dissolves into an acidic aqueous reaction product
                return RX_TRUE;
            }
        }

    /* ---- life tab ----------------------------------------------------------------- */
        if (id == Voxels.CLONE_STATIC) return (cloneVoxel(x, y, z)) ? RX_TRUE : RX_FALSE;
        if (id == Voxels.SEED || id == Voxels.SEED_BIRCH || id == Voxels.SEED_SPRUCE) {
            boolean dirt = near(x, y, z, Voxels.DIRT) || near(x, y, z, Voxels.MYCELIUM);
            // Watered once = keeps growing: water charges stored moisture and each step spends it.
            int seedAt = idxI(x, y, z);
            int seedWet = self.wet()[seedAt] & 0xFF;
            if (near(x, y, z, Voxels.WATER_ELEMENT)) {
                seedWet = Math.min(255, seedWet + 24);
                self.wet()[seedAt] = (byte) seedWet;
            }
            float growChance = PowderConfig.SEED_GROW_CHANCE.get().floatValue();
            if (nearPlantAirBoost(x, y, z)) growChance = Math.min(1.0F, growChance * 3.0F);
            if (dirt && seedWet > 0 && r.nextFloat() < growChance) {
                if (id == Voxels.SEED_BIRCH) {
                    growTreeStep(x, y, z, Voxels.TRUNK, Voxels.LEAF_BIRCH,
                            PowderConfig.TREE_BIRCH_HEIGHT.get(), PowderConfig.TREE_BIRCH_RADIUS.get(),
                            PowderConfig.TREE_CANOPY_LAYERS.get(), PowderConfig.TREE_CANOPY_ATTEMPTS.get());
                } else if (id == Voxels.SEED_SPRUCE) {
                    growTreeStep(x, y, z, Voxels.TRUNK, Voxels.LEAF_SPRUCE,
                            PowderConfig.TREE_SPRUCE_HEIGHT.get(), PowderConfig.TREE_SPRUCE_RADIUS.get(),
                            PowderConfig.TREE_CANOPY_LAYERS.get(), PowderConfig.TREE_CANOPY_ATTEMPTS.get());
                } else {
                    growTreeStep(x, y, z);
                }
                self.wet()[seedAt] = (byte) Math.max(0, seedWet - 8);
                return RX_TRUE;
            }
            if (burning(id, x, y, z)) { put(x, y, z, Voxels.FLAME, 500); return RX_TRUE; }
        }
        if (id == Voxels.ACORN) {
            int acornAt = idxI(x, y, z);
            int acornWet = self.wet()[acornAt] & 0xFF;
            if (near(x, y, z, Voxels.WATER_ELEMENT)) {
                acornWet = Math.min(255, acornWet + 24);
                self.wet()[acornAt] = (byte) acornWet;
            }
            float growChance = PowderConfig.ACORN_GROW_CHANCE.get().floatValue();
            if (nearPlantAirBoost(x, y, z)) growChance = Math.min(1.0F, growChance * 3.0F);
            if ((near(x, y, z, Voxels.DIRT) || near(x, y, z, Voxels.MYCELIUM))
                    && acornWet > 0
                    && r.nextFloat() < growChance) {
                put(x, y, z, Voxels.WOOD, AMBIENT);
                growTreeStep(x, y, z, Voxels.WOOD, Voxels.LEAF,
                        PowderConfig.TREE_TRUNK_HEIGHT.get(), PowderConfig.TREE_CANOPY_RADIUS.get(),
                        PowderConfig.TREE_CANOPY_LAYERS.get(), PowderConfig.TREE_CANOPY_ATTEMPTS.get());
                return RX_TRUE;
            }
        }
        // A watered plant keeps climbing: each step spends stored moisture, so one splash is enough
        // for a whole stalk instead of a single growth tick.
        if (id == Voxels.PLANT) {
            int plantAt = idxI(x, y, z);
            int plantWet = self.wet()[plantAt] & 0xFF;
            if (near(x, y, z, Voxels.WATER_ELEMENT)) {
                plantWet = Math.min(255, plantWet + 40);
                self.wet()[plantAt] = (byte) plantWet;
            }
            if (plantWet > 0 && r.nextInt(10) == 0) {
                int up = get(x, y + 1, z);
                if (up == 0) put(x, y + 1, z, Voxels.PLANT, AMBIENT);
                else if (up == Voxels.PLANT && r.nextInt(5) == 0) put(x, y + 1, z, Voxels.WOOD, AMBIENT);
                self.wet()[plantAt] = (byte) Math.max(0, plantWet - 10);
                busy = true;
                return RX_TRUE;
            }
        }
        if (id == Voxels.MYCELIUM) {
            if (near(x, y, z, Voxels.DIRT)
                    && r.nextFloat() < PowderConfig.MYCELIUM_SPREAD_CHANCE.get().floatValue()) {
                int d = randomNeighbour(x, y, z, Voxels.DIRT);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.MYCELIUM, AMBIENT);
            }
            // Fruiting bodies need damp ground. Mycelium grows a small mushroom *voxel*; the item only
            // ever comes from that mushroom dying, never straight out of the mycelium.
            boolean damp = countNear(x, y, z, Voxels.WATER_ELEMENT, 2) > 0
                    || countNear(x, y, z, Voxels.DISTILLED_WATER, 2) > 0;

            if (damp && y + 1 < sn && get(x, y + 1, z) == 0
                    && r.nextFloat() < Math.min(1.0F, PowderConfig.MUSHROOM_SPAWN_CHANCE.get().floatValue() * 3.0F)) {
                put(x, y + 1, z, Voxels.MUSHROOM, AMBIENT);
                busy = true;
            }
        }
        if (id == Voxels.MUSHROOM) {
            if (r.nextFloat() < PowderConfig.MUSHROOM_DIE_CHANCE.get().floatValue()) {
                put(x, y, z, 0, AMBIENT);
                // a picked mushroom, very rarely, on top of the usual recipe drop
                dropVanilla(BlockPos.containing(self.voxelCenter(x, y, z)),
                        new ItemStack(r.nextBoolean() ? Items.RED_MUSHROOM : Items.BROWN_MUSHROOM), 0.6F);
                maybeRecipeDrop(x, y, z, Voxels.MUSHROOM, 0.12F);
                return RX_TRUE;
            }
            growMushroomStep(x, y, z);
            if (burning(id, x, y, z)) { put(x, y, z, Voxels.FLAME, 400); return RX_TRUE; }
        }
        if (Voxels.isWormSegment(id)) return (wormCreature(x, y, z, id)) ? RX_TRUE : RX_FALSE;
        if (Voxels.isAntSegment(id)) return (antCreature(x, y, z, id)) ? RX_TRUE : RX_FALSE;
        if (id == Voxels.BIRD) return (birdCreature(x, y, z)) ? RX_TRUE : RX_FALSE;
        if (id == Voxels.FISH) return (fishCreature(x, y, z)) ? RX_TRUE : RX_FALSE;
        if (id == Voxels.BLOOD) {
            if (self.t()[at] >= PowderConfig.BLOOD_CLOT_TEMP.get().floatValue()
                    || near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT)) {
                if (r.nextFloat() < PowderConfig.BLOOD_CLOT_CHANCE.get().floatValue()) {
                    morph(x, y, z, Voxels.DIRT);
                    return RX_TRUE;
                }
            }
        }
        if (id == Voxels.GOO_SLIME) {
            int below = get(x, y - 1, z);
            if (below == 0 && r.nextFloat() < PowderConfig.GOO_DRIP_CHANCE.get().floatValue()) {
                swap(x, y, z, x, y - 1, z);
                if (r.nextBoolean()) put(x, y, z, Voxels.GOO_SLIME, temp(x, y, z));
                return RX_TRUE;
            }
        }
        if (Voxels.isTreeWood(id)) {
            if (burning(id, x, y, z)) { put(x, y, z, Voxels.FLAME, 450); return RX_TRUE; }
        }
        if (Voxels.isTreeLeaf(id)) {
            if (burning(id, x, y, z)) { put(x, y, z, Voxels.FLAME, 450); return RX_TRUE; }
            boolean supported = false;
            for (int d = 0; d < 6; d++) {
                int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (Voxels.isTreeWood(nid) || Voxels.isTreeLeaf(nid)) { supported = true; break; }
            }
            if (!supported && r.nextFloat() < PowderConfig.TREE_LEAF_DECAY_CHANCE.get().floatValue()) {
                put(x, y, z, Voxels.DIRT, AMBIENT);
                return RX_TRUE;
            }
        }
        if (id == Voxels.SNOW) {
            if (self.t()[at] > 5 || near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT)) {
                put(x, y, z, Voxels.WATER_ELEMENT, 10.0F);
                return RX_TRUE;
            }
        }
        if (id == Voxels.DIRT && near(x, y, z, Voxels.WATER_ELEMENT)
                && r.nextFloat() < PowderConfig.DIRT_PLANT_CHANCE.get().floatValue()) {
            if (y + 1 < sn && get(x, y + 1, z) == 0) put(x, y + 1, z, Voxels.PLANT, AMBIENT);
        }

        if (id == Voxels.VOID) {
            setTemp(x, y, z, AMBIENT);
            for (int d = 0; d < 6; d++) {
                int t = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (t > 0 && t != Voxels.VOID) {
                    put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                }
            }
            return RX_FALSE;
        }

        /* ---- expanded cross-reactions (Powder Toy / Sandboxels style) ---------------- */

        // Water is non-destructive: it no longer spoils gunpowder into smoke.

        // Oil + caustic, with the platinum/tin catalyst standing in for lye, renders soap.
        if (id == Voxels.OIL) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && near(x, y, z, Voxels.PLATINUM)
                    && r.nextFloat() < PowderConfig.PLATINUM_CATALYST_CHANCE.get().floatValue()) {
                put(x, y, z, Voxels.SOAP, 30.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 100.0F);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0 && r.nextInt(3) == 0) {
                put(x, y, z, Voxels.FLAME, 900.0F);
                return RX_TRUE;
            }
        }

        // napalm resists water but still steams a little
        if (id == Voxels.NAPALM) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(12) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 130.0F);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.SAND_ELEMENT);
            if (d >= 0 && r.nextInt(15) == 0) {
                // sticky sand clump burns longer
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.NAPALM, temp(x, y, z));
                return RX_TRUE;
            }
        }

        // gel + salt hardens; gel + acid thins to water
        if (id == Voxels.GEL) {
            int d = randomNeighbour(x, y, z, Voxels.SALT);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x, y, z, Voxels.STONE, 22.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 20.0F);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.FLAME);
            if (d >= 0 && r.nextInt(10) == 0) {
                put(x, y, z, Voxels.SMOKE, 100.0F);
                return RX_TRUE;
            }
        }

        // wax + water beads off; wax + acid softens to gel
        if (id == Voxels.WAX) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(9) == 0) {
                put(x, y, z, Voxels.GEL, 25.0F);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x, y, z, Voxels.OIL, 80.0F);
                return RX_TRUE;
            }
        }

        // sand + acid etches; sand + oil ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ oily clump (no change id, just chance glass with thermite)
        if (id == Voxels.SAND_ELEMENT) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(14) == 0) {
                put(x, y, z, 0, AMBIENT);
                return RX_TRUE;
            }
            d = randomNeighbour(x, y, z, Voxels.THERMITE);
            if (d >= 0 && (burn || near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT))
                    && r.nextInt(6) == 0) {
                put(x, y, z, Voxels.GLASS, 400.0F);
                return RX_TRUE;
            }
        }

        // thermite + ice/water still burns (classic)
        return RX_NONE;
    }

    private boolean reactInner(int id, int x, int y, int z) {
        long pre = rxSample ? System.nanoTime() : 0L;
        if (familyApplies(FAM_EVERYDAY, id) && everydayReactions(id, x, y, z)) return true;
        if (rxSample) { long now = System.nanoTime(); rxpNs[RXP_EVERYDAY] += now - pre; rxpN[RXP_EVERYDAY]++; pre = now; }
        // Portals are handled by the dedicated per-tick branch in step(); never let generic
        // chemistry consume or morph them.
        if (specReactions(id, x, y, z)) return true;
        if (rxSample) { long now = System.nanoTime(); rxpNs[RXP_SPEC] += now - pre; rxpN[RXP_SPEC]++; pre = now; }
        if (id == Voxels.ANTIMATTER) {
            // convulse on itself
            addPressure(x, y, z, -0.8F);
            if (r.nextInt(3) == 0) {
                int d = r.nextInt(6);
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (get(nx, ny, nz) == 0) { swap(x, y, z, nx, ny, nz); busy = true; changed = true; return true; }
            }
            boolean destroyed = false;
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i], ny = y + DY[i], nz = z + DZ[i];
                int nid = get(nx, ny, nz);
                if (nid <= 0 || nid == Voxels.ANTIMATTER) continue;
                if (Voxels.radioactive(nid)) {
                    // Antimatter twists radioactive matter into exotic matter.
                    put(nx, ny, nz, Voxels.EXOTIC, AMBIENT);
                } else {
                    put(nx, ny, nz, 0, AMBIENT);
                }
                destroyed = true;
            }
            if (destroyed) {
                busy = true;
                if (r.nextInt(10) == 0) { put(x, y, z, 0, AMBIENT); } // can consume itself
                return true;
            }
            busy = true;
            return false;
        }
        if (Voxels.isEnergy(id) && energyPair(id, x, y, z)) return true;
        // Direct contacts run first so older chemistry cannot consume the neighbour being tested.
        if (familyApplies(FAM_CONTACT, id) && contactReactions(id, x, y, z)) return true;
        // Structural and phosphorescent materials before the reaction tables.
        if (structuralStress(id, x, y, z)) return true;
        if (phosphorescence(id, x, y, z)) return true;
        // New chemistry is checked next so legacy tables cannot shadow the tuned reactions.
        if (familyApplies(FAM_MODERN, id) && modernReactions(id, x, y, z)) return true;
        if (familyApplies(FAM_WORLD, id) && worldChemistry(id, x, y, z)) return true;
        if (familyApplies(FAM_PERIODIC, id) && periodicReactions(id, x, y, z)) return true;
        if (familyApplies(FAM_EXPERIMENT, id) && experimentReactions(id, x, y, z)) return true;
        if (advanced(id, x, y, z)) return true;
        if (familyApplies(FAM_EXTRA, id) && extraReactions(id, x, y, z)) return true;
        if (reactionLaws(id, x, y, z)) return true;
        if (sandboxelsLaws(id, x, y, z)) return true;
        if (periodicLaws(id, x, y, z)) return true;
        // --- Powder Toy reference reactions that map onto elements this sim has ---
        // NEUT through GLAS emits a photon (Cherenkov radiation)
        if (id == Voxels.NEUTRON && near(x, y, z, Voxels.GLASS) && r.nextInt(3) == 0) {
            morph(x, y, z, Voxels.BLUE_PHOTON);
            return true;
        }
        // LIGH struck into DEUT turns it into a burst of NEUT
        if (id == Voxels.PHOTON) {
            int dd = randomNeighbour(x, y, z, Voxels.DEUTERIUM);
            if (dd >= 0 && r.nextInt(4) == 0) {
                int tx = x + DX[dd], ty = y + DY[dd], tz = z + DZ[dd];
                put(tx, ty, tz, Voxels.NEUTRON, AMBIENT);
                for (int i = 0; i < 6; i++) {
                    if (get(tx + DX[i], ty + DY[i], tz + DZ[i]) == 0) {
                        put(tx + DX[i], ty + DY[i], tz + DZ[i], Voxels.NEUTRON, AMBIENT);
                        break;
                    }
                }
                return true;
            }
        }
        // ELEC near RIME (ice) melts it to water
        if (id == Voxels.ELECTRON) {
            int di = randomNeighbour(x, y, z, Voxels.ICE);
            if (di >= 0 && r.nextInt(5) == 0) {
                put(x + DX[di], y + DY[di], z + DZ[di], Voxels.WATER_ELEMENT, 20.0F);
                return true;
            }
        }
        if (id == Voxels.MOLTEN_IRON || id == Voxels.MOLTEN_COPPER || id == Voxels.MOLTEN_GOLD) {
            int solid = id == Voxels.MOLTEN_IRON ? Voxels.IRON
                    : id == Voxels.MOLTEN_COPPER ? Voxels.COPPER : Voxels.GOLD;
            // quench: water flashes to steam and the metal sets solid
            int dw = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (dw >= 0 && r.nextInt(5) == 0) {
                put(x + DX[dw], y + DY[dw], z + DZ[dw], Voxels.STEAM, 130.0F);
                morph(x, y, z, solid);
                return true;
            }
            // melts ice to water on contact
            int di = randomNeighbour(x, y, z, Voxels.ICE);
            if (di >= 0 && r.nextInt(4) == 0) put(x + DX[di], y + DY[di], z + DZ[di], Voxels.WATER_ELEMENT, 20.0F);
            // chars wood and sets it alight
            int dwood = randomNeighbour(x, y, z, Voxels.WOOD);
            if (dwood >= 0 && r.nextInt(8) == 0) put(x + DX[dwood], y + DY[dwood], z + DZ[dwood], Voxels.FLAME, 700.0F);
            // acid reacts with the metal into poison fumes
            int da = randomNeighbour(x, y, z, Voxels.ACID);
            if (da >= 0 && r.nextInt(6) == 0) {
                put(x + DX[da], y + DY[da], z + DZ[da], Voxels.POISON_GAS, 40.0F);
                return true;
            }
        }
        int at = idxI(x, y, z);
        // every explosive has its own detonation temperature (all >= 150 ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C)
        int boomAt = Voxels.explodeTemp(id);
        boolean boom = lazBurning() || (boomAt > 0 && self.t()[at] >= boomAt);
        if (lazBurning() || boom) busy = true;

        /* ---- explosives ---------------------------------------------------------------- */
        if (boom && id == Voxels.GUNPOWDER) { put(x, y, z, 0, AMBIENT); explode(x, y, z, 6, Boom.Kind.GUNPOWDER, Voxels.color(id)); return true; }
        // nitroglycerin no longer goes off on its own: it needs fire or 150 ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C of heat
        if (boom && id == Voxels.NITROGLYCERIN) { put(x, y, z, 0, AMBIENT); explode(x, y, z, 8, Boom.Kind.NITRO, Voxels.color(id)); return true; }
        if (boom && id == Voxels.BOMB) { put(x, y, z, 0, AMBIENT); explode(x, y, z, 12, Boom.Kind.TNT, Voxels.color(id)); return true; }
        if (boom && id == Voxels.C4) { put(x, y, z, 0, AMBIENT); explode(x, y, z, 14, Boom.Kind.C4, Voxels.color(id)); return true; }
        if (boom && id == Voxels.FIREWORKS_POWDER) {
            put(x, y, z, 0, AMBIENT);
            put(x, y, z, Voxels.FLAME, 1100.0F);
            // Pyrotechnic star colours (refs 15-17): the touching metal salt sets the hue by
            // its flame-test emission, strongest emitter first. Blue is hard (NOVA): copper
            // needs a chlorine donor to emit deep blue CuCl and fails pale green-grey without
            // one. Sodium anywhere near masks every colour 70% toward its yellow.
            int fwColor = 0;
            boolean chlorineDonor = false, sodiumNear = false, copperStar = false;
            for (int d = 0; d < 6; d++) {
                int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                if (nid <= 0) continue;
                if (nid == Voxels.CHLORINE || nid == Voxels.SALT || nid == Voxels.SALTWATER
                        || nid == Voxels.SILVER_CHLORIDE) chlorineDonor = true; // chloride donors
                if (nid == Voxels.SODIUM) sodiumNear = true;
                if (nid == Voxels.COPPER || nid == Voxels.COPPER_SULFATE
                        || nid == Voxels.COPPER_NITRATE || nid == Voxels.MOLTEN_COPPER) copperStar = true;
            }
            int[] fwPriority = {Voxels.COPPER, Voxels.COPPER_SULFATE, Voxels.COPPER_NITRATE,
                    Voxels.MOLTEN_COPPER, Voxels.STRONTIUM, Voxels.BARIUM, Voxels.LITHIUM,
                    Voxels.POTASSIUM, Voxels.CALCIUM, Voxels.SODIUM};
            for (int pid : fwPriority) {
                for (int d = 0; d < 6 && fwColor == 0; d++) {
                    if (get(x + DX[d], y + DY[d], z + DZ[d]) == pid) fwColor = Voxels.flameColor(pid);
                }
                if (fwColor != 0) break;
            }
            if (fwColor == 0) {
                for (int d = 0; d < 6 && fwColor == 0; d++) {
                    int nid = get(x + DX[d], y + DY[d], z + DZ[d]);
                    if (nid > 0) fwColor = Voxels.flameColor(nid);
                }
            }
            if (copperStar && fwColor != 0) fwColor = chlorineDonor ? 0x1A4AFF : 0x9AB8A0;
            if (sodiumNear && fwColor != 0) {
                int sr = (fwColor >> 16) & 255, sg = (fwColor >> 8) & 255, sb = fwColor & 255;
                fwColor = ((int) (sr * 0.3F + 255.0F * 0.7F) << 16)
                        | ((int) (sg * 0.3F + 200.0F * 0.7F) << 8) | (int) (sb * 0.3F);
            }
            if (fwColor == 0) fwColor = java.awt.Color.HSBtoRGB(r.nextFloat(), 0.9F, 1.0F) & 0xFFFFFF;
            setTint(x, y, z, fwColor);
            for (int i = 0; i < 12; i++) {
                int fx = x + r.nextInt(3) - 1, fy = y + r.nextInt(2), fz = z + r.nextInt(3) - 1;
                int d2 = (fx - x) * (fx - x) + (fy - y) * (fy - y) + (fz - z) * (fz - z);
                if (d2 > 1 || get(fx, fy, fz) != 0) continue;
                put(fx, fy, fz, Voxels.FLAME, 900.0F);
                setTint(fx, fy, fz, fwColor); // side flames share the star hue (one colour per shell)
            }
            explode(x, y, z, 2, Boom.Kind.FIREWORK, fwColor);
            return true;
        }
        if (id == Voxels.THERMITE && lazBurning()) {
            if (r.nextInt(3) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.WOOD);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.LAVA_ELEMENT);
                put(x, y, z, Voxels.LAVA_ELEMENT, 2000.0F);
                maybeRecipeDrop(x, y, z, Voxels.LAVA_ELEMENT, 0.25F);
                compatDrop("steel", 0.4F);
                compatDrop("iron_dust", 0.3F);
                return true;
            }
            worldReactions(id, x, y, z);
            return false;
        }

        /* ---- coal: slow-cook into gunpowder next to lava, otherwise burn ----------------- */
        if (id == Voxels.COAL_DUST) {
            if (cooking(x, y, z)) {
                int exposed = (self.exposure()[at] & 0xFF) + 1;
                if (exposed >= PowderConfig.COAL_GUNPOWDER_STEPS.get()) {
                    morph(x, y, z, Voxels.GUNPOWDER);
                    maybeRecipeDrop(x, y, z, Voxels.GUNPOWDER, 1.6F);
                    busy = true;
                    changed = true;
                    self.touch();
                    return true;
                }
                self.exposure()[at] = (byte) exposed;
                self.touch();
                changed = true;
                busy = true;
                return true;
            }
            if ((self.exposure()[at] & 0xFF) > 0 && r.nextInt(4) == 0) {
                self.exposure()[at] = (byte) ((self.exposure()[at] & 0xFF) - 1);
                self.touch();
            }
            if (lazBurning()) {
                if (count(x, y, z, Voxels.COAL_DUST) >= 3 && r.nextInt(4) == 0) { put(x, y, z, 0, AMBIENT); explode(x, y, z, 1, Boom.Kind.CHEMICAL, Voxels.color(Voxels.COAL_DUST)); return true; }
                if (r.nextInt(5) == 0) { put(x, y, z, Voxels.FLAME); return true; }
            }
            return false;
        }

        if (id == Voxels.WOOD && lazBurning()) {
            if (r.nextInt(3) == 0) {
                dropVanilla(BlockPos.containing(self.voxelCenter(x, y, z)), new ItemStack(Items.CHARCOAL), 1.0F);
                put(x, y, z, Voxels.COAL_DUST, 60.0F);
                return true;
            }
            if (r.nextInt(4) == 0) { put(x, y, z, Voxels.FLAME, 700.0F); return true; }
            return false;
        }
        if (id == Voxels.OIL) {
            // PT: oil floats ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â if water is above, swap so oil rises
            int above = get(x, y + 1, z);
            if (above == Voxels.WATER_ELEMENT || above == Voxels.ACID) {
                swap(x, y, z, x, y + 1, z);
                return true;
            }
            if (lazBurning() && r.nextInt(2) == 0) { put(x, y, z, Voxels.FLAME, 700.0F); return true; }
            return false;
        }
        if (id == Voxels.NAPALM && lazBurning()) {
            int d = randomNeighbour(x, y, z, 0);
            if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 900.0F);
            // sticky burning liquid
            if (r.nextInt(6) == 0) { put(x, y, z, Voxels.FLAME, 900.0F); return true; }
            return false;
        }
        if (id == Voxels.FUSE && lazBurning() && r.nextInt(3) == 0) { put(x, y, z, Voxels.FLAME); return true; }
        if (id == Voxels.GEL && lazBurning() && r.nextInt(20) == 0) { put(x, y, z, Voxels.STEAM); return true; }
        if (id == Voxels.WAX && (lazBurning() || self.t()[idxI(x, y, z)] >= 46) && r.nextFloat() < Voxels.reactionChance(Voxels.WAX, 0, 0.10F)) {
            morph(x, y, z, Voxels.OIL);
            maybeRecipeDrop(x, y, z, Voxels.OIL, 0.35F);
            return true;
        }

        /* ---- salts, acids and bases ---------------------------------------------------- */
        if (id == Voxels.SALT) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextFloat() < Voxels.reactionChance(Voxels.SALT, Voxels.ACID, 0.12F)) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT);
                put(x, y, z, Voxels.STEAM);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(12) == 0) {
                put(x, y, z, 0, AMBIENT);
                compatDrop("salt", 0.55F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.ICE);
            if (d >= 0 && r.nextInt(4) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT);
                put(x, y, z, 0, AMBIENT);
                return true;
            }
            return false;
        }
        if (id == Voxels.ACID) {
            int ai = idxI(x & snMask, y & snMask, z & snMask);
            // TPT acid carries a finite life (75). The charge byte stores it; 0 means fresh.
            int life = self.charge()[ai] & 0xFF;
            if (life == 0) life = 75;
            // Life diffuses between touching acid voxels so a pool spends itself evenly.
            int nd = r.nextInt(6);
            if (get(x + DX[nd], y + DY[nd], z + DZ[nd]) == Voxels.ACID) {
                int ni = idxI((x + DX[nd]) & snMask, (y + DY[nd]) & snMask, (z + DZ[nd]) & snMask);
                int other = self.charge()[ni] & 0xFF;
                if (other == 0) other = 75;
                int diff = life - other;
                if (diff > 1) {
                    life -= diff / 2;
                    self.charge()[ni] = (byte) (other + diff / 2);
                }
            }
            int d = r.nextInt(6);
            int t = get(x + DX[d], y + DY[d], z + DZ[d]);
            // Glass is acid-proof (TPT's glass-protects rule), so it is no longer dissolved here.
            if (t > 0 && (Voxels.kind(t) == Voxels.K.POWDER || t == Voxels.ICE) && r.nextInt(3) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                life--; // every dissolve spends the acid
            }
            self.charge()[ai] = (byte) life;
            if (life <= 50) { put(x, y, z, 0, AMBIENT); return true; } // spent acid is gone
            // Hot acid gives off a bounded amount of corrosive fume instead of remaining liquid forever.
            if (self.t()[ai] >= 180.0F && r.nextInt(80) == 0) {
                put(x, y, z, Voxels.POISON_GAS, self.t()[ai]);
                return true;
            }
            if (near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(20) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT); // dilute the acid
                return true;
            }
            worldReactions(id, x, y, z);
            return false;
        }

        /* ---- temperature / water interactions ----------------------------------------- */
        int major = reactMajor(id, x, y, z, at, pre);
        if (major == RX_TRUE) return true;
        if (major == RX_FALSE) return false;
        int fam2 = reactFamily2(id, x, y, z, at, pre, lazBurning());
        if (fam2 == RX_TRUE) return true;
        if (fam2 == RX_FALSE) return false;
        if (id == Voxels.THERMITE && lazBurning()) {
            int d = randomNeighbour(x, y, z, Voxels.ICE);
            if (d >= 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 200.0F);
            }
            d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(12) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 320.0F);
                if (r.nextInt(4) == 0) put(x, y, z, Voxels.FLAME, 900.0F);
            }
            d = randomNeighbour(x, y, z, Voxels.GLASS);
            if (d >= 0 && r.nextInt(5) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.LAVA_ELEMENT, 1200.0F);
            }
        }

        // acid + oil already handled from oil; acid + lava ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ toxic steam cloud
        if (id == Voxels.ACID) {
            int d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0 && r.nextInt(5) == 0) {
                put(x, y, z, Voxels.POISON_GAS, 200.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STONE, 500.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.WOOD);
            if (d >= 0 && r.nextInt(7) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.GEL, 30.0F);
                if (r.nextBoolean()) put(x, y, z, 0, AMBIENT);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.STONE);
            if (d >= 0 && r.nextInt(25) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.SAND_ELEMENT, 22.0F);
                compatDrop("fluorite", 0.08F);
                return true;
            }
        }

        // any heavier liquid sinks through a lighter one (lava through water, acid, etc.)
        if (Voxels.kind(id) == Voxels.K.LIQUID) {
            int below = get(x, y - 1, z);
            if (below > 0 && Voxels.kind(below) == Voxels.K.LIQUID
                    && Voxels.sinkWeight(below) < Voxels.sinkWeight(id)) {
                swap(x, y, z, x, y - 1, z);
                return true;
            }
        }
        // mercury + water: heavy metal conducts heat into the water; hot mercury flashes it to steam
        if (id == Voxels.MERCURY) {
            int dw = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (dw >= 0) {
                int wx = x + DX[dw], wy = y + DY[dw], wz = z + DZ[dw];
                float mt = self.t()[idxI(x, y, z)];
                setTemp(wx, wy, wz, (temp(wx, wy, wz) + mt) * 0.5F);
                if (mt > 110.0F && r.nextInt(6) == 0) {
                    put(wx, wy, wz, Voxels.STEAM, 130.0F);
                    return true;
                }
            }
        }
        // mercury + acid ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ poison fumes; mercury + flame conducts heat into neighbors
        if (id == Voxels.MERCURY) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.POISON_GAS, 40.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.FLAME);
            if (d >= 0 && r.nextInt(4) == 0) {
                // heat pipe: boost nearby powder toward ignition
                for (int i = 0; i < 6; i++) {
                    int t = get(x + DX[i], y + DY[i], z + DZ[i]);
                    if (t > 0) setTemp(x + DX[i], y + DY[i], z + DZ[i],
                            Math.min(900.0F, temp(x + DX[i], y + DY[i], z + DZ[i]) + 80.0F));
                }
                return true;
            }
        }

        // poison gas + flame ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ burns off; + salt neutralises
        if (id == Voxels.POISON_GAS) {
            if (near(x, y, z, Voxels.FLAME) && r.nextInt(4) == 0) {
                put(x, y, z, Voxels.SMOKE, 90.0F);
                return true;
            }
            int d = randomNeighbour(x, y, z, Voxels.SALT);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x, y, z, 0, AMBIENT);
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
        }

        // smoke + steam clears; smoke smothers small flame and can leave a choking poison pocket
        if (id == Voxels.SMOKE) {
            int d = randomNeighbour(x, y, z, Voxels.FLAME);
            if (d >= 0 && r.nextInt(6) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                if (r.nextInt(4) == 0) morph(x, y, z, Voxels.POISON_GAS);
                else put(x, y, z, 0, AMBIENT);
                return true;
            }
        }

        // steam + cold acid ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ acidic drizzle (water + poison chance)
        if (id == Voxels.STEAM) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(10) == 0) {
                put(x, y, z, Voxels.ACID, 40.0F);
                return true;
            }
        }

        // coal + salt near heat ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ more gunpowder (besides cooking)
        if (id == Voxels.COAL_DUST && near(x, y, z, Voxels.SALT)
                && (lazBurning() || near(x, y, z, Voxels.LAVA_ELEMENT) || near(x, y, z, Voxels.FLAME))
                && r.nextInt(18) == 0) {
            put(x, y, z, Voxels.GUNPOWDER, 40.0F);
            int d = randomNeighbour(x, y, z, Voxels.SALT);
            if (d >= 0 && r.nextBoolean()) put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
            compatDrop("sulfur", 0.3F);
            compatDrop("coal_dust", 0.25F);
            return true;
        }

        // wood + lava instant charcoal/fire
        if (id == Voxels.WOOD) {
            int da = randomNeighbour(x, y, z, Voxels.ACID);
            if (da >= 0 && r.nextInt(12) == 0) {
                put(x, y, z, Voxels.COAL_DUST, AMBIENT);
                return true;
            }
            int d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0 && r.nextInt(2) == 0) {
                put(x, y, z, Voxels.FLAME, 800.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.OIL);
            if (d >= 0 && lazBurning() && r.nextInt(5) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.FLAME, 700.0F);
                return true;
            }
        }

        // broken vibranium slowly reforms near photon flux / heater
        if (id == Voxels.BROKEN_VIBRANIUM) {
            if ((near(x, y, z, Voxels.HEATER) || self.t()[idxI(x, y, z)] > 400) && r.nextInt(40) == 0) {
                put(x, y, z, Voxels.VIBRANIUM, 22.0F);
                return true;
            }
        }

        // glass + strong acid etches back to sand
        if (id == Voxels.GLASS) {
            int d = randomNeighbour(x, y, z, Voxels.ACID);
            if (d >= 0 && r.nextInt(20) == 0) {
                put(x, y, z, Voxels.SAND_ELEMENT, 22.0F);
                return true;
            }
        }

        // ice + lava ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¾ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€šÃ‚Â ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¾Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¦ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¾ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â‚¬Å¾Ã‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â¢ stone + steam burst
        if (id == Voxels.ICE) {
            int d = randomNeighbour(x, y, z, Voxels.LAVA_ELEMENT);
            if (d >= 0) {
                put(x, y, z, Voxels.STEAM, 150.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STONE, 350.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.FLAME);
            if (d >= 0 && r.nextInt(3) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 5.0F);
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.STEAM, 100.0F);
                return true;
            }
        }

        // fuse burns along chain into neighbors
        if (id == Voxels.FUSE && lazBurning()) {
            for (int i = 0; i < 6; i++) {
                int t = get(x + DX[i], y + DY[i], z + DZ[i]);
                if (t == Voxels.FUSE && r.nextInt(2) == 0) {
                    put(x + DX[i], y + DY[i], z + DZ[i], Voxels.FLAME, 700.0F);
                    if (r.nextInt(4) == 0) putProductNear(x, y, z, Voxels.SMOKE, 200.0F); // spark-front smoke trail
                }
                if ((t == Voxels.GUNPOWDER || t == Voxels.C4 || t == Voxels.BOMB
                        || t == Voxels.FIREWORKS_POWDER || t == Voxels.NITROGLYCERIN) && r.nextInt(3) == 0) {
                    // heat them so burn() catches next tick
                    setTemp(x + DX[i], y + DY[i], z + DZ[i], 500.0F);
                    busy = true;
                }
            }
        }

        // water + napalm: mostly fails to extinguish, small steam
        if (id == Voxels.WATER_ELEMENT) {
            int d = randomNeighbour(x, y, z, Voxels.NAPALM);
            if (d >= 0 && r.nextInt(8) == 0) {
                put(x, y, z, Voxels.STEAM, 140.0F);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.POISON_GAS);
            if (d >= 0 && r.nextInt(5) == 0) {
                put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT);
                return true;
            }
            d = randomNeighbour(x, y, z, Voxels.GEL);
            if (d >= 0 && r.nextInt(12) == 0) {
                // dilute gel
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.WATER_ELEMENT, 20.0F);
                return true;
            }
        }


        /* ---- simple Minecraft / Mekanism-inspired elements ---------------------------- */
        if (id == Voxels.GLOWSTONE) {
            if (near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(14) == 0) {
                morph(x, y, z, Voxels.REDSTONE);    // slaked glow fades back to dust
                return true;
            }
        }
        if (id == Voxels.BISMUTH) {
            // Dark rainbow is animated; grow quartz crystals in water.
            if (near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(18) == 0) {
                int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.QUARTZ, AMBIENT);
                return true;
            }
        }
        if (id == Voxels.DYE || self.drops()[idxI(x, y, z)] == 5) {
            int di = idxI(x, y, z);
            boolean burst = self.drops()[di] == 5;
            if (id == Voxels.DYE ? self.drops()[di] == 0 : burst) {
                // Paint a small splash of vivid colour onto nearby material.
                int paints = burst ? 1 : 1 + r.nextInt(2);
                boolean painted = false;
                for (int p = 0; p < paints; p++) {
                    int nd = r.nextInt(6);
                    int nx = x + DX[nd], ny = y + DY[nd], nz = z + DZ[nd];
                    int nid = get(nx, ny, nz);
                    if (nid <= 0 || nid == id || nid == Voxels.INVISIBLE || Voxels.isWall(nid)) continue;
                    if (look(nx, ny, nz) != 3) continue;
                    FieldOwner nbe = cells[lastSlot];
                    int ni = idxI(Math.floorMod(nx, sn), Math.floorMod(ny, sn), Math.floorMod(nz, sn));
                    // Vivid, varied dye: hue wanders so a splash reads as paint, not a flat recolour.
                    float hue = r.nextFloat();
                    float sat = 0.75F + r.nextFloat() * 0.25F;
                    float bri = 0.80F + r.nextFloat() * 0.20F;
                    int rgb = java.awt.Color.HSBtoRGB(hue, sat, bri) & 0xFFFFFF;
                    int prev = VoxelBlockEntity.tintRgb(nbe.tint()[ni]);
                    if (prev != 0) { // layer colours instead of hard-replacing
                        int ar=(prev>>16)&255, ag=(prev>>8)&255, ab=prev&255;
                        int br=(rgb>>16)&255, bg=(rgb>>8)&255, bb=rgb&255;
                        rgb = ((ar+(int)((br-ar)*0.45F))<<16) | ((ag+(int)((bg-ag)*0.45F))<<8) | (ab+(int)((bb-ab)*0.45F));
                    }
                    nbe.tint()[ni] = VoxelBlockEntity.packTint(rgb);
                    nbe.bumpColorVersion();
                    nbe.touch();
                    painted = true;
                }
                if (painted) {
                    // DYE keeps painting in bursts; explosion dye is single-use.
                    if (id == Voxels.DYE) self.drops()[di] = (byte) (r.nextInt(4) == 0 ? 1 : 0);
                    else self.drops()[di] = 1;
                }
            }
        }
        if (id == Voxels.TIN) {
            if (near(x, y, z, Voxels.ACID) && r.nextInt(20) == 0) {
                morph(x, y, z, Voxels.ISOTOPE);     // etching leaves an unstable residue
                return true;
            }
            if (near(x, y, z, Voxels.IRON) && near(x, y, z, Voxels.HEATER) && r.nextInt(30) == 0) {
                morph(x, y, z, Voxels.STEEL);       // alloyed in a heated bed
                return true;
            }
        }
        if (id == Voxels.STEEL && near(x, y, z, Voxels.LAVA_ELEMENT) && r.nextInt(30) == 0) {
            morph(x, y, z, Voxels.MOLTEN_IRON);     // forged steel runs when truly hot
            return true;
        }
        if (id == Voxels.REFINED_OBSIDIAN && near(x, y, z, Voxels.VOID) && r.nextInt(36) == 0) {
            morph(x, y, z, Voxels.BLUE_PHOTON);     // polished void glass leaks blue light
            return true;
        }

        /* ---- energy storage and crystal growth --------------------------------------- */
        if (id == Voxels.VIBRANIUM) {
            vibraniumStep(x, y, z, at);
            return false;
        }
        if (id == Voxels.BISMUTH) {
            // water makes bismuth grow stepped, iridescent hopper crystals
            if (countNear(x, y, z, Voxels.WATER_ELEMENT, 1) > 0 && r.nextInt(12) == 0) {
                growBismuth(x, y, z);
                return true;
            }
            // otherwise it is just a hot metal that melts into gel
            if (self.t()[at] > 270 && r.nextInt(20) == 0) {
                put(x, y, z, Voxels.GEL, 40.0F);
                return true;
            }
            return false;
        }


        /* ---- radioactive tab (voxel chamber) ---------------------------------------- */
        if (id == Voxels.POLONIUM) {
            if (r.nextInt(40) == 0 && rollRadSteam()) {
                int d = randomNeighbour(x, y, z, 0);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RAD_STEAM, 120.0F);
            }
            if (near(x, y, z, Voxels.WATER_ELEMENT) && r.nextInt(12) == 0 && rollRadSteam()) {
                int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (d >= 0) put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RAD_STEAM, 140.0F);
            }
            setTemp(x, y, z, Math.max(temp(x, y, z), 80.0F));
            return false;
        }
        if (id == Voxels.THORIUM) {
            // breed to uranium under extreme heat (neutrons are energy projectiles, not voxels)
            if (self.t()[idxI(x, y, z)] > 800 && r.nextInt(100) == 0) {
                put(x, y, z, Voxels.URANIUM, 40.0F);
                return true;
            }
            return false;
        }
        if (id == Voxels.FALLOUT) {
            int d = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
            if (d >= 0 && r.nextInt(8) == 0 && rollRadSteam()) {
                put(x + DX[d], y + DY[d], z + DZ[d], Voxels.RAD_STEAM, 130.0F);
                if (r.nextBoolean()) put(x, y, z, 0, AMBIENT);
                return true;
            }
            if (r.nextInt(150) == 0) { put(x, y, z, 0, AMBIENT); return true; }
            return false;
        }
        if (id == Voxels.DEUTERIUM) {
            if (tritiumFusion(id, x, y, z, lazBurning())) return true;
            if ((lazBurning() || self.t()[idxI(x, y, z)] > 100) && r.nextInt(25) == 0 && rollRadSteam()) {
                put(x, y, z, Voxels.RAD_STEAM, 150.0F);
                return true;
            }
            return false;
        }
        if (id == Voxels.TRITIUM || id == Voxels.TRITIUM_COND) {
            boolean fused = tritiumFusion(id, x, y, z, lazBurning());
            if (fused) return true;
            if (id == Voxels.TRITIUM) {
                // Byproduct: when tritium dissolves/decays without fusion, leave a sensible same-tier byproduct.
                int water = randomNeighbour(x, y, z, Voxels.WATER_ELEMENT);
                if (water >= 0 && r.nextInt(60) == 0) {
                    put(x + DX[water], y + DY[water], z + DZ[water], Voxels.HEAVY_WATER, 22.0F);
                    put(x, y, z, Voxels.DEUTERIUM, 22.0F);
                    return true;
                }
                if (r.nextInt(80) == 0) {
                    put(x, y, z, r.nextBoolean() ? Voxels.DEUTERIUM : Voxels.NOBLE_GAS, 22.0F);
                    return true;
                }
            }
            return false;
        }
        if (id == Voxels.RAD_STEAM) {
            if (r.nextInt(90) == 0) {
                put(x, y, z, Voxels.WATER_ELEMENT, 40.0F);
                return true;
            }
            return false;
        }

        return false;
    }

    /* ---- multi-voxel creatures ---------------------------------------------------------- */

    /** Fish: schools in water, avoids scalding water, and heads for water when stranded. */
    private boolean fishCreature(int x, int y, int z) {
        if (creatureCompanion(Voxels.FISH, x, y, z)) return true;
        boolean inWater = near(x, y, z, Voxels.WATER_ELEMENT) || near(x, y, z, Voxels.SALTWATER)
                || near(x, y, z, Voxels.DISTILLED_WATER) || near(x, y, z, Voxels.BUBBLE_WATER);
        if (inWater) {
            // Polluted or scalding water kills fish into dusty debris. Clean water keeps schools.
            if ((temp(x, y, z) > 90.0F || near(x, y, z, Voxels.ACID) || near(x, y, z, Voxels.POISON_GAS))
                    && !creatureProtected(x, y, z) && r.nextInt(30) == 0) {
                put(x, y, z, Voxels.DUSTY, 22.0F);
                return true;
            }
            // Scalding water: swim toward a cooler neighbouring water cell instead of staying.
            if (temp(x, y, z) > 70.0F) {
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if (isWaterLike(get(nx, ny, nz)) && temp(nx, ny, nz) < temp(x, y, z)) {
                        swap(x, y, z, nx, ny, nz);
                        busy = true;
                        return true;
                    }
                }
            }
            // School: drift toward a nearby fish when one is close, otherwise wander through water.
            int school = -1;
            if (r.nextInt(6) == 0) {
                for (int d = 0; d < 6; d++) {
                    if (get(x + DX[d] * 2, y + DY[d] * 2, z + DZ[d] * 2) == Voxels.FISH
                            && isWaterLike(get(x + DX[d], y + DY[d], z + DZ[d]))) { school = d; break; }
                }
            }
            // Swim through water with heading persistence so fish glide smoothly instead of jittering.
            int hd = getHeading(x, y, z);
            int[] dirs = {0, 1, 4, 5, 2, 3};
            for (int i = 0; i < 4; i++) {
                int d = (i == 0 && school >= 0) ? school
                        : (i == 0 && hd >= 0 && hd < 6 && r.nextFloat() < 0.75F) ? hd
                        : dirs[r.nextInt(6)];
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                int nid = get(nx, ny, nz);
                if (isWaterLike(nid)) {
                    swap(x, y, z, nx, ny, nz);
                    setHeading(nx, ny, nz, d);
                    busy = true;
                    return true;
                }
                if (nid == 0 && r.nextInt(4) == 0) { swap(x, y, z, nx, ny, nz); setHeading(nx, ny, nz, d); busy = true; return true; }
            }
            if (r.nextInt(80) == 0) putProductNear(x, y, z, Voxels.GLOW_MOTE, 40.0F); // a little sparkle
            busy = true; // keep fish alive
            return false;
        }
        // Stranded: hop toward the nearest water instead of flopping at random, then dry out.
        if (r.nextInt(4) == 0) {
            int best = nearestWaterDirection(x, y, z);
            int d = best >= 0 ? best : HORIZONTAL_DIRS[r.nextInt(HORIZONTAL_DIRS.length)];
            int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
            if (get(nx, ny, nz) != 0 && r.nextInt(3) == 0) ny += 1; // hop over a lip
            if (can(Voxels.FISH, nx, ny, nz)) { swap(x, y, z, nx, ny, nz); recordMotion(nx, ny, nz, nx - x, ny - y, nz - z); busy = true; return true; }
        }
        if (r.nextInt(120) == 0) { put(x, y, z, Voxels.DUSTY, 22.0F); return true; }
        busy = true;
        return false;
    }

    /** Nearest direction with water within six cells, or -1 when completely dry around us. */
    private int nearestWaterDirection(int x, int y, int z) {
        int best = -1, bestDist = 99;
        for (int d = 0; d < 6; d++) {
            for (int step = 1; step <= 6; step++) {
                int nid = get(x + DX[d] * step, y + DY[d] * step, z + DZ[d] * step);
                if (nid == 0) continue;
                if (isWaterLike(nid) && step < bestDist) { bestDist = step; best = d; }
                break;
            }
        }
        return best;
    }

    /** Increments the distance-from-home counter stored in the src byte (capped at 255). */
    private void bumpHome(int x, int y, int z) {
        int i = idxI(x & snMask, y & snMask, z & snMask);
        int v = self.src()[i] & 0xFF;
        if (v < 255) self.src()[i] = (byte) (v + 1);
    }

    /** Direction from a cell toward the nearest mycelium/mushroom colony voxel, or -1. */
    private int colonyDirection(int x, int y, int z) {
        int bx = 0, by = 0, bz = 0, best = Integer.MAX_VALUE;
        for (int dy = -3; dy <= 3; dy++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dx = -3; dx <= 3; dx++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    int nid = get(x + dx, y + dy, z + dz);
                    if (nid != Voxels.MYCELIUM && nid != Voxels.MUSHROOM && nid != Voxels.MUSHROOM_CAP) continue;
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 < best) { best = d2; bx = dx; by = dy; bz = dz; }
                }
            }
        }
        if (best == Integer.MAX_VALUE) return -1;
        int ax = Math.abs(bx), ay = Math.abs(by), az = Math.abs(bz);
        return ax >= ay && ax >= az ? (bx > 0 ? 0 : 1) : ay >= az ? (by > 0 ? 2 : 3) : (bz > 0 ? 4 : 5);
    }

    /** Ants carry dirt/sand/salt back toward the colony, growing a living pile. */
    private boolean antBuild(int x, int y, int z) {
        if (r.nextInt(6) != 0) return false;
        int matD = randomNeighbourAny(x, y, z, Voxels.DIRT, Voxels.SAND_ELEMENT, Voxels.SALT);
        if (matD < 0) return false;
        int mx = x + DX[matD], my = y + DY[matD], mz = z + DZ[matD];
        int mat = get(mx, my, mz);
        if (mat <= 0) return false;
        int dir = colonyDirection(x, y, z);
        if (dir < 0) return false;
        // Drop the carried material into an empty cell right beside the colony.
        int nx = x + DX[dir], ny = y + DY[dir], nz = z + DZ[dir];
        for (int step = 0; step < 3; step++) {
            if (get(nx, ny, nz) != 0) {
                // blocked: try the two lateral axes
                int alt = r.nextInt(6);
                nx = x + DX[alt]; ny = y + DY[alt]; nz = z + DZ[alt];
                continue;
            }
            put(mx, my, mz, 0, AMBIENT);
            put(nx, ny, nz, mat, temp(x, y, z));
            return true;
        }
        return false;
    }

    /* ---- creature state: tamed/named flags live in the exposure byte, hit count in charge ---- */
    public static final int CREATURE_TAMED = 0x80;
    public static final int CREATURE_NAMED = 0x40;
    public static final int CREATURE_STARVING = 0x20;

    /** Sets/clears a state bit on one world voxel (used by the wand's use-on-block actions). */
    public static void setCreatureFlag(ServerLevel level, int vx, int vy, int vz, int flag, boolean on) {
        BlockPos bp = new BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (!(level.getBlockEntity(bp) instanceof FieldOwner vb)) return;
        int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
        int st = vb.exposure()[i] & 0xFF;
        vb.exposure()[i] = (byte) (on ? st | flag : st & ~flag);
        if (on) vb.life()[i] = 0; // tamed/named creatures never despawn
        vb.touch();
    }

    private int creatureState(int x, int y, int z) {
        return self.exposure()[idxI(x & snMask, y & snMask, z & snMask)] & 0xFF;
    }

    private boolean creatureFlag(int x, int y, int z, int flag) {
        return (creatureState(x, y, z) & flag) != 0;
    }

    /** Named creatures ignore ordinary environmental death; only extreme heat/cold gets through. */
    private boolean creatureProtected(int x, int y, int z) {
        if (!creatureFlag(x, y, z, CREATURE_NAMED)) return false;
        float t = temp(x, y, z);
        return t < 800.0F && t > -150.0F;
    }

    /**
     * Tamed/named creatures follow the nearest player and fight hostile mobs. Returns true when it
     * handled the tick, so the wild AI is skipped. State survives movement (see moveCreatureChain).
     */
    private boolean creatureCompanion(int id, int x, int y, int z) {
        int state = creatureState(x, y, z);
        boolean tamed = (state & CREATURE_TAMED) != 0;
        boolean named = (state & CREATURE_NAMED) != 0;
        if (!tamed && !named) return false;
        if (!(self.level() instanceof ServerLevel sl)) return false;
        if (named && r.nextInt(3) != 0) return false; // named helpers only sometimes

        net.minecraft.world.phys.Vec3 here = self.voxelCenter(x, y, z);
        net.minecraft.world.entity.player.Player owner = null;
        double best = 48.0D * 48.0D;
        for (net.minecraft.world.entity.player.Player p : sl.players()) {
            double d2 = p.distanceToSqr(here);
            if (d2 < best) { best = d2; owner = p; }
        }
        if (owner == null) return false;

        net.minecraft.world.entity.monster.Monster mob = null;
        double mobBest = 16.0D * 16.0D;
        for (net.minecraft.world.entity.monster.Monster m : sl.getEntitiesOfClass(
                net.minecraft.world.entity.monster.Monster.class,
                new net.minecraft.world.phys.AABB(here, here).inflate(16.0D))) {
            double d2 = m.distanceToSqr(here);
            if (d2 < mobBest) { mobBest = d2; mob = m; }
        }
        if (mob != null) {
            if (mobBest <= 1.2D) {
                mob.hurt(sl.damageSources().playerAttack(owner), 3.0F);
                int i = idxI(x & snMask, y & snMask, z & snMask);
                int hits = (self.charge()[i] & 0xFF) + 1;
                self.charge()[i] = (byte) hits;
                if (hits > 3 && !named) self.life()[i] = 20; // after 3 kills it may despawn again
                return true;
            }
            return stepCreature(x, y, z,
                    (mob.blockPosition().getX() << 4) - self.blockPos().getX() * 16 + 8,
                    (mob.blockPosition().getY() << 4) - self.blockPos().getY() * 16 + 8,
                    (mob.blockPosition().getZ() << 4) - self.blockPos().getZ() * 16 + 8);
        }
        if (best > 9.0D) {
            return stepCreature(x, y, z,
                    (int) Math.floor(owner.getX() * 16.0D) - self.blockPos().getX() * 16,
                    (int) Math.floor(owner.getY() * 16.0D) - self.blockPos().getY() * 16,
                    (int) Math.floor(owner.getZ() * 16.0D) - self.blockPos().getZ() * 16);
        }
        return true; // close to the owner: idle
    }

    /** Moves one creature voxel one cell toward a target, carrying its packed state with it. */
    private boolean stepCreature(int x, int y, int z, int tx, int ty, int tz) {
        int i = idxI(x & snMask, y & snMask, z & snMask);
        int id = get(x, y, z);
        if (id <= 0) return false;
        int st = self.exposure()[i] & 0xFF, ch = self.charge()[i] & 0xFF, lf = self.life()[i] & 0xFF;
        int dx = Integer.signum(tx - x), dy = Integer.signum(ty - y), dz = Integer.signum(tz - z);
        int[][] tries = {{dx, dy, dz}, {dx, 0, 0}, {0, dy, 0}, {0, 0, dz},
                {dx, dy, 0}, {dx, 0, dz}, {0, dy, dz}};
        for (int[] t : tries) {
            if (t[0] == 0 && t[1] == 0 && t[2] == 0) continue;
            int nx = x + t[0], ny = y + t[1], nz = z + t[2];
            if (get(nx, ny, nz) != 0) continue;
            float tp = temp(x, y, z);
            put(x, y, z, 0, AMBIENT);
            put(nx, ny, nz, id, tp);
            int j = idxI(nx & snMask, ny & snMask, nz & snMask);
            self.exposure()[j] = (byte) st;
            self.charge()[j] = (byte) ch;
            self.life()[j] = (byte) lf;
            self.touch();
            busy = true;
            return true;
        }
        return false;
    }

    /** Ants are three voxels long; worms are four, including the head that carries the recipe id. */
    private boolean antCreature(int x, int y, int z, int id) {        if (id != Voxels.ANT) return orphanCreature(x, y, z, Voxels.DIRT,
                Voxels.ANT, Voxels.ANT_BODY, Voxels.ANT_TAIL);
        int[] pos = new int[9]; // head + body + tail
        if (!findCreatureChain(x, y, z, Voxels.ANT, Voxels.ANT_BODY, Voxels.ANT_TAIL, 1, pos)) {
            boolean crowded = countNear(x, y, z, Voxels.ANT, 2) > 0
                    || countNear(x, y, z, Voxels.ANT_BODY, 2) > 0
                    || countNear(x, y, z, Voxels.ANT_TAIL, 2) > 0;
            if (crowded) { if (r.nextFloat() < 0.5F) put(x, y, z, 0, AMBIENT); return false; }
            if (r.nextFloat() >= 0.08F) return false;
            int dir = creatureDirection(sourceDist(x, y, z), false);
            if (!spawnCreatureChain(x, y, z, dir, false, Voxels.ANT_BODY, Voxels.ANT_TAIL)) return false;
            if (!findCreatureChain(x, y, z, Voxels.ANT, Voxels.ANT_BODY, Voxels.ANT_TAIL, 1, pos)) return false;
        }
        if (burning(id, x, y, z) && !creatureProtected(x, y, z)) { put(x, y, z, Voxels.FLAME, 400); return true; }
        if (creatureCompanion(Voxels.ANT, x, y, z)) return true;

        // Foraging ants bite living matter before they march on. Eating a worm leaves blood,
        // never fresh soil.
        for (int d = 0; d < 6; d++) {
            int food = get(x + DX[d], y + DY[d], z + DZ[d]);
            if (food != Voxels.GLUCOSE && food != Voxels.MUSHROOM_CAP && !Voxels.isWormSegment(food)
                    && food != Voxels.BLOOD && food != Voxels.GOO_SLIME) continue;
            if (r.nextFloat() >= PowderConfig.ANT_BITE_CHANCE.get().floatValue()) continue;
            put(x + DX[d], y + DY[d], z + DZ[d],
                    Voxels.isWormSegment(food) ? Voxels.BLOOD : Voxels.DIRT, temp(x, y, z));
            return true;
        }
        if (!creatureFlag(x, y, z, CREATURE_TAMED) && antBuild(x, y, z)) return true;
        if (r.nextFloat() >= PowderConfig.ANT_MOVE_CHANCE.get().floatValue()) return false;

        int[] move = null;
        // Scent: ants head toward visible food from a few voxels away (sampled rarely for cost).
        if (r.nextInt(8) == 0) {
            int foodDir = antFoodDirection(x, y, z);
            if (foodDir >= 0) {
                int tx = x + DX[foodDir], ty = y + DY[foodDir], tz = z + DZ[foodDir];
                int tid = get(tx, ty, tz);
                if (creatureTargetOk(tid, false)) move = new int[]{tx, ty, tz, tid, foodDir};
            }
        }
        if (move == null) move = creatureTarget(x, y, z, sourceDist(x, y, z), false);
        if (move == null) return false;
        int trailing = r.nextFloat() < PowderConfig.ANT_TRAIL_CHANCE.get().floatValue()
                ? Voxels.GLUCOSE : move[3] == Voxels.DIRT || Voxels.isTreeLeaf(move[3]) ? Voxels.DIRT : 0;
        moveCreatureChain(pos, move, trailing, false);
        return true;
    }

    /** Direction toward the nearest ant food within a small radius, or -1 when none is visible. */
    private int antFoodDirection(int x, int y, int z) {
        int best = -1, bestD2 = Integer.MAX_VALUE;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dx = -3; dx <= 3; dx++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    int nid = get(x + dx, y + dy, z + dz);
                    if (nid != Voxels.GLUCOSE && nid != Voxels.MUSHROOM_CAP) continue;
                    int d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 >= bestD2) continue;
                    bestD2 = d2;
                    int ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
                    best = ax >= ay && ax >= az ? (dx > 0 ? 0 : 1)
                            : ay >= az ? (dy > 0 ? 2 : 3) : (dz > 0 ? 4 : 5);
                }
            }
        }
        return best;
    }

    /**
     * A four-voxel worm: head, two bodies and a tail. Worms no longer pack their tunnel with soil;
     * they only leave blood when something hits them hard or an ant eats them.
     */
    private boolean birdCreature(int x, int y, int z) {
        if (burning(Voxels.BIRD, x, y, z) && !creatureProtected(x, y, z)) { put(x, y, z, Voxels.BLOOD, AMBIENT); return true; }
        if (creatureCompanion(Voxels.BIRD, x, y, z)) return true;
        // Stable black/white plumage per bird; the old per-tick random made them flicker.
        int at = idxI(x, y, z);
        // Plumage is black or white, never inherited from whatever produced the bird: a green
        // source tint used to stick to it. Existing plumage is kept so colours stay stable.
        int plumage = VoxelBlockEntity.tintRgb(self.tint()[at]);
        if (plumage != 0x111111 && plumage != 0xF5F5F5) {
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            setTint(x, y, z, ((h >>> 5) & 3) == 0 ? 0x111111 : 0xF5F5F5);
        }
        // Birds fly fast.
        if (r.nextFloat() > 0.85F) return false;
        // Sometimes perch on a surface instead of flying forever.
        if (get(x, y - 1, z) != 0 && r.nextInt(8) == 0) {
            return false; // perched: stay put (no droppings, no nest-material shuffling)
        }
        boolean flee = near(x, y, z, Voxels.FLAME) || near(x, y, z, Voxels.LAVA_ELEMENT);

        // Flock: bias toward nearby birds so they stick together (compact scan for high FPS).
        int bx = 0, by = 0, bz = 0, birds = 0, nearest = 99;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (get(x + dx, y + dy, z + dz) == Voxels.BIRD) {
                        bx += dx; by += dy; bz += dz; birds++;
                        nearest = Math.min(nearest, Math.abs(dx) + Math.abs(dy) + Math.abs(dz));
                        if (birds >= 8) { dx = 4; dy = 3; break; }
                    }
                }
            }
        }

        int moves = 1 + r.nextInt(2); // fast
        boolean moved = false;
        int cx = x, cy = y, cz = z;
        for (int m = 0; m < moves; m++) {
            int pdx = 0, pdy = 0, pdz = 0;
            if (birds > 0 && nearest <= 2) {
                // Separation: too crowded, drift away from the flock centroid.
                pdx = -Integer.signum(bx); pdy = -Integer.signum(by); pdz = -Integer.signum(bz);
            } else if (birds > 0 && r.nextInt(100) < 70) {
                pdx = Integer.signum(bx); pdy = Integer.signum(by); pdz = Integer.signum(bz);
                // don't pile into the same voxel; if very close, orbit a bit
                if (Math.abs(bx) + Math.abs(by) + Math.abs(bz) <= 2) {
                    pdx = r.nextInt(3) - 1; pdy = r.nextInt(3) - 1; pdz = r.nextInt(3) - 1;
                }
            } else {
                pdx = r.nextInt(3) - 1;
                pdy = r.nextInt(3) - 1;
                pdz = r.nextInt(3) - 1;
            }
            // Ground clearance: never dive into the floor, and climb when skimming it.
            int below = get(cx, cy - 1, cz);
            if (pdy < 0 && (below != 0 || r.nextInt(4) != 0)) pdy = 0;
            if (pdy <= 0 && below != 0 && r.nextBoolean()) pdy = 1;
            if (flee) pdy = Math.max(pdy, 1); // climb away from fire/lava
            if (pdx == 0 && pdy == 0 && pdz == 0) { pdx = r.nextBoolean() ? 1 : -1; }
            int nx = cx + pdx, ny = cy + pdy, nz = cz + pdz;
            // Look ahead one more cell: don't fly into a dead end when there is open air elsewhere.
            if (get(nx, ny, nz) == 0
                    && (get(nx + pdx, ny + pdy, nz + pdz) == 0 || r.nextInt(3) == 0)) {
                swap(cx, cy, cz, nx, ny, nz);
                cx = nx; cy = ny; cz = nz; moved = true;
                bumpHome(cx, cy, cz);
                continue;
            }
            // try a few alternatives
            boolean stepped = false;
            for (int t = 0; t < 6; t++) {
                int dx = r.nextInt(3) - 1;
                int dy = r.nextInt(3) - 1;
                int dz = r.nextInt(3) - 1;
                if (dx == 0 && dy == 0 && dz == 0) continue;
                if (dy < 0 && r.nextInt(3) != 0) dy = 0;
                int tx = cx + dx, ty = cy + dy, tz = cz + dz;
                if (get(tx, ty, tz) == 0) {
                    swap(cx, cy, cz, tx, ty, tz);
                    cx = tx; cy = ty; cz = tz; moved = true; stepped = true;
                    bumpHome(cx, cy, cz);
                    break;
                }
            }
            if (!stepped) break;
        }
        return moved;
    }

    private boolean wormCreature(int x, int y, int z, int id) {
        if (id != Voxels.WORM) return orphanCreature(x, y, z, 0,
                Voxels.WORM, Voxels.WORM_BODY, Voxels.WORM_TAIL);
        int[] pos = new int[12]; // head + two bodies + tail
        if (!findCreatureChain(x, y, z, Voxels.WORM, Voxels.WORM_BODY, Voxels.WORM_TAIL, 2, pos)) {
            // A brush stroke places many heads. Let one become a worm, and remove the rest instead
            // of letting every head grow its own duplicate four-voxel chain.
            boolean crowded = countNear(x, y, z, Voxels.WORM, 2) > 0
                    || countNear(x, y, z, Voxels.WORM_BODY, 2) > 0
                    || countNear(x, y, z, Voxels.WORM_TAIL, 2) > 0;
            if (crowded) {
                if (r.nextFloat() < 0.5F) put(x, y, z, 0, AMBIENT);
                return false;
            }
            if (r.nextFloat() >= PowderConfig.WORM_SPAWN_CHANCE.get().floatValue()) return false;
            int dir = creatureDirection(sourceDist(x, y, z), true);
            if (!spawnCreatureChain(x, y, z, dir, true, Voxels.WORM_BODY, Voxels.WORM_TAIL)) return false;
            if (!findCreatureChain(x, y, z, Voxels.WORM, Voxels.WORM_BODY, Voxels.WORM_TAIL, 2, pos)) return false;
        }
        if (burning(id, x, y, z) && !creatureProtected(x, y, z)) { put(x, y, z, Voxels.FLAME, 400); return true; }
        if (creatureCompanion(Voxels.WORM, x, y, z)) return true;
        // Starvation: worms need dirt, glucose or plants. Without food a ~2 minute clock runs
        // (80 aging units of 30 ticks); eating resets it.
        if (!creatureFlag(x, y, z, CREATURE_NAMED)) {
            int sat = idxI(x & snMask, y & snMask, z & snMask);
            boolean food = near(x, y, z, Voxels.DIRT) || near(x, y, z, Voxels.GLUCOSE)
                    || near(x, y, z, Voxels.PLANT);
            int st = self.exposure()[sat] & 0xFF;
            if (food) {
                self.life()[sat] = (byte) 80;
                self.exposure()[sat] = (byte) (st & ~CREATURE_STARVING);
            } else if ((st & CREATURE_STARVING) == 0) {
                self.life()[sat] = (byte) 80;
                self.exposure()[sat] = (byte) (st | CREATURE_STARVING);
            }
        }
        boolean dirtHappy = near(x, y, z, Voxels.DIRT);
        float moveChance = PowderConfig.WORM_MOVE_CHANCE.get().floatValue() * (dirtHappy ? 1.8F : 1.0F);
        if (r.nextFloat() >= moveChance) {
            // Idle worms still loosen the soil around the tunnel, as the old single voxel did.
            if (dirtHappy && r.nextFloat() < PowderConfig.WORM_AERATE_CHANCE.get().floatValue() * 1.5F) {
                int d = randomNeighbour(x, y, z, Voxels.DIRT);
                if (d >= 0) { put(x + DX[d], y + DY[d], z + DZ[d], 0, AMBIENT); return true; }
            }
            return false;
        }
        int[] move = creatureTarget(x, y, z, sourceDist(x, y, z), true);
        if (move == null) return false;
        // Prefer soil over an open tunnel: worms dig toward adjacent dirt instead of wandering.
        if (move[3] == 0) {
            int sd = randomNeighbour(x, y, z, Voxels.DIRT);
            if (sd >= 0) move = new int[]{x + DX[sd], y + DY[sd], z + DZ[sd], Voxels.DIRT, sd};
        }
        // The tunnel stays open; worms never leave soil behind them.
        moveCreatureChain(pos, move, 0, true);
        return true;
    }

    /** Body voxels whose chain broke collapse into soil instead of wandering as orphan pixels. */
    private boolean orphanCreature(int x, int y, int z, int trail, int... segments) {
        for (int d = 0; d < 6; d++) {
            int neighbour = get(x + DX[d], y + DY[d], z + DZ[d]);
            for (int segment : segments) {
                if (neighbour == segment) return false;
            }
        }
        if (r.nextFloat() < 0.08F) put(x, y, z, trail, AMBIENT);
        return false;
    }

    /** Follows the connected body chain outward from the head, allowing bends and turns. */
    private boolean findCreatureChain(int hx, int hy, int hz, int headId, int bodyId, int tailId,
                                      int bodyCount, int[] pos) {
        if (get(hx, hy, hz) != headId) return false;
        pos[0] = hx; pos[1] = hy; pos[2] = hz;
        int px = hx, py = hy, pz = hz;
        for (int step = 1; step <= bodyCount + 1; step++) {
            int want = step <= bodyCount ? bodyId : tailId;
            boolean found = false;
            for (int d = 0; d < 6; d++) {
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                if (step > 1 && nx == pos[(step - 2) * 3] && ny == pos[(step - 2) * 3 + 1]
                        && nz == pos[(step - 2) * 3 + 2]) continue;
                if (get(nx, ny, nz) != want) continue;
                pos[step * 3] = nx; pos[step * 3 + 1] = ny; pos[step * 3 + 2] = nz;
                px = nx; py = ny; pz = nz;
                found = true;
                break;
            }
            if (!found) return false;
        }
        return true;
    }

    /** Grows a full creature behind a freshly placed head; returns false if there is no room. */
    /** Hatches a real chicken named "eegg" where an egg smashed. */
    private void spawnNamedChicken(ServerLevel level, int x, int y, int z) {
        net.minecraft.world.entity.Mob chick =
                (net.minecraft.world.entity.Mob) net.minecraft.world.entity.EntityType.CHICKEN.create(level);
        if (chick == null) return;
        net.minecraft.world.phys.Vec3 c = self.voxelCenter(x, y, z);
        chick.moveTo(c.x, c.y, c.z, level.random.nextFloat() * 360.0F, 0.0F);
        chick.setCustomName(net.minecraft.network.chat.Component.literal("eegg"));
        chick.setCustomNameVisible(true);
        chick.setPersistenceRequired();
        level.addFreshEntity(chick);
    }

    private boolean spawnCreatureChain(int hx, int hy, int hz, int dir, boolean worm,
                                       int bodyId, int tailId) {
        int bodyCount = worm ? 2 : 1;
        int[][] behind = new int[bodyCount + 1][3];
        int bx = hx, by = hy, bz = hz;
        for (int i = 0; i <= bodyCount; i++) {
            bx -= DX[dir]; by -= DY[dir]; bz -= DZ[dir];
            if (!creatureTargetOk(get(bx, by, bz), worm)) return false;
            behind[i][0] = bx; behind[i][1] = by; behind[i][2] = bz;
        }
        float temp = temp(hx, hy, hz);
        put(hx, hy, hz, worm ? Voxels.WORM : Voxels.ANT, temp, 0.0F, dir + 1);
        for (int i = 0; i <= bodyCount; i++) {
            int id = i < bodyCount ? bodyId : tailId;
            put(behind[i][0], behind[i][1], behind[i][2], id, temp, 0.0F, dir + 1);
        }
        changed = true;
        busy = true;
        return true;
    }

    /** Keeps heading most of the time, but ants prefer horizontal foraging and worms can dig down. */
    private int creatureDirection(int stored, boolean worm) {
        int d = stored - 1;
        if (d < 0 || d > 5) return worm ? r.nextInt(6) : HORIZONTAL_DIRS[r.nextInt(4)];
        if (r.nextFloat() < 0.28F) return worm ? r.nextInt(6) : HORIZONTAL_DIRS[r.nextInt(4)];
        if (!worm && (d == 2 || d == 3) && r.nextFloat() < 0.75F) {
            return HORIZONTAL_DIRS[r.nextInt(4)];
        }
        return d;
    }

    private static boolean creatureTargetOk(int id, boolean worm) {
        if (Voxels.isAntSegment(id) || Voxels.isWormSegment(id)) return false;
        if (worm) return id == 0 || id == Voxels.DIRT || id == Voxels.MYCELIUM;
        return id == 0 || id == Voxels.DIRT || id == Voxels.GLUCOSE || Voxels.isTreeLeaf(id);
    }

    /** Picks a legal step, trying the remembered heading first and then every other neighbour. */
    private int[] creatureTarget(int x, int y, int z, int stored, boolean worm) {
        int preferred = creatureDirection(stored, worm);
        int first = worm ? preferred : preferred;
        for (int i = 0; i < 6; i++) {
            int d = i == 0 ? first : (first + i) % 6;
            if (!worm && (d == 2 || d == 3) && r.nextFloat() < 0.7F) continue;
            int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
            int id = get(tx, ty, tz);
            if (creatureTargetOk(id, worm)) return new int[]{tx, ty, tz, id, d};
        }
        return null;
    }

    /** Tail lays the trail, every body steps into the segment ahead, and the head takes the new cell. */
    /** Reusable creature-chain scratch (chains are <= 4 segments): no per-move allocation. */
    private final int[] crIds = new int[4];
    private final int[] crExp = new int[4];
    private final int[] crChg = new int[4];
    private final int[] crLif = new int[4];
    private final int[] crSrs = new int[4];

    private void moveCreatureChain(int[] pos, int[] move, int trailing, boolean worm) {
        int count = pos.length / 3;
        int[] ids = crIds, exp = crExp, chg = crChg, lif = crLif, srs = crSrs;
        for (int i = 0; i < count; i++) {
            int px = pos[i * 3], py = pos[i * 3 + 1], pz = pos[i * 3 + 2];
            ids[i] = get(px, py, pz);
            int pi = idxI(px & snMask, py & snMask, pz & snMask);
            exp[i] = self.exposure()[pi] & 0xFF;
            chg[i] = self.charge()[pi] & 0xFF;
            lif[i] = self.life()[pi] & 0xFF;
            srs[i] = self.src()[pi] & 0xFF;
        }
        float temp = temp(pos[0], pos[1], pos[2]);
        int source = move[4] + 1;
        put(pos[(count - 1) * 3], pos[(count - 1) * 3 + 1], pos[(count - 1) * 3 + 2],
                trailing, AMBIENT, 0.0F, 0);
        for (int i = count - 1; i > 0; i--) {
            int tx = pos[(i - 1) * 3], ty = pos[(i - 1) * 3 + 1], tz = pos[(i - 1) * 3 + 2];
            put(tx, ty, tz, ids[i], temp, 0.0F, source);
            restoreCreatureState(tx, ty, tz, exp[i], chg[i], lif[i], srs[i]);
        }
        put(move[0], move[1], move[2], ids[0], temp, 0.0F, source);
        restoreCreatureState(move[0], move[1], move[2], exp[0], chg[0], lif[0], srs[0]);
        bumpHome(move[0], move[1], move[2]);
        busy = true;
    }

    /** Re-applies packed creature state after a move (put() resets these fields). */
    private void restoreCreatureState(int x, int y, int z, int exp, int chg, int lif, int sr) {
        int i = idxI(x & snMask, y & snMask, z & snMask);
        self.exposure()[i] = (byte) exp;
        self.charge()[i] = (byte) chg;
        self.life()[i] = (byte) lif;
        self.src()[i] = (byte) sr;
    }

}



