package com.powdercraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.powdercraft.PowderConfig;
import com.powdercraft.block.GravityAntiWellBlockEntity;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Fast particle renderer: every loose voxel is exactly one camera-facing 1/16-block pixel.
 * No cube faces and no per-voxel trigonometry for ordinary matter.
 *
 * <p>The visible pixels and their colours are cached per block entity. A still pile is scanned once,
 * then only the surviving quads are emitted each frame; the scan runs again only when occupancy or
 * colour changes. Flooded rooms are additionally culled to visible liquid surfaces and capped by a
 * configurable pixel budget, so a house full of water does not rebuild thousands of hidden pixels.</p>
 */
public class VoxelRenderer implements BlockEntityRenderer<VoxelBlockEntity> {
    private static final float S = 1.0F / 16.0F;
    private static final float HALF = 0.5F * S;

    // Exposed-face bits for the stable cube renderer; boundary faces count as exposed.
    private static final int FACE_PX = 1, FACE_NX = 2, FACE_PY = 4, FACE_NY = 8,
            FACE_PZ = 16, FACE_NZ = 32;
    // Six-neighbour steps for local density / surface checks in the cached mesh scan.
    private static final int[] GX = {1, -1, 0, 0, 0, 0};
    private static final int[] GY = {0, 0, 1, -1, 0, 0};
    private static final int[] GZ = {0, 0, 0, 0, 1, -1};
    private static final Map<VoxelBlockEntity, Cached> CACHE = new WeakHashMap<>();
    /** Interpolation offset (block units) for the creature part being drawn right now. Set by the
     *  main loop before each bird/fish/worm/ant call and consumed by birdQuad; render-thread only. */
    private static final float[] CREATURE_OFF = new float[3];
    /** Per-frame cell-size constants (wx = scaleX/sn etc.), set at each render() entry so
     *  pixelAniso/birdQuad don't divide per voxel. Render thread only, no nesting. */
    static float FRAME_WX, FRAME_WY, FRAME_WZ, FRAME_C0;
    /** Retained-VBO state: permanent disable on GL error (the path itself is disabled). */
    private static boolean gpuBroken;
    /** Geometry-rebuild budget state (per frame, render thread). */
    private static long rebuildFrameMs = -1L;
    private static int rebuildCount;
    /** Monotonic render-frame id (for re-invalidation detection on cached meshes). */
    static int frameId;
    /** Stale fields whose occupancy already equals their mesh: rebuild skipped as wasted work. */
    static int skippedValidRebuilds;
    private static final Vector3f RIGHT = new Vector3f();
    private static final Vector3f UP = new Vector3f();
    private static final Vector3f FORWARD = new Vector3f();
    /** Per-frame camera and buffer setup, hoisted out of the per-field loop (reset in beginFrame). */
    private static net.minecraft.client.Camera frameCamera;
    private static Vec3 frameCamPos;
    private static MultiBufferSource frameBuffers;
    private static VertexConsumer frameDebugVc;
    /** Temporary toward-camera depth bias applied to coplanar glow quads (0 outside halo drawing). */
    private static float DEPTH_PUSH;

    /**
     * RAM-side mesh description. The arrays stay resident so a still pile is never rescanned; only the
     * visible subset is emitted into the normal render buffer each frame.
     */
    static final class Cached {
        int wellStep = -1;
        int dynStep = -1;
        int shape;
        /** Frame id of the last completed rebuild (-1 = never), for re-invalidation detection. */
        int rebuiltFrame = -1;
        final int cap;
        final boolean fullBits; // stored as fsFullBits: full bits OR shader pack active
        int color;
        long meshTime;
        final int[] visible;
        final short[] ids;
        final int[] rgba;
        final byte[] rainbow;
        final byte[] dynamic;
        final byte[] liquid;
        final byte[] faces;
        /** One byte per slot of stable material decisions (see drawRecord). */
        final byte[] rec;
        /** Stable instancing reject (0 = may instance), computed at rebuild from the slot arrays. */
        int instReject;
        /** Instanced-texture strength baked into the current instance buffer (-1 = none yet). */
        int instTex = -1;
        /** Dynamic-colour stream: colour VBO, uploaded generation, and cached slot list. */
        int instColorVbo = -1;
        int instDynVbo = -1;
        /** Content hash of the offset stream already on the GPU (skip unchanged re-uploads). */
        long instDynHash;
        int instColorStamp = -1;
        int instColorGen;
        int[] dynSlots;
        /** Slot indices in upload order; also encodes small pixels and reconstructed proxies. */
        int[] instOrder;
        /** Number of valid entries in {@link #instOrder}. */
        int instCount;
        /** True when this field contains at least one liquid slot (computed at rebuild). */
        final boolean hasLiquid;
        /** Last reconstruction mode (moving liquid or not) baked into the instance buffers. */
        boolean instMoving;
        /** Neighbour occupancy signature the current instance buffers were built against. */
        long instNbSig;
        /** Motion-data generation baked into the dynamic offset buffer (-1 = none). */
        int instMotionStamp = -1;
        /** Whether the last offset scan carried any nonzero motion data. */
        boolean instDynHasData;
        final int[] tints;
        final int[] small;
        final short[] smallIds;
        final int[] smallRgba;
        final byte[] smallRainbow;
        final byte[] smallDynamic;
        final int[] smallTints;
        final boolean hasDynamic;
        /** Per-slot base centre (x,y,z triples) for the loose billboard path, computed once at
         *  rebuild so the per-frame draw loop needs no divisions. Empty for stable fields. */
        final float[] centers;
        /** LOD scramble permutation for this cache's visible count, computed once at rebuild. */
        final int perm;
        /** Per-slot: emit per-frame (dynamic colour, creature, or gliding) vs baked in the VBO. */
        final boolean[] dynSlot;
        /** Per-slab segment caches for partial rebuilds (loose 16^3 only; null otherwise). */
        Slab[] slabs;
        int[] slabRanges;
        /** Retained GPU vertex buffer of static slots, captured on the first frame after rebuild. */
        com.mojang.blaze3d.vertex.VertexBuffer vbo;
        boolean vboFailed;
        /** Experimental instanced path: per-field instance VBO and the versions it holds. */
        int instVbo = -1;
        int instShape = -1;
        int instColor = -1;
        /** Effective count this cache's sampling threshold was computed from (hysteresis chain). */
        final int sampleCount;
        /** Per-slot colour-input key (loose path dyn refresh): unchanged key = reuse rgba
         *  instead of recomputing fastColor. Lazily allocated on the render thread. */
        int[] colorKey;
        /** Consecutive frames this mesh was stale and deferred; drives rebuild fairness. */
        int staleFrames;
        /** Lazy surface mask for budget-thinned LOD, derived from builtC; null until needed. */
        byte[] surf;

        Cached(int shape, int color, int cap, boolean fullBits, long meshTime, int[] visible, short[] ids,
               int[] rgba, byte[] rainbow, byte[] dynamic, byte[] liquid, byte[] faces,
               int[] tints, int[] small, short[] smallIds, int[] smallRgba,
               byte[] smallRainbow, byte[] smallDynamic, int[] smallTints,
               boolean hasDynamic, float[] centers, int perm, int sampleCount, boolean[] dynSlot, byte[] rec,
               int instReject) {
            this.shape = shape;
            this.color = color;
            this.cap = cap;
            this.fullBits = fullBits;
            this.meshTime = meshTime;
            this.visible = visible;
            this.ids = ids;
            boolean liq = false;
            for (short id : ids) {
                if (id > 0 && Voxels.kind(id) == Voxels.K.LIQUID) { liq = true; break; }
            }
            this.hasLiquid = liq;
            this.rgba = rgba;
            this.rainbow = rainbow;
            this.dynamic = dynamic;
            this.liquid = liquid;
            this.faces = faces;
            this.rec = rec;
            this.instReject = instReject;
            this.tints = tints;
            this.small = small;
            this.smallIds = smallIds;
            this.smallRgba = smallRgba;
            this.smallRainbow = smallRainbow;
            this.smallDynamic = smallDynamic;
            this.smallTints = smallTints;
            this.hasDynamic = hasDynamic;
            this.centers = centers;
            this.perm = perm;
            this.sampleCount = sampleCount;
            this.dynSlot = dynSlot;
        }
    }

    // Rebuilds happen on the render thread, so these 4096-cell scratch buffers can be reused instead of
    // allocating five new arrays every 50 ms while a field is changing.
    private static int[] SCRATCH_VISIBLE = new int[48*48*48];
    private static short[] SCRATCH_IDS = new short[48*48*48];
    private static byte[] SCRATCH_RAINBOW = new byte[48*48*48];
    private static byte[] SCRATCH_DYNAMIC = new byte[48*48*48];
    private static byte[] SCRATCH_LIQUID = new byte[48*48*48];
    private static byte[] SCRATCH_FACES = new byte[48*48*48];
    private static int[] SCRATCH_TINT = new int[48*48*48];
    /** Thinned draw subset (slot indices) chosen by {@link LodSelector} when the budget caps. */
    private static int[] LOD_SLOTS = new int[48*48*48];
    /** All-zero mask of the same length: uniform hash thinning when no mask was computed yet. */
    private static byte[] ZERO_MASK = new byte[48*48*48];
    /** First-time surface masks allowed per frame (each costs ~10 ns/voxel). */
    private static final int MASK_BUDGET_PER_FRAME = 32;
    private static int[] SCRATCH_COLORS = new int[48*48*48];
    private static float[] SCRATCH_CENTER = new float[48*48*48 * 3];
    // Greedy wall meshing scratch (render thread only): collected wall voxels for the loose path.
    private static int[] WALL_CELL = new int[4096];
    private static int[] WALL_RGBA = new int[4096];
    private static byte[] WALL_FACES = new byte[4096];
    private static int[] GREEDY_MASK = new int[48 * 48];
    private static boolean[] GREEDY_VISITED = new boolean[48 * 48];

    /** Config snapshot: render reads these once per frame, not once per pixel or per config lookup. */
    private record Tuning(int refreshMs, int cap, int globalBudget, boolean cullSame,
                          float liquidShrink, float liquidMin,
                          float secondaryScale, float secondaryDrop,
                          double secondaryFraction, double secondaryCapFraction) {}

    private static volatile Tuning tuning;
    /** Even sampling keeps distant flooded blocks visible without drawing every interior pixel. */
    private static volatile float frameKeep = 1.0F;
    private static int rawLastFrame;
    private static int rawThisFrame;
    // ---- Debug-overlay instrumentation (reset in beginFrame; no behavior) ----
    public static long frameRenderNs, frameRebuildNs;
    public static long frameScanNs, frameEmitNs, frameWallNs;
    public static int frameFields, frameVboFields, frameEmittedFields;
    public static int frameRebuilds, frameDeferredRebuilds;
    public static int frameVisited, frameEmitted, frameStaticSlots, frameDynSlots;
    public static int frameStaticQuads, frameDynQuads, frameCulled;
    /** Voxels that took the ordinary-billboard fast path vs the general path. */
    public static int frameFastVoxels, frameSpecialVoxels;
    /** Experimental instanced path: fields drawn instanced / legacy this frame, and instanced CPU time. */
    public static int frameInstancedFields, frameLegacyFields;
    public static long frameInstancedNs;
    /** Voxel counts per path: static instanced, dynamic instanced, legacy. */
    public static int frameInstStaticVoxels, frameInstDynamicVoxels, frameLegacyVoxels;
    /** Instanced offset uploads this frame and their bytes (dynamic fields only). */
    public static int frameOffsetUploads;
    public static long frameOffsetBytes;
    /** CPU time spent deciding instancing eligibility (was previously untimed). */
    public static long frameInstEligNs;
    private static int capHitFrames, capFrames;
    // ---- Frame-level snapshot of render flags (MirrorPass state is deliberately never cached) ----
    private static int fsBloomLevel;
    private static boolean fsDither, fsSheen, fsTrails, fsShimmer, fsFullBits, fsFastEmit, fsInstanced;
    private static long frameNowMs;
    private static long frameGameTime = -1L;
    public static long frameSetupNs;
    /** Oldest stale-mesh age this frame / previous frame (age-prioritized rebuild fairness). */
    private static long staleAgeMax, staleAgeMaxPrev;
    // ---- LOD mask instrumentation (per frame, reset in beginFrame) ----
    /** Time spent computing lazy surface masks this frame. */
    public static long maskCalcNs;
    /** Masks computed / reused this frame, and fields that actually needed LOD. */
    public static int masksCalculated, masksReused, fieldsRequiringLod;
    /**
     * Boundary coordination: block positions next to a field rebuilt last frame get rebuild
     * priority (their shared boundary just changed). Two sets are swapped every frame so the
     * boost lasts exactly one frame; bounded by six neighbours per rebuilt field.
     */
    private static java.util.HashSet<Long> boundaryBoostCurrent = new java.util.HashSet<>();
    private static java.util.HashSet<Long> boundaryBoostNext = new java.util.HashSet<>();
    // ---- Sampled emission profiling: 1 in 512 voxels, every category timed on a sample ----
    private static final int PROF_MASK = 4095;
    public static final int PC_PREP = 0, PC_COLOR = 1, PC_COND = 2, PC_GEOM = 3, PC_CULL = 4,
            PC_BIRD_GEOM = 5, PC_SUBMIT = 6, PC_VBO_DRAW = 7, PC_COUNT = 8;
    public static final int PP_BB = 0, PP_CREATURE = 1, PP_WALL = 2, PP_CULL = 3, PP_OTHER = 4, PP_COUNT = 5;
    private static final String[] PC_NAMES = {"prep", "color", "cond", "geom", "cull", "bgeom", "submit", "vbodraw"};
    private static final String[] PP_NAMES = {"bb", "creat", "wall", "cull", "other"};
    public static final long[] profCatNs = new long[PC_COUNT];
    public static final int[] profCatN = new int[PC_COUNT];
    public static final int[] profPathN = new int[PP_COUNT];
    /** Voxels selected for sampling this frame (counted at selection, not at emission). */
    public static int profSelected;
    private static boolean profSample;
    private static int profCat;
    private static boolean profCreature;
    private static long profTp;
    private static long profBirdTp;

    public static String profCatName(int i) {
        return i >= 0 && i < PC_NAMES.length ? PC_NAMES[i] : "?";
    }

    public static String profPathName(int i) {
        return i >= 0 && i < PP_NAMES.length ? PP_NAMES[i] : "?";
    }

    /** Which voxel renderer is active (shown on the overlay). */
    public static String activeRendererName() {
        return PowderConfig.RENDER_INSTANCED.get() == 1 ? "instanced(experimental)" : "billboard(legacy)";
    }

    /** Quads emitted per visual path this frame. */
    public static int frameQuadsBillboard, frameQuadsCreature, frameQuadsBloom, frameQuadsSmall;

    /**
     * Closes the current category: accumulates its time and opens the next one.
     * Called only on sampled voxels (1 in 512), so the nanoTime cost stays negligible.
     */
    private static void profMark(int cat) {
        if (!profSample) return;
        long now = System.nanoTime();
        profCatNs[cat] += now - profTp;
        profCatN[cat]++;
        profTp = now;
    }

    /** Share of frames (session) where the global draw budget capped the scene. */
    public static float capHitPercent() {
        return capFrames == 0 ? 0.0F : 100.0F * capHitFrames / capFrames;
    }

    private static boolean recordsVerified;

    /**
     * One-time automated self-check: for every registered element id the packed draw record must
     * reproduce the original per-voxel expressions exactly (wall, creature, gas/energy, scale).
     * Logs only on mismatch; runs once from {@link #beginFrame()} after the registry is ready.
     */
    private static void verifyDrawRecords() {
        for (int id = 0; id < Voxels.count(); id++) {
            byte rr = drawRecord(id);
            boolean legacyCreature = id == Voxels.BIRD || id == Voxels.FISH
                    || Voxels.isWormSegment(id) || Voxels.isAntSegment(id);
            boolean legacyGasEnergy = Voxels.kind(id) == Voxels.K.GAS || Voxels.isEnergy(id);
            boolean legacyWall = Voxels.isWall(id);
            float legacyScale = 1.0F;
            if (id == Voxels.DUSTY || id == Voxels.GLOW_MOTE) {
                legacyScale *= (id == Voxels.DUSTY ? 0.35F : 0.45F);
            } else if (id == Voxels.FISH) {
                legacyScale *= 2.10F;
            } else if (Voxels.isWormSegment(id)) {
                legacyScale *= id == Voxels.WORM_TAIL ? 1.15F : 1.35F;
            } else if (Voxels.isAntSegment(id)) {
                legacyScale *= id == Voxels.ANT_TAIL ? 1.05F : 1.20F;
            }
            if (((rr & DR_CREATURE) != 0) != legacyCreature
                    || ((rr & DR_GAS_OR_ENERGY) != 0) != legacyGasEnergy
                    || ((rr & DR_WALL) != 0) != legacyWall
                    || SCALE_CLASS[(rr >> 3) & 7] != legacyScale) {
                org.slf4j.LoggerFactory.getLogger("powdercraft").error(
                        "Draw-record mismatch for element id {} (record {}, legacy scale {})",
                        id, rr, legacyScale);
            }
        }
    }

    /** Share of the requested voxel quads kept by the global draw budget this frame (100 = no thinning). */
    public static float budgetKeepPercent() {
        return frameKeep * 100.0F;
    }

    /** Voxel quads requested last frame (before the global draw budget thins them). */
    public static int rawQuadsLastFrame() {
        return rawLastFrame;
    }

    /** The global per-frame voxel quad budget in force. */
    public static int drawBudgetQuads() {
        return tuning().globalBudget;
    }

    /**
     * Boundary voxels that exist in the simulation but not in the drawn mesh: occupied
     * top-row cells whose last-built id was empty. Top-row cells are never interior-culled,
     * so a positive count is confirmed missing geometry, not merely a stale mesh.
     */
    public static int missingTopCells(VoxelBlockEntity be) {
        int sn = be.simN();
        int missing = 0;
        for (int x = 0; x < sn; x++) {
            for (int z = 0; z < sn; z++) {
                int i = be.idx(x, sn - 1, z);
                if (be.c[i] != 0 && be.builtC[i] == 0) missing++;
            }
        }
        return missing;
    }

    /** Oldest deferred mesh age seen last frame, in ms (the backlog's oldest entry). */
    public static long oldestStaleMs() {
        return staleAgeMaxPrev;
    }

    /** Called once at the start of each client render frame from ClientEvents. */
    public static void beginFrame() {
        RenderDebug.beginFrame(); // DIAG: per-frame counters for the F8/F9 overlay
        if (!recordsVerified) {
            recordsVerified = true;
            verifyDrawRecords();
        }
        // Snapshot the render toggles once per frame: the draw loop reads them thousands of times.
        fsBloomLevel = ClientSimState.bloomLevel;
        fsDither = ClientSimState.ditherDissolve;
        fsSheen = ClientSimState.liquidSheen;
        fsTrails = ClientSimState.motionTrails;
        fsShimmer = ClientSimState.heatShimmer;
        fsFullBits = ClientSimState.fullBits;
        fsFastEmit = PowderConfig.RENDER_FAST_EMIT.get() == 1;
        fsInstanced = PowderConfig.RENDER_INSTANCED.get() == 1;
        frameNowMs = System.nanoTime() / 1_000_000L;
        frameGameTime = -1L; // resolved lazily: needs a Level
        frameSetupNs = 0L;
        staleAgeMaxPrev = staleAgeMax;
        staleAgeMax = 0L;
        frameId++;
        skippedValidRebuilds = 0;
        maskCalcNs = 0L;
        masksCalculated = 0;
        masksReused = 0;
        fieldsRequiringLod = 0;
        // Boundary boost from last frame's rebuilds applies to this frame only.
        var boostSwap = boundaryBoostCurrent;
        boundaryBoostCurrent = boundaryBoostNext;
        boundaryBoostNext = boostSwap;
        boundaryBoostNext.clear();
        Tuning t = tuning();
        rawLastFrame = rawThisFrame;
        rawThisFrame = 0;
        frameKeep = rawLastFrame <= t.globalBudget ? 1.0F
                : Math.max(0.01F, (float) t.globalBudget / rawLastFrame);
        capFrames++;
        if (rawLastFrame > t.globalBudget) capHitFrames++;
        frameRenderNs = 0L;
        frameRebuildNs = 0L;
        frameScanNs = 0L;
        frameEmitNs = 0L;
        frameWallNs = 0L;
        frameFields = 0;
        frameVboFields = 0;
        frameEmittedFields = 0;
        frameRebuilds = 0;
        frameDeferredRebuilds = 0;
        frameVisited = 0;
        frameEmitted = 0;
        frameStaticSlots = 0;
        frameDynSlots = 0;
        frameStaticQuads = 0;
        frameDynQuads = 0;
        frameCulled = 0;
        frameFastVoxels = 0;
        frameSpecialVoxels = 0;
        frameInstancedFields = 0;
        frameLegacyFields = 0;
        frameInstancedNs = 0L;
        frameInstStaticVoxels = 0;
        frameInstDynamicVoxels = 0;
        frameLegacyVoxels = 0;
        frameOffsetUploads = 0;
        frameOffsetBytes = 0L;
        java.util.Arrays.fill(instRejectCounts, 0);
        frameInstEligNs = 0L;
        InstancedBillboards.frameDrawCalls = 0;
        InstancedBillboards.frameStateQueries = 0;
        InstancedBillboards.discard();
        frameCamera = null;
        frameCamPos = null;
        frameBuffers = null;
        frameDebugVc = null;
        profSelected = 0;
        java.util.Arrays.fill(profCatNs, 0L);
        java.util.Arrays.fill(profCatN, 0);
        java.util.Arrays.fill(profPathN, 0);
        frameQuadsBillboard = 0;
        frameQuadsCreature = 0;
        frameQuadsBloom = 0;
        frameQuadsSmall = 0;
    }

