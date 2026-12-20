package com.powdercraft.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.powdercraft.block.VoxelBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Experimental mirror-gel pass.
 *
 * <p>Nearby entities and dust fields are rendered once into an offscreen target through a
 * PoseStack reflected across the mirror plane. The gel voxels are then drawn as small
 * camera-facing quads that sample that target by screen position: the gel geometry itself is
 * the mask, so each voxel is a mirror piece and adjacent voxels join into one surface. This
 * avoids stencil entirely (the 1.20.1 framebuffer has none) at the cost of one extra pass
 * while a mirror is on screen.</p>
 *
 * <p>Intentionally defensive: any failure is swallowed and normal rendering continues.</p>
 */
public final class MirrorPass {
    private static final int MAX_POINTS = 2048;
    private static final int MAX_FIELDS = 64;
    private static final int MAX_DRAWN_FIELDS = 8;
    private static final int MAX_ENTITIES = 24;
    private static final int LIGHT = 0xF000F0;

    private record MirrorPoint(Vec3 pos, float half) {}

    private static final List<MirrorPoint> points = new ArrayList<>();
    private static final List<VoxelBlockEntity> fields = new ArrayList<>();
    private static final List<VoxelBlockEntity> scanned = new ArrayList<>();
    private static TextureTarget target;
    private static boolean rendering;
    private static boolean loggedPass, loggedEntity, loggedField;
    private static long lastLogTick = Long.MIN_VALUE;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("powdercraft.mirror");

    private MirrorPass() {}

    /** Cleared once per frame, from the render-tick start hook. */
    public static void beginFrame() {
        points.clear();
        fields.clear();
        scanned.clear();
    }

    public static boolean isRendering() {
        return rendering;
    }

    public static void addField(VoxelBlockEntity be) {
        if (rendering || fields.size() >= MAX_FIELDS) return;
        for (int i = 0; i < fields.size(); i++) if (fields.get(i) == be) return;
        fields.add(be);
    }

    /**
     * Called by the dust renderer for a visible mirror-gel voxel. The first hit in a field scans
     * the WHOLE field, not just the LOD-sampled visible subset: the mirror must cover the full
     * gel patch or the reflection is a tiny window into the scene.
     */
    public static void addVoxel(VoxelBlockEntity be, int i) {
        if (rendering) return;
        for (int s = 0; s < scanned.size(); s++) if (scanned.get(s) == be) return;
        scanned.add(be);
        if (scanned.size() > 6) return;
        int sn = be.simN();
        float half = 0.5F * Math.max(1.0F,
                Math.max(be.voxelScaleX(), Math.max(be.voxelScaleY(), be.voxelScaleZ())))
                / sn * ClientSimState.voxelSize;
        for (int k = 0; k < be.c.length && points.size() < MAX_POINTS; k++) {
            if (be.c[k] != com.powdercraft.block.Voxels.REFLECTION_GEL) continue;
            points.add(new MirrorPoint(be.voxelCenter(k % sn, (k / sn) % sn, k / (sn * sn)), half));
        }
    }

