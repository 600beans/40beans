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
                FloatBuffer q = stack.floats(-1F, -1F, 1F, -1F, -1F, 1F, 1F, 1F);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, q, GL15.GL_STATIC_DRAW);
            }
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 8, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glEnableVertexAttribArray(2);
            GL20.glEnableVertexAttribArray(3);
            GL20.glEnableVertexAttribArray(4);
            GL20.glEnableVertexAttribArray(5);
            GL20.glEnableVertexAttribArray(6);
            GL20.glEnableVertexAttribArray(7);
            GL33.glVertexAttribDivisor(1, 1);
            GL33.glVertexAttribDivisor(2, 1);
            GL33.glVertexAttribDivisor(3, 1);
            GL33.glVertexAttribDivisor(4, 1);
            GL33.glVertexAttribDivisor(5, 1);
            GL33.glVertexAttribDivisor(6, 1);
            GL33.glVertexAttribDivisor(7, 1);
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
        // Reconstruction is render-only and only while the field is actually moving with liquid
        // present. Settled fields take the original list, preserving the improved pool look.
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
            cache.instDynHash = 0L; // instance order may have changed: offsets must re-upload
        }
        GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, 20, 0L);
        GL20.glVertexAttribPointer(4, 1, GL11.GL_FLOAT, false, 20, 12L);
        GL20.glVertexAttribPointer(7, 1, GL11.GL_FLOAT, false, 20, 16L);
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
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, cache.instCount);
        frameDrawCalls++;
    }

    /** Scratch flags marking shell slots during upload (render thread only). */
    private static byte[] shellFlags;
    private static ByteBuffer colorScratch;
    private static ByteBuffer dynScratch;
    /** Reused reconstruction scratch: candidate keys and donor keys (render thread only). */
    private static long[] proxyCandScratch;
    private static long[] proxyDonorScratch;
    /** Confirmed internal-gap mask and per-cell gap priority (16^3 fields only). */
    private static byte[] gapMask;
    private static byte[] gapSep;
    /** Gap cell paired with an inward-facing donor: must be filled when that donor is removed. */
    private static short[] gapPairId;

    /**
     * Builds the static geometry stream (position + half-extent scale + animation flag, 20 bytes
     * each) and the cached instance order. A moving liquid field drops deeply buried interior
     * voxels and reuses those slots as small surface-fill proxies; every other field keeps the
     * original shell-then-interior order, so settled pools render exactly as before.
     */
    private static boolean uploadStatic(VoxelRenderer.Cached cache, VoxelBlockEntity be,
                                        int count, float secondaryScale, float secondaryDrop,
                                        boolean moving, VoxelBlockEntity[] neighbours) {
        int smallCount = cache.small.length;
        int total = count + smallCount;
        int proxyBase = count + smallCount;
        int need = total * 20;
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
        cache.proxyCount = 0;
        int w = 0;
        if (moving && be.simN() == 16) {
            if (cache.proxyCell == null || cache.proxyCell.length < count) {
                cache.proxyCell = new int[count];
                cache.proxyDonor = new int[count];
            }
            // A. Surface and uncertain boundary voxels stay. B/C. buildProxies detects the
            // movement-coherent internal gaps and marks donors (buried interiors and redundant
            // inward-facing layer surfaces) before assigning at most one proxy per donor.
            buildProxies(cache, be, count, neighbours, shellFlags);
            for (int pass = 0; pass < 2; pass++) {
                for (int j = 0; j < count; j++) {
                    if (shellFlags[j] >= 2) continue;
                    if ((shellFlags[j] == 1) != (pass == 0)) continue;
                    cache.instOrder[w++] = j;
                    scratch.putFloat(cache.centers[j * 3]);
                    scratch.putFloat(cache.centers[j * 3 + 1]);
                    scratch.putFloat(cache.centers[j * 3 + 2]);
                    scratch.putFloat(1.0F);
                    scratch.putFloat(animFlags(be, cache.visible[j], cache.ids[j], neighbours));
                }
            }
            for (int k = 0; k < cache.proxyCount; k++) {
                int cell = cache.proxyCell[k];
                cache.instOrder[w++] = proxyBase + k;
                int lx = cell & 15, ly = (cell >> 4) & 15, lz = cell >> 8;
                scratch.putFloat(0.5F + ((lx + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WX);
                scratch.putFloat(0.5F + ((ly + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WY);
                scratch.putFloat(0.5F + ((lz + 0.5F) - VoxelRenderer.FRAME_C0) * VoxelRenderer.FRAME_WZ);
                scratch.putFloat(1.0F);
                scratch.putFloat(animFlags(be, cell, cache.ids[cache.proxyDonor[k]], neighbours));
            }
        } else {
            for (int pass = 0; pass < 2; pass++) {
                for (int j = 0; j < count; j++) {
                    if ((shellFlags[j] == 1) != (pass == 0)) continue;
                    cache.instOrder[w++] = j;
                    scratch.putFloat(cache.centers[j * 3]);
                    scratch.putFloat(cache.centers[j * 3 + 1]);
                    scratch.putFloat(cache.centers[j * 3 + 2]);
                    scratch.putFloat(1.0F);
                    scratch.putFloat(animFlags(be, cache.visible[j], cache.ids[j], neighbours));
                }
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
        }
        cache.instCount = w;
        scratch.flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, scratch, GL15.GL_DYNAMIC_DRAW);
        return GL11.glGetError() == 0;
    }

    /** Opaque, ordinary liquids may take part in the moving-surface reconstruction. */
    private static boolean isReconstructableLiquid(int id) {
        if (id <= 0 || Voxels.kind(id) != Voxels.K.LIQUID) return false;
        if (id == Voxels.GRAVITY || id == Voxels.REFLECTION_GEL) return false;
        return !Voxels.isGel(id);
    }

    /** True when all six face neighbours are the same exact material (cross-field). */
    private static boolean interiorDonor(VoxelBlockEntity be, int cell, int id, VoxelBlockEntity[] nbs) {
        int x = cell & 15, y = (cell >> 4) & 15, z = cell >> 8;
        for (int d = 0; d < 6; d++) {
            if (cellAt(be, nbs, x + com.powdercraft.block.VoxelSim.DX[d],
                    y + com.powdercraft.block.VoxelSim.DY[d],
                    z + com.powdercraft.block.VoxelSim.DZ[d]) != id) return false;
        }
        return true;
    }

    /**
     * Occupancy read for reconstruction: local cell, the cached neighbour field across one face,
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

    /**
     * Reconstructs internal gaps of a moving liquid body. A gap is a vertical run of empty
     * cells bounded by the same exact liquid on both sides, with compatible movement, matching
     * projected shape and lateral continuity - so unrelated droplets are never bridged. The
     * fill is funded from deeply buried interior voxels first, then from redundant inward-facing
     * layer surfaces. Deterministic: material id, support priority, then world cell.
     */
    private static void buildProxies(VoxelRenderer.Cached cache, VoxelBlockEntity be, int count,
                                     VoxelBlockEntity[] nbs, byte[] flags) {
        int minX = 16, minY = 16, minZ = 16, maxX = -1, maxY = -1, maxZ = -1;
        for (int j = 0; j < count; j++) {
            if (!isReconstructableLiquid(cache.ids[j])) continue;
            int cell = cache.visible[j];
            int x = cell & 15, y = (cell >> 4) & 15, z = cell >> 8;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
        if (maxX < 0) return;
        if (gapMask == null) { gapMask = new byte[4096]; gapSep = new byte[4096]; gapPairId = new short[4096]; }
        byte[] gap = gapMask, sep = gapSep;
        java.util.Arrays.fill(gap, (byte) 0);
        java.util.Arrays.fill(sep, (byte) 0);
        java.util.Arrays.fill(gapPairId, (short) 0);

        // --- A. Movement-aware internal gap detection: column scan, any gap height. ---
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                int y = 0;
                while (y < 16) {
                    if (be.c[x | (y << 4) | (z << 8)] != 0) { y++; continue; }
                    int start = y;
                    while (y < 16 && be.c[x | (y << 4) | (z << 8)] == 0) y++;
                    int end = y - 1;
                    int below = cellAt(be, nbs, x, start - 1, z);
                    int above = cellAt(be, nbs, x, end + 1, z);
                    if (!isReconstructableLiquid(below) || below != above) continue;
                    int separation = end - start + 1;
                    // Projected shape overlap along the movement (vertical) direction: both
                    // opposing layers must cover the same horizontal footprint.
                    int overlap = 0;
                    for (int dz = -2; dz <= 2; dz++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            if (cellAt(be, nbs, x + dx, start - 1, z + dz) == below
                                    && cellAt(be, nbs, x + dx, end + 1, z + dz) == below) overlap++;
                        }
                    }
                    if (overlap < 3) continue;
                    if (!movementCompatible(be, nbs, x, start - 1, z, x, end + 1, z)) continue;
                    // Lateral continuity at mid-gap: liquid on both opposite sides. Without it
                    // the run is open space between unrelated droplets, not an internal gap.
                    int mid = (start + end) >> 1;
                    int lateral = 0;
                    for (int d = 0; d < 6; d++) {
                        if (com.powdercraft.block.VoxelSim.DY[d] != 0) continue;
                        if (cellAt(be, nbs, x + com.powdercraft.block.VoxelSim.DX[d], mid,
                                z + com.powdercraft.block.VoxelSim.DZ[d]) == below) lateral++;
                    }
                    if (lateral < 2) continue;
                    // Adaptive priority: separation, overlap and lateral support, no fixed
                    // one-voxel radius. Larger, better-supported gaps are funded first.
                    int score = Math.min(999, separation * 40 + overlap * 4 + lateral * 6);
                    for (int yy = start; yy <= end; yy++) {
                        int gc = x | (yy << 4) | (z << 8);
                        gap[gc] = 1;
                        if ((sep[gc] & 0xFF) < score) sep[gc] = (byte) Math.min(255, score);
                    }
                }
            }
        }

        // --- C. Donor pool: deeply buried interiors, then redundant inward-facing surfaces. ---
        int donors = 0;
        for (int j = 0; j < count; j++) {
            int id = cache.ids[j];
            if (!isReconstructableLiquid(id)) continue;
            if (interiorDonor(be, cache.visible[j], id, nbs)) { flags[j] = 2; donors++; }
        }
        for (int j = 0; j < count; j++) {
            if (flags[j] >= 2) continue;
            int id = cache.ids[j];
            if (!isReconstructableLiquid(id)) continue;
            int pairCell = inwardGapSurface(be, nbs, cache.visible[j], id, gap);
            // Only claim an unpaired cell: one mandatory proxy per donor, never two.
            if (pairCell >= 0 && gapPairId[pairCell] == 0) {
                flags[j] = 3; // inward donor: its exposed face is paired with a mandatory proxy
                gapPairId[pairCell] = (short) id;
                donors++;
            }
        }
        if (donors == 0) return;

        // --- B/E. Proxies: supported gap cells, best gaps first, bounded by donor count. ---
        if (proxyCandScratch == null) proxyCandScratch = new long[4096];
        long[] cand = proxyCandScratch;
        int nc = 0;
        for (int z = minZ; z <= maxZ; z++) {
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    int cell = x | (y << 4) | (z << 8);
                    if (gap[cell] == 0) continue;
                    int pairId = gapPairId[cell] & 0xFFFF;
                    int bestId = -1, bestSupport = 0;
                    if (pairId != 0) {
                        // Paired with a removed inward donor: this cell must be filled.
                        bestId = pairId;
                    } else {
                        for (int d = 0; d < 6; d++) {
                            int nid = cellAt(be, nbs, x + com.powdercraft.block.VoxelSim.DX[d],
                                    y + com.powdercraft.block.VoxelSim.DY[d],
                                    z + com.powdercraft.block.VoxelSim.DZ[d]);
                            if (!isReconstructableLiquid(nid) || nid == bestId) continue;
                            // Lateral support only: the vertical ends are already guaranteed by
                            // the gap definition, so a ring near the walls grows the neck without
                            // filling a large hollow interior.
                            int support = 0;
                            for (int dz = -1; dz <= 1; dz++) {
                                for (int dx = -1; dx <= 1; dx++) {
                                    if (dx == 0 && dz == 0) continue;
                                    if (cellAt(be, nbs, x + dx, y, z + dz) == nid) support++;
                                }
                            }
                            int sepScore = sep[cell] & 0xFF;
                            int need = sepScore >= 80 ? 2 : 1; // thicker gaps need a real wall nearby
                            if (support < need) continue;
                            if (support > bestSupport) { bestSupport = support; bestId = nid; }
                        }
                    }
                    if (bestId < 0) continue;
                    int score = pairId != 0 ? 999 : Math.min(999, (sep[cell] & 0xFF) + bestSupport * 20);
                    cand[nc++] = ((long) (bestId & 0xFFFF) << 26)
                            | ((long) (999 - score) << 12) | (cell & 0xFFF);
                }
            }
        }
        if (nc == 0) return;
        java.util.Arrays.sort(cand, 0, nc);
        if (proxyDonorScratch == null) proxyDonorScratch = new long[4096];
        long[] dk = proxyDonorScratch;
        int d = 0;
        for (int j = 0; j < count && d < donors; j++) {
            if (flags[j] < 2) continue;
            dk[d++] = ((long) (cache.ids[j] & 0xFFFF) << 24)
                    | ((long) (cache.visible[j] & 0xFFF) << 12) | (j & 0xFFF);
        }
        java.util.Arrays.sort(dk, 0, d);
        int di = 0;
        for (int c = 0; c < nc && cache.proxyCount < donors; c++) {
            int cid = (int) (cand[c] >>> 26);
            while (di < d && (int) (dk[di] >>> 24) < cid) di++;
            if (di >= d || (int) (dk[di] >>> 24) != cid) continue;
            cache.proxyCell[cache.proxyCount] = (int) (cand[c] & 0xFFF);
            cache.proxyDonor[cache.proxyCount] = (int) (dk[di] & 0xFFF);
            cache.proxyCount++;
            di++;
        }
    }

    /** One movement component at (x,y,z); NaN when the owning field is unavailable. */
    private static float velAt(VoxelBlockEntity be, VoxelBlockEntity[] nbs, int x, int y, int z, int axis) {
        int sn = be.simN();
        if (x >= 0 && x < sn && y >= 0 && y < sn && z >= 0 && z < sn) {
            int i = x + sn * (y + sn * z);
            return axis == 0 ? be.vx[i] : axis == 1 ? be.vy[i] : be.vz[i];
        }
        if (sn != 16) return Float.NaN;
        int d = -1, out = 0;
        if (x < 0) { d = 1; out++; } else if (x >= sn) { d = 0; out++; }
        if (y < 0) { d = 3; out++; } else if (y >= sn) { d = 2; out++; }
        if (z < 0) { d = 5; out++; } else if (z >= sn) { d = 4; out++; }
        if (out != 1 || d < 0) return Float.NaN;
        VoxelBlockEntity nv = nbs[d];
        if (nv == null || nv.simN() != sn) return Float.NaN;
        int i = (x & 15) + 16 * ((y & 15) + 16 * (z & 15));
        return axis == 0 ? nv.vx[i] : axis == 1 ? nv.vy[i] : nv.vz[i];
    }

    /**
     * Movement coherence between the two sides of a gap: same vertical direction, no opposing
     * velocity, and similar speeds. Multi-voxel gaps require both sides to actually be moving.
     */
    private static boolean movementCompatible(VoxelBlockEntity be, VoxelBlockEntity[] nbs,
                                              int ax, int ay, int az, int bx, int by, int bz) {
        float vax = velAt(be, nbs, ax, ay, az, 0), vay = velAt(be, nbs, ax, ay, az, 1), vaz = velAt(be, nbs, ax, ay, az, 2);
        float vbx = velAt(be, nbs, bx, by, bz, 0), vby = velAt(be, nbs, bx, by, bz, 1), vbz = velAt(be, nbs, bx, by, bz, 2);
        if (Float.isNaN(vax) || Float.isNaN(vay) || Float.isNaN(vaz)
                || Float.isNaN(vbx) || Float.isNaN(vby) || Float.isNaN(vbz)) return false;
        float la = vax * vax + vay * vay + vaz * vaz;
        float lb = vbx * vbx + vby * vby + vbz * vbz;
        if (la < 0.01F || lb < 0.01F) return false;     // both sides must be genuinely moving
        if (vay * vby < 0.0F) return false;             // opposite vertical motion
        float dot = vax * vbx + vay * vby + vaz * vbz;
        if (dot < 0.0F) return false;
        float da = (float) Math.sqrt(la), db = (float) Math.sqrt(lb);
        return Math.abs(da - db) <= 0.5F * Math.max(da, db) + 0.75F;
    }

    /**
     * A layer voxel is redundant when it has exactly one exposed face and that face looks into
     * a confirmed internal gap: removing it cannot damage the outward silhouette.
     */
    private static int inwardGapSurface(VoxelBlockEntity be, VoxelBlockEntity[] nbs,
                                        int cell, int id, byte[] gap) {
        int x = cell & 15, y = (cell >> 4) & 15, z = cell >> 8;
        int exposed = 0, pairCell = -1;
        for (int d = 0; d < 6; d++) {
            int nx = x + com.powdercraft.block.VoxelSim.DX[d];
            int ny = y + com.powdercraft.block.VoxelSim.DY[d];
            int nz = z + com.powdercraft.block.VoxelSim.DZ[d];
            if (cellAt(be, nbs, nx, ny, nz) == id) continue;
            if (++exposed > 1) return -1;               // must stay redundant
            if (nx < 0 || nx >= 16 || ny < 0 || ny >= 16 || nz < 0 || nz >= 16) return -1;
            if (gap[nx | (ny << 4) | (nz << 8)] == 0) return -1; // face must look into the gap
            pairCell = nx | (ny << 4) | (nz << 8);
        }
        return exposed == 1 ? pairCell : -1;
    }

    /**
     * Fills the colour stream (bottom/top RGBA per instance, 8 bytes) in the cached instance
     * order, re-applying the world-coordinate brightness variation. Proxies take their donor's
     * exact colour (texture, tint, temperature shading) at the candidate's world position.
     * Uploaded only when the colour generation changes.
     */
    private static boolean uploadColors(VoxelRenderer.Cached cache, VoxelBlockEntity be) {
        int[] order = cache.instOrder;
        int count = cache.visible.length;
        int proxyBase = count + cache.small.length;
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
            } else if (ordered < proxyBase) {
                int packed = cache.smallRgba[ordered - count];
                byte r = (byte) ((packed >>> 16) & 255), g = (byte) ((packed >>> 8) & 255), b = (byte) (packed & 255);
                colorScratch.put(r).put(g).put(b).put((byte) 255);
                colorScratch.put(r).put(g).put(b).put((byte) 255);
            } else {
                int k = ordered - proxyBase;
                int donor = cache.proxyDonor[k];
                int cell = cache.proxyCell[k];
                float f = brightness(worldX + (cell & 15), worldY + ((cell >> 4) & 15), worldZ + (cell >> 8), strength);
                int packed = cache.rgba[donor];
                int r = vary((packed >>> 16) & 255, f);
                int g = vary((packed >>> 8) & 255, f);
                int b = vary(packed & 255, f);
                colorScratch.put((byte) VoxelRenderer.DIM[r]).put((byte) VoxelRenderer.DIM[g]).put((byte) VoxelRenderer.DIM[b]).put((byte) 255);
                colorScratch.put((byte) VoxelRenderer.LIFT[r]).put((byte) VoxelRenderer.LIFT[g]).put((byte) VoxelRenderer.LIFT[b]).put((byte) 255);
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
     * cached instance order and uploads it only when its content actually changes. Proxies use
     * the destination cell's context (empty: no interpolation offset).
     */
    private static boolean uploadOffsetsIfAny(VoxelRenderer.Cached cache, VoxelBlockEntity be, boolean applyOff) {
        boolean hasFrac = be.fracY.length == be.simSize();
        boolean hasOff = applyOff && be.offX.length == be.simSize();
        if (!hasFrac && !hasOff) return false;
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
                fr = hasFrac ? be.fracY[i] : 0.0F;
            }
            if (ox != 0.0F || oy != 0.0F || oz != 0.0F || fr != 0.0F) any = true;
            dynScratch.putFloat(ox).putFloat(oy).putFloat(oz).putFloat(fr);
            hash = mixHash(mixHash(mixHash(mixHash(hash, ox), oy), oz), fr);
        }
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
