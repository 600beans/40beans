package com.powdercraft.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.powdercraft.PowderConfig;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.Voxels;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Experimental GPU-instanced billboard prototype, behind {@code renderInstanced} (default 0).
 *
 * <p>One shared quad + a per-field instance buffer (position, bottom colour, top colour).
 * Instance buffers are re-uploaded only when the field's shape/colour version changes.
 * Every GL state touched is saved and restored; any GL error permanently disables the path
 * for the session and falls back to the legacy renderer. A native driver crash cannot be
 * caught - that is why this is opt-in and off by default.</p>
 */
final class InstancedBillboards {
    private static boolean initTried;
    private static boolean failed;
    private static boolean ready;
    private static int program = -1, vao = -1, quadVbo = -1;
    private static int uProj = -1, uPose = -1, uRight = -1, uUp = -1, uOffScale = -1, uFracScale = -1,
            uTime = -1;
    private static ByteBuffer scratch;

    /**
     * 14-vertex unit cube triangle strip. Each of the 12 consecutive triangles is exactly
     * half of one cube face and each face is covered by two complementary halves, so the
     * 12 triangles tile the whole cube surface with no gaps or rogue interior triangles.
     */
    static final float[] CUBE_STRIP = {
            -1F,  1F,  1F,   1F,  1F,  1F,  -1F, -1F,  1F,   1F, -1F,  1F,
             1F, -1F, -1F,   1F,  1F,  1F,   1F,  1F, -1F,  -1F,  1F,  1F,
            -1F,  1F, -1F,  -1F, -1F,  1F,  -1F, -1F, -1F,   1F, -1F, -1F,
            -1F,  1F, -1F,   1F,  1F, -1F
    };

    private InstancedBillboards() {}

    static boolean usable() {
        return PowderConfig.RENDER_INSTANCED.get() == 1;
    }

    /** True after a permanent GL failure - the legacy renderer must take over. */
    static boolean failed() {
        return failed;
    }