    /**
     * True when every visible slot is an ordinary billboard with static position and colour:
     * no special flags or scale classes, no dynamic colour, no interpolation offsets, and no
     * frame effect (bloom/sheen/shimmer/dissolve/trails/full-bits) that would rewrite colours.
     */
    /** Instanced path status for the overlay: why it drew or did not draw this frame. */
    public static int instStatus;
    public static final String[] INST_STATUS = {
            "off", "unsupported", "empty", "glfail", "drawn",
            "no:offActive", "no:fracY", "no:smallDyn", "no:special", "no:effect", "no:alpha"};

    /**
     * True when every visible slot is an ordinary billboard with static position and colour.
     * The stable material part is cached at rebuild time (instReject); only frame effects,
     * interpolation state and per-slot fracY are checked here.
     */
    /** Slot indices whose colour is dynamic (cached once per rebuild; never scanned per frame). */
    private static int[] dynamicSlots(byte[] dynamic) {
        int n = 0;
        for (byte b : dynamic) if (b != 0) n++;
        int[] out = new int[n];
        int w = 0;
        for (int j = 0; j < dynamic.length; j++) if (dynamic[j] != 0) out[w++] = j;
        return out;
    }

    /** Per-frame count of fields rejected by each instancing reason (index = INST_STATUS). */
    public static final int[] instRejectCounts = new int[11];

    private static boolean instancedEligible(VoxelBlockEntity be, Cached cache) {
        if (fsBloomLevel != 0 || fsSheen || fsShimmer || fsDither || fsTrails || fsFullBits) {
            instStatus = 9;
            instRejectCounts[9]++;
            return false;
        }
        if (cache.instReject != 0) {
            instStatus = cache.instReject == 2 ? 10 : cache.instReject == 3 ? 7 : 8;
            instRejectCounts[instStatus]++;
            return false;
        }
        // Position offsets and sub-cell fall fractions are supported by the dynamic offset
        // stream (attributes 5/6), so they no longer reject the field.
        return true;
    }

    /** Stable instancing reject (0 = may instance): 1 special, 2 transparency, 3 secondary pixels. */
    private static int instRejectScan(short[] ids, byte[] dynamic, short[] smallIds, byte[] smallDynamic, int[] rgba) {
        for (int j = 0; j < ids.length; j++) {
            int id = ids[j];
            if (drawRecord(id) != 0 || id == Voxels.GRAVITY || id == Voxels.REFLECTION_GEL) return 1;
        }
        for (int j = 0; j < rgba.length; j++) if ((rgba[j] >>> 24) != 255) return 2;
        for (int j = 0; j < smallIds.length; j++) {
            int id = smallIds[j];
            if (id == Voxels.GRAVITY || Voxels.isEnergy(id) || Voxels.kind(id) == Voxels.K.GAS) return 3;
        }
        for (int j = 0; j < smallDynamic.length; j++) if (smallDynamic[j] != 0) return 3;
        // Primary dynamic colours are supported through the separate colour stream.
        return 0;
    }

    /** Drops every cached mesh; call when a render-style toggle changes what rebuild() produces. */
    public static void invalidateAll() {
        for (Cached c : CACHE.values()) {
            if (c.vbo != null) {
                try { c.vbo.close(); } catch (Throwable ignored) {}
                c.vbo = null;
            }
            if (c.instVbo >= 0) {
                InstancedBillboards.free(c.instVbo);
                c.instVbo = -1;
            }
            if (c.instColorVbo >= 0) {
                InstancedBillboards.free(c.instColorVbo);
                c.instColorVbo = -1;
            }
            if (c.instDynVbo >= 0) {
                InstancedBillboards.free(c.instDynVbo);
                c.instDynVbo = -1;
                c.instDynHash = 0L;
                c.instMotionStamp = -1;
                c.instDynHasData = false;
            }
        }
        CACHE.clear();
    }

    public static void refreshTuning() {
        // Locked (no UI sliders): mesh refresh and the pixel/quad safety caps stay at defaults.
        tuning = new Tuning(
                Math.min(50, Math.max(0, PowderConfig.qualityMeshRefreshMs())),
                Math.max(256, PowderConfig.qualityPixelCap()),
                Math.max(1000, PowderConfig.MAX_DRAWN_QUADS_PER_FRAME.get()),
                PowderConfig.RENDER_CULL_SAME_INTERIOR.get(),
                Math.max(0.0F, PowderConfig.RENDER_LIQUID_EDGE_SHRINK.get().floatValue()),
                PowderConfig.RENDER_LIQUID_EDGE_MIN_SCALE.get().floatValue(),
                PowderConfig.RENDER_SECONDARY_SCALE.get().floatValue(),
                PowderConfig.RENDER_SECONDARY_DROP.get().floatValue(),
                PowderConfig.RENDER_SECONDARY_FRACTION.get().floatValue(),
                PowderConfig.RENDER_SECONDARY_CAP_FRACTION.get());
    }

    private static Tuning tuning() {
        Tuning t = tuning;
        if (t == null) {
            refreshTuning();
            t = tuning;
        }
        return t;
    }

    public VoxelRenderer(BlockEntityRendererProvider.Context context) {}

    public boolean shouldRenderOffScreen(VoxelBlockEntity be) {
        return be.renderOffScreen();
    }

    public net.minecraft.world.phys.AABB getRenderBoundingBox(VoxelBlockEntity be) {
        return be.renderAabb();
    }

    @Override
    public void render(VoxelBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers,
                       int light, int overlay) {
        long t0 = System.nanoTime();
        try {
            renderBody(be, partialTick, pose, buffers, light, overlay);
        } finally {
            frameRenderNs += System.nanoTime() - t0;
        }
    }