    /** Runs the mirrored re-render once the dust has been drawn for this frame. */
    public static void render(RenderLevelStageEvent event) {
        if (rendering || points.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Vec3 cam = event.getCamera().getPosition();
        double cx = 0, cy = 0, cz = 0;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (MirrorPoint mp : points) {
            Vec3 p = mp.pos();
            cx += p.x; cy += p.y; cz += p.z;
            minX = Math.min(minX, p.x); minY = Math.min(minY, p.y); minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x); maxY = Math.max(maxY, p.y); maxZ = Math.max(maxZ, p.z);
        }
        int n = points.size();
        double ccx = cx / n, ccy = cy / n, ccz = cz / n;
        // The mirror plane comes from the GEL's shape: a flat sheet is thin along exactly one
        // axis, and that axis is its normal, whatever direction the camera faces. Rotating the
        // view used to re-pick the axis and zoom the sampled image.
        double ex = maxX - minX, ey = maxY - minY, ez = maxZ - minZ;
        int axis;
        double thin, mid;
        if (ex <= ey && ex <= ez) { axis = 0; thin = ex; mid = Math.min(ey, ez); }
        else if (ey <= ez) { axis = 1; thin = ey; mid = Math.min(ex, ez); }
        else { axis = 2; thin = ez; mid = Math.min(ex, ey); }
        if (!(thin <= mid * 0.5D)) {
            // Not a sheet (a thick blob has no plane of its own): fall back to the camera axis.
            Vec3 toCam = cam.subtract(new Vec3(ccx, ccy, ccz));
            double ax = Math.abs(toCam.x), ay = Math.abs(toCam.y), az = Math.abs(toCam.z);
            axis = (ay >= ax && ay >= az) ? 1 : (ax >= az ? 0 : 2);
        }
        double camComp = axis == 0 ? cam.x - ccx : axis == 1 ? cam.y - ccy : cam.z - ccz;
        double sign = camComp >= 0 ? 1.0D : -1.0D;
        double surface = sign > 0
                ? (axis == 0 ? maxX : axis == 1 ? maxY : maxZ)
                : (axis == 0 ? minX : axis == 1 ? minY : minZ);
        Vec3 planePoint = new Vec3(axis == 0 ? surface : ccx,
                axis == 1 ? surface : ccy, axis == 2 ? surface : ccz);
        Vec3 toPlane = planePoint.subtract(cam);
        if (toPlane.dot(new Vec3(event.getCamera().getLookVector())) <= 0.02D) return;

        float sx = axis == 0 ? -1.0F : 1.0F;
        float sy = axis == 1 ? -1.0F : 1.0F;
        float sz = axis == 2 ? -1.0F : 1.0F;

        int sw = mc.getWindow().getWidth(), sh = mc.getWindow().getHeight();
        if (sw <= 0 || sh <= 0) return;
        PoseStack pose = event.getPoseStack();

        rendering = true;
        try {
            TextureTarget mirror = ensureTarget(sw, sh);
            // Opaque dark backing: where nothing is reflected the mirror reads as dark glass
            // instead of letting the white gel surface show through.
            mirror.setClearColor(0.02F, 0.03F, 0.05F, 1.0F);
            mirror.clear(Minecraft.ON_OSX);
            mirror.bindWrite(true);

            pose.pushPose();
            pose.translate(toPlane.x, toPlane.y, toPlane.z);
            pose.scale(sx, sy, sz);
            pose.translate(-toPlane.x, -toPlane.y, -toPlane.z);
            // A reflection reverses triangle winding; make sure the mirrored copy is not
            // backface-culled wholesale.
            RenderSystem.disableCull();

            MultiBufferSource.BufferSource buffers =
                    MultiBufferSource.immediate(Tesselator.getInstance().getBuilder());
            float partial = event.getPartialTick();

            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            int drawn = 0;
            for (Entity e : mc.level.entitiesForRendering()) {
                if (drawn >= MAX_ENTITIES) break;
                if (e.distanceToSqr(planePoint) > 24.0D * 24.0D) continue;
                drawn++;
                try {
                    Vec3 ep = e.getPosition(partial);
                    dispatcher.render(e, ep.x - cam.x, ep.y - cam.y, ep.z - cam.z,
                            e.getYRot(), partial, pose, buffers, LIGHT);
                } catch (Throwable t) {
                    if (!loggedEntity) { loggedEntity = true; LOG.error("Mirror entity render failed", t); }
                }
            }

            int fieldsDrawn = 0;
            for (VoxelBlockEntity be : fields) {
                if (fieldsDrawn >= MAX_DRAWN_FIELDS) break;
                if (Vec3.atCenterOf(be.getBlockPos()).distanceToSqr(planePoint) > 20.0D * 20.0D) continue;
                BlockEntityRenderer<VoxelBlockEntity> renderer =
                        mc.getBlockEntityRenderDispatcher().getRenderer(be);
                if (!(renderer instanceof VoxelRenderer vr)) continue;
                fieldsDrawn++;
                try {
                    // The normal BE dispatcher translates the pose to the block before calling
                    // the renderer; this manual call has to do the same or the mirrored dust is
                    // drawn near the world origin instead of around the mirror.
                    pose.pushPose();
                    pose.translate(be.getBlockPos().getX() - cam.x,
                            be.getBlockPos().getY() - cam.y,
                            be.getBlockPos().getZ() - cam.z);
                    vr.render(be, partial, pose, buffers, LIGHT, OverlayTexture.NO_OVERLAY);
                } catch (Throwable t) {
                    if (!loggedField) { loggedField = true; LOG.error("Mirror dust render failed", t); }
                } finally {
                    pose.popPose();
                }
            }

            buffers.endBatch();
            pose.popPose();

            mc.getMainRenderTarget().bindWrite(true);
            drawGelQuads(mc, event, cam, mirror);
            long gt = mc.level.getGameTime();
            if (gt != lastLogTick) {
                lastLogTick = gt;
                LOG.info(String.format("mirror: points=%d fields=%d entities=%d fieldsDrawn=%d axis=%d sign=%.0f plane=(%.2f,%.2f,%.2f) centroid=(%.2f,%.2f,%.2f) cam=(%.2f,%.2f,%.2f)",
                        points.size(), fields.size(), drawn, fieldsDrawn, axis, sign,
                        planePoint.x, planePoint.y, planePoint.z, ccx, ccy, ccz, cam.x, cam.y, cam.z));
            }
        } catch (Throwable t) {
            if (!loggedPass) { loggedPass = true; LOG.error("Mirror pass failed", t); }
        } finally {
            rendering = false;
            try { mc.getMainRenderTarget().bindWrite(true); } catch (Throwable ignored) {}
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.disableBlend();
        }
    }