    private static String read(String name) throws IOException {
        try (InputStream in = Minecraft.getInstance().getResourceManager()
                .open(new ResourceLocation("powdercraft", "shaders/" + name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int compile(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    static boolean ensureInit() {
        if (ready) return true;
        if (failed || initTried) return false;
        initTried = true;
        try {
            var caps = GL.getCapabilities();
            // Instancing and attribute divisors must both exist (GL 3.3 core).
            if (!caps.OpenGL33) { failed = true; return false; }
            int vs = compile(GL20.GL_VERTEX_SHADER, read("instanced_billboard.vsh"));
            int fs = compile(GL20.GL_FRAGMENT_SHADER, read("instanced_billboard.fsh"));
            if (vs == 0 || fs == 0) { failed = true; return false; }
            program = GL20.glCreateProgram();
            GL20.glAttachShader(program, vs);
            GL20.glAttachShader(program, fs);
            GL20.glBindAttribLocation(program, 0, "aCorner");
            GL20.glBindAttribLocation(program, 1, "aPos");
            GL20.glBindAttribLocation(program, 2, "aColBot");
            GL20.glBindAttribLocation(program, 3, "aColTop");
            GL20.glBindAttribLocation(program, 4, "aScale");
            GL20.glBindAttribLocation(program, 5, "aOffset");
            GL20.glBindAttribLocation(program, 6, "aFrac");
            GL20.glBindAttribLocation(program, 7, "aFlags");
            GL20.glBindAttribLocation(program, 8, "aStretch");
            GL20.glLinkProgram(program);
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) { failed = true; return false; }
            uProj = GL20.glGetUniformLocation(program, "uProj");
            uPose = GL20.glGetUniformLocation(program, "uPose");
            uRight = GL20.glGetUniformLocation(program, "uRight");
            uUp = GL20.glGetUniformLocation(program, "uUp");
            uOffScale = GL20.glGetUniformLocation(program, "uOffScale");
            uFracScale = GL20.glGetUniformLocation(program, "uFracScale");
            uTime = GL20.glGetUniformLocation(program, "uTime");
            vao = GL30.glGenVertexArrays();
            quadVbo = GL15.glGenBuffers();
            int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int prevBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer q = stack.floats(CUBE_STRIP);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, q, GL15.GL_STATIC_DRAW);
            }
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 12, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glEnableVertexAttribArray(2);
            GL20.glEnableVertexAttribArray(3);
            GL20.glEnableVertexAttribArray(4);
            GL20.glEnableVertexAttribArray(5);
            GL20.glEnableVertexAttribArray(6);
            GL20.glEnableVertexAttribArray(7);
            GL20.glEnableVertexAttribArray(8);
            GL33.glVertexAttribDivisor(1, 1);
            GL33.glVertexAttribDivisor(2, 1);
            GL33.glVertexAttribDivisor(3, 1);
            GL33.glVertexAttribDivisor(4, 1);
            GL33.glVertexAttribDivisor(5, 1);
            GL33.glVertexAttribDivisor(6, 1);
            GL33.glVertexAttribDivisor(7, 1);
            GL33.glVertexAttribDivisor(8, 1);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, prevBuf);
            GlStateManager._glBindVertexArray(prevVao);
            if (GL11.glGetError() != 0) { failed = true; return false; }
            ready = true;
        } catch (Throwable t) {
            failed = true;
        }
        return ready;
    }

    /** One enqueued field draw; pooled so batching allocates nothing per frame. */
    private static final class Entry {
        VoxelRenderer.Cached cache;
        VoxelBlockEntity be;
        final Matrix4f pose = new Matrix4f();
        float brx, bry, brz, bux, buy, buz;
        float secondaryScale, secondaryDrop;
        boolean applyOff;
        float offScaleX, offScaleY, offScaleZ, fracScale;
        float time;
    }

    private static final int MAX_BATCH = 1024;
    private static final Entry[] batchPool = new Entry[MAX_BATCH];
    private static int batchCount;
    /** Instanced draw calls issued this frame (one per batched field). */
    public static int frameDrawCalls;
    /** GL state queries performed this frame (once per batch, not per field). */
    public static int frameStateQueries;

    /**
     * Enqueues one field for the batched instanced pass. Dynamic colours are refreshed here
     * at the exact legacy timing so the batch only does GL work. Returns false when the field
     * must use the legacy path.
     */
    static boolean drawField(VoxelRenderer.Cached cache, VoxelBlockEntity be, Matrix4f pose,
                             float brx, float bry, float brz, float bux, float buy, float buz,
                             float secondaryScale, float secondaryDrop,
                             boolean applyOff, float offScaleX, float offScaleY, float offScaleZ, float fracScale,
                             int sn2, float time, boolean dynTick, boolean wellTick, float wellTime) {
        if (!usable()) { VoxelRenderer.instStatus = 0; return false; }
        if (!ensureInit()) { VoxelRenderer.instStatus = 1; return false; }
        int count = cache.visible.length;
        int total = count + cache.small.length;
        if (total == 0) { VoxelRenderer.instStatus = 2; return false; }
        if (cache.dynSlots != null && cache.dynSlots.length > 0 && (dynTick || wellTick)) {
            updateDynamicColors(be, cache, sn2, time, dynTick, wellTick, wellTime);
        }
        if (batchCount >= MAX_BATCH) flush();
        Entry e = batchPool[batchCount];
        if (e == null) { e = new Entry(); batchPool[batchCount] = e; }
        e.cache = cache;
        e.be = be;
        e.pose.set(pose);
        e.brx = brx; e.bry = bry; e.brz = brz; e.bux = bux; e.buy = buy; e.buz = buz;
        e.secondaryScale = secondaryScale; e.secondaryDrop = secondaryDrop;
        e.applyOff = applyOff;
        e.offScaleX = offScaleX; e.offScaleY = offScaleY; e.offScaleZ = offScaleZ; e.fracScale = fracScale;
        e.time = time;
        batchCount++;
        return true;
    }

    /** Drops any enqueued fields (one stale frame is safer than drawing with a new projection). */
    static void discard() {
        batchCount = 0;
    }

    /**
     * Draws every enqueued field in one GL state scope: the state queries and the program /
     * VAO / blend / depth setup happen once per batch instead of once per field. Called from
     * the render-stage hook after the block-entity pass (and after the mirror pass).
     */
    static void flush() {
        if (batchCount == 0) return;
        if (!ensureInit()) { batchCount = 0; return; }
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int dstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        frameStateQueries += 11;
        try {
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._glUseProgram(program);
            GlStateManager._disableBlend();
            GlStateManager._enableDepthTest();
            GlStateManager._depthMask(true);
            GlStateManager._disableCull();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer fb = stack.mallocFloat(16);
                RenderSystem.getProjectionMatrix().get(fb);
                GL20.glUniformMatrix4fv(uProj, false, fb);
            }
            for (int b = 0; b < batchCount; b++) drawOne(batchPool[b]);
            if (GL11.glGetError() != 0) failed = true;
        } finally {
            GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcA, dstA);
            if (!blend) GlStateManager._disableBlend();
            if (!depth) GlStateManager._disableDepthTest();
            if (cull) GlStateManager._enableCull();
            GlStateManager._depthMask(depthMask);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, prevBuf);
            GlStateManager._glBindVertexArray(prevVao);
            GlStateManager._glUseProgram(prevProgram);
            batchCount = 0;
        }
    }

    /** Uploads and issues one field's instanced draw inside an active batch state scope. */
    private static void drawOne(Entry e) {
        VoxelRenderer.Cached cache = e.cache;
        VoxelBlockEntity be = e.be;
        int count = cache.visible.length;
        if (cache.instVbo < 0) { cache.instVbo = GL15.glGenBuffers(); cache.instShape = -1; }
        if (cache.instColorVbo < 0) { cache.instColorVbo = GL15.glGenBuffers(); cache.instColorStamp = -1; }
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cache.instVbo);
        int tex = com.powdercraft.PowderConfig.INSTANCED_TEXTURE.get();
        // Stretch is render-only and only while the field is actually moving with liquid present.
        // Settled fields take the original representation, preserving the improved pool look.
        boolean moving = be.renderMoving && cache.hasLiquid;
        VoxelBlockEntity[] nbs = moving ? neighbourFields(be) : null;
        long nbSig = moving ? neighbourSignature(nbs) : 0L;
        if (cache.instShape != cache.shape || cache.instColor != cache.color || cache.instTex != tex
                || cache.instMoving != moving || cache.instNbSig != nbSig) {
            if (!uploadStatic(cache, be, count, e.secondaryScale, e.secondaryDrop, moving, nbs)) {
                VoxelRenderer.instStatus = 3;
                return;
            }
            cache.instShape = cache.shape;
            cache.instColor = cache.color;
            cache.instTex = tex;
            cache.instMoving = moving;
            cache.instNbSig = nbSig;
            cache.instColorStamp = -1;
            cache.instDynHash = 0L;      // instance order may have changed: offsets must re-upload
            cache.instMotionStamp = -1; // force a motion rescan against the new order
            cache.instDynHasData = false;
        }
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, 24, 0L);
        GL20.glVertexAttribPointer(4, 1, GL11.GL_FLOAT, false, 24, 12L);
        GL20.glVertexAttribPointer(7, 1, GL11.GL_FLOAT, false, 24, 16L);
        GL20.glVertexAttribPointer(8, 1, GL11.GL_FLOAT, false, 24, 20L);
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cache.instColorVbo);
        if (cache.instColorStamp != cache.instColorGen) {
            if (!uploadColors(cache, be)) { VoxelRenderer.instStatus = 3; return; }
            cache.instColorStamp = cache.instColorGen;
        }
        GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, 8, 0L);
        GL20.glVertexAttribPointer(3, 4, GL11.GL_UNSIGNED_BYTE, true, 8, 4L);
        if (uploadOffsetsIfAny(cache, be, e.applyOff)) {
            GL20.glVertexAttribPointer(5, 3, GL11.GL_FLOAT, false, 16, 0L);
            GL20.glVertexAttribPointer(6, 1, GL11.GL_FLOAT, false, 16, 12L);
            GL20.glEnableVertexAttribArray(5);
            GL20.glEnableVertexAttribArray(6);
        } else {
            GL20.glDisableVertexAttribArray(5);
            GL20.glDisableVertexAttribArray(6);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer fb = stack.mallocFloat(16);
            e.pose.get(fb);
            GL20.glUniformMatrix4fv(uPose, false, fb);
            GL20.glUniform3f(uRight, e.brx, e.bry, e.brz);
            GL20.glUniform3f(uUp, e.bux, e.buy, e.buz);
            GL20.glUniform3f(uOffScale, e.offScaleX, e.offScaleY, e.offScaleZ);
            GL20.glUniform1f(uFracScale, e.fracScale);
            GL20.glUniform1f(uTime, e.time);
        }
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 14, cache.instCount);
        frameDrawCalls++;
    }

    /** Scratch flags marking shell slots during upload (render thread only). */
    private static byte[] shellFlags;
    private static ByteBuffer colorScratch;
    private static ByteBuffer dynScratch;
    /** Slice-to-lobe scratch: per-slot target positions and bounded 2D grouping state. */
    private static float[] lobePos;
    private static int[] lobeSlotOfCell;
    private static int[] lobeVisited;
    private static int[] lobeQueue;
    private static long[] lobeSources;
    private static byte[] lobeClass;
    private static byte[] lobeDropped;
    private static byte[] lobeDropSlot;
    /** Per-slot coherent movement descriptor: active lobe slots share one patch remainder. */
    private static byte[] lobeMoveActive;
    private static float[] lobeMoveY;
    private static int lobeGen;
    /** Chain link: nearest compatible patch above each patch (-1 = none / chain head). */
    private static int[] chainAbove;
    /** Slice-to-lobe patch descriptors: one per horizontal liquid patch (render thread only). */
    private static int[] patchY, patchId, patchNs, patchMinX, patchMaxX, patchMinZ, patchMaxZ;
    private static float[] patchCx, patchCz, patchRx, patchRz, patchRy, patchAvgVy, patchAvgFrac;
    private static int[] patchStart, patchCells; // concatenated sorted cell keys, per patch
    private static int patchCount;
    private static final int MAX_PATCHES = 1024;

    /**
     * Builds the static geometry stream (position, half-extent scale, animation flag, gravity
     * stretch; 24 bytes each) and the cached instance order. For a moving liquid field the
     * internal vertical gaps are found in one linear column pass and existing surface instances
     * are stretched along gravity to bridge them - no extra instances, no donor matching.
     * Every other field keeps the original order and unit stretch.
     */
    private static boolean uploadStatic(VoxelRenderer.Cached cache, VoxelBlockEntity be,
                                        int count, float secondaryScale, float secondaryDrop,
                                        boolean moving, VoxelBlockEntity[] neighbours) {
        int smallCount = cache.small.length;
        int total = count + smallCount;
        int need = total * 24;
        if (scratch == null || scratch.capacity() < need) {
            scratch = ByteBuffer.allocateDirect(Math.max(need, 1 << 16)).order(ByteOrder.nativeOrder());
        }
        if (cache.instOrder == null || cache.instOrder.length != total) cache.instOrder = new int[total];
        if (shellFlags == null || shellFlags.length < count) shellFlags = new byte[count];
        if (neighbours == null) neighbours = neighbourFields(be);
        scratch.clear(); // reuse: the previous upload left limit at its old write position
        for (int j = 0; j < count; j++) {
            shellFlags[j] = (byte) (exposed(be, cache.visible[j], neighbours) ? 1 : 0);
        }
        // Slice-to-lobe geometry is derived from occupancy + movement and cached with this rebuild.
        boolean lobes = moving && be.simN() == 16;
        if (lobes) {
            try {
                computeLobes(cache, be, neighbours, count);
            } catch (Throwable t) {
                lobes = false; // reconstruction failed: keep the original rendering list
            }
        }
        int w = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int j = 0; j < count; j++) {
                if ((shellFlags[j] == 1) != (pass == 0)) continue;
                if (lobes && lobeDropSlot[j] != 0) continue; // compact: donor not drawn
                cache.instOrder[w++] = j;
                int cell = cache.visible[j];
                scratch.putFloat(lobes ? lobePos[j * 3] : cache.centers[j * 3]);
                scratch.putFloat(lobes ? lobePos[j * 3 + 1] : cache.centers[j * 3 + 1]);
                scratch.putFloat(lobes ? lobePos[j * 3 + 2] : cache.centers[j * 3 + 2]);
                scratch.putFloat(1.0F);
                scratch.putFloat(animFlags(be, cell, cache.ids[j], neighbours));
                scratch.putFloat(1.0F);
            }
        }
        int sn = be.simN();
        for (int j = 0; j < smallCount; j++) {
            cache.instOrder[w++] = count + j;
            int cell = cache.small[j];
            int id = cache.smallIds[j];
            float secScale = secondaryScale;
            if (id == Voxels.DUSTY || id == Voxels.GLOW_MOTE) secScale *= 0.45F;
            else if (id == Voxels.FISH) secScale *= 1.6F;
            int lx = cell % sn, ly = (cell / sn) % sn, lz = cell / (sn * sn);
            scratch.putFloat(0.5F + ((lx + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WX);
            scratch.putFloat(0.5F + ((ly + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WY
                    - secondaryDrop * VoxelRenderer.FRAME_WY);
            scratch.putFloat(0.5F + ((lz + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WZ);
            scratch.putFloat(secScale);
            scratch.putFloat(0.0F);
            scratch.putFloat(1.0F);
        }
        cache.instCount = w;
        scratch.flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, scratch, GL15.GL_DYNAMIC_DRAW);
        return GL11.glGetError() == 0;
    }

    /** Opaque, ordinary liquids may take part in the moving-surface stretch. */
    private static boolean isReconstructableLiquid(int id) {
        if (id <= 0 || Voxels.kind(id) != Voxels.K.LIQUID) return false;
        if (id == Voxels.GRAVITY || id == Voxels.REFLECTION_GEL) return false;
        return !Voxels.isGel(id);
    }

    /**
     * Occupancy read for gap detection: local cell, the cached neighbour field across one face,
     * 0 for empty, -2 when the neighbour is unavailable (never treated as empty).
     */
    private static int cellAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int x, int y, int z) {
        int sn = be.simN();
        if (x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn) return be.c[x + sn * (y + sn * z)];
        if (sn != 16) return -2;
        int d = -1, out = 0;
        if (x < 0) { d = 1; out++; } else if (x >= sn) { d = 0; out++; }
        if (y < 0) { d = 3; out++; } else if (y >= sn) { d = 2; out++; }
        if (z < 0) { d = 5; out++; } else if (z >= sn) { d = 4; out++; }
        if (out != 1 || d < 0) return -2; // edge/corner across two fields: unknown
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != sn) return -2;
        return nv.c[(x & 15) + 16 * ((y & 15) + 16 * (z & 15))];
    }

    /** Longest patch (in voxels) the bounded cross-field grouping will walk. */
    private static final int MAX_PATCH = 4096;

    /**
     * Slice-to-lobe pass, run once per instance-cache rebuild. For every horizontal Y plane the
     * liquid cells of one material are grouped into 2D connected patches over this field plus its
     * four horizontal neighbours (bounded, read-only). Each patch gets one cached descriptor;
     * neighbouring compatible slices share one continuous ellipsoid envelope so the formation
     * reads as one irregular blob, not a stack of independent balls. Linear in visited cells:
     * no pairwise matching, no per-frame work, no object allocation.
     */
    private static void computeLobes(VoxelRenderer.Cached cache, VoxelBlockEntity be,
                                     VoxelBlockEntity[] nbs, int count) {
        if (lobePos == null) {
            lobePos = new float[4096 * 3];
            lobeSlotOfCell = new int[4096];
            lobeVisited = new int[48 * 48];
            lobeQueue = new int[MAX_PATCH];
            lobeSources = new long[MAX_PATCH];
            lobeClass = new byte[MAX_PATCH];
            lobeDropped = new byte[MAX_PATCH];
            lobeDropSlot = new byte[4096];
            lobeMoveActive = new byte[4096];
            lobeMoveY = new float[4096];
            patchY = new int[MAX_PATCHES];
            patchId = new int[MAX_PATCHES];
            patchNs = new int[MAX_PATCHES];
            patchMinX = new int[MAX_PATCHES];
            patchMaxX = new int[MAX_PATCHES];
            patchMinZ = new int[MAX_PATCHES];
            patchMaxZ = new int[MAX_PATCHES];
            patchCx = new float[MAX_PATCHES];
            patchCz = new float[MAX_PATCHES];
            patchRx = new float[MAX_PATCHES];
            patchRz = new float[MAX_PATCHES];
            patchRy = new float[MAX_PATCHES];
            patchAvgVy = new float[MAX_PATCHES];
            patchAvgFrac = new float[MAX_PATCHES];
            patchStart = new int[MAX_PATCHES];
            patchCells = new int[4096];
        }
        for (int j = 0; j < count; j++) {
            lobePos[j * 3] = cache.centers[j * 3];
            lobePos[j * 3 + 1] = cache.centers[j * 3 + 1];
            lobePos[j * 3 + 2] = cache.centers[j * 3 + 2];
            lobeMoveActive[j] = 0;
            lobeMoveY[j] = 0.0F;
        }
        java.util.Arrays.fill(lobeDropSlot, (byte) 0);
        java.util.Arrays.fill(lobeSlotOfCell, -1);
        for (int j = 0; j < count; j++) lobeSlotOfCell[cache.visible[j]] = j;

        patchCount = 0;
        int cellWrite = 0;
        for (int y = 0; y < 16; y++) {
            int planeGen = ++lobeGen;
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int id = be.c[x + 16 * (y + 16 * z)];
                    if (!isReconstructableLiquid(id)) continue;
                    if (lobeVisited[lobeKey(x, z)] == planeGen) continue;
                    if (patchCount >= MAX_PATCHES) continue; // too many patches: keep original rendering
                    if (!buildPatchDescriptor(cache, be, nbs, y, x, z, id, planeGen, cellWrite)) continue;
                    // Descriptor appended by buildPatchDescriptor; cellWrite advanced past its cells.
                    int ns = patchNs[patchCount - 1];
                    cellWrite = patchStart[patchCount - 1] + ns;
                }
            }
        }
        // Chain building: link each patch to the nearest compatible patch above within a bounded
        // gap, so empty Y levels between occupied slices are bridged into one continuous chain.
        if (chainAbove == null) chainAbove = new int[MAX_PATCHES];
        for (int p = 0; p < patchCount; p++) chainAbove[p] = -1;
        // Bucket patches by Y for fast upward lookup.
        int[] patchByYHead = new int[16];
        int[] patchByYNext = new int[patchCount];
        java.util.Arrays.fill(patchByYHead, -1);
        for (int p = patchCount - 1; p >= 0; p--) {
            int y = patchY[p];
            patchByYNext[p] = patchByYHead[y];
            patchByYHead[y] = p;
        }
        final int maxGap = 6;
        for (int p = 0; p < patchCount; p++) {
            int py = patchY[p];
            int bestQ = -1;
            for (int dy = 1; dy <= maxGap && py + dy <= 15; dy++) {
                for (int q = patchByYHead[py + dy]; q != -1; q = patchByYNext[q]) {
                    if (patchId[q] != patchId[p]) continue;
                    if (!horizontallyClose(p, q)) continue;
                    if (!movementCompatible(p, q)) continue;
                    if (!clearVerticalColumn(be, nbs, p, q)) continue;
                    bestQ = q;
                    break; // nearest compatible slice above
                }
                if (bestQ != -1) break;
            }
            chainAbove[p] = bestQ;
        }
        // Link-based vertical radius: linked slices must overlap enough to cover their
        // centre-to-centre separation with a meaningful margin, closing gaps after long falls.
        for (int p = 0; p < patchCount; p++) {
            int q = chainAbove[p];
            if (q == -1) continue;
            int gap = patchY[q] - patchY[p];
            float need = 0.7F * gap + 0.8F;
            patchRy[p] = Math.min(4.0F, Math.max(patchRy[p], need));
            patchRy[q] = Math.min(4.0F, Math.max(patchRy[q], need));
        }
        // Third pass: render each chain as one continuous 3D envelope, redistributing all
        // surviving instances across the full chain so there are no shelves or gaps between
        // slices. Only chain heads (patches no other patch points to) are entry points.
        for (int p = 0; p < patchCount; p++) {
            boolean isChainHead = true;
            for (int q = 0; q < patchCount; q++) {
                if (chainAbove[q] == p) { isChainHead = false; break; }
            }
            if (isChainHead) renderChain(cache, be, nbs, p);
        }
    }

    private static int lobeKey(int gx, int gz) {
        return (gx + 16) + 48 * (gz + 16);
    }

    /** True when two patches' horizontal footprints are close enough to belong to one chain. */
    private static boolean horizontallyClose(int p, int q) {
        float dx = patchCx[p] - patchCx[q];
        float dz = patchCz[p] - patchCz[q];
        float reach = (patchRx[p] + patchRx[q]) * 1.15F + 1.0F;
        return dx * dx + dz * dz <= reach * reach;
    }

    /**
     * True when the vertical column between two slices is clear of solid or unrelated material,
     * so the chain may bridge the empty levels between them.
     */
    private static boolean clearVerticalColumn(VoxelBlockEntity be, VoxelBlockEntity[] nbs,
                                               int p, int q) {
        int y0 = patchY[p], y1 = patchY[q];
        int cx = (int) Math.floor(patchCx[p] + 0.5F);
        int cz = (int) Math.floor(patchCz[p] + 0.5F);
        for (int yy = y0 + 1; yy < y1; yy++) {
            int cell = idAt(be, nbs, cx, yy, cz);
            if (cell == 0) continue; // air: fine
            if (cell == patchId[p]) continue; // same liquid: fine
            if (cell > 0 && Voxels.kind(cell) == Voxels.K.GAS) continue; // gas: fine
            return false; // solid or unrelated liquid blocks the bridge
        }
        return true;
    }

    /** Movement compatibility: both slices falling or both not, similar downward trend. */
    private static boolean movementCompatible(int p, int q) {
        float vp = patchAvgVy[p], vq = patchAvgVy[q];
        if ((vp <= 0.0F) != (vq <= 0.0F)) return false;
        float dv = Math.abs(vp - vq);
        return dv <= 1.5F; // similar descent speed
    }

    /**
     * One bounded 2D flood fill for the patch containing (sx,sz) at plane y. Returns false when
     * the patch touches the bounded region edge (boundary uncertain: keep original rendering).
     * Appends the patch descriptor and its sorted cell keys to the patch arrays.
     */
    private static boolean buildPatchDescriptor(VoxelRenderer.Cached cache, VoxelBlockEntity be,
                                                VoxelBlockEntity[] nbs, int y, int sx, int sz,
                                                int id, int planeGen, int cellWriteOut) {
        int qh = 0, qt = 0;
        lobeQueue[qt++] = (sx + 16) | ((sz + 16) << 8);
        lobeVisited[lobeKey(sx, sz)] = planeGen;
        int ns = 0;
        boolean complete = true;
        while (qh < qt) {
            int q = lobeQueue[qh++];
            int gx = (q & 0xFF) - 16, gz = (q >> 8) - 16;
            lobeSources[ns++] = ((long) (gx + 16) << 8) | (gz + 16);
            for (int d = 0; d < 6; d++) {
                if (com.powdercraft.block.VoxelSim.DY[d] != 0) continue;
                int nx = gx + com.powdercraft.block.VoxelSim.DX[d];
                int nz = gz + com.powdercraft.block.VoxelSim.DZ[d];
                if (nx < -16 || nx > 31 || nz < -16 || nz > 31) { complete = false; continue; }
                int nid = planeId(be, nbs, y, nx, nz);
                if (nid == -2) { complete = false; continue; } // unavailable: never assumed empty
                if (nid != id) continue;
                int key = lobeKey(nx, nz);
                if (lobeVisited[key] == planeGen) continue;
                lobeVisited[key] = planeGen;
                if (qt >= MAX_PATCH) { complete = false; break; }
                lobeQueue[qt++] = (nx + 16) | ((nz + 16) << 8);
            }
        }
        if (!complete || ns <= 0) return false; // boundary uncertain: keep original rendering
        java.util.Arrays.sort(lobeSources, 0, ns);

        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        float sumX = 0.0F, sumZ = 0.0F, sumFrac = 0.0F, sumVy = 0.0F;
        int moved = 0;
        for (int k = 0; k < ns; k++) {
            int gx = (int) (lobeSources[k] >> 8) - 16;
            int gz = (int) (lobeSources[k] & 0xFF) - 16;
            if (gx < minX) minX = gx;
            if (gx > maxX) maxX = gx;
            if (gz < minZ) minZ = gz;
            if (gz > maxZ) maxZ = gz;
            sumX += gx + 0.5F;
            sumZ += gz + 0.5F;
            float fr = fracAt(be, nbs, y, gx, gz);
            float vy = vyAt(be, nbs, y, gx, gz);
            sumFrac += fr;
            sumVy += vy;
            if (fr != 0.0F || vy < 0.0F) moved++;
        }
        // Only patches with real motion evidence are reshaped: settled pools keep their look.
        if (moved == 0) return false;

        float cx = sumX / ns, cz = sumZ / ns;
        float avgFrac = sumFrac / ns, avgVy = sumVy / ns;
        int spanX = maxX - minX + 1, spanZ = maxZ - minZ + 1;
        float fill = ns / (float) (spanX * spanZ);
        int h = (minX * 73856093) ^ (minZ * 19349663) ^ (y * 83492791);
        float jx = 0.85F + ((h >>> 8) & 255) / 255.0F * 0.30F;
        float jz = 0.85F + ((h >>> 16) & 255) / 255.0F * 0.30F;
        float jy = 0.85F + ((h >>> 24) & 255) / 255.0F * 0.30F;
        float halfX = spanX * 0.5F, halfZ = spanZ * 0.5F;
        float shape = 0.80F + 0.20F * Math.min(1.0F, fill);
        float rx = Math.min(halfX + 0.5F, Math.max(0.5F, halfX * shape * jx));
        float rz = Math.min(halfZ + 0.5F, Math.max(0.5F, halfZ * shape * jz));
        // Vertical radius from volume matching (a flat slice of N cells should fill an
        // ellipsoid of about N cells).
        float ry = Math.max(0.75F, Math.min(3.0F, ns / (4.19F * Math.max(0.25F, rx * rz)))) * jy;

        int p = patchCount;
        patchY[p] = y;
        patchId[p] = id;
        patchNs[p] = ns;
        patchMinX[p] = minX; patchMaxX[p] = maxX;
        patchMinZ[p] = minZ; patchMaxZ[p] = maxZ;
        patchCx[p] = cx; patchCz[p] = cz;
        patchRx[p] = rx; patchRz[p] = rz; patchRy[p] = ry;
        patchAvgVy[p] = avgVy; patchAvgFrac[p] = avgFrac;
        patchStart[p] = cellWriteOut;
        // Copy this patch's sorted cell keys into the shared cell array.
        for (int k = 0; k < ns; k++) patchCells[cellWriteOut + k] = (int) lobeSources[k];
        patchCount++;
        return true;
    }

    /** True when two patches horizontally overlap (their X/Z spans intersect). */
    private static boolean spansOverlap(int p, int q) {
        return Math.max(patchMinX[p], patchMinX[q]) <= Math.min(patchMaxX[p], patchMaxX[q])
                && Math.max(patchMinZ[p], patchMinZ[q]) <= Math.min(patchMaxZ[p], patchMaxZ[q]);
    }


    /**
     * Render one patch's surviving instances onto its shared ellipsoid volume. Instances are
     * distributed by a deterministic golden-angle spiral; deep-interior donors are dropped in
     * favour of surface and connecting-region instances.
     */
    /**
     * Render one chain of connected liquid patches as a single continuous 3D envelope.
     * All surviving instances from every patch in the chain are redistributed across the
     * interpolated envelope at every Y level from bottom to top, so adjacent slices merge
     * into one irregular blob instead of separate stacked ellipsoids. Each surviving instance
     * is used exactly once, so no extra draw calls are created.
     */
    private static void renderChain(VoxelRenderer.Cached cache, VoxelBlockEntity be,
                                    VoxelBlockEntity[] nbs, int headPatch) {
        // Collect all patches in the chain (bottom to top) into lobeQueue[0..chainLen-1].
        int chainLen = 0;
        for (int p = headPatch; p != -1; p = chainAbove[p]) {
            lobeQueue[chainLen++] = p;
        }

        // ---- Phase 1: classify every cell in every patch as surface (keep) or donor (drop). ----
        int totalCells = 0;
        for (int ci = 0; ci < chainLen; ci++) {
            totalCells += patchNs[lobeQueue[ci]];
        }
        int surviving = 0;
        for (int ci = 0; ci < chainLen; ci++) {
            int p = lobeQueue[ci];
            int start = patchStart[p];
            int ns = patchNs[p];
            int y = patchY[p];
            int id = patchId[p];
            for (int k = 0; k < ns; k++) {
                int idx = start + k;
                int key = patchCells[idx];
                int gx = (key & 0xFF) - 16;
                int gz = (key >> 8) - 16;
                if (externalAt(be, nbs, y, gx, gz, id)) {
                    lobeClass[idx] = 0; // surface - never dropped
                } else {
                    int up = idAt(be, nbs, gx, y + 1, gz);
                    int dn = idAt(be, nbs, gx, y - 1, gz);
                    lobeClass[idx] = (byte) (up == id && dn == id ? 2 : 1); // donor
                }
            }
        }

        // Collect surviving (non-dropped, this-field-owned) cell indices into
        // lobeQueue[chainLen .. chainLen+surviving-1].
        for (int ci = 0; ci < chainLen; ci++) {
            int p = lobeQueue[ci];
            int start = patchStart[p];
            int ns = patchNs[p];
            int y = patchY[p];
            for (int k = 0; k < ns; k++) {
                int idx = start + k;
                if (lobeClass[idx] == 3) continue; // already marked dropped
                int key = patchCells[idx];
                int gx = (key & 0xFF) - 16;
                int gz = (key >> 8) - 16;
                if (planeOwner(gx, gz) != -1) continue; // neighbour field renders its own share
                lobeQueue[chainLen + surviving++] = idx;
            }
        }
        if (surviving == 0) return;

        // ---- Phase 2: compute the interpolated envelope at every Y level from minY to maxY. ----
        int minY = patchY[lobeQueue[0]];
        int maxY = patchY[lobeQueue[chainLen - 1]];
        int numLevels = maxY - minY + 1;

        // Per-level envelope data stored in scratch (numLevels <= 16).
        float[] levelCx = new float[numLevels];
        float[] levelCz = new float[numLevels];
        float[] levelRx = new float[numLevels];
        float[] levelRz = new float[numLevels];
        float[] levelRy = new float[numLevels];
        float[] levelArea = new float[numLevels];
        int[] levelCount = new int[numLevels];

        float totalArea = 0.0F;
        for (int y = minY; y <= maxY; y++) {
            int li = y - minY;

            // Weighted interpolation from ALL patches in the chain (inverse-distance weighting),
            // so adjacent slices blend smoothly instead of popping between two discrete ellipsoids.
            float sumW = 0.0F;
            float cx = 0.0F, cz = 0.0F, rx = 0.0F, rz = 0.0F, ry = 0.0F;
            for (int ci = 0; ci < chainLen; ci++) {
                int p = lobeQueue[ci];
                int py = patchY[p];
                float d = Math.abs(y - py) + 1.0F;
                float w = 1.0F / d;
                cx += patchCx[p] * w;
                cz += patchCz[p] * w;
                rx += patchRx[p] * w;
                rz += patchRz[p] * w;
                ry += patchRy[p] * w;
                sumW += w;
            }
            cx /= sumW;
            cz /= sumW;
            rx /= sumW;
            rz /= sumW;
            ry /= sumW;

            // Boost vertical radius so adjacent levels overlap substantially,
            // closing gaps between slices.
            ry = Math.max(ry, 1.25F);

            levelCx[li] = cx;
            levelCz[li] = cz;
            levelRx[li] = rx;
            levelRz[li] = rz;
            levelRy[li] = ry;
            levelArea[li] = (float) Math.PI * Math.max(0.1F, rx) * Math.max(0.1F, rz);
            totalArea += levelArea[li];
        }

        // Allocate instances to levels proportional to cross-sectional area,
        // with a minimum per level so every level has enough instances to cover
        // its ellipse circumference (prevents sparse/holey slices).
        int remaining = surviving;
        int minPerLevel = Math.max(4, surviving / numLevels);
        for (int li = 0; li < numLevels; li++) {
            if (remaining <= 0) { levelCount[li] = 0; continue; }
            int count = Math.round(surviving * levelArea[li] / totalArea);
            count = Math.max(count, minPerLevel);
            int minRemaining = numLevels - li - 1;
            count = Math.min(count, remaining - minRemaining);
            count = Math.max(0, count);
            levelCount[li] = count;
            remaining -= count;
        }

        // ---- Phase 3: place instances at each level on the interpolated ellipse. ----
        int slotIdx = 0;
        for (int li = 0; li < numLevels && slotIdx < surviving; li++) {
            int count = levelCount[li];
            if (count <= 0) continue;

            float y = minY + li;
            float cy = y + 0.5F;
            float cx = levelCx[li];
            float cz = levelCz[li];
            float rx = levelRx[li];
            float rz = levelRz[li];
            float ry = levelRy[li];

            // Walk all patches in the chain to find surviving cells to place at this level.
            int placed = 0;
            for (int ci = 0; ci < chainLen && placed < count; ci++) {
                int p = lobeQueue[ci];
                int start = patchStart[p];
                int ns = patchNs[p];
                int py = patchY[p];
                int pid = patchId[p];
                for (int k = 0; k < ns && placed < count; k++) {
                    int idx = start + k;
                    if (lobeClass[idx] == 3) continue; // dropped
                    int key = patchCells[idx];
                    int gx = (key & 0xFF) - 16;
                    int gz = (key >> 8) - 16;
                    int slot = planeOwner(gx, gz) == -1
                            ? lobeSlotOfCell[(gx & 15) + 16 * (py + 16 * (gz & 15))] : -1;
                    if (slot < 0) continue;

                    // Golden-angle spiral on this level's interpolated ellipse.
                    float zz = 1.0F - 2.0F * (placed + 0.5F) / count;
                    float rr = (float) Math.sqrt(Math.max(0.0F, 1.0F - zz * zz));
                    float th = placed * 2.39996323F;
                    float rad = (float) Math.cbrt((placed + 0.5F) / count);
                    float tx = cx + rx * rad * rr * (float) Math.cos(th);
                    float ty = cy + ry * rad * zz;
                    float tz = cz + rz * rad * rr * (float) Math.sin(th);
                    writeInstance(slot, tx, ty, tz);
                    lobeMoveActive[slot] = 1;
                    lobeMoveY[slot] = patchAvgFrac[p];
                    placed++;
                    slotIdx++;

                    // Mark this cell as used so it isn't placed again at another level.
                    lobeClass[idx] = 4;
                }
            }
        }

        // Mark every dropped donor slot so it is never uploaded at its original position.
        for (int ci = 0; ci < chainLen; ci++) {
            int p = lobeQueue[ci];
            int start = patchStart[p];
            int ns = patchNs[p];
            int y = patchY[p];
            for (int k = 0; k < ns; k++) {
                int idx = start + k;
                if (lobeClass[idx] != 3) continue;
                int key = patchCells[idx];
                int gx = (key & 0xFF) - 16;
                int gz = (key >> 8) - 16;
                int slot = planeOwner(gx, gz) == -1
                        ? lobeSlotOfCell[(gx & 15) + 16 * (y + 16 * (gz & 15))] : -1;
                if (slot >= 0) lobeDropSlot[slot] = 1;
            }
        }
    }

    private static void writeInstance(int slot, float wx, float wy, float wz) {
        lobePos[slot * 3] = 0.5F + (wx - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WX;
        lobePos[slot * 3 + 1] = 0.5F + (wy - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WY;
        lobePos[slot * 3 + 2] = 0.5F + (wz - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WZ;
    }

    /** Occupancy at plane y in the horizontal field grid; -2 when the field is unavailable. */
    private static int planeId(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int y, int gx, int gz) {
        if (gx >= 0 && gx < 16 && gz >= 0 && gz < 16) return be.c[gx + 16 * (y + 16 * gz)];
        if (be.simN() != 16) return -2;
        int d = -1, out = 0;
        if (gx < 0) { d = 1; out++; } else if (gx >= 16) { d = 0; out++; }
        if (gz < 0) { d = 5; out++; } else if (gz >= 16) { d = 4; out++; }
        if (out != 1 || d < 0) return -2;
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != 16) return -2;
        return nv.c[(gx & 15) + 16 * (y + 16 * (gz & 15))];
    }

    /** Full 3D occupancy read across one face (used for vertical neighbours). */
    private static int idAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int gx, int gy, int gz) {
        int sn = be.simN();
        if (gx >= 0 && gx < sn && gy >= 0 && gy < sn && gz >= 0 && gz < sn) return be.c[gx + sn * (gy + sn * gz)];
        if (sn != 16) return -2;
        int d = -1, out = 0;
        if (gx < 0) { d = 1; out++; } else if (gx >= sn) { d = 0; out++; }
        if (gy < 0) { d = 3; out++; } else if (gy >= sn) { d = 2; out++; }
        if (gz < 0) { d = 5; out++; } else if (gz >= sn) { d = 4; out++; }
        if (out != 1 || d < 0) return -2;
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != sn) return -2;
        return nv.c[(gx & 15) + 16 * ((gy & 15) + 16 * (gz & 15))];
    }

    /** Sub-cell fall remainder at a plane cell; 0 when the field is unavailable. */
    private static float fracAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int y, int gx, int gz) {
        if (gx >= 0 && gx < 16 && gz >= 0 && gz < 16) return be.fracY[gx + 16 * (y + 16 * gz)];
        if (be.simN() != 16) return 0.0F;
        int d = -1, out = 0;
        if (gx < 0) { d = 1; out++; } else if (gx >= 16) { d = 0; out++; }
        if (gz < 0) { d = 5; out++; } else if (gz >= 16) { d = 4; out++; }
        if (out != 1 || d < 0) return 0.0F;
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != 16) return 0.0F;
        return nv.fracY[(gx & 15) + 16 * (y + 16 * (gz & 15))];
    }

    /** Vertical displacement at a plane cell (0 when unavailable). */
    private static float vyAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int y, int gx, int gz) {
        if (gx >= 0 && gx < 16 && gz >= 0 && gz < 16) return be.vy[gx + 16 * (y + 16 * gz)];
        if (be.simN() != 16) return 0.0F;
        int d = -1, out = 0;
        if (gx < 0) { d = 1; out++; } else if (gx >= 16) { d = 0; out++; }
        if (gz < 0) { d = 5; out++; } else if (gz >= 16) { d = 4; out++; }
        if (out != 1 || d < 0) return 0.0F;
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != 16) return 0.0F;
        return nv.vy[(gx & 15) + 16 * (y + 16 * (gz & 15))];
    }

    /** -1 when the plane cell belongs to this field, a face direction for a neighbour, -2 otherwise. */
    private static int planeOwner(int gx, int gz) {
        int d = -1;
        if (gx < 0) { d = 1; } else if (gx >= 16) { d = 0; }
        if (gz < 0) { if (d >= 0) return -2; d = 5; } else if (gz >= 16) { if (d >= 0) return -2; d = 4; }
        return d;
    }

    /** True when the plane cell exposes a horizontal side (so it is external silhouette). */
    private static boolean externalAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int y, int gx, int gz, int id) {
        for (int d = 0; d < 6; d++) {
            if (com.powdercraft.block.VoxelSim.DY[d] != 0) continue;
            if (planeId(be, nbs, y, gx + com.powdercraft.block.VoxelSim.DX[d],
                    gz + com.powdercraft.block.VoxelSim.DZ[d]) != id) return true;
        }
        return false;
    }

    /** Smallest vertical distance to the same material at this column (bounded, 0 = none found). */
    private static int nearestSliceGap(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int y, int gx, int gz, int id) {
        int best = 0;
        for (int dy = 1; dy <= 12; dy++) {
            if (y + dy <= 15 && planeId(be, nbs, y + dy, gx, gz) == id) { best = dy; break; }
        }
        for (int dy = 1; dy <= 12; dy++) {
            if (y - dy >= 0 && planeId(be, nbs, y - dy, gx, gz) == id) {
                if (best == 0 || dy < best) best = dy;
                break;
            }
        }
        return best;
    }

    /**
     * Fills the colour stream (bottom/top RGBA per instance, 8 bytes) in the cached instance
     * order, re-applying the world-coordinate brightness variation. Uploaded only when the
     * colour generation changes (dynamic animation, recolor, texture strength).
     */
    private static boolean uploadColors(VoxelRenderer.Cached cache, VoxelBlockEntity be) {
        int[] order = cache.instOrder;
        int count = cache.visible.length;
        int n = cache.instCount;
        int need = n * 8;
        if (colorScratch == null || colorScratch.capacity() < need) {
            colorScratch = ByteBuffer.allocateDirect(Math.max(need, 1 << 16)).order(ByteOrder.nativeOrder());
        }
        colorScratch.clear();
        int sn = be.simN();
        int worldX = be.getBlockPos().getX() * sn;
        int worldY = be.getBlockPos().getY() * sn;
        int worldZ = be.getBlockPos().getZ() * sn;
        float strength = com.powdercraft.PowderConfig.INSTANCED_TEXTURE.get() / 100.0F * 0.6F;
        for (int oi = 0; oi < n; oi++) {
            int ordered = order[oi];
            if (ordered < count) {
                int cell = cache.visible[ordered];
                float f = brightness(worldX + cell % sn, worldY + (cell / sn) % sn, worldZ + cell / (sn * sn), strength);
                int packed = cache.rgba[ordered];
                int r = vary((packed >>> 16) & 255, f);
                int g = vary((packed >>> 8) & 255, f);
                int b = vary(packed & 255, f);
                colorScratch.put((byte) VoxelRenderer.DIM[r]).put((byte) VoxelRenderer.DIM[g]).put((byte) VoxelRenderer.DIM[b]).put((byte) 255);
                colorScratch.put((byte) VoxelRenderer.LIFT[r]).put((byte) VoxelRenderer.LIFT[g]).put((byte) VoxelRenderer.LIFT[b]).put((byte) 255);
            } else {
                int packed = cache.smallRgba[ordered - count];
                byte r = (byte) ((packed >>> 16) & 255), g = (byte) ((packed >>> 8) & 255), b = (byte) (packed & 255);
                colorScratch.put(r).put(g).put(b).put((byte) 255);
                colorScratch.put(r).put(g).put(b).put((byte) 255);
            }
        }
        colorScratch.flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, colorScratch, GL15.GL_DYNAMIC_DRAW);
        return GL11.glGetError() == 0;
    }

    /**
     * Refreshes the colours of dynamic slots through the existing colour system - the same
     * fastColor inputs, timeAnimated test, colour-key reuse and 0.30 temporal blend the legacy
     * loop uses - without touching that loop. Runs only when dynTick / wellTick says so.
     */
    private static void updateDynamicColors(com.powdercraft.block.VoxelBlockEntity be,
                                            VoxelRenderer.Cached cache, int sn2, float time,
                                            boolean dynTick, boolean wellTick, float wellTime) {
        for (int j : cache.dynSlots) {
            int i = cache.visible[j];
            int id = cache.ids[j];
            int packed = cache.rgba[j];
            if (id == Voxels.GRAVITY) {
                if (wellTick) {
                    packed = (packed & 0xFF000000) | VoxelColors.fastColor(id, be.t[i], be.press[i], 0.0F,
                            i % sn2, (i / sn2) % sn2, i / (sn2 * sn2), wellTime, cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
                    cache.rgba[j] = packed;
                    cache.instColorGen++;
                }
            } else if (cache.hasDynamic && cache.dynamic[j] != 0 && dynTick) {
                int x = i % sn2, y = (i / sn2) % sn2, z = i / (sn2 * sn2);
                float sp2 = be.vx[i] * be.vx[i] + be.vy[i] * be.vy[i] + be.vz[i] * be.vz[i];
                float speed = sp2 > 0.0001F ? (float) Math.sqrt(sp2) : 0.0F;
                boolean animated = VoxelColors.timeAnimated(id, cache.rainbow[j], cache.tints[j])
                        || (speed > 0.01F && Voxels.isEnergy(id));
                boolean reuse = false;
                int ckey = 0;
                if (!animated) {
                    if (cache.colorKey == null) cache.colorKey = new int[cache.rgba.length];
                    ckey = VoxelRenderer.colorKeyOf(be, i, speed, cache.tints[j]);
                    reuse = cache.colorKey[j] == ckey;
                }
                if (!reuse) {
                    int fresh = VoxelColors.fastColor(id, be.t[i], be.press[i], speed, x, y, z, time,
                            cache.rainbow[j], cache.tints[j], be.life[i] & 0xFF);
                    packed = (packed & 0xFF000000) | VoxelRenderer.blendRgb(cache.rgba[j], fresh, 0.30F);
                    cache.rgba[j] = packed;
                    if (cache.colorKey != null) cache.colorKey[j] = VoxelRenderer.colorKeyOf(be, i, speed, cache.tints[j]);
                    cache.instColorGen++;
                }
            }
        }
    }

    /**
     * Builds the dynamic offset stream (offset xyz + sub-cell remainder per instance) in the
     * cached instance order. The scan and the upload run only when the field's motion
     * generation changes, so an unchanged snapshot costs one integer comparison per frame.
     */
    private static boolean uploadOffsetsIfAny(VoxelRenderer.Cached cache, VoxelBlockEntity be, boolean applyOff) {
        boolean hasFrac = be.fracY.length == be.simSize();
        boolean hasOff = applyOff && be.offX.length == be.simSize();
        if (!hasFrac && !hasOff) return false;
        int stamp = be.motionVersion * 2 + (applyOff ? 1 : 0);
        if (cache.instMotionStamp == stamp) {
            if (!cache.instDynHasData) return false;
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cache.instDynVbo);
            return true;
        }
        int count = cache.visible.length;
        int n = cache.instCount;
        int need = n * 16;
        if (dynScratch == null || dynScratch.capacity() < need) {
            dynScratch = ByteBuffer.allocateDirect(Math.max(need, 1 << 16)).order(ByteOrder.nativeOrder());
        }
        dynScratch.clear();
        boolean any = false;
        long hash = 1469598103934665603L;
        for (int oi = 0; oi < n; oi++) {
            int ordered = cache.instOrder[oi];
            float ox = 0.0F, oy = 0.0F, oz = 0.0F, fr = 0.0F;
            if (ordered < count) {
                int i = cache.visible[ordered];
                ox = hasOff ? be.offX[i] : 0.0F;
                oy = hasOff ? be.offY[i] : 0.0F;
                oz = hasOff ? be.offZ[i] : 0.0F;
                // Lobe slots share one patch-average remainder so a lobe cannot tear; the rest
                // keep their own synchronized sub-cell value.
                fr = cache.instMoving && lobeMoveActive[ordered] != 0
                        ? lobeMoveY[ordered]
                        : (hasFrac ? be.fracY[i] : 0.0F);
            }
            if (ox != 0.0F || oy != 0.0F || oz != 0.0F || fr != 0.0F) any = true;
            dynScratch.putFloat(ox).putFloat(oy).putFloat(oz).putFloat(fr);
            hash = mixHash(mixHash(mixHash(mixHash(hash, ox), oy), oz), fr);
        }
        cache.instMotionStamp = stamp;
        cache.instDynHasData = any;
        if (!any) return false;
        dynScratch.flip();
        if (cache.instDynVbo < 0) { cache.instDynVbo = GL15.glGenBuffers(); cache.instDynHash = 0L; }
        // Always bind so attributes 5/6 point at this buffer; skip only the redundant upload.
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cache.instDynVbo);
        if (hash != cache.instDynHash) {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, dynScratch, GL15.GL_DYNAMIC_DRAW);
            cache.instDynHash = hash;
            VoxelRenderer.frameOffsetUploads++;
            VoxelRenderer.frameOffsetBytes += need;
        }
        return GL11.glGetError() == 0;
    }

    private static long mixHash(long h, float v) {
        return (h ^ Float.floatToIntBits(v)) * 1099511628211L;
    }

    /** Centred brightness factor in [1 - s/2, 1 + s/2], averaged over positions it is 1. */    private static float brightness(int x, int y, int z, float strength) {
        if (strength <= 0.0F) return 1.0F;
        int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        float u = ((h >>> 8) & 255) / 255.0F;
        return 1.0F + (u - 0.5F) * strength;
    }

    private static int vary(int c, float f) {
        return Math.max(0, Math.min(255, Math.round(c * f)));
    }

    /**
     * The six neighbouring fields around {@code be}, resolved once per upload. Entries are null
     * when there is no voxel field across that face (solid block, air or unloaded).
     */
    private static VoxelBlockEntity[] neighbourFields(VoxelBlockEntity be) {
        VoxelBlockEntity[] out = new VoxelBlockEntity[6];
        var lv = be.getLevel();
        if (lv == null) return out;
        // Only cache the exact block-grid lookup used below; other field sizes keep the
        // conservative world-coordinate path.
        if (be.simN() != 16) return out;
        net.minecraft.core.BlockPos base = be.getBlockPos();
        for (int d = 0; d < 6; d++) {
            if (lv.getBlockEntity(base.offset(com.powdercraft.block.VoxelSim.DX[d],
                    com.powdercraft.block.VoxelSim.DY[d], com.powdercraft.block.VoxelSim.DZ[d]))
                    instanceof VoxelBlockEntity nv) out[d] = nv;
        }
        return out;
    }

    /** Cheap signature of neighbouring occupancy so border changes invalidate cached instances. */
    private static long neighbourSignature(VoxelBlockEntity[] nbs) {
        long h = 1125899906842597L;
        for (int d = 0; d < 6; d++) {
            VoxelBlockEntity nv = nbs[d];
            h = h * 31L + (nv == null ? 0L : nv.shapeVersion);
        }
        return h;
    }

    /** Per-instance animation flag: 1 = exposed liquid top surface (ripple eligible), else 0. */
    private static float animFlags(VoxelBlockEntity be, int cell, int id, VoxelBlockEntity[] neighbours) {
        if (Voxels.kind(id) != Voxels.K.LIQUID) return 0.0F;
        int sn = be.simN();
        int x = cell % sn, y = (cell / sn) % sn, z = cell / (sn * sn);
        int above;
        if (y + 1 < sn) {
            above = be.c[x + sn * ((y + 1) + sn * z)];
        } else if (sn == 16) {
            VoxelBlockEntity nv = neighbours[2]; // +Y
            if (nv == null || nv.simN() != sn) return 1.0F; // open boundary: still a top surface
            above = nv.c[x + 16 * (0 + 16 * z)];
        } else {
            return 0.0F;
        }
        if (above == 0) return 1.0F;
        return Voxels.kind(above) == Voxels.K.GAS ? 1.0F : 0.0F;
    }

    /** True when any of the six neighbours of this cell is empty - a shell voxel. */
    private static boolean exposed(com.powdercraft.block.VoxelBlockEntity be, int i, VoxelBlockEntity[] neighbours) {
        int sn = be.simN();
        int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
        boolean cached = sn == 16;
        for (int d = 0; d < 6; d++) {
            int nx = x + com.powdercraft.block.VoxelSim.DX[d];
            int ny = y + com.powdercraft.block.VoxelSim.DY[d];
            int nz = z + com.powdercraft.block.VoxelSim.DZ[d];
            if (nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn) {
                if (be.c[nx + sn * (ny + sn * nz)] == 0) return true;
            } else if (cached) {
                // Neighbour already resolved for this upload; direct array read, no world lookup.
                VoxelBlockEntity nv = neighbours[d];
                int nid = 0;
                if (nv != null && nv.simN() == sn) {
                    nid = nv.c[(nx & 15) + 16 * ((ny & 15) + 16 * (nz & 15))];
                }
                if (nid <= 0) return true;
            } else {
                // Cross-field: read the neighbour field's cell directly (conservatively open if
                // its size differs or no field exists there).
                var lv = be.getLevel();
                if (lv == null) return true;
                int wx = be.getBlockPos().getX() * sn + nx;
                int wy = be.getBlockPos().getY() * sn + ny;
                int wz = be.getBlockPos().getZ() * sn + nz;
                var nbp = new net.minecraft.core.BlockPos(wx >> 4, wy >> 4, wz >> 4);
                int nid = 0;
                if (lv.getBlockEntity(nbp) instanceof com.powdercraft.block.VoxelBlockEntity nv && nv.simN() == sn) {
                    nid = nv.c[(wx & 15) + 16 * ((wy & 15) + 16 * (wz & 15))];
                }
                if (nid <= 0) return true;
            }
        }
        return false;
    }

    /** Frees a field's instance buffer when its cache is dropped. */
    static void free(int vbo) {
        if (vbo >= 0) GL15.glDeleteBuffers(vbo);
    }
}
