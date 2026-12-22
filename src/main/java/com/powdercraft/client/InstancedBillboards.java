package com.powdercraft.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.powdercraft.PowderConfig;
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
    private static int uProj = -1, uPose = -1, uRight = -1, uUp = -1;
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
            GL20.glLinkProgram(program);
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) { failed = true; return false; }
            uProj = GL20.glGetUniformLocation(program, "uProj");
            uPose = GL20.glGetUniformLocation(program, "uPose");
            uRight = GL20.glGetUniformLocation(program, "uRight");
            uUp = GL20.glGetUniformLocation(program, "uUp");
            vao = GL30.glGenVertexArrays();
            quadVbo = GL15.glGenBuffers();
            int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int prevBuf = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer q = stack.floats(-1F, -1F, 1F, -1F, 1F, 1F, -1F, 1F);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, q, GL15.GL_STATIC_DRAW);
            }
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 8, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glEnableVertexAttribArray(2);
            GL20.glEnableVertexAttribArray(3);
            GL33.glVertexAttribDivisor(1, 1);
            GL33.glVertexAttribDivisor(2, 1);
            GL33.glVertexAttribDivisor(3, 1);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, prevBuf);
            GlStateManager._glBindVertexArray(prevVao);
            if (GL11.glGetError() != 0) { failed = true; return false; }
            ready = true;
        } catch (Throwable t) {
            failed = true;
        }
        return ready;
    }

    /**
     * Draws one field's static billboards. Returns false when the field must use the legacy
     * path (not supported, GL failure, or nothing to draw).
     */
    static boolean drawField(VoxelRenderer.Cached cache, com.powdercraft.block.VoxelBlockEntity be, Matrix4f pose,
                             float brx, float bry, float brz, float bux, float buy, float buz) {
        if (!usable()) { VoxelRenderer.instStatus = 0; return false; }
        if (!ensureInit()) { VoxelRenderer.instStatus = 1; return false; }
        int count = cache.visible.length;
        if (count == 0) { VoxelRenderer.instStatus = 2; return false; }
        if (cache.instVbo < 0) {
            cache.instVbo = GL15.glGenBuffers();
            cache.instShape = -1;
        }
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
        try {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, cache.instVbo);
            // Upload only when this field's mesh actually changed.
            if (cache.instShape != cache.shape || cache.instColor != cache.color) {
                if (!upload(cache, be, count)) { VoxelRenderer.instStatus = 3; return false; }
                cache.instShape = cache.shape;
                cache.instColor = cache.color;
            }
            GlStateManager._disableBlend();
            GlStateManager._enableDepthTest();
            GlStateManager._depthMask(true);
            GlStateManager._disableCull();
            GlStateManager._glUseProgram(program);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer fb = stack.mallocFloat(16);
                RenderSystem.getProjectionMatrix().get(fb);
                GL20.glUniformMatrix4fv(uProj, false, fb);
                pose.get(fb);
                GL20.glUniformMatrix4fv(uPose, false, fb);
                GL20.glUniform3f(uRight, brx, bry, brz);
                GL20.glUniform3f(uUp, bux, buy, buz);
            }
            GlStateManager._glBindVertexArray(vao);
            GL20.glVertexAttribPointer(1, 3, GL11.GL_FLOAT, false, 20, 0L);
            GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, 20, 12L);
            GL20.glVertexAttribPointer(3, 4, GL11.GL_UNSIGNED_BYTE, true, 20, 16L);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
            if (GL11.glGetError() != 0) { failed = true; return false; }
            return true;
        } finally {
            GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcA, dstA);
            if (!blend) GlStateManager._disableBlend();
            if (!depth) GlStateManager._disableDepthTest();
            if (cull) GlStateManager._enableCull();
            GlStateManager._depthMask(depthMask);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, prevBuf);
            GlStateManager._glBindVertexArray(prevVao);
            GlStateManager._glUseProgram(prevProgram);
        }
    }

    /** Scratch flags marking shell slots during upload (render thread only). */
    private static byte[] shellFlags;

    /**
     * Packs position + opaque bottom/top colours for every visible slot (20 bytes each).
     * Shell slots (any face open to a non-opaque neighbour, checked across field borders)
     * are written first so early-z rejects the interior; the order is decided here, at
     * upload time, never per frame.
     */
    private static boolean upload(VoxelRenderer.Cached cache, com.powdercraft.block.VoxelBlockEntity be, int count) {
        int need = count * 20;
        if (scratch == null || scratch.capacity() < need) {
            scratch = ByteBuffer.allocateDirect(Math.max(need, 1 << 16)).order(ByteOrder.nativeOrder());
        }
        if (shellFlags == null || shellFlags.length < count) shellFlags = new byte[count];
        for (int j = 0; j < count; j++) {
            shellFlags[j] = (byte) (exposed(be, cache.visible[j]) ? 1 : 0);
        }
        scratch.clear();
        for (int pass = 0; pass < 2; pass++) {
            for (int j = 0; j < count; j++) {
                if ((shellFlags[j] == 1) != (pass == 0)) continue;
                int packed = cache.rgba[j];
                int r = (packed >>> 16) & 255, g = (packed >>> 8) & 255, b = packed & 255;
                scratch.putFloat(cache.centers[j * 3]);
                scratch.putFloat(cache.centers[j * 3 + 1]);
                scratch.putFloat(cache.centers[j * 3 + 2]);
                // Opaque: the alpha channel is forced to 255 (semi-transparent elements are
                // excluded from this path, so their exact alpha is never lost).
                scratch.put((byte) VoxelRenderer.DIM[r]).put((byte) VoxelRenderer.DIM[g]).put((byte) VoxelRenderer.DIM[b]).put((byte) 255);
                scratch.put((byte) VoxelRenderer.LIFT[r]).put((byte) VoxelRenderer.LIFT[g]).put((byte) VoxelRenderer.LIFT[b]).put((byte) 255);
            }
        }
        scratch.flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, scratch, GL15.GL_DYNAMIC_DRAW);
        return GL11.glGetError() == 0;
    }

    /** True when any of the six neighbours of this cell is empty - a shell voxel. */
    private static boolean exposed(com.powdercraft.block.VoxelBlockEntity be, int i) {
        int sn = be.simN();
        int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
        for (int d = 0; d < 6; d++) {
            int nx = x + com.powdercraft.block.VoxelSim.DX[d];
            int ny = y + com.powdercraft.block.VoxelSim.DY[d];
            int nz = z + com.powdercraft.block.VoxelSim.DZ[d];
            if (nx >= 0 && nx < sn && ny >= 0 && ny < sn && nz >= 0 && nz < sn) {
                if (be.c[nx + sn * (ny + sn * nz)] == 0) return true;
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