    /** The draw itself; measured as a whole by {@link #render} (overlay instrumentation). */
    private void renderBody(VoxelBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers,
                       int light, int overlay) {
        long setupStart = System.nanoTime();
        if (be.isRemoved()) { CACHE.remove(be); return; } // unloaded/invalid: never hold it in the cache
        Tuning t = tuning();
        MirrorPass.addField(be);
        long nowMs = frameNowMs;
        int refresh = t.refreshMs;
        // Game time is a frame constant: resolve it once (needs a Level, so lazily).
        if (frameGameTime < 0L) {
            frameGameTime = be.getLevel() == null ? 0L : be.getLevel().getGameTime();
        }
        // One time value for every colour path: cached mesh, recolour and animated refresh must
        // agree, otherwise animated elements (lava especially) snap between two palettes and blink.
        float time = (frameGameTime + partialTick) / 20.0F;
        Cached cache = CACHE.get(be);
        int cap = Math.min(t.cap, Math.min(be.simSize(), 131072));
        boolean stale = cache == null || cache.shape != be.shapeVersion || cache.color != be.colorVersion
                || cache.cap != cap || cache.fullBits != fsFullBits;
        int diagMeshVersion = cache == null ? -1 : cache.shape; // what a deferred draw shows
        boolean diagDeferred = false;
        boolean diagRebuilt = false;
        int diagStaleFrames = cache == null ? 0 : cache.staleFrames;
        boolean diagRebuiltLastFrame = cache != null && cache.rebuiltFrame == frameId - 1;
        frameSetupNs += System.nanoTime() - setupStart;
        if (stale && (cache == null || nowMs - cache.meshTime >= refresh)) {
            // Heat/pressure colour changes keep the same sampled pixels: patch the cached arrays instead
            // of rescanning 4096 cells. Shape or cap changes replace the sampled mesh.
            boolean replace = cache == null || cache.shape != be.shapeVersion || cache.cap != cap
                    || cache.fullBits != fsFullBits;
            if (replace && cache != null && cache.cap == cap && cache.fullBits == fsFullBits
                    && java.util.Arrays.equals(be.c, be.builtC)) {
                // shapeVersion moved but occupancy equals the mesh snapshot (colour/temperature
                // touches, or swaps that restored state): the mesh is already geometrically
                // valid, so a rebuild would be wasted budget. Adopt the version and skip.
                cache.shape = be.shapeVersion;
                replace = false;
                skippedValidRebuilds++;
            }
            // Rebuild budget: at most 6 geometry rebuilds per frame (render thread). Excess
            // stale fields draw their previous cache this frame and rebuild next frame - spreading
            // the herd that otherwise spikes frames (and stalls packet processing) at scale.
            boolean deferRebuild = false;
            if (replace) {
                if (nowMs != rebuildFrameMs) {
                    rebuildFrameMs = nowMs;
                    rebuildCount = 0;
                }
                if (cache != null) {
                    long age = nowMs - cache.meshTime;
                    staleAgeMax = Math.max(staleAgeMax, age);
                    // Time-budgeted admission with urgency: boundary-missing fields first,
                    // then fields adjacent to last frame's rebuilds, then long-stale fields
                    // (fairness) and huge lags. The expensive boundary check only runs once
                    // the budget is into its reserved tail, where the decision matters.
                    boolean boundaryMissing = frameRebuildNs >= RebuildUrgency.RESERVE_NS
                            && missingTopCells(be) > 0;
                    boolean boundaryBoost = boundaryBoostCurrent.contains(be.getBlockPos().asLong());
                    int urgency = RebuildUrgency.score(boundaryMissing, boundaryBoost,
                            be.shapeVersion - cache.shape, cache.staleFrames);
                    deferRebuild = RebuildUrgency.defer(rebuildCount, urgency, frameRebuildNs);
                    if (deferRebuild) cache.staleFrames++;
                }
                if (!deferRebuild) rebuildCount++;
            }
            diagDeferred = deferRebuild;
            diagRebuilt = replace && !deferRebuild;
            if (!deferRebuild) {
            long rbStart = System.nanoTime();
            Cached prevCache = cache;
            cache = replace ? rebuild(be, nowMs, time, cache) : recolor(be, cache, nowMs, time);
            if (replace && be.clientSyncNano != 0L) {
                // Lifecycle: snapshot received -> mesh rebuilt.
                long nowN = System.nanoTime();
                VoxelBlockEntity.clientToRebuildNs += nowN - be.clientSyncNano;
                VoxelBlockEntity.clientToRebuildN++;
                be.rebuiltNano = nowN;
                be.clientSyncNano = 0L;
            }
            if (prevCache != null && prevCache != cache && prevCache.vbo != null) {
                try { prevCache.vbo.close(); } catch (Throwable ignored) {}
            }
            if (!replace && cache.vbo != null) {
                // Recolour changed baked colours: drop the retained buffer, recapture next frame.
                try { cache.vbo.close(); } catch (Throwable ignored) {}
                cache.vbo = null;
            }
            CACHE.put(be, cache);
            if (replace) {
                cache.rebuiltFrame = frameId;
                System.arraycopy(be.c, 0, be.builtC, 0, Math.min(be.c.length, be.builtC.length));
                frameRebuilds++;
                // Boundary coordination (Part C): the neighbours' shared boundary just
                // changed on our side, so give them rebuild priority next frame.
                var bp = be.getBlockPos();
                boundaryBoostNext.add(bp.above().asLong());
                boundaryBoostNext.add(bp.below().asLong());
                boundaryBoostNext.add(bp.east().asLong());
                boundaryBoostNext.add(bp.west().asLong());
                boundaryBoostNext.add(bp.south().asLong());
                boundaryBoostNext.add(bp.north().asLong());
            }
            frameRebuildNs += System.nanoTime() - rbStart;
            } else {
                frameDeferredRebuilds++;
            }
        }
        if (cache == null) return;
        if (be.rebuiltNano != 0L) {
            // Lifecycle: mesh rebuilt -> first frame drawn with it.
            long nowN = System.nanoTime();
            VoxelBlockEntity.rebuildToVisibleNs += nowN - be.rebuiltNano;
            VoxelBlockEntity.rebuildToVisibleN++;
            be.rebuiltNano = 0L;
        }
        long scanStart = System.nanoTime();
        frameFields++;
        // DIAG: per-field version report for the automatic diagnostic (see RenderDebug).
        RenderDebug.noteField(be, diagRebuilt ? be.shapeVersion : diagMeshVersion, diagRebuilt, diagDeferred,
                diagStaleFrames, diagRebuiltLastFrame);
        if (ClientSimState.fieldGrid) drawFieldGrid(buffers, pose, be);

        // A sealed chamber is tiny and camera-position dependent, so it keeps the fixed-axis path.
        // Loose dust uses the RAM-cached billboard mesh below.
        if (be.stableRender()) {
            frameEmittedFields++;
            renderStable(be, pose, buffers, cache, partialTick);
            frameScanNs += System.nanoTime() - scanStart;
            return;
        }

        // Sample uniformly across the whole block instead of drawing only the first N scanned pixels.
        // The raw count feeds the next frame's global budget; every voxel still exists in the sim and Jade.
        int[] visible = cache.visible;
        int count = visible.length;
        // Per-frame LOD subset sampling is off at the full-smooth quality tier: swapping the drawn
        // subset as the global budget fluctuates made voxels pop in and out frame-to-frame. At
        // weaker tiers it thins distant/dense fields instead (pow2-quantised step, scrambled).
        int step = PowderConfig.qualityLodEnabled() ? lodStep(count) : 1;
        int offset = step <= 1 ? 0 : Math.floorMod(be.getBlockPos().hashCode(), step);
        rawThisFrame += visible.length + cache.small.length;

        // A field may span several blocks. Tiny World's 3x3x3 field is centred on its middle block,
        // so the default zero offset already puts the pixel grid at the true centre.
        pose.pushPose();
        pose.translate(be.renderOffsetX(), be.renderOffsetY(), be.renderOffsetZ());

        // Per-frame invariants: every field shares the camera and the buffer source, and the
        // DebugQuads RenderType resolves to one BufferBuilder (one draw at flush, not one per
        // field). The first field of the frame resolves the camera; later fields reuse it.
        if (frameCamera == null) {
            Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
            frameCamera = camera;
            RIGHT.set(camera.getLeftVector()).negate();
            UP.set(camera.getUpVector());
            FORWARD.set(camera.getLookVector());
            frameCamPos = camera.getPosition();
        }
        Matrix4f m = pose.last().pose();
        prepareEmit(m);
        if (frameBuffers != buffers) {
            frameBuffers = buffers;
            frameDebugVc = buffers.getBuffer(RenderType.debugQuads());
        }
        VertexConsumer vc = frameDebugVc;
        // Retained-VBO capture: on the first frame after a rebuild, tee static slots' vertices
        // into a persistent buffer; later frames draw it directly and emit only dynamic slots.
        boolean hadVbo = cache.vbo != null;
        if (hadVbo) frameVboFields++; else frameEmittedFields++;
        TeeVertexConsumer tee = null;
        // Retained VBO round 2: enabled with GL-error probing + session auto-disable on any
        // error (round 1 crashed the AMD driver via an INVALID_OPERATION storm under Embeddium).
        // Also skipped during the first 2 s of the session (shader/dimension warmup window).
        final boolean retainedEnabled = retainedAvailable();
        if (retainedEnabled && !hadVbo && !cache.vboFailed) {
            try {
                tee = new TeeVertexConsumer(vc);
                tee.cap = new com.mojang.blaze3d.vertex.BufferBuilder(4096);
                tee.cap.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS,
                        com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
                vc = tee;
            } catch (Throwable err) {
                tee = null;
                cache.vboFailed = true;
            }
        }
        // Draw retained geometry BEFORE the vanilla batch opens its first vertex (no live
        // BufferBuilder state to disturb), using this frame's pose matrix.
        if (retainedEnabled && hadVbo && cache.vbo != null) {
            long vboT0 = System.nanoTime();
            drawRetained(cache, m);
            profCatNs[PC_VBO_DRAW] += System.nanoTime() - vboT0;
            profCatN[PC_VBO_DRAW]++;
        }
        Vec3 camPos = frameCamPos != null ? frameCamPos
                : Minecraft.getInstance().gameRenderer.getMainCamera().getPosition(); // fallback: no beginFrame
        double camX = camPos.x - be.getBlockPos().getX() - be.renderOffsetX();
        double camY = camPos.y - be.getBlockPos().getY() - be.renderOffsetY();
        double camZ = camPos.z - be.getBlockPos().getZ() - be.renderOffsetZ();
        double sx = be.voxelScaleX(), sy = be.voxelScaleY(), sz = be.voxelScaleZ();
        FRAME_WX = (float) (sx / be.simN()); FRAME_WY = (float) (sy / be.simN()); FRAME_WZ = (float) (sz / be.simN());
        FRAME_C0 = be.simN() * 0.5F;
        double minX = 0.5D - sx * 0.5D, maxX = 0.5D + sx * 0.5D;
        double minY = 0.5D - sy * 0.5D, maxY = 0.5D + sy * 0.5D;
        double minZ = 0.5D - sz * 0.5D, maxZ = 0.5D + sz * 0.5D;
        float snf = be.simN();
        float baseHalf = 0.5F * Math.max(1.0F, (float) Math.max(sx, Math.max(sy, sz))) / snf * ClientSimState.voxelSize;
        float brx = RIGHT.x * baseHalf, bry = RIGHT.y * baseHalf, brz = RIGHT.z * baseHalf;
        float bux = UP.x * baseHalf, buy = UP.y * baseHalf, buz = UP.z * baseHalf;
        // Field-constant corner offsets for the ordinary fast path: c ± (r + u) and c ± (r - u).
        F_RPX = brx + bux; F_RPY = bry + buy; F_RPZ = brz + buz;
        F_RMX = brx - bux; F_RMY = bry - buy; F_RMZ = brz - buz;

        // The mesh itself is cached in RAM; only the visible subset is emitted into the active render
        // buffer. This keeps the draw compatible with Embeddium/Sodium instead of issuing raw GL calls.
        // The violet well animates at 3 fps: colours are recomputed only when this counter changes.
        int wellStep = (int) (time * 3.0F);
        boolean wellTick = wellStep != cache.wellStep;
        float wellTime = wellStep / 3.0F;
        // Animate dynamic colours at 30 Hz: the waveforms are 1-6 Hz, so 120 Hz was pure
        // redundant fastColor work per frame. Temporal blend still smooths between updates.
        int dynStep = (int) (time * 30.0F);
        boolean dynTick = dynStep != cache.dynStep;
        int primaryStart = step <= 1 ? 0 : firstSample(offset, step, visible.length);
        int samples = step <= 1 ? count : (count + step - 1) / step;
        // Sub-tick interpolation via persistent per-voxel offsets (offX/offY/offZ, in cells),
        // folded in at snapshot time by VoxelBlockEntity.load. Each frame the offsets decay
        // exponentially toward zero with time constant tau = 0.3 * syncPeriod * smoothing:
        // smoothing 100% settles within roughly one step interval, 200% lags twice as long -
        // and because offsets persist across snapshots, drawn positions are continuous at every
        // snapshot boundary at ANY smoothing value (the old frac*scale overshoot bounced).
        long nowNano = System.nanoTime();
        float dtMs = be.renderClockNano == 0L ? 0.0F : (nowNano - be.renderClockNano) / 1_000_000.0F;
        // Clamp the frame delta: a lag spike would otherwise consume the whole glide in one
        // frame, snapping the voxel forward and making the next snapshot pull it back (bounce).
        dtMs = Math.min(dtMs, 50.0F);
        be.renderClockNano = nowNano;
        boolean hasOff = be.offX.length == be.simSize();
        boolean hasFracY = be.fracY.length == be.simSize();
        float interpTau = 0.0F; // set below; decides whether offsets can actually glide

        if (hasOff && be.offActive && !ClientSimState.paused && dtMs > 0.0F) {
            float delay = Math.max(1, PowderConfig.PARTICLE_DELAY.get());
            float periodMs = be.syncPeriodMs > 0.0F ? be.syncPeriodMs : 50.0F * delay;
            // Linear glide: offsets move toward zero at the constant rate set at fold time
            // (applied delta / period), arriving exactly one period after the fold and then
            // stopping dead. Exponential decay never arrives and re-folds accumulated
            // against the clamp, elastic-settling on landings - the "bounce". interpTau
            // keeps its old meaning for the apply-guard below (period >= ~half a frame).
            interpTau = Math.max(8.0F, 50.0F * delay);
            float[] ox = be.offX, oy = be.offY, oz = be.offZ;
            float[] rx = be.rateX, ry = be.rateY, rz = be.rateZ;
            float maxAbs = 0.0F;
            // Move only drawn cells (visible + small): sparse fields have far fewer than 4096.
            // Offsets of undrawn cells are clamped at fold time and zeroed below when all drawn
            // offsets settle, so nothing stale glides in later.
            for (int idx : cache.visible) {
                float ax = glideStep(ox[idx], rx[idx], dtMs);
                float ay = glideStep(oy[idx], ry[idx], dtMs);
                float az = glideStep(oz[idx], rz[idx], dtMs);
                ox[idx] = ax; oy[idx] = ay; oz[idx] = az;
                float mm = Math.max(Math.abs(ax), Math.max(Math.abs(ay), Math.abs(az)));
                if (mm > maxAbs) maxAbs = mm;
            }
            for (int idx : cache.small) {
                float ax = glideStep(ox[idx], rx[idx], dtMs);
                float ay = glideStep(oy[idx], ry[idx], dtMs);
                float az = glideStep(oz[idx], rz[idx], dtMs);
                ox[idx] = ax; oy[idx] = ay; oz[idx] = az;
                float mm = Math.max(Math.abs(ax), Math.max(Math.abs(ay), Math.abs(az)));
                if (mm > maxAbs) maxAbs = mm;
            }
            if (maxAbs < 0.005F) {
                java.util.Arrays.fill(ox, 0.0F);
                java.util.Arrays.fill(oy, 0.0F);
                java.util.Arrays.fill(oz, 0.0F);
                java.util.Arrays.fill(rx, 0.0F);
                java.util.Arrays.fill(ry, 0.0F);
                java.util.Arrays.fill(rz, 0.0F);
                be.offActive = false;
            }
            be.motionVersion++; // offset data changed this frame: let the instance stream refresh
        }
        boolean anyBloom = false;
        int wallCount = 0;
        double hx = sx / (2.0D * be.simN()), hy = sy / (2.0D * be.simN()), hz = sz / (2.0D * be.simN());
        final int sn2 = be.simN(); // hoisted: one value for the whole field
        final float fsx = be.voxelScaleX(), fsy = be.voxelScaleY(), fsz = be.voxelScaleZ();
        frameScanNs += System.nanoTime() - scanStart;
        // Experimental GPU-instanced path (renderInstanced, default off): fully static ordinary
        // billboards only. Any GL failure permanently falls back to the legacy path.
        if (fsInstanced && step == 1) {
            long el0 = System.nanoTime();
            boolean elig = instancedEligible(be, cache);
            frameInstEligNs += System.nanoTime() - el0;
            if (elig) {
                long inst0 = System.nanoTime();
                if (InstancedBillboards.drawField(cache, be, m, brx, bry, brz, bux, buy, buz,
                        t.secondaryScale, t.secondaryDrop,
                        be.offActive && interpTau >= 8.0F,
                        (float) (sx / sn2), (float) (sy / sn2), (float) (sz / sn2), (float) (hy * 2.0D),
                        sn2, time, dynTick, wellTick, wellTime)) {
                    int dynCount = cache.dynSlots == null ? 0 : cache.dynSlots.length;
                    frameInstDynamicVoxels += dynCount;
                    frameInstStaticVoxels += Math.max(0, cache.visible.length - dynCount);
                    frameInstancedNs += System.nanoTime() - inst0;
                    frameInstancedFields++;
                    instStatus = 4;
                    pose.popPose();
                    return;
                }
            }
        }
        if (!fsInstanced) instStatus = 0;
        frameLegacyFields++;
        frameLegacyVoxels += cache.visible.length + cache.small.length;
        long emitStart = System.nanoTime();
        // Budget-thinned subset: preserve exterior voxels first (LodSelector) instead of
        // dropping a uniform stride that speckles solid masses. The surface mask is derived
        // lazily from the mesh's own cell snapshot (builtC) and cached for this mesh's
        // lifetime, so ordinary rebuilds never pay for it. Full budget -> identity path.
        int lodCount = samples;
        if (step > 1) {
            if (LOD_SLOTS.length < count) {
                LOD_SLOTS = new int[count];
                ZERO_MASK = new byte[count];
            }
            fieldsRequiringLod++;
            byte[] mask = cache.surf;
            if (mask != null) {
                masksReused++;
            } else if (masksCalculated < MASK_BUDGET_PER_FRAME) {
                long maskStart = System.nanoTime();
                mask = new byte[count];
                SurfaceMask.fillSlots(be.builtC, be.simN(), cache.visible, count, mask);
                cache.surf = mask;
                maskCalcNs += System.nanoTime() - maskStart;
                masksCalculated++;
            } else {
                // Budget for first-time masks exhausted this frame: fall back to uniform
                // hash thinning (no surface info) rather than stalling the frame.
                mask = ZERO_MASK;
            }
            long lodSeed = ((long) be.getBlockPos().getX() * 73856093L)
                    ^ ((long) be.getBlockPos().getY() * 19349663L)
                    ^ ((long) be.getBlockPos().getZ() * 83492791L);
            lodCount = LodSelector.select(mask, count, samples, lodSeed, LOD_SLOTS);
        }
        for (int sm = 0; sm < lodCount; sm++) {
            frameVisited++;
            profSample = (frameVisited & PROF_MASK) == 0; // 1 in 512 voxels is sampled
            if (profSample) { profSelected++; profTp = System.nanoTime(); }
            profCreature = false;
            int j = step <= 1 ? sm : LOD_SLOTS[sm];
            int i = visible[j];
            int packed = cache.rgba[j];
            int id = cache.ids[j];
            int rec = cache.rec[j]; // stable material decisions, packed at rebuild
            // A mirror must not reflect itself: while the mirrored image is being built, the
            // reflection gel is skipped so its own white surface cannot occlude the scene behind it.
            if (id == Voxels.REFLECTION_GEL && MirrorPass.isRendering()) continue;
            if (id == Voxels.REFLECTION_GEL) MirrorPass.addVoxel(be, i);
            boolean slotDyn = j < cache.dynSlot.length && cache.dynSlot[j];
            if (hadVbo && !slotDyn) continue; // baked in the retained VBO, drawn once below
            if (slotDyn) frameDynSlots++; else frameStaticSlots++;
            if (tee != null) tee.capturing = !slotDyn;
            profMark(PC_PREP);
            if (id == Voxels.GRAVITY) {
                if (wellTick) {
                    packed = (packed & 0xFF000000) | VoxelColors.fastColor(id, be.t[i], be.press[i], 0.0F,
                            i % sn2, (i / sn2) % sn2, i / (sn2 * sn2), wellTime, cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
                    cache.rgba[j] = packed;
                }
            } else if (cache.hasDynamic && cache.dynamic[j] != 0 && dynTick) {
                int x = i % sn2, y = (i / sn2) % sn2, z = i / (sn2 * sn2);
                float sp2 = be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i] + be.vz[i] * be.vz[i];
                float speed = sp2 > 0.0001F ? (float) Math.sqrt(sp2) : 0.0F;
                // Colour cache: fastColor is a pure function of quantized inputs for
                // non-time-animated voxels, so an unchanged key reuses the last shade
                // instead of recomputing (and re-blending toward) the same colour 30x/s.
                boolean animated = VoxelColors.timeAnimated(id, cache.rainbow[j], cache.tints[j])
                        || (speed > 0.01F && Voxels.isEnergy(id)); // velocity hue cycles with time
                boolean reuse = false;
                int ckey = 0;
                if (!animated) {
                    if (cache.colorKey == null) cache.colorKey = new int[cache.rgba.length];
                    ckey = colorKeyOf(be, i, speed, cache.tints[j]);
                    reuse = cache.colorKey[j] == ckey;
                }
                if (!reuse) {
                    int fresh = VoxelColors.fastColor(id, be.t[i], be.press[i], speed, x, y, z, time,
                            cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
                    // Temporal colour: ease toward the fresh shade so palette changes do not snap.
                    packed = (packed & 0xFF000000) | blendRgb(cache.rgba[j], fresh, 0.30F);
                    cache.rgba[j] = packed;
                    if (cache.colorKey != null) cache.colorKey[j] = colorKeyOf(be, i, speed, cache.tints[j]);
                }
            }
            int r = (packed >>> 16) & 255, g = (packed >>> 8) & 255, b = packed & 255, a = packed >>> 24;
            profMark(PC_COLOR);
            double cx = cache.centers[j * 3];
            double cy = cache.centers[j * 3 + 1];
            double cz = cache.centers[j * 3 + 2];
            // Exact-cell design (A/B-confirmed "beautiful" three times): displacements draw
            // at their exact snapshot cell - ANY applied glide reads as bounce. Folds never
            // carry a live offset now (see VoxelBlockEntity fold); this gate is dormant
            // machinery kept for possible selective re-enable. fracY sub-cell fall applies.
            if (hasOff && be.offActive && interpTau >= 8.0F) {
                cx += be.offX[i] * (sx / sn2);
                cy += be.offY[i] * (sy / sn2);
                cz += be.offZ[i] * (sz / sn2);
            }
            // Sub-cell fall fraction: drawn a fraction of a cell below the snapshot cell centre.
            if (hasFracY && be.fracY[i] != 0.0F) cy -= be.fracY[i] * (hy * 2.0D);
            profMark(PC_GEOM);
            // Per-voxel culling: behind the camera or beyond 128 blocks - skip before any emit.
            // Kept after the colour-cache update (cached colours never go stale) and moved ahead
            // of bloom/dissolve/sheen/creature work, which is where the per-voxel cost lives.
            {
                double relX = cx - camX, relY = cy - camY, relZ = cz - camZ;
                double fwd = relX * FORWARD.x + relY * FORWARD.y + relZ * FORWARD.z;
                if (fwd < -1.0D) { frameCulled++; if (profSample) profPathN[PP_CULL]++; continue; }
                double d2 = relX * relX + relY * relY + relZ * relZ;
                if (d2 > 16384.0D) { frameCulled++; if (profSample) profPathN[PP_CULL]++; continue; }
            }
            profMark(PC_CULL);
            // Ordinary-billboard fast path: a simple slot with no dynamic colour, no well/mirror,
            // and no frame effect that could apply to it. Everything it needs (centres, offsets,
            // cull) was already resolved above; it emits the exact same billboard as the slow path.
            if (!fsTrails && !fsFullBits && cache.dynamic[j] == 0
                    && (rec & (DR_WALL | DR_CREATURE | DR_GAS_OR_ENERGY)) == 0
                    && ((rec >> 3) & 7) == 0 // default billboard scale only
                    && id != Voxels.GRAVITY && id != Voxels.REFLECTION_GEL
                    && (!fsSheen || cache.liquid[j] != 2)
                    && (!fsShimmer || be.t[i] <= 250.0F)
                    && (!fsDither || (be.life[i] & 0xFF) == 0)
                    && (fsBloomLevel == 0 || !shouldBloom(id, be.t[i], be.tint[i]))) {
                frameFastVoxels++;
                // Cell coords: shifts for the common 16^3 field (exact), divisions otherwise.
                int fvx, fvy, fvz;
                if (sn2 == 16) {
                    fvx = i & 15; fvy = (i >> 4) & 15; fvz = i >> 8;
                } else {
                    fvx = i % sn2; fvy = (i / sn2) % sn2; fvz = i / (sn2 * sn2);
                }
                CREATURE_OFF[0] = (float) (cx - (0.5D + (((fvx + 0.5D) / (double) sn2) - 0.5D) * sx));
                CREATURE_OFF[1] = (float) (cy - (0.5D + (((fvy + 0.5D) / (double) sn2) - 0.5D) * sy));
                CREATURE_OFF[2] = (float) (cz - (0.5D + (((fvz + 0.5D) / (double) sn2) - 0.5D) * sz));
                if (fsFastEmit) {
                    birdQuadFast(vc, m, fvx, fvy, fvz, r, g, b, a);
                } else {
                    birdQuad(vc, m, fvx, fvy, fvz, sn2, brx, bry, brz, bux, buy, buz,
                            r, g, b, a, 0.0F, 0.0F, 1.0F, 1.0F, fsx, fsy, fsz);
                }
                frameEmitted++;
                if (slotDyn) frameDynQuads++; else frameStaticQuads++;
                continue;
            }
            frameSpecialVoxels++;
            boolean bloom = fsBloomLevel > 0 && shouldBloom(id, be.t[i], be.tint[i]);
            if (bloom) {
                anyBloom = true;
                // Lift the core toward white but keep some of its own hue, so a glowing voxel reads
                // as hot light instead of a flat pastel blob.
                int lift = bloomLift();
                r = Math.min(255, r + lift);
                g = Math.min(255, g + lift);
                b = Math.min(255, b + lift);
            }
            // Cell coords only for paths that need them (dither/sheen/creatures/trails, all
            // off-or-rare by default); the common path needs none - centres come from the cache.
            boolean creature = (rec & DR_CREATURE) != 0;
            profCreature = creature;
            if (profSample && creature) profPathN[PP_CREATURE]++;
            int vx = 0, vy = 0, vz = 0;
            if (creature || fsDither || fsSheen
                    || fsTrails || fsShimmer
                    || ((be.life[i] & 0xFF) > 0 && (rec & DR_GAS_OR_ENERGY) != 0)) {
                vx = i % sn2; vy = (i / sn2) % sn2; vz = i / (sn2 * sn2);
            }
            // Noise dissolve: finite-life voxels speckle away as life runs out, so expiring
            // matter thins into grain instead of uniform ghosting then popping. Always on for
            // reaction gases/energy (their whole lifecycle is fade-out); the settings toggle
            // extends it to everything else. Hash noise, not Bayer: ordered patterns read as
            // regular lines at distance, hash just looks like dispersing grain.
            {
                int life = be.life[i] & 0xFF;
                if (life > 0 && ((rec & DR_GAS_OR_ENERGY) != 0 || fsDither)) {
                    int maxL = VoxelColors.maxLifeOf(id);
                    // Smooth dissipation: full density for the first quarter of life, then a
                    // smoothstepped speckle-thin to nothing over the remaining 75% (was linear
                    // life/32, which for short-lived gases like steam speckled nearly their
                    // whole existence and popped at the end of the window).
                    float f = 1.0F;
                    if (maxL > 0) {
                        f = Math.max(0.0F, Math.min(1.0F, life / (0.75F * maxL)));
                        f = f * f * (3.0F - 2.0F * f);
                    } else {
                        f = Math.min(1.0F, life / 32.0F);
                    }
                    if (f < 1.0F) {
                        int dh = (vx * 73856093) ^ (vy * 19349663) ^ (vz * 83492791);
                        if ((((dh >>> 8) & 255) / 255.0F) >= f) { if (profSample) profPathN[PP_OTHER]++; continue; }
                    }
                }
            }
            // Slow sheen across exposed liquid surfaces (the "calm water" look stays the default).
            if (fsSheen && cache.liquid[j] == 2) {
                float sh = 0.90F + 0.10F * (float) Math.sin(time * 1.6F + vx * 0.35F + vz * 0.27F);
                r = Math.min(255, (int) (r * sh) + 6);
                g = Math.min(255, (int) (g * sh) + 6);
                b = Math.min(255, (int) (b * sh) + 6);
            }
            profMark(PC_COND);
            // hx/hy/hz precomputed before the loop
            int faces = cache.faces[j] & 0xFF;
            if ((rec & DR_WALL) != 0) {
                if (profSample) profPathN[PP_WALL]++;
                if (faces == 0) faces = 0x3F; // fallback
                if (!slotDyn && sn2 <= 16 && wallCount < WALL_CELL.length) {
                    // Deferred to greedy meshing after the loop (merged coplanar faces).
                    WALL_CELL[wallCount] = i;
                    WALL_RGBA[wallCount] = (a << 24) | (r << 16) | (g << 8) | b;
                    WALL_FACES[wallCount] = (byte) faces;
                    wallCount++;
                } else {
                    cubeFaces(vc, m, faces, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ,
                            r, g, b, a, camX, camY, camZ);
                }
                continue;
            }
            float scale = SCALE_CLASS[(rec >> 3) & 7];
            // Creature models recompute their centre from cell coords inside birdQuad; hand them the
            // same interpolation offset loose voxels get above so bodies glide instead of snapping.
            CREATURE_OFF[0] = (float) (cx - (0.5D + (((vx + 0.5D) / (double) sn2) - 0.5D) * sx));
            CREATURE_OFF[1] = (float) (cy - (0.5D + (((vy + 0.5D) / (double) sn2) - 0.5D) * sy));
            CREATURE_OFF[2] = (float) (cz - (0.5D + (((vz + 0.5D) / (double) sn2) - 0.5D) * sz));
            if (id == Voxels.BIRD) {
                // Birds are composed from body/head/beak/tail/wing quads instead of one square.
                bird(vc, m, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                        r, g, b, Math.max(a, 170), 0.90F, time,
                        be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                continue;
            }
            if (id == Voxels.FISH) {
                fishModel(vc, m, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                        r, g, b, Math.max(a, 170), time,
                        be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                continue;
            }
            if (Voxels.isWormSegment(id)) {
                wormModel(vc, m, id, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                        r, g, b, Math.max(a, 170), time,
                        be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                continue;
            }
            if (Voxels.isAntSegment(id)) {
                antModel(vc, m, id, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                        r, g, b, Math.max(a, 170), time,
                        be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                continue;
            }
            // Motion streak: vx/vy/vz carry the whole displacement of the step, so a voxel that
            // jumped several cells can be drawn as one tapering quad spanning the path it took.
            // Opt-in only: the Simulation settings "Motion trails" toggle decides, because the
            // streaks read as vertical smears on ordinary falling matter.
            if (fsTrails) {
                float tvx = be.vx[i], tvy = be.vy[i], tvz = be.vz[i];
                float tsp2 = tvx * tvx + tvy * tvy + tvz * tvz;
                if (tsp2 > 0.25F) {
                    trail(vc, m, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                            r, g, b, 150, scale,
                            tvx, tvy, tvz, Math.min(16.0F, (float) Math.sqrt(tsp2)),
                            be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                }
            }
            if (fsFullBits) {
                // Full bits: the voxel fills its whole cell like a Chisel & Bits bit. Only exposed
                // camera-facing faces are emitted, so interior voxels cost nothing.
                // Binary greedy meshing: static, non-animated cubes defer to the same per-slice
                // rectangle merger the walls use (identical winding/colour), so runs of equal
                // faces collapse into a few quads instead of one quad each. Moving voxels keep
                // per-voxel emission - their offsets are per-cell, and a merged rect would snap.
                if (faces != 0) {
                    if (!slotDyn && sn2 <= 16 && wallCount < WALL_CELL.length
                            && (!hasOff || !be.offActive)) {
                        WALL_CELL[wallCount] = i;
                        WALL_RGBA[wallCount] = (a << 24) | (r << 16) | (g << 8) | b;
                        WALL_FACES[wallCount] = (byte) faces;
                        wallCount++;
                    } else {
                        cubeFaces(vc, m, faces, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ,
                                r, g, b, a, camX, camY, camZ);
                    }
                }
                continue;
            }
            float shimR = 0.0F, shimU = 0.0F;
            if (fsShimmer && be.t[i] > 250.0F) {
                // Hot pixels wobble a little: purely cosmetic, no particle cost.
                float ph = time * 7.0F + (vx * 13 + vy * 7 + vz * 17) * 0.3F;
                shimR = (float) Math.sin(ph) * 0.10F * scale;
                shimU = (float) Math.cos(ph * 1.3F) * 0.08F * scale;
            }
            profMark(PC_COND);
            birdQuad(vc, m, vx, vy, vz, sn2, brx, bry, brz, bux, buy, buz,
                    r, g, b, a,
                    shimR, shimU, scale, scale, fsx, fsy, fsz);
            frameEmitted++;
            if (slotDyn) frameDynQuads++; else frameStaticQuads++;
        }
        frameEmitNs += System.nanoTime() - emitStart;

        long wallStart = System.nanoTime();
        if (tee != null) tee.capturing = true; // greedy walls are static by construction
        if (wallCount > 0) {
            greedyWalls(vc, m, wallCount, be.simN(), sx, sy, sz, hx, hy, hz,
                    minX, maxX, minY, maxY, minZ, maxZ, camX, camY, camZ);
        }
        frameWallNs += System.nanoTime() - wallStart;
        if (tee != null) {
            finishCapture(cache, tee);
        }

        // Secondary leak pixels are flat billboards; in full-bit mode they would break the box
        // look and cost extra quads, so the primary set is the only one drawn.
        int smallCount = fsFullBits ? 0 : cache.small.length;
        int smallStart = step <= 1 ? 0 : firstSample(offset, step, smallCount);
        for (int j = smallStart; j < smallCount; j += step) {
            frameQuadsSmall++;
            int i = cache.small[j];
            int packed = cache.smallRgba[j];
            int id = cache.smallIds[j];
            if (id == Voxels.GRAVITY) {
                if (wellTick) {
                    int sn = be.simN();
                    packed = dimRgb(VoxelColors.fastColor(id, be.t[i], be.press[i], 0.0F,
                            i % sn, (i / sn) % sn, i / (sn * sn), wellTime, cache.smallRainbow[j], cache.smallTints[j], be.life[i] & 0xFF));
                    cache.smallRgba[j] = packed;
                }
            } else if (cache.hasDynamic && cache.smallDynamic[j] != 0) {
                int sn = be.simN(); int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
                float sp2 = be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i] + be.vz[i] * be.vz[i];
                float speed = sp2 > 0.0001F ? (float) Math.sqrt(sp2) : 0.0F;
                packed = dimRgb(VoxelColors.fastColor(id, be.t[i], be.press[i], speed, x, y, z,
                        time, cache.smallRainbow[j], cache.smallTints[j], be.life[i] & 0xFF));
            }
            int sn = be.simN();
            float secScale = t.secondaryScale;
            if (id == Voxels.DUSTY || id == Voxels.GLOW_MOTE) secScale *= 0.45F;
            else if (id == Voxels.FISH) secScale *= 1.6F;
            int sr = (packed >>> 16) & 255, sgc = (packed >>> 8) & 255, sb = packed & 255;
            if (fsBloomLevel > 0 && shouldBloom(id, be.t[i], be.tint[i])) {
                int lift = bloomLift();
                sr = Math.min(255, sr + lift); sgc = Math.min(255, sgc + lift); sb = Math.min(255, sb + lift);
            }
            pixel(vc, m, i % sn, (i / sn) % sn, i / (sn * sn), sn, brx, bry, brz, bux, buy, buz,
                    sr, sgc, sb, 255,
                    secScale, -t.secondaryDrop,
                    be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
        }
        cache.wellStep = wellStep;
        if (dynTick) cache.dynStep = dynStep;
        if (be instanceof GravityAntiWellBlockEntity) {
            renderWellSpecks(vc, m, be, time, RIGHT, UP);
        }
        // Real bloom: ONE soft camera-facing halo per glowing voxel, a little larger than the voxel so
        // light bleeds past its edge. Emitted into the SAME batch as the solid pixels (a second render
        // type forces a buffer flush per voxel block and starves the GPU). Capped so a huge glowing
        // sea cannot triple the per-frame vertex/sort cost.
        if (anyBloom) {
            int budget = 4096;
            for (int j = primaryStart; j < visible.length && budget > 0; j += step) {
                int i = visible[j];
                int id = cache.ids[j];
                if (!shouldBloom(id, be.t[i], be.tint[i])) continue;
                // Full-bit cubes already read as solid glowing blocks; the halo quad per voxel is
                // the expensive part, so in box mode only the special flare elements get one.
                if (fsFullBits && !isFlareVoxel(id)) continue;
                // Cluster suppression: a halo buried inside a glowing mass is fully overlapped by
                // its neighbours' halos - dropping it is invisible while cutting thousands of quads.
                if (buriedGlow(be.c, be.t, sn2, i % sn2, (i / sn2) % sn2, i / (sn2 * sn2))) continue;
                budget--;
                int packed = cache.rgba[j];
                int gr = (packed >>> 16) & 255, gg = (packed >>> 8) & 255, gb = packed & 255;
                float scale = 1.0F;
                // (liquid scale effects dropped - see main draw loop)
                if (id == Voxels.DUSTY || id == Voxels.GLOW_MOTE) {
                    scale *= (id == Voxels.DUSTY ? 0.35F : 0.45F);
                } else if (id == Voxels.FISH) {
                    scale *= 1.85F;
                }
                // Distance falloff: halo quads are fill-rate, the top FPS cost in stacked
                // blending. Far bloom shrinks toward a point of light instead of a disc.
                scale *= haloDistFade(
                        0.5F + ((i % sn2) + 0.5F - FRAME_C0) * FRAME_WX,
                        0.5F + (((i / sn2) % sn2) + 0.5F - FRAME_C0) * FRAME_WY,
                        0.5F + ((i / (sn2 * sn2)) + 0.5F - FRAME_C0) * FRAME_WZ,
                        camX, camY, camZ);
                halo(vc, m, i % sn2, (i / sn2) % sn2, i / (sn2 * sn2), sn2,
                        brx, bry, brz, bux, buy, buz,
                        Math.min(255, gr + 40), Math.min(255, gg + 40), Math.min(255, gb + 40),
                        scale, 0.0F, be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                if (ClientSimState.flareEnabled && isFlareVoxel(id)) {
                    flare(vc, m, i % sn2, (i / sn2) % sn2, i / (sn2 * sn2), sn2,
                            brx, bry, brz, bux, buy, buz,
                            Math.min(255, gr + 60), Math.min(255, gg + 60), Math.min(255, gb + 60),
                            scale, 0.0F, be.voxelScaleX(), be.voxelScaleY(), be.voxelScaleZ());
                }
            }
        }
        pose.popPose();
    }

    /** The game's current FOV (private field, read reflectively once) for projection parity. */
    private static final java.lang.reflect.Field FOV_FIELD = initFovField();
    private static java.lang.reflect.Field initFovField() {
        try {
            var f = net.minecraft.client.renderer.GameRenderer.class.getDeclaredField("fov");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Matrix4f currentProjection() {
        var gr = Minecraft.getInstance().gameRenderer;
        double fov = 70.0D;
        if (FOV_FIELD != null) {
            try { fov = FOV_FIELD.getDouble(gr); } catch (Throwable ignored) {}
        }
        return gr.getProjectionMatrix(fov);
    }

    /** Probes for a pending GL error; on any error, logs once and disables retained VBOs for
     *  the whole session (round 1's error storm escalated to a native driver crash). */
    private static void probeGpuError(String where, Cached cache) {
        int err = org.lwjgl.opengl.GL11.glGetError();
        if (err != 0 && !gpuBroken) {
            gpuBroken = true;
            System.err.println("[powdercraft-gpu] GL error 0x" + Integer.toHexString(err)
                    + " at " + where + " - retained VBO disabled for this session");
        }
        if (err != 0 && cache != null) {
            cache.vboFailed = true;
            if (cache.vbo != null) {
                try { cache.vbo.close(); } catch (Throwable ignored) {}
                cache.vbo = null;
            }
        }
    }

    /** Ends a capture tee into a retained VertexBuffer (or marks the cache failed). */
    private static void finishCapture(Cached cache, TeeVertexConsumer tee) {
        tee.capturing = false;
        try {
            var md = tee.cap.end();
            if (md != null && md.vertexBuffer().remaining() > 0) {
                var vbo = new com.mojang.blaze3d.vertex.VertexBuffer(
                        com.mojang.blaze3d.vertex.VertexBuffer.Usage.STATIC);
                vbo.upload(md);
                cache.vbo = vbo;
                probeGpuError("upload", cache);
            } else {
                cache.vboFailed = true;
            }
        } catch (Throwable err) {
            cache.vboFailed = true;
        }
    }

    /** Retained-VBO availability. DISABLED permanently: two native AMD driver crashes
     *  (atio6axx.dll+0x2406c7d, 2026-12-15 sessions) from drawWithShader under Embeddium,
     *  despite probing/warmup guards. Per-frame emit is the supported path on this stack. */
    private static boolean retainedAvailable() {
        return false;
    }

    /** Draws a cache's retained static buffer with the same render state as debugQuads. */
    private static void drawRetained(Cached cache, Matrix4f m) {
        RenderType rt = RenderType.debugQuads();
        rt.setupRenderState();
        probeGpuError("setupRenderState", cache);
        try {
            cache.vbo.bind();
            probeGpuError("bind", cache);
            if (cache.vbo != null) {
                cache.vbo.drawWithShader(m, currentProjection(),
                        Minecraft.getInstance().gameRenderer.getPositionColorShader());
                probeGpuError("drawWithShader", cache);
                com.mojang.blaze3d.vertex.VertexBuffer.unbind();
                probeGpuError("unbind", cache);
            }
        } catch (Throwable t) {
            cache.vboFailed = true;
            try { cache.vbo.close(); } catch (Throwable ignored) {}
            cache.vbo = null;
        } finally {
            rt.clearRenderState();
        }
    }

    /** Forwards vertices to the real consumer and (while capturing) into a retained BufferBuilder. */
    private static final class TeeVertexConsumer implements VertexConsumer {
        private final VertexConsumer real;
        com.mojang.blaze3d.vertex.BufferBuilder cap;
        boolean capturing;

        TeeVertexConsumer(VertexConsumer real) { this.real = real; }

        @Override public VertexConsumer vertex(double x, double y, double z) {
            real.vertex(x, y, z);
            if (capturing) cap.vertex(x, y, z);
            return this;
        }

        @Override public VertexConsumer color(int r, int g, int b, int a) {
            real.color(r, g, b, a);
            if (capturing) cap.color(r, g, b, a);
            return this;
        }

        @Override public VertexConsumer uv(float u, float v) {
            real.uv(u, v);
            if (capturing) cap.uv(u, v);
            return this;
        }

        @Override public VertexConsumer overlayCoords(int u, int v) {
            real.overlayCoords(u, v);
            if (capturing) cap.overlayCoords(u, v);
            return this;
        }

        @Override public VertexConsumer uv2(int u, int v) {
            real.uv2(u, v);
            if (capturing) cap.uv2(u, v);
            return this;
        }

        @Override public VertexConsumer normal(float x, float y, float z) {
            real.normal(x, y, z);
            if (capturing) cap.normal(x, y, z);
            return this;
        }

        @Override public void endVertex() {
            real.endVertex();
            if (capturing) cap.endVertex();
        }

        @Override public void defaultColor(int r, int g, int b, int a) {
            real.defaultColor(r, g, b, a);
            if (capturing) cap.defaultColor(r, g, b, a);
        }

        @Override public void unsetDefaultColor() {
            real.unsetDefaultColor();
            if (capturing) cap.unsetDefaultColor();
        }
    }

    private static void renderWellSpecks(VertexConsumer vc, Matrix4f m, VoxelBlockEntity be, float time,
                                         Vector3f right, Vector3f up) {
        // Colorful moving specks in the middle gravity well block.
        float cx = 0.5F;
        float cy = 0.5F;
        float cz = 0.5F;
        for (int i = 0; i < 10; i++) {
            float t = time * (0.7F + (i % 3) * 0.15F) + i * 0.63F;
            float rads = i * 2.3999632F; // golden angle
            float radius = 0.10F + (i % 4) * 0.018F;
            float px = cx + (float) Math.cos(t + rads) * radius;
            float py = cy + (float) Math.sin(t * 1.3F + i * 0.7F) * 0.10F;
            float pz = cz + (float) Math.sin(t + rads) * radius;
            int hue = (int) ((time * 40.0F + i * 36.0F) % 360.0F);
            int rgb = java.awt.Color.HSBtoRGB(hue / 360.0F, 0.85F, 1.0F) & 0xFFFFFF;
            int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
            float h = 0.012F;
            float rx = right.x * h, ry = right.y * h, rz = right.z * h;
            float ux = up.x * h, uy = up.y * h, uz = up.z * h;
            emit(vc, m, px - rx - ux, py - ry - uy, pz - rz - uz).color(r, g, b, 220).endVertex();
            emit(vc, m, px + rx - ux, py + ry - uy, pz + rz - uz).color(r, g, b, 220).endVertex();
            emit(vc, m, px + rx + ux, py + ry + uy, pz + rz + uz).color(r, g, b, 220).endVertex();
            emit(vc, m, px - rx + ux, py - ry + uy, pz - rz + uz).color(r, g, b, 220).endVertex();
        }
    }

    private static boolean isBloomVoxel(int id, float temp) {
        if (id <= 0) return false;
        if (id == Voxels.DUST || id == Voxels.DUSTY) return false;
        // Pyrotechnic dust only glows once it is actually burning; unlit powder is dull.
        if (id == Voxels.FIREWORKS_POWDER) return temp >= 200.0F;
        if (Voxels.lightEmission(id) > 0) return true;
        if (Voxels.isEnergy(id)) return true;
        if (Voxels.radioactive(id)) return true;
        // Correct glow set: molten matter and fire elements are self-luminous even before the
        // generic temperature threshold, and heaters are literally hot plates.
        if (Voxels.molten(id) || Voxels.isFireElement(id) || id == Voxels.HEATER) return true;
        if (Voxels.portalVoxel(id)) return true; // dark back side is filtered by the tint gate
        // Pretty-but-dim materials that deserve a glow.
        if (id == Voxels.BISMUTH || id == Voxels.EXOTIC || id == Voxels.WARP || id == Voxels.GLOW) return true;
        // Very hot materials glow (natural heat glow); 350C catches warm metals and liquids too.
        if (temp >= 350.0F) return true;
        return false;
    }

    /** The brightest few elements get a star flare on top of their halo. */
    private static boolean isFlareVoxel(int id) {
        return Voxels.isEnergy(id) || id == Voxels.PLASMA || id == Voxels.SPRK
                || Voxels.portalVoxel(id) || id == Voxels.GLOW_MOTE
                || id == Voxels.FIREWORKS_POWDER || id == Voxels.GRAVITON
                || Voxels.lightEmission(id) > 0;
    }

    /**
     * Bloom gate that also looks at the per-voxel tint. Portals need this: their no-exit back side is
     * tinted near-black, and a flat +140 bloom would wash it back out to grey, making the dark side
     * invisible. Only the bright front/rim of a portal glows.
     */
    private static boolean shouldBloom(int id, float temp, int tint) {
        if (!isBloomVoxel(id, temp)) return false;
        if (Voxels.portalVoxel(id)) {
            int tr = (tint >>> 16) & 255, tg = (tint >>> 8) & 255, tb = tint & 255;
            int lum = (tr * 30 + tg * 59 + tb * 11) / 100;
            return lum >= 60;
        }
        return true;
    }

    /**
     * Stable container renderer: each voxel is an axis-aligned little cube, clipped to the 3x3x3 field,
     * with only exposed camera-facing faces emitted. This is deliberately separate from the flowing dust
     * billboard path so a sealed chamber cannot skew, leak, thin out, or sample its contents away.
     */
    private static void renderStable(VoxelBlockEntity be, PoseStack pose, MultiBufferSource buffers,
                                     Cached cache, float partialTick) {
        pose.pushPose();
        pose.translate(be.renderOffsetX(), be.renderOffsetY(), be.renderOffsetZ());
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());
        Matrix4f m = pose.last().pose();
        prepareEmit(m);
        // Retained VBO for stable cubes: capture emits ALL faces (camera-side tests would go
        // stale within a snapshot); dynamic slots still emit per frame below.
        boolean hadVbo = cache.vbo != null;
        TeeVertexConsumer tee = null;
        if (retainedAvailable() && !hadVbo && !cache.vboFailed) {
            try {
                tee = new TeeVertexConsumer(vc);
                tee.cap = new com.mojang.blaze3d.vertex.BufferBuilder(4096);
                tee.cap.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS,
                        com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
                vc = tee;
            } catch (Throwable err) {
                tee = null;
                cache.vboFailed = true;
            }
        }
        boolean allFaces = tee != null;
        if (hadVbo) {
            long vboT0 = System.nanoTime();
            drawRetained(cache, m);
            profCatNs[PC_VBO_DRAW] += System.nanoTime() - vboT0;
            profCatN[PC_VBO_DRAW]++;
        }

        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 cam = camera.getPosition();
        double camX = cam.x - be.getBlockPos().getX() - be.renderOffsetX();
        double camY = cam.y - be.getBlockPos().getY() - be.renderOffsetY();
        double camZ = cam.z - be.getBlockPos().getZ() - be.renderOffsetZ();
        Vector3f right = new Vector3f(camera.getLeftVector()).negate();
        Vector3f up = new Vector3f(camera.getUpVector());
        FORWARD.set(camera.getLookVector());

        double sx = be.voxelScaleX(), sy = be.voxelScaleY(), sz = be.voxelScaleZ();
        FRAME_WX = (float) (sx / be.simN()); FRAME_WY = (float) (sy / be.simN()); FRAME_WZ = (float) (sz / be.simN());
        FRAME_C0 = be.simN() * 0.5F;
        double minX = 0.5D - sx * 0.5D, maxX = 0.5D + sx * 0.5D;
        double minY = 0.5D - sy * 0.5D, maxY = 0.5D + sy * 0.5D;
        double minZ = 0.5D - sz * 0.5D, maxZ = 0.5D + sz * 0.5D;
        float time = (be.getLevel() == null ? 0.0F : (be.getLevel().getGameTime() + partialTick) / 20.0F);
        float baseHalf = 0.5F * Math.max(1.0F, (float) Math.max(sx, Math.max(sy, sz))) / be.simN() * ClientSimState.voxelSize;
        float brx = right.x * baseHalf, bry = right.y * baseHalf, brz = right.z * baseHalf;
        float bux = up.x * baseHalf, buy = up.y * baseHalf, buz = up.z * baseHalf;

        int[] visible = cache.visible;
        for (int j = 0; j < visible.length; j++) {
            int i = visible[j];
            int id = cache.ids[j];
            boolean slotDyn = j < cache.dynSlot.length && cache.dynSlot[j];
            if (hadVbo && !slotDyn) continue;
            if (tee != null) tee.capturing = !slotDyn;
            int packed = cache.rgba[j];
            if (cache.hasDynamic && cache.dynamic[j] != 0) {
                float speed = (float) Math.sqrt(be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i]
                        + be.vz[i] * be.vz[i]);
                packed = (packed & 0xFF000000) | VoxelColors.fastColor(id, be.t[i], be.press[i], speed,
                        i % be.simN(), (i / be.simN()) % be.simN(), i / (be.simN() * be.simN()), time, cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
            }
            int r = (packed >>> 16) & 255, g = (packed >>> 8) & 255, b = packed & 255, a = packed >>> 24;
            if (fsBloomLevel > 0 && shouldBloom(id, be.t[i], be.tint[i])) {
                int lift = bloomLift();
                r = Math.min(255, r + lift); g = Math.min(255, g + lift); b = Math.min(255, b + lift);
            }
            // Every contained voxel is the same exact cube; liquid edge fade would punch holes in
            // the grid and read as distortion inside a display case.
            double cx = 0.5D + (((i % be.simN()) + 0.5D) / (double) be.simN() - 0.5D) * sx;
            double cy = 0.5D + ((((i / be.simN()) % be.simN()) + 0.5D) / (double) be.simN() - 0.5D) * sy;
            double cz = 0.5D + (((i / (be.simN() * be.simN())) + 0.5D) / (double) be.simN() - 0.5D) * sz;
            int sn = be.simN();
            double hx = sx / (2.0D * sn), hy = sy / (2.0D * sn), hz = sz / (2.0D * sn);
            int faces = cache.faces[j] & 0xFF;
            if (faces == 0) continue;

            if ((faces & FACE_PX) != 0 && (allFaces || camX >= cx + hx)) {
                cubeFace(vc, m, 0, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }
            if ((faces & FACE_NX) != 0 && (allFaces || camX <= cx - hx)) {
                cubeFace(vc, m, 1, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }
            if ((faces & FACE_PY) != 0 && (allFaces || camY >= cy + hy)) {
                cubeFace(vc, m, 2, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }
            if ((faces & FACE_NY) != 0 && (allFaces || camY <= cy - hy)) {
                cubeFace(vc, m, 3, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }
            if ((faces & FACE_PZ) != 0 && (allFaces || camZ >= cz + hz)) {
                cubeFace(vc, m, 4, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }
            if ((faces & FACE_NZ) != 0 && (allFaces || camZ <= cz - hz)) {
                cubeFace(vc, m, 5, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
            }

        }

        if (tee != null) {
            finishCapture(cache, tee);
        }

        // Same halo pass as loose dust, in the same batch so it cannot break batching.
        if (fsBloomLevel > 0) {
            int sn = be.simN();
            int budget = 4096;
            for (int j = 0; j < visible.length && budget > 0; j++) {
                int i = visible[j];
                int id = cache.ids[j];
                if (!shouldBloom(id, be.t[i], be.tint[i])) continue;
                if (fsFullBits && !isFlareVoxel(id)) continue;
                if (buriedGlow(be.c, be.t, sn, i % sn, (i / sn) % sn, i / (sn * sn))) continue;
                budget--;
                int packed = cache.rgba[j];
                int gr = (packed >>> 16) & 255, gg = (packed >>> 8) & 255, gb = packed & 255;
                float hScale = haloDistFade(
                        0.5F + ((i % sn) + 0.5F - FRAME_C0) * FRAME_WX,
                        0.5F + (((i / sn) % sn) + 0.5F - FRAME_C0) * FRAME_WY,
                        0.5F + ((i / (sn * sn)) + 0.5F - FRAME_C0) * FRAME_WZ,
                        camX, camY, camZ);
                halo(vc, m, i % sn, (i / sn) % sn, i / (sn * sn), sn,
                        brx, bry, brz, bux, buy, buz,
                        Math.min(255, gr + 40), Math.min(255, gg + 40), Math.min(255, gb + 40),
                        hScale, 0.0F, (float) sx, (float) sy, (float) sz);
                if (ClientSimState.flareEnabled && isFlareVoxel(id)) {
                    flare(vc, m, i % sn, (i / sn) % sn, i / (sn * sn), sn,
                            brx, bry, brz, bux, buy, buz,
                            Math.min(255, gr + 60), Math.min(255, gg + 60), Math.min(255, gb + 60),
                            1.0F, 0.0F, (float) sx, (float) sy, (float) sz);
                }
            }
        }
        pose.popPose();
    }

    /** One axis-aligned cube face, with all four corners clamped inside the chamber field. */
    private static void cubeFace(VertexConsumer vc, Matrix4f m, int dir,
                                 double cx, double cy, double cz, double hx, double hy, double hz,
                                 double minX, double maxX, double minY, double maxY,
                                 double minZ, double maxZ, int r, int g, int b, int a) {
        double x0 = clamp(cx - hx, minX, maxX), x1 = clamp(cx + hx, minX, maxX);
        double y0 = clamp(cy - hy, minY, maxY), y1 = clamp(cy + hy, minY, maxY);
        double z0 = clamp(cz - hz, minZ, maxZ), z1 = clamp(cz + hz, minZ, maxZ);
        switch (dir) {
            case 0 -> { // +X
                double x = x1;
                quad(vc, m, x, y0, z0, x, y1, z0, x, y1, z1, x, y0, z1, r, g, b, a);
            }
            case 1 -> { // -X
                double x = x0;
                quad(vc, m, x, y0, z1, x, y1, z1, x, y1, z0, x, y0, z0, r, g, b, a);
            }
            case 2 -> { // +Y
                double y = y1;
                quad(vc, m, x0, y, z0, x0, y, z1, x1, y, z1, x1, y, z0, r, g, b, a);
            }
            case 3 -> { // -Y
                double y = y0;
                quad(vc, m, x0, y, z1, x0, y, z0, x1, y, z0, x1, y, z1, r, g, b, a);
            }
            case 4 -> { // +Z
                double z = z1;
                quad(vc, m, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, r, g, b, a);
            }
            default -> { // -Z
                double z = z0;
                quad(vc, m, x1, y0, z, x0, y0, z, x0, y1, z, x1, y1, z, r, g, b, a);
            }
        }
    }

    private static void quad(VertexConsumer vc, Matrix4f m,
                             double x0, double y0, double z0, double x1, double y1, double z1,
                             double x2, double y2, double z2, double x3, double y3, double z3,
                             int r, int g, int b, int a) {
        // One geometric normal for all four vertices: vanilla ignores it, but shader packs
        // light per TRIANGLE, and without a shared normal each face showed two differently
        // shaded triangles split along the diagonal.
        float nx = (float) ((y1 - y0) * (z3 - z0) - (z1 - z0) * (y3 - y0));
        float ny = (float) ((z1 - z0) * (x3 - x0) - (x1 - x0) * (z3 - z0));
        float nz = (float) ((x1 - x0) * (y3 - y0) - (y1 - y0) * (x3 - x0));
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0E-6F) { nx /= len; ny /= len; nz /= len; } else { nx = 0; ny = 1; nz = 0; }
        emit(vc, m, (float) x0, (float) y0, (float) z0).color(r, g, b, a).endVertex();
        emit(vc, m, (float) x1, (float) y1, (float) z1).color(r, g, b, a).endVertex();
        emit(vc, m, (float) x2, (float) y2, (float) z2).color(r, g, b, a).endVertex();
        emit(vc, m, (float) x3, (float) y3, (float) z3).color(r, g, b, a).endVertex();
    }

    /**
     * Faint wireframe on every 16ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â³ simulation boundary. Spans the whole field (multi-block Tiny
     * Worlds included) and is inset slightly so the lines do not z-fight with block faces.
     */
    private static void drawFieldGrid(MultiBufferSource buffers, PoseStack pose, VoxelBlockEntity be) {
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        Matrix4f m = pose.last().pose();
        prepareEmit(m);
        int col = 0x5A80D0FF;
        double inset = 0.004D;
        double x0 = 0.5D - be.voxelScaleX() * 0.5D + inset, x1 = 0.5D + be.voxelScaleX() * 0.5D - inset;
        double y0 = 0.5D - be.voxelScaleY() * 0.5D + inset, y1 = 0.5D + be.voxelScaleY() * 0.5D - inset;
        double z0 = 0.5D - be.voxelScaleZ() * 0.5D + inset, z1 = 0.5D + be.voxelScaleZ() * 0.5D - inset;
        for (double x = x0; x <= x1 + 1.0E-4D; x += 1.0D) {
            for (double y = y0; y <= y1 + 1.0E-4D; y += 1.0D) edge(vc, m, x, y, z0, x, y, z1, col);
            for (double z = z0; z <= z1 + 1.0E-4D; z += 1.0D) edge(vc, m, x, y0, z, x, y1, z, col);
        }
        for (double y = y0; y <= y1 + 1.0E-4D; y += 1.0D) {
            for (double z = z0; z <= z1 + 1.0E-4D; z += 1.0D) edge(vc, m, x0, y, z, x1, y, z, col);
        }
    }

    private static void edge(VertexConsumer vc, Matrix4f m,
                             double x0, double y0, double z0, double x1, double y1, double z1, int argb) {
        float nx = (float) (x1 - x0), ny = (float) (y1 - y0), nz = (float) (z1 - z0);
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255, a = (argb >>> 24) & 255;
        emit(vc, m, (float) x0, (float) y0, (float) z0).color(r, g, b, a).endVertex();
        emit(vc, m, (float) x1, (float) y1, (float) z1).color(r, g, b, a).endVertex();
    }

    /**
     * Greedy meshing for collected wall voxels (loose path): per axis direction and slice, merge
     * coplanar same-colour faces into rectangles (0fps algorithm). Colours/winding match cubeFace
     * per-voxel output exactly; the camera side test uses the shared face plane. Centre positions
     * come from cell coordinates (no per-voxel offsets - walls are static).
     */
    private static void greedyWalls(VertexConsumer vc, Matrix4f m, int wallCount, int sn,
                                    double sx, double sy, double sz, double hx, double hy, double hz,
                                    double minX, double maxX, double minY, double maxY,
                                    double minZ, double maxZ, double camX, double camY, double camZ) {
        int maskSize = sn * sn;
        for (int dir = 0; dir < 6; dir++) {
            int bit = 1 << dir;
            for (int slice = 0; slice < sn; slice++) {
                java.util.Arrays.fill(GREEDY_MASK, 0);
                java.util.Arrays.fill(GREEDY_VISITED, false);
                for (int w = 0; w < wallCount; w++) {
                    if ((WALL_FACES[w] & bit) == 0) continue;
                    int cell = WALL_CELL[w];
                    int x = cell % sn, y = (cell / sn) % sn, z = cell / (sn * sn);
                    int axis = dir < 2 ? x : dir < 4 ? y : z;
                    if (axis != slice) continue;
                    int u = dir < 2 ? z : x;
                    int v = dir < 2 ? y : dir < 4 ? z : y;
                    GREEDY_MASK[u + sn * v] = WALL_RGBA[w];
                }
                for (int vv = 0; vv < sn; vv++) {
                    int uu = 0;
                    while (uu < sn) {
                        int idx = uu + sn * vv;
                        int col = GREEDY_MASK[idx];
                        if (col == 0 || GREEDY_VISITED[idx]) { uu++; continue; }
                        int wdt = 1;
                        while (uu + wdt < sn && !GREEDY_VISITED[uu + wdt + sn * vv]
                                && GREEDY_MASK[uu + wdt + sn * vv] == col) wdt++;
                        int hgt = 1;
                        grow:
                        while (vv + hgt < sn) {
                            for (int k = 0; k < wdt; k++) {
                                int id2 = uu + k + sn * (vv + hgt);
                                if (GREEDY_VISITED[id2] || GREEDY_MASK[id2] != col) break grow;
                            }
                            hgt++;
                        }
                        for (int dv = 0; dv < hgt; dv++) {
                            for (int du = 0; du < wdt; du++) GREEDY_VISITED[uu + du + sn * (vv + dv)] = true;
                        }
                        emitGreedyRect(vc, m, dir, slice, uu, vv, wdt, hgt, col, sn, sx, sy, sz, hx, hy, hz,
                                minX, maxX, minY, maxY, minZ, maxZ, camX, camY, camZ);
                        uu += wdt;
                    }
                }
            }
        }
    }

    /** Emits one merged greedy rectangle with cubeFace-identical winding/colouring. */
    private static void emitGreedyRect(VertexConsumer vc, Matrix4f m, int dir, int slice,
                                       int u0, int v0, int wdt, int hgt, int argb, int sn,
                                       double sx, double sy, double sz, double hx, double hy, double hz,
                                       double minX, double maxX, double minY, double maxY,
                                       double minZ, double maxZ, double camX, double camY, double camZ) {
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255, a = (argb >>> 24) & 255;
        switch (dir) {
            case 0 -> { // +X: u=z, v=y
                double x = clamp(centreOf(slice, sn, sx) + hx, minX, maxX);
                if (camX < x) return;
                double y0 = clamp(centreOf(v0, sn, sy) - hy, minY, maxY), y1 = clamp(centreOf(v0 + hgt - 1, sn, sy) + hy, minY, maxY);
                double z0 = clamp(centreOf(u0, sn, sz) - hz, minZ, maxZ), z1 = clamp(centreOf(u0 + wdt - 1, sn, sz) + hz, minZ, maxZ);
                quad(vc, m, x, y0, z0, x, y1, z0, x, y1, z1, x, y0, z1, r, g, b, a);
            }
            case 1 -> { // -X
                double x = clamp(centreOf(slice, sn, sx) - hx, minX, maxX);
                if (camX > x) return;
                double y0 = clamp(centreOf(v0, sn, sy) - hy, minY, maxY), y1 = clamp(centreOf(v0 + hgt - 1, sn, sy) + hy, minY, maxY);
                double z0 = clamp(centreOf(u0, sn, sz) - hz, minZ, maxZ), z1 = clamp(centreOf(u0 + wdt - 1, sn, sz) + hz, minZ, maxZ);
                quad(vc, m, x, y0, z1, x, y1, z1, x, y1, z0, x, y0, z0, r, g, b, a);
            }
            case 2 -> { // +Y: u=x, v=z
                double y = clamp(centreOf(slice, sn, sy) + hy, minY, maxY);
                if (camY < y) return;
                double x0 = clamp(centreOf(u0, sn, sx) - hx, minX, maxX), x1 = clamp(centreOf(u0 + wdt - 1, sn, sx) + hx, minX, maxX);
                double z0 = clamp(centreOf(v0, sn, sz) - hz, minZ, maxZ), z1 = clamp(centreOf(v0 + hgt - 1, sn, sz) + hz, minZ, maxZ);
                quad(vc, m, x0, y, z0, x0, y, z1, x1, y, z1, x1, y, z0, r, g, b, a);
            }
            case 3 -> { // -Y
                double y = clamp(centreOf(slice, sn, sy) - hy, minY, maxY);
                if (camY > y) return;
                double x0 = clamp(centreOf(u0, sn, sx) - hx, minX, maxX), x1 = clamp(centreOf(u0 + wdt - 1, sn, sx) + hx, minX, maxX);
                double z0 = clamp(centreOf(v0, sn, sz) - hz, minZ, maxZ), z1 = clamp(centreOf(v0 + hgt - 1, sn, sz) + hz, minZ, maxZ);
                quad(vc, m, x0, y, z1, x0, y, z0, x1, y, z0, x1, y, z1, r, g, b, a);
            }
            case 4 -> { // +Z: u=x, v=y
                double z = clamp(centreOf(slice, sn, sz) + hz, minZ, maxZ);
                if (camZ < z) return;
                double x0 = clamp(centreOf(u0, sn, sx) - hx, minX, maxX), x1 = clamp(centreOf(u0 + wdt - 1, sn, sx) + hx, minX, maxX);
                double y0 = clamp(centreOf(v0, sn, sy) - hy, minY, maxY), y1 = clamp(centreOf(v0 + hgt - 1, sn, sy) + hy, minY, maxY);
                quad(vc, m, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, r, g, b, a);
            }
            default -> { // -Z
                double z = clamp(centreOf(slice, sn, sz) - hz, minZ, maxZ);
                if (camZ > z) return;
                double x0 = clamp(centreOf(u0, sn, sx) - hx, minX, maxX), x1 = clamp(centreOf(u0 + wdt - 1, sn, sx) + hx, minX, maxX);
                double y0 = clamp(centreOf(v0, sn, sy) - hy, minY, maxY), y1 = clamp(centreOf(v0 + hgt - 1, sn, sy) + hy, minY, maxY);
                quad(vc, m, x1, y0, z, x0, y0, z, x0, y1, z, x1, y1, z, r, g, b, a);
            }
        }
    }

    /** Cell-centre coordinate along an axis, matching the centres-cache formula. */
    private static double centreOf(int cellCoord, int sn, double scale) {
        return 0.5D + (((cellCoord + 0.5D) / (double) sn) - 0.5D) * scale;
    }

    /** Emits the exposed, camera-facing faces of one full voxel cube. */    private static void cubeFaces(VertexConsumer vc, Matrix4f m, int faces,
                                  double cx, double cy, double cz, double hx, double hy, double hz,
                                  double minX, double maxX, double minY, double maxY,
                                  double minZ, double maxZ, int r, int g, int b, int a,
                                  double camX, double camY, double camZ) {
        if ((faces & FACE_PX) != 0 && camX >= cx + hx) cubeFace(vc, m, 0, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
        if ((faces & FACE_NX) != 0 && camX <= cx - hx) cubeFace(vc, m, 1, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
        if ((faces & FACE_PY) != 0 && camY >= cy + hy) cubeFace(vc, m, 2, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
        if ((faces & FACE_NY) != 0 && camY <= cy - hy) cubeFace(vc, m, 3, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
        if ((faces & FACE_PZ) != 0 && camZ >= cz + hz) cubeFace(vc, m, 4, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
        if ((faces & FACE_NZ) != 0 && camZ <= cz - hz) cubeFace(vc, m, 5, cx, cy, cz, hx, hy, hz, minX, maxX, minY, maxY, minZ, maxZ, r, g, b, a);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Uniform sampling factor for this frame; one in every {@code step} pixels is drawn. The step
     * is quantised to a power of two: the raw budget ratio changes every frame, and a step that
     * flickers between 3 and 4 swaps the drawn subset constantly, which reads as voxels wobbling
     * or crawling in place.
     */
    private static int lodStep(int count) {
        float keep = frameKeep;
        if (count <= 1 || keep >= 0.999F) return 1;
        int step = 1;
        while (step < 64 && step * 2 <= 1.0F / Math.max(0.01F, keep)) step *= 2;
        return Math.min(Math.max(1, count), step);
    }

    /** First cached index selected by the current even stride; the caller then steps by {@code step}. */
    private static int firstSample(int offset, int step, int count) {
        if (count <= 1 || step <= 1) return 0;
        if (step > count) return Math.floorMod(offset, count);
        return Math.floorMod(-offset, step);
    }

    /** Odd multiplier coprime with {@code count}, near the golden ratio, used to scramble samples. */
    private static int scramblePerm(int count) {
        if (count <= 2) return 1;
        int p = Math.max(1, ((int) Math.round(count * 0.6180339887498949D)) | 1);
        if (p >= count) p = count - 1;
        while (p > 1 && gcd(p, count) != 1) p--;
        return Math.max(1, p);
    }

    private static int gcd(int a, int b) {
        while (b != 0) { int t = a % b; a = b; b = t; }
        return a;
    }

    /** The secondary pixels are always drawn at 85% brightness; bake that into the cached colour. */
    private static int dimRgb(int rgb) {
        return ((int) (((rgb >>> 16) & 255) * 0.85F) << 16)
                | ((int) (((rgb >>> 8) & 255) * 0.85F) << 8)
                | (int) ((rgb & 255) * 0.85F);
    }

    /** Multiply an RGB colour by a brightness factor, clamping each channel. */
    private static int scaleRgb(int rgb, float k) {
        int r = Math.min(255, Math.max(0, (int) (((rgb >> 16) & 255) * k)));
        int g = Math.min(255, Math.max(0, (int) (((rgb >> 8) & 255) * k)));
        int b = Math.min(255, Math.max(0, (int) ((rgb & 255) * k)));
        return (r << 16) | (g << 8) | b;
    }

    /** Ease an RGB triple toward a new one by {@code k} (0 = keep, 1 = jump), ignoring alpha. */
    static int blendRgb(int oldPacked, int newRgb, float k) {
        int or = (oldPacked >> 16) & 255, og = (oldPacked >> 8) & 255, ob = oldPacked & 255;
        int nr = (newRgb >> 16) & 255, ng = (newRgb >> 8) & 255, nb = newRgb & 255;
        int br = (int) (or + (nr - or) * k);
        int bg = (int) (og + (ng - og) * k);
        int bb = (int) (ob + (nb - ob) * k);
        return (br << 16) | (bg << 8) | bb;
    }

    /** Cheap ambient occlusion: darker where a voxel is packed against its neighbours. */
    private static float shadeAt(short[] c, int sn, int x, int y, int z) {
        int occ = 0;
        for (int d = 0; d < 6; d++) {
            if (cellId(c, sn, x + GX[d], y + GY[d], z + GZ[d]) != 0) occ++;
        }
        return 1.0F - occ * 0.075F;
    }

    /** Colour-only invalidation: keep the sampled geometry and refresh just the cached RGB values. */
    private static Cached recolor(VoxelBlockEntity be, Cached cache, long nowMs, float time) {
        int[] rgba = cache.rgba;
        int sn = be.simN();
        float[] vx = be.vx, vy = be.vy, vz = be.vz;
        float[] temp = be.t, press = be.press;
        for (int j = 0; j < rgba.length; j++) {
            int i = cache.visible[j];
            int id = cache.ids[j];
            float s2 = vx[i] * vx[i] + vy[i] * vy[i] + vz[i] * vz[i];
            float speed = s2 > 0.0001F ? (float) Math.sqrt(s2) : 0.0F;
            int rgb = VoxelColors.fastColor(id, temp[i], press[i], speed,
                    i % sn, (i / sn) % sn, i / (sn * sn), time, cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
            // Temporal colour: ease toward the new shade instead of snapping palette-to-palette.
            rgb = blendRgb(rgba[j], rgb, 0.35F);
            if (ClientSimState.voxelShading) {
                int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
                rgb = scaleRgb(rgb, shadeAt(be.c, sn, x, y, z));
            }
            rgba[j] = ((rgba[j] & 0xFF000000) != 0 ? (rgba[j] & 0xFF000000) : 0xFF000000) | rgb;
        }
        int[] smallRgba = cache.smallRgba;
        for (int j = 0; j < smallRgba.length; j++) {
            int i = cache.small[j];
            int id = cache.smallIds[j];
            float s2 = vx[i] * vx[i] + vy[i] * vy[i] + vz[i] * vz[i];
            float speed = s2 > 0.0001F ? (float) Math.sqrt(s2) : 0.0F;
            smallRgba[j] = dimRgb(VoxelColors.fastColor(id, temp[i], press[i], speed,
                    i % sn, (i / sn) % sn, i / (sn * sn), time, cache.smallRainbow[j], cache.smallTints[j], be.life[i] & 0xFF));
        }
        cache.color = be.colorVersion;
        cache.meshTime = nowMs;
        // Recoloured slots must re-upload the instanced colour stream.
        cache.instColorStamp = -1;
        return cache;
    }

    /** Scan the 16ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã¢â‚¬Â ÃƒÂ¢Ã¢â€šÂ¬Ã¢â€žÂ¢ÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡Ãƒâ€šÃ‚Â¬ÃƒÆ’Ã¢â‚¬Â¦Ãƒâ€šÃ‚Â¡ÃƒÆ’Ã†â€™Ãƒâ€ Ã¢â‚¬â„¢ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬Ãƒâ€¦Ã‚Â¡ÃƒÆ’Ã†â€™ÃƒÂ¢Ã¢â€šÂ¬Ã…Â¡ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â³ grid once and remember only pixels that cannot be seen. */
    /** One slab's slot segment for partial rebuilds (loose 16^3 fields only). */
    private static final class Slab {
        int[] visible;
        short[] ids;
        int[] rgba;
        float[] centers;
        boolean[] dynSlot;
        byte[] faces;
        byte[] liquid;
        byte[] dynamic;
        byte[] rainbows;
        int[] tints;
        byte[] rec;
        int sampleCount;
        boolean hasDyn;
    }

    /** True if any cell in the slab differs from the last-built snapshot (builtC). */
    private static boolean slabDirty(VoxelBlockEntity be, int y0, int slabH) {
        int sn = be.simN();
        for (int y = y0; y < y0 + slabH; y++) {
            for (int z = 0; z < sn; z++) {
                for (int x = 0; x < sn; x++) {
                    int i = be.idx(x, y, z);
                    if (be.c[i] != be.builtC[i]) return true;
                }
            }
        }
        return false;
    }

    /** Scan one Y-slab into the shared scratch buffers (same per-voxel logic as rebuild's scan). */
    private static int scanSegment(VoxelBlockEntity be, float time, int y0, int y1, int[] out) {
        Tuning t = tuning();
        short[] c = be.c;
        int sn = be.simN();
        double bsx = be.voxelScaleX(), bsy = be.voxelScaleY(), bsz = be.voxelScaleZ();
        int n = 0;
        boolean hasDyn = false;
        for (int y = y0; y < y1; y++) {
            for (int z = 0; z < sn; z++) {
                for (int x = 0; x < sn; x++) {
                    int i = be.idx(x, y, z);
                    int id = c[i];
                    if (id == 0 || id == Voxels.INVISIBLE) continue;
                    if (surroundedByOpaque(c, sn, x, y, z)
                            || (t.cullSame && surroundedBySame(c, sn, x, y, z, id))) continue;
                    Voxels.K kind = Voxels.kind(id);
                    if (fsFullBits && kind == Voxels.K.GAS
                            && (((i * 0x9E3779B1) >>> 7) & 1) == 1) continue;
                    float speed = (float) Math.sqrt(be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i]
                            + be.vz[i] * be.vz[i]);
                    int a = 255;
                    int liquidFlag = 0;
                    int rgb = VoxelColors.fastColor(id, be.t[i], be.press[i],
                            speed, x, y, z, time, be.rainbow[i], be.tint[i], be.life[i] & 0xFF);
                    if (kind == Voxels.K.GAS) {
                        int same = 0;
                        for (int dd = 0; dd < 6; dd++) {
                            int nid = cellId(c, sn, x + GX[dd], y + GY[dd], z + GZ[dd]);
                            if (nid != 0 && Voxels.kind(nid) == Voxels.K.GAS) same++;
                        }
                        a = 110 + same * 16;
                        rgb = scaleRgb(rgb, 0.92F + same * 0.02F);
                    } else if (kind == Voxels.K.LIQUID) {
                        int above;
                        if (y + 1 < sn) {
                            above = cellId(c, sn, x, y + 1, z);
                        } else {
                            above = 0;
                            var lv = be.getLevel();
                            if (lv != null && lv.getBlockEntity(be.getBlockPos().above()) instanceof VoxelBlockEntity nb) {
                                int nx = Math.min(nb.simN() - 1, x), nz = Math.min(nb.simN() - 1, z);
                                above = nb.c[nb.idx(nx, 0, nz)];
                            }
                        }
                        boolean surface = above == 0 || Voxels.kind(above) != Voxels.K.LIQUID;
                        liquidFlag = surface ? 2 : 1;
                    } else if (id == Voxels.GLASS) {
                        a = 110;
                    } else if (id == Voxels.ICE || id == Voxels.RIME) {
                        a = 190;
                    }
                    // Mist fade: finite-life voxels dissolve by alpha over their last 40 life units
            // (steam/smoke/water/lava read as dissipating mist instead of popping out).
            int lf = be.life[i] & 0xFF;
            if (lf > 0) { int ml = VoxelColors.maxLifeOf(id); float fw = ml > 0 ? 0.75F * ml : 40.0F;
                if (lf < fw) { float f = lf / fw; a = (int) (a * f * f * (3.0F - 2.0F * f)); } }
            if (ClientSimState.voxelShading) rgb = scaleRgb(rgb, shadeAt(c, sn, x, y, z));
                    boolean dyn = animated(id) || be.rainbow[i] == VoxelSim.RAINBOW_ACTIVE
                            || ClientSimState.thermalView || ClientSimState.partyPalette;
                    SCRATCH_VISIBLE[n] = i;
                    SCRATCH_CENTER[n * 3] = (float) (0.5D + (((x + 0.5D) / (double) sn) - 0.5D) * bsx);
                    SCRATCH_CENTER[n * 3 + 1] = (float) (0.5D + (((y + 0.5D) / (double) sn) - 0.5D) * bsy);
                    SCRATCH_CENTER[n * 3 + 2] = (float) (0.5D + (((z + 0.5D) / (double) sn) - 0.5D) * bsz);
                    SCRATCH_IDS[n] = (short) id;
                    SCRATCH_RAINBOW[n] = be.rainbow[i];
                    SCRATCH_DYNAMIC[n] = (byte) (dyn ? 1 : 0);
                    SCRATCH_LIQUID[n] = (byte) liquidFlag;
                    SCRATCH_FACES[n] = (Voxels.isWall(id) || fsFullBits)
                            ? exposedFaces(c, sn, x, y, z, id) : (byte) 0;
                    SCRATCH_TINT[n] = be.tint[i];
                    SCRATCH_COLORS[n] = (a << 24) | rgb;
                    hasDyn |= dyn;
                    n++;
                }
            }
        }
        out[0] = n;
        out[1] = hasDyn ? 1 : 0;
        return n;
    }

    /** Builds (or rebuilds) one slab segment with threshold sampling + hysteresis vs prevSlab. */
    private static Slab buildSlab(VoxelBlockEntity be, long seed, float time, int y0, int slabH,
                                  int capShare, Slab prevSlab) {
        int[] out = new int[2];
        int n = scanSegment(be, time, y0, y0 + slabH, out);
        Slab s = new Slab();
        s.hasDyn = out[1] != 0;
        int primary = Math.min(n, capShare);
        int effectiveN = n;
        if (prevSlab != null && prevSlab.sampleCount > 0
                && Math.abs(n - prevSlab.sampleCount) <= prevSlab.sampleCount / 20) {
            effectiveN = prevSlab.sampleCount;
        }
        s.sampleCount = effectiveN;
        double keepProb = effectiveN > 0 ? Math.min(1.0D, primary / (double) effectiveN) : 1.0D;
        long keepLimit = (long) (keepProb * 0x80000000L);
        s.visible = new int[primary];
        s.ids = new short[primary];
        s.rgba = new int[primary];
        s.centers = new float[primary * 3];
        s.dynSlot = new boolean[primary];
        s.faces = new byte[primary];
        s.liquid = new byte[primary];
        s.dynamic = new byte[primary];
        s.rainbows = new byte[primary];
        s.tints = new int[primary];
        s.rec = new byte[primary];
        boolean dynOffArr = be.offX.length == be.simSize();
        int slot = 0;
        for (int j = 0; j < n; j++) {
            int cell = SCRATCH_VISIBLE[j];
            if (slot >= primary || (pick(seed, cell) & 0x7FFFFFFFL) >= keepLimit) continue;
            int sid = SCRATCH_IDS[j];
            s.dynSlot[slot] = SCRATCH_DYNAMIC[j] != 0
                    || sid == Voxels.BIRD || sid == Voxels.FISH
                    || Voxels.isWormSegment(sid) || Voxels.isAntSegment(sid)
                    || be.vx[cell] != 0.0F || be.vy[cell] != 0.0F || be.vz[cell] != 0.0F
                    || (dynOffArr && be.offActive && (be.offX[cell] != 0.0F || be.offY[cell] != 0.0F || be.offZ[cell] != 0.0F));
            s.visible[slot] = cell;
            s.ids[slot] = SCRATCH_IDS[j];
            s.rec[slot] = drawRecord(sid);
            s.rgba[slot] = SCRATCH_COLORS[j];
            s.centers[slot * 3] = SCRATCH_CENTER[j * 3];
            s.centers[slot * 3 + 1] = SCRATCH_CENTER[j * 3 + 1];
            s.centers[slot * 3 + 2] = SCRATCH_CENTER[j * 3 + 2];
            s.faces[slot] = SCRATCH_FACES[j];
            s.liquid[slot] = SCRATCH_LIQUID[j];
            s.dynamic[slot] = SCRATCH_DYNAMIC[j];
            s.rainbows[slot] = SCRATCH_RAINBOW[j];
            s.tints[slot] = SCRATCH_TINT[j];
            slot++;
        }
        if (slot < primary) {
            s.visible = java.util.Arrays.copyOf(s.visible, slot);
            s.ids = java.util.Arrays.copyOf(s.ids, slot);
            s.rgba = java.util.Arrays.copyOf(s.rgba, slot);
            s.centers = java.util.Arrays.copyOf(s.centers, slot * 3);
            s.dynSlot = java.util.Arrays.copyOf(s.dynSlot, slot);
            s.faces = java.util.Arrays.copyOf(s.faces, slot);
            s.liquid = java.util.Arrays.copyOf(s.liquid, slot);
            s.dynamic = java.util.Arrays.copyOf(s.dynamic, slot);
            s.rainbows = java.util.Arrays.copyOf(s.rainbows, slot);
            s.tints = java.util.Arrays.copyOf(s.tints, slot);
            s.rec = java.util.Arrays.copyOf(s.rec, slot);
        }
        return s;
    }

    /** Slab-partial rebuild for loose 16^3 fields: clean slabs reuse segments, dirty slabs rescan. */
    private static Cached rebuildSlabbed(VoxelBlockEntity be, long nowMs, float time, Cached prev, int cap, long seed) {
        int sn = be.simN();
        int slabH = 4;
        int slabCount = sn / slabH;
        boolean reusable = prev != null && prev.slabs != null && prev.slabRanges != null
                && prev.cap == cap && prev.fullBits == fsFullBits;
        Slab[] slabs = new Slab[slabCount];
        int[] ranges = new int[slabCount + 1];
        int total = 0;
        int sumEff = 0;
        boolean hasDynamic = false;
        int capShare = Math.max(1, cap / slabCount);
        for (int s = 0; s < slabCount; s++) {
            Slab slab;
            if (reusable && !slabDirty(be, s * slabH, slabH)) {
                slab = prev.slabs[s];
                // Refresh colours from the previous flat array (recolor may have updated them).
                System.arraycopy(prev.rgba, prev.slabRanges[s], slab.rgba, 0, slab.visible.length);
            } else {
                slab = buildSlab(be, seed, time, s * slabH, slabH, capShare, reusable ? prev.slabs[s] : null);
            }
            slabs[s] = slab;
            ranges[s] = total;
            total += slab.visible.length;
            sumEff += slab.sampleCount;
            hasDynamic |= slab.hasDyn;
        }
        ranges[slabCount] = total;
        int[] visible = new int[total];
        short[] ids = new short[total];
        int[] rgba = new int[total];
        byte[] rainbows = new byte[total];
        byte[] dynamic = new byte[total];
        byte[] liquidArr = new byte[total];
        byte[] faces = new byte[total];
        int[] tints = new int[total];
        float[] centers = new float[total * 3];
        boolean[] dynSlot = new boolean[total];
        byte[] rec = new byte[total];
        for (int s = 0; s < slabCount; s++) {
            Slab slab = slabs[s];
            int at = ranges[s];
            int len = slab.visible.length;
            System.arraycopy(slab.visible, 0, visible, at, len);
            System.arraycopy(slab.ids, 0, ids, at, len);
            System.arraycopy(slab.rgba, 0, rgba, at, len);
            System.arraycopy(slab.centers, 0, centers, at * 3, len * 3);
            System.arraycopy(slab.dynSlot, 0, dynSlot, at, len);
            System.arraycopy(slab.rec, 0, rec, at, len);
            System.arraycopy(slab.faces, 0, faces, at, len);
            System.arraycopy(slab.liquid, 0, liquidArr, at, len);
            System.arraycopy(slab.dynamic, 0, dynamic, at, len);
            System.arraycopy(slab.rainbows, 0, rainbows, at, len);
            System.arraycopy(slab.tints, 0, tints, at, len);
        }
        Cached nc = new Cached(be.shapeVersion, be.colorVersion, cap, fsFullBits, nowMs,
                visible, ids, rgba, rainbows, dynamic, liquidArr, faces, tints,
                new int[0], new short[0], new int[0], new byte[0], new byte[0], new int[0],
                hasDynamic, centers, scramblePerm(total), sumEff, dynSlot, rec,
                instRejectScan(ids, dynamic, new short[0], new byte[0], rgba));
        nc.slabs = slabs;
        nc.slabRanges = ranges;
        nc.dynSlots = dynamicSlots(dynamic);
        return nc;
    }

    private static Cached rebuild(VoxelBlockEntity be, long nowMs, float time, Cached prevCache) {
        int prevSampleCount = prevCache == null ? 0 : prevCache.sampleCount;
        Tuning t = tuning();
        short[] c = be.c;
        int cap = Math.min(t.cap, Math.min(be.simSize(), 131072));
        long seed = ((long) be.getBlockPos().getX() * 73856093L)
                ^ ((long) be.getBlockPos().getY() * 19349663L)
                ^ ((long) be.getBlockPos().getZ() * 83492791L);
        boolean stable = be.stableRender();
        boolean hasDynamic = false;
        int n = 0;
        int sn = be.simN();
        if (!stable && sn == 16 && t.secondaryFraction <= 0.0D) {
            return rebuildSlabbed(be, nowMs, time, prevCache, cap, seed);
        }
        int ssz = sn * sn * sn;
        double bsx = be.voxelScaleX(), bsy = be.voxelScaleY(), bsz = be.voxelScaleZ();
        for (int i = 0; i < ssz && i < c.length; i++) {
            int id = c[i];
            if (id == 0 || id == Voxels.INVISIBLE) continue;
            int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
            if (!stable && (surroundedByOpaque(c, sn, x, y, z)
                    || (t.cullSame && surroundedBySame(c, sn, x, y, z, id)))) continue;
            Voxels.K kind = Voxels.kind(id);
            // Full-bit boxes cover a whole cell, so the same amount of reaction gas reads twice as
            // dense. Draw only half of the gas voxels (deterministic by index, so it does not
            // flicker): steam/smoke clouds stay readable without doubling the fill.
            if (fsFullBits && kind == Voxels.K.GAS
                    && (((i * 0x9E3779B1) >>> 7) & 1) == 1) continue;
            float speed = (float) Math.sqrt(be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i]
                    + be.vz[i] * be.vz[i]);
            int a = 255;
            int liquidFlag = 0;
            int rgb = VoxelColors.fastColor(id, be.t[i], be.press[i],
                    speed, x, y, z, time, be.rainbow[i], be.tint[i], be.life[i] & 0xFF);
            if (kind == Voxels.K.GAS) {
                // Density-shaped alpha: lone edge specks are wispy, a packed cloud core is opaque.
                // This is what makes gas read as volume instead of a uniform grid of dots.
                int same = 0;
                for (int dd = 0; dd < 6; dd++) {
                    int nid = cellId(c, sn, x + GX[dd], y + GY[dd], z + GZ[dd]);
                    if (nid != 0 && Voxels.kind(nid) == Voxels.K.GAS) same++;
                }
                a = 110 + same * 16;
                rgb = scaleRgb(rgb, 0.92F + same * 0.02F);
            } else if (kind == Voxels.K.LIQUID) {
                int above;
                if (y + 1 < sn) {
                    above = cellId(c, sn, x, y + 1, z);
                } else {
                    // Top of this field: ask the block above instead of reading it as open air.
                    // Reading 0 here painted a bright "surface" line at every block border
                    // inside one continuous body of liquid.
                    above = 0;
                    var lv = be.getLevel();
                    if (lv != null && lv.getBlockEntity(be.getBlockPos().above()) instanceof VoxelBlockEntity nb) {
                        int nx = Math.min(nb.simN() - 1, x), nz = Math.min(nb.simN() - 1, z);
                        above = nb.c[nb.idx(nx, 0, nz)];
                    }
                }
                boolean surface = above == 0 || Voxels.kind(above) != Voxels.K.LIQUID;
                liquidFlag = surface ? 2 : 1;
                // One flat body colour, no surface highlight: every voxel of a liquid reads the
                // same shade whether it is moving or settled.
            } else if (id == Voxels.GLASS) {
                a = 110; // more transparent glass
            } else if (id == Voxels.ICE || id == Voxels.RIME) {
                a = 190;
            }
            // Mist fade: finite-life voxels dissolve by alpha over their last 40 life units
            // (steam/smoke/water/lava read as dissipating mist instead of popping out).
            int lf = be.life[i] & 0xFF;
            if (lf > 0) { int ml = VoxelColors.maxLifeOf(id); float fw = ml > 0 ? 0.75F * ml : 40.0F;
                if (lf < fw) { float f = lf / fw; a = (int) (a * f * f * (3.0F - 2.0F * f)); } }
            if (ClientSimState.voxelShading) rgb = scaleRgb(rgb, shadeAt(c, sn, x, y, z));
            boolean dyn = animated(id) || be.rainbow[i] == VoxelSim.RAINBOW_ACTIVE
                    || ClientSimState.thermalView || ClientSimState.partyPalette;
            SCRATCH_VISIBLE[n] = i;
            SCRATCH_CENTER[n * 3] = (float) (0.5D + (((x + 0.5D) / (double) sn) - 0.5D) * bsx);
            SCRATCH_CENTER[n * 3 + 1] = (float) (0.5D + (((y + 0.5D) / (double) sn) - 0.5D) * bsy);
            SCRATCH_CENTER[n * 3 + 2] = (float) (0.5D + (((z + 0.5D) / (double) sn) - 0.5D) * bsz);
            SCRATCH_IDS[n] = (short) id;
            SCRATCH_RAINBOW[n] = be.rainbow[i];
            SCRATCH_DYNAMIC[n] = (byte) (dyn ? 1 : 0);
            SCRATCH_LIQUID[n] = (byte) liquidFlag;
            SCRATCH_FACES[n] = (stable || Voxels.isWall(id) || fsFullBits)
                    ? exposedFaces(c, sn, x, y, z, id) : (byte) 0;
            SCRATCH_TINT[n] = be.tint[i];
            SCRATCH_COLORS[n] = (a << 24) | rgb;
            hasDynamic |= dyn;
            n++;
        }

        // Stable fields keep all voxels in a fixed order; loose fields still use reservoir sampling and
        // the secondary leak pixels. The seed is the block position, so a still field keeps its pixels.
        int extra = stable ? 0 : Math.min((int) (n * t.secondaryFraction),
                (int) (cap * t.secondaryCapFraction));
        extra = Math.max(0, Math.min(extra, n));
        int primary = stable ? n : Math.max(0, Math.min(n, cap - extra));
        int[] visible = new int[primary];
        short[] ids = new short[primary];
        int[] rgba = new int[primary];
        byte[] rainbows = new byte[primary];
        byte[] dynamic = new byte[primary];
        byte[] liquid = new byte[primary];
        byte[] faces = new byte[primary];
        int[] tints = new int[primary];
        float[] centers = new float[0];
        boolean[] dynSlot = new boolean[0];
        int effectiveN = n;
        int[] small = new int[extra];
        short[] smallIds = new short[extra];
        int[] smallRgba = new int[extra];
        byte[] smallRainbows = new byte[extra];
        byte[] smallDynamic = new byte[extra];
        int[] smallTints = new int[extra];
        byte[] rec = new byte[primary];
        if (stable) {
            dynSlot = new boolean[n];
            boolean dynOffArrS = be.offX.length == be.simSize();
            for (int j = 0; j < n; j++) {
                int cell = SCRATCH_VISIBLE[j];
                int sid = SCRATCH_IDS[j];
                rec[j] = drawRecord(sid);
                dynSlot[j] = SCRATCH_DYNAMIC[j] != 0
                        || be.vx[cell] != 0.0F || be.vy[cell] != 0.0F || be.vz[cell] != 0.0F
                        || (dynOffArrS && be.offActive && (be.offX[cell] != 0.0F || be.offY[cell] != 0.0F || be.offZ[cell] != 0.0F));
            }
            System.arraycopy(SCRATCH_VISIBLE, 0, visible, 0, n);
            System.arraycopy(SCRATCH_IDS, 0, ids, 0, n);
            System.arraycopy(SCRATCH_COLORS, 0, rgba, 0, n);
            System.arraycopy(SCRATCH_RAINBOW, 0, rainbows, 0, n);
            System.arraycopy(SCRATCH_DYNAMIC, 0, dynamic, 0, n);
            System.arraycopy(SCRATCH_LIQUID, 0, liquid, 0, n);
            System.arraycopy(SCRATCH_FACES, 0, faces, 0, n);
            System.arraycopy(SCRATCH_TINT, 0, tints, 0, n);
        } else {
            // Stable threshold sampling by CELL hash (not reservoir-by-scan-position): a voxel's
            // keep/drop decision depends on its own cell index, so rebuilds only flip membership
            // for cells near the threshold when the count changes. The old reservoir reshuffled
            // the whole subset every rebuild (mesh throttle is 0 now) = crazy-fast flicker in
            // any field denser than the pixel cap.
            // Hysteresis: reuse the previous build's effective count while the live count stays
            // within ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â±5%, so the keep-threshold (and thus marginal-cell membership) is stable
            // across rebuilds under small churn instead of flipping a few dozen cells each time.
            if (prevSampleCount > 0 && Math.abs(n - prevSampleCount) <= prevSampleCount / 20) {
                effectiveN = prevSampleCount;
            }
            double keepProb = effectiveN > 0 ? Math.min(1.0D, primary / (double) effectiveN) : 1.0D;
            double smallProb = n > 0 ? extra / (double) n : 0.0D;
            long keepLimit = (long) (keepProb * 0x80000000L);
            long smallLimit = (long) (smallProb * 0x80000000L);
            centers = new float[primary * 3];
            dynSlot = new boolean[primary];
            boolean dynOffArr = be.offX.length == be.simSize();
            int slot = 0, ss = 0;
            for (int j = 0; j < n; j++) {
                int cell = SCRATCH_VISIBLE[j];
                boolean keptPrimary = false;
                if (slot < primary && (pick(seed, cell) & 0x7FFFFFFFL) < keepLimit) {
                    int sid = SCRATCH_IDS[j];
                    rec[slot] = drawRecord(sid);
                    dynSlot[slot] = SCRATCH_DYNAMIC[j] != 0
                            || sid == Voxels.BIRD || sid == Voxels.FISH
                            || Voxels.isWormSegment(sid) || Voxels.isAntSegment(sid)
                            || be.vx[cell] != 0.0F || be.vy[cell] != 0.0F || be.vz[cell] != 0.0F
                            || (dynOffArr && be.offActive && (be.offX[cell] != 0.0F || be.offY[cell] != 0.0F || be.offZ[cell] != 0.0F));
                    centers[slot * 3] = SCRATCH_CENTER[j * 3];
                    centers[slot * 3 + 1] = SCRATCH_CENTER[j * 3 + 1];
                    centers[slot * 3 + 2] = SCRATCH_CENTER[j * 3 + 2];
                    visible[slot] = SCRATCH_VISIBLE[j];
                    ids[slot] = SCRATCH_IDS[j];
                    rgba[slot] = SCRATCH_COLORS[j];
                    rainbows[slot] = SCRATCH_RAINBOW[j];
                    dynamic[slot] = SCRATCH_DYNAMIC[j];
                    liquid[slot] = SCRATCH_LIQUID[j];
                    faces[slot] = SCRATCH_FACES[j];
                    tints[slot] = SCRATCH_TINT[j];
                    slot++;
                    keptPrimary = true;
                }
                // Leak pixels are the cells the primary set did NOT keep: the two picks use
                // independent hashes, so without this the same voxel drew twice - full size and
                // bright, plus a smaller dim copy that read as its shadow on dense piles.
                if (!keptPrimary && ss < extra && (pick(seed ^ 0x9E3779B9L, cell) & 0x7FFFFFFFL) < smallLimit) {
                    small[ss] = SCRATCH_VISIBLE[j];
                    smallIds[ss] = SCRATCH_IDS[j];
                    smallRgba[ss] = dimRgb(SCRATCH_COLORS[j]);
                    smallRainbows[ss] = SCRATCH_RAINBOW[j];
                    smallDynamic[ss] = SCRATCH_DYNAMIC[j];
                    smallTints[ss] = SCRATCH_TINT[j];
                    ss++;
                }
            }
            // Threshold sampling is probabilistic: shrink the arrays to what was actually kept.
            if (slot < primary) {
                dynSlot = java.util.Arrays.copyOf(dynSlot, slot);
                centers = java.util.Arrays.copyOf(centers, slot * 3);
                visible = java.util.Arrays.copyOf(visible, slot);
                ids = java.util.Arrays.copyOf(ids, slot);
                rgba = java.util.Arrays.copyOf(rgba, slot);
                rainbows = java.util.Arrays.copyOf(rainbows, slot);
                dynamic = java.util.Arrays.copyOf(dynamic, slot);
                liquid = java.util.Arrays.copyOf(liquid, slot);
                faces = java.util.Arrays.copyOf(faces, slot);
                tints = java.util.Arrays.copyOf(tints, slot);
                rec = java.util.Arrays.copyOf(rec, slot);
            }
            if (ss < extra) {
                small = java.util.Arrays.copyOf(small, ss);
                smallIds = java.util.Arrays.copyOf(smallIds, ss);
                smallRgba = java.util.Arrays.copyOf(smallRgba, ss);
                smallRainbows = java.util.Arrays.copyOf(smallRainbows, ss);
                smallDynamic = java.util.Arrays.copyOf(smallDynamic, ss);
                smallTints = java.util.Arrays.copyOf(smallTints, ss);
            }
        }
        Cached nc = new Cached(be.shapeVersion, be.colorVersion, cap, fsFullBits, nowMs, visible, ids, rgba, rainbows,
                dynamic, liquid, faces, tints, small, smallIds, smallRgba, smallRainbows, smallDynamic,
                smallTints, hasDynamic, centers, scramblePerm(visible.length), effectiveN, dynSlot, rec,
                instRejectScan(ids, dynamic, smallIds, smallDynamic, rgba));
        nc.dynSlots = dynamicSlots(dynamic);
        return nc;
    }

    /** Exposed faces of a voxel; a missing neighbour is a wall we still want to see from inside. */
    private static byte exposedFaces(short[] c, int sn, int x, int y, int z, int id) {
        int faces = 0;
        if (!faceHidden(c, sn, x + 1, y, z, id)) faces |= FACE_PX;
        if (!faceHidden(c, sn, x - 1, y, z, id)) faces |= FACE_NX;
        if (!faceHidden(c, sn, x, y + 1, z, id)) faces |= FACE_PY;
        if (!faceHidden(c, sn, x, y - 1, z, id)) faces |= FACE_NY;
        if (!faceHidden(c, sn, x, y, z + 1, id)) faces |= FACE_PZ;
        if (!faceHidden(c, sn, x, y, z - 1, id)) faces |= FACE_NZ;
        return (byte) faces;
    }

    /**
     * True when the neighbour at this cell fully hides the face: same material, or an opaque solid.
     * Without this, two touching cubes each drew a coplanar face at their shared border (z-fighting,
     * double vertices) instead of sitting neatly against each other.
     */
    private static boolean faceHidden(short[] c, int sn, int x, int y, int z, int id) {
        if (cellId(c, sn, x, y, z) == id) return true;
        return opaqueAt(c, sn, x, y, z);
    }

    private static int cellId(short[] c, int sn, int x, int y, int z) {
        if (x < 0 || x >= sn || y < 0 || y >= sn || z < 0 || z >= sn) return 0;
        return c[x + sn * (y + sn * z)];
    }

    /** Deterministic 31-bit mix used for stable reservoir sampling. */
    private static int pick(long seed, int j) {
        long h = seed ^ ((j + 1L) * 0x5BD1E995L);
        h ^= h >>> 15;
        h *= 0x5BD1E995L;
        h ^= h >>> 13;
        return (int) (h & 0x7FFFFFFF);
    }

    private static boolean animated(int id) {
        return id == Voxels.GRAVITY || Voxels.radioactive(id) || Voxels.isFireElement(id)
                || id == Voxels.EXOTIC || id == Voxels.SMOKE || id == Voxels.STEAM;
    }

    /** One quad, centred in the voxel and facing the camera, inside this block entity's field. */
    private static void pixel(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                              float brx, float bry, float brz, float bux, float buy, float buz,
                              int r, int g, int b, int a,
                              float scale, float drop, float sx, float sy, float sz) {
        pixelAniso(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                scale, scale, drop, sx, sy, sz);
    }

    /** Billboard quad with independent half-extents along the camera right and up vectors. */
    private static void pixelAniso(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                                   float brx, float bry, float brz, float bux, float buy, float buz,
                                   int r, int g, int b, int a,
                                   float rightScale, float upScale, float drop,
                                   float sx, float sy, float sz) {
        float wx = FRAME_WX, wy = FRAME_WY, wz = FRAME_WZ;
        float c0 = FRAME_C0;
        float cx = 0.5F + ((x + 0.5F) - c0) * wx;
        float cy = 0.5F + ((y + 0.5F) - c0) * wy + drop * wy;
        float cz = 0.5F + ((z + 0.5F) - c0) * wz;
        float rx = brx * rightScale, ry = bry * rightScale, rz = brz * rightScale;
        float ux = bux * upScale, uy = buy * upScale, uz = buz * upScale;
        // Depth bias (polygon-offset analogue): glow quads are coplanar with the voxel core
        // and with each other; a hair toward the camera keeps LEQUAL passing instead of
        // z-fighting as the view moves. Zero for all non-halo drawing.
        cx += FORWARD.x * DEPTH_PUSH; cy += FORWARD.y * DEPTH_PUSH; cz += FORWARD.z * DEPTH_PUSH;
        emit(vc, m, cx - rx - ux, cy - ry - uy, cz - rz - uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx + rx - ux, cy + ry - uy, cz + rz - uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx + rx + ux, cy + ry + uy, cz + rz + uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx - rx + ux, cy - ry + uy, cz - rz + uz).color(r, g, b, a).endVertex();
    }

    /** Scratch for {@link #quadNormal} - render thread only, no per-quad allocation. */
    private static final float[] QN = new float[3];

    /**
     * Shared normal for a camera-facing billboard, oriented toward the camera. All four
     * vertices of a voxel quad get this ONE normal so a shader shades the voxel as a single
     * flat surface instead of two triangles. Vanilla's particle format has no normal
     * attribute (the call is a no-op there); shader packs do use it.
     */
    private static void quadNormal(float rx, float ry, float rz, float ux, float uy, float uz) {
        float nx = ry * uz - rz * uy, ny = rz * ux - rx * uz, nz = rx * uy - ry * ux;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0E-6F) {
            nx = -FORWARD.x; ny = -FORWARD.y; nz = -FORWARD.z;
            len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1.0E-6F) { nx = 0; ny = 1; nz = 0; len = 1; }
        }
        nx /= len; ny /= len; nz /= len;
        if (nx * FORWARD.x + ny * FORWARD.y + nz * FORWARD.z > 0.0F) { nx = -nx; ny = -ny; nz = -nz; }
        QN[0] = nx; QN[1] = ny; QN[2] = nz;
    }

    /**
     * A bird assembled from billboard parts instead of one square: tail, two flapping wings, body,
     * head and beak. One voxel id is still one bird, so it needs no extra element ids (the id space
     * is full), but it reads as an animal from any angle.
     */
    private static void bird(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                             float brx, float bry, float brz, float bux, float buy, float buz,
                             int r, int g, int b, int a, float s, float time,
                             float sx, float sy, float sz) {
        float flap = (float) Math.sin(time * 9.0F + (x * 7 + y * 11 + z * 13) * 0.13F);
        int dr = (r * 3) / 4, dg = (g * 3) / 4, db = (b * 3) / 4;
        // Tail.
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, dr, dg, db, a * 3 / 4,
                0.0F, -1.10F * s, 0.22F * s, 0.55F * s, sx, sy, sz);
        // Wings, one each side, flapping together.
        for (int side = -1; side <= 1; side += 2) {
            birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, dr, dg, db, a * 2 / 3,
                    side * 1.05F * s, flap * 0.55F * s,
                    0.95F * s, (0.24F + 0.10F * Math.abs(flap)) * s, sx, sy, sz);
        }
        // Body, head and beak.
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                0.0F, 0.0F, 0.62F * s, 0.95F * s, sx, sy, sz);
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                0.0F, 1.02F * s, 0.38F * s, 0.38F * s, sx, sy, sz);
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, 255, 168, 40, a,
                0.0F, 1.38F * s, 0.14F * s, 0.16F * s, sx, sy, sz);
    }

    /** One offset billboard part of a creature, measured in base half-pixels. */
    /** Precomputed top-edge lift (x1.18) and bottom-edge dim (x0.80) per channel - identical values, no float math per quad. */
    static final int[] LIFT = new int[256];
    static final int[] DIM = new int[256];    static {
        for (int v = 0; v < 256; v++) {
            LIFT[v] = Math.min(255, (int) (v * 1.18F));
            DIM[v] = (int) (v * 0.80F);
        }
    }

    // Draw record: one byte per slot holding only decisions that depend on the element id alone.
    private static final int DR_WALL = 1, DR_CREATURE = 2, DR_GAS_OR_ENERGY = 4;
    private static final float[] SCALE_CLASS =
            {1.0F, 0.35F, 0.45F, 2.10F, 1.15F, 1.35F, 1.05F, 1.20F};

    /**
     * Packs the stable, material-only per-voxel decisions so the draw loop does one array read
     * plus bit tests instead of repeated id comparisons. Everything camera-, time-, life- or
     * temperature-dependent deliberately stays out of this record.
     */
    private static byte drawRecord(int id) {
        int rec = 0;
        if (Voxels.isWall(id)) rec |= DR_WALL;
        if (id == Voxels.BIRD || id == Voxels.FISH
                || Voxels.isWormSegment(id) || Voxels.isAntSegment(id)) rec |= DR_CREATURE;
        if (Voxels.kind(id) == Voxels.K.GAS || Voxels.isEnergy(id)) rec |= DR_GAS_OR_ENERGY;
        int cls;
        if (id == Voxels.DUSTY) cls = 1;
        else if (id == Voxels.GLOW_MOTE) cls = 2;
        else if (id == Voxels.FISH) cls = 3;
        else if (Voxels.isWormSegment(id)) cls = id == Voxels.WORM_TAIL ? 4 : 5;
        else if (Voxels.isAntSegment(id)) cls = id == Voxels.ANT_TAIL ? 6 : 7;
        else cls = 0;
        return (byte) (rec | (cls << 3));
    }

    /**
     * Ordinary billboard with field-constant corner offsets: the same quad as birdQuad with
     * the default scale (halfR = halfU = 1) and no extra offset, minus the per-voxel corner math.
     */
    private static void birdQuadFast(VertexConsumer vc, Matrix4f m, int x, int y, int z,
                                     int r, int g, int b, int a) {
        float wx = FRAME_WX, wy = FRAME_WY, wz = FRAME_WZ;
        float c0 = FRAME_C0;
        float cx = 0.5F + ((x + 0.5F) - c0) * wx + CREATURE_OFF[0];
        float cy = 0.5F + ((y + 0.5F) - c0) * wy + CREATURE_OFF[1];
        float cz = 0.5F + ((z + 0.5F) - c0) * wz + CREATURE_OFF[2];
        cx += FORWARD.x * DEPTH_PUSH; cy += FORWARD.y * DEPTH_PUSH; cz += FORWARD.z * DEPTH_PUSH;
        int rt = LIFT[r], gt = LIFT[g], bt = LIFT[b];
        int rb = DIM[r], gb = DIM[g], bb = DIM[b];
        emit(vc, m, cx - F_RPX, cy - F_RPY, cz - F_RPZ).color(rb, gb, bb, a).endVertex();
        emit(vc, m, cx + F_RMX, cy + F_RMY, cz + F_RMZ).color(rb, gb, bb, a).endVertex();
        emit(vc, m, cx + F_RPX, cy + F_RPY, cz + F_RPZ).color(rt, gt, bt, a).endVertex();
        emit(vc, m, cx - F_RMX, cy - F_RMY, cz - F_RMZ).color(rt, gt, bt, a).endVertex();
    }

    private static void birdQuad(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                                 float brx, float bry, float brz, float bux, float buy, float buz,
                                 int r, int g, int b, int a,
                                 float offR, float offU, float halfR, float halfU,
                                 float sx, float sy, float sz) {
        if (profSample) profBirdTp = System.nanoTime();
        float wx = FRAME_WX, wy = FRAME_WY, wz = FRAME_WZ;
        float c0 = FRAME_C0;
        float cx = 0.5F + ((x + 0.5F) - c0) * wx + brx * offR + bux * offU + CREATURE_OFF[0];
        float cy = 0.5F + ((y + 0.5F) - c0) * wy + bry * offR + buy * offU + CREATURE_OFF[1];
        float cz = 0.5F + ((z + 0.5F) - c0) * wz + brz * offR + buz * offU + CREATURE_OFF[2];
        float rx = brx * halfR, ry = bry * halfR, rz = brz * halfR;
        float ux = bux * halfU, uy = buy * halfU, uz = buz * halfU;
        // Corner offsets reused by all four vertices: c ± (r + u) and c ± (r - u).
        float rpx = rx + ux, rpy = ry + uy, rpz = rz + uz;
        float rmx = rx - ux, rmy = ry - uy, rmz = rz - uz;
        cx += FORWARD.x * DEPTH_PUSH; cy += FORWARD.y * DEPTH_PUSH; cz += FORWARD.z * DEPTH_PUSH;
        // Soft top-light: the upper edge of each speck is a little brighter than the lower one, so
        // a flat square reads as a tiny lit volume instead of a solid sticker. No extra quads.
        int rt = LIFT[r], gt = LIFT[g], bt = LIFT[b];
        int rb = DIM[r], gb = DIM[g], bb = DIM[b];
        if (profSample) {
            long now = System.nanoTime();
            profCatNs[PC_BIRD_GEOM] += now - profBirdTp;
            profCatN[PC_BIRD_GEOM]++;
            profBirdTp = now;
        }
        emit(vc, m, cx - rpx, cy - rpy, cz - rpz).color(rb, gb, bb, a).endVertex();
        emit(vc, m, cx + rmx, cy + rmy, cz + rmz).color(rb, gb, bb, a).endVertex();
        emit(vc, m, cx + rpx, cy + rpy, cz + rpz).color(rt, gt, bt, a).endVertex();
        emit(vc, m, cx - rmx, cy - rmy, cz - rmz).color(rt, gt, bt, a).endVertex();
        if (profSample) {
            profCatNs[PC_SUBMIT] += System.nanoTime() - profBirdTp;
            profCatN[PC_SUBMIT]++;
        }
        if (profCreature) {
            frameQuadsCreature++;
        } else {
            frameQuadsBillboard++;
            if (profSample) profPathN[PP_BB]++;
        }
    }

    /** Fish assembled from body, tail, dorsal fin, side fin and an eye. */
    private static void fishModel(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                                  float brx, float bry, float brz, float bux, float buy, float buz,
                                  int r, int g, int b, int a, float time,
                                  float sx, float sy, float sz) {
        float s = 0.30F;
        float wag = (float) Math.sin(time * 6.0F + (x + z) * 0.5F) * 0.15F;
        int dr = r * 2 / 3, dg = g * 2 / 3, db = b * 2 / 3;
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, dr, dg, db, a * 3 / 4,
                new int[]{0b010, 0b111, 0b010}, 3, s, -1.15F + wag, 0.0F, sx, sy, sz); // tail
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, dr, dg, db, a * 2 / 3,
                new int[]{0b1, 0b1}, 1, s, 0.0F, 0.75F, sx, sy, sz);               // dorsal fin
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                new int[]{0b111, 0b111, 0b111}, 3, s, 0.0F, 0.0F, sx, sy, sz);     // body
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, dr, dg, db, a * 2 / 3,
                new int[]{0b1}, 1, s, 0.0F, -0.65F, sx, sy, sz);                   // side fin
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, 255, 255, 255, a,
                new int[]{0b1}, 1, s, 0.70F, 0.25F, sx, sy, sz);                   // eye
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, 20, 20, 20, a,
                new int[]{0b1}, 1, s * 0.5F, 0.70F, 0.25F, sx, sy, sz);            // pupil
    }

    /** Worm segment: soft round body with a band, plus eyes on the head. */
    private static void wormModel(VertexConsumer vc, Matrix4f m, int id, int x, int y, int z, int sn,
                                  float brx, float bry, float brz, float bux, float buy, float buz,
                                  int r, int g, int b, int a, float time,
                                  float sx, float sy, float sz) {
        float s = 0.30F;
        float pulse = 0.92F + 0.08F * (float) Math.sin(time * 4.0F + (x + y + z) * 0.7F);
        int rr = Math.min(255, (int) (r * pulse)), gg = Math.min(255, (int) (g * pulse)),
                bb = Math.min(255, (int) (b * pulse));
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, rr, gg, bb, a,
                new int[]{0b010, 0b111, 0b010}, 3, s, 0.0F, 0.0F, sx, sy, sz);       // body
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, rr * 3 / 4, gg * 3 / 4, bb * 3 / 4, a * 2 / 3,
                new int[]{0b1}, 1, s, 0.0F, 0.45F, sx, sy, sz);                       // segment band
        if (id == Voxels.WORM) {
            stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, 255, 255, 255, a,
                    new int[]{0b1}, 1, s * 0.5F, -0.35F, 0.45F, sx, sy, sz);          // left eye
            stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, 255, 255, 255, a,
                    new int[]{0b1}, 1, s * 0.5F, 0.35F, 0.45F, sx, sy, sz);           // right eye
        }
    }

    /** Ant segment: oval body with legs, plus antennae on the head. */
    private static void antModel(VertexConsumer vc, Matrix4f m, int id, int x, int y, int z, int sn,
                                 float brx, float bry, float brz, float bux, float buy, float buz,
                                 int r, int g, int b, int a, float time,
                                 float sx, float sy, float sz) {
        float s = 0.28F;
        float twitch = (float) Math.sin(time * 10.0F + x * 0.9F) * 0.05F;
        int lr = r * 2 / 3, lg = g * 2 / 3, lb = b * 2 / 3;
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, lr, lg, lb, a * 2 / 3,
                new int[]{0b111}, 3, s, 0.0F, -0.45F + twitch, sx, sy, sz);           // legs
        stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                new int[]{0b010, 0b111, 0b010}, 3, s, 0.0F, 0.0F, sx, sy, sz);       // body
        if (id == Voxels.ANT) {
            stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, lr, lg, lb, a * 3 / 4,
                    new int[]{0b1, 0b1}, 1, s * 0.5F, -0.30F, 0.55F, sx, sy, sz);    // antenna
            stamp(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, lr, lg, lb, a * 3 / 4,
                    new int[]{0b1, 0b1}, 1, s * 0.5F, 0.30F, 0.55F, sx, sy, sz);     // antenna
        }
    }

    /**
     * Stamps a tiny pixel bitmap in the camera plane: each set bit becomes one square quad.
     * Keeps the voxel aesthetic (blocky pixels) while the bitmap's silhouette stays rounded.
     */    private static void stamp(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                              float brx, float bry, float brz, float bux, float buy, float buz,
                              int r, int g, int b, int a,
                              int[] rows, int bits, float px, float offR, float offU,
                              float sx, float sy, float sz) {
        float half = px * 0.5F;
        for (int j = 0; j < rows.length; j++) {
            for (int i = 0; i < bits; i++) {
                if ((rows[j] & (1 << i)) == 0) continue;
                float u = (i - (bits - 1) * 0.5F) * px;
                float v = ((rows.length - 1) * 0.5F - j) * px;
                birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a,
                        offR + u, offU + v, half, half, sx, sy, sz);
            }
        }
    }

    /** True when the current field's pose matrix is a pure translation (the normal BER case). */
    private static boolean MAT_TRANSLATION;
    private static float MTX, MTY, MTZ;
    /** Field-constant billboard corner offsets used by {@link #birdQuadFast}. */
    private static float F_RPX, F_RPY, F_RPZ, F_RMX, F_RMY, F_RMZ;

    /** Detects a translation-only pose once per field so emit() can skip the 3x3 multiply. */
    private static void prepareEmit(Matrix4f m) {
        MAT_TRANSLATION = m.m00() == 1.0F && m.m01() == 0.0F && m.m02() == 0.0F
                && m.m10() == 0.0F && m.m11() == 1.0F && m.m12() == 0.0F
                && m.m20() == 0.0F && m.m21() == 0.0F && m.m22() == 1.0F;
        if (MAT_TRANSLATION) {
            MTX = m.m30();
            MTY = m.m31();
            MTZ = m.m32();
        }
    }

    /** vc.vertex(m, x, y, z) without vanilla's per-vertex {@code new Vector4f} allocation. */
    private static VertexConsumer emit(VertexConsumer vc, Matrix4f m, float x, float y, float z) {
        // Translation-only pose: three adds instead of nine multiplies per vertex.
        if (MAT_TRANSLATION) return vc.vertex(x + MTX, y + MTY, z + MTZ);
        return vc.vertex(
                m.m00() * x + m.m10() * y + m.m20() * z + m.m30(),
                m.m01() * x + m.m11() * y + m.m21() * z + m.m31(),
                m.m02() * x + m.m12() * y + m.m22() * z + m.m32());
    }

    /** A fading ribbon behind a moving voxel, stretched along its velocity. */
    private static void trail(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                              float brx, float bry, float brz, float bux, float buy, float buz,
                              int r, int g, int b, int a, float scale,
                              float velX, float velY, float velZ, float len,
                              float sx, float sy, float sz) {
        float vl = (float) Math.sqrt(velX * velX + velY * velY + velZ * velZ);
        if (vl < 1.0E-4F) return;
        float wx = FRAME_WX, wy = FRAME_WY, wz = FRAME_WZ;
        float c0 = FRAME_C0;
        float cx = 0.5F + ((x + 0.5F) - c0) * wx;
        float cy = 0.5F + ((y + 0.5F) - c0) * wy;
        float cz = 0.5F + ((z + 0.5F) - c0) * wz;
        float dx = velX / vl, dy = velY / vl, dz = velZ / vl;
        float ex = cx - dx * len * wx, ey = cy - dy * len * wy, ez = cz - dz * len * wz;
        float w = Math.max(0.05F, scale) * 0.45F;
        float rx = brx * w, ry = bry * w, rz = brz * w;
        emit(vc, m, cx - rx, cy - ry, cz - rz).color(r, g, b, a).endVertex();
        emit(vc, m, cx + rx, cy + ry, cz + rz).color(r, g, b, a).endVertex();
        emit(vc, m, ex + rx, ey + ry, ez + rz).color(r, g, b, 0).endVertex();
        emit(vc, m, ex - rx, ey - ry, ez - rz).color(r, g, b, 0).endVertex();
        // Reverse winding too: the quad is drawn with culling on, so one orientation is always visible.
        emit(vc, m, ex - rx, ey - ry, ez - rz).color(r, g, b, 0).endVertex();
        emit(vc, m, ex + rx, ey + ry, ez + rz).color(r, g, b, 0).endVertex();
        emit(vc, m, cx + rx, cy + ry, cz + rz).color(r, g, b, a).endVertex();
        emit(vc, m, cx - rx, cy - ry, cz - rz).color(r, g, b, a).endVertex();
    }

    /** One square billboard offset along the view axis (used by the 3D bloom orb). */
    private static void orbQuad(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                                float brx, float bry, float brz, float bux, float buy, float buz,
                                int r, int g, int b, int a, float half, float offF,
                                float sx, float sy, float sz) {
        float wx = FRAME_WX, wy = FRAME_WY, wz = FRAME_WZ;
        float c0 = FRAME_C0;
        float cx = 0.5F + ((x + 0.5F) - c0) * wx + FORWARD.x * (offF + DEPTH_PUSH);
        float cy = 0.5F + ((y + 0.5F) - c0) * wy + FORWARD.y * (offF + DEPTH_PUSH);
        float cz = 0.5F + ((z + 0.5F) - c0) * wz + FORWARD.z * (offF + DEPTH_PUSH);
        float rx = brx * half, ry = bry * half, rz = brz * half;
        float ux = bux * half, uy = buy * half, uz = buz * half;
        emit(vc, m, cx - rx - ux, cy - ry - uy, cz - rz - uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx + rx - ux, cy + ry - uy, cz + rz - uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx + rx + ux, cy + ry + uy, cz + rz + uz).color(r, g, b, a).endVertex();
        emit(vc, m, cx - rx + ux, cy - ry + uy, cz - rz + uz).color(r, g, b, a).endVertex();
    }

    /**
     * Soft halo around one glowing voxel, sized relative to the pixel itself so tiny liquid specks
     * don't bloom huge and solid pixels still bleed past their edge. One quad keeps the vertex
     * budget sane; the star flare below is opt-in per element.
     */
    private static void halo(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                             float brx, float bry, float brz, float bux, float buy, float buz,
                             int r, int g, int b, float scale, float drop,
                             float sx, float sy, float sz) {
        frameQuadsBloom++;
        // Every quad this halo emits is nudged slightly toward the camera (z-fight guard).
        DEPTH_PUSH = -0.05F;
        int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        // Per-voxel jitter keeps neighbouring halos from lining up into one smooth egg.
        float jitter = 0.80F + ((h >>> 8) & 255) / 255.0F * 0.50F;
        float hs = scale * (1.05F + 0.45F * Math.min(1.0F, scale)) * haloSize() * jitter * 0.45F;
        int a = Math.max(16, (int) (haloAlpha() * jitter));
        if (ClientSimState.bloom3D) {
            // Pseudo-3D orb: billboards stacked along the view axis, each sized by a sphere
            // profile, so their union reads as a glowing ball instead of a flat disc.
            int layers = 7;
            for (int l = 0; l < layers; l++) {
                float f = (l / (float) (layers - 1)) * 2.0F - 1.0F;
                float rad = (float) Math.sqrt(Math.max(0.03F, 1.0F - f * f));
                int al = Math.max(6, (int) (a * (0.20F + 0.55F * rad)));
                orbQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, al,
                        hs * rad, f * hs * 0.9F, sx, sy, sz);
            }
            DEPTH_PUSH = 0.0F;
            return;
        }
        // Round-ish puff: overlapping squares at evenly spaced angles. More bloom level, more
        // squares: 3 on LOW, 4 on MEDIUM, 5 on HIGH.
        int squares = Math.max(3, Math.min(5, fsBloomLevel + 2));
        for (int k = 0; k < squares; k++) {
            float ang = (float) (Math.PI * 0.5D * k / squares);
            float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
            float rx = brx * cos + bux * sin, ry = bry * cos + buy * sin, rz = brz * cos + buz * sin;
            float ux = bux * cos - brx * sin, uy = buy * cos - bry * sin, uz = buz * cos - brz * sin;
            pixel(vc, m, x, y, z, sn, rx, ry, rz, ux, uy, uz, r, g, b,
                    Math.max(10, a * 2 / squares),
                    hs * (k == 0 ? 1.0F : 0.92F), drop, sx, sy, sz);
        }
        // Soft core.
        pixel(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a / 2,
                hs * 0.55F, drop, sx, sy, sz);
        // Two hashed specks on the rim: noisy, non-square edges.
        float ang = ((h & 1023) / 1023.0F) * 6.28318F;
        float ca = (float) Math.cos(ang), sa = (float) Math.sin(ang);
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a / 2,
                ca * hs * 1.00F, sa * hs * 1.00F, hs * 0.20F, hs * 0.20F, sx, sy, sz);
        birdQuad(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, a / 3,
                -sa * hs * 0.80F, ca * hs * 0.80F, hs * 0.15F, hs * 0.15F, sx, sy, sz);
        DEPTH_PUSH = 0.0F;
    }

    /**
     * True when at least two face-neighbours are themselves glowing: this voxel sits inside (or
     * on the rim of) a glowing mass whose neighbours already emit overlapping halos, so its own
     * halo adds fill rate but no visible light. Isolated glowing voxels always keep theirs.
     */
    private static boolean buriedGlow(short[] cells, float[] temps, int sn, int x, int y, int z) {
        int glow = 0;
        for (int d = 0; d < 6; d++) {
            int nx = x + VoxelSim.DX[d], ny = y + VoxelSim.DY[d], nz = z + VoxelSim.DZ[d];
            if (nx < 0 || nx >= sn || ny < 0 || ny >= sn || nz < 0 || nz >= sn) continue;
            int ni = nx + sn * (ny + sn * nz);
            if (isBloomVoxel(cells[ni], temps[ni]) && ++glow >= 2) return true;
        }
        return false;
    }

    /**
     * One linear-glide step: move {@code off} toward zero by {@code rate * dtMs} (rate is the
     * signed applied-delta/period set at fold time), stopping exactly at zero - never past it.
     */
    private static float glideStep(float off, float rate, float dtMs) {
        if (off == 0.0F || rate == 0.0F) return off;
        float step = rate * dtMs;
        float n = off - step;
        if ((off > 0.0F) != (n > 0.0F) || n == 0.0F) return 0.0F;
        return n;
    }

    /**
     * Quantized colour-input key for one slot: temperature in sync buckets (16Â°C),
     * pressure in 5-unit steps (matching VoxelColors' own quantization), life in
     * 8-unit age buckets, speed in 0.5 steps, plus the slot tint. OR-ed with 1 so the
     * zero-initialized array never reads as a hit. Identical inputs => identical
     * fastColor result for non-time-animated voxels.
     */
    static int colorKeyOf(VoxelBlockEntity be, int i, float speed, int tint) {
        int tempQ = Math.max(0, Math.min(255, Math.round((be.t[i] + 50.0F) / 16.0F)));
        int pressQ = Math.round(be.press[i] / 5.0F) + 64;
        int lifeQ = (be.life[i] & 0xFF) >> 3;
        int speedQ = Math.min(15, (int) (speed * 2.0F));
        return ((tempQ << 16) ^ (pressQ << 8) ^ (lifeQ << 4) ^ speedQ ^ (tint * 31)) | 1;
    }

    /** Halo fill-rate falls off with distance: bloom reads as light, not area, far away. */
    private static float haloDistFade(double cx, double cy, double cz, double camX, double camY, double camZ) {
        double dx = cx - camX, dy = cy - camY, dz = cz - camZ;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return (float) Math.max(0.35D, Math.min(1.0D, 1.0D - (dist - 16.0D) / 64.0D));
    }

    /** Bloom core lift for the current LOW/MED/HIGH setting. */
    private static int bloomLift() {
        return switch (fsBloomLevel) {
            case 1 -> 90;
            case 2 -> 120;
            case 3 -> 150;
            default -> 0;
        };
    }

    private static float haloSize() {
        return switch (fsBloomLevel) {
            case 1 -> 1.15F;
            case 3 -> 1.50F;
            default -> 1.30F;
        };
    }

    private static int haloAlpha() {
        return switch (fsBloomLevel) {
            case 1 -> 60;
            case 3 -> 90;
            default -> 75;
        };
    }

    /**
     * Four-point star for the brightest elements: a short bright cross plus a long faint one, all
     * in the voxel's own colour, layered on top of the normal halo.
     */
    private static void flare(VertexConsumer vc, Matrix4f m, int x, int y, int z, int sn,
                              float brx, float bry, float brz, float bux, float buy, float buz,
                              int r, int g, int b, float scale, float drop,
                              float sx, float sy, float sz) {
        pixelAniso(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, 64,
                scale * 1.6F, scale * 0.275F, drop, sx, sy, sz);
        pixelAniso(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, 64,
                scale * 0.275F, scale * 1.6F, drop, sx, sy, sz);
        pixelAniso(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, 20,
                scale * 2.6F, scale * 0.16F, drop, sx, sy, sz);
        pixelAniso(vc, m, x, y, z, sn, brx, bry, brz, bux, buy, buz, r, g, b, 20,
                scale * 0.16F, scale * 2.6F, drop, sx, sy, sz);
    }

    /**
     * Only fully enclosed matter is skipped. Water above water, gases, and voxel glass are all
     * transparent, so stacked liquids viewed through a glass wall keep every pixel instead of opening
     * a hole in the middle of the stack.
     */
    private static boolean surroundedByOpaque(short[] c, int sn, int x, int y, int z) {
        return opaqueAt(c, sn, x - 1, y, z) && opaqueAt(c, sn, x + 1, y, z)
                && opaqueAt(c, sn, x, y - 1, z) && opaqueAt(c, sn, x, y + 1, z)
                && opaqueAt(c, sn, x, y, z - 1) && opaqueAt(c, sn, x, y, z + 1);
    }

    /**
     * A liquid or gas pixel with all 26 neighbours identical is invisible from every angle.
     * Six faces used to be enough, but billboards are smaller than their cells, so an edge voxel
     * surrounded only on the six faces can still be seen through the corner gaps at grazing
     * angles - which drew as dotted rows on blobs near the horizon. Removing only true interiors
     * is what lets a flooded house draw just its surface instead of a million quads.
     */
    private static boolean surroundedBySame(short[] c, int sn, int x, int y, int z, int id) {
        Voxels.K kind = Voxels.kind(id);
        if (kind != Voxels.K.LIQUID && kind != Voxels.K.GAS) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (!sameAt(c, sn, x + dx, y + dy, z + dz, id)) return false;
                }
            }
        }
        return true;
    }

    private static boolean sameAt(short[] c, int sn, int x, int y, int z, int id) {
        if (x < 0 || x >= sn || y < 0 || y >= sn || z < 0 || z >= sn) return false;
        return c[x + sn * (y + sn * z)] == id;
    }

    private static boolean opaqueAt(short[] c, int sn, int x, int y, int z) {
        if (x < 0 || x >= sn || y < 0 || y >= sn || z < 0 || z >= sn) return false;
        int id = c[x + sn * (y + sn * z)];
        if (id == 0 || id == Voxels.INVISIBLE) return false;
        Voxels.K kind = Voxels.kind(id);
        return kind == Voxels.K.STATIC && id != Voxels.GLASS && id != Voxels.DRY_ICE;
    }
}