    private static void drawGelQuads(Minecraft mc, RenderLevelStageEvent event, Vec3 cam,
                                     TextureTarget mirror) {
        Vector3f left = event.getCamera().getLeftVector();
        Vector3f upv = event.getCamera().getUpVector();
        Vec3 right = new Vec3(-left.x(), -left.y(), -left.z());
        Vec3 up = new Vec3(upv.x(), upv.y(), upv.z());

        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, mirror.getColorTextureId());
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();

        // The raw-buffer draw reads the ModelViewMat uniform from the RenderSystem stack, not
        // from the event PoseStack: sync the two. The UV projection must use exactly the same
        // matrix chain the shader will use, or the sampled image is offset/zoomed.
        PoseStack mv = RenderSystem.getModelViewStack();
        Matrix4f combo = new Matrix4f(event.getProjectionMatrix())
                .mul(mv.last().pose())
                .mul(event.getPoseStack().last().pose());
        mv.pushPose();
        mv.mulPoseMatrix(event.getPoseStack().last().pose());
        RenderSystem.applyModelViewMatrix();
        try {
            BufferBuilder bb = Tesselator.getInstance().getBuilder();
            bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            for (MirrorPoint mp : points) {
                Vec3 p = mp.pos();
                double h = mp.half();
                Vec3 r = right.scale(h), u = up.scale(h);
                Vec3[] corners = {
                        p.subtract(r).subtract(u), p.subtract(r).add(u),
                        p.add(r).add(u), p.add(r).subtract(u)};
                float[] uv = new float[8];
                boolean ok = true;
                for (int i = 0; i < 4 && ok; i++) {
                    Vector4f v = new Vector4f((float) (corners[i].x - cam.x),
                            (float) (corners[i].y - cam.y), (float) (corners[i].z - cam.z), 1.0F);
                    combo.transform(v);
                    if (v.w <= 0.001F) { ok = false; break; }
                    uv[i * 2] = (v.x / v.w) * 0.5F + 0.5F;
                    uv[i * 2 + 1] = (v.y / v.w) * 0.5F + 0.5F;
                }
                if (!ok) continue;
                for (int i = 0; i < 4; i++) {
                    bb.vertex(corners[i].x - cam.x, corners[i].y - cam.y, corners[i].z - cam.z)
                            .uv(uv[i * 2], uv[i * 2 + 1]).endVertex();
                }
            }
            BufferUploader.drawWithShader(bb.end());
        } finally {
            mv.popPose();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static TextureTarget ensureTarget(int w, int h) {
        if (target == null) {
            target = new TextureTarget(w, h, true, Minecraft.ON_OSX);
        } else if (target.width != w || target.height != h) {
            target.resize(w, h, Minecraft.ON_OSX);
        }
        return target;
    }
}
